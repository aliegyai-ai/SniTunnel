package com.redteam.snitunnel.net

/**
 * 2.99.18 — قوايم حاجب الإعلانات جوه النفق (problems.md #67). **كود صافي** — بيتختبر في CI (`AdListsTest`).
 *
 * كل نطاق هنا بيتحجب هو وكل اللي تحته (`domain:` في Xray). القايمة **قصيرة ومختارة**: الهدف توفير الداتا من غير ما
 * حاجة تبوظ — مش أكبر قايمة. [NEVER] نطاقات لو اتحجبت حاجات أساسية بتقف (فيديو يوتيوب، تسجيل الدخول، الواتساب،
 * المتجر، روابط التطبيقات، الموافقات) — الاختبار بيفشّل البناء لو أي نطاق في القوايم بيطابق واحد منها.
 *
 * ⚠️ إعلانات فيديو يوتيوب **مش** هتتشال: بتيجي من نفس سيرفرات الفيديو (googlevideo.com).
 */
object AdLists {
    /** شبكات الإعلانات ومنصات إعلانات التطبيقات والمواقع */
    val ADS = listOf(
        // جوجل
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        // إعلانات التطبيقات
        "applovin.com", "applvn.com", "unityads.unity3d.com", "ironsrc.mobi", "supersonicads.com", "vungle.com", "inmobi.com",
        "chartboost.com", "adcolony.com", "mopub.com", "startappservice.com", "pangle.io", "pangleglobal.com", "mintegral.net",
        "adsmoloco.com", "liftoff.io", "fyber.com", "smaato.net", "bidmachine.io",
        // إعلانات المواقع
        "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "amazon-adsystem.com", "adnxs.com", "rubiconproject.com",
        "pubmatic.com", "openx.net", "media.net", "moatads.com", "doubleverify.com", "adsafeprotected.com", "smartadserver.com",
        "teads.tv", "yieldmo.com", "3lift.com", "casalemedia.com", "adform.net", "bidswitch.net", "sharethrough.com",
    )

    /** التتبع والقياس (اختياري — «الإعلانات والتتبع») */
    val TRACKING = listOf(
        "google-analytics.com", "app-measurement.com", "scorecardresearch.com", "singular.net", "appsflyer.com", "appsflyersdk.com",
        "adjust.com", "adjust.world", "kochava.com", "mixpanel.com", "amplitude.com", "hotjar.com",
        "clarity.ms", "quantserve.com", "chartbeat.com", "newrelic.com", "nr-data.net",
        // 2.99.19 (problems.md #69): متتبّع TikTok في المواقع (مش التطبيق — tiktok.com نفسه مش محجوب)، وTealium
        "analytics.tiktok.com", "tiqcdn.com",
    )

    /** ممنوع يتحجب أبداً — هو ولا أي حاجة تحته */
    val NEVER = listOf(
        "googlevideo.com", "youtube.com", "ytimg.com", "ggpht.com", "gstatic.com", "googleapis.com", "google.com",
        "graph.facebook.com", "facebook.com", "fbcdn.net", "whatsapp.net", "whatsapp.com", "instagram.com",
        "play.googleapis.com", "android.googleapis.com", "mtalk.google.com", "branch.io", "app.link", "onetrust.com",
        "cookielaw.org", "firebaseio.com", "firebaselogging.googleapis.com", "crashlytics.com", "cloudflare.com",
        "speedtest.net", "nagwa.com", "presidency.eg", "payfort.com", "github.com", "githubusercontent.com",
    )

    enum class Mode(val key: String, val ar: String) { OFF("off", "إيقاف"), ADS("ads", "الإعلانات"), ALL("ads_track", "الإعلانات والتتبع") }

    fun mode(key: String?) = Mode.entries.firstOrNull { it.key == key } ?: Mode.ADS

    fun domains(m: Mode): List<String> = when (m) { Mode.OFF -> emptyList(); Mode.ADS -> ADS; Mode.ALL -> ADS + TRACKING }

    /** [d] بيطابق [rule] (هو نفسه أو تحته) — نفس منطق `domain:` في Xray */
    fun matches(d: String, rule: String) = d == rule || d.endsWith(".$rule")

    /** نطاقات في القوايم بتحجب حاجة من [NEVER] (أو العكس: محمي تحت نطاق محجوب) — لازم تبقى فاضية */
    fun conflicts(): List<String> = (ADS + TRACKING).filter { r -> NEVER.any { n -> matches(n, r) || matches(r, n) } }

    /** اسم الموقع من سطر سجل Xray: «… accepted tcp:googleads.g.doubleclick.net:443 [socks-in -> ads-block]» */
    fun domainFromLog(line: String): String? {
        val m = Regex("""accepted (?:tcp|udp):([^\s\[]+?):\d+ """).find(line) ?: return null
        return m.groupValues[1].takeIf { it.isNotBlank() }
    }

    /** «googleads.g.doubleclick.net» ← «doubleclick.net» (القاعدة اللي حجبته — للعرض) */
    fun ruleFor(d: String): String = (ADS + TRACKING).filter { matches(d, it) }.maxByOrNull { it.length } ?: d
}
