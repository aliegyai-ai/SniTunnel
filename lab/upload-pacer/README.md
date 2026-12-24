# معمل «منظّم الرفع» (problems.md #126)

المنظّم بتاع التطبيق نفسه (`PaceBrain` و`PaceLoop`) على hev الحقيقي وTUN حقيقي، وخط وهمي رفعه ضعيف. بيتشغّل من [`lab/app`](../app/README.md):

```bash
bash lab/app/lab.sh setup && bash lab/app/lab.sh engines
bash lab/app/lab.sh pacer loop p1 6 1200 2          # متصل: 6 رفع مع بعض، طابور 1200 ملي، خط رفعه 2. OFF=1 من غير منظّم
bash lab/app/lab.sh pacer hunt h1 pace 1200 2       # وقت البحث. raw = من غير منظّم
bash lab/app/lab.sh pacer split                     # «خارج التمويه»: تطبيق بيخرج مباشر والباقي من النفق
bash lab/app/lab.sh pacer watch w1                  # البيانات واقفة في أنهي طابور
```

آخر تشغيل (2026-12-24، كود 2.99.67): من غير منظّم التنزيل 6.3 Mbps والطلب الصغير 1.8 ثانية؛ بالمنظّم 16.8 و0.3 ثانية.
