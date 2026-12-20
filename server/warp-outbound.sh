#!/usr/bin/env bash
# 2.99.23 (problems.md #73): خدمات Xray على السيرفر تطلّع النت للمواقع عبر Cloudflare WARP (مجاني)
# بدل عنوان Contabo — عشان صفحات «إجراء التحقق من الأمان» بتاعة Cloudflare (وتحقق جوجل) ماتطلعش.
#
#  • الحساب المجاني بيتعمل بـ wgcf (مرة واحدة)، والاتصال بـ WARP بمحرّك WireGuard اللي جوه Xray نفسه
#    (مفيش خدمة زيادة على السيرفر) — TCP وUDP الاتنين.
#  • احتياطي تلقائي: Xray بيفحص WARP كل دقيقة، ولو وقع الترافيك بيخرج مباشرة زي الأول لحد ما يرجع.
#  • الخدمات: xray-reality، xray-xhttp، xray (الأساسي — VLESS/Trojan/… عبر Cloudflare).
#    Hysteria2 وAmneziaWG مش داخلين (لسه).
#  • ⚠ لو شغّلت setup-reality.sh أو setup-xhttp.sh تاني، بيكتبوا الإعداد من جديد ← شغّل السكربت ده تاني بعدهم.
#
# تشغيل:
#   bash warp-outbound.sh --test     ← يجهّز WARP ويجرّبه بس (من غير ما يلمس الخدمات) ويقول المواقع هتشوف أنهي عنوان
#   bash warp-outbound.sh            ← التجربة، ولو نجحت يضيف WARP للخدمات ويعيد تشغيلها
#   bash warp-outbound.sh --status   ← أنهي خدمة عليها WARP، وتجربة سريعة
#   bash warp-outbound.sh --revert   ← يشيل WARP من الخدمات ويرجّعها زي ما كانت
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }

MODE="${1:-apply}"
DIR=/usr/local/etc/warp
PROFILE="$DIR/wgcf-profile.conf"
TEST_PORT=40123
# xray-reality في الآخر: لو إنت داخل على السيرفر عبر Reality، إعادة تشغيله بتقطع اتصالك ثانية
CONFIGS="/usr/local/etc/xray/config.json:xray /usr/local/etc/xray-xhttp/config.json:xray-xhttp /usr/local/etc/xray-reality/config.json:xray-reality"
LOG=/root/warp-outbound.log

# التنفيذ والرجوع بيعيدوا تشغيل الخدمات — لو إنت داخل عبر النفق، الـ SSH بيقفل والسكربت كان بيموت معاه في النص
# (اتشاف 2026-12-20). فبنكمّل في الخلفية بعيد عن جلسة الـ SSH، والناتج في $LOG
if { [ "$MODE" = apply ] || [ "$MODE" = --revert ]; } && [ -z "${WARP_BG:-}" ]; then
  WARP_BG=1 setsid nohup bash "$0" "$MODE" > "$LOG" 2>&1 < /dev/null &
  echo "⏳ شغّال في الخلفية (لو اتصالك قطع ثواني ده طبيعي)."
  echo "   بعد دقيقة:  cat $LOG"
  exit 0
fi
mkdir -p "$DIR"; chmod 700 "$DIR"
XRAY=$(command -v xray) || { echo "❌ Xray مش متسطّب"; exit 1; }
command -v python3 >/dev/null || { echo "❌ محتاج python3"; exit 1; }

# ---- تعديل إعداد Xray (إضافة/شيل WARP) — نفس الكود للتطبيق والرجوع ----
patch() {  # $1 = add|remove  $2 = ملف الإعداد  (الطريقة من $DIR/mode: balancer أو fixed)
  python3 - "$1" "$2" "$DIR/outbound.json" "$(cat "$DIR/mode" 2>/dev/null || echo balancer)" <<'PY'
import json, sys
op, path, ob_path, mode = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
c = json.load(open(path))
obs = [o for o in c.get("outbounds", []) if o.get("tag") != "warp"]
r = c.setdefault("routing", {})
rules = [x for x in r.get("rules", []) if x.get("balancerTag") != "warp-or-direct" and x.get("ruleTag") != "warp-or-direct"]
bal = [b for b in r.get("balancers", []) if b.get("tag") != "warp-or-direct"]
c.pop("observatory", None) if (c.get("observatory") or {}).get("subjectSelector") == ["warp"] else None
if op == "add":
    if not any(o.get("tag") == "direct" for o in obs):
        obs.insert(0, {"protocol": "freedom", "tag": "direct"})
    obs.append(json.load(open(ob_path)))
    # بعد قواعد الحجب الموجودة: كل الباقي يروح WARP
    if mode == "fixed":   # الفحص الاحتياطي مابيشتغلش على السيرفر ده ← WARP على طول (من غير رجوع تلقائي)
        rules.append({"type": "field", "network": "tcp,udp", "outboundTag": "warp", "ruleTag": "warp-or-direct"})
    else:                 # ولو WARP واقع (حسب الفحص كل دقيقة) يروح direct
        rules.append({"type": "field", "network": "tcp,udp", "balancerTag": "warp-or-direct", "ruleTag": "warp-or-direct"})
        bal.append({"tag": "warp-or-direct", "selector": ["warp"], "fallbackTag": "direct"})
        c["observatory"] = {"subjectSelector": ["warp"], "probeUrl": "https://www.cloudflare.com/cdn-cgi/trace",
                            "probeInterval": "60s", "enableConcurrency": False}
c["outbounds"] = obs
r["rules"] = rules
if bal: r["balancers"] = bal
else: r.pop("balancers", None)
json.dump(c, open(path, "w"), indent=2, ensure_ascii=False)
PY
}

has_warp() { grep -q '"warp-or-direct"' "$1" 2>/dev/null; }

status() {
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || { echo "  $u: (مش موجود)"; continue; }
    if has_warp "$f"; then echo "  $u: WARP ✓ ($(systemctl is-active "$u" 2>/dev/null))"; else echo "  $u: مباشر (من غير WARP)"; fi
  done
}

if [ "$MODE" = --revert ]; then
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] && has_warp "$f" || continue
    cp -a "$f" "$f.bak-warp-$(date +%s)"
    patch remove "$f"
    $XRAY run -test -c "$f" >/dev/null || { echo "❌ إعداد $u بعد الرجوع فيه مشكلة — رجّعت النسخة"; cp -a "$(ls -t "$f".bak-warp-* | head -1)" "$f"; continue; }
    systemctl restart "$u" && echo "↩ $u رجع مباشر"
  done
  status; exit 0
fi

# ---- 1) wgcf + حساب WARP مجاني (مرة واحدة) ----
if [ ! -f "$PROFILE" ]; then
  if ! command -v wgcf >/dev/null; then
    ARCH=$(uname -m); case "$ARCH" in x86_64) A=amd64;; aarch64) A=arm64;; *) echo "❌ معمارية $ARCH مش مدعومة"; exit 1;; esac
    URL=$(curl -fsSL https://api.github.com/repos/ViRb3/wgcf/releases/latest | grep -o "https://[^\"]*linux_${A}\"" | tr -d '"' | head -1)
    [ -n "$URL" ] || { echo "❌ مقدرتش ألاقي wgcf"; exit 1; }
    curl -fsSL "$URL" -o /usr/local/bin/wgcf && chmod +x /usr/local/bin/wgcf
  fi
  ( cd "$DIR" && wgcf register --accept-tos >/dev/null && wgcf generate >/dev/null )
  chmod 600 "$DIR"/*
  echo "✓ حساب WARP مجاني اتعمل"
else
  echo "✓ حساب WARP موجود (بيتستخدم نفسه)"
fi

# ---- 2) WireGuard outbound لـ Xray من الملف ----
python3 - "$PROFILE" "$DIR/outbound.json" <<'PY'
import json, re, sys
t = open(sys.argv[1]).read()
def g(k): m = re.search(r"^\s*%s\s*=\s*(.+)$" % k, t, re.M); return m.group(1).strip() if m else ""
addrs = [a.strip() for a in ",".join(re.findall(r"^\s*Address\s*=\s*(.+)$", t, re.M)).split(",") if a.strip()]
ob = {"protocol": "wireguard", "tag": "warp", "settings": {
    # ForceIPv6v4: IPv6 الأول — على السيرفر ده IPv4 جوه WARP مابيردش (2026-12-20: التجربة طلعت IPv6 والفحص على IPv4 فشل)
    # noKernelTun: كل خدمة Xray بتعمل WireGuard جوه نفسها (من غير واجهة wg0 في النظام) — من غيره الـ 3 خدمات
    # بيتخانقوا على نفس الواجهة، وكمان مش محتاجين صلاحيات شبكة زيادة
    "secretKey": g("PrivateKey"), "address": addrs, "mtu": 1280, "domainStrategy": "ForceIPv6v4", "noKernelTun": True,
    "peers": [{"publicKey": g("PublicKey"), "endpoint": g("Endpoint") or "engage.cloudflareclient.com:2408",
               "allowedIPs": ["0.0.0.0/0", "::/0"], "keepAlive": 25}]}}
assert ob["settings"]["secretKey"] and ob["settings"]["peers"][0]["publicKey"], "profile parse failed"
json.dump(ob, open(sys.argv[2], "w"), indent=2)
PY
chmod 600 "$DIR/outbound.json"

# ---- 3) تجربة: Xray مؤقت (SOCKS محلي ← WARP) ونسأل Cloudflare شايفنا إزاي ----
T=$(mktemp -d)
# نفس شكل إعداد الخدمات (WARP + الفحص الاحتياطي + direct) عشان نعرف الفحص بيشتغل هنا ولا لأ
python3 - "$DIR/outbound.json" "$T/c.json" "$TEST_PORT" <<'PY'
import json, sys
ob = json.load(open(sys.argv[1]))
json.dump({"log": {"loglevel": "info"},
           "inbounds": [{"listen": "127.0.0.1", "port": int(sys.argv[3]), "protocol": "socks", "settings": {"udp": True}}],
           "outbounds": [{"protocol": "freedom", "tag": "direct"}, ob],
           "routing": {"rules": [{"type": "field", "network": "tcp,udp", "outboundTag": "warp"}]},
           "observatory": {"subjectSelector": ["warp"], "probeUrl": "https://www.cloudflare.com/cdn-cgi/trace",
                           "probeInterval": "60s", "enableConcurrency": False}}, open(sys.argv[2], "w"))
PY
$XRAY run -c "$T/c.json" >"$T/log" 2>&1 & XP=$!
for _ in $(seq 1 12); do grep -q "outbound warp is" "$T/log" && break; sleep 1; done
DIRECT=$(curl -4 -fsS --max-time 8 https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null | grep -E '^(ip|warp)=' | tr '\n' ' ' || true)
VIA=$(curl -fsS --max-time 15 --socks5-hostname 127.0.0.1:$TEST_PORT https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null | grep -E '^(ip|warp|colo)=' | tr '\n' ' ' || true)
kill $XP 2>/dev/null || true; wait $XP 2>/dev/null || true
echo "  من غير WARP (Contabo): ${DIRECT:-؟}"
echo "  عبر WARP:              ${VIA:-فشل}"
if ! echo "$VIA" | grep -qE 'warp=(on|plus)'; then
  echo "❌ WARP مااشتغلش من السيرفر — مالمستش أي خدمة. آخر سطور Xray:"; tail -5 "$T/log"; rm -rf "$T"; exit 1
fi
echo "✓ WARP شغّال — المواقع هتشوف عنوان Cloudflare بدل Contabo"
if grep -q "outbound warp is alive" "$T/log"; then
  echo balancer > "$DIR/mode"; echo "✓ الفحص الاحتياطي شغّال — لو WARP وقع، النت يكمّل مباشرة لوحده"
else
  echo fixed > "$DIR/mode"
  echo "⚠ الفحص الاحتياطي مابينجحش هنا — النت هيروح عبر WARP على طول (من غير رجوع تلقائي). السبب من Xray:"
  grep -iE "observ|warp" "$T/log" | grep -v "Using built-in" | tail -3 | sed 's/^/    /'
fi
rm -rf "$T"

if [ "$MODE" = --test ]; then echo "(--test: مالمستش الخدمات)"; status; exit 0; fi
if [ "$MODE" = --status ]; then status; exit 0; fi

# ---- 4) إضافة WARP للخدمات ----
for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
  [ -f "$f" ] || { echo "  $u: مش موجود — اتخطّى"; continue; }
  cp -a "$f" "$f.bak-warp-$(date +%s)"
  patch add "$f"
  if ! $XRAY run -test -c "$f" >/dev/null 2>&1; then
    echo "❌ $u: إعداد Xray الجديد فيه مشكلة — رجّعت النسخة:"; $XRAY run -test -c "$f" 2>&1 | tail -3
    cp -a "$(ls -t "$f".bak-warp-* | head -1)" "$f"; continue
  fi
  systemctl restart "$u" && sleep 1
  if systemctl is-active --quiet "$u"; then echo "✓ $u: WARP مضاف"
  else echo "❌ $u وقف بعد التعديل — رجّعت النسخة"; cp -a "$(ls -t "$f".bak-warp-* | head -1)" "$f"; systemctl restart "$u"; fi
done

echo
status
cat <<EOF

✅ خلصنا. جرّب من الموبايل (متصل بـ Reality) موقع yallakora.com أو:
   https://www.cloudflare.com/cdn-cgi/trace   ← لازم يبان فيه warp=on
للرجوع:  bash $0 --revert
EOF
