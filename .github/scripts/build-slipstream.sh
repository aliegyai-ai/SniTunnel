#!/usr/bin/env bash
# 2.99.44 (problems.md #94): slipstream — نفق DNS فوق QUIC (المرحلة 1: أداة «اختبار نفق DNS» بس).
#
# بيبني من المصدر (نسخة مثبّتة بالـ commit):
#   • libslipstream.so  = slipstream-client لأندرويد arm64 (بيتحط في jniLibs)
#   • slipstream-server-linux-amd64 (+ .sha256) = للخادم — بيتنشر مع الإصدار وserver/slipstream-setup.sh بينزّله
#   • slipstream-client-linux-amd64 = لاختبار CI بس (.github/scripts/slipstream_e2e.py)
#
# المصدر: النسخة المكتوبة بـ Rust (Mygod/slipstream-rust) — بتدعم أندرويد في سكربت البناء بتاعها، وOpenSSL
# بيتبني معاها (vendored) فمفيش اعتماد على مكتبات الجهاز. المستودع اتأرشف (2026-08) فالنسخة ثابتة — ده كويس هنا:
# العميل والخادم من نفس الـ commit دايماً، فمفيش مشكلة توافق.
#
# الاستخدام: build-slipstream.sh <مجلد العمل> <مجلد jniLibs/arm64-v8a> <مجلد مخرجات لينكس>
set -euo pipefail

WORK="$1"; JNI="$2"; OUT="$3"
SLIP_REPO=https://github.com/Mygod/slipstream-rust
SLIP_SHA=7de506b222c83ae97a19a618e33fe26899af1bd5
FEATS="slipstream-client/openssl-vendored,slipstream-client/picoquic-minimal-build,slipstream-server/openssl-vendored,slipstream-server/picoquic-minimal-build"

mkdir -p "$WORK" "$JNI" "$OUT"
# الكاش بيرجّع مجلدات البناء جوه src قبل الاستنساخ، فبنعمل git init جوه المجلد الموجود بدل clone
mkdir -p "$WORK/src"; cd "$WORK/src"
[ -d .git ] || { git init -q; git remote add origin "$SLIP_REPO"; }
git fetch -q --depth 1 origin "$SLIP_SHA"
git checkout -q -f "$SLIP_SHA"
[ "$(git rev-parse HEAD)" = "$SLIP_SHA" ] || { echo "!! commit مش مطابق"; exit 1; }
git submodule update --init --recursive --depth 1   # vendor/picoquic بالـ commit المثبّت في المستودع نفسه
# 2.99.46 (#94): حجم بيانات الخادم في كل رد DNS (QUIC_MTU = 900 ثابت) بقى ممكن يتغيّر بمتغيّر بيئة SLIPSTREAM_QUIC_MTU
# عشان نجرّب «ردود صغيرة» (≤ 512 بايت) على DNS فودافون. الافتراضي زي ما هو، والعميل مابيتغيّرش.
python3 - <<'PY'
p = "crates/slipstream-server/src/server.rs"
s = open(p).read()
old = "configure_quic_with_custom(quic, slipstream_server_cc_algorithm, QUIC_MTU);"
new = ("configure_quic_with_custom(quic, slipstream_server_cc_algorithm, std::env::var(\"SLIPSTREAM_QUIC_MTU\").ok()"
       ".and_then(|v| v.parse::<u32>().ok()).filter(|m| *m >= 100 && *m <= 1400).unwrap_or(QUIC_MTU));")
assert s.count(old) == 1, "QUIC_MTU line changed upstream"
open(p, "w").write(s.replace(old, new))
PY
echo "slipstream $SLIP_SHA · picoquic $(git -C vendor/picoquic rev-parse --short HEAD)"

# ── 1) لينكس amd64 جوه ubuntu:22.04 (glibc 2.35) عشان يشتغل على أي خادم 22.04 أو أحدث ──
docker run --rm -e HOME=/root -v "$WORK/src":/src -v "$WORK/cargo-linux":/root/.cargo -w /src ubuntu:22.04 bash -euc "
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq >/dev/null
  apt-get install -y -qq build-essential cmake pkg-config perl git curl ca-certificates >/dev/null
  [ -x /root/.cargo/bin/cargo ] || curl -sSf https://sh.rustup.rs | sh -s -- -y -q --profile minimal
  . /root/.cargo/env
  PICOQUIC_BUILD_DIR=/src/.pq-linux CARGO_TARGET_DIR=/src/target-linux \
    cargo build --release --locked -p slipstream-client -p slipstream-server --features '$FEATS'
  chown -R $(id -u):$(id -g) /src/target-linux /src/.pq-linux /root/.cargo
"
cp target-linux/release/slipstream-server "$OUT/slipstream-server-linux-amd64"
cp target-linux/release/slipstream-client "$OUT/slipstream-client-linux-amd64"
(cd "$OUT" && sha256sum slipstream-server-linux-amd64 > slipstream-server-linux-amd64.sha256 && cat slipstream-server-linux-amd64.sha256)
"$OUT/slipstream-server-linux-amd64" --help >/dev/null

# ── 2) أندرويد arm64 (API 24 زي باقي المحرّكات) ──
rustup target add aarch64-linux-android >/dev/null
NDK="${ANDROID_NDK_LATEST_HOME:?}"
NDK_BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export ANDROID_NDK_HOME="$NDK" ANDROID_NDK_ROOT="$NDK" ANDROID_ABI=arm64-v8a ANDROID_PLATFORM=android-24
export CC_aarch64_linux_android="$NDK_BIN/aarch64-linux-android24-clang"
export AR_aarch64_linux_android="$NDK_BIN/llvm-ar"
export RANLIB_aarch64_linux_android="$NDK_BIN/llvm-ranlib"
export RUST_ANDROID_GRADLE_CC="$CC_aarch64_linux_android" RUST_ANDROID_GRADLE_AR="$AR_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export PICOQUIC_BUILD_DIR="$WORK/src/.pq-android" CARGO_TARGET_DIR="$WORK/src/target-android"
export PATH="$NDK_BIN:$PATH"
build_android() { cargo build --release --locked -p slipstream-client --target aarch64-linux-android --features "${FEATS%%,slipstream-server*}"; }
if ! build_android; then
  # أداة NDK الخاصة بـ CMake ممكن ماتلاقيش OpenSSL برّه الـ sysroot — نديها المسارات صريحة ونعيد
  CRYPTO=$(find "$CARGO_TARGET_DIR/aarch64-linux-android/release/build" -path '*openssl-sys*' -path '*install/lib*' -name libcrypto.a 2>/dev/null | head -1 || true)
  [ -n "$CRYPTO" ] || { echo "!! OpenSSL لأندرويد مااتبناش"; find "$CARGO_TARGET_DIR" -name 'libcrypto*' 2>/dev/null | head; exit 1; }
  LIBDIR=$(dirname "$CRYPTO"); INST=$(dirname "$LIBDIR")
  echo "إعادة بمسارات OpenSSL صريحة: $LIBDIR"
  rm -rf "$PICOQUIC_BUILD_DIR"
  export OPENSSL_ROOT_DIR="$INST" OPENSSL_INCLUDE_DIR="$INST/include" \
         OPENSSL_CRYPTO_LIBRARY="$CRYPTO" OPENSSL_SSL_LIBRARY="$LIBDIR/libssl.a" OPENSSL_USE_STATIC_LIBS=TRUE
  build_android
fi
cp "$CARGO_TARGET_DIR/aarch64-linux-android/release/slipstream-client" "$JNI/libslipstream.so"
file "$JNI/libslipstream.so"
ls -la "$JNI/libslipstream.so" "$OUT"/
