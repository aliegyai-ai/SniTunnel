#!/usr/bin/env bash
# تركيب server/witness.sh فعلياً على systemd حقيقي (problems.md #100): التركيب، تحقيق حقيقي ضد الخدمة، تغيير السر، والرجوع.
# ⚠ جهاز CI بس: بيكتب في /usr/local و/etc/systemd/system.
#   sudo CI=true bash witness_install_test.sh <witness-linux>
set -euo pipefail
[ "${CI:-}" = true ] && [ "$(id -u)" -eq 0 ] || { echo "CI بس، وكـ root"; exit 1; }
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
W=$(readlink -f "$1")
F=/etc/hysteria/config.yaml; X=/usr/local/etc/xray-reality/config.json
for f in "$F" "$X"; do [ ! -e "$f" ] || { echo "❌ $f موجود على الجهاز ده — مش هلمسه"; exit 1; }; done
O=$(mktemp -d); N=witn$$
ok() { echo "✓ $*"; [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "- ✓ $*" >> "$GITHUB_STEP_SUMMARY"; }
die() { echo "::error::$*"; cat "$O/out" 2>/dev/null || true; journalctl -u snitunnel-witness -n 40 --no-pager 2>/dev/null || true; exit 1; }
run() { "$@" > "$O/out" 2>&1 || die "فشل: $*"; }
has() { grep -qF -- "$1" "$O/out" || die "المتوقع «$1»"; }
secret() { head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
hy() { printf 'listen: :443\nauth:\n  type: password\n  password: %s\n' "$1" > "$F"; }
export WITNESS_LOCAL=$W

# من غير أي سر على الخادم: مايركّبش حاجة
if bash "$ROOT/server/witness.sh" > "$O/out" 2>&1; then die "ركّب من غير مفاتيح"; fi
has "ماركّبتش حاجة"; [ ! -e /etc/systemd/system/snitunnel-witness.service ] || die "ساب خدمة"
ok "من غير أسرار على الخادم: مابيركّبش حاجة"

S1=$(secret); S2=$(secret); U=$(cat /proc/sys/kernel/random/uuid)
mkdir -p "$(dirname "$F")" "$(dirname "$X")"; hy "$S1"
echo "{\"inbounds\":[{\"settings\":{\"clients\":[{\"id\": \"$U\"}]}}]}" > "$X"
sha256sum "$F" "$X" > "$O/before"
run bash "$ROOT/server/witness.sh"
has "snitunnel-witness: active"; has "مفاتيح: 2"
P=$(systemctl show -p MainPID --value snitunnel-witness)
[ "$(awk '/^Uid/{print $2}' "/proc/$P/status")" != 0 ] || die "شغّال كـ root"
[ "$(awk '/^CapEff/{print $2}' "/proc/$P/status")" = 0000000000002000 ] || die "صلاحيات أكتر من CAP_NET_RAW"
if grep -rqF -e "$S1" -e "$U" /run/snitunnel-witness/keys /etc/systemd/system/snitunnel-witness.service; then die "السر نفسه مكتوب على القرص"; fi
if grep -q "pid=$P," <<< "$(ss -Hlntup)"; then die "فاتح منفذ"; fi
ok "التركيب: مستخدم مؤقت، صلاحية واحدة، من غير منافذ، والأسرار نفسها مش مكتوبة"

# موبايل في network namespace لوحده: الخدمة الحقيقية بترد على اللي معاه السر بس
ip netns add "$N"; ip link add wtn0 type veth peer name eth0 netns "$N"
SRV=""
trap 'ip netns del "$N" 2>/dev/null || true; iptables -D INPUT -i wtn0 -j ACCEPT 2>/dev/null || true; [ -z "$SRV" ] || kill "$SRV" 2>/dev/null || true' EXIT
ip addr add 203.0.113.10/24 dev wtn0; ip link set wtn0 up
ip -n "$N" addr add 203.0.113.2/24 dev eth0; ip -n "$N" link set eth0 up; ip -n "$N" link set lo up
iptables -I INPUT -i wtn0 -j ACCEPT
python3 - <<'PY' &
import socket, threading, os
u = socket.socket(2, 2); u.bind(("203.0.113.10", 443))
def one(c):
    b = c.recv(4096)
    c.sendall(b"\x16\x03\x03" + os.urandom(3000) if b[:1] == b"\x16" else b"\x15\x03\x01\0\2\2\x46"); c.close()
s = [socket.socket(), socket.socket()]
for x, p in zip(s, (443, 5228)):
    x.setsockopt(1, 2, 1); x.bind(("203.0.113.10", p)); x.listen(32)
def loop(x):
    while True: threading.Thread(target=one, args=(x.accept()[0],), daemon=True).start()
threading.Thread(target=loop, args=(s[0],), daemon=True).start(); loop(s[1])
PY
SRV=$!; sleep 1
probe() { WITNESS_SECRET=$1 ip netns exec "$N" "$W" probe "${@:2}" -ip 203.0.113.10 -state "$O/state" > "$O/out" 2>&1 || die "فشل التحقيق"; }
seen() { python3 -c 'import json,sys; sys.exit(not json.loads(open(sys.argv[1]).read())["seen"])' "$O/out"; }
probe "$S1" -hello; seen || die "الشاهد مارِدّش على كلمة مرور Hysteria2"
probe "$U" -hello; seen || die "الشاهد مارِدّش على الـ UUID"
probe "$(secret)" -hello; if seen; then die "رد على سر غريب"; fi
probe "$U"; has '"status":"ok"'; has '"rules":["none"]'
ok "تحقيق حقيقي ضد الخدمة: «لا حجب»، وبيرد على سر الخادم بس"

hy "$S2"; systemctl try-restart snitunnel-witness; sleep 1   # زي ما hy2-setup.sh بيعمل
probe "$S2" -hello; seen || die "مااتعرّفش على السر الجديد"
probe "$S1" -hello; if seen; then die "لسه بيرد على السر القديم"; fi
hy "$S1"; systemctl try-restart snitunnel-witness; sleep 1
ok "السر اتغيّر على الخادم: إعادة التشغيل بتكفي"

run witness --off; probe "$U" -hello; if seen; then die "رد وهو متوقّف"; fi
run witness --on; has "snitunnel-witness: active"; probe "$U" -hello; seen || die "مارِدّش بعد التشغيل"
systemctl kill -s KILL snitunnel-witness; sleep 7
run witness --status; has "مفاتيح: 2"
ok "الإيقاف والتشغيل، ولو اتقتل بيقوم لوحده"

run witness --revert
for x in /usr/local/bin/snitunnel-witness /usr/local/sbin/witness /etc/systemd/system/snitunnel-witness.service /run/snitunnel-witness; do
  [ ! -e "$x" ] || die "$x لسه موجود بعد الرجوع"; done
sha256sum -c "$O/before" >/dev/null 2>&1 || die "لمس إعدادات الخادم"
ok "الرجوع: مفيش أي ملف فاضل، وإعدادات الخادم زي ما هي"

rm -rf "$F" "$X" "$O"; rmdir "$(dirname "$F")" "$(dirname "$X")" 2>/dev/null || true
