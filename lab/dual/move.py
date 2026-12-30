#!/usr/bin/env python3
"""معمل «نقل الجلسة» (problems.md #175): keeper الحقيقي (موبايل + خادم)، والجلسة 1 = Xray حقيقي (Hysteria2 ثم VLESS). من غير نت.
python3 lab/dual/move.py <xray> <keeper>"""
import json, os, socket, subprocess, sys, tempfile, time
X, K = map(os.path.abspath, sys.argv[1:3]); W = tempfile.mkdtemp(); U = '11111111-2222-3333-4444-555555555555'; ps = []
def free(kind=socket.SOCK_STREAM):
    s = socket.socket(socket.AF_INET, kind); s.bind(('127.0.0.1', 0)); p = s.getsockname()[1]; s.close(); return p
def xray(n, c): json.dump(c, open(f'{W}/{n}.json', 'w')); ps.append(subprocess.Popen([X, 'run', '-c', f'{W}/{n}.json'], stdout=open(f'{W}/{n}.log', 'w'), stderr=subprocess.STDOUT))
subprocess.run(['openssl', 'req', '-x509', '-nodes', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-keyout', W + '/k.pem', '-out', W + '/c.pem', '-days', '3', '-subj', '/CN=a.test'], check=True, stderr=subprocess.DEVNULL)
pin = subprocess.run(['openssl', 'x509', '-in', W + '/c.pem', '-noout', '-fingerprint', '-sha256'], capture_output=True, text=True).stdout.strip().split('=')[1]
hp, vp, mp = free(socket.SOCK_DGRAM), free(), free(socket.SOCK_DGRAM); out = [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow"}]}}]
bad = 0
try:
    xray('hs', {"inbounds": [{"port": hp, "listen": "127.0.0.1", "protocol": "hysteria", "settings": {"version": 2, "clients": [{"auth": "labpass"}]}, "streamSettings": {"network": "hysteria", "security": "tls", "tlsSettings": {"alpn": ["h3"], "certificates": [{"certificateFile": W + '/c.pem', "keyFile": W + '/k.pem'}]}, "hysteriaSettings": {"version": 2, "auth": "labpass"}}}], "outbounds": out})
    xray('vs', {"inbounds": [{"port": vp, "listen": "127.0.0.1", "protocol": "vless", "settings": {"clients": [{"id": U}], "decryption": "none"}, "streamSettings": {"network": "xhttp", "xhttpSettings": {"path": "/v"}}}], "outbounds": out})
    ps.append(subprocess.Popen([K, 'move-server', '-host', '127.0.0.1', '-port', str(mp), '-code', W + '/code'], stderr=subprocess.DEVNULL))
    via = {'Hysteria2': {"protocol": "hysteria", "settings": {"version": 2, "address": "127.0.0.1", "port": hp}, "streamSettings": {"network": "hysteria", "security": "tls", "tlsSettings": {"serverName": "a.test", "alpn": ["h3"], "pinnedPeerCertSha256": pin.replace(':', '').lower()}, "hysteriaSettings": {"version": 2, "auth": "labpass"}}},
           'XHTTP': {"protocol": "vless", "settings": {"vnext": [{"address": "127.0.0.1", "port": vp, "users": [{"id": U, "encryption": "none"}]}]}, "streamSettings": {"network": "xhttp", "xhttpSettings": {"path": "/v"}}}}
    run = {}
    for n, o in via.items():
        sp = free(); xray('c' + n, {"inbounds": [{"listen": "127.0.0.1", "port": sp, "protocol": "socks", "settings": {"udp": True, "ip": "127.0.0.1"}}], "outbounds": [o]}); run[n] = sp
    time.sleep(1.5); code = open(W + '/code').read()
    cs = {n: subprocess.Popen([K, 'move', '-via', f'127.0.0.1:{sp}', '-names', 'a.test,b.test', '-mb', '5'], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True) for n, sp in run.items()}
    for p in cs.values(): p.stdin.write(code); p.stdin.flush()
    for n, p in cs.items():
        ev = [json.loads(l) for l in p.communicate(timeout=60)[0].splitlines()]; ok = [e['e'] for e in ev if e.get('ok')] == ['open', 'probe', 'down', 'up', 'hold', 'direct', 'direct']
        bad += not ok; print('✓' if ok else '✗', n, '' if ok else ev)
    s = open('/proc/net/udp').read()
finally:
    for p in ps: p.kill()
sys.exit(bad)
