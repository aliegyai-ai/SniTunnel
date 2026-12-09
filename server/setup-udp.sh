#!/usr/bin/env bash
# بيسطّب hev-socks5-server على 127.0.0.1:1080 (محلي بس — مش مفتوح للنت).
# التطبيق بيوصله من جوه الـ SSH، وده اللي بيخلّي UDP يشتغل (UDP-in-TCP).
# تشغيل:  bash setup-udp.sh
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root"; exit 1; fi

PORT=1080

# تأكد إن 1080 فاضي (إلا لو الخدمة بتاعتنا هي اللي ماسكاه من قبل)
if ! systemctl is-active --quiet hev-socks5-server 2>/dev/null; then
  if ss -ltn "sport = :$PORT" | grep -q LISTEN; then
    echo "⚠ البورت $PORT مستخدم بالفعل من برنامج تاني:"
    ss -ltnp "sport = :$PORT"
    echo "ابعتلي الكلام ده وأنا أقولك نعمل إيه."
    exit 1
  fi
fi

apt-get update -y
apt-get install -y git build-essential curl

# بناء البرنامج من الكود المصدري
rm -rf /tmp/hev-socks5-server
git clone --depth 1 --recurse-submodules https://github.com/heiher/hev-socks5-server /tmp/hev-socks5-server
make -C /tmp/hev-socks5-server -j"$(nproc)"
install -m 755 /tmp/hev-socks5-server/bin/hev-socks5-server /usr/local/bin/hev-socks5-server

mkdir -p /etc/hev-socks5-server
cat > /etc/hev-socks5-server/main.yml <<EOF
main:
  workers: 2
  port: $PORT
  listen-address: '127.0.0.1'
  udp-listen-address: '127.0.0.1'
  domain-address-type: ipv4

misc:
  log-file: stderr
  log-level: warn
EOF

cat > /etc/systemd/system/hev-socks5-server.service <<'EOF'
[Unit]
Description=hev-socks5-server (127.0.0.1:1080) for SNI Tunnel
After=network.target

[Service]
ExecStart=/usr/local/bin/hev-socks5-server /etc/hev-socks5-server/main.yml
DynamicUser=yes
Restart=on-failure
RestartSec=2
LimitNOFILE=65535

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable hev-socks5-server
systemctl restart hev-socks5-server
sleep 2

echo
echo "— اختبار: المفروض يطبع IP السيرفر —"
if IP=$(curl -s --max-time 15 --socks5-hostname 127.0.0.1:$PORT https://api.ipify.org); then
  echo "IP: $IP"
  echo "✅ خلاص — hev-socks5-server شغّال على 127.0.0.1:$PORT"
else
  echo "❌ الاختبار فشل. ابعتلي ناتج الأمر ده:"
  echo "   journalctl -u hev-socks5-server -n 30 --no-pager"
  exit 1
fi
