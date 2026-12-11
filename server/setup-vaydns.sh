#!/usr/bin/env bash
# =============================================================================
# setup-vaydns.sh — نفق DNS محسّن (VayDNS) بدل DNSTT، مع رجوع بأمر واحد
# -----------------------------------------------------------------------------
# VayDNS فرع محسّن من dnstt: KCP/smux، إعادة اتصال تلقائية، DoH/DoT/UDP.
#
# لو dnstt-server شغّال على السيرفر:
#   - VayDNS بياخد نفس الدومين ونفس المفتاح ونفس الوجهة بتوعه
#     (فمش محتاج تغيّر حاجة في Cloudflare، وفي التطبيق بس Engine = VayDNS).
#   - dnstt-server بيتوقف بس (مش بيتمسح)، وبياناته بتتحفظ عشان الرجوع.
#
# الاستخدام:
#   bash setup-vaydns.sh            ← يوقف DNSTT ويشغّل VayDNS مكانه
#   bash setup-vaydns.sh --revert   ← يوقف VayDNS ويرجّع DNSTT زي ما كان
#
# (اختياري، لو مفيش dnstt:)  bash setup-vaydns.sh  v.snitunnel.site  127.0.0.1:22
# -----------------------------------------------------------------------------
set -euo pipefail

if [ "$(id -u)" -ne 0 ]; then echo "شغّله كـ root:  sudo bash setup-vaydns.sh"; exit 1; fi

VAYDNS_TAG="v0.2.8"
GO_VER="1.24.7"
ETC="/etc/vaydns"
STATE="$ETC/dnstt.state"
BIN="/usr/local/bin/vaydns-server"
UNIT_FILE="/etc/systemd/system/vaydns-server.service"

line() { echo "──────────────────────────────────────────────"; }

# مين ماسك UDP 53 على عنوان غير loopback؟  → يطبع: name pid addr
holder53() {
  ss -Hlunp "sport = :53" 2>/dev/null | awk '$4 !~ /^127\./ && $4 !~ /^\[::1\]/' | head -1 | \
    sed -n 's/^[^ ]* *[0-9]* *[0-9]* *\([^ ]*\) .*users:(("\([^"]*\)",pid=\([0-9]*\).*/\2 \3 \1/p'
}

ext_if()  { ip route show default 2>/dev/null | awk '/default/{print $5; exit}'; }
iface_ip() { ip -4 addr show "$1" 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -1; }

# يرجّع dnstt من البيانات المحفوظة
restore_dnstt() {
  if [ ! -f "$STATE" ]; then echo "ℹ مفيش بيانات DNSTT محفوظة — مفيش حاجة نرجّعها."; return 1; fi
  # shellcheck disable=SC1090
  . "$STATE"
  if [ -z "${DNSTT_UNIT:-}" ] && [ -z "${DNSTT_CMD_B64:-}" ]; then
    echo "ℹ VayDNS كان متركّب من غير DNSTT قبله — مفيش DNSTT نرجّعه."; return 1
  fi
  if [ -n "${DNSTT_UNIT:-}" ]; then
    echo "تشغيل $DNSTT_UNIT …"
    systemctl start "$DNSTT_UNIT"
    if [ "${DNSTT_ENABLED:-}" = "enabled" ]; then systemctl enable "$DNSTT_UNIT" >/dev/null 2>&1 || true; fi
  else
    echo "تشغيل dnstt-server بنفس الأمر القديم …"
    local -a CMD=()
    mapfile -d '' -t CMD < <(printf '%s' "$DNSTT_CMD_B64" | base64 -d)
    ( cd "${DNSTT_CWD:-/}" && exec setsid nohup "${CMD[@]}" ) >>/var/log/dnstt-server.log 2>&1 < /dev/null &
    disown 2>/dev/null || true
  fi
  local i
  for i in 1 2 3 4 5 6 7 8 9 10; do
    sleep 1
    if holder53 | grep -q '^dnstt-server '; then echo "✔ DNSTT رجع شغّال على بورت 53"; return 0; fi
  done
  echo "✘ DNSTT ماشتغلش. ابعتلي ناتج الأمر ده:"
  echo "   ss -lunp 'sport = :53'"
  return 1
}

# =============================================================================
#  وضع الرجوع
# =============================================================================
if [ "${1:-}" = "--revert" ]; then
  line; echo " رجوع لـ DNSTT"; line
  if systemctl list-unit-files vaydns-server.service >/dev/null 2>&1 && [ -f "$UNIT_FILE" ]; then
    systemctl disable --now vaydns-server >/dev/null 2>&1 || true
    echo "✔ VayDNS اتوقف"
  fi
  sleep 1
  restore_dnstt || exit 1
  echo
  echo "خلاص — بروفايلات DNSTT في التطبيق (Engine = DNSTT) هترجع تشتغل."
  echo "ولو حبيت ترجع لـ VayDNS تاني:  bash setup-vaydns.sh"
  exit 0
fi

# =============================================================================
#  وضع التركيب
# =============================================================================
ARG_DOMAIN="${1:-}"
ARG_UPSTREAM="${2:-}"

EXT_IF="$(ext_if)"; [ -z "$EXT_IF" ] && EXT_IF="eth0"
IF_IP="$(iface_ip "$EXT_IF")"

MODE="fresh"            # fresh | takeover | rerun
DOMAIN=""; UPSTREAM=""; BIND_IP=""; MTU=""
DNSTT_PID=""; DNSTT_UNIT=""; DNSTT_ENABLED=""; DNSTT_CMD_B64=""; DNSTT_CWD=""
KEY_HEX=""

read -r H_NAME H_PID H_ADDR <<<"$(holder53 || true)" || true

if [ "${H_NAME:-}" = "dnstt-server" ]; then
  MODE="takeover"
  DNSTT_PID="$H_PID"
  # نقرا أمر تشغيل dnstt عشان ناخد الدومين والمفتاح والوجهة
  A=()
  mapfile -d '' -t A < "/proc/$DNSTT_PID/cmdline" 2>/dev/null || true
  if [ "${#A[@]}" -lt 2 ]; then
    echo "✘ مقدرتش أقرا أمر تشغيل dnstt-server (pid $DNSTT_PID). مافيش حاجة اتغيّرت — جرّب تاني بعد ثواني."
    exit 1
  fi
  DNSTT_CMD_B64="$(base64 -w0 < "/proc/$DNSTT_PID/cmdline")"
  DNSTT_CWD="$(readlink "/proc/$DNSTT_PID/cwd" 2>/dev/null || echo /)"
  D_UDP=""; D_PRIV=""; D_PRIVF=""; D_MTU=""; POS=()
  i=1
  while [ "$i" -lt "${#A[@]}" ]; do
    a="${A[$i]}"
    case "$a" in
      -gen-key|--gen-key) i=$((i+1)); continue ;;
      -*=*) k="${a%%=*}"; v="${a#*=}" ;;
      -*)   k="$a"; i=$((i+1)); v="${A[$i]:-}" ;;
      *)    POS+=("$a"); i=$((i+1)); continue ;;
    esac
    k="${k#-}"; k="${k#-}"
    case "$k" in
      udp) D_UDP="$v" ;; privkey) D_PRIV="$v" ;; privkey-file) D_PRIVF="$v" ;; mtu) D_MTU="$v" ;;
    esac
    i=$((i+1))
  done
  DOMAIN="${POS[0]:-}"; UPSTREAM="${POS[1]:-}"; MTU="$D_MTU"
  # المفتاح الخاص
  if [ -n "$D_PRIV" ]; then
    KEY_HEX="$D_PRIV"
  elif [ -n "$D_PRIVF" ]; then
    case "$D_PRIVF" in /*) KF="$D_PRIVF" ;; *) KF="$DNSTT_CWD/$D_PRIVF" ;; esac
    [ -r "$KF" ] && KEY_HEX="$(tr -d ' \r\n' < "$KF")"
  fi
  KEY_HEX="$(printf '%s' "$KEY_HEX" | tr 'A-F' 'a-f')"
  printf '%s' "$KEY_HEX" | grep -Eq '^[0-9a-f]{64}$' || KEY_HEX=""
  # عنوان الربط: نفس اللي dnstt كان عليه
  BIND_IP="${D_UDP%:*}"; BIND_IP="${BIND_IP#[}"; BIND_IP="${BIND_IP%]}"
  # خدمة systemd ولا عملية يدوي؟
  # بس خدمات النظام (system.slice) — عشان مانوقفش جلسة المستخدم بالغلط
  DNSTT_UNIT="$(grep -o '/system\.slice/[^/]*\.service' "${VAYDNS_CGROUP_FILE:-/proc/$DNSTT_PID/cgroup}" 2>/dev/null | head -1 | sed 's#.*/##' || true)"
  [ -n "$DNSTT_UNIT" ] && DNSTT_ENABLED="$(systemctl is-enabled "$DNSTT_UNIT" 2>/dev/null || true)"

elif [ "${H_NAME:-}" = "vaydns-server" ] || { [ -z "${H_NAME:-}" ] && [ -f "$STATE" ] && [ -f "$UNIT_FILE" ]; }; then
  # VayDNS متركّب قبل كده — نعيد بنفس الإعدادات
  MODE="rerun"
  # shellcheck disable=SC1090
  . "$STATE" 2>/dev/null || true
  DOMAIN="${SAVED_DOMAIN:-}"; UPSTREAM="${SAVED_UPSTREAM:-}"; BIND_IP="${SAVED_BIND:-}"; MTU="${SAVED_MTU:-}"

elif [ -n "${H_NAME:-}" ]; then
  echo "⚠ فيه برنامج تاني ماسك UDP 53:  $H_NAME (pid $H_PID) على $H_ADDR"
  echo "ابعتلي الكلام ده قبل ما نكمّل — مافيش حاجة اتغيّرت."
  exit 1
fi

# قيم افتراضية / اختيارات المستخدم
[ -n "$ARG_DOMAIN" ] && DOMAIN="$ARG_DOMAIN"
[ -n "$ARG_UPSTREAM" ] && UPSTREAM="$ARG_UPSTREAM"
[ -z "$DOMAIN" ] && DOMAIN="v.snitunnel.site"
[ -z "$UPSTREAM" ] && UPSTREAM="127.0.0.1:22"
case "$BIND_IP" in ""|0.0.0.0|::|"*") BIND_IP="$IF_IP" ;; esac
if [ -z "$BIND_IP" ]; then echo "✘ مش عارف أحدد IP السيرفر. ابعتلي ناتج:  ip -4 addr"; exit 1; fi

line
echo " VayDNS setup   (الوضع: $MODE)"
echo " الدومين:  $DOMAIN"
echo " الوجهة:   $UPSTREAM"
echo " الربط:    $BIND_IP:53"
if [ "$MODE" = "takeover" ]; then
  if [ -n "$DNSTT_UNIT" ]; then echo " DNSTT:    pid $DNSTT_PID (خدمة $DNSTT_UNIT)"; else echo " DNSTT:    pid $DNSTT_PID (عملية يدوي)"; fi
fi
[ "$MODE" = "takeover" ] && [ -z "$KEY_HEX" ] && echo " ⚠ مقدرتش أقرا مفتاح DNSTT — هيتعمل مفتاح جديد (لازم تحطه في التطبيق)."
line

# ---------- بناء vaydns-server (لو مش موجود) — قبل ما نلمس DNSTT ----------
if [ ! -x "$BIN" ] || [ "${FORCE_BUILD:-0}" = "1" ]; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -y >/dev/null
  apt-get install -y curl git >/dev/null
  if ! command -v go >/dev/null 2>&1 && [ ! -x /usr/local/go/bin/go ]; then
    echo "بنزّل Go $GO_VER …"
    curl -4 -fsSL "https://go.dev/dl/go${GO_VER}.linux-amd64.tar.gz" -o /tmp/go.tgz
    rm -rf /usr/local/go && tar -C /usr/local -xzf /tmp/go.tgz && rm -f /tmp/go.tgz
  fi
  export PATH="/usr/local/go/bin:$PATH"
  echo "بنبني VayDNS $VAYDNS_TAG … (دقيقة أو اتنين)"
  rm -rf /tmp/vaydns-src
  git clone -q --depth 1 --branch "$VAYDNS_TAG" https://github.com/net2share/vaydns.git /tmp/vaydns-src
  ( cd /tmp/vaydns-src && CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o "$BIN.new" ./vaydns-server )
  mv -f "$BIN.new" "$BIN"
  echo "✔ اتبنى"
else
  echo "✔ vaydns-server موجود بالفعل"
fi

# ---------- مستخدم الخدمة + المفتاح ----------
id -u vaydns >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin vaydns
mkdir -p "$ETC"
if [ -n "$KEY_HEX" ]; then
  printf '%s\n' "$KEY_HEX" > "$ETC/server.key"          # نفس مفتاح DNSTT
elif [ ! -f "$ETC/server.key" ]; then
  rm -f "$ETC/server.pub"
  "$BIN" -gen-key -privkey-file "$ETC/server.key" -pubkey-file "$ETC/server.pub" >/dev/null
fi
chown -R vaydns:vaydns "$ETC"; chmod 700 "$ETC"; chmod 600 "$ETC/server.key"

# ---------- حفظ بيانات الرجوع (قبل ما نوقف DNSTT) ----------
if [ "$MODE" = "takeover" ]; then
  {
    printf 'DNSTT_UNIT=%q\n'    "$DNSTT_UNIT"
    printf 'DNSTT_ENABLED=%q\n' "$DNSTT_ENABLED"
    printf 'DNSTT_CMD_B64=%q\n' "$DNSTT_CMD_B64"
    printf 'DNSTT_CWD=%q\n'     "$DNSTT_CWD"
    printf 'SAVED_DOMAIN=%q\n'  "$DOMAIN"
    printf 'SAVED_UPSTREAM=%q\n' "$UPSTREAM"
    printf 'SAVED_BIND=%q\n'    "$BIND_IP"
    printf 'SAVED_MTU=%q\n'     "$MTU"
  } > "$STATE"
  chmod 600 "$STATE"
elif [ "$MODE" = "fresh" ]; then
  {
    printf 'DNSTT_UNIT=\nDNSTT_ENABLED=\nDNSTT_CMD_B64=\nDNSTT_CWD=\n'
    printf 'SAVED_DOMAIN=%q\n'  "$DOMAIN"
    printf 'SAVED_UPSTREAM=%q\n' "$UPSTREAM"
    printf 'SAVED_BIND=%q\n'    "$BIND_IP"
    printf 'SAVED_MTU=%q\n'     "$MTU"
  } > "$STATE"
  chmod 600 "$STATE"
fi

# ---------- خدمة systemd (بتربط 53 مباشرة بصلاحية محدودة، من غير iptables) ----------
MTU_ARG=""; [ -n "$MTU" ] && MTU_ARG="-mtu $MTU"
cat > "$UNIT_FILE" <<EOF
[Unit]
Description=VayDNS tunnel server
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=$BIN -udp $BIND_IP:53 -privkey-file $ETC/server.key -domain $DOMAIN -upstream $UPSTREAM $MTU_ARG -log-level info
Restart=always
RestartSec=3
User=vaydns
Group=vaydns
AmbientCapabilities=CAP_NET_BIND_SERVICE
CapabilityBoundingSet=CAP_NET_BIND_SERVICE
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
ReadOnlyPaths=$ETC

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload

# ---------- إيقاف DNSTT (مش مسح) ----------
if [ "$MODE" = "takeover" ]; then
  if [ -n "$DNSTT_UNIT" ]; then
    systemctl stop "$DNSTT_UNIT" || true
    systemctl disable "$DNSTT_UNIT" >/dev/null 2>&1 || true
  else
    kill "$DNSTT_PID" 2>/dev/null || true
  fi
  for _ in 1 2 3 4 5; do holder53 | grep -q '^dnstt-server ' || break; sleep 1; done
  echo "✔ DNSTT اتوقف (متحفوظ للرجوع)"
fi

# ---------- تشغيل VayDNS + رجوع تلقائي لو فشل ----------
systemctl enable vaydns-server >/dev/null 2>&1 || true
systemctl restart vaydns-server
OK=0
for _ in 1 2 3 4 5 6 7 8; do
  sleep 1
  if systemctl is-active --quiet vaydns-server && holder53 | grep -q '^vaydns-server '; then OK=1; break; fi
done

if [ "$OK" != 1 ]; then
  echo "✘ VayDNS ماشتغلش. السجل:"
  journalctl -u vaydns-server -n 15 --no-pager 2>/dev/null || true
  systemctl disable --now vaydns-server >/dev/null 2>&1 || true
  if [ "$MODE" = "takeover" ]; then
    echo "بنرجّع DNSTT تلقائياً …"
    restore_dnstt || true
  fi
  echo "ابعتلي الكلام ده."
  exit 1
fi
echo "✔ VayDNS شغّال على $BIND_IP:53"

# ---------- المفتاح العام ----------
PUBKEY=""
for _ in 1 2 3 4 5; do
  PUBKEY="$(journalctl -u vaydns-server -n 100 --no-pager 2>/dev/null | grep -o 'pubkey [0-9a-f]\{64\}' | tail -1 | awk '{print $2}')"
  [ -n "$PUBKEY" ] && break; sleep 1
done
[ -z "$PUBKEY" ] && [ -f "$ETC/server.pub" ] && PUBKEY="$(tr -d ' \n' < "$ETC/server.pub")"

echo
echo "════════════════════════════════════════════════════════════"
if [ "$MODE" = "takeover" ] && [ -n "$KEY_HEX" ]; then
  echo " ✅ VayDNS خد مكان DNSTT بنفس الدومين ونفس المفتاح."
  echo
  echo "  • مش محتاج تغيّر أي حاجة في Cloudflare."
  echo "  • في التطبيق: افتح سيرفر DNSTT ← غيّر Engine لـ VayDNS ← احفظ."
  echo "    (الدومين والمفتاح زي ما هم)"
elif [ "$MODE" = "rerun" ]; then
  echo " ✅ VayDNS اتعاد تشغيله بنفس الإعدادات."
else
  BASE="${DOMAIN#*.}"
  echo " ✅ VayDNS اشتغل. محتاج تضيف سجلين في Cloudflare (DNS only — رمادي):"
  echo "   1) Type: A    Name: vns   Content: $BIND_IP"
  echo "   2) Type: NS   Name: ${DOMAIN%%.*}     Content: vns.$BASE"
  echo "  وفي التطبيق: سيرفر SSH-DNSTT ← Engine = VayDNS ← حط الدومين والمفتاح."
fi
echo
echo "   الدومين:     $DOMAIN"
echo "   Public Key:  ${PUBKEY:-(شغّل: journalctl -u vaydns-server | grep pubkey)}"
echo "────────────────────────────────────────────────────────────"
echo " للرجوع لـ DNSTT في أي وقت:   bash setup-vaydns.sh --revert"
echo "════════════════════════════════════════════════════════════"
