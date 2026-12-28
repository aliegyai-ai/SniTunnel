package com.redteam.snitunnel.net

import android.content.Context

/**
 * تقنيات TLS العامة لكل طرق Xray (من Settings ← TLS tricks).
 * بتتقري مرة عند تشغيل التطبيق/الخدمة، وبتتحدّث أول ما المستخدم يغيّرها.
 *
 * - Fragment: Xray بيقسّم أول حزمة TLS (ClientHello) لحتت صغيرة بتأخير بينها، فالفلتر مايقراش الاسم.
 *   بيشتغل على أي طريقة TLS مفعّل فيها Fragment (من إعداد الطريقة، أو اللي مستكشف المسارات يجرّبه).
 * - SNI مختلط: الاسم بحروف كبيرة وصغيرة (DNS وشهادات TLS مابيفرّقوش بين الحروف).
 * ملحوظة: Xray مالوش Padding للـ ClientHello؛ البديل اللي مستكشف المسارات بيجرّبه هو تغيير بصمة TLS (fingerprint)
 * لأنها بتغيّر شكل وحجم أول حزمة.
 */
object TlsTricks {
    private const val PREF = "settings"

    @Volatile var fragPackets: String = "tlshello"
    @Volatile var fragLength: String = "100-200"
    @Volatile var fragInterval: String = "10-20"
    @Volatile var mixedSniAll: Boolean = false

    val PACKET_OPTIONS = listOf("tlshello", "1-1", "1-2", "1-3", "1-5")

    /**
     * 2.99.36: أشكال تقسيم إضافية يختار بينها عقل مستكشف المسارات (problems.md #86). الافتراضي (فاضي) = إعداد التقنيات العام.
     * tiny: قطع 1–3 بايت (الاسم بيتوزّع على قطع كتير) · slow: قطع متوسطة بتأخير أطول (جهاز حجب بيستنى وقت قصير)
     * split: أول 3 كتابات TCP بدل الـ ClientHello بس · tiny2: قطع 5–15 من غير تأخير (أسرع)
     */
    val FRAG_MODES = mapOf(
        "tiny" to Triple("tlshello", "1-3", "1-2"),
        "slow" to Triple("tlshello", "20-40", "30-60"),
        "split" to Triple("1-3", "10-30", "5-10"),
        "tiny2" to Triple("tlshello", "5-15", "0"),
    )

    /** 2.99.51: المستخدم غيّر إعداد التقسيم العام؟ — جدول «التوأم» اتعمل بالإعداد الافتراضي بس */
    val fragCustom get() = fragPackets != "tlshello" || fragLength != "100-200" || fragInterval != "10-20"

    fun fragFor(mode: String): org.json.JSONObject {
        val (p, l, i) = FRAG_MODES[mode] ?: Triple(fragPackets, fragLength, fragInterval)
        return org.json.JSONObject().put("packets", p).put("length", l).put("interval", i)
    }

    /** 2.99.36: DoH اللي Xray بيجيب منه إعداد ECH */
    const val ECH_DOH = "https://1.1.1.1/dns-query"

    fun load(ctx: Context) {
        val sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        fragPackets = sp.getString("frag_packets", "tlshello")?.takeIf { it in PACKET_OPTIONS } ?: "tlshello"
        fragLength = sp.getString("frag_length", "100-200")?.takeIf(::validRange) ?: "100-200"
        fragInterval = sp.getString("frag_interval", "10-20")?.takeIf(::validRange) ?: "10-20"
        mixedSniAll = sp.getBoolean("mixed_sni_all", false)
    }

    fun save(ctx: Context, packets: String, length: String, interval: String, mixedAll: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("frag_packets", packets).putString("frag_length", length)
            .putString("frag_interval", interval).putBoolean("mixed_sni_all", mixedAll).apply()
        load(ctx)
    }

    /** "10-30" أو "20" — أرقام موجبة والأول ≤ التاني */
    fun validRange(s: String): Boolean {
        val m = Regex("^(\\d{1,4})(?:-(\\d{1,4}))?$").matchEntire(s.trim()) ?: return false
        val a = m.groupValues[1].toInt(); val b = m.groupValues[2].ifBlank { m.groupValues[1] }.toInt()
        return a in 1..5000 && b in a..5000
    }

    /** yt3.ggpht.com → yT3.GgPhT.cOm (عشوائي كل اتصال، مع ضمان إن فيه حرف كبير واحد على الأقل) */
    fun mixCase(name: String): String {
        if (name.none { it.isLetter() }) return name
        val r = java.util.Random()
        var out = String(name.map { if (it.isLetter() && r.nextBoolean()) it.uppercaseChar() else it.lowercaseChar() }.toCharArray())
        if (out == name.lowercase()) {
            val i = name.indexOfFirst { it.isLetter() }
            out = out.substring(0, i) + out[i].uppercaseChar() + out.substring(i + 1)
        }
        return out
    }
}
