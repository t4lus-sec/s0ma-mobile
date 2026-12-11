# s0ma-mobile

Native Android client for `s0ma` over **QUIC (`s0ma-quic/1`, Ed25519 mutual TLS)** with an **embedded pure-Rust WireGuard (`boringtun`)** UDP tunnel.

- **Zero system VPN / zero root required:** embeds Cloudflare's open-source BoringTun (BSD-3-Clause) inside `libs0ma_mobile.so` (`arm64-v8a`, 16KB page-aligned for Android 15+).
- **Full interactive TUI:** offline Breath-themed `xterm.js` terminal with quick-jump tabs (`s0ma`, `Alt+O`, `Alt+W`, `Sh1`), sticky `Ctrl`/`Alt`, arrow/navigation bar, font zoom, and reverse Android clipboard copy.
- **Zero hardcoded hosts or secrets:** configure your workstation IP, Ed25519 mTLS pin, and `wireguard.conf` directly in the app's Settings screen.

## Install via Obtainium

1. Open **Obtainium** → **Add App**.
2. Paste this repository URL (`https://github.com/<owner>/s0ma-mobile`).
3. Tap **Add** — Obtainium automatically tracks `s0ma-mobile.apk` from GitHub Releases.

> **Tip for seamless in-place updates via GitHub Actions:** export your signing keystore once as repository secrets (`ANDROID_KEYSTORE_B64`, `ANDROID_KEY_ALIAS`, `ANDROID_KEYSTORE_PASS`, `ANDROID_KEY_PASS`) so every tagged release (`git tag vX.Y.Z && git push origin vX.Y.Z`) is signed with the same certificate.

## Pairing with your workstation

1. Open `s0ma` on your phone (Settings opens automatically on first launch).
2. Tap **Copy Bootstrap Command** and run it on your workstation over SSH:
   ```bash
   ~/s0ma/target/release/s0ma --quic-bootstrap sha256:<phone_fingerprint> <device_name>
   ```
3. Paste the JSON output (or the `sha256:...` server fingerprint) into **Server fingerprint**.
4. Enter your workstation LAN IP/hostname and QUIC UDP port (default `42420`).
5. Tap **Import `wireguard.conf` File** (or paste your WireGuard `.conf`) and choose **Auto (Direct on LAN, WireGuard off-LAN)** or **Force Embedded WireGuard**.
6. Tap **Save & Connect**.

## Building locally

Requires JDK 21, Rust (`rustup target add aarch64-linux-android`), and Android SDK/NDK (`platforms;android-35`, `build-tools;35.0.0`, `ndk;27.x`):

```bash
./build-apk.sh
```

Produces a signed, 16KB-page-aligned `s0ma-mobile.apk`.
