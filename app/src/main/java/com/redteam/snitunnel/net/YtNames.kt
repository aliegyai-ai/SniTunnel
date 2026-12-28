package com.redteam.snitunnel.net

/**
 * أسماء SNI لـ Reality (التلقائي). اللي مش في القايمة دي = اسم يدوي ثابت.
 *
 * - 2.99.21 (problems.md #71): أسماء يوتيوب — نفس `YT_NAMES` في server/setup-reality.sh.
 * - 2.99.23 (problems.md #74، طلب علي): أسماء جوجل (نفس الموقع الوهمي www.youtube.com — `GOOGLE_NAMES` في السكربت)،
 *   ومواقع ليها موقع وهمي خاص بيها على الخادم: `bash setup-reality.sh "youtube;www.wa3i.net;www.payfort.com;www.speedtest.net"`.
 *   الاسم اللي مش متركّب على الخادم بيفشل، والترتيب التلقائي بيأخّره.
 * - 2.99.89 (problems.md #167، طلب علي): mozilla.org — ثبت في «مسح الوصول» أنه يعدّي فودافون.
 *   الموقع الوهمي www.mozilla.org. الخادم: أضف المجموعة للسبيك:
 *   `bash setup-reality.sh "youtube;www.wa3i.net;www.payfort.com;www.speedtest.net;www.mozilla.org,mozilla.org"`.
 * الترتيب = ترتيب التجربة لاسم مااتجرّبش: يوتيوب الأول (yt3.ggpht.com أثبت نجاحه على داتا فودافون — #3 و#71).
 */
object YtNames {
    val YOUTUBE = listOf(
        "yt3.ggpht.com", "i.ytimg.com", "www.youtube.com", "m.youtube.com",
        "youtubei.googleapis.com", "yt4.ggpht.com", "s.ytimg.com"
    )
    val GOOGLE = listOf(
        "www.google.com", "www.gstatic.com", "fonts.gstatic.com", "fonts.googleapis.com",
        "play.googleapis.com", "android.clients.google.com"
    )
    val OTHER = listOf("www.wa3i.net", "www.payfort.com", "www.speedtest.net", "www.mozilla.org", "mozilla.org")
    val ALL = YOUTUBE + GOOGLE + OTHER
}
