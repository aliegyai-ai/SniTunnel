# loop <اسم> <رفع×> <طابور ms> <رفع الخط> [ثواني تسخين] : متصل، والمنظّم الحقيقي بيشوف الخط لوحده. OFF=1 من غيره
from plab import *
n,ups,buf,up=sys.argv[1],int(sys.argv[2]),float(sys.argv[3]),float(sys.argv[4]); warm=float(sys.argv[5]) if len(sys.argv)>5 else 18; off=os.environ.get('OFF')
with make(n,up,buf,rtt=float(os.environ.get('RTT','60')),loss=float(os.environ.get('LS','0'))) as L:
    L.sp(L.b,B+'/site','site',TG); A=Apps(L); time.sleep(.5)
    try:
        if not off: L.P.append(ns(L.a,'java','-Xmx200m','-cp',cp('pacer'),'PacerKt',A.ctl,'rmnet0','198.18.50.1','8000',*os.environ.get('MEM','').split(),stdout=open(f'{O}/pacer.{n}.log','w'),stderr=sp.STDOUT,env=E))
        time.sleep(2)
        if os.environ.get('DL'): dd=tool(A.x,'dl','-',TG,60)
        u=[tool(A.x,'ul','-',TG,60) for _ in range(ups)]; time.sleep(warm); g0,t0=got(L),time.time()
        c=[]
        for _ in range(6):
            r=sp.run(['ip','netns','exec',A.x,'curl','-s','-o','/dev/null','--noproxy','*','-m','9','-w','%{time_total}','http://198.18.50.1:8000/got'],capture_output=True,text=True).stdout; c.append(int(float(r or 9)*1000))
        d=tool(A.x,'dl','-',TG,10).communicate()[0].strip(); dt=time.time()-t0
        print(f"{'من غير' if off else 'منظّم لوحده'} رفع×{ups} {buf:.0f}ms خط {up:g}↑ | طلب صغير {sorted(c)} ms | {d} | رفع وصل {(got(L)-g0)*8/1e6/dt:.2f} Mbps",flush=True)
        for p in u: p.kill()
    finally: A.close()
