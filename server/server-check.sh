#!/bin/bash
# فحص الخادم — قراءة بس، مابيغيّرش أي حاجة (problems.md #112)
#   bash server-check.sh        (حوالي 30 ثانية، وبينزّل لحد 50 ميجا على الخادم نفسه)
#
# بيجاوب على 3 أسئلة، ومن غير ما يطبع أي عنوان IP:
#   1) الخادم هيرجع سليم بعد restart؟ (stunnel، القواعد المحفوظة، تنقّل المنافذ)
#   2) سرعة الخادم نفسه: مباشر وعبر WARP
#   3) الموبايل شغّال على أنهي طريقة دلوقتي، والخط بينه وبين الخادم عامل إيه (السرعة، الضياع، التأخير)
# شغّل فيديو أو تنزيل على الموبايل قبله بثواني عشان السؤال التالت.
set -u
[ "$EUID" -eq 0 ] || { echo "run as root"; exit 1; }
st() { echo "$1 $(systemctl is-active "$1" 2>/dev/null) $(systemctl is-enabled "$1" 2>/dev/null)"; }

echo "== after a reboot"
for s in stunnel@stunnel stunnel.target hy2-hop ufw netfilter-persistent; do st "$s"; done
R=/etc/iptables/rules.v4
if [ -f $R ]; then
  echo "saved rules: $(TZ=Africa/Cairo date -r $R '+%F %H:%M') Cairo, hiddify: $(grep -ci hiddify $R), udp to 443: $(grep -E 'PREROUTING.*-p udp.*--to-ports 443' $R | grep -oE 'dport [0-9:]+' | cut -c7- | xargs)"
fi
echo "saved INPUT policy: $(grep -m1 '^:INPUT' $R 2>/dev/null | awk '{print $2}'), now: $(iptables -S INPUT 2>/dev/null | head -1 | awk '{print $3}')"
[ -d /root/hiddify-off-backup ] && echo "hiddify backup: cron $(ls /root/hiddify-off-backup/cron.d 2>/dev/null | wc -l), units $(find /root/hiddify-off-backup/systemd -name '*hiddify*' 2>/dev/null | wc -l)"

echo "== server speed (25 MB each)"
U='https://speed.cloudflare.com/__down?bytes=25000000'
dl() { curl -s -o /dev/null -m 12 -w '%{size_download} %{speed_download}' "$@" "$U" | awk '{if ($1<100000) print "failed"; else printf "%.0f Mbps\n", $2*8/1e6}'; }
echo "direct: $(dl)"
echo "WARP:   $(dl -x socks5h://127.0.0.1:40000)"

echo "== phone, 10 seconds"
python3 -I - <<'PY'
import re, subprocess, time
def out(*c):
    try: return subprocess.run(c, capture_output=True, text=True, timeout=15).stdout
    except Exception: return ""
listen = {l.split()[3].rsplit(":", 1)[1] for l in out("ss", "-Htln").splitlines() if len(l.split()) > 3}
def unit(pid):
    try: m = re.search(r"([^/\n]+)\.service", open(f"/proc/{pid}/cgroup").read()); return m and m.group(1)
    except OSError: return None
def snap():
    d = {}; key = None
    for l in out("ss", "-Htinp", "state", "established").splitlines():
        if not l[:1].isspace():
            f = l.split(); key = None
            if len(f) < 4: continue
            port = f[2].rsplit(":", 1)[1]; m = re.search(r'\("([^"]+)",pid=(\d+)', l)
            if port in listen and m: key = (f[2], f[3]); d[key] = {"name": unit(m[2]) or m[1], "port": port}
        elif key:
            g = lambda k: float((re.search(r"\b" + k + r":([\d.]+)", l) or [0, 0])[1])
            r = re.search(r"delivery_rate ([\d.]+)bps", l)
            d[key].update(sent=g("bytes_sent"), lost=g("bytes_retrans"), rtt=g("rtt"), best=g("minrtt"), rate=float(r[1]) if r else 0)
    return d
def tx():
    n = 0
    for l in open("/proc/net/dev").readlines()[2:]:
        i, v = l.split(":")
        if re.match(r"(eth|en)", i.strip()): n += int(v.split()[8])
    return n
a, ta, t = snap(), tx(), time.time(); time.sleep(10); b, tb, dt = snap(), tx(), time.time() - t
g = {}
for k, s in b.items():
    if "sent" not in s: continue
    e = g.setdefault((s["name"], s["port"]), dict(n=0, sent=0, lost=0, now=0, rate=0, top=0, rtt=0, best=0))
    e["n"] += 1; e["sent"] += s["sent"]; e["lost"] += s["lost"]; e["now"] += s["sent"] - a.get(k, {}).get("sent", 0); e["rate"] = max(e["rate"], s["rate"])
    if s["sent"] >= e["top"]: e["top"], e["rtt"], e["best"] = s["sent"], s["rtt"], s["best"]
for (n, p), e in sorted(g.items(), key=lambda x: -x[1]["now"])[:9]:
    print(f"{n} {p}: now {e['now']*8/dt/1e6:.1f} Mbps, total {e['sent']/1e6:.1f} MB, x{e['n']}, lost {100*e['lost']/max(e['sent'],1):.1f}%, rtt {e['rtt']:.0f} (min {e['best']:.0f}) ms, line {e['rate']/1e6:.0f} Mbps")
print(f"whole server out: {(tb-ta)*8/dt/1e6:.1f} Mbps")
h = [l for l in out("journalctl", "-u", "hysteria-server", "--since", "-30min", "--no-pager", "-o", "cat").splitlines() if "client" in l]
print(f"hysteria last 30 min: connected {sum('client connected' in l for l in h)}, disconnected {sum('client disconnected' in l for l in h)}")
w = [int(l.split()[1]) for l in out("awg", "show", "awg0", "latest-handshakes").splitlines() if len(l.split()) > 1 and l.split()[1] != "0"]
print("amneziawg last handshake: " + (f"{(time.time()-max(w))/60:.0f} min ago" if w else "none"))
PY
