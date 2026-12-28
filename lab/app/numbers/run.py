# numbers <اسم> <بذرة> <مركز أو -> <كام بحث> <NUMBERS|ALL> <few|deep> [v] : مستكشف المسارات الحقيقي ومحرّكاته على Cloudflare وهمي (edge/main.go)
# الخط: UPM رفع (10) · DN تنزيل (40) Mbps · RTT ملي (70) · WARM نسبة المجموعات السريعة (.12) · REAL مركز السرعة · STOP=ملي يوقف البحث بعدها
import os,sys,time,subprocess as sp
H=os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0,H+'/../../upload-pacer')
from plab import *
n,seed,cen,rep,mode,dep=sys.argv[1:7]; v=sys.argv[7] if len(sys.argv)>7 else '-'
CF="173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18 108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13 104.24.0.0/14 172.64.0.0/13 131.0.72.0/22".split()   # نطاقات Cloudflare المعلنة
real=os.environ.get('REAL',cen if cen!='-' else '104.18.77.9'); warm=os.environ.get('WARM','.12'); U='11111111-2222-4333-8444-555555555555'   # معرّف وهمي
sh=lambda c: sp.run(c,shell=True,check=True,capture_output=True,text=True).stdout
def certs(T):   # شهادة للمعمل بتتعمل كل مرة، ومحرّكات التطبيق بتثق فيها هنا بس
    sh(f"""cd {T} && openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 9 -subj /CN=LabCA -addext basicConstraints=critical,CA:TRUE -keyout ca.k -out ca.c
openssl req -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -subj /CN=lab.test -keyout k -out r && printf 'subjectAltName=DNS:lab.test\\nbasicConstraints=CA:FALSE\\n' > x && openssl x509 -req -in r -CA ca.c -CAkey ca.k -CAcreateserial -days 9 -extfile x -out c""")
    pin=sh(f"openssl x509 -in {T}/c -outform der | sha256sum").split()[0]; os.mkdir(T+'/lib')
    for f,x in (('libxray.so',f"""for a in "$@"; do case "$a" in *.json) sed -i 's/"tlsSettings": *{{/"tlsSettings":{{"pinnedPeerCertSha256":"{pin}",/g' "$a";; esac; done\nexec {B}/xray "$@"\n"""),('libsnscan.so',f'exec {B}/snscan "$@" --ca {T}/ca.c\n')):
        open(f'{T}/lib/{f}','w').write('#!/bin/sh\n'+x); os.chmod(f'{T}/lib/{f}',0o755)
    open(T+'/edge.json','w').write('{"log":{"loglevel":"error"},"inbounds":[{"port":8443,"listen":"127.0.0.1","protocol":"vless","settings":{"clients":[{"id":"%s"}],"decryption":"none"},"streamSettings":{"network":"ws","wsSettings":{"path":"/v"},"security":"tls","tlsSettings":{"alpn":["http/1.1"],"certificates":[{"certificateFile":"%s/c","keyFile":"%s/k"}]}}}],"outbounds":[{"protocol":"freedom","settings":{"finalRules":[{"action":"allow"}]}}]}'%(U,T,T))
with make(n,float(os.environ.get('UPM','10')),300,float(os.environ.get('DN','40')),float(os.environ.get('RTT','70'))) as L:
    certs(L.T); open(L.T+'/rt','w').write(sp.run([B+'/edge','routes',real,warm,seed]+CF,capture_output=True,text=True).stdout)
    sp.run(['ip','-n',L.b,'-batch',L.T+'/rt'],check=True); sp.run(['ip','-n',L.b,'addr','add','1.1.1.1/32','dev','lo'],check=True)
    L.sp(L.b,B+'/xray','run','-c',L.T+'/edge.json'); L.sp(L.b,'python3',WEB); time.sleep(1)
    L.sp(L.b,B+'/edge','127.0.0.1:8443',real,warm,seed); sp.run(f'ip -n {L.a} route change default dev rmnet0 initcwnd 90',shell=True); time.sleep(.5)
    for _ in range(60):
        if sp.run(['ip','netns','exec',L.b,'curl','-s','-o','/dev/null','--noproxy','*','http://198.18.50.1:8010/?n=1']).returncode==0: break
        time.sleep(.3)
    env={k:x for k,x in E.items() if k.lower() not in('https_proxy','http_proxy','all_proxy')}; env['SSL_CERT_FILE']=L.T+'/ca.c'
    r=sp.run(['ip','netns','exec',L.a,'java','-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Xmx500m','-cp',cp('numbers'),'NumbersKt',L.T+'/home',L.T+'/lib',cen,rep,mode,dep,v],env=env,stderr=open(f'{O}/numbers.{n}.log','w'))
sys.exit(r.returncode)
