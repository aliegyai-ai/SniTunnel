#!/usr/bin/env bash
# =============================================================================
# make-card.sh — "بطاقة السيرفر" للمولّد الذكي في التطبيق
# -----------------------------------------------------------------------------
# بيقرا إعدادات السيرفر لوحده (Xray: VLESS/Trojan/Shadowsocks/VMess على WebSocket،
# XHTTP، Reality، SSH عبر ws80، وDNSTT) ويطبع رابط واحد:
#     snitunnel-card://....
# انسخه والصقه في التطبيق (المختبر ← Auto Setup ← لصق بطاقة السيرفر).
#
# البطاقة فيها UUID وكلمات سر البروتوكولات والمفاتيح العامة — مافيهاش أي مفتاح خاص
# ولا باسورد SSH. ماتنشرش الرابط.
#
# تشغيل:   bash make-card.sh            (بيكتشف الدومين لوحده)
# أو:      bash make-card.sh snitunnel.site
# -----------------------------------------------------------------------------
set -euo pipefail
if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root"; exit 1; fi
command -v python3 >/dev/null || { echo "محتاج python3"; exit 1; }

R="${CARD_ROOT:-}"   # للاختبار بس

LINK="$(python3 - "${1:-}" "$R" 2>/tmp/card-info.txt <<'PY'
import base64, glob, json, os, re, subprocess, sys, time

arg_domain, R = sys.argv[1].strip().lower(), sys.argv[2]
def P(p): return R + p
def sh(c):
    try: return subprocess.run(c, shell=True, capture_output=True, text=True, timeout=15).stdout.strip()
    except Exception: return ""
def active(unit): return sh(f"systemctl is-active {unit} 2>/dev/null") == "active"
def load(p):
    try:
        with open(P(p)) as f: return json.load(f)
    except Exception: return None
def env(p):
    out = {}
    try:
        for line in open(P(p)):
            if "=" in line: k, v = line.strip().split("=", 1); out[k] = v.strip().strip("'\"")
    except Exception: pass
    return out
notes = []

def x25519_pub(priv_hex):
    """المفتاح العام من الخاص (Curve25519 — نفس اللي dnstt بيستخدمه)"""
    p = 2**255 - 19; a24 = 121665
    k = bytearray(bytes.fromhex(priv_hex)); k[0] &= 248; k[31] &= 127; k[31] |= 64
    k = int.from_bytes(k, "little"); x1 = 9; x2, z2, x3, z3, swap = 1, 0, 9, 1, 0
    for t in reversed(range(255)):
        b = (k >> t) & 1; swap ^= b
        if swap: x2, x3, z2, z3 = x3, x2, z3, z2
        swap = b
        A = (x2 + z2) % p; AA = A * A % p; B = (x2 - z2) % p; BB = B * B % p; E = (AA - BB) % p
        C = (x3 + z3) % p; D = (x3 - z3) % p; DA = D * A % p; CB = C * B % p
        x3 = (DA + CB) ** 2 % p; z3 = x1 * (DA - CB) ** 2 % p; x2 = AA * BB % p; z2 = E * (AA + a24 * E) % p
    if swap: x2, x3, z2, z3 = x3, x2, z3, z2
    return (x2 * pow(z2, p - 2, p) % p).to_bytes(32, "little").hex()

# ---------- الدومين ----------
def apex(h):
    parts = h.strip(".").split(".")
    return ".".join(parts[-2:]) if len(parts) >= 2 else h
names = []
for d in glob.glob(P("/etc/letsencrypt/live/*")):
    if os.path.isdir(d): names.append(os.path.basename(d))
for f in [P("/etc/caddy/Caddyfile")]:
    try:
        for m in re.finditer(r"^\s*([a-z0-9.-]+\.[a-z]{2,})(:\d+)?\s*[{,]", open(f).read(), re.M): names.append(m.group(1))
    except Exception: pass
for f in glob.glob(P("/etc/nginx/**/*.conf"), recursive=True) + glob.glob(P("/etc/nginx/sites-enabled/*")):
    try:
        t = open(f).read()
        for m in re.finditer(r"server_name\s+([^;]+);", t): names += m.group(1).split()
        for m in re.finditer(r"^\s*([a-z0-9.-]+\.[a-z]{2,})\s+127\.0\.0\.1:\d+;", t, re.M): names.append(m.group(1))
    except Exception: pass
names = [n.lower() for n in names if re.match(r"^[a-z0-9.-]+\.[a-z]{2,}$", n.lower()) and "microsoft" not in n and not n.startswith("www.")]
counts = {}
for n in names: counts[apex(n)] = counts.get(apex(n), 0) + 1
domain = arg_domain or (max(counts, key=counts.get) if counts else "snitunnel.site")

ip = sh("ip -4 route get 1.1.1.1 2>/dev/null | grep -oE 'src [0-9.]+' | cut -d' ' -f2")
card = {"v": 1, "name": "My Server", "domain": domain, "ip": ip, "at": int(time.time() * 1000)}

# ---------- Xray الأساسي (WebSocket) ----------
cfg_paths = ["/usr/local/etc/xray/config.json", "/etc/xray/config.json"]
ex = sh("systemctl cat xray 2>/dev/null | grep -oE '(-c|-config)[ =][^ ]+' | head -1 | sed -E 's/^-c(onfig)?[ =]//'")
if ex: cfg_paths.insert(0, ex)
xr = next((c for c in (load(p) for p in cfg_paths) if c), None)
if xr:
    for ib in xr.get("inbounds", []):
        proto = ib.get("protocol", ""); st = ib.get("streamSettings", {}) or {}
        if st.get("network", "tcp") not in ("ws", "httpupgrade"): continue
        path = (st.get("wsSettings") or st.get("httpupgradeSettings") or {}).get("path", "")
        s = ib.get("settings", {}) or {}; cl = (s.get("clients") or [{}])[0]
        if proto == "vless" and "vless" not in card and cl.get("id"):
            card["vless"] = {"secret": cl["id"], "path": path or "/vless"}
        elif proto == "vmess" and "vmess" not in card and cl.get("id"):
            card["vmess"] = {"secret": cl["id"], "path": path or "/vmess"}
        elif proto == "trojan" and "trojan" not in card and cl.get("password"):
            card["trojan"] = {"secret": cl["password"], "path": path or "/trojan"}
        elif proto == "shadowsocks" and "ss" not in card:
            m = s.get("method", ""); sp = s.get("password", ""); cp = cl.get("password", "")
            secret = f"{sp}:{cp}" if (m.startswith("2022") and sp and cp) else (cp or sp)
            if secret: card["ss"] = {"secret": secret, "path": path or "/ss", "method": m}
else:
    notes.append("مالقيتش إعدادات Xray الأساسية")

# ---------- XHTTP ----------
if active("xray-xhttp"):
    c = load("/usr/local/etc/xray-xhttp/config.json")
    try:
        ib = c["inbounds"][0]
        card["xhttp"] = {"uuid": ib["settings"]["clients"][0]["id"],
                         "path": ib["streamSettings"].get("xhttpSettings", {}).get("path", "/xh")}
    except Exception: notes.append("XHTTP شغّال بس مقدرتش أقرا إعداداته")

# ---------- Reality ----------
if active("xray-reality"):
    e = env("/usr/local/etc/xray-reality/state.env"); c = load("/usr/local/etc/xray-reality/config.json") or {}
    try:
        ib = c["inbounds"][0]; rs = ib["streamSettings"]["realitySettings"]
        port = 443 if str(ib.get("listen", "")).startswith("127.") else int(ib.get("port", 443))
        if e.get("PUB") and e.get("UUID"):
            card["reality"] = {"uuid": e["UUID"], "pbk": e["PUB"], "sid": e.get("SID", ""),
                               "sni": (rs.get("serverNames") or ["www.microsoft.com"])[0], "port": port}
    except Exception: notes.append("Reality شغّال بس مقدرتش أقرا إعداداته")

# ---------- SSH عبر ws80 ----------
ws80 = active("ws80") or bool(sh("pgrep -f ws80.py"))
if ws80:
    tls = bool(sh("ss -Hltn 'sport = :443' 2>/dev/null"))
    udpgw = 7300 if sh("ss -Hltn 'sport = :7300' 2>/dev/null") else 7300
    card["ssh"] = {"ws": True, "tls": tls, "path": "/", "udpgw": udpgw}
else:
    notes.append("موزّع ws80 مش شغّال — SSH عبر Cloudflare مش هيتضاف")

# ---------- DNS (DNSTT) ----------
if True:
    pid = sh("pgrep -x dnstt-server | head -1")
    if pid:
        try:
            a = open(f"/proc/{pid}/cmdline", "rb").read().split(b"\0")
            a = [x.decode() for x in a if x]; pos = []; kf = ""; i = 1
            while i < len(a):
                x = a[i]
                if x.startswith("-"):
                    k = x.lstrip("-").split("=")[0]
                    v = x.split("=", 1)[1] if "=" in x else (a[i + 1] if i + 1 < len(a) else "")
                    if "=" not in x and k != "gen-key": i += 1
                    if k == "privkey-file": kf = v
                else: pos.append(x)
                i += 1
            cwd = os.readlink(f"/proc/{pid}/cwd")
            kf = kf if kf.startswith("/") else os.path.join(cwd, kf)
            pf = re.sub(r"\.key$", ".pub", kf)
            pk = open(pf).read().strip() if os.path.exists(pf) and pf != kf else ""
            if not pk and os.path.exists(kf):
                kh = open(kf).read().strip()
                if re.fullmatch(r"[0-9a-fA-F]{64}", kh): pk = x25519_pub(kh)
            if pos and pk: card["dns"] = {"engine": "dnstt", "domain": pos[0], "pubkey": pk}
        except Exception: pass

raw = json.dumps(card, separators=(",", ":")).encode()
b64 = base64.urlsafe_b64encode(raw).decode().rstrip("=")
feats = [k for k in ("ssh", "vless", "trojan", "ss", "vmess", "xhttp", "reality", "dns") if k in card]
print("DOMAIN=" + domain, file=sys.stderr)
print("IP=" + ip, file=sys.stderr)
print("FEATURES=" + " ".join(feats), file=sys.stderr)
for n in notes: print("NOTE=" + n, file=sys.stderr)
print("snitunnel-card://" + b64)
PY
)"

echo "════════════════════════════════════════════════════════════"
echo " 📇 بطاقة السيرفر"
echo "════════════════════════════════════════════════════════════"
sed -n 's/^DOMAIN=/ الدومين:     /p; s/^IP=/ الـ IP:      /p; s/^FEATURES=/ البروتوكولات: /p; s/^NOTE=/ ⚠ /p' /tmp/card-info.txt
rm -f /tmp/card-info.txt
echo
echo " انسخ السطر ده كله والصقه في التطبيق:"
echo " (المختبر ← Auto Setup ← لصق بطاقة السيرفر)"
echo "────────────────────────────────────────────────────────────"
echo "$LINK"
echo "────────────────────────────────────────────────────────────"
if command -v qrencode >/dev/null 2>&1; then
  echo " أو امسح الكود ده من موبايل تاني:"
  qrencode -t ANSIUTF8 -m 1 "$LINK"
fi
echo " ⚠ الرابط فيه كلمات سر البروتوكولات — ماتنشروش ولا تبعته لحد."
echo "════════════════════════════════════════════════════════════"
