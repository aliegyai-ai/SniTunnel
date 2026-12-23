#!/usr/bin/env python3
"""فحص لغة الواجهة: يرفض أي كلمة عامية (مصرية) في نصوص التطبيق — الواجهة كلها فصحى.
التشغيل: python3 .github/scripts/check_arabic.py   (يخرج بـ 1 لو لقى كلمات عامية)
بيفحص ملفات app/src/main/**/*.kt و res/values*/strings.xml ويتجاهل أسطر التعليقات.
لو الكلمة سليمة فعلاً (فصحى) أضفها لقوائم WL_* تحت. المصطلحات: «خادم» بدل «سيرفر» (ملف docs/HANDOFF.md قسم اللغة)."""
import re,glob,sys
AR='؀-ۿ'
EXACT2="تاني تانية شغّال شغّالة شغالة شغّالين شغالين مقفول مقفولة قافل قافلة واقف واقفة واقع بايلود ميجا موبايل أكتر اكتر دوس حط باسورد باسوورد باسوردات داتا دومين دقايق هيدرز هيدر فلتر لحد جوه حتة حتت لوحدها لوحده لوحدهم وقع وقعت طالعة طالع أحسن احسن كارت باكت باكتات وقعوا فاضي فاضية اتصلّح اتصلح اتحدث ".split()
EXACT="مش لسه ده دي دول دا ديه بس بره برضه برضو محدش مين إيه ايه فين ليه عشان اللي دلوقتي دلوقت كده كمان حاجات زرار الزرار مفيش مافيش شوية كتير شوف شوفلي ابعت ابعتلي استنى استني خلّي خلي ماشي ماشية مظبوطة عايز عاوز عايزة بتاع بتاعة بتاعك بتاعها اتأكد اتأكّد اتأكدنا اتنين فاضية فاضي زي أوي اوي قوي ازاي إزاي سيرفر سيرفرات السيرفر السيرفرات لسة لازم هنا2".split()
WL_BI=set("بيانات بيان بيانه بيانك بيئة بينها بيت بيع بين بينما بينهم بيضاء بيرق بيتا بيزنطي".split())
WL_BT=set("بتحميل بتجربة بتطبيق بتاريخ بتفاصيل بتأكيد بتكرار بتحليل بتشغيل بتعديل بتنفيذ بتوقيع بتوقيت بتصريح بتحقق بتحويل بتسجيل بتفعيل بتمرير بترتيب بتغيير بتحديث بتثبيت بتقدير بتسلسل بتشفير بتوافق بتقنية بتصميم بتحسين".split())
WL_BN=set("بنفس بنسخة بنص بنمط بنقاط بنفسجي بنية بنوع بنظام بنهاية بنقل بنجاح بنقر بنسبة بنتيجة بنوعين بنطاق".split())
WL_HE=set("هيئة هيكل هيكلة هيئات".split())
WL_AT=set("اتصال اتصالات اتصالاً اتصاله اتصالك اتجاه اتفاق اتفاقية اتحاد اتهام اتباع اتساع اتزان اتخاذ اتقان اتصالنا اتصالها".split())
def strip(t):
    import re
    t=re.sub(r'^[وفبلك]{1,2}(?=ال)','',t)
    t=re.sub(r'^(?:[وفبلك]{0,2})ال(?=['+AR+r']{3,})','',t)
    return t
def bad(tok):
    if tok in("النت","بالنت","والنت"): return True
    b=strip(tok)
    if b in EXACT2 or re.sub(r'^[وفبلك]','',b) in EXACT2: return True
    if tok in("اتصل","واتصل","فاتصل","اتركه","اتركها","واتساب","بنترست"): return False
    t=re.sub(r'^[وف]','',tok) if len(tok)>3 else tok
    for x in (tok,t):
        if x in EXACT: return True
    for x in (tok,t):
        if re.match(r'^بي['+AR+r']{3,}$',x) and x not in WL_BI and not x.startswith('بيانات'): return True
        if re.match(r'^بت['+AR+r']{3,}$',x) and x not in WL_BT: return True
        if re.match(r'^بن['+AR+r']{3,}$',x) and x not in WL_BN: return True
        if re.match(r'^ه[يتن]['+AR+r']{3,}$',x) and x not in WL_HE: return True
        if re.match(r'^ات['+AR+r']{2,}$',x) and not any(x.startswith(w) for w in WL_AT): return True
        if re.match(r'^ما['+AR+r']{2,}ش$',x): return True
        if re.match(r'^م[يف]['+AR+r']*ش$',x): return True
        if re.match(r'^['+AR+r']{3,}هوش$',x): return True
    return False

BANNED_SUBSTR=["سيرفر"]
def scan(root='app/src/main'):
    res=[]
    for f in sorted(glob.glob(root+'/**/*.kt',recursive=True)+glob.glob(root+'/res/values*/strings.xml')):
        for i,l in enumerate(open(f,encoding='utf8'),1):
            s=l.lstrip()
            if s.startswith(('//','*','/*','<!--')): continue
            code=re.sub(r'\s//\s.*$','',l) if '"' not in l.split('//')[-1] else l
            toks=[t for t in re.findall('['+AR+r']+',code) if bad(t)]
            toks+=[x for x in BANNED_SUBSTR if x in code]
            if toks: res.append((f,i,toks))
    return res
if __name__=='__main__':
    r=scan()
    for f,i,t in r: print(f"{f}:{i}: كلمة عامية/ممنوعة: {' '.join(sorted(set(t)))}")
    if r:
        print(f"\n❌ {len(r)} سطر فيه كلمات عامية. اكتب بالفصحى (راجع قسم اللغة في docs/HANDOFF.md).")
        sys.exit(1)
    print("✅ لغة الواجهة فصحى")
