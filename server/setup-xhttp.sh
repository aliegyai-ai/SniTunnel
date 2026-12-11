#!/usr/bin/env bash
# VLESS + XHTTP خلف Caddy — يعدّي من Cloudflare زي WebSocket بالظبط، من غير ما يأثر على اللي شغال.
#
#  • Xray-XHTTP خدمة منفصلة (xray-xhttp) بتسمع على 127.0.0.1 فقط.
#  • بنضيف مسار جديد (افتراضي /xh) في كل كتلة Caddy خاصة بالدومين — باقي المسارات (/vless …) زي ما هي.
#  • بنستخدم نفس UUID بتاع VLESS الحالي لو لقيناه، فـ Server Profile اللي في التطبيق يشتغل على طول.
#  • نسخة احتياطية من Caddyfile، ولو caddy validate فشل بنرجّعها.
#
# تشغيل:   bash setup-xhttp.sh <الدومين> [المسار=/xh] [عنوان Cloudflare في اللينك=www.payfort.com]
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }

DOMAIN="${1:?usage: bash setup-xhttp.sh <domain> [path=/xh] [cf_address=www.payfort.com]}"
XPATH="${2:-/xh}"; XPATH="/${XPATH#/}"
CF_ADDR="${3:-www.payfort.com}"
LPORT=10880
DIR=/usr/local/etc/xray-xhttp
CADDYFILE=/etc/caddy/Caddyfile
mkdir -p "$DIR"

command -v caddy >/dev/null || { echo "❌ Caddy not found | Caddy غير مثبت"; exit 1; }
[ -f "$CADDYFILE" ] || { echo "❌ $CADDYFILE not found"; exit 1; }
grep -q "$DOMAIN" "$CADDYFILE" || { echo "❌ No Caddy site block for $DOMAIN | لا توجد كتلة للدومين في Caddyfile"; exit 1; }

# ---- 1) Xray ----
if ! command -v xray >/dev/null 2>&1; then
  echo "Installing Xray-core..."
  bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install
fi
XRAY=$(command -v xray)

# ---- 2) UUID: نفس بتاع VLESS الحالي لو موجود ----
UUID=""
if [ -f "$DIR/uuid" ]; then UUID=$(cat "$DIR/uuid"); fi
if [ -z "$UUID" ]; then
  for f in /usr/local/etc/xray/config.json /etc/xray/config.json /usr/local/etc/xray/*.json; do
    [ -f "$f" ] || continue
    UUID=$(grep -oE '"id"\s*:\s*"[0-9a-fA-F-]{36}"' "$f" | head -1 | grep -oE '[0-9a-fA-F-]{36}' || true)
    [ -n "$UUID" ] && { echo "Reusing VLESS UUID from $f | استخدام UUID الحالي"; break; }
  done
fi
[ -n "$UUID" ] || UUID=$($XRAY uuid)
echo "$UUID" > "$DIR/uuid"; chmod 600 "$DIR/uuid"

# ---- 3) إعداد Xray-XHTTP ----
cat > "$DIR/config.json" <<EOF
{
  "log": { "loglevel": "warning" },
  "inbounds": [{
    "listen": "127.0.0.1", "port": $LPORT, "protocol": "vless",
    "settings": { "clients": [{ "id": "$UUID" }], "decryption": "none" },
    "streamSettings": {
      "network": "xhttp", "security": "none",
      "xhttpSettings": { "path": "$XPATH", "mode": "auto" }
    },
    "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"], "routeOnly": true }
  }],
  "outbounds": [
    { "protocol": "freedom", "tag": "direct" },
    { "protocol": "blackhole", "tag": "block" }
  ],
  "routing": { "rules": [{ "type": "field",
    "ip": ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"],
    "outboundTag": "block" }] }
}
EOF
$XRAY run -test -c "$DIR/config.json" >/dev/null || { $XRAY run -test -c "$DIR/config.json"; exit 1; }

cat > /etc/systemd/system/xray-xhttp.service <<EOF
[Unit]
Description=Xray VLESS-XHTTP for SNI Tunnel
After=network.target

[Service]
ExecStart=$XRAY run -c $DIR/config.json
Restart=on-failure
RestartSec=2
LimitNOFILE=65535
DynamicUser=yes

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable xray-xhttp >/dev/null 2>&1
systemctl restart xray-xhttp

# ---- 4) Caddy: مسار جديد في كل كتلة للدومين ----
BAK="$CADDYFILE.bak-$(date +%s)"
cp -a "$CADDYFILE" "$BAK"
python3 - "$CADDYFILE" "$DOMAIN" "$XPATH" "$LPORT" <<'PY'
import re, sys
path, domain, xpath, port = sys.argv[1:]
lines = open(path).read().split('\n')
marker = f"# snitunnel-xhttp {xpath}"
# إزالة أي إضافة قديمة لنفس المسار
out, skip = [], 0
for l in lines:
    if l.strip() == marker: skip = 1; continue
    if skip:
        if l.strip() == f"# end snitunnel-xhttp {xpath}": skip = 0
        continue
    out.append(l)
lines = out
block = [
    f"    {marker}",
    f"    handle {xpath}* {{",
    f"        reverse_proxy 127.0.0.1:{port} {{",
    f"            flush_interval -1",
    f"        }}",
    f"    }}",
    f"    # end snitunnel-xhttp {xpath}",
]
res, n, depth = [], 0, 0
for l in lines:
    s = l.strip()
    res.append(l)
    # بداية كتلة موقع (على مستوى أول) تحتوي الدومين
    if depth == 0 and s.endswith('{') and domain in s and not s.startswith('#'):
        res.extend(block); n += 1
    depth += l.count('{') - l.count('}')
if n == 0:
    sys.exit("no top-level site block for domain")
open(path, 'w').write('\n'.join(res))
print(f"added {xpath} to {n} site block(s)")
PY
if ! caddy validate --config "$CADDYFILE" --adapter caddyfile >/dev/null 2>&1; then
  echo "❌ Caddy validation failed — restoring backup | فشل التحقق، تمت استعادة النسخة الاحتياطية"
  cp -a "$BAK" "$CADDYFILE"; caddy validate --config "$CADDYFILE" --adapter caddyfile || true; exit 1
fi
systemctl reload caddy || systemctl restart caddy

sleep 1
systemctl --no-pager --lines=0 status xray-xhttp | head -3

# ---- 5) اختبار محلي: الطلب لازم يوصل لـ Xray مش 404 ----
CODE=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "http://127.0.0.1:$LPORT$XPATH/x" || true)
echo "Local XHTTP probe: HTTP $CODE (أي رد غير 000 يعني Xray يستمع)"

# ---- 6) اللينكات ----
mk() { # $1 security  $2 port  $3 name
  local q="encryption=none&security=$1&type=xhttp&host=$DOMAIN&path=$(printf '%s' "$XPATH" | sed 's#/#%2F#g')&mode=packet-up"
  [ "$1" = tls ] && q="$q&sni=$DOMAIN&fp=chrome&alpn=h2%2Chttp%2F1.1"
  echo "vless://$UUID@$CF_ADDR:$2?$q#$3"
}
L443=$(mk tls 443 "XHTTP-443-TLS")
L80=$(mk none 80 "XHTTP-80")
printf '%s\n%s\n' "$L443" "$L80" > "$DIR/links.txt"

cat <<EOF

✅ XHTTP is running on path $XPATH | يعمل على المسار $XPATH

انسخ اللينكين وفي التطبيق: Servers ← أيقونة الاستيراد ← Import from Clipboard
(ينفع تلزقهم مع بعض، هيتضافوا الاتنين)

$L443
$L80

ملاحظة: لينك 80 يشتغل فقط لو Caddy بيخدم الدومين على HTTP (بورت 80) زي /vless على 80.
اللينكات محفوظة في: $DIR/links.txt
EOF
