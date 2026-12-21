#!/usr/bin/env python3
"""2.99.44 (problems.md #94): اختبار slipstream من الأول للآخر على CI (لينكس، 127.0.0.1).

  عميل slipstream ──UDP──► «عدّاد» (زي اللي في التطبيق: بيعدّ بايتات واستعلامات DNS) ──UDP──► خادم slipstream
  خادم slipstream ──TCP──► هدف صغير: «D n» يبعت n بايت عشوائي، «U n» يستقبل n بايت ويرد بالـ sha256.

بيتأكد إن التنزيل والرفع وصلوا سليمين (sha256)، وبيطبع السرعة ونسبة البايتات على السلك للبيانات الفعلية.
لو أي حاجة فشلت بيرجع كود خطأ والبناء بيقف.
2.99.46: بيتعاد مرتين: الإعداد الافتراضي، و«ردود صغيرة» (SLIPSTREAM_QUIC_MTU=200) وبيتأكد إن أكبر رد DNS ≤ 512 بايت.
الاستخدام: slipstream_e2e.py <slipstream-server> <slipstream-client> <مجلد مؤقت>
"""
import hashlib, os, socket, subprocess, sys, threading, time

SRV, CLI, TMP = sys.argv[1], sys.argv[2], sys.argv[3]
os.makedirs(TMP, exist_ok=True)
DOMAIN = "t.example.test"
DNS_PORT, RELAY_PORT, TARGET_PORT, LOCAL_PORT = 18853, 18854, 18855, 18856
DOWN, UP = 2_000_000, 500_000


def target():
    s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", TARGET_PORT)); s.listen(8)
    while True:
        c, _ = s.accept()
        threading.Thread(target=serve, args=(c,), daemon=True).start()


def serve(c):
    try:
        f = c.makefile("rb")
        op, n = f.readline().decode().split()
        n = int(n)
        if op == "D":
            data = os.urandom(n)
            c.sendall(hashlib.sha256(data).hexdigest().encode() + b"\n" + data)
        else:
            h, got = hashlib.sha256(), 0
            while got < n:
                b = f.read(min(65536, n - got))
                if not b: break
                h.update(b); got += len(b)
            c.sendall(h.hexdigest().encode() + b"\n")
        c.shutdown(socket.SHUT_WR)
        time.sleep(1)
    finally:
        c.close()


stats = {"up": 0, "down": 0, "q": 0, "r": 0, "max": 0}
DNS = [18853]


def relay():
    """نفس فكرة العدّاد في التطبيق (DnsTunnelTest.Relay) — بيبعت للخادم الشغّال حالياً (DNS[0])"""
    loc = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); loc.bind(("127.0.0.1", RELAY_PORT))
    up = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    peer = [None]

    def back():
        while True:
            try:
                d = up.recv(65535)
            except OSError:
                time.sleep(0.05); continue
            stats["down"] += len(d) + 28; stats["r"] += 1; stats["max"] = max(stats["max"], len(d))
            if peer[0]: loc.sendto(d, peer[0])
    threading.Thread(target=back, daemon=True).start()
    while True:
        d, a = loc.recvfrom(65535)
        peer[0] = a
        stats["up"] += len(d) + 28; stats["q"] += 1
        up.sendto(d, ("127.0.0.1", DNS[0]))


def wait_line(proc, needle, sec, log):
    end = time.time() + sec
    while time.time() < end:
        line = proc.stdout.readline()
        if not line:
            if proc.poll() is not None: break
            continue
        log.append(line.rstrip())
        if needle in line: return True
    return False


def xfer(op, n, LOCAL_PORT):
    s = socket.create_connection(("127.0.0.1", LOCAL_PORT), timeout=60)
    s.settimeout(120)
    f = s.makefile("rb")
    t = time.time()
    s.sendall(f"{op} {n}\n".encode())
    if op == "D":
        want = f.readline().decode().strip()
        h, got = hashlib.sha256(), 0
        while got < n:
            b = f.read(min(65536, n - got))
            if not b: break
            h.update(b); got += len(b)
        good = got == n and h.hexdigest() == want
    else:
        data = os.urandom(n)
        s.sendall(data)
        good = f.readline().decode().strip() == hashlib.sha256(data).hexdigest()
    dt = time.time() - t
    s.close()
    return good, dt



def scenario(name, mtu, dns_port, local_port):
    DNS[0] = dns_port
    env = dict(os.environ, RUST_LOG="info")
    if mtu: env["SLIPSTREAM_QUIC_MTU"] = str(mtu)
    print(f"── {name} ──")
    srv = subprocess.Popen([SRV, "--dns-listen-host", "127.0.0.1", "--dns-listen-port", str(dns_port),
                            "--target-address", f"127.0.0.1:{TARGET_PORT}", "--domain", DOMAIN,
                            "--cert", f"{TMP}/cert.pem", "--key", f"{TMP}/key.pem", "--reset-seed", f"{TMP}/seed"],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
    time.sleep(1.5)
    if srv.poll() is not None:
        print(srv.stdout.read()); sys.exit("!! الخادم وقف")
    threading.Thread(target=lambda: [None for _ in srv.stdout], daemon=True).start()
    t0 = time.time()
    cli = subprocess.Popen([CLI, "--domain", DOMAIN, "--resolver", f"127.0.0.1:{RELAY_PORT}",
                            "--tcp-listen-host", "127.0.0.1", "--tcp-listen-port", str(local_port)],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
    log = []
    ok = wait_line(cli, "Listening on TCP port", 20, log)
    print("\n".join(log))
    if not ok: srv.kill(); cli.kill(); sys.exit("!! العميل مافتحش المنفذ المحلي")
    threading.Thread(target=lambda: [None for _ in cli.stdout], daemon=True).start()
    stats["max"] = 0
    fail = False
    for op, n in (("D", DOWN), ("U", UP)):
        b0 = dict(stats)
        good, dt = xfer(op, n, local_port)
        wire = (stats["up"] - b0["up"]) + (stats["down"] - b0["down"])
        q = stats["q"] - b0["q"]
        label = "تنزيل" if op == "D" else "رفع"
        print(f"{'✓' if good else '✗'} {name}: {label} {n // 1000} كيلو في {dt:.1f} ث = {n * 8 / dt / 1e6:.2f} Mbps · "
              f"على السلك {wire // 1000} كيلو (×{wire / n:.2f}) · {q} استعلام")
        fail |= not good
    print(f"{'✓' if not mtu or stats['max'] <= 512 else '✗'} {name}: أكبر رد DNS = {stats['max']} بايت · الوقت الكلي {time.time() - t0:.1f} ث")
    if mtu and stats["max"] > 512: fail = True
    cli.kill(); srv.kill(); time.sleep(1)
    return fail


threading.Thread(target=target, daemon=True).start()
threading.Thread(target=relay, daemon=True).start()
bad = scenario("الافتراضي", None, 18853, 18856)
bad |= scenario("ردود صغيرة (MTU 200)", 200, 18863, 18866)
sys.exit(1 if bad else 0)
