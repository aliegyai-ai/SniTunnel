package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

// ───────────────────────── Cloudflare Hunter ─────────────────────────

object CloudflareHunter {
    data class Hit(val ip: String, val ms: Long, val mbps: Double? = null)

    private fun domain(ctx: Context) = CredentialsRepository(ctx).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim() ?: "snitunnel.site"

    /** TLS لعنوان بـ SNI دومينك + التأكد من الشهادة = العنوان ده بيوصل لسيرفرك عبر Cloudflare */
    internal fun probe(ip: String, sni: String, timeout: Int): Long? = try {
        val t = System.nanoTime()
        Socket().use { raw ->
            raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeout)
            raw.soTimeout = timeout
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, sni, 443, true) as SSLSocket
            s.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(sni, s.session)) null
            else (System.nanoTime() - t) / 1_000_000
        }
    } catch (_: Exception) { null }

    /** سرعة تحميل حقيقية من عنوان معيّن (speed.cloudflare.com متاح على أي عنوان Cloudflare) */
    internal fun speed(ip: String, seconds: Int = 4): Double? = try {
        Socket().use { raw ->
            raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), 5000)
            raw.soTimeout = 8000
            val host = "speed.cloudflare.com"
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
            s.startHandshake()
            s.outputStream.write("GET /__down?bytes=20000000 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            val inp = s.inputStream
            val buf = ByteArray(64 * 1024)
            var total = 0L
            val t0 = System.nanoTime()
            while (System.nanoTime() - t0 < seconds * 1_000_000_000L) {
                val n = inp.read(buf); if (n < 0) break
                total += n
            }
            val sec = (System.nanoTime() - t0) / 1e9
            if (total < 50_000) null else total * 8 / 1e6 / sec
        }
    } catch (_: Exception) { null }

    /**
     * يختار [sample] عنوان عشوائي من نطاقات Cloudflare + القايمة المعروفة، يقيس الاستجابة،
     * وبعدين يقيس السرعة الفعلية لأحسن [speedTop]. onProgress(تم، الكل، مرحلة)
     */
    suspend fun hunt(ctx: Context, sample: Int = 120, speedTop: Int = 8,
                     onProgress: (Int, Int, String) -> Unit): List<Hit> = withContext(Dispatchers.IO) {
        val sni = domain(ctx)
        val ips = (ServerTester.CF_IPS + AddressPool.randomCloudflare(sample)).distinct()
        var done = 0
        val sem = Semaphore(24)
        val first = coroutineScope {
            ips.map { ip -> async { sem.withPermit {
                val ms = probe(ip, sni, 3000)
                synchronized(this@CloudflareHunter) { done++; onProgress(done, ips.size, "latency") }
                ms?.let { Hit(ip, it) }
            } } }.awaitAll().filterNotNull()
        }.sortedBy { it.ms }
        val top = first.take(speedTop)
        val withSpeed = top.mapIndexed { i, h ->
            onProgress(i, top.size, "speed")
            h.copy(mbps = speed(h.ip))
        }
        val ranked = withSpeed.sortedWith(compareByDescending<Hit> { it.mbps ?: 0.0 }.thenBy { it.ms }) + first.drop(speedTop)
        save(ctx, ranked.take(10))
        ranked
    }

    private fun key(ctx: Context) = "hunted_" + NetworkMemory.current(ctx).first

    private fun save(ctx: Context, hits: List<Hit>) {
        val a = JSONArray(); hits.forEach { a.put(JSONObject().put("ip", it.ip).put("ms", it.ms).put("mbps", it.mbps ?: -1.0)) }
        ctx.getSharedPreferences("lab", Context.MODE_PRIVATE).edit().putString(key(ctx), a.toString()).apply()
        // كل نتايج الصيد بتتسجّل في دفتر العناوين بزمنها وسرعتها على الشبكة الحالية
        AddressBook.add(ctx, hits.map { it.ip }, "hunter")
        hits.forEach { AddressBook.record(ctx, it.ip, true, it.ms, it.mbps) }
    }

    /** أحسن عناوين IP شغّالة على الشبكة الحالية — من دفتر العناوين (المصدر الوحيد) */
    fun saved(ctx: Context): List<Hit> {
        val net = AddressBook.net(ctx).first
        return AddressBook.ranked(ctx, net).filter { it.isIp && AddressBook.health(it, net) == 1 }.take(10).map { e ->
            val st = e.on(net)!!
            Hit(e.host, st.ms.coerceAtLeast(0), st.mbps.takeIf { it > 0 })
        }
    }
}

// ───────────────────────── Speed Test ─────────────────────────

object SpeedLab {
    data class Result(
        val at: Long, val net: String, val server: String,
        val directPing: Long?, val directJitter: Long?, val directMbps: Double?, val directFails: Int,
        val tunnelPing: Long?, val tunnelMbps: Double?
    ) {
        fun toJson() = JSONObject().put("at", at).put("net", net).put("server", server)
            .put("dp", directPing ?: -1).put("dj", directJitter ?: -1).put("dm", directMbps ?: -1.0).put("df", directFails)
            .put("tp", tunnelPing ?: -1).put("tm", tunnelMbps ?: -1.0)
        companion object {
            fun from(o: JSONObject) = Result(o.getLong("at"), o.optString("net"), o.optString("server"),
                o.optLong("dp", -1).takeIf { it >= 0 }, o.optLong("dj", -1).takeIf { it >= 0 },
                o.optDouble("dm", -1.0).takeIf { it >= 0 }, o.optInt("df"),
                o.optLong("tp", -1).takeIf { it >= 0 }, o.optDouble("tm", -1.0).takeIf { it >= 0 })
        }
    }

    /** 8 طلبات صغيرة: الوسيط = زمن الاستجابة، ومتوسط الفروق = التذبذب، وعدد الفاشل */
    private fun pings(proxy: Proxy, n: Int = 8): Triple<Long?, Long?, Int> {
        val times = mutableListOf<Long>(); var fails = 0
        repeat(n) {
            try {
                val t = System.nanoTime()
                Socket(proxy).use { s ->
                    s.soTimeout = 5000
                    val addr = if (proxy == Proxy.NO_PROXY) InetSocketAddress("cp.cloudflare.com", 80)
                        else InetSocketAddress.createUnresolved("cp.cloudflare.com", 80)
                    s.connect(addr, 5000)
                    s.getOutputStream().write("GET /generate_204 HTTP/1.1\r\nHost: cp.cloudflare.com\r\nConnection: close\r\n\r\n".toByteArray())
                    s.getInputStream().bufferedReader().readLine() ?: throw java.io.IOException()
                }
                times += (System.nanoTime() - t) / 1_000_000
            } catch (_: Exception) { fails++ }
        }
        if (times.isEmpty()) return Triple(null, null, fails)
        val med = times.sorted()[times.size / 2]
        val jitter = if (times.size > 1) times.zipWithNext { a, b -> kotlin.math.abs(a - b) }.average().toLong() else 0
        return Triple(med, jitter, fails)
    }

    suspend fun run(ctx: Context, active: ServerProfile?, onStage: (String) -> Unit): Result = withContext(Dispatchers.IO) {
        val net = NetworkMemory.current(ctx).second
        onStage("Direct latency")
        val (dp, dj, df) = pings(Proxy.NO_PROXY)
        onStage("Direct download")
        val dm = runCatching { ServerTester.downloadMbpsVia(Proxy.NO_PROXY, 6) }.getOrNull()
        var tp: Long? = null; var tm: Double? = null
        val connected = VpnStateHolder.status.value == VpnStatus.CONNECTED
        if (connected) {
            onStage("Tunnel latency")
            val proxy = ServerTester.socksProxy(1080)
            tp = pings(proxy, 4).first
            onStage("Tunnel download")
            tm = runCatching { ServerTester.downloadMbpsVia(proxy, 6) }.getOrNull()
        } else if (active != null) {
            onStage("Tunnel test (${active.name})")
            ServerTester.appContext = ctx.applicationContext
            ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
            val r = ServerTester.test(active, measureSpeed = true)
            if (r.ok) { tp = r.latencyMs; tm = r.mbps }
        }
        val res = Result(System.currentTimeMillis(), net, active?.name ?: "", dp, dj, dm, df, tp, tm)
        val sp = ctx.getSharedPreferences("lab", Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString("speed_history", "[]")) } catch (_: Exception) { JSONArray() }
        val list = (0 until arr.length()).map { arr.getJSONObject(it) } + res.toJson()
        sp.edit().putString("speed_history", JSONArray(list.takeLast(40)).toString()).apply()
        res
    }

    fun history(ctx: Context): List<Result> = try {
        val a = JSONArray(ctx.getSharedPreferences("lab", Context.MODE_PRIVATE).getString("speed_history", "[]"))
        (0 until a.length()).map { Result.from(a.getJSONObject(it)) }.reversed()
    } catch (_: Exception) { emptyList() }

    fun clear(ctx: Context) = ctx.getSharedPreferences("lab", Context.MODE_PRIVATE).edit().remove("speed_history").apply()
}

// ───────────────────────── Tournament ─────────────────────────

object Tournament {
    data class Entry(val profile: ServerProfile, val result: TestResult?) {
        /** ترتيب: الشغال أولاً، بالأسرع تحميلاً، وبعدين الأقل استجابة */
        val sortKey get() = Triple(if (result?.ok == true) 0 else 1, -(result?.mbps ?: 0.0), result?.latencyMs ?: Long.MAX_VALUE)
    }

    /** كل سيرفر لوحده بالدور عشان القياسات ماتأثرش على بعض */
    suspend fun run(ctx: Context, servers: List<ServerProfile>, onEach: (ServerProfile, TestResult?) -> Unit): List<Entry> {
        ServerTester.appContext = ctx.applicationContext
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        val net = NetworkMemory.current(ctx).first
        val out = mutableListOf<Entry>()
        for (p in servers) {
            onEach(p, null)
            val r = ServerTester.test(p, measureSpeed = true)
            if (r.ok) NetworkMemory.recordSuccess(ctx, net, p.id, r.latencyMs) else NetworkMemory.recordFailure(ctx, net, p.id)
            out += Entry(p, r)
            onEach(p, r)
        }
        return out.sortedWith(compareBy({ it.sortKey.first }, { it.sortKey.second }, { it.sortKey.third }))
    }
}
