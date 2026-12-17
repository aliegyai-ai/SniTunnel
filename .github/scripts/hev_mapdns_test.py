#!/usr/bin/env python3
"""
2.99.5: جدول «الاسم ↔ العنوان الوهمي» في tun2socks (hev mapdns) بين جلستين — على TUN حقيقي (problems.md #58).

التطبيق بيرد على DNS بعناوين وهمية (100.64.x.x) وhev بيفتكر كل عنوان بيشاور على أنهي اسم. قبل 2.99.5 الجدول كان
بيضيع مع كل جلسة، والجلسة الجديدة بتوزّع 100.64.0.0، 100.64.0.1… من الأول على أسماء تانية — فالتطبيق اللي فاكر
عنوان قديم بيتوصّل لموقع غلط، أو العنوان بيتبعت للخادم زي ما هو ويفضل يستنى (تقرير علي: dial tcp4 100.64.0.60:443).

بيشغّل hev (لينكس، بنفس باتشات التطبيق) مرتين ورا بعض بنفس ملف الجدول (SNITUNNEL_MAPDNS_FILE — زي التطبيق)، وسيرفر
SOCKS5 صغير بيسجّل الوجهة اللي hev طلبها. ونفس الخطوات من غير الملف للمقارنة (لازم المشكلة القديمة تتكرر).

الاستخدام: hev_mapdns_test.py <hev-socks5-tunnel> <مجلد شغل>
"""
import os
import socket
import subprocess
import sys
import threading
import time

HEV, WORK = sys.argv[1:3]
os.makedirs(WORK, exist_ok=True)
SOCKS_PORT = 21900
DNS_ADDR = "198.18.0.2"
UNUSED_FAKE = "100.64.39.0"   # آخر المدى (cache-size 10000) — مااتوزّعش على أي اسم
rows = []
fails = 0
got = []
got_lock = threading.Lock()


def record(case, test, ok, detail, counted=True):
    global fails
    rows.append((case, test, "✓" if ok else "✗", detail))
    print(("✓ " if ok else "✗ ") + f"{case} · {test} · {detail}")
    if counted and not ok:
        fails += 1


def socks_server():
    """SOCKS5 بيسجّل الوجهة (اسم أو IP) وبيرد بنجاح ويقفل"""
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", SOCKS_PORT))
    s.listen(16)
    while True:
        c, _ = s.accept()
        try:
            c.settimeout(5)
            c.recv(3)
            c.sendall(b"\x05\x00")
            h = c.recv(4)
            if h[3] == 3:
                addr = c.recv(c.recv(1)[0]).decode(errors="replace")
            elif h[3] == 1:
                addr = socket.inet_ntoa(c.recv(4))
            else:
                addr = "ipv6"
                c.recv(16)
            c.recv(2)
            with got_lock:
                got.append(addr)
            c.sendall(b"\x05\x00\x00\x01" + b"\0" * 6)
        except OSError:
            pass
        finally:
            c.close()


def sudo(*a):
    return subprocess.run(["sudo", "-n", *a], capture_output=True, text=True)


def query(name):
    """سؤال A لـ mapdns عبر TUN — بيرجّع العنوان الوهمي"""
    q = os.urandom(2) + b"\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00" + \
        b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\x00\x00\x01\x00\x01"
    u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    u.settimeout(3)
    try:
        u.sendto(q, (DNS_ADDR, 53))
        d, _ = u.recvfrom(512)
        return socket.inet_ntoa(d[-4:])
    except OSError as e:
        return f"({type(e).__name__})"
    finally:
        u.close()


def connect(ip):
    """اتصال بالعنوان من غير سؤال DNS (زي تطبيق فاكر العنوان) — (الوجهة اللي hev طلبها، النتيجة، الوقت)"""
    with got_lock:
        got.clear()
    t0 = time.time()
    try:
        c = socket.create_connection((ip, 443), 5)
        c.settimeout(5)
        try:
            c.sendall(b"hello")
            res = "اتقفل" if not c.recv(16) else "رد"
        except ConnectionResetError:
            res = "اترفض (reset)"
        except OSError as e:
            res = type(e).__name__
        c.close()
    except ConnectionResetError:
        res = "اترفض (reset)"
    except OSError as e:
        res = type(e).__name__
    dt = time.time() - t0
    time.sleep(0.3)
    with got_lock:
        return (got[0] if got else ""), res, dt


class Session:
    def __init__(self, name, mapfile):
        self.cfg = os.path.join(WORK, name + ".yml")
        with open(self.cfg, "w") as f:   # نفس إعداد التطبيق (SshVpnService.writeTproxyConfig) + offload مقفول زي أندرويد
            f.write("tunnel:\n  name: tun9\n  mtu: 1400\n  ipv4: 198.18.0.1\n  offload:\n    tso: false\n    uso: false\n"
                    f"    jumbo: false\nsocks5:\n  address: 127.0.0.1\n  port: {SOCKS_PORT}\n  udp: 'udp'\n"
                    f"mapdns:\n  address: {DNS_ADDR}\n  port: 53\n  network: 100.64.0.0\n  netmask: 255.192.0.0\n"
                    "  cache-size: 10000\nmisc:\n  task-stack-size: 20480\n  log-level: warn\n")
        env = ["env", f"SNITUNNEL_MAPDNS_FILE={mapfile}"] if mapfile else ["env"]
        self.log = open(os.path.join(WORK, name + ".log"), "w")
        self.p = subprocess.Popen(["sudo", "-n", *env, HEV, self.cfg], stdout=self.log, stderr=subprocess.STDOUT)
        for _ in range(50):
            if os.path.exists("/sys/class/net/tun9"):
                break
            time.sleep(0.1)
        ok = all(sudo("ip", "route", "replace", r, "dev", "tun9").returncode == 0
                 for r in (DNS_ADDR + "/32", "100.64.0.0/10"))
        if not ok:
            raise RuntimeError("مافيش TUN/route")
        time.sleep(0.3)

    def stop(self):
        sudo("pkill", "-f", "^" + HEV + " " + self.cfg)
        try:
            self.p.wait(5)
        except subprocess.TimeoutExpired:
            self.p.kill()
        for _ in range(50):
            if not os.path.exists("/sys/class/net/tun9"):
                break
            time.sleep(0.1)
        self.log.close()


def run(case, mapfile, counted):
    if mapfile and os.path.exists(mapfile):
        os.remove(mapfile)
    s1 = Session(case.split()[0] + "-1", mapfile)
    try:
        a, b = query("a.snitunnel.test"), query("b.snitunnel.test")
        dst, res, _ = connect(a)
        if counted:
            record(case, "الجلسة 1: العنوان الوهمي بيوصل للاسم", dst == "a.snitunnel.test",
                   f"a → {a} · hev طلب «{dst or '—'}»")
    finally:
        s1.stop()
    s2 = Session(case.split()[0] + "-2", mapfile)
    try:
        c = query("c.snitunnel.test")
        dst, res, _ = connect(b)   # من غير ما نسأل عن b تاني — زي تطبيق فاكر العنوان
        if counted:
            record(case, "الجلسة 2: اسم جديد ماياخدش عنوان قديم", c not in (a, b), f"c → {c} (القديم: a {a} · b {b})")
            record(case, "الجلسة 2: عنوان من الجلسة 1 بيوصل لنفس الاسم", dst == "b.snitunnel.test",
                   f"{b} → hev طلب «{dst or '—'}»")
            dst2, res2, dt2 = connect(UNUSED_FAKE)
            record(case, "عنوان وهمي مالوش اسم بيترفض على طول", not dst2 and dt2 < 2 and "reset" in res2,
                   f"{UNUSED_FAKE} → {res2} في {dt2:.1f} ثانية" + (f" · وصل للخادم «{dst2}»!" if dst2 else " · ماوصلش للخادم"))
        else:
            wrong = c in (a, b) or (dst and dst != "b.snitunnel.test")
            record(case, "المشكلة القديمة بتتكرر من غير الملف؟", True,
                   ("اتكررت ✓" if wrong else "⚠ ماتكررتش") + f" — c → {c} · {b} (كان b) → hev طلب «{dst or '—'}»", False)
    finally:
        s2.stop()


threading.Thread(target=socks_server, daemon=True).start()
time.sleep(0.3)
try:
    run("بالملف (زي التطبيق 2.99.5)", os.path.join(WORK, "mapdns.txt"), True)
    run("من غير الملف (زي قبل 2.99.5) — مقارنة", "", False)
except Exception as e:   # noqa: BLE001
    record("tun2socks", "تشغيل", False, f"{type(e).__name__}: {e}")
    for f in sorted(os.listdir(WORK)):
        if f.endswith(".log"):
            with open(os.path.join(WORK, f), errors="replace") as fh:
                print(f"::group::{f}\n{fh.read()[-3000:]}\n::endgroup::")

md = ["### tun2socks: جدول الأسماء الوهمية بين جلستين (TUN حقيقي)", "",
      "| الحالة | الاختبار | | التفاصيل |", "|---|---|---|---|"]
md += [f"| {a} | {b} | {c} | {d} |" for a, b, c, d in rows]
summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    with open(summary, "a") as f:
        f.write("\n".join(md) + "\n")
print("\n".join(md))
sys.exit(1 if fails else 0)
