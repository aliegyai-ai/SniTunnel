import asyncio, json, os, resource, subprocess, sys, time, signal, hashlib
D=os.path.dirname(os.path.abspath(__file__)); X=os.environ.get("XRAY","xray"); ID=__import__("uuid").uuid5(__import__("uuid").NAMESPACE_DNS,"snitunnel-lab").__str__()
resource.setrlimit(resource.RLIMIT_NOFILE,(20000,20000))
for k in ("no_proxy","NO_PROXY","http_proxy","HTTP_PROXY","ALL_PROXY","all_proxy"): os.environ.pop(k,None)
WS="import sys,types; m=types.ModuleType('xhroute'); exec("+repr(open(D+"/../../server/xhroute.py").read())+",m.__dict__); sys.modules['xhroute']=m\n#ws80.py\n"+open(D+"/ws80.py").read()
def sh(c,ck=True): return subprocess.run(c,shell=True,check=ck,capture_output=True,text=True).stdout
class Net:
    def __init__(s,n): s.n=n; s.c,s.s=f"dc{n}",f"ds{n}"; s.P=[]; s.T=f"{D}/t{n}"; os.makedirs(s.T,exist_ok=True)
    def __enter__(s):
        for x in (s.c,s.s): sh(f"ip netns del {x}",False); sh(f"ip netns add {x}; ip -n {x} link set lo up")
        sh(f"ip link add e{s.c} type veth peer name e{s.s}; ip link set e{s.c} netns {s.c}; ip link set e{s.s} netns {s.s}; ip -n {s.c} addr add 10.77.0.1/24 dev e{s.c}; ip -n {s.s} addr add 10.77.0.2/24 dev e{s.s}; ip -n {s.c} link set e{s.c} up; ip -n {s.s} link set e{s.s} up")
        sh(f"ip netns exec {s.s} sysctl -qw net.ipv4.ip_unprivileged_port_start=0; ip netns exec {s.s} sysctl -qw net.core.somaxconn=4096; ip netns exec {s.c} sysctl -qw net.ipv4.ip_local_port_range='2000 65000'")
        s.sp(s.s,"python3","-c",ECHO,pre=("prlimit","--nofile=20000")); time.sleep(.4); return s
    def sp(s,ns,*a,pre=()):
        p=subprocess.Popen(["ip","netns","exec",ns,*pre,*a],stdout=open(f"{s.T}/log{len(s.P)}","w"),stderr=subprocess.STDOUT); s.P.append(p); return p
    def ws80(s,files,tasks=None): p=s.sp(s.s,"setpriv","--reuid","12345","--clear-groups","python3","-c",WS,pre=("prlimit",f"--nofile={files}",*([f"--nproc={tasks}"] if tasks else []))); time.sleep(.4); return p
    def door(s): p=s.sp(s.s,"setpriv","--reuid","65534","--clear-groups",D+"/door","-listen",":8079","-stats","127.0.0.1:7070","-route","/xh=127.0.0.1:10880","-route","/vless=127.0.0.1:10001",pre=("prlimit","--nofile=20000","--nproc=4915")); time.sleep(.3); return p
    def rule(s,on):
        x="-A" if on else "-D"; q=f"ip netns exec {s.s} iptables -w -t nat"
        sh(f"{q} {x} PREROUTING -p tcp --syn --dport 80 -m addrtype --dst-type LOCAL -j REDIRECT --to-ports 8079; {q} {x} OUTPUT -o lo -p tcp --syn --dport 80 -m owner ! --uid-owner 65534 -j REDIRECT --to-ports 8079")
    def __exit__(s,*a):
        for p in s.P: p.kill()
        for p in s.P: p.wait()
        for x in (s.c,s.s): sh(f"ip netns pids {x} | xargs -r kill -9; ip netns del {x}",False)
ECHO='''
import asyncio
async def h(r,w):
    try:
        await r.readuntil(b"\\r\\n\\r\\n"); w.write(b"HTTP/1.1 101 Switching Protocols\\r\\n\\r\\n")
        while (d:=await r.read(4096)): w.write(d); await w.drain()
    except Exception: pass
    w.close()
async def m():
    a=[await asyncio.start_server(h,"127.0.0.1",p,backlog=4096) for p in (10001,10022)]; await asyncio.Event().wait()
asyncio.run(m())'''
if len(sys.argv)>2 and sys.argv[1]=="load":   # عميل: N اتصال مفتوح، كل واحد بيبعت ويستنى الرد كل ثانية
    N,secs,path=int(sys.argv[2]),float(sys.argv[3]),sys.argv[4]; rate=float(sys.argv[5]) if len(sys.argv)>5 else 800
    ok=dead=fail=0; first_dead=None; t0=time.time()
    async def one(i):
        global ok,dead,fail,first_dead
        await asyncio.sleep(i/rate); 
        try:
            r,w=await asyncio.wait_for(asyncio.open_connection("10.77.0.2",80),5); w.write(f"GET {path} HTTP/1.1\r\nHost: a\r\nUpgrade: websocket\r\n\r\n".encode()); await asyncio.wait_for(r.readuntil(b"\r\n\r\n"),5)
        except Exception: fail+=1; return
        ok+=1
        try:
            while time.time()-t0<secs: w.write(b"x"*64); await asyncio.wait_for(r.readexactly(64),6); await asyncio.sleep(1)
        except Exception:
            dead+=1; first_dead=first_dead or round(time.time()-t0,1)
        w.close()
    async def main(): await asyncio.gather(*(one(i) for i in range(N)))
    asyncio.run(main()); print(f"opened {ok} of {N}, broken later {dead}"+(f" (first at {first_dead}s)" if dead else "")+f", refused {fail}"); sys.exit()
