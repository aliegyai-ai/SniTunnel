# «خارج التمويه»: تطبيق واحد من جوه الـ TUN بيخرج مباشر والباقي من النفق — والوجهة شايفة مين
from plab import *
import socket,threading,random
n='ps'
with make(n,2,1200) as L:
    srv='''import http.server
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(s): b=s.client_address[0].encode(); s.send_response(200); s.send_header("Content-Length",str(len(b))); s.end_headers(); s.wfile.write(b)
    def log_message(s,*a): pass
http.server.ThreadingHTTPServer(("0.0.0.0",8020),H).serve_forever()'''
    L.sp(L.b,'python3','-c',srv)
    dec='''import socket,struct
s=socket.create_server(("127.0.0.1",17333))
while True:
    c,_=s.accept(); m=c.recv(13,socket.MSG_WAITALL); sp,dp=struct.unpack("!HH",m[8:12]); print(socket.inet_ntoa(m[:4]),sp,socket.inet_ntoa(m[4:8]),dp,m[12],flush=True); c.sendall(b"\\1" if 30000<=sp<30100 else b"\\0"); c.close()'''
    L.sp(L.a,'python3','-c',dec); dl=L.P[-1]; dlog=open(f"{L.T}/log.{len(L.P)-1}")
    L.P.append(sp.Popen(['ip','netns','exec',L.a,B+'/keeper','direct','-listen','127.0.0.1:1096','-dns','198.18.50.1'],stdin=sp.PIPE,stdout=sp.DEVNULL))
    A=Apps(L,env={'SNITUNNEL_SPLIT':'17333:1096'}); time.sleep(1)
    try:
        g=lambda p: sp.run(['ip','netns','exec',A.x,'curl','-s','--noproxy','*','-m','6','--local-port',str(p),'http://198.18.50.1:8020/'],capture_output=True,text=True).stdout
        for p in (30001,40001,30002,40002): print(p,'←',g(p))
        dl.kill(); time.sleep(.3); print('من غير مين يجاوب:',g(30005)); print(dlog.read())
    finally: A.close()
