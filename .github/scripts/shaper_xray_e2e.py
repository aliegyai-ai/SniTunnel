#!/usr/bin/env python3
"""تهدية الفيديو من الأول للآخر (problems.md #99) — بـ Xray وkeeper حقيقيين وإعداد طالع من سكربتات الخادم نفسها:

   متصفح ⇄ keeper عميل ⇄ Xray عميل ⇄ Xray خادم (VLESS) ⇄ keeper خادم ⇄ Xray خادم (7444) ⇄ المنظّم ⇄ موقع

1) الإعداد: بيتحط قبل WARP وبعد حجب العناوين الداخلية، تشغيله مرتين مابيغيّرش حاجة، والرجوع = الأصل بالظبط.
2) الفيديو بيتهدّى (عبر الجلسة الدائمة ومن غيرها) والملف سليم، والموقع التاني بسرعته.
3) الإيقاف والتشغيل من غير إعادة تشغيل. QUIC لنطاقات الفيديو بس بيتقفل.
4) المنظّم اتقتل: الفيديو يرجع مباشر لوحده، ولما يقوم يرجع يعدّي منه.

الموقع هنا على localhost واسم الفيديو في TLS بس — فده كمان بيتأكد إن الاسم بيتعرف من أول الاتصال (sniffing).
الاستخدام: shaper_xray_e2e.py <xray-linux> <keeper-linux> <shaper-linux> <مجلد شغل>
"""
import copy, hashlib, json, os, re, signal, socket, ssl, struct, subprocess, sys, threading, time, uuid

XRAY, KEEPER, SHAPER, WORK = sys.argv[1:5]
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sh = lambda n: os.path.join(ROOT, "server", n)
os.makedirs(WORK, exist_ok=True)
w = lambda n: os.path.join(WORK, n)
VIDEO, OTHER = "rr1---sn-test.googlevideo.com", "www.example.com"
TLS_PORT, PROBE_PORT, VLESS_PORT, XSOCKS, KCLIENT, KSERVER, KOUT = 29443, 29180, 29001, 29080, 29090, 7443, 7444
YT_PORT, KBPS, BURST_KB, PROBE = 29450, 4000, 256, 4
DATA = os.urandom(20 << 20)
procs, results = {}, []
for n in os.listdir(WORK):
    if n.endswith(".log"):
        os.remove(w(n))


def start(name, argv):
    procs[name] = subprocess.Popen(argv, stdout=open(w(name + ".log"), "a"), stderr=subprocess.STDOUT)


def log(name):
    try:
        return open(w(name + ".log")).read()
    except OSError:
        return ""


def fail(msg):
    print("::error::" + msg)
    for n in ("shaper", "xray-server", "xray-client", "keeper-server", "keeper-client"):
        print(f"--- {n} ---\n" + "\n".join(log(n).splitlines()[-20:]))
    stop_all()
    sys.exit(1)


def stop_all():
    for p in procs.values():
        p.kill()
        p.wait(5)


def check(ok, msg):
    if not ok:
        fail(msg)
    results.append("✓ " + msg)
    print("✓ " + msg, flush=True)


def wait_port(port, secs=15):
    end = time.time() + secs
    while time.time() < end:
        try:
            return socket.create_connection(("127.0.0.1", port), 0.3).close() or True
        except OSError:
            time.sleep(0.1)
    fail(f"المنفذ {port} مااتفتحش")


# ── الموقع: TLS، والطلب 8 بايت = الحجم المطلوب ──
def recvn(s, n):
    b, got = bytearray(n), 0
    while got < n:
        x = s.recv_into(memoryview(b)[got:])
        if not x:
            raise OSError("اتقفل")
        got += x
    return bytes(b)


def listen(port, handler):
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", port))
    s.listen(64)

    def one(c):
        try:
            handler(c)
        except OSError:
            pass
        finally:
            c.close()

    def loop():
        while True:
            c, _ = s.accept()
            threading.Thread(target=one, args=(c,), daemon=True).start()
    threading.Thread(target=loop, daemon=True).start()


subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=test",
                "-keyout", w("k.pem"), "-out", w("c.pem")], check=True, capture_output=True)
server_tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
server_tls.load_cert_chain(w("c.pem"), w("k.pem"))
client_tls = ssl.create_default_context()
client_tls.check_hostname, client_tls.verify_mode = False, ssl.CERT_NONE   # شهادة الاختبار متعملة هنا


def site(c):
    with server_tls.wrap_socket(c, server_side=True) as t:
        t.sendall(DATA[:struct.unpack(">Q", recvn(t, 8))[0]])


listen(TLS_PORT, site)
listen(PROBE_PORT, lambda c: (c.recv(4096), c.sendall(b"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")))


def fetch(socks, sni, size, timeout=40):
    """تنزيل عبر SOCKS بهدف localhost واسم الموقع في TLS بس ← المدة بالثواني (socks=None ← من الموقع على طول، للمقارنة)"""
    s = socket.create_connection(("127.0.0.1", socks or TLS_PORT), 5)
    s.settimeout(timeout)
    try:
        if socks:
            s.sendall(b"\x05\x01\x00")
            recvn(s, 2)
            s.sendall(b"\x05\x01\x00\x03\x09localhost" + struct.pack(">H", TLS_PORT))
            if recvn(s, 10)[1]:
                raise OSError("SOCKS رفض")
        t = client_tls.wrap_socket(s, server_hostname=sni)
        t0 = time.time()
        t.sendall(struct.pack(">Q", size))
        h = hashlib.sha256(recvn(t, size)).digest()
        if h != hashlib.sha256(DATA[:size]).digest():
            fail("الملف وصل غلط")
        return time.time() - t0
    finally:
        s.close()


# ── 1) الإعداد من سكربتات الخادم ──
allow = {"finalRules": [{"action": "allow"}]}   # للاختبار بس: Xray 26 بيمنع العناوين الداخلية في freedom
uid = str(uuid.uuid4())
PRIVATE = ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"]
cfg = w("server.json")
load = lambda: json.load(open(cfg))
dump = lambda c: json.dump(c, open(cfg, "w"), indent=2, ensure_ascii=False)
dump({"log": {"loglevel": "warning"},
      "inbounds": [{"listen": "127.0.0.1", "port": VLESS_PORT, "protocol": "vless",
                    "settings": {"clients": [{"id": uid}], "decryption": "none"}, "streamSettings": {"network": "tcp"},
                    "sniffing": {"enabled": True, "destOverride": ["http", "tls", "quic"], "routeOnly": True}}],
      "outbounds": [{"protocol": "freedom", "tag": "direct"}, {"protocol": "blackhole", "tag": "block"}],
      "routing": {"rules": [{"type": "field", "ip": PRIVATE, "outboundTag": "block"}]}})
json.dump({"protocol": "freedom", "tag": "warp"}, open(w("warp.json"), "w"))
warp_py = re.search(r"^patch\(\) \{.*?<<'PY'\n(.*?)^PY$", open(sh("warp-outbound.sh")).read(), re.S | re.M).group(1)
warp_patch = lambda: subprocess.run([sys.executable, "-c", warp_py, "add", cfg, w("warp.json"), "balancer"], check=True)
conf = {"on": True, "services": [{"name": "youtube", "port": YT_PORT, "kbps": KBPS, "burst_kb": BURST_KB, "free_kb": 0},
                                 {"name": "tiktok", "port": YT_PORT + 1, "kbps": KBPS, "burst_kb": BURST_KB, "free_kb": 0}]}
put_conf = lambda: json.dump(conf, open(w("shaper.json"), "w"))
put_conf()


def video_patch(op):
    r = subprocess.run(["bash", sh("video-shaper.sh"), "--patch", op, cfg, w("shaper.json")], capture_output=True, text=True)
    if r.returncode:
        fail("video-shaper.sh --patch: " + r.stderr)
    return r.stdout.strip()


subprocess.run(["bash", sh("keeper-setup.sh"), "--patch", "add", cfg, "yes"], check=True)
no_warp = load()
check(video_patch("add") == "changed" and video_patch("remove") == "changed" and load() == no_warp, "من غير WARP: الإضافة والرجوع = الأصل بالظبط")
warp_patch()
base = load()
video_patch("add")
done = load()
check(video_patch("add") == "same" and load() == done, "تشغيله مرتين مابيغيّرش حاجة (مفيش إعادة تشغيل)")
video_patch("remove")
check(load() == base, "مع WARP: الرجوع = الأصل بالظبط")
video_patch("add")
warp_patch()
check(video_patch("add") == "changed" and load() == done, "بعد إعادة تشغيل warp-outbound.sh: --repatch بيرجّعه زي ما كان")
rules = [x.get("ruleTag") or ("private" if x.get("ip") == PRIVATE else "?") for x in done["routing"]["rules"]]
check(rules == ["keeper", "private", "video-quic", "video-youtube", "video-tiktok", "warp-skip-heavy", "warp-or-direct"], "الترتيب: حجب الداخلي ← الفيديو ← WARP")
check(done["observatory"]["enableConcurrency"] is True and done["observatory"]["subjectSelector"] == ["warp", "video-youtube", "video-tiktok"], "الفحص الاحتياطي لكل المخارج مع بعض (رجوع WARP مابيتأخرش)")
t = subprocess.run([XRAY, "run", "-test", "-c", cfg], capture_output=True, text=True)
check(t.returncode == 0, "Xray قبل الإعداد: Configuration OK" + ("" if t.returncode == 0 else "\n" + t.stdout + t.stderr))

# ── تشغيل السلسلة (تعديلات للاختبار بس: السماح بـ localhost وفحص محلي أسرع) ──
run = copy.deepcopy(done)
for o in run["outbounds"]:
    if o["tag"] in ("direct", "warp", "video-direct"):
        o["settings"] = allow
run["observatory"].update(probeUrl=f"http://localhost:{PROBE_PORT}/", probeInterval=f"{PROBE}s")
dump(run)
json.dump({"log": {"loglevel": "warning"},
           "inbounds": [{"listen": "127.0.0.1", "port": XSOCKS, "protocol": "socks", "settings": {"udp": True, "ip": "127.0.0.1"}}],
           "outbounds": [{"protocol": "vless", "settings": {"vnext": [{"address": "127.0.0.1", "port": VLESS_PORT,
                          "users": [{"id": uid, "encryption": "none"}]}]}, "streamSettings": {"network": "tcp"}}]}, open(w("client.json"), "w"))
open(w("route"), "w").write(f"127.0.0.1:{XSOCKS} 127.0.0.1:{KSERVER}\n")
run_shaper = lambda: start("shaper", [SHAPER, "-config", w("shaper.json"), "-stats", w("stats.json"), "-allow-private"])


def yt():
    time.sleep(2.2)   # العدّاد بيتكتب كل ثانيتين
    return json.load(open(w("stats.json")))["services"]["youtube"]["bytes"]


run_shaper()
wait_port(YT_PORT)
start("xray-server", [XRAY, "run", "-c", cfg])
start("xray-client", [XRAY, "run", "-c", w("client.json")])
wait_port(KOUT), wait_port(XSOCKS)
# #171: لو حد ماسك 7443 قبلنا، wait_port بيعدّي على الغلط والفيديو بيطلع 0.0 ثانية من غير سبب واضح (#161)
try:
    socket.create_connection(("127.0.0.1", KSERVER), 0.3).close()
    fail(f"المنفذ {KSERVER} محجوز قبل keeper الخادم: اختبار قبل ده ساب حاجة شغّالة")
except OSError:
    pass
start("keeper-server", [KEEPER, "server", "-listen", f"127.0.0.1:{KSERVER}", "-out", f"127.0.0.1:{KOUT}", "-allow-private"])
wait_port(KSERVER)
start("keeper-client", [KEEPER, "client", "-listen", f"127.0.0.1:{KCLIENT}", "-route", w("route"), "-noquic"])
wait_port(KCLIENT)
time.sleep(PROBE + 1)

# ── 2) التهدية ──
SIZE = 1_500_000
want = lambda size: (size * 8 - BURST_KB * 8192) / (KBPS * 1000)
d = fetch(KCLIENT, VIDEO, SIZE)
check(want(SIZE) * 0.85 < d < want(SIZE) * 1.5 + 0.5, f"فيديو 1.5 ميجا عبر الجلسة الدائمة: {d:.1f} ثانية (المتوقع حوالي {want(SIZE):.1f}) والملف سليم")
d = fetch(XSOCKS, VIDEO, SIZE)
check(want(SIZE) * 0.85 < d < want(SIZE) * 1.8 + 0.5, f"نفس الفيديو من غير الجلسة الدائمة: {d:.1f} ثانية")
d, raw = fetch(KCLIENT, OTHER, 20 << 20), fetch(None, OTHER, 20 << 20)
check(d < 3, f"موقع تاني، 20 ميجا: {d:.1f} ثانية (من غير تهدية — ومن غير السلسلة خالص: {raw:.1f})")
n = yt()
check(2 * SIZE < n < 2 * SIZE * 1.05, f"العدّاد: {n / 1e6:.2f} ميجا — الفيديو بس")

# ── 3) إيقاف وتشغيل + QUIC ──
conf["on"] = False
put_conf()
procs["shaper"].send_signal(signal.SIGHUP)
time.sleep(0.5)
d = fetch(KCLIENT, VIDEO, 10 << 20)
check(d < 3, f"بعد الإيقاف، فيديو 10 ميجا: {d:.1f} ثانية")
conf["on"] = True
put_conf()
procs["shaper"].send_signal(signal.SIGHUP)
time.sleep(0.5)
d = fetch(KCLIENT, VIDEO, SIZE)
check(d > want(SIZE) * 0.85, f"بعد التشغيل تاني: {d:.1f} ثانية")

keep = []
for name in (VIDEO, "localhost"):   # مقبس لكل موقع زي التطبيقات (Xray بيعتبر المقبس الواحد اتصال واحد)
    ctl = socket.create_connection(("127.0.0.1", XSOCKS), 5)
    ctl.sendall(b"\x05\x01\x00")
    recvn(ctl, 2)
    ctl.sendall(b"\x05\x03\x00\x01" + b"\x00" * 6)
    relay = struct.unpack(">H", recvn(ctl, 10)[8:])[0]
    u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    u.sendto(b"\x00\x00\x00\x03" + bytes([len(name)]) + name.encode() + struct.pack(">H", 443) + b"test", ("127.0.0.1", relay))
    keep += [ctl, u]
time.sleep(1)
lines = [x for x in log("xray-server").splitlines() if "accepted udp:" in x]
check(any(VIDEO in x and "video-block]" in x for x in lines) and any("udp:localhost" in x and "video-block]" not in x for x in lines), "UDP 443 (QUIC): نطاق الفيديو اتقفل، والموقع التاني لأ")


# ── 4) المنظّم وقع ورجع ──
def until(what, secs, good):
    t0 = time.time()
    while time.time() - t0 < secs:
        try:
            if good():
                return time.time() - t0
        except OSError:
            pass
        time.sleep(0.2)
    fail(f"{what}: مارجعش في {secs} ثانية")


procs["shaper"].kill()
procs["shaper"].wait()
s = until("المنظّم اتقتل", PROBE + 4, lambda: fetch(KCLIENT, VIDEO, 100_000, 3) is not None)
check(fetch(KCLIENT, VIDEO, 5 << 20) < 3, f"المنظّم اتقتل: الفيديو رجع مباشر لوحده بعد {s:.1f} ثانية (الفحص كل {PROBE})")
run_shaper()
wait_port(YT_PORT)
s = until("المنظّم رجع", PROBE + 8, lambda: fetch(KCLIENT, VIDEO, 100_000) is not None and yt() >= 100_000)
check(True, f"المنظّم رجع: الفيديو بيعدّي منه تاني بعد {s:.1f} ثانية")

# خادم فيديو يوتيوب الحقيقي بالاسم (لو فيه إنترنت): أي رد من جوجل كفاية
real = "https://redirector.googlevideo.com/generate_204"
curl = lambda *a: subprocess.run(["curl", "-sS", "-o", "/dev/null", "-m", "12", "-w", "%{http_code}", *a, real], capture_output=True, text=True).stdout
if curl("--noproxy", "*").strip("0"):
    before = yt()
    code = curl("--noproxy", "", "--socks5-hostname", f"127.0.0.1:{KCLIENT}")
    check(code.strip("0") != "" and yt() > before, f"خادم فيديو يوتيوب الحقيقي عبر السلسلة: رد {code} وعدّى من المنظّم")
else:
    results.append("— خادم يوتيوب الحقيقي: مااتجرّبش (مفيش وصول مباشر من هنا)")
    print(results[-1])

stop_all()
summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    with open(summary, "a") as f:
        f.write("### تهدية الفيديو\n" + "\n".join("- " + r for r in results) + "\n")
