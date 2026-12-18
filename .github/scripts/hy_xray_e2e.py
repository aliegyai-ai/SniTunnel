#!/usr/bin/env python3
"""
2.98.1: اختبار اتصال حقيقي لـ Hysteria2 بمحرّك Xray — مش مجرد «الإعداد مقبول».

بيشغّل سيرفر Hysteria2 الرسمي (نفس نسخة المحرّك الأصلي) على جهاز البناء بشهادة self-signed جديدة، وبيوصّل بيه:
  - Xray بنفس الإعداد اللي التطبيق بيكتبه (gen_xray_tests.hy = XrayHyBridge.configJson)
  - والعميل الأصلي (hysteria) بنفس إعداد HysteriaBridge.configYaml — كمرجع للمقارنة
وبيجرّب: طلب HTTP (زي verify في التطبيق) · DNS على UDP عبر SOCKS (زي hev-socks5-tunnel) · تحميل 20 ميجا ·
salamander + مدى المنافذ (iptables بيحوّل 20000-20050 للسيرفر؛ Xray من 2.99.2 بيختار بورت عشوائي من المدى مع كل اتصال،
والأصلي — كمرجع — بيتنقّل كل 5 ثواني) ·
حد السرعة (Brutal) · وبصمة غلط لازم تترفض.

كل القيم (كلمات السر، الشهادة) بتتولّد وقت التشغيل — مفيش أي قيمة في الريبو.
2.99.4: ورفع عبر TUN حقيقي بـ tun2socks (hev بنفس باتش التطبيق) وبإعدادات مخازن TCP بتاعة أندرويد — العدّاد (اللي دخل
النفق) لازم يبقى قريب من اللي خرج فعلاً وقت «حد السرعة» (problems.md #57).

الاستخدام: hy_xray_e2e.py <xray-linux> <hysteria-linux> <مجلد شغل> [hev-socks5-tunnel لينكس]
"""
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import hashlib
import functools
import http.server

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gen_xray_tests as G  # noqa: E402

XRAY, HY, WORK = sys.argv[1:4]
HEV = sys.argv[4] if len(sys.argv) > 4 else ""
os.makedirs(WORK, exist_ok=True)
WWW = os.path.join(WORK, "www")
os.makedirs(WWW, exist_ok=True)
BLOB_MB, SMALL_MB, HOP_MB = 20, 2, 16
for name, mb in (("blob", BLOB_MB), ("small", SMALL_MB), ("hop", HOP_MB)):
    with open(os.path.join(WWW, name), "wb") as f:
        f.write(os.urandom(mb * 1024 * 1024))

procs = []
rows = []        # (العميل, الاختبار, النتيجة, تفاصيل)
xray_fail = 0


def log_path(name):
    return os.path.join(WORK, name + ".log")


def start(name, argv, env=None):
    p = subprocess.Popen(argv, stdout=open(log_path(name), "w"), stderr=subprocess.STDOUT,
                         env={**os.environ, **env} if env else None)
    procs.append(p)
    return p


def stop(p):
    if p.poll() is None:
        p.terminate()
        try:
            p.wait(5)
        except subprocess.TimeoutExpired:
            p.kill()


def tail(name, n=15):
    try:
        with open(log_path(name), errors="replace") as f:
            return "".join(f.readlines()[-n:])
    except OSError:
        return ""


def wait_port(port, p, secs=15):
    end = time.time() + secs
    while time.time() < end:
        if p.poll() is not None:
            return False
        try:
            socket.create_connection(("127.0.0.1", port), 0.3).close()
            return True
        except OSError:
            time.sleep(0.2)
    return False


# ---------- الشهادة والسيرفرات ----------
cert, key = os.path.join(WORK, "cert.pem"), os.path.join(WORK, "key.pem")
subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
                "-keyout", key, "-out", cert, "-days", "2", "-subj", "/CN=www.youtube.com"], check=True, capture_output=True)
# نفس شهادة server/hy2-setup.sh بالظبط (CN بس، من غير subjectAltName). ⚠ لو الشهادة فيها اسم (SAN) غير الـ SNI،
# السيرفر بيرفض الاتصال بـ «tls: internal error» (sniGuard الافتراضي dns-san) — ده اللي حصل في أول تشغيل للاختبار
der = subprocess.run(["openssl", "x509", "-in", cert, "-outform", "der"], check=True, capture_output=True).stdout
PIN = hashlib.sha256(der).hexdigest()
AUTH, OBFS = G.rnd_pass(), G.rnd_pass()
PLAIN, MASKED = 8443, 8444
HOP, HOP_MASKED = "20000-20050", "20100-20150"   # الأول للسيرفر العادي (زي خادم علي)، والتاني لسيرفر salamander


def server(name, port, obfs, idle="120s"):
    y = (f"listen: :{port}\ntls:\n  cert: {cert}\n  key: {key}\n"
         f"auth:\n  type: password\n  password: {json.dumps(AUTH)}\n")
    if idle:   # 2.99.6: زي server/hy2-setup.sh الجديد (quic.maxIdleTimeout 120s)
        y += f"quic:\n  maxIdleTimeout: {idle}\n"
    if obfs:
        y += f"obfs:\n  type: salamander\n  salamander:\n    password: {json.dumps(obfs)}\n"
    path = os.path.join(WORK, name + ".yaml")
    with open(path, "w") as f:
        f.write(y)
    return start(name, [HY, "server", "-c", path])


server("server-plain", PLAIN, "")
server("server-salamander", MASKED, OBFS)
hop_ok = all(subprocess.run(["sudo", "-n", "iptables", "-t", "nat", "-A", "OUTPUT", "-o", "lo", "-p", "udp",
                             "--dport", rng.replace("-", ":"), "-j", "REDIRECT", "--to-ports", str(to)]).returncode == 0
             for rng, to in ((HOP, PLAIN), (HOP_MASKED, MASKED)))
if not hop_ok:
    print("::warning::iptables مش متاح — اختبار تنقّل المنافذ هيتخطّى")

# سيرفر ملفات محلي (السيرفر بيوصله مباشرة — التحميل مابيعتمدش على النت)
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_POST(self):   # 2.99.1: اختبار حد الرفع — بيقرا الملف كله وبعدين يرد
        left = int(self.headers.get("Content-Length", 0))
        while left > 0:
            chunk = self.rfile.read(min(65536, left))
            if not chunk:
                break
            left -= len(chunk)
        self.send_response(200)
        self.send_header("Content-Length", "0")
        self.end_headers()


httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 9000), functools.partial(Quiet, directory=WWW))
threading.Thread(target=httpd.serve_forever, daemon=True).start()


def echo_server():
    """2.99.1: اختبار السكوت — سيرفر صدى على 9001 (اللي يوصله يرجع زي ما هو)"""
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", 9001))
    srv.listen(16)

    def one(c):
        with c:
            while True:
                d = c.recv(4096)
                if not d:
                    return
                c.sendall(d)
    while True:
        c, _ = srv.accept()
        threading.Thread(target=one, args=(c,), daemon=True).start()


threading.Thread(target=echo_server, daemon=True).start()

# 2.99.3: صدى UDP على 127.0.0.1:443 (محتاج root) — عشان نتأكد إن QUIC (UDP 443) بيتمنع وقت «حد السرعة» وبيعدّي من غيره
UDP443_OK = subprocess.Popen(["sudo", "-n", "python3", "-c",
    "import socket\ns=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)\ns.bind(('127.0.0.1',443))\n"
    "while True:\n d,a=s.recvfrom(4096)\n s.sendto(d,a)"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
procs.append(UDP443_OK)
UP_MB = 3
with open(os.path.join(WORK, "up.bin"), "wb") as f:
    f.write(os.urandom(UP_MB * 1024 * 1024))
time.sleep(1.5)


# ---------- العملاء ----------
def xray_client(name, socks, port, hop="", obfs="", down=0, up=0, pin=PIN, debug=True, parrot=True, rcvbuf=True,
                long_idle=True):
    c = G.hy(hop, obfs, up, down, pin, address="127.0.0.1", port=port, auth=AUTH, socks_port=socks, parrot=parrot,
             rcvbuf=rcvbuf, long_idle=long_idle)
    if debug:
        c["log"]["loglevel"] = "debug"   # في الاختبار بس — عشان سبب أي فشل يبان (التطبيق info)
    path = os.path.join(WORK, name + ".json")
    with open(path, "w") as f:
        json.dump(c, f, indent=2)
    return start(name, [XRAY, "run", "-c", path])


def orig_client(name, socks, port, hop="", obfs="", down=0, up=0):
    ports = f"{port},{hop}" if hop else str(port)
    pin = ":".join(PIN[i:i + 2] for i in range(0, 64, 2)).upper()
    y = (f'server: {json.dumps("127.0.0.1:" + ports)}\nauth: {json.dumps(AUTH)}\n'
         f'tls:\n  sni: "www.youtube.com"\n  insecure: true\n  pinSHA256: {json.dumps(pin)}\n')
    if obfs:
        y += f"obfs:\n  type: salamander\n  salamander:\n    password: {json.dumps(obfs)}\n"
    if hop:
        y += "transport:\n  udp:\n    minHopInterval: 5s\n    maxHopInterval: 5s\n"
    if down or up:
        y += "bandwidth:\n"
        if up:
            y += f'  up: "{max(up, 530)} kbps"\n'
        if down:
            y += f'  down: "{max(down, 530)} kbps"\n'
    y += f'socks5:\n  listen: "127.0.0.1:{socks}"\n'
    path = os.path.join(WORK, name + ".yaml")
    with open(path, "w") as f:
        f.write(y)
    return start(name, [HY, "client", "-c", path], {"HYSTERIA_UDPHOP_DEBUG": "1"} if hop else None)


# ---------- الاختبارات ----------
def curl(socks, url, secs, extra=()):
    r = subprocess.run(["curl", "-s", "-o", "/dev/null", "--max-time", str(secs), "--socks5-hostname",
                        f"127.0.0.1:{socks}", "-w", "%{http_code} %{size_download} %{speed_download}", *extra, url],
                       capture_output=True, text=True)
    try:
        code, size, speed = r.stdout.split()
        return code, int(float(size)), float(speed) * 8 / 1e6
    except ValueError:
        return "000", 0, 0.0


def dns_udp(socks, server_ip="1.1.1.1", name="www.google.com"):
    """SOCKS5 UDP ASSOCIATE + سؤال DNS — زي ما hev-socks5-tunnel بيبعت DNS في التطبيق"""
    t = socket.create_connection(("127.0.0.1", socks), 10)
    t.settimeout(10)
    try:
        t.sendall(b"\x05\x01\x00")
        if t.recv(2) != b"\x05\x00":
            return "رفض المصافحة"
        t.sendall(b"\x05\x03\x00\x01" + socket.inet_aton("0.0.0.0") + struct.pack(">H", 0))
        r = t.recv(64)
        if len(r) < 10 or r[1] != 0:
            return f"رفض UDP ASSOCIATE ({r[1] if len(r) > 1 else '?'})"
        addr = socket.inet_ntoa(r[4:8]) if r[3] == 1 else "127.0.0.1"
        if addr == "0.0.0.0":
            addr = "127.0.0.1"
        uport = struct.unpack(">H", r[-2:])[0]
        qid = os.urandom(2)
        q = qid + b"\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00" + \
            b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\x00\x00\x01\x00\x01"
        u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        u.settimeout(8)
        try:
            for _ in range(2):
                u.sendto(b"\x00\x00\x00\x01" + socket.inet_aton(server_ip) + struct.pack(">H", 53) + q, (addr, uport))
                try:
                    data, _ = u.recvfrom(4096)
                except socket.timeout:
                    continue
                resp = data[10:]
                if resp[:2] == qid and struct.unpack(">H", resp[6:8])[0] > 0:
                    return ""
                return "رد غير صحيح"
            return "لا رد"
        finally:
            u.close()
    except OSError as e:
        return f"{type(e).__name__}: {e}"
    finally:
        t.close()


def udp_echo(socks, ip="127.0.0.1", port=443):
    """SOCKS5 UDP لـ ip:port والصدى يرجع؟ True/False (None لو المصافحة نفسها فشلت)"""
    try:
        t = socket.create_connection(("127.0.0.1", socks), 10)
        t.settimeout(10)
        t.sendall(b"\x05\x01\x00")
        if t.recv(2) != b"\x05\x00":
            return None
        t.sendall(b"\x05\x03\x00\x01" + socket.inet_aton("0.0.0.0") + struct.pack(">H", 0))
        r = t.recv(64)
        if len(r) < 10 or r[1] != 0:
            return None
        addr = socket.inet_ntoa(r[4:8]) if r[3] == 1 else "127.0.0.1"
        if addr == "0.0.0.0":
            addr = "127.0.0.1"
        uport = struct.unpack(">H", r[-2:])[0]
        u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        u.settimeout(3)
        payload = os.urandom(32)
        try:
            for _ in range(2):
                u.sendto(b"\x00\x00\x00\x01" + socket.inet_aton(ip) + struct.pack(">H", port) + payload, (addr, uport))
                try:
                    data, _ = u.recvfrom(4096)
                except socket.timeout:
                    continue
                return data[10:] == payload
            return False
        finally:
            u.close()
            t.close()
    except OSError:
        return None


def record(client, test, ok, detail):
    global xray_fail
    rows.append((client, test, "✓" if ok else "✗", detail))
    print(("✓ " if ok else "✗ ") + f"{client} · {test} · {detail}")
    if not ok and client.startswith("Xray"):
        xray_fail += 1


def upload(socks, secs):
    """رفع UP_MB ميجا (POST) — السرعة الفعلية = الحجم ÷ الوقت الكلي (السيرفر بيرد بعد ما يستلم كله)"""
    r = subprocess.run(["curl", "-s", "-o", "/dev/null", "--max-time", str(secs), "--socks5-hostname", f"127.0.0.1:{socks}",
                        "-H", "Expect:", "--data-binary", "@" + os.path.join(WORK, "up.bin"),
                        "-w", "%{http_code} %{size_upload} %{time_total}", "http://127.0.0.1:9000/up"],
                       capture_output=True, text=True)
    try:
        code, size, t = r.stdout.split()
        return code, int(float(size)), (float(size) * 8 / 1e6 / float(t)) if float(t) > 0 else 0.0
    except ValueError:
        return "000", 0, 0.0


def idle_echo(socks, quiet=40):
    """2.99.1: اتصال TCP عبر SOCKS، رسالة، سكوت [quiet] ثانية، رسالة تانية — لازم الاتنين يرجعوا.
    من غير keepalive، Xray كان بيقفل اتصال QUIC بعد 30 ثانية سكوت وكل اللي عليه يقع (تقرير علي 13:21)"""
    try:
        t = socket.create_connection(("127.0.0.1", socks), 10)
        t.settimeout(15)
        t.sendall(b"\x05\x01\x00")
        if t.recv(2) != b"\x05\x00":
            return "رفض المصافحة"
        t.sendall(b"\x05\x01\x00\x01" + socket.inet_aton("127.0.0.1") + struct.pack(">H", 9001))
        r = t.recv(10)
        if len(r) < 2 or r[1] != 0:
            return "رفض الاتصال"
        for i, msg in enumerate((b"ping-1", b"ping-2")):
            if i:
                time.sleep(quiet)
            t.sendall(msg)
            got = b""
            while len(got) < len(msg):
                d = t.recv(64)
                if not d:
                    return f"الاتصال اتقفل بعد {quiet} ثانية سكوت" if i else "الاتصال اتقفل"
                got += d
            if got != msg:
                return "رد غلط"
        t.close()
        return ""
    except OSError as e:
        return f"{type(e).__name__}: {e}"


def run_case(label, kind, socks, port, hop="", obfs="", down=0, up=0, long_hop=False, brutal=False, idle=False, parrot=True):
    name = f"{kind}-{socks}"
    p = xray_client(name, socks, port, hop, obfs, down, up, parrot=parrot) if kind == "xray" \
        else orig_client(name, socks, port, hop, obfs, down, up)
    client = ("Xray" if kind == "xray" else "الأصلي") + f" · {label}"
    try:
        if not wait_port(socks, p):
            record(client, "تشغيل", False, "SOCKS ما فتحش — " + tail(name, 5).strip().replace("\n", " | "))
            return
        code, _, _ = curl(socks, "http://www.gstatic.com/generate_204", 20)
        record(client, "طلب HTTP (زي التطبيق)", code == "204", f"HTTP {code}")
        if code != "204":
            return
        err = dns_udp(socks)
        record(client, "DNS على UDP", err == "", err or "رد صحيح")
        # 2.99.3: QUIC (UDP 443) — بيعدّي من غير حد، وممنوع وقت الحد (Xray بس؛ الأصلي مرجع ومالوش المنع ده)
        if kind == "xray" and UDP443_OK.poll() is None and (brutal or (not hop and not obfs and not down and not up)):
            got = udp_echo(socks)
            if brutal:
                record(client, "QUIC (UDP 443) ممنوع وقت الحد", got is False, "اتمنع ✓" if got is False else f"عدّى! ({got})")
            else:
                record(client, "UDP 443 بيعدّي من غير حد", got is True, "رجع الصدى" if got else f"مارجعش ({got})")
        if brutal:
            code, size, mbps = curl(socks, "http://127.0.0.1:9000/small", 90)
            want = down / 1000
            # لازم يكمّل، ومايعدّيش الحد بكتير (لو عدّاه يبقى الحد مش متطبّق)
            record(client, f"حد التنزيل {want:g} Mbps", code == "200" and size == SMALL_MB * 1048576 and mbps <= want * 1.6,
                   f"{mbps:.2f} Mbps (المطلوب حوالي {want:g})")
            if up:
                # 2.99.1: حد الرفع — Xray كان بيتجاهله لما الخادم يرد Rx=0 (fast.com رفع 53.8 ميجا والحد نص ميجا)
                code, size, mbps = upload(socks, 90)
                wu = up / 1000
                record(client, f"حد الرفع {wu:g} Mbps", code == "200" and size == UP_MB * 1048576 and mbps <= wu * 1.6,
                       f"{mbps:.2f} Mbps (المطلوب حوالي {wu:g})")
        elif long_hop:
            code, size, mbps = curl(socks, "http://127.0.0.1:9000/hop", 90, ("--limit-rate", "1M"))
            record(client, f"تحميل {HOP_MB} ميجا على 16 ثانية", code == "200" and size == HOP_MB * 1048576,
                   f"HTTP {code} · {size / 1048576:.1f} ميجا")
        else:
            code, size, mbps = curl(socks, "http://127.0.0.1:9000/blob", 60)
            record(client, f"تحميل {BLOB_MB} ميجا", code == "200" and size == BLOB_MB * 1048576,
                   f"HTTP {code} · {size / 1048576:.1f} ميجا · {mbps:.0f} Mbps")
        if idle:
            err = idle_echo(socks)
            record(client, "اتصال ساكت 40 ثانية يفضل شغّال", err == "", err or "رجع الرد بعد السكوت")
    finally:
        if any(r[0] == client and r[2] == "✗" for r in rows):
            time.sleep(1.5)   # Xray بيكتب السبب بعد قفل الطلب بلحظة
            try:
                with open(log_path(name), errors="replace") as f:
                    bad = [l for l in f if any(w in l.lower() for w in ("fail", "error", "drop", "closed"))]
            except OSError:
                bad = []
            print(f"::group::سجل {client}\n--- سطور الأخطاء:\n{''.join(bad[-15:])}--- آخر السطور:\n{tail(name, 25)}\n::endgroup::")
        stop(p)


socks = 21080
for kind in ("orig", "xray"):
    run_case("بسيط", kind, socks, PLAIN, idle=True); socks += 1
    if hop_ok:
        # زي خادم علي: 443 + مدى تنقّل، من غير salamander
        run_case("مدى المنافذ", kind, socks, PLAIN, hop=HOP, long_hop=True); socks += 1
        run_case("salamander + مدى المنافذ", kind, socks, MASKED, hop=HOP_MASKED, obfs=OBFS, long_hop=True); socks += 1
        # (2.98.2: salamander + udphop كان بيفشل بسبب ترتيب الأقنعة — نفصل الاتنين)
        run_case("salamander من غير تنقّل", kind, socks, MASKED, obfs=OBFS); socks += 1
    else:
        run_case("salamander", kind, socks, MASKED, obfs=OBFS); socks += 1
    run_case("حد سرعة 1 Mbps", kind, socks, PLAIN, down=1000, up=1000, brutal=True); socks += 1
    if kind == "xray":
        # 2.99.2: إعداد «QUIC بشكل Chrome» مقفول — لازم يشتغل زي الافتراضي (والاتصال الساكت يفضل عايش)
        run_case("QUIC عادي (من غير شكل Chrome)", kind, socks, PLAIN, hop=HOP if hop_ok else "", idle=True, parrot=False); socks += 1


# ---------- 2.99.8: VLESS · XHTTP على HTTP/3 (الطريق الاحتياطي عبر Cloudflare) ----------
# على الموبايل: Xray ← QUIC بشكل Chrome ← Cloudflare ← (HTTP/2 أو 1.1) ← الخادم. هنا من غير Cloudflare: عميل Xray بنفس
# إعداد التطبيق (gen_xray_tests.xh3 = XrayBridge في وضع HTTP/3) ضد خادم Xray بيسمع XHTTP على h3 بنفس الشهادة.
# اللي بيتأكد: إن شكل الإعداد ده بيتصل فعلاً، بيحمّل، بيعدّي DNS على UDP، وحد الرفع (force-brutal) بيتطبّق.
XH3_PORT = 8450


def xh3_server():
    c = {"log": {"loglevel": "warning"},
         "inbounds": [{"listen": "127.0.0.1", "port": XH3_PORT, "protocol": "vless",
                       "settings": {"clients": [{"id": G.UUID}], "decryption": "none"},
                       "streamSettings": {"network": "xhttp", "security": "tls",
                                          "tlsSettings": {"alpn": ["h3"],
                                                          "certificates": [{"certificateFile": cert, "keyFile": key}]},
                                          "xhttpSettings": {"path": "/xh", "mode": "auto"}}}],
         # Xray 26 بيمنع العناوين الخاصة (127.0.0.1) في freedom افتراضياً — ملف التحميل هنا على 127.0.0.1:9000
         "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow"}]}}]}
    path = os.path.join(WORK, "xh3-server.json")
    with open(path, "w") as f:
        json.dump(c, f, indent=2)
    return start("xh3-server", [XRAY, "run", "-c", path])


def xh3_case(label, socks, up=0, parrot=True):
    name = f"xh3-{socks}"
    c = G.xh3(up=up, parrot=parrot, address="127.0.0.1", port=XH3_PORT, host="www.youtube.com", path="/xh",
              sni="www.youtube.com", socks_port=socks, pin=PIN, limited=bool(up))
    c["log"]["loglevel"] = "debug"
    path = os.path.join(WORK, name + ".json")
    with open(path, "w") as f:
        json.dump(c, f, indent=2)
    p = start(name, [XRAY, "run", "-c", path])
    client = f"Xray · XHTTP على HTTP/3 · {label}"
    try:
        if not wait_port(socks, p):
            record(client, "تشغيل", False, "SOCKS ما فتحش — " + tail(name, 5).strip().replace("\n", " | "))
            return
        code, _, _ = curl(socks, "http://www.gstatic.com/generate_204", 20)
        record(client, "طلب HTTP (زي التطبيق)", code == "204", f"HTTP {code}")
        if code != "204":
            return
        if up:
            code, size, mbps = upload(socks, 90)
            wu = up / 1000
            record(client, f"حد الرفع {wu:g} Mbps", code == "200" and size == UP_MB * 1048576 and mbps <= wu * 1.6,
                   f"{mbps:.2f} Mbps (المطلوب حوالي {wu:g})")
            return
        err = dns_udp(socks)
        record(client, "DNS على UDP", err == "", err or "رد صحيح")
        code, size, mbps = curl(socks, "http://127.0.0.1:9000/blob", 60)
        record(client, f"تحميل {BLOB_MB} ميجا", code == "200" and size == BLOB_MB * 1048576,
               f"HTTP {code} · {size / 1048576:.1f} ميجا · {mbps:.0f} Mbps")
    finally:
        if any(r[0] == client and r[2] == "✗" for r in rows):
            print(f"::group::سجل {client}\n{tail(name, 30)}\n--- الخادم:\n{tail('xh3-server', 15)}\n::endgroup::")
        stop(p)


xh3_srv = xh3_server()
time.sleep(1.5)
xh3_case("شكل Chrome (زي التطبيق)", socks); socks += 1
xh3_case("حد رفع 1 Mbps", socks, up=1000); socks += 1
xh3_case("QUIC عادي (الإعداد مقفول)", socks, parrot=False); socks += 1
stop(xh3_srv)


# ---------- 2.99.6: نومة الهاتف ----------
# الهاتف وهو نايم المعالج واقف: Xray مابيبعتش إشارات، وخادم Hysteria2 بمهلة 30 ثانية كان بيقفل الاتصال ← أول ما يصحى
# «received a stateless reset» وكل الاتصالات اللي عليه بتقع (سجل خادم علي 20:03–20:09: الخادم قفل بعد 30 ثانية سكوت،
# ومرة بعد 31 ثانية من اتصال جديد). هنا بنجمّد Xray (SIGSTOP) دقيقة والاتصال مفتوح — بمهلة 120 عند الطرفين لازم يكمّل.
# ⚠ أول تشغيل (e46f556) كشف إن «QUIC بشكل Chrome» (الافتراضي، ولازم على فودافون) بيثبّت المهلة على 30 ثانية زي Chrome
# مهما كان الإعداد (apernet/quic-go: chrome_parrot.go chromeMaxIdleTimeout + config.go) — فالمهلة الفعلية 30.
# 2.99.7: باتش quic-go (native/xray/0001-quic-chrome-idle.patch): مع شكل Chrome القيمة الأكبر من 30 بتتاخد ← المحسوب بقى
# بشكل Chrome (زي الموبايل) ومهلة 120 — لازم يكمّل؛ وبشكل Chrome ومهلة 30 (الإعداد مقفول) للمعلومة — المفروض يتقطع.
def freeze_echo(socks, proc, secs):
    try:
        t = socket.create_connection(("127.0.0.1", socks), 10)
        t.settimeout(15)
        t.sendall(b"\x05\x01\x00")
        if t.recv(2) != b"\x05\x00":
            return "رفض المصافحة"
        t.sendall(b"\x05\x01\x00\x01" + socket.inet_aton("127.0.0.1") + struct.pack(">H", 9001))
        r = t.recv(10)
        if len(r) < 2 or r[1] != 0:
            return "رفض الاتصال"
        for i, msg in enumerate((b"before-sleep", b"after-sleep")):
            if i:
                os.kill(proc.pid, signal.SIGSTOP)
                time.sleep(secs)
                os.kill(proc.pid, signal.SIGCONT)
            t.sendall(msg)
            got = b""
            while len(got) < len(msg):
                d = t.recv(64)
                if not d:
                    return f"الاتصال اتقفل بعد نومة {secs} ثانية" if i else "الاتصال اتقفل"
                got += d
            if got != msg:
                return "رد غلط"
        t.close()
        return ""
    except OSError as e:
        return f"{type(e).__name__}: {e}"


def freeze_case(label, socks, port, counted, secs=60, parrot=True, long_idle=True):
    name = f"freeze-{socks}"
    p = xray_client(name, socks, port, parrot=parrot, long_idle=long_idle)
    client = ("Xray" if counted else "مقارنة") + f" · {label}"
    try:
        if not wait_port(socks, p):
            record(client, "تشغيل", False, "SOCKS ما فتحش — " + tail(name, 5).strip().replace("\n", " | "))
            return
        code, _, _ = curl(socks, "http://www.gstatic.com/generate_204", 20)
        if code != "204":
            record(client, "طلب HTTP", False, f"HTTP {code}")
            return
        err = freeze_echo(socks, p, secs)
        if counted:
            record(client, f"اتصال مفتوح يكمّل بعد نومة {secs} ثانية", err == "", err or "رجع الرد بعد النومة")
        else:
            record(client, f"بعد نومة {secs} ثانية؟ (للمعلومة)", True,
                   ("اتقطع ✓ (زي المتوقع) — " + err) if err else "⚠ كمّل (المتوقع يتقطع بمهلة 30)")
    finally:
        if counted and any(r[0] == client and r[2] == "✗" for r in rows):
            print(f"::group::سجل {client}\n{tail(name, 25)}\n::endgroup::")
        if p.poll() is None:
            try:
                os.kill(p.pid, signal.SIGCONT)
            except OSError:
                pass
        stop(p)


freeze_case("نومة الهاتف دقيقة — QUIC بشكل Chrome + مهلة 120 (زي التطبيق)", socks, PLAIN, True); socks += 1
freeze_case("نومة دقيقة — بشكل Chrome ومهلة 30 (الإعداد مقفول)", socks, PLAIN, False, long_idle=False); socks += 1


# ---------- 2.99.4: رفع عبر TUN حقيقي (tun2socks) وقت «حد السرعة» ----------
# على الموبايل: التطبيقات ← TUN ← hev (tun2socks) ← SOCKS بتاع Xray ← Hysteria2 (force-brutal). العدّاد في التطبيق = اللي
# hev قراه من TUN. أندرويد بيدي كل اتصال TCP جديد مخزن استقبال حوالي 6 ميجا، فلو مدخل SOCKS مخزنه كبير الرفع بيتكوّم
# فيه بسرعة كاملة والعدّاد بيعدّه (تقرير علي 19:03: +32 ميجا في 25 ثانية والحد نص ميجا) — والزيادة بتترمي لما التطبيق
# يقفل. الاختبار ده بيعمل نفس السلسلة على جهاز البناء بنفس قيم أندرويد، و8 رفعات مع بعض زي fast.com.
ANDROID_TCP = {"net.ipv4.tcp_rmem": "2097152 6291456 16777216",   # config_tcp_buffers الافتراضي في أندرويد
               "net.ipv4.tcp_wmem": "512000 2097152 8388608"}
TUN_DST, SINK_PORT, ACL_PORT = "198.18.99.5", 9300, 8445
SINK = {"n": 0}
SINK_LOCK = threading.Lock()


def sink_server():
    """السيرفر بيوصل هنا (Hysteria ACL بيحوّل TUN_DST لـ 127.0.0.1) — بيعدّ اللي وصل فعلاً"""
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", SINK_PORT))
    srv.listen(64)

    def one(c):
        with c:
            while True:
                try:
                    d = c.recv(65536)
                except OSError:
                    return
                if not d:
                    return
                with SINK_LOCK:
                    SINK["n"] += len(d)
    while True:
        c, _ = srv.accept()
        threading.Thread(target=one, args=(c,), daemon=True).start()


def sudo(*a):
    return subprocess.run(["sudo", "-n", *a], capture_output=True, text=True)


def tun_tx():
    """اللي hev قراه من TUN (= عدّاد الرفع في التطبيق)"""
    try:
        with open("/sys/class/net/tun9/statistics/tx_bytes") as f:
            return int(f.read())
    except OSError:
        return -1


def flood(n, secs):
    """n اتصال بيرفعوا مع بعض [secs] ثانية زي fast.com — بيرجّع اللي التطبيق «رفعه» (اتقبل في السوكيت) والسوكيتات"""
    acc, conns = [0] * n, []
    stop_at = time.time() + secs

    def one(i):
        try:
            c = socket.create_connection((TUN_DST, SINK_PORT), 10)
        except OSError:
            return
        conns.append(c)
        c.settimeout(0.5)
        buf = os.urandom(65536)
        while time.time() < stop_at:
            try:
                acc[i] += c.send(buf)
            except socket.timeout:
                pass
            except OSError:
                break
    ths = [threading.Thread(target=one, args=(i,), daemon=True) for i in range(n)]
    for t in ths:
        t.start()
    for t in ths:
        t.join(secs + 15)
    return sum(acc), conns


def tun_case(label, rcvbuf, socks, counted):
    client = ("Xray" if counted else "مقارنة") + f" · {label}"
    name = f"tun-{socks}"
    p = xray_client(name, socks, ACL_PORT, down=1000, up=1000, rcvbuf=rcvbuf)
    hev = None
    try:
        if not wait_port(socks, p):
            record(client, "تشغيل", False, "SOCKS ما فتحش — " + tail(name, 5).strip().replace("\n", " | "))
            return
        cfg = os.path.join(WORK, name + "-hev.yml")
        with open(cfg, "w") as f:   # نفس إعداد التطبيق (SshVpnService.writeTproxyConfig) + offload مقفول زي أندرويد
            f.write(f"tunnel:\n  name: tun9\n  mtu: 1400\n  ipv4: 198.18.0.1\n  offload:\n    tso: false\n"
                    f"    uso: false\n    jumbo: false\nsocks5:\n  address: 127.0.0.1\n  port: {socks}\n  udp: 'udp'\n"
                    f"misc:\n  task-stack-size: 20480\n  log-level: warn\n")
        # SNITUNNEL_SNDBUF = اللي التطبيق بيبعته لـ TProxySetSndBuf وقت حد الرفع (SpeedLimit.SNDBUF_BYTES)
        hev = start(name + "-hev", ["sudo", "-n", "env", "SNITUNNEL_SNDBUF=32768", HEV, cfg])
        for _ in range(50):
            if os.path.exists("/sys/class/net/tun9"):
                break
            time.sleep(0.1)
        r = sudo("ip", "route", "replace", TUN_DST + "/32", "dev", "tun9")
        if r.returncode != 0:
            record(client, "TUN", False, "مافيش TUN: " + (r.stderr.strip() or tail(name + "-hev", 5).strip())[:200])
            return
        time.sleep(0.5)
        with SINK_LOCK:
            SINK["n"] = 0
        t0 = tun_tx()
        app, conns = flood(8, 15)
        tun, real = (tun_tx() - t0) / 1048576, SINK["n"] / 1048576
        for c in conns:
            c.close()
        mbps = real * 1048576 * 8 / 15 / 1e6
        extra = tun - real
        detail = (f"العدّاد (دخل النفق) {tun:.1f} ميجا · خرج فعلاً {real:.1f} ميجا ({mbps:.2f} Mbps) · "
                  f"التطبيق «رفع» {app / 1048576:.0f} ميجا (زي fast.com — في مخزن السوكيت بتاعه)")
        if counted:
            ok = real > 0.3 and mbps <= 1.6 and extra <= 6
            record(client, "العدّاد قريب من اللي خرج فعلاً (فرق ≤ 6 ميجا)", ok, detail)
        else:
            record(client, "المشكلة بتتكرر من غير الإصلاح؟", True,
                   ("اتكررت ✓ (فرق " if extra > 6 else "⚠ ماتكررتش (فرق ") + f"{extra:.0f} ميجا) — " + detail)
    finally:
        if hev is not None:
            sudo("pkill", "-f", "^" + HEV)   # ^ = عملية hev نفسها بس (مش أمر sudo ده)
            stop(hev)
            for _ in range(50):   # tun9 لازم يختفي قبل الحالة الجاية
                if not os.path.exists("/sys/class/net/tun9"):
                    break
                time.sleep(0.1)
        stop(p)
        if any(r[0] == client and r[2] == "✗" for r in rows):
            print(f"::group::سجل {client}\n--- Xray:\n{tail(name, 25)}\n--- hev:\n{tail(name + '-hev', 15)}\n"
                  f"--- سيرفر ACL:\n{tail('server-acl', 15)}\n::endgroup::")
        time.sleep(1)


if HEV:
    server_acl = os.path.join(WORK, "server-acl.yaml")
    with open(server_acl, "w") as f:
        f.write(f"listen: :{ACL_PORT}\ntls:\n  cert: {cert}\n  key: {key}\n"
                f"auth:\n  type: password\n  password: {json.dumps(AUTH)}\n"
                f"acl:\n  inline:\n    - direct({TUN_DST}, *, 127.0.0.1)\n")
    start("server-acl", [HY, "server", "-c", server_acl])
    threading.Thread(target=sink_server, daemon=True).start()
    old_tcp = {k: sudo("sysctl", "-n", k).stdout.strip() for k in ANDROID_TCP}
    if all(sudo("sysctl", "-w", f"{k}={v}").returncode == 0 for k, v in ANDROID_TCP.items()):
        try:
            time.sleep(1)
            tun_case("رفع عبر TUN (hev) بحد 1 Mbps ومخازن أندرويد", True, socks, True); socks += 1
            tun_case("نفس الرفع من غير مخزن الاستقبال الصغير (زي 2.99.3)", False, socks, False); socks += 1
        finally:
            for k, v in old_tcp.items():
                if v:
                    sudo("sysctl", "-w", f"{k}={v}")
    else:
        record("Xray · رفع عبر TUN", "sysctl", False, "مقدرتش أضبط مخازن TCP زي أندرويد")
else:
    print("::warning::مفيش hev-socks5-tunnel — اختبار الرفع عبر TUN اتخطّى")

# البصمة الغلط لازم تترفض (الشهادة self-signed — البصمة هي الحماية الوحيدة)
# 2.98.3: بنفس مستوى سجل التطبيق (من غير debug) — عشان نتأكد إن سبب الفشل بيوصل لرسالة التطبيق
p = xray_client("xray-badpin", socks, PLAIN, pin=os.urandom(32).hex(), debug=False)
if wait_port(socks, p):
    code, _, _ = curl(socks, "http://www.gstatic.com/generate_204", 15)
    record("Xray · بصمة غلط", "لازم يرفض", code != "204", f"HTTP {code}" + (" (اترفض ✓)" if code != "204" else " — وصل! البصمة مش متطبّقة"))
    time.sleep(2)
    why = [l.strip() for l in tail("xray-badpin", 30).splitlines() if "failed to process outbound traffic" in l]
    record("Xray · بصمة غلط", "السبب ظاهر بمستوى سجل التطبيق", bool(why), (why[-1][-160:] if why else "مفيش سطر سبب"))
else:
    record("Xray · بصمة غلط", "تشغيل", False, "SOCKS ما فتحش — " + tail("xray-badpin", 5).strip().replace("\n", " | "))
stop(p)

for p in procs:
    stop(p)
httpd.shutdown()
print("::group::سجلات السيرفرين (آخر سطور)\n" + tail("server-plain", 20) + "\n---\n" + tail("server-salamander", 20) + "\n::endgroup::")

md = ["### Hysteria2: Xray مقابل الأصلي (اتصال حقيقي بسيرفر Hysteria2 الرسمي)", "",
      "| العميل | الاختبار | | التفاصيل |", "|---|---|---|---|"]
md += [f"| {a} | {b} | {c} | {d} |" for a, b, c, d in rows]
summary = os.environ.get("GITHUB_STEP_SUMMARY")
if summary:
    with open(summary, "a") as f:
        f.write("\n".join(md) + "\n")
print("\n".join(md))
print(f"\nفشل Xray في {xray_fail} اختبار" if xray_fail else "\nXray نجح في كل الاختبارات")
sys.exit(1 if xray_fail else 0)
