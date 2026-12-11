//! Native Android JNI bridge for `s0ma` over QUIC (`s0ma-quic/1`, Ed25519 mTLS)
//! with embedded pure-Rust userspace WireGuard (`boringtun`).
//!
//! Directly shares `auth.rs`, `proto.rs`, and `wg.rs` from the desktop `s0ma`
//! crate so mobile and workstation protocols never drift.

mod quic;
use quic::{auth, proto, wg};

use jni::JNIEnv;
use jni::JavaVM;
use jni::objects::{GlobalRef, JByteArray, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jstring};
use serde_json::{Value, json};
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

static SESSION_GEN: AtomicU64 = AtomicU64::new(0);
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, BufReader as TokioBufReader};
use tokio::sync::{Notify, mpsc};

struct ActiveSession {
    in_tx: mpsc::Sender<proto::ControlFrame>,
    stop: Arc<AtomicBool>,
    stop_notify: Arc<Notify>,
}

fn runtime() -> &'static tokio::runtime::Runtime {
    static RT: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .expect("tokio runtime")
    })
}

fn session_slot() -> &'static Mutex<Option<ActiveSession>> {
    static SLOT: OnceLock<Mutex<Option<ActiveSession>>> = OnceLock::new();
    SLOT.get_or_init(|| Mutex::new(None))
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s)
        .map(|js| js.into())
        .unwrap_or_default()
}

fn return_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn call_cb_str(vm: &JavaVM, cb: &GlobalRef, method: &str, arg: &str) {
    if let Ok(mut env) = vm.attach_current_thread()
        && let Ok(jarg) = env.new_string(arg)
    {
        let _ = env.call_method(
            cb.as_obj(),
            method,
            "(Ljava/lang/String;)V",
            &[JValue::Object(&jarg)],
        );
        let _ = env.exception_clear();
    }
}

fn call_cb_bytes(vm: &JavaVM, cb: &GlobalRef, method: &str, bytes: &[u8]) {
    if let Ok(mut env) = vm.attach_current_thread()
        && let Ok(arr) = env.byte_array_from_slice(bytes)
    {
        let _ = env.call_method(
            cb.as_obj(),
            method,
            "([B)V",
            &[JValue::Object(&arr)],
        );
        let _ = env.exception_clear();
    }
}

fn call_cb_state(vm: &JavaVM, cb: &GlobalRef, state: &str, detail: &str) {
    if let Ok(mut env) = vm.attach_current_thread()
        && let Ok(j1) = env.new_string(state)
        && let Ok(j2) = env.new_string(detail)
    {
        let _ = env.call_method(
            cb.as_obj(),
            "onStateChanged",
            "(Ljava/lang/String;Ljava/lang/String;)V",
            &[JValue::Object(&j1), JValue::Object(&j2)],
        );
        let _ = env.exception_clear();
    }
}

fn is_tcp_reachable(host: &str, port: u16, timeout: Duration) -> bool {
    let Ok(addrs) = (host, port).to_socket_addrs() else {
        return false;
    };
    for addr in addrs {
        if TcpStream::connect_timeout(&addr, timeout).is_ok() {
            return true;
        }
    }
    false
}

fn resolve_addr(host: &str, port: u16) -> Result<SocketAddr, String> {
    let mut addrs = (host, port)
        .to_socket_addrs()
        .map_err(|e| format!("resolve {host}:{port}: {e}"))?;
    addrs
        .find(|a| a.is_ipv4())
        .or_else(|| (host, port).to_socket_addrs().ok().and_then(|mut it| it.next()))
        .ok_or_else(|| format!("no address resolved for {host}:{port}"))
}

/// Extract a canonical `sha256:...` fingerprint from either a bare fingerprint
/// string OR the JSON output of `s0ma --quic-bootstrap ...`.
pub fn parse_server_fingerprint(raw: &str) -> Result<(String, Option<u16>), String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("server fingerprint is required (run `s0ma --quic-bootstrap <phone_fp> phone` on workstation)".into());
    }
    if trimmed.starts_with('{') {
        let v: Value = serde_json::from_str(trimmed)
            .map_err(|e| format!("invalid bootstrap JSON: {e}"))?;
        let fp = v["fingerprint"]
            .as_str()
            .ok_or("bootstrap JSON missing 'fingerprint'")?;
        let port = v["port"].as_u64().map(|p| p as u16);
        return Ok((auth::validate_fingerprint(fp)?, port));
    }
    Ok((auth::validate_fingerprint(trimmed)?, None))
}

async fn dial_quic_once(
    addr: SocketAddr,
    client_cert: Vec<u8>,
    client_key: Vec<u8>,
    expected_fp: String,
    timeout: Duration,
    fixed_mtu: Option<u16>,
) -> Result<(quinn::Endpoint, quinn::Connection), String> {
    let cfg = auth::build_client_config_with_mtu(client_cert, client_key, expected_fp, fixed_mtu)?;
    let bind_addr: SocketAddr = if addr.is_ipv6() {
        "[::]:0".parse().unwrap()
    } else {
        "0.0.0.0:0".parse().unwrap()
    };
    let mut ep = quinn::Endpoint::client(bind_addr).map_err(|e| format!("QUIC UDP bind: {e}"))?;
    ep.set_default_client_config(cfg);
    let connecting = ep
        .connect(addr, "s0ma-quic-server")
        .map_err(|e| format!("QUIC connect init: {e}"))?;
    let conn = tokio::time::timeout(timeout, connecting)
        .await
        .map_err(|_| format!("QUIC UDP timeout to {addr}"))?
        .map_err(|e| format!("QUIC mTLS handshake failed: {e}"))?;
    Ok((ep, conn))
}

async fn serve_mobile_rpc(
    mut send: quinn::SendStream,
    mut recv: quinn::RecvStream,
    vm: Arc<JavaVM>,
    cb: Arc<GlobalRef>,
    device_name: String,
) {
    let mut reader = TokioBufReader::new(&mut recv);
    let mut line = String::new();
    loop {
        line.clear();
        match reader.read_line(&mut line).await {
            Ok(0) | Err(_) => break,
            Ok(_) => {
                let req_str = line.trim();
                if req_str.is_empty() {
                    continue;
                }
                let reply = match serde_json::from_str::<Value>(req_str) {
                    Ok(req) => match req.get("op").and_then(Value::as_str).unwrap_or("") {
                        "hello" => json!({
                            "ok": true,
                            "home": "/sdcard",
                            "downloads": "/sdcard/Download",
                            "host": device_name,
                            "exec_capable": false,
                        }),
                        "copy" => {
                            let text = req.get("text").and_then(Value::as_str).unwrap_or("");
                            call_cb_str(&vm, &cb, "onClipboardCopy", text);
                            json!({"ok": true, "tool": "android-clipboard"})
                        }
                        other => json!({"ok": false, "error": format!("mobile client does not support op '{other}'")}),
                    },
                    Err(e) => json!({"ok": false, "error": format!("bad json: {e}")}),
                };
                let text = reply.to_string();
                if send.write_all(text.as_bytes()).await.is_err()
                    || send.write_all(b"\n").await.is_err()
                {
                    break;
                }
            }
        }
    }
    let _ = send.finish();
}

fn stop_active_session() {
    if let Ok(mut guard) = session_slot().lock()
        && let Some(sess) = guard.take()
    {
        sess.stop.store(true, Ordering::SeqCst);
        sess.stop_notify.notify_waiters();
    }
}

// ------------------------------------------------------------------ JNI entrypoints

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    config_dir: JString,
) -> jstring {
    let dir = jstr(&mut env, &config_dir);
    if !dir.is_empty() {
        // Store Ed25519 keys inside Android app-private filesDir (`XDG_CONFIG_HOME/s0ma/`).
        unsafe {
            std::env::set_var("XDG_CONFIG_HOME", &dir);
        }
    }
    match auth::load_or_create_client_identity() {
        Ok((_, _, fp)) => return_jstring(&mut env, &fp),
        Err(e) => return_jstring(&mut env, &format!("ERR:{e}")),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeValidateWgConfig(
    mut env: JNIEnv,
    _class: JClass,
    wg_text: JString,
) -> jstring {
    let text = jstr(&mut env, &wg_text);
    if text.trim().is_empty() {
        return return_jstring(&mut env, "NONE");
    }
    match wg::WgConfig::parse(&text) {
        Ok(cfg) => return_jstring(
            &mut env,
            &format!("OK: client={} · endpoint={} · mtu={}", cfg.client_ipv4, cfg.endpoint, cfg.quic_mtu()),
        ),
        Err(e) => return_jstring(&mut env, &format!("ERR:{e}")),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeParseServerPin(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jstring {
    let text = jstr(&mut env, &raw);
    match parse_server_fingerprint(&text) {
        Ok((fp, port)) => {
            let out = match port {
                Some(p) => format!("OK:{fp}|{p}"),
                None => format!("OK:{fp}|"),
            };
            return_jstring(&mut env, &out)
        }
        Err(e) => return_jstring(&mut env, &format!("ERR:{e}")),
    }
}

/// `wg_mode`: 0 = Auto (LAN direct, off-LAN WireGuard), 1 = Force WireGuard, 2 = Direct LAN only.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeConnect(
    mut env: JNIEnv,
    _class: JClass,
    host: JString,
    port: jint,
    server_pin: JString,
    wg_text: JString,
    wg_mode: jint,
    device_name: JString,
    cols: jint,
    rows: jint,
    xpixel: jint,
    ypixel: jint,
    callback: JObject,
) -> jboolean {
    let host_s = jstr(&mut env, &host).trim().to_string();
    let pin_raw = jstr(&mut env, &server_pin);
    let wg_raw = jstr(&mut env, &wg_text);
    let dev_name = {
        let d = jstr(&mut env, &device_name);
        if d.trim().is_empty() { "android".into() } else { d.trim().to_string() }
    };
    let Ok(vm) = env.get_java_vm() else {
        return 0;
    };
    let Ok(cb_ref) = env.new_global_ref(callback) else {
        return 0;
    };
    let vm = Arc::new(vm);
    let cb = Arc::new(cb_ref);

    stop_active_session();
    let my_gen = SESSION_GEN.fetch_add(1, Ordering::SeqCst) + 1;

    let (in_tx, mut in_rx) = mpsc::channel::<proto::ControlFrame>(256);
    let stop = Arc::new(AtomicBool::new(false));
    let stop_notify = Arc::new(Notify::new());
    {
        let mut guard = session_slot().lock().unwrap_or_else(|p| p.into_inner());
        *guard = Some(ActiveSession {
            in_tx,
            stop: Arc::clone(&stop),
            stop_notify: Arc::clone(&stop_notify),
        });
    }

    let init_cols = (cols.max(20).min(u16::MAX as i32)) as u16;
    let init_rows = (rows.max(8).min(u16::MAX as i32)) as u16;
    let init_xp = (xpixel.max(0).min(u16::MAX as i32)) as u16;
    let init_yp = (ypixel.max(0).min(u16::MAX as i32)) as u16;
    let init_port = if port > 0 && port <= 65535 {
        port as u16
    } else {
        proto::DEFAULT_PORT
    };

    runtime().spawn(async move {
        let run = async {
            if host_s.is_empty() {
                return Err("Workstation host/IP is empty — configure in Settings".to_string());
            }
            let (expected_fp, pin_port) = parse_server_fingerprint(&pin_raw)?;
            let use_port = pin_port.unwrap_or(init_port);
            let (client_cert, client_key, _) = auth::load_or_create_client_identity()?;
            let remote_addr = resolve_addr(&host_s, use_port)?;

            let wg_cfg = if wg_raw.trim().is_empty() {
                None
            } else {
                Some(wg::WgConfig::parse(&wg_raw)?)
            };

            let dial_via_wg = |cfg: wg::WgConfig, cert: Vec<u8>, key: Vec<u8>, fp: String| async move {
                let relay = wg::WgUdpRelay::start(&cfg, remote_addr)?;
                let relay_addr = relay.relay_addr();
                let (ep, conn) = dial_quic_once(
                    relay_addr,
                    cert,
                    key,
                    fp,
                    Duration::from_secs(8),
                    Some(cfg.quic_mtu()),
                )
                .await
                .map_err(|e| format!("QUIC via WireGuard ({}) failed: {e}", cfg.endpoint))?;
                Ok::<_, String>((ep, conn, Some(relay), "QUIC · WG"))
            };

            let (ep, conn, _wg_relay, via_badge) = match wg_mode {
                // Force WireGuard
                1 => {
                    let cfg = wg_cfg.ok_or_else(|| {
                        "Force WireGuard selected, but no wireguard.conf imported in Settings".to_string()
                    })?;
                    call_cb_state(&vm, &cb, "connecting", "WireGuard + QUIC…");
                    dial_via_wg(cfg, client_cert, client_key, expected_fp).await?
                }
                // Direct LAN only
                2 => {
                    call_cb_state(&vm, &cb, "connecting", &format!("Direct QUIC {remote_addr}…"));
                    let (ep, conn) = dial_quic_once(
                        remote_addr,
                        client_cert,
                        client_key,
                        expected_fp,
                        Duration::from_secs(6),
                        None,
                    )
                    .await?;
                    (ep, conn, None, "QUIC · LAN")
                }
                // Auto: direct on LAN, embedded WireGuard off-LAN
                _ => {
                    let has_wg = wg_cfg.is_some();
                    let lan_ok = if has_wg {
                        let ip_str = remote_addr.ip().to_string();
                        tokio::task::spawn_blocking(move || {
                            is_tcp_reachable(&ip_str, 22, Duration::from_millis(450))
                        })
                        .await
                        .unwrap_or(false)
                    } else {
                        true
                    };
                    if !lan_ok
                        && let Some(cfg) = wg_cfg
                    {
                        call_cb_state(&vm, &cb, "connecting", "Off-LAN → WireGuard + QUIC…");
                        dial_via_wg(cfg, client_cert, client_key, expected_fp).await?
                    } else {
                        call_cb_state(&vm, &cb, "connecting", &format!("QUIC {remote_addr}…"));
                        let direct_timeout = if has_wg {
                            Duration::from_millis(1600)
                        } else {
                            Duration::from_secs(5)
                        };
                        match dial_quic_once(
                            remote_addr,
                            client_cert.clone(),
                            client_key.clone(),
                            expected_fp.clone(),
                            direct_timeout,
                            None,
                        )
                        .await
                        {
                            Ok((ep, conn)) => (ep, conn, None, "QUIC · LAN"),
                            Err(direct_err) => {
                                if let Some(cfg) = wg_cfg {
                                    call_cb_state(&vm, &cb, "connecting", "WireGuard + QUIC…");
                                    dial_via_wg(cfg, client_cert, client_key, expected_fp).await?
                                } else {
                                    return Err(direct_err);
                                }
                            }
                        }
                    }
                }
            };

            let (mut ctl_send, mut ctl_recv) = conn
                .open_bi()
                .await
                .map_err(|e| format!("open QUIC control stream: {e}"))?;

            let hello = proto::ClientHello {
                version: proto::PROTOCOL_VERSION,
                cols: init_cols,
                rows: init_rows,
                xpixel: init_xp,
                ypixel: init_yp,
                term: "xterm-256color".into(),
                colorterm: "truecolor".into(),
                kitty_graphics: false,
                host: dev_name.clone(),
                home: "/sdcard".into(),
                exec_capable: false,
            };
            proto::write_control(&mut ctl_send, &proto::ControlFrame::Hello(hello))
                .await
                .map_err(|e| format!("send ClientHello: {e}"))?;

            match proto::read_control(&mut ctl_recv)
                .await
                .map_err(|e| format!("read Welcome: {e}"))?
            {
                Some(proto::ControlFrame::Welcome(_)) => {}
                Some(proto::ControlFrame::Error(msg)) => {
                    return Err(format!("server rejected session: {msg}"));
                }
                _ => {
                    return Err(
                        "server closed before Welcome — ensure this phone's fingerprint is authorized via `s0ma --quic-bootstrap <fp> phone`"
                            .into(),
                    );
                }
            }

            call_cb_state(&vm, &cb, "connected", via_badge);

            // Reverse mobile RPC task (clipboard copy + device hello).
            let rpc_conn = conn.clone();
            let rpc_vm = Arc::clone(&vm);
            let rpc_cb = Arc::clone(&cb);
            let rpc_dev = dev_name.clone();
            let rpc_task = tokio::spawn(async move {
                while let Ok((send, mut recv)) = rpc_conn.accept_bi().await {
                    let v = Arc::clone(&rpc_vm);
                    let c = Arc::clone(&rpc_cb);
                    let d = rpc_dev.clone();
                    tokio::spawn(async move {
                        let mut kind = [0u8; 1];
                        if recv.read_exact(&mut kind).await.is_ok()
                            && kind[0] == proto::BIDI_STREAM_LAPTOP_RPC
                        {
                            serve_mobile_rpc(send, recv, v, c, d).await;
                        }
                    });
                }
            });

            // Outbound writer task (stdin + resize from Android UI -> QUIC Stream 0).
            let stop_w = Arc::clone(&stop);
            let notify_w = Arc::clone(&stop_notify);
            let writer_task = tokio::spawn(async move {
                loop {
                    if stop_w.load(Ordering::Relaxed) {
                        break;
                    }
                    tokio::select! {
                        _ = notify_w.notified() => break,
                        maybe = in_rx.recv() => {
                            let Some(frame) = maybe else { break };
                            if proto::write_control(&mut ctl_send, &frame).await.is_err() {
                                break;
                            }
                        }
                    }
                }
                let _ = ctl_send.finish();
            });

            // Inbound reader loop (QUIC Stream 0 stdout -> Android xterm.js WebView).
            // IMPORTANT: Never wrap `read_control` in `tokio::time::timeout` — `read_exact`
            // is not cancel-safe and partial cancellations corrupt stream framing!
            let mut end_reason = "Disconnected".to_string();
            loop {
                if stop.load(Ordering::Relaxed) {
                    end_reason = "Disconnected".into();
                    break;
                }
                tokio::select! {
                    _ = stop_notify.notified() => {
                        end_reason = "Disconnected".into();
                        break;
                    }
                    res = proto::read_control(&mut ctl_recv) => {
                        match res {
                            Ok(Some(proto::ControlFrame::Stdout(bytes))) => {
                                if SESSION_GEN.load(Ordering::SeqCst) == my_gen {
                                    call_cb_bytes(&vm, &cb, "onTerminalOutput", &bytes);
                                }
                            }
                            Ok(Some(proto::ControlFrame::Exit(code))) => {
                                end_reason = format!("Session ended (exit {code})");
                                break;
                            }
                            Ok(Some(proto::ControlFrame::Error(msg))) => {
                                end_reason = format!("Server error: {msg}");
                                break;
                            }
                            Ok(Some(_)) => {}
                            Ok(None) => {
                                end_reason = "Server closed session".into();
                                break;
                            }
                            Err(e) => {
                                end_reason = format!("Stream closed: {e}");
                                break;
                            }
                        }
                    }
                }
            }

            writer_task.abort();
            rpc_task.abort();
            conn.close(0u32.into(), b"bye");
            ep.wait_idle().await;
            drop(_wg_relay);
            Ok::<String, String>(end_reason)
        }
        .await;

        if SESSION_GEN.load(Ordering::SeqCst) == my_gen {
            match run {
                Ok(reason) => call_cb_state(&vm, &cb, "disconnected", &reason),
                Err(e) => call_cb_state(&vm, &cb, "error", &e),
            }
        }
    });

    1
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeSendInput(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) {
    let Ok(bytes) = env.convert_byte_array(data) else {
        return;
    };
    if bytes.is_empty() {
        return;
    }
    if let Ok(guard) = session_slot().lock()
        && let Some(sess) = guard.as_ref()
    {
        let _ = sess.in_tx.try_send(proto::ControlFrame::Stdin(bytes));
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeResize(
    _env: JNIEnv,
    _class: JClass,
    cols: jint,
    rows: jint,
    xpixel: jint,
    ypixel: jint,
) {
    if cols <= 0 || rows <= 0 {
        return;
    }
    if let Ok(guard) = session_slot().lock()
        && let Some(sess) = guard.as_ref()
    {
        let _ = sess.in_tx.try_send(proto::ControlFrame::Resize {
            cols: cols.min(u16::MAX as i32) as u16,
            rows: rows.min(u16::MAX as i32) as u16,
            xpixel: xpixel.max(0).min(u16::MAX as i32) as u16,
            ypixel: ypixel.max(0).min(u16::MAX as i32) as u16,
        });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_s0ma_mobile_NativeBridge_nativeDisconnect(
    _env: JNIEnv,
    _class: JClass,
) {
    stop_active_session();
    let my_gen = SESSION_GEN.fetch_add(1, Ordering::SeqCst) + 1;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_bare_fingerprint_and_bootstrap_json() {
        let hex = "a".repeat(64);
        let bare = format!("sha256:{hex}");
        assert_eq!(parse_server_fingerprint(&bare).unwrap(), (bare.clone(), None));

        let json_str = format!(r#"{{"ok":true,"fingerprint":"{bare}","port":42420,"added":true}}"#);
        assert_eq!(parse_server_fingerprint(&json_str).unwrap(), (bare, Some(42420)));
    }
}
