#!/usr/bin/env bash
# تهدية الفيديو على الخادم (problems.md #99) — الخادم بيبعت الفيديو على قد المشاهدة، فباقة الموبايل بتتوفّر.
#
# بيعمل إيه:
#   1) بينزّل shaper (native/shaper) من إصدارات GitHub بتاعة المشروع، ويتأكد من الـ sha256.
#   2) خدمة video-shaper: SOCKS على 127.0.0.1 بمنفذ لكل خدمة (يوتيوب 7450، تيك توك 7451، فيسبوك 7452).
#   3) خدمات Xray التلاتة: نطاقات الفيديو بس بتعدّي من المنظّم (قبل قاعدة warp-skip-heavy). الباقي زي ما هو.
#      لو المنظّم وقع، Xray بيرجّع الفيديو للطريق المباشر لوحده (فحص كل دقيقة).
#   مابيفكّش أي تشفير ومابيسجّلش أسماء المواقع — بيعدّ الميجا بس.
#
# التركيب:
#   bash video-shaper.sh                  ← يوتيوب وتيك توك على 1500 كيلوبت (في الخلفية — Xray بيعيد التشغيل ثانية)
# بعد التركيب (من أي مكان على الخادم):
#   video-shaper --status                 ← الحالة + كام ميجا لكل خدمة (قراءة بس)
#   video-shaper --off  /  --on           ← إيقاف وتشغيل فوري من غير قطع
#   video-shaper --speed 1000 [youtube]   ← السرعة بالكيلوبت، لكل الخدمات أو لخدمة واحدة، من غير قطع
#   video-shaper --zero                   ← يصفّر عدّاد الميجا (قبل أي قياس)
#   video-shaper --facebook on|off        ← فيسبوك وإنستجرام (مقفول في الأول: الصور ممكن تبطأ)
#   video-shaper --revert                 ← يشيل كل حاجة ويرجّع Xray زي ما كان
set -euo pipefail

REPO=aliegyai-ai/SniTunnel
ASSET=shaper-linux-amd64
BIN=/usr/local/bin/snitunnel-shaper
CMD=/usr/local/sbin/video-shaper
DIR=/usr/local/etc/video-shaper
CONF=$DIR/config.json
UNIT=/etc/systemd/system/video-shaper.service
STATS=/run/video-shaper/stats.json
LOG=/root/video-shaper.log
KEEPER_OUT=7444
# xray-reality في الآخر: لو إنت داخل على الخادم عبر Reality، إعادة تشغيله بتقطع اتصالك ثانية
CONFIGS="/usr/local/etc/xray/config.json:xray /usr/local/etc/xray-xhttp/config.json:xray-xhttp /usr/local/etc/xray-reality/config.json:xray-reality"
MODE="${1:-apply}"

# ---- تعديل إعداد Xray (نفس الكود للتركيب والرجوع والاختبار في CI) ----
# بيطبع changed أو same — «same» يعني مفيش داعي لإعادة تشغيل
patch() {  # $1 = add|remove  $2 = ملف إعداد Xray  $3 = إعداد المنظّم (لـ add)
  python3 - "$1" "$2" "${3:-}" <<'PY'
import copy, json, sys
op, path, conf = sys.argv[1:4]
DOMAINS = {
    "youtube": ["domain:googlevideo.com"],
    "tiktok": ["domain:tiktokv.com", "domain:tiktokcdn.com"],
    "facebook": ["domain:fbcdn.net", "domain:cdninstagram.com"],
}
c = json.load(open(path))
before = copy.deepcopy(c)
mine = lambda t: (t or "").startswith("video-")
r = c.setdefault("routing", {})
obs = [o for o in c.get("outbounds", []) if not mine(o.get("tag"))]
rules = [x for x in r.get("rules", []) if not mine(x.get("ruleTag"))]
bal = [b for b in r.get("balancers", []) if not mine(b.get("tag"))]
ob = c.get("observatory")
if ob and any(mine(s) for s in ob.get("subjectSelector", [])):
    ob["subjectSelector"] = [s for s in ob["subjectSelector"] if not mine(s)]
    ob["enableConcurrency"] = False   # زي ما warp-outbound.sh بيكتبه
keeper = [i for i in c.get("inbounds", []) if i.get("tag") == "keeper-out"]
for i in keeper:
    i.pop("sniffing", None)
if op == "add":
    services = json.load(open(conf))["services"]
    # مخارج بتاعتنا كلها (video-…) عشان الرجوع يشيلها بالظبط، وفي الآخر عشان المخرج الافتراضي مايتغيّرش
    obs += [{"protocol": "freedom", "tag": "video-direct"}, {"protocol": "blackhole", "tag": "video-block"}]
    # QUIC (UDP) لنطاقات الفيديو بس بيتقفل ← التطبيق بيرجع لـ TCP اللي بيعدّي من المنظّم
    new = [{"type": "field", "ruleTag": "video-quic", "network": "udp", "outboundTag": "video-block",
            "domain": [d for s in services for d in DOMAINS[s["name"]]]}]
    for s in services:
        tag = "video-" + s["name"]
        obs.append({"protocol": "socks", "tag": tag,
                    "settings": {"servers": [{"address": "127.0.0.1", "port": s["port"]}]}})
        new.append({"type": "field", "ruleTag": tag, "network": "tcp", "domain": DOMAINS[s["name"]], "balancerTag": tag + "-or-direct"})
        bal.append({"tag": tag + "-or-direct", "selector": [tag], "fallbackTag": "video-direct"})
    at = next((n for n, x in enumerate(rules) if x.get("ruleTag") in ("warp-skip-heavy", "warp-or-direct")), len(rules))
    rules[at:at] = new
    if not ob:
        ob = c["observatory"] = {"subjectSelector": [], "probeUrl": "https://www.cloudflare.com/cdn-cgi/trace", "probeInterval": "60s"}
    ob["subjectSelector"] = ob.get("subjectSelector", []) + ["video-" + s["name"] for s in services]
    # من غيرها Xray بيفحص مخرج واحد كل دقيقة بالدور ← الرجوع التلقائي (بتاع WARP كمان) كان هياخد 3 دقايق أو أكتر
    ob["enableConcurrency"] = True
    # الجلسة الدائمة: لو الموبايل بعت عنوان رقمي (DNS مخصص) الاسم بيتعرف من أول الاتصال — للتوجيه بس
    for i in keeper:
        i["sniffing"] = {"enabled": True, "destOverride": ["http", "tls"], "routeOnly": True}
elif ob is not None and not ob.get("subjectSelector"):
    c.pop("observatory")
c["outbounds"], r["rules"] = obs, rules
if bal: r["balancers"] = bal
else: r.pop("balancers", None)
if c == before:
    print("same")
else:
    json.dump(c, open(path, "w"), indent=2, ensure_ascii=False)
    print("changed")
PY
}
has_video() { grep -q '"ruleTag": "video-' "$1" 2>/dev/null; }

# ---- إعداد المنظّم ----
conf() {  # init | on | off | speed <kbps> [خدمة] | facebook on|off | ports
  python3 - "$CONF" "$@" <<'PY'
import json, os, sys
path, op, args = sys.argv[1], sys.argv[2], sys.argv[3:]
DEFAULTS = {"youtube": {"port": 7450, "free_kb": 0}, "tiktok": {"port": 7451, "free_kb": 0}, "facebook": {"port": 7452, "free_kb": 1024}}
make = lambda n, kbps=1500: {"name": n, "port": DEFAULTS[n]["port"], "kbps": kbps, "burst_kb": 1024, "free_kb": DEFAULTS[n]["free_kb"]}
c = json.load(open(path)) if os.path.exists(path) else {"on": True, "services": [make("youtube"), make("tiktok")]}
names = [s["name"] for s in c["services"]]
if op == "ports":
    print(*[f'{s["name"]}:{s["port"]}' for s in c["services"]]); sys.exit()
elif op in ("on", "off"):
    c["on"] = op == "on"
elif op == "speed":
    if not args or not args[0].isascii() or not args[0].isdigit() or not 100 <= int(args[0]) <= 1000000:
        sys.exit("❌ السرعة بالكيلوبت، من 100 لـ 1000000 — مثلاً: video-shaper --speed 1000")
    if len(args) > 1 and args[1] not in names:
        sys.exit("❌ الخدمة مش موجودة. الموجود: " + "، ".join(names))
    for s in c["services"]:
        if len(args) < 2 or s["name"] == args[1]: s["kbps"] = int(args[0])
elif op == "facebook":
    c["services"] = [s for s in c["services"] if s["name"] != "facebook"] + ([make("facebook")] if args[0] == "on" else [])
elif op != "init":
    sys.exit("conf: " + op)
tmp = path + ".tmp"
with open(tmp, "w") as f: json.dump(c, f, indent=2)
os.chmod(tmp, 0o644); os.replace(tmp, path)
PY
}

# CI بس: يعدّل ملف إعداد من غير أي حاجة تانية (الاختبار بـ Xray حقيقي)
if [ "$MODE" = --patch ]; then patch "$2" "$3" "${4:-}"; exit 0; fi

[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }
command -v python3 >/dev/null || { echo "❌ محتاج python3"; exit 1; }
installed() { [ -x "$BIN" ] && [ -f "$CONF" ]; }
need_installed() { installed || { echo "❌ تهدية الفيديو مش متركّبة — شغّل: bash video-shaper.sh"; exit 1; }; }

# المنظّم بيوصّل للنت؟ (من غير Xray) — طلب صغير لكل خدمة
selftest() {
  local e ok=0
  for e in $(conf ports); do
    if curl -fsS -o /dev/null --max-time 12 --noproxy '' --socks5-hostname "127.0.0.1:${e##*:}" https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null
    then echo "  فحص ✓ ${e%%:*}: المنظّم بيوصّل للنت"; else echo "  فحص ✗ ${e%%:*}: المنظّم مابيوصّلش"; ok=1; fi
  done
  return $ok
}

yt_bytes() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["services"]["youtube"]["bytes"])' "$STATS" 2>/dev/null || echo 0; }
# الطريق الكامل: keeper ← Xray ← المنظّم ← خادم فيديو يوتيوب. أي رد من جوجل كفاية، المهم العدّاد يزيد
route_test() {
  grep -q "127.0.0.1:$KEEPER_OUT " <<< "$(ss -ltn 2>/dev/null)" || { echo "  الطريق الكامل: مااتفحصش (الجلسة الدائمة مش متركّبة على الخادم)"; return 0; }
  local a b; a=$(yt_bytes)
  curl -sS -o /dev/null --max-time 12 --noproxy '' --socks5-hostname 127.0.0.1:$KEEPER_OUT https://redirector.googlevideo.com/generate_204 2>/dev/null || true
  sleep 3; b=$(yt_bytes)
  if [ "$b" -gt "$a" ]; then echo "  فحص ✓ فيديو يوتيوب بيعدّي من المنظّم"
  else echo "  فحص ✗ فيديو يوتيوب مابيعدّيش من المنظّم"; return 1; fi
}

status() {
  need_installed
  echo "video-shaper: $(systemctl is-active video-shaper 2>/dev/null || true)"
  python3 - "$CONF" "$STATS" <<'PY'
import json, sys, time
c = json.load(open(sys.argv[1]))
print("  التهدية:", "شغّالة ✓" if c["on"] else "متوقفة (الفيديو بسرعته العادية، والعدّاد شغّال)")
try: st = json.load(open(sys.argv[2]))
except Exception: st = None
for s in c["services"]:
    n = st and st["services"].get(s["name"])
    used = f'{n["bytes"] / 1e6:.1f} ميجا · {n["conns"]} اتصال مفتوح' if n else "العدّاد مش متاح"
    print(f'  {s["name"]}: {s["kbps"]} كيلوبت · {used}')
if st: print(f'  العدّاد من {(time.time() - st["since"]) / 60:.0f} دقيقة (للتصفير: video-shaper --zero)')
PY
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || { echo "  $u: (مش موجود)"; continue; }
    if has_video "$f"; then echo "  $u: الفيديو عبر المنظّم ✓ ($(systemctl is-active "$u" 2>/dev/null || true))"
    else echo "  $u: ✗ الفيديو مابيعدّيش من المنظّم — شغّل: video-shaper --repatch"; fi
  done
}

reload() {  # بيتأكد إن الإعداد سليم، وبيطبّقه من غير قطع
  "$BIN" -config "$CONF" -check >/dev/null || exit 1
  systemctl reload video-shaper && sleep 3
}

case "$MODE" in
  apply|--revert|--repatch) ;;
  --facebook) [ "${2:-}" = on ] || [ "${2:-}" = off ] || { echo "❌ video-shaper --facebook on  أو  off"; exit 1; }; need_installed ;;
  --status) status; route_test || true; exit 0 ;;
  --on|--off) need_installed; conf "${MODE#--}"; reload; status; exit 0 ;;
  --speed) need_installed; conf speed "${@:2}"; reload; status; exit 0 ;;
  --zero) need_installed; systemctl kill -s USR1 video-shaper; sleep 1; echo "✓ العدّاد اتصفّر"; exit 0 ;;
  *) echo "❌ أمر مش معروف: $MODE"; sed -n '/^# التركيب:/,/--revert/p' "$0"; exit 1 ;;
esac

# اللي بيعيد تشغيل Xray بيكمّل في الخلفية: لو إنت داخل عبر النفق، الـ SSH بيقفل والسكربت كان هيموت في النص
# (نفس طريقة warp-outbound.sh). السكربتات التانية بتناديه بـ VIDEO_BG=1 عشان يستنوه.
if [ -z "${VIDEO_BG:-}" ]; then
  [ -f "$0" ] || { echo "❌ نزّل السكربت في ملف الأول وشغّله (مش عن طريق bash <(...))"; exit 1; }
  VIDEO_BG=1 setsid nohup bash "$0" "$@" > "$LOG" 2>&1 < /dev/null &
  echo "⏳ شغّال في الخلفية (لو اتصالك قطع ثواني ده طبيعي)."
  echo "   بعد دقيقة:  cat $LOG"
  exit 0
fi

XRAY=$(command -v xray) || { echo "❌ Xray مش متسطّب"; exit 1; }

apply_xray() {  # $1 = add|remove
  local e f u b res
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || continue
    b="$f.bak-video-$(date +%s)"
    cp -a "$f" "$b"
    if ! res=$(patch "$1" "$f" "$CONF"); then echo "❌ $u: التعديل فشل — رجّعت النسخة"; cp -a "$b" "$f"; continue; fi
    if [ "$res" = same ]; then rm -f "$b"; echo "✓ $u: مفيش تغيير"; continue; fi
    if ! $XRAY run -test -c "$f" >/dev/null 2>&1; then
      echo "❌ $u: إعداد Xray الجديد فيه مشكلة — رجّعت النسخة:"; $XRAY run -test -c "$f" 2>&1 | tail -3 || true
      cp -a "$b" "$f"; continue
    fi
    systemctl restart "$u" || true
    sleep 1
    if systemctl is-active --quiet "$u"; then echo "✓ $u: $([ "$1" = add ] && echo 'الفيديو بيعدّي من المنظّم' || echo 'رجع زي ما كان')"
    else echo "❌ $u وقف بعد التعديل — رجّعت النسخة"; cp -a "$b" "$f"; systemctl restart "$u" || true; fi
  done
}

if [ "$MODE" = --repatch ]; then   # بعد أي سكربت بيكتب إعداد Xray من جديد
  need_installed
  systemctl is-active --quiet video-shaper || { echo "⚠ المنظّم مش شغّال — سيبت الفيديو على طريقه العادي"; exit 0; }
  apply_xray add; exit 0
fi

if [ "$MODE" = --revert ]; then    # Xray الأول، وبعدين المنظّم — فالفيديو مايقفش
  apply_xray remove
  systemctl disable --now video-shaper >/dev/null 2>&1 || true
  rm -f "$UNIT" "$BIN" "$CMD"; rm -rf "$DIR"
  systemctl daemon-reload
  echo "↩ تهدية الفيديو اتشالت"
  exit 0
fi

# ---- 1) shaper من إصدارات GitHub ----
if [ "$MODE" = apply ]; then
  case "$(uname -m)" in x86_64) ;; *) echo "❌ المعمارية $(uname -m) — shaper متبني لـ amd64 بس"; exit 1;; esac
  T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
  if [ -n "${SHAPER_LOCAL:-}" ]; then   # CI بس: النسخة اللي لسه متبنية (قبل ما تتنشر)
    install -m 0755 "$SHAPER_LOCAL" "$BIN"
    echo "✓ shaper من ملف محلي (اختبار)"
  else
    API=$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=30")
    URL=$(echo "$API" | grep -o "https://[^\"]*/$ASSET\"" | tr -d '"' | head -1 || true)
    [ -n "$URL" ] || { echo "❌ مالقيتش $ASSET في إصدارات $REPO"; exit 1; }
    curl -fsSL "$URL" -o "$T/shaper"
    curl -fsSL "$URL.sha256" -o "$T/shaper.sha256"
    ( cd "$T" && echo "$(awk '{print $1}' shaper.sha256)  shaper" | sha256sum -c - >/dev/null 2>&1 ) || { echo "❌ sha256 مش مطابق — ماركّبتش"; exit 1; }
    install -m 0755 "$T/shaper" "$BIN"
    echo "✓ shaper اتنزّل من $(echo "$URL" | sed 's#.*/download/\([^/]*\)/.*#\1#') (sha256 مطابق)"
  fi
  [ "$(readlink -f "$0")" = "$CMD" ] || install -m 0755 "$0" "$CMD"
fi

# ---- 2) الخدمة ----
mkdir -p "$DIR"; chmod 755 "$DIR"
if [ "$MODE" = --facebook ]; then
  # الإيقاف: Xray يسيب المنفذ الأول وبعدين المنظّم يقفله. التشغيل: العكس.
  conf facebook "$2"
  if [ "$2" = off ]; then apply_xray add; fi
else conf init; fi
"$BIN" -config "$CONF" -check
cat > "$UNIT" <<EOF
[Unit]
Description=تهدية الفيديو (SniTunnel)
After=network-online.target
Wants=network-online.target
StartLimitIntervalSec=0

[Service]
ExecStart=$BIN -config $CONF -stats $STATS
ExecReload=/bin/kill -HUP \$MAINPID
Restart=always
RestartSec=1
RuntimeDirectory=video-shaper
DynamicUser=yes
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
CapabilityBoundingSet=
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable video-shaper >/dev/null 2>&1
systemctl restart video-shaper
sleep 2
# الفحص قبل ما نلمس Xray: لو المنظّم مابيوصّلش، الفيديو يفضل على طريقه العادي
if ! selftest; then
  echo "❌ المنظّم مش شغّال صح — مالمستش Xray. آخر سطور:"
  journalctl -u video-shaper -n 5 --no-pager 2>/dev/null | tail -5 || true
  # أول تركيب وفشل: مانسيبش خدمة مش مستخدمة (لو كان متركّب قبل كده، الرجوع التلقائي في Xray بيغطّيه)
  used=""; for e in $CONFIGS; do if has_video "${e%%:*}"; then used=1; fi; done
  if [ -z "$used" ]; then
    systemctl disable --now video-shaper >/dev/null 2>&1 || true
    rm -f "$UNIT" "$BIN" "$CMD"; rm -rf "$DIR"; systemctl daemon-reload
  fi
  exit 1
fi

# ---- 3) Xray ----
apply_xray add
sleep 2
echo
status
route_test || true
miss=""
for e in $CONFIGS; do f=${e%%:*}
  if [ -f "$f" ] && ! has_video "$f"; then miss="$miss ${e##*:}"; fi
done
if [ -n "$miss" ]; then
  echo; echo "⚠ التهدية ماتركّبتش على:$miss — إعدادها رجع زي ما كان والفيديو فيها على طريقه العادي. ابعت السطور اللي فوق."
  exit 1
fi
cat <<EOF

✅ خلصنا. افتح يوتيوب (الجودة «تلقائي») وشوف العدّاد:  video-shaper --status
للإيقاف المؤقت:  video-shaper --off      للرجوع:  video-shaper --revert
EOF
