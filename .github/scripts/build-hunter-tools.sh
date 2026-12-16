#!/bin/sh
# أدوات الصيّاد (2.71) — من المصدر الرسمي لكل أداة، بنسخ مثبّتة:
#   (2.78: dnsx وCloudflareSpeedTest اتشالوا — محرك الفحص بتاعنا native/snscan بيعمل شغلهم، وبيتبني في build.yml)
#   iperf3 (esnet, BSD)                      → jniLibs/arm64-v8a/libiperf3.so (على الموبايل؛ السيرفر بياخده من apt)
#   RealiTLScanner (XTLS, MPL-2.0)           → assets/rts/rts-amd64.gz        (بيترفع للسيرفر لما تدوس «ثبّت»)
# Xray TLS ping مش محتاج بناء: جوه libxray.so أصلاً.
# كل أداة لوحدها: لو واحدة فشلت التانية بتكمّل، والتطبيق بيشتغل من غير اللي فشلت.
# الاستخدام: sh build-hunter-tools.sh <app/src/main>
set -u
OUT="$1"
NDK_BIN="$ANDROID_NDK_LATEST_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC_A64="$NDK_BIN/aarch64-linux-android24-clang"
LIB="$OUT/jniLibs/arm64-v8a"
mkdir -p "$LIB" "$OUT/assets/rts"
W=/tmp/hunter-tools; rm -rf "$W"; mkdir -p "$W"
fail=0

echo "== iperf3 3.22.1"
if git clone -q --depth 1 --branch 3.22.1 https://github.com/esnet/iperf "$W/iperf" &&
   ( cd "$W/iperf" &&
     ./configure -q --host=aarch64-linux-android --disable-shared --enable-static --without-openssl \
       CC="$CC_A64" AR="$NDK_BIN/llvm-ar" RANLIB="$NDK_BIN/llvm-ranlib" STRIP="$NDK_BIN/llvm-strip" \
       CFLAGS="-O2 -fPIE" LDFLAGS="-pie" >/dev/null &&
     make -j"$(nproc)" >/dev/null 2>"$W/iperf.err" ) &&
   file "$W/iperf/src/iperf3" | grep -q "ELF 64-bit.*aarch64"; then
  "$NDK_BIN/llvm-strip" -o "$LIB/libiperf3.so" "$W/iperf/src/iperf3"
  cp "$W/iperf/LICENSE" "$OUT/assets/LICENSE-iperf3.txt"
  bad=$("$NDK_BIN/llvm-readelf" -d "$LIB/libiperf3.so" | grep NEEDED | grep -v -E 'libc\.so|libm\.so|libdl\.so|liblog\.so' || true)
  if [ -n "$bad" ]; then echo "::warning::iperf3 محتاج مكتبات مش موجودة: $bad"; rm -f "$LIB/libiperf3.so"; fail=1; else ls -la "$LIB/libiperf3.so"; fi
else echo "::warning::iperf3 ماتبناش"; tail -20 "$W/iperf.err" 2>/dev/null; rm -f "$LIB/libiperf3.so"; fail=1; fi

echo "== RealiTLScanner v0.2.3 (linux/amd64 للسيرفر)"
if git clone -q --depth 1 --branch v0.2.3 https://github.com/XTLS/RealiTLScanner "$W/rts" &&
   ( cd "$W/rts" && GOOS=linux GOARCH=amd64 CGO_ENABLED=0 GOTOOLCHAIN=auto go build -trimpath -ldflags "-s -w -buildid=" -o "$W/rts-amd64" . ); then
  gzip -9 -n -c "$W/rts-amd64" > "$OUT/assets/rts/rts-amd64.gz"
  sha256sum "$W/rts-amd64" | cut -d' ' -f1 > "$OUT/assets/rts/rts-amd64.sha256"
  cp "$W/rts/LICENSE" "$OUT/assets/rts/LICENSE-MPL-2.0.txt"
  ls -la "$OUT/assets/rts/"
else echo "::warning::RealiTLScanner ماتبناش"; rm -rf "$OUT/assets/rts"; fail=1; fi

rm -rf "$W"
exit $fail
