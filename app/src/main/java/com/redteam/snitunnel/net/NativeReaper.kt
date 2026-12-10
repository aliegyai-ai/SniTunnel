package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.io.File

/**
 * بيقفل البرامج المساعدة (xray / sslocal / v2ray-plugin / dnstt-client) اللي فضلت شغالة
 * لوحدها من جلسة قديمة — مثلاً لو التطبيق اتقفل غصب وهو متصل. البرنامج اليتيم ده بيفضل
 * ماسك بورت 1080 فأي اتصال جديد يفشل بـ EADDRINUSE.
 *
 * بنقفل بس العمليات اللي من مجلد مكتبات التطبيق وأبوها مش العملية الحالية
 * (يعني مش تبع جلسة أو اختبار شغال دلوقتي).
 */
object NativeReaper {
    private const val TAG = "Reaper"

    fun killOrphans(nativeLibDir: String): Int {
        if (nativeLibDir.isBlank()) return 0
        val me = android.os.Process.myPid()
        var killed = 0
        val dirs = File("/proc").listFiles() ?: return 0
        for (d in dirs) {
            val pid = d.name.toIntOrNull() ?: continue
            if (pid == me) continue
            try {
                val cmd = File(d, "cmdline").readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ').trim()
                if (!cmd.startsWith(nativeLibDir)) continue
                val stat = File(d, "stat").readText()
                val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull() ?: continue
                if (ppid == me) continue
                android.os.Process.killProcess(pid)
                killed++
                AppLog.w(TAG, "قفلت برنامج قديم فاضل شغال (pid=$pid): ${cmd.substringAfterLast('/').take(80)}")
            } catch (_: Exception) {}
        }
        if (killed > 0) Thread.sleep(300)
        return killed
    }
}
