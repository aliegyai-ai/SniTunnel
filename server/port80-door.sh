#!/usr/bin/env bash
# «الباب» قدّام ws80 (problems.md #119) + نسخة keeper اللي بتعرف «التنزيل المتوازي» (#118).
#
# بيعمل إيه:
#   1) بيفحص الأول من غير ما يغيّر حاجة: مين ماسك منفذ 80، حدوده كام، وأنهي مسارات بتاعة Xray بتعدّي عليه فعلاً
#      (كل مسار بيتجرّب مرتين: عبر ws80 وعلى Xray مباشرة. المسار اللي مش مطابق بيفضل على ws80).
#   2) بيشغّل «الباب» على منفذ داخلي (8079)، ويجرّبه من «موبايل وهمي» جوه الخادم قبل ما أي مستخدم حقيقي يعدّي عليه.
#   3) قاعدة iptables بتحوّل الاتصالات **الجديدة** لمنفذ 80 على الباب. القديمة بتكمّل على ws80 من غير قطع.
#      القاعدة عايشة طول ما الباب عايش: وقف أو علّق؟ systemd بيشيلها وكل حاجة ترجع لـ ws80 لوحدها.
#   4) سقف الخيوط بتاع خدمة ws80 بيتشال (من غير إعادة تشغيل). ملف ws80 نفسه مابيتلمسش.
#   5) keeper (لو متركّب) بيتحدّث ويتجرّب. لو الجديد مااشتغلش القديم بيرجع.
#
#   bash port80-door.sh              ← فحص وتركيب
#   bash port80-door.sh --check      ← فحص بس، من غير أي تغيير
# بعد التركيب:
#   port80-door --status
#   port80-door --revert             ← يرجّع كل حاجة زي ما كانت
set -euo pipefail

REPO=aliegyai-ai/SniTunnel
RAW=https://raw.githubusercontent.com/$REPO/phase-5-ui/server/port80-door.sh
CMD=/usr/local/sbin/port80-door
BIN=/usr/local/bin/snitunnel-door
UNIT=/etc/systemd/system/port80-door.service
DIR=/usr/local/etc/port80-door      # PORT وعلامة «القاعدة شغّالة» وحالة ws80 قبلنا
RUSER=port80door
STATS=/run/port80-door/stats
KBIN=/usr/local/bin/keeper
KOLD=/usr/local/bin/keeper.before-parallel
KPORT=7443
NS=doorchk
LOG=/root/port80-door.log
MODE="${1:-apply}"

say() { echo "$*"; }
die() { echo "STOP: $*"; echo "Nothing was changed."; exit 1; }
num() { [[ "${1:-}" =~ ^[0-9]+$ ]] && echo "$1" || echo "no limit"; }
port() { cat "$DIR/port" 2>/dev/null || echo 8079; }

# ---- قواعد iptables: بتتحط وتتشال مع الباب (systemd بينده --rules) ----
rule_nat() { iptables -w 5 -t nat "$1" PREROUTING ${2:-} -p tcp --syn --dport 80 -m addrtype --dst-type LOCAL -m comment --comment port80-door -j REDIRECT --to-ports "$(port)"; }
# اللي جاي من جوه الخادم (nginx على 443 بيكلّم 127.0.0.1:80). الباب نفسه مستثنى عشان يعرف يوصّل لـ ws80
rule_lo()  { iptables -w 5 -t nat "$1" OUTPUT -o lo -p tcp --syn --dport 80 -m owner ! --uid-owner "$RUSER" -m comment --comment port80-door -j REDIRECT --to-ports "$(port)"; }
# الجدار: يسمح باللي القاعدة حوّلته بس (المنفذ الداخلي نفسه يفضل مقفول من برّه)
rule_in()  { iptables -w 5 "$1" INPUT -p tcp --dport "$(port)" -m conntrack --ctstate DNAT -m comment --comment port80-door -j ACCEPT; }
wipe() { while "$@" 2>/dev/null; do :; done; }
rules_off() { wipe rule_nat -D; wipe rule_nat -D "-i $NS"; wipe rule_lo -D; wipe rule_in -D; }
rules_on() { rules_off; rule_in -I && rule_nat -I && rule_lo -I || { rules_off; return 1; }; }
rules_are_on() { rule_nat -C 2>/dev/null; }

if [ "$MODE" = --rules ]; then
  case "${2:-}" in
    on) if [ -f "$DIR/on" ]; then rules_on; fi ;;   # قبل ما التجربة تنجح مفيش علامة، فمفيش قاعدة
    off) rules_off ;;
  esac
  exit 0
fi

[ "$(id -u)" -eq 0 ] || { echo "Run as root"; exit 1; }

# ---- الفحص (قراءة بس) ----
ws_pid() { ss -Hltnp 'sport = :80' | grep -oE 'pid=[0-9]+' | head -1 | cut -d= -f2 || true; }
ws_unit() { ps -o unit= -p "$1" 2>/dev/null | tr -d ' ' || true; }

# المسارات: من إعدادات Xray، وكل واحد بيتجرّب على Xray مباشرة وعبر منفذ 80. بيطبع «المسار المنفذ النوع الرد»
routes() {  # $1 = عنوان:منفذ   $2 = only لو نسأل العنوان ده بس من غير مقارنة
  python3 - "$1" "${2:-}" <<'PY'
import base64, glob, hashlib, json, os, socket, sys
host, port = sys.argv[1].rsplit(":", 1); port = int(port); only = sys.argv[2] == "only"
seen = {}
for f in sorted(glob.glob("/usr/local/etc/xray*/config.json")):
    try: cfg = json.load(open(f))
    except Exception: continue
    for i in cfg.get("inbounds", []):
        s = i.get("streamSettings") or {}; net = s.get("network", "tcp")
        if s.get("security", "none") not in ("", "none") or str(i.get("listen", "")).startswith("/"): continue
        key = {"ws": "wsSettings", "websocket": "wsSettings", "httpupgrade": "httpupgradeSettings", "xhttp": "xhttpSettings", "splithttp": "splithttpSettings"}.get(net)
        if not key: continue
        o = s.get(key) or s.get("splithttpSettings" if key == "xhttpSettings" else "xhttpSettings") or {}
        p = (o.get("path") or "/").split("?")[0]
        if len(p) > 1 and str(i.get("port", "")).isdigit(): seen.setdefault(p, []).append((int(i["port"]), "http" if "http" in key and key != "httpupgradeSettings" else "ws", o.get("host") or "localhost", net))
def ask(h, p, req):
    try:
        with socket.create_connection((h, p), 4) as c:
            c.settimeout(4); c.sendall(req); b = b""
            while b"\r\n\r\n" not in b and len(b) < 8192:
                d = c.recv(4096)
                if not d: break
                b += d
            return b.split(b"\r\n\r\n")[0].decode("latin1")
    except OSError: return ""
def test(h, p, path, kind, name, net):
    if kind == "http":
        l = ask(h, p, f"GET {path.rstrip('/')}/ HTTP/1.1\r\nHost: {name}\r\nConnection: close\r\n\r\n".encode()).split(" ")
        return l[1] if len(l) > 1 and l[1] != "101" else ""
    k = base64.b64encode(os.urandom(16)).decode()
    a = ask(h, p, f"GET {path} HTTP/1.1\r\nHost: {name}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {k}\r\nSec-WebSocket-Version: 13\r\n\r\n".encode())
    if not a.startswith("HTTP/1.1 101"): return ""
    if net == "httpupgrade": return "101" if "sec-websocket-accept" not in a.lower() else ""
    want = base64.b64encode(hashlib.sha1((k + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
    return "101" if want in a else ""   # رد WebSocket حقيقي من Xray، مش الـ 101 بتاع SSH
for p, l in sorted(seen.items()):
    if len({x[0] for x in l}) > 1:
        if not only: print("#", p, "is used twice in Xray, left on ws80")
        continue
    q, kind, name, net = l[0]; old = test(host, port, p, kind, name, net); direct = old if only else test("127.0.0.1", q, p, kind, name, net)
    if direct and direct == old: print(p, q, kind, old)
    elif only: pass
    else: print("#", p, "left on ws80" + ("" if direct else " (Xray did not answer)"))
PY
}

check() {
  command -v systemctl >/dev/null && command -v iptables >/dev/null && command -v python3 >/dev/null && command -v ss >/dev/null || die "needs systemd, iptables, python3 and ss"
  [ "$(uname -m)" = x86_64 ] || die "this server is $(uname -m), the program is built for x86_64"
  WPID=$(ws_pid); [ -n "$WPID" ] || die "nothing is listening on port 80"
  tr '\0' ' ' < "/proc/$WPID/cmdline" | grep -q ws80 || die "port 80 is not held by ws80 but by: $(cat /proc/$WPID/comm)"
  WUNIT=$(ws_unit "$WPID"); [[ "$WUNIT" == *.service ]] || WUNIT=""
  local th mx fd mf; th=$(awk '/^Threads/{print $2}' "/proc/$WPID/status"); fd=$(ls "/proc/$WPID/fd" | wc -l)
  mf=$(awk '/^Max open files/{print $4}' "/proc/$WPID/limits"); mx=$( [ -n "$WUNIT" ] && systemctl show -p TasksMax --value "$WUNIT" || true); [ "${#mx}" -gt 10 ] && mx=infinity
  say "ws80 now: $(ss -Htn state established 'sport = :80' | wc -l) connections, $th threads (limit: $(num "$mx")), $fd files (limit: $(num "$mf"))"
  WTASKS=$mx
}

status() {
  if systemctl is-active --quiet port80-door 2>/dev/null; then
    say "door:   running, rule is $(rules_are_on && echo ON || echo OFF)"
    [ -f "$STATS" ] && say "        $(cat "$STATS")"
    say "        paths: $(grep -oE '\-route [^ ]+' "$UNIT" | cut -d' ' -f2 | cut -d= -f1 | tr '\n' ' ')"
  else say "door:   not running, port 80 goes to ws80 as before"; fi
  local p; p=$(ws_pid); [ -n "$p" ] && say "ws80:   running, $(ss -Htn state established 'sport = :80' | wc -l) connections, $(awk '/^Threads/{print $2}' /proc/$p/status) threads" || say "ws80:   NOT running"
  if [ -f "$KBIN" ]; then say "keeper: $(systemctl is-active keeper 2>/dev/null || true), parallel download: $(keeper_ok && echo YES || echo no)"; else say "keeper: not installed"; fi
}

# keeper يعرف التنزيل المتوازي ويوصّل للنت؟
keeper_ok() {
  local t p rc=1; t=$(mktemp); p=17081
  timeout 14 "$KBIN" bond -listen 127.0.0.1:$p >"$t" 2>/dev/null < <(exec 9>&-; echo "WAY t direct 127.0.0.1:$KPORT free"; exec sleep 12) 9>&- &
  local j=$!
  for _ in 1 2 3 4 5 6 7 8 9 10; do sleep 0.3; grep -q '^UP t' "$t" && break; grep -q '^FAIL t' "$t" && break; done
  if grep -q '^UP t' "$t"; then
    for u in ${KEEPER_TEST_URL:-https://www.gstatic.com/generate_204 https://www.cloudflare.com/cdn-cgi/trace}; do
      curl -fsS -o /dev/null --max-time 5 --socks5-hostname 127.0.0.1:$p "$u" 2>/dev/null && { rc=0; break; }
    done
  fi
  pkill -f "bond -listen 127.0.0.1:$p" 2>/dev/null || true; wait $j 2>/dev/null || true; rm -f "$t"; return $rc
}
steady() {
  local p; sleep 1; p=$(systemctl show -p MainPID --value "$1"); [ "${p:-0}" != 0 ] || return 1; sleep 3
  systemctl is-active --quiet "$1" && [ "$(systemctl show -p MainPID --value "$1")" = "$p" ]
}

krestart() { systemctl reset-failed keeper 2>/dev/null || true; systemctl restart keeper || true; }

# «موبايل وهمي»: مساحة شبكة لوحدها بتدخل على منفذ 80 من برّه (نفس طريق المستخدم الحقيقي: PREROUTING + الجدار)
outside_on() { outside_off; ip netns add $NS && ip link add $NS type veth peer name eth0 netns $NS && ip addr add 192.0.2.1/30 dev $NS && ip link set $NS up && ip -n $NS addr add 192.0.2.2/30 dev eth0 && ip -n $NS link set eth0 up && ip -n $NS link set lo up; }
outside_off() { ip netns del $NS 2>/dev/null || true; ip link del $NS 2>/dev/null || true; }

door_off() {  # يشيل الباب خالص
  rm -f "$DIR/on"; systemctl disable --now port80-door >/dev/null 2>&1 || true; rules_off; outside_off
  rm -f "$UNIT" "$BIN"; systemctl daemon-reload; userdel "$RUSER" 2>/dev/null || true
  [ -f /etc/iptables/rules.v4 ] && sed -i '/port80-door/d' /etc/iptables/rules.v4 || true
}
ws_back() {
  [ -f "$DIR/ws80" ] || return 0
  local u; u=$(cat "$DIR/ws80"); rm -f "/etc/systemd/system.control/$u.d/50-TasksMax.conf"; rmdir "/etc/systemd/system.control/$u.d" 2>/dev/null || true
  systemctl daemon-reload; systemctl set-property --runtime "$u" TasksMax="$(cat "$DIR/tasks")" 2>/dev/null || true
}

case "$MODE" in
  --status) status; exit 0 ;;
  --check) check; routes 127.0.0.1:80; exit 0 ;;
  --ask) routes "$2" only; exit 0 ;;
  apply|--revert) ;;
  *) echo "Usage: port80-door [--check|--status|--revert]"; exit 1 ;;
esac

# تحديث keeper بيقطع جلسته ثانية. لو إنت داخل من جوه النفق السكربت لازم يكمّل لوحده، فبيشتغل في الخلفية وإحنا بنتفرج
if [ -z "${DOOR_BG:-}" ]; then
  SELF=$0; if [ ! -f "$SELF" ] || [ ! -s "$SELF" ]; then SELF=$(mktemp); curl -fsSL "$RAW" -o "$SELF"; fi
  : > "$LOG"; DOOR_BG=1 setsid nohup bash "$SELF" "$MODE" >> "$LOG" 2>&1 < /dev/null &
  J=$!; tail -n +1 -f --pid=$J "$LOG" 2>/dev/null || true; wait $J || exit 1; exit 0
fi
exec 9>/run/port80-door.lock; flock -n 9 || { echo "Already running. See: cat $LOG"; exit 1; }

if [ "$MODE" = --revert ]; then
  door_off; say "OK  door removed, port 80 goes to ws80 as before"
  ws_back
  if [ -f "$KOLD" ]; then mv -f "$KOLD" "$KBIN"; krestart; steady keeper && say "OK  old keeper is back" || say "!!  keeper did not start: journalctl -u keeper"; fi
  rm -rf "$DIR" "$CMD"; status; echo "DONE"; exit 0
fi

# ---- 1) الفحص ----
say "== 1/4 Checking (nothing changes yet)"
AGAIN=no; [ -f "$DIR/on" ] && AGAIN=yes
check
R=$(routes 127.0.0.1:80); grep '^#' <<< "$R" | sed 's/^# /   /' || true; R=$(grep -v '^#' <<< "$R" || true)
[ -n "$R" ] || die "no Xray path on port 80 passed the check"
say "Paths that will use the door: $(awk '{print $1}' <<< "$R" | tr '\n' ' ')"

# ---- 2) الملفات ----
say "== 2/4 Downloading"
T=$(mktemp -d); trap 'rm -rf "$T"; outside_off' EXIT
API=""; [ -n "${DOOR_FILES:-}" ] || API=$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=30") || die "cannot reach GitHub"
get() {  # $1 = اسم الملف في الإصدار
  if [ -n "${DOOR_FILES:-}" ]; then cp "$DOOR_FILES/$1" "$DOOR_FILES/$1.sha256" "$T/"
  else
    local u; u=$(grep -o "https://[^\"]*/$1\"" <<< "$API" | tr -d '"' | head -1); [ -n "$u" ] || return 1
    curl -fsSL "$u" -o "$T/$1" && curl -fsSL "$u.sha256" -o "$T/$1.sha256" || return 1
  fi
  (cd "$T" && echo "$(awk '{print $1}' "$1.sha256")  $1" | sha256sum -c - >/dev/null 2>&1) && chmod 755 "$T/$1"
}
get door-linux-amd64 || die "door: download or checksum failed"
KNEW=no; if [ -f "$KBIN" ] && systemctl is-enabled --quiet keeper 2>/dev/null; then get keeper-linux-amd64 && KNEW=yes || say "!!  keeper: download failed, keeping the current one"; fi
say "OK  files downloaded, checksum matches"

# ---- 3) الباب ----
say "== 3/4 Door"
mkdir -p "$DIR"
if [ $AGAIN = yes ]; then rm -f "$DIR/on"; systemctl stop port80-door 2>/dev/null || true; rules_off
else
  P=""; for p in 8079 8078 8077 7480; do [ -z "$(ss -Hltn "sport = :$p")" ] && { P=$p; break; }; done
  [ -n "$P" ] || die "no free port for the door"; echo "$P" > "$DIR/port"
fi
[ "$0" -ef "$CMD" ] || install -m 755 "$0" "$CMD"
id "$RUSER" >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin "$RUSER"
install -m 755 "$T/door-linux-amd64" "$BIN"
cat > "$UNIT" <<EOF
[Unit]
Description=Port 80 door in front of ws80 (SniTunnel)
After=network-online.target ${WUNIT:-}
Wants=network-online.target
StartLimitIntervalSec=120
StartLimitBurst=6

[Service]
Type=notify
ExecStart=$BIN -listen :$(port) -fallback 127.0.0.1:80 -stats $STATS$(awk '{printf " -route %s=127.0.0.1:%s", $1, $2}' <<< "$R")
ExecStartPost=+$CMD --rules on
ExecStopPost=+$CMD --rules off
WatchdogSec=25
Restart=always
RestartSec=2
User=$RUSER
RuntimeDirectory=port80-door
LimitNOFILE=1048576
TasksMax=infinity
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload; systemctl reset-failed port80-door 2>/dev/null || true
fail() { say "!!  $1"; journalctl -u port80-door -n 5 --no-pager -o cat 2>/dev/null | sed 's/^/    /'; door_off; [ $AGAIN = yes ] || rm -rf "$DIR" "$CMD"; say "Door removed. Port 80 works as before."; exit 1; }
systemctl enable port80-door >/dev/null 2>&1; systemctl restart port80-door || fail "the door did not start"
steady port80-door || fail "the door does not stay up"

# كل مسار لازم يرد نفس الرد: على منفذ الباب، وبعدين من «موبايل وهمي»، وبعدين على 80 نفسه
same() { local got; got=$(grep -Fxf <(echo "$R") <<< "$1" || true); [ "$(sort <<< "$got")" = "$(sort <<< "$R")" ]; }
same "$(routes "127.0.0.1:$(port)" only)" || fail "a path answers differently through the door"
if outside_on 2>/dev/null; then
  rule_in -I && rule_nat -I "-i $NS" || fail "iptables refused the rule"
  A=$(ip netns exec $NS bash "$CMD" --ask 192.0.2.1:80 || true)
  HITS=$(iptables -w 5 -t nat -nvxL PREROUTING | awk -v n=$NS '$0 ~ n {print $1; exit}')
  rules_off; outside_off
  same "$A" && [ "${HITS:-0}" -gt 0 ] || fail "the test phone could not get through the door"
  say "OK  test phone went in from outside through the door: all paths answered"
else outside_off; say "    (a test phone is not possible on this server, skipped)"; fi

BEFORE=$(ss -Htn state established 'sport = :80' | wc -l)
touch "$DIR/on"; rules_on || fail "iptables refused the rule"
same "$(routes 127.0.0.1:80 only)" || fail "port 80 does not answer the same through the door"
say "OK  door is ON for new connections ($BEFORE old ones continue on ws80)"
if [ -n "${WUNIT:-}" ] && [ "$WTASKS" != infinity ]; then
  [ -f "$DIR/ws80" ] || { echo "$WUNIT" > "$DIR/ws80"; echo "$WTASKS" > "$DIR/tasks"; }
  systemctl set-property "$WUNIT" TasksMax=infinity && say "OK  ws80 threads limit: $WTASKS -> no limit (ws80 was not restarted)" || say "!!  could not raise the ws80 threads limit"
fi
sleep "${DOOR_WATCH:-20}"
systemctl is-active --quiet port80-door && rules_are_on || fail "the door stopped"
val() { tr ' ' '\n' < "$STATS" | sed -n "s/^$1=//p"; }
say "OK  first ${DOOR_WATCH:-20} seconds: $(val total) connections through the door, $(val failed) failed"

# ---- 4) keeper ----
say "== 4/4 Parallel download service (keeper)"
say "    If you are connected through the tunnel this window may stop now. That is normal: the update"
say "    goes on by itself. Reconnect after a minute, then run: port80-door --status"
if [ $KNEW = yes ]; then
  if cmp -s "$T/keeper-linux-amd64" "$KBIN"; then say "OK  keeper is already the new one"
  else
    [ -f "$KOLD" ] || cp -a "$KBIN" "$KOLD"; cp -a "$KBIN" "$T/keeper.prev"
    install -m 755 "$T/keeper-linux-amd64" "$KBIN.new"; mv -f "$KBIN.new" "$KBIN"; krestart
    if steady keeper && keeper_ok; then say "OK  keeper updated, parallel download works"
    else
      install -m 755 "$T/keeper.prev" "$KBIN.new"; mv -f "$KBIN.new" "$KBIN"; krestart
      cmp -s "$KBIN" "$KOLD" && rm -f "$KOLD"
      steady keeper && say "!!  the new keeper did not pass the test, the old one is back (the door stays)" || say "!!  keeper did not start: journalctl -u keeper"
    fi
  fi
elif [ ! -f "$KBIN" ]; then say "    keeper is not installed (server/keeper-setup.sh)"; fi

echo; status
cat <<EOF

DONE
  See it any time:   port80-door --status
  Undo everything:   port80-door --revert
EOF
