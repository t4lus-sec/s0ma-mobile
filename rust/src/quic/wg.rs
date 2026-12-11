//! Embedded pure-Rust userspace WireGuard UDP tunnel for `s0ma-client` QUIC.
//!
//! Uses Cloudflare's `boringtun` Noise_IKpsk2 engine over a normal unprivileged
//! UDP socket (no root, no `TUN` device, no system VPN, no external `wireproxy`
//! binary) to tunnel QUIC UDP datagrams directly to the workstation's LAN IP
//! through the user's `~/.config/s0ma/wireguard.conf` peer.
//!
//! Architecture:
//!   `quinn::Endpoint` <--UDP/loopback--> `WgUdpRelay` (IPv4+UDP framing + boringtun)
//!                                              |
//!                                       UDP (encrypted WG)
//!                                              v
//!                                      WireGuard Endpoint
//!                                              |
//!                                      workstation:42420

use base64::{Engine as _, engine::general_purpose::STANDARD};
use boringtun::noise::{Tunn, TunnResult};
use boringtun::x25519::{PublicKey, StaticSecret};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, ToSocketAddrs, UdpSocket};
use std::os::fd::AsRawFd;
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

/// Safe inner QUIC payload ceiling inside WireGuard's standard 1420-byte MTU
/// (1420 - 20 IPv4 - 8 UDP = 1392; 1280 leaves generous headroom for PPPoE/NAT).
pub const WG_QUIC_SAFE_MTU: u16 = 1280;

#[derive(Clone, Debug)]
pub struct WgConfig {
    pub private_key: [u8; 32],
    pub client_ipv4: Ipv4Addr,
    pub peer_public_key: [u8; 32],
    pub preshared_key: Option<[u8; 32]>,
    pub endpoint: String,
    pub keepalive_secs: u16,
    pub mtu: u16,
}

impl WgConfig {
    pub fn from_file(path: &Path) -> Result<Self, String> {
        let text = std::fs::read_to_string(path)
            .map_err(|e| format!("read WireGuard config {}: {e}", path.display()))?;
        Self::parse(&text)
    }

    pub fn parse(text: &str) -> Result<Self, String> {
        #[derive(PartialEq, Eq)]
        enum Section {
            None,
            Interface,
            Peer,
        }
        let mut section = Section::None;
        let mut private_key: Option<[u8; 32]> = None;
        let mut client_ipv4: Option<Ipv4Addr> = None;
        let mut mtu: u16 = 1420;

        // Track current peer and pick the first complete peer with an Endpoint.
        let mut cur_pub: Option<[u8; 32]> = None;
        let mut cur_psk: Option<[u8; 32]> = None;
        let mut cur_ep: Option<String> = None;
        let mut cur_ka: Option<u16> = None;
        let mut chosen_peer: Option<([u8; 32], Option<[u8; 32]>, String, u16)> = None;

        let commit_peer = |chosen: &mut Option<([u8; 32], Option<[u8; 32]>, String, u16)>,
                           pk: &mut Option<[u8; 32]>,
                           psk: &mut Option<[u8; 32]>,
                           ep: &mut Option<String>,
                           ka: &mut Option<u16>| {
            if chosen.is_none()
                && let (Some(p), Some(e)) = (pk.take(), ep.take())
            {
                *chosen = Some((p, psk.take(), e, ka.take().unwrap_or(25)));
            } else {
                *pk = None;
                *psk = None;
                *ep = None;
                *ka = None;
            }
        };

        for raw_line in text.lines() {
            // Strip inline comments (`#` or `;`).
            let line = raw_line
                .split(['#', ';'])
                .next()
                .unwrap_or("")
                .trim();
            if line.is_empty() {
                continue;
            }
            if line.starts_with('[') && line.ends_with(']') {
                if section == Section::Peer {
                    commit_peer(&mut chosen_peer, &mut cur_pub, &mut cur_psk, &mut cur_ep, &mut cur_ka);
                }
                let name = line[1..line.len() - 1].trim().to_ascii_lowercase();
                section = match name.as_str() {
                    "interface" => Section::Interface,
                    "peer" => Section::Peer,
                    _ => Section::None,
                };
                continue;
            }
            let Some((k_raw, v_raw)) = line.split_once('=') else {
                continue;
            };
            let key = k_raw.trim().to_ascii_lowercase();
            let val = v_raw.trim();
            match section {
                Section::Interface => match key.as_str() {
                    "privatekey" => private_key = Some(decode_wg_key("PrivateKey", val)?),
                    "address" => {
                        for part in val.split(',') {
                            let ip_str = part.trim().split('/').next().unwrap_or("").trim();
                            if let Ok(v4) = ip_str.parse::<Ipv4Addr>() {
                                client_ipv4 = Some(v4);
                                break;
                            }
                        }
                    }
                    "mtu" => {
                        if let Ok(m) = val.parse::<u16>()
                            && (1280..=1500).contains(&m)
                        {
                            mtu = m;
                        }
                    }
                    _ => {}
                },
                Section::Peer => match key.as_str() {
                    "publickey" => cur_pub = Some(decode_wg_key("PublicKey", val)?),
                    "presharedkey" => cur_psk = Some(decode_wg_key("PresharedKey", val)?),
                    "endpoint" => {
                        if !val.is_empty() {
                            cur_ep = Some(val.to_string());
                        }
                    }
                    "persistentkeepalive" => {
                        if let Ok(s) = val.parse::<u16>() {
                            cur_ka = Some(s.max(5));
                        }
                    }
                    _ => {}
                },
                Section::None => {}
            }
        }
        if section == Section::Peer {
            commit_peer(&mut chosen_peer, &mut cur_pub, &mut cur_psk, &mut cur_ep, &mut cur_ka);
        }

        let private_key = private_key.ok_or("WireGuard config missing [Interface] PrivateKey")?;
        let client_ipv4 =
            client_ipv4.ok_or("WireGuard config missing IPv4 [Interface] Address (e.g. 10.x.y.z/24)")?;
        let (peer_public_key, preshared_key, endpoint, keepalive_secs) =
            chosen_peer.ok_or("WireGuard config missing [Peer] PublicKey + Endpoint")?;

        Ok(Self {
            private_key,
            client_ipv4,
            peer_public_key,
            preshared_key,
            endpoint,
            keepalive_secs,
            mtu,
        })
    }

    pub fn resolve_endpoint(&self) -> Result<SocketAddr, String> {
        let mut addrs = self
            .endpoint
            .to_socket_addrs()
            .map_err(|e| format!("resolve WireGuard Endpoint '{}': {e}", self.endpoint))?;
        addrs
            .find(|a| a.is_ipv4())
            .or_else(|| self.endpoint.to_socket_addrs().ok().and_then(|mut it| it.next()))
            .ok_or_else(|| format!("WireGuard Endpoint '{}' resolved to no addresses", self.endpoint))
    }

    /// Safe QUIC MTU derived from the configured WireGuard interface MTU
    /// (leaves headroom for inner IPv4+UDP headers and outer WireGuard framing).
    pub fn quic_mtu(&self) -> u16 {
        self.mtu.saturating_sub(28).clamp(1200, WG_QUIC_SAFE_MTU)
    }
}

fn decode_wg_key(label: &str, raw: &str) -> Result<[u8; 32], String> {
    let bytes = STANDARD
        .decode(raw.trim().as_bytes())
        .map_err(|e| format!("invalid base64 in WireGuard {label}: {e}"))?;
    if bytes.len() != 32 {
        return Err(format!("WireGuard {label} must decode to 32 bytes (got {})", bytes.len()));
    }
    let mut out = [0u8; 32];
    out.copy_from_slice(&bytes);
    Ok(out)
}

// ------------------------------------------------------------------ IPv4 + UDP packet framing

fn internet_checksum(mut sum: u32, data: &[u8]) -> u16 {
    let mut chunks = data.chunks_exact(2);
    for pair in &mut chunks {
        sum += u32::from(u16::from_be_bytes([pair[0], pair[1]]));
    }
    if let Some(&last) = chunks.remainder().first() {
        sum += u32::from(last) << 8;
    }
    while (sum >> 16) != 0 {
        sum = (sum & 0xFFFF) + (sum >> 16);
    }
    !(sum as u16)
}

/// Build a valid RFC 791 IPv4 + RFC 768 UDP packet around `payload`.
pub fn wrap_ipv4_udp(
    src_ip: Ipv4Addr,
    src_port: u16,
    dst_ip: Ipv4Addr,
    dst_port: u16,
    ip_id: u16,
    payload: &[u8],
) -> Vec<u8> {
    let udp_len = (8 + payload.len()) as u16;
    let total_len = (20 + udp_len as usize) as u16;
    let mut pkt = Vec::with_capacity(total_len as usize);

    // 20-byte IPv4 header
    pkt.push(0x45); // Version 4, IHL 5 (20 bytes)
    pkt.push(0x00); // DSCP/ECN
    pkt.extend_from_slice(&total_len.to_be_bytes());
    pkt.extend_from_slice(&ip_id.to_be_bytes());
    pkt.extend_from_slice(&0x4000u16.to_be_bytes()); // Don't Fragment
    pkt.push(64); // TTL
    pkt.push(17); // Protocol: UDP
    pkt.extend_from_slice(&0u16.to_be_bytes()); // Header checksum placeholder
    pkt.extend_from_slice(&src_ip.octets());
    pkt.extend_from_slice(&dst_ip.octets());

    let ip_cksum = internet_checksum(0, &pkt[..20]);
    pkt[10..12].copy_from_slice(&ip_cksum.to_be_bytes());

    // 8-byte UDP header
    pkt.extend_from_slice(&src_port.to_be_bytes());
    pkt.extend_from_slice(&dst_port.to_be_bytes());
    pkt.extend_from_slice(&udp_len.to_be_bytes());
    pkt.extend_from_slice(&0u16.to_be_bytes()); // UDP checksum placeholder
    pkt.extend_from_slice(payload);

    // RFC 768 UDP checksum over IPv4 pseudo-header + UDP header + payload
    let mut pseudo_sum: u32 = 0;
    let s = src_ip.octets();
    let d = dst_ip.octets();
    pseudo_sum += u32::from(u16::from_be_bytes([s[0], s[1]]));
    pseudo_sum += u32::from(u16::from_be_bytes([s[2], s[3]]));
    pseudo_sum += u32::from(u16::from_be_bytes([d[0], d[1]]));
    pseudo_sum += u32::from(u16::from_be_bytes([d[2], d[3]]));
    pseudo_sum += 17u32; // UDP protocol
    pseudo_sum += u32::from(udp_len);
    let mut udp_cksum = internet_checksum(pseudo_sum, &pkt[20..]);
    if udp_cksum == 0 {
        udp_cksum = 0xFFFF;
    }
    pkt[26..28].copy_from_slice(&udp_cksum.to_be_bytes());
    pkt
}

/// Extract `(src_ip, src_port, dst_ip, dst_port, payload)` from an IPv4 UDP packet.
pub fn unwrap_ipv4_udp(pkt: &[u8]) -> Option<(Ipv4Addr, u16, Ipv4Addr, u16, &[u8])> {
    if pkt.len() < 28 {
        return None;
    }
    if (pkt[0] >> 4) != 4 {
        return None;
    }
    let ihl = ((pkt[0] & 0x0F) as usize) * 4;
    if ihl < 20 || pkt.len() < ihl + 8 {
        return None;
    }
    if pkt[9] != 17 {
        return None;
    }
    let total_len = u16::from_be_bytes([pkt[2], pkt[3]]) as usize;
    if total_len < ihl + 8 || total_len > pkt.len() {
        return None;
    }
    let src_ip = Ipv4Addr::new(pkt[12], pkt[13], pkt[14], pkt[15]);
    let dst_ip = Ipv4Addr::new(pkt[16], pkt[17], pkt[18], pkt[19]);
    let udp = &pkt[ihl..total_len];
    let src_port = u16::from_be_bytes([udp[0], udp[1]]);
    let dst_port = u16::from_be_bytes([udp[2], udp[3]]);
    let udp_len = u16::from_be_bytes([udp[4], udp[5]]) as usize;
    if udp_len < 8 || udp_len > udp.len() {
        return None;
    }
    Some((src_ip, src_port, dst_ip, dst_port, &udp[8..udp_len]))
}

// ------------------------------------------------------------------ embedded WireGuard UDP relay

pub struct WgUdpRelay {
    local_relay_addr: SocketAddr,
    stop: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl WgUdpRelay {
    /// Start an in-process userspace WireGuard tunnel relaying UDP datagrams
    /// between a fresh `127.0.0.1:<ephemeral>` port and `remote_addr` (the
    /// workstation's LAN IPv4 + QUIC UDP port) through `cfg.endpoint`.
    pub fn start(cfg: &WgConfig, remote_addr: SocketAddr) -> Result<Self, String> {
        let IpAddr::V4(remote_ipv4) = remote_addr.ip() else {
            return Err("embedded WireGuard QUIC relay requires an IPv4 target address".into());
        };
        let remote_port = remote_addr.port();
        let endpoint_addr = cfg.resolve_endpoint()?;

        let outer_bind: SocketAddr = if endpoint_addr.is_ipv6() {
            "[::]:0".parse().unwrap()
        } else {
            "0.0.0.0:0".parse().unwrap()
        };
        let wg_sock = UdpSocket::bind(outer_bind)
            .map_err(|e| format!("bind WireGuard outer UDP socket: {e}"))?;
        wg_sock
            .connect(endpoint_addr)
            .map_err(|e| format!("connect WireGuard UDP socket to {endpoint_addr}: {e}"))?;
        wg_sock
            .set_nonblocking(true)
            .map_err(|e| format!("set nonblocking wg socket: {e}"))?;

        let local_sock = UdpSocket::bind(("127.0.0.1", 0))
            .map_err(|e| format!("bind loopback QUIC relay socket: {e}"))?;
        let local_relay_addr = local_sock
            .local_addr()
            .map_err(|e| format!("read relay local_addr: {e}"))?;
        local_sock
            .set_nonblocking(true)
            .map_err(|e| format!("set nonblocking relay socket: {e}"))?;

        // Choose an inner ephemeral source port (deterministic non-privileged port derived from relay port).
        let inner_src_port = if local_relay_addr.port() >= 1024 {
            local_relay_addr.port()
        } else {
            40000 + local_relay_addr.port()
        };

        let static_private = StaticSecret::from(cfg.private_key);
        let peer_public = PublicKey::from(cfg.peer_public_key);
        let tunn_index = (std::process::id() ^ u32::from(inner_src_port)) & 0x00FF_FFFF;
        let mut tunn = Tunn::new(
            static_private,
            peer_public,
            cfg.preshared_key,
            Some(cfg.keepalive_secs),
            tunn_index,
            None,
        );

        let client_ip = cfg.client_ipv4;
        let stop = Arc::new(AtomicBool::new(false));
        let stop_bg = Arc::clone(&stop);

        // Kick off WireGuard handshake immediately so it's warm before QUIC Initial arrives.
        let mut init_buf = [0u8; 2048];
        if let TunnResult::WriteToNetwork(pkt) = tunn.format_handshake_initiation(&mut init_buf, false) {
            let _ = wg_sock.send(pkt);
        }

        let handle = std::thread::Builder::new()
            .name("s0ma-wg-quic-relay".into())
            .spawn(move || {
                let mut wg_in = [0u8; 65536];
                let mut local_in = [0u8; 65536];
                let mut scratch = vec![0u8; 65536];
                let mut quinn_peer: Option<SocketAddr> = None;
                let mut ip_id: u16 = 1;
                let mut last_tick = Instant::now();

                let mut pfds = [
                    libc::pollfd {
                        fd: wg_sock.as_raw_fd(),
                        events: libc::POLLIN,
                        revents: 0,
                    },
                    libc::pollfd {
                        fd: local_sock.as_raw_fd(),
                        events: libc::POLLIN,
                        revents: 0,
                    },
                ];

                while !stop_bg.load(Ordering::Relaxed) {
                    pfds[0].revents = 0;
                    pfds[1].revents = 0;
                    let _ = unsafe { libc::poll(pfds.as_mut_ptr(), 2, 100) };

                    // 1. Drain encrypted WireGuard packets arriving from remote endpoint.
                    loop {
                        match wg_sock.recv(&mut wg_in) {
                            Ok(n) if n > 0 => {
                                let mut res = tunn.decapsulate(None, &wg_in[..n], &mut scratch);
                                loop {
                                    match res {
                                        TunnResult::WriteToNetwork(reply) => {
                                            let _ = wg_sock.send(reply);
                                            // Drain any queued packets / handshake follow-ups.
                                            res = tunn.decapsulate(None, &[], &mut scratch);
                                        }
                                        TunnResult::WriteToTunnelV4(ip_pkt, _) => {
                                            if let Some((src_ip, src_port, dst_ip, dst_port, payload)) =
                                                unwrap_ipv4_udp(ip_pkt)
                                                && src_ip == remote_ipv4
                                                && src_port == remote_port
                                                && dst_ip == client_ip
                                                && dst_port == inner_src_port
                                                && let Some(peer) = quinn_peer
                                            {
                                                let _ = local_sock.send_to(payload, peer);
                                            }
                                            break;
                                        }
                                        _ => break,
                                    }
                                }
                            }
                            _ => break,
                        }
                    }

                    // 2. Drain outbound QUIC UDP datagrams from local `quinn` client.
                    loop {
                        match local_sock.recv_from(&mut local_in) {
                            Ok((n, src)) if n > 0 => {
                                quinn_peer = Some(src);
                                ip_id = ip_id.wrapping_add(1);
                                let ip_pkt = wrap_ipv4_udp(
                                    client_ip,
                                    inner_src_port,
                                    remote_ipv4,
                                    remote_port,
                                    ip_id,
                                    &local_in[..n],
                                );
                                match tunn.encapsulate(&ip_pkt, &mut scratch) {
                                    TunnResult::WriteToNetwork(enc) => {
                                        let _ = wg_sock.send(enc);
                                    }
                                    TunnResult::Err(_) | TunnResult::Done => {}
                                    _ => {}
                                }
                            }
                            _ => break,
                        }
                    }

                    // 3. Periodic WireGuard timers (keepalives, handshake retries, rekeying).
                    if last_tick.elapsed() >= Duration::from_millis(200) {
                        last_tick = Instant::now();
                        if let TunnResult::WriteToNetwork(pkt) = tunn.update_timers(&mut scratch) {
                            let _ = wg_sock.send(pkt);
                        }
                    }
                }
            })
            .map_err(|e| format!("spawn WireGuard relay thread: {e}"))?;

        Ok(Self {
            local_relay_addr,
            stop,
            handle: Some(handle),
        })
    }

    /// Loopback UDP address (`127.0.0.1:<port>`) for `quinn::Endpoint::connect`.
    pub fn relay_addr(&self) -> SocketAddr {
        self.local_relay_addr
    }
}

impl Drop for WgUdpRelay {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_standard_wireguard_conf_with_comments_and_psk() {
        let priv_b64 = STANDARD.encode([0x11u8; 32]);
        let pub_b64 = STANDARD.encode([0x22u8; 32]);
        let psk_b64 = STANDARD.encode([0x33u8; 32]);
        let conf = format!(
            "\
# Home WireGuard split tunnel
[Interface]
PrivateKey = {priv_b64}
Address = 10.0.0.7/24, fd00::7/64
DNS = 1.1.1.1
MTU = 1380

[Peer]
PublicKey = {pub_b64}
PresharedKey = {psk_b64}
AllowedIPs = 192.0.2.0/24
Endpoint = 198.51.100.10:51820 ; comment
PersistentKeepalive = 20
"
        );
        let parsed = WgConfig::parse(&conf).unwrap();
        assert_eq!(parsed.private_key, [0x11u8; 32]);
        assert_eq!(parsed.client_ipv4, Ipv4Addr::new(10, 0, 0, 7));
        assert_eq!(parsed.peer_public_key, [0x22u8; 32]);
        assert_eq!(parsed.preshared_key, Some([0x33u8; 32]));
        assert_eq!(parsed.endpoint, "198.51.100.10:51820");
        assert_eq!(parsed.keepalive_secs, 20);
        assert_eq!(parsed.mtu, 1380);
    }

    #[test]
    fn ipv4_udp_wrap_unwrap_and_checksum_roundtrip() {
        let src = Ipv4Addr::new(10, 0, 0, 5);
        let dst = Ipv4Addr::new(192, 0, 2, 10);
        let payload = b"s0ma-quic-hello-payload-12345";
        let pkt = wrap_ipv4_udp(src, 54321, dst, 42420, 7, payload);
        // Verify IPv4 header checksum validates to 0.
        assert_eq!(internet_checksum(0, &pkt[..20]), 0);
        let (s_ip, s_p, d_ip, d_p, body) = unwrap_ipv4_udp(&pkt).unwrap();
        assert_eq!((s_ip, s_p, d_ip, d_p), (src, 54321, dst, 42420));
        assert_eq!(body, payload);
    }

    #[test]
    fn real_boringtun_peer_to_peer_udp_tunnel_roundtrip() {
        // Generate real X25519 keypairs for client and mock WireGuard server.
        let srv_priv = StaticSecret::from([0x41u8; 32]);
        let srv_pub = PublicKey::from(&srv_priv);
        let cli_priv = StaticSecret::from([0x42u8; 32]);
        let cli_pub = PublicKey::from(&cli_priv);
        let psk = [0x99u8; 32];

        let srv_sock = UdpSocket::bind(("127.0.0.1", 0)).unwrap();
        let srv_addr = srv_sock.local_addr().unwrap();
        srv_sock
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();

        let target_ip = Ipv4Addr::new(192, 0, 2, 20);
        let target_port = 42420u16;
        let client_ip = Ipv4Addr::new(10, 0, 0, 2);

        // Mock WireGuard server echoes any inner UDP packet addressed to target_ip:target_port.
        let srv_thread = std::thread::spawn(move || {
            let mut srv_tunn = Tunn::new(srv_priv, cli_pub, Some(psk), None, 2, None);
            let mut buf = [0u8; 4096];
            let mut scratch = [0u8; 4096];
            let mut echoed = false;
            for _ in 0..40 {
                let Ok((n, peer)) = srv_sock.recv_from(&mut buf) else {
                    break;
                };
                let mut res = srv_tunn.decapsulate(None, &buf[..n], &mut scratch);
                loop {
                    match res {
                        TunnResult::WriteToNetwork(reply) => {
                            let _ = srv_sock.send_to(reply, peer);
                            res = srv_tunn.decapsulate(None, &[], &mut scratch);
                        }
                        TunnResult::WriteToTunnelV4(ip_pkt, _) => {
                            if let Some((s_ip, s_p, d_ip, d_p, body)) = unwrap_ipv4_udp(ip_pkt)
                                && d_ip == target_ip
                                && d_p == target_port
                            {
                                let mut reply_body = b"echo:".to_vec();
                                reply_body.extend_from_slice(body);
                                let reply_ip = wrap_ipv4_udp(d_ip, d_p, s_ip, s_p, 1, &reply_body);
                                let mut enc = [0u8; 4096];
                                if let TunnResult::WriteToNetwork(out) =
                                    srv_tunn.encapsulate(&reply_ip, &mut enc)
                                {
                                    let _ = srv_sock.send_to(out, peer);
                                    echoed = true;
                                }
                            }
                            break;
                        }
                        _ => break,
                    }
                }
                if echoed {
                    break;
                }
            }
            assert!(echoed, "mock WireGuard server never received inner UDP packet");
        });

        let cfg = WgConfig {
            private_key: [0x42u8; 32],
            client_ipv4: client_ip,
            peer_public_key: srv_pub.to_bytes(),
            preshared_key: Some(psk),
            endpoint: srv_addr.to_string(),
            keepalive_secs: 25,
            mtu: 1420,
        };
        let relay = WgUdpRelay::start(&cfg, SocketAddr::new(IpAddr::V4(target_ip), target_port)).unwrap();

        let app_sock = UdpSocket::bind(("127.0.0.1", 0)).unwrap();
        app_sock
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        app_sock.send_to(b"quic-over-wg", relay.relay_addr()).unwrap();

        let mut resp = [0u8; 1024];
        let (n, _) = app_sock.recv_from(&mut resp).unwrap();
        assert_eq!(&resp[..n], b"echo:quic-over-wg");

        drop(relay);
        srv_thread.join().unwrap();
    }
}
