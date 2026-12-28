# وقت البحث: مفيش نفق — التطبيقات بتعدّي من المنظّم لنفس الشبكة، ومستكشف المسارات بيقيس من برّه. hunt <اسم> <raw|pace> <طابور> <رفع الخط>
from plab import *
n,mode,buf,up=sys.argv[1],sys.argv[2],float(sys.argv[3]),float(sys.argv[4])
with make(n,up,buf) as L:
    L.sp(L.b,B+'/site','site',TG); L.sp(L.b,'python3',WEB); sp.run(f'ip -n {L.a} route change default dev rmnet0 initcwnd 90',shell=True)
    L.P.append(ns(L.a,B+'/keeper','direct','-listen','127.0.0.1:1095','-dns','198.18.50.1')); L.P[-1].stdin=None
    L.P.append(sp.Popen(['ip','netns','exec',L.a,B+'/keeper','direct','-listen','127.0.0.1:1096','-dns','198.18.50.1'],stdin=sp.PIPE,stdout=sp.DEVNULL,stderr=open(L.T+'/dir','w')))
    A=Apps(L,port=1096); time.sleep(.5)
    try:
        if mode=='pace': L.P.append(ns(L.a,'java','-Xmx200m','-cp',cp('pacer'),'PacerKt',A.ctl,'rmnet0','198.18.50.1','8000',stdout=open(f'{O}/pacer.{n}.log','w'),stderr=sp.STDOUT,env=E))
        time.sleep(2); x=A.x if mode=='pace' else L.a
        u=[tool(x,'ul','-',TG,60) for _ in range(6)]; time.sleep(12); g0,t0=got(L),time.time()
        a=sp.run(['ip','netns','exec',L.a,'java','-Xmx300m','-cp',cp('meter'),'MeterKt'],capture_output=True,text=True,env=E); a=(a.stdout or a.stderr[-500:]).strip()
        print(f"{'بالمنظّم' if mode=='pace' else 'زي دلوقتي'} طابور {buf:.0f}ms خط {up:g}↑\n  {a}\n  رفع وصل {(got(L)-g0)*8/1e6/(time.time()-t0):.2f} Mbps",flush=True)
        for p in u: p.kill()
    finally: A.close()
