#!/usr/bin/env python3
"""«توأم فودافون» (problems.md #101، docs/twin-design.md): محرّكات التطبيق الحقيقية × أنواع الحجب = جدول «مين بيعدّي من إيه».

    sudo python3 twin_lab.py --xray X --hysteria H --awg A --awg-server S --check app/src/main/assets/twin.tsv
    sudo python3 twin_lab.py … --write app/src/main/assets/twin.tsv      ← جدول جديد (لو الأنواع أو الطرق اتغيّرت)

السكة كاملة زي الحقيقي: Xray ← وسيط محلي (زي XrayBridge.pipe) ← الشبكة اللي بتحجب ← nginx بيوزّع بالاسم
(setup-sni-mux.sh) ← Reality. وHysteria2 وAmneziaWG مباشر على UDP. كل خانة رفع 60 كيلو وتنزيل 60 كيلو.

**ده حجب مبرمج على قد اللي شفناه، مش فودافون.** الجدول بيقول لمستكشف المسارات يبدأ بإيه بس.

--check: كل الطرق لازم تنجح من غير حجب، وأي خانة كانت ثابتة ✓ في الجدول وبقت بتفشل (بعد إعادة 10 مرات) ← فشل: نسخة جديدة كسرت طريقة.
"""
import argparse, base64, hashlib, json, os, secrets, select, socket, ssl, struct, subprocess as sp, sys, tempfile, threading, time, uuid

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gen_xray_tests as G   # نفس أشكال الإعداد اللي التطبيق بيكتبها
import witness_lab as L      # TUN وحساب الـ checksum

SV, SV2 = L.SV, L.SV.rsplit(".", 1)[0] + ".77"   # SV2 = نفس الخادم بـ Hysteria2 متموّه (على نفس المنفذ 443)
OUR, YT2, OTHER = "yt3.ggpht.com", "i.ytimg.com", "www.google.com"
YOUTUBE = {OUR, YT2, "www.youtube.com", "m.youtube.com", "youtubei.googleapis.com", "yt4.ggpht.com", "s.ytimg.com"}
SIZE, LIMIT = 60_000, 8.0

# ---------- الطرق (نفس مفاتيح Twin.kt) ----------
# نفس TlsTricks.FRAG_MODES في التطبيق، و"std" = الافتراضي
FRAGS = {"std": ("tlshello", "100-200", "10-20"), "tiny": ("tlshello", "1-3", "1-2"), "slow": ("tlshello", "20-40", "30-60"),
         "split": ("1-3", "10-30", "5-10"), "tiny2": ("tlshello", "5-15", "0")}
REALITY = {"r.same": (OUR, 443, None), "r.same.alt": (OUR, 5228, None), "r.yt": (YT2, 443, None), "r.other": (OTHER, 443, None),
           **{f"r.other+{f}": (OTHER, 443, f) for f in FRAGS}, **{f"r.same+{f}": (OUR, 443, f) for f in FRAGS}}
# أشكال AmneziaWG (AwgShapes.kt، problems.md #102): (MTU، سطر الشكل). "awg.fit" = الشكل اللي «قياس الشكل» (awgsocks -shapes) اختاره
AWG = {"awg": (1280, ""), "awg.small": (900, ""), "awg.tiny": (576, ""), "awg.cut": (1280, "#shape cut=1\n"), "awg.cut.small": (900, "#shape cut=1\n"),
       "awg.fit": (1280, "")}
ALL = METHODS = [*REALITY, "hy", "hy.alt", "hy.obfs", *AWG]


# ---------- قراية الاسم زي ما جهاز حجب بيعملها ----------
def hello_name(hs, whole):
    """الاسم · None = لسه ناقص · False = مايتقريش"""
    if len(hs) < 4: return None if whole else False
    if hs[0] != 1: return False
    if whole and len(hs) < 4 + int.from_bytes(hs[1:4], "big"): return None
    try:
        p = 38; p += 1 + hs[p]; p += 2 + int.from_bytes(hs[p:p + 2], "big"); p += 3 + hs[p]
        while p + 4 <= len(hs):
            t, n = struct.unpack("!HH", hs[p:p + 4])
            if t == 0: return hs[p + 9:p + 4 + n].decode("latin1").lower() if len(hs) >= p + 4 + n else False
            p += 4 + n
    except IndexError: pass
    return False


def read_name(st, seq, data, level):
    """1 = أول حزمة بس · 2 = بيجمّع حزم TCP وبيقرا أول سجل TLS · 3 = بيجمّع سجلات TLS كمان"""
    if level == 1:
        return hello_name(data[5:], False) if data[0] == 22 else False
    if "next" not in st: return None   # بقايا اتصال من قبل القاعدة دي
    seg = st.setdefault("seg", {}); seg[seq] = max(data, seg.get(seq, b""), key=len)
    nx = st["next"]; buf = st.get("buf", b"")   # "next" من حزمة SYN، فالترتيب الملخبط وإعادة الإرسال بتقطيع مختلف مايبوّظوش القراية
    while (hit := next((q for q in seg if (nx - q) % 2 ** 32 < len(seg[q])), None)) is not None:
        x = seg.pop(hit)[(nx - hit) % 2 ** 32:]; buf += x; nx = (nx + len(x)) % 2 ** 32
    st["next"] = nx; hs = st.get("hs", b"")
    while len(buf) >= 5:
        if buf[0] != 22: return False
        n = 5 + int.from_bytes(buf[3:5], "big")
        if len(buf) < n: break
        if level == 2: return hello_name(buf[5:n], False)
        hs += buf[5:n]; buf = buf[n:]
    st["buf"], st["hs"] = buf, hs
    return hello_name(hs, True) if hs else None


def by_name(level, ok, unread, act="drop"):
    """ok(الاسم) = يعدّي؟ · unread = اللي مايعرفش يقراه يعدّي؟"""
    def f(d, k, st):
        if not k["tcp"]: return
        if st.get("v") == "drop": return "drop"
        if d != "up" or not k["pl"] or "v" in st: return
        n = read_name(st, k["seq"], k["pl"], level)
        if n is None: return
        st["v"] = "pass" if (ok(n) if n else unread) else "drop"
        if st["v"] == "drop": return act
    return f


# ---------- أنواع الحجب: الاسم ← (أحكام المحقّق اللي بتوصفه، القاعدة) ----------
SIMPLE = ["tcp_up", "tcp_down", "tls_only", "tcp_443", "udp_up", "udp_down", "udp_first", "udp_first_ok", "quic_only", "no_quic",
          "udp_big", "udp_443"]
WORLDS = {r: (r, L.rule(r)) for r in SIMPLE}
for _l in 1, 2, 3:
    WORLDS[f"name.L{_l}"] = ("sni_drop,sni_reset", by_name(_l, lambda n: n != OUR, True))
    WORLDS[f"family.L{_l}"] = ("sni_drop,sni_reset", by_name(_l, lambda n: n not in YOUTUBE, True))
    WORLDS[f"allow.L{_l}.open"] = ("sni_other", by_name(_l, lambda n: n in YOUTUBE, True))
    WORLDS[f"allow.L{_l}.closed"] = ("sni_other", by_name(_l, lambda n: n in YOUTUBE, False))
WORLDS["name.L2.reset"] = ("sni_reset", by_name(2, lambda n: n != OUR, True, "reset"))
OPEN = lambda d, k, st: None


# ---------- الشبكة ----------
def build(src, dst, proto, l4):
    s, d = socket.inet_aton(src), socket.inet_aton(dst); l4 = bytearray(l4); o = 16 if proto == 6 else 6
    l4[o:o + 2] = b"\0\0"
    l4[o:o + 2] = struct.pack("!H", L.cksum(s + d + struct.pack("!BBH", 0, proto, len(l4)) + bytes(l4)) or 65535)
    h = bytearray(struct.pack("!BBHHHBBH4s4s", 0x45, 0, 20 + len(l4), secrets.randbelow(65536), 0x4000, 60, proto, 0, s, d))
    h[10:12] = struct.pack("!H", L.cksum(bytes(h)))
    return bytes(h) + bytes(l4)


def network(a, b, cur):
    """بين الموبايل (a) والخادم (b): NAT زي المشغّل، والقاعدة الحالية cur[0] على كل حزمة"""
    nat, back, st, nextp, rule = {}, {}, {}, 20000, None
    while True:
        for f in select.select([a, b], [], [])[0]:
            p = os.read(f, 65535)
            if len(p) < 28 or p[0] >> 4 != 4 or int.from_bytes(p[6:8], "big") & 0x3fff or p[9] not in (6, 17): continue
            ihl = (p[0] & 15) * 4; pr = p[9]; l4 = p[ihl:]; up = f == a
            sip, dip = socket.inet_ntoa(p[12:16]), socket.inet_ntoa(p[16:20]); sport, dport = struct.unpack("!HH", l4[:4])
            tcp = pr == 6; off = (l4[12] >> 4) * 4 if tcp else 8
            # قاعدة جديدة = جدول فاضي. من غير كده منفذ قديم بيتعاد استخدامه كان بياخد حكم الاتصال القديم
            if cur[0] is not rule: rule = cur[0]; nat.clear(); back.clear(); st.clear()
            if up:
                key = (pr, sport, dip, dport)
                if key not in nat:
                    nextp = 20000 if nextp > 64000 else nextp + 1 + secrets.randbelow(8)
                    nat[key] = nextp; back[(pr, nextp, dip, dport)] = sport
                    st[(pr, nextp, dip, dport)] = {"up": 0}
                q, srv, port = nat[key], dip, dport
            else:
                q, srv, port = dport, sip, sport
            s = st.get((pr, q, srv, port))
            if s is None: continue
            if up and tcp and l4[13] & 0x12 == 2:   # SYN = اتصال جديد
                s.clear(); s.update(up=0, next=(int.from_bytes(l4[4:8], "big") + 1) % 2 ** 32)
            s["up"] += up
            k = dict(tcp=tcp, port=port, pl=l4[off:], seq=int.from_bytes(l4[4:8], "big") if tcp else 0)
            v = rule("up" if up else "dn", k, s)
            if v == "reset" and up:
                seq, ack = struct.unpack("!II", l4[4:12])
                rst = lambda sp_, dp, sq, ak: struct.pack("!HHIIBBHHH", sp_, dp, sq, ak, 0x50, 0x14, 0, 0, 0)
                os.write(a, build(srv, sip, 6, rst(port, sport, ack, seq + len(k["pl"]))))
                os.write(b, build(L.NAT[6], srv, 6, rst(q, port, seq, ack)))
            if v: continue
            m = bytearray(l4)
            if up:
                m[0:2] = struct.pack("!H", q)
                if tcp and l4[13] & 2 and off > 20 and m[20] == 2: m[22:24] = struct.pack("!H", min(1360, int.from_bytes(m[22:24], "big")))
                os.write(b, build(L.NAT[pr], srv, pr, m))
            else:
                m[2:4] = struct.pack("!H", back[(pr, q, srv, port)])
                os.write(a, build(srv, L.PH, pr, m))


# ---------- برامج مساعدة (بتشتغل من نفس الملف) ----------
def serve(sock, one):
    while True: threading.Thread(target=one, args=(sock.accept()[0],), daemon=True).start()


def listen(addr):
    s = socket.socket(); s.setsockopt(1, 2, 1); s.bind(addr); s.listen(256); return s


def site(cert, key):   # الموقع اللي Reality بيتقمّصه
    c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); c.minimum_version = ssl.TLSVersion.TLSv1_3
    c.load_cert_chain(cert, key); c.set_alpn_protocols(["h2", "http/1.1"])

    def one(k):
        try:
            k.settimeout(20); t = c.wrap_socket(k, server_side=True)
            while t.recv(4096): pass
        except OSError: pass
        k.close()
    serve(listen(("127.0.0.1", 9443)), one)


def web():   # صفحة بترد بنفس حجم اللي اترفع
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

    class H(BaseHTTPRequestHandler):
        def do_POST(self):
            n = len(self.rfile.read(int(self.headers["Content-Length"])))
            self.send_response(200); self.send_header("Content-Length", str(n)); self.end_headers(); self.wfile.write(b"x" * n)

        def log_message(self, *a): pass
    ThreadingHTTPServer.request_queue_size = 128
    ThreadingHTTPServer(("0.0.0.0", 8000), H).serve_forever()


def relay():   # XrayBridge.relayOne: قراية لحد 32 كيلو، وكتابة على طول، من غير تجميع (tcpNoDelay)
    def pipe(i, o):
        try:
            while b := i.recv(32 * 1024): o.sendall(b)
        except OSError: pass
        try: o.shutdown(socket.SHUT_WR)
        except OSError: pass

    def one(port):
        def f(c):
            try: r = socket.create_connection((SV, port), 8)
            except OSError: return c.close()
            r.settimeout(None)
            for x in c, r: x.setsockopt(6, 1, 1)
            t = threading.Thread(target=pipe, args=(r, c), daemon=True); t.start(); pipe(c, r); t.join(); c.close(); r.close()
        return f
    for port in 443, 5228: threading.Thread(target=serve, args=(listen(("127.0.0.1", 40000 + port)), one(port)), daemon=True).start()
    threading.Event().wait()


# ---------- عامل واحد: شبكة وخادم وموبايل، وعليهم كذا نوع حجب ----------
def worker(o, jobs):
    n = "w%d" % os.getpid(); a, b = n + "p", n + "s"; T = tempfile.mkdtemp(); procs = []; cur = [OPEN]
    sh = lambda c: sp.run(c, shell=True, check=True, stdout=-3)
    run = lambda ns, *c: procs.append(sp.Popen(["ip", "netns", "exec", ns, *c], stdout=open(T + "/log", "a"), stderr=-2))
    me = [sys.executable, os.path.abspath(__file__)]
    try:
        sh(f"ip netns add {a}; ip netns add {b}"); fa, fb = L.tun(a), L.tun(b)
        for x, ip in (a, L.PH), (b, SV):
            sh(f"ip -n {x} link set lo up; ip -n {x} addr add {ip}/24 dev t0; ip -n {x} link set t0 mtu 1460 up; ip -n {x} route add default dev t0")
        sh(f"ip -n {b} addr add {SV2}/32 dev t0")
        # نفس تحويلات الخادم: منفذ بديل لـ TCP، ومدى منافذ لـ Hysteria2
        for pr, p in ("tcp", 5228), ("udp", 20443): sh(f"ip netns exec {b} iptables -t nat -A PREROUTING -d {SV} -p {pr} --dport {p} -j REDIRECT --to-ports 443")
        threading.Thread(target=network, args=(fa, fb, cur), daemon=True).start()

        sh(f"openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -keyout {T}/k -out {T}/c -days 2 -subj /CN={OUR} 2>/dev/null; openssl x509 -in {T}/c -outform der -out {T}/d")
        pin = hashlib.sha256(open(T + "/d", "rb").read()).hexdigest()
        ks = [x.split(": ")[1].strip() for x in sp.run([o.xray, "x25519"], capture_output=True, text=True).stdout.splitlines()[:2]]
        uid, sid, pw = str(uuid.uuid4()), secrets.token_hex(8), secrets.token_hex(16)
        open(T + "/f", "wb").write(os.urandom(SIZE))
        run(b, *me, "--site", T + "/c", T + "/k"); run(b, *me, "--web"); run(a, *me, "--relay")
        for ip, obfs in (SV, ""), (SV2, f"obfs:\n  type: salamander\n  salamander:\n    password: {pw}\n"):
            y = f"{T}/h{ip}.yaml"
            open(y, "w").write(f"listen: {ip}:443\ntls:\n  cert: {T}/c\n  key: {T}/k\nauth:\n  type: password\n  password: {pw}\n{obfs}")
            run(b, o.hysteria, "server", "-c", y)
        # زي server/setup-reality.sh (وضع mux) وserver/setup-sni-mux.sh
        json.dump({"log": {"loglevel": "warning"}, "inbounds": [{"listen": "127.0.0.1", "port": 10443, "protocol": "vless",
                   "settings": {"clients": [{"id": uid, "flow": "xtls-rprx-vision"}], "decryption": "none"},
                   "streamSettings": {"network": "tcp", "security": "reality", "realitySettings": {
                       "dest": "127.0.0.1:9443", "serverNames": [OUR, YT2, OTHER], "privateKey": ks[0], "shortIds": [sid]}}}],
                   "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow"}]}}]}, open(T + "/s.json", "w"))
        run(b, o.xray, "run", "-c", T + "/s.json")
        names = "".join(f"{x} 127.0.0.1:10443; " for x in (OUR, YT2, OTHER))
        open(T + "/n.conf", "w").write(f"load_module {o.nginx_stream};\npid {T}/n.pid;\nerror_log {T}/n.log;\ndaemon off;\nworker_processes 1;\nevents {{}}\n"
            f"stream {{ map $ssl_preread_server_name $backend {{ {names}default 127.0.0.1:4443; }}\n"
            "server { listen 443; ssl_preread on; proxy_pass $backend; proxy_connect_timeout 8s; } }\n")
        run(b, "nginx", "-e", T + "/n.log", "-c", T + "/n.conf")

        # الموبايل: Xray واحد بمنفذ SOCKS لكل طريقة، ومحرّك AmneziaWG بتاع التطبيق
        ports, inb, outb, rules = {}, [], [], []

        def add(name, ob):
            ports[name] = 2000 + len(ports); ob["tag"] = name
            inb.append({"tag": "i." + name, "listen": "127.0.0.1", "port": ports[name], "protocol": "socks", "settings": {"udp": True}})
            outb.append(ob); rules.append({"type": "field", "inboundTag": ["i." + name], "outboundTag": name})
        for name, (sni, port, frag) in REALITY.items():
            st = G.stream("tcp", "reality", sni=sni, pbk=ks[1], sid=sid, frag=frag is not None)
            if frag: st["sockopt"]["dialerProxy"] = "frag." + frag
            ob = G.out("vless", uid, st, flow="xtls-rprx-vision", mux=False); ob["settings"].update(address="127.0.0.1", port=40000 + port); add(name, ob)
        for name, ip, port, obfs in ("hy", SV, 443, ""), ("hy.alt", SV, 20443, ""), ("hy.obfs", SV2, 443, pw):
            add(name, G.hy("", obfs, 0, 0, pin, address=ip, port=port, auth=pw)["outbounds"][0])
        for f, (p, l, i) in FRAGS.items():
            outb.append({"tag": "frag." + f, "protocol": "freedom", "settings": {"fragment": {"packets": p, "length": l, "interval": i}, "finalRules": [{"action": "allow"}]}})
        json.dump({"log": {"loglevel": "warning", "access": "none"}, "inbounds": inb, "outbounds": outb, "routing": {"rules": rules}}, open(T + "/c.json", "w"))
        awg_files(T); run(b, o.awg_server, T + "/aw.uapi"); ports.update({m: 2100 + i for i, m in enumerate(AWG)})

        def awg(name): return sp.Popen(["ip", "netns", "exec", a, o.awg, "-c", f"{T}/{name}.conf", "-listen", f"127.0.0.1:{ports[name]}"], stdout=open(T + "/log", "a"), stderr=-2)

        def fit(name, until, ph):   # زي AwgBridge.tailor: نقيس الأول، وبعدين نشغّل بالشكل اللي طلع
            if name != "awg.fit": return
            c = open(T + "/awg.fit.conf").read()
            q = sp.run(["ip", "netns", "exec", a, o.awg, "-c", T + "/awg.fit.conf", "-shapes", "-timeout", str(int(until - time.time()) - 2)], capture_output=True, text=True).stdout
            s = dict(x.split("=") for l in q.splitlines() if l.startswith("SHAPE ") for x in l.split()[1:])
            if not s: return
            c = "".join(l + "\n" for l in c.splitlines() if s["i1"] == "1" or not l.startswith("I1")).replace("MTU = 1280", "MTU = " + s["mtu"])
            open(T + "/awg.fit.conf2", "w").write(f"#shape cut={s['cut']}\n" + c); os.rename(T + "/awg.fit.conf2", T + "/awg.fitted.conf")
            ports["awg.fitted"] = ports[name]; ph.append(awg("awg.fitted"))

        def one(name, res, limit, ph):
            t = time.time(); fit(name, t + limit, ph); u = "http://10.66.0.1:8000/" if name in AWG else f"http://{SV}:8000/"; got = b""
            while got != b"%d" % SIZE and (left := limit - time.time() + t) > 1:
                got = sp.run(["ip", "netns", "exec", a, "curl", "--noproxy", "", "-s", "-o", "/dev/null", "-m", "%.1f" % left, "-w", "%{size_download}", "-H", "Expect:",
                              "--data-binary", f"@{T}/f", "--socks5-hostname", f"127.0.0.1:{ports[name]}", u], capture_output=True).stdout
                time.sleep(.2)
            res[name] = (got == b"%d" % SIZE, round(time.time() - t, 1))

        def phone(rule, limit=LIMIT):   # محرّكات جديدة كل مرة: مفيش اتصال مفتوح من قبل الحجب
            cur[0] = rule; res = {}
            ph = [sp.Popen(["ip", "netns", "exec", a, o.xray, "run", "-c", T + "/c.json"], stdout=open(T + "/log", "a"), stderr=-2)]
            ph += [awg(m) for m in AWG if m in METHODS and m != "awg.fit"]
            time.sleep(.7); th = [threading.Thread(target=one, args=(m, res, limit, ph)) for m in METHODS]
            [t.start() for t in th]; [t.join() for t in th]
            for p in ph: p.kill(); p.wait()
            return res

        def control(when):   # من غير أي حجب كله لازم ينجح — وإلا الجدول مالوش معنى
            best = {}
            for _ in range(5):
                best = phone(OPEN)
                if all(v[0] for v in best.values()): return best
            bad = [m for m, v in best.items() if not v[0]]
            raise SystemExit(f"❌ من غير أي حجب ({when}) الطرق دي مابتشتغلش: {', '.join(bad)}\n" + open(T + "/log").read()[-3000:])
        out = {"_time": {m: v[1] for m, v in control("قبل").items()}, "cells": []}
        for w in jobs: out["cells"].append((w, {m: v[0] for m, v in phone(WORLDS[w][1]).items()}))
        out["_time2"] = {m: v[1] for m, v in control("بعد").items()}
        return out
    finally:
        for p in procs: p.kill()
        for x in a, b: sp.run(["ip", "netns", "del", x], stderr=-3)
        sp.run(["rm", "-rf", T])


def awg_files(T):   # نفس شكل الملف اللي server/awg-setup.sh بيطلّعه، وأول حزمة شكلها QUIC. مفتاح لكل شكل: طريقتين بنفس المفتاح بيوقفوا بعض
    def pair():
        p = sp.run("openssl genpkey -algorithm X25519 -outform DER | tee /dev/stderr | openssl pkey -inform DER -pubout -outform DER", shell=True, capture_output=True)
        return p.stderr[-32:], p.stdout[-32:]
    sk, spub = pair(); e = lambda x: base64.b64encode(x).decode()
    ob = dict(jc=4, jmin=40, jmax=70, s1=30, s2=95, h1=1234567, h2=2345678, h3=3456789, h4=4567890)
    uapi = f"private_key={sk.hex()}\nlisten_port=51443\n" + "".join(f"{k}={v}\n" for k, v in ob.items())
    i1 = (b"\xc3\0\0\0\1\x08" + secrets.token_bytes(8) + b"\0\0\x44\x9e" + secrets.token_bytes(1182)).hex()
    for i, (name, (mtu, shape)) in enumerate(AWG.items()):
        ck, cpub = pair(); uapi += f"public_key={cpub.hex()}\nallowed_ip=10.66.0.{i + 2}/32\n"
        open(f"{T}/{name}.conf", "w").write(f"{shape}[Interface]\nPrivateKey = {e(ck)}\nAddress = 10.66.0.{i + 2}/32\nDNS = 10.66.0.1\nMTU = {mtu}\nI1 = <b 0x{i1}>\n" +
                                            "".join(f"{k.capitalize()} = {v}\n" for k, v in ob.items()) +
                                            f"[Peer]\nPublicKey = {e(spub)}\nAllowedIPs = 0.0.0.0/0\nEndpoint = {SV}:51443\nPersistentKeepalive = 25\n")
    open(T + "/aw.uapi", "w").write(uapi)


# ---------- الجدول ----------
def load(path):
    n, methods, t = 0, [], {}
    for line in open(path, encoding="utf-8"):
        f = line.rstrip("\n").split("\t")
        if f[0] == "runs": n = int(f[1])
        elif f[0] == "methods": methods = f[1:]
        elif f[0] == "world": t[f[1]] = dict(zip(methods, map(int, f[3:])))
    return n, methods, t


def save(path, n, t):
    """مع --methods: الأعمدة اللي مااتقاستش بتفضل زي ما هي في الجدول القديم"""
    if os.path.exists(path):
        old_n, _, old = load(path)
        if len(METHODS) < len(ALL) and old_n != n: raise SystemExit(f"❌ الجدول القديم {old_n} مرة — لازم نفس العدد")
        t = {w: {**{m: v for m, v in old.get(w, {}).items() if m in ALL}, **t[w]} for w in WORLDS if w in t} | {w: old[w] for w in WORLDS if w not in t}
    with open(path, "w", encoding="utf-8") as f:
        f.write("# توأم فودافون: كام مرة كل طريقة عدّت من كل نوع حجب. بيتعمل بـ .github/scripts/twin_lab.py --write — ماتعدّلوش بإيدك\n")
        f.write(f"runs\t{n}\nmethods\t" + "\t".join(ALL) + "\n")
        for w, (rules, _) in WORLDS.items(): f.write("\t".join(["world", w, rules, *(str(t[w][m]) for m in ALL)]) + "\n")


def compare(old_n, old_methods, old, n, new):
    """(أخطاء بتوقّف البناء، تغييرات للعلم)"""
    if set(old_methods) != set(METHODS) or set(old) != set(WORLDS):
        raise SystemExit("❌ الجدول المحفوظ فيه طرق أو أنواع غير اللي في السكربت — اعمل جدول جديد بـ --write")
    err, note = [], []
    for w in new:
        for m in METHODS:
            was, now = old[w][m] / old_n, new[w][m] / n
            if was == 1 and now < .5: err.append((w, f"{m} كان بيعدّي من «{w}» وبقى يتقفل ({new[w][m]} من {n})"))
            elif was == 0 and now > .5: note.append(f"{m} كان بيتقفل في «{w}» وبقى يعدّي ({new[w][m]} من {n})")
    return err, note


def main():
    if len(sys.argv) > 1 and sys.argv[1] in ("--site", "--web", "--relay"):
        return {"--site": site, "--web": web, "--relay": relay}[sys.argv[1]](*sys.argv[2:])
    ap = argparse.ArgumentParser()
    for x in "xray", "hysteria", "awg", "awg-server": ap.add_argument("--" + x, required=True)
    ap.add_argument("--nginx-stream", default="/usr/lib/nginx/modules/ngx_stream_module.so")
    ap.add_argument("--runs", type=int, default=5); ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--only", default="", help="أنواع حجب بس (بفاصلة)"); ap.add_argument("--worker", default=""); ap.add_argument("--methods", default="", help="طرق بس (بفاصلة)")
    ap.add_argument("--check"); ap.add_argument("--write")
    o = ap.parse_args()
    global METHODS
    if o.methods: METHODS = [m for m in ALL if m in o.methods.split(",")]
    if o.worker:
        print(json.dumps(worker(o, o.worker.split(",")))); sys.stdout.flush(); os._exit(0)
    worlds = [w for w in WORLDS if not o.only or w in o.only.split(",")]; t0 = time.time()
    times = {m: [] for m in METHODS}

    def measure(worlds, runs):
        # كل نوع بيتوزّع على عمّال مختلفين، فعطل في عامل واحد مايبوّظش صف كامل
        jobs = [w for _ in range(runs) for w in worlds]; W = min(o.workers, len(jobs)); bad = []
        ps = [sp.Popen([sys.executable, os.path.abspath(__file__), *sys.argv[1:], "--worker", ",".join(jobs[i::W])], stdout=-1, stderr=-1, text=True) for i in range(W)]
        t = {w: dict.fromkeys(METHODS, 0) for w in worlds}
        for p in ps:
            so, se = p.communicate()
            if p.returncode: bad.append(se[-3500:]); continue
            r = json.loads(so)
            for w, c in r["cells"]:
                for m in METHODS: t[w][m] += c[m]
            for m in METHODS: times[m] += [r["_time"][m], r["_time2"][m]]
        if bad: raise SystemExit("\n".join(bad))
        return t
    t = measure(worlds, o.runs)
    print("من غير حجب (كله لازم ينجح) ✓ — وسط زمن الطلب بالثانية: " + " · ".join(f"{m} {sorted(v)[len(v) // 2]}" for m, v in times.items()))
    print("| النوع | " + " | ".join(METHODS) + " |\n|" + "---|" * (len(METHODS) + 1))
    for w in worlds: print(f"| {w} | " + " | ".join("✓" if x == o.runs else "✗" if x == 0 else f"{x}/{o.runs}" for x in t[w].values()) + " |")
    print(f"{len(worlds)} نوع × {len(METHODS)} طريقة × {o.runs} مرات في {time.time() - t0:.0f} ثانية")
    if o.write: save(o.write, o.runs, t); print("الجدول اتكتب:", o.write)
    if o.check:
        old = load(o.check); err, note = compare(*old, o.runs, t)
        if err:   # الموضوع فيه حظ (مكان الاسم في أول رسالة بيتغيّر) — بنعيد الأنواع دي بس 10 مرات قبل ما نوقف البناء
            again = sorted({w for w, _ in err}); print("بنعيد:", " · ".join(again)); t2 = measure(again, 10)
            err, _ = compare(*old, o.runs + 10, {w: {m: t[w][m] + t2[w][m] for m in METHODS} for w in again})
        for x in note: print("::warning::التوأم:", x)
        for _, x in err: print("::error::التوأم:", x)
        print("❌ نسخة جديدة كسرت طريقة" if err else "✓ كل الطرق الثابتة لسه بتعدّي زي الجدول المحفوظ")
        return bool(err)
    return 0


if __name__ == "__main__": sys.exit(main())
