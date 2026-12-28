#!/usr/bin/env bash
# VLESS + XHTTP — يعدّي من Cloudflare زي WebSocket بالظبط، من غير ما يأثر على اللي شغال.
#
#  • Xray-XHTTP خدمة منفصلة (xray-xhttp) بتسمع على 127.0.0.1 فقط.
#  • بنضيف مسار /xh في موزّع بورت 80 (/opt/ws80/ws80.py) اللي بيستقبل 80 و443 — باقي المسارات زي ما هي.
#    التوجيه لكل طلب لوحده (xhroute.py) عشان Cloudflare بيعيد استخدام الاتصالات.
#  • بنستخدم نفس UUID بتاع VLESS الحالي لو لقيناه، فـ Server Profile اللي في التطبيق يشتغل على طول.
#  • نسخة احتياطية من ws80.py، ولو فيه خطأ بنرجّعها.
#
# تشغيل:   bash setup-xhttp.sh <الدومين> [المسار=/xh] [عنوان Cloudflare في اللينك=www.payfort.com]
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

DOMAIN="${1:?usage: bash setup-xhttp.sh <domain> [path=/xh] [cf_address=www.payfort.com]}"
XPATH="${2:-/xh}"; XPATH="/${XPATH#/}"
CF_ADDR="${3:-www.payfort.com}"
LPORT=10880
DIR=/usr/local/etc/xray-xhttp
CADDYFILE=/etc/caddy/Caddyfile
mkdir -p "$DIR"


# ---- 1) Xray ----
if ! command -v xray >/dev/null 2>&1; then
  echo "Installing Xray-core..."
  bash -c "$(curl -fsSL https://github.com/XTLS/Xray-install/raw/main/install-release.sh)" @ install
fi
XRAY=$(command -v xray)

# ---- 2) UUID: نفس بتاع VLESS الحالي لو موجود ----
UUID=""
if [ -f "$DIR/uuid" ]; then UUID=$(cat "$DIR/uuid"); fi
if [ -z "$UUID" ]; then
  for f in /usr/local/etc/xray/config.json /etc/xray/config.json /usr/local/etc/xray/*.json; do
    [ -f "$f" ] || continue
    UUID=$(grep -oE '"id"\s*:\s*"[0-9a-fA-F-]{36}"' "$f" | head -1 | grep -oE '[0-9a-fA-F-]{36}' || true)
    [ -n "$UUID" ] && { echo "Reusing VLESS UUID from $f | استخدام UUID الحالي"; break; }
  done
fi
[ -n "$UUID" ] || UUID=$($XRAY uuid)
echo "$UUID" > "$DIR/uuid"; chmod 600 "$DIR/uuid"

# ---- 3) إعداد Xray-XHTTP ----
OLDCFG=""; if [ -f "$DIR/config.json" ]; then OLDCFG="$DIR/config.json.before-$(date +%s)"; cp -a "$DIR/config.json" "$OLDCFG"; fi
cat > "$DIR/config.json" <<EOF
{
  "log": { "loglevel": "warning" },
  "inbounds": [{
    "tag": "xhttp-in", "listen": "127.0.0.1", "port": $LPORT, "protocol": "vless",
    "settings": { "clients": [{ "id": "$UUID" }], "decryption": "none" },
    "streamSettings": {
      "network": "xhttp", "security": "none",
      "xhttpSettings": { "path": "$XPATH", "mode": "auto" }
    },
    "sniffing": { "enabled": true, "destOverride": ["http", "tls", "quic"], "routeOnly": true }
  }],
  "outbounds": [
    { "protocol": "freedom", "tag": "direct" },
    { "protocol": "blackhole", "tag": "block" }
  ],
  "routing": { "rules": [{ "type": "field",
    "ip": ["127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10"],
    "outboundTag": "block" }] }
}
EOF
cp -a "$DIR/config.json" "$DIR/config.fresh.json"
if [ -n "$OLDCFG" ]; then
  echo "↻ برجّع اللي سكربتات تانية حطّته في الإعداد…"
  carry "$OLDCFG" "$DIR/config.json" xhttp-in || cp -a "$DIR/config.fresh.json" "$DIR/config.json"
  if ! $XRAY run -test -c "$DIR/config.json" >/dev/null 2>&1; then
    echo "⚠ الإعداد مع القديم مااشتغلش — هكتبه من جديد (والخطوات اللي تحت بترجّع الإضافات المعروفة):"; $XRAY run -test -c "$DIR/config.json" 2>&1 | tail -3
    cp -a "$DIR/config.fresh.json" "$DIR/config.json"
  fi
fi
$XRAY run -test -c "$DIR/config.json" >/dev/null || { $XRAY run -test -c "$DIR/config.json"; exit 1; }

cat > /etc/systemd/system/xray-xhttp.service <<EOF
[Unit]
Description=Xray VLESS-XHTTP for SNI Tunnel
After=network.target

[Service]
ExecStart=$XRAY run -c $DIR/config.json
Restart=on-failure
RestartSec=2
LimitNOFILE=65535
DynamicUser=yes

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable xray-xhttp >/dev/null 2>&1
systemctl restart xray-xhttp
systemctl try-restart snitunnel-witness >/dev/null 2>&1 || true   # الشاهد (#100) مفتاحه مشتق من السر اللي هنا

# ---- 4) توصيل المسار ----
# إزالة أي إضافة قديمة في Caddy (نسخة السكريبت الأولى كانت بتحطها هناك)
if [ -f "$CADDYFILE" ] && grep -q "# snitunnel-xhttp" "$CADDYFILE"; then
  cp -a "$CADDYFILE" "$CADDYFILE.bak-$(date +%s)"
  python3 - "$CADDYFILE" <<'PY'
import sys
p = sys.argv[1]; out = []; skip = False
for l in open(p).read().split('\n'):
    s = l.strip()
    if s.startswith('# snitunnel-xhttp'): skip = True; continue
    if skip:
        if s.startswith('# end snitunnel-xhttp'): skip = False
        continue
    out.append(l)
open(p, 'w').write('\n'.join(out))
PY
  caddy validate --config "$CADDYFILE" --adapter caddyfile >/dev/null 2>&1 && (systemctl reload caddy || true)
  echo "Removed old Caddy /xh route | تمت إزالة مسار Caddy القديم"
fi

WS80=/opt/ws80/ws80.py
if [ -f "$WS80" ]; then
  # الموزّع اللي على بورت 80 (ويستقبل كمان 443 بعد فك TLS في nginx)
  cp -a "$WS80" "$WS80.bak-$(date +%s)"
  curl -fsSL https://raw.githubusercontent.com/aliegyai-ai/SniTunnel/main/server/xhroute.py -o /opt/ws80/xhroute.py
  sed -i -E "s#^XH_PREFIX = .*#XH_PREFIX = b'$XPATH'#; s#^XH_BACKEND = .*#XH_BACKEND = ('127.0.0.1', $LPORT)#" /opt/ws80/xhroute.py
  python3 - "$WS80" "$XPATH" <<'PY'
import re, sys
p, xpath = sys.argv[1:]
lines = open(p).read().split('\n')
lines = [l for l in lines if 'xhroute' not in l]           # إزالة إضافة قديمة
i = next((k for k, l in enumerate(lines) if re.search(r"elif path\.startswith\(b'/vless'\)", l)), None)
if i is None: sys.exit("could not find the /vless branch in ws80.py")
ind = re.match(r'\s*', lines[i]).group(0)
lines[i:i] = [f"{ind}elif path.startswith(b'{xpath}'):  # xhroute",
              f"{ind}    import xhroute; return xhroute.xh_session(c, buf)  # xhroute"]
open(p, 'w').write('\n'.join(lines))
print("patched ws80.py")
PY
  if ! python3 -m py_compile "$WS80" /opt/ws80/xhroute.py; then
    echo "❌ ws80.py compile failed — restoring backup"; cp -a "$(ls -t "$WS80".bak-* | head -1)" "$WS80"; exit 1
  fi
  PID=$(ss -ltnp 'sport = :80' | grep -oE 'pid=[0-9]+' | head -1 | cut -d= -f2)
  UNIT=$( [ -n "$PID" ] && ps -o unit= -p "$PID" | tr -d ' ' )
  if [ -n "$UNIT" ] && [ "$UNIT" != "-" ]; then
    systemctl restart "$UNIT"; echo "Restarted $UNIT"
  else
    echo "⚠ Could not find the ws80 service — restart it manually | أعد تشغيل خدمة ws80 يدوياً"
  fi
  sleep 1
  CODE=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 -H "Host: $DOMAIN" "http://127.0.0.1$XPATH/probe" || true)
  echo "Via ws80: HTTP $CODE (404 أو 400 من Xray = المسار واصل؛ 101 = لسه رايح لـ SSH)"
else
  echo "⚠ /opt/ws80/ws80.py not found — route $XPATH to 127.0.0.1:$LPORT manually | لم يُعثر على الموزّع"
fi

sleep 1
systemctl --no-pager --lines=0 status xray-xhttp | head -3

# ---- 5) اختبار محلي: الطلب لازم يوصل لـ Xray مش 404 ----
CODE=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "http://127.0.0.1:$LPORT$XPATH/x" || true)
echo "Local XHTTP probe: HTTP $CODE (أي رد غير 000 يعني Xray يستمع)"

# ---- 6) اللينكات ----
mk() { # $1 security  $2 port  $3 name
  local q="encryption=none&security=$1&type=xhttp&host=$DOMAIN&path=$(printf '%s' "$XPATH" | sed 's#/#%2F#g')&mode=packet-up"
  [ "$1" = tls ] && q="$q&sni=$DOMAIN&fp=chrome&alpn=h2%2Chttp%2F1.1"
  echo "vless://$UUID@$CF_ADDR:$2?$q#$3"
}
L443=$(mk tls 443 "XHTTP-443-TLS")
L80=$(mk none 80 "XHTTP-80")
printf '%s\n%s\n' "$L443" "$L80" > "$DIR/links.txt"

cat <<EOF

✅ XHTTP is running on path $XPATH | يعمل على المسار $XPATH

انسخ اللينكين وفي التطبيق: Servers ← أيقونة الاستيراد ← Import from Clipboard
(ينفع تلزقهم مع بعض، هيتضافوا الاتنين)

$L443
$L80

اللينكات محفوظة في: $DIR/links.txt
EOF

# تهدية الفيديو تاني لو متركّبة — السكربت ده بيغيّر إعداد Xray (problems.md #99)
if [ -x /usr/local/sbin/video-shaper ]; then
  echo "↻ تهدية الفيديو…"; VIDEO_BG=1 /usr/local/sbin/video-shaper --repatch || true
fi
