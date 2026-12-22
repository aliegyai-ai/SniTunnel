#!/usr/bin/env bash
# تركيب server/video-shaper.sh فعلياً على systemd حقيقي (problems.md #99) — كل الأوامر، وقتل المنظّم، والرجوع.
# ⚠ جهاز CI بس: بيكتب في /usr/local و/etc/systemd/system.
#   sudo CI=true bash shaper_install_test.sh <xray-linux> <shaper-linux>
set -euo pipefail
[ "${CI:-}" = true ] && [ "$(id -u)" -eq 0 ] || { echo "CI بس، وكـ root"; exit 1; }
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
F=/usr/local/etc/xray-reality/config.json
[ ! -e "$F" ] || { echo "❌ فيه إعداد Xray على الجهاز ده — مش هلمسه"; exit 1; }
O=$(mktemp -d)
ok() { echo "✓ $*"; [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "- ✓ $*" >> "$GITHUB_STEP_SUMMARY"; }
die() { echo "::error::$*"; cat "$O/out" 2>/dev/null || true; journalctl -u video-shaper -u xray-reality -n 40 --no-pager 2>/dev/null || true; exit 1; }
run() { "$@" > "$O/out" 2>&1 || die "فشل: $*"; }
has() { grep -qF -- "$1" "$O/out" || die "المتوقع «$1»"; }
hasnt() { if grep -qF -- "$1" "$O/out"; then die "مش متوقع «$1»"; fi; }
same() { python3 -c 'import json,sys; sys.exit(json.load(open(sys.argv[1])) != json.load(open(sys.argv[2])))' "$1" "$2"; }

install -m 0755 "$1" /usr/local/bin/xray
mkdir -p "$(dirname "$F")"
echo '{"log":{"loglevel":"warning"},"inbounds":[],"outbounds":[{"protocol":"freedom","tag":"direct"},{"protocol":"blackhole","tag":"block"}],
"routing":{"rules":[{"type":"field","ip":["127.0.0.0/8","10.0.0.0/8"],"outboundTag":"block"}]}}' > "$F"
bash "$ROOT/server/keeper-setup.sh" --patch add "$F" yes
cp "$F" "$O/orig.json"
printf '[Service]\nExecStart=/usr/local/bin/xray run -c %s\nRestart=on-failure\n' "$F" > /etc/systemd/system/xray-reality.service
systemctl daemon-reload
systemctl start xray-reality
export VIDEO_BG=1 SHAPER_LOCAL=$2

run bash "$ROOT/server/video-shaper.sh"
has "فحص ✓ youtube"; has "فحص ✓ tiktok"; has "xray-reality: الفيديو عبر المنظّم ✓ (active)"; hasnt "facebook"
[ -n "${NO_NET:-}" ] || has "فحص ✓ فيديو يوتيوب بيعدّي من المنظّم"
ok "التركيب: الخدمة شغّالة، والفيديو بيعدّي منها$([ -n "${NO_NET:-}" ] || echo ' (خادم يوتيوب الحقيقي)')"

run video-shaper --speed 800 youtube
has "youtube: 800 كيلوبت"; has "tiktok: 1500 كيلوبت"
if video-shaper --speed 5 >/dev/null 2>&1; then die "سرعة غلط اتقبلت"; fi
if video-shaper --speed 900 netflix >/dev/null 2>&1; then die "خدمة مش موجودة اتقبلت"; fi
run video-shaper --off; has "التهدية: متوقفة"
run video-shaper --on; has "التهدية: شغّالة ✓"; has "youtube: 800 كيلوبت"
run video-shaper --zero; sleep 3
run video-shaper --status; has "العدّاد من 0 دقيقة"
ok "السرعة والإيقاف والتشغيل والتصفير"

run video-shaper --facebook on; has "facebook: 1500 كيلوبت"; has "youtube: 800 كيلوبت"; has "فحص ✓ facebook"
grep -q fbcdn.net "$F" || die "فيسبوك مادخلش إعداد Xray"
run video-shaper --facebook off; hasnt "facebook: "
if grep -q fbcdn.net "$F"; then die "فيسبوك لسه في إعداد Xray"; fi
ok "فيسبوك: تشغيل وإيقاف، والسرعات المحفوظة فضلت"

cp "$O/orig.json" "$F"; systemctl restart xray-reality   # زي ما setup-reality.sh بيكتب الإعداد من جديد
run video-shaper --status; has "✗ الفيديو مابيعدّيش"
run video-shaper --repatch; has "الفيديو بيعدّي من المنظّم"
run video-shaper --repatch; has "مفيش تغيير"
ok "بعد كتابة إعداد Xray من جديد: --repatch بيرجّعه، ومرة تانية مابيعيدش التشغيل"

systemctl kill -s KILL video-shaper; sleep 3
run video-shaper --status; has "video-shaper: active"; has "youtube: 800 كيلوبت"
ok "المنظّم اتقتل: قام لوحده بنفس الإعداد"

run video-shaper --revert
same "$F" "$O/orig.json" || die "الإعداد بعد الرجوع مش زي الأصل"
systemctl is-active --quiet xray-reality || die "Xray وقف بعد الرجوع"
for x in /usr/local/bin/snitunnel-shaper /usr/local/sbin/video-shaper /usr/local/etc/video-shaper /etc/systemd/system/video-shaper.service; do
  [ ! -e "$x" ] || die "$x لسه موجود بعد الرجوع"; done
ok "الرجوع: إعداد Xray زي الأصل ومفيش أي ملف فاضل"

# إعداد Xray بيرفضه: لازم الملف يفضل زي ما هو والسكربت يقول إنه ماتركّبش (مش «خلصنا»)
sed 's#"direct"#"direct", "settings": {"domainStrategy": "غلط"}#' "$O/orig.json" > "$F"; cp "$F" "$O/bad.json"
if xray run -test -c "$F" >/dev/null 2>&1; then die "إعداد الاختبار المفروض يترفض"; fi
if bash "$ROOT/server/video-shaper.sh" > "$O/out" 2>&1; then die "قال إنه نجح على إعداد مرفوض"; fi
has "ماتركّبتش على: xray-reality"; hasnt "خلصنا"
cmp -s "$F" "$O/bad.json" || die "الملف اتغيّر مع إن Xray رفضه"
run video-shaper --revert
ok "إعداد Xray مرفوض: الملف فضل زي ما هو، والسكربت قال بوضوح إنه ماتركّبش"

systemctl stop xray-reality
rm -rf /etc/systemd/system/xray-reality.service "$(dirname "$F")" /usr/local/bin/xray "$O"; systemctl daemon-reload
