#!/usr/bin/env bash
# «الشاهد» على الخادم (problems.md #100، docs/investigator-design.md) — عشان «المحقّق» في التطبيق يعرف نوع الحجب.
#
# بيعمل إيه:
#   1) بينزّل snitunnel-witness (native/witness) من إصدارات GitHub بتاعة المشروع، ويتأكد من الـ sha256.
#   2) خدمة snitunnel-witness: بتبص على الحزم الداخلة، وبتعدّ التجارب اللي عليها علامة موبايلك بس، وبترد عليها.
#   مابيفتحش أي منفذ، ومابيلمسش Xray ولا Hysteria2 ولا iptables، ومابيسجّلش عناوين ولا مواقع. كله في الذاكرة 30 دقيقة.
#   المفتاح مشتق من UUID الخادم وكلمة مرور Hysteria2 (بيقراهم بس) — فمفيش حاجة تتنسخ للموبايل.
#
# التركيب:
#   bash witness.sh
# بعد التركيب (من أي مكان على الخادم):
#   witness --status        ← الحالة (قراءة بس)
#   witness --off / --on    ← إيقاف وتشغيل
#   witness --revert        ← يشيل كل حاجة
set -euo pipefail

REPO=aliegyai-ai/SniTunnel
ASSET=witness-linux-amd64
NAME=snitunnel-witness
BIN=/usr/local/bin/$NAME
CMD=/usr/local/sbin/witness
UNIT=/etc/systemd/system/$NAME.service
RUN=/run/$NAME
CONFIGS="/etc/hysteria/config.yaml /usr/local/etc/xray/config.json /usr/local/etc/xray-xhttp/config.json /usr/local/etc/xray-reality/config.json"
MODE="${1:-apply}"

[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }

status() {
  local j
  echo "$NAME: $(systemctl is-active $NAME 2>/dev/null || true)"
  if ! j=$("$BIN" status 2>/dev/null); then echo "  الشاهد مابيردّش — آخر سطور:"; journalctl -u $NAME -n 5 --no-pager 2>/dev/null | tail -5 || true; return 1; fi
  python3 - "$j" <<'PY'
import json, sys
s = json.loads(sys.argv[1])
print(f'  شغّال من {s["up"] // 60} دقيقة · مفاتيح: {s["keys"]} · جلسات في الذاكرة: {s["sessions"]} · تجارب وصلت: {s["packets"]} · ردود: {s["replies"]}')
PY
}
need_installed() { [ -x "$BIN" ] && [ -f "$UNIT" ] || { echo "❌ الشاهد مش متركّب — شغّل: bash witness.sh"; exit 1; }; }

case "$MODE" in
  apply) ;;
  --keys)   # systemd بس (قبل كل تشغيل): المفاتيح المشتقة في /run، والمستخدم المؤقت للخدمة بس اللي بيقراها
    # shellcheck disable=SC2086
    K=$("$BIN" keys $CONFIGS)
    [ -n "$K" ] || { echo "مفيش UUID ولا كلمة مرور Hysteria2 (16 حرف أو أكتر) في إعدادات الخادم"; exit 1; }
    ( umask 077; printf '%s\n' "$K" > $RUN/keys ); chown "$(stat -c %u:%g $RUN/)" $RUN/keys
    exit 0 ;;
  --status) need_installed; status; exit ;;
  --on)  need_installed; systemctl enable --now $NAME >/dev/null 2>&1 || true; sleep 1; status; exit ;;
  --off) need_installed; systemctl disable --now $NAME >/dev/null 2>&1; echo "⏸ الشاهد وقف — مستكشف المسارات هيرجع لطريقته القديمة (التشغيل: witness --on)"; exit ;;
  --revert)
    systemctl disable --now $NAME >/dev/null 2>&1 || true
    rm -f "$UNIT" "$BIN" "$CMD"
    systemctl daemon-reload
    echo "↩ الشاهد اتشال — مفيش أي حاجة تانية على الخادم كانت اتغيّرت"
    exit 0 ;;
  *) echo "❌ أمر مش معروف: $MODE"; sed -n '/^# التركيب:/,/--revert/p' "$0"; exit 1 ;;
esac

[ -f "$0" ] || { echo "❌ نزّل السكربت في ملف الأول وشغّله (مش عن طريق bash <(...))"; exit 1; }
command -v python3 >/dev/null || { echo "❌ محتاج python3"; exit 1; }
[ "$(uname -m)" = x86_64 ] || { echo "❌ المعمارية $(uname -m) — الشاهد متبني لـ amd64 بس"; exit 1; }

# ---- 1) البرنامج من إصدارات GitHub ----
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
if [ -n "${WITNESS_LOCAL:-}" ]; then   # CI بس: النسخة اللي لسه متبنية (قبل ما تتنشر)
  cp "$WITNESS_LOCAL" "$T/w"
  echo "✓ الشاهد من ملف محلي (اختبار)"
else
  API=$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=30")
  URL=$(echo "$API" | grep -o "https://[^\"]*/$ASSET\"" | tr -d '"' | head -1 || true)
  [ -n "$URL" ] || { echo "❌ مالقيتش $ASSET في إصدارات $REPO"; exit 1; }
  curl -fsSL "$URL" -o "$T/w"
  curl -fsSL "$URL.sha256" -o "$T/w.sha256"
  ( cd "$T" && echo "$(awk '{print $1}' w.sha256)  w" | sha256sum -c - >/dev/null 2>&1 ) || { echo "❌ sha256 مش مطابق — ماركّبتش"; exit 1; }
  echo "✓ الشاهد اتنزّل من $(echo "$URL" | sed 's#.*/download/\([^/]*\)/.*#\1#') (sha256 مطابق)"
fi
chmod 755 "$T/w"
# shellcheck disable=SC2086
[ -n "$("$T/w" keys $CONFIGS)" ] || { echo "❌ مالقيتش UUID ولا كلمة مرور Hysteria2 (16 حرف أو أكتر) في إعدادات الخادم — ماركّبتش حاجة"; exit 1; }
install -m 0755 "$T/w" "$BIN"
[ "$(readlink -f "$0")" = "$CMD" ] || install -m 0755 "$0" "$CMD"

# ---- 2) الخدمة: مستخدم مؤقت، وصلاحية واحدة بس (قراية الحزم)، وحد للمعالج والذاكرة ----
cat > "$UNIT" <<EOF
[Unit]
Description=الشاهد (SniTunnel) — بيقول للمحقّق إيه اللي وصل من تجارب الموبايل
After=network-online.target
Wants=network-online.target
StartLimitIntervalSec=0

[Service]
ExecStartPre=+$CMD --keys
ExecStart=$BIN serve -keys $RUN/keys -sock $RUN/sock
Restart=always
RestartSec=5
RuntimeDirectory=$NAME
RuntimeDirectoryMode=0700
DynamicUser=yes
AmbientCapabilities=CAP_NET_RAW
CapabilityBoundingSet=CAP_NET_RAW
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectKernelModules=yes
ProtectControlGroups=yes
RestrictAddressFamilies=AF_PACKET AF_UNIX
MemoryMax=64M
CPUQuota=20%
Nice=10

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable $NAME >/dev/null 2>&1
systemctl restart $NAME || true
for _ in 1 2 3 4 5 6 7 8 9 10; do if "$BIN" status >/dev/null 2>&1; then break; fi; sleep .5; done
if ! status; then
  echo "❌ الشاهد ماقامش — شيلته، ومفيش أي حاجة تانية اتغيّرت على الخادم"
  systemctl disable --now $NAME >/dev/null 2>&1 || true
  rm -f "$UNIT" "$BIN" "$CMD"; systemctl daemon-reload
  exit 1
fi
cat <<EOF

✅ خلصنا. شغّل مستكشف المسارات من التطبيق، وسطر «المحقّق» هيقول نوع الحجب على شبكتك.
الحالة:  witness --status      للإيقاف:  witness --off      للرجوع:  witness --revert
EOF
