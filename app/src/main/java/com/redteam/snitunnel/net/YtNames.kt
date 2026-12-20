package com.redteam.snitunnel.net

/**
 * 2.99.21 (problems.md #71): أسماء يوتيوب اللي بنستخدمها كـ SNI في الطرق المباشرة (قرار علي 2026-12-20).
 * نفس القايمة في server/setup-reality.sh (YT_NAMES) — لو اتغيّرت هنا غيّرها هناك.
 * الترتيب: yt3.ggpht.com أول لأنه أثبت نجاحه على داتا فودافون مع AmneziaWG (problems.md #3).
 */
object YtNames {
    val ALL = listOf(
        "yt3.ggpht.com", "i.ytimg.com", "www.youtube.com", "m.youtube.com",
        "youtubei.googleapis.com", "yt4.ggpht.com", "s.ytimg.com"
    )
}
