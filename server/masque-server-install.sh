#!/bin/bash
# masque-server-install.sh — تركيب سيرفر QUIC/MASQUE على Contabo.
# سيرفر QUIC بـALPN=h3 بيكمّل الـTLS 1.3 handshake (زي أي HTTP/3 عادي).
# الهدف: نثبت إن QUIC الحقيقي بـSNI مزيّف بيعدّي فودافون — بعكس udpcamo (XOR) اللي فشل.
#
# التشغيل:
#   sudo bash masque-server-install.sh [--port 443] [--self-signed | --letsencrypt DOMAIN] [--version TAG]
#
# افتراضياً:
#   --port 443           (الـport الوحيد اللي بيعدّي فودافون — لازم توقف Hysteria2 مؤقتاً)
#   --self-signed        شهادة ذاتية (للتمويه + insecure على التطبيق)
#   --version v2.99.XX-quick
#
# ملاحظة: port 443 بيستخدمه Hysteria2. للتجربة:
#   sudo systemctl stop hysteria-server   (أو hysteria)
#   sudo bash masque-server-install.sh --port 443 --self-signed
#   ... جرّب من التطبيق ...
#   sudo bash masque-server-install.sh --undo
#   sudo systemctl start hysteria-server

set -euo pipefail

PORT=443
MODE="self-signed"
DOMAIN=""
VERSION="v2.99.87-quick"
REPO="aliegyai-ai/SniTunnel"
ACTION=""

while [ $# -gt 0 ]; do
    case "$1" in
        --port)        PORT="$2"; shift 2 ;;
        --self-signed) MODE="self-signed"; shift ;;
        --letsencrypt) MODE="letsencrypt"; DOMAIN="$2"; shift 2 ;;
        --version)     VERSION="$2"; shift 2 ;;
        --undo)        ACTION="undo"; shift ;;
        --status)      ACTION="status"; shift ;;
        *) echo "Unknown arg: $1"; exit 1 ;;
    esac
done

action_undo() {
    systemctl disable --now masque-server 2>/dev/null || true
    rm -f /etc/systemd/system/masque-server.service /usr/local/bin/masque-server /etc/masque-server.env
    systemctl daemon-reload
    if command -v ufw >/dev/null; then ufw delete allow "$PORT/udp" 2>/dev/null || true; fi
    echo "✅ masque-server uninstalled."
    exit 0
}

action_status() {
    echo "── masque-server status ──"
    systemctl is-active masque-server 2>/dev/null || echo "service: not active"
    ss -ulnp 2>/dev/null | grep masque || echo "no listening socket"
    [ -f /etc/masque-server.env ] && { echo "── env ──"; cat /etc/masque-server.env; }
    exit 0
}

case "$ACTION" in
    undo) action_undo ;;
    status) action_status ;;
esac

[ "$(id -u)" -eq 0 ] || { echo "run as root (sudo)"; exit 1; }

# تحذير لو Hysteria2 شغّال على نفس الـport
if [ "$PORT" = "443" ] && ss -ulnp 2>/dev/null | grep -q ':443 '; then
    echo "⚠️  فيه خدمة بتسمع على UDP 443 (غالباً Hysteria2)."
    echo "    أوقفها الأول للتجربة:  sudo systemctl stop hysteria-server"
    echo "    ولو عايز تكمّل برضه، اعمل Ctrl+C ثم وقّفها."
    sleep 2
fi

# تحميل البرنامج
BIN_URL="https://github.com/$REPO/releases/download/$VERSION/masque-server-linux-amd64"
SHA_URL="$BIN_URL.sha256"
echo "📥 downloading masque-server from $BIN_URL ..."
cd /tmp
curl -fsSL "$BIN_URL" -o masque-server-linux-amd64
curl -fsSL "$SHA_URL" -o masque-server-linux-amd64.sha256
sha256sum -c masque-server-linux-amd64.sha256 || { echo "❌ sha256 mismatch"; exit 1; }
install -m 755 masque-server-linux-amd64 /usr/local/bin/masque-server
rm masque-server-linux-amd64 masque-server-linux-amd64.sha256

# إعداد الشهادة
if [ "$MODE" = "letsencrypt" ]; then
    [ -n "$DOMAIN" ] || { echo "❌ --letsencrypt محتاج DOMAIN"; exit 1; }
    if ! command -v certbot >/dev/null; then
        echo "📦 installing certbot ..."
        apt-get update -qq && apt-get install -y -qq certbot
    fi
    # HTTP-01 على port 80 (لازم يكون فاضي)
    certbot certonly --standalone -d "$DOMAIN" --non-interactive --agree-tos \
        --register-unsafely-without-email --keep-until-expiring
    CERT="/etc/letsencrypt/live/$DOMAIN/fullchain.pem"
    KEY="/etc/letsencrypt/live/$DOMAIN/privkey.pem"
    EXEC="/usr/local/bin/masque-server --port ${PORT} --cert ${CERT} --key ${KEY}"
    RUN_USER="root"   # قراءة شهادة Let's Encrypt محتاجة root
else
    EXEC="/usr/local/bin/masque-server --port ${PORT} --self-signed"
    RUN_USER="nobody"
fi

cat > /etc/masque-server.env <<EOF
MASQUE_PORT=$PORT
MASQUE_MODE=$MODE
EOF
chmod 600 /etc/masque-server.env

# systemd unit — CAP_NET_BIND_SERVICE علشان bind على 443 من غير root كامل
cat > /etc/systemd/system/masque-server.service <<EOF
[Unit]
Description=SNI Tunnel MASQUE/QUIC relay server
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=$EXEC
Restart=always
RestartSec=3
User=$RUN_USER
AmbientCapabilities=CAP_NET_BIND_SERVICE
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true
ReadOnlyPaths=/etc/letsencrypt

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now masque-server

if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
    ufw allow "$PORT/udp" comment "masque-server"
fi

sleep 1
if systemctl is-active --quiet masque-server; then
    IP=$(curl -4 -s https://ifconfig.me 2>/dev/null || echo "<عنوان خادمك>")
    echo
    echo "✅ masque-server installed and running"
    echo "   Port: UDP $PORT   Mode: $MODE"
    echo
    echo "── من التطبيق (شاشة اختبار MASQUE) ──"
    echo "   Host:     $IP"
    echo "   Port:     $PORT"
    echo "   SNI:      www.google.com   (أي اسم — للتمويه)"
    echo "   insecure: مفعّل (شهادة ذاتية)"
    echo "   probe:    مفعّل"
    echo
    echo "── إلغاء التركيب ──"
    echo "   sudo bash masque-server-install.sh --undo"
    [ "$PORT" = "443" ] && echo "   وبعدها رجّع Hysteria2:  sudo systemctl start hysteria-server"
else
    echo "❌ masque-server did not start. Check: journalctl -u masque-server -n 30"
    exit 1
fi
