# watch <اسم> : مين ماسك البيانات؟ طوابير المقابس في الموبايل
from plab import *
import re
n=sys.argv[1]
with make(n,2,1200) as L:
    L.sp(L.b,B+'/site','site',TG); A=Apps(L); time.sleep(.5)
    try:
        L.P.append(ns(L.a,'java','-Xmx200m','-cp',cp('pacer'),'PacerKt',A.ctl,'rmnet0','198.18.50.1','8000',stdout=open(f'{O}/pacer.{n}.log','w'),stderr=sp.STDOUT,env=E)); time.sleep(2)
        u=[tool(A.x,'ul','-',TG,60) for _ in range(6)]
        for i in range(9):
            time.sleep(2); o=sp.run(['ip','netns','exec',L.a,'ss','-tn'],capture_output=True,text=True).stdout.split('\n')[1:]
            q={'out_send':0,'socks_send':0,'socks_recv':0}
            for x in o:
                f=x.split()
                if len(f)<5: continue
                if f[4].startswith('198.18.7.7'): q['out_send']+=int(f[2])
                elif ':1081' in f[4]: q['socks_send']+=int(f[2])
                elif ':1081' in f[3]: q['socks_recv']+=int(f[1])
            print(2*i+2,{k:v//1024 for k,v in q.items()},'KB',flush=True)
        for p in u: p.kill()
    finally: A.close()
