package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * قايمة عناوين (دومين أو IP، ومعاه بورت اختياري host:port): بنحل كل واحد لكل الـ IPs بتاعته،
 * ونجرّبهم كلهم في نفس الوقت، وأول واحد يفتح اتصال TCP هو الأسرع — بيرجع "ip:port".
 */
object AddressPool {
    private const val TAG = "Pool"

    fun parse(text: String): List<String> =
        text.split("\n", ",", " ").map { it.trim() }.filter { it.isNotBlank() }.distinct()

    private fun split(entry: String, defaultPort: Int): Pair<String, Int> {
        val e = entry.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
        val i = e.lastIndexOf(':')
        return if (i > 0 && e.indexOf(':') == i) e.substring(0, i) to (e.substring(i + 1).toIntOrNull() ?: defaultPort)
        else e to defaultPort
    }

    fun fastest(entries: List<String>, defaultPort: Int, timeoutMs: Int = 6000): String? {
        val targets = LinkedHashSet<Pair<String, Int>>()
        for (en in entries) {
            val (h, p) = split(en, defaultPort)
            try {
                InetAddress.getAllByName(h).filter { it.address.size == 4 }
                    .forEach { a -> a.hostAddress?.let { targets.add(it to p) } }
            } catch (_: Exception) { AppLog.w(TAG, "تعذّر حلّ $h") }
        }
        if (targets.isEmpty()) return null
        AppLog.i(TAG, "بجرّب ${targets.size} عنوان بالتوازي")
        val winner = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        val threads = targets.map { (ip, p) ->
            Thread {
                try {
                    val t = System.nanoTime()
                    Socket().use { it.connect(InetSocketAddress(InetAddress.getByName(ip), p), timeoutMs) }
                    if (winner.compareAndSet(null, "$ip:$p")) {
                        AppLog.i(TAG, "الأسرع: $ip:$p في ${(System.nanoTime() - t) / 1_000_000}ms")
                        latch.countDown()
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
        }
        latch.await(timeoutMs + 1000L, TimeUnit.MILLISECONDS)
        threads.forEach { runCatching { it.interrupt() } }
        return winner.get()
    }

    /** القايمة الافتراضية اللي بعتها المستخدم — «فحص العناوين» بيجرّبها كلها */
    val DEFAULT_HOSTS = listOf(
        "www.payfort.com", "checkout.payfort.com", "notifications.payfort.com", "stgfort.payfort.com",
        "www.speedtest.net", "digital.gov.eg", "mcit.gov.eg", "traffic.moi.gov.eg", "moe.gov.eg", "ekb.eg",
        "nagwa.com", "v.whatsapp.net", "whatsapp.net", "c.whatsapp.net", "eservice.incometax.gov.eg",
        "mohesr.gov.eg", "www.nccm.gov.eg", "m.youtube.com", "viber.com", "spotify.com", "deezer.com",
        "napster.com", "soundcloud.com", "zoom.com", "wikipedia.org", "twitter.com", "wechat.com",
        "instagram.com", "google.com", "skype.com", "line.com", "snapchat.com", "linkedin.com", "tiktok.com",
        "viskit.com", "likee.com", "pinterest.com", "apple.com", "flickr.com", "netflix.com", "hulu.com",
        "iflix.com", "fast.com", "bein.com", "amazon.com", "admission.study-in-egypt.gov.eg", "google.com.eg",
        "www.eehc.gov.eg", "www.eta.gov.eg", "www.capmas.gov.eg", "mped.gov.eg", "www.egyptair.com",
        "eg.usembassy.gov", "www.nbe.com.eg", "www.britishcouncil.org.eg", "egypt.un.org", "mota.gov.eg",
        "www.mcsd.com.eg", "eui.edu.eg", "misrins.com.eg", "www.egx.com.eg", "www.egyptgas.com.eg",
        "www.hesas.eg", "nmisr.journals.ekb.eg", "www.gafi.gov.eg", "www.cabinet.gov.eg",
        "www.petroleum.gov.eg", "pfi.com.eg", "www.tamwin.com.eg", "signup.di.gov.eg"
    )
}
