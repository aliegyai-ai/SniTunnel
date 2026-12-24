# الرفع والتنزيل مع بعض (problems.md #124). mix.py اسم سيناريو [تنزيل رفع مخزن_ملي طرق] — KEEPER=العميل KS=الخادم. المتوازي على 1090، وطريق واحد لوحده على 1081
import os,sys,time,subprocess as sp
n,sc=sys.argv[1:3]; down,up,buf,k=[float(x) for x in (sys.argv[3:]+['20','5','400','4'][len(sys.argv)-3:])]
os.environ['UP'],os.environ['RBUF']=str(up),str(buf); T=int(os.environ.get('T','12')); LOSS=float(os.environ.get('LOSS','0.0005'))
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from lab import *
W=[('ws',float(os.environ.get('LANE','100')),x,LOSS) for x in (0,10,20,30)][:int(k)]; O='127.0.0.1:1090'; ONE='127.0.0.1:1081'; TG='198.18.50.1:8000'
l=Lab(n,W,link=down,rtt=90,loss=LOSS,env={'FLOOR':'0'})
if os.environ.get('STALL'): f,d=map(float,os.environ['STALL'].split(',')); l.slow={"on":"server","port":[8001],"mbps":0.004,"buf":300,"from":f,"to":f+d}
with l as L:
    L.sp(L.b,B+'/site','site','198.18.50.1:8000'); time.sleep(.5)
    t=lambda *a: sp.Popen(['ip','netns','exec',L.a,B+'/site']+[str(x) for x in a],stdout=sp.PIPE,text=True)
    got=lambda: int(sp.run(['ip','netns','exec',L.b,'curl','-s','--noproxy','*','http://198.18.50.1:8000/got'],capture_output=True,text=True).stdout or 0)
    P=ONE if sc.startswith('one') else '-' if sc.startswith('raw') else O; s=sc.removeprefix('one').removeprefix('raw')
    if s in('dl','ul','page'): r=[t(s,P,TG,T)]
    if s=='mix': u=t('ul',P,TG,T+3); time.sleep(3); g0,t0=got(),time.time(); r=[t('dl',P,TG,T),u]
    if s=='mixpage': u=t('ul',P,TG,T+3); time.sleep(3); g0,t0=got(),time.time(); r=[t('page',P,TG,T),u]
    if s=='all': u=t('ul',P,TG,T+3); time.sleep(3); g0,t0=got(),time.time(); r=[t('dl',P,TG,T),t('page',P,TG,T),u]
    if s=='rival': v=t('ul','-',TG,T+3); u=t('ul',P,TG,T+3); time.sleep(3); g0,t0=got(),time.time(); r=[t('dl',P,TG,T),t('page',P,TG,T),u,v]
    if s=='dlpage': d=t('dl',P,TG,T+3); time.sleep(3); r=[t('page',P,TG,T),d]
    if s=='after': t('ul',P,TG,8).wait(); r=[t('dl',P,TG,T)]
    o=' ;; '.join(p.communicate()[0].strip() for p in (r[:2] if s in('all','dlpage','rival') else r[:1])); o+=(f' ;; وصل من الرفع {(got()-g0)*8/1e6/(time.time()-t0):.2f} Mbps' if 'mix' in s or s in('all','rival') else ''); g=open(f"{L.T}/log.{L.P.index(L.cl)}").read(); D=os.environ.get('LOGS'); D and open(f'{D}/{n}.{sc}.log','w').write(g)
    print(f"{sc:8} {down:g}/{up:g} buf{buf:g} x{int(k)} | {o} | وقوع {g.count('DOWN')} استراحة {max([int(x.split()[0]) for x in g.split(' rests')[1:]] or [0])}",flush=True)
