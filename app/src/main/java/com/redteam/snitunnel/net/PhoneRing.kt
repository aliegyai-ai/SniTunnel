package com.redteam.snitunnel.net

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import com.redteam.snitunnel.AppLog

/**
 * 2.81 «الدائرة صفر» (فكرة 8 — علي وافق): أسماء المواقع اللي موبايلك نفسه بيكلّمها كل يوم = أقل أسماء ممكن تلفت نظر
 * الشبكة، لأنها نفس الترافيك العادي بتاعك. أندرويد مابيسمحش نعرف المواقع اللي التطبيقات التانية بتفتحها، فبنقرّبها:
 *  - التطبيقات المعروفة المتسطّبة على الموبايل ← أسماء خدماتها (قايمة ثابتة تحت).
 *  - لو «الوصول إلى الاستخدام» مفعّل (من «مراقب البيانات»): مترتّبة بأكتر تطبيق صرف داتا موبايل آخر 7 أيام.
 *  - العناوين اللي إنت ثبّتها في دفتر العناوين (الأسماء بس) — أول حاجة.
 * كل ده بيتحسب على الموبايل ومابيطلعش منه، ومابيتسجّلش غير عدد الأسماء.
 */
object PhoneRing {
    private const val TAG = "PhoneRing"

    /** تطبيق ← أسماء خدماته (لو التطبيق مش متسطّب مابيتاخدش) */
    private val APPS: Map<String, List<String>> = linkedMapOf(
        "com.emeint.android.myservices" to listOf("web.vodafone.com.eg", "mobile.vodafone.com.eg"),
        "com.google.android.youtube" to listOf("www.youtube.com", "youtubei.googleapis.com", "i.ytimg.com", "yt3.ggpht.com"),
        "com.whatsapp" to listOf("web.whatsapp.com", "v.whatsapp.net", "mmg.whatsapp.net"),
        "com.whatsapp.w4b" to listOf("web.whatsapp.com", "v.whatsapp.net"),
        "com.facebook.katana" to listOf("www.facebook.com", "graph.facebook.com", "static.xx.fbcdn.net"),
        "com.facebook.lite" to listOf("www.facebook.com", "graph.facebook.com"),
        "com.facebook.orca" to listOf("www.messenger.com", "edge-mqtt.facebook.com"),
        "com.instagram.android" to listOf("www.instagram.com", "i.instagram.com", "scontent.cdninstagram.com"),
        "com.zhiliaoapp.musically" to listOf("www.tiktok.com", "www.tiktokv.com"),
        "com.ss.android.ugc.trill" to listOf("www.tiktok.com", "www.tiktokv.com"),
        "com.snapchat.android" to listOf("www.snapchat.com", "app.snapchat.com"),
        "org.telegram.messenger" to listOf("telegram.org", "web.telegram.org"),
        "com.twitter.android" to listOf("x.com", "api.x.com", "pbs.twimg.com"),
        "com.google.android.gm" to listOf("mail.google.com", "www.gstatic.com"),
        "com.android.chrome" to listOf("www.google.com", "www.gstatic.com"),
        "com.google.android.apps.maps" to listOf("maps.googleapis.com", "www.google.com"),
        "com.netflix.mediaclient" to listOf("www.netflix.com"),
        "com.spotify.music" to listOf("open.spotify.com", "spclient.wg.spotify.com"),
        "com.anghami" to listOf("www.anghami.com"),
        "net.mbc.shahid" to listOf("shahid.mbc.net"),
        "com.talabat" to listOf("www.talabat.com"),
        "com.ubercab" to listOf("m.uber.com", "www.uber.com"),
        "com.careem.acma" to listOf("www.careem.com"),
        "com.jumia.android" to listOf("www.jumia.com.eg"),
        "com.amazon.mShop.android.shopping" to listOf("www.amazon.eg"),
        "com.microsoft.teams" to listOf("teams.microsoft.com"),
        "us.zoom.videomeetings" to listOf("zoom.us"),
        "com.discord" to listOf("discord.com"),
        "com.linkedin.android" to listOf("www.linkedin.com"),
        "com.pinterest" to listOf("www.pinterest.com"),
        "com.viber.voip" to listOf("www.viber.com"),
        "com.reddit.frontpage" to listOf("www.reddit.com"),
        "com.duolingo" to listOf("www.duolingo.com"),
        "com.truecaller" to listOf("www.truecaller.com")
    )

    private val DOMAIN = Regex("^(?=.{3,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")

    @Volatile private var cached: List<String> = emptyList()
    @Volatile private var cachedAt = 0L

    /** أسماء الدائرة صفر (بتتحسب مرة كل 10 دقايق) */
    fun hosts(ctx: Context, max: Int = 30): List<String> {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 10 * 60_000L) return cached
        val out = runCatching { compute(ctx.applicationContext, max) }
            .onFailure { AppLog.w(TAG, "تعذّر حساب الدائرة صفر", it) }.getOrDefault(emptyList())
        cached = out; cachedAt = now
        return out
    }

    private fun compute(ctx: Context, max: Int): List<String> {
        val pm = ctx.packageManager
        val installed = APPS.keys.filter { pkg -> runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false) }
        val usage = mobileUsage(ctx)
        val ordered = installed.withIndex().sortedWith(compareByDescending<IndexedValue<String>> { usage[it.value] ?: 0L }.thenBy { it.index })
            .map { it.value }
        val pinned = runCatching {
            AddressBook.ranked(ctx, includeHidden = true).filter { it.pinned }.map { it.host.trim().lowercase() }
        }.getOrDefault(emptyList())
        val all = (pinned + ordered.flatMap { APPS[it].orEmpty() }).filter { DOMAIN.matches(it) }.distinct().take(max)
        val apps = installed.size.let { if (it in 3..10) "$it تطبيقات" else "$it تطبيقاً" }
        AppLog.i(TAG, "الدائرة صفر: ${all.size} اسماً من $apps" +
            (if (usage.isNotEmpty()) " (مرتّبة باستهلاك بيانات الجوال)" else "") + (if (pinned.isNotEmpty()) " + ${pinned.size} من المثبّتة" else ""))
        return all
    }

    /** استهلاك بيانات الجوال لكل تطبيق آخر 7 أيام — فاضي لو «الوصول إلى الاستخدام» مش مفعّل */
    private fun mobileUsage(ctx: Context): Map<String, Long> {
        if (!UsageAccess.granted(ctx)) return emptyMap()
        return runCatching {
            val nsm = ctx.getSystemService(NetworkStatsManager::class.java) ?: return emptyMap()
            val now = System.currentTimeMillis()
            @Suppress("DEPRECATION")
            val stats: NetworkStats = nsm.querySummary(ConnectivityManager.TYPE_MOBILE, null, now - 7L * 86_400_000, now)
            val byUid = HashMap<Int, Long>()
            val b = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(b)
                byUid[b.uid] = (byUid[b.uid] ?: 0L) + b.rxBytes + b.txBytes
            }
            stats.close()
            val pm = ctx.packageManager
            val out = HashMap<String, Long>()
            byUid.forEach { (uid, bytes) -> pm.getPackagesForUid(uid)?.forEach { p -> out[p] = (out[p] ?: 0L) + bytes } }
            out
        }.getOrDefault(emptyMap())
    }
}

/** صلاحية «الوصول إلى بيانات الاستخدام» ممنوحة؟ */
object UsageAccess {
    fun granted(ctx: Context): Boolean = runCatching {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val m = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        m == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)
}
