from lab import *
def load(n,N,secs,path="/vless",rate=800): return subprocess.Popen(["ip","netns","exec",n.c,"python3",D+"/lab.py","load",str(N),str(secs),path,str(rate)],stdout=subprocess.PIPE,text=True)
def nth(p): return sh(f"cat /proc/{p}/status | grep -E 'VmRSS|Threads' | tr -s '\\t \\n' ' '",False)
def pidof(n,name): return sh(f"ip netns pids {n.s} | while read p; do grep -q {name} /proc/$p/cmdline && ! grep -q setpriv /proc/$p/comm && echo $p; done | tail -1",False).strip()
def old(files,tasks,N):
    with Net("o"+str(files)[:1]) as n:
        p=n.ws80(files,tasks); l=load(n,N,9); time.sleep(8); m=nth(pidof(n,"ws80.py")) if p.poll() is None else "DEAD"; r=l.communicate()[0].strip(); err=[x for x in open(n.T+"/log1").read().splitlines() if x and not x.startswith(" ")][-1:]
        return f"ws80 files={files} tasks={tasks}, {N} conns: {r} | process: {m} {err}"
def new(N):
    with Net("n") as n:
        n.ws80(20000,4915); n.door(); n.rule(1); l=load(n,N,14,rate=1500); time.sleep(12); m=nth(pidof(n,"8079")); return f"door, {N} conns: {l.communicate()[0].strip()} | {m}"
def tight():   # الباب نفسه بحد 1024 زي ws80 القديم: يقع ولا يستنى؟
    with Net("t") as n:
        n.ws80(20000,4915); p=n.sp(n.s,"setpriv","--reuid","65534","--clear-groups",D+"/door","-listen",":8079","-route","/vless=127.0.0.1:10001",pre=("prlimit","--nofile=1024")); time.sleep(.3); n.rule(1); l=load(n,900,8); time.sleep(6); r=l.communicate()[0].strip(); l=load(n,200,3); return f"door files=1024, 900 conns: {r} | still running: {p.poll() is None}; 200 after the crowd: {l.communicate()[0].strip()}"
def local():   # nginx على 443 بيكلّم 127.0.0.1:80 من جوه الخادم: لازم يعدّي على الباب، والباب نفسه لأ (مفيش لفّة)
    with Net("k") as n:
        n.ws80(20000,4915); n.door(); n.rule(1); q=lambda p:sh(f"ip netns exec {n.s} curl -s -m 2 -o /dev/null -w '%{{http_code}}' -H 'Upgrade: websocket' -H 'Connection: Upgrade' http://127.0.0.1{p} || true",False)
        return f"from inside: /vless {q('/vless')}, / {q('/')}, door saw {sh(f'ip netns exec {n.s} curl -s 127.0.0.1:7070').strip()}"
def live():
    o=[]
    with Net("l") as n:
        w=n.ws80(20000,4915); l=load(n,200,9); time.sleep(3); n.door(); n.rule(1); time.sleep(.2); l2=load(n,200,5); o.append("install under load, 200 old: "+l.communicate()[0].strip()); o.append("   200 new after: "+l2.communicate()[0].strip()+" | door: "+sh(f"ip netns exec {n.s} curl -s 127.0.0.1:7070").strip())
        q=lambda path:sh(f"ip netns exec {n.c} curl -s -m 2 -o /dev/null -w '%{{http_code}}' -H 'Upgrade: websocket' -H 'Connection: Upgrade' http://10.77.0.2{path} || true",False)
        o.append("unknown path (/) -> ws80: "+q("/")+",  weird payload -> ws80: "+sh(f"""ip netns exec {n.c} timeout 2 python3 -c "import socket;s=socket.create_connection(('10.77.0.2',80));s.sendall(b'PATCH x@/y [split]CONNECT\\r\\n\\r\\n');print(s.recv(40))" """,False).strip())
        w.kill(); os.system(f"kill -9 {pidof(n,'ws80.py')} 2>/dev/null"); o.append("ws80 killed: tunnel path "+q("/vless")+", other path "+q("/"))
        n.ws80(20000,4915); l=load(n,300,8); time.sleep(3); d=pidof(n,"8079"); t=time.time(); os.kill(int(d),9); n.rule(0); dt=time.time()-t; l2=load(n,200,3); o.append(f"door killed: rule removed after {dt*1000:.0f} ms; 200 new: "+l2.communicate()[0].strip()); o.append("   300 that were on it: "+l.communicate()[0].strip())
    return "\n".join(o)
def real():   # Xray حقيقي: WS وXHTTP، ws80 قدام door
    def cfg(net,port,srv): 
        st={"network":net,"wsSettings":{"path":"/vless"}} if net=="ws" else {"network":"xhttp","xhttpSettings":{"path":"/xh","mode":"auto" if srv else "packet-up"}}
        return st
    with Net("r") as n:
        n.P[0].kill(); time.sleep(.2)
        for name,net,port in (("s1","ws",10001),("s2","xhttp",10880)):
            json.dump({"log":{"loglevel":"warning"},"inbounds":[{"listen":"127.0.0.1","port":port,"protocol":"vless","settings":{"clients":[{"id":ID}],"decryption":"none"},"streamSettings":cfg(net,port,1)}],"outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]}}]},open(f"{n.T}/{name}.json","w")); n.sp(n.s,X,"run","-c",f"{n.T}/{name}.json")
        json.dump({"log":{"loglevel":"warning"},"inbounds":[{"tag":t,"listen":"127.0.0.1","port":p,"protocol":"socks","settings":{}} for t,p in (("ws",1081),("xhttp",1082))],"outbounds":[{"tag":"o"+t,"protocol":"vless","settings":{"vnext":[{"address":"10.77.0.2","port":80,"users":[{"id":ID,"encryption":"none"}]}]},"streamSettings":cfg(t,0,0)} for t in ("ws","xhttp")],"routing":{"rules":[{"inboundTag":[t],"outboundTag":"o"+t} for t in ("ws","xhttp")]}},open(f"{n.T}/c.json","w")); n.sp(n.c,X,"run","-c",f"{n.T}/c.json")
        os.system(f"head -c 60000000 /dev/urandom > {n.T}/f"); H=sh(f"sha256sum {n.T}/f").split()[0]; n.sp(n.s,"python3","-m","http.server","9000","--bind","127.0.0.1","-d",n.T)
        n.ws80(20000,4915); n.door(); time.sleep(1); o=[]
        for w in ("ws80","door"):
            if w=="door": n.rule(1)
            for t,p in (("ws",1081),("xhttp",1082)):
                sh(f"rm -f {n.T}/g.{t}"); r=sh(f"ip netns exec {n.c} sh -c 'curl -s -m 20 -x socks5h://127.0.0.1:{p} http://127.0.0.1:9000/f -o {n.T}/g.{t} -w \"%{{speed_download}} %{{http_code}}\"'",False).split(); g=sh(f"sha256sum {n.T}/g.{t}",False).split()
                t0=time.time(); c=sh(f"ip netns exec {n.c} sh -c 'for i in $(seq 40); do curl -s -m 5 -x socks5h://127.0.0.1:{p} http://127.0.0.1:9000/s2.json -o /dev/null -w \"%{{http_code}} %{{time_total}}\\n\" & done; wait'",False).split("\n")
                ts=sorted(float(x.split()[1])*1000 for x in c if x.startswith("200")); o.append(f"{w} {t}: {float(r[0])*8/1e6:.0f} Mbps, same={bool(g) and g[0]==H}, 40 small: {len(ts)} ok, middle {ts[len(ts)//2] if ts else 0:.0f} ms")
        o.append("door saw: "+sh(f"ip netns exec {n.s} curl -s 127.0.0.1:7070").strip()); return "\n".join(o)
def rep(big):   # Xray حقيقي: WS وXHTTP، ws80 قدام door
    def cfg(net,port,srv): 
        st={"network":net,"wsSettings":{"path":"/vless"}} if net=="ws" else {"network":"xhttp","xhttpSettings":{"path":"/xh","mode":"auto" if srv else "packet-up"}}
        return st
    with Net("p"+str(big)) as n:
        n.P[0].kill(); time.sleep(.2)
        for name,net,port in (("s1","ws",10001),("s2","xhttp",10880)):
            json.dump({"log":{"loglevel":"warning"},"inbounds":[{"listen":"127.0.0.1","port":port,"protocol":"vless","settings":{"clients":[{"id":ID}],"decryption":"none"},"streamSettings":cfg(net,port,1)}],"outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]}}]},open(f"{n.T}/{name}.json","w")); n.sp(n.s,X,"run","-c",f"{n.T}/{name}.json")
        json.dump({"log":{"loglevel":"warning"},"inbounds":[{"tag":t,"listen":"127.0.0.1","port":p,"protocol":"socks","settings":{}} for t,p in (("ws",1081),("xhttp",1082))],"outbounds":[{"tag":"o"+t,"protocol":"vless","settings":{"vnext":[{"address":"10.77.0.2","port":80,"users":[{"id":ID,"encryption":"none"}]}]},"streamSettings":cfg(t,0,0)} for t in ("ws","xhttp")],"routing":{"rules":[{"inboundTag":[t],"outboundTag":"o"+t} for t in ("ws","xhttp")]}},open(f"{n.T}/c.json","w")); n.sp(n.c,X,"run","-c",f"{n.T}/c.json")
        os.system(f"head -c 60000000 /dev/urandom > {n.T}/f"); H=sh(f"sha256sum {n.T}/f").split()[0]; n.sp(n.s,"python3","-c","import http.server as h,functools;h.ThreadingHTTPServer.request_queue_size=%d;h.ThreadingHTTPServer(('127.0.0.1',9000),functools.partial(h.SimpleHTTPRequestHandler,directory='%s')).serve_forever()"%(1024 if big else 5,n.T))
        n.ws80(20000,4915); n.door(); time.sleep(1); o=[]
        ov=lambda:[int(x) for x in sh(f"ip netns exec {n.s} nstat -az TcpExtListenOverflows TcpExtListenDrops | awk 'NR>1{{print $2}}'").split()]
        for w in ("ws80","door"):
            if w=="door": n.rule(1)
            for t,p in (("ws",1081),("xhttp",1082)):
                m=[]; worst=[]; bad=0; a=ov()
                for _ in range(12):
                    c=sh(f"ip netns exec {n.c} sh -c 'for i in $(seq 40); do curl -s -m 5 -x socks5h://127.0.0.1:{p} http://127.0.0.1:9000/s2.json -o /dev/null -w \"%{{http_code}} %{{time_total}}\\n\" & done; wait'",False).split("\n")
                    ts=sorted(float(x.split()[1])*1000 for x in c if x.startswith("200")); bad+=40-len(ts); m.append(round(ts[len(ts)//2])); worst.append(round(ts[-1]))
                o.append(f"{w} {t}: failed {bad}, middle {m}, worst {max(worst)}, overflow {ov()[0]-a[0]}")
        return ("origin queue 1024" if big else "origin queue 5")+"\n"+"\n".join(o)
a=sys.argv[1]; print({"old1":lambda:old(1024,None,700),"old2":lambda:old(20000,4915,3000),"new":lambda:new(min(10000,20000//2-300)),"live":live,"local":local,"tight":tight,"real":real,"rep0":lambda:rep(0),"rep1":lambda:rep(1)}[a](),flush=True)
