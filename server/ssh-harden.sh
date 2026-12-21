#!/bin/bash
# 2.99.41 (problems.md #91) — تقوية SSH على الخادم من غير ما نكسر طرق التطبيق (قرار علي 2026-12-21).
#
# بيغيّر (من فحص Lynis — SSH-7408):
#   X11Forwarding no · AllowAgentForwarding no · MaxAuthTries 3 · LogLevel VERBOSE · LoginGraceTime 30
#
# ومابيلمسش (عشان طرق التطبيق ولوحة الخادم):
#   AllowTcpForwarding (طريقة SSH-TLS ودخول اللوحة من جوه النفق محتاجينه) · Port (المنفذ 22)
#   PasswordAuthentication / PermitRootLogin (دخول «خادمي») · MaxSessions (اللوحة بتفتح أوامر كتير على نفس الاتصال)
#   TCPKeepAlive / ClientAliveCountMax (ممكن يقطعوا اتصالات SSH على الداتا)
#
# الاستخدام (على الخادم، root):
#   bash ssh-harden.sh            تطبيق
#   bash ssh-harden.sh --status   عرض القيم الفعلية (قراءة بس)
#   bash ssh-harden.sh --revert   إلغاء (يرجّع زي ما كان)
#
# الأمان: الإعداد في ملف لوحده (/etc/ssh/sshd_config.d/60-snitunnel-harden.conf)، و`sshd -t` قبل أي إعادة تحميل
# (لو فيه غلط بيتشال الملف ومفيش حاجة بتتغيّر)، والـ reload مابيقطعش جلسات SSH المفتوحة.
set -e
CONF_DIR=/etc/ssh/sshd_config.d
CONF=$CONF_DIR/60-snitunnel-harden.conf
MAIN=/etc/ssh/sshd_config
MARK="# snitunnel: Include (ssh-harden.sh)"
KEYS="x11forwarding allowagentforwarding maxauthtries loglevel logingracetime allowtcpforwarding port passwordauthentication permitrootlogin"
G='\033[0;32m'; Y='\033[1;33m'; R='\033[0;31m'; N='\033[0m'
[ "$EUID" -ne 0 ] && { echo -e "${R}لازم root${N}"; exit 1; }
SSHD=$(command -v sshd || echo /usr/sbin/sshd)
[ -x "$SSHD" ] || { echo -e "${R}sshd مش موجود${N}"; exit 1; }

show() {
  echo -e "${Y}القيم الفعلية دلوقتي:${N}"
  "$SSHD" -T 2>/dev/null | grep -Ei "^($(echo $KEYS | tr ' ' '|')) " | sed 's/^/  /'
}

reload_ssh() {
  # Ubuntu 24.04: ssh.socket بيشغّل sshd لكل اتصال فبيقرا الإعداد الجديد لوحده؛ غير كده reload
  for s in ssh sshd; do
    if systemctl is-active --quiet "$s" 2>/dev/null; then systemctl reload "$s" && echo -e "${G}اتعمل reload لـ $s (الجلسات المفتوحة ماتقطعتش)${N}"; return; fi
  done
  echo -e "${Y}خدمة ssh مش شغّالة كخدمة دايمة (غالباً ssh.socket) — الإعداد بيتقري مع كل اتصال جديد${N}"
}

if [ "$1" = "--status" ]; then
  [ -f "$CONF" ] && echo -e "${G}التقوية مفعّلة ($CONF)${N}" || echo -e "${Y}التقوية مش مفعّلة${N}"
  show; exit 0
fi

if [ "$1" = "--revert" ]; then
  rm -f "$CONF"
  if grep -qF "$MARK" "$MAIN"; then
    cp -a "$MAIN" "$MAIN.bak-snitunnel-revert"
    awk -v m="$MARK" '$0==m{skip=1;next} skip{skip=0;next} {print}' "$MAIN.bak-snitunnel-revert" > "$MAIN"
  fi
  "$SSHD" -t && reload_ssh
  echo -e "${G}اتلغت التقوية${N}"; show; exit 0
fi

mkdir -p "$CONF_DIR"
# لازم الملف ده يتقري قبل أي إعداد في sshd_config (أول قيمة هي اللي بتمشي)
if ! grep -Eq '^\s*Include\s+/etc/ssh/sshd_config\.d/\*\.conf' "$MAIN"; then
  cp -a "$MAIN" "$MAIN.bak-snitunnel"
  sed -i "1i $MARK\nInclude /etc/ssh/sshd_config.d/*.conf" "$MAIN"
  echo -e "${Y}اتضاف سطر Include في أول $MAIN (نسخة احتياطية: $MAIN.bak-snitunnel)${N}"
fi

cat > "$CONF" <<'CFG'
# SniTunnel — تقوية SSH (server/ssh-harden.sh). للإلغاء: bash ssh-harden.sh --revert
X11Forwarding no
AllowAgentForwarding no
MaxAuthTries 3
LogLevel VERBOSE
LoginGraceTime 30
CFG
chmod 644 "$CONF"

if ! "$SSHD" -t; then
  rm -f "$CONF"
  echo -e "${R}sshd -t رفض الإعداد — اتشال ومفيش حاجة اتغيّرت${N}"; exit 1
fi
reload_ssh

# التأكد إن القيم مشيت فعلاً، وإن اللي التطبيق محتاجه زي ما هو
T=$("$SSHD" -T 2>/dev/null)
ok=1
for kv in "x11forwarding no" "allowagentforwarding no" "maxauthtries 3" "loglevel verbose" "logingracetime 30"; do
  echo "$T" | grep -qix "$kv" || { echo -e "${R}✗ $kv مامشيش (فيه إعداد قبله بيغلبه؟)${N}"; ok=0; }
done
echo "$T" | grep -qi "^allowtcpforwarding no" && echo -e "${R}⚠ AllowTcpForwarding مقفول من قبل — SSH-TLS ودخول اللوحة من جوه النفق مش هيشتغلوا${N}"
[ $ok = 1 ] && echo -e "${G}✓ التقوية اتطبّقت${N}"
show
echo -e "${Y}جرّب من التطبيق: افتح «لوحة الخادم» وانت متصل — لازم تدخل عادي.${N}"
