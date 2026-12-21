#!/usr/bin/env python3
"""2.99.44 (problems.md #94): اختبار slipstream من الأول للآخر على CI (لينكس، 127.0.0.1).

  عميل slipstream ──UDP──► «عدّاد» (زي اللي في التطبيق: بيعدّ بايتات واستعلامات DNS) ──UDP──► خادم slipstream
  خادم slipstream ──TCP──► هدف صغير: «D n» يبعت n بايت عشوائي، «U n» يستقبل n بايت ويرد بالـ sha256.

بيتأكد إن التنزيل والرفع وصلوا سليمين (sha256)، وبيطبع السرعة ونسبة البايتات على السلك للبيانات الفعلية.
لو أي حاجة فشلت بيرجع كود خطأ والبناء بيقف.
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


stats = {"up": 0, "down": 0, "q": 0, "r": 0}


def relay():
    """نفس فكرة العدّاد في التطبيق (DnsTunnelTest.Relay)"""
    loc = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); loc.bind(("127.0.0.1", RELAY_PORT))
    up = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); up.connect(("127.0.0.1", DNS_PORT))
    peer = [None]

    def back():
        while True:
            d = up.recv(65535)
            stats["down"] += len(d) + 28; stats["r"] += 1
            if peer[0]: loc.sendto(d, peer[0])
    threading.Thread(target=back, daemon=True).start()
    while True:
        d, a = loc.recvfrom(65535)
        peer[0] = a
        stats["up"] += len(d) + 28; stats["q"] += 1
        up.send(d)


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


threading.Thread(target=target, daemon=True).start()
threading.Thread(target=relay, daemon=True).start()
env = dict(os.environ, RUST_LOG="info")
srv = subprocess.Popen([SRV, "--dns-listen-host", "127.0.0.1", "--dns-listen-port", str(DNS_PORT),
                        "--target-address", f"127.0.0.1:{TARGET_PORT}", "--domain", DOMAIN,
                        "--cert", f"{TMP}/cert.pem", "--key", f"{TMP}/key.pem", "--reset-seed", f"{TMP}/seed"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
time.sleep(1.5)
if srv.poll() is not None:
    print(srv.stdout.read()); sys.exit("!! الخادم وقف")
threading.Thread(target=lambda: [None for _ in srv.stdout], daemon=True).start()

t0 = time.time()
cli = subprocess.Popen([CLI, "--domain", DOMAIN, "--resolver", f"127.0.0.1:{RELAY_PORT}",
                        "--tcp-listen-host", "127.0.0.1", "--tcp-listen-port", str(LOCAL_PORT)],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
log = []
ok = wait_line(cli, "Listening on TCP port", 20, log)
print("\n".join(log)); log.clear()
if not ok: srv.kill(); cli.kill(); sys.exit("!! العميل مافتحش المنفذ المحلي")
threading.Thread(target=lambda: [print("  cli:", l.rstrip()) for l in cli.stdout if "ready" in l.lower() or "error" in l.lower()], daemon=True).start()


def xfer(op, n):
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


fail = False
for op, n in (("D", DOWN), ("U", UP)):
    b0 = dict(stats)
    good, dt = xfer(op, n)
    wire = (stats["up"] - b0["up"]) + (stats["down"] - b0["down"])
    q = stats["q"] - b0["q"]
    name = "تنزيل" if op == "D" else "رفع"
    print(f"{'✓' if good else '✗'} {name} {n // 1000} كيلو في {dt:.1f} ث = {n * 8 / dt / 1e6:.2f} Mbps · "
          f"على السلك {wire // 1000} كيلو (×{wire / n:.2f}) · {q} استعلام")
    fail |= not good
print(f"الوقت الكلي من تشغيل العميل: {time.time() - t0:.1f} ث")
cli.kill(); srv.kill()
sys.exit(1 if fail else 0)
