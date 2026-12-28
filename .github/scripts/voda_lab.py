#!/usr/bin/env python3
"""«فودافون المزيّفة»: بيشغّل كود مستكشف المسارات الحقيقي (ConnectionHunter زي ما هو) على JVM جوه شبكة مقفولة شبه داتا فودافون،
وبيقيس: أول طريقة شغّالة بعد كام ثانية، وكام ميجا اتصرفت على السلك فعلاً، وكام طريقة، وكام نجاح كاذب.

    voda_lab.py build  --repo <نسخة الشغل>                         ← يبني المعمل وكود التطبيق (مرة لكل تعديل)
    voda_lab.py run    --repo <نسخة الشغل> --scene normal --seed 1 [--out مجلد] [--limit ثواني] [--hold ثواني]
    voda_lab.py scenes                                             ← أسماء الأيام المتاحة
    voda_lab.py table  <مجلد النتايج>…                             ← جدول من نتايج محفوظة (redo الأول لو المقاييس اتغيّرت)

كل حاجة جوه network namespaces ومفيش أي اتصال بره: «الإنترنت» كله (Cloudflare وجوجل وخادمنا) برنامج Go واحد (voda_lab/).
العناوين من المدى التجريبي ومدايات Cloudflare المنشورة، والأسرار بتتولّد وقت التشغيل.

**ده حجب مبرمج على قد اللي شفناه، مش فودافون.** «مسجّل» = اتشاف في تقارير حقيقية (docs/problems.md)، و«افتراض» = تخمين معقول مااتأكدش.
"""
import argparse, base64, glob, hashlib, http.client, json, os, random, secrets, shutil, signal, socket, subprocess as sp, sys, tempfile, time, uuid

HERE = os.path.dirname(os.path.abspath(__file__)); SRC = os.path.join(HERE, "voda_lab")
SERVER, CARRIER_DNS, DOMAIN = "198.18.7.7", "198.18.0.53", "tunnel.lab-example.net"
PHONE, NAT = "100.72.9.2", "203.0.113.0/24"      # عنوان داخلي زي CGNAT، والعام من مدى التوثيق
# مدايات Cloudflare المنشورة (نفس AddressPool.CF_V4)
CF = ("173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18 108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 "
      "197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13 104.24.0.0/14 172.64.0.0/13 131.0.72.0/22").split()
PUBLIC_DNS = "8.8.8.8 8.8.4.4 1.1.1.1 1.0.0.1 9.9.9.9 149.112.112.112 94.140.14.14 208.67.222.222".split()
YT = "youtube.com ytimg.com ggpht.com youtubei.googleapis.com googlevideo.com youtu.be".split()
GOOGLE = "google.com gstatic.com googleapis.com google.com.eg gvt1.com googleusercontent.com".split()
OTHER_REAL = ["www.wa3i.net", "www.payfort.com", "www.speedtest.net"]          # أسماء Reality التانية على الخادم
# مواقع معروف إنها ورا Cloudflare (التأكيد والسرعة ودواير البحث)؛ باقي الأسماء بنسبة cf_part
CF_HOSTS = ("cloudflare.com speedtest.net payfort.com nagwa.com presidency.eg youm7.com masrawy.com x.com discord.com medium.com "
            "canva.com openai.com chatgpt.com claude.ai udemy.com").split()
FIXED = {**{h: "198.18.40.%d" % (i + 10) for i, h in enumerate(YT)}, **{h: "198.18.41.%d" % (i + 10) for i, h in enumerate(GOOGLE)},
         "dns.google": "8.8.8.8", "one.one.one.one": "1.1.1.1", "dns.quad9.net": "9.9.9.9",
         "facebook.com": "198.18.42.10", "instagram.com": "198.18.42.11", "whatsapp.net": "198.18.42.12", "whatsapp.com": "198.18.42.12",
         "wikipedia.org": "198.18.43.10", "github.com": "198.18.43.11", "bing.com": "198.18.43.12", "duckduckgo.com": "198.18.43.13",
         "netflix.com": "198.18.43.14", "fast.com": "198.18.43.15", "microsoft.com": "198.18.43.16", "apple.com": "198.18.43.17"}

# ═════════════════════════════ الأيام ═════════════════════════════
# القاعدة = {"r": النوع، "on": مين، "from"/"to": ثواني}. الأنواع في voda_lab/dpi.go (نفس أسماء twin_lab.py).

# مسجّل: RTT للخادم 80–110 (DNS جوه النفق 96–100)، سرعات 1.6–15.6 ميجا، فقد بسيط. افتراض: شكل التذبذب، سكتات البرج، صحيان الراديو، عمق الطابور
CELL = dict(link=dict(down=14, up=6, buf=350, jitter=9, loss=.004, swing=.12, gap=90, idle=70),
            rtt=dict(server=95, cf=80, google=60, dns=50, web=95), nat_idle=60, nat_move=420, origin=32, out=9, cf_part=.4)
# مسجّل: عناوين كتير مهلة، القفل بعد 4–95 ميجا/2–28 دقيقة من غير عامل ثابت، القفل 2–3 ساعات، كذا موقع ورا بعض.
# مسجّل (تشخيص 07:35 يوم 12-18): 3 مواقع من 4 عنوانها شغّال، والعشوائي 0 من 2؛ ويوم 12-16 أربع عناوين معروفة ماردّوش وpayfort شغّال.
# افتراض: النسب نفسها (المواقع 60%، العشوائي ~20%)، إن الحالة ماشية بالمدى /24، والتوزيع الأسّي (متوسط 14 دقيقة استخدام فعلي)
CF_DAY = dict(ranges=CF, good24=.22, in_good=.8, in_bad=.03, site=.6, ports=[443, 2053, 2083, 2087, 2096, 8443], quic=.5,
              life=840, lock=[7200, 10800], chain=.45, burst=0)


def base_rules(rnd):
    """اللي موجود كل يوم. المتغيّر بالـ seed = حاجات مانعرفهاش عن الجهاز نفسه، فمايتفصّلش عليها حد"""
    lv, un = rnd.choice(["L2", "L2", "L3"]), rnd.choice(["open", "closed", "closed"])   # افتراض: عمق قراية TLS
    return [
        {"r": "closed", "on": "1.0.0.0/8", "proto": "udp", "port": [53]}, {"r": "closed", "on": "9.9.9.0/24", "proto": "udp", "port": [53]},
        {"r": "closed", "on": "94.140.14.0/24", "proto": "udp", "port": [53]}, {"r": "closed", "on": "208.67.222.0/24", "proto": "udp", "port": [53]},
        {"r": "closed", "on": "149.112.112.0/24", "proto": "udp", "port": [53]},         # مسجّل: UDP 53 لجوجل بس
        {"r": f"allow.{lv}.{un}", "names": YT, "act": rnd.choice(["drop", "drop", "reset"])},     # مسجّل: TCP للخادم بأسماء يوتيوب بس
        {"r": "qallow.L1", "names": YT},                                                 # مسجّل: UDP للخادم: الاسم في أول حزمة ومن يوتيوب
        {"r": "qallow.L1", "on": "all", "names": [], "port": [443]},                     # مسجّل: QUIC من غير اسم مقروء مابيردش حتى من جوجل
        {"r": "block.L2", "on": "cf", "names": ["speed.cloudflare.com"]},                # مسجّل: speed.cloudflare.com المباشر مابيفتحش
    ]


def day(note, extra=(), cf=None, hard=False, **over):
    def make(seed):
        rnd = random.Random(seed * 7919 + 13); c = json.loads(json.dumps(CELL)); c["cf"] = {**CF_DAY, **(cf or {})}
        c["link"]["down"] *= rnd.uniform(.7, 1.3); c["rtt"]["server"] *= rnd.uniform(.87, 1.18); c["rtt"]["cf"] *= rnd.uniform(.8, 1.3)
        for k, v in over.items(): c[k] = {**c[k], **v} if isinstance(v, dict) and k in c else v
        # مسجّل: Reality مرة 1.6 ميجا وقت ما Hysteria2 كان 4.4–15.6 وAmneziaWG ‏6. قياس واحد، فالافتراض: في نص الأيام TCP للخادم متحدد 1.3–3.5
        slow = random.Random(seed * 31 + 7)
        if slow.random() < .5: c["paths"] = [dict(on="server", proto="tcp", mbps=slow.uniform(1.3, 3.5), buf=250)]
        c["rules"] = base_rules(rnd) + (extra(rnd) if callable(extra) else [dict(x) for x in extra]); c["net"] = "cell"
        return c
    make.note, make.hard = note, hard
    return make


def control(seed):
    c = day("")(seed); c["rules"] = []; c["cf"].update(good24=1, in_good=1, site=1, life=0, quic=1); return c


control.note, control.hard = "ضابط: نفس السرعة والتأخير من غير أي حجب — كل الطرق لازم تنجح", False


def flap(p, a=0, b=0): return {"r": "udp_flap", "p": p, "from": a, "to": b}


SCENES = {
    "open": control,
    # ── أيام مسجّلة ──
    "normal": day("يوم عادي: Reality وHysteria2 وAmneziaWG بأسماء يوتيوب شغّالين، وجزء من Cloudflare"),
    "d1216": day("2026-12-16 مساءً: عنوان الخادم مقفول بالكامل (TCP وUDP) — Cloudflare الطريق الوحيد، ووقع أول 90 ثانية ورجع",
                 [{"r": "closed"}, {"r": "closed", "on": "cf", "from": 20, "to": 90}]),
    "d1220": day("2026-12-20 صباحاً: أول حزمة UDP بس من كل اتصال بتوصل للخادم، وTCP سليم", [{"r": "udp_first"}]),
    "d1221": day("2026-12-21: TCP للخادم محجوب، وUDP شغّال", [{"r": "tcp_up"}]),
    "flap": day("الصبح 05–10: UDP للخادم بيتقطّع (1–2 من 8 اتصالات)، وTCP سليم", [flap(.18)]),
    "cfdead": day("Cloudflare كله مقفول والخادم TCP مقفول — UDP بس (اتشاف في 2.75.1)", [{"r": "tcp_up"}, {"r": "closed", "on": "cf"}]),
    # ── أيام أصعب متوقفة على حاجتين مع بعض (من الأزواج المتوافقة في twin.tsv). ماتتظبطش عليها أي أداة ──
    "h.first+cf": day("أول حزمة UDP بس + TCP للخادم مقفول: Cloudflare بس، ومفتوح منه أقل", [{"r": "udp_first"}, {"r": "tcp_up"}],
                      cf=dict(good24=.1, in_good=.7, in_bad=.01, site=.3), hard=True),
    "h.443+name": day("منفذ 443 مقفول للخادم على TCP وUDP، والباقي بيتقري بالاسم", [{"r": "tcp_443"}, {"r": "udp_443"}, {"r": "closed", "on": "cf"}], hard=True),
    "h.big+tcp": day("حزم UDP الكبيرة بتترمي + TCP للخادم مقفول + Cloudflare مقفول", [{"r": "udp_big"}, {"r": "tcp_down"}, {"r": "closed", "on": "cf"}], hard=True),
    "h.flap+cf": day("UDP بيتقطّع + TCP للخادم مقفول + قليل من Cloudflare", [flap(.12), {"r": "tcp_up"}], cf=dict(good24=.06, in_good=.7, in_bad=.01, site=.2), hard=True),
    "h.yt": day("أسماء يوتيوب نفسها اتمنعت ناحية الخادم (TCP وUDP) — Cloudflare بس، وبيقفل بسرعة",
                [{"r": "family.L2", "names": YT}, {"r": "qblock.L1", "names": YT}], cf=dict(site=.4, life=240), hard=True),
    "h.quiet": day("افتراض: دفعات الفحص بتقفل Cloudflare دقيقتين (أكتر من 40 اتصال جديد في 10 ثواني) + الخادم مقفول", [{"r": "closed"}],
                   cf=dict(burst=40), hard=True),
}

# ═════════════════════════════ الواي فاي ═════════════════════════════
# مسجّل: كل المواقع بتفتح بس ساعات بتكون بطيئة جداً، والأسماء كلها بتعدّي للخادم. الباقي كله افتراض (أشكال بطء معروفة في خطوط البيوت):
# خنق بالاسم (فيديو)، UDP بيتقصّ (policing)، حد لكل اتصال TCP مع فقد، طريق دولي زحمة للخادم، عناوين Cloudflare بسرعات مختلفة، والخط نفسه مليان
WIFI = dict(link=dict(down=30, up=8, buf=400, jitter=2, loss=.0008, swing=.04, gap=0, idle=0), rtt=dict(server=72, cf=46, google=42, dns=12, web=80),
            nat_idle=120, nat_move=0, origin=24, out=9, cf_part=.4, cf=dict(good24=1, in_good=1, in_bad=1, site=1, life=0, quic=1))
KINDS = {"youtube": YT, "google": GOOGLE, "speed": ["speedtest.net", "payfort.com", "wa3i.net"]}


def home(note, make_paths, hard=False, **link):
    def make(seed):
        rnd = random.Random(seed * 104729 + 5); c = json.loads(json.dumps(WIFI)); c["cf"] = {**CF_DAY, **c["cf"]}
        c["link"]["down"] *= rnd.uniform(.7, 1.2); c["link"].update(link); c["rtt"]["server"] *= rnd.uniform(.9, 1.4)
        c["paths"] = make_paths(rnd); c["rules"] = []; c["net"] = "wifi"; return c
    make.note, make.hard = note, hard
    return make


def slow_names(rnd):   # نوع أسماء واحد أو اتنين مخنوقين، والباقي سرعة الخط كاملة. مين فيهم؟ حسب الـ seed
    ks = rnd.sample(list(KINDS), rnd.choice([1, 2, 2]))
    return [dict(on="server", names=sum((KINDS[k] for k in ks), []), mbps=rnd.uniform(.7, 2), buf=250)]


SCENES.update({
    "w.good": home("واي فاي سليم: مفيش حاجة تتكسب", lambda r: []),
    "w.name": home("الخادم مخنوق بالاسم: أسماء معيّنة 0.7–2 ميجا والباقي سرعة الخط (مين البطيء حسب الـ seed)", slow_names),
    "w.udp": home("UDP بيتقصّ عند 1–2 ميجا، وTCP سليم", lambda r: [dict(on="all", proto="udp", mbps=r.uniform(1, 2), cut=True, loss=.01)]),
    "w.tcp": home("كل اتصال TCP لوحده ليه حد ~1 ميجا مع فقد 1% (وقت الذروة)، وUDP سليم", lambda r: [dict(on="all", proto="tcp", flow=r.uniform(.7, 1.4), loss=.01, buf=150)]),
    "w.path": home("الطريق المباشر للخادم زحمة (1–2 ميجا، +60 ملي، فقد 1.5%)، وعناوين Cloudflare: جزء بطيء وجزء سريع",
                   lambda r: [dict(on="server", mbps=r.uniform(1, 2), extra=60, loss=.015), dict(on="cf", mbps=r.uniform(.8, 1.6), part=r.uniform(.4, .7), buf=200)]),
    "w.line": home("الخط كله بطيء (~2 ميجا): مفيش أي طريقة هتفرق، ومستكشف المسارات لازم يقول كده", lambda r: [], down=2.2, up=.8, buf=900),
    "w.busy": home("حد في البيت واخد أغلب الخط + طابور طويل", lambda r: [], busy=[{"from": 0, "to": 0, "mbps": 24}], buf=700),
    # مقفولين عن الظبط
    "h.w.port": home("UDP على 443 بيتقصّ بس، ومنافذ UDP التانية سريعة، وTCP بأسماء يوتيوب بطيء",
                     lambda r: [dict(on="all", proto="udp", port=[443], mbps=1.2, cut=True), dict(on="server", names=YT, proto="tcp", mbps=1)], hard=True),
    "h.w.later": home("كله سريع أول دقيقتين، وبعدها الخادم على TCP بيبطأ", lambda r: [{"on": "server", "proto": "tcp", "mbps": 1, "from": 120}], hard=True),
})


def blocked_wifi(seed):
    """شبكة كافيه/شركة: واي فاي، بس عنوان الخادم مقفول وجزء صغير من Cloudflare مفتوح ← لازم قسم الواي فاي يسلّم لمستكشف الحجب"""
    c = home("", lambda r: [])(seed); c["rules"] = base_rules(random.Random(seed)) + [{"r": "closed"}]; c["cf"].update(good24=.12, in_good=.7, in_bad=.01, site=.3); return c


blocked_wifi.note, blocked_wifi.hard = "واي فاي بيحجب الخادم فعلاً: قسم الواي فاي لازم يسلّم لمستكشف الحجب لوحده", False
SCENES["w.block"] = blocked_wifi


# ═════════════════════════════ تشغيل ═════════════════════════════
def sh(c, **k): return sp.run(c, shell=True, check=True, stdout=k.pop("stdout", -3), **k)


def clean_env(**more):
    e = {k: v for k, v in os.environ.items() if "proxy" not in k.lower() and k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "SSL_CERT_FILE")}
    return {**e, **more}


def key(*pats):
    """بصمة ملفات (اسم ووقت وحجم): كل نسخة بتتبني في مجلد لوحدها، فالبناء مايبوّظش تشغيلة شغّالة"""
    fs = sorted(f for p in pats for f in glob.glob(p, recursive=True) if os.path.isfile(f))
    return hashlib.sha1(repr([(f, os.path.getmtime(f), os.path.getsize(f)) for f in fs]).encode()).hexdigest()[:10]


def paths(o):
    """كل اللي بره الريبو: أماكن الأدوات (بتتغيّر بخيار أو متغيّر بيئة)"""
    team = o.team; s = os.path.dirname(team); name = os.path.basename(os.path.realpath(o.repo)); L = f"{team}/labout"
    sh_ = f"{L}/shadow-" + key(f"{SRC}/shadow/**/*.java"); app = o.app or f"{L}/app-{name}-" + key(f"{o.repo}/app/src/main/java/**/*.kt", f"{team}/stub/*.kt")
    return dict(team=team, lab=f"{L}/lab-" + key(f"{SRC}/*.go", f"{SRC}/go.mod"), app=app, shadow=sh_, kt=f"{L}/kt-{name}-" + key(f"{SRC}/Lab.kt", app + "/.ok", sh_ + "/.ok"),
                libs=sorted(glob.glob(f"{s}/kt/lib/*.jar")), xray=o.xray or f"{s}/twin/x/xray", hy=o.hysteria or f"{s}/hy/hy",
                awg=o.awg or native(o.repo, L, "awgsocks", "*.go", "go.*") or f"{s}/twin/awgsocks",
                snscan=o.snscan or native(o.repo, L, "snscan", "src/**/*.rs", "Cargo.*") or f"{s}/vf/snscan-old/target/release/snscan")


def native(repo, L, what, *pats):
    """مكان المحرّك المبني من native/ في نسخة الشغل نفسها (البصمة من المحتوى، فالنسخ اللي زي بعض بتشترك)"""
    d = os.path.abspath(f"{repo}/native/{what}"); fs = sorted(f for x in pats for f in glob.glob(f"{d}/{x}", recursive=True) if not f.endswith("_test.go"))
    return fs and f"{L}/{what}-" + hashlib.sha1(b"".join(os.path.relpath(f, d).encode() + open(f, "rb").read() for f in fs)).hexdigest()[:10]


def build(o):
    p = paths(o); gl = sorted(glob.glob("/opt/gradle*/lib"))[0]; std = f"{gl}/kotlin-stdlib-2.0.21.jar"; cp = ":".join([*p["libs"], std]); os.makedirs(f"{p['team']}/labout", exist_ok=True)
    kc = ":".join(f"{gl}/{x}" for x in ("kotlin-compiler-embeddable-2.0.21.jar kotlin-stdlib-2.0.21.jar kotlin-script-runtime-2.0.21.jar kotlin-reflect-2.0.21.jar "
                                        "kotlin-daemon-embeddable-2.0.21.jar trove4j-1.0.20200330.jar annotations-24.0.1.jar kotlinx-coroutines-core-jvm-1.6.4.jar").split())

    def step(out, make):
        """make(مجلد مؤقت) وبعدين rename مرة واحدة، فتشغيلتين مع بعض مايلخبطوش بعض"""
        if os.path.exists(out): return
        tmp = f"{out}.{os.getpid()}"; r = make(tmp)
        if r.returncode: shutil.rmtree(tmp, ignore_errors=True); raise SystemExit((r.stdout or "")[-3000:] + (r.stderr or "")[-3000:])
        if os.path.isdir(tmp): open(tmp + "/.ok", "w").close()
        try: os.rename(tmp, out)
        except OSError: shutil.rmtree(tmp, ignore_errors=True)
    cap = dict(capture_output=True, text=True)
    step(p["lab"], lambda t: sp.run(["go", "build", "-o", t, "."], cwd=SRC, **cap))
    step(p["shadow"], lambda t: sp.run(["javac", "-nowarn", "-g:none", "-cp", cp, "-d", t, *glob.glob(f"{SRC}/shadow/**/*.java", recursive=True)], env=clean_env(), **cap))

    def app(t):
        r = sp.run([f"{p['team']}/build.sh", "main"], env=clean_env(REPO=os.path.abspath(o.repo), OUT=t + "b"), **cap)
        if not r.returncode: os.rename(t + "b/m", t)
        shutil.rmtree(t + "b", ignore_errors=True); return r
    def snscan(t):
        r = sp.run([shutil.which("cargo") or "/root/.cargo/bin/cargo", "build", "--release", "--locked", "--target-dir", f"{p['team']}/labout/cargo"], cwd=f"{o.repo}/native/snscan", **cap)
        if not r.returncode: shutil.copy(f"{p['team']}/labout/cargo/release/snscan", t)
        return r
    if "/snscan-" in p["snscan"] and not o.snscan: step(p["snscan"], snscan)
    if "/awgsocks-" in p["awg"] and not o.awg: step(p["awg"], lambda t: sp.run(["go", "build", "-trimpath", "-o", t, "."], cwd=f"{o.repo}/native/awgsocks", env={**os.environ, "CGO_ENABLED": "0"}, **cap))
    step(p["app"], app); p["kt"] = paths(o)["kt"]
    step(p["kt"], lambda t: sp.run(["java", "-Xmx1500m", "-cp", kc, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-nowarn", "-no-stdlib", "-no-reflect", "-jvm-target", "17",
                                    "-cp", ":".join([p["shadow"], p["app"], cp]), "-d", t, SRC + "/Lab.kt"], env=clean_env(), **cap))
    return p


def x25519():
    r = sp.run("openssl genpkey -algorithm X25519 -outform DER | tee /dev/stderr | openssl pkey -inform DER -pubout -outform DER", shell=True, capture_output=True)
    return r.stderr[-32:], r.stdout[-32:]


def server_files(p, T):
    """خادم زي بتاع سكربتات server/: Reality ورا موزّع أسماء، Hysteria2، AmneziaWG، وVLESS/Trojan/XHTTP ورا Cloudflare. كله بأسرار جديدة"""
    ks = [x.split(": ")[1].strip() for x in sp.run([p["xray"], "x25519"], capture_output=True, text=True).stdout.splitlines()[:2]]
    uid, tj, hp, sid = str(uuid.uuid4()), secrets.token_urlsafe(16), secrets.token_urlsafe(18), secrets.token_hex(8)
    pv, pt, px = ("/" + secrets.token_hex(5) for _ in range(3))
    sh(f"openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -keyout {T}/k -out {T}/c -days 2 -subj /CN=www.youtube.com 2>/dev/null; openssl x509 -in {T}/c -outform der -out {T}/d")
    pin = hashlib.sha256(open(f"{T}/d", "rb").read()).hexdigest()
    names = [f"{a}" for a in ("yt3.ggpht.com i.ytimg.com www.youtube.com m.youtube.com youtubei.googleapis.com yt4.ggpht.com s.ytimg.com www.google.com www.gstatic.com "
                              "fonts.gstatic.com fonts.googleapis.com play.googleapis.com android.clients.google.com").split()] + OTHER_REAL
    ws = lambda port, proto, cl, path: {"listen": "127.0.0.1", "port": port, "protocol": proto, "settings": cl, "streamSettings": {"network": "ws", "wsSettings": {"path": path}}}
    json.dump({"log": {"loglevel": "warning"}, "dns": {"servers": ["localhost"], "queryStrategy": "UseIPv4"}, "inbounds": [
        {"listen": "127.0.0.1", "port": 10443, "protocol": "vless", "settings": {"clients": [{"id": uid, "flow": "xtls-rprx-vision"}], "decryption": "none"},
         "streamSettings": {"network": "tcp", "security": "reality", "realitySettings": {"dest": "198.18.40.10:443", "serverNames": names, "privateKey": ks[0], "shortIds": [sid]}}},
        ws(10001, "vless", {"clients": [{"id": uid}], "decryption": "none"}, pv), ws(10002, "trojan", {"clients": [{"password": tj}]}, pt),
        {"listen": "127.0.0.1", "port": 10003, "protocol": "vless", "settings": {"clients": [{"id": uid}], "decryption": "none"},
         "streamSettings": {"network": "xhttp", "xhttpSettings": {"path": px, "mode": "auto"}}}],
        "outbounds": [{"protocol": "freedom", "settings": {"domainStrategy": "UseIPv4", "finalRules": [{"action": "allow"}]}}]}, open(f"{T}/xs.json", "w"))
    open(f"{T}/hy.yaml", "w").write(f"listen: :4443\ntls:\n  cert: {T}/c\n  key: {T}/k\nauth:\n  type: password\n  password: {hp}\nquic:\n  maxIdleTimeout: 120s\n"
                                    "masquerade:\n  type: proxy\n  proxy:\n    url: https://www.youtube.com\n    rewriteHost: true\n")
    (sk, spub), (ck, cpub) = x25519(), x25519(); e = lambda x: base64.b64encode(x).decode(); r = secrets.SystemRandom(); psk = secrets.token_bytes(32)
    s1 = r.randint(15, 150); s2 = r.choice([x for x in range(15, 151) if x != s1 + 56]); h = r.sample(range(5, 2 ** 31 - 1), 4)
    ob = dict(jc=r.randint(3, 6), jmin=40, jmax=r.randint(70, 120), s1=s1, s2=s2, h1=h[0], h2=h[1], h3=h[2], h4=h[3])
    open(f"{T}/aw.uapi", "w").write(f"private_key={sk.hex()}\nlisten_port=51443\n" + "".join(f"{k}={v}\n" for k, v in ob.items()) +
                                    f"public_key={cpub.hex()}\npreshared_key={psk.hex()}\nallowed_ip=10.66.66.2/32\n")
    conf = (f"[Interface]\nPrivateKey = {e(ck)}\nAddress = 10.66.66.2/32\nDNS = 1.1.1.1, 8.8.8.8\nMTU = 1280\n" + "".join(f"{k.capitalize()} = {v}\n" for k, v in ob.items()) +
            "I1 = %I1%\n" + f"[Peer]\nPublicKey = {e(spub)}\nPresharedKey = {e(psk)}\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = {SERVER}:51443\nPersistentKeepalive = 25\n")
    card = {"v": 1, "name": "lab", "domain": DOMAIN, "ip": SERVER, "vless": {"secret": uid, "path": pv}, "trojan": {"secret": tj, "path": pt}, "xhttp": {"uuid": uid, "path": px},
            "reality": {"uuid": uid, "pbk": ks[1], "sid": sid, "sni": "yt3.ggpht.com", "port": 443}}
    return dict(card=card, ip=SERVER, hyPw=hp, hyPin=pin, hyHop="20000-40000", awg=conf), {pv: "127.0.0.1:10001", pt: "127.0.0.1:10002", px: "127.0.0.1:10003"}, names


def ask(sock, path, body=None):
    c = http.client.HTTPConnection("lab", timeout=10); c.sock = socket.socket(socket.AF_UNIX); c.sock.settimeout(10); c.sock.connect(sock)
    c.request("POST" if body else "GET", path, body); return c.getresponse().read()


class World:
    """الشبكة والخادم والإنترنت. with World(p, scene, T) as w: w.phone(أمر)…"""

    def __init__(self, p, scene, T, seed, tag=None):
        self.p, self.c, self.T, self.seed, self.procs = p, scene, T, seed, []
        self.n = tag or "lab%d" % os.getpid(); self.a, self.b = self.n + "p", self.n + "w"

    def spawn(self, ns, *cmd, log="log", env=None, wait=False):
        # أولوية أعلى: الجهاز عليه شغل تاني، وتأخير المعالج مايتحسبش على الشبكة ولا على الموبايل (والعدّاد late5 بيقول لو حصل)
        cmd = ["nice", "-n", "-15" if ns is None else "-5", *(["ip", "netns", "exec", ns] if ns else []), *cmd]
        f = open(f"{self.T}/{log}", "a"); q = sp.Popen(cmd, stdout=sp.PIPE if wait else f, stderr=f, env=env or clean_env(), text=True)
        self.procs.append(q)
        if wait and q.stdout.readline().strip() != "ready": raise SystemExit(f"{cmd[:2]} ماقامش:\n" + open(f"{self.T}/{log}").read()[-2000:])
        return q

    def __enter__(self):
        a, b, T, c = self.a, self.b, self.T, self.c
        try:
            for ns, dns in (a, CARRIER_DNS), (b, "1.1.1.1"):
                sh(f"ip netns add {ns}; mkdir -p /etc/netns/{ns}; echo 'nameserver {dns}\noptions timeout:3 attempts:2' > /etc/netns/{ns}/resolv.conf; ip -n {ns} link set lo up")
            for ns, dev in (a, "rmnet0"), (b, "wan0"): sh(f"ip netns exec {ns} ip tuntap add {dev} mode tun")
            sh(f"ip -n {a} addr add {PHONE}/32 dev rmnet0; ip -n {a} link set rmnet0 mtu 1460 txqueuelen 20000 up; ip -n {a} route add default dev rmnet0")
            sh(f"ip netns exec {a} sysctl -qw net.ipv4.ping_group_range='0 2147483647' 2>/dev/null || true")
            sh(f"ip -n {b} addr add {SERVER}/32 dev lo; ip -n {b} link set wan0 mtu 1460 txqueuelen 20000 up; ip -n {b} route add {NAT} dev wan0 src {SERVER}")
            # الإنترنت كله عناوين محلية (AnyIP)، ومصدر أي اتصال من الخادم هو عنوان الخادم
            for r in [*CF, "198.18.0.0/15", *(x + "/32" for x in PUBLIC_DNS)]: sh(f"ip -n {b} route add local {r} dev lo src {SERVER}")
            sh(f"ip netns exec {b} sysctl -qw net.ipv4.ip_forward=1 net.ipv4.conf.all.rp_filter=0 net.ipv4.conf.wan0.rp_filter=0 net.core.rmem_max=7500000 net.core.wmem_max=7500000 2>/dev/null || true")
            self.server, wpaths, names = server_files(self.p, T)
            cf = {**CF_DAY, **c["cf"]} if "cf" in c else {**CF_DAY, "good24": 1, "in_good": 1, "life": 0, "quic": 1}
            json.dump(dict(cf=cf, served=f"{T}/served.jsonl", domain=DOMAIN, server=SERVER, ranges=CF, hosts=FIXED, cf_hosts=CF_HOSTS, cf_part=c.get("cf_part", .4), paths=wpaths, mux=names, reality="127.0.0.1:10443",
                           origin=c["origin"], out=c["out"], seed=self.seed, ca=f"{T}/ca.pem"), open(f"{T}/world.json", "w"))
            self.sock = f"{T}/s"
            net = {k: v for k, v in c.items() if k in ("link", "rtt", "cf", "rules", "paths", "nat_idle", "nat_move")}
            net.update(seed=self.seed, phone_ns=a, world_ns=b, phone_ip=PHONE, server=[SERVER], nat=NAT, log=f"{T}/net.jsonl", sock=self.sock,
                       # نفس تحويلات الخادم: UDP ‏443/53/80/8080 ومدى التنقّل ← Hysteria2، ومنافذ TCP البديلة ← 443
                       redir=[[17, a, b, 4443] for a, b in ((443, 443), (53, 53), (80, 80), (8080, 8080), (20000, 40000))] +
                       [[6, x, x, 443] for x in (2053, 2083, 2087, 2096, 5228, 5223, 993, 995, 465, 587, 8883)],
                       zones={"198.18.40.0/23": "google", CARRIER_DNS + "/32": "dns", **{x + "/32": "dns" for x in PUBLIC_DNS}})
            net["cf"] = cf
            json.dump(net, open(f"{T}/net.json", "w"))
            self.spawn(b, self.p["lab"], "world", f"{T}/world.json", wait=True)
            self.ca = dict(SSL_CERT_FILE=f"{T}/ca.pem")
            self.spawn(b, self.p["lab"], "awg", f"{T}/aw.uapi", wait=True); sh(f"ip -n {b} addr add 10.66.66.1/24 dev awg0; ip -n {b} link set awg0 up")
            self.spawn(b, self.p["xray"], "run", "-c", f"{T}/xs.json", log="xray.log", env=clean_env(**self.ca))
            self.spawn(b, self.p["hy"], "server", "-c", f"{T}/hy.yaml", log="hy.log", env=clean_env(**self.ca, HYSTERIA_DISABLE_UPDATE_CHECK="1"))
            time.sleep(1); self.spawn(None, self.p["lab"], "net", f"{T}/net.json", wait=True)
            return self
        except BaseException: self.__exit__(); raise

    def end(self): return json.loads(ask(self.sock, "/end"))

    def __exit__(self, *x):
        for q in self.procs: q.kill()
        for ns in self.a, self.b:
            for pid in sp.run(["ip", "netns", "pids", ns], capture_output=True, text=True).stdout.split():
                try: os.kill(int(pid), 9)
                except OSError: pass
            sp.run(["ip", "netns", "del", ns], stderr=-3); shutil.rmtree(f"/etc/netns/{ns}", ignore_errors=True)
        for q in self.procs: q.wait()


def i1(p, sni="www.youtube.com"):
    """حزمة I1 من كود التطبيق نفسه (QuicInitial)"""
    return sp.run(["java", "-cp", ":".join([p["kt"], p["app"], p["shadow"], *p["libs"], glob.glob("/opt/gradle*/lib/kotlin-stdlib-2.0.21.jar")[0]]), "lab.I1", sni],
                  capture_output=True, text=True, env=clean_env(), check=True).stdout.strip()


def java(p, w, T, scene, extra):
    std = glob.glob("/opt/gradle*/lib/kotlin-stdlib-2.0.21.jar")[0]
    sp.run(["keytool", "-importcert", "-noprompt", "-alias", "lab", "-file", f"{T}/ca.pem", "-keystore", f"{T}/ts", "-storetype", "PKCS12", "-storepass", "labpass"],
           check=True, env=clean_env(), stdout=-3, stderr=-3)
    return ["java", "-Xmx420m", "-Xss512k", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Djava.net.preferIPv4Stack=true",
            "-Dnetworkaddress.cache.ttl=60", f"-Dlab.net={scene['net']}", f"-Dlab.assets={T}/assets:{extra['repo']}/app/src/main/assets",
            f"-Djavax.net.ssl.trustStore={T}/ts", "-Djavax.net.ssl.trustStorePassword=labpass", "-cp", ":".join([p["shadow"], p["kt"], p["app"], *p["libs"], std]), "lab.LabKt", f"{T}/phone.json"]


TRUTH_HOSTS = ["www.payfort.com", "www.speedtest.net", "nagwa.com", "www.masrawy.com", "104.16.0.1", "172.67.0.1"]


def eg_hosts(T):   # «القاعدة المصرية» بتتبني في CI بس — هنا أسماء مزيّفة بنفس الشكل
    os.makedirs(f"{T}/assets", exist_ok=True)
    json.dump({"built": "lab", "cats": ["حكومة", "بنوك", "أخبار"], "h": [[f"www.site{i}.lab-eg.com", i % 3, i % 5 == 0] for i in range(900)]}, open(f"{T}/assets/eg_hosts.json", "w"))


def run(o):
    p = build(o); scene = SCENES[o.scene](o.seed); out = os.path.abspath(o.out); os.makedirs(out, exist_ok=True)
    name = f"{o.tag or os.path.basename(os.path.realpath(o.repo))}.{o.scene}.{o.seed}"; T = tempfile.mkdtemp(prefix="vodalab"); os.chmod(T, 0o755); t0 = time.time()
    try:
        eg_hosts(T); os.makedirs(f"{T}/native")
        # libxray.so وlibsnscan.so = المعمل نفسه: بيضيف شهادة الجهة المزيّفة وبعدين exec للحقيقي (الاتنين جواهم/عندهم قايمة شهادات تانية)
        for k, v in ("xray", p["lab"]), ("awg", p["awg"]), ("snscan", p["lab"]): os.symlink(os.path.realpath(v), f"{T}/native/lib{k}.so")
        with World(p, scene, T, o.seed) as w:
            w.server["awg"] = w.server["awg"].replace("%I1%", i1(p))
            os.makedirs(f"{T}/phone")
            if o.state: shutil.copytree(o.state, f"{T}/phone", dirs_exist_ok=True)      # موبايل فيه ذاكرة من استكشاف قبل كده
            json.dump(dict(dir=f"{T}/phone", native=f"{T}/native", events=f"{T}/ev.jsonl", server=w.server, limit=o.limit, hold=o.hold, entry=o.entry, speed=o.speed or scene["net"] == "wifi",
                           **({"truth": TRUTH_HOSTS} if o.truth else {})), open(f"{T}/phone.json", "w"))
            q = w.spawn(w.a, *java(p, w, T, scene, dict(repo=os.path.abspath(o.repo))), log="jvm.log", env=clean_env(**w.ca, HOME=T, TMPDIR=T, LAB_XRAY=os.path.realpath(p["xray"]), LAB_SNSCAN=os.path.realpath(p["snscan"])))
            end = time.time() + o.limit + 60 + 4 * (o.hold + 90)
            while q.poll() is None and time.time() < end: time.sleep(.3)
            st = w.end()
        if o.truth:
            v = {e["label"]: e["mbps"] for e in map(json.loads, open(f"{T}/ev.jsonl")) if e["e"] == "speed"}
            json.dump(v, open(f"{out}/truth.{o.scene}.{o.seed}.txt", "w"), ensure_ascii=False); print(f"الحقيقة {o.scene}#{o.seed}: " + " · ".join(f"{k} {x}" for k, x in v.items())); return
        if os.path.exists(f"{T}/served.jsonl"): open(f"{T}/net.jsonl", "a").write(open(f"{T}/served.jsonl").read())
        res = summary(o, scene, T, st, time.time() - t0)
        for f, g in ("ev.jsonl", "ev.jsonl"), ("net.jsonl", "net.jsonl"), ("phone/files/tunnel.log", "log"), ("jvm.log", "jvm.log"), ("net.json", "net.json"):
            if os.path.exists(f"{T}/{f}"): shutil.copy(f"{T}/{f}", f"{out}/{name}.{g}")
        if o.keep: shutil.rmtree(f"{out}/{name}.state", ignore_errors=True); shutil.copytree(f"{T}/phone", f"{out}/{name}.state")
        json.dump(res, open(f"{out}/{name}.json", "w"), ensure_ascii=False, indent=1); print(line(res))
    finally: shutil.rmtree(T, ignore_errors=True)


# ═════════════════════════════ المقياس ═════════════════════════════
def fam(p):
    """نوع الطريقة: direct (Reality على TCP) · udp (Hysteria2/AmneziaWG) · cf (ورا Cloudflare)"""
    k = p.get("protocol", "")
    return "udp" if k in ("HYSTERIA2", "AMNEZIAWG") else "direct" if str(p.get("vSecurity", "")).lower() == "reality" else "cf"


def fam_of(text):
    """نفس النوع من اسم الطريقة اللي مستكشف المسارات بيعلنه في found"""
    return "udp" if text.startswith(("Hysteria", "AmneziaWG")) else "direct" if "Reality" in text else "cf"


def rows(f): return [json.loads(x) for x in open(f)] if os.path.exists(f) else []


def measure(ev, nev):
    """المقاييس اللي معناها واحد للقديم والجديد (الوقت من بداية الاستكشاف بالثانية):
    t1      أول رد HTTPS كامل طلبه الخادم من جوه النفق — من سجل «الإنترنت» في المعمل، مش من كلام التطبيق
    connect أول طريقة التطبيق حفظها «تعمل الآن» (أول لحظة زرار الاتصال يلاقي حاجة يتصل بيها)
    t2      أول طريقة عدّت تأكيد التسعين ثانية (found) · t3 تلات أنواع مؤكدة
    mb1/mb2 ميجا على السلك لحد t1 وt2"""
    r2 = lambda x: None if x is None else round(x, 1); of = lambda e: [x for x in ev if x["e"] == e]
    u0 = next((x.get("u") for x in of("start")), None); served = [x["u"] - u0 for x in nev if x["e"] == "served" and x["tls"] and x["u"] >= u0] if u0 else []
    live, found = of("live"), of("found")
    ok = [x["t"] for x in ev if x["e"] == "try" and x["ok"] and x["stage"] in (0, 3)] + [x["t"] for x in live[:1]]
    t1 = min(served, default=None) if u0 else min(ok, default=None)     # تسجيلات قبل السجل ده: أول نجاح مرحلة 3 (= رد كامل برضه) من التطبيق
    fams = {}
    for x in found: fams.setdefault(fam_of(x["x"]), x["t"])
    sums = [(x["u"] - u0, x["b"]) for x in nev if x["e"] == "sum"] if u0 else []; fl = [x for x in nev if x["e"] == "flow"]; o0 = min((x["t"] for x in fl), default=0)

    def mb(t):
        if t is None: return None
        if sums: return round(max([b for u, b in sums if u <= t + 1] or [0]) / 1e6, 2)
        return round(sum(sum(x["bytes"]) * min(1, max(0, (t + o0 - x["t"]) / max(.05, x["end"] - x["t"]))) for x in fl) / 1e6, 2)   # من مدة كل اتصال (تقريبي)
    t2 = found[0]["t"] if found else None; con = live[0]["t"] if live else None
    return dict(t1=r2(t1), t1_by="شبكة" if u0 else "تطبيق", connect=r2(con), t2=r2(t2), t3=r2(max(fams.values())) if len(fams) == 3 else None, confirmed_fams={k: r2(v) for k, v in fams.items()},
                confirmed_n=max([x["n"] for x in found] + [0]), mb1=mb(t1), mb2=mb(t2))


def summary(o, scene, T, st, wall):
    ev, nev = rows(f"{T}/ev.jsonl"), rows(f"{T}/net.jsonl")
    live, holds = [e for e in ev if e["e"] == "live"], {e["sig"]: e for e in ev if e["e"] == "hold"}
    ok3 = [e for e in ev if e["e"] == "try" and e["ok"] and e["stage"] in (0, 3)]; end = next((e for e in ev if e["e"] == "end"), {})
    by = {k: sum(v) for k, v in st["bytes"].items()}
    sp_ = {e["sig"]: e["mbps"] for e in ev if e["e"] == "speed"}; first = next((sp_[e["sig"]] for e in live if e["sig"] in sp_), None)
    return dict(scene=o.scene, seed=o.seed, tag=o.tag or os.path.basename(os.path.realpath(o.repo)), **measure(ev, nev), first_by=ok3[0]["label"] if ok3 else None,
                ways=len({e["sig"] for e in live}), labels=[e["label"] for e in live], held=sum(1 for e in holds.values() if e["ok"]), checked=len(holds), dead=[k for k, e in holds.items() if not e["ok"]],
                speed_connect=sp_.get("connect", first), speed_first=first, speed_best=max(sp_.values(), default=None), speeds=sp_,
                end=end.get("t"), why_end=end.get("wait") or ("error: " + str(end.get("error")) if end.get("error") else "limit" if end.get("running") else "done"), tried=end.get("tried"),
                app_mb=round((end.get("bytes") or 0) / 1e6, 2), wire_mb=round(sum(by.values()) / 1e6, 2), hunt_mb=hunt_mb(ev, nev, end), wire={k: round(v / 1e6, 2) for k, v in sorted(by.items())},
                flows=st["flows"], cf_ips=st["cf_ips"], cf_locks=len(st.get("cf_closed") or []), late5=st["late5"], late_max=round(st["late_max_ms"], 1), pkts=st["pkts"], wall=round(wall))


def hunt_mb(ev, nev, end):
    """النتيجة نفسها بس، من غير قياس السرعة والثبات اللي المعمل بيعمله بعدها"""
    u0 = next((x.get("u") for x in ev if x["e"] == "start"), None); t = end.get("t") or 1e9; fl = [x for x in nev if x["e"] == "flow"]
    if u0: return round(max([x["b"] for x in nev if x["e"] == "sum" and x["u"] - u0 <= t + 1] or [0]) / 1e6, 2)
    o0 = min((x["t"] for x in fl), default=0); return round(sum(sum(x["bytes"]) for x in fl if x["t"] <= t + o0) / 1e6, 2)


def redo(o):
    """يعيد حساب المقاييس من الملفات المحفوظة من غير إعادة تشغيل"""
    for d in o.dirs:
        for f in glob.glob(d + "/*.ev.jsonl"):
            f = f[:-9]
            if os.path.exists(f + ".json"):
                r = json.load(open(f + ".json")); ev, nev = rows(f + ".ev.jsonl"), rows(f + ".net.jsonl"); end = next((e for e in ev if e["e"] == "end"), {})
                r.update(measure(ev, nev), hunt_mb=hunt_mb(ev, nev, end)); json.dump(r, open(f + ".json", "w"), ensure_ascii=False, indent=1)


def line(r):
    f = lambda x: "—" if x is None else f"{x:.0f}ث"
    return (f"{r['tag']} · {r['scene']}#{r['seed']}: أول رد حقيقي {f(r['t1'])} ({r['mb1']} ميجا) · ينفع يتصل {f(r['connect'])} · مؤكدة {f(r['t2'])} ({r['mb2']} ميجا) · 3 أنواع {f(r['t3'])} {r['confirmed_fams']} · "
            f"مؤكد {r['confirmed_n']} · ثبت {r['held']} من {r['checked']} · {'سرعة أول طريقة %s وأحسن اللي لقاه %s ميجابت · ' % (r['speed_first'], r['speed_best']) if r['speed_best'] else ''}"
            f"النتيجة {r['hunt_mb']} ميجا (التطبيق قال {r['app_mb']}) · جرّب {r['tried']} · خلص {f(r['end'])} ({r['why_end']}) · تأخير المعالج>5ملي {100 * r['late5'] / max(1, r['pkts']):.1f}%")


def table(o):
    rs = [r for d in o.dirs for f in (glob.glob(d + "/*.json") if os.path.isdir(d) else [d]) if not f.endswith("net.json") for r in [json.load(open(f))] if "t1" in r]
    tr = {}   # الحقيقة: truth.<يوم>.<seed>.txt — أسرع طريقة ممكنة على اليوم ده
    for d in o.dirs:
        for f in glob.glob(d + "/truth.*.txt") if os.path.isdir(d) else []:
            _, sc, *mid, seed, _ = os.path.basename(f).split("."); tr[".".join([sc, *mid]), int(seed)] = max(json.load(open(f)).values())
    g = lambda x: "✗" if x is None else f"{x:.1f}" if x < 10 else f"{x:.0f}"
    print("كل خانة: رقم لكل seed بالترتيب. ✗ = ماحصلش لحد آخر الاستكشاف. ميجا = على السلك فعلاً.\n")
    print("| اليوم | مين | seeds | أول رد حقيقي (ث) | ينفع يتصل (ث) | مؤكدة 90ث (ث) | 3 أنواع (ث) | مؤكد | نجاح كاذب | ميجا: أول رد / مؤكدة / النتيجة | خلص (ث) | ميجابت: اللي هيتصل بيها ← أحسن اللي لقاها ← أحسن ممكن | تأخير المعالج % |\n|" + "---|" * 13)
    for sc in SCENES:
        for tag in sorted({r["tag"] for r in rs}):
            v = sorted((r for r in rs if r["scene"] == sc and r["tag"] == tag), key=lambda r: r["seed"])
            if not v: continue
            col = lambda k: " ، ".join(g(r[k]) for r in v)
            print(f"| {sc} | {tag} | {' ، '.join(str(r['seed']) for r in v)} | {col('t1')} | {col('connect')} | {col('t2')} | {col('t3')} | {' ، '.join(str(r['confirmed_n']) for r in v)} | "
                  f"{sum(len(r['dead']) for r in v)} من {sum(r['checked'] for r in v)} | {' ، '.join('/'.join(g(r[k]) for k in ('mb1', 'mb2', 'hunt_mb')) for r in v)} | {col('end')} | "
                  + (" ، ".join(f"{g(r.get('speed_connect', r['speed_first']))} ← {g(r['speed_best'])} ← {g(tr[sc, r['seed']]) if (sc, r['seed']) in tr else '؟'}" for r in v) if ("w." in sc) else "") + f" | {' ، '.join('%.1f' % (100 * r['late5'] / max(1, r['pkts'])) for r in v)} |")


def main():
    ap = argparse.ArgumentParser(); s = ap.add_subparsers(dest="cmd", required=True)
    team = os.environ.get("LAB_TEAM") or next((d for d in (os.path.abspath(HERE + "/../../../.."),) if os.path.exists(d + "/build.sh")), "")
    for c in "build", "run":
        x = s.add_parser(c); x.add_argument("--repo", required=True); x.add_argument("--team", default=team)
        for k in "xray", "hysteria", "awg", "snscan", "app": x.add_argument("--" + k, default="")
        if c == "run":
            x.add_argument("--scene", default="normal", choices=SCENES); x.add_argument("--seed", type=int, default=1); x.add_argument("--out", default=f"{team}/labout/runs")
            x.add_argument("--limit", type=float, default=900); x.add_argument("--hold", type=int, default=0); x.add_argument("--entry", default=""); x.add_argument("--tag", default="")
            x.add_argument("--speed", action="store_true", help="قيس سرعة الطرق بعد الاستكشاف (تلقائي في الواي فاي)")
            x.add_argument("--truth", action="store_true", help="من غير استكشاف: سرعة كل طريقة ممكنة على اليوم ده"); x.add_argument("--state", default="", help="مجلد .state من تشغيلة قبل كده"); x.add_argument("--keep", action="store_true", help="احفظ حالة الموبايل بعد الاستكشاف")
    s.add_parser("scenes"); [s.add_parser(c).add_argument("dirs", nargs="+") for c in ("table", "redo")]; o = ap.parse_args()
    signal.signal(signal.SIGTERM, lambda *a: sys.exit(1))
    if o.cmd == "scenes": [print(f"{k:14}{'(مقفول عن الظبط) ' if f.hard else ''}{f.note}") for k, f in SCENES.items()]
    else: dict(build=build, run=run, table=table, redo=redo)[o.cmd](o)


if __name__ == "__main__": main()
