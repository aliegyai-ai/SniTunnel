#!/usr/bin/env python3
"""
2.90 (طلب علي): «قاعدة عناوين مصرية عملاقة» لمستكشف المسارات — بتتبني في CI (عنده إنترنت كامل)، مش على الموبايل.

المصادر:
  1) قوايم بإيدينا (اتصالات، بنوك، حكومة، جامعات، أخبار، تسوق) — الأولوية الأعلى.
  2) سجلات الشهادات العامة: كل الأسماء تحت gov.eg وedu.eg وcom.eg وorg.eg وnet.eg و… وتحت .eg مباشرة.
     crt.sh بقاعدة بياناته المفتوحة (psql — أثبت بكتير من صفحة الـ JSON اللي بتقع بـ 502 مع النتايج الكبيرة)،
     وبعدين صفحة الـ JSON، وCertSpotter وAnubis وRapidDNS وHackerTarget كمصادر احتياطية.
  3) Tranco وUmbrella وMajestic (أشهر مليون موقع): المواقع اللي بتخلص بـ .eg، بترتيب شهرتها.
  4) 2.90.2: Common Crawl (خريطة روابط الويب — ملف ترتيب الدومينات، ~90 مليون دومين مترتبين بأهميتهم): كل دومين
     مصري ظهر في الويب (com.eg وx.eg المباشرة وغيرهم) — ده اللي بيكبّر com.eg (استعلامها في crt.sh بيقع بـ statement timeout).
  5) 2.91 (علي اختار «2»): CrUX مصر — أشهر حوالي 200 ألف موقع بيفتحها المصريين فعلاً من Chrome (أي امتداد، مش .eg بس)،
     من zakird/crux-top-lists (نسخة شهرية من بيانات Chrome UX Report الرسمية، مترتبة بشرايح: أول 1000، 5000، 10 آلاف،
     50 ألف، 100 ألف، 500 ألف — جوه الشريحة عشوائي). مواقع الكبار بتتشال. الأسماء بتتخلط بالتناوب مع الأنواع التانية
     (عشان كل جولة لمستكشف المسارات يبقى فيها تنويع).
2.90 (أول بناء): crt.sh وقع (502) فطلعت 1026 اسم بس — من هنا: مصادر احتياطية + «good» في GITHUB_OUTPUT
(القاعدة بتتحفظ في الكاش الشهري بس لو كبيرة كفاية، وإلا البناء الجاي بيحاول تاني).
بعدين: كل اسم بيتسأل عنه DNS — اللي مابيردّش بيتشال، واللي عنوانه في نطاقات Cloudflare بيتعلّم (cf=1).
الترتيب في الملف = ترتيب مستكشف المسارات (الأهم الأول، وCloudflare الأول جوه كل نوع).

الناتج: app/src/main/assets/eg_hosts.json.gz
  {"v":1,"built":"YYYY-MM-DD","sources":{...},"cats":[...],"h":[["name",catIndex,cf],...]}
لو مصدر فشل بيكمّل من غيره. لو كله فشل، بيكتب القوايم اليدوية بس.
"""
import concurrent.futures as cf_pool
import gzip
import io
import ipaddress
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
import urllib.request
import zipfile
from datetime import date

OUT = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/eg_hosts.json.gz"
MAX_TOTAL = 60000
GOOD_MIN = 15000        # أقل من كده = مصدر كبير وقع (CrUX مثلاً) ← ماتتحفظش في الكاش (البناء الجاي يحاول تاني)
MAX_DNS = 100000        # حد الأسماء اللي بتتسأل DNS (بالأولوية)
PER_DOMAIN = 8          # أسماء فرعية بالكتير لكل دومين مسجّل (تنويع)
UA = {"User-Agent": "SniTunnel-eg-hosts/1.0 (+https://github.com/aliegyai-ai/SniTunnel)"}

CURATED = {
    "telecom": """vodafone.com.eg web.vodafone.com.eg www.vodafone.com.eg orange.eg www.orange.eg etisalat.eg www.etisalat.eg
        te.eg www.te.eg my.te.eg we.com.eg ntra.gov.eg www.ntra.gov.eg mcit.gov.eg itida.gov.eg tedata.net link.net noor.net""",
    "bank": """nbe.com.eg www.nbe.com.eg banquemisr.com www.banquemisr.com cibeg.com www.cibeg.com alexbank.com qnbalahli.com
        aaib.com hsbc.com.eg banqueducaire.com faisalbank.com.eg adib.eg ca-egypt.com emiratesnbd.com.eg cbe.org.eg www.cbe.org.eg
        fawry.com www.fawry.com myfawry.com instapay.eg www.instapay.eg ipn.eg valu.com.eg paymob.com aman.eg egx.com.eg
        efghermes.com mcdr.com.eg""",
    "gov": """egypt.gov.eg digital.gov.eg www.digital.gov.eg cabinet.gov.eg presidency.eg www.presidency.eg m.presidency.eg
        sis.gov.eg mof.gov.eg eta.gov.eg incometax.gov.eg moe.gov.eg mhe.gov.eg mohp.gov.eg moi.gov.eg mfa.gov.eg capmas.gov.eg
        mped.gov.eg suezcanal.gov.eg enr.gov.eg egyptpost.org egypt.travel elections.eg""",
    "edu": """cu.edu.eg alexu.edu.eg asu.edu.eg aucegypt.edu guc.edu.eg bu.edu.eg mans.edu.eg zu.edu.eg tanta.edu.eg aun.edu.eg
        helwan.edu.eg sohag-univ.edu.eg kfs.edu.eg menofia.edu.eg bsu.edu.eg minia.edu.eg svu.edu.eg suez.edu.eg scu.eg psu.edu.eg
        du.edu.eg fayoum.edu.eg azhar.edu.eg nu.edu.eg msa.edu.eg miuegypt.edu.eg bue.edu.eg ekb.eg www.ekb.eg eun.eg
        nagwa.com www.nagwa.com media.nagwa.com""",
    "news": """youm7.com www.youm7.com masrawy.com www.masrawy.com almasryalyoum.com elwatannews.com shorouknews.com ahram.org.eg
        gate.ahram.org.eg english.ahram.org.eg akhbarelyom.com elbalad.news cairo24.com alwafd.news vetogate.com filgoal.com
        yallakora.com elfagr.org dostor.org mobtada.com egypttoday.com egyptindependent.com madamasr.com cairoscene.com akhbarak.net""",
    "shop": """jumia.com.eg www.jumia.com.eg amazon.eg btech.com 2b.com.eg raneen.com olx.com.eg dubizzle.com.eg elmenus.com
        breadfast.com rabbitmart.com swvl.com vezeeta.com wuzzuf.net forasna.com bayut.eg propertyfinder.eg aqarmap.com.eg
        hatla2ee.com contactcars.com carrefouregypt.com egyptair.com watchit.com www.payfort.com payfort.com""",
}
CT_SUFFIXES = [("ct_gov", ["gov.eg"]), ("ct_edu", ["edu.eg", "sci.eg", "eun.eg"]),
               ("ct_com", ["com.eg"]), ("ct_org", ["org.eg", "net.eg", "info.eg", "name.eg", "tv.eg", "sport.eg"])]
# (2.90.1 كان فيه «eg» كلها من crt.sh — بتقع بالوقت؛ x.eg المباشرة بقت من Common Crawl)
ORDER = ["telecom", "bank", "gov", "edu", "news", "shop", "crux_top", "ct_gov", "ct_edu", "tranco", "popular", "ccrawl",
         "crux", "ct_com", "ct_org", "crux_tail"]
# بعد اليدوية: الأنواع بتتخلط بالتناوب بالأوزان دي (كل لفّة: 3 من CrUX الأول، 1 حكومة، 1 تعليم، …) — مش نوع ورا نوع
MIX = {"crux_top": 3, "ct_gov": 1, "ct_edu": 1, "tranco": 1, "popular": 1, "ccrawl": 2, "crux": 3, "ct_com": 1, "ct_org": 1,
       "crux_tail": 1}
CRUX_URL = "https://raw.githubusercontent.com/zakird/crux-top-lists/main/data/country/eg/{ym}.csv.gz"
ADULT = re.compile(r"porn|xxx|xnxx|xvideo|xhamster|hentai|onlyfans|nsfw|erotic|chaturbate|stripchat|camsoda|bongacams|"
                   r"livejasmin|escort|sex|nude|naked|milf|fuck|bdsm|fetish|redtube|youporn|spankbang|eporner|brazzers|tube8|cam4")

CF_V4 = [ipaddress.ip_network(n) for n in """173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18
    108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13
    104.24.0.0/14 172.64.0.0/13 131.0.72.0/22""".split()]
NAME_RE = re.compile(r"^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
# أسماء داخلية ملهاش لازمة كتمويه ولا كعنوان
JUNK = re.compile(r"^(autodiscover|autoconfig|cpanel|webdisk|cpcalendars|cpcontacts|webmail|mail\d*|smtp|imap|pop3?|mx\d*|ns\d*|"
                  r"localhost|_dmarc|dkim|ftp|vpn|owa|lyncdiscover|sip|enterpriseenrollment|enterpriseregistration)\.")


def log(*a):
    print(*a, flush=True)


CT_BUDGET_S = 18 * 60   # سجلات الشهادات بطيئة أحياناً — حد إجمالي، والباقي يتخطّى


def fetch(url, timeout, tries=3):
    for i in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=timeout) as r:
                return r.read()
        except Exception as e:  # noqa: BLE001
            log(f"  ! {url[:80]} محاولة {i + 1}: {e}")
            time.sleep(5 * (i + 1))
    return None


def ok_name(n):
    n = n.strip().lower().rstrip(".")
    if n.startswith("*."):
        n = n[2:]
    return n if NAME_RE.match(n) and not JUNK.match(n) else None


def under(names, suffix):
    out = set()
    for v in names:
        n = ok_name(v)
        if n and n != suffix and n.endswith("." + suffix):
            out.add(n)
    return out


# الاستعلامات على قاعدة crt.sh المفتوحة (guest، من غير كلمة سر). 2.90.2: استعلام certificate_identity اتشال
# (crt.sh بيرجّع عليه ci_error_message في كل مرة)
CRT_SQL = [
    "SELECT DISTINCT lower(cai.NAME_VALUE) FROM certificate_and_identities cai "
    "WHERE plainto_tsquery('certwatch', '{s}') @@ identities(cai.CERTIFICATE) AND cai.NAME_VALUE ILIKE '%.{s}' LIMIT 400000;",
]
_sql_bad = set()   # استعلام فشل بسبب الشكل (مش وقت) — ماتجرّبوش تاني
CT_DEADLINE = [float("inf")]


def late():
    return time.time() > CT_DEADLINE[0]


def crtsh_sql(suffix):
    if not shutil.which("psql"):
        return set()
    env = dict(os.environ, PGCONNECT_TIMEOUT="30")
    for i, q in enumerate(CRT_SQL):
        if i in _sql_bad:
            continue
        for attempt in range(2):
            try:
                r = subprocess.run(["psql", "-h", "crt.sh", "-p", "5432", "-U", "guest", "-d", "certwatch", "-X", "-A", "-t",
                                    "-v", "ON_ERROR_STOP=1", "-c", q.format(s=suffix)],
                                   capture_output=True, text=True, timeout=300, env=env)
            except subprocess.TimeoutExpired:
                log(f"  ! psql {suffix} (استعلام {i + 1}): انتهى الوقت")
                break
            if r.returncode == 0:
                out = under(r.stdout.split(), suffix)
                log(f"  psql {suffix} (استعلام {i + 1}): {len(out)}")
                return out
            err = (r.stderr or "").strip().splitlines()[-1:] or ["?"]
            log(f"  ! psql {suffix} (استعلام {i + 1}) محاولة {attempt + 1}: {err[0][:160]}")
            if "does not exist" in err[0] or "syntax" in err[0] or "ci_error_message" in err[0]:
                _sql_bad.add(i)
                break
            if "statement timeout" in err[0]:
                break   # كبيرة على حد crt.sh — التكرار مش هيفرق
            time.sleep(15)
    return set()


def crtsh_json(suffix):
    data = fetch(f"https://crt.sh/?q=%25.{suffix}&output=json&exclude=expired", timeout=180, tries=3)
    if not data:
        return set()
    try:
        rows = json.loads(data)
    except Exception as e:  # noqa: BLE001
        log(f"  ! crt.sh {suffix}: {e}")
        return set()
    return under((v for r in rows for v in str(r.get("name_value", "")).split("\n")), suffix)


_spotter_left = [60]   # CertSpotter من غير مفتاح: حد بالساعة — حد إجمالي للصفحات


def certspotter(suffix, pages=20):
    out, after = set(), None
    for _ in range(pages):
        if _spotter_left[0] <= 0:
            break
        _spotter_left[0] -= 1
        u = f"https://api.certspotter.com/v1/issuances?domain={suffix}&include_subdomains=true&expand=dns_names"
        data = fetch(u + (f"&after={after}" if after else ""), timeout=60, tries=1)
        if not data:
            if after is None:
                _spotter_left[0] = 0   # أول صفحة فشلت (حد أو مرفوض) — كفاية
            break
        try:
            rows = json.loads(data)
        except Exception:  # noqa: BLE001
            break
        if not rows:
            break
        out |= under((n for r in rows for n in r.get("dns_names", [])), suffix)
        after = rows[-1].get("id")
        time.sleep(1)
    return out


NAME_IN_TEXT = re.compile(r"[a-z0-9][a-z0-9.-]{1,250}\.[a-z]{2,63}")


def text_source(url, suffix, timeout=90):
    data = fetch(url, timeout=timeout, tries=1)
    if not data:
        return set()
    return under(NAME_IN_TEXT.findall(data.decode("utf-8", "replace").lower()), suffix)


def ct_all(suffix):
    """كل المصادر لاسم واحد (gov.eg مثلاً): psql ← JSON (لو psql ماجابش) ← الاحتياطية"""
    out = crtsh_sql(suffix)
    if not out and suffix != "eg" and not late():
        out = crtsh_json(suffix)
    if suffix != "eg" and not late():
        for name, fn in (("certspotter", lambda: certspotter(suffix)),
                         ("anubis", lambda: text_source(f"https://jldc.me/anubis/subdomains/{suffix}", suffix)),
                         ("rapiddns", lambda: text_source(f"https://rapiddns.io/subdomain/{suffix}?full=1", suffix)),
                         ("hackertarget", lambda: text_source(f"https://api.hackertarget.com/hostsearch/?q={suffix}", suffix))):
            if late():
                break
            got = fn()
            log(f"  {name} {suffix}: {len(got)}")
            out |= got
    return sorted(out)


def top_list(url, col, zipped):
    """قايمة «أشهر مليون موقع» ← المواقع المصرية بترتيبها"""
    data = fetch(url, timeout=240, tries=2)
    if not data:
        return []
    try:
        txt = (zipfile.ZipFile(io.BytesIO(data)).read(zipfile.ZipFile(io.BytesIO(data)).namelist()[0]) if zipped else data
               ).decode("utf-8", "replace")
    except Exception as e:  # noqa: BLE001
        log(f"  ! {url[:60]}: {e}")
        return []
    out = []
    for line in txt.splitlines():
        p = line.split(",")
        if len(p) > col:
            n = ok_name(p[col])
            if n and n.endswith(".eg"):
                out.append(n)
    return out


def tranco():
    return top_list("https://tranco-list.eu/top-1m.csv.zip", 1, True)


def crux_eg():
    """CrUX مصر: [(اسم، شريحة)] بالترتيب — أحدث شهر موجود (بيتنشر في الشهر اللي بعده)"""
    y, m = date.today().year, date.today().month
    for _ in range(8):
        ym = f"{y}{m:02d}"
        data = fetch(CRUX_URL.format(ym=ym), timeout=120, tries=2)
        if data:
            try:
                txt = gzip.decompress(data).decode("utf-8", "replace")
            except Exception as e:  # noqa: BLE001
                log(f"  ! CrUX {ym}: {e}")
                txt = ""
            out, seen, adult = [], set(), 0
            for line in txt.splitlines()[1:]:
                origin, _, rk = line.strip().rpartition(",")
                n = ok_name(origin.split("://", 1)[-1].split("/", 1)[0].split(":", 1)[0])
                if not n or n in seen:
                    continue
                if ADULT.search(n):
                    adult += 1
                    continue
                seen.add(n)
                out.append((n, int(rk) if rk.isdigit() else 10 ** 6))
            if out:
                log(f"  CrUX مصر {ym}: {len(out)} موقع (اتشال {adult} للكبار)")
                return out
        m -= 1
        if m == 0:
            y, m = y - 1, 12
    log("  ! CrUX مصر: مالقيتش ملف")
    return []


CC_DATA = "https://data.commoncrawl.org/"


def cc_graph_ids():
    """أحدث نسخ خريطة روابط Common Crawl (الأحدث الأول)"""
    ids = []
    data = fetch("https://index.commoncrawl.org/graphinfo.json", timeout=60, tries=2)
    if data:
        try:
            for g in json.loads(data):
                gid = str(g.get("id", ""))
                if re.fullmatch(r"cc-main-[a-z0-9-]{4,60}", gid):
                    ids.append(gid)
        except Exception as e:  # noqa: BLE001
            log(f"  ! graphinfo: {e}")
    if not ids:
        page = fetch("https://commoncrawl.org/web-graphs", timeout=60, tries=2)
        if page:
            found = re.findall(r"cc-main-20\d\d-[a-z0-9]+(?:-[a-z0-9]+)*", page.decode("utf-8", "replace"))
            ids = sorted({re.sub(r"-(host|domain)(-.*)?$", "", f) for f in found}, reverse=True)
    log(f"  Common Crawl: {ids[:3]}")
    return ids[:3]


def common_crawl():
    """الدومينات المصرية من ملف ترتيب الدومينات (بترتيب الأهمية). بيقرا الملف كله كـ stream (حوالي 2–4 جيجا مضغوط)
    ويفلتر بـ grep — مابيتحفظش على القرص."""
    for gid in cc_graph_ids():
        url = f"{CC_DATA}projects/hyperlinkgraph/{gid}/domain/{gid}-domain-ranks.txt.gz"
        t = time.time()
        cmd = (f"curl -sSfL --retry 3 --connect-timeout 30 '{url}' | gzip -dc 2>/dev/null"
               " | LC_ALL=C grep -P '\\teg\\.[a-z0-9.-]+(\\t|$)' | head -n 300000")
        try:
            r = subprocess.run(["bash", "-c", cmd], capture_output=True, text=True, timeout=1500)
        except subprocess.TimeoutExpired:
            log(f"  ! Common Crawl {gid}: انتهى الوقت")
            continue
        out = []
        for line in r.stdout.splitlines():
            for f in line.split("\t"):
                if f.startswith("eg."):
                    n = ok_name(".".join(reversed(f.split("."))))
                    if n:
                        out.append(n)
                    break
        log(f"  Common Crawl {gid}: {len(out)} دومين مصري — {int(time.time() - t)} ثانية"
            + (f" ({(r.stderr or '').strip()[:160]})" if not out else ""))
        if out:
            return out
    return []


def registered(n):
    """الدومين المسجّل التقريبي: x.com.eg / x.edu.eg / x.eg"""
    p = n.split(".")
    if len(p) >= 3 and p[-1] == "eg" and p[-2] in {"com", "gov", "edu", "org", "net", "sci", "eun", "info", "name", "tv", "sport", "mil"}:
        return ".".join(p[-3:])
    return ".".join(p[-2:])


def resolver():
    """بيرجّع (سؤال سريع، سؤال تاني أبطأ). النتيجة: قايمة عناوين = شغّال، [] = مش موجود أكيد، None = مش معروف
    (وقت/SERVFAIL — ممكن يكون من حد السرعة عند الـ resolver، فبيتسأل تاني).
    2.90.2: بناء فيه 15 ألف اسم طلّع 27% بس شغّالين (و74% قبلها مع 8 آلاف) — الـ resolvers العامة كانت بتخنق 300 سؤال
    مع بعض ← 8 resolvers بالتناوب، و120 سؤال مع بعض، ومحاولة تانية للـ «مش معروف» بـ resolver الجهاز."""
    try:
        import dns.resolver  # type: ignore

        def mk(ns, timeout, lifetime):
            r = dns.resolver.Resolver(configure=ns is None)
            if ns:
                r.nameservers = ns
                r.rotate = True
            r.timeout, r.lifetime = timeout, lifetime
            return r
        pub = mk(["1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112", "208.67.222.222", "208.67.220.220"],
                 2.5, 5.0)
        try:
            sysr = mk(None, 3.0, 8.0)
        except Exception:  # noqa: BLE001
            sysr = pub

        def ask(r):
            def q(n):
                try:
                    return [a.to_text() for a in r.resolve(n, "A")]
                except (dns.resolver.NXDOMAIN, dns.resolver.NoAnswer):
                    return []
                except Exception:  # noqa: BLE001
                    return None
            return q
        log("DNS: dnspython — 8 resolvers عامة بالتناوب، والمحاولة التانية بـ resolver الجهاز")
        return ask(pub), ask(sysr)
    except ImportError:
        socket.setdefaulttimeout(4)

        def q(n):
            try:
                return sorted({ai[4][0] for ai in socket.getaddrinfo(n, 443, socket.AF_INET)})
            except socket.gaierror as e:
                return [] if e.errno in (socket.EAI_NONAME, getattr(socket, "EAI_NODATA", -5)) else None
            except Exception:  # noqa: BLE001
                return None
        log("DNS: resolver النظام")
        return q, q


def is_cf(ips):
    for ip in ips:
        try:
            a = ipaddress.ip_address(ip)
        except ValueError:
            continue
        if any(a in net for net in CF_V4):
            return True
    return False


def main():
    t0 = time.time()
    cats = {}          # name -> category (أول ظهور = الأعلى أولوية)
    sources = {}

    def add(cat, names):
        n_new = 0
        for n in names:
            n = ok_name(n)
            if n and n not in cats:
                cats[n] = cat
                n_new += 1
        sources[cat] = sources.get(cat, 0) + n_new
        log(f"{cat}: +{n_new}")

    for cat, block in CURATED.items():
        add(cat, block.split())
    log("psql: " + (shutil.which("psql") or "مش موجود — صفحة crt.sh والمصادر الاحتياطية بس"))
    CT_DEADLINE[0] = time.time() + CT_BUDGET_S
    for cat, sfx in CT_SUFFIXES:
        for s in sfx:
            if late():
                log(f"الشهادات: تخطّي {s} (عدّى الحد الإجمالي)")
                continue
            log(f"الشهادات: {s} …")
            add(cat, ct_all(s))
            time.sleep(3)
    log("tranco …")
    tr = tranco()
    add("tranco", tr)
    tranco_rank = {n: i for i, n in enumerate(tr)}
    log("umbrella / majestic …")
    pop = top_list("https://s3-us-west-1.amazonaws.com/umbrella-static/top-1m.csv.zip", 1, True)
    pop += top_list("https://downloads.majestic.com/majestic_million.csv", 2, False)
    add("popular", pop)
    for i, n in enumerate(pop):
        tranco_rank.setdefault(n, 10 ** 6 + i)
    log("Common Crawl …")
    ccd = common_crawl()
    dom_rank = {d: i for i, d in enumerate(ccd)}
    cc_names = set()
    by_cat = {}
    for d in ccd:
        sfx = d.split(".", 1)[1] if d.count(".") >= 2 else "eg"
        c = "ct_gov" if sfx == "gov.eg" else "ct_edu" if sfx in ("edu.eg", "sci.eg", "eun.eg") else "ccrawl"
        for n in (d, "www." + d):
            if n not in cats:
                cc_names.add(n)
            by_cat.setdefault(c, []).append(n)
    for c, lst in by_cat.items():
        add(c, lst)
    log(f"Common Crawl: {len(ccd)} دومين ← {len(cc_names)} اسم جديد")
    log("CrUX مصر …")
    crux = crux_eg()
    crux_bucket = {}
    for n, b in crux:
        crux_bucket.setdefault(n, b)
    add("crux_top", [n for n, b in crux if b <= 10000])
    add("crux", [n for n, b in crux if 10000 < b <= 100000])
    add("crux_tail", [n for n, b in crux if b > 100000])

    def rank(n):
        # شريحة CrUX الأول (اللي المصريين بيفتحوه أكتر)، وبعدين Tranco/Umbrella/Majestic، وبعدين أهمية الدومين في Common Crawl
        return (crux_bucket.get(n, 10 ** 7),
                min(tranco_rank.get(n, 10 ** 7), 2 * 10 ** 6 + dom_rank.get(registered(n), 10 ** 7)))

    # تنويع: PER_DOMAIN بالكتير لكل دومين مسجّل (اليدوية مستثناة)
    per = {}
    names = []
    for n, c in cats.items():
        if c in CURATED:
            names.append(n)
            continue
        r = registered(n)
        if per.get(r, 0) >= PER_DOMAIN:
            continue
        per[r] = per.get(r, 0) + 1
        names.append(n)
    # بالأولوية (عشان لو الأسماء كتير، الـ DNS يبدأ بالأهم)
    names.sort(key=lambda n: (ORDER.index(cats[n]) if cats[n] in ORDER else len(ORDER), rank(n)))
    if len(names) > MAX_DNS:
        log(f"قبل DNS: {len(names)} اسماً ← أول {MAX_DNS} بالأولوية")
        names = names[:MAX_DNS]
    log(f"قبل DNS: {len(names)} اسماً")

    q1, q2 = resolver()
    res = {}
    with cf_pool.ThreadPoolExecutor(max_workers=150) as ex:
        for n, ips in zip(names, ex.map(q1, names)):
            res[n] = ips
    unknown = [n for n, v in res.items() if v is None]
    log(f"DNS (1): {sum(1 for v in res.values() if v)} يرد، {sum(1 for v in res.values() if v == [])} مش موجود، "
        f"{len(unknown)} مش معروف")
    if unknown:
        time.sleep(10)
        with cf_pool.ThreadPoolExecutor(max_workers=60) as ex:
            for n, ips in zip(unknown, ex.map(q2, unknown)):
                res[n] = ips
        log(f"DNS (2): من {len(unknown)} مش معروف ← {sum(1 for n in unknown if res[n])} يرد")
    alive = {n: ips for n, ips in res.items() if ips}
    # Common Crawl: اسم واحد لكل دومين (الدومين نفسه، أو www لو هو مابيردّش)
    alive = {n: ips for n, ips in alive.items() if not (n in cc_names and n.startswith("www.") and n[4:] in alive)}
    log(f"بعد DNS: {len(alive)} اسماً يرد")
    curated_only = len(alive) == 0
    if curated_only:
        log("! DNS ماردّش خالص — هكتب القوايم اليدوية من غير علامة Cloudflare")
        alive = {n: [] for n, c in cats.items() if c in CURATED}

    first = {n: i for i, n in enumerate(cats)}   # ترتيب الإضافة (اليدوية بترتيبها في القايمة)

    def sort_key(n):
        c = cats[n]
        return (ORDER.index(c) if c in ORDER else len(ORDER), 0 if is_cf(alive[n]) else 1, rank(n), first[n])

    ordered = sorted(alive, key=sort_key)
    # اليدوية الأول بترتيبها، وبعدين الأنواع بالتناوب بأوزان MIX (جوه كل نوع: Cloudflare الأول وبعدين الأشهر)
    final = [n for n in ordered if cats[n] in CURATED]
    groups = {}
    for n in ordered:
        if cats[n] not in CURATED:
            groups.setdefault(cats[n], []).append(n)
    queues = [(c, groups[c]) for c in ORDER if c in groups] + [(c, l) for c, l in groups.items() if c not in ORDER]
    pos = {c: 0 for c, _ in queues}
    while len(final) < MAX_TOTAL and any(pos[c] < len(l) for c, l in queues):
        for c, l in queues:
            k = MIX.get(c, 1)
            final.extend(l[pos[c]:pos[c] + k])
            pos[c] += k
    final = final[:MAX_TOTAL]
    cat_list = [c for c in ORDER if any(cats[n] == c for n in final)]
    idx = {c: i for i, c in enumerate(cat_list)}
    h = [[n, idx[cats[n]], 1 if is_cf(alive[n]) else 0] for n in final]
    out = {"v": 1, "built": date.today().isoformat(), "sources": sources, "cats": cat_list, "h": h}
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with gzip.open(OUT, "wt", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    n_cf = sum(1 for e in h if e[2])
    by_cat = {c: sum(1 for e in h if e[1] == idx[c]) for c in cat_list}
    summary = (f"القاعدة المصرية: {len(h)} اسماً ({n_cf} على Cloudflare) — {os.path.getsize(OUT) // 1024} كيلو — "
               f"{int(time.time() - t0)} ثانية\nحسب النوع: {by_cat}\nالمصادر: {sources}")
    log(summary)
    good = len(h) >= GOOD_MIN
    if not good:
        log(f"! القاعدة أصغر من {GOOD_MIN} — مش هتتحفظ في الكاش (البناء الجاي يحاول تاني)")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write("### " + summary.replace("\n", "\n\n") + ("" if good else "\n\n⚠ صغيرة — مش هتتحفظ في الكاش") + "\n")
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
            f.write(f"good={'true' if good else 'false'}\ncount={len(h)}\n")


if __name__ == "__main__":
    main()
