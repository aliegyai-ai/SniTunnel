package com.redteam.snitunnel.net

/**
 * 2.99.60 (طلب علي: «تتحفظ باسم سهل وواضح يبين هي بتاعت إيه»، problems.md #121): اسم الموقع بالعربي من عنوانه.
 * `www.youtube.com` ← «يوتيوب». اللي مش في القايمة بياخد اسمه هو (`www.wa3i.net` ← `wa3i`). للعرض بس: مفيش حاجة هنا بتتجرّب أو بتتّصل.
 */
object WayNames {
    /** النهاية ← الاسم. الأطول الأول، فـ «meet.google.com» بتكسب «google.com» */
    private val MAP: List<Pair<String, String>> = listOf(
        "youtube.com" to "يوتيوب", "youtu.be" to "يوتيوب", "ytimg.com" to "يوتيوب", "ggpht.com" to "يوتيوب", "googlevideo.com" to "يوتيوب", "youtube-nocookie.com" to "يوتيوب",
        "whatsapp.com" to "واتساب", "whatsapp.net" to "واتساب", "facebook.com" to "فيسبوك", "facebook.net" to "فيسبوك", "fbcdn.net" to "فيسبوك", "messenger.com" to "ماسنجر",
        "instagram.com" to "إنستغرام", "cdninstagram.com" to "إنستغرام", "tiktok.com" to "تيك توك", "tiktokcdn.com" to "تيك توك", "tiktokv.com" to "تيك توك",
        "meet.google.com" to "مكالمات جوجل", "play.google.com" to "متجر بلاي", "google.com" to "جوجل", "google.com.eg" to "جوجل", "gstatic.com" to "جوجل", "googleapis.com" to "جوجل", "googleusercontent.com" to "جوجل",
        "netflix.com" to "نتفليكس", "nflxvideo.net" to "نتفليكس", "speedtest.net" to "سبيد تست", "ookla.com" to "سبيد تست", "fast.com" to "فاست",
        "teams.microsoft.com" to "تيمز", "microsoft.com" to "مايكروسوفت", "office.com" to "مايكروسوفت", "windowsupdate.com" to "مايكروسوفت", "bing.com" to "بينج",
        "steampowered.com" to "ستيم", "steamstatic.com" to "ستيم", "epicgames.com" to "إيبك", "roblox.com" to "روبلوكس", "ea.com" to "ألعاب EA", "pubgmobile.com" to "ببجي",
        "apple.com" to "أبل", "icloud.com" to "أبل", "samsung.com" to "سامسونج", "discord.com" to "ديسكورد", "discord.gg" to "ديسكورد", "zoom.us" to "زووم",
        "twitch.tv" to "تويتش", "spotify.com" to "سبوتيفاي", "linkedin.com" to "لينكدإن", "snapchat.com" to "سناب شات", "x.com" to "إكس", "twitter.com" to "إكس", "twimg.com" to "إكس",
        "telegram.org" to "تيليجرام", "t.me" to "تيليجرام", "pinterest.com" to "بنترست", "wikipedia.org" to "ويكيبيديا", "primevideo.com" to "برايم فيديو",
        "amazon.eg" to "أمازون", "amazon.com" to "أمازون", "jumia.com.eg" to "جوميا", "noon.com" to "نون", "talabat.com" to "طلبات",
        "yallakora.com" to "يلا كورة", "filgoal.com" to "في الجول", "youm7.com" to "اليوم السابع", "mbc.net" to "شاهد", "masrawy.com" to "مصراوي",
        "aljazeera.net" to "الجزيرة", "alarabiya.net" to "العربية", "wa3i.net" to "وعي", "payfort.com" to "باي فورت", "fawry.com" to "فوري", "instapay.eg" to "إنستاباي",
        "tansik.digital.gov.eg" to "التنسيق", "digital.gov.eg" to "مصر الرقمية", "moe.gov.eg" to "التربية والتعليم", "ekb.eg" to "بنك المعرفة",
        "vodafone.com.eg" to "فودافون", "vodafone.com" to "فودافون", "te.eg" to "المصرية للاتصالات", "orange.eg" to "أورنج", "etisalat.eg" to "اتصالات",
        "jsdelivr.net" to "jsDelivr", "cloudflare.com" to "كلاودفلير", "speed.cloudflare.com" to "كلاودفلير"
    ).sortedByDescending { it.first.length }

    /** نهايات من كلمتين: الاسم هو اللي قبلهم (`shop.example.com.eg` ← example) */
    private val SECOND = setOf("com", "net", "org", "gov", "edu", "co", "mil", "sci")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    fun isIp(h: String) = IPV4.matches(h.trim()) || h.count { it == ':' } >= 2

    /** اسم سهل للموقع. فاضي = عنوان رقمي أو مفيش موقع (اللي بينادي بيقرر) */
    fun of(host: String): String {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.isEmpty() || isIp(h)) return ""
        MAP.firstOrNull { (d, _) -> h == d || h.endsWith(".$d") }?.let { return it.second }
        val p = h.split('.').filter { it.isNotEmpty() }
        if (p.size < 2) return h
        val i = if (p.size >= 3 && p[p.size - 2] in SECOND && p.last().length == 2) p.size - 3 else p.size - 2
        return p[i]
    }
}
