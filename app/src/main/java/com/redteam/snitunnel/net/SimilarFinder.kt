package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.profile.CredentialsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * "دوّر على شبيه": من عنوان نجح، يرشّح اللي شبهه بدل العشوائي —
 * - IP: جيرانه (نفس الـ /24، وبعدين /20 و/16)
 * - دومين: النطاقات الفرعية من شهادته نفسها + جيران الـ IP بتاعه
 * وكل مرشّح بيعدّي على الفحص الحقيقي على الشبكة الحالية، وبيتفضّل اللي بيرد من نفس مركز البيانات
 * وعلى نفس المنفذ ("بيعمل نفس اللي بيعمله").
 */
object SimilarFinder {
    data class Found(val ip: String, val why: String, val result: AddressProbe.Result)
    data class Outcome(val server: List<Found>, val cf: List<Found>, val tried: Int, val seedColo: String)

    private fun domain(ctx: Context) =
        CredentialsRepository(ctx).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim() ?: "snitunnel.site"

    /** أسماء شهادة الدومين (subjectAltNames) */
    internal fun certNames(host: String, timeoutMs: Int = 5000): List<String> = try {
        Socket().use { raw ->
            raw.connect(InetSocketAddress(InetAddress.getByName(host), 443), timeoutMs)
            raw.soTimeout = timeoutMs
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
            s.startHandshake()
            val c = s.session.peerCertificates.firstOrNull() as? X509Certificate
            c?.subjectAlternativeNames?.filter { (it[0] as? Int) == 2 }?.mapNotNull { it[1] as? String }.orEmpty()
        }
    } catch (_: Exception) { emptyList() }

    /** المرشحين: (عنوان، سبب) — من غير اللي موجود في الدفتر أصلاً */
    internal fun candidates(host: String, existing: Set<String>, resolve: (String) -> List<String>,
                            names: (String) -> List<String>, rnd: java.util.Random = java.util.Random()): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        if (AddressPool.v4(host) != null) {
            HuntPlanner.neighbors(host, n24 = 10, n20 = 6, n16 = 4, rnd = rnd).forEach { (ip, why) -> out.putIfAbsent(ip, why) }
        } else {
            HuntPlanner.expandNames(names(host), host).forEach { out.putIfAbsent(it, "فرعي من ${HuntPlanner.registrable(host)}") }
            resolve(host).take(2).forEach { ip ->
                HuntPlanner.neighbors(ip, n24 = 4, n20 = 2, n16 = 0, rnd = rnd).forEach { (n, _) -> out.putIfAbsent(n, "جار $host") }
            }
        }
        return out.filterKeys { it !in existing }.toList().take(24)
    }

    /**
     * [prefilter] (2.70): فلتر سريع قبل الفحص الحقيقي (Nmap من مستكشف المسارات) — بيرجّع العناوين اللي تستاهل.
     * لو رجّع null (Nmap فشل) بنفحص الكل زي الأول.
     */
    suspend fun find(ctx: Context, host: String, prefilter: ((List<String>) -> Set<String>?)? = null,
                     onProgress: (Int, Int) -> Unit = { _, _ -> }): Outcome = withContext(Dispatchers.IO) {
        val netKey = AddressBook.net(ctx).first
        val sni = domain(ctx)
        val seed = AddressBook.items.value.firstOrNull { it.host == host }?.on(netKey)
        val seedColo = seed?.colo.orEmpty()
        val prefer = seed?.port?.takeIf { it == 80 || it == 443 } ?: AddressBook.preferredPort(netKey)
        val existing = AddressBook.items.value.map { it.host }.toSet()
        val all = candidates(host, existing,
            resolve = { h -> runCatching { InetAddress.getAllByName(h).filter { it.address.size == 4 }.mapNotNull { it.hostAddress } }.getOrDefault(emptyList()) },
            names = { certNames(it) })
        val keep = prefilter?.let { f -> runCatching { f(all.map { it.first }.filter { AddressPool.v4(it) != null }) }.getOrNull() }
        val cand = if (keep == null) all else all.filter { AddressPool.v4(it.first) == null || it.first in keep }
        val done = java.util.concurrent.atomic.AtomicInteger()
        val sem = Semaphore(6)
        val res = coroutineScope {
            cand.map { (ip, why) -> async { sem.withPermit {
                val r = AddressProbe.real(ip, sni, prefer)
                onProgress(done.incrementAndGet(), cand.size)
                Found(ip, why, r)
            } } }.awaitAll()
        }
        // "بيعمل نفس اللي بيعمله": نفس مركز البيانات ونفس المنفذ الأول، وبعدين الأسرع
        val server = res.filter { it.result.ok }.sortedWith(
            compareByDescending<Found> { seedColo.isNotBlank() && it.result.colo == seedColo }
                .thenByDescending { it.result.port == prefer }
                .thenBy { it.result.ms ?: Long.MAX_VALUE })
        val cf = res.filter { it.result.verdict == AddressProbe.Verdict.CF_ONLY }.sortedBy { it.result.ms ?: Long.MAX_VALUE }
        server.forEach { f ->
            AddressBook.add(ctx, listOf(f.ip), "similar", f.why)
            AddressBook.recordResult(ctx, f.ip, f.result, null, netKey)
        }
        cf.take(3).forEach { f ->
            AddressBook.add(ctx, listOf(f.ip), "similar", f.why)
            AddressBook.recordResult(ctx, f.ip, f.result, null, netKey)
        }
        Outcome(server, cf, cand.size, seedColo)
    }
}
