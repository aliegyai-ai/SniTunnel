package com.redteam.snitunnel

import android.content.Context
import android.util.Log
import java.io.File

/**
 * مسجّل الانهيارات: لو التطبيق (أو السيرفس) وقع بسبب خطأ مش متوقع، بنكتب السبب كامل
 * في filesDir/crash.txt قبل ما النظام يقفل التطبيق. أول ما التطبيق يفتح تاني،
 * AppLog بيقرا الملف ويعرضه في شاشة Logs كخطأ باسم "Crash"، وبعدها يمسحه.
 */
object CrashCatcher {
    private const val FILE = "crash.txt"
    @Volatile private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val dir = ctx.applicationContext.filesDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val text = buildString {
                    append(System.currentTimeMillis()).append('\n')
                    append("Thread: ").append(thread.name).append('\n')
                    append("Version: ").append(BuildConfig.VERSION_NAME).append('\n')
                    append(Log.getStackTraceString(error))
                }
                File(dir, FILE).writeText(text)   // متزامن عمداً — لازم يتكتب قبل ما العملية تموت
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, error)
        }
    }

    /** بيرجّع آخر انهيار (لو فيه) ويمسح الملف: (وقته، النص) */
    fun takeLast(ctx: Context): Pair<Long, String>? {
        val f = File(ctx.applicationContext.filesDir, FILE)
        if (!f.exists()) return null
        return try {
            val lines = f.readLines()
            val time = lines.firstOrNull()?.toLongOrNull() ?: f.lastModified()
            // أهم 30 سطر: نوع الخطأ ورسالته وأول الأماكن اللي حصل فيها، وكل "Caused by"
            val body = lines.drop(1).filter { it.isNotBlank() }
            val important = (body.take(25) + body.drop(25).filter { it.startsWith("Caused by") }).take(40)
            time to important.joinToString(" | ") { it.trim() }
        } catch (_: Throwable) { null } finally { f.delete() }
    }
}
