#!/usr/bin/env bash
# تجربة «نقل الجلسة» (problems.md #175) — الطرف اللي على الخادم. مؤقت: بيقفل لوحده بعد 6 ساعات ومابيرجعش بعد إعادة التشغيل.
#
# بيعمل إيه:
#   1) بينزّل keeper من إصدار التطبيق ده ويتأكد من الـ sha256، في مجلد لوحده (مابيلمسش keeper المتركّب).
#   2) بيشغّله على منفذ UDP واحد بمستخدم مؤقت من غير صلاحيات. بيرد على تجربة الموبايل بس، ومابيفتحش أي اتصال لبرّه.
#   3) لو ufw شغّال بيفتح المنفذ، وبيقفله لما التجربة تخلص.
#   مابيلمسش Hysteria2 ولا Xray ولا nginx.
#
#   bash move-test.sh            ← تشغيل (منفذ 8443) ويطبع الكود اللي بيتلصق في التطبيق
#   bash move-test.sh 50443      ← منفذ تاني
#   bash move-test.sh --stop     ← يوقف ويمسح كل حاجة
set -euo pipefail

REPO=aliegyai-ai/SniTunnel
TAG=v2.99.95-quick
ASSET=keeper-linux-amd64
UNIT=snitunnel-move
DIR=/opt/snitunnel-move
HOURS=6

[ "$(id -u)" -eq 0 ] || { echo "شغّله كـ root"; exit 1; }
ufw_on() { command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; }
stop() {
  systemctl stop $UNIT 2>/dev/null || true; systemctl reset-failed $UNIT 2>/dev/null || true
  [ -x $DIR/close.sh ] && $DIR/close.sh || true
  rm -rf $DIR
}
case "${1:-}" in
  --stop) stop; echo "↩ التجربة وقفت واتشالت"; exit 0 ;;
  ""|[0-9]*) PORT="${1:-8443}" ;;
  *) echo "❌ أمر مش معروف: $1"; exit 1 ;;
esac
[[ "$PORT" =~ ^[0-9]+$ ]] && [ "$PORT" -ge 1024 ] && [ "$PORT" -le 65535 ] || { echo "❌ المنفذ لازم بين 1024 و65535"; exit 1; }
[ "$(uname -m)" = x86_64 ] || { echo "❌ محتاج خادم amd64"; exit 1; }

stop
[ -z "$(ss -Hlnu "sport = :$PORT")" ] || { echo "❌ منفذ UDP $PORT مستخدم — جرّب: bash $0 50443"; exit 1; }
# Hysteria2 بيحوّل مدى منافذ لـ 443: لو المنفذ جواه، التجربة هتروح لـ Hysteria2
if { iptables-save -t nat 2>/dev/null; nft list ruleset 2>/dev/null; } | grep -oE '[0-9]+[:-][0-9]+' | tr ':' '-' | sort -u | awk -F- -v p="$PORT" '$1<=p && p<=$2 && $1>=1024 {f=1} END{exit !f}'; then
  echo "❌ المنفذ $PORT جوه مدى منافذ متحوّل (Hysteria2) — اختار منفذ برّه المدى"; exit 1
fi
IP=$(ip -4 route get 1.1.1.1 | grep -oE 'src [0-9.]+' | cut -d' ' -f2)

mkdir -p $DIR; chmod 755 $DIR
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
if [ -n "${MOVE_LOCAL:-}" ]; then cp "$MOVE_LOCAL" "$T/k"   # للاختبار بس
else
  U=https://github.com/$REPO/releases/download/$TAG/$ASSET
  curl -fsSL "$U" -o "$T/k"; curl -fsSL "$U.sha256" -o "$T/k.sha256"
  ( cd "$T" && echo "$(awk '{print $1}' k.sha256)  k" | sha256sum -c - >/dev/null 2>&1 ) || { echo "❌ sha256 مش مطابق"; rm -rf $DIR; exit 1; }
fi
install -m 0755 "$T/k" $DIR/keeper

printf '#!/bin/sh\n' > $DIR/close.sh; chmod 755 $DIR/close.sh
if ufw_on && ! ufw status | grep -qE "^$PORT(/udp)? +ALLOW"; then
  ufw allow "$PORT/udp" >/dev/null
  echo "ufw delete allow $PORT/udp >/dev/null 2>&1 || true" >> $DIR/close.sh
fi
systemd-run --quiet --collect --unit=$UNIT -p DynamicUser=yes -p RuntimeDirectory=$UNIT -p ProtectSystem=strict -p ProtectHome=yes -p NoNewPrivileges=yes \
  -p CapabilityBoundingSet= -p MemoryMax=200M -p CPUQuota=50% -p "ExecStopPost=+$DIR/close.sh" \
  $DIR/keeper move-server -host "$IP" -port "$PORT" -for ${HOURS}h -code /run/$UNIT/code
for _ in $(seq 20); do [ -s /run/$UNIT/code ] && break; sleep 0.3; done
[ -s /run/$UNIT/code ] || { echo "❌ مااشتغلش:"; journalctl -u $UNIT -n 5 --no-pager; stop; exit 1; }
echo "✓ شغّال على UDP $PORT، وهيقفل لوحده بعد $HOURS ساعات."
echo "الكود (الصقه في التطبيق: الأدوات ← المختبر ← نقل الجلسة، وماتبعتوش لحد):"
echo; cat /run/$UNIT/code; echo
