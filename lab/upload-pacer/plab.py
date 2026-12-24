import os,sys,time,struct,mmap,subprocess as sp
H=os.path.dirname(os.path.abspath(__file__)); B=os.environ['LAB_BIN']; O=os.environ['LAB_OUT']; sys.path.insert(0,H+'/../parallel-download')
def make(n,up=2,buf=1200,down=20,rtt=60,loss=0,ways=None):
    os.environ['UP'],os.environ['RBUF']=str(up),str(buf); import lab
    return lab.Lab(n,ways or [('ws',100,0,0)],link=down,rtt=rtt,loss=loss,plain=True)
TG='198.18.50.1:8000'; WEB=H+'/../app/numbers/web.py'; E={k:v for k,v in os.environ.items() if k not in('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS')}
cp=lambda n: open(f'{O}/{n}.cp').read().strip()
ns=lambda n,*a,**k: sp.Popen(['ip','netns','exec',n]+[str(x) for x in a],stdin=sp.DEVNULL,**k)
class Apps:
    """تطبيقات الموبايل ورا TUN حقيقي: xa ⇄ hev (جوه الموبايل) ⇄ SOCKS المحرّك"""
    def __init__(s,L,port=1081,hev=B+'/hev',udp='udp',env=None):
        s.L,s.x=L,L.n+'x'; T=L.T; s.ctl=T+'/ctl'; open(s.ctl,'wb').write(b'\0'*24)
        sp.run(['ip','netns','add',s.x],check=True)
        open(T+'/hev.yml','w').write(f"tunnel:\n  name: t{L.n}\n  mtu: 1500\nsocks5:\n  address: 127.0.0.1\n  port: {port}\n  udp: '{udp}'\nmisc:\n  log-file: stderr\n  log-level: {(env or {}).get("LOG","warn")}\n")
        s.p=ns(L.a,hev,T+'/hev.yml',env=dict(os.environ,SNITUNNEL_PACE_CTL=s.ctl,SNITUNNEL_SNDBUF=os.environ.get('SB','32768'),LD_PRELOAD=B+'/v4.so',**(env or {})),stdout=open(T+'/hev.log','w'),stderr=sp.STDOUT); L.P.append(s.p); time.sleep(.6)
        for c in (f"ip -n {L.a} link set t{L.n} netns {s.x}",f"ip -n {s.x} link set lo up",f"ip -n {s.x} addr add 10.0.0.2/32 dev t{L.n}",f"ip -n {s.x} link set t{L.n} mtu 1500 up",f"ip -n {s.x} route add default dev t{L.n}"): sp.run(c.split(),check=True)
        f=open(s.ctl,'r+b'); s.m=mmap.mmap(f.fileno(),24)
    def rate(s,bps): s.m[0:8]=struct.pack('q',int(bps/8))
    def stats(s): return struct.unpack('qq',s.m[8:24])
    def close(s):
        s.p.kill(); s.p.wait(); sp.run(['ip','netns','del',s.x])
def tool(n,*a): return ns(n,B+'/site',*a,stdout=sp.PIPE,text=True)
def got(L): return int(sp.run(['ip','netns','exec',L.b,'curl','-s','--noproxy','*','http://'+TG+'/got'],capture_output=True,text=True).stdout or 0)
