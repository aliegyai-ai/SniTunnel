#!/usr/bin/env python3
"""server/speed-boost.sh بـ Xray حقيقي في شبكة معزولة (problems.md #116).
عناوين عامة وهمية على lo: Cloudflare (104.16.9.9)، موقع عادي (151.101.9.9)، جوجل (142.250.9.9)، DNS (1.1.1.1 و8.8.8.8)، وWARP وهمي.
الإعداد من سكربتات الخادم نفسها (warp-outbound ← keeper ← video-shaper ← speed-boost)، والموبايل = Xray بـ VLESS.
  sudo python3 speed_boost_e2e.py <xray-linux> <workdir>"""
import base64, json, os, re, socket, struct, subprocess, sys, threading, time

XRAY, W = os.path.abspath(sys.argv[1]), os.path.abspath(sys.argv[2])
if os.environ.get("IN_NS") != "1":   # شبكة وملف resolv.conf لوحدنا — مانلمسش شبكة الجهاز
    os.makedirs(W, exist_ok=True)
    os.execvpe("unshare", ["unshare", "-n", "-m", "--kill-child", "-f", sys.executable, "-u", __file__, XRAY, W], {**os.environ, "IN_NS": "1"})
SERVER = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "server")
w = lambda n: os.path.join(W, n)
IPS = {"cf.test": "104.16.9.9", "plain.test": "151.101.9.9", "www.bbc.com": "151.101.9.9", "www.google.com": "142.250.9.9",
       "www.youtube.com": "142.250.9.9", "inside.test": "10.1.1.1", "moved.test": "151.101.9.9"}
down, procs = set(), []


def fail(m):
    print("::error::" + m)
    for n in ("server.log",):
        if os.path.exists(w(n)): print(open(w(n)).read()[-2500:])
    [p.kill() for p in procs]
    sys.exit(1)


def check(ok, m):
    if not ok: fail(m)
    print("✓ " + m)
    if os.environ.get("GITHUB_STEP_SUMMARY"): open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(f"- ✓ {m}\n")


sh = lambda *a: subprocess.run(a, check=True, capture_output=True, text=True).stdout.strip()
sh("mount", "--make-rprivate", "/")
sh("ip", "link", "set", "lo", "up")
for a in ("1.1.1.1", "8.8.8.8", "9.9.9.9", "203.0.113.5", "104.28.7.7", "151.101.8.8", *set(IPS.values())): sh("ip", "addr", "add", a + "/32", "dev", "lo")
sh("ip", "route", "add", "default", "dev", "lo", "src", "203.0.113.5")
open(w("resolv.conf"), "w").write("nameserver 9.9.9.9\n")
sh("mount", "--bind", w("resolv.conf"), os.path.realpath("/etc/resolv.conf"))


def dns(ip):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.bind((ip, 53))
    def one(d, a):
        q, i, n = d[12:], 0, []
        while q[i]: n.append(q[i + 1:i + 1 + q[i]].decode()); i += q[i] + 1
        name, t = ".".join(n).lower(), struct.unpack(">H", q[i + 1:i + 3])[0]
        if ip in down: return
        time.sleep(0.1)
        ad = IPS.get(name)
        ans = struct.pack(">HHHIH4s", 0xC00C, 1, 1, 2, 4, socket.inet_aton(ad)) if ad and t == 1 else b""
        s.sendto(d[:2] + (b"\x81\x80" if ad else b"\x81\x83") + struct.pack(">HHHH", 1, bool(ans), 0, 0) + q[:i + 5] + ans, a)
    while True:
        d, a = s.recvfrom(2048); threading.Thread(target=one, args=(d, a), daemon=True).start()


def tcp(ip, port, fn):
    s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind((ip, port)); s.listen(64)
    def one(c, a):
        try: fn(c, a, ip)
        except OSError: pass
        finally: c.close()
    while True:
        c, a = s.accept(); threading.Thread(target=one, args=(c, a), daemon=True).start()


def site(c, a, ip):   # بيقول الطلب جه منين: WARP ولا مباشر
    c.recv(4096); b = f"{'warp' if a[0] == '104.28.7.7' else 'direct'} {ip}".encode()
    c.sendall(b"HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: %d\r\n\r\n" % len(b) + b)


def warp(c, a, ip):
    c.recv(262); c.sendall(b"\5\0"); v = c.recv(4)
    if "warp" in down: time.sleep(20); return
    h = socket.inet_ntoa(c.recv(4)) if v[3] == 1 else c.recv(c.recv(1)[0]).decode()
    port, = struct.unpack(">H", c.recv(2))
    u = socket.create_connection((IPS.get(h, h if h[0].isdigit() else "104.16.9.9"), port), 5, source_address=("104.28.7.7", 0))
    c.sendall(b"\5\0\0\1" + bytes(6))
    def pipe(x, y):
        while (d := x.recv(65536)): y.sendall(d)
        y.shutdown(socket.SHUT_WR)
    threading.Thread(target=pipe, args=(u, c), daemon=True).start(); pipe(c, u); time.sleep(0.5)


for ip in ("1.1.1.1", "8.8.8.8", "9.9.9.9"): threading.Thread(target=dns, args=(ip,), daemon=True).start()
for ip in {*IPS.values(), "151.101.8.8"}: threading.Thread(target=tcp, args=(ip, 80, site), daemon=True).start()
threading.Thread(target=tcp, args=("127.0.0.1", 40000, warp), daemon=True).start()

# ── الإعداد من السكربتات ──
UID, cfg = "11111111-2222-4333-8444-555555555555", w("server.json")
PRIV = ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"]
load = lambda: json.load(open(cfg))
json.dump({"log": {"loglevel": "warning"}, "inbounds": [{"listen": "127.0.0.1", "port": 10443, "protocol": "vless",
           "settings": {"clients": [{"id": UID}], "decryption": "none"}, "streamSettings": {"network": "tcp"},
           "sniffing": {"enabled": True, "destOverride": ["http", "tls", "quic"], "routeOnly": True}}],
           "outbounds": [{"protocol": "freedom", "tag": "direct"}, {"protocol": "blackhole", "tag": "block"}],
           "routing": {"rules": [{"type": "field", "ip": PRIV, "outboundTag": "block"}]}}, open(cfg, "w"))
json.dump({"protocol": "socks", "tag": "warp", "settings": {"servers": [{"address": "127.0.0.1", "port": 40000}]}}, open(w("warp.json"), "w"))
json.dump({"on": True, "services": [{"name": "youtube", "port": 7450, "kbps": 1500, "burst_kb": 1024, "free_kb": 0}]}, open(w("shaper.json"), "w"))
warp_py = re.search(r"^patch\(\) \{.*?<<'PY'\n(.*?)^PY$", open(f"{SERVER}/warp-outbound.sh").read(), re.S | re.M).group(1)
warp_patch = lambda: sh(sys.executable, "-c", warp_py, "add", cfg, w("warp.json"), "balancer")
video_patch = lambda: sh("bash", f"{SERVER}/video-shaper.sh", "--patch", "add", cfg, w("shaper.json"))
boost = lambda op: sh("bash", f"{SERVER}/speed-boost.sh", "--patch", op, cfg, w("state.json"), w("sites"))

before = load()
check(boost("add") == "nowarp" and load() == before, "من غير WARP: الإعداد مابيتلمسش")
warp_patch(); sh("bash", f"{SERVER}/keeper-setup.sh", "--patch", "add", cfg, "yes"); video_patch()
base = load()
check(boost("add") == "changed" and boost("add") == "same", "التطبيق، ومرة تانية = مفيش تغيير")
done = load()
check([x.get("ruleTag") or "private" for x in done["routing"]["rules"]] ==
      ["fast-dns", "keeper", "private", "video-quic", "video-youtube", "warp-skip-heavy", "fast-warp-names", "fast-warp-cloudflare", "fast-direct", "warp-or-direct"], "ترتيب القواعد")
boost("remove")
check(load() == base, "الرجوع = الأصل بالظبط")
c = load(); c["routing"]["domainStrategy"] = "IPIfNonMatch"; json.dump(c, open(cfg, "w")); boost("add"); boost("remove")
check(load() == c, "الرجوع بيحافظ على domainStrategy الأصلية")
json.dump(base, open(cfg, "w")); boost("add"); warp_patch(); video_patch()
by_tag = lambda c: {**c, "outbounds": sorted(c["outbounds"], key=lambda o: o["tag"])}   # ترتيب المخارج بيتغيّر من warp-outbound نفسه
check(boost("add") == "changed" and by_tag(load()) == by_tag(done), "بعد إعادة warp-outbound وvideo-shaper: --repatch بيرجّعه زي ما كان")
open(w("sites"), "w").write("bbc.com\n"); boost("add")
t = subprocess.run([XRAY, "run", "-test", "-c", cfg], capture_output=True, text=True)
check(t.returncode == 0, "Xray: Configuration OK" + ("" if t.returncode == 0 else t.stdout + t.stderr))

# ── التشغيل (للاختبار بس: الفحص الاحتياطي على موقعنا وأسرع) ──
c = load(); c["observatory"].update(probeUrl="http://cf.test/", probeInterval="2s"); json.dump(c, open(cfg, "w"))
json.dump({"log": {"loglevel": "none"}, "inbounds": [{"listen": "127.0.0.1", "port": 1080, "protocol": "socks"}],
           "outbounds": [{"protocol": "vless", "settings": {"address": "127.0.0.1", "port": 10443, "id": UID, "encryption": "none"}}]}, open(w("phone.json"), "w"))
for n in ("server", "phone"): procs.append(subprocess.Popen([XRAY, "run", "-c", w(n + ".json")], stdout=open(w(n + ".log"), "w"), stderr=subprocess.STDOUT))
time.sleep(3)


def get(host, t=6):
    t0 = time.time()
    r = subprocess.run(["curl", "-s", "-m", str(t), "--noproxy", "", "-x", "socks5h://127.0.0.1:1080", f"http://{host}/"], capture_output=True, text=True).stdout
    return (r.split() or ["none"])[0], (r.split() or ["", ""])[-1], time.time() - t0


for h, want in (("cf.test", "warp"), ("104.16.9.9", "warp"), ("www.google.com", "warp"), ("www.bbc.com", "warp"), ("plain.test", "direct"), ("www.youtube.com", "direct"), ("inside.test", "none")):
    v = get(h, 3)[0]
    check(v == want, f"{h} ← {want}" + ("" if v == want else f" (طلع {v})"))
slow = max(get("plain.test")[2] for _ in range(5))
check(slow < 0.09, f"الاسم المحفوظ من غير انتظار DNS (أبطأ مرة {slow * 1000:.0f} ملي، والـ DNS نفسه 100)")
get("moved.test"); IPS["moved.test"] = "151.101.8.8"; time.sleep(3)
first = get("moved.test"); time.sleep(0.5)
check(first[0] == "direct" and get("moved.test")[1] == "151.101.8.8", "موقع غيّر عنوانه: أول زيارة شغّالة والتانية على العنوان الجديد")
down.update(("1.1.1.1", "8.8.8.8"))
IPS["fresh.test"] = "151.101.9.9"
check(get("fresh.test")[0] == "direct", "‏1.1.1.1 و8.8.8.8 واقعين: اسم جديد بيتعرف من DNS الخادم")
down.clear(); down.add("warp")
check(get("plain.test")[0] == "direct", "WARP واقع: الموقع العادي مابيتأثرش")
for _ in range(20):
    v = get("cf.test", 4)[0]
    if v == "direct": break
    time.sleep(1)
check(v == "direct", "WARP واقع: مواقع Cloudflare بترجع مباشر لوحدها")

# ── مخزن وصلة WARP (#117): إعداد warp-proxy من كود warp-outbound.sh ← المقبس الحقيقي لازم يبقى أكبر من مخزن النظام ──
gen = re.search(r'^python3 - "\$PROFILE".*?<<.PY.\n(.*?)^PY$', open(f"{SERVER}/warp-outbound.sh").read(), re.S | re.M).group(1)
key = base64.b64encode(bytes(range(1, 33))).decode()   # مفتاح اختبار مش حقيقي
open(w("profile.conf"), "w").write(f"PrivateKey = {key}\nAddress = 10.66.0.2/32\nPublicKey = {key}\nEndpoint = 127.0.0.1:9201\n")
sh(sys.executable, "-c", gen, w("profile.conf"), w("proxy.json"), w("ob.json"), "40001")
procs.append(subprocess.Popen([XRAY, "run", "-c", w("proxy.json")], stdout=open(w("proxy.log"), "w"), stderr=subprocess.STDOUT))
time.sleep(1.5)
subprocess.run(["curl", "-s", "-m", "2", "--noproxy", "", "-x", "socks5h://127.0.0.1:40001", "http://plain.test/"], capture_output=True)
rb = max(map(int, re.findall(r"rb(\d+)", subprocess.run(f"ss -Hunapm | grep -A1 'pid={procs[-1].pid},'", shell=True, capture_output=True, text=True).stdout)), default=0)
size = int(open("/proc/sys/net/core/rmem_max").read())
check(rb >= min(size, 16 << 20), f"وصلة WARP بمخزن {rb // 1024} كيلو (حد النظام {size // 1024})")
[p.kill() for p in procs]
print("كله تمام")
os._exit(0)
