package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §5 downloadLoop, Ali's reply §7) — download loop with
// FORCE_NETWORK/no-store، bytes verified before delta، retry one per request.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.random.Random

sealed class DownloadOutcome {
    /** مجموع البايتات اللي OkHttp قراها فعلاً من الـbody. */
    data class Ok(val bytes: Long, val requests: Int) : DownloadOutcome()
    /** الاتصال فشل حتى بعد إعادة محاولة واحدة لكل طلب، أو timeout الإجمالي عدّى. */
    data class Failed(val reason: String, val bytesSoFar: Long, val requests: Int) : DownloadOutcome()
}

interface Downloader {
    /**
     * @param url المرجع.
     * @param targetBytes الهدف — ما نرجّعش [DownloadOutcome.Ok] إلا لو جمعنا الـbytes دي أو أكتر.
     * @param timeoutMsTotal الحد الأقصى للـloop كله.
     * @param onProgress بايتات حتى الآن (تحديث UI).
     */
    suspend fun download(
        url: String,
        targetBytes: Long,
        timeoutMsTotal: Long = 60_000L,
        onProgress: (Long) -> Unit = {}
    ): DownloadOutcome
}

/**
 * OkHttp downloader — cache مقفول، كل طلب بيعيد المحاولة مرة واحدة على خطأ،
 * بيحسب [DownloadOutcome.Ok] لما مجموع الـbody bytes يوصل [targetBytes].
 *
 * @param dnsMap استبدال DNS لـhostnames معيّنة (عشان fallback عبر IP مع نفس SNI).
 */
class OkHttpDownloader(
    private val dnsMap: Map<String, String> = emptyMap()
) : Downloader {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .cache(null) // ممنوع cache — المرجع لازم يعدي من الشبكة فعلاً
        .retryOnConnectionFailure(false) // الـretry بإيدينا لـvisibility
        .apply {
            if (dnsMap.isNotEmpty()) {
                dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        dnsMap[hostname]?.let { listOf(InetAddress.getByName(it)) }
                            ?: Dns.SYSTEM.lookup(hostname)
                })
            }
        }
        .build()

    override suspend fun download(
        url: String,
        targetBytes: Long,
        timeoutMsTotal: Long,
        onProgress: (Long) -> Unit
    ): DownloadOutcome = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        var total = 0L
        var requests = 0
        var lastError = "no_attempt"

        while (total < targetBytes) {
            if (System.currentTimeMillis() - started > timeoutMsTotal) {
                return@withContext DownloadOutcome.Failed("total_timeout", total, requests)
            }
            if (requests >= 1000) {
                return@withContext DownloadOutcome.Failed("too_many_requests", total, requests)
            }

            val sep = if ('?' in url) '&' else '?'
            val cacheBuster = "${sep}p=$requests-${Random.nextInt()}"
            val req = Request.Builder()
                .url(url + cacheBuster)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                .header("Accept", "*/*")
                .build()

            var ok = false
            var attempt = 0
            while (!ok && attempt < 2) {
                attempt++
                try {
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            lastError = "http_${resp.code}"
                        } else {
                            val body = resp.body
                            if (body == null) {
                                lastError = "null_body"
                            } else {
                                val n = body.bytes().size.toLong()
                                if (n == 0L) {
                                    lastError = "empty_body"
                                } else {
                                    total += n
                                    requests++
                                    onProgress(total)
                                    ok = true
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    lastError = "io_${e.javaClass.simpleName}"
                }
            }
            if (!ok) {
                return@withContext DownloadOutcome.Failed(lastError, total, requests)
            }
        }

        DownloadOutcome.Ok(total, requests)
    }
}
