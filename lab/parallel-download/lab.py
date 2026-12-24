import json,os,subprocess as sp,sys,time,tempfile,signal,shutil
B=os.environ.get("LAB_BIN") or os.path.dirname(os.path.abspath(__file__)); X=os.environ.get("XRAY",B+"/xray"); HY=os.environ.get("HYSTERIA",B+"/hysteria"); SRV="198.18.7.7"; ORG="198.18.50.1:80"; U="11111111-2222-4333-8444-555555555555"; K=os.environ.get("KEEPER")   # KEEPER=برنامج keeper الحقيقي (native/keeper) بدل النموذج
sh=lambda c:sp.run(c,shell=True,check=True,capture_output=True,text=True).stdout
class Lab:
    """ways = [(نوع ws|tcp|hy، Mbps، RTT زيادة، فقد)]"""
    def __init__(s,name,ways,link=100,rtt=80,loss=0.0005,flow=0,rules=(),buf=300,out=0,jitter=2,plain=False,env=None):
        s.jit,s.plain,s.env=jitter,plain,env or {}
        s.n=name; s.a,s.b=name+"p",name+"w"; s.T=tempfile.mkdtemp(prefix="snilab_"+name); s.P=[]; s.ways=ways; s.c=(link,rtt,loss,flow,list(rules),buf)
    def sp(s,ns,*a,wait=False,env=None,inp=False):
        f=open(f"{s.T}/log.{len(s.P)}","w"); p=sp.Popen((["ip","netns","exec",ns] if ns else [])+list(a),stdin=sp.PIPE if inp else sp.DEVNULL,stdout=sp.PIPE if wait else f,stderr=f,text=True,env={**os.environ,**(env or {})}); s.P.append(p)
        if wait: assert p.stdout.readline().strip()=="ready",open(f.name).read()[-800:]
        return p
    def __enter__(s):
        try: return s.up()
        except BaseException: s.__exit__(); raise
    def up(s):
        a,b,T=s.a,s.b,s.T; link,rtt,loss,flow,rules,buf=s.c
        for n in (a,b): sh(f"ip netns add {n}; ip -n {n} link set lo up")
        for n,d in ((a,"rm0"),(b,"wan0")): sh(f"ip netns exec {n} ip tuntap add {d} mode tun")
        # المحاكي بيفتح rmnet0/wan0
        sh(f"ip -n {a} link set rm0 name rmnet0; ip -n {a} addr add 100.72.9.2/32 dev rmnet0; ip -n {a} link set rmnet0 mtu 1460 txqueuelen 20000 up; ip -n {a} route add default dev rmnet0")
        sh(f"ip -n {b} addr add {SRV}/32 dev lo; ip -n {b} addr add 198.18.50.1/32 dev lo; ip -n {b} link set wan0 mtu 1460 txqueuelen 20000 up; ip -n {b} route add 203.0.113.0/24 dev wan0 src {SRV}")
        ib,ob,ci,rl,paths=[],[],[],[],[]
        sh(f"openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 9 -subj /CN=lab.test -addext subjectAltName=DNS:lab.test -keyout {T}/k -out {T}/c 2>/dev/null")
        pin=sh(f"openssl x509 -in {T}/c -outform der | sha256sum").split()[0]
        for i,(k,mb,ex,ls) in enumerate(s.ways):
            p=8001+i; paths.append({"on":"server","port":[p],"mbps":mb,"extra":ex,"loss":ls,"buf":buf,"flow":flow})
            if k!="hy":
                net={"ws":{"network":"ws","wsSettings":{"path":"/v"}},"tcp":{"network":"tcp"},"xh":{"network":"xhttp","xhttpSettings":{"path":"/x"}}}[k]
                alpn=["h2"] if k=="xh" else ["http/1.1"]; net["security"]="tls"; cnet=dict(net,tlsSettings={"serverName":"lab.test","fingerprint":"chrome","alpn":alpn,"pinnedPeerCertSha256":pin}); net=dict(net,tlsSettings={"alpn":alpn,"certificates":[{"certificateFile":T+"/c","keyFile":T+"/k"}]})
                ib.append({"port":p,"protocol":"vless","settings":{"clients":[{"id":U}],"decryption":"none"},"streamSettings":net}); o={"protocol":"vless","settings":{"address":SRV,"port":p,"id":U,"encryption":"none"},"streamSettings":cnet}
            else:
                open(f"{T}/hs.yaml","w").write(f"listen: :{p}\ntls:\n  cert: {T}/c\n  key: {T}/k\nauth:\n  type: password\n  password: x\nignoreClientBandwidth: true\n")
                open(f"{T}/hc.yaml","w").write(f"server: {SRV}:{p}\nauth: x\ntls:\n  sni: lab.test\n  insecure: true\nsocks5:\n  listen: 127.0.0.1:{2081+i}\n")
                o={"protocol":"socks","settings":{"servers":[{"address":"127.0.0.1","port":2081+i}]}}
            o["tag"]=f"w{i+1}"; ob.append(o); ci.append({"tag":f"i{i+1}","listen":"0.0.0.0","port":1081+i,"protocol":"socks","settings":{"udp":True},"streamSettings":{"sockopt":{"customSockopt":[{"network":"tcp","level":"1","opt":"8","value":"32768","type":"int"}]}}}); rl.append({"inboundTag":[f"i{i+1}"],"outboundTag":f"w{i+1}"})
        ci.append({"tag":"rr","listen":"127.0.0.1","port":1080,"protocol":"socks","settings":{"udp":True},"streamSettings":{"sockopt":{"customSockopt":[{"network":"tcp","level":"1","opt":"8","value":"32768","type":"int"}]}}}); rl.append({"inboundTag":["rr"],"balancerTag":"b"})
        json.dump({"log":{"loglevel":"error"},"inbounds":ib,"outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]}}]},open(T+"/s.json","w"))
        json.dump({"log":{"loglevel":"error"},"policy":{"levels":{"0":{"bufferSize":4}}},"inbounds":ci,"outbounds":ob,"routing":{"rules":rl,"balancers":[{"tag":"b","selector":["w"],"strategy":{"type":"roundRobin"}}]}},open(T+"/c.json","w"))
        json.dump({"seed":1,"phone_ns":a,"world_ns":b,"phone_ip":"100.72.9.2","server":[SRV],"nat":"203.0.113.0/24","log":T+"/net.jsonl","sock":T+"/s","link":{"down":link,"up":float(os.environ.get("UP",link/3)),"buf":float(os.environ.get("RBUF",400)),"jitter":s.jit,"loss":loss,"swing":0,"gap":0,"idle":0},"rtt":{"server":rtt,"web":rtt,"cf":rtt,"google":rtt,"dns":rtt},"redir":[],"zones":{},"cf":{"ranges":[],"good24":1,"in_good":1,"in_bad":1,"site":1,"life":0,"quic":1,"lock":[1,2],"ports":[443]},"rules":rules,"paths":paths+([s.slow] if getattr(s,"slow",0) else []),"nat_idle":600,"nat_move":0},open(T+"/net.json","w"))
        s.sp(b,B+"/tool.bin","origin",ORG); s.sp(b,X,"run","-c",T+"/s.json"); s.srv=(s.sp(b,os.environ.get("KS",K),"server","-listen","0.0.0.0:7100","-allow-private") if K else s.sp(b,B+"/bond","server","0.0.0.0:7100",env=s.env)) if not s.plain else s.sp(b,B+"/tool.bin","fwd","127.0.0.1:7100","10.201.0.1:7100")
        hy=any(w[0]=="hy" for w in s.ways)
        if hy: s.sp(b,HY,"server","-c",T+"/hs.yaml",env={"HYSTERIA_DISABLE_UPDATE_CHECK":"1"})
        time.sleep(.6); s.t0=time.time(); s.sp(None,B+"/lab","net",T+"/net.json",wait=True)
        if hy: s.sp(a,HY,"client","-c",T+"/hc.yaml",env={"HYSTERIA_DISABLE_UPDATE_CHECK":"1"})
        s.sp(a,X,"run","-c",T+"/c.json"); time.sleep(1.2)
        if not s.plain: s.bond(1090,s.env); time.sleep(1.2)
        return s
    def bond(s,port,env=None): s.cl=s.client(f"127.0.0.1:{port}",[f"127.0.0.1:{1081+i}" for i in range(len(s.ways))],env) if K else s.sp(s.a,B+"/bond","client",f"127.0.0.1:{port}","127.0.0.1:7100",",".join(f"127.0.0.1:{1081+i}" for i in range(len(s.ways))),env=env)
    def client(s,listen,ways,env=None):
        """keeper bond: الطرق على stdin زي التطبيق. اللي آخره $ = داتا"""
        p=s.sp(s.a,K,"bond","-listen",listen,"-fallback","127.0.0.1:1080",inp=True)
        fl=float((env or {}).get("FLOOR",0))*125000
        p.stdin.write(f"PAID {int(fl)} 500000000\n"+"".join(f"WAY {'d' if w[-1]=='$' else 'w'}{i+1} {w.rstrip('$')} 127.0.0.1:7100 {'paid' if w[-1]=='$' else 'free'}\n" for i,w in enumerate(ways))); p.stdin.flush(); return p
    def kstat(s,p): return ([x for x in open(f"{s.T}/log.{s.P.index(p)}").read().split("\n") if x.startswith("STAT") and ":" in x] or [""])[-1]
    def do(s,*a,t=60): return sp.run(["ip","netns","exec",s.a,B+"/tool.bin",*map(str,a)],capture_output=True,text=True,timeout=t).stdout.strip()
    def stats(s): return s.kstat(s.cl) if K else sh(f"ip netns exec {s.b} curl -s --noproxy '*' 127.0.0.1:7099/stats").strip()
    def cpu(s,p):
        q=sp.run(f"ip netns pids {s.a}",shell=True,capture_output=True,text=True).stdout.split()
        for x in q:
            if p in open(f"/proc/{x}/cmdline").read(): v=open(f"/proc/{x}/stat").read().split(); return (int(v[13])+int(v[14]))/100,int(open(f"/proc/{x}/statm").read().split()[1])*4//1024
    def __exit__(s,*x):
        for p in reversed(s.P): p.kill()
        for p in s.P: p.wait()
        for n in (s.a,s.b):
            for q in sp.run(f"ip netns pids {n} 2>/dev/null",shell=True,capture_output=True,text=True).stdout.split():
                try: os.kill(int(q),9)
                except OSError: pass
            sp.run(f"ip netns del {n} 2>/dev/null",shell=True)
        if not os.environ.get("KEEP"): shutil.rmtree(s.T)
