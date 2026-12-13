#!/usr/bin/env bash
# AmneziaWG على السيرفر — تجربة يدوية من غير Docker، على بورت UDP لوحده.
# مابيلمسش Hysteria (UDP 443 + 20000-40000) ولا DNSTT (UDP 53) ولا nginx/stunnel (TCP).
#
# التشغيل:   bash awg-setup.sh            (أول مرة، أو لعمل مفاتيح وإعداد جديد)
#            bash awg-setup.sh --keep     (يعيد التشغيل بنفس الإعداد)
#            bash awg-setup.sh --remove   (يشيل كل حاجة السكريبت ضافها ويرجّع السيرفر زي ما كان)
# لتغيير البورت:  AWG_PORT=51443 bash awg-setup.sh
#
# في الآخر بيعمل ملف للموبايل: /root/awg-client.conf — بتفتحه في تطبيق AmneziaWG.
# الملف فيه مفتاح سري: ماتبعتوش لحد وماتصوّروش.
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "لازم root — شغّله على السيرفر مش على الموبايل"; exit 1; }

PORT="${AWG_PORT:-51443}"
NET="10.66.66"              # شبكة النفق الداخلية
IFN="awg0"
CONF_DIR=/etc/amnezia/amneziawg
CONF="$CONF_DIR/$IFN.conf"
CLIENT=/root/awg-client.conf
SYSCTL=/etc/sysctl.d/99-snitunnel-awg.conf
GO_VER="1.25.0"
AWG_GO_TAG="v3.1.20261116"
AWG_TOOLS_TAG="v3.1.20260812"
HOP_LO=20000; HOP_HI=40000  # مدى تنقّل بورتات Hysteria — ممنوع نستخدمه

MODE="setup"
case "${1:-}" in
  --keep) MODE="keep" ;;
  --remove) MODE="remove" ;;
  "") ;;
  *) echo "خيار مش معروف: $1"; exit 1 ;;
esac

# ---------- الإزالة الكاملة ----------
if [ "$MODE" = "remove" ]; then
  echo "== إزالة AmneziaWG"
  OLDPORT=$(sed -n 's/^ListenPort *= *//p' "$CONF" 2>/dev/null | head -1 || true)
  systemctl disable --now "awg-quick@$IFN" >/dev/null 2>&1 || true
  ip link del "$IFN" >/dev/null 2>&1 || true
  [ -n "$OLDPORT" ] && ufw delete allow "$OLDPORT/udp" >/dev/null 2>&1 || true
  if [ -f "$CONF_DIR/.prev_forward" ]; then
    sysctl -q -w net.ipv4.ip_forward="$(cat "$CONF_DIR/.prev_forward")" || true
  fi
  rm -f "$SYSCTL"
  rm -rf /etc/amnezia /opt/awg-build /opt/awg-go
  rm -f /usr/bin/awg /usr/bin/awg-quick /usr/bin/amneziawg-go \
        /usr/lib/systemd/system/awg-quick@.service /usr/lib/systemd/system/awg-quick.target \
        /usr/share/man/man8/awg.8 /usr/share/man/man8/awg-quick.8
  systemctl daemon-reload
  echo "✅ اتشال. لو عايز تمسح ملف الموبايل كمان: rm -f $CLIENT"
  exit 0
fi

# ---------- فحوصات قبل أي تغيير ----------
case "$PORT" in ''|*[!0-9]*) echo "!! البورت لازم رقم"; exit 1 ;; esac
if [ "$PORT" -ge "$HOP_LO" ] && [ "$PORT" -le "$HOP_HI" ]; then
  echo "!! البورت $PORT جوه مدى تنقّل Hysteria ($HOP_LO-$HOP_HI) — اختار بورت بره المدى"; exit 1
fi
case "$PORT" in 443|53|80) echo "!! البورت $PORT مستخدم لحاجة تانية"; exit 1 ;; esac
if ss -lunp | grep -q ":$PORT " && ! ss -lunp | grep ":$PORT " | grep -q amneziawg; then
  echo "!! فيه برنامج تاني شغّال على UDP $PORT:"; ss -lunp | grep ":$PORT "; exit 1
fi
WAN=$(ip -4 route show default | awk '{print $5; exit}')
PUBIP=$(ip -4 route get 1.1.1.1 | awk '{for(i=1;i<=NF;i++) if($i=="src"){print $(i+1); exit}}')
[ -n "$WAN" ] && [ -n "$PUBIP" ] || { echo "!! مش لاقي كارت الشبكة أو الـ IP"; exit 1; }

# ---------- 1) التسطيب (من المصدر الرسمي، من غير Docker) ----------
if ! command -v awg >/dev/null 2>&1 || ! command -v amneziawg-go >/dev/null 2>&1 || ! command -v awg-quick >/dev/null 2>&1; then
  echo "== تجهيز أدوات البناء"
  NEED=""
  for p in git make gcc; do command -v "$p" >/dev/null 2>&1 || NEED="$NEED $p"; done
  [ -n "$NEED" ] && { apt-get update -qq; DEBIAN_FRONTEND=noninteractive apt-get install -y -qq git make gcc libc6-dev >/dev/null; }

  case "$(uname -m)" in
    x86_64) GOARCH=amd64 ;; aarch64) GOARCH=arm64 ;;
    *) echo "!! معمارية مش مدعومة: $(uname -m)"; exit 1 ;;
  esac
  rm -rf /opt/awg-build /opt/awg-go; mkdir -p /opt/awg-build /opt/awg-go
  echo "== تحميل Go $GO_VER (مؤقت، بيتمسح بعد البناء)"
  curl -fsSL "https://go.dev/dl/go$GO_VER.linux-$GOARCH.tar.gz" | tar -xz -C /opt/awg-go --strip-components=1

  echo "== بناء amneziawg-go $AWG_GO_TAG"
  git clone -q --depth 1 -b "$AWG_GO_TAG" https://github.com/amnezia-vpn/amneziawg-go /opt/awg-build/go-src 2>/dev/null
  ( cd /opt/awg-build/go-src && \
    PATH=/opt/awg-go/bin:$PATH GOTOOLCHAIN=local GOPATH=/opt/awg-build/gopath GOCACHE=/opt/awg-build/cache \
    go build -trimpath -ldflags "-s -w" -o amneziawg-go . )
  install -m 0755 /opt/awg-build/go-src/amneziawg-go /usr/bin/amneziawg-go

  echo "== بناء awg + awg-quick $AWG_TOOLS_TAG"
  git clone -q --depth 1 -b "$AWG_TOOLS_TAG" https://github.com/amnezia-vpn/amneziawg-tools /opt/awg-build/tools-src 2>/dev/null
  make -s -C /opt/awg-build/tools-src/src -j"$(nproc)" >/dev/null
  make -s -C /opt/awg-build/tools-src/src install PREFIX=/usr \
       WITH_WGQUICK=yes WITH_SYSTEMDUNITS=yes WITH_BASHCOMPLETION=no >/dev/null
  rm -rf /opt/awg-build /opt/awg-go
  systemctl daemon-reload
fi
mkdir -p "$CONF_DIR"; chmod 700 "$CONF_DIR"

# ---------- 2) الإعداد (مفاتيح + تمويه) ----------
if [ "$MODE" = "keep" ] && [ -s "$CONF" ] && [ -s "$CLIENT" ]; then
  echo "== بنفس الإعداد القديم"
  PORT=$(sed -n 's/^ListenPort *= *//p' "$CONF" | head -1)
else
  echo "== مفاتيح وإعداد جديد"
  SPRIV=$(awg genkey); SPUB=$(printf %s "$SPRIV" | awg pubkey)
  CPRIV=$(awg genkey); CPUB=$(printf %s "$CPRIV" | awg pubkey)
  PSK=$(awg genpsk)

  # التمويه: قيم AWG 1.0 بس — عشان أي نسخة من تطبيق AmneziaWG تقبلها
  JC=$(shuf -i 4-8 -n 1); JMIN=40; JMAX=70
  S1=$(shuf -i 15-150 -n 1)
  while :; do S2=$(shuf -i 15-150 -n 1); [ $((S1 + 56)) -ne "$S2" ] && break; done
  read -r H1 H2 H3 H4 <<<"$(shuf -i 5-2147483647 -n 4 | tr '\n' ' ')"
  OBF="Jc = $JC
Jmin = $JMIN
Jmax = $JMAX
S1 = $S1
S2 = $S2
H1 = $H1
H2 = $H2
H3 = $H3
H4 = $H4"

  # قواعد الجدار بتتضاف لما النفق يقوم وبتتشال لما يقع — مابتتحفظش ومابتلمسش قواعد ufw
  UP="iptables -I FORWARD -i %i -j ACCEPT; iptables -I FORWARD -o %i -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT; iptables -t nat -A POSTROUTING -s $NET.0/24 -o $WAN -j MASQUERADE; iptables -t mangle -A FORWARD -o %i -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu; iptables -t mangle -A FORWARD -i %i -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu"
  DOWN="iptables -D FORWARD -i %i -j ACCEPT; iptables -D FORWARD -o %i -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT; iptables -t nat -D POSTROUTING -s $NET.0/24 -o $WAN -j MASQUERADE; iptables -t mangle -D FORWARD -o %i -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu; iptables -t mangle -D FORWARD -i %i -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu"

  umask 077
  cat > "$CONF" <<CFG
[Interface]
PrivateKey = $SPRIV
Address = $NET.1/24
ListenPort = $PORT
MTU = 1280
$OBF
PostUp = $UP
PostDown = $DOWN

[Peer]
PublicKey = $CPUB
PresharedKey = $PSK
AllowedIPs = $NET.2/32
CFG

  cat > "$CLIENT" <<CFG
[Interface]
PrivateKey = $CPRIV
Address = $NET.2/32
DNS = 1.1.1.1, 8.8.8.8
MTU = 1280
$OBF

[Peer]
PublicKey = $SPUB
PresharedKey = $PSK
Endpoint = $PUBIP:$PORT
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 25
CFG
  umask 022
fi

# ---------- 3) توجيه الترافيك (بنحفظ القيمة القديمة عشان --remove يرجّعها) ----------
[ -f "$CONF_DIR/.prev_forward" ] || sysctl -n net.ipv4.ip_forward > "$CONF_DIR/.prev_forward"
echo "net.ipv4.ip_forward = 1" > "$SYSCTL"
sysctl -q -p "$SYSCTL"

# ---------- 4) الجدار + التشغيل ----------
ufw allow "$PORT/udp" >/dev/null 2>&1 || true
systemctl enable "awg-quick@$IFN" >/dev/null 2>&1 || true
systemctl restart "awg-quick@$IFN"
sleep 2

# ---------- 5) الفحوصات ----------
FAIL=0
if ! systemctl is-active --quiet "awg-quick@$IFN"; then
  echo "!! AmneziaWG ماقامش — آخر السجل:"; journalctl -u "awg-quick@$IFN" -n 20 --no-pager; FAIL=1
fi
ss -lunp | grep -q ":$PORT " || { echo "!! مفيش حد بيسمع على UDP $PORT"; FAIL=1; }
for s in hysteria-server hy2-hop; do
  if systemctl list-unit-files "$s.service" >/dev/null 2>&1 && systemctl is-enabled --quiet "$s" 2>/dev/null; then
    systemctl is-active --quiet "$s" && echo "   $s: شغّال ✓" || { echo "!! $s واقف!"; FAIL=1; }
  fi
done
[ "$FAIL" = 0 ] || exit 1

echo
echo "✅ AmneziaWG شغّال على UDP $PORT (Hysteria وباقي الحاجات زي ما هي)"
echo "ملف الموبايل: $CLIENT"
echo "انقله للموبايل من Termux (بعد ما تخرج من السيرفر):"
echo "   termux-setup-storage   (مرة واحدة بس)"
echo "   scp root@$PUBIP:$CLIENT ~/storage/downloads/"
echo "وبعدين في تطبيق AmneziaWG: + ← Import from file ← Downloads/awg-client.conf"
echo "(الملف فيه مفتاح سري — ماتبعتوش وماتصوّروش)"
