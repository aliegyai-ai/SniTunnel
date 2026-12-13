package com.redteam.snitunnel.profile

/**
 * حزم التمويه الجاهزة لخانة I1 في AmneziaWG — نفس الحزم اللي في server/awg-setup.sh بالظبط.
 * كل واحدة حزمة QUIC Initial حقيقية (1200 بايت) فيها SNI معروف، فأول الاتصال بيبان للشبكة كأنه فتح الموقع ده.
 * محفوظة من غير الأصفار اللي في آخرها، وبتتكمّل لـ 1200 بايت وقت البناء.
 */
object AwgPresets {
    const val NONE = "none"
    const val YOUTUBE = "youtube"
    const val VODAFONE = "vodafone"
    const val CUSTOM = "custom"
    /** حزمة QUIC بتتبني جوه التطبيق باسم موقع تختاره */
    const val SNI = "sni"

    /** أسماء مقترحة — مواقع بتستخدم QUIC كتير في مصر */
    val SUGGESTED_SNI = listOf(
        "www.google.com", "www.youtube.com", "www.instagram.com", "www.facebook.com",
        "web.whatsapp.com", "i.ytimg.com", "www.gstatic.com", "web.vodafone.com.eg"
    )

    /** طول الحزمة الكامل بالـ hex (1200 بايت) */
    private const val FULL_HEX = 2400

    private const val YOUTUBE_HEX = "c4000000010848c09554bd1f1429088f3d783d14b7a8f000414f28dc420cc21801bbdec9c1fd80efcd5799f0518d83bdfec6eb9c3a66570f21ac4f311b8b2d22e93f33991f29daea33963e76978419b5b035c6f088148382f60458fc75435b4a2adbb5dd92bded3318bd7937092bedf652e7c51fc7c264a4c7123b50c1eab624396f9de26be8538fd4492e738ad92c75bffff9989664641ea03b7b6e46c315c35f061976dcd309146fe7125e7c9e0f319ddb643cd7a7d97033b37189658bfc3d3f44e46674bc1fa8d9bb17ab57a80281c13c2e538d96fd24e52969d6aaf504ec3ef6746654f336a2cfaad7bb8040667253ecb01c46266be8ae25dc608119d6dd68a9db4827c753d68ea469bc6768b13d01f5af552c4c71857818894b609cf5ad77f051de5c4dbe44bc7b567732d9029ed5a7ed8702dfcef030becda077adb22af6bf86480152964a604235eb11336a15dc231081434db122bd2863d6a4902ab3edd675e0ab3a2da0b3"
    private const val VODAFONE_HEX = "ca0000000108febe9c222651744708f555080d957c60af004153cd849748cedb7fd4d5dc42f576bd0c0ce2438d2db6679fb53e93d1814bc9f0266fb6d9c4d2616e1238d991db7e52b2821a1d46d13e1bb458935cf3e3c889b1a5c4c0ad77b5d68782871ab50f5afc75776cf5f05fc6db6fe8432fe9eb8c5f8d953ec23c11d7c330dd6e7bba54be6f8770728fafcb21707f159a44d6009c724226df0034647ba5c79155c9087c526e58c2724fba0398d6005895b23353edca8e382f9533a96ec58c7612718335f560f35f0508223a3024716783e9a907004dfff0791552e315d3c15ddd60fef4226aa50004cc1d35538e850bb6674b53599de561ef903852538bac56ac04414d64a4a5525039264e0207a423a71de287b58f510800f33ca2778f6c2318def7ed6e2009f2992fa2dfe64205ed26c8e3b9c4c7b3261111081f8b304163147bc504ad735eda46787c8995e833e53130191a94ef4bcb22aafedc8b94fdcef1e79c3751bf788a8d35f4"

    private fun full(h: String) = h.padEnd(FULL_HEX, '0')

    /** سطر I1 الجاهز لكل اختيار (null = من غير I1) */
    fun i1For(mode: String, custom: String, sni: String = ""): String? = when (mode) {
        YOUTUBE -> "<b 0x${full(YOUTUBE_HEX)}>"
        VODAFONE -> "<b 0x${full(VODAFONE_HEX)}>"
        CUSTOM -> custom.trim().ifBlank { null }
        SNI -> if (QuicInitial.validSni(sni)) QuicInitial.i1(sni) else null
        else -> null
    }

    /** بيتعرّف على حزمة من ملف مستورد: لو هي يوتيوب أو فودافون بيرجّع اسمها، وإلا CUSTOM */
    fun detect(i1: String?): String {
        val v = i1?.trim().orEmpty()
        if (v.isBlank()) return NONE
        val hex = Regex("^<b\\s+0x([0-9a-fA-F]+)>$").find(v)?.groupValues?.get(1)?.lowercase() ?: return CUSTOM
        val t = hex.trimEnd('0')
        return when {
            t == YOUTUBE_HEX.trimEnd('0') -> YOUTUBE
            t == VODAFONE_HEX.trimEnd('0') -> VODAFONE
            else -> CUSTOM
        }
    }
}
