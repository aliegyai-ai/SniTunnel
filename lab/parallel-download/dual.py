from lab import *
U="http://"+ORG+"/d/900000000"; BD="127.0.0.1:1090"
W=[("xh",0,0,0),("ws",0,20,0),("hy",0,40,0),("xh",0,30,0)]
def dual(tag,wifi,env,rules=(),secs=12,paid=True,page=False):
    """واي فاي (الخط كله محدود) + داتا 14 ميجا، RTT 95، تذبذب، فقد 0.4%"""
    A=Lab(tag+"a",W,link=wifi,rules=rules,env=env); C=Lab(tag+"c",[("tcp",0,0,0)],link=14,rtt=95,loss=.004,jitter=9,plain=True)
    with A, C:
        for x,y,n in ((A.a,C.a,200),(A.b,C.b,201)): sh(f"ip link add v{tag}{n} type veth peer name u{tag}{n}; ip link set v{tag}{n} netns {x}; ip link set u{tag}{n} netns {y}; ip -n {x} addr add 10.{n}.0.1/24 dev v{tag}{n}; ip -n {y} addr add 10.{n}.0.2/24 dev u{tag}{n}; ip -n {x} link set v{tag}{n} up; ip -n {y} link set u{tag}{n} up")
        ways=",".join(f"127.0.0.1:{1081+i}" for i in range(4))+",10.200.0.2:1081$"
        A.cl2=A.client("127.0.0.1:1091",ways.split(","),env) if K else A.sp(A.a,B+"/bond","client","127.0.0.1:1091","127.0.0.1:7100",ways,env=env); time.sleep(1.5); o=[]
        F=rules[0]["from"] if rules else 0
        if F: time.sleep(max(0,A.t0+F-5-time.time()))
        o.append(f"{'':2}wifi + data: "+A.do("get","127.0.0.1:1091",U,1,secs)); st=A.kstat(A.cl2) if K else [x for x in A.stats().split("\n") if x.startswith("w5$")]; o.append("     data used: "+(st if K else st[0].split()[1] if st else "?"))
        if not rules:
            time.sleep(1); o.insert(0,f"{'':2}wifi only  : "+A.do("get",BD,U,1,6))
            o.append("  page wifi+data: "+A.do("page","127.0.0.1:1091",ORG,24))
        else: o.append(open(f"{A.T}/log.{A.P.index(A.srv)}").read()[-420:])
        return "\n".join(o)
dead=[{"r":"closed","on":"server","port":[p],"from":13.0,"to":999} for p in (8001,8002,8003,8004)]
C={"sum":("الخط كله 20 ميجا + الداتا تجمع على طول",lambda:dual("s",20,{})),
   "dead":("الواي فاي وقع خالص بعد 5 ثواني (الداتا للإنقاذ بس، حد 5)",lambda:dual("d",20,{"FLOOR":"5"},rules=dead,secs=14)),
   "weak":("واي فاي ضعيف 1.5 ميجا، الداتا تكمّل لحد 5",lambda:dual("w",1.5,{"FLOOR":"5"})),
   "good":("واي فاي سليم 20، الداتا تكمّل لحد 5 (المفروض ماتتصرفش)",lambda:dual("g",20,{"FLOOR":"5"}))}
if __name__=="__main__": n,f=C[sys.argv[1]]; print("==",n+"\n"+f(),flush=True)
