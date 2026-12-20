#!/usr/bin/env bash
# VLESS + Reality (+ Vision) على السيرفر، من غير ما يأثر على اللي شغال حالياً.
#
#  • Xray-Reality بيشتغل كخدمة منفصلة (xray-reality) بإعداد منفصل — مش بيلمس أي Xray موجود.
#  • لو 443 عليه توزيع nginx حسب الـ SNI (setup-sni-mux.sh): بنضيف سطر واحد
#      <SNI الوهمي> -> 127.0.0.1:<بورت داخلي>
#    فكل حاجة تانية على 443 (SSH-TLS / WebSocket) تفضل شغالة زي ما هي.
#  • لو 443 فاضي: Reality بيسمع على 443 مباشرة.
#  • لو 443 مشغول بحاجة تانية: بيسمع على بورت عام بديل (2443) وبيقولك.
#
# تشغيل:   bash setup-reality.sh [SNI=www.microsoft.com] [اسم=Reality]
#          bash setup-reality.sh youtube            ← (2.99.21) كل أسماء يوتيوب، والموقع الوهمي www.youtube.com
#          bash setup-reality.sh "a.com,b.com,c.com" ← كذا اسم: الأول هو الموقع الوهمي (dest)، والكل مقبول كـ SNI
#          DRY=1 bash setup-reality.sh youtube      ← بيعرض اللي هيتغيّر بس، من غير ما يلمس حاجة
# إعادة التشغيل آمنة: بيحتفظ بنفس المفاتيح والـ UUID لو موجودين (عشان اللينك القديم يفضل شغال).
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }

SNI_ARG="${1:-www.microsoft.com}"
NAME="${2:-Reality}"
# نفس القايمة اللي في التطبيق (net/YtNames.kt) — لو اتغيّرت هنا غيّرها هناك
YT_NAMES="www.youtube.com,yt3.ggpht.com,i.ytimg.com,m.youtube.com,youtubei.googleapis.com,yt4.ggpht.com,s.ytimg.com"
[ "$SNI_ARG" = youtube ] && SNI_ARG="$YT_NAMES"
IFS=',' read -r -a NAMES <<< "$(echo "$SNI_ARG" | tr -d ' ')"
SNI="${NAMES[0]}"                      # الموقع الوهمي (dest) = أول اسم
NAMES_JSON=$(printf '"%s", ' "${NAMES[@]}"); NAMES_JSON="[${NAMES_JSON%, }]"
INTERNAL_PORT=10443
ALT_PORT=2443
DIR=/usr/local/etc/xray-reality
STATE="$DIR/state.env"
MUX=/etc/nginx/snitunnel-stream.conf
mkdir -p "$DIR"

# ---- 1) Xray (نستخدم الموجود لو متسطّب) ----
if ! command -v xray >/dev/null 2>&1; then
  echo "Installing Xray-core..."
  bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install
fi
XRAY=$(command -v xray)
echo "Xray: $($XRAY version | head -1)"

if [ -n "${DRY:-}" ]; then
  echo "DRY — مفيش أي تغيير هيحصل. اللي هيتعمل:"
  echo "  الموقع الوهمي (dest): $SNI:443"
  echo "  الأسماء المقبولة (serverNames): ${NAMES[*]}"
  [ -f "$DIR/config.json" ] && echo "  الأسماء الحالية: $(grep -o '"serverNames": *\[[^]]*\]' "$DIR/config.json" || echo '؟')"
  [ -f "$MUX" ] && { echo "  أسطر nginx الحالية لـ Reality:"; grep -n "127.0.0.1:$INTERNAL_PORT" "$MUX" || echo "    (مفيش)"; }
  [ -f "$MUX" ] && for n in "${NAMES[@]}"; do grep -nE "^\s*${n//./\\.}\s+127" "$MUX" | grep -v ":$INTERNAL_PORT;" | sed "s/^/  ⚠ الاسم ده رايح لحاجة تانية دلوقتي وهيتحوّل لـ Reality: /" || true; done
  for n in "${NAMES[@]}"; do
    if echo | timeout 8 openssl s_client -connect "$n:443" -servername "$n" -tls1_3 2>/dev/null | grep -q "BEGIN CERTIFICATE"; then echo "  ✓ $n بيرد TLS 1.3"; else echo "  ✗ $n مابيردش TLS 1.3 من السيرفر"; fi
  done
  exit 0
fi

# ---- 2) التأكد إن الموقع الوهمي بيدعم TLS 1.3 (شرط لـ Reality) ----
if command -v openssl >/dev/null; then
  # بنحكم بوصول الشهادة مش بكود الخروج: openssl 3.x بيرجّع خطأ أحياناً بعد مصافحة ناجحة (مع جوجل مثلاً)
  if ! echo | timeout 8 openssl s_client -connect "$SNI:443" -servername "$SNI" -tls1_3 2>/dev/null | grep -q "BEGIN CERTIFICATE"; then
    echo "⚠ $SNI doesn't answer TLS 1.3 from this server | الموقع لا يرد بـ TLS 1.3 — اختر SNI آخر"; exit 1
  fi
fi

# ---- 3) المفاتيح والمعرّفات (ثابتة بين التشغيلات) ----
if [ -f "$STATE" ]; then
  # shellcheck disable=SC1090
  . "$STATE"
  echo "Reusing existing keys | استخدام المفاتيح الحالية"
else
  KEYS=$($XRAY x25519)
  # الصيغة اتغيرت بين الإصدارات: "Private key:" / "PrivateKey:"  و "Public key:" / "Password (PublicKey):"
  PRIV=$(echo "$KEYS" | grep -iE '^private ?key:' | awk -F': ' '{print $2}' | tr -d ' \r')
  PUB=$(echo "$KEYS" | grep -iE '^(public ?key|password)' | awk -F': ' '{print $2}' | tr -d ' \r')
  [ -n "$PRIV" ] && [ -n "$PUB" ] || { echo "Failed to parse x25519 output:"; echo "$KEYS"; exit 1; }
  UUID=$($XRAY uuid)
  SID=$(openssl rand -hex 8)
  printf 'PRIV=%s\nPUB=%s\nUUID=%s\nSID=%s\n' "$PRIV" "$PUB" "$UUID" "$SID" > "$STATE"
  chmod 600 "$STATE"
fi

# ---- 4) تحديد طريقة الاستماع على 443 ----
if [ -f "$MUX" ] && grep -q 'ssl_preread' "$MUX"; then
  MODE=mux; LISTEN=127.0.0.1; LPORT=$INTERNAL_PORT; PUBLIC_PORT=443
elif ! ss -ltn 'sport = :443' | grep -q LISTEN; then
  MODE=direct; LISTEN=0.0.0.0; LPORT=443; PUBLIC_PORT=443
else
  MODE=alt; LISTEN=0.0.0.0; LPORT=$ALT_PORT; PUBLIC_PORT=$ALT_PORT
  echo "⚠ Port 443 is busy and not an nginx SNI mux — using $ALT_PORT | البورت 443 مشغول، سيتم استخدام $ALT_PORT"
  ss -ltnp 'sport = :443' || true
fi

# ---- 5) إعداد Xray-Reality ----
cat > "$DIR/config.json" <<EOF
{
  "log": { "loglevel": "warning" },
  "inbounds": [{
    "listen": "$LISTEN", "port": $LPORT, "protocol": "vless",
    "settings": { "clients": [{ "id": "$UUID", "flow": "xtls-rprx-vision" }], "decryption": "none" },
    "streamSettings": {
      "network": "tcp", "security": "reality",
      "realitySettings": {
        "dest": "$SNI:443",
        "serverNames": $NAMES_JSON,
        "privateKey": "$PRIV",
        "shortIds": ["$SID"]
      }
    },
    "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"], "routeOnly": true }
  }],
  "outbounds": [
    { "protocol": "freedom", "tag": "direct" },
    { "protocol": "blackhole", "tag": "block" }
  ],
  "routing": { "rules": [{ "type": "field", "ip": ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"], "outboundTag": "block" }] }
}
EOF
$XRAY run -test -c "$DIR/config.json" >/dev/null || { echo "❌ Xray config test failed"; $XRAY run -test -c "$DIR/config.json"; exit 1; }

cat > /etc/systemd/system/xray-reality.service <<EOF
[Unit]
Description=Xray VLESS-Reality for SNI Tunnel
After=network.target

[Service]
ExecStart=$XRAY run -c $DIR/config.json
Restart=on-failure
RestartSec=2
LimitNOFILE=65535
AmbientCapabilities=CAP_NET_BIND_SERVICE

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable xray-reality >/dev/null 2>&1
systemctl restart xray-reality

# ---- 6) سطر في توزيع nginx (لو موجود) ----
if [ "$MODE" = mux ]; then
  cp -a "$MUX" "$MUX.bak-$(date +%s)"
  sed -i -E "/^\s*\S+\s+127\.0\.0\.1:${INTERNAL_PORT};/d" "$MUX"          # إزالة كل أسطر Reality القديمة (أي اسم)
  for n in "${NAMES[@]}"; do
    sed -i -E "/^\s*${n//./\\.}\s+127\.0\.0\.1:[0-9]+;/d" "$MUX"             # الاسم لو كان رايح لحاجة تانية
    sed -i -E "s/^(\s*map \\\$ssl_preread_server_name \\\$backend \{)/\1\n        ${n} 127.0.0.1:${INTERNAL_PORT};/" "$MUX"
  done
  if ! nginx -t 2>/dev/null; then
    echo "❌ nginx config test failed — restoring backup"; cp -a "$(ls -t "$MUX".bak-* | head -1)" "$MUX"; nginx -t; exit 1
  fi
  systemctl reload nginx
fi
if command -v ufw >/dev/null && ufw status | grep -q active; then ufw allow "$PUBLIC_PORT"/tcp >/dev/null; fi

sleep 1
systemctl --no-pager --lines=0 status xray-reality | head -3
[ "$MODE" = mux ] && grep -n "127.0.0.1:$INTERNAL_PORT" "$MUX"

# ---- 7) اللينك ----
IP=$(curl -4 -fsS --max-time 8 https://api.ipify.org || hostname -I | awk '{print $1}')
ENC_NAME=$(printf '%s' "$NAME" | sed 's/ /%20/g')
LINK="vless://${UUID}@${IP}:${PUBLIC_PORT}?encryption=none&flow=xtls-rprx-vision&security=reality&sni=${SNI}&fp=chrome&pbk=${PUB}&sid=${SID}&type=tcp&headerType=none#${ENC_NAME}"
echo "$LINK" > "$DIR/link.txt"

cat <<EOF

✅ Reality is running ($MODE, public port $PUBLIC_PORT)
الأسماء المقبولة: ${NAMES[*]}
(اللينك فيه أول اسم — التطبيق: المختبر ← «Reality بأسماء يوتيوب» بيجرّب الباقي)

انسخ اللينك ده، وفي التطبيق: Servers ← أيقونة الاستيراد ← Import from Clipboard
(أو اعرضه QR بالأمر:  qrencode -t ansiutf8 < $DIR/link.txt)

$LINK

اللينك محفوظ في: $DIR/link.txt
EOF
