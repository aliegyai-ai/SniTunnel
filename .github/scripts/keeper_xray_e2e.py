#!/usr/bin/env python3
"""keeper عبر Xray حقيقي (problems.md #77 — المرحلة ج):

   keeper عميل ⇄ Xray عميل (SOCKS) ⇄ Xray خادم (VLESS) ⇄ keeper خادم (127.0.0.1:7443) ⇄ موقع تحميل

1) إعداد خادم Xray زي setup-reality.sh (فيه حجب العناوين الداخلية) **من غير** تعديل keeper-setup.sh
   ← الحامل لازم مايوصلش (يعني التعديل ضروري فعلاً).
2) بعد `keeper-setup.sh --patch add` ← الحامل يوصل لوحده (keeper بيعيد المحاولة).
3) تحميل 20 ميجا، وفي النص Xray العميل **يتقتل** (زي ما أندرويد بيقتل المحرّك أو التطبيق بيغيّره)،
   و15 ثانية بعدها يرجع ← التحميل يكمّل والملف صح (sha256).

الاستخدام: keeper_xray_e2e.py <xray-linux> <keeper-linux> <مجلد شغل>
"""
import hashlib, json, os, socket, struct, subprocess, sys, threading, time, uuid

XRAY, KEEPER, WORK = sys.argv[1:4]
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SETUP = os.path.join(ROOT, "server", "keeper-setup.sh")
os.makedirs(WORK, exist_ok=True)
SIZE = 20 << 20
DATA = os.urandom(SIZE)
WANT = hashlib.sha256(DATA).hexdigest()
UID = str(uuid.uuid4())   # بيتعمل وقت الاختبار — مفيش أسرار في الريبو
FILE_PORT, VLESS_PORT, XSOCKS, KSERVER, KCLIENT = 29100, 29001, 29080, 7443, 29090
procs = {}


def start(name, argv):
    f = open(os.path.join(WORK, name + ".log"), "w")
    procs[name] = subprocess.Popen(argv, stdout=f, stderr=subprocess.STDOUT)
    return procs[name]


def stop(name, sig=None):
    p = procs.pop(name, None)
    if p:
        p.kill() if sig == "kill" else p.terminate()
        p.wait(5)


def log(name):
    try:
        return open(os.path.join(WORK, name + ".log")).read()
    except OSError:
        return ""


def wait_port(port, secs=15):
    end = time.time() + secs
    while time.time() < end:
        try:
            socket.create_connection(("127.0.0.1", port), 0.3).close()
            return True
        except OSError:
            time.sleep(0.2)
    return False


def fail(msg):
    print("::error::" + msg)
    for n in ("keeper-client", "keeper-server", "xray-server", "xray-client"):
        print(f"--- {n} ---\n" + "\n".join(log(n).splitlines()[-25:]))
    for n in list(procs):
        stop(n, "kill")
    sys.exit(1)


# موقع التحميل: أي اتصال ← 20 ميجا وبعدين يقفل
def file_server():
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", FILE_PORT))
    s.listen(16)
    while True:
        c, _ = s.accept()
        threading.Thread(target=lambda c=c: (c.sendall(DATA), c.close()), daemon=True).start()


threading.Thread(target=file_server, daemon=True).start()

# خادم Xray بشكل setup-reality.sh (الحجب نفسه) — VLESS من غير تشفير عشان الاختبار يركّز على التوجيه
server_cfg = os.path.join(WORK, "server.json")
json.dump({
    "log": {"loglevel": "warning"},
    "inbounds": [{"listen": "127.0.0.1", "port": VLESS_PORT, "protocol": "vless",
                  "settings": {"clients": [{"id": UID}], "decryption": "none"},
                  "streamSettings": {"network": "tcp"}}],
    "outbounds": [{"protocol": "freedom", "tag": "direct"}, {"protocol": "blackhole", "tag": "block"}],
    "routing": {"rules": [{"type": "field", "ip": ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                                                    "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"],
                           "outboundTag": "block"}]},
}, open(server_cfg, "w"), indent=2)

client_cfg = os.path.join(WORK, "client.json")
json.dump({
    "log": {"loglevel": "warning"},
    "inbounds": [{"listen": "127.0.0.1", "port": XSOCKS, "protocol": "socks", "settings": {"udp": True}}],
    "outbounds": [{"protocol": "vless", "settings": {"vnext": [{"address": "127.0.0.1", "port": VLESS_PORT,
                   "users": [{"id": UID, "encryption": "none"}]}]}, "streamSettings": {"network": "tcp"}}],
}, open(client_cfg, "w"), indent=2)

route = os.path.join(WORK, "route")
open(route, "w").write(f"127.0.0.1:{XSOCKS} 127.0.0.1:{KSERVER}\n")

results = []

# ── 1) من غير التعديل ──
start("xray-server", [XRAY, "run", "-c", server_cfg])
start("xray-client", [XRAY, "run", "-c", client_cfg])
if not (wait_port(VLESS_PORT) and wait_port(XSOCKS)):
    fail("Xray مااشتغلش")
start("keeper-server", [KEEPER, "server", "-listen", f"127.0.0.1:{KSERVER}", "-out", "direct", "-allow-private"])
if not wait_port(KSERVER):
    fail("keeper الخادم مااشتغلش")
start("keeper-client", [KEEPER, "client", "-listen", f"127.0.0.1:{KCLIENT}", "-route", route, "-ping", "1s", "-dead", "4s"])
time.sleep(8)
if "CARRIER up" in log("keeper-client"):
    fail("الحامل وصل من غير تعديل Xray — يعني قاعدة الحجب مش شغّالة والاختبار مش بيقيس حاجة")
results.append("✓ من غير keeper-setup.sh: Xray بيحجب 127.0.0.1:7443 (الحامل ماوصلش)")

# ── 2) بعد التعديل ──
subprocess.run(["bash", SETUP, "--patch", "add", server_cfg, "yes"], check=True)
t = subprocess.run([XRAY, "run", "-test", "-c", server_cfg], capture_output=True, text=True)
if t.returncode != 0:
    fail("Xray رفض الإعداد بعد التعديل:\n" + t.stdout + t.stderr)
stop("xray-server")
start("xray-server", [XRAY, "run", "-c", server_cfg])
wait_port(VLESS_PORT)
end = time.time() + 25
while time.time() < end and "CARRIER up" not in log("keeper-client"):
    time.sleep(0.5)
if "CARRIER up" not in log("keeper-client"):
    fail("الحامل ماوصلش بعد keeper-setup.sh --patch add")
results.append("✓ بعد keeper-setup.sh: الحامل وصل عبر Xray لوحده (Xray قبل الإعداد: Configuration OK)")


# ── 3) تحميل، وXray العميل يتقتل في النص ──
def socks_connect(port, host, dport):
    s = socket.create_connection(("127.0.0.1", port), 10)
    s.sendall(b"\x05\x01\x00")
    assert s.recv(2) == b"\x05\x00"
    s.sendall(b"\x05\x01\x00\x01" + socket.inet_aton(host) + struct.pack(">H", dport))
    r = b""
    while len(r) < 10:
        r += s.recv(10 - len(r))
    assert r[1] == 0, r
    return s


s = socks_connect(KCLIENT, "127.0.0.1", FILE_PORT)
s.settimeout(90)
h = hashlib.sha256()
got = 0
while got < 5 << 20:
    b = s.recv(65536)
    if not b:
        fail(f"الاتصال اتقفل بدري ({got})")
    h.update(b)
    got += len(b)
ups = log("keeper-client").count("CARRIER up")
stop("xray-client", "kill")
time.sleep(15)
start("xray-client", [XRAY, "run", "-c", client_cfg])
try:
    while True:
        b = s.recv(65536)
        if not b:
            break
        h.update(b)
        got += len(b)
except OSError as e:
    fail(f"الاتصال اتقطع بعد ما Xray اتقتل: {e} (وصل {got})")
if got != SIZE or h.hexdigest() != WANT:
    fail(f"الملف وصل غلط: {got} بايت")
if log("keeper-client").count("CARRIER up") <= ups:
    fail("مفيش حامل جديد بعد رجوع Xray")
results.append("✓ تحميل 20 ميجا: Xray العميل اتقتل في النص ورجع بعد 15 ثانية — الملف كمّل صح (sha256) من غير ما الاتصال يتقفل")

for n in list(procs):
    stop(n, "kill")
print("\n".join(results))
summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    with open(summary, "a") as f:
        f.write("### keeper عبر Xray حقيقي\n" + "\n".join("- " + r for r in results) + "\n")
