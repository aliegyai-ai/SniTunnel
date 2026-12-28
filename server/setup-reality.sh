#!/usr/bin/env bash
# VLESS + Reality (+ Vision) على السيرفر، من غير ما يأثر على اللي شغال حالياً.
#
#  • Xray-Reality بيشتغل كخدمة منفصلة (xray-reality) بإعداد منفصل — مش بيلمس أي Xray موجود.
#  • لو 443 عليه توزيع nginx حسب الـ SNI (setup-sni-mux.sh): بنضيف سطر لكل اسم
#      <الاسم> -> 127.0.0.1:<بورت داخلي>
#    فكل حاجة تانية على 443 (SSH-TLS / WebSocket) تفضل شغالة زي ما هي.
#  • لو 443 فاضي: Reality بيسمع على 443 مباشرة (مجموعة واحدة بس).
#  • لو 443 مشغول بحاجة تانية: بيسمع على بورت عام بديل (2443) وبيقولك (مجموعة واحدة بس).
#
# «مجموعة» = موقع وهمي (dest) + الأسماء اللي بيقدّم لها شهادة حقيقية. كل مجموعة = inbound لوحده على بورت داخلي
# (10443، 10444، …) بنفس المفاتيح والـ UUID، فالتطبيق مابيتغيّرش فيه غير الـ SNI. (2.99.23 — problems.md #74)
#
# تشغيل:   bash setup-reality.sh [SNI=www.microsoft.com] [اسم=Reality]
#          bash setup-reality.sh youtube                ← يوتيوب + جوجل (الموقع الوهمي www.youtube.com)
#          bash setup-reality.sh "a.com,b.com"           ← مجموعة واحدة: الأول هو الموقع الوهمي، والكل مقبول كـ SNI
#          bash setup-reality.sh "youtube;www.wa3i.net;www.payfort.com"   ← كذا مجموعة مفصولة بـ ;
#          DRY=1 bash setup-reality.sh ...               ← بيعرض اللي هيتغيّر بس، وبيتأكد إن كل اسم ليه شهادة عند موقعه الوهمي
# إعادة التشغيل آمنة: بيحتفظ بنفس المفاتيح والـ UUID لو موجودين (عشان اللينك القديم يفضل شغال).
# التنفيذ بيكمّل في الخلفية (الناتج في /root/setup-reality.log) — إعادة تشغيل Reality بتقطع الـ SSH لو داخل عبره.
# لو WARP متركّب (warp-outbound.sh)، بيتضاف تاني في الآخر لوحده.
set -euo pipefail

# 2.99.91 (problems.md #171): الإعداد بيتكتب من جديد، فـ carry بترجّع كل اللي سكربتات تانية حطّته في الإعداد القديم
# (الجلسة الدائمة، WARP، تسريع الخادم، تهدية الفيديو، وأي حاجة تتضاف بعد كده). السكربت ده بيغيّر مداخله هو بس.
# carry <القديم> <الجديد> <أول اسم مداخل السكربت>
carry() {
python3 - "$@" <<'PY'
import json, sys
# carry OLD NEW OWN : يرجّع لـ NEW كل اللي في OLD ومش بتاع السكربت ده (#171)
old_p, new_p, own = sys.argv[1:4]
try:
    old = json.load(open(old_p))
except Exception:
    print("  (الإعداد القديم مش مقروء — هيتكتب من جديد)"); sys.exit(0)
new = json.load(open(new_p))
def mine(i):
    t = i.get("tag") or ""
    return t.startswith(own) or (not t and i.get("protocol") == "vless" and i.get("listen") == "127.0.0.1"
                                 and any(n.get("listen") == "127.0.0.1" and n.get("port") == i.get("port") for n in new["inbounds"]))
ins, placed, kept_in = [], False, 0
for i in old.get("inbounds", []):
    if mine(i):
        if not placed: ins += new["inbounds"]; placed = True
    else: ins.append(i); kept_in += 1
if not placed: ins = new["inbounds"] + ins
out = dict(old); out["inbounds"] = ins
obs = list(old.get("outbounds", [])); tags = {o.get("tag") for o in obs}
for o in new.get("outbounds", []):
    if o.get("tag") in tags: continue
    if o.get("tag") == "direct": obs.insert(0, o)   # أول مخرج = الافتراضي
    else: obs.append(o)
out["outbounds"] = obs
r = old.get("routing") or new.get("routing") or {}
rules = list(r.get("rules", []))
priv = [x for x in new.get("routing", {}).get("rules", []) if x.get("outboundTag") == "block"]
if priv and not any(x.get("outboundTag") == "block" and "127.0.0.0/8" in (x.get("ip") or []) for x in rules): rules += priv
r = dict(r); r["rules"] = rules; out["routing"] = r
json.dump(out, open(new_p, "w"), indent=2, ensure_ascii=False)
mine_in = len(new["inbounds"])
print(f"  ✓ اتحفظ من الإعداد القديم: {kept_in} مدخل، {len(obs) - len(new.get('outbounds', []))} مخرج زيادة، {len(rules)} قاعدة توجيه"
      + "".join(f"، {k}" for k in sorted(set(old) - {'log', 'inbounds', 'outbounds', 'routing'})))
PY
}

[ "$(id -u)" -eq 0 ] || { echo "Run as root | شغّله كـ root"; exit 1; }

SPEC="${1:-www.microsoft.com}"
NAME="${2:-Reality}"
LOG=/root/setup-reality.log
if [ -z "${DRY:-}" ] && [ -z "${REALITY_BG:-}" ]; then
  REALITY_BG=1 setsid nohup bash "$0" "$@" > "$LOG" 2>&1 < /dev/null &
  echo "⏳ شغّال في الخلفية (لو اتصالك قطع ثواني ده طبيعي)."
  echo "   بعد دقيقة:  cat $LOG"
  exit 0
fi

# نفس القايمة اللي في التطبيق (net/YtNames.kt) — لو اتغيّرت هنا غيّرها هناك
YT_NAMES="www.youtube.com,yt3.ggpht.com,i.ytimg.com,m.youtube.com,youtubei.googleapis.com,yt4.ggpht.com,s.ytimg.com"
# أسماء جوجل — سيرفرات يوتيوب نفسها بتقدّم لها شهادة (2.99.23)
GOOGLE_NAMES="www.google.com,www.gstatic.com,fonts.gstatic.com,fonts.googleapis.com,play.googleapis.com,android.clients.google.com"
INTERNAL_PORT=10443
ALT_PORT=2443
DIR=/usr/local/etc/xray-reality
STATE="$DIR/state.env"
MUX=/etc/nginx/snitunnel-stream.conf
mkdir -p "$DIR"

IFS=';' read -r -a RAW <<< "$(echo "$SPEC" | tr -d ' ')"
RG=()
for g in "${RAW[@]}"; do [ -z "$g" ] && continue; [ "$g" = youtube ] && g="$YT_NAMES,$GOOGLE_NAMES"; RG+=("$g"); done
dest_of() { echo "${1%%,*}"; }
SNI=$(dest_of "${RG[0]}")              # أول اسم في أول مجموعة (للينك)

# بيتأكد إن الموقع الوهمي بيقدّم للاسم ده شهادة سليمة بـ TLS 1.3 (لو لأ، أي فحص بسيط يكشف إن الاسم مش بتاعه)
cert_ok() {  # $1 = الموقع الوهمي  $2 = الاسم
  echo | timeout 8 openssl s_client -connect "$1:443" -servername "$2" -verify_hostname "$2" -tls1_3 2>/dev/null | grep -q "Verify return code: 0 (ok)"
}

if [ -n "${DRY:-}" ]; then
  echo "DRY — مفيش أي تغيير هيحصل. اللي هيتعمل:"
  i=0
  for g in "${RG[@]}"; do
    d=$(dest_of "$g"); echo "  مجموعة $((i+1)) — الموقع الوهمي $d:443 ← 127.0.0.1:$((INTERNAL_PORT+i))"
    IFS=',' read -r -a NS <<< "$g"
    for n in "${NS[@]}"; do
      if cert_ok "$d" "$n"; then echo "    ✓ $n"; else echo "    ✗ $n — $d مابيقدّملوش شهادة سليمة بـ TLS 1.3 (هيتشال)"; fi
    done
    i=$((i+1))
  done
  [ -f "$DIR/config.json" ] && echo "  الإعداد الحالي: $(grep -o '"serverNames": *\[[^]]*\]' "$DIR/config.json" | wc -l) مجموعة"
  [ -f "$MUX" ] && { echo "  أسطر nginx الحالية لـ Reality:"; grep -cE "127\.0\.0\.1:10(4[4-5][0-9]);" "$MUX" || true; }
  exit 0
fi

# ---- 1) Xray (نستخدم الموجود لو متسطّب) ----
if ! command -v xray >/dev/null 2>&1; then
  echo "Installing Xray-core..."
  bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install
fi
XRAY=$(command -v xray)
echo "Xray: $($XRAY version | head -1)"

# ---- 2) الأسماء اللي ليها شهادة سليمة عند موقعها الوهمي بس ----
GOOD=()
for g in "${RG[@]}"; do
  d=$(dest_of "$g"); IFS=',' read -r -a NS <<< "$g"; ok=""
  for n in "${NS[@]}"; do
    if cert_ok "$d" "$n"; then ok="$ok,$n"; else echo "⚠ $n اتشال — $d مابيقدّملوش شهادة سليمة"; fi
  done
  ok="${ok#,}"
  if [ -z "$ok" ] || [ "$(dest_of "$ok")" != "$d" ]; then echo "⚠ مجموعة $d اتشالت كلها (الموقع الوهمي نفسه مابيردش TLS 1.3 من السيرفر)"; continue; fi
  GOOD+=("$ok")
done
[ "${#GOOD[@]}" -gt 0 ] || { echo "❌ مفيش أي اسم صالح"; exit 1; }
SNI=$(dest_of "${GOOD[0]}")

# ---- 3) المفاتيح والمعرّفات (ثابتة بين التشغيلات) ----
if [ -f "$STATE" ]; then
  # shellcheck disable=SC1090
  . "$STATE"
  echo "Reusing existing keys | استخدام المفاتيح الحالية"
else
  KEYS=$($XRAY x25519)
  # الصيغة اتغيرت بين الإصدارات: "Private key:" / "PrivateKey:"  و "Public key:" / "Password (PublicKey):"
  PRIV=$(echo "$KEYS" | grep -iE '^private ?key:' | awk -F': ' '{print $2}' | tr -d ' \r')
  PUB=$(echo "$KEYS" | grep -iE '^(public ?key|password)' | awk -F': ' '{print $2}' | tr -d ' \r')
  [ -n "$PRIV" ] && [ -n "$PUB" ] || { echo "Failed to parse x25519 output:"; echo "$KEYS"; exit 1; }
  UUID=$($XRAY uuid)
  SID=$(openssl rand -hex 8)
  printf 'PRIV=%s\nPUB=%s\nUUID=%s\nSID=%s\n' "$PRIV" "$PUB" "$UUID" "$SID" > "$STATE"
  chmod 600 "$STATE"
fi

# ---- 4) تحديد طريقة الاستماع على 443 ----
if [ -f "$MUX" ] && grep -q 'ssl_preread' "$MUX"; then
  MODE=mux; LISTEN=127.0.0.1; LPORT=$INTERNAL_PORT; PUBLIC_PORT=443
elif ! ss -ltn 'sport = :443' | grep -q LISTEN; then
  MODE=direct; LISTEN=0.0.0.0; LPORT=443; PUBLIC_PORT=443
else
  MODE=alt; LISTEN=0.0.0.0; LPORT=$ALT_PORT; PUBLIC_PORT=$ALT_PORT
  echo "⚠ Port 443 is busy and not an nginx SNI mux — using $ALT_PORT | البورت 443 مشغول، سيتم استخدام $ALT_PORT"
  ss -ltnp 'sport = :443' || true
fi
if [ "$MODE" != mux ] && [ "${#GOOD[@]}" -gt 1 ]; then
  echo "⚠ من غير توزيع nginx ينفع مجموعة واحدة بس — هستخدم الأولى ($SNI)"; GOOD=("${GOOD[0]}")
fi

# ---- 5) إعداد Xray-Reality (inbound لكل مجموعة) ----
INBOUNDS=""
i=0
for g in "${GOOD[@]}"; do
  d=$(dest_of "$g"); IFS=',' read -r -a NS <<< "$g"
  NJ=$(printf '"%s", ' "${NS[@]}"); NJ="[${NJ%, }]"
  [ $i -gt 0 ] && INBOUNDS="$INBOUNDS,"
  INBOUNDS="$INBOUNDS
  {
    \"tag\": \"reality-$i\",
    \"listen\": \"$LISTEN\", \"port\": $((LPORT+i)), \"protocol\": \"vless\",
    \"settings\": { \"clients\": [{ \"id\": \"$UUID\", \"flow\": \"xtls-rprx-vision\" }], \"decryption\": \"none\" },
    \"streamSettings\": {
      \"network\": \"tcp\", \"security\": \"reality\",
      \"realitySettings\": {
        \"dest\": \"$d:443\",
        \"serverNames\": $NJ,
        \"privateKey\": \"$PRIV\",
        \"shortIds\": [\"$SID\"]
      }
    },
    \"sniffing\": { \"enabled\": true, \"destOverride\": [\"http\", \"tls\", \"quic\"], \"routeOnly\": true }
  }"
  i=$((i+1))
done
OLDCFG=""; if [ -f "$DIR/config.json" ]; then OLDCFG="$DIR/config.json.before-$(date +%s)"; cp -a "$DIR/config.json" "$OLDCFG"; fi
cat > "$DIR/config.json" <<EOF
{
  "log": { "loglevel": "warning" },
  "inbounds": [$INBOUNDS
  ],
  "outbounds": [
    { "protocol": "freedom", "tag": "direct" },
    { "protocol": "blackhole", "tag": "block" }
  ],
  "routing": { "rules": [{ "type": "field", "ip": ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"], "outboundTag": "block" }] }
}
EOF
cp -a "$DIR/config.json" "$DIR/config.fresh.json"
if [ -n "$OLDCFG" ]; then
  echo "↻ برجّع اللي سكربتات تانية حطّته في الإعداد…"
  carry "$OLDCFG" "$DIR/config.json" reality- || cp -a "$DIR/config.fresh.json" "$DIR/config.json"
  if ! $XRAY run -test -c "$DIR/config.json" >/dev/null 2>&1; then
    echo "⚠ الإعداد مع القديم مااشتغلش — هكتبه من جديد (والخطوات اللي تحت بترجّع الإضافات المعروفة):"; $XRAY run -test -c "$DIR/config.json" 2>&1 | tail -3
    cp -a "$DIR/config.fresh.json" "$DIR/config.json"
  fi
fi
$XRAY run -test -c "$DIR/config.json" >/dev/null || { echo "❌ Xray config test failed"; $XRAY run -test -c "$DIR/config.json"; exit 1; }

cat > /etc/systemd/system/xray-reality.service <<EOF
[Unit]
Description=Xray VLESS-Reality for SNI Tunnel
After=network.target

[Service]
ExecStart=$XRAY run -c $DIR/config.json
Restart=on-failure
RestartSec=2
LimitNOFILE=65535
AmbientCapabilities=CAP_NET_BIND_SERVICE

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable xray-reality >/dev/null 2>&1
systemctl restart xray-reality
systemctl try-restart snitunnel-witness >/dev/null 2>&1 || true   # الشاهد (#100) مفتاحه مشتق من السر اللي هنا

# ---- 6) أسطر في توزيع nginx (لو موجود) ----
if [ "$MODE" = mux ]; then
  cp -a "$MUX" "$MUX.bak-$(date +%s)"
  sed -i -E "/^\s*\S+\s+127\.0\.0\.1:10(4[4-5][0-9]);/d" "$MUX"          # إزالة كل أسطر Reality القديمة (10440–10459، أي اسم)
  i=0
  for g in "${GOOD[@]}"; do
    IFS=',' read -r -a NS <<< "$g"
    for n in "${NS[@]}"; do
      sed -i -E "/^\s*${n//./\\.}\s+127\.0\.0\.1:[0-9]+;/d" "$MUX"             # الاسم لو كان رايح لحاجة تانية
      sed -i -E "s/^(\s*map \\\$ssl_preread_server_name \\\$backend \{)/\1\n        ${n} 127.0.0.1:$((INTERNAL_PORT+i));/" "$MUX"
    done
    i=$((i+1))
  done
  if ! nginx -t 2>/dev/null; then
    echo "❌ nginx config test failed — restoring backup"; cp -a "$(ls -t "$MUX".bak-* | head -1)" "$MUX"; nginx -t; exit 1
  fi
  systemctl reload nginx
fi
if command -v ufw >/dev/null && ufw status | grep -q active; then ufw allow "$PUBLIC_PORT"/tcp >/dev/null; fi

sleep 1
systemctl --no-pager --lines=0 status xray-reality | head -3
[ "$MODE" = mux ] && grep -nE "127\.0\.0\.1:10(4[4-5][0-9]);" "$MUX"

# ---- 7) اللينك ----
IP=$(curl -4 -fsS --max-time 8 https://api.ipify.org || hostname -I | awk '{print $1}')
ENC_NAME=$(printf '%s' "$NAME" | sed 's/ /%20/g')
LINK="vless://${UUID}@${IP}:${PUBLIC_PORT}?encryption=none&flow=xtls-rprx-vision&security=reality&sni=${SNI}&fp=chrome&pbk=${PUB}&sid=${SID}&type=tcp&headerType=none#${ENC_NAME}"
echo "$LINK" > "$DIR/link.txt"; chmod 600 "$DIR/link.txt"

echo
echo "✅ Reality is running ($MODE, public port $PUBLIC_PORT)"
i=0; for g in "${GOOD[@]}"; do echo "  مجموعة $((i+1)) ($(dest_of "$g")): ${g//,/ }"; i=$((i+1)); done
echo "(التطبيق: المختبر ← «Reality بأسماء يوتيوب» بيجرّب كل الأسماء)"
echo "اللينك (سري) محفوظ في: $DIR/link.txt"

# ---- 8) WARP تاني لو كان متركّب (الإعداد اتكتب من جديد فاتشال منه) ----
if [ -f /usr/local/etc/warp/outbound.json ]; then
  W=$(dirname "$0")/warp-outbound.sh; [ -f "$W" ] || W=/root/warp-outbound.sh
  if [ -f "$W" ]; then echo; echo "↻ إضافة WARP تاني…"; WARP_BG=1 bash "$W"
  else echo "⚠ WARP كان متركّب واتشال — شغّل warp-outbound.sh تاني"; fi
fi

# ---- 9) «الجلسة الدائمة» تاني لو متركّبة (problems.md #168) ----
# keeper الخادم بيطلع للنت من مدخل keeper-out (127.0.0.1:7444) جوه xray-reality، والإعداد اتكتب من جديد فاتشال منه.
# من غيره كل الطرق بتقول «متصل» (فحص التطبيق بيعدّي من المحرّك على طول) والتطبيقات مفيش نت.
if [ -f /etc/systemd/system/keeper.service ]; then
  K=$(dirname "$0")/keeper-setup.sh; [ -f "$K" ] || K=/root/keeper-setup.sh
  if [ ! -f "$K" ]; then
    K=/root/keeper-setup.sh
    curl -fsSL https://raw.githubusercontent.com/aliegyai-ai/SniTunnel/route-diagnostics-engine/server/keeper-setup.sh -o "$K" || rm -f "$K"
  fi
  if [ -f "$K" ]; then
    echo; echo "↻ إضافة الجلسة الدائمة تاني…"
    cp -a "$DIR/config.json" "$DIR/config.json.bak-keeper-$(date +%s)"
    bash "$K" --patch add "$DIR/config.json" yes
    if "$XRAY" run -test -c "$DIR/config.json" >/dev/null 2>&1; then
      systemctl restart xray-reality && sleep 1 && echo "✓ xray-reality: keeper مسموح ومدخل 7444 رجع"
    else
      echo "❌ إعداد keeper فيه مشكلة — رجّعت النسخة:"; "$XRAY" run -test -c "$DIR/config.json" 2>&1 | tail -3
      cp -a "$(ls -t "$DIR"/config.json.bak-keeper-* | head -1)" "$DIR/config.json"; systemctl restart xray-reality
    fi
  else echo "⚠ الجلسة الدائمة كانت متركّبة واتشالت من xray-reality — شغّل keeper-setup.sh تاني"; fi
fi

# تسريع الخادم تاني لو متركّب (problems.md #116)
if [ -x /usr/local/sbin/speed-boost ]; then SPEED_BG=1 /usr/local/sbin/speed-boost --repatch || true; fi
# تهدية الفيديو تاني لو متركّبة — السكربت ده بيغيّر إعداد Xray (problems.md #99)
if [ -x /usr/local/sbin/video-shaper ]; then
  echo "↻ تهدية الفيديو…"; VIDEO_BG=1 /usr/local/sbin/video-shaper --repatch || true
fi
