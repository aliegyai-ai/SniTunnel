#!/usr/bin/env bash
# 2.99.49 (problems.md #97): اختبار صورة «نفق جوجل» (server/cloudrun) زي ما Cloud Run هيشغّلها، من غير جوجل:
#  1) docker build لنفس Dockerfile.
#  2) عميل Xray (نفس نسخة التطبيق، $1) ← VLESS · WebSocket ← الحاوية ← تنزيل 5 ميجا من الإنترنت (الحجم لازم يطابق).
#  3) الوصول لعنوان داخلي (زي خادم بيانات جوجل) لازم يترفض — Xray 26 بيمنعه لوحده، وقواعدنا احتياط فوقه.
#  4) مسار غلط لازم يترفض.
set -euo pipefail
XRAY=${1:?xray client}
W=$(mktemp -d)
UUID=$(cat /proc/sys/kernel/random/uuid)
WSP=/e2e$RANDOM
cleanup() { docker rm -f gtun-a >/dev/null 2>&1 || true; kill $(jobs -p) 2>/dev/null || true; }
dump() {
  echo "── سجل الحاوية ──"; docker logs gtun-a 2>&1 | tail -20 || true
  for f in "$W"/c*.log; do echo "── $(basename "$f") ──"; tail -20 "$f"; done
}
trap 'rc=$?; [ $rc -ne 0 ] && dump; cleanup' EXIT
waitport() { for _ in $(seq 1 40); do (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null && return 0; sleep 0.5; done; echo "✗ المنفذ $1 مافتحش"; return 1; }

docker build -q -t gtun "$(dirname "$0")/../../server/cloudrun" >/dev/null
echo "✓ الصورة اتبنت"

head -c 100000 /dev/urandom > "$W/blob"
( cd "$W" && python3 -m http.server 18090 --bind 127.0.0.1 >/dev/null 2>&1 ) &
docker run -d --name gtun-a --network host -e PORT=18080 -e UUID="$UUID" -e WSPATH="$WSP" gtun >/dev/null

client() {  # $1 منفذ socks، $2 المسار
  cat > "$W/c$1.json" <<JSON
{"log":{"loglevel":"warning"},
 "inbounds":[{"listen":"127.0.0.1","port":$1,"protocol":"socks","settings":{"udp":false}}],
 "outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":18080,"users":[{"id":"$UUID","encryption":"none"}]}]},
   "streamSettings":{"network":"ws","wsSettings":{"path":"$2","host":"gw.example.run.app"}}}]}
JSON
  "$XRAY" run -c "$W/c$1.json" > "$W/c$1.log" 2>&1 &
}
waitport 18090; waitport 18080
client 18081 "$WSP"
client 18084 "/wrong"
waitport 18081; waitport 18084

t0=$(date +%s.%N)
curl -fsS --max-time 60 --retry 2 --socks5-hostname 127.0.0.1:18081 "https://speed.cloudflare.com/__down?bytes=5000000" -o "$W/got"
t1=$(date +%s.%N)
[ "$(stat -c %s "$W/got")" = 5000000 ] || { echo "✗ التنزيل وصل ناقص ($(stat -c %s "$W/got") بايت)"; exit 1; }
echo "✓ تنزيل 5 ميجا من الإنترنت عبر VLESS · WebSocket سليم ($(python3 -c "print(f'{40/($t1-$t0):.0f}')") Mbps)"

if curl -fsS --max-time 15 --socks5-hostname 127.0.0.1:18081 http://127.0.0.1:18090/blob -o /dev/null 2>/dev/null; then
  echo "✗ العناوين الداخلية مش ممنوعة"; exit 1; fi
echo "✓ العناوين الداخلية (زي خادم بيانات جوجل) ممنوعة"

if curl -fsS --max-time 15 --socks5-hostname 127.0.0.1:18084 "https://speed.cloudflare.com/__down?bytes=1000" -o /dev/null 2>/dev/null; then
  echo "✗ مسار غلط اتقبل"; exit 1; fi
echo "✓ المسار الغلط اترفض"
