#!/usr/bin/env bash
# «إيه اللي في الخادم ممكن يخلّي النت غير مستقر؟» — قراية بس، مابيغيّرش أي حاجة (problems.md #115)
#   bash server-health.sh        (حوالي 45 ثانية، وبينزّل 20 ميجا على الخادم نفسه)
#
# بيقيس في نفس الوقت: الخروج للنت مباشر وعبر WARP، والباب المحلي (nginx + Caddy)، ونفس الباب من برّه عبر Cloudflare.
# وبيقرا: حدود nginx، إعادة تشغيل الخدمات، الذاكرة والمعالج (steal)، conntrack، وحزم اترمت أو اتقفلت.
# مابيطبعش أي عنوان IP ولا اسم موقع ولا مفتاح.
set -u
[ "$(id -u)" -eq 0 ] || { echo "run as root"; exit 1; }
N="${N:-30}" exec python3 -I - <<'PY'
import collections, json, os, re, shutil, subprocess, threading, time
N = int(os.environ.get("N", "30")); WARP = "socks5h://127.0.0.1:40000"
bad, warn = [], []
def out(*c, t=20):
    try: return subprocess.run(c, capture_output=True, text=True, timeout=t, errors="replace").stdout
    except Exception: return ""
def read(p):
    try: return open(p, errors="replace").read()
    except OSError: return ""
def num(s, d=0):
    try: return int(str(s).strip())
    except ValueError: return d
def say(level, text):
    print({"ok": "  OK   ", "w": "  WARN ", "b": "  BAD  ", "i": "       "}[level] + text, flush=True)
    if level == "b": bad.append(text)
    if level == "w": warn.append(text)

# نطاق من إعداد Caddy ورا Cloudflare فعلاً (فيه cf-ray) — مابيتطبعش
doms = list(dict.fromkeys(re.findall(r"^\s*(?:https?://)?((?:[a-z0-9-]+\.)+[a-z]{2,})(?::\d+)?[\s,{]", read("/etc/caddy/Caddyfile"), re.M | re.I)))
CF = next((d for d in doms[:6] if "cf-ray" in out("curl", "-s", "-o", "/dev/null", "-D", "-", "-m", "5", f"https://{d}/").lower()), None)
DOM = CF or (doms or [None])[0]
UNITS = "nginx caddy xray xray-xhttp xray-reality warp-proxy hysteria-server awg-quick@awg0 ws80 keeper video-shaper".split()

# ---- عدّادات قبل وبعد ----
def table(path):
    d = {}; l = read(path).splitlines()
    for a, b in zip(l[::2], l[1::2]):
        k, v = a.split(), b.split()
        for x, y in zip(k[1:], v[1:]): d[k[0] + x] = num(y)
    return d
def cpu(): return [int(x) for x in (read("/proc/stat").splitlines() or ["cpu 0"])[0].split()[1:]]
def procs():
    d = {}
    for p in filter(str.isdigit, os.listdir("/proc")):
        m = re.match(r"\d+ \((.*)\) \S (.*)", read(f"/proc/{p}/stat"), re.S)
        if m: f = m.group(2).split(); d[p, m.group(1)] = int(f[10]) + int(f[11])
    return d
def snap(): return {**table("/proc/net/netstat"), **table("/proc/net/snmp")}, cpu(), procs(), time.time()

# ---- 1) طلبات صغيرة كل ثانية على كل طريق في نفس الوقت ----
got = {}
def probe(name, *args):
    r = got.setdefault(name, [])
    def one():
        o = out("curl", "-s", "-o", "/dev/null", "-m", "5", "-w", "%{http_code} %{time_total}", *args, t=8).split()
        r.append((o[0], float(o[1]) * 1000) if len(o) == 2 and o[0] != "000" else None)
    ts = []
    for _ in range(N):
        t = threading.Thread(target=one); t.start(); ts.append(t); time.sleep(1)
    for t in ts: t.join()
U = "https://www.gstatic.com/generate_204"
jobs = [("direct", (U,))]
if out("ss", "-Hltn", "sport = :40000").strip(): jobs.append(("WARP", ("-x", WARP, U)))
if DOM: jobs.append(("local", ("-k", "--resolve", f"{DOM}:443:127.0.0.1", f"https://{DOM}/")))
if CF: jobs.append(("cloudflare", (f"https://{CF}/",)))
print(f"SniTunnel server health - read only, about {N + 15} seconds ...", flush=True)
a = snap(); ping = {}
ths = [threading.Thread(target=probe, args=(n, *x)) for n, x in jobs]
def loss(n, h): ping[n] = out("ping", "-n", "-q", "-c", str(N * 4), "-i", "0.25", "-W", "2", h, t=N + 15)
ths += [threading.Thread(target=loss, args=x) for x in (("Cloudflare", "1.1.1.1"), ("Google", "8.8.8.8"))] if shutil.which("ping") else []
for t in ths: t.start()
for t in ths: t.join()
b = snap()

print("\n== small requests, one per second")
LABEL = {"direct": "server -> internet, direct", "WARP": "server -> internet, via WARP", "local": "nginx + Caddy, from inside", "cloudflare": "nginx + Caddy, through Cloudflare"}
def stats(n):
    r = got.get(n) or []; ok = sorted(x[1] for x in r if x)
    return len(r), len(r) - len(ok), (ok[len(ok) // 2] if ok else 0), (ok[-1] if ok else 0), sum(x > 1500 for x in ok)
base = stats("direct")[2]
for n in LABEL:
    if n not in got: say("i", f"{LABEL[n]}: not checked"); continue
    c, f, mid, top, slow = stats(n); e52 = sum(1 for x in got[n] if x and x[0][:2] == "52") if n == "cloudflare" else 0
    t = f"{LABEL[n]}: {f} of {c} failed, {slow} slow, usual {mid:.0f} ms, worst {top:.0f} ms" + (f", {e52} Cloudflare 52x errors" if e52 else "")
    say("b" if f + e52 >= max(2, c * 0.07) else "w" if f + e52 or slow >= 2 or n == "WARP" and mid > max(400, base * 5) else "ok", t)
for n, o in ping.items():
    m = re.search(r"([\d.]+)% packet loss", o)
    if m: say("b" if float(m[1]) >= 3 else "w" if float(m[1]) >= 1 else "ok", f"packet loss server -> {n}: {float(m[1]):g}%")
def dl(*x):
    o = out("curl", "-s", "-o", "/dev/null", "-m", "8", "-w", "%{size_download} %{speed_download}", *x, "https://speed.cloudflare.com/__down?bytes=10000000", t=12).split()
    return float(o[1]) * 8 / 1e6 if len(o) == 2 and float(o[0]) > 1e5 else 0
d = dl(); w = dl("-x", WARP) if "WARP" in got else None
say("ok" if d > 40 else "w", f"download speed direct: {d:.0f} Mbps")
if w is not None: say("ok" if w > 25 else "w" if w > 8 else "b", f"download speed via WARP: {w:.0f} Mbps")

print("\n== services")
def props(u): return dict(l.split("=", 1) for l in out("systemctl", "show", u, "-p", "LoadState,ActiveState,NRestarts,MainPID,ActiveEnterTimestamp").splitlines() if "=" in l)
for u in UNITS:
    p = props(u)
    if p.get("LoadState") != "loaded": continue
    n = num(p.get("NRestarts")); since = " ".join(p.get("ActiveEnterTimestamp", "").split()[1:3]); pid = p.get("MainPID", "0"); fd = ""
    lvl = "ok"
    if pid != "0" and os.path.isdir(f"/proc/{pid}/fd"):
        used = len(os.listdir(f"/proc/{pid}/fd")); m = re.search(r"Max open files\s+(\d+)", read(f"/proc/{pid}/limits")); lim = int(m[1]) if m else 0
        fd = f", files {used}/{lim}"
        if lim and used > lim * 0.7: lvl = "b"
    if p.get("ActiveState") != "active": lvl = "b"
    elif n and lvl == "ok": lvl = "w"
    say(lvl, f"{u}: {p.get('ActiveState')}, crashed {n} times, up since {since}{fd}")

print("\n== nginx limit")
conf = out("nginx", "-T") if shutil.which("nginx") else ""
if conf:
    m = re.search(r"^\s*worker_connections\s+(\d+)", conf, re.M); lim = int(m[1]) if m else 512
    per = collections.Counter(re.findall(r'"nginx",pid=(\d+)', out("ss", "-Htnp", "state", "established")))
    top = max(per.values(), default=0)
    say("b" if top > lim * 0.7 else "w" if top > lim * 0.4 else "ok", f"busiest worker holds {top} of {lim} connections now ({len(per)} workers busy)")
    day = {time.strftime("%Y/%m/%d", time.localtime(time.time() - x)) for x in (0, 86400)}
    log = [l for l in (read("/var/log/nginx/error.log.1") + read("/var/log/nginx/error.log")).splitlines() if l[:10] in day]
    for name, pat, lvl in (("ran out of connections", "worker_connections are not enough", "b"), ("ran out of files", "Too many open files", "b"),
                           ("backend refused", r"connect\(\) failed", "w"), ("backend timed out", "upstream timed out", "w")):
        hit = [l for l in log if re.search(pat, l)]
        say(lvl if hit else "ok", f"{name}: {len(hit)} times since yesterday" + (f", last {hit[-1][5:16]}" if hit else ""))
else: say("i", "nginx not found")

print("\n== machine")
(na, ca, pa, ta), (nb, cb, pb, tb) = a, b
dc = [y - x for x, y in zip(ca, cb)]; tot = sum(dc[:8]) or 1; cores = os.cpu_count() or 1
steal = dc[7] * 100 / tot if len(dc) > 7 else 0; idle = (dc[3] + dc[4]) * 100 / tot if len(dc) > 4 else 100
say("b" if steal >= 10 else "w" if steal >= 3 else "ok", f"CPU taken by other customers of the host (steal): {steal:.1f}%")
say("b" if idle < 10 else "w" if idle < 30 else "ok", f"CPU busy {100 - idle:.0f}% of {cores} cores")
hz = os.sysconf("SC_CLK_TCK"); use = collections.Counter()
for k, v in pb.items(): use[k[1]] += max(0, v - pa.get(k, v))
say("i", "most CPU: " + ", ".join(f"{n} {v * 100 / hz / (tb - ta):.0f}%" for n, v in use.most_common(4) if v))
mem = {k: int(v) for k, v in re.findall(r"(\w+):\s+(\d+) kB", read("/proc/meminfo"))}; free = mem.get("MemAvailable", 0) * 100 / (mem.get("MemTotal", 1))
say("b" if free < 7 else "w" if free < 15 else "ok", f"memory free {free:.0f}%, swap used {(mem.get('SwapTotal', 0) - mem.get('SwapFree', 0)) // 1024} MB")
du = shutil.disk_usage("/"); say("b" if du.free / du.total < 0.04 else "w" if du.free / du.total < 0.1 else "ok", f"disk free {du.free * 100 // du.total}%")
k = out("journalctl", "-k", "--since", "-24h", "--no-pager", "-o", "cat", t=25)
oom = re.findall(r"Killed process \d+ \(([^)]+)\)", k)
say("b" if oom else "ok", f"killed for lack of memory in 24h: {len(oom)}" + (f" ({', '.join(sorted(set(oom)))[:60]})" if oom else ""))
c, mx = num(read("/proc/sys/net/netfilter/nf_conntrack_count")), num(read("/proc/sys/net/netfilter/nf_conntrack_max")); full = len(re.findall("nf_conntrack: .*table full", k))
if mx: say("b" if full or c > mx * 0.8 else "w" if c > mx * 0.5 else "ok", f"connection table {c}/{mx}, overflowed {full} times in 24h")
if "NTPSynchronized=no" in out("timedatectl", "show"): say("w", "clock is not synchronized")

print("\n== lost or refused packets")
df = lambda x: nb.get(x, 0) - na.get(x, 0)
r = df("Tcp:RetransSegs") * 100 / max(1, df("Tcp:OutSegs"))
say("b" if r >= 8 else "w" if r >= 3 else "ok", f"TCP resent during the test: {r:.1f}%")
q = df("TcpExt:ListenOverflows") + df("TcpExt:ListenDrops"); say("b" if q else "ok", f"new connections dropped by a full queue: {q} now, {nb.get('TcpExt:ListenOverflows', 0)} since boot")
u, g = df("Udp:RcvbufErrors") + df("Udp:SndbufErrors"), max(1, df("Udp:InDatagrams")); say("b" if u * 100 / g > 1 else "w" if u else "ok", f"UDP dropped by a full buffer: {u} now, {nb.get('Udp:RcvbufErrors', 0)} since boot")
blk = len([l for l in k.splitlines() if "UFW BLOCK" in l and "PROTO=TCP" in l and re.search(r"DPT=443 ", l) and " SYN " in l])
say("w" if blk > 20 else "ok", f"firewall blocked new connections to 443: {blk} in 24h")
if shutil.which("fail2ban-client"):
    j = re.search(r"Jail list:\s*(.*)", out("fail2ban-client", "status")); names = [x.strip() for x in j[1].split(",") if x.strip()] if j else []
    say("i", "fail2ban: " + (", ".join(f"{n} {(re.search(r'Currently banned:\s*(\d+)', out('fail2ban-client', 'status', n)) or [0, '?'])[1]} banned" for n in names) or "no jails"))
peers = collections.defaultdict(set)
for l in out("ss", "-Htunp", "state", "established").splitlines() + out("ss", "-Hunp").splitlines():
    f = l.split(); m = re.search(r'\("([^"]+)"', l); ad = [x for x in f if re.search(r":\d+$", x)]
    if m and len(ad) > 1: peers[m[1]].add(ad[1])
say("i", "most connections: " + (", ".join(f"{n} {len(s)}" for n, s in sorted(peers.items(), key=lambda x: -len(x[1]))[:5]) or "-"))

print("\n== repeated errors, last 3 hours")
def clean(s):
    # Caddy وHysteria بيكتبوا JSON: الرسالة والخطأ بس (الباقي فيه عناوين ومواقع)
    i = s.find("{")
    if i >= 0:
        try: o = json.loads(s[i:]); s = f"{s[:i]} {o.get('msg', '')}: {o.get('error', o.get('err', ''))}"
        except ValueError: s = s[:i]
    s = re.sub(r"^\S*\d{4}[/-]\d\d[/-]\d\d[ T][\d:.]+Z?\s*", "", s); s = re.sub(r"\[\d+\]\s*", "", s)
    s = re.sub(r"\b[0-9a-f]{8}-[0-9a-f-]{27}\b", "[id]", s, flags=re.I); s = re.sub(r"\b\d{1,3}(?:\.\d{1,3}){3}\b(:\d+)?", "[ip]", s)
    s = re.sub(r"\[?\b(?:[0-9a-f]{0,4}:){2,}[0-9a-f:.]*\]?(:\d+)?", "[ip]", s, flags=re.I); s = re.sub(r"\b(?:[a-z0-9_-]+\.)+[a-z]{2,}\b(:\d+)?", "[host]", s, flags=re.I)
    s = re.sub(r"(?<![\w\]])/[^\s\"']+", "[path]", s); s = re.sub(r"\b[A-Za-z0-9+/_=-]{24,}", "[..]", s); return re.sub(r"\d{3,}", "N", s)
any_ = False
for u in UNITS:
    c = collections.Counter(clean(l) for l in out("journalctl", "-u", u, "--since", "-3h", "--no-pager", "-o", "cat", t=25).splitlines() if re.search(r"error|fail|timeout|warn|refused|reset|dead", l, re.I))
    if c: any_ = True; say("i", f"{u}: {sum(c.values())} lines")
    for t, n in c.most_common(2): say("i", f"   x{n} {t[-150:]}")
if not any_: say("ok", "none")

print("\n==== RESULT ====")
for t in bad: print("BAD   " + t)
for t in warn: print("WARN  " + t)
if not bad and not warn: print("nothing wrong found on the server")
PY
