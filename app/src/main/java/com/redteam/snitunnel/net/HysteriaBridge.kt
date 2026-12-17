package com.redteam.snitunnel.net

/**
 * Hysteria2 — أدوات مشتركة (التحقق من الإعداد، البصمة، ترجمة الأخطاء).
 *
 * 2.99 (علي: «موافق»): عميل hysteria الأصلي (libhysteria.so — 9 ميجا) **اتشال من التطبيق**، وكل طرق Hysteria2 بقت
 * بتشتغل بمحرّك Xray ([XrayHyBridge]) بعد ما طلع «مثل الأصلي أو أفضل ✓» في قياس المحرّكات على موبايل علي
 * (2026-12-17، فودافون: سرعة 95%، معالج 1.04×) ونجح في اختبار الاتصال الحقيقي في CI ضد سيرفر Hysteria2 الرسمي.
 * الكود القديم في تاريخ git (2.98.3) لو احتجناه.
 */
object HysteriaBridge {

    /** رسالة خطأ بالعربي لو الإعداد ناقص، أو null لو تمام */
    fun validate(server: String, password: String, pin: String, hop: String = ""): String? = when {
        server.isBlank() -> "أدخل IP الخادم"
        password.isBlank() -> "أدخل كلمة مرور Hysteria2 — تظهر في آخر مخرجات hy2-setup.sh على الخادم"
        pin.isNotBlank() && normalizePin(pin).length != 64 -> "يجب أن تكون بصمة الشهادة SHA256 (64 حرف hex، بنقاط أو بدونها)"
        !validHop(hop) -> "يجب أن يكون مدى المنافذ مثل 20000-40000"
        else -> null
    }

    /** "20000-40000" أو "20000-30000,40000-45000" */
    fun validHop(h: String) = h.isBlank() || h.split(',').all { part ->
        val m = Regex("^\\s*(\\d{1,5})\\s*-\\s*(\\d{1,5})\\s*$").find(part) ?: return@all false
        val (a, b) = m.destructured; a.toInt() in 1..65535 && b.toInt() in 1..65535 && a.toInt() < b.toInt()
    }

    fun normalizePin(p: String) = p.replace(":", "").replace(" ", "").trim().lowercase()

    /**
     * ترجمة أخطاء Xray الشائعة لخطوة واضحة (2.99: نفس رسايل المحرّك الأصلي، بنصوص أخطاء Xray).
     * أمثلة من Xray v26.11.9: «… timeout: no recent network activity» · «auth failed code 404» ·
     * «peer cert is unrecognized (against pinnedPeerCertSha256)» · «x509: certificate signed by unknown authority».
     */
    fun explain(raw: String): String {
        val r = raw.lowercase()
        return when {
            "no recent network activity" in r || "timeout" in r || "timed out" in r || "deadline exceeded" in r ->
                "لم يردّ الخادم على UDP — إما أن UDP محجوب على هذه الشبكة الآن، أو أن hysteria-server متوقف (systemctl status hysteria-server) · $raw"
            "auth failed" in r || "authentication" in r ->
                "كلمة المرور خاطئة — انسخها مجدداً من آخر مخرجات hy2-setup.sh · $raw"
            "pinnedpeercertsha256" in r || "unrecognized" in r ->
                "بصمة الشهادة غير مطابقة — انسخها مجدداً من آخر مخرجات hy2-setup.sh (وإن أعدت التثبيت فقد تغيّرت البصمة) · $raw"
            "unknown authority" in r || "peer cert is invalid" in r || "x509" in r ->
                "شهادة الخادم غير موثّقة — أدخل بصمة الشهادة (SHA256) في إعداد الطريقة (تظهر في آخر مخرجات hy2-setup.sh) · $raw"
            else -> raw
        }
    }
}
