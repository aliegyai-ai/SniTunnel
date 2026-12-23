from lab import *
A=[("ws",22.8,0,.0005),("ws",16.1,60,.0005),("ws",14.8,20,.0005),("ws",11.7,40,.0005)]
SC={
 "ali":   dict(ways=A),
 "line":  dict(ways=[("ws",0,0,0),("ws",0,20,0),("ws",0,40,0),("ws",0,60,0)],link=20),
 "uneven":dict(ways=[("ws",20,0,0),("ws",8,40,0),("ws",2,150,0),("ws",1,200,0)]),
 "loss":  dict(ways=[(k,m,e,.01) for k,m,e,_ in A]),
 "hy":    dict(ways=[("hy",12,0,.0005),("ws",16.1,60,.0005),("ws",14.8,20,.0005),("ws",11.7,40,.0005)]),
}
U="http://"+ORG+"/d/900000000"; RR,BD="127.0.0.1:1080","127.0.0.1:1090"
def speed(n):
    with Lab(n[:5]+"s",**SC[n]) as l:
        o=[f"== {n}: سرعة"]
        for i in range(4): o.append(f"way{i+1} x1  "+l.do("get",f"127.0.0.1:{1081+i}",U,1,5))
        o.append("now  x8  "+l.do("get",RR,U,8,8)); N="keeper" if K else "bond"; c0=l.cpu(N); o.append("BOND x1  "+l.do("get",BD,U,1,10)); c1=l.cpu(N); o.append(l.stats()); o.append("BOND x8  "+l.do("get",BD,U,8,8)); o.append(f"cpu bond-client {c1[0]-c0[0]:.2f}s/10s, mem {c1[1]}MB"); return "\n".join(o)
def small(n):
    with Lab(n[:5]+"p",**SC[n]) as l:
        o=[f"== {n}: صفحات ورفع وسلامة"]
        for k,p in (("now ",RR),("BOND",BD)): o.append(f"{k} page idle       "+l.do("page",p,ORG,24))
        for k,p in (("now ",RR),("BOND",BD)):
            g=l.sp(l.a,B+"/tool.bin","get",p,U,"1","12"); time.sleep(3); o.append(f"{k} page + download "+l.do("page",p,ORG,24)); g.kill()
        time.sleep(1.5)
        for k,p in (("now ",RR),("BOND",BD)): o.append(f"{k} upload "+l.do("put",p,ORG,6))
        o.append("BOND hash "+l.do("hash",BD,f"http://{ORG}/d/20000000")); return "\n".join(o)
R=[("xh",22.8,0,.0005),("ws",14.8,20,.0005),("hy",16.1,60,.0005),("xh",11.7,40,.0005)]   # أنواع طرق علي وسرعاتها
SC["real"]=dict(ways=R)
def fault(n):   # الأعطال بعد 6 ثواني من بداية التنزيل
    k,rng,secs={"one":("طريق (الأسرع) سكت",[8001],99),"three":("3 طرق سكتوا مع بعض",[8001,8002,8003],99),"blink":("كله سكت 5 ثواني ورجع",[8001,8002,8003,8004],5),"cut":("طريق اتخنق لـ 0.3",[],0)}[n]
    F=11.0; W=[list(x) for x in R]
    with Lab("f"+n,W,rules=[{"r":"closed","on":"server","port":[p],"from":F,"to":F+secs} for p in rng]) as l:
        o=[f"== {k} بعد 5 ثواني"]; g={}
        time.sleep(max(0,l.t0+F-5-time.time()))
        g=[(m,l.sp(l.a,B+"/tool.bin","get",p,U,"1","14")) for m,p in (("BOND",BD),)]; time.sleep(14.5)
        for i,(m,p) in enumerate(g): o.append(f"{m} x1 "+open(f"{l.T}/log.{l.P.index(p)}").read().strip())
        o.append(f"BOND page after "+l.do("page",BD,ORG,24)); o.append(open(f"{l.T}/log.{l.P.index(l.srv)}").read()[-900:]); return "\n".join(o)
def fnow(n):    # نفس العطل على الشكل الحالي (من غير استبدال التطبيق للطريق): 8 تنزيلات
    rng={"one":[8001],"three":[8001,8002,8003]}[n]; F=11.0
    with Lab("n"+n,[list(x) for x in R],rules=[{"r":"closed","on":"server","port":[p],"from":F,"to":99} for p in rng]) as l:
        time.sleep(max(0,l.t0+F-5-time.time())); return f"== now x8, {n}: "+l.do("get",RR,U,8,12)
def cut(n):
    F=11.0
    class L2(Lab): pass
    l=Lab("cut",[list(x) for x in R]); l.slow={"on":"server","port":[8001],"mbps":0.3,"buf":300,"from":F,"to":99}
    with l:
        time.sleep(max(0,l.t0+F-5-time.time())); o=["== أسرع طريق اتخنق لـ 0.3 بعد 5 ثواني","BOND x1 "+l.do("get",BD,U,1,14)]; o.append(l.stats()); return "\n".join(o)
def idle(n):    # تنزيل بعد سكوت
    with Lab("idle",[list(x) for x in R]) as l:
        o=["== تنزيل بعد سكوت 25 ثانية"]; time.sleep(25); o.append("BOND x1 "+l.do("get",BD,U,1,8)); o.append(l.stats()); o.append(open(f"{l.T}/log.{l.P.index(l.srv)}").read()[-500:]); return "\n".join(o)
if __name__=="__main__": print({"speed":speed,"small":small,"fault":fault,"fnow":fnow,"cut":cut,"idle":idle}[sys.argv[1]](sys.argv[2]),flush=True)
