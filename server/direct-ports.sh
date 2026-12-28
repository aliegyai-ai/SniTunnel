#!/bin/bash
# 2.82 — منافذ إضافية للطرق المباشرة (Reality وSSH-TLS): كلها بتتحوّل لـ TCP 443 (nginx SNI-mux)، زي تنقّل
# بورتات Hysteria2 بس لـ TCP. مستكشف المسارات بيجرّب Reality على المنافذ دي (وعلى 2053 2083 2087 2096 من setup-cf-ports.sh)،
# فلو الشبكة بتقفل 443 المباشر ممكن واحد منهم يعدّي.
#
# اختيار المنافذ: منافذ خدمات الموبايلات بتعتمد عليها فالشبكات نادراً ما تقفلها —
#   5228 (إشعارات جوجل FCM)  5223 (إشعارات أبل)  993 995 465 587 (الإيميل المشفّر)  8883 (MQTT المشفّر)
# أي منفذ فيه برنامج شغّال على الخادم بيتساب (التحويل كان هيخطف الترافيك بتاعه).
#
# الاستخدام (على الخادم، root):
#   bash direct-ports.sh            تفعيل
#   bash direct-ports.sh --status   عرض الحالة
#   bash direct-ports.sh --revert   إلغاء كل حاجة (يرجّع زي ما كان)
#
# ⚠ ده بيغيّر iptables على الخادم — شغّله بإيدك بعد ما تقراه. التطبيق مابيشغّلوش لوحده.
set -e
PORTS="${PORTS:-5228 5223 993 995 465 587 8883}"
SVC=snitunnel-direct-ports
RULES=/usr/local/sbin/snitunnel-direct-ports
G='\033[0;32m'; Y='\033[1;33m'; R='\033[0;31m'; N='\033[0m'
[ "$EUID" -ne 0 ] && { echo -e "${R}لازم root${N}"; exit 1; }
command -v iptables >/dev/null || { apt-get update -qq; apt-get install -y -qq iptables; }

write_rules() {
cat > "$RULES" <<EOF
#!/bin/bash
# \$1 = add | del
op=\${1:-add}
for p in $PORTS; do
  if [ "\$op" = add ]; then iptables -t nat -C PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 443 2>/dev/null || iptables -t nat -A PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 443
  else while iptables -t nat -D PREROUTING -p tcp --dport \$p -j REDIRECT --to-ports 443 2>/dev/null; do :; done; fi
done
EOF
chmod +x "$RULES"
}

status() {
  echo -e "${Y}تحويلات المنافذ المباشرة الحالية:${N}"
  iptables -t nat -S PREROUTING | grep -E "REDIRECT --to-ports 443" || echo "  (مفيش)"
  echo -e "${Y}اللي ماسك 443:${N}"
  ss -ltnp | grep -E ':443\s' | awk '{print "  "$4"  "$6}'
}

case "${1:-}" in
  --revert)
    [ -x "$RULES" ] && "$RULES" del || true
    systemctl disable --now $SVC 2>/dev/null || true
    rm -f /etc/systemd/system/$SVC.service "$RULES"; systemctl daemon-reload
    echo -e "${G}اتلغى التحويل — رجعنا زي ما كنا${N}"; status; exit 0;;
  --status) status; exit 0;;
esac

# لازم حد يكون شغّال على 443 أصلاً (nginx SNI-mux)
ss -ltn | grep -qE ':443\s' || { echo -e "${R}مفيش حاجة شغّالة على 443 — وقفت${N}"; exit 1; }

# أي منفذ فيه برنامج شغّال نسيبه
busy=""
for p in $PORTS; do ss -ltn | grep -qE ":$p\s" && busy="$busy $p"; done
if [ -n "$busy" ]; then
  echo -e "${Y}المنافذ دي فيها برامج شغّالة، هسيبها:$busy${N}"
  for p in $busy; do PORTS=$(echo " $PORTS " | sed "s/ $p / /"); done
fi
PORTS=$(echo $PORTS)
[ -z "$PORTS" ] && { echo -e "${R}مفيش منفذ فاضي من القايمة — وقفت${N}"; exit 1; }

write_rules
"$RULES" add

cat > /etc/systemd/system/$SVC.service <<EOF
[Unit]
Description=SNI Tunnel: extra direct TCP ports -> 443 (Reality / SSH-TLS)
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
echo -e "${G} اتفتحت المنافذ المباشرة الإضافية ✓${N}"
echo -e "  →443: $PORTS"
echo -e " لو فيه جدار حماية (ufw) شغّال، افتحها:  for p in $PORTS; do ufw allow \$p/tcp; done"
echo -e " مستكشف المسارات هيجرّب Reality عليها لوحده."
echo -e " للإلغاء:  bash direct-ports.sh --revert"
echo -e "${G}======================================================${N}"
status
