#!/usr/bin/env python3
"""معمل «جلستان معاً» (problems.md #174): خوادم Xray محلية + كود التطبيق (DualLab). من غير نت.
python3 lab/dual/run.py <xray> <java classpath> [مجلد الشغل]
ONLY=Hysteria2 أو ONLY=XHTTP: نوع واحد · PART=1 جنب بعض · 2 منع الرجوع وهو شغّال · 3 منع الرجوع من البداية · 4 جوه بعض (شغّلهم مع بعض عشان الوقت)"""
import http.server, json, os, shutil, socket, socketserver, subprocess, sys, tempfile, threading, time
X, CP = sys.argv[1], sys.argv[2]; W = sys.argv[3] if len(sys.argv) > 3 else tempfile.mkdtemp(); U = '11111111-2222-3333-4444-555555555555'
os.makedirs(W + '/lib', exist_ok=True); shutil.copy(X, W + '/lib/libxray.so')
subprocess.run(['openssl', 'req', '-x509', '-nodes', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-keyout', W + '/k.pem', '-out', W + '/c.pem', '-days', '30', '-subj', '/CN=a.test'], check=True, stderr=subprocess.DEVNULL)
PIN = subprocess.run(['openssl', 'x509', '-in', W + '/c.pem', '-noout', '-fingerprint', '-sha256'], capture_output=True, text=True).stdout.strip().split('=')[1]
def free():
    s = socket.socket(); s.bind(('127.0.0.1', 0)); p = s.getsockname()[1]; s.close(); return p
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(s):
        n = {'/big': 5_000_000, '/slow': 1203}.get(s.path, 2)
        s.send_response(200); s.send_header('Content-Length', str(n)); s.end_headers()
        if s.path == '/big': s.wfile.write(b'x' * n)
        elif s.path == '/slow':
            for _ in range(12): s.wfile.write(b'.' * 100); s.wfile.flush(); time.sleep(.4)
            s.wfile.write(b'END')
        else: s.wfile.write(b'ok')
    def log_message(s, *a): pass
class T(http.server.ThreadingHTTPServer): daemon_threads = True
web = T(('127.0.0.1', 0), H); threading.Thread(target=web.serve_forever, daemon=True).start()
P = {k: free() for k in ('s1', 's2', 's3')}; proc = {}
def cfg(k):
    if k == 's3': i = {"port": P[k], "listen": "127.0.0.1", "protocol": "vless", "settings": {"clients": [{"id": U}], "decryption": "none"}, "streamSettings": {"network": "xhttp", "xhttpSettings": {"path": "/v"}}}
    else: i = {"port": P[k], "listen": "127.0.0.1", "protocol": "hysteria", "settings": {"version": 2, "clients": [{"auth": "labpass"}]}, "streamSettings": {"network": "hysteria", "security": "tls", "tlsSettings": {"alpn": ["h3"], "certificates": [{"certificateFile": W + '/c.pem', "keyFile": W + '/k.pem'}]}, "hysteriaSettings": {"version": 2, "auth": "labpass"}}}
    return {"log": {"loglevel": "warning"}, "inbounds": [i], "outbounds": [{"protocol": "freedom", "settings": {"finalRules": [{"action": "allow"}]}}]}
def start(k):
    json.dump(cfg(k), open(f'{W}/{k}.json', 'w')); proc[k] = subprocess.Popen([X, 'run', '-c', f'{W}/{k}.json'], stdout=open(f'{W}/{k}.log', 'a'), stderr=subprocess.STDOUT); time.sleep(.6)
def stop(k): proc[k].kill(); proc[k].wait()
class C(socketserver.StreamRequestHandler):
    def handle(s): a, k = s.rfile.readline().decode().split(); (start if a == 'start' else stop)(k); s.wfile.write(b'1')
ctl = socketserver.ThreadingTCPServer(('127.0.0.1', 0), C); ctl.daemon_threads = True; threading.Thread(target=ctl.serve_forever, daemon=True).start()
try:
    for k in P: start(k)
    json.dump({"native": W + '/lib', "work": W, "pin": PIN, "uuid": U, "ping": f'http://127.0.0.1:{web.server_port}/ok', "ctl": ctl.server_address[1], "only": os.environ.get("ONLY", ""), "part": os.environ.get("PART", ""), "ports": [P['s1'], P['s2'], P['s3']]}, open(W + '/o.json', 'w'))
    sys.exit(subprocess.run(['java', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-cp', CP, 'com.redteam.snitunnel.net.DualLab', W + '/o.json']).returncode)
finally:
    for p in proc.values(): p.kill()
