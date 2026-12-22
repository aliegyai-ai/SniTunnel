#!/usr/bin/env bash
# keeper على الخادم — «الجلسة الدائمة» (docs/keeper-design.md، problems.md #77)
#
# بيعمل إيه:
#   1) بينزّل keeper (لينكس) من إصدارات GitHub بتاعة المشروع، ويتأكد من الـ sha256.
#   2) خدمة keeper بتسمع على 127.0.0.1:7443 (للي جاي عبر Xray وHysteria2) + عنوان AmneziaWG الداخلي (لو موجود).
#      **مش ظاهرة برّه الخادم** — الوصول ليها من جوه الأنفاق بس.
#   3) خدمات Xray التلاتة: قاعدة بتسمح بـ 127.0.0.1:7443 بس (قبل قاعدة حجب العناوين الداخلية).
#      وxray-reality: مدخل SOCKS على 127.0.0.1:7444 — keeper بيطلع للنت منه، فـ WARP والتوجيه يفضلوا زي ما هم.
#   4) فحص: keeper عميل على الخادم نفسه ← keeper الخادم ← cloudflare.com/cdn-cgi/trace.
#
#   bash keeper-setup.sh            ← التركيب (في الخلفية — إعادة تشغيل Xray ممكن تقطع اتصالك ثانية)
#   bash keeper-setup.sh --status   ← الحالة + فحص (قراءة بس)
#   bash keeper-setup.sh --revert   ← يشيل كل حاجة ويرجّع Xray زي ما كان
set -euo pipefail

PORT=7443
OUT_PORT=7444
REPO=aliegyai-ai/SniTunnel
ASSET=keeper-linux-amd64
BIN=/usr/local/bin/keeper
UNIT=/etc/systemd/system/keeper.service
AWG_CONF=/etc/amnezia/amneziawg/awg0.conf
# xray-reality في الآخر: لو إنت داخل على الخادم عبر Reality، إعادة تشغيله بتقطع اتصالك ثانية
CONFIGS="/usr/local/etc/xray/config.json:xray /usr/local/etc/xray-xhttp/config.json:xray-xhttp /usr/local/etc/xray-reality/config.json:xray-reality"
REALITY=/usr/local/etc/xray-reality/config.json
LOG=/root/keeper-setup.log
MODE="${1:-apply}"

# ---- تعديل إعداد Xray (نفس الكود للتركيب والرجوع والاختبار في CI) ----
patch() {  # $1 = add|remove  $2 = ملف الإعداد  $3 = yes لو نضيف مدخل SOCKS لـ keeper (xray-reality بس)
  python3 - "$1" "$2" "${3:-no}" "$PORT" "$OUT_PORT" <<'PY'
import json, sys
op, path, with_in, port, out_port = sys.argv[1], sys.argv[2], sys.argv[3] == "yes", sys.argv[4], int(sys.argv[5])
c = json.load(open(path))
obs = [o for o in c.get("outbounds", []) if o.get("tag") != "keeper"]
r = c.setdefault("routing", {})
rules = [x for x in r.get("rules", []) if x.get("ruleTag") != "keeper"]
ins = [i for i in c.get("inbounds", []) if i.get("tag") != "keeper-out"]
if op == "add":
    # Xray 26 بيمنع العناوين الداخلية في freedom افتراضياً ← finalRules allow للـ outbound ده بس،
    # والقاعدة قبل قاعدة الحجب ومحدّدة بـ 127.0.0.1:7443 بس (مفيش أي عنوان داخلي تاني بيتفتح)
    obs.append({"protocol": "freedom", "tag": "keeper", "settings": {"finalRules": [{"action": "allow"}]}})
    rules.insert(0, {"type": "field", "ruleTag": "keeper", "ip": ["127.0.0.1"], "port": port,
                     "network": "tcp", "outboundTag": "keeper"})
    if with_in:
        ins.append({"tag": "keeper-out", "listen": "127.0.0.1", "port": out_port, "protocol": "socks",
                    "settings": {"udp": False, "auth": "noauth"}})
c["outbounds"] = obs
r["rules"] = rules
c["inbounds"] = ins
json.dump(c, open(path, "w"), indent=2, ensure_ascii=False)
PY
}
has_keeper() { grep -q '"ruleTag": "keeper"' "$1" 2>/dev/null; }

# CI بس: يعدّل ملف إعداد من غير أي حاجة تانية (الاختبار بـ Xray حقيقي)
if [ "$MODE" = --patch ]; then patch "$2" "$3" "${4:-no}"; exit 0; fi

[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }

awg_addr() { [ -f "$AWG_CONF" ] && sed -n 's/^Address *= *\([0-9.]*\)\/.*/\1/p' "$AWG_CONF" | head -1 || true; }

selftest() {
  [ -x "$BIN" ] || { echo "  فحص: keeper مش متركّب"; return 1; }
  local p=17080 out
  "$BIN" client -listen 127.0.0.1:$p -via direct -server 127.0.0.1:$PORT >/tmp/keeper-selftest.log 2>&1 &
  local pid=$!
  sleep 2
  out=$(curl -fsS --max-time 15 --socks5-hostname 127.0.0.1:$p https://www.cloudflare.com/cdn-cgi/trace 2>/dev/null | grep -E '^(warp|colo)=' | tr '\n' ' ' || true)
  kill $pid 2>/dev/null || true
  if [ -n "$out" ]; then echo "  فحص ✓ keeper بيوصّل للنت: $out"; return 0; fi
  echo "  فحص ✗ — آخر سطور:"; tail -5 /tmp/keeper-selftest.log | sed 's/^/    /'; return 1
}

# 2.99.42 (problems.md #92): الموبايل على AmneziaWG بيكلّم keeper على عنوان الخادم جوه النفق (واجهة awg0)، وده بيعدّي
# على جدار ufw كأنه جاي من برّه ← بيترمي (deny incoming). القاعدة دي بتفتح 7443 على awg0 بس — مش للنت.
AWG_IF=awg0
ufw_on() { command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; }
awg_fw() {  # $1 = add|remove
  if [ "$1" = add ]; then
    [ -n "$(awg_addr)" ] || return 0
    if ufw_on; then
      ufw allow in on $AWG_IF to any port $PORT proto tcp comment 'keeper via AmneziaWG' >/dev/null && \
        echo "✓ الجدار: $PORT/tcp مسموح على $AWG_IF بس (من جوه نفق AmneziaWG)"
    else echo "ℹ ufw مش شغّال — مفيش قاعدة جدار محتاجة"; fi
  else
    ufw_on && ufw delete allow in on $AWG_IF to any port $PORT proto tcp >/dev/null 2>&1 && echo "↩ اتشالت قاعدة الجدار على $AWG_IF" || true
  fi
}

status() {
  echo "keeper: $(systemctl is-active keeper 2>/dev/null || true) — بيسمع على: $(ss -ltn 2>/dev/null | awk '{print $4}' | grep ":$PORT\$" | tr '\n' ' ')"
  if [ -n "$(awg_addr)" ] && ufw_on; then
    if ufw status 2>/dev/null | grep -q "$PORT/tcp on $AWG_IF"; then echo "  الجدار: $PORT/tcp على $AWG_IF ✓"
    else echo "  الجدار: ✗ $PORT مقفول على $AWG_IF — الجلسة الدائمة مش هتشتغل فوق AmneziaWG (شغّل السكربت تاني)"; fi
  fi
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || { echo "  $u: (مش موجود)"; continue; }
    if has_keeper "$f"; then echo "  $u: keeper ✓ ($(systemctl is-active "$u" 2>/dev/null || true))"; else echo "  $u: من غير keeper"; fi
  done
  selftest || true
}

if [ "$MODE" = --status ]; then status; exit 0; fi

# التركيب والرجوع بيعيدوا تشغيل Xray — لو إنت داخل عبر النفق، الـ SSH بيقفل والسكربت كان هيموت في النص.
# فبنكمّل في الخلفية، والناتج في $LOG (نفس طريقة warp-outbound.sh)
if { [ "$MODE" = apply ] || [ "$MODE" = --revert ]; } && [ -z "${KEEPER_BG:-}" ]; then
  KEEPER_BG=1 setsid nohup bash "$0" "$MODE" > "$LOG" 2>&1 < /dev/null &
  echo "⏳ شغّال في الخلفية (لو اتصالك قطع ثواني ده طبيعي)."
  echo "   بعد دقيقة:  cat $LOG"
  exit 0
fi

XRAY=$(command -v xray || true)
command -v python3 >/dev/null || { echo "❌ محتاج python3"; exit 1; }

apply_xray() {  # $1 = add|remove
  for e in $CONFIGS; do f=${e%%:*}; u=${e##*:}
    [ -f "$f" ] || continue
    [ -n "$XRAY" ] || { echo "❌ Xray مش موجود"; return; }
    cp -a "$f" "$f.bak-keeper-$(date +%s)"
    if [ "$f" = "$REALITY" ]; then patch "$1" "$f" yes; else patch "$1" "$f"; fi
    if ! $XRAY run -test -c "$f" >/dev/null 2>&1; then
      echo "❌ $u: إعداد Xray الجديد فيه مشكلة — رجّعت النسخة:"; $XRAY run -test -c "$f" 2>&1 | tail -3
      cp -a "$(ls -t "$f".bak-keeper-* | head -1)" "$f"; continue
    fi
    systemctl restart "$u" && sleep 1
    if systemctl is-active --quiet "$u"; then echo "✓ $u: $([ "$1" = add ] && echo 'keeper مسموح' || echo 'رجع زي ما كان')"
    else echo "❌ $u وقف بعد التعديل — رجّعت النسخة"; cp -a "$(ls -t "$f".bak-keeper-* | head -1)" "$f"; systemctl restart "$u"; fi
  done
}

if [ "$MODE" = --revert ]; then
  systemctl disable --now keeper >/dev/null 2>&1 && echo "↩ keeper اتوقف" || true
  rm -f "$UNIT"; systemctl daemon-reload
  awg_fw remove
  apply_xray remove
  rm -f "$BIN"
  status; exit 0
fi

# ---- 1) keeper من إصدارات GitHub ----
case "$(uname -m)" in x86_64) ;; *) echo "❌ المعمارية $(uname -m) — keeper متبني لـ amd64 بس"; exit 1;; esac
API=$(curl -fsSL "https://api.github.com/repos/$REPO/releases?per_page=30")
URL=$(echo "$API" | grep -o "https://[^\"]*/$ASSET\"" | tr -d '"' | head -1)
[ -n "$URL" ] || { echo "❌ مالقيتش $ASSET في إصدارات $REPO"; exit 1; }
T=$(mktemp -d)
curl -fsSL "$URL" -o "$T/keeper"
curl -fsSL "$URL.sha256" -o "$T/keeper.sha256"
( cd "$T" && echo "$(awk '{print $1}' keeper.sha256)  keeper" | sha256sum -c - >/dev/null ) || { echo "❌ sha256 مش مطابق — ماركّبتش"; rm -rf "$T"; exit 1; }
install -m 0755 "$T/keeper" "$BIN"
rm -rf "$T"
echo "✓ keeper اتنزّل من $(echo "$URL" | sed 's#.*/download/\([^/]*\)/.*#\1#') (sha256 مطابق)"

# ---- 2) خدمة keeper ----
LISTEN="127.0.0.1:$PORT"
A=$(awg_addr)
[ -n "$A" ] && LISTEN="$LISTEN,$A:$PORT" && echo "✓ AmneziaWG: keeper هيسمع كمان على $A:$PORT (جوه النفق بس)"
OUT=direct
[ -f "$REALITY" ] && OUT="127.0.0.1:$OUT_PORT"
cat > "$UNIT" <<EOF
[Unit]
Description=keeper — الجلسة الدائمة (SniTunnel)
After=network-online.target awg-quick@awg0.service
Wants=network-online.target

[Service]
ExecStart=$BIN server -listen $LISTEN -out $OUT
Restart=always
RestartSec=3
DynamicUser=yes
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable keeper >/dev/null 2>&1

# ---- 3) الجدار (AmneziaWG) ----
awg_fw add

# ---- 4) Xray ----
apply_xray add
# تهدية الفيديو تاني لو متركّبة — السكربت ده بيغيّر إعداد Xray (problems.md #99)
if [ -x /usr/local/sbin/video-shaper ]; then
  echo "↻ تهدية الفيديو…"; VIDEO_BG=1 /usr/local/sbin/video-shaper --repatch || true
fi
systemctl restart keeper && sleep 2

echo
status
cat <<EOF

✅ خلصنا. keeper على الخادم جاهز — في التطبيق: الإعدادات ← «الجلسة الدائمة».
للرجوع:  bash $0 --revert
EOF
