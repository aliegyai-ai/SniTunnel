#!/usr/bin/env bash
# slipstream على الخادم — نفق DNS فوق QUIC (problems.md #94، المرحلة 1: للقياس من أداة «اختبار نفق DNS»)
#
# بيعمل إيه:
#   1) بيشيل تحويل UDP 53 → Hysteria2 (اللي عمله dnstt-to-hy2.sh — Hysteria2 على 53 فشل 5 من 5)، وبيحفظ إنه كان موجود.
#   2) بينزّل slipstream-server (لينكس) من إصدارات GitHub بتاعة المشروع، ويتأكد من الـ sha256.
#   3) خدمة slipstream على UDP 53: الخادم الرسمي (authoritative) للنطاق t.snitunnel.site، وبيوصّل النفق على SSH
#      بتاع الخادم (127.0.0.1) — فمفيش بروكسي مفتوح: اللي عايز يستخدم النفق لازم يدخل SSH بكلمة سر أو مفتاح.
#      بيشتغل بمستخدم مؤقت (DynamicUser) ومعاه صلاحية منفذ 53 بس.
#   4) بيفتح 53/udp في ufw (لو شغّال).
#   5) فحص: الخدمة شغّالة وبتسمع، واستعلام عشوائي عن النطاق من Google (8.8.8.8) بيوصل للخادم فعلاً.
#
#   bash slipstream-setup.sh                 ← التركيب
#   bash slipstream-setup.sh --status        ← الحالة + فحص (قراءة بس)
#   bash slipstream-setup.sh --revert        ← يشيل كل حاجة ويرجّع تحويل 53 → Hysteria2 زي ما كان
#   bash slipstream-setup.sh --domain X      ← نطاق تاني بدل t.snitunnel.site (لازم يكون NS بتاعه موجّه للخادم ده)
set -euo pipefail

REPO=aliegyai-ai/SniTunnel
ASSET=slipstream-server-linux-amd64
BIN=/usr/local/bin/slipstream-server
UNIT=/etc/systemd/system/slipstream.service
STATE=/etc/slipstream
HY_EXTRA=/etc/hysteria/extra-ports
DOMAIN=t.snitunnel.site
MODE=apply
while [ $# -gt 0 ]; do
  case "$1" in
    --status|--revert) MODE="$1";;
    --domain) DOMAIN="${2:?اكتب النطاق بعد --domain}"; shift;;
    *) echo "خيار مش معروف: $1"; exit 1;;
  esac
  shift
done
[ "$(id -u)" = 0 ] || { echo "لازم root — شغّله على الخادم"; exit 1; }

ufw_on() { command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; }
# العنوان اللي الحزم بتوصل عليه (مش 0.0.0.0: systemd-resolved ماسك 127.0.0.53:53 والربط على الكل بيتعارض معاه)
HOST=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<NF;i++) if($i=="src"){print $(i+1); exit}}')
SSH_PORT=$(sshd -T 2>/dev/null | awk '/^port /{print $2; exit}'); SSH_PORT=${SSH_PORT:-22}

nat53() { iptables -t nat -S PREROUTING 2>/dev/null | grep -E -- '-p udp .*--dport 53( |$)' || true; }

# استعلام DNS بسيط (من غير dig): بيرجّع rcode أو «لا رد»
dnsq() {
  python3 - "$1" "$2" <<'PY'
import os, socket, struct, sys
srv, name = sys.argv[1], sys.argv[2]
q = struct.pack(">HHHHHH", int.from_bytes(os.urandom(2), "big"), 0x0100, 1, 0, 0, 0)
q += b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\0" + struct.pack(">HH", 16, 1)
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.settimeout(6)
try:
    s.sendto(q, (srv, 53)); d = s.recv(4096)
    print({0: "NOERROR", 2: "SERVFAIL", 3: "NXDOMAIN", 5: "REFUSED"}.get(d[3] & 15, "rcode=%d" % (d[3] & 15)))
except Exception:
    print("لا رد")
PY
}

# استعلام عشوائي عن النطاق من Google: بنعدّ الحزم اللي وصلت UDP 53 على الخادم بقاعدة عدّ مؤقتة
check_public() {
  local label c0 c1 rc
  label="chk$(date +%s)$RANDOM.$DOMAIN"
  iptables -I INPUT 1 -p udp --dport 53 -m comment --comment slipstream-check 2>/dev/null || { echo "  (تعذّر عدّ الحزم)"; return; }
  c0=$(iptables -L INPUT 1 -v -n -x | awk 'NR==1{print $1}')
  rc=$(dnsq 8.8.8.8 "$label")
  sleep 1
  c1=$(iptables -L INPUT 1 -v -n -x | awk 'NR==1{print $1}')
  iptables -D INPUT -p udp --dport 53 -m comment --comment slipstream-check 2>/dev/null || true
  if [ "${c1:-0}" -gt "${c0:-0}" ]; then
    echo "  من برّه: استعلام عن النطاق عبر Google وصل للخادم ✓ ($((c1 - c0)) حزمة · رد Google: $rc)"
    return 0
  fi
  echo "  من برّه: استعلام عبر Google ماوصلش للخادم ✗ (رد Google: $rc)"
  echo "    راجع في Cloudflare: سجل NS لـ $DOMAIN → ns.snitunnel.site، وسجل A لـ ns.snitunnel.site = عنوان الخادم (DNS only)"
  return 1
}

status() {
  echo "── slipstream ──"
  echo "  الخدمة: $(systemctl is-active slipstream 2>/dev/null || true) · التشغيل مع الإقلاع: $(systemctl is-enabled slipstream 2>/dev/null || true)"
  [ -f "$UNIT" ] && echo "  النطاق: $(grep -o -- '--domain [^ ]*' "$UNIT" | awk '{print $2}') · الوجهة: $(grep -o -- '--target-address [^ ]*' "$UNIT" | awk '{print $2}')"
  if ss -Hlun 'sport = :53' 2>/dev/null | grep -qv '127.0.0'; then echo "  بيسمع على UDP 53 ✓"; else echo "  مفيش حاجة بتسمع على UDP 53 (غير المحلي) ✗"; fi
  if ufw_on; then
    if ufw status 2>/dev/null | grep -qE '^53/udp'; then echo "  الجدار: 53/udp مفتوح ✓"; else echo "  الجدار: 53/udp مقفول ✗"; fi
  else echo "  ufw مش شغّال"; fi
  if nat53 | grep -q -- '--to-ports 443'; then echo "  تحويل 53 → Hysteria2: لسه موجود ✗ (هيسرق الحزم قبل slipstream)"
  else echo "  تحويل 53 → Hysteria2: مش موجود ✓"; fi
  if systemctl is-active --quiet slipstream; then
    echo "  محلياً: رد الخادم على استعلام عن النطاق: $(dnsq "$HOST" "local$RANDOM.$DOMAIN")"
    check_public || true
  fi
}

if [ "$MODE" = --status ]; then status; exit 0; fi

if [ "$MODE" = --revert ]; then
  echo "↩ رجوع: slipstream يتشال، وتحويل 53 → Hysteria2 يرجع لو كان موجود"
  systemctl disable --now slipstream >/dev/null 2>&1 || true
  rm -f "$UNIT" "$BIN"; systemctl daemon-reload
  rm -rf /var/lib/private/slipstream /var/lib/slipstream
  if ufw_on; then ufw delete allow 53/udp >/dev/null 2>&1 && echo "• اتقفل 53/udp في الجدار" || true; fi
  if [ -f "$STATE/hy2-53" ]; then
    mkdir -p "$(dirname "$HY_EXTRA")"
    grep -qx 53 "$HY_EXTRA" 2>/dev/null || echo 53 >> "$HY_EXTRA"
    systemctl restart hy2-hop 2>/dev/null || true
    if ufw_on; then ufw allow 53/udp >/dev/null 2>&1 || true; fi   # dnstt-to-hy2.sh كان فاتحه
    echo "• رجع تحويل UDP 53 → Hysteria2"
  fi
  if [ -f "$STATE/nat53.saved" ]; then
    while IFS= read -r rule; do
      [ -n "$rule" ] || continue
      echo "$rule" | grep -q -- '--to-ports 443' && continue   # ده hy2-hop بيرجّعه
      # shellcheck disable=SC2086
      iptables -t nat $rule 2>/dev/null || true
    done < "$STATE/nat53.saved"
  fi
  rm -rf "$STATE"
  echo "✅ اترجع زي ما كان."
  exit 0
fi

# ---- التركيب ----
case "$(uname -m)" in x86_64) ;; *) echo "❌ المعمارية $(uname -m) — slipstream متبني لـ amd64 بس"; exit 1;; esac
[ -n "$HOST" ] || { echo "❌ مالقيتش عنوان الخادم (ip route get)"; exit 1; }
command -v python3 >/dev/null || { echo "❌ python3 مش موجود (للفحص) — apt install -y python3"; exit 1; }
mkdir -p "$STATE"

# 1) تحويل 53 → Hysteria2 (وأي تحويل قديم لـ 53) يتشال — بنحفظ اللي كان عشان --revert
OLD=$(nat53)
if [ -n "$OLD" ]; then
  [ -f "$STATE/nat53.saved" ] || echo "$OLD" > "$STATE/nat53.saved"
  echo "$OLD" | grep -q -- '--to-ports 443' && touch "$STATE/hy2-53"
fi
if grep -qx 53 "$HY_EXTRA" 2>/dev/null; then
  touch "$STATE/hy2-53"
  sed -i '/^53$/d' "$HY_EXTRA"; [ -s "$HY_EXTRA" ] || rm -f "$HY_EXTRA"
fi
for T in iptables ip6tables; do
  command -v "$T" >/dev/null 2>&1 || continue
  "$T" -t nat -S PREROUTING 2>/dev/null | grep -E -- '-p udp .*--dport 53( |$)' | while IFS= read -r rule; do
    # shellcheck disable=SC2086
    "$T" -t nat ${rule/-A /-D } 2>/dev/null || true
  done
done
[ -f "$STATE/hy2-53" ] && echo "✓ اتشال تحويل UDP 53 → Hysteria2 (محفوظ للرجوع)"
# خدمات dnstt القديمة (لو حد رجّعها) — بتمسك 53
for u in $(systemctl list-unit-files --type=service --no-legend 2>/dev/null | awk '{print $1}' | grep -i dnstt || true); do
  systemctl disable --now "$u" >/dev/null 2>&1 && echo "• وقّفت $u" || true
done
if ss -Hlunp 'sport = :53' 2>/dev/null | grep -v '127.0.0' | grep -v slipstream | grep -q .; then
  echo "❌ فيه برنامج تاني بيسمع على UDP 53:"; ss -lunp 'sport = :53'; exit 1
fi

# 2) slipstream-server من إصدارات GitHub
API=$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=30")
URL=$(echo "$API" | grep -o "https://[^\"]*/$ASSET\"" | tr -d '"' | head -1)
[ -n "$URL" ] || { echo "❌ مالقيتش $ASSET في إصدارات $REPO"; exit 1; }
T=$(mktemp -d)
curl -fsSL "$URL" -o "$T/s"
curl -fsSL "$URL.sha256" -o "$T/s.sha256"
( cd "$T" && echo "$(awk '{print $1}' s.sha256)  s" | sha256sum -c - >/dev/null ) || { echo "❌ sha256 مش مطابق — ماركّبتش"; rm -rf "$T"; exit 1; }
chmod +x "$T/s"
"$T/s" --help >/dev/null 2>&1 || { echo "❌ البرنامج مابيشتغلش على النظام ده (glibc أقدم من 2.35؟)"; rm -rf "$T"; exit 1; }
install -m 0755 "$T/s" "$BIN"; rm -rf "$T"
echo "✓ slipstream-server اتنزّل من $(echo "$URL" | sed 's#.*/download/\([^/]*\)/.*#\1#') (sha256 مطابق)"

# 3) الخدمة
cat > "$UNIT" <<UNITEOF
[Unit]
Description=slipstream DNS tunnel ($DOMAIN -> SSH)
After=network-online.target
Wants=network-online.target

[Service]
DynamicUser=yes
StateDirectory=slipstream
AmbientCapabilities=CAP_NET_BIND_SERVICE
CapabilityBoundingSet=CAP_NET_BIND_SERVICE
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
ExecStart=$BIN --dns-listen-host $HOST --dns-listen-port 53 --target-address 127.0.0.1:$SSH_PORT --domain $DOMAIN --cert /var/lib/slipstream/cert.pem --key /var/lib/slipstream/key.pem --reset-seed /var/lib/slipstream/reset-seed
Restart=always
RestartSec=3
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
UNITEOF
systemctl daemon-reload
systemctl enable slipstream >/dev/null 2>&1
systemctl restart slipstream
sleep 2
systemctl is-active --quiet slipstream || { echo "❌ الخدمة ماشتغلتش:"; journalctl -u slipstream -n 20 --no-pager; exit 1; }
echo "✓ خدمة slipstream شغّالة على UDP 53 → SSH (127.0.0.1:$SSH_PORT)"

# 4) الجدار
if ufw_on; then ufw allow 53/udp comment 'slipstream DNS tunnel' >/dev/null && echo "✓ الجدار: 53/udp اتفتح"; fi

# 5) فحص
echo
status
echo
echo "في التطبيق: الأدوات ← «اختبار نفق DNS» ← ابدأ الاختبار."
echo "للرجوع:  bash $0 --revert"
