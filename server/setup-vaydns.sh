#!/usr/bin/env bash
# =============================================================================
# setup-vaydns.sh — نفق DNS محسّن (VayDNS) كبديل أثبت وأسرع من DNSTT
# -----------------------------------------------------------------------------
# VayDNS فرع محسّن من dnstt: KCP/smux، إعادة اتصال تلقائية، DoH/DoT/UDP،
# وتمويه بصمة TLS. بيشتغل في userspace وبيوصل بورت TCP محلي على الموبايل
# ببورت TCP على السيرفر (هنا SSH على 127.0.0.1:22) عن طريق استعلامات DNS.
#
# بياخد UDP 53 عن طريق توجيه iptables على الكارت الخارجي بس — مش بيلمس
# الـ resolver الداخلي للسيرفر (systemd-resolved على 127.0.0.53).
#
# تشغيل:   sudo bash setup-vaydns.sh
# أو:      sudo bash setup-vaydns.sh  v.snitunnel.site  127.0.0.1:22
# -----------------------------------------------------------------------------
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root:  sudo bash setup-vaydns.sh"; exit 1; fi

# ---------- إعدادات ----------
DOMAIN="${1:-v.snitunnel.site}"      # الدومين المفوّض للنفق (NS)
UPSTREAM="${2:-127.0.0.1:22}"        # الوجهة: سيرفر SSH المحلي
LISTEN_PORT="${LISTEN_PORT:-5300}"   # بورت غير محجوز بنسمع عليه (53 بيتوجّه له)
VAYDNS_TAG="v0.2.8"                  # إصدار مثبّت
GO_VER="1.24.7"
ETC="/etc/vaydns"
BIN="/usr/local/bin/vaydns-server"

# أول label = مضيف الـ glue، والباقي = الدومين الأساسي
BASE="${DOMAIN#*.}"                  # snitunnel.site
GLUE="vns.${BASE}"                   # A record بيشاور على IP السيرفر

echo "──────────────────────────────────────────────"
echo " VayDNS setup"
echo " النفق (NS):   $DOMAIN"
echo " الـ glue (A): $GLUE"
echo " الوجهة:       $UPSTREAM"
echo "──────────────────────────────────────────────"

# ---------- IP العام والكارت الخارجي ----------
EXT_IF="$(ip route show default 2>/dev/null | awk '/default/{print $5; exit}')"
[ -z "$EXT_IF" ] && EXT_IF="eth0"
IP="$(curl -4 -fsS --max-time 10 https://api.ipify.org 2>/dev/null || true)"
[ -z "$IP" ] && IP="$(ip -4 addr show "$EXT_IF" 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -1)"
echo "كارت خارجي: $EXT_IF   |   IP: ${IP:-غير معروف}"

# ---------- التأكد إن UDP 53 العام مش ماسكه برنامج تاني ----------
# الـ resolver الداخلي (127.0.0.53 / 127.0.0.54) على loopback ومش بيتأثر بالتوجيه.
# لو حاجة ماسكة الـ 53 على عنوان عام، نوقف ونسأل.
PUB53="$(ss -Hlun "sport = :53" 2>/dev/null | awk '$4 !~ /^127\./ && $4 !~ /^\[::1\]/ {print}' || true)"
if [ -n "$PUB53" ]; then
  echo "⚠ فيه برنامج ماسك UDP 53 على عنوان عام:"
  echo "$PUB53"
  echo "ابعتلي الكلام ده قبل ما نكمّل."
  exit 1
fi

# ---------- أدوات ----------
export DEBIAN_FRONTEND=noninteractive
apt-get update -y >/dev/null
apt-get install -y curl git iptables >/dev/null

# ---------- Go (لو مش موجود) ----------
if ! command -v go >/dev/null 2>&1 && [ ! -x /usr/local/go/bin/go ]; then
  echo "بنزّل Go $GO_VER …"
  curl -4 -fsSL "https://go.dev/dl/go${GO_VER}.linux-amd64.tar.gz" -o /tmp/go.tgz
  rm -rf /usr/local/go && tar -C /usr/local -xzf /tmp/go.tgz && rm -f /tmp/go.tgz
fi
export PATH="/usr/local/go/bin:$PATH"
go version

# ---------- بناء vaydns-server ----------
echo "بنجيب ونبني VayDNS $VAYDNS_TAG …"
rm -rf /tmp/vaydns-src
git clone -q --depth 1 --branch "$VAYDNS_TAG" https://github.com/net2share/vaydns.git /tmp/vaydns-src
( cd /tmp/vaydns-src && CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o "$BIN" ./vaydns-server )
echo "اتبنى: $("$BIN" -v 2>/dev/null || echo ok)"

# ---------- مستخدم خاص بالخدمة (من غير صلاحيات root) ----------
id -u vaydns >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin vaydns

# ---------- المفاتيح ----------
mkdir -p "$ETC"
if [ ! -f "$ETC/server.key" ]; then
  "$BIN" -gen-key -privkey-file "$ETC/server.key" -pubkey-file "$ETC/server.pub" >/dev/null
fi
chown -R vaydns:vaydns "$ETC"
chmod 700 "$ETC"; chmod 600 "$ETC/server.key"; chmod 644 "$ETC/server.pub"
PUBKEY="$(tr -d ' \n' < "$ETC/server.pub")"

# ---------- خدمة systemd ----------
cat > /etc/systemd/system/vaydns-server.service <<EOF
[Unit]
Description=VayDNS tunnel server
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=$BIN -udp 0.0.0.0:$LISTEN_PORT -privkey-file $ETC/server.key -domain $DOMAIN -upstream $UPSTREAM -log-level info
Restart=always
RestartSec=3
User=vaydns
Group=vaydns
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
ReadOnlyPaths=$ETC

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now vaydns-server >/dev/null
sleep 1
systemctl is-active --quiet vaydns-server && echo "✔ الخدمة شغّالة" || { echo "✘ الخدمة مش شغّالة:"; journalctl -u vaydns-server -n 20 --no-pager; exit 1; }

# ---------- توجيه UDP 53 → 5300 على الكارت الخارجي بس ----------
# اقبل البورت الداخلي
iptables -C INPUT -p udp --dport "$LISTEN_PORT" -j ACCEPT 2>/dev/null || iptables -I INPUT -p udp --dport "$LISTEN_PORT" -j ACCEPT
# وجّه 53 الجايه من النت للبورت بتاعنا (مش بيلمس 127.0.0.53)
iptables -t nat -C PREROUTING -i "$EXT_IF" -p udp --dport 53 -j REDIRECT --to-ports "$LISTEN_PORT" 2>/dev/null \
  || iptables -t nat -I PREROUTING -i "$EXT_IF" -p udp --dport 53 -j REDIRECT --to-ports "$LISTEN_PORT"

# حفظ القواعد عشان تفضل بعد الريستارت
apt-get install -y iptables-persistent >/dev/null 2>&1 || true
if command -v netfilter-persistent >/dev/null 2>&1; then
  netfilter-persistent save >/dev/null 2>&1 || true
else
  mkdir -p /etc/iptables && iptables-save > /etc/iptables/rules.v4 2>/dev/null || true
fi

# ---------- اختبار محلي سريع ----------
echo "اختبار محلي …"
if command -v dig >/dev/null 2>&1; then
  dig @127.0.0.1 -p "$LISTEN_PORT" "test.${DOMAIN}" TXT +short +time=2 +tries=1 >/dev/null 2>&1 \
    && echo "✔ السيرفر بيرد على استعلامات $DOMAIN" || echo "… (الرد الفاضي طبيعي قبل ضبط الـ DNS)"
fi

cat <<EOF

════════════════════════════════════════════════════════════
 ✅ VayDNS اتظبط. دلوقتي محتاج تضيف سجلين DNS في Cloudflare:
════════════════════════════════════════════════════════════

 لازم الاتنين يكونوا "DNS only" (السحابة رمادية مش برتقالي):

   1) Type: A      Name: vns        Content: $IP
   2) Type: NS     Name: v          Content: $GLUE

 (يعني الـ glue = $GLUE بيشاور على $IP،
  والدومين $DOMAIN مفوّض للسيرفر ده كـ nameserver)

────────────────────────────────────────────────────────────
 إعدادات التطبيق (بروتوكول VayDNS الجديد):

   Mode:        UDP  (أو DoH وقت الحجب الشديد)
   Resolver:    auto   (أو 8.8.8.8:53)
   Domain:      $DOMAIN
   Public Key:  $PUBKEY
────────────────────────────────────────────────────────────
 بعد ضبط الـ DNS (بياخد لحد ٥ دقايق):
   dig @8.8.8.8 test.$DOMAIN TXT     # المفروض يرجّع رد من السيرفر

 حالة الخدمة:  systemctl status vaydns-server
 السجلات:      journalctl -u vaydns-server -f
════════════════════════════════════════════════════════════
EOF
