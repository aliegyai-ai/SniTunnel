#!/usr/bin/env bash
# تسريع الخادم — المرحلة 1 (problems.md #116): «WARP للي محتاجه بس» + ذاكرة أسماء المواقع + مخزن UDP أكبر.
#
# بيعمل إيه:
#   1) خدمات Xray التلاتة: المواقع اللي ورا Cloudflare وبحث جوجل يفضلوا على WARP (عشان صفحة «التحقق من الأمان» — #73)،
#      وكل الباقي يطلع مباشر. كل القواعد والمخارج بتاعتنا اسمها fast-… فالرجوع بيشيلها بالظبط.
#   2) Xray بيحفظ عناوين المواقع: الرد فوري، والعنوان القديم بيتجدّد في الخلفية. ولو الموقع له كذا عنوان بيجرّبهم بالتوازي.
#   3) حد مخزن UDP للخادم 16 ميجا بدل 208 كيلو (Hysteria2 بيتعاد تشغيله بس لو مخزنه صغير فعلاً).
#   4) مخزن وصلة WARP نفسها 16 ميجا: Xray بياخد مخزن النظام الصغير (208 كيلو) فالحزم بتترمي والتنزيل بيتخنق.
#   قبل ما يلمس أي خدمة: بيشغّل الإعداد القديم والجديد جنب بعض على منافذ مؤقتة ويقيس. لو الجديد مش أحسن، مابيطبّقش حاجة.
#
#   bash speed-boost.sh                 ← قياس، وبعدين تطبيق (Xray بيعيد التشغيل ثواني)
#   bash speed-boost.sh --test          ← قياس بس، من غير ما يغيّر حاجة
# بعد التركيب (من أي مكان على الخادم):
#   speed-boost --status
#   speed-boost --warp add site.com     ← موقع بيطلّع «تحقق»؟ رجّعه على WARP   (del للشيل)
#   speed-boost --repatch               ← بعد أي سكربت بيكتب إعداد Xray من جديد (السكربتات بتنادي ده لوحدها)
#   speed-boost --revert                ← يرجّع كل حاجة زي ما كانت
set -euo pipefail

CMD=/usr/local/sbin/speed-boost
DIR=/usr/local/etc/speed-boost
STATE=$DIR/state.json          # القيم الأصلية (للرجوع)
SITES=$DIR/warp-sites          # مواقع زيادة على WARP — سطر لكل موقع
SYSCTL=/etc/sysctl.d/98-snitunnel-speed.conf
LOG=/root/speed-boost.log
WARP_CFG=/usr/local/etc/warp/proxy.json   # خدمة warp-proxy (warp-outbound.sh): SOCKS على 40000 ← WireGuard
WARP_SOCKS=socks5h://127.0.0.1:40000
OLD_PORT=40131 NEW_PORT=40132  # منافذ القياس المؤقتة (127.0.0.1)
# xray-reality في الآخر: لو إنت داخل على الخادم عبر Reality، إعادة تشغيله بتقطع اتصالك ثانية
CONFIGS="/usr/local/etc/xray/config.json:xray /usr/local/etc/xray-xhttp/config.json:xray-xhttp /usr/local/etc/xray-reality/config.json:xray-reality"
MODE="${1:-apply}"

# ---- تعديل إعداد Xray (نفس الكود للتطبيق والرجوع والاختبار) — بيطبع changed أو same أو nowarp ----
patch() {  # $1 = add|remove  $2 = ملف الإعداد  $3 = ملف القيم الأصلية  $4 = ملف المواقع الزيادة  $5 = اسم الخدمة في ملف القيم
  python3 - "$1" "$2" "$3" "$4" "${5:-$2}" <<'PY'
import copy, json, os, sys
op, path, state_path, sites_path, key = sys.argv[1:6]
# عناوين Cloudflare المعلنة (cloudflare.com/ips) — صفحة التحقق بتطلع من المواقع اللي وراها
CLOUDFLARE = """173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18 108.162.192.0/18 190.93.240.0/20
188.114.96.0/20 197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13 104.24.0.0/14 172.64.0.0/13 131.0.72.0/22
2400:cb00::/32 2606:4700::/32 2803:f800::/32 2405:b500::/32 2405:8100::/32 2a06:98c0::/29 2c0f:f248::/32""".split()
# مش ورا Cloudflare بس بتضايق عناوين مراكز البيانات: بحث جوجل وتسجيل الدخول (captcha)، وReddit
NAMES = ["full:google.com", "full:www.google.com", "full:www.google.com.eg", "full:google.com.eg", "full:accounts.google.com",
         "full:consent.google.com", "domain:reddit.com", "domain:redd.it"]
read = lambda p, d: json.load(open(p)) if os.path.exists(p) else d
c = json.load(open(path)); before = copy.deepcopy(c); state = read(state_path, {})
mine = lambda t: (t or "").startswith("fast-")
r = c.setdefault("routing", {})
rules = [x for x in r.get("rules", []) if not mine(x.get("ruleTag"))]
c["outbounds"] = [o for o in c.get("outbounds", []) if not mine(o.get("tag"))]
patched = any(mine(x.get("ruleTag")) for x in r.get("rules", []))
if patched:   # الأول يرجع زي ما كان بالظبط، وبعدين (لو add) يتعدّل من جديد
    if mine((c.get("dns") or {}).get("tag")): c.pop("dns")
    r.pop("domainStrategy", None)
    if state.get(key) is not None: r["domainStrategy"] = state[key]
heavy = [x for x in rules if x.get("ruleTag") == "warp-skip-heavy"]   # يوتيوب وفيسبوك… (مباشرين أصلاً) يستفيدوا من ذاكرة الأسماء كمان
for x in heavy:
    if mine(x.get("outboundTag")): x["outboundTag"] = "direct"
at = next((n for n, x in enumerate(rules) if x.get("ruleTag") == "warp-or-direct"), None)
if op == "add" and at is None:
    r["rules"] = rules
    print("nowarp"); sys.exit()
if op == "add":
    if not patched: state[key] = r.get("domainStrategy")
    warp = {k: rules[at][k] for k in ("balancerTag", "outboundTag") if k in rules[at]}   # نفس طريق WARP الموجود (برجوعه التلقائي)
    extra = [l.split("#")[0].strip() for l in open(sites_path)] if os.path.exists(sites_path) else []
    rules[at:at] = [
        {"type": "field", "ruleTag": "fast-warp-names", "network": "tcp,udp", "domain": NAMES + ["domain:" + s for s in extra if s], **warp},
        {"type": "field", "ruleTag": "fast-warp-cloudflare", "network": "tcp,udp", "ip": CLOUDFLARE, **warp},
        {"type": "field", "ruleTag": "fast-direct", "network": "tcp,udp", "outboundTag": "fast-direct"}]
    for x in heavy: x["outboundTag"] = "fast-direct"
    rules.insert(0, {"type": "field", "ruleTag": "fast-dns", "inboundTag": ["fast-dns"], "outboundTag": "fast-direct"})
    c["outbounds"].append({"protocol": "freedom", "tag": "fast-direct", "streamSettings": {"sockopt": {
        # العنوان من ذاكرة Xray، وتجربة العناوين بالتوازي (IPv6 الأول زي ما النظام بيعمل، والتاني بعد 150 ملي)
        "domainStrategy": "UseIP", "happyEyeballs": {"tryDelayMs": 150, "prioritizeIPv6": True, "interleave": 1, "maxConcurrentTry": 4}}}})
    r["domainStrategy"] = "IPOnDemand"   # القاعدة اللي بعناوين Cloudflare محتاجة عنوان الموقع
    if "dns" not in c:
        c["dns"] = {"tag": "fast-dns", "queryStrategy": "UseSystem", "serveStale": True, "serveExpiredTTL": 86400, "enableParallelQuery": True,
                    "servers": [{"address": "1.1.1.1", "timeoutMs": 1500}, {"address": "8.8.8.8", "timeoutMs": 1500}, "localhost"]}
else:
    state.pop(key, None)
r["rules"] = rules
if c == before:
    print("same"); sys.exit()
os.makedirs(os.path.dirname(state_path) or ".", exist_ok=True)
json.dump(state, open(state_path, "w"))
json.dump(c, open(path, "w"), indent=2, ensure_ascii=False)
print("changed")
PY
}

# CI/المعمل بس: يعدّل ملف إعداد من غير أي حاجة تانية
if [ "$MODE" = --patch ]; then patch "$2" "$3" "$4" "${5:-/nonexistent}"; exit 0; fi

[ "$(id -u)" -eq 0 ] || { echo "Run as root"; exit 1; }
for x in python3 curl xray systemctl; do command -v $x >/dev/null || { echo "ERROR: $x not found"; exit 1; }; done
XRAY=$(command -v xray)
has_fast() { grep -q '"ruleTag": "fast-direct"' "$1" 2>/dev/null; }

# مين بيرمي حزم UDP ومخزنه كام (من غير عناوين)
udp_drops() {
  python3 - <<'PY'
import collections, os, re
who = {}
for p in filter(str.isdigit, os.listdir("/proc")):
    try:
        name = open(f"/proc/{p}/comm").read().strip()
        u = re.findall(r"([^/]+)\.service", open(f"/proc/{p}/cgroup").read())
        if u: name = u[-1]   # اسم الخدمة: أربع خدمات اسم برنامجهم xray
        for f in os.listdir(f"/proc/{p}/fd"):
            m = re.match(r"socket:\[(\d+)\]", os.readlink(f"/proc/{p}/fd/{f}"))
            if m: who[m[1]] = name
    except OSError: pass
n = collections.Counter()
for f in ("/proc/net/udp", "/proc/net/udp6"):
    try:
        for l in open(f).read().splitlines()[1:]:
            v = l.split(); n[who.get(v[9], "?")] += int(v[-1])
    except (OSError, IndexError, ValueError): pass
print("  UDP packets dropped by open sockets: " + (", ".join(f"{k} {v}" for k, v in n.most_common(3) if v) or "none"))
PY
}
# ---- مخزن وصلة WARP (SO_RCVBUF = 8) — بيطبع changed أو same ----
warp_buffer() {  # $1 = add|remove  $2 = الملف
  python3 - "$1" "$2" <<'PY'
import copy, json, sys
c = json.load(open(sys.argv[2])); before = copy.deepcopy(c)
want = {"type": "int", "level": "1", "opt": "8", "value": "16777216", "network": "udp"}
for o in c.get("outbounds", []):
    if o.get("protocol") != "wireguard": continue
    if sys.argv[1] == "add": o.setdefault("streamSettings", {}).setdefault("sockopt", {})["customSockopt"] = [want]
    else:
        ss = o.get("streamSettings", {}); ss.get("sockopt", {}).pop("customSockopt", None)
        if not ss.get("sockopt"): ss.pop("sockopt", None)
        if not ss: o.pop("streamSettings", None)
if c == before: print("same"); sys.exit()
json.dump(c, open(sys.argv[2], "w"), indent=2); print("changed")
PY
}
warp_on() { curl -s -m 5 --noproxy '' -x $WARP_SOCKS https://www.cloudflare.com/cdn-cgi/trace | grep -qE '^warp=(on|plus)'; }
warp_wait() { local t=$((SECONDS + 120)); until warp_on; do [ $SECONDS -lt $t ] || return 1; sleep 2; done; }   # بعد إعادة التشغيل ممكن يسكت لحد 90 ثانية
warp_speed() {  # أحسن رقم من 3 تنزيلات (Mbps)
  local i; for i in 1 2 3; do
    curl -s -m 6 --noproxy '' -x $WARP_SOCKS -o /dev/null -w '%{size_download} %{speed_download}\n' 'https://speed.cloudflare.com/__down?bytes=50000000' || true
  done | awk '$1 > 500000 { v = $2 * 8 / 1e6; if (v > m) m = v } END { printf "%.0f", m }'
}
# $1 = add|remove — نسخة احتياطية، وفحص، وتشغيل، ولو WARP مارجعش بيرجّع القديم
apply_warp() {
  local b a z
  [ -f "$WARP_CFG" ] && systemctl is-active --quiet warp-proxy || { echo "  warp-proxy: not running - skipped"; return 0; }
  cp "$WARP_CFG" "$T/warp.json"
  if [ "$(warp_buffer "$1" "$T/warp.json")" = same ]; then echo "  warp-proxy: already done"; return 0; fi
  $XRAY run -test -c "$T/warp.json" >/dev/null 2>&1 || { echo "  warp-proxy: ERROR Xray refused the new config - nothing changed"; return 1; }
  warp_on || { echo "  warp-proxy: WARP does not answer now - nothing changed, try again later"; return 1; }
  if [ "$1" = add ]; then b=$(warp_speed); fi
  z="$WARP_CFG.bak-speed-$(date +%s)"; cp -a "$WARP_CFG" "$z"; cat "$T/warp.json" > "$WARP_CFG"
  echo "  restarting WARP, it may need up to 2 minutes (Cloudflare sites can be slow until then)"
  systemctl restart warp-proxy || true
  if steady warp-proxy && warp_wait; then
    if [ "$1" = remove ]; then rm -f "$DIR/warp-buffer"; echo "  warp-proxy: OK"; return 0; fi
    touch "$DIR/warp-buffer"; a=$(warp_speed)
    echo "  warp-proxy: OK, download through WARP: $b Mbps -> $a Mbps"
  else
    cat "$z" > "$WARP_CFG"; systemctl restart warp-proxy || true
    echo "  warp-proxy: ERROR WARP did not come back - old config restored"; return 1
  fi
}

# أكبر مخزن استقبال UDP لبرنامج Hysteria2 (بالبايت)
hy_buffer() { ss -Hulnpm 2>/dev/null | grep -A1 '"hysteria"' | grep -o 'rb[0-9]*' | tr -d rb | sort -n | tail -1; }

status() {
  local e f u
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || continue
    echo "  $u: $(has_fast "$f" && echo 'boost ON' || echo 'boost off') ($(systemctl is-active "$u" 2>/dev/null || true))"
  done
  echo "  warp-proxy: $(systemctl is-active warp-proxy 2>/dev/null || true), $(grep -q customSockopt "$WARP_CFG" 2>/dev/null && echo 'big' || echo 'small') UDP buffer"
  if [ -s "$SITES" ]; then echo "  extra sites on WARP: $(tr '\n' ' ' < "$SITES")"; fi
  echo "  UDP buffer limit: $(( $(sysctl -n net.core.rmem_max) / 1024 )) KB"
  udp_drops
}

case "$MODE" in
  apply|--test|--repatch|--revert) ;;
  --status) status; exit 0 ;;
  --warp)
    [ -x "$CMD" ] || { echo "ERROR: not installed yet - run: bash speed-boost.sh"; exit 1; }
    s=$(printf '%s' "${3:-}" | tr 'A-Z' 'a-z' | sed -E 's#^[a-z]+://##; s#[/:?].*##; s#^www\.##')
    printf '%s' "$s" | grep -qE '^([a-z0-9-]+\.)+[a-z]{2,}$' || { echo "usage: speed-boost --warp add site.com   (or: del site.com)"; exit 1; }
    touch "$SITES"
    case "${2:-}" in
      add) grep -qxF -- "$s" "$SITES" || echo "$s" >> "$SITES" ;;
      del) grep -vxF -- "$s" "$SITES" > "$SITES.tmp" || true; mv "$SITES.tmp" "$SITES" ;;
      *) echo "usage: speed-boost --warp add site.com   (or: del site.com)"; exit 1 ;;
    esac
    MODE=--repatch; set -- --repatch ;;
  *) echo "ERROR: unknown option $MODE"; sed -n '/^#   bash speed-boost.sh  /,/--revert/p' "$0"; exit 1 ;;
esac

# بيكمّل في الخلفية بعيد عن جلسة SSH: لو إنت داخل عبر النفق، إعادة تشغيل Xray بتقفل الجلسة والسكربت كان هيموت في النص
if [ -z "${SPEED_BG:-}" ]; then
  [ -f "$0" ] || { echo "ERROR: save the script to a file first, then run it"; exit 1; }
  flock -n /run/speed-boost.lock true || { echo "ERROR: another speed-boost is running - wait a minute, then:  cat $LOG"; exit 1; }
  : > "$LOG"
  SPEED_BG=1 setsid nohup bash "$0" "$@" > "$LOG" 2>&1 < /dev/null &
  P=$!
  echo "If the connection drops, wait a minute, reconnect and run:  cat $LOG"; echo
  tail -n +1 -f --pid=$P "$LOG" 2>/dev/null || true
  wait $P; exit $?
fi

exec 9> /run/speed-boost.lock; flock -n 9 || { echo "ERROR: another speed-boost is running - wait a minute"; exit 1; }

# ---- قياس: الإعداد القديم والجديد شغّالين مع بعض على منافذ مؤقتة، من غير ما نلمس الخدمات ----
compare() {  # $1 = الإعداد القديم  $2 = الجديد ← 0 لو الجديد يستاهل
  XRAY=$XRAY python3 - "$1" "$2" "$OLD_PORT" "$NEW_PORT" <<'PY'
import json, os, statistics, subprocess, sys, tempfile, threading, time
old, new, po, pn = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
T = tempfile.mkdtemp(); run = []
PLAIN = ["www.wikipedia.org", "www.bbc.com", "www.microsoft.com", "www.apple.com", "github.com", "www.yahoo.com", "www.samsung.com", "www.amazon.com"]
CF = ["www.cloudflare.com", "discord.com", "www.canva.com"]
def curl(port, url, *a, t=8):
    x = subprocess.run(["curl", "-s", "-m", str(t), *(["-x", f"socks5h://127.0.0.1:{port}"] if port else ["--noproxy", "*"]), *a, url], capture_output=True, text=True)
    return x.stdout
def start(path, port):
    c = json.load(open(path))
    for k in ("api", "metrics", "stats", "reverse"): c.pop(k, None)   # منافذ وملفات الخدمة الأصلية
    c["log"] = {"loglevel": "none"}
    c["inbounds"] = [{"tag": "probe", "listen": "127.0.0.1", "port": port, "protocol": "socks", "settings": {"udp": False}}]
    p = f"{T}/{port}.json"; json.dump(c, open(p, "w"))
    run.append(subprocess.Popen([os.environ["XRAY"], "run", "-c", p], close_fds=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
def done(ok, why=""):
    for p in run: p.kill()
    for f in os.listdir(T): os.unlink(f"{T}/{f}")
    os.rmdir(T)
    if why: print("  " + why)
    sys.exit(0 if ok else 1)
start(old, po); start(new, pn)
trace = lambda p: next((l[5:] for l in curl(p, "https://www.cloudflare.com/cdn-cgi/trace", t=5).splitlines() if l.startswith("warp=")), "")
w = {}
for _ in range(8):   # أول فحص لـ WARP بياخد ثواني
    time.sleep(2); w = {p: trace(p) for p in (po, pn)}
    if all(v in ("on", "plus") for v in w.values()): break
if any(p.poll() is not None for p in run): done(False, "the test copy of Xray did not start")
got = {(p, k): [] for p in (po, pn) for k in ("plain", "cf")}
def site(h, kind):
    for i in range(4):
        for p in ((po, pn) if i % 2 else (pn, po)):
            v = curl(p, f"https://{h}/", "-I", "-o", "/dev/null", "-w", "%{http_code} %{time_starttransfer}").split()
            got[p, kind].append(float(v[1]) * 1000 if len(v) == 2 and v[0] != "000" else None)
ts = [threading.Thread(target=site, args=(h, k)) for k, l in (("plain", PLAIN), ("cf", CF)) for h in l]
for t in ts: t.start()
for t in ts: t.join()
mid = lambda p, k: statistics.median([x for x in got[p, k] if x] or [9999])
bad = lambda p, k: sum(x is None for x in got[p, k])
def speed(p):
    for u in ("https://proof.ovh.net/files/10Mb.dat", "https://fsn1-speed.hetzner.com/100MB.bin"):
        v = curl(p, u, "-r", "0-9999999", "-o", "/dev/null", "-w", "%{size_download} %{speed_download}", t=9).split()
        if len(v) == 2 and float(v[0]) > 1e6: return float(v[1]) * 8 / 1e6
    return 0
so, sn = speed(po), speed(pn)
n = len(got[po, "plain"]); m = len(got[po, "cf"])
print(f"  ordinary sites, open time:   {mid(po, 'plain'):.0f} ms -> {mid(pn, 'plain'):.0f} ms   (failed {bad(po, 'plain')} -> {bad(pn, 'plain')} of {n})")
print(f"  sites behind Cloudflare:     {mid(po, 'cf'):.0f} ms -> {mid(pn, 'cf'):.0f} ms   (failed {bad(po, 'cf')} -> {bad(pn, 'cf')} of {m}), "
      + ("still on WARP" if w[pn] in ("on", "plus") else "NOT on WARP" if w[po] in ("on", "plus") else "WARP does not answer now, direct as before"))
if so and sn: print(f"  download, ordinary site:     {so:.0f} Mbps -> {sn:.0f} Mbps")
if w[po] in ("on", "plus") and w[pn] not in ("on", "plus"): done(False, "Cloudflare sites would leave WARP")
if bad(pn, "plain") > bad(po, "plain") + 1 or bad(pn, "cf") > bad(po, "cf") + 1: done(False, "the new way fails more often")
if mid(pn, "plain") > mid(po, "plain") * 0.95: done(False, "the new way is not faster")
done(True)
PY
}

# شغّالة وثابتة؟ نفس البرنامج لازم يفضل عايش 3 ثواني (is-active لوحدها بتقول active في نص «يقع ويقوم»)
steady() {
  local p; sleep 1
  p=$(systemctl show -p MainPID --value "$1"); [ "${p:-0}" != 0 ] || return 1
  sleep 3
  systemctl is-active --quiet "$1" && [ "$(systemctl show -p MainPID --value "$1")" = "$p" ]
}

T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
apply_xray() {  # $1 = add|remove
  local e f u b res fail=0
  mkdir -p "$DIR"
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || continue
    if [ "$1" = remove ] && ! has_fast "$f"; then continue; fi
    cp "$f" "$T/new.json"; cp "$STATE" "$T/state.json" 2>/dev/null || echo '{}' > "$T/state.json"
    if ! res=$(patch "$1" "$T/new.json" "$T/state.json" "$SITES" "$u"); then echo "  $u: ERROR while editing - nothing changed"; fail=1; continue; fi
    case "$res" in
      same) echo "  $u: already done"; continue ;;
      nowarp) echo "  $u: not using WARP - left as it is"; continue ;;
    esac
    if ! $XRAY run -test -c "$T/new.json" >/dev/null 2>&1; then
      echo "  $u: ERROR Xray refused the new config - nothing changed:"; $XRAY run -test -c "$T/new.json" 2>&1 | tail -2 | sed -E 's/^/    /' || true
      fail=1; continue
    fi
    b="$f.bak-speed-$(date +%s)"; cp -a "$f" "$b"
    cat "$T/new.json" > "$f"          # cat مش mv: نفس الصاحب والصلاحيات
    systemctl restart "$u" || true
    if steady "$u"; then
      cp "$T/state.json" "$STATE"; echo "  $u: OK"
    else
      echo "  $u: ERROR stopped after the change - old config restored"; cat "$b" > "$f"; systemctl restart "$u" || true; fail=1
    fi
  done
  return $fail
}

if [ "$MODE" = --repatch ]; then
  [ -x "$CMD" ] || { echo "ERROR: not installed"; exit 1; }
  apply_xray add; exit $?
fi

if [ "$MODE" = --revert ]; then
  echo "== removing the boost"
  apply_xray remove || { echo "Some service was not reverted - see the lines above"; exit 1; }
  if [ -f "$DIR/warp-buffer" ]; then apply_warp remove || { echo "WARP was not reverted - see the lines above"; exit 1; }; fi
  if [ -f "$SYSCTL" ]; then
    rm -f "$SYSCTL"
    if [ -f "$DIR/sysctl.old" ]; then sysctl -q -p "$DIR/sysctl.old" 2>/dev/null || true; fi
  fi
  rm -rf "$DIR"; rm -f "$CMD"
  echo; echo "==== DONE: everything is back as it was ===="
  exit 0
fi

# ---- 1) القياس ----
echo "== comparing old and new, about 40 seconds (nothing is changed yet)"
SRC=""
for e in $CONFIGS; do f=${e%%:*}
  if [ -f "$f" ] && ! has_fast "$f" && grep -q '"warp-or-direct"' "$f"; then SRC=$f; [ "${e##*:}" = xray ] || break; fi
done
if [ -z "$SRC" ]; then
  echo "  no service left to boost (already done, or WARP is not in use)"
  [ "$MODE" != --test ] || exit 0
else
  cp "$SRC" "$T/old.json"; cp "$SRC" "$T/cand.json"; echo '{}' > "$T/s.json"
  patch add "$T/cand.json" "$T/s.json" "$SITES" >/dev/null
  if ! $XRAY run -test -c "$T/cand.json" >/dev/null 2>&1; then
    echo "  Xray refused the new config:"; $XRAY run -test -c "$T/cand.json" 2>&1 | tail -2 | sed 's/^/    /' || true
    echo; echo "==== NOT APPLIED: nothing was changed ===="; exit 1
  fi
  if ! compare "$T/old.json" "$T/cand.json"; then echo; echo "==== NOT APPLIED: nothing was changed ===="; exit 1; fi
  if [ "$MODE" = --test ]; then echo; echo "==== TEST ONLY: nothing was changed ===="; exit 0; fi
fi

# ---- 2) مخزن UDP ----
echo; echo "== UDP buffers"
udp_drops
mkdir -p "$DIR"
KEYS="net.core.rmem_max=16777216 net.core.wmem_max=16777216 net.core.rmem_default=2097152"
if [ ! -f "$SYSCTL" ]; then
  : > "$DIR/sysctl.old"; echo "# SniTunnel speed-boost.sh (problems.md #116)" > "$SYSCTL.tmp"
  for kv in $KEYS; do k=${kv%%=*}; v=${kv#*=}; cur=$(sysctl -n "$k")
    if [ "$cur" -lt "$v" ]; then echo "$k = $cur" >> "$DIR/sysctl.old"; echo "$k = $v" >> "$SYSCTL.tmp"; fi   # مانقلّلش قيمة أكبر موجودة
  done
  mv "$SYSCTL.tmp" "$SYSCTL"
  if ! sysctl -q -p "$SYSCTL" 2>/dev/null || [ "$(sysctl -n net.core.rmem_max)" -lt 16777216 ]; then echo "  this server does not allow changing the limit - left as it is"; rm -f "$SYSCTL"
  fi
fi
echo "  limit is now $(( $(sysctl -n net.core.rmem_max) / 1024 )) KB"
HB=$(hy_buffer || true)
if [ -n "$HB" ] && [ "$HB" -lt 4000000 ] && [ "$(sysctl -n net.core.rmem_max)" -ge 4000000 ] && systemctl is-active --quiet hysteria-server; then
  systemctl restart hysteria-server; sleep 2
  echo "  hysteria-server: restarted ($(systemctl is-active hysteria-server || true)), its buffer $(( HB / 1024 )) KB -> $(( $(hy_buffer || echo 0) / 1024 )) KB"
elif [ -n "$HB" ]; then echo "  hysteria-server: buffer is already big ($(( HB / 1024 )) KB) - not restarted"; fi

# ---- 3) الخدمات ----
echo; echo "== Xray services"
[ "$(readlink -f "$0")" = "$CMD" ] || install -m 0755 "$0" "$CMD"
OK=1; apply_xray add || OK=0
echo; echo "== WARP"
apply_warp add || OK=0
echo; status
echo
if [ $OK = 1 ]; then echo "==== DONE: boost is ON ===="; else echo "==== PARTLY DONE: see the ERROR lines above ===="; fi
echo "To undo everything:  speed-boost --revert"
[ $OK = 1 ]
