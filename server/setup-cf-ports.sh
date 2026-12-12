#!/bin/bash
# فتح باقي بورتات Cloudflare على السيرفر من غير ما نلمس nginx/Xray/Caddy:
#   بورتات HTTP  (8080 8880 2052 2082 2086 2095) → نفس اللي على 80
#   بورتات HTTPS (2053 2083 2087 2096)           → نفس اللي على 443
#   8443 متسابة لأن Caddy ماسكها.
# الاستخدام:  bash setup-cf-ports.sh           (تفعيل)
#             bash setup-cf-ports.sh --revert  (إلغاء كل حاجة)
#             bash setup-cf-ports.sh --status  (عرض الحالة)
set -e
HTTP_PORTS="8080 8880 2052 2082 2086 2095"
TLS_PORTS="2053 2083 2087 2096"
SVC=snitunnel-cf-ports
RULES=/usr/local/sbin/snitunnel-cf-ports
G='\033[0;32m'; Y='\033[1;33m'; R='\033[0;31m'; N='\033[0m'
[ "$EUID" -ne 0 ] && { echo -e "${R}لازم root${N}"; exit 1; }
command -v iptables >/dev/null || { apt-get update -qq; apt-get install -y -qq iptables; }

# التحويل جوه السيرفر: REDIRECT في PREROUTING (الجاي من بره) — بعده الباكت بتوصل لـ 80/443 المفتوحين أصلاً
write_rules() {
cat > "$RULES" <<EOF
#!/bin/bash
# $1 = add | del
op=\${1:-add}
for p in $HTTP_PORTS; do
  if [ "\$op" = add ]; then iptables -t nat -C PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 80 2>/dev/null || iptables -t nat -A PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 80
  else while iptables -t nat -D PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 80 2>/dev/null; do :; done; fi
done
for p in $TLS_PORTS; do
  if [ "\$op" = add ]; then iptables -t nat -C PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 443 2>/dev/null || iptables -t nat -A PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 443
  else while iptables -t nat -D PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 443 2>/dev/null; do :; done; fi
done
EOF
chmod +x "$RULES"
}

status() {
  echo -e "${Y}التحويلات الحالية:${N}"
  iptables -t nat -S PREROUTING | grep -E "REDIRECT --to-ports (80|443)" || echo "  (مفيش)"
  echo -e "${Y}اللي ماسك 80 و443:${N}"
  ss -ltnp | grep -E ':(80|443)\s' | awk '{print "  "$4"  "$6}'
}

case "${1:-}" in
  --revert)
    [ -x "$RULES" ] && "$RULES" del || true
    systemctl disable --now $SVC 2>/dev/null || true
    rm -f /etc/systemd/system/$SVC.service "$RULES"; systemctl daemon-reload
    echo -e "${G}اتلغى كل التحويل — رجعنا زي ما كنا${N}"; status; exit 0;;
  --status) status; exit 0;;
esac

# لازم حد يكون شغّال على 80 و443 أصلاً
ss -ltn | grep -qE ':80\s' || { echo -e "${R}مفيش حاجة شغّالة على 80 — وقفت${N}"; exit 1; }
ss -ltn | grep -qE ':443\s' || { echo -e "${R}مفيش حاجة شغّالة على 443 — وقفت${N}"; exit 1; }

# لو بورت من دول مستخدم فعلاً على السيرفر، نسيبه
busy=""
for p in $HTTP_PORTS $TLS_PORTS; do ss -ltn | grep -qE ":$p\s" && busy="$busy $p"; done
if [ -n "$busy" ]; then
  echo -e "${Y}البورتات دي فيها برامج شغّالة، هسيبها:$busy${N}"
  for p in $busy; do HTTP_PORTS=$(echo " $HTTP_PORTS " | sed "s/ $p / /"); TLS_PORTS=$(echo " $TLS_PORTS " | sed "s/ $p / /"); done
fi

write_rules
"$RULES" add

cat > /etc/systemd/system/$SVC.service <<EOF
[Unit]
Description=SNI Tunnel: extra Cloudflare ports -> 80/443
After=network-online.target
[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=$RULES add
ExecStop=$RULES del
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload; systemctl enable -q $SVC; systemctl start $SVC

echo ""
echo -e "${G}======================================================${N}"
echo -e "${G} اتفتحت بورتات Cloudflare الإضافية ✓${N}"
echo -e "  HTTP  →80 :${HTTP_PORTS}"
echo -e "  HTTPS →443:${TLS_PORTS}"
echo -e "  8443 متسابة لـ Caddy."
echo -e " الاختبار من التطبيق: Scanner → Scan Ports (أو Auto Setup)."
echo -e " (الاختبار من جوه السيرفر نفسه مش بيعدّي على التحويل، فمالوش معنى)"
echo -e " للإلغاء:  bash setup-cf-ports.sh --revert"
echo -e "${G}======================================================${N}"
status
