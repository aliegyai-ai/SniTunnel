#!/usr/bin/env bash
# Hysteria2 على السيرفر: QUIC على UDP 443 (نفس شكل يوتيوب) — مالوش دعوة بـ nginx (اللي على TCP 443).
#
# التشغيل:   bash hy2-setup.sh            (أول مرة، أو لتغيير الباسوورد)
#            bash hy2-setup.sh --keep     (يعيد التشغيل بنفس الباسوورد والشهادة)
#
# تنقّل البورتات (Port Hopping): أي بورت UDP من 20000 لـ 40000 بيتحوّل لـ 443 (iptables)،
# والتطبيق بيغيّر البورت كل 20-60 ثانية — لو بورت اتحجب الاتصال يكمّل.
# لتغيير المدى:  HOP_RANGE=30000:35000 bash hy2-setup.sh
#
# في الآخر بيطبع PASSWORD و PIN و HOP — الصقهم في التطبيق (Server Profile → Hysteria2).
# ماتبعتش الباسوورد لحد وماتصوّروش.
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "لازم root — شغّله على السيرفر مش على الموبايل"; exit 1; }

DIR=/etc/hysteria
KEEP=0; [ "${1:-}" = "--keep" ] && KEEP=1
HOP_RANGE="${HOP_RANGE:-20000:40000}"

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

cat > "$DIR/config.yaml" <<CFG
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
# 2.99.6: الهاتف وهو نايم مابيبعتش إشارات — 30 ثانية (الافتراضي) كانت بتقفل الاتصال ← reset أول ما يصحى.
# 120 ثانية أقصى قيمة مسموحة، والتطبيق بيطلب نفس القيمة (المهلة الفعلية = الأقل بين الطرفين)
quic:
  maxIdleTimeout: 120s
CFG

# 4) تنقّل البورتات: خدمة بتضيف قاعدة التحويل عند كل تشغيل للسيرفر (ومش بتكررها)
cat > /usr/local/sbin/hy2-hop.sh <<'HOP'
#!/bin/sh
RANGE="$1"
IF=$(ip route show default | awk '{print $5; exit}')
# بورتات إضافية (سطر لكل بورت) — مثلاً 53 بعد dnstt-to-hy2.sh
PORTS="$RANGE"
[ -f /etc/hysteria/extra-ports ] && PORTS="$PORTS $(grep -E '^[0-9]+$' /etc/hysteria/extra-ports | tr '\n' ' ')"
for T in iptables ip6tables; do
  command -v "$T" >/dev/null 2>&1 || continue
  for P in $PORTS; do
    "$T" -t nat -C PREROUTING -i "$IF" -p udp --dport "$P" -j REDIRECT --to-ports 443 2>/dev/null ||
      "$T" -t nat -A PREROUTING -i "$IF" -p udp --dport "$P" -j REDIRECT --to-ports 443 2>/dev/null || true
  done
done
HOP
chmod +x /usr/local/sbin/hy2-hop.sh
cat > /etc/systemd/system/hy2-hop.service <<UNIT
[Unit]
Description=Hysteria2 port hopping (UDP $HOP_RANGE -> 443)
After=network-online.target
Wants=network-online.target
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/hy2-hop.sh $HOP_RANGE
RemainAfterExit=yes
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable hy2-hop >/dev/null 2>&1 || true
systemctl restart hy2-hop
ufw allow "$HOP_RANGE/udp" >/dev/null 2>&1 || true

# 5) الجدار الناري + إعادة التشغيل (restart مش enable --now — عشان الإعداد الجديد يتطبّق لو كان شغّال)
ufw allow 443/udp >/dev/null 2>&1 || true
systemctl enable hysteria-server >/dev/null 2>&1 || true
systemctl restart hysteria-server
systemctl try-restart snitunnel-witness >/dev/null 2>&1 || true   # الشاهد (#100) مفتاحه مشتق من السر اللي هنا
sleep 2

if ! systemctl is-active --quiet hysteria-server; then
  echo "!! hysteria-server ماقامش — آخر السجل:"
  journalctl -u hysteria-server -n 15 --no-pager
  exit 1
fi
ss -lunp | grep -q ':443 ' || { echo "!! مفيش حد بيسمع على UDP 443"; exit 1; }
iptables -t nat -S PREROUTING 2>/dev/null | grep -q -- "--dport $HOP_RANGE" || echo "!! قاعدة تنقّل البورتات مااتضافتش — شغّل: systemctl status hy2-hop"

PIN=$(openssl x509 -in "$DIR/cert.pem" -noout -fingerprint -sha256 | cut -d= -f2)
echo
echo "✅ Hysteria2 شغّال على UDP 443 + تنقّل البورتات ${HOP_RANGE/:/-}"
echo "PASSWORD=$PW"
echo "PIN=$PIN"
echo "HOP=${HOP_RANGE/:/-}"
echo "الصقهم في التطبيق: Server Profile → Hysteria2 (ماتصوّرش الشاشة دي)."
