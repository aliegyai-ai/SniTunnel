#!/usr/bin/env bash
# تركيب server/port80-door.sh فعلياً على systemd حقيقي (problems.md #119): خادم شبه خادم علي — ws80 (نسخة بنفس الشكل) على 80،
# وراه Xray حقيقي (WS وXHTTP) وSSH وهمي، وkeeper — وموبايل في network namespace عليه تنزيل شغّال من قبل التركيب.
# ⚠ جهاز CI بس: بيكتب في /usr/local و/etc/systemd/system و/opt/ws80 وiptables.
#   sudo CI=true bash door_install_test.sh <door> <keeper> <xray>
set -euo pipefail
[ "${CI:-}" = true ] && [ "$(id -u)" -eq 0 ] || { echo "CI بس، وكـ root"; exit 1; }
ROOT=$(cd "$(dirname "$0")/../.." && pwd); S=$ROOT/server/port80-door.sh
for f in /opt/ws80 /usr/local/etc/xray /usr/local/bin/keeper /usr/local/etc/port80-door; do [ ! -e "$f" ] || { echo "❌ $f موجود على الجهاز ده — مش هلمسه"; exit 1; }; done
O=$(mktemp -d); chmod 755 "$O"; N=door$$; X=/usr/local/bin/xray-doortest; export DOOR_WATCH=4
mkdir "$O/f"; cp "$1" "$O/f/door-linux-amd64"; cp "$2" "$O/f/keeper-linux-amd64"; install -m755 "$3" "$X"
sums() { (cd "$1" && for f in door-linux-amd64 keeper-linux-amd64; do sha256sum $f > $f.sha256; done); }; sums "$O/f"; export DOOR_FILES=$O/f
ok() { echo "✓ $*"; [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "- ✓ $*" >> "$GITHUB_STEP_SUMMARY"; }
die() { echo "::error::$*"; cat "$O/bad.txt" 2>/dev/null || true; cat "$O/out" 2>/dev/null || true; journalctl -u port80-door -u keeper -n 30 --no-pager 2>/dev/null || true; iptables -t nat -S; exit 1; }
run() { "$@" > "$O/out" 2>&1 || die "فشل: $*"; }
has() { grep -qF -- "$1" "$O/out" || die "المتوقع «$1»"; }
rules() { { iptables -t nat -S; iptables -S; } | grep -c port80-door || true; }
# 2.99.91 (#171): الاختبار كان بيسيب keeper (127.0.0.1:7443) وws80 وXray شغّالين على systemd، فاختبار تهدية الفيديو اللي بعده
# في نفس الـ job كان بيلاقي 7443 محجوز («bind: address already in use»، #161). دلوقتي كل اللي ركّبناه بيتشال في الآخر
cleanup() {
  kill $(jobs -p) 2>/dev/null || true; ip netns pids $N 2>/dev/null | xargs -r kill 2>/dev/null || true; ip netns del $N 2>/dev/null || true
  [ -x /usr/local/sbin/port80-door ] && /usr/local/sbin/port80-door --revert >/dev/null 2>&1 || true
  for u in port80-door ws80 keeper xray-doortest doorworld; do systemctl disable --now -q "$u" 2>/dev/null || true; rm -f "/etc/systemd/system/$u.service"; done
  rm -rf /run/systemd/system/port80-door.service.d /opt/ws80 /usr/local/etc/xray /usr/local/etc/port80-door /usr/local/bin/keeper /usr/local/bin/keeper.before-parallel /usr/local/sbin/port80-door /usr/local/bin/snitunnel-door "$X"
  systemctl daemon-reload 2>/dev/null || true
}
trap cleanup EXIT

# ---- الخادم ----
U=$(cat /proc/sys/kernel/random/uuid); mkdir -p /opt/ws80 /usr/local/etc/xray
cp "$ROOT/lab/port80-door/ws80.py" "$ROOT/server/xhroute.py" /opt/ws80/
vl() { echo "\"protocol\":\"vless\",\"settings\":{\"clients\":[{\"id\":\"$U\"}],\"decryption\":\"none\"}"; }
cat > /usr/local/etc/xray/config.json <<J
{"log":{"loglevel":"warning"},"inbounds":[
 {"listen":"127.0.0.1","port":10001,$(vl),"streamSettings":{"network":"ws","wsSettings":{"path":"/vless"}}},
 {"listen":"127.0.0.1","port":10880,$(vl),"streamSettings":{"network":"xhttp","xhttpSettings":{"path":"/xh"}}},
 {"listen":"127.0.0.1","port":10003,$(vl),"streamSettings":{"network":"ws","wsSettings":{"path":"/notrouted"}}}],
 "outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]}}]}
J
cat > "$O/world.py" <<'P'
# SSH وهمي (10022: بيرد 101 ويكرر اللي يوصله) + موقع ملفات (9000، بسرعة محدودة)
import hashlib, os, socket, threading, time
D = bytes(range(256)) * 4096
def srv(p, f):
    s = socket.socket(); s.setsockopt(1, 2, 1); s.bind(("127.0.0.1", p)); s.listen(512)
    while True: c, _ = s.accept(); threading.Thread(target=f, args=(c,), daemon=True).start()
def ssh(c):
    try:
        c.recv(65536); c.sendall(b"HTTP/1.1 101 Switching Protocols\r\n\r\nSSH-2.0-lab\r\n")
        while (d := c.recv(4096)): c.sendall(d)
    except OSError: pass
def web(c):
    try:
        q = c.recv(4096).split(b" ")[1]
        if q == b"/s": c.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"); c.close(); return
        n = int(q[1:]); c.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n" % (n << 20))
        for _ in range(n): c.sendall(D); time.sleep(.5)
        c.close()
    except (OSError, ValueError): pass
threading.Thread(target=srv, args=(10022, ssh), daemon=True).start(); srv(9000, web)
P
svc() { printf '[Service]\nExecStart=%s\nRestart=on-failure\nRestartSec=1\n%s\n[Install]\nWantedBy=multi-user.target\n' "$2" "${3:-}" > "/etc/systemd/system/$1.service"; }
svc ws80 "/usr/bin/python3 /opt/ws80/ws80.py" "TasksMax=700
LimitNOFILE=65535"
svc xray-doortest "$X run -c /usr/local/etc/xray/config.json"; svc doorworld "/usr/bin/python3 $O/world.py"
cp "$2" /usr/local/bin/keeper; printf 'old' >> /usr/local/bin/keeper; svc keeper "/usr/local/bin/keeper server -listen 127.0.0.1:7443 -allow-private"
systemctl stop nginx apache2 2>/dev/null || true; systemctl daemon-reload; systemctl enable -q ws80 keeper xray-doortest doorworld; systemctl start xray-doortest doorworld keeper
export KEEPER_TEST_URL=http://127.0.0.1:9000/s

# حد تاني ماسك 80: مايلمسش حاجة
python3 -m http.server 80 --bind 0.0.0.0 >/dev/null 2>&1 & H=$!; sleep 1
if bash "$S" > "$O/out" 2>&1; then die "ركّب ومنفذ 80 مع حد تاني"; fi
has "Nothing was changed"; [ "$(rules)" = 0 ] && [ ! -e /usr/local/etc/port80-door ] || die "ساب حاجة"; kill $H; wait $H 2>/dev/null || true
ok "منفذ 80 مع برنامج تاني: وقف من غير أي تغيير"
systemctl start ws80; sleep 1; WP=$(systemctl show -p MainPID --value ws80)

# ---- الموبايل ----
ip netns add "$N"; ip link add dw0 type veth peer name eth0 netns "$N"; ip addr add 10.99.9.1/30 dev dw0; ip link set dw0 up
ip -n "$N" addr add 10.99.9.2/30 dev eth0; ip -n "$N" link set eth0 up; ip -n "$N" link set lo up
ob() { echo "{\"tag\":\"$1\",\"protocol\":\"vless\",\"settings\":{\"vnext\":[{\"address\":\"10.99.9.1\",\"port\":80,\"users\":[{\"id\":\"$U\",\"encryption\":\"none\"}]}]},\"streamSettings\":{\"network\":\"$1\",\"$1Settings\":{\"path\":\"$2\"}}}"; }
cat > "$O/phone.json" <<J
{"log":{"loglevel":"error"},"inbounds":[{"tag":"i1","listen":"127.0.0.1","port":1081,"protocol":"socks"},{"tag":"i2","listen":"127.0.0.1","port":1082,"protocol":"socks"}],
"outbounds":[$(ob ws /vless),$(ob xhttp /xh)],"routing":{"rules":[{"inboundTag":["i1"],"outboundTag":"ws"},{"inboundTag":["i2"],"outboundTag":"xhttp"}]}}
J
# موبايل جديد كل مرة: اللي فات بيفضل ماسك اتصالات XHTTP القديمة، فمايبقاش اختبار للطريق الجديد
PH=""; fresh() { [ -z "$PH" ] || kill "$PH" 2>/dev/null || true; ip netns exec "$N" "$X" run -c "$O/$1.json" > "$O/phone.log" 2>&1 & PH=$!; sleep 0.8; }
sed 's/1081/1083/; s/1082/1084/' "$O/phone.json" > "$O/old.json"; fresh old; PH=""   # ده للتنزيل اللي بيفضل شغّال
get() { ip netns exec "$N" curl -s -m "${3:-8}" -x "socks5h://127.0.0.1:$1" "http://127.0.0.1:9000/$2"; }
try() {  # بيطبع كام طلب فشل، والتفاصيل في $O/bad.txt
  local i p r bad=0; fresh phone; for i in $(seq "$1"); do for p in 1081 1082; do r=$(get $p s) || r="curl $?"; [ "$r" = ok ] || { bad=$((bad+1)); echo "$(date +%T.%3N) try $i port $p: $r" >> "$O/bad.txt"; }; done; done; echo "$bad" > "$O/n"; }
tried() { try "$1"; [ "$(cat "$O/n")" = 0 ]; }
tried 2 || die "المعمل نفسه مش شغّال قبل الباب"
# 60 اتصال SSH قدام بيفضلوا مفتوحين + تنزيل على كل طريقة من قبل التركيب
cat > "$O/hold.py" <<'P'
import socket, sys, time
cs = []
for _ in range(60):
    c = socket.create_connection(("10.99.9.1", 80), 5); c.sendall(b"PATCH a@b/x [split]CONNECT\r\n\r\n"); b = b""
    while b"lab\r\n" not in b: b += c.recv(200)
    cs.append(c)
print("up", flush=True); sys.stdin.readline(); bad = 0
for c in cs:
    try:
        c.settimeout(4); c.sendall(b"still?"); bad += c.recv(20) != b"still?"
    except OSError: bad += 1
print("broken", bad, flush=True)
P
mkfifo "$O/go"; ip netns exec "$N" python3 "$O/hold.py" < "$O/go" > "$O/hold" 2>&1 & exec 7> "$O/go"
for p in 1083 1084; do get $p 70 60 | sha256sum > "$O/dl$p" & done; sleep 2

run bash "$S" --check; has "/vless 10001 ws 101"; has "/xh 10880 http"; has "/notrouted left on ws80"; [ "$(rules)" = 0 ] || die "--check غيّر حاجة"
ok "الفحص: لقى المسارات الصح، والمسار اللي ws80 مايعرفوش سابه له"
run bash "$S"; for x in "test phone went in from outside" "door is ON" "700 -> no limit" "parallel download works" DONE; do has "$x"; done
[ "$(rules)" = 3 ] && [ "$(systemctl show -p MainPID --value ws80)" = "$WP" ] || die "القواعد أو ws80 اتغيّروا"
[ "$(cat /sys/fs/cgroup/system.slice/ws80.service/pids.max 2>/dev/null || echo max)" = max ] || die "سقف الخيوط لسه موجود"
tried 3 || die "طلبات فشلت بعد الباب"
D() { tr ' ' '\n' < /run/port80-door/stats | sed -n "s/^$1=//p"; }
ok "التركيب: الباب شغّال، ws80 ما اتعادش تشغيله، وkeeper اتحدّث واتجرّب"
echo > "$O/go" & exec 7>&-; for _ in $(seq 20); do grep -q broken "$O/hold" && break; sleep 0.3; done
grep -q "broken 0" "$O/hold" || die "اتصالات قديمة اتقطعت: $(cat "$O/hold")"
ok "60 اتصال كانوا مفتوحين قبل التركيب: ولا واحد اتقطع"

W=$(python3 -c "import hashlib; print(hashlib.sha256(bytes(range(256))*4096*70).hexdigest())")
for p in 1083 1084; do for _ in $(seq 60); do [ -s "$O/dl$p" ] && break; sleep 1; done; grep -q "$W" "$O/dl$p" || die "تنزيل $p من قبل التركيب مش سليم"; done
ok "تنزيلين (WS وXHTTP) شغّالين من قبل التركيب: وصلوا سليمين بالبايت"

run bash "$S"; has DONE; [ "$(rules)" = 3 ] || die "التشغيل التاني كرر القواعد"; tried 2 || die "فشل بعد التشغيل التاني"
ok "تشغيل السكربت مرة تانية: من غير تكرار"

# الباب اتقتل: القاعدة تتشال في لحظتها، وبعدين يرجع لوحده
P=$(systemctl show -p MainPID --value port80-door); kill -9 "$P"; t=0; while [ "$(rules)" != 0 ] && [ $t -lt 100 ]; do sleep 0.02; t=$((t+1)); done
[ $t -lt 100 ] || die "القاعدة فضلت والباب ميت"; tried 1 || die "فشل والباب ميت"
sleep 4; [ "$(rules)" = 3 ] && tried 2 || die "الباب مارجعش: قواعد $(rules)"
ok "الباب اتقتل: الاتصالات الجديدة راحت لـ ws80 على طول، وبعد ثواني رجع لوحده"
# الباب علّق (مش ميت): systemd يكتشف ويقتله
mkdir -p /run/systemd/system/port80-door.service.d; printf '[Service]\nWatchdogSec=3\n' > /run/systemd/system/port80-door.service.d/t.conf; systemctl daemon-reload; systemctl restart port80-door; sleep 2
P=$(systemctl show -p MainPID --value port80-door); kill -STOP "$P"; sleep 9; [ "$(systemctl show -p MainPID --value port80-door)" != "$P" ] && tried 1 || die "الباب معلّق ومحدش لاحظ"
ok "الباب علّق: systemd لاحظ وعمل واحد جديد"
rm -r /run/systemd/system/port80-door.service.d; systemctl daemon-reload; systemctl restart port80-door
# ws80 وقع: الأنفاق تكمّل من الباب
systemctl stop ws80; tried 2 || die "ws80 وقع والأنفاق وقفت"; systemctl start ws80; sleep 1
ok "ws80 وقف: الأنفاق كملت من غيره"

# keeper جديد مضروب: القديم يرجع. وباب مضروب: كل حاجة ترجع زي ما كانت
cp -r "$O/f" "$O/bad"; printf '#!/bin/sh\nexit 1\n' > "$O/bad/keeper-linux-amd64"; sums "$O/bad"
DOOR_FILES=$O/bad run bash "$S"; has "the old one is back"; [ "$(systemctl is-active keeper)" = active ] || die "keeper واقف"
ok "keeper جديد مضروب: القديم رجع والباب فضل"
run port80-door --revert; has "DONE"; [ "$(rules)" = 0 ] || die "قواعد فضلت"
for f in /usr/local/etc/port80-door /usr/local/sbin/port80-door /usr/local/bin/snitunnel-door /etc/systemd/system/port80-door.service /usr/local/bin/keeper.before-parallel; do [ ! -e "$f" ] || die "$f فضل بعد الرجوع"; done
tail -c 3 /usr/local/bin/keeper | grep -q old || die "keeper القديم مارجعش"; [ "$(systemctl show -p TasksMax --value ws80)" = 700 ] || die "حد ws80 مارجعش: $(systemctl show -p TasksMax --value ws80)"
tried 2 || die "فشل بعد الرجوع"; ok "الرجوع: كل حاجة زي ما كانت بالظبط"
printf '#!/bin/sh\nexit 1\n' > "$O/bad/door-linux-amd64"; sums "$O/bad"
if DOOR_FILES=$O/bad bash "$S" > "$O/out" 2>&1; then die "باب مضروب واتقبل"; fi
has "Port 80 works as before"; [ "$(rules)" = 0 ] && [ ! -e /etc/systemd/system/port80-door.service ] && tried 2 || die "باب مضروب ساب أثر"
ok "باب مضروب: اتشال لوحده ومنفذ 80 زي ما هو"
echo "$(date +%T) كله نجح"
