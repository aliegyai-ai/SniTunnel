#!/usr/bin/env bash
# بيسطّب جسر WebSocket->TCP (websocat) + Caddy للـ TLS، جاهزين يتحطّوا ورا Cloudflare.
# لازم تعمل الخطوات اليدوية في Cloudflare (تحت) قبل أو بعد التشغيل — الاتنين مستقلين.
#
# ⚠️ شغّله على بورت 8443، مش 443، عشان ما يتعارضش مع stunnel اللي شغّال أصلاً
#    (بورت 8443 من ضمن بورتات HTTPS اللي Cloudflare بتسمح بيها في خطته المجانية:
#     443, 2053, 2083, 2087, 2096, 8443 — تأكد من قايمة الحساب بتاعك).
#
# تشغيل:  bash setup-ws-bridge.sh your-domain.example.com
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root"; exit 1; fi

DOMAIN="${1:-}"
if [ -z "$DOMAIN" ]; then
  echo "استخدام: bash setup-ws-bridge.sh your-domain.example.com"
  exit 1
fi

WS_PORT=8443
WS_PATH="/tun"
LOCAL_BRIDGE_PORT=18080   # websocat <-> caddy محلي بس
SSH_TARGET="127.0.0.1:22"

if ss -ltn "sport = :$WS_PORT" | grep -q LISTEN; then
  echo "⚠ البورت $WS_PORT مستخدم بالفعل:"
  ss -ltnp "sport = :$WS_PORT"
  exit 1
fi

apt-get update -y
apt-get install -y curl jq debian-keyring debian-archive-keyring apt-transport-https

# ---- 1) websocat (جسر WebSocket <-> TCP خام) ----
echo "بنجيب آخر إصدار من websocat..."
WS_URL=$(curl -s https://api.github.com/repos/vi/websocat/releases/latest \
  | jq -r '.assets[] | select(.name | test("x86_64-unknown-linux-musl$")) | .browser_download_url' | head -1)
if [ -z "$WS_URL" ] || [ "$WS_URL" = "null" ]; then
  echo "❌ ما لقيتش رابط التنزيل تلقائي. روح https://github.com/vi/websocat/releases ونزّل"
  echo "   النسخة x86_64-unknown-linux-musl بنفسك في /usr/local/bin/websocat ورجّع شغّل السكريبت."
  exit 1
fi
curl -fsSL "$WS_URL" -o /usr/local/bin/websocat
chmod +x /usr/local/bin/websocat

cat > /etc/systemd/system/ws-bridge.service <<EOF
[Unit]
Description=websocat bridge (local WS -> SSH) for SNI Tunnel
After=network.target

[Service]
ExecStart=/usr/local/bin/websocat --binary ws-listen:127.0.0.1:${LOCAL_BRIDGE_PORT} tcp:${SSH_TARGET}
DynamicUser=yes
Restart=on-failure
RestartSec=2

[Install]
WantedBy=multi-user.target
EOF

# ---- 2) Caddy (TLS حقيقي + reverse proxy للمسار) ----
if ! command -v caddy >/dev/null; then
  apt-get install -y gnupg
  curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' \
    | gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
  curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' \
    > /etc/apt/sources.list.d/caddy-stable.list
  apt-get update -y
  apt-get install -y caddy
fi

mkdir -p /etc/caddy
cat > /etc/caddy/Caddyfile <<EOF
{
    # مش محتاجين HTTP/3 (QUIC) هنا، وده بيمنع تعارض على بورت UDP ${WS_PORT}
    servers {
        protocols h1 h2
    }
    # مش محتاجين سيرفر HTTP على بورت 80 لإعادة التوجيه — ده البورت مستخدم من حاجة تانية
    auto_https disable_redirects
}

${DOMAIN}:${WS_PORT} {
    tls internal
    @tun path ${WS_PATH}
    handle @tun {
        reverse_proxy 127.0.0.1:${LOCAL_BRIDGE_PORT}
    }
    handle {
        respond "Not Found" 404
    }
}
EOF

systemctl daemon-reload
systemctl enable --now ws-bridge
systemctl restart caddy
systemctl enable caddy

if command -v ufw >/dev/null && ufw status | grep -q active; then
  ufw allow ${WS_PORT}/tcp
fi

sleep 2
echo
systemctl --no-pager status ws-bridge | head -n 5
systemctl --no-pager status caddy | head -n 5

cat <<EOF

✅ الجسر شغّال محلياً على السيرفر (بورت ${WS_PORT}, مسار ${WS_PATH}).

الخطوات اليدوية الباقية — لازم تتعمل من لوحة تحكم Cloudflare (مش من هنا):

1) ضيف الدومين ${DOMAIN} لحسابك على Cloudflare (لو لسه مش مضاف).
2) اعمل DNS record من نوع A بيشاور على IP السيرفر ده (77.216.199.156)،
   والسحابة لازم تبقى برتقالي (Proxied) — ده أهم حاجة، لأن هو اللي بيخبّي الـ IP.
3) من SSL/TLS settings، اختار وضع "Full" (مش "Full (strict)" دلوقتي، لأن
   الشهادة على السيرفر داخلية/ذاتية التوقيع من Caddy — ممكن نرقّيها لاحقاً
   لـ Origin CA certificate من نفس اللوحة لو حبيت Full Strict).
4) تأكد إن بورت ${WS_PORT} HTTPS مفعّل ومسموح في خطتك (مجاني بيدعمه عادةً).

بعد كده رابط الـ WebSocket اللي تحطه في التطبيق:

   wss://${DOMAIN}:${WS_PORT}${WS_PATH}

جرّبه بالأمر ده من أي جهاز بعد ما تخلّص خطوات Cloudflare (محتاج websocat أو curl بيدعم websocket):
   curl -i -N -H "Connection: Upgrade" -H "Upgrade: websocket" \\
     -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: dGVzdA==" \\
     https://${DOMAIN}:${WS_PORT}${WS_PATH}
EOF
