package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 2.99.66 (problems.md #129): منفذ محلي واحد = محرّك واحد.
 *
 * كل محرّك (Xray / AmneziaWG / keeper) بيبدأ من هنا، فلو محرّك قديم من نفس التطبيق لسه ماسك المنفذ بيتقفل الأول. قبلها
 * المحرّك اللي اتقطع الاتصال وهو لسه بيبدأ كان بيفضل عايش وماسك 1090، وكل اتصال جديد يفشل لحد ما التطبيق يتقفل.
 * ([NativeReaper] مابيشوفهوش: بيقفل اللي فاضل من **عملية** قديمة بس.)
 */
object LocalPort {
    private const val TAG = "Port"
    /** المحرّك المقفول بيسيب المنفذ في أقل من ثانية. أكتر من كده = حد تاني ماسكه */
    private const val WAIT_MS = 3_000L

    private val locks = ConcurrentHashMap<Int, Any>()
    private val engines = ConcurrentHashMap<Int, Process>()

    fun free(port: Int): Boolean = try {
        ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", port)) }; true
    } catch (_: Exception) { false }

    /**
     * يفضّي [port] ويشغّل المحرّك عليه. [over] = الاتصال ده اتلغى: مايشغّلش حاجة، ومايقفلش محرّك اللي جه بعده. الاتنين جوه نفس القفل،
     * فمحاولة ملغية مستحيل تاخد المنفذ من اللي بعدها.
     */
    fun launch(port: Int, over: () -> Boolean, start: () -> Process): Process = synchronized(locks.getOrPut(port) { Any() }) {
        if (over()) throw InterruptedException("cancelled")
        clear(port)
        if (over()) throw InterruptedException("cancelled")
        start().also { engines[port] = it }
    }

    /** يقفل محرّكنا القديم اللي على [port] ويستنى المنفذ يفضى */
    fun clear(port: Int) {
        engines.remove(port)?.takeIf { it.isAlive }?.let {
            AppLog.w(TAG, "محرّك قديم ما زال يعمل على المنفذ $port — أُغلق")
            kill(it)
        }
        val until = System.nanoTime() + WAIT_MS * 1_000_000
        while (!free(port)) {
            if (System.nanoTime() > until) throw IOException("المنفذ $port ما زال مشغولاً بنسخة قديمة")
            Thread.sleep(100)
        }
    }

    /** قفل مؤكد: بالأدب الأول، وبعد ثانية ونص بالعافية */
    fun kill(p: Process) {
        try {
            p.destroy()
            if (!p.waitFor(1500, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        } catch (_: InterruptedException) {
            p.destroyForcibly(); Thread.currentThread().interrupt()   // الخيط اتلغى في النص: المحرّك يتقفل برضه
        } catch (_: Exception) {}
    }
}
