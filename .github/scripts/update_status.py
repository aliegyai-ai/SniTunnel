#!/usr/bin/env python3
"""بيكتب STATUS.md: الحالة الحية للمشروع (الفروع والنسخ والإصدارات وأرقام problems.md).

بيشتغل في workflow «Status» بعد كل push، وبعد كل بناء، ومرة كل يوم.
النتيجة بتتحط في فرع `status` لوحده عشان مايلخبطش فروع الشغل.

تشغيل محلي (محتاج git و gh متوصّلين بالريبو):
    git fetch --depth=1 origin '+refs/heads/*:refs/remotes/origin/*'
    python3 .github/scripts/update_status.py /tmp/STATUS.md

مافيش أي سر بيتكتب هنا: نسخ وتواريخ ورسايل commits وعناوين مشاكل بس.
"""
import json
import os
import re
import subprocess
import sys
from datetime import datetime, timezone, timedelta
from zoneinfo import ZoneInfo

REPO = os.environ.get("REPO") or os.environ.get("GITHUB_REPOSITORY") or "aliegyai-ai/snitunnel"
CAIRO = ZoneInfo("Africa/Cairo")
MAIN = "main"
SKIP = {"HEAD", "status"}
ACTIVE_DAYS = 5
DOC_PREFIXES = ("docs/", "CLAUDE.md")


def version_bumped(files):
    """النسخة (versionName) اتغيّرت في التعديلات دي؟ — التوثيق مطلوب لكل نسخة، مش لكل commit."""
    for f in files:
        if f.get("filename") == "app/build.gradle":
            if any(l.startswith("+") and "versionName" in l for l in (f.get("patch") or "").splitlines()):
                return True
    return False


def run(*cmd, ok_fail=False):
    p = subprocess.run(cmd, capture_output=True, text=True)
    if p.returncode != 0:
        if ok_fail:
            return None
        raise RuntimeError(f"{' '.join(cmd)}: {p.stderr.strip()}")
    return p.stdout


def gh(path):
    out = run("gh", "api", path, ok_fail=True)
    return json.loads(out) if out else None


def show(branch, path):
    return run("git", "show", f"origin/{branch}:{path}", ok_fail=True)


def cairo(iso):
    if not iso:
        return "—"
    d = datetime.fromisoformat(iso.replace("Z", "+00:00"))
    return d.astimezone(CAIRO).strftime("%Y-%m-%d %H:%M")


def md(text):
    return (text or "").replace("|", "\\|").replace("\n", " ").strip()


def short(text, n=70):
    text = md(text)
    return text if len(text) <= n else text[: n - 1] + "…"


def problems(text):
    """بيرجّع [(رقم, عنوان, نص القسم)] من problems.md."""
    if not text:
        return []
    out, cur = [], None
    for line in text.splitlines():
        m = re.match(r"^###\s+(\d+)\.\s+(.+?)\s*$", line)
        if m:
            cur = [int(m.group(1)), m.group(2), ""]
            out.append(cur)
        elif line.startswith("## ") or line.startswith("### "):
            cur = None
        elif cur is not None:
            cur[2] += line + "\n"
    return [tuple(x) for x in out]


UNTESTED = re.compile(r"جرّ?بش")


def branch_info(b):
    sha, date, subject = run("git", "log", "-1", "--format=%H%x1f%cI%x1f%s", f"origin/{b}").strip().split("\x1f", 2)
    gradle = show(b, "app/build.gradle") or ""
    vn = re.search(r'versionName\s+"([^"]+)"', gradle)
    vc = re.search(r"versionCode\s+(\d+)", gradle)
    info = {
        "name": b, "sha": sha, "date": date, "subject": subject,
        "version": vn.group(1) if vn else "—", "code": vc.group(1) if vc else "—",
        "problems": problems(show(b, "docs/problems.md")),
        "ahead": None, "behind": None, "build": None, "docs": None,
    }
    if b != MAIN:
        cmp = gh(f"repos/{REPO}/compare/{MAIN}...{b}")
        if cmp:
            info["ahead"], info["behind"] = cmp.get("ahead_by"), cmp.get("behind_by")
    runs = gh(f"repos/{REPO}/actions/workflows/build.yml/runs?branch={b}&per_page=1")
    if runs and runs.get("workflow_runs"):
        r = runs["workflow_runs"][0]
        info["build"] = {"status": r["status"], "conclusion": r.get("conclusion"), "url": r["html_url"],
                         "same": r["head_sha"] == sha}
    dc = gh(f"repos/{REPO}/commits?sha={b}&path=docs&per_page=1")
    if dc:
        dsha = dc[0]["sha"]
        if dsha == sha:
            info["docs"] = 0
        else:
            cmp = gh(f"repos/{REPO}/compare/{dsha}...{sha}")
            if cmp:
                # التنبيه بس لو نسخة جديدة طلعت من غير تحديث docs — تصليح جوه نفس النسخة (زي فاصلة ناقصة) مش محتاج
                info["docs"] = cmp.get("ahead_by") if version_bumped(cmp.get("files", [])) else 0
    return info


def build_cell(bi):
    r = bi["build"]
    if not r:
        return "—"
    if r["status"] != "completed":
        icon = "⏳ شغّال"
    elif r["conclusion"] == "success":
        icon = "✅"
    elif r["conclusion"] in ("skipped", "cancelled"):
        icon = "⏭️ " + r["conclusion"]
    else:
        icon = "❌ فشل"
    note = "" if r["same"] else " (لآخر commit اتبنى، مش الأخير)"
    return f"[{icon}]({r['url']}){note}"


def docs_cell(bi):
    d = bi["docs"]
    if d is None:
        return "—"
    if d == 0:
        return "✅ آخر تعديل فيه توثيق"
    return f"⚠️ {d} تعديل من غير تحديث docs"


def push_check():
    """في الـ push: لو الكود اتغيّر والتوثيق لأ، يطلع تنبيه."""
    before, after = os.environ.get("BEFORE", ""), os.environ.get("AFTER", "")
    if not before or not after or set(before) == {"0"}:
        return None
    cmp = gh(f"repos/{REPO}/compare/{before}...{after}")
    if not cmp:
        return None
    files = [f["filename"] for f in cmp.get("files", [])]
    docs = [f for f in files if f.startswith(DOC_PREFIXES)]
    if version_bumped(cmp.get("files", [])) and not docs:
        return ("الـ push ده طلّع نسخة جديدة (versionName اتغيّر) من غير ما يحدّث docs/HANDOFF.md أو docs/problems.md. "
                "ضيف سطر النسخة في سجل الإصدارات في الـ commit الجاي.")
    return None


def main():
    out_path = sys.argv[1] if len(sys.argv) > 1 else "STATUS.md"
    names = [n for n in run("git", "for-each-ref", "--format=%(refname:lstrip=3)", "refs/remotes/origin").split()
             if n not in SKIP]
    infos = sorted((branch_info(n) for n in names), key=lambda x: x["date"], reverse=True)
    by = {i["name"]: i for i in infos}
    now = datetime.now(timezone.utc)

    def age_days(i):
        return (now - datetime.fromisoformat(i["date"])).days

    # أحدث فرع شغل = أحدث فرع فيه commits مش في main
    work = [i for i in infos if i["name"] != MAIN and (i["ahead"] or 0) > 0]
    newest = work[0] if work else by.get(MAIN, infos[0])

    def contained(i):
        """الفرع كله موجود جوه أحدث فرع (مرحلة قديمة اتبنى عليها)."""
        if i is newest:
            return False
        c = gh(f"repos/{REPO}/compare/{i['name']}...{newest['name']}")
        return bool(c) and c.get("behind_by") == 0

    active = [i for i in infos if i["name"] == MAIN or i is newest or
              ((i["ahead"] or 0) > 0 and age_days(i) <= ACTIVE_DAYS and not contained(i))]
    old = [i for i in infos if i not in active]

    rels = gh(f"repos/{REPO}/releases?per_page=10") or []
    latest = gh(f"repos/{REPO}/releases/latest")
    latest_test = next((r for r in rels if r.get("prerelease")), None)

    # أرقام problems.md في كل الفروع
    all_nums = [n for i in infos for (n, _, _) in i["problems"]]
    max_num = max(all_nums) if all_nums else 0
    seen = {}
    for i in active:
        for n, t, _ in i["problems"]:
            seen.setdefault(n, {}).setdefault(t, []).append(i["name"])
    clashes = {n: ts for n, ts in sorted(seen.items()) if len(ts) > 1}
    untested = [(n, t) for n, t, body in newest["problems"] if UNTESTED.search(body)]

    # المشاكل اللي في main ومش في أحدث فرع (لازم ماتضيعش وقت الدمج)
    main_only = []
    if MAIN in by and newest["name"] != MAIN:
        newest_titles = {t for _, t, _ in newest["problems"]}
        main_only = [(n, t) for n, t, _ in by[MAIN]["problems"] if t not in newest_titles]

    L = []
    w = L.append
    w("# الحالة الحية — SniTunnel")
    w("")
    w("> الملف ده بيتكتب **أوتوماتيك** (workflow «Status») بعد كل push وبعد كل بناء ومرة كل يوم. **ماتعدّلوش بإيدك** — عدّل `docs/HANDOFF.md` في فرع الشغل.")
    w("")
    w(f"آخر تغيير في البيانات: **{now.astimezone(CAIRO).strftime('%Y-%m-%d %H:%M')}** (توقيت القاهرة)")
    w("")
    w("## الخلاصة")
    w("")
    w(f"- **أحدث شغل:** فرع `{newest['name']}` — نسخة **{newest['version']}** (versionCode {newest['code']})، آخر تعديل {cairo(newest['date'])}.")
    w(f"  - اقرا `docs/HANDOFF.md` من الفرع ده: https://github.com/{REPO}/blob/{newest['name']}/docs/HANDOFF.md")
    if latest:
        w(f"- **الإصدار الرسمي** (اللي Obtainium بيشوفه افتراضياً): **{latest['tag_name']}** — اتنشر {cairo(latest.get('published_at'))}.")
    else:
        w("- **الإصدار الرسمي:** مفيش.")
    if latest_test:
        w(f"- **أحدث نسخة تجريبية** (Pre-release): **{latest_test['tag_name']}** — {cairo(latest_test.get('published_at'))}.")
    if MAIN in by:
        m = by[MAIN]
        w(f"- **main:** نسخة {m['version']}، آخر تعديل {cairo(m['date'])}.")
        if newest["name"] != MAIN:
            w(f"  - `{newest['name']}` قدّام main بـ {newest['ahead']} commit ووراه بـ {newest['behind']}"
              + (" ← **فيه تعديلات على main لازم تدخل الفرع قبل الدمج.**" if newest["behind"] else "."))
    w(f"- **رقم المشكلة الجاي في `docs/problems.md`:** **{max_num + 1}** (أعلى رقم مستخدم في كل الفروع: {max_num}).")
    w("")

    warns = []
    for n, ts in clashes.items():
        parts = " / ".join(f"«{short(t, 50)}» في {', '.join('`'+b+'`' for b in bs)}" for t, bs in ts.items())
        warns.append(f"رقم المشكلة **{n}** مستخدم لأكتر من مشكلة: {parts}")
    for n, t in main_only:
        warns.append(f"المشكلة **#{n}** «{short(t, 60)}» موجودة في `main` ومش في `{newest['name']}` — ماتضيعش وقت الدمج.")
    for i in active:
        if i["docs"]:
            warns.append(f"`{i['name']}`: آخر {i['docs']} تعديل من غير تحديث `docs/`.")
        if i["build"] and i["build"]["status"] == "completed" and i["build"]["conclusion"] == "failure":
            warns.append(f"`{i['name']}`: آخر بناء فشل — [التفاصيل]({i['build']['url']}).")
    if warns:
        w("## ⚠️ تنبيهات")
        w("")
        for x in warns:
            w(f"- {x}")
        w("")

    def table(rows):
        w("| الفرع | النسخة | آخر تعديل (القاهرة) | آخر commit | قدّام/ورا main | البناء | التوثيق |")
        w("|---|---|---|---|---|---|---|")
        for i in rows:
            ab = "—" if i["name"] == MAIN else f"+{i['ahead']} / −{i['behind']}"
            w(f"| `{i['name']}` | {i['version']} ({i['code']}) | {cairo(i['date'])} | {short(i['subject'])} | {ab} | {build_cell(i)} | {docs_cell(i)} |")
        w("")

    w("## الفروع الشغّالة")
    w("")
    table(active)
    if old:
        w(f"## فروع قديمة (مدموجة في main، أو جوه `{newest['name']}`، أو مالمسهاش حد من {ACTIVE_DAYS} أيام)")
        w("")
        table(old)

    w("## آخر الإصدارات")
    w("")
    w("| الإصدار | النوع | اتنشر (القاهرة) |")
    w("|---|---|---|")
    for r in rels[:8]:
        kind = "تجريبي (Pre-release)" if r.get("prerelease") else "رسمي"
        if latest and r["tag_name"] == latest["tag_name"]:
            kind += " ← Latest"
        w(f"| [{r['tag_name']}]({r['html_url']}) | {kind} | {cairo(r.get('published_at'))} |")
    w("")

    w(f"## آخر التعديلات على `{newest['name']}`")
    w("")
    log = run("git", "log", "-12", "--format=%cI%x1f%h%x1f%s", f"origin/{newest['name']}", ok_fail=True) or ""
    for line in log.strip().splitlines():
        d, h, s = line.split("\x1f", 2)
        w(f"- {cairo(d)} · `{h}` · {md(s)}")
    w("")

    if untested:
        w(f"## مستنية تجربة على موبايل علي (من `problems.md` في `{newest['name']}`)")
        w("")
        for n, t in untested:
            w(f"- #{n} {md(t)}")
        w("")

    w("---")
    w("قواعد تحديث التوثيق: `docs/HANDOFF.md` ← قسم «0) ابدأ من هنا». السكربت: `.github/scripts/update_status.py`.")

    with open(out_path, "w", encoding="utf-8") as f:
        f.write("\n".join(L) + "\n")

    msg = push_check() if os.environ.get("EVENT") == "push" else None
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if msg:
        print(f"::warning title=التوثيق مااتحدّثش::{msg}")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            if msg:
                f.write(f"> ⚠️ {msg}\n\n")
            f.write("\n".join(L) + "\n")


if __name__ == "__main__":
    main()
