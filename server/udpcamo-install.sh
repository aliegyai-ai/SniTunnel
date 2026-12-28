#!/bin/bash
# udpcamo-install.sh — تركيب udpcamo echo server على Contabo.
# يسمع UDP على بورت مختار، يفك XOR بمفتاح مشترك، يرد ping/pong.
# الهدف: اختبار لو فودافون بتعدّي UDP XORed بين موبايلك وخادمك.
#
# التشغيل:
#   sudo bash udpcamo-install.sh [--port PORT] [--key HEX] [--version TAG]
#
# افتراضياً:
#   --port 8443
#   --key = مفتاح عشوائي جديد (يُعرَض في الآخر)
#   --version = v2.99.86-quick (أو أحدث)

set -euo pipefail

PORT=8443
KEY=""
VERSION="v2.99.86-quick"
REPO="aliegyai-ai/SniTunnel"

while [ $# -gt 0 ]; do
    case "$1" in
        --port)    PORT="$2"; shift 2 ;;
        --key)     KEY="$2"; shift 2 ;;
        --version) VERSION="$2"; shift 2 ;;
        --undo)    ACTION="undo"; shift ;;
        --status)  ACTION="status"; shift ;;
        *) echo "Unknown arg: $1"; exit 1 ;;
    esac
done

action_undo() {
    systemctl disable --now udpcamo 2>/dev/null || true
    rm -f /etc/systemd/system/udpcamo.service /usr/local/bin/udpcamo /etc/udpcamo.env
    systemctl daemon-reload
    # افتح UFW rule لو مضاف
    if command -v ufw >/dev/null; then
        for p in $(seq 7443 8443); do ufw delete allow $p/udp 2>/dev/null || true; done
    fi
    echo "✅ udpcamo uninstalled."
    exit 0
}

action_status() {
    echo "── udpcamo status ──"
    systemctl is-active udpcamo 2>/dev/null || echo "service: not active"
    systemctl is-enabled udpcamo 2>/dev/null || echo "service: not enabled"
    ss -ulnp 2>/dev/null | grep udpcamo || echo "no listening socket"
    [ -f /etc/udpcamo.env ] && { echo "── env ──"; cat /etc/udpcamo.env; }
    exit 0
}

case "${ACTION:-}" in
    undo) action_undo ;;
    status) action_status ;;
esac

[ "$(id -u)" -eq 0 ] || { echo "run as root (sudo)"; exit 1; }

# توليد مفتاح لو ما حُدِّد
if [ -z "$KEY" ]; then
    KEY=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')
    echo "🔑 generated new key: $KEY"
fi

# تحميل البرنامج من الـRelease
BIN_URL="https://github.com/$REPO/releases/download/$VERSION/udpcamo-linux-amd64"
SHA_URL="$BIN_URL.sha256"

echo "📥 downloading udpcamo from $BIN_URL ..."
# الـsha256 file يحتوي اسم `udpcamo-linux-amd64` فنحفظ به نفس الاسم
cd /tmp
curl -fsSL "$BIN_URL" -o udpcamo-linux-amd64
curl -fsSL "$SHA_URL" -o udpcamo-linux-amd64.sha256
sha256sum -c udpcamo-linux-amd64.sha256 || { echo "❌ sha256 mismatch"; exit 1; }
install -m 755 udpcamo-linux-amd64 /usr/local/bin/udpcamo
rm udpcamo-linux-amd64 udpcamo-linux-amd64.sha256

# env file
cat > /etc/udpcamo.env <<EOF
UDPCAMO_PORT=$PORT
UDPCAMO_KEY=$KEY
EOF
chmod 600 /etc/udpcamo.env

# systemd unit
cat > /etc/systemd/system/udpcamo.service <<'EOF'
[Unit]
Description=SNI Tunnel UDP camouflage echo server
After=network-online.target
Wants=network-online.target

[Service]
EnvironmentFile=/etc/udpcamo.env
ExecStart=/usr/local/bin/udpcamo server --port ${UDPCAMO_PORT} --key ${UDPCAMO_KEY}
Restart=always
RestartSec=3
User=nobody
Group=nogroup
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now udpcamo

# افتح الـport في UFW لو موجود
if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
    ufw allow "$PORT/udp" comment "udpcamo"
fi

sleep 1
if systemctl is-active --quiet udpcamo; then
    echo
    echo "✅ udpcamo installed and running"
    echo "   Port: UDP $PORT"
    echo "   Key:  $KEY"
    echo
    echo "── من التطبيق (شاشة اختبار تمويه UDP) ──"
    echo "   Host: <عنوان خادمك>"
    echo "   Port: $PORT"
    echo "   Key:  $KEY"
    echo
    echo "── إلغاء التركيب ──"
    echo "   sudo bash udpcamo-install.sh --undo"
else
    echo "❌ udpcamo did not start. Check: journalctl -u udpcamo -n 30"
    exit 1
fi
