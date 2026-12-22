#!/usr/bin/env python3
"""معمل «المحقّق» (problems.md #100): موبايل ← شبكة بتحجب وبتغيّر العناوين (NAT) ← خادم. حزم حقيقية ونفس البرنامج الحقيقي للجهتين.

    sudo python3 witness_lab.py <witness> [الجزء/عدد الأجزاء]
    sudo python3 witness_lab.py <witness> --hysteria <hysteria>    ← مع خادم Hysteria2 الرسمي على نفس المنفذ

كل حالة في network namespaces لوحدها. الشبكة مكتوبة هنا (TUN) عشان نقدر نعمل أي نوع حجب.
النجاح: مفيش ولا حكم غلط (الحقيقة لازم تبقى جوه الإجابة)، و«غير معروف» لكل نوع مش في مكتبته.
العناوين كلها من نطاقات التوثيق (RFC 5737).
"""
import ctypes, fcntl, itertools, json, os, random, select, signal, socket, struct, subprocess, sys, tempfile, threading, time

PH, SV = "10.9.0.2", "203.0.113.10"
NAT = {6: "198.51.100.7", 17: "198.51.100.8"}   # TCP وUDP بيطلعوا من عنوانين مختلفين، زي شبكات المحمول
OUR, OTHER = b"ours.example.com", b"other.example.net"
SECRET = "00112233445566778899aabbccddeeff"     # للمعمل بس
libc = ctypes.CDLL(None, use_errno=True)


def setns(n):
    fd = os.open("/run/netns/" + n, os.O_RDONLY)
    if libc.setns(fd, 0): raise OSError(ctypes.get_errno(), "setns")
    os.close(fd)


def tun(ns):
    setns(ns)
    f = os.open("/dev/net/tun", os.O_RDWR)
    fcntl.ioctl(f, 0x400454CA, struct.pack("16sH", b"t0", 0x1001))
    return f


def cksum(b):
    if len(b) & 1: b += b"\0"
    s = sum(struct.unpack("!%dH" % (len(b) // 2), b))
    s = (s >> 16) + (s & 65535); s += s >> 16
    return ~s & 65535


def build(src, dst, proto, l4):
    s, d = socket.inet_aton(src), socket.inet_aton(dst)
    l4 = bytearray(l4); o = 16 if proto == 6 else 6
    l4[o:o + 2] = b"\0\0"
    l4[o:o + 2] = struct.pack("!H", cksum(s + d + struct.pack("!BBH", 0, proto, len(l4)) + bytes(l4)) or 65535)
    h = bytearray(struct.pack("!BBHHHBBH4s4s", 0x45, 0, 20 + len(l4), random.randrange(65536), 0x4000, 60, proto, 0, s, d))
    h[10:12] = struct.pack("!H", cksum(bytes(h)))
    return bytes(h) + bytes(l4)


def parse(p):
    ihl = (p[0] & 15) * 4; pr = p[9]; l4 = p[ihl:]
    if pr not in (6, 17): return None
    sp, dp = struct.unpack("!HH", l4[:4])
    off = (l4[12] >> 4) * 4 if pr == 6 else 8
    return dict(tcp=pr == 6, pr=pr, sp=sp, dp=dp, l4=l4, fl=l4[13] if pr == 6 else 0, pl=l4[off:])


# ---------- أنواع الحجب: (الاتجاه، الحزمة، حالة الاتصال) ← None أو drop أو reset ----------
def quic(k): return len(k["pl"]) > 5 and k["pl"][0] & 0xC0 == 0xC0 and k["pl"][1:5] == b"\0\0\0\1"


def rule(name):
    def sni(what, act):
        def f(d, k, st):
            if k["tcp"] and st.get("bad" + act): return "drop"
            if k["tcp"] and what in k["pl"]:
                st["bad" + act] = 1
                return act
        return f

    def tls_only(d, k, st):
        if k["tcp"] and d == "up" and k["pl"]: st.setdefault("tls", k["pl"][0] == 0x16)
        if k["tcp"] and st.get("tls") is False: return "drop"

    def quic_only(d, k, st):
        if k["tcp"]: return
        if d == "up": st.setdefault("quic", quic(k))
        if st.get("quic") is False: return "drop"

    tcp = lambda f: lambda d, k, st: "drop" if k["tcp"] and f(d, k, st) else None
    udp = lambda f: lambda d, k, st: "drop" if not k["tcp"] and f(d, k, st) else None
    return {
        "none": lambda d, k, st: None,
        "tcp_up": tcp(lambda d, k, st: d == "up"), "tcp_down": tcp(lambda d, k, st: d == "dn"),
        "sni_reset": sni(OUR, "reset"), "sni_drop": sni(OUR, "drop"), "sni_other": sni(OTHER, "drop"),
        "tls_only": tls_only, "tcp_443": tcp(lambda d, k, st: k["port"] == 443),
        "udp_up": udp(lambda d, k, st: d == "up"), "udp_down": udp(lambda d, k, st: d == "dn"),
        "udp_first": udp(lambda d, k, st: d == "dn" or st["up"] > 1),
        "udp_first_ok": udp(lambda d, k, st: d == "up" and st["up"] > 1),
        "quic_only": quic_only, "no_quic": udp(lambda d, k, st: d == "up" and quic(k)),
        "udp_big": udp(lambda d, k, st: d == "up" and len(k["pl"]) > 1000), "udp_443": udp(lambda d, k, st: k["port"] == 443),
        # مش في مكتبة المحقّق — لازم يقول «غير معروف»
        "X_tcp_other_ports": tcp(lambda d, k, st: k["port"] not in (443,)),
        "X_udp_half": udp(lambda d, k, st: random.random() < .5),
        "X_udp_after_3_flows": udp(lambda d, k, st: d == "up" and k["flows"] > 3),
        "X_other_name_reset_and_big": lambda d, k, st: sni(OTHER, "reset")(d, k, st) or ("drop" if len(k["pl"]) in range(280, 310) else None),
    }[name]


LIB = ["none", "tcp_up", "tcp_down", "sni_reset", "sni_drop", "sni_other", "tls_only", "tcp_443", "udp_up", "udp_down",
       "udp_first", "udp_first_ok", "quic_only", "no_quic", "udp_big", "udp_443"]
UNKNOWN = ["X_tcp_other_ports", "X_udp_half", "X_udp_after_3_flows", "X_other_name_reset_and_big"]


def censor(a, b, rules, loss, mss, seed, stat):
    rs = [rule(r) for r in rules]; rnd = random.Random(seed)
    nat, back, st, nextp = {}, {}, {}, 20000
    while True:
        for f in select.select([a, b], [], [])[0]:
            p = os.read(f, 65535)
            k = parse(p) if p[0] >> 4 == 4 else None
            if not k: continue
            d = "up" if f == a else "dn"
            if d == "up":
                key = (k["pr"], k["sp"], k["dp"])
                if key not in nat:
                    nextp += rnd.randrange(1, 9); nat[key] = nextp; back[(k["pr"], nextp, k["dp"])] = k["sp"]
                q, k["port"] = nat[key], k["dp"]
            else: q, k["port"] = k["dp"], k["sp"]
            s = st.setdefault((k["pr"], q, k["port"]), {"up": 0})
            s["up"] += d == "up"
            k["flows"] = sum(z[0] == k["pr"] for z in nat)
            stat["bytes"] += len(p)
            stat["udp_back"] += d == "dn" and not k["tcp"]
            v = [r(d, k, s) for r in rs]
            if "reset" in v and d == "up":
                seq, ack = struct.unpack("!II", k["l4"][4:12])
                rst = lambda sp, dp, sq, ak: struct.pack("!HHIIBBHHH", sp, dp, sq, ak, 0x50, 0x14, 0, 0, 0)
                os.write(a, build(SV, PH, 6, rst(k["dp"], k["sp"], ack, seq + len(k["pl"]))))
                os.write(b, build(NAT[6], SV, 6, rst(q, k["dp"], seq, ack)))
                continue
            if any(v) or rnd.random() < loss: continue
            l = bytearray(k["l4"])
            if d == "up":
                l[0:2] = struct.pack("!H", q)
                if k["tcp"] and k["fl"] & 2 and l[20] == 2:   # المشغّل بيحدّ الـ MSS، أو بيكتب قيمة ثابتة (العلامة بتضيع)
                    l[22:24] = struct.pack("!H", mss or min(1360, struct.unpack("!H", l[22:24])[0]))
                os.write(b, build(NAT[k["pr"]], SV, k["pr"], l))
            else:
                sp = back.get((k["pr"], k["dp"], k["sp"]))
                if sp is None: continue
                l[2:4] = struct.pack("!H", sp)
                os.write(a, build(SV, PH, k["pr"], l))


def tls_server(port):   # زي Reality: رد كبير على TLS، وتنبيه وقفل على أي حاجة تانية
    s = socket.socket(); s.setsockopt(1, 2, 1); s.bind(("0.0.0.0", port)); s.listen(64)

    def one(c):
        try:
            c.settimeout(6)
            b = c.recv(4096)
            if b: c.sendall(b"\x16\x03\x03" + os.urandom(4500) if b[0] == 0x16 else b"\x15\x03\x01\0\2\2\x46")
        except OSError: pass
        c.close()
    while True:
        c = s.accept()[0]
        threading.Thread(target=one, args=(c,), daemon=True).start()


def case(binary, rules, loss=0.0, seed=1, mss=0, closed_alt=False, hysteria=None, witness=True):
    n = "w%d" % os.getpid(); a, b = n + "p", n + "s"
    sh = lambda c: subprocess.run(c, shell=True, check=True, stdout=-3)
    tmp = tempfile.mkdtemp(); procs = []
    env = dict(os.environ, WITNESS_SECRET=SECRET, WITNESS_LAB="1")
    try:
        sh(f"ip netns add {a}; ip netns add {b}")
        fa, fb = tun(a), tun(b)
        for x, ip in (a, PH), (b, SV):
            sh(f"ip -n {x} link set lo up; ip -n {x} addr add {ip}/24 dev t0; ip -n {x} link set t0 mtu 1460 up; ip -n {x} route add default dev t0")
        # نفس تحويلات الخادم الحقيقي: منافذ بديلة لـ TCP وUDP
        sh(f"ip netns exec {b} iptables -t nat -A PREROUTING -p tcp --dport 5228 -j REDIRECT --to-ports 443")
        if closed_alt: sh(f"ip netns exec {b} iptables -A INPUT -p tcp --syn -m conntrack --ctorigdstport 5228 -j DROP")
        stat = {"bytes": 0, "udp_back": 0}
        threading.Thread(target=censor, args=(fa, fb, rules, loss, mss, seed, stat), daemon=True).start()
        setns(b)
        threading.Thread(target=tls_server, args=(443,), daemon=True).start()
        svc = None
        if hysteria:
            sh(f"openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -keyout {tmp}/k -out {tmp}/c -days 2 -subj /CN=ours.example.com 2>/dev/null")
            open(tmp + "/h.yaml", "w").write(f"listen: :443\ntls:\n  cert: {tmp}/c\n  key: {tmp}/k\nauth:\n  type: password\n  password: {SECRET}\n"
                                             "masquerade:\n  type: string\n  string:\n    content: hi\n")
            procs.append(subprocess.Popen(["ip", "netns", "exec", b, hysteria, "server", "-c", tmp + "/h.yaml"], stdout=-3, stderr=-3))
            for _ in range(100):
                if ":443 " in subprocess.run(["ip", "netns", "exec", b, "ss", "-Hlun"], capture_output=True, text=True).stdout: break
                time.sleep(.1)
            else: raise RuntimeError("Hysteria2 ماقامش")
        else: svc = socket.socket(2, 2); svc.bind(("0.0.0.0", 443))
        open(tmp + "/hy.yaml", "w").write("listen: :443\nauth:\n  type: password\n  password: %s\n" % SECRET)
        open(tmp + "/keys", "w").write(subprocess.run([binary, "keys", tmp + "/hy.yaml"], capture_output=True, text=True).stdout)
        if witness:
            procs.append(subprocess.Popen(["ip", "netns", "exec", b, binary, "serve", "-keys", tmp + "/keys", "-sock", tmp + "/sock"], stdout=-3))
            for _ in range(100):
                if os.path.exists(tmp + "/sock"): break
                time.sleep(.05)
        time.sleep(.2)
        cmd = ["ip", "netns", "exec", a, binary, "probe", "-ip", SV, "-name", OUR.decode(), "-other", OTHER.decode(), "-state", tmp + "/state"]
        t = time.time()
        o = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=90)
        r = json.loads(o.stdout)
        r["phone"] = {k: r.get(k) for k in ("status", "rules", "alts", "group")}
        if r.get("pending") and witness:   # زي التطبيق: تقرير الخادم بييجي بعدين عبر النفق
            rep = subprocess.run([binary, "report", "-sock", tmp + "/sock", r["sid"]], capture_output=True, text=True).stdout
            j = json.loads(subprocess.run([binary, "judge", "-state", tmp + "/state", rep], env=env, capture_output=True, text=True).stdout)
            r = {**r, **{"rules": None, "alts": None, "group": None}, **j, "kb": r["kb"], "sec": r["sec"]}
        r.update(truth=rules, wire=round(stat["bytes"] / 1000, 1), udp_back=stat["udp_back"], real=round(time.time() - t, 1))
        return r
    finally:
        for p in procs: p.terminate()
        for x in a, b: subprocess.run(["ip", "netns", "del", x], stderr=-3)
        subprocess.run(["rm", "-rf", tmp])


def right(r):
    if r["truth"][0].startswith("X_"): return r["status"] == "unknown"
    return r["status"] == "ok" and any(set(g) == set(r["truth"]) for g in r.get("group") or [])


def with_hysteria(binary, hy):
    """خادم Hysteria2 الرسمي مابيردّش على تجارب الـ UDP (Initial أقصر من 1200) — فأي رد جه من الشاهد بس."""
    ps = [subprocess.Popen([sys.executable, __file__, "--one", binary, json.dumps(dict(j, hysteria=hy))], stdout=-1, text=True)
          for j in (dict(rules=["none"], witness=False), dict(rules=["none"]), dict(rules=["udp_first"]))]
    a, b, c = [json.loads(p.communicate()[0]) for p in ps]
    for name, ok in (("من غير الشاهد: Hysteria2 ساكت خالص والمحقّق عارف إن مفيش شاهد", a["udp_back"] == 0 and not a["seen"]),
                     ("مع الشاهد على نفس المنفذ: الحكم صح", right(b) and b["seen"]), ("أول حزمة بس: الحكم صح", right(c))):
        print("✓" if ok else "✗", name)
        if not ok: print(a, b, c, sep="\n"); return 1
    return 0


def main():
    if sys.argv[2:3] == ["--hysteria"]: code = with_hysteria(os.path.abspath(sys.argv[1]), os.path.abspath(sys.argv[3])); sys.stdout.flush(); os._exit(code)
    binary = os.path.abspath(sys.argv[1])
    part, parts = map(int, (sys.argv[2] if len(sys.argv) > 2 else "1/1").split("/"))
    singles, pairs = [[x] for x in LIB], [list(x) for x in itertools.combinations(LIB[1:], 2)]
    jobs = [("نوع واحد", dict(rules=s, seed=1)) for s in singles]
    jobs += [("نوع واحد، 5% من الحزم بتضيع", dict(rules=s, loss=.05, seed=k)) for s in singles for k in (2, 3)]
    jobs += [("نوعين مع بعض، 2% ضياع", dict(rules=p, loss=.02, seed=7)) for p in pairs]
    jobs += [("الشبكة بتمسح علامة الـ SYN", dict(rules=s, mss=1300, seed=4)) for s in singles]
    jobs += [("المنفذ البديل مقفول على الخادم نفسه", dict(rules=s, closed_alt=True, seed=5)) for s in singles]
    jobs += [("مش في مكتبته", dict(rules=[x], loss=.02, seed=k)) for x in UNKNOWN for k in (1, 2, 3)]
    jobs = jobs[part - 1::parts]
    res, run, queue = [], {}, list(jobs)
    while queue or run:
        while queue and len(run) < 6 * (os.cpu_count() or 2):
            g, j = queue.pop(0)
            run[subprocess.Popen([sys.executable, __file__, "--one", binary, json.dumps(j)], stdout=-1, stderr=-1, text=True)] = (g, j)
        for p in list(run):
            if p.poll() is not None:
                o, e = p.communicate(); g, j = run.pop(p)
                res.append((g, j, json.loads(o) if p.returncode == 0 else None, e[-400:]))
        time.sleep(.03)
    wrong = 0
    for g in dict.fromkeys(g for g, _ in jobs):
        rs = [x for x in res if x[0] == g]; ok = [x for x in rs if x[2] and right(x[2])]
        shy = [x for x in rs if x[2] and x not in ok and x[2]["status"] == "unknown"]   # مش عارف = مش غلط، بس نعدّه
        bad = [x for x in rs if x not in ok and x not in shy]; wrong += len(bad)
        kb = [x[2]["wire"] for x in rs if x[2]] or [0]; sec = [x[2]["real"] for x in rs if x[2]] or [0]
        print(f"{'✓' if not bad else '✗'} {g}: {len(ok)} من {len(rs)} صح" + (f"، {len(shy)} «غير معروف»" if shy else "") +
              f" · متوسط {sum(kb) / len(kb):.0f} كيلو (أقصى {max(kb):.0f}) و{sum(sec) / len(sec):.0f} ثانية (أقصى {max(sec):.0f})")
        for x in shy + bad:
            r = x[2]
            print("     ", "+".join(x[1]["rules"]), "←", (r["status"], r.get("rules"), r.get("p"), r["facts"]) if r else x[3])
        if max(sec) > 45: wrong += 1; print("      ✗ أبطأ من اللازم (45 ثانية)")   # التكرار من غير فايدة = معلومة ناقصة من الشاهد
        if len(shy) > max(1, len(rs) // 12): wrong += 1; print("      ✗ «غير معروف» أكتر من اللازم")
    if os.environ.get("LAB_JSON"): json.dump(res, open(os.environ["LAB_JSON"], "w"))
    sys.exit(1 if wrong else 0)


if __name__ == "__main__":
    if sys.argv[1] == "--one":
        print(json.dumps(case(sys.argv[2], **json.loads(sys.argv[3])))); sys.stdout.flush(); os._exit(0)
    main()
