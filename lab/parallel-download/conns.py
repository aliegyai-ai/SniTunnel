# كام اتصال بيوصل للخادم: «أسرع 4» دلوقتي مقابل المتوازي (4 طرق WS، صفحة 24 ملف ×3 + 8 تنزيلات)
import re, threading
from lab import *
W=[("ws",22.8,0,0),("ws",14.8,20,0),("ws",16.1,60,0),("ws",11.7,40,0)]; o=[]
with Lab("cn",W) as l:
    def cnt(): return sum(1 for x in sh(f"ip netns exec {l.a} ss -Htn state established").splitlines() if re.search(r":800[1-4]\s*$",x.strip())) if True else 0
    for name,p in (("now ","127.0.0.1:1080"),("BOND","127.0.0.1:1090")):
        idle=cnt(); top=0; run=True
        def w():
            global top
            while run: top=max(top,cnt()); time.sleep(.05)
        t=threading.Thread(target=w); t.start(); g=l.sp(l.a,B+"/tool.bin","get",p,"http://"+ORG+"/d/900000000","8","7"); time.sleep(1)
        for _ in range(3): l.do("page",p,ORG,24)
        run=False; t.join(); time.sleep(4); o.append(f"{name}: idle {idle}, most at once {top}")
print("\n".join(o))
