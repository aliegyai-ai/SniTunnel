#!/usr/bin/env bash
# Hysteria2 على السيرفر: QUIC على UDP 443 (نفس شكل يوتيوب) — مالوش دعوة بـ nginx (اللي على TCP 443).
#
# التشغيل:   bash hy2-setup.sh            (أول مرة، أو لتغيير الباسوورد)
#            bash hy2-setup.sh --keep     (يعيد التشغيل بنفس الباسوورد والشهادة)
#
# في الآخر بيطبع PASSWORD و PIN — الصقهم في التطبيق (Server Profile → Hysteria2).
# ماتبعتش الباسوورد لحد وماتصوّروش.
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "لازم root — شغّله على السيرفر مش على الموبايل"; exit 1; }

DIR=/etc/hysteria
KEEP=0; [ "${1:-}" = "--keep" ] && KEEP=1

# 1) تسطيب البرنامج (لو مش موجود) — السكريبت الرسمي
if ! command -v hysteria >/dev/null 2>&1; then
  echo "== تسطيب Hysteria2"
  bash <(curl -fsSL https://get.hy2.sh/)
fi
mkdir -p "$DIR"

# 2) الشهادة: self-signed باسم يوتيوب — التطبيق بيتحقق منها بالبصمة (PIN)
if [ ! -s "$DIR/cert.pem" ] || [ ! -s "$DIR/key.pem" ]; then
  echo "== شهادة جديدة"
  openssl req -x509 -nodes -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 \
    -keyout "$DIR/key.pem" -out "$DIR/cert.pem" -days 3650 -subj "/CN=www.youtube.com" 2>/dev/null
fi
chown hysteria:hysteria "$DIR/key.pem" "$DIR/cert.pem" 2>/dev/null || chmod 644 "$DIR/key.pem" "$DIR/cert.pem"

# 3) الباسوورد: جديد إلا لو --keep وفيه باسوورد قديم
OLD=$(grep -A3 '^auth:' "$DIR/config.yaml" 2>/dev/null | sed -n 's/^ *password: *//p' | head -1 || true)
if [ "$KEEP" = 1 ] && [ -n "$OLD" ]; then PW="$OLD"; else PW=$(openssl rand -hex 16); fi

cat > "$DIR/config.yaml" <<EOF
listen: :443
tls:
  cert: $DIR/cert.pem
  key: $DIR/key.pem
auth:
  type: password
  password: $PW
masquerade:
  type: proxy
  proxy:
    url: https://www.bing.com/
    rewriteHost: true
EOF

# 4) الجدار الناري + إعادة التشغيل (restart مش enable --now — عشان الإعداد الجديد يتطبّق لو كان شغّال)
ufw allow 443/udp >/dev/null 2>&1 || true
systemctl enable hysteria-server >/dev/null 2>&1 || true
systemctl restart hysteria-server
sleep 2

if ! systemctl is-active --quiet hysteria-server; then
  echo "!! hysteria-server ماقامش — آخر السجل:"
  journalctl -u hysteria-server -n 15 --no-pager
  exit 1
fi
ss -lunp | grep -q ':443 ' || { echo "!! مفيش حد بيسمع على UDP 443"; exit 1; }

PIN=$(openssl x509 -in "$DIR/cert.pem" -noout -fingerprint -sha256 | cut -d= -f2)
echo
echo "✅ Hysteria2 شغّال على UDP 443"
echo "PASSWORD=$PW"
echo "PIN=$PIN"
echo "الصقهم في التطبيق: Server Profile → Hysteria2 (ماتصوّرش الشاشة دي)."
