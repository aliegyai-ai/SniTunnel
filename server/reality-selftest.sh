#!/usr/bin/env bash
# 2.99.23 (problems.md #74): السيرفر بيجرّب Reality على نفسه بكل اسم (SNI) متركّب — من غير ما الاتصال يعدّي على شبكة الموبايل.
# لو الاسم نجح هنا وفشل على داتا فودافون ← فودافون هو اللي بيقفله، مش السيرفر.
# فحص بس: مابيغيّرش أي إعداد ولا بيعيد تشغيل أي خدمة.
#
# تشغيل:  bash reality-selftest.sh
set -uo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }
DIR=/usr/local/etc/xray-reality
[ -f "$DIR/state.env" ] && [ -f "$DIR/config.json" ] || { echo "❌ Reality مش متركّب (setup-reality.sh)"; exit 1; }
# shellcheck disable=SC1090
. "$DIR/state.env"
XRAY=$(command -v xray) || { echo "❌ Xray مش متسطّب"; exit 1; }
PORT=40777
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT

# كل الأسماء من الإعداد (كل inbound وأسماؤه)
NAMES=$(python3 - "$DIR/config.json" <<'PY'
import json, sys
c = json.load(open(sys.argv[1]))
for ib in c.get("inbounds", []):
    rs = ib.get("streamSettings", {}).get("realitySettings", {})
    for n in rs.get("serverNames", []):
        print(n)
PY
)

echo "تجربة Reality من السيرفر نفسه (127.0.0.1:443 ← nginx ← Reality) — بيطلع عبر WARP لو متركّب:"
for n in $NAMES; do
  python3 - "$T/c.json" "$PORT" "$n" "$UUID" "$PUB" "$SID" <<'PY'
import json, sys
path, port, sni, uuid, pub, sid = sys.argv[1], int(sys.argv[2]), *sys.argv[3:]
json.dump({"log": {"loglevel": "warning"},
           "inbounds": [{"listen": "127.0.0.1", "port": port, "protocol": "socks"}],
           "outbounds": [{"protocol": "vless", "settings": {"vnext": [{"address": "127.0.0.1", "port": 443,
               "users": [{"id": uuid, "flow": "xtls-rprx-vision", "encryption": "none"}]}]},
               "streamSettings": {"network": "tcp", "security": "reality", "realitySettings": {
                   "serverName": sni, "fingerprint": "chrome", "publicKey": pub, "shortId": sid}}}]},
          open(path, "w"))
PY
  $XRAY run -c "$T/c.json" >"$T/log" 2>&1 & XP=$!
  sleep 1
  R=$(curl -fsS --max-time 10 --socks5-hostname 127.0.0.1:$PORT https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null | grep -E '^warp=' || true)
  kill $XP 2>/dev/null; wait $XP 2>/dev/null
  if [ -n "$R" ]; then echo "  ✓ $n ($R)"; else echo "  ✗ $n — $(grep -iE 'fail|error|reject' "$T/log" | tail -1 | cut -c1-120)"; fi
done
grep -cE "127\.0\.0\.1:10(4[4-5][0-9]);" /etc/nginx/snitunnel-stream.conf 2>/dev/null | sed 's/^/أسطر nginx لـ Reality: /'
