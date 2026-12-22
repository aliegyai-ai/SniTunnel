#!/bin/sh
# بيكتب إعداد Xray من متغيرات البيئة (Cloud Run): UUID وWSPATH، وPORT اللي Cloud Run بيحدده.
# مفيش ولا مفتاح في الصورة نفسها — deploy.sh بيعمل UUID ومسار عشوائي ويحطهم في الخدمة.
set -eu
: "${UUID:?UUID مش موجود}"
WSPATH="${WSPATH:-/ws}"
PORT="${PORT:-8080}"
BIN="${XRAY_BIN:-/usr/local/bin/xray}"
CFG="${XRAY_CFG:-/tmp/xray.json}"
case "$UUID" in *[!0-9a-fA-F-]*|"") echo "UUID غلط" >&2; exit 1;; esac
case "$WSPATH" in /*) ;; *) echo "WSPATH لازم يبدأ بـ /" >&2; exit 1;; esac
case "$WSPATH" in *[!0-9a-zA-Z/_-]*) echo "WSPATH فيه حروف مش مسموحة" >&2; exit 1;; esac
case "$PORT" in *[!0-9]*|"") echo "PORT غلط" >&2; exit 1;; esac
# العناوين الداخلية (منها خادم بيانات جوجل 169.254.169.254) ممنوعة — إلا في اختبار CI (ALLOW_LOCAL=1)
if [ "${ALLOW_LOCAL:-0}" = 1 ]; then RULES='[]'; else
RULES='[{"type":"field","ip":["10.0.0.0/8","172.16.0.0/12","192.168.0.0/16","127.0.0.0/8","169.254.0.0/16","100.64.0.0/10","fc00::/7","fe80::/10","::1/128"],"outboundTag":"block"},
 {"type":"field","domain":["full:metadata.google.internal","full:metadata"],"outboundTag":"block"}]'
fi
cat > "$CFG" <<JSON
{"log": {"loglevel": "warning"},
 "inbounds": [{"listen": "0.0.0.0", "port": $PORT, "protocol": "vless",
   "settings": {"clients": [{"id": "$UUID"}], "decryption": "none"},
   "streamSettings": {"network": "ws", "wsSettings": {"path": "$WSPATH"}}}],
 "outbounds": [{"protocol": "freedom", "tag": "direct"}, {"protocol": "blackhole", "tag": "block"}],
 "routing": {"domainStrategy": "IPIfNonMatch", "rules": $RULES}}
JSON
exec "$BIN" run -c "$CFG"
