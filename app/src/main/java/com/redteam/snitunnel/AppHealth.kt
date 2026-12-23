package com.redteam.snitunnel

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.io.File

/**
 * 2.99.59 «صحة التطبيق» (problems.md #120): إعدادات الهاتف اللي بتقفل الاتصال والشاشة مقفولة، وآخر مرة أندرويد قفل التطبيق وليه.
 * كل سطر ليه زرار بيفتح الإعداد بتاعه. مابيغيّرش حاجة لوحده.
 */
object AppHealth {
    enum class St { OK, BAD, NOTE }
    /** [act] = الإعداد اللي يتفتح (بالترتيب: الأول اللي الهاتف يعرفه) */
    data class Check(val title: String, val st: St, val line: String, val button: String = "", val act: List<Intent> = emptyList())
    data class Exit(val at: Long, val why: String, /** النظام أو عطل قفله، وليس المستخدم */ val forced: Boolean)

    /** الخدمة بتكتبها وهي متصلة ([android.net.VpnService.isAlwaysOn]) — null = لسه مانعرفش */
    fun alwaysOn(ctx: Context): Boolean? = sp(ctx).let { if (it.contains("always")) it.getBoolean("always", false) else null }
    private fun lockdown(ctx: Context) = sp(ctx).getBoolean("lock", false)
    fun saveAlwaysOn(ctx: Context, on: Boolean, lock: Boolean) = sp(ctx).edit().putBoolean("always", on).putBoolean("lock", lock).apply()
    private fun sp(ctx: Context) = ctx.getSharedPreferences("app_health", Context.MODE_PRIVATE)

    private val samsung get() = Build.MANUFACTURER.equals("samsung", true)
    private fun page(ctx: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    fun checks(ctx: Context): List<Check> {
        val l = ArrayList<Check>()
        val pm = ctx.getSystemService(PowerManager::class.java)
        val am = ctx.getSystemService(ActivityManager::class.java)
        val app = page(ctx)

        val free = pm.isIgnoringBatteryOptimizations(ctx.packageName)
        l += Check("توفير البطارية", if (free) St.OK else St.BAD,
            if (free) "لا يقيّد التطبيق" else "يوقف أندرويد الاتصال عندما تترك الهاتف. هذا أهم إعداد.", "اسمح بالعمل دائماً",
            listOf(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)))

        val always = alwaysOn(ctx)
        l += when {
            always == true && lockdown(ctx) -> Check("VPN الدائم", St.NOTE, "مفعّل، ومعه «حظر الاتصالات بدون VPN»: إذا توقف النفق ينقطع الإنترنت كله. أوقف خيار الحظر.", "افتح إعدادات VPN", vpn())
            always == true -> Check("VPN الدائم", St.OK, "مفعّل: إذا أُغلق التطبيق يعيده أندرويد وحده")
            else -> Check("VPN الدائم", St.NOTE, "غير مفعّل. إذا فعّلته يعيد أندرويد الاتصال وحده إن أُغلق التطبيق: اضغط الترس بجانب SniTunnel، ثم «VPN دائم»، وأبقِ «حظر الاتصالات بدون VPN» متوقفاً.", "افتح إعدادات VPN", vpn())
        }

        val limited = Build.VERSION.SDK_INT >= 28 && am.isBackgroundRestricted
        val asleep = Build.VERSION.SDK_INT >= 28 && !free && runCatching {
            (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager).appStandbyBucket >= 40 }.getOrDefault(false)
        val never = if (samsung) "الإعدادات ← البطارية ← حدود استخدام الخلفية ← «تطبيقات لا تدخل في وضع السكون أبداً»، ثم أضف SniTunnel." else ""
        l += if (limited || asleep) Check("العمل في الخلفية", St.BAD, "الهاتف يقيّد التطبيق في الخلفية. " + never.ifEmpty { "افتح صفحة التطبيق ← البطارية ← «غير مقيّد»." }, "افتح صفحة التطبيق", listOf(app))
            else Check("العمل في الخلفية", St.OK, if (samsung) "مسموح. وفي سامسونج تأكد أيضاً من: $never" else "مسموح")

        val saver = runCatching { ctx.getSystemService(ConnectivityManager::class.java).restrictBackgroundStatus }.getOrDefault(1) == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        if (saver) l += Check("توفير البيانات", St.BAD, "يمنع التطبيق من استخدام بيانات الجوال والشاشة مغلقة", "اسمح للتطبيق",
            listOf(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, Uri.parse("package:${ctx.packageName}")), app))
        if (pm.isPowerSaveMode) l += Check("وضع توفير الطاقة", St.NOTE, "يعمل الآن في الهاتف كله، وقد يبطئ الاتصال والشاشة مغلقة", "افتح إعدادات البطارية", listOf(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)))

        val bell = runCatching { ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }.getOrDefault(true)
        l += if (bell) Check("الإشعارات", St.OK, "مسموحة")
            else Check("الإشعارات", St.NOTE, "ممنوعة. يعمل الاتصال، لكنك لن ترى حالته ولا زر الفصل في شريط الإشعارات.", "اسمح بالإشعارات",
                listOf(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName), app))
        if (NetworkMemory.current(ctx).first == "wifi") l += Check("اسم الواي فاي", St.NOTE, "لا يستطيع التطبيق قراءة اسم الشبكة، فلا يعرف طرقها المحفوظة. اسمح بإذن الموقع وشغّل الموقع مرة واحدة.", "افتح صفحة التطبيق", listOf(app))
        return l
    }

    private fun vpn() = listOf(Intent(Settings.ACTION_VPN_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    /** آخر مرات اتقفل فيها التطبيق وسببها من أندرويد نفسه (أندرويد 11+)، الأحدث الأول */
    fun exits(ctx: Context, n: Int = 5): List<Exit> = if (Build.VERSION.SDK_INT < 30) emptyList() else runCatching {
        ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, 20)
            .filter { it.processName == ctx.packageName }.take(n).map { Exit(it.timestamp, why(it.reason), it.reason !in CALM) }
    }.getOrDefault(emptyList())

    fun lastExit(ctx: Context): String? = exits(ctx, 1).firstOrNull()?.why

    /** المستخدم أو تحديث التطبيق — مش عطل */
    private val CALM get() = setOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_EXIT_SELF, 15, 16)

    internal fun why(r: Int): String = when (r) {
        1 -> "أغلق التطبيق نفسه"                         // EXIT_SELF
        2 -> "أنهاه النظام (إشارة)"                      // SIGNALED
        3 -> "ذاكرة الهاتف امتلأت"                       // LOW_MEMORY
        4, 5 -> "عطل في التطبيق"                         // CRASH / CRASH_NATIVE
        6 -> "توقف التطبيق عن الاستجابة"                 // ANR
        7 -> "تعذّر بدء التطبيق"                         // INITIALIZATION_FAILURE
        8 -> "تغيّر إذن من أذونات التطبيق"               // PERMISSION_CHANGE
        9 -> "رأى النظام أنه يستهلك موارد كثيرة"         // EXCESSIVE_RESOURCE_USAGE
        10, 11 -> "أغلقه المستخدم أو أوقفه مدير البطارية" // USER_REQUESTED / USER_STOPPED
        12 -> "توقفت خدمة يعتمد عليها"                   // DEPENDENCY_DIED
        14 -> "جمّد النظام التطبيق"                      // FREEZER
        15, 16 -> "تحديث التطبيق"                        // PACKAGE_STATE_CHANGE / PACKAGE_UPDATED
        else -> "أغلقه النظام"
    }

    /** أرقام البرنامج دلوقتي — للتقرير، ولو التطبيق بيكبر مع الوقت تبان */
    fun load(ctx: Context): String {
        val mb = runCatching { android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }.totalPss / 1024 }.getOrDefault(0)
        val th = runCatching { File("/proc/self/status").useLines { l -> l.first { it.startsWith("Threads:") }.filter(Char::isDigit).toInt() } }.getOrDefault(Thread.activeCount())
        val fd = runCatching { File("/proc/self/fd").list()?.size ?: 0 }.getOrDefault(0)
        return "الذاكرة \u2066$mb\u2069 ميغابايت · المهام \u2066$th\u2069 · الملفات المفتوحة \u2066$fd\u2069"
    }
}
