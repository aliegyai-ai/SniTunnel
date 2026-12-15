#!/bin/bash
# تجهيز سيرفر GooseRelay على بورت 9443 (عشان Caddy ماسك 8443)
# شغّله مرة واحدة كـ root على سيرفر Contabo:  bash goose-setup.sh
# بينزّل نسخة goose-server الجاهزة، بيولّد tunnel_key، بيعمل خدمة systemd، ويفتح البورت.
set -e
PORT=9443
DIR=/root/goose
SVC=goose-relay
REPO=Kianmhz/GooseRelayVPN
G='\033[0;32m'; Y='\033[1;33m'; R='\033[0;31m'; N='\033[0m'

[ "$EUID" -ne 0 ] && { echo -e "${R}لازم root${N}"; exit 1; }

echo -e "${Y}1) الاعتماديات...${N}"
command -v jq >/dev/null && command -v curl >/dev/null && command -v openssl >/dev/null || { apt-get update -qq; apt-get install -y -qq curl tar openssl jq; }

echo -e "${Y}2) أحدث نسخة...${N}"
VER=$(curl -s "https://api.github.com/repos/$REPO/releases/latest" | jq -r .tag_name)
[ -z "$VER" ] || [ "$VER" = null ] && { echo -e "${R}مش قادر أجيب رقم النسخة${N}"; exit 1; }
ARCH=$(uname -m); case "$ARCH" in x86_64) ARCH=amd64;; aarch64) ARCH=arm64;; armv7l) ARCH=armv7;; *) echo -e "${R}معالج غير مدعوم: $ARCH${N}"; exit 1;; esac
PLAT="linux-$ARCH"; TARBALL="GooseRelayVPN-server-$VER-$PLAT.tar.gz"

echo -e "${Y}3) تنزيل $VER لـ $PLAT...${N}"
mkdir -p "$DIR"
curl -fL "https://github.com/$REPO/releases/download/$VER/$TARBALL" -o /tmp/goose.tgz
curl -fLs "https://github.com/$REPO/releases/download/$VER/SHA256SUMS.txt" -o /tmp/goose.sums
EXP=$(awk -v f="$TARBALL" '{sub(/^\.\//,"",$2)} $2==f {print $1}' /tmp/goose.sums)
ACT=$(sha256sum /tmp/goose.tgz | awk '{print $1}')
[ -z "$EXP" ] || [ "$EXP" != "$ACT" ] && { echo -e "${R}البصمة مش مطابقة — وقفت للأمان${N}"; rm -f /tmp/goose.tgz /tmp/goose.sums; exit 1; }
echo -e "${G}  البصمة مطابقة ✓${N}"
tar -xzf /tmp/goose.tgz -C "$DIR"; rm -f /tmp/goose.tgz /tmp/goose.sums
[ -f "$DIR/goose-server" ] || mv "$(find "$DIR" -name goose-server -type f | head -1)" "$DIR/goose-server"
chmod +x "$DIR/goose-server"

echo -e "${Y}4) الإعداد (بورت $PORT)...${N}"
if [ -f "$DIR/server_config.json" ]; then
  KEY=$(jq -r .tunnel_key "$DIR/server_config.json")
  jq --argjson p $PORT '.server_port=$p' "$DIR/server_config.json" > "$DIR/c.tmp" && mv "$DIR/c.tmp" "$DIR/server_config.json"
  echo -e "${G}  استخدمت الإعداد الموجود (نفس tunnel_key)${N}"
else
  KEY=$(openssl rand -hex 32)
  cat > "$DIR/server_config.json" <<EOF
{ "server_host": "0.0.0.0", "server_port": $PORT, "tunnel_key": "$KEY", "debug_timing": false }
EOF
fi

echo -e "${Y}5) خدمة systemd...${N}"
cat > /etc/systemd/system/$SVC.service <<EOF
[Unit]
Description=GooseRelay exit server
After=network.target
[Service]
Type=simple
WorkingDirectory=$DIR
ExecStart=$DIR/goose-server -config $DIR/server_config.json
Restart=always
RestartSec=3
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload; systemctl enable -q $SVC; systemctl restart $SVC

echo -e "${Y}6) فتح البورت $PORT...${N}"
command -v ufw >/dev/null && ufw allow $PORT/tcp >/dev/null 2>&1 || true
command -v iptables >/dev/null && { iptables -C INPUT -p tcp --dport $PORT -j ACCEPT 2>/dev/null || iptables -I INPUT -p tcp --dport $PORT -j ACCEPT; } || true

sleep 1
echo ""
echo -e "${G}======================================================${N}"
echo -e "${G} goose-server شغّال على البورت $PORT${N}"
systemctl is-active $SVC >/dev/null && echo -e "${G} الحالة: شغّال ✓${N}" || echo -e "${R} الحالة: مش شغّال — شوف: journalctl -u $SVC -n 30${N}"
if curl -fs -m 5 "http://127.0.0.1:$PORT/healthz" >/dev/null; then echo -e "${G} /healthz رد ✓${N}"; else echo -e "${R} /healthz مارد — شوف: journalctl -u $SVC -n 30${N}"; fi
PUB=$(curl -fs -m 5 https://api.ipify.org 2>/dev/null || true)
if [ -n "$PUB" ]; then
  echo -e "${G}------------------------------------------------------${N}"
  echo -e " حط السطر ده في RELAY_URLS جوه goose-Code.gs (مكان سطر YOUR_SERVER_IP):"
  echo -e "${Y}  'http://$PUB:$PORT/tunnel',${N}"
else
  echo -e "${Y} ماعرفتش أجيب IP السيرفر — حطه بنفسك مكان YOUR_SERVER_IP في goose-Code.gs${N}"
fi
echo -e "${G}------------------------------------------------------${N}"
echo -e " tunnel_key بتاعك (هتحطه في التطبيق):"
echo -e "${Y} $KEY${N}"
echo -e "${G}------------------------------------------------------${N}"
echo -e " الخطوات الجاية:"
echo -e " 1) افتح script.google.com واعمل مشروع جديد."
echo -e " 2) الصق محتوى ملف goose-Code.gs، وحط IP السيرفر مكان YOUR_SERVER_IP (السطر اللي فوق)."
echo -e " 3) Deploy → New deployment → Web app → Execute as: Me ·"
echo -e "    Who has access: Anyone → Deploy."
echo -e " 4) انسخ Deployment ID (بيبدأ بـ AKfycb) وحطه في التطبيق."
echo -e "${G}======================================================${N}"
