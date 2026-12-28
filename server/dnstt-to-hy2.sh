#!/usr/bin/env bash
# يوقّف DNSTT ويدّي بورته (UDP 53) لـ Hysteria2.
#
# التشغيل (على السيرفر كـ root):
#   bash <(curl -fsSL https://raw.githubusercontent.com/aliegyai-ai/SniTunnel/main/server/dnstt-to-hy2.sh)
# للرجوع (DNSTT يرجع زي ما كان، وHysteria2 يسيب 53):
#   bash <(curl -fsSL https://raw.githubusercontent.com/aliegyai-ai/SniTunnel/main/server/dnstt-to-hy2.sh) --undo
#
# اللي بيحصل:
#  1) خدمات dnstt بتقف ومابتشتغلش تلقائياً بعد الريستارت (مش بتتمسح — الملفات والمفاتيح زي ما هي)
#  2) قواعد iptables القديمة اللي بتحوّل UDP 53 (لـ dnstt) بتتشال، وبتتحفظ نسخة منها للرجوع
#  3) UDP 53 بيتحوّل لـ Hysteria2 (UDP 443) بنفس خدمة hy2-hop، فالقاعدة بتفضل بعد الريستارت
#
# ⚠️ Hysteria2 على 53 بيكلّم السيرفر مباشرة — لو شركة الاتصالات بتحوّل كل UDP 53 لسيرفر DNS بتاعها
#    مش هيوصل. جرّبه من التطبيق (Hysteria2 بورت 53) قبل ما تعتمد عليه.
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "لازم root — شغّله على السيرفر مش على الموبايل"; exit 1; }

DIR=/etc/hysteria
EXTRA="$DIR/extra-ports"
SAVED="$DIR/dnstt-nat-rules.saved"
HOP_RANGE_DEFAULT="20000:40000"

# الوحدات اللي اسمها فيه dnstt
units() { systemctl list-unit-files --type=service --no-legend 2>/dev/null | awk '{print $1}' | grep -i dnstt || true; }

# سكربت hy2-hop الجديد: مدى التنقّل + أي بورتات إضافية من $EXTRA (سطر لكل بورت)
write_hop() {
cat > /usr/local/sbin/hy2-hop.sh <<'HOP'
#!/bin/sh
RANGE="$1"
IF=$(ip route show default | awk '{print $5; exit}')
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
}

IF=$(ip route show default | awk '{print $5; exit}')

if [ "${1:-}" = "--undo" ]; then
  echo "↩ رجوع: Hysteria2 يسيب 53، وDNSTT يرجع"
  rm -f "$EXTRA"
  for T in iptables ip6tables; do
    command -v "$T" >/dev/null 2>&1 || continue
    while "$T" -t nat -D PREROUTING -i "$IF" -p udp --dport 53 -j REDIRECT --to-ports 443 2>/dev/null; do :; done
  done
  if [ -f "$SAVED" ]; then
    while IFS= read -r rule; do
      [ -n "$rule" ] || continue
      # shellcheck disable=SC2086
      iptables -t nat $rule 2>/dev/null || true
    done < "$SAVED"
    echo "• رجّعت قواعد DNSTT القديمة من $SAVED"
  fi
  for u in $(units); do systemctl enable "$u" >/dev/null 2>&1 || true; systemctl restart "$u" || true; echo "• $u: $(systemctl is-active "$u")"; done
  echo "✅ DNSTT رجع. (لو كانت قواعده بتضيع بعد الريستارت قبل كده، هتفضل كده)"
  exit 0
fi

command -v hysteria >/dev/null 2>&1 || [ -f "$DIR/config.yaml" ] || { echo "!! Hysteria2 مش متسطّب — شغّل hy2-setup.sh الأول"; exit 1; }
systemctl is-active --quiet hysteria-server || { echo "!! hysteria-server مش شغّال — شغّله الأول (systemctl status hysteria-server)"; exit 1; }

# 1) إيقاف DNSTT
U=$(units)
if [ -n "$U" ]; then
  for u in $U; do systemctl disable --now "$u" >/dev/null 2>&1 || true; echo "• وقّفت $u (مابيشتغلش بعد الريستارت)"; done
fi
pkill -x dnstt-server 2>/dev/null && echo "• قفلت عملية dnstt-server" || true

# 2) قواعد UDP 53 القديمة (غالباً 53 → 5300 لـ dnstt): نحفظها ونشيلها
OLD=$(iptables -t nat -S PREROUTING 2>/dev/null | grep -E -- '-p udp .*--dport 53( |$)' | grep -v -- '--to-ports 443' || true)
if [ -n "$OLD" ]; then
  echo "$OLD" > "$SAVED"
  while IFS= read -r rule; do
    # shellcheck disable=SC2086
    iptables -t nat ${rule/-A /-D } 2>/dev/null || true
  done <<< "$OLD"
  echo "• شلت قواعد UDP 53 القديمة (محفوظة في $SAVED)"
fi
if ss -Hlun 'sport = :53' 2>/dev/null | grep -v '127.0.0' | grep -q .; then
  echo "!! فيه برنامج تاني لسه بيسمع على UDP 53 (غير المحلي):"; ss -lunp 'sport = :53'
  echo "   التحويل هيشتغل برضه لأنه بيحصل قبل ما الحزمة توصل للبرنامج."
fi

# 3) UDP 53 → Hysteria2
mkdir -p "$DIR"; echo 53 > "$EXTRA"
write_hop
RANGE=$(sed -n 's/^ExecStart=\/usr\/local\/sbin\/hy2-hop.sh //p' /etc/systemd/system/hy2-hop.service 2>/dev/null | head -1)
RANGE=${RANGE:-$HOP_RANGE_DEFAULT}
if [ ! -f /etc/systemd/system/hy2-hop.service ]; then
cat > /etc/systemd/system/hy2-hop.service <<UNIT
[Unit]
Description=Hysteria2 port hopping (UDP $RANGE + extra ports -> 443)
After=network-online.target
Wants=network-online.target
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/hy2-hop.sh $RANGE
RemainAfterExit=yes
[Install]
WantedBy=multi-user.target
UNIT
fi
systemctl daemon-reload
systemctl enable hy2-hop >/dev/null 2>&1 || true
systemctl restart hy2-hop
ufw allow 53/udp >/dev/null 2>&1 || true

# تأكيد
echo
if iptables -t nat -S PREROUTING 2>/dev/null | grep -E -- '--dport 53 ' | grep -q -- '--to-ports 443'; then
  echo "✅ UDP 53 بيروح لـ Hysteria2 (UDP 443) — وDNSTT واقف"
  echo "   في التطبيق: طريقة Hysteria2 بنفس البيانات وبورت 53، أو سيب مستكشف المسارات يجرّبها."
else
  echo "!! قاعدة UDP 53 مااتضافتش — شغّل: systemctl status hy2-hop"; exit 1
fi
for u in $U; do echo "• $u: $(systemctl is-active "$u" 2>/dev/null || true)"; done
