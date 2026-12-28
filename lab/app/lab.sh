#!/bin/bash
# معمل التطبيق من غير موبايل ولا Android SDK (lab/app/README.md). لينكس x86-64 + JDK 17 أو أحدث.
#   LAB_OUT  = مكان الملفات الناتجة (الافتراضي lab/app/out، برّه git)
#   LAB_REPO = نسخة تانية من الريبو تتجرّب بنفس المعمل (مقارنة قديم بجديد). خلّي لها LAB_OUT لوحدها
set -euo pipefail
H=$(cd "$(dirname "$0")" && pwd); REPO=$(cd "${LAB_REPO:-$H/../..}" && pwd); OUT=${LAB_OUT:-$H/out}; mkdir -p "$OUT"; OUT=$(cd "$OUT" && pwd)
D=$OUT/deps; B=$OUT/bin; A=$REPO/app/src/main/java/com/redteam/snitunnel; T=$REPO/app/src/test/java; export LAB_OUT=$OUT LAB_BIN=$B LAB_REPO=$REPO
say() { echo "── $*"; }
jars() { ls "$1"/*.jar | tr '\n' ':'; }
quiet() { unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; }
J=(java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8)
# kc <classpath> <مجلد الناتج> <ملفات وخيارات...>
kc() { local cp=$1 o=$2; shift 2; mkdir -p "$o"; "${J[@]}" -Xmx2500m -cp "$(jars "$D/kotlin")" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -jvm-target 17 -module-name main -cp "$cp" -d "$o" "$@"; }
jstub() { local o=$OUT/stubs/$1; [ -d "$o" ] || { mkdir -p "$o"; find "$H/stubs/$1" -name '*.java' | xargs javac -nowarn -d "$o" -cp "$(jars "$D/core")$(jars "$D/robo")" 2>&1 | grep -v "^Note\|^Picked" >&2 || true; }; echo "$o"; }
need() { [ -e "$1" ] || { echo "ناقص: شغّل الأول  bash lab/app/lab.sh $2" >&2; exit 1; }; }

setup() {   # المكتبات: مرة واحدة
  for x in core kotlin robo; do [ -d "$D/$x" ] && continue; say "مكتبات $x"; mkdir -p "$D/.$x"; cp "$H/deps/$x.xml" "$D/.$x/pom.xml"
    mvn -q -f "$D/.$x/pom.xml" org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies -DoutputDirectory="$D/$x.part"; mv "$D/$x.part" "$D/$x"; done
  # من مرآة جوجل (زي settings.gradle): Maven Central ساعات بيرد 404 على ملف موجود. واللي نزل مايتنزّلش تاني
  for x in compose-check compose-draw; do [ -d "$D/$x" ] && continue; say "مكتبات $x"; mkdir -p "$D/$x.part"; sed "s#.*/\(.*\)#$D/$x.part/\1 https://maven-central.storage-download.googleapis.com/maven2/&#" "$H/deps/$x.txt" \
    | xargs -P 4 -n 2 sh -c '[ -s "$0" ] || { curl -fsS --retry 5 --retry-all-errors --retry-delay 1 -o "$0.t" "$1" && mv "$0.t" "$0"; } || { echo "مانزلش: $1" >&2; exit 1; }'; mv "$D/$x.part" "$D/$x"; done
  say "جاهز"; }

engines() {   # المحرّكات الحقيقية لينكس، من نفس مصدر ونفس باتشات build.yml. محتاج go وcargo وgcc وmake
  mkdir -p "$B" "$OUT/src"
  if [ ! -x "$B/xray" ]; then say "Xray"; [ -d "$OUT/src/xray" ] || git -c advice.detachedHead=false clone -q --depth 1 --branch "$(grep -oP -m1 'branch \Kv\S+(?= https://github.com/XTLS/Xray-core)' "$REPO/.github/workflows/build.yml")" https://github.com/XTLS/Xray-core "$OUT/src/xray"
    (cd "$OUT/src/xray" && GITHUB_WORKSPACE=$REPO sh "$REPO/.github/scripts/patch-xray-quic.sh" && CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -checklinkname=0" -o "$B/xray" ./main); fi
  say "keeper وsnscan وأدوات الشبكة"
  (cd "$REPO/native/keeper" && CGO_ENABLED=0 go build -o "$B/keeper" .)
  (cd "$REPO/.github/scripts/voda_lab" && CGO_ENABLED=0 go build -o "$B/lab" .)
  (cd "$H/../parallel-download/meter" && CGO_ENABLED=0 go build -o "$B/tool.bin" .); (cd "$H/../parallel-download/site" && CGO_ENABLED=0 go build -o "$B/site" .)
  (cd "$H/numbers/edge" && CGO_ENABLED=0 go build -o "$B/edge" .)
  CARGO_TARGET_DIR=$OUT/cargo cargo build -q --locked --release --manifest-path "$REPO/native/snscan/Cargo.toml"; cp "$OUT/cargo/release/snscan" "$B/snscan"
  if [ ! -x "$B/hev" ]; then say "hev"; [ -d "$OUT/src/hev" ] || { git -c advice.detachedHead=false clone -q --depth 1 --branch "$(grep -oP -m1 'branch \K\S+(?= --recurse-submodules --shallow-submodules https://github.com/heiher/hev-socks5-tunnel)' "$REPO/.github/workflows/build.yml")" --recurse-submodules --shallow-submodules https://github.com/heiher/hev-socks5-tunnel "$OUT/src/hev"
      for p in "$REPO"/native/hev/*.patch; do git -C "$OUT/src/hev" apply "$p"; done; }
    make -C "$OUT/src/hev" -j"$(nproc)" > "$OUT/hev.log" 2>&1 || { tail -30 "$OUT/hev.log"; exit 1; }; cp "$OUT/src/hev/bin/hev-socks5-tunnel" "$B/hev"; fi
  gcc -shared -fPIC -O2 -o "$B/v4.so" "$H/../upload-pacer/v4.c" -ldl
  say "جاهز"; }

core() {   # كود التطبيق كله ما عدا الشاشات وخدمة الـ VPN
  need "$D/robo" setup; rm -rf "$OUT/core"; local s; mapfile -t s < <(find "$A" -name '*.kt' | grep -vE '/snitunnel/(ui|quick)/|/snitunnel/(MainActivity|FullReport|BackupManager|LogPanel|SniApp)\.kt$|/vpn/SshVpnService\.kt$')
  kc "$(jars "$D/core")$D/kotlin/kotlin-stdlib-2.0.21.jar" "$OUT/core.part" "${s[@]}" "$H"/stubs/core/*.kt; mv "$OUT/core.part" "$OUT/core"; }
fresh() { [ -d "$OUT/core" ] && [ -z "$(find "$A" "$H/stubs/core" -name '*.kt' -newer "$OUT/core" -print -quit)" ] || { say "ترجمة كود التطبيق"; core; }; }
LIBS() { echo "$OUT/core:$(jars "$D/core")$D/kotlin/kotlin-stdlib-2.0.21.jar"; }

unit() {   # اختبارات الوحدة: الكل، أو كلاسات بأسمائها
  fresh; local ju=$D/robo/junit-4.13.2.jar:$D/robo/hamcrest-core-1.3.jar all l; mapfile -t all < <(find "$T" -name '*.kt')
  rm -rf "$OUT/unit" "$OUT/unit.log"; kc "$(LIBS):$ju" "$OUT/unit" -Xfriend-paths="$OUT/core" "${all[@]}"; l=$(jstub logq); mkdir -p "$OUT/unit.log"
  (cd "$T" && find . -name '*Test.kt' | sed 's#^\./##; s#\.kt$##; s#/#.#g') | { [ $# = 0 ] && cat || grep -E "\.($(IFS='|'; echo "$*"))$"; } \
    | (cd "$REPO/app" && xargs -P 3 -I{} sh -c '"$@" org.junit.runner.JUnitCore {} > "'"$OUT"'/unit.log/{}" 2>&1 && echo "✔ {} $(grep -o "([0-9]* test.*" "'"$OUT"'/unit.log/{}")" || { echo "✖ {}"; grep -E "^[0-9]+\) |AssertionError|Exception" "'"$OUT"'/unit.log/{}" | head -6; false; }' _ "${J[@]}" -cp "$l:$OUT/unit:$(LIBS):$ju"); }

ui() {   # الشاشات والخدمة كمان: فحص أنواع على Compose بتاع سطح المكتب
  fresh; rm -rf "$OUT/ui"; local s x; mapfile -t s < <(find "$A/ui" "$A/quick" -name '*.kt'; for x in MainActivity FullReport BackupManager LogPanel SniApp vpn/SshVpnService; do [ -f "$A/$x.kt" ] && echo "$A/$x.kt"; done)
  if kc "$OUT/core:$(jars "$D/compose-check")$(LIBS)" "$OUT/ui" -Xfriend-paths="$OUT/core" -Xplugin="$D/kotlin/kotlin-compose-compiler-plugin-embeddable-2.0.21.jar" "$H"/stubs/ui/*.kt "${s[@]}" > "$OUT/ui.log" 2>&1; then echo "✔ الشاشات والخدمة: مفيش أخطاء"
  else grep "error:" "$OUT/ui.log" | sed 's#.*/snitunnel/##' | sort -u | head -40; exit 1; fi; }

shots() {   # صور القطع الحقيقية من الشاشات ← out/shots/<الاسم>/png. الأسماء: Home Ways Hunt Num Addr Tools Share Speed
  # الرسم بـ Compose 1.5.12: نسخة 1.6 محتاجة مكتبة على مخزن جوجل بس. فالثيم من غير ألوانه السبعة الجديدة، وSegmentedTabs وago بيتقصّوا من مكانهم
  fresh; local cp o=$OUT/shots U=$A/ui f x; cp=$OUT/core:$(jars "$D/compose-draw")$(LIBS); mkdir -p "$o/gen"; rm -rf "$o/cls"
  sed -E '/^ *(surfaceBright|surfaceDim|surfaceContainer[A-Za-z]*) = /d' "$U/theme/Theme.kt" > "$o/gen/Theme.kt"
  { echo "package com.redteam.snitunnel.ui.screens"; for x in foundation foundation.layout foundation.shape material3 runtime ui ui.draw ui.graphics ui.text.font ui.text.style ui.unit; do echo "import androidx.compose.$x.*"; done; echo "import com.redteam.snitunnel.ui.theme.*"
    awk '/^fun ago\(/,/^}/' "$U/screens/TriedMethodsScreen.kt"; echo "@Composable"; awk '/^fun SegmentedTabs\(/,/^}/' "$U/screens/MethodSheet.kt"; } > "$o/gen/Cut.kt"
  mapfile -t f < <(ls "$U"/components/*.kt | grep -v "NetAware\|QrCode")
  kc "$cp" "$o/cls" -Xfriend-paths="$OUT/core" -Xplugin="$D/kotlin/kotlin-compose-compiler-plugin-embeddable-2.0.21.jar" "$H"/stubs/ui/*.kt "$H"/stubs/draw/*.kt "$o"/gen/*.kt "${f[@]}" "$H"/shots/*.kt
  for x in "${@:-Ways}"; do mkdir -p "$o/$x/png"; (cd "$o/$x" && timeout 90 "${J[@]}" -Djava.awt.headless=true -Dskiko.renderApi=SOFTWARE -cp "$o/cls:$(jstub android):$cp" "shots.$x"); done; ls "$o"/*/png/*.png; }

robo() {   # robo <اسم> <كلاس> <تجارب أو ""> <خيارات java...> : خدمات أندرويد الحقيقية على أندرويد 14 (Robolectric)
  local o=$OUT/$1 c=$2 m=$3 p; shift 3; mkdir -p "$D/sdk" "$OUT/tmp"; [ -f "$D/sdk/android-all-14-robolectric-10818077.jar" ] || cp "$D/core/android-all-14-robolectric-10818077.jar" "$D/sdk/"
  timeout 170 "${WRAP[@]}" "${J[@]}" -Xmx1500m -Djava.io.tmpdir="$OUT/tmp" -Drobolectric.offline=true -Drobolectric.dependency.dir="$D/sdk" -Drobolectric.usePreinstrumentedJars=false \
    $(for p in lang util lang.reflect io net security text; do echo "--add-opens java.base/java.$p=ALL-UNNAMED"; done) --add-opens java.base/jdk.internal.access=ALL-UNNAMED "$@" -cp "$o:$(RL)" One "$c" "$m" 2>&1 | grep -v "^\s*at org.junit\|^\s*at java\.\|^\s*at jdk\.\|^\s*at org.robolectric"; }
RL() { echo "$OUT/core:$(ls "$D"/core/*.jar | grep -v android-all | tr '\n' ':')$D/kotlin/kotlin-stdlib-2.0.21.jar:$(ls "$D"/robo/*.jar | grep -v "bcprov\|kotlin" | tr '\n' ':')$(jstub atest):$D/core/android-all-14-robolectric-10818077.jar"; }

hunt() { fresh; WRAP=(env); rm -rf "$OUT/hunt"; kc "$(RL)" "$OUT/hunt" -Xfriend-paths="$OUT/core" "$H/tests/HuntServiceLab.kt" "$H/tests/One.kt"; robo hunt HuntServiceLab "$*"; }   # خدمة البحث وإشعارها
vpn() {   # خدمة الـ VPN الحقيقية بمحرّك Xray حقيقي: قطع ووصل بسرعة. من غير شبكة خالص
  need "$B/xray" engines; fresh; rm -rf "$OUT/vpn"; mkdir -p "$OUT/vpnlib"; cp -u "$B/xray" "$OUT/vpnlib/libxray.so"
  kc "$(RL)" "$OUT/vpn" -Xfriend-paths="$OUT/core" "$H"/stubs/service/*.kt "$A/vpn/SshVpnService.kt" "$H/tests/VpnServiceLab.kt" "$H/tests/One.kt"
  WRAP=(unshare -n -- sh -c 'ip link set lo up; exec "$@"' _); robo vpn VpnServiceLab "$*" -Dlab.lib="$OUT/vpnlib"; }
port() {   # منفذ محلي واحد = محرّك واحد
  need "$B/xray" engines; fresh; rm -rf "$OUT/port" "$OUT/portw"; mkdir -p "$OUT/portw" "$OUT/portlib"; cp -u "$B/xray" "$OUT/portlib/libxray.so"; local cp; cp=$(jstub android):$(LIBS)
  kc "$cp" "$OUT/port" -Xfriend-paths="$OUT/core" "$H/tests/PortLab.kt"; timeout 80 "${J[@]}" -cp "$OUT/port:$cp" PortLabKt "$OUT/portlib" "$OUT/portw" 2>&1 | grep -v "^\s*at "; }

labjar() {   # labjar <اسم> <ملف kt> : برنامج صغير فوق كود التطبيق ← out/<اسم>.cp
  fresh; local cp; cp=$(jstub android):$(LIBS); rm -rf "${OUT:?}/$1"; kc "$cp" "$OUT/$1" -Xfriend-paths="$OUT/core" "$2"; echo "$OUT/$1:$cp" > "$OUT/$1.cp"; }
numbers() { need "$B/edge" engines; labjar numbers "$H/numbers/Numbers.kt"; python3 "$H/numbers/run.py" "$@"; }   # مستكشف الأرقام على Cloudflare وهمي (root)
pacer() { need "$B/hev" engines; labjar pacer "$H/../upload-pacer/Pacer.kt"; labjar meter "$H/../upload-pacer/Meter.kt"; local s=$1; shift; python3 "$H/../upload-pacer/$s.py" "$@"; }   # منظّم الرفع (root)

c=${1:-help}; [ $# = 0 ] || shift
case $c in
  setup) setup;; engines) engines;; core) quiet; core;; test) quiet; unit "$@";; ui) quiet; ui;; shots) quiet; shots "$@";; hunt|vpn|port|numbers|pacer) quiet; "$c" "$@";;
  all) quiet; unit; ui; hunt; [ ! -x "$B/xray" ] || { vpn; port; };;
  *) sed -n '2,4p' "$0"; echo "الأوامر: setup · engines · test [كلاس…] · ui · shots [Home Ways Hunt Num Addr Tools Share Speed] · hunt · vpn · port · numbers … · pacer … · all";;
esac
