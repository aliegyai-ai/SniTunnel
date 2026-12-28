package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.system.Os
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.net.CensorMath.Reply
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * 2.99.36 (#86): «مكان الحجب» — فين بالظبط الحجب، وبيحجب بإيه.
 *
 *  1) عنوان Cloudflare شغّال + اسم عادي ← نقيس بُعد الخادم بالقفزات (TTL من 1 لـ 20، كل واحد اتصال لوحده).
 *  2) أسماء معروف إنها محجوبة + نطاقك ← أول اسم الاتصال بيه بيتقطع وهو بالاسم العادي شغّال = حجب بالاسم.
 *  3) نفس الاسم المحجوب بـ TTL من 1 لـ 20 ← أول قفزة بيبدأ عندها القطع = مكان الحجب.
 *  4) بعدها اسم عادي تاني على نفس العنوان ← لو اتقطع = «حجب متبقٍّ» (جهاز الحجب بيعاقب العنوان كله لفترة).
 *  + IP الخادم المباشر (443/22) ← حجب بالعنوان، وTLS نفسه لكل عناوين Cloudflare ← حجب بالبروتوكول.
 *
 * من غير root: TTL بيتظبط على السوكيت بعد الاتصال (setsockopt IP_TTL) قبل ما تتبعت الرسالة.
 * كل السوكيتات على الشبكة الحقيقية (مش جوه النفق). أقل من 100 كيلوبايت. مابيتحفظش أي عنوان IP.
 */
object CensorLocator {
    private const val TAG = "CensorLocator"
    private const val PREF = "censor_locator"
    private const val MAX_TTL = 20
    private const val FRESH = 12 * 3600_000L
    private const val BENIGN = "www.cloudflare.com"
    /** 2.99.38: مواقع كبيرة ماحدش بيقفلها — هدف لفحص الاسم لو كل عناوين Cloudflare مقفولة */
    private val BIG_SITES = listOf("www.google.com", "www.youtube.com", "www.microsoft.com")

    /** أسماء معروف إنها محجوبة في مصر (أي واحد يكفي) — الفحص بيجرّبها بالترتيب لحد ما يلاقي واحد محجوب */
    private val KNOWN_BLOCKED = listOf("www.aljazeera.net", "www.madamasr.com", "www.hrw.org", "www.torproject.org",
        "psiphon.ca", "www.alaraby.co.uk", "arabi21.com")

    data class Result(
        val at: Long,
        val byName: Boolean?, val byIp: Boolean?, val byProto: Boolean?,
        val blockedName: String?, val censorHop: Int?, val serverHop: Int?,
        /** القطع بإيه: reset (حقن RST) / closed (قفل) / silent (إسقاط صامت) */
        val mode: String?, val residual: Boolean?,
        /** 2.99.38: UDP لعنوان الخادم شغّال (Hysteria2 أو AmneziaWG اتصلوا في آخر 6 ساعات) */
        val udpOk: Boolean? = null,
        /** على إيه اتعمل فحص الاسم: "cf" أو اسم موقع كبير (www.google.com…) */
        val via: String? = null
    ) {
        fun json(): JSONObject = JSONObject().put("at", at).apply {
            byName?.let { put("byName", it) }; byIp?.let { put("byIp", it) }; byProto?.let { put("byProto", it) }
            blockedName?.let { put("name", it) }; censorHop?.let { put("censor", it) }; serverHop?.let { put("server", it) }
            mode?.let { put("mode", it) }; residual?.let { put("residual", it) }
            udpOk?.let { put("udpOk", it) }; via?.let { put("via", it) }
        }
        companion object {
            fun from(o: JSONObject) = Result(o.optLong("at"),
                o.optB("byName"), o.optB("byIp"), o.optB("byProto"), o.optString("name").ifBlank { null },
                o.optI("censor"), o.optI("server"), o.optString("mode").ifBlank { null }, o.optB("residual"),
                o.optB("udpOk"), o.optString("via").ifBlank { null })
            private fun JSONObject.optB(k: String) = if (has(k)) optBoolean(k) else null
            private fun JSONObject.optI(k: String) = if (has(k)) optInt(k) else null
        }
    }

    // ───────────────────────── الذاكرة (لمستكشف المسارات) ─────────────────────────

    fun last(ctx: Context, netKey: String = NetworkMemory.current(ctx).first): Result? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("r_$netKey", null)
            ?.let { runCatching { Result.from(JSONObject(it)) }.getOrNull() }

    /** الشبكة دي بتحجب بالاسم (فحص في آخر 12 ساعة) — مستكشف المسارات بيقدّم تقنيات الاسم (تقسيم/ECH/حروف مختلطة) */
    fun nameFilter(ctx: Context, netKey: String): Boolean =
        last(ctx, netKey)?.let { System.currentTimeMillis() - it.at < FRESH && (it.byName == true || it.byProto == true) } == true

    // ───────────────────────── المجس ─────────────────────────

    private fun underlying(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val nets = cm.allNetworks.filter { n ->
            cm.getNetworkCapabilities(n)?.let { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true
        }
        return nets.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true } ?: nets.firstOrNull()
    }

    /** IPPROTO_IP = 0، IP_TTL = 2 (ثوابت لينكس) */
    private fun setTtl(s: Socket, ttl: Int) {
        ParcelFileDescriptor.fromSocket(s).use { Os.setsockoptInt(it.fileDescriptor, 0, 2, ttl) }
    }

    private fun connect(net: Network?, ip: String, port: Int, timeout: Int): Socket? {
        val s = net?.socketFactory?.createSocket() ?: Socket()
        return try { s.tcpNoDelay = true; s.connect(InetSocketAddress(ip, port), timeout); s }
        catch (_: Exception) { runCatching { s.close() }; null }
    }

    /** اتصال كامل، وبعدين TTL (لو محدد)، وبعدين ClientHello، ونستنى أول رد */
    private fun probe(net: Network?, ip: String, sni: String, ttl: Int?, timeoutMs: Int = 2500): Reply {
        val s = connect(net, ip, 443, 4000) ?: return Reply.NOCONNECT
        return try {
            if (ttl != null) setTtl(s, ttl)
            s.soTimeout = timeoutMs
            s.getOutputStream().apply { write(CensorMath.clientHello(sni)); flush() }
            val n = s.getInputStream().read(ByteArray(64))
            if (n > 0) Reply.DATA else Reply.CLOSED
        } catch (_: SocketTimeoutException) { Reply.TIMEOUT
        } catch (e: SocketException) { if (e.message.orEmpty().contains("reset", true)) Reply.RESET else Reply.CLOSED
        } catch (_: Exception) { Reply.CLOSED
        } finally { runCatching { s.close() } }
    }

    private suspend fun sweep(net: Network?, ip: String, sni: String): Map<Int, Reply> = coroutineScope {
        (1..MAX_TTL).map { t -> async(Dispatchers.IO) { t to probe(net, ip, sni, t) } }.awaitAll().toMap()
    }

    // ───────────────────────── الفحص ─────────────────────────

    suspend fun run(ctx: Context, onStep: (String) -> Unit): Result = withContext(Dispatchers.IO) {
        val netKey = NetworkMemory.current(ctx).first
        val net = underlying(ctx)
        val v4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        val creds = CredentialsRepository(ctx).loadAll()
        val domain = creds.firstOrNull { it.domain.isNotBlank() }?.domain?.trim()?.lowercase()
        val serverIp = (creds.map { it.serverIp } + ProfileStore.get(ctx).profiles.value.flatMap { listOf(it.serverIp, it.vServer) })
            .map { it.trim().substringBefore(':') }.firstOrNull { it.matches(v4) && !AddressPool.isCloudflare(it) }

        // 1) هدف يرد على اسم عادي. 2.99.38: الأول عناوين Cloudflare اللي شغّالة فعلاً على الشبكة دي،
        //    ولو مفيش (فودافون بيقفلها بعد الاستهلاك) مواقع كبيرة باسمها هي — فاحص الأسماء بيقرا الاسم أياً كانت الوجهة.
        onStep("البحث عن عنوان يردّ…")
        val cfAddrs = (CfIps.goodNow(4) + AddressBook.hosts(ctx, 12).filter { it.matches(v4) }.take(2) +
            listOf("104.16.0.1", "104.18.0.1")).distinct()
        var target: String? = null; var benign = BENIGN; var via: String? = null; var anyTcp = false
        for (a in cfAddrs) {
            val r = probe(net, a, BENIGN, null)
            if (r != Reply.NOCONNECT) anyTcp = true
            if (r == Reply.DATA) { target = a; via = "cf"; break }
        }
        if (target == null) for (site in BIG_SITES) {
            onStep("تجربة عنوان $site…")
            val ip = runCatching { (net?.getAllByName(site) ?: java.net.InetAddress.getAllByName(site)) }.getOrNull()
                ?.firstOrNull { it is java.net.Inet4Address }?.hostAddress ?: continue
            val r = probe(net, ip, site, null)
            if (r != Reply.NOCONNECT) anyTcp = true
            if (r == Reply.DATA) { target = ip; benign = site; via = site; break }
        }
        val byIp = serverIp?.let { ip ->
            onStep("فحص عنوان خادمك المباشر (TCP)…")
            listOf(443, 22).none { p -> connect(net, ip, p, 5000)?.also { runCatching { it.close() } } != null }
        }
        val udpOk = udpRecently(ctx, netKey)
        if (target == null) {
            val r = Result(System.currentTimeMillis(), null, byIp, if (anyTcp) true else null, null, null, null, null, null, udpOk, null)
            AppLog.w(TAG, if (anyTcp) "TLS لا يمر إلى أي عنوان رغم أن TCP يصل — حجب بالبروتوكول" else "لا يصل أي عنوان (Cloudflare ولا المواقع الكبيرة) عبر TCP")
            return@withContext save(ctx, netKey, r)
        }

        // 2) بُعد الخادم (قبل أي اسم محجوب، عشان الحجب المتبقّي مايبوّظش القياس)
        onStep("قياس بُعد الخادم بالقفزات…")
        val serverHop = CensorMath.serverHop(sweep(net, target, benign))

        // 3) اسم محجوب: نطاقك الأول، وبعدين الأسماء المعروفة (القطع لازم يتكرر مرتين)
        var blocked: String? = null; var fullReply: Reply? = null
        for (n in listOfNotNull(domain) + KNOWN_BLOCKED) {
            onStep("تجربة اسم: ${if (n == domain) "نطاقك" else n}…")
            val r1 = probe(net, target, n, null)
            if (r1 == Reply.DATA || r1 == Reply.NOCONNECT) continue
            val r2 = probe(net, target, n, null)
            if (r2 == Reply.DATA || r2 == Reply.NOCONNECT) continue
            blocked = n; fullReply = r1; break
        }
        if (blocked == null) {
            val r = Result(System.currentTimeMillis(), false, byIp, false, null, null, serverHop, null, null, udpOk, via)
            return@withContext save(ctx, netKey, r)
        }

        // 4) مكان الحجب
        onStep("تحديد مكان الحجب…")
        val censorHop = CensorMath.censorHop(sweep(net, target, blocked))
        val mode = when (fullReply) { Reply.RESET -> "reset"; Reply.CLOSED -> "closed"; else -> "silent" }

        // 5) حجب متبقٍّ؟
        onStep("فحص الحجب المتبقّي…")
        val residual = probe(net, target, benign, null) != Reply.DATA

        val r = Result(System.currentTimeMillis(), true, byIp, false,
            if (blocked == domain) "نطاقك" else blocked, censorHop, serverHop, mode, residual, udpOk, via)
        save(ctx, netKey, r)
    }

    /** UDP لعنوان الخادم: Hysteria2 أو AmneziaWG اتصل على الشبكة دي في آخر 6 ساعات؟ (null = مااتجرّبوش) */
    private fun udpRecently(ctx: Context, netKey: String): Boolean? {
        val stats = NetworkMemory.stats(ctx, netKey)
        val udp = ProfileStore.get(ctx).profiles.value.filter { it.protocol.isHysteria || it.protocol.isAwg }
            .mapNotNull { stats[it.id] }.filter { it.tried }
        if (udp.isEmpty()) return null
        return udp.any { System.currentTimeMillis() - it.lastOkAt < 6 * 3600_000L }
    }

    private fun save(ctx: Context, netKey: String, r: Result): Result {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("r_$netKey", r.json().toString()).apply()
        AppLog.i(TAG, text(r).replace('\n', ' '))
        return r
    }

    // ───────────────────────── العرض ─────────────────────────

    fun text(r: Result): String = buildString {
        fun mark(b: Boolean?) = when (b) { true -> "✗ محجوب"; false -> "✓ يمرّ"; null -> "– لم يُفحص" }
        val noTarget = r.byName == null && r.byProto != true
        appendLine("بالاسم (SNI): " + (if (noTarget) "– لم يُفحص: لم يردّ أي عنوان (Cloudflare ولا المواقع الكبيرة)" else mark(r.byName)) +
            (r.blockedName?.let { " — مثال: \u2068$it\u2069" } ?: ""))
        // 2.99.38: الفحص المباشر TCP بس — وUDP من آخر اتصال Hysteria2/AmneziaWG (كان بيقول «محجوب» وHysteria2 شغّال)
        appendLine("عنوان خادمك عبر TCP: ${mark(r.byIp)}")
        appendLine("عنوان خادمك عبر UDP: " + when (r.udpOk) {
            true -> "✓ يمرّ (اتصل Hysteria2 أو AmneziaWG مؤخراً)"
            false -> "✗ لم يتصل Hysteria2 ولا AmneziaWG في آخر 6 ساعات"
            null -> "– لم يُجرَّب على هذه الشبكة"
        })
        appendLine("بالبروتوكول (TLS): ${mark(r.byProto)}")
        r.via?.takeIf { it != "cf" }?.let { appendLine("فُحص الاسم على عنوان \u2068$it\u2069 (عناوين Cloudflare مغلقة الآن)") }
        r.serverHop?.let { appendLine("بُعد الخادم: \u2066$it\u2069 قفزة") }
        if (r.byName == true) {
            appendLine(when (r.mode) {
                "reset" -> "طريقة القطع: حقن RST (جهاز الحجب يقطع الاتصال فوراً)"
                "closed" -> "طريقة القطع: إغلاق الاتصال"
                else -> "طريقة القطع: إسقاط صامت (الرسائل تختفي)"
            })
            append("مكان الحجب: ")
            appendLine(r.censorHop?.let { CensorMath.where(it, r.serverHop) }
                ?: if (r.mode == "silent") "لا يمكن تحديده — الإسقاط الصامت لا يترك أثراً بالقفزات" else "لم يتحدد (القطع غير ثابت)")
            if (r.residual == true) appendLine("⚠ حجب متبقٍّ: بعد اسم محجوب يُقطع العنوان كله لفترة — مستكشف المسارات يبدّل العناوين بعد كل فشل")
        }
        append("الخلاصة: ")
        append(when {
            r.byProto == true -> "TLS نفسه محجوب — مستكشف المسارات يقدّم تقنيات الاسم، وطرق UDP (Hysteria2 وAmneziaWG) أنسب."
            r.byName == true -> "مستكشف المسارات يقدّم تقنيات الاسم: تقسيم ClientHello بأشكال مختلفة وحروف مختلطة و\u2068ECH\u2069."
            r.byIp == true && r.udpOk == true -> "طرق TCP المباشرة (Reality) لن تعمل الآن، أما Hysteria2 وAmneziaWG فتعمل — هي الأنسب."
            r.byIp == true && r.udpOk == false -> "العنوان مغلق على TCP وUDP — طرق Cloudflare هي الباقية."
            r.byIp == true -> "طرق TCP المباشرة (Reality) لن تعمل الآن — جرّب UDP وCloudflare."
            else -> "لا حجب بالاسم على هذه الشبكة."
        })
    }
}
