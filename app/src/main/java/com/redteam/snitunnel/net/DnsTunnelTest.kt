package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerProfile
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 2.99.44 (problems.md #94) — slipstream المرحلة 1: «اختبار نفق DNS».
 *
 * libslipstream.so (عميل slipstream: QUIC جوه استعلامات DNS) بيشتغل كعملية فرعية ويفتح منفذ TCP محلي،
 * والخادم (server/slipstream-setup.sh) بيوصّل النفق على SSH بتاعه (127.0.0.1:22). فالاختبار:
 *   1) وصول: هل الاتصال اكتمل (Connection ready) وهل SSH دخل بالبيانات المحفوظة — وكام ثانية أخد.
 *   2) سرعة: تنزيل ورفع بايتات عشوائية من الخادم نفسه جوه SSH (مفيش أي موقع برّه في القياس).
 *   3) استهلاك: كل استعلامات DNS بتعدّي على [Relay] محلي بيعدّ البايتات على السلك (+28 بايت IP/UDP لكل حزمة)،
 *      فبنعرف الباقة بتصرف كام مقابل كل ميغابايت بيانات فعلية.
 * لكل «طريق DNS»: DNS مزوّد الشبكة (فودافون مثلاً)، وGoogle، وCloudflare، ومباشر لعنوان الخادم على 53.
 * مش في الصيّاد ولا في التبديل التلقائي — قرار علي بعد ما يشوف الأرقام (المرحلة 2).
 */
object DnsTunnelTest {
    private const val TAG = "DnsTun"
    const val BIN = "libslipstream.so"
    const val DEFAULT_DOMAIN = "t.snitunnel.site"
    private const val PREFS = "dns_tunnel"

    /** حجم القياس لكل طريق: 256 كيلو تنزيل + 64 كيلو رفع (بيانات فعلية) */
    const val DOWN = 256 * 1024
    const val UP = 64 * 1024

    /** [small] = 2.99.46: نطاق «الردود الصغيرة» (خادم slipstream-small: كل رد ≤ 512 بايت تقريباً) */
    data class Resolver(val key: String, val label: String, val addr: String, val port: Int = 53, val small: Boolean = false)

    data class Result(
        val resolver: Resolver,
        val ok: Boolean,
        /** من تشغيل العميل لحد «Connection ready» */
        val readyMs: Long? = null,
        /** من تشغيل العميل لحد ما SSH دخل */
        val sshMs: Long? = null,
        val downKbps: Double? = null,
        val upKbps: Double? = null,
        /** بايتات على السلك (طالع + نازل) واستعلامات */
        val wireBytes: Long = 0,
        val queries: Long = 0,
        val answers: Long = 0,
        /** البيانات الفعلية اللي اتنقلت فعلاً في القياس */
        val payloadBytes: Long = 0,
        val note: String = "",
        /** 2.99.45: الفحص العادي قبل النفق — زمن الرد بالمللي ثانية (null = مفيش رد) */
        val plainMs: Long? = null,
        val plainRcode: String? = null,
        /** 2.99.45: كام طريق مع بعض (1 = طريق واحد) */
        val paths: Int = 1
    ) {
        /** كل 1 ميغابايت بيانات بيصرف كام من الباقة */
        val overhead: Double? get() = if (payloadBytes > 0) wireBytes.toDouble() / payloadBytes else null
    }

    fun domain(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("domain", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_DOMAIN

    /** 2.99.46: نطاق «الردود الصغيرة» = نفس النطاق بأول جزء s (t.snitunnel.site ← s.snitunnel.site) */
    fun smallDomain(ctx: Context): String = "s." + domain(ctx).substringAfter('.')

    fun setDomain(ctx: Context, d: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("domain", d.trim().trimEnd('.')).apply()

    fun engineMissing(ctx: Context) = !File(ctx.applicationInfo.nativeLibraryDir, BIN).exists()

    /** طرق DNS المتاحة على الشبكة دي */
    fun resolvers(ctx: Context): List<Resolver> = buildList {
        val carrier = carrierDns(ctx)
        carrier?.let { add(Resolver("carrier", "DNS مزوّد الشبكة", it)) }
        // 2.99.46: نفس الطريق بردود صغيرة — هل DNS فودافون بيرمي الردود الكبيرة؟
        carrier?.let { add(Resolver("carrier_s", "DNS مزوّد الشبكة · ردود صغيرة", it, small = true)) }
        add(Resolver("google_s", "Google · ردود صغيرة", "8.8.8.8", small = true))
        add(Resolver("google", "Google", "8.8.8.8"))
        add(Resolver("google2", "Google الثاني", "8.8.4.4"))
        add(Resolver("cloudflare", "Cloudflare", "1.1.1.1"))
        add(Resolver("quad9", "Quad9", "9.9.9.9"))
        add(Resolver("opendns", "OpenDNS", "208.67.222.222"))
        add(Resolver("adguard", "AdGuard", "94.140.14.14"))
        ServerShell.serverIp(ctx)?.let { add(Resolver("direct", "مباشر إلى الخادم", it)) }
    }

    /** DNS الشبكة الحقيقية (مش الـ VPN): أول IPv4 من الشبكة الخلوية أو الواي فاي */
    private fun carrierDns(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val nets = cm.allNetworks.mapNotNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) null
            else n to caps
        }.sortedBy { (_, c) -> if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 0 else 1 }
        // الشبكة اللي الهاتف شغّال عليها فعلاً الأول (واي فاي لو متصل، وإلا البيانات)
        for ((n, _) in nets) {
            val dns = cm.getLinkProperties(n)?.dnsServers.orEmpty()
            dns.firstOrNull { it is Inet4Address }?.hostAddress?.let { return it }
        }
        return null
    }

    /** طريقة SSH وبياناتها — نفس اللي لوحة الخادم والصيّاد بيستخدموه */
    private fun sshLogin(ctx: Context): Triple<ServerProfile, Pair<String, String>, java.security.KeyPair?>? {
        val key = PanelKey.get(ctx)
        val list = ProfileStore.get(ctx).profiles.value.filter { it.protocol.sshMode != null && !it.protocol.isDnstt }
            .sortedBy { if (it.hostKeyFingerprint.isNotBlank()) 0 else 1 }
        for (p in list) {
            val login = AwgFetch.savedLogin(ctx, p.id)
            if (login.second.isNotBlank() || key != null) return Triple(p, login, key)
        }
        return null
    }

    /**
     * «عدّاد» UDP محلي: العميل بيبعت له، وهو بيبعت للـ resolver الحقيقي ويرجّع الردود — وبيعدّ.
     * التطبيق مستثنى من الـ VPN فالحزم بتطلع من الشبكة العادية حتى لو النفق شغّال.
     */
    private class Relay(target: InetSocketAddress) : AutoCloseable {
        val local = DatagramSocket(InetSocketAddress("127.0.0.1", 0))
        private val up = DatagramSocket().apply { connect(target) }
        val upBytes = AtomicLong(); val downBytes = AtomicLong(); val queries = AtomicLong(); val answers = AtomicLong()
        @Volatile private var peer: InetSocketAddress? = null
        @Volatile private var closed = false
        val port get() = local.localPort

        init {
            thread("dnstun-up") {
                val buf = ByteArray(65535)
                while (!closed) {
                    val pk = DatagramPacket(buf, buf.size)
                    try { local.receive(pk) } catch (_: Exception) { break }
                    peer = InetSocketAddress(pk.address, pk.port)
                    upBytes.addAndGet(pk.length + 28L); queries.incrementAndGet()
                    try { up.send(DatagramPacket(pk.data, pk.offset, pk.length)) } catch (_: Exception) {}
                }
            }
            thread("dnstun-down") {
                val buf = ByteArray(65535)
                while (!closed) {
                    val pk = DatagramPacket(buf, buf.size)
                    try { up.receive(pk) } catch (_: Exception) { break }
                    downBytes.addAndGet(pk.length + 28L); answers.incrementAndGet()
                    val to = peer ?: continue
                    try { local.send(DatagramPacket(pk.data, pk.offset, pk.length, to)) } catch (_: Exception) {}
                }
            }
        }

        private fun thread(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true; start() }

        override fun close() { closed = true; runCatching { local.close() }; runCatching { up.close() } }
    }

    /**
     * 2.99.45: فحص عادي قبل النفق — استعلام A واحد (www.google.com للـ resolvers، واسم عشوائي تحت النطاق لما يكون
     * الطريق مباشر للخادم لأنه مش resolver). بيفرّق بين «الطريق كله مقفول» و«الأنفاق بس اللي بتترمي».
     */
    fun plainProbe(addr: String, name: String, timeoutMs: Int = 3000): Pair<Long?, String?> = try {
        val id = java.util.Random().nextInt(65536)
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        name.trimEnd('.').split('.').forEach { l -> out.write(l.length); out.write(l.toByteArray()) }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        val q = out.toByteArray()
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress(InetAddress.getByName(addr), 53))
            val t = System.currentTimeMillis()
            s.send(DatagramPacket(q, q.size))
            val buf = ByteArray(1500); val pk = DatagramPacket(buf, buf.size)
            var got: Pair<Long?, String?> = null to null
            while (System.currentTimeMillis() - t < timeoutMs) {
                s.receive(pk)
                if (pk.length >= 4 && (buf[0].toInt() and 255) == (id shr 8) && (buf[1].toInt() and 255) == (id and 255)) {
                    val rc = buf[3].toInt() and 15
                    got = (System.currentTimeMillis() - t) to when (rc) { 0 -> "NOERROR"; 2 -> "SERVFAIL"; 3 -> "NXDOMAIN"; 5 -> "REFUSED"; else -> "rcode=$rc" }
                    break
                }
            }
            got
        }
    } catch (_: Exception) { null to null }

    /** 2.99.45: كل الطرق اللي نجحت مع بعض (QUIC متعدد المسارات — كل resolver مسار) */
    fun combo(rs: List<Resolver>) = Resolver("combo", "الطرق الناجحة معاً (${rs.joinToString(" + ") { it.label }})", rs.joinToString(",") { it.addr })

    /** بيشتغل على thread خلفي. [timeoutSec] للطريق الواحد كله. */
    fun run(ctx: Context, r: Resolver, timeoutSec: Long = 90): Result {
        val plain = plainProbe(r.addr, if (r.key == "direct") "p${System.nanoTime() % 1000000}.${domain(ctx)}" else "www.google.com")
        if (plain.first == null)
            return Result(r, false, plainMs = null,
                note = if (r.key == "direct") "لا رد من الخادم على المنفذ \u206653\u2069 حتى على استعلام عادي — الحزم تُرمى في الطريق"
                       else "الطريق نفسه محجوب — حتى الاستعلام العادي (www.google.com) بلا رد، فلم يُجرَّب النفق")
        return runPaths(ctx, r, listOf(r), timeoutSec).copy(plainMs = plain.first, plainRcode = plain.second)
    }

    /** 2.99.45: أكتر من طريق مع بعض في نفس النفق */
    fun runCombo(ctx: Context, rs: List<Resolver>, timeoutSec: Long = 90): Result = runPaths(ctx, combo(rs), rs, timeoutSec)

    private fun runPaths(ctx: Context, r: Resolver, paths: List<Resolver>, timeoutSec: Long): Result {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, BIN)
        if (!bin.exists()) return Result(r, false, note = "مكوّن نفق DNS غير موجود في هذه النسخة — حدّث التطبيق")
        val login = sshLogin(ctx)
            ?: return Result(r, false, note = "لا توجد طريقة SSH ببيانات دخول محفوظة — افتح «لوحة الخادم» وسجّل الدخول مرة")
        val (ssh, cred, key) = login
        val dom = if (paths.first().small) smallDomain(ctx) else domain(ctx)
        val targets = try { paths.map { InetSocketAddress(InetAddress.getByName(it.addr), it.port) } }
            catch (e: Exception) { return Result(r, false, note = "عنوان غير صالح") }

        val relays = mutableListOf<Relay>()
        try { targets.forEach { relays += Relay(it) } } catch (e: Exception) {
            relays.forEach { it.close() }
            return Result(r, false, note = "تعذّر فتح منفذ محلي: ${e.message}")
        }
        fun queries() = relays.sumOf { it.queries.get() }
        fun answers() = relays.sumOf { it.answers.get() }
        val tcpPort = java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val t0 = System.currentTimeMillis()
        val readyAt = AtomicLong(0)
        val lastLines = ArrayDeque<String>()
        var proc: Process? = null
        var sh: ServerShell? = null
        // حارس الوقت: لو الطريق علّق، بنقفل العملية فأي قراءة واقفة في SSH بتفك
        val guard = Thread {
            try { Thread.sleep(timeoutSec * 1000) } catch (_: InterruptedException) { return@Thread }
            runCatching { proc?.destroyForcibly() }; runCatching { sh?.close() }
        }.apply { isDaemon = true }
        fun counted(base: Result) = base.copy(
            wireBytes = relays.sumOf { it.upBytes.get() + it.downBytes.get() },
            queries = queries(), answers = answers(), paths = paths.size,
            readyMs = readyAt.get().takeIf { it > 0 }?.minus(t0))
        try {
            val args = mutableListOf(bin.absolutePath, "--domain", dom)
            relays.forEach { args += listOf("--resolver", "127.0.0.1:${it.port}") }
            args += listOf("--tcp-listen-host", "127.0.0.1", "--tcp-listen-port", tcpPort.toString())
            val pb = ProcessBuilder(args)
                .redirectErrorStream(true).directory(ctx.cacheDir)
            pb.environment()["RUST_LOG"] = "info"
            val p = pb.start(); proc = p
            guard.start()
            val listening = java.util.concurrent.CountDownLatch(1)
            Thread({
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(lastLines) { lastLines.addLast(line.take(200)); while (lastLines.size > 6) lastLines.removeFirst() }
                        if ("Listening on TCP port" in line) listening.countDown()
                        if ("Connection ready" in line && readyAt.get() == 0L) readyAt.set(System.currentTimeMillis())
                    }
                } catch (_: Exception) {}
                listening.countDown()
            }, "dnstun-log").apply { isDaemon = true; start() }
            if (!listening.await(15, TimeUnit.SECONDS) || !p.isAlive) {
                val tail = synchronized(lastLines) { lastLines.joinToString(" | ") }
                return counted(Result(r, false, note = "المحرّك لم يبدأ: ${tail.ifBlank { "بلا رسالة" }}"))
            }
            // SSH بيستنى لحد ما QUIC يكمّل (العميل بيقبل TCP ويخلّيه مستني)
            val shell = ServerShell(ssh, cred.first, cred.second, key, direct = "127.0.0.1" to tcpPort); sh = shell
            try { shell.connect() } catch (e: Exception) {
                val why = if (answers() == 0L) (if (paths.size == 1 && paths[0].key != "direct")
                        "الاستعلام العادي يمر، لكن استعلامات النفق بلا رد (${queries()} استعلام) — هذا الطريق يرمي استعلامات الأنفاق"
                        else "لم يصل أي رد DNS (${queries()} استعلام بلا رد) — الطريق محجوب أو الخادم لا يرد على $dom")
                    else if (readyAt.get() == 0L) "وصلت ردود DNS لكن اتصال QUIC لم يكتمل — غالباً الردود تُقطع أو تُعدَّل"
                    else ServerShell.explain(e, cred.first, key != null)
                return counted(Result(r, false, note = why))
            }
            val sshMs = System.currentTimeMillis() - t0
            if (shell.restricted) return counted(Result(r, true, sshMs = sshMs,
                note = "يصل، لكن الحساب لا يملك صلاحية تنفيذ الأوامر فلم تُقَس السرعة — استخدم root"))
            val left = (timeoutSec - (System.currentTimeMillis() - t0) / 1000).coerceAtLeast(10)
            val (dMs, uMs) = try { shell.throughput(DOWN, UP, left) } catch (e: Exception) { null to null }
            fun kbps(bytes: Int, ms: Long?) = ms?.takeIf { it > 0 }?.let { bytes * 8.0 / it }   // بت/مللي ث = كيلوبت/ث
            val payload = (if (dMs != null) DOWN else 0) + (if (uMs != null) UP else 0)
            return counted(Result(r, true, sshMs = sshMs, downKbps = kbps(DOWN, dMs), upKbps = kbps(UP, uMs),
                payloadBytes = payload.toLong(),
                note = when {
                    dMs == null && uMs == null -> "يصل، لكن القياس لم يكتمل في الوقت — الطريق بطيء جداً"
                    dMs == null -> "التنزيل لم يكتمل في الوقت"
                    uMs == null -> "الرفع لم يكتمل في الوقت"
                    else -> ""
                }))
        } catch (e: Exception) {
            return counted(Result(r, false, note = e.message ?: e.javaClass.simpleName))
        } finally {
            guard.interrupt()
            runCatching { sh?.close() }
            proc?.let { runCatching { it.destroy() }; if (runCatching { !it.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(true)) runCatching { it.destroyForcibly() } }
            relays.forEach { it.close() }
        }
    }

    /** سطر للسجل والتقرير (من غير أي عنوان) */
    fun line(x: Result): String {
        fun f(d: Double) = String.format(java.util.Locale.US, "%.0f", d)
        val traffic = "${x.queries} استعلام/${x.answers} رد · ${String.format(java.util.Locale.US, "%.0f", x.wireBytes / 1024.0)} كيلوبايت على الشبكة"
        val plain = when {
            x.resolver.key == "combo" -> ""
            x.plainMs != null -> " · الاستعلام العادي ${x.plainMs}ms ${x.plainRcode.orEmpty()}"
            else -> ""
        }
        return "${x.resolver.label}$plain: " + if (x.ok) buildString {
            append("✓ يصل في ${(x.sshMs ?: 0) / 1000.0}ث")
            x.downKbps?.let { append(" · تنزيل ${f(it)} كيلوبت/ث") }
            x.upKbps?.let { append(" · رفع ${f(it)} كيلوبت/ث") }
            x.overhead?.let { append(" · كل 1 ميغابايت يستهلك ${String.format(java.util.Locale.US, "%.1f", it)} ميغابايت") }
            append(" · $traffic")
            if (x.note.isNotBlank()) append(" · ${x.note}")
        } else "✗ ${x.note} · $traffic"
    }

    fun save(ctx: Context, net: String, results: List<Result>) {
        val txt = "${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())} · $net\n" +
            results.joinToString("\n") { line(it) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("last", txt).apply()
        results.forEach { AppLog.i(TAG, "$net · ${line(it)}") }
    }

    /** آخر نتيجة (للتقرير الشامل) */
    fun last(ctx: Context): String? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", null)
}
