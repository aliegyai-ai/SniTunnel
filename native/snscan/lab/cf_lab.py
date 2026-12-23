#!/usr/bin/env python3
"""معمل «البحث العميق عن عناوين Cloudflare» (snscan cfdeep، net/CfDeep.kt) — 2.99.52.

    sudo python3 cf_lab.py --world by24:0.06 [--seed 1] [--rtt 95] [--loss 0.01] [--ports 2087] -- <أمر يشتغل جوه شبكة الموبايل>
    sudo python3 cf_lab.py --selftest --snscan target/release/snscan

الأمر بيشتغل في namespace معزول (مفيش طريق للإنترنت): «Cloudflare مزيّف» بيرد على كل النطاقات المنشورة، وبينه وبين الموبايل
مضخة userspace (TUN) بتأخّر الحزم زي داتا الموبايل وبتقرّر مصير كل عنوان. {CA} و{HOST} و{PATH} بيتبدّلوا في الأمر.

مصير العنوان (ثابت لنفس الـ seed): من كل العوالم نسبة صغيرة بس شغّالة لحد الآخر، والباقي بيقع في مراحل مختلفة:
  dead       مفيش رد على TCP                       tls_drop   TCP بيفتح والاسم بيتبلع
  tls_rst    TCP بيفتح وبيتقطع عند الاسم            edge403    Cloudflare بترد ومش هتوصّلنا (عنوان مش لموقعنا)
  stall      101 وبعدها الاتصال بيسكت               good       لحد الآخر
العوالم: iid:P = كل عنوان لوحده باحتمال P · by24:P = بلوكات /24 كاملة · by20:P = بلوكات /20 · mix:P = by24 ونص المفتوح بيقع بعد TCP
        open = كله شغّال · shut = كله مقفول · names = TCP شغّال والاسم مقفول في كل حتة
بيطبع آخر سطر بايتات السلك، و`late5` = حزم سلّمها متأخرة أكتر من 5 ملي بسبب زحمة الجهاز: فوق ~1% من `pk` يبقى الوقت مايتاخدش بيه.
**ده حجب مبرمج؛ مش فودافون.** نسبة المفتوح الحقيقية مش معروفة، فالقياس على كذا عالم، والأداة مابتعرفش إحنا في أنهي واحد.
"""
import argparse, asyncio, base64, hashlib, heapq, ipaddress, json, os, re, secrets, select, socket, ssl, struct, subprocess as sp, sys, tempfile, threading, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "../../../.github/scripts"))
import witness_lab as L   # TUN وحساب الـ checksum

HOST, PHONE = "edge.lab.example", "198.18.0.2"
KT = os.path.join(HERE, "../../../app/src/main/java/com/redteam/snitunnel/net/AddressPool.kt")
RANGES = re.findall(r'"(\d+\.\d+\.\d+\.\d+/\d+)"', re.search(r"val CF_V4 = listOf\((.*?)\)", open(KT).read(), re.S).group(1))


def coin(seed, *k):
    return int.from_bytes(hashlib.blake2b(repr((seed, *k)).encode(), digest_size=8).digest(), "big") / 2 ** 64


class World:
    def __init__(self, spec, seed):
        self.kind, _, p = spec.partition(":"); self.p = float(p or 0); self.seed = seed; self.memo = {}; self.over = {}; self.ports = ()

    def open(self, ip):
        n, s = int(ipaddress.ip_address(ip)), self.seed
        if self.kind == "iid": return coin(s, n) < self.p
        if self.kind == "by20": return coin(s, "b", n >> 12) < self.p and coin(s, n) < .9
        return coin(s, "b", n >> 8) < self.p and coin(s, n) < .9   # by24 وmix

    def fate(self, ip, port):
        if (ip, port) in self.over: return self.over[ip, port]
        if self.ports and port not in self.ports: return "dead"
        f = self.memo.get(ip)
        if f is None: f = self.memo[ip] = self.roll(ip)
        return f

    def roll(self, ip):
        n, s = int(ipaddress.ip_address(ip)), self.seed
        if self.kind == "open": return "good"
        if self.kind == "shut": return "dead"
        if self.kind == "names": return "tls_drop"
        if not self.open(ip): return "dead"
        x = coin(s, "x", n)
        if self.kind == "mix":   # نص اللي بيفتح TCP بيقع بعد كده
            return "tls_drop" if x < .25 else "tls_rst" if x < .3 else "edge403" if x < .45 else "stall" if x < .5 else "good"
        return "stall" if x < .05 else "good"


# ---------- شهادة ----------
def certs(d):
    """جذر RSA ← وسيط P-384 ← شهادة P-256 — نفس الأنواع اللي Cloudflare بتستعملها"""
    ext = os.path.join(d, "ext")
    open(ext, "w").write(f"[ca]\nbasicConstraints=critical,CA:TRUE\n[leaf]\nbasicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:{HOST},DNS:*.{HOST}\n")
    def key(n, *a): sp.run(["openssl", "genpkey", *a, "-out", f"{d}/{n}.key"], check=True, capture_output=True)
    key("root", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:4096")
    key("mid", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-384"); key("leaf", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256")
    sp.run(["openssl", "req", "-x509", "-new", "-key", f"{d}/root.key", "-sha256", "-days", "30", "-subj", "/CN=Lab Root", "-out", f"{d}/ca.pem"], check=True, capture_output=True)
    for n, by, cn, x in ("mid", "root", "Lab Mid", "ca"), ("leaf", "mid", HOST, "leaf"):
        ca = f"{d}/ca.pem" if by == "root" else f"{d}/mid.pem"
        r = sp.run(["openssl", "req", "-new", "-key", f"{d}/{n}.key", "-subj", f"/CN={cn}"], check=True, capture_output=True).stdout
        sp.run(["openssl", "x509", "-req", "-CA", ca, "-CAkey", f"{d}/{by}.key", "-set_serial", str(secrets.randbits(60)), "-sha384", "-days", "30",
                "-extfile", ext, "-extensions", x, "-out", f"{d}/{n}.pem"], input=r, check=True, capture_output=True)
    open(f"{d}/chain.pem", "w").write(open(f"{d}/leaf.pem").read() + open(f"{d}/mid.pem").read())


# ---------- Cloudflare المزيّف ----------
def edge(d, path, world, ready, stats):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); ctx.load_cert_chain(f"{d}/chain.pem", f"{d}/leaf.key"); ctx.set_alpn_protocols(["http/1.1"])

    async def client(r, w):
        try:
            ip, port = w.get_extra_info("sockname")[:2]
            while True:
                head = (await r.readuntil(b"\r\n\r\n")).decode("latin1"); line = head.split("\r\n")[0].split(" ")
                ray = f"Server: cloudflare\r\nCF-RAY: {secrets.token_hex(8)}-CAI\r\n"
                f = world.fate(ip, port)
                if f == "edge403": code, body = "403 Forbidden", b"error code: 1034"
                elif line[1] == "/cdn-cgi/trace": code, body = "200 OK", b"colo=CAI\n"
                elif line[1] != path: code, body = "404 Not Found", b""
                elif "websocket" not in head.lower(): code, body = "400 Bad Request", b""
                else:
                    k = re.search(r"(?im)^sec-websocket-key:\s*(\S+)", head).group(1)
                    acc = base64.b64encode(hashlib.sha1((k + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
                    await asyncio.sleep(.045)   # Cloudflare ← الخادم
                    w.write(f"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {acc}\r\n{ray}\r\n".encode())
                    stats["ws"] += 1
                    while True:
                        a, b = await r.readexactly(2); n = b & 127
                        if n == 126: n = int.from_bytes(await r.readexactly(2), "big")
                        m = await r.readexactly(4); p = bytes(x ^ m[i & 3] for i, x in enumerate(await r.readexactly(n)))
                        if a & 15 == 8: return
                        if a & 15 == 9 and f != "stall": w.write(bytes([0x8A, len(p)]) + p)
                w.write(f"HTTP/1.1 {code}\r\nContent-Length: {len(body)}\r\n{ray}\r\n".encode() + body)
        except Exception: pass
        finally: w.close()

    async def main():
        for p in (443, 2053, 2083, 2087, 2096, 8443):
            s = socket.socket(proto=socket.IPPROTO_TCP); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("0.0.0.0", p))
            await asyncio.start_server(client, sock=s, ssl=ctx, backlog=2000)
        ready.set(); await asyncio.Event().wait()
    asyncio.run(main())


# ---------- المضخة ----------
def pump(a, b, world, rtt, loss, stats, stop):
    """a = الموبايل، b = Cloudflare. كل حزمة بتتأخر نص RTT (± 10%)، والعنوان بياخد مصيره"""
    q, n, st, last = [], 0, {}, {}
    rnd = __import__("random").Random(7)
    while not stop.is_set():
        now = time.monotonic(); wait = .2 if not q else max(0, q[0][0] - now)
        for f in select.select([a, b], [], [], wait)[0]:
            for _ in range(64):
                try: p = os.read(f, 65535)
                except BlockingIOError: break
                if p[0] >> 4 != 4 or p[9] != 6: continue
                up = f == a; ihl = (p[0] & 15) * 4; peer = p[16:20] if up else p[12:16]
                sport, dport = struct.unpack("!HH", p[ihl:ihl + 4]); port = dport if up else sport; me = sport if up else dport
                stats["up" if up else "down"] += len(p); stats["pk"] += 1
                pl = len(p) - ihl - (p[ihl + 12] >> 4) * 4; fl = p[ihl + 13]
                if up and fl & 0x12 == 2: stats["syn"] += 1
                fate = world.fate(socket.inet_ntoa(peer), port)
                if fate == "dead": continue
                if fate == "tls_drop" and pl > 0: continue
                if fate == "tls_rst" and up and pl > 0:
                    if (peer, port, me) in st: continue
                    st[peer, port, me] = 1; p = rst(p, ihl); up = False
                if rnd.random() < loss: continue
                k = (up, peer, port, me); due = max(time.monotonic() + rtt / 2000 * rnd.uniform(.9, 1.1), last.get(k, 0))
                last[k] = due; n += 1; heapq.heappush(q, (due, n, b if up else a, p))
        now = time.monotonic()
        while q and q[0][0] <= now:
            due, _, f, p = heapq.heappop(q); stats["late5"] += now - due > .005
            try: os.write(f, p)
            except OSError: pass


def rst(p, ihl):
    s, d = p[16:20], p[12:16]; t = p[ihl:]
    h = t[2:4] + t[0:2] + t[8:12] + b"\0\0\0\0" + bytes([0x50, 4, 0, 0]) + b"\0\0\0\0"
    h = h[:16] + struct.pack("!H", L.cksum(s + d + struct.pack("!BBH", 0, 6, 20) + h)) + h[18:]
    ip = bytearray(struct.pack("!BBHHHBBH4s4s", 0x45, 0, 40, 1, 0x4000, 60, 6, 0, s, d)); ip[10:12] = struct.pack("!H", L.cksum(bytes(ip)))
    return bytes(ip) + h


# ---------- الشبكة ----------
def sh(*a): sp.run(a, check=True, capture_output=True)


class Lab:
    def __init__(self, world, rtt=95, loss=.01, tag="cfl"):
        self.world = world; self.d = tempfile.mkdtemp(prefix="cflab"); self.path = "/" + secrets.token_hex(6)
        self.ns = [f"{tag}{os.getpid()}{x}" for x in "ps"]; self.stats = {"up": 0, "down": 0, "pk": 0, "syn": 0, "ws": 0, "late5": 0}
        self.srv = 0; self.stop = threading.Event(); certs(self.d)
        try: self.up(rtt, loss)
        except BaseException: self.close(); raise

    def up(self, rtt, loss):
        fds = []
        for n in self.ns:
            sh("ip", "netns", "add", n); sh("ip", "-n", n, "link", "set", "lo", "up")
            fds.append(self.inside(n, lambda: L.tun(n))); os.set_blocking(fds[-1], False)
            sh("ip", "-n", n, "link", "set", "t0", "up", "mtu", "1420", "txqueuelen", "20000")
        p, s = self.ns
        sh("ip", "-n", p, "addr", "add", PHONE + "/32", "dev", "t0"); sh("ip", "-n", p, "route", "add", "default", "dev", "t0")
        sh("ip", "-n", s, "route", "add", PHONE + "/32", "dev", "t0")
        for r in RANGES: sh("ip", "-n", s, "route", "add", "local", r, "dev", "lo")
        ready = threading.Event()
        # الخادم في عملية لوحده عشان الـ TLS مايعطّلش المضخة
        self.srv = os.fork()
        if self.srv == 0:
            fd = os.open(f"/run/netns/{s}", os.O_RDONLY); os.setns(fd, os.CLONE_NEWNET); edge(self.d, self.path, self.world, ready, {"ws": 0}); os._exit(0)
        time.sleep(.6)
        threading.Thread(target=pump, args=(*fds, self.world, rtt, loss, self.stats, self.stop), daemon=True).start()

    def inside(self, ns, f):   # setns للـ thread بس
        out = []; t = threading.Thread(target=lambda: out.append(f())); t.start(); t.join(); return out[0]

    def cmd(self, a): return ["ip", "netns", "exec", self.ns[0], *(x.replace("{CA}", f"{self.d}/ca.pem").replace("{HOST}", HOST).replace("{PATH}", self.path) for x in a)]

    def run(self, a, **k): return sp.run(self.cmd(a), **k)

    def close(self):
        self.stop.set()
        if self.srv: os.kill(self.srv, 9); os.waitpid(self.srv, 0)
        for n in self.ns: sp.run(["ip", "netns", "del", n], capture_output=True)
        sp.run(["rm", "-rf", self.d])


def selftest(snscan):
    """كل مصير لازم يتصنّف صح، والبايتات اللي البرنامج بيقولها لازم تبقى قريبة من اللي عدّت فعلاً"""
    w = World("open", 1); want = {}
    for i, f in enumerate(["good", "dead", "tls_drop", "tls_rst", "edge403", "stall"]):
        w.over[f"104.16.9.{i + 1}", 443] = f; want[f"104.16.9.{i + 1}:443"] = f
    lab = Lab(w, loss=0); bad = []
    try:
        base = [snscan, "cfdeep", "--host", "{HOST}", "--path", "{PATH}", "--ca", "{CA}", "--hold-ms", "1200", "--want", "9"]
        r = [json.loads(x) for x in lab.run([*base, *want], capture_output=True, text=True).stdout.splitlines()]
        exp = {"good": ("ok", None), "dead": ("tcp", "timeout"), "tls_drop": ("tls", "timeout"), "tls_rst": ("tls", "reset"), "edge403": ("http", "403"), "stall": ("hold", "timeout")}
        last = {x["t"]: x for x in r if "t" in x}
        for t, f in want.items():
            got = (last[t]["s"], last[t].get("r")); print(("✓" if got == exp[f] else "✗"), f, got, last[t]); bad += [] if got == exp[f] else [f]
        real, said = lab.stats["up"] + lab.stats["down"], r[-1]["b"]; time.sleep(.3)
        print(f"بايتات: البرنامج قال {said} والحقيقة {real}"); bad += [] if .7 < said / real < 1.3 else ["bytes"]
        for name, extra, e in (("اسم غريب", ["--host", "other.example"], "cert"), ("جذر غريب", ["--ca", "/dev/null"], "cert"), ("مسار غلط", ["--path", "/x"], "404"),
                               ("http", ["--kind", "http"], None), ("edge", ["--kind", "edge"], None), ("تقسيم الاسم", ["--frag", "40"], None), ("صدى 20 كيلو", ["--echo-kb", "20"], None)):
            a = [snscan, "cfdeep", "--host", "{HOST}", "--path", "{PATH}", "--hold-ms", "600", "--want", "1", *([] if "--ca" in extra else ["--ca", "{CA}"]), *extra, "104.16.9.1:443"]
            x = json.loads(lab.run(a, capture_output=True, text=True).stdout.splitlines()[-2]); ok = x["s"] == "ok" if e is None else x.get("r", "").startswith(e)
            print("✓" if ok else "✗", name, x); bad += [] if ok else [name]
    finally: lab.close()
    print("فشل: " + "، ".join(bad) if bad else "كله تمام"); return 1 if bad else 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser(); ap.add_argument("--world", default="by24:0.06"); ap.add_argument("--seed", type=int, default=1); ap.add_argument("--rtt", type=float, default=95)
    ap.add_argument("--loss", type=float, default=.01); ap.add_argument("--selftest", action="store_true"); ap.add_argument("--snscan"); ap.add_argument("cmd", nargs="*")
    ap.add_argument("--ports", type=int, nargs="+", default=(), help="المنافذ المفتوحة بس (مثلاً 2087 = الشبكة قافلة 443 في كل حتة)")
    o = ap.parse_args()
    if o.selftest: sys.exit(selftest(os.path.abspath(o.snscan)))
    w = World(o.world, o.seed); w.ports = o.ports; lab = Lab(w, o.rtt, o.loss)
    try:
        t = time.time(); rc = lab.run(o.cmd).returncode
        print(json.dumps({"rc": rc, "sec": round(time.time() - t, 2), **lab.stats}))
    finally: lab.close()
