#!/usr/bin/env python3
"""معمل «السرب» (problems.md #132): كود التطبيق الحقيقي (TeamBridge + TeamBond + SwarmBrain) على JVM، وXray وkeeper حقيقيين، وشبكة وهمية.

    gradle testReleaseUnitTest                       ← يترجم الكود (مرة لكل تعديل)
    sudo python3 lab/swarm/run.py --xray /tmp/xray-linux [--seeds 3] [--jobs 2] [--scene slow,jam,weak,good] [--server-keeper قديم]

محتاج لينكس وroot وiproute2 وgcc وgo. كل حاجة جوه network namespaces ومفيش أي اتصال بره. العناوين كلها خاصة (10.x).
**ده محاكاة على قد اللي نعرفه، مش شبكة علي:** «زحمة» = 40 تنزيل غيرنا على بوابة 60 ميجا، و«بطيء» = كل عنوان له سقف 0.3–1.5 ميجا لوحده.
"""
import argparse, glob, json, os, queue, random, shutil, subprocess as sp, sys, tempfile, time, uuid
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__)); REPO = os.path.dirname(os.path.dirname(HERE))
sh = lambda c: sp.run(c, shell=True, stdout=-3, stderr=-3)


def slow(seed):
    r = random.Random(seed)
    return sorted([round(r.uniform(.3, 1.5), 2) for _ in range(40)], reverse=True)[:24]


# down/up = خط البيت، gw = بوابة الشركة، others = كام تنزيل غيرنا عليها، rates = سقف كل عنوان (0 = من غير)
SCENES = dict(slow=lambda s: dict(rates=slow(s)), jam=lambda s: dict(gw=60, others=40), weak=lambda s: dict(down=2, up=1), good=lambda s: dict(line=23))


def classpath():
    ini = tempfile.NamedTemporaryFile("w", suffix=".gradle", delete=False)
    ini.write("allprojects{ afterEvaluate{ if(it.name=='app') it.tasks.register('labCp'){ doLast{ println 'CP='+project.tasks.getByName('testReleaseUnitTest').classpath.asPath } } } }"); ini.close()
    out = sp.run(["gradle", "-q", "-I", ini.name, ":app:labCp"], cwd=REPO, stdout=-1, text=True).stdout
    return next(l[3:] for l in out.splitlines() if l.startswith("CP="))


def others(ns, n, sec):  # تنزيلات ناس تانية على نفس البوابة، ومش على خط بيتنا
    return sp.Popen(["ip", "netns", "exec", ns, sys.executable, "-c", """
import socket,threading,time,sys
def f():
    s=socket.socket(); s.bind(('10.9.0.3',0)); s.connect(('10.8.0.251',8000)); s.sendall(b'GET /z/99999999999 HTTP/1.1\\r\\nHost: x\\r\\n\\r\\n')
    while s.recv(65536): pass
for i in range(%d): threading.Thread(target=f,daemon=True).start(); time.sleep(.03)
time.sleep(%d)""" % (n, sec)], stdout=-3, stderr=-3)


def run(o, tag, scene, seed, swarm, extra):
    ph, sv = "sp" + tag, "ss" + tag; w = dict(down=23, up=2, q=300, ow=45, loss=0, gw=0, others=0, line=0, rates=[0] * 24); w.update(SCENES[scene](seed))
    T = f"{o.tmp}/{tag}"; shutil.rmtree(T, True); os.makedirs(T + "/work"); P = []
    def clean():
        for x in ph, sv: sh(f"ip netns pids {x} | xargs -r kill -9; ip netns del {x}")
    clean(); sh(f"ip netns add {ph}; ip netns add {sv}")
    try:
        r = sp.Popen([o.tmp + "/net", *map(str, (w["down"], w["up"], w["q"], w["ow"], w["loss"], w["gw"], seed)), *map(str, w["rates"])], stdout=-1, text=True, env={**os.environ, "NP": ph, "NS": sv}); r.stdout.readline(); P.append(r)
        sh(f"ip -n {ph} addr add 10.9.0.2/24 dev tun0; ip -n {ph} addr add 10.9.0.3/24 dev tun0; ip -n {ph} link set tun0 up; ip -n {ph} link set lo up; ip -n {ph} route add 10.8.0.0/24 dev tun0 src 10.9.0.2")
        sh(f"ip -n {sv} link set tun0 up; ip -n {sv} link set lo up; ip -n {sv} route add 10.9.0.0/24 dev tun0")
        for i in [*range(1, 25), 250, 251]: sh(f"ip -n {sv} addr add 10.8.0.{i}/32 dev tun0")
        id = str(uuid.uuid4())
        json.dump({"log": {"loglevel": "warning"}, "inbounds": [{"listen": "0.0.0.0", "port": 80, "protocol": "vless", "settings": {"clients": [{"id": id}], "decryption": "none"},
                   "streamSettings": {"network": "ws", "wsSettings": {"path": "/vless"}}}], "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow"}]}}]}, open(T + "/s.json", "w"))
        on = lambda ns, *c, **k: P.append(sp.Popen(["ip", "netns", "exec", ns, *c], **{"stdout": -3, "stderr": -3, **k}))
        on(sv, sys.executable, HERE + "/site.py"); on(sv, o.xray, "run", "-c", T + "/s.json", stdout=open(T + "/xs.log", "w")); on(sv, o.server_keeper or o.tmp + "/native/libkeeper.so", "server", "-listen", "127.0.0.1:7443", "-out", "direct", "-allow-private")
        time.sleep(1)
        if w["others"]: P.append(others(ph, w["others"], o.sec + 60)); time.sleep(6)
        q = dict(native=o.tmp + "/native", work=T + "/work", id=id, sec=o.sec, swarm=swarm, line=w["line"], rates=w["rates"] if scene == "slow" else [9 - i * .1 for i in range(24)]); q.update(extra)
        out = sp.run(["ip", "netns", "exec", ph, "java", "-Xmx300m", "-cp", o.cp, "com.redteam.snitunnel.net.SwarmLab", json.dumps(q)], stdout=-1, stderr=open(T + "/err.log", "w"), text=True, timeout=o.sec + 120, env={k: v for k, v in os.environ.items() if "JAVA" not in k}).stdout
        res = [l[7:] for l in out.splitlines() if l.startswith("RESULT ")]
        return json.loads(res[0]) if res else dict(error=out[-300:] + open(T + "/err.log").read()[-900:])
    except Exception as e: return dict(error=repr(e))
    finally:
        for p in P: p.kill()
        clean()


if __name__ == "__main__":
    a = argparse.ArgumentParser(); a.add_argument("--xray", required=True); a.add_argument("--seeds", type=int, default=3); a.add_argument("--jobs", type=int, default=2); a.add_argument("--sec", type=int, default=70)
    a.add_argument("--scene", default="slow,jam,weak,good"); a.add_argument("--server-keeper"); a.add_argument("--extra", default="{}"); a.add_argument("--swarm", default="off,on"); a.add_argument("-v", action="store_true"); o = a.parse_args()
    o.tmp = tempfile.mkdtemp(prefix="swarm-", dir="/tmp"); os.makedirs(o.tmp + "/native"); shutil.copy(o.xray, o.tmp + "/native/libxray.so"); o.cp = classpath()
    sp.run(["gcc", "-O2", "-o", o.tmp + "/net", HERE + "/net.c"], check=True); sp.run(["go", "build", "-o", o.tmp + "/native/libkeeper.so", "."], cwd=REPO + "/native/keeper", check=True)
    tags = queue.Queue(); [tags.put(str(i)) for i in range(o.jobs)]
    def job(j):
        t = tags.get()
        try: return j, run(o, t, j[0], j[2], j[1], json.loads(o.extra))
        finally: tags.put(t)
    jobs = [(s, x == "on", k) for s in o.scene.split(",") for x in o.swarm.split(",") for k in range(1, o.seeds + 1)]
    R = {}
    with ThreadPoolExecutor(o.jobs) as ex:
        for (s, x, k), r in ex.map(job, jobs):
            R.setdefault((s, x), []).append(r)
            if o.v or "error" in r: print(s, "سرب" if x else "أربعة", k, json.dumps(r, ensure_ascii=False), flush=True)
    for (s, x), l in R.items():
        g = [r for r in l if "error" not in r]
        print(f"{s:5} {'سرب   ' if x else 'أربعة '} Mbps {[r['last'] for r in g]} · صفحة {[r['page'] for r in g]} · أطول وقفة {[r['gap'] for r in g]} · انقطاع {[r['cuts'] for r in g]} · عناوين {[r['lanes'] for r in g]}", flush=True)
    shutil.rmtree(o.tmp, True)
