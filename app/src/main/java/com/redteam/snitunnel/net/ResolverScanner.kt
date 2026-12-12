package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random

/**
 * باحث الـ resolvers لنفق DNSTT: بيدوّر على resolvers على الشبكة الحالية تقدر توصل لسيرفر dnstt.
 *
 * لكل resolver بيبعت طلب TXT لاسم عشوائي تحت دومين النفق (زي abc123.t.snitunnel.site):
 *  - أي رد سليم (NOERROR أو NXDOMAIN) = الـ resolver وصّل الطلب لسيرفرك ✅
 *  - SERVFAIL أو مفيش رد = مش هينفع ❌
 * وبعدين اسم طويل (زي اللي DNSTT بيبعته فعلاً) — في resolvers بترفض الأسماء الطويلة.
 * النتايج بتتحفظ لكل شبكة، وDNSTT بيبدأ بأسرع الشغّالين.
 */
object ResolverScanner {
    private const val TAG = "Resolvers"
    private const val PREF = "resolvers"
    private const val FRESH_MS = 3 * 24 * 3600_000L

    /** resolvers عامة معروفة — بيتضاف عليها DNS الشبكة واللي المستخدم يضيفه */
    val PUBLIC = listOf(
        "8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1", "9.9.9.9", "149.112.112.112",
        "208.67.222.222", "208.67.220.220", "94.140.14.14", "94.140.15.15", "76.76.2.0", "76.76.10.0",
        "185.228.168.9", "64.6.64.6", "64.6.65.6", "4.2.2.1", "4.2.2.2", "8.26.56.26", "77.88.8.8", "156.154.70.1"
    )

    enum class Verdict { OK, SHORT_ONLY, SERVFAIL, TIMEOUT, ERROR }

    data class Result(val ip: String, val verdict: Verdict, val ms: Long = -1, val at: Long = System.currentTimeMillis()) {
        val usable get() = verdict == Verdict.OK
        fun toJson(): JSONObject = JSONObject().put("ip", ip).put("v", verdict.name).put("ms", ms).put("at", at)
        companion object {
            fun from(o: JSONObject) = Result(o.getString("ip"),
                runCatching { Verdict.valueOf(o.getString("v")) }.getOrDefault(Verdict.ERROR), o.optLong("ms", -1), o.optLong("at"))
        }
    }

    // ───────────────────────── DNS خام ─────────────────────────

    /** طلب DNS (TXT، recursion desired) */
    fun query(name: String, id: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(id shr 8 and 0xff); out.write(id and 0xff)
        out.write(0x01); out.write(0x00)                 // RD
        out.write(0); out.write(1)                       // QDCOUNT=1
        repeat(6) { out.write(0) }                       // AN/NS/AR = 0
        name.trim('.').split('.').forEach { label ->
            val b = label.toByteArray(Charsets.US_ASCII)
            require(b.size in 1..63) { "label length" }
            out.write(b.size); out.write(b)
        }
        out.write(0)
        out.write(0); out.write(16)                      // TXT
        out.write(0); out.write(1)                       // IN
        return out.toByteArray()
    }

    /** rcode من الرد لو الـ id مطابق وده رد فعلاً، وإلا null */
    fun rcode(resp: ByteArray, len: Int, id: Int): Int? {
        if (len < 12) return null
        val rid = (resp[0].toInt() and 0xff shl 8) or (resp[1].toInt() and 0xff)
        if (rid != id) return null
        if (resp[2].toInt() and 0x80 == 0) return null   // مش رد
        return resp[3].toInt() and 0x0f
    }

    private fun randLabel(n: Int) = (1..n).map { "abcdefghijklmnopqrstuvwxyz0123456789"[Random.nextInt(36)] }.joinToString("")

    /** اسم طويل زي اللي DNSTT بيبعته (labels طولها 50-63 لحد ~200 حرف) */
    fun longName(domain: String): String {
        val labels = mutableListOf<String>(); var len = domain.length
        while (len + 64 < 230) { val l = randLabel(57); labels += l; len += l.length + 1 }
        return (labels + domain).joinToString(".")
    }

    /** طلب واحد: rcode + الزمن، أو null لو مفيش رد */
    private fun ask(ip: String, name: String, timeoutMs: Int, port: Int = 53): Pair<Int, Long>? {
        val id = Random.nextInt(0, 0xffff); val q = query(name, id)
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val t0 = System.nanoTime()
            s.send(DatagramPacket(q, q.size, InetSocketAddress(InetAddress.getByName(ip), port)))
            val buf = ByteArray(4096)
            val deadline = t0 + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { return null }
                val rc = rcode(buf, p.length, id) ?: continue
                return rc to (System.nanoTime() - t0) / 1_000_000
            }
            return null
        }
    }

    /** فحص resolver واحد لدومين النفق */
    fun probe(ip: String, tunnelDomain: String, timeoutMs: Int = 3000, port: Int = 53): Result = try {
        val short = ask(ip, "${randLabel(10)}.$tunnelDomain", timeoutMs, port)
        when {
            short == null -> Result(ip, Verdict.TIMEOUT)
            short.first == 2 -> Result(ip, Verdict.SERVFAIL, short.second)
            short.first != 0 && short.first != 3 -> Result(ip, Verdict.ERROR, short.second)
            else -> {
                val long = ask(ip, longName(tunnelDomain), timeoutMs, port)
                if (long != null && (long.first == 0 || long.first == 3)) Result(ip, Verdict.OK, maxOf(short.second, long.second))
                else Result(ip, Verdict.SHORT_ONLY, short.second)
            }
        }
    } catch (e: Exception) { Result(ip, Verdict.ERROR) }

    // ───────────────────────── تخزين لكل شبكة ─────────────────────────

    private fun key(ctx: Context) = "r_" + NetworkMemory.current(ctx).first

    fun saved(ctx: Context): List<Result> = try {
        val a = JSONArray(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(key(ctx), "[]"))
        (0 until a.length()).map { Result.from(a.getJSONObject(it)) }
    } catch (_: Exception) { emptyList() }

    private fun save(ctx: Context, list: List<Result>) {
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(key(ctx), a.toString()).apply()
    }

    fun customList(ctx: Context): List<String> =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("custom", "").orEmpty()
            .split(Regex("[\\s,]+")).filter { AddressPool.v4(it) != null }.distinct()

    fun setCustom(ctx: Context, text: String) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("custom", text).apply()

    /** أسرع resolvers شغّالة على الشبكة دي (آخر 3 أيام) — بصيغة ip:53 */
    fun best(ctx: Context, n: Int = 5): List<String> = saved(ctx)
        .filter { it.usable && System.currentTimeMillis() - it.at < FRESH_MS }
        .sortedBy { it.ms }.take(n).map { "${it.ip}:53" }

    fun isFresh(ctx: Context) = saved(ctx).any { System.currentTimeMillis() - it.at < FRESH_MS }

    /** دومين النفق من بيانات السيرفر أو أول بروفايل DNSTT */
    fun tunnelDomain(ctx: Context): String? {
        val creds = com.redteam.snitunnel.profile.CredentialsRepository(ctx).loadAll()
        return creds.firstNotNullOfOrNull { it.dnsttNameserver.takeIf { n -> n.isNotBlank() } }
            ?: com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.value
                .firstOrNull { it.protocol.isDnstt && it.dnsttNameserver.isNotBlank() }?.dnsttNameserver
    }

    /** يفحص DNS الشبكة + العامة + اللي ضفته، 10 مع بعض — ويحفظ النتيجة للشبكة الحالية */
    suspend fun scan(ctx: Context, domain: String, onEach: (Int, Int, Result) -> Unit = { _, _, _ -> }): List<Result> =
        withContext(Dispatchers.IO) {
            val netDns = NetDns.servers(ctx).map { it.substringBefore(':') }.filter { AddressPool.v4(it) != null }
            val all = (customList(ctx) + netDns + PUBLIC).distinct()
            val sem = Semaphore(10); var done = 0
            val res = coroutineScope {
                all.map { ip -> async { sem.withPermit {
                    val r = probe(ip, domain)
                    synchronized(this@ResolverScanner) { done++; onEach(done, all.size, r) }
                    r
                } } }.awaitAll()
            }
            val sorted = res.sortedWith(compareByDescending<Result> { it.usable }.thenBy { if (it.ms < 0) Long.MAX_VALUE else it.ms })
            save(ctx, sorted)
            AppLog.i(TAG, "فحص ${all.size} resolver لـ $domain: شغّال ${sorted.count { it.usable }}")
            sorted
        }
}
