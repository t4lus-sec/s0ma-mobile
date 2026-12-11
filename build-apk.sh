#!/usr/bin/env bash
set -euo pipefail

# Build a signed, 16KB-page-aligned Android APK (`s0ma-mobile.apk`) embedding
# the pure-Rust QUIC (`s0ma-quic/1`) + BoringTun WireGuard native core (`arm64-v8a`).

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUST_DIR="$ROOT/rust"
APP_MAIN="$ROOT/android/app/src/main"
BUILD_DIR="$ROOT/build"
OUT_APK="${S0MA_OUT_APK:-$ROOT/s0ma-mobile.apk}"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$(ls -d "$SDK_ROOT"/build-tools/* 2>/dev/null | sort -V | tail -n 1 || true)}"
PLATFORM_JAR="${ANDROID_PLATFORM_JAR:-$(ls "$SDK_ROOT"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)}"
NDK_DIR="${ANDROID_NDK_HOME:-$(ls -d "$SDK_ROOT"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)}"

if [[ -z "$PLATFORM_JAR" || ! -f "$PLATFORM_JAR" || -z "$BUILD_TOOLS" || ! -x "$BUILD_TOOLS/aapt2" || -z "$NDK_DIR" ]]; then
  echo "Missing Android SDK/NDK in $SDK_ROOT (need platforms/android-35, build-tools, ndk)." >&2
  exit 1
fi

export PATH="$HOME/.cargo/bin:$PATH"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android26-clang"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
export CC_aarch64_linux_android="$TOOLCHAIN/aarch64-linux-android26-clang"
export AR_aarch64_linux_android="$TOOLCHAIN/llvm-ar"
export RANLIB_aarch64_linux_android="$TOOLCHAIN/llvm-ranlib"

echo "[1/6] Cross-compiling Rust native core (libs0ma_mobile.so for arm64-v8a)…"
cargo build --release --manifest-path "$RUST_DIR/Cargo.toml" --target aarch64-linux-android
SO_PATH="$RUST_DIR/target/aarch64-linux-android/release/libs0ma_mobile.so"

echo "[2/6] Staging icon & resources…"
mkdir -p "$APP_MAIN/res/mipmap-xxxhdpi"
cp "$ROOT/assets/s0ma-icon.png" "$APP_MAIN/res/mipmap-xxxhdpi/ic_launcher.png"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res_flat" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/apk_stage/lib/arm64-v8a"

"$BUILD_TOOLS/aapt2" compile --dir "$APP_MAIN/res" -o "$BUILD_DIR/res_flat/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -I "$PLATFORM_JAR" \
  --manifest "$APP_MAIN/AndroidManifest.xml" \
  -A "$APP_MAIN/assets" \
  --java "$BUILD_DIR/gen" \
  -o "$BUILD_DIR/unaligned.apk" \
  "$BUILD_DIR/res_flat/res.zip"

echo "[3/6] Compiling Android Java sources…"
javac -source 17 -target 17 \
  -classpath "$PLATFORM_JAR" \
  -d "$BUILD_DIR/classes" \
  "$BUILD_DIR/gen/com/s0ma/mobile/R.java" \
  "$APP_MAIN/java/com/s0ma/mobile/NativeBridge.java" \
  "$APP_MAIN/java/com/s0ma/mobile/MainActivity.java"

echo "[4/6] Converting bytecode to DEX…"
CLASS_FILES=()
while IFS= read -r -d '' f; do
  CLASS_FILES+=("$f")
done < <(find "$BUILD_DIR/classes" -name '*.class' -print0)

"$BUILD_TOOLS/d8" \
  --min-api 26 \
  --lib "$PLATFORM_JAR" \
  --output "$BUILD_DIR/dex" \
  "${CLASS_FILES[@]}"

echo "[5/6] Packaging DEX + arm64-v8a native .so & 16KB zipaligning…"
cp "$BUILD_DIR/dex/classes.dex" "$BUILD_DIR/apk_stage/classes.dex"
cp "$SO_PATH" "$BUILD_DIR/apk_stage/lib/arm64-v8a/libs0ma_mobile.so"
(
  cd "$BUILD_DIR/apk_stage"
  zip -q -u "$BUILD_DIR/unaligned.apk" classes.dex
  zip -q -0 -u "$BUILD_DIR/unaligned.apk" lib/arm64-v8a/libs0ma_mobile.so
)

"$BUILD_TOOLS/zipalign" -f -P 16 4 "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/aligned.apk"

echo "[6/6] Signing APK…"
KEYSTORE="${S0MA_KEYSTORE_PATH:-$HOME/.config/s0ma/s0ma-mobile.jks}"
KEY_ALIAS="${S0MA_KEY_ALIAS:-s0ma-mobile}"
STORE_PASS="${S0MA_KEYSTORE_PASS:-s0ma-mobile-local}"
KEY_PASS="${S0MA_KEY_PASS:-$STORE_PASS}"

if [[ ! -f "$KEYSTORE" ]]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  chmod 700 "$(dirname "$KEYSTORE")"
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass "$STORE_PASS" \
    -keypass "$KEY_PASS" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=s0ma-mobile, O=s0ma, C=US" >/dev/null 2>&1
  chmod 600 "$KEYSTORE"
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_APK"
ls -lh "$OUT_APK"
echo "[done] APK built at: $OUT_APK"
