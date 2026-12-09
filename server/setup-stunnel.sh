#!/usr/bin/env bash
# إعداد السيرفر: stunnel بيستقبل TLS على 443 ويوصّله لـ SSH على 22.
# تشغيل:  bash setup-stunnel.sh
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root"; exit 1; fi

# تأكد إن 443 فاضي
if ss -ltnp | grep -q ':443 '; then
  echo "⚠ البورت 443 مستخدم بالفعل من برنامج تاني:"
  ss -ltnp | grep ':443 '
  echo "وقّف البرنامج ده أو قوللي نستخدم بورت تاني."
  exit 1
fi

apt-get update -y
apt-get install -y stunnel4 openssl

mkdir -p /etc/stunnel
if [ ! -f /etc/stunnel/stunnel.pem ]; then
  openssl req -x509 -nodes -newkey rsa:2048 -days 3650 \
    -subj "/CN=www.microsoft.com" \
    -keyout /etc/stunnel/stunnel.pem -out /etc/stunnel/stunnel.pem
  chmod 600 /etc/stunnel/stunnel.pem
fi

cat > /etc/stunnel/ssh-tls.conf <<'EOF'
pid = /run/stunnel-ssh.pid
setuid = stunnel4
setgid = stunnel4

[ssh-tls]
accept = 0.0.0.0:443
connect = 127.0.0.1:22
cert = /etc/stunnel/stunnel.pem
EOF
chown stunnel4:stunnel4 /etc/stunnel/stunnel.pem

# خدمة systemd مستقلة
cat > /etc/systemd/system/stunnel-ssh.service <<'EOF'
[Unit]
Description=stunnel TLS:443 -> SSH:22
After=network.target

[Service]
ExecStart=/usr/bin/stunnel4 /etc/stunnel/ssh-tls.conf
Type=forking
PIDFile=/run/stunnel-ssh.pid
Restart=on-failure
AmbientCapabilities=CAP_NET_BIND_SERVICE

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now stunnel-ssh

# فتح البورت لو ufw شغّال
if command -v ufw >/dev/null && ufw status | grep -q active; then
  ufw allow 443/tcp
fi

echo
systemctl --no-pager status stunnel-ssh | head -n 5
echo "✅ خلاص — السيرفر بيستقبل على 443"
