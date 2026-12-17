#!/bin/sh
# بيبني Nmap لأندرويد arm64 من المصدر الرسمي (github.com/nmap/nmap، نسخة مثبّتة) ومعاه OpenSSL ثابتة.
# الناتج: jniLibs/arm64-v8a/libnmap.so + ملفات البيانات اللي التطبيق محتاجها في assets/nmap/.
# لو البناء فشل، التطبيق بيشتغل عادي من غير Nmap (بيرجع للفحص الداخلي).
set -eu
OUT_APP="$1"                       # مجلد app/src/main
NMAP_TAG=v7.992
API=24
NDK="$ANDROID_NDK_LATEST_HOME"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
export PATH="$TC/bin:$PATH"
W="${RUNNER_TEMP:-/tmp}/nmapb"; rm -rf "$W"; mkdir -p "$W"; cd "$W"

# 2.96 (تصغير الحجم): من غير OpenSSL ولا Lua — التطبيق بيستخدم Nmap لفحص اتصال TCP (-sT) بس؛ قراية الشهادة
# (كانت سكربت ssl-cert) بقت بـ TLS بتاع أندرويد (NmapRunner.certIssuer). كده البرنامج أصغر والبناء أسرع.
echo "== Nmap $NMAP_TAG"
git clone -q --depth 1 --branch "$NMAP_TAG" https://github.com/nmap/nmap nmap
cd nmap
export CC="aarch64-linux-android$API-clang" CXX="aarch64-linux-android$API-clang++"
export AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip
export ac_cv_linux_vers=2
# Bionic: ماكرو IN6_IS_ADDR_UNSPECIFIED محتاج in6_addr حقيقي، فبنعمل cast.
sed -i 's|IN6_IS_ADDR_UNSPECIFIED(&entry->route_gw.addr_ip6)|IN6_IS_ADDR_UNSPECIFIED((const struct in6_addr *)\&entry->route_gw.addr_ip6)|' libdnet-stripped/src/route-linux.c
grep -n "IN6_IS_ADDR_UNSPECIFIED" libdnet-stripped/src/route-linux.c
./configure --host=aarch64-linux-android --build=x86_64-linux-gnu \
  --without-openssl --with-libpcap=included --with-libpcre=included --without-liblua \
  --with-libz=included --with-libdnet=included --without-libssh2 --disable-shared --enable-static \
  --without-zenmap --without-ndiff --without-nping --without-ncat --without-nmap-update \
  LDFLAGS="-static-libstdc++" >/dev/null
make -j"$(nproc)" nmap
llvm-strip nmap
file nmap || true
ls -la nmap
# لازم مايحتاجش مكتبات مش موجودة على أندرويد (زي libc++_shared)
llvm-readelf -d nmap | grep NEEDED || true
if llvm-readelf -d nmap | grep NEEDED | grep -qv -E 'lib(c|m|dl|log|z)\.so'; then echo "::error::nmap محتاج مكتبة مش موجودة على أندرويد"; exit 1; fi

mkdir -p "$OUT_APP/jniLibs/arm64-v8a"
cp nmap "$OUT_APP/jniLibs/arm64-v8a/libnmap.so"
D="$OUT_APP/assets/nmap"; rm -rf "$D"; mkdir -p "$D"
# من غير nmap-service-probes (للـ -sV بس) ولا سكربتات NSE (2.96: البرنامج مبني من غير Lua)
cp nmap-services nmap-protocols "$D/"
echo "$NMAP_TAG" > "$D/VERSION"
du -sh "$D" "$OUT_APP/jniLibs/arm64-v8a/libnmap.so"
