#!/usr/bin/env bash
# بيسطّب ssserver (shadowsocks-rust) + v2ray-plugin (تمويه TLS) على بورت داخلي،
# جاهزين ياخدوا ترافيك من nginx SNI-mux (setup-sni-mux.sh) — زيهم زي stunnel/Caddy بالظبط.
#
# تشغيل:  bash setup-shadowsocks.sh <SNI_الوهمي> <الباسورد> [method] [internal_port]
# مثال:   bash setup-shadowsocks.sh www.microsoft.com my-secret-pass aes-256-gcm 7443
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root"; exit 1; fi

SNI="${1:-}"
PASSWORD="${2:-}"
METHOD="${3:-aes-256-gcm}"
INTERNAL_PORT="${4:-7443}"

if [ -z "$SNI" ] || [ -z "$PASSWORD" ]; then
  echo "استخدام: bash setup-shadowsocks.sh <SNI_وهمي> <باسورد> [method=aes-256-gcm] [internal_port=7443]"
  exit 1
fi

echo "==> بنجيب shadowsocks-rust (ssserver)..."
SS_VER="v1.21.1"
SS_ARCH="x86_64-unknown-linux-gnu"
curl -fsSL "https://github.com/shadowsocks/shadowsocks-rust/releases/download/${SS_VER}/shadowsocks-${SS_VER}.${SS_ARCH}.tar.xz" -o /tmp/ssrust.tar.xz
mkdir -p /opt/shadowsocks
tar -xf /tmp/ssrust.tar.xz -C /opt/shadowsocks ssserver
chmod +x /opt/shadowsocks/ssserver

echo "==> بنجيب v2ray-plugin..."
V2P_URL=$(curl -s https://api.github.com/repos/shadowsocks/v2ray-plugin/releases/latest \
  | grep "browser_download_url.*linux-amd64" | head -1 | cut -d '"' -f4)
if [ -z "$V2P_URL" ]; then
  echo "❌ ما لقيتش رابط تنزيل تلقائي لـ v2ray-plugin. روح https://github.com/shadowsocks/v2ray-plugin/releases"
  echo "   ونزّل نسخة linux-amd64 بنفسك في /opt/shadowsocks/v2ray-plugin"
  exit 1
fi
curl -fsSL "$V2P_URL" -o /tmp/v2rayplugin.tar.gz
tar -xzf /tmp/v2rayplugin.tar.gz -C /opt/shadowsocks
mv /opt/shadowsocks/v2ray-plugin_linux_amd64 /opt/shadowsocks/v2ray-plugin
chmod +x /opt/shadowsocks/v2ray-plugin

echo "==> بنعمل شهادة TLS ذاتية التوقيع..."
# لازم الشهادة يبقى فيها subjectAltName بالـ SNI — v2ray-plugin مكتوب بـ Go، وGo بيرفض
# أي شهادة معتمدة على CN بس ("tls: bad certificate") حتى لو العميل مثبّتها بـ certRaw.
mkdir -p /opt/shadowsocks/cert
if ! openssl x509 -in /opt/shadowsocks/cert/cert.pem -noout -ext subjectAltName 2>/dev/null | grep -q "DNS:${SNI}"; then
  openssl req -x509 -newkey rsa:2048 -nodes \
    -keyout /opt/shadowsocks/cert/key.pem \
    -out /opt/shadowsocks/cert/cert.pem \
    -days 36500 -subj "/CN=$SNI" \
    -addext "subjectAltName=DNS:${SNI}"
fi

cat > /etc/systemd/system/snitunnel-ss.service <<SERVICE
[Unit]
Description=Shadowsocks (shadowsocks-rust) + v2ray-plugin TLS for SNI Tunnel
After=network.target

[Service]
Type=simple
ExecStart=/opt/shadowsocks/ssserver -s 127.0.0.1:${INTERNAL_PORT} -m ${METHOD} -k ${PASSWORD} \
  --plugin /opt/shadowsocks/v2ray-plugin \
  --plugin-opts "server;tls;host=${SNI};cert=/opt/shadowsocks/cert/cert.pem;key=/opt/shadowsocks/cert/key.pem"
Restart=on-failure
RestartSec=3
User=root

[Install]
WantedBy=multi-user.target
SERVICE

systemctl daemon-reload
systemctl enable snitunnel-ss
systemctl restart snitunnel-ss

echo
echo "✅ Shadowsocks شغّال داخليًا على 127.0.0.1:${INTERNAL_PORT}"
echo
echo "دلوقتي ضيف السطر ده في /etc/nginx/snitunnel-stream.conf جوه الـ map (قبل سطر default):"
echo "    ${SNI} 127.0.0.1:${INTERNAL_PORT};"
echo "وبعدها: nginx -t && systemctl reload nginx"
echo
echo "بيانات البروفايل في التطبيق:"
echo "  Server IP : (نفس IP السيرفر بتاعك)"
echo "  Port      : 443"
echo "  SNI       : ${SNI}"
echo "  Password  : ${PASSWORD}"
echo "  Method    : ${METHOD}"
