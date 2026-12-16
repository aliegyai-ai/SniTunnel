# SniTunnel — اقرا ده قبل أي شغل

1. **الحالة الحية** (أحدث فرع ونسخته، آخر إصدار، رقم المشكلة الجاي، التنبيهات) — بتتحدّث أوتوماتيك:
   `git fetch origin status && git show origin/status:STATUS.md`
   أو https://github.com/aliegyai-ai/snitunnel/blob/status/STATUS.md
2. اشتغل على **أحدث فرع** اللي STATUS بيقول عليه (غالباً مش `main`)، واقرا منه `docs/HANDOFF.md` ← القسم 0 الأول.
3. بعدين `docs/problems.md`.

## قواعد ثابتة
- **بعد كل تعديل وفي نفس الـ commit:** حدّث `docs/HANDOFF.md` (سجل الإصدارات + الوضع الحالي + القرارات) و`docs/problems.md` (بالرقم الجاي من STATUS.md). التفاصيل في HANDOFF القسم 0.
- **ماتكتبش أي IP أو كلمة سر أو مفتاح أو UUID في الريبو** — الريبو عام.
- كلّم علي **بالمصري**، و**الأرقام بالإنجليزي**، و**اقترح الأول واستنى موافقته** قبل أي تنفيذ.
- `.github/workflows/status.yml` و`.github/scripts/update_status.py` لازم يفضلوا نفس النسخة في `main` وفي فرع الشغل. ماتعدّلش فرع `status` بإيدك.
