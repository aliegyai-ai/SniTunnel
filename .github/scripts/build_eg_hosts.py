#!/usr/bin/env python3
"""
2.90 (طلب علي): «قاعدة عناوين مصرية عملاقة» للصيّاد — بتتبني في CI (عنده إنترنت كامل)، مش على الموبايل.

المصادر:
  1) قوايم بإيدينا (اتصالات، بنوك، حكومة، جامعات، أخبار، تسوق) — الأولوية الأعلى.
  2) سجلات الشهادات العامة (crt.sh): كل الأسماء تحت gov.eg وedu.eg وcom.eg وorg.eg وnet.eg و…
  3) Tranco (أشهر مليون موقع): المواقع اللي بتخلص بـ .eg، بترتيب شهرتها.
بعدين: كل اسم بيتسأل عنه DNS — اللي مابيردّش بيتشال، واللي عنوانه في نطاقات Cloudflare بيتعلّم (cf=1).
الترتيب في الملف = ترتيب الصيّاد (الأهم الأول، وCloudflare الأول جوه كل نوع).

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
import socket
import sys
import time
import urllib.request
import zipfile
from datetime import date

OUT = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/eg_hosts.json.gz"
MAX_TOTAL = 40000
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
ORDER = ["telecom", "bank", "gov", "edu", "news", "shop", "ct_gov", "ct_edu", "tranco", "ct_com", "ct_org"]

CF_V4 = [ipaddress.ip_network(n) for n in """173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18
    108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13
    104.24.0.0/14 172.64.0.0/13 131.0.72.0/22""".split()]
NAME_RE = re.compile(r"^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
# أسماء داخلية ملهاش لازمة كتمويه ولا كعنوان
JUNK = re.compile(r"^(autodiscover|autoconfig|cpanel|webdisk|cpcalendars|cpcontacts|webmail|mail\d*|smtp|imap|pop3?|mx\d*|ns\d*|"
                  r"localhost|_dmarc|dkim|ftp|vpn|owa|lyncdiscover|sip|enterpriseenrollment|enterpriseregistration)\.")


def log(*a):
    print(*a, flush=True)


CT_BUDGET_S = 20 * 60   # crt.sh بطيء أحياناً — حد إجمالي، والباقي يتخطّى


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


def crtsh(suffix):
    data = fetch(f"https://crt.sh/?q=%25.{suffix}&output=json&exclude=expired", timeout=180, tries=2)
    if not data:
        return []
    try:
        rows = json.loads(data)
    except Exception as e:  # noqa: BLE001
        log(f"  ! crt.sh {suffix}: {e}")
        return []
    out = set()
    for r in rows:
        for v in str(r.get("name_value", "")).split("\n"):
            n = ok_name(v)
            if n and (n == suffix or n.endswith("." + suffix)) and n != suffix:
                out.add(n)
    return sorted(out)


def tranco():
    data = fetch("https://tranco-list.eu/top-1m.csv.zip", timeout=180)
    if not data:
        return []
    try:
        z = zipfile.ZipFile(io.BytesIO(data))
        txt = z.read(z.namelist()[0]).decode("utf-8", "replace")
    except Exception as e:  # noqa: BLE001
        log(f"  ! tranco: {e}")
        return []
    out = []
    for line in txt.splitlines():
        rank, _, dom = line.partition(",")
        n = ok_name(dom)
        if n and n.endswith(".eg"):
            out.append(n)
    return out


def registered(n):
    """الدومين المسجّل التقريبي: x.com.eg / x.edu.eg / x.eg"""
    p = n.split(".")
    if len(p) >= 3 and p[-1] == "eg" and p[-2] in {"com", "gov", "edu", "org", "net", "sci", "eun", "info", "name", "tv", "sport", "mil"}:
        return ".".join(p[-3:])
    return ".".join(p[-2:])


def resolver():
    try:
        import dns.resolver  # type: ignore
        r = dns.resolver.Resolver(configure=False)
        r.nameservers = ["1.1.1.1", "8.8.8.8", "9.9.9.9"]
        r.timeout = 2.0
        r.lifetime = 4.0

        def q(n):
            try:
                return [a.to_text() for a in r.resolve(n, "A")]
            except Exception:  # noqa: BLE001
                return None
        log("DNS: dnspython (1.1.1.1 / 8.8.8.8 / 9.9.9.9)")
        return q
    except ImportError:
        socket.setdefaulttimeout(4)

        def q(n):
            try:
                return sorted({ai[4][0] for ai in socket.getaddrinfo(n, 443, socket.AF_INET)})
            except Exception:  # noqa: BLE001
                return None
        log("DNS: resolver النظام")
        return q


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
    ct0 = time.time()
    for cat, sfx in CT_SUFFIXES:
        for s in sfx:
            if time.time() - ct0 > CT_BUDGET_S:
                log(f"crt.sh: تخطّي {s} (عدّى الحد الإجمالي)")
                continue
            log(f"crt.sh: {s} …")
            add(cat, crtsh(s))
            time.sleep(3)
    log("tranco …")
    tr = tranco()
    add("tranco", tr)
    tranco_rank = {n: i for i, n in enumerate(tr)}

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
    log(f"قبل DNS: {len(names)} اسماً")

    q = resolver()
    res = {}
    with cf_pool.ThreadPoolExecutor(max_workers=200) as ex:
        for n, ips in zip(names, ex.map(q, names)):
            res[n] = ips
    alive = {n: ips for n, ips in res.items() if ips}
    log(f"بعد DNS: {len(alive)} اسماً يرد")
    curated_only = len(alive) == 0
    if curated_only:
        log("! DNS ماردّش خالص — هكتب القوايم اليدوية من غير علامة Cloudflare")
        alive = {n: [] for n, c in cats.items() if c in CURATED}

    first = {n: i for i, n in enumerate(cats)}   # ترتيب الإضافة (اليدوية بترتيبها في القايمة)

    def sort_key(n):
        c = cats[n]
        return (ORDER.index(c) if c in ORDER else len(ORDER), 0 if is_cf(alive[n]) else 1,
                tranco_rank.get(n, 10 ** 7), first[n])

    final = sorted(alive, key=sort_key)[:MAX_TOTAL]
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
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write("### " + summary.replace("\n", "\n\n") + "\n")


if __name__ == "__main__":
    main()
