#!/usr/bin/env bash
# 2.99.49 (problems.md #97): اختبار صورة «نفق جوجل» (server/cloudrun) زي ما Cloud Run هيشغّلها، من غير جوجل:
#  1) docker build لنفس Dockerfile.
#  2) نسخة بـ ALLOW_LOCAL=1: عميل Xray (نفس نسخة التطبيق، $1) ← VLESS · WebSocket ← الحاوية ← ملف 5 ميجا محلي، والـ sha256 لازم يطابق.
#  3) نسخة عادية: الوصول لعنوان داخلي (زي خادم بيانات جوجل) لازم يترفض.
#  4) مسار غلط لازم يترفض.
set -euo pipefail
XRAY=${1:?xray client}
W=$(mktemp -d)
UUID=$(cat /proc/sys/kernel/random/uuid)
WSP=/e2e$RANDOM
cleanup() { docker rm -f gtun-a gtun-b >/dev/null 2>&1 || true; kill $(jobs -p) 2>/dev/null || true; }
dump() {
  echo "── سجل الحاوية (a) ──"; docker logs gtun-a 2>&1 | tail -20 || true
  echo "── سجل الحاوية (b) ──"; docker logs gtun-b 2>&1 | tail -10 || true
  for f in "$W"/c*.log; do echo "── $(basename "$f") ──"; tail -20 "$f"; done
  docker ps -a | head
}
trap 'rc=$?; [ $rc -ne 0 ] && dump; cleanup' EXIT
waitport() { for _ in $(seq 1 40); do (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null && return 0; sleep 0.5; done; echo "✗ المنفذ $1 مافتحش"; return 1; }

docker build -q -t gtun "$(dirname "$0")/../../server/cloudrun" >/dev/null
echo "✓ الصورة اتبنت"

head -c 5000000 /dev/urandom > "$W/blob"
( cd "$W" && python3 -m http.server 18090 --bind 127.0.0.1 >/dev/null 2>&1 ) &
docker run -d --name gtun-a --network host -e PORT=18080 -e UUID="$UUID" -e WSPATH="$WSP" -e ALLOW_LOCAL=1 gtun >/dev/null
docker run -d --name gtun-b --network host -e PORT=18082 -e UUID="$UUID" -e WSPATH="$WSP" gtun >/dev/null

client() {  # $1 منفذ الحاوية، $2 منفذ socks، $3 المسار
  cat > "$W/c$2.json" <<JSON
{"log":{"loglevel":"warning"},
 "inbounds":[{"listen":"127.0.0.1","port":$2,"protocol":"socks","settings":{"udp":false}}],
 "outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":$1,"users":[{"id":"$UUID","encryption":"none"}]}]},
   "streamSettings":{"network":"ws","wsSettings":{"path":"$3","host":"gw.example.run.app"}}}]}
JSON
  "$XRAY" run -c "$W/c$2.json" > "$W/c$2.log" 2>&1 &
}
waitport 18090; waitport 18080; waitport 18082
client 18080 18081 "$WSP"
client 18082 18083 "$WSP"
client 18080 18084 "/wrong"
waitport 18081; waitport 18083; waitport 18084

t0=$(date +%s.%N)
curl -fsS --max-time 60 --socks5-hostname 127.0.0.1:18081 http://127.0.0.1:18090/blob -o "$W/got"
t1=$(date +%s.%N)
[ "$(sha256sum < "$W/blob")" = "$(sha256sum < "$W/got")" ] || { echo "✗ الملف وصل غلط"; exit 1; }
echo "✓ تنزيل 5 ميجا عبر VLESS · WebSocket سليم ($(python3 -c "print(f'{40/($t1-$t0):.0f}')") Mbps على نفس الجهاز)"

if curl -fsS --max-time 15 --socks5-hostname 127.0.0.1:18083 http://127.0.0.1:18090/blob -o /dev/null 2>/dev/null; then
  echo "✗ العناوين الداخلية مش ممنوعة"; docker logs gtun-b; exit 1; fi
echo "✓ العناوين الداخلية (خادم بيانات جوجل) ممنوعة"

if curl -fsS --max-time 15 --socks5-hostname 127.0.0.1:18084 http://127.0.0.1:18090/blob -o /dev/null 2>/dev/null; then
  echo "✗ مسار غلط اتقبل"; exit 1; fi
echo "✓ المسار الغلط اترفض"
