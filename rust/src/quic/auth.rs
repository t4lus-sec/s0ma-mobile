//! Mutual-TLS (Ed25519) identity, certificate pinning, and SSH-bootstrapped
//! client authorization for `s0ma`'s native QUIC daemon & client.
//!
//! Zero external OpenSSL or `rcgen` dependencies: builds minimal RFC 8410
//! self-signed Ed25519 X.509 v3 DER certificates directly using `ring`, and
//! authenticates peers by exact SHA-256 certificate fingerprints:
//! - Server identity: `~/.config/s0ma/quic-server.{der,key.der}` (`0600`)
//! - Server authorized clients: `~/.config/s0ma/quic-authorized-clients` (`0600`,
//!   reloaded live on every handshake so newly bootstrapped laptops work with
//!   zero daemon restart!)
//! - Client identity: `~/.config/s0ma/quic-client.{der,key.der}` (`0600`)
//! - Client server pins: `~/.config/s0ma/quic-pins.json` (`0600`)

use ring::rand::{SecureRandom, SystemRandom};
use ring::signature::{Ed25519KeyPair, KeyPair};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{CryptoProvider, verify_tls12_signature, verify_tls13_signature};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, Error as TlsError, SignatureScheme};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use super::proto::ALPN;

pub fn config_dir() -> PathBuf {
    if let Some(xdg) = std::env::var_os("XDG_CONFIG_HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(xdg).join("s0ma");
    }
    if let Some(home) = std::env::var_os("HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(home).join(".config").join("s0ma");
    }
    std::env::temp_dir().join("s0ma-config")
}

#[allow(dead_code)]
pub fn authorized_clients_file() -> PathBuf {
    config_dir().join("quic-authorized-clients")
}

#[allow(dead_code)]
pub fn server_pins_file() -> PathBuf {
    config_dir().join("quic-pins.json")
}

/// Canonical SHA-256 fingerprint string: `"sha256:<64 lowercase hex>"`.
pub fn cert_fingerprint(der: &[u8]) -> String {
    let digest = Sha256::digest(der);
    let mut hex = String::with_capacity(7 + 64);
    hex.push_str("sha256:");
    for b in digest {
        use std::fmt::Write as _;
        let _ = write!(hex, "{b:02x}");
    }
    hex
}

pub fn validate_fingerprint(fp: &str) -> Result<String, String> {
    let trimmed = fp.trim().to_ascii_lowercase();
    let hex = trimmed
        .strip_prefix("sha256:")
        .ok_or_else(|| "fingerprint must start with 'sha256:'".to_string())?;
    if hex.len() != 64 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err("fingerprint must be sha256:<64 hex chars>".into());
    }
    Ok(trimmed)
}

fn write_private_bytes(path: &Path, bytes: &[u8]) -> Result<(), String> {
    use std::os::unix::fs::PermissionsExt;
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("create {}: {e}", parent.display()))?;
        let _ = std::fs::set_permissions(parent, std::fs::Permissions::from_mode(0o700));
    }
    let tmp = path.with_extension(format!("tmp.{}", std::process::id()));
    std::fs::write(&tmp, bytes).map_err(|e| format!("write {}: {e}", tmp.display()))?;
    let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o600));
    std::fs::rename(&tmp, path).map_err(|e| format!("rename {}: {e}", path.display()))?;
    Ok(())
}

// ------------------------------------------------------------------ pure-Rust ASN.1 DER self-signed Ed25519 X.509 v3 cert

fn der_len(len: usize, out: &mut Vec<u8>) {
    if len < 0x80 {
        out.push(len as u8);
    } else if len <= 0xFF {
        out.push(0x81);
        out.push(len as u8);
    } else if len <= 0xFFFF {
        out.push(0x82);
        out.push((len >> 8) as u8);
        out.push((len & 0xFF) as u8);
    } else {
        out.push(0x83);
        out.push((len >> 16) as u8);
        out.push(((len >> 8) & 0xFF) as u8);
        out.push((len & 0xFF) as u8);
    }
}

fn der_tlv(tag: u8, body: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(body.len() + 5);
    out.push(tag);
    der_len(body.len(), &mut out);
    out.extend_from_slice(body);
    out
}

fn der_seq(items: &[&[u8]]) -> Vec<u8> {
    let total: usize = items.iter().map(|s| s.len()).sum();
    let mut body = Vec::with_capacity(total);
    for it in items {
        body.extend_from_slice(it);
    }
    der_tlv(0x30, &body)
}

fn der_bit_string(bytes: &[u8]) -> Vec<u8> {
    let mut body = Vec::with_capacity(bytes.len() + 1);
    body.push(0x00); // 0 unused bits
    body.extend_from_slice(bytes);
    der_tlv(0x03, &body)
}

/// Generate a fresh Ed25519 keypair (PKCS#8 DER) + matching self-signed
/// X.509 v3 certificate (DER) valid 2025–2045.
pub fn generate_ed25519_identity(common_name: &str) -> Result<(Vec<u8>, Vec<u8>), String> {
    let rng = SystemRandom::new();
    let pkcs8 = Ed25519KeyPair::generate_pkcs8(&rng)
        .map_err(|_| "Ed25519 key generation failed".to_string())?;
    let key_pair = Ed25519KeyPair::from_pkcs8(pkcs8.as_ref())
        .map_err(|_| "Ed25519 PKCS#8 parse failed".to_string())?;
    let pub_bytes = key_pair.public_key().as_ref();

    // Random positive 8-byte serial number (MSB cleared, non-zero first byte).
    let mut serial = [0u8; 8];
    rng.fill(&mut serial)
        .map_err(|_| "RNG failure".to_string())?;
    serial[0] = (serial[0] & 0x7F) | 0x01;
    let serial_tlv = der_tlv(0x02, &serial);

    // version [0] EXPLICIT INTEGER 2 (v3)
    let version = der_tlv(0xA0, &der_tlv(0x02, &[0x02]));
    // Ed25519 AlgorithmIdentifier (OID 1.3.101.112, no NULL params per RFC 8410)
    let ed25519_oid = der_tlv(0x06, &[0x2B, 0x65, 0x70]);
    let alg_id = der_seq(&[&ed25519_oid]);

    // Name: CN=<common_name>
    let cn_oid = der_tlv(0x06, &[0x55, 0x04, 0x03]);
    let cn_val = der_tlv(0x0C, common_name.as_bytes());
    let rdn = der_tlv(0x31, &der_seq(&[&cn_oid, &cn_val]));
    let name = der_seq(&[&rdn]);

    // Validity: GeneralizedTime 2025-01-01 to 2045-01-01
    let not_before = der_tlv(0x18, b"20250101000000Z");
    let not_after = der_tlv(0x18, b"20450101000000Z");
    let validity = der_seq(&[&not_before, &not_after]);

    // SubjectPublicKeyInfo
    let spki = der_seq(&[&alg_id, &der_bit_string(pub_bytes)]);

    // Extensions [3] EXPLICIT: BasicConstraints (CA:FALSE) + ExtendedKeyUsage (serverAuth + clientAuth)
    let bc_oid = der_tlv(0x06, &[0x55, 0x1D, 0x13]);
    let bc_val = der_tlv(0x04, &der_seq(&[]));
    let bc_ext = der_seq(&[&bc_oid, &bc_val]);

    let eku_oid = der_tlv(0x06, &[0x55, 0x1D, 0x25]);
    let server_auth = der_tlv(0x06, &[0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01]);
    let client_auth = der_tlv(0x06, &[0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x02]);
    let eku_val = der_tlv(0x04, &der_seq(&[&server_auth, &client_auth]));
    let eku_ext = der_seq(&[&eku_oid, &eku_val]);

    let extensions = der_tlv(0xA3, &der_seq(&[&bc_ext, &eku_ext]));

    let tbs = der_seq(&[
        &version,
        &serial_tlv,
        &alg_id,
        &name,
        &validity,
        &name,
        &spki,
        &extensions,
    ]);
    let sig = key_pair.sign(&tbs);
    let cert_der = der_seq(&[&tbs, &alg_id, &der_bit_string(sig.as_ref())]);
    Ok((cert_der, pkcs8.as_ref().to_vec()))
}

/// Load or generate a persistent Ed25519 identity `(cert_der, pkcs8_key_der, fingerprint)`.
pub fn load_or_create_identity(
    cert_path: &Path,
    key_path: &Path,
    common_name: &str,
) -> Result<(Vec<u8>, Vec<u8>, String), String> {
    if let (Ok(cert), Ok(key)) = (std::fs::read(cert_path), std::fs::read(key_path))
        && !cert.is_empty()
        && !key.is_empty()
    {
        let fp = cert_fingerprint(&cert);
        return Ok((cert, key, fp));
    }
    let (cert, key) = generate_ed25519_identity(common_name)?;
    write_private_bytes(cert_path, &cert)?;
    write_private_bytes(key_path, &key)?;
    let fp = cert_fingerprint(&cert);
    Ok((cert, key, fp))
}

#[allow(dead_code)]
pub fn load_or_create_server_identity() -> Result<(Vec<u8>, Vec<u8>, String), String> {
    let dir = config_dir();
    load_or_create_identity(
        &dir.join("quic-server.der"),
        &dir.join("quic-server.key.der"),
        "s0ma-quic-server",
    )
}

#[allow(dead_code)]
pub fn load_or_create_client_identity() -> Result<(Vec<u8>, Vec<u8>, String), String> {
    let dir = config_dir();
    load_or_create_identity(
        &dir.join("quic-client.der"),
        &dir.join("quic-client.key.der"),
        "s0ma-quic-client",
    )
}

// ------------------------------------------------------------------ authorized client store & server pin store

#[allow(dead_code)]
pub fn authorize_client_in(path: &Path, fingerprint: &str, label: &str) -> Result<bool, String> {
    let fp = validate_fingerprint(fingerprint)?;
    let clean_label: String = label
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | '@'))
        .take(64)
        .collect();
    let existing = std::fs::read_to_string(path).unwrap_or_default();
    for line in existing.lines() {
        let first = line.split_whitespace().next().unwrap_or("");
        if first.eq_ignore_ascii_case(&fp) {
            return Ok(false);
        }
    }
    let mut updated = existing;
    if !updated.is_empty() && !updated.ends_with('\n') {
        updated.push('\n');
    }
    if clean_label.is_empty() {
        updated.push_str(&format!("{fp}\n"));
    } else {
        updated.push_str(&format!("{fp} {clean_label}\n"));
    }
    write_private_bytes(path, updated.as_bytes())?;
    Ok(true)
}

#[allow(dead_code)]
pub fn is_client_authorized_in(path: &Path, fingerprint: &str) -> bool {
    let Ok(text) = std::fs::read_to_string(path) else {
        return false;
    };
    text.lines().any(|line| {
        let first = line.split_whitespace().next().unwrap_or("");
        first.eq_ignore_ascii_case(fingerprint)
    })
}

/// Executed on the workstation by `s0ma --quic-bootstrap <client_fp> [label]`.
/// Authorizes the client's Ed25519 fingerprint and returns JSON with the
/// workstation's server fingerprint and active QUIC port.
#[allow(dead_code)]
pub fn handle_bootstrap_cli(client_fp: &str, label: &str, port: u16) -> Result<String, String> {
    let (_cert, _key, server_fp) = load_or_create_server_identity()?;
    let added = authorize_client_in(&authorized_clients_file(), client_fp, label)?;
    let out = serde_json::json!({
        "ok": true,
        "fingerprint": server_fp,
        "port": port,
        "added": added,
    });
    Ok(out.to_string())
}

#[allow(dead_code)]
pub fn load_server_pins(path: &Path) -> BTreeMap<String, String> {
    std::fs::read_to_string(path)
        .ok()
        .and_then(|t| serde_json::from_str::<BTreeMap<String, String>>(&t).ok())
        .unwrap_or_default()
}

#[allow(dead_code)]
pub fn save_server_pin(path: &Path, key: &str, fingerprint: &str) -> Result<(), String> {
    let fp = validate_fingerprint(fingerprint)?;
    let mut map = load_server_pins(path);
    map.insert(key.to_string(), fp);
    let json = serde_json::to_string_pretty(&map).map_err(|e| e.to_string())?;
    write_private_bytes(path, json.as_bytes())
}

// ------------------------------------------------------------------ custom rustls mTLS verifiers

#[derive(Debug)]
struct FingerprintClientVerifier {
    auth_file: PathBuf,
    provider: Arc<CryptoProvider>,
}

impl ClientCertVerifier for FingerprintClientVerifier {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn verify_client_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> Result<ClientCertVerified, TlsError> {
        let fp = cert_fingerprint(end_entity.as_ref());
        if is_client_authorized_in(&self.auth_file, &fp) {
            Ok(ClientCertVerified::assertion())
        } else {
            Err(TlsError::General(format!(
                "unauthorized QUIC client fingerprint {fp}"
            )))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        verify_tls12_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        verify_tls13_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

#[derive(Debug)]
struct PinnedServerVerifier {
    expected_fp: String,
    provider: Arc<CryptoProvider>,
}

impl ServerCertVerifier for PinnedServerVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, TlsError> {
        let actual = cert_fingerprint(end_entity.as_ref());
        if actual.eq_ignore_ascii_case(&self.expected_fp) {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(TlsError::General(format!(
                "QUIC server fingerprint mismatch: expected {}, got {actual}",
                self.expected_fp
            )))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        verify_tls12_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        verify_tls13_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

#[allow(dead_code)]
pub fn build_server_config(
    cert_der: Vec<u8>,
    key_der: Vec<u8>,
    auth_file: PathBuf,
) -> Result<quinn::ServerConfig, String> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let verifier = Arc::new(FingerprintClientVerifier {
        auth_file,
        provider: Arc::clone(&provider),
    });
    let mut tls = rustls::ServerConfig::builder_with_provider(provider)
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(|e| format!("TLS13 server builder: {e}"))?
        .with_client_cert_verifier(verifier)
        .with_single_cert(
            vec![CertificateDer::from(cert_der)],
            PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(key_der)),
        )
        .map_err(|e| format!("TLS server cert: {e}"))?;
    tls.alpn_protocols = vec![ALPN.to_vec()];

    let quic_crypto = quinn::crypto::rustls::QuicServerConfig::try_from(tls)
        .map_err(|e| format!("QuicServerConfig: {e}"))?;
    let mut cfg = quinn::ServerConfig::with_crypto(Arc::new(quic_crypto));
    let mut transport = quinn::TransportConfig::default();
    transport.keep_alive_interval(Some(std::time::Duration::from_secs(10)));
    transport.max_idle_timeout(Some(
        std::time::Duration::from_secs(45)
            .try_into()
            .expect("valid idle timeout"),
    ));
    // Cap PMTUD upper bound to 1280 so server->client Kitty media bursts never
    // fragment or black-hole inside WireGuard (1420 MTU) or cellular tunnels.
    let mut mtu_cfg = quinn::MtuDiscoveryConfig::default();
    mtu_cfg.upper_bound(1280);
    transport.mtu_discovery_config(Some(mtu_cfg));
    cfg.transport_config(Arc::new(transport));
    Ok(cfg)
}

#[allow(dead_code)]
pub fn build_client_config(
    client_cert_der: Vec<u8>,
    client_key_der: Vec<u8>,
    expected_server_fp: String,
) -> Result<quinn::ClientConfig, String> {
    build_client_config_with_mtu(client_cert_der, client_key_der, expected_server_fp, None)
}

#[allow(dead_code)]
pub fn build_client_config_with_mtu(
    client_cert_der: Vec<u8>,
    client_key_der: Vec<u8>,
    expected_server_fp: String,
    fixed_mtu: Option<u16>,
) -> Result<quinn::ClientConfig, String> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let verifier = Arc::new(PinnedServerVerifier {
        expected_fp: expected_server_fp,
        provider: Arc::clone(&provider),
    });
    let mut tls = rustls::ClientConfig::builder_with_provider(provider)
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(|e| format!("TLS13 client builder: {e}"))?
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_client_auth_cert(
            vec![CertificateDer::from(client_cert_der)],
            PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(client_key_der)),
        )
        .map_err(|e| format!("TLS client auth cert: {e}"))?;
    tls.alpn_protocols = vec![ALPN.to_vec()];

    let quic_crypto = quinn::crypto::rustls::QuicClientConfig::try_from(tls)
        .map_err(|e| format!("QuicClientConfig: {e}"))?;
    let mut cfg = quinn::ClientConfig::new(Arc::new(quic_crypto));
    let mut transport = quinn::TransportConfig::default();
    transport.keep_alive_interval(Some(std::time::Duration::from_secs(10)));
    transport.max_idle_timeout(Some(
        std::time::Duration::from_secs(45)
            .try_into()
            .expect("valid idle timeout"),
    ));
    if let Some(mtu) = fixed_mtu {
        transport.initial_mtu(mtu.max(1200));
        transport.mtu_discovery_config(None);
    }
    cfg.transport_config(Arc::new(transport));
    Ok(cfg)
}
