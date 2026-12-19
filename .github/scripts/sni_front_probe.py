#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
فحص «تمويه الـ SNI» (SNI fronting) — تشخيص فقط، لا يلمس الخادم ولا يكتب أي سر.

الفكرة: نكلّم عنوان Cloudflare مشترك، ونكتب في مصافحة TLS اسمًا (SNI) غير
الاسم اللي بنطلبه في ترويسة HTTP (Host). السؤال: هل Cloudflare توصّل الطلب
حسب الـ Host (فالتمويه ينفع)، ولا ترفض اختلاف SNI/Host بـ 403 (فالتمويه ميت)؟

كل حالة = (وصف, SNI, Host, سري؟). السري ما بيتطبعش في السجل (الريبو عام).
النتيجة بتطلع في ملخّص Actions. مفيش IP أو دومين سرّي بيتكتب في الريبو.

بيئة التشغيل:
  CF_IP      عنوان Cloudflare مشترك نكلّمه (عام — مش سر)
  CAMO_SNI   اسم التمويه (دومين عام وراء Cloudflare)
  PUBLIC_HOST  دومين عام تاني وراء Cloudflare (لاختبار التوجيه حسب Host)
  SERVER_DOMAIN  (اختياري) دومين خادمك — لو موجود بنعمل المرحلة 2؛ ما بيتطبعش
"""
import os, socket, ssl, sys

CONNECT_TIMEOUT = 6
READ_TIMEOUT = 6


def fetch(ip: str, sni: str, host: str, path: str = "/"):
    """مصافحة TLS بـ SNI معيّن، وطلب HTTP/1.1 بـ Host معيّن. يرجّع dict بالنتيجة."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE  # تشخيص توجيه، مش تحقق شهادة
    try:
        raw = socket.create_connection((ip, 443), CONNECT_TIMEOUT)
    except Exception as e:
        return {"tls": False, "err": f"TCP: {type(e).__name__}"}
    try:
        raw.settimeout(READ_TIMEOUT)
        s = ctx.wrap_socket(raw, server_hostname=sni)
    except Exception as e:
        raw.close()
        return {"tls": False, "err": f"TLS: {type(e).__name__}"}
    try:
        cert_cn = ""
        try:
            der = s.getpeercert(binary_form=True)
            cert_cn = "present" if der else ""
        except Exception:
            pass
        req = (f"GET {path} HTTP/1.1\r\nHost: {host}\r\n"
               f"User-Agent: sni-probe\r\nAccept: */*\r\nConnection: close\r\n\r\n")
        s.sendall(req.encode())
        buf = b""
        while len(buf) < 16384:
            try:
                chunk = s.recv(4096)
            except Exception:
                break
            if not chunk:
                break
            buf += chunk
        s.close()
    except Exception as e:
        try:
            s.close()
        except Exception:
            pass
        return {"tls": True, "err": f"HTTP: {type(e).__name__}", "cert": cert_cn}

    text = buf.decode("latin-1", "replace")
    head, _, body = text.partition("\r\n\r\n")
    lines = head.split("\r\n")
    status = lines[0] if lines else ""
    hdr = {}
    for ln in lines[1:]:
        k, _, v = ln.partition(":")
        hdr[k.strip().lower()] = v.strip()
    sig = " ".join(body.split())[:200]
    return {
        "tls": True, "cert": cert_cn, "status": status,
        "server": hdr.get("server", ""), "cf_ray": hdr.get("cf-ray", ""),
        "cf_mitigated": hdr.get("cf-mitigated", ""), "sig": sig,
    }


def verdict(r: dict) -> str:
    if not r.get("tls"):
        return f"✗ ما قامتش المصافحة ({r.get('err','')})"
    if "err" in r:
        return f"⚠ مصافحة تمّت بس الطلب فشل ({r['err']})"
    st = r.get("status", "")
    code = ""
    parts = st.split()
    if len(parts) >= 2:
        code = parts[1]
    cf = "cf-ray ✓" if r.get("cf_ray") else "cf-ray ✗"
    low = (r.get("sig", "") + " " + st).lower()
    if "error 1003" in low or "direct ip access" in low:
        tag = "رفض عنوان مباشر (1003)"
    elif "error 1004" in low or "host not" in low or "not configured" in low:
        tag = "الـ Host غير معرّف (1004)"
    elif code == "403" and r.get("cf_mitigated"):
        tag = "محجوب (cf-mitigated)"
    elif code in ("403",):
        tag = "403 (غالبًا رفض تمويه)"
    elif code in ("200", "101", "400", "404", "426", "502", "530"):
        tag = f"عدّى ({code})"
    else:
        tag = code or "?"
    return f"{tag} · {cf}"


def main():
    ip = os.environ.get("CF_IP", "").strip()
    camo = os.environ.get("CAMO_SNI", "").strip()
    pub = os.environ.get("PUBLIC_HOST", "").strip()
    srv = os.environ.get("SERVER_DOMAIN", "").strip()
    if not ip or not camo or not pub:
        print("::error::CF_IP / CAMO_SNI / PUBLIC_HOST مطلوبين")
        sys.exit(1)

    # (وصف, SNI, Host, سري؟)
    cases = [
        ("أ · مرجع: اسم عام = Host نفسه", pub, pub, False),
        ("ب · التمويه: SNI تمويه ≠ Host عام", camo, pub, False),
        ("ج · عكس: SNI عام ≠ Host تمويه", pub, camo, False),
    ]
    stage2 = bool(srv)
    if stage2:
        cases += [
            ("د · خادمك مرجع: SNI = Host = خادمك", srv, srv, True),
            ("هـ · تمويه لخادمك: SNI تمويه ≠ Host خادمك", camo, srv, True),
        ]

    out = []
    out.append("# فحص تمويه الـ SNI")
    out.append("")
    out.append(f"عنوان Cloudflare: `{ip}` · اسم التمويه: `{camo}`")
    out.append("")
    out.append("| الحالة | SNI | Host | النتيجة | Server | توقيع الرد |")
    out.append("|---|---|---|---|---|---|")
    for desc, sni, host, secret in cases:
        r = fetch(ip, sni, host)
        v = verdict(r)
        if secret:
            sni_s, host_s = "«سري»", "«سري»"
            sig = "(مخفي — سري)"
        else:
            sni_s, host_s = f"`{sni}`", f"`{host}`"
            sig = (r.get("sig", "") or r.get("err", "")).replace("|", "\\|")[:80]
        srv_s = r.get("server", "").replace("|", "\\|")
        out.append(f"| {desc} | {sni_s} | {host_s} | {v} | {srv_s} | {sig} |")
        print(f"[{desc}] -> {v}")

    out.append("")
    out.append("**كيف نقرأ:** لو «ب» عدّى (cf-ray ✓ و200/101/404/426) زي «أ» "
               "ومختلف عن «ج» ← Cloudflare بتوصّل حسب الـ Host، فالتمويه ممكن. "
               "لو «ب» رجّع 403/1003/1004 ← التمويه مرفوض من Cloudflare.")
    if stage2:
        out.append("")
        out.append("**المرحلة 2:** لو «هـ» وصل لخادمك زي «د» ← التمويه بيوصّل لـ Xray بتاعك فعلاً.")

    summary = "\n".join(out)
    path = os.environ.get("GITHUB_STEP_SUMMARY")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write(summary + "\n")
    print("\n" + summary)


if __name__ == "__main__":
    main()
