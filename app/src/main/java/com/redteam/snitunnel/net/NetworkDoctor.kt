package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * طبيب الشبكة: بيفحص الشبكة الحقيقية (تحت الـ VPN) ويقول إيه المقفول فيها بالظبط،
 * وبيطلع توصيات عملية: أنهي بروتوكول هيشتغل وأنهي لأ.
 */
object NetworkDoctor {
    private const val TAG = "Doctor"

    enum class State { RUNNING, OK, WARN, FAIL, SKIP }

    data class Check(val id: String, val title: String, val state: State, val detail: String, val ms: Long = 0)

    data class Report(val checks: List<Check>, val verdicts: List<String>, val mtu: Int?)

    private class Env(
        val net: Network?, val domain: String, val serverIp: String?,
        val vpnOn: Boolean,
        /** عناوين Cloudflare للاختبار: أحسن عناوين الدفتر للشبكة دي + عناوين احتياطية */
        val cfAddrs: List<String> = listOf("104.16.0.1")
    ) {
        /** أول عنوان Cloudflare نجح (بيتسجّل من فحص 443/80 وبيستخدمه فحص الـ SNI) */
        @Volatile var cfWorking: String? = null
        fun tcp(host: InetAddress, port: Int, timeout: Int = 5000): Socket {
            val s = net?.socketFactory?.createSocket() ?: Socket()
            s.connect(InetSocketAddress(host, port), timeout)
            return s
        }
        fun resolve(name: String): List<InetAddress> = (net?.getAllByName(name) ?: InetAddress.getAllByName(name)).toList()
    }

    /** الشبكة الحقيقية: واي فاي أولاً، وإلا الداتا */
    private fun underlying(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val nets = cm.allNetworks.filter { n ->
            cm.getNetworkCapabilities(n)?.let { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } == true
        }
        return nets.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true } ?: nets.firstOrNull()
    }

    /** دومين السيرفر وIP بتاعه المباشر من Server Profiles والسيرفرات المحفوظة */
    private fun targets(ctx: Context): Pair<String, String?> {
        val creds = CredentialsRepository(ctx).loadAll()
        val domain = creds.firstOrNull { it.domain.isNotBlank() }?.domain?.trim() ?: "snitunnel.site"
        val v4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        val candidates = creds.map { it.serverIp } + ProfileStore.get(ctx).profiles.value.flatMap { listOf(it.serverIp, it.vServer, it.plHost) }
        val ip = candidates.map { it.trim().substringBefore(':') }
            .firstOrNull { it.matches(v4) && !AddressPool.isCloudflare(it) }
        return domain to ip
    }

    /** سبب الفشل باختصار: النت نفسه، ولا IP السيرفر، ولا الطريقة */
    enum class Cause { NO_INTERNET, SERVER_IP_BLOCKED, METHOD_BLOCKED, UNKNOWN }
    data class Verdict(val cause: Cause, val title: String, val advice: String, val lines: List<String>)

    /**
     * فحص سريع (~10 ثواني) بيجاوب: «السيرفر محجوب ولا الطريقة؟»
     * النت العام (1.1.1.1 و8.8.8.8 على 443) + Cloudflare TLS + IP السيرفر المباشر (443/22/80) + UDP (لـ Hysteria2).
     */
    suspend fun quickVerdict(ctx: Context, udpMethod: Boolean): Verdict = withContext(Dispatchers.IO) {
        val env = makeEnv(ctx)
        var inet = false
        var cfR: Pair<State, String> = State.FAIL to ""
        var dirR: Pair<State, String> = State.SKIP to ""
        var quicR: Pair<State, String> = State.SKIP to ""
        coroutineScope {
            val a = async { listOf("1.1.1.1", "8.8.8.8").any { h -> runCatching { env.tcp(InetAddress.getByName(h), 443, 5000).close() }.isSuccess } }
            val b = async { runCatching { cfTls(env) }.getOrElse { State.FAIL to (it.message ?: "") } }
            val c = async { runCatching { directCheck(env) }.getOrElse { State.FAIL to (it.message ?: "") } }
            val d = async { if (udpMethod) runCatching { quicCheck(env) }.getOrElse { State.WARN to "" } else State.SKIP to "" }
            inet = a.await(); cfR = b.await(); dirR = c.await(); quicR = d.await()
        }
        val lines = listOf(
            (if (inet) "✓" else "✗") + " النت العام",
            (if (cfR.first != State.FAIL) "✓" else "✗") + " Cloudflare (TLS 443)",
            when (dirR.first) { State.OK -> "✓ IP السيرفر واصل"; State.WARN -> "◐ IP السيرفر واصل على بعض البورتات"; State.SKIP -> "– IP السيرفر مش متسجّل"; else -> "✗ IP السيرفر مش واصل" }
        ) + if (udpMethod) listOf(if (quicR.first == State.OK) "✓ UDP/QUIC بيعدّي" else "✗ UDP/QUIC مقيّد") else emptyList()
        val v = when {
            !inet && cfR.first == State.FAIL -> Verdict(Cause.NO_INTERNET, "النت نفسه مش شغّال",
                "المشكلة مش في التطبيق ولا السيرفر: جرّب تفتح أي موقع، أو اقلب بين الواي فاي والداتا.", lines)
            dirR.first == State.FAIL && cfR.first != State.FAIL -> Verdict(Cause.SERVER_IP_BLOCKED, "IP السيرفر محجوب على الشبكة دي",
                "أي طريقة بتكلّم السيرفر مباشرة (Hysteria2 وAmneziaWG وSSH) مش هتشتغل هنا. استخدم طرق VLESS اللي بتعدّي من Cloudflare، أو غيّر IP السيرفر.", lines)
            dirR.first == State.OK || dirR.first == State.WARN -> Verdict(Cause.METHOD_BLOCKED, "السيرفر واصل — الطريقة هي اللي مقفولة",
                if (udpMethod && quicR.first != State.OK) "الشبكة مقيّدة UDP، فـ Hysteria2 وAmneziaWG غالباً هيتقفلوا. جرّب طريقة TCP (VLESS أو Trojan) أو دوس «ابحث عن طريق يشتغل»."
                else "دوس «ابحث عن طريق يشتغل» والصيّاد هيجرّب طرق وعناوين وبورتات تانية.", lines)
            else -> Verdict(Cause.UNKNOWN, "مش واضح السبب",
                "شغّل Network Doctor من Tools للفحص الكامل، أو ابعت «تقرير شامل».", lines)
        }
        AppLog.i(TAG, "سبب الفشل: ${v.cause} · ${lines.joinToString(" · ")}")
        v
    }

    /**
     * للصيّاد (2.70): فحوصات طبيب الشبكة اللي بتأثر على اختيار الطرق — DNS وCloudflare TLS وفلتر الأسماء
     * وIP السيرفر المباشر وUDP وQUIC. بياخد ثواني وكام كيلو. الناتج: اسم الفحص ← الحالة.
     */
    suspend fun forHunter(ctx: Context): Map<String, State> = withContext(Dispatchers.IO) {
        val env = makeEnv(ctx)
        fun one(f: () -> Pair<State, String>): State = try { f().first } catch (_: Exception) { State.FAIL }
        coroutineScope {
            val list = listOf(
                "dns" to async { one { dnsCheck(env) } },
                "cf443" to async { one { cfTls(env) } },
                "sni" to async { one { sniCheck(env) } },
                "direct" to async { one { directCheck(env) } },
                "udp" to async { one { udpCheck(env) } },
                "quic" to async { one { quicCheck(env) } }
            )
            list.associate { (k, v) -> k to v.await() }
        }
    }

    private fun makeEnv(ctx: Context): Env {
        val (domain, ip) = targets(ctx)
        val book = AddressBook.hosts(ctx, 12)
        val names = (ProfileStore.get(ctx).profiles.value.flatMap { listOf(it.vServer, it.plHost, it.serverIp) } + book)
            .map { it.trim().substringBefore(':').lowercase() }
            .filter { it.contains('.') && AddressPool.v4(it) == null && !it.startsWith("[") && it != "auto" }
            .distinct().take(4)
        val cfAddrs = (book.filter { AddressPool.v4(it) != null }.take(3) + names +
            listOf("104.16.0.1", "104.18.0.1", "172.67.0.1")).distinct()
        return Env(underlying(ctx), domain, ip,
            com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTED, cfAddrs)
    }

    suspend fun run(ctx: Context, onUpdate: (Check) -> Unit): Report = withContext(Dispatchers.IO) {
        val (domain, ip) = targets(ctx)
        // عناوين IP + أسماء مواقع: فودافون ممكن يقفل عناوين IP معيّنة ويسيب أسماء مواقع شغّالة (nagwa/payfort/speedtest…)
        val book = AddressBook.hosts(ctx, 12)
        val names = (ProfileStore.get(ctx).profiles.value.flatMap { listOf(it.vServer, it.plHost, it.serverIp) } + book)
            .map { it.trim().substringBefore(':').lowercase() }
            .filter { it.contains('.') && AddressPool.v4(it) == null && !it.startsWith("[") && it != "auto" }
            .distinct().take(4)
        val cfAddrs = (book.filter { AddressPool.v4(it) != null }.take(3) + names +
            listOf("104.16.0.1", "104.18.0.1", "172.67.0.1")).distinct()
        val env = Env(underlying(ctx), domain, ip,
            com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTED, cfAddrs)
        AppLog.i(TAG, "فحص الشبكة: domain=$domain serverIp=${ip ?: "-"} vpn=${env.vpnOn}")

        suspend fun step(id: String, title: String, f: () -> Pair<State, String>): Check {
            onUpdate(Check(id, title, State.RUNNING, "…"))
            val t0 = System.nanoTime()
            val (st, d) = try { f() } catch (e: Exception) { State.FAIL to (e.message ?: e.javaClass.simpleName) }
            val c = Check(id, title, st, d, (System.nanoTime() - t0) / 1_000_000)
            onUpdate(c)
            return c
        }

        val checks = coroutineScope {
            listOf(
                async { step("dns", "DNS") { dnsCheck(env) } },
                async { step("cf443", "Cloudflare 443 (TLS)") { cfTls(env) } },
                async { step("cf80", "Cloudflare 80 (HTTP)") { cfHttp(env) } },
                async { step("sni", "SNI filtering") { sniCheck(env) } },
                async { step("direct", "Server IP (direct)") { directCheck(env) } },
                async { step("udp", "UDP (DNS :53)") { udpCheck(env) } },
                async { step("quic", "QUIC (UDP 443)") { quicCheck(env) } },
                async { step("ipv6", "IPv6") { ipv6Check(ctx, env) } },
                async { step("icmp", "Ping (ICMP)") { icmpCheck(env) } },
                async { step("dnsleak", "DNS leak") { dnsLeakCheck(ctx, env) } }
            ).awaitAll()
        }.toMutableList()
        var mtu: Int? = null
        checks += step("mtu", "Path MTU") {
            if (env.vpnOn) State.SKIP to "افصل الـ VPN أولاً ثم أعد الفحص — قياس MTU يحتاج الشبكة مباشرة."
            else {
                val m = pathMtu()
                mtu = m
                if (m == null) State.SKIP to "أمر ping غير متاح على هذا الجهاز."
                else if (m >= 1500) State.OK to "MTU = $m (الحد الطبيعي)."
                else State.WARN to "MTU = $m — أقل من 1500، يُفضّل ضبط MTU النفق."
            }
        }
        Report(checks, verdicts(checks, env), mtu)
    }

    // ───────────────────────── الفحوصات ─────────────────────────

    private fun dohA(env: Env, name: String): List<String> {
        val url = java.net.URL("https://1.1.1.1/dns-query?name=$name&type=A")
        val c = (env.net?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection
        c.connectTimeout = 5000; c.readTimeout = 5000
        c.setRequestProperty("accept", "application/dns-json")
        val body = c.inputStream.bufferedReader().readText()
        val ans = JSONObject(body).optJSONArray("Answer") ?: return emptyList()
        return (0 until ans.length()).map { ans.getJSONObject(it) }.filter { it.optInt("type") == 1 }.map { it.getString("data") }
    }

    private fun bogon(a: InetAddress): Boolean = a.isLoopbackAddress || a.isSiteLocalAddress || a.isAnyLocalAddress || a.isLinkLocalAddress

    private fun dnsCheck(env: Env): Pair<State, String> {
        val names = listOf(env.domain, "www.google.com", "telegram.org")
        val issues = mutableListOf<String>()
        var dohOk = 0
        for (n in names) {
            val sys = try { env.resolve(n).filterIsInstance<Inet4Address>() } catch (_: Exception) { emptyList() }
            val doh = try { dohA(env, n).also { dohOk++ } } catch (_: Exception) { null }
            when {
                sys.isEmpty() && !doh.isNullOrEmpty() -> issues += "$n: DNS الشبكة لا يحلّه بينما DoH يحلّه"
                sys.any { bogon(it) } -> issues += "$n: DNS الشبكة يعيد عنواناً محلياً (${sys.first().hostAddress})"
            }
        }
        return when {
            issues.isNotEmpty() -> State.FAIL to "DNS الشبكة متلاعَب به: " + issues.joinToString("؛ ")
            dohOk == 0 -> State.WARN to "DNS الشبكة يعمل، لكن DNS-over-HTTPS (1.1.1.1) محجوب."
            else -> State.OK to "DNS الشبكة سليم ومطابق لـ DoH."
        }
    }

    /**
     * تسريب الـ DNS: بيقرا إعدادات شبكة الـ VPN نفسها (التطبيق مستثنى من النفق، فاختبار حي من جوّاه مش هيوري اللي التطبيقات التانية بتعمله).
     * - الـ VPN لازم يحدّد DNS، وإلا الطلبات تطلع على DNS فودافون مباشرة
     * - لو الشبكة فيها IPv6 والنفق مابيغطيهوش، طلبات IPv6 ممكن تخرج برّه
     */
    private fun dnsLeakCheck(ctx: Context, env: Env): Pair<State, String> {
        if (!env.vpnOn) return State.SKIP to "اتصل الأول، وبعدين اعمل الفحص ده عشان يتأكد إن DNS ماشي جوه النفق."
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val vpn = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
            ?: return State.SKIP to "مش لاقي شبكة الـ VPN."
        val lp = cm.getLinkProperties(vpn) ?: return State.SKIP to "مش قادر أقرا إعدادات الـ VPN."
        val dns = lp.dnsServers.map { it.hostAddress.orEmpty() }
        if (dns.isEmpty()) return State.FAIL to "الـ VPN مش محدّد DNS — طلبات أسماء المواقع بتطلع برّه النفق على DNS الشبكة."
        val under = env.net?.let { cm.getLinkProperties(it) }
        val netHasV6 = under?.linkAddresses?.any { it.address is java.net.Inet6Address && !it.address.isLinkLocalAddress } == true
        val vpnHasV6 = lp.routes.any { it.destination.address is java.net.Inet6Address && it.destination.prefixLength == 0 } ||
            lp.linkAddresses.any { it.address is java.net.Inet6Address }
        val notes = mutableListOf<String>()
        if (android.os.Build.VERSION.SDK_INT >= 28 && under?.isPrivateDnsActive == true)
            notes += "Private DNS شغّال (${under.privateDnsServerName ?: "تلقائي"}) — طلباته بتعدّي جوه النفق برضه."
        return when {
            netHasV6 && !vpnHasV6 -> State.WARN to "DNS جوه النفق (${dns.joinToString()}), بس الشبكة فيها IPv6 والنفق مابيغطيهوش — طلبات IPv6 ممكن تخرج برّه. " + notes.joinToString(" ")
            else -> State.OK to "مفيش تسريب: كل طلبات DNS ماشية جوه النفق (${dns.joinToString()}). " + notes.joinToString(" ")
        }
    }

    private val CF_PROBE = "104.16.0.1"

    /** عنوان IP بيتجرّب بـ SNI محايد، واسم موقع بـ SNI دومينك (زي ما النفق بيعمل فعلاً) */
    private fun sniFor(env: Env, a: String) = if (AddressPool.v4(a) != null) "www.cloudflare.com" else env.domain

    private fun tls(env: Env, ip: String, sni: String): SSLSocket {
        val raw = env.tcp(InetAddress.getByName(ip), 443)
        raw.soTimeout = 6000
        val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, sni, 443, true) as SSLSocket
        s.startHandshake()
        return s
    }

    /** يجرّب كل العناوين بالتوازي ويرجّع أول واحد نجح (أو null) + عدد اللي نجح */
    private fun anyAddr(env: Env, f: (String) -> Unit): Pair<String?, Int> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(env.cfAddrs.size.coerceAtMost(7))
        try {
            val futures = env.cfAddrs.map { a -> a to pool.submit<Boolean> { runCatching { f(a) }.isSuccess } }
            val ok = futures.filter { (_, fu) -> runCatching { fu.get(9, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false) }
            return ok.firstOrNull()?.first to ok.size
        } finally { pool.shutdownNow() }
    }

    private fun cfTls(env: Env): Pair<State, String> {
        val (first, n) = anyAddr(env) { a -> tls(env, a, sniFor(env, a)).close() }
        if (first != null) env.cfWorking = first
        return when {
            first == null -> State.FAIL to "TLS لـ Cloudflare مابيوصلش من ولا عنوان من ${env.cfAddrs.size} (عناوين IP وأسماء مواقع من سيرفراتك والدفتر)."
            n < env.cfAddrs.size -> State.WARN to "TLS بيوصل عبر $n من ${env.cfAddrs.size} عناوين (مثلاً $first) — في عناوين محجوبة بس Cloudflare شغّال."
            else -> State.OK to "TLS إلى Cloudflare يعمل على كل العناوين (${env.cfAddrs.size})."
        }
    }

    private fun cfHttp(env: Env): Pair<State, String> {
        val (first, n) = anyAddr(env) { a ->
            env.tcp(InetAddress.getByName(a), 80).use {
                it.soTimeout = 6000
                it.getOutputStream().write("GET /cdn-cgi/trace HTTP/1.1\r\nHost: ${env.domain}\r\nConnection: close\r\n\r\n".toByteArray())
                if (!it.getInputStream().bufferedReader().readLine().orEmpty().startsWith("HTTP/")) throw IllegalStateException("bad reply")
            }
        }
        return when {
            first == null -> State.FAIL to "HTTP على 80 مابيوصلش من ولا عنوان (${env.cfAddrs.size})."
            n < env.cfAddrs.size -> State.WARN to "HTTP على 80 بيوصل عبر $n من ${env.cfAddrs.size} عناوين (مثلاً $first)."
            else -> State.OK to "HTTP على 80 يعمل على كل العناوين."
        }
    }

    private fun sniCheck(env: Env): Pair<State, String> {
        val probe = env.cfWorking ?: env.cfAddrs.firstOrNull { a -> runCatching { tls(env, a, sniFor(env, a)).close() }.isSuccess }
        val control = probe != null
        val mine = runCatching {
            tls(env, probe ?: CF_PROBE, env.domain).use { s ->
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(env.domain, s.session))
                    throw IllegalStateException("cert")
            }
        }
        return when {
            !control -> State.SKIP to "TLS إلى Cloudflare لا يعمل أصلاً على هذه الشبكة."
            mine.isSuccess -> State.OK to "لا يوجد حجب بالـ SNI على ${env.domain}."
            mine.exceptionOrNull()?.message == "cert" -> State.WARN to "${env.domain} لا يقدّم شهادته عبر Cloudflare — تحقق من إعداد الدومين."
            else -> State.FAIL to "الاتصال بـ SNI = ${env.domain} يُقطع بينما SNI آخر يعمل — الدومين محجوب بالـ SNI."
        }
    }

    private fun directCheck(env: Env): Pair<State, String> {
        val ip = env.serverIp ?: return State.SKIP to "لم يُعثر على IP مباشر للسيرفر. أضفه في Server Profile (Server IP)."
        val ok = mutableListOf<Int>(); val bad = mutableListOf<Int>()
        for (port in listOf(443, 22, 80)) {
            if (runCatching { env.tcp(InetAddress.getByName(ip), port, 5000).close() }.isSuccess) ok += port else bad += port
        }
        return when {
            ok.isEmpty() -> State.FAIL to "IP السيرفر $ip محجوب على هذه الشبكة (443/22/80 لا تستجيب). Reality وWireGuard وSSH المباشر لن تعمل."
            bad.isEmpty() -> State.OK to "IP السيرفر $ip متاح مباشرة (443، 22، 80)."
            else -> State.WARN to "IP السيرفر $ip: يعمل على ${ok.joinToString()} — لا يستجيب على ${bad.joinToString()}."
        }
    }

    private fun dnsQuery(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0))
        name.split('.').forEach { l -> out.write(l.length); out.write(l.toByteArray()) }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        return out.toByteArray()
    }

    private fun udpRoundTrip(env: Env, host: String, port: Int, payload: ByteArray, check: (ByteArray, Int) -> Boolean): Boolean {
        DatagramSocket().use { ds ->
            env.net?.bindSocket(ds)
            ds.soTimeout = 3000
            val addr = InetAddress.getByName(host)
            repeat(2) {
                ds.send(DatagramPacket(payload, payload.size, addr, port))
                try {
                    val buf = ByteArray(1500); val p = DatagramPacket(buf, buf.size)
                    ds.receive(p)
                    if (check(buf, p.length)) return true
                } catch (_: java.net.SocketTimeoutException) {}
            }
        }
        return false
    }

    private fun udpCheck(env: Env): Pair<State, String> {
        val q = dnsQuery("www.google.com")
        val results = listOf("8.8.8.8", "1.1.1.1").associateWith { r ->
            runCatching { udpRoundTrip(env, r, 53, q) { b, n -> n > 12 && b[0] == 0x12.toByte() && b[1] == 0x34.toByte() } }.getOrDefault(false)
        }
        val ok = results.filterValues { it }.keys
        return when {
            ok.size == 2 -> State.OK to "UDP يعمل (DNS إلى 8.8.8.8 و1.1.1.1). DNSTT بوضع UDP ممكن."
            ok.isNotEmpty() -> State.WARN to "UDP يعمل مع ${ok.joinToString()} فقط."
            else -> State.FAIL to "UDP إلى خوادم DNS العامة محجوب. DNSTT بوضع UDP لن يعمل — استخدم DoH/DoT."
        }
    }

    /** حزمة QUIC بإصدار مجهول: السيرفر الحقيقي يرد بـ Version Negotiation */
    private fun quicCheck(env: Env): Pair<State, String> {
        val p = ByteArray(1200)
        p[0] = 0xC3.toByte()
        byteArrayOf(0x1a, 0x2a, 0x3a, 0x4a).copyInto(p, 1)
        p[5] = 8; for (i in 0 until 8) p[6 + i] = (0x40 + i).toByte()
        p[14] = 0
        val ok = runCatching {
            udpRoundTrip(env, "1.1.1.1", 443, p) { b, n -> n >= 7 && (b[0].toInt() and 0x80) != 0 && b[1] == 0.toByte() && b[2] == 0.toByte() && b[3] == 0.toByte() && b[4] == 0.toByte() }
        }.getOrDefault(false)
        return if (ok) State.OK to "QUIC (HTTP/3) يمر على هذه الشبكة."
        else State.WARN to "QUIC محجوب أو مقيّد — طبيعي في كثير من الشبكات، والتطبيقات تعود لـ TCP تلقائياً."
    }

    private fun ipv6Check(ctx: Context, env: Env): Pair<State, String> {
        val lp = env.net?.let { ctx.getSystemService(ConnectivityManager::class.java).getLinkProperties(it) }
        val global = lp?.linkAddresses?.any { it.address is Inet6Address && !it.address.isLinkLocalAddress && !it.address.isSiteLocalAddress } == true
        if (!global) return State.SKIP to "لا يوجد عنوان IPv6 على هذه الشبكة."
        val ok = runCatching { env.tcp(InetAddress.getByName("2606:4700:4700::1111"), 443, 5000).close() }.isSuccess
        return if (ok) State.OK to "IPv6 متاح ويعمل." else State.WARN to "يوجد عنوان IPv6 لكن الاتصال عبره لا يعمل. Block IPv6 في الإعدادات مفيد هنا."
    }

    /** أكبر حجم يعدّي من غير تقسيم (ping -M do) — بحث ثنائي */
    private fun pathMtu(): Int? {
        fun ping(size: Int): Boolean? = try {
            val p = ProcessBuilder("ping", "-c", "1", "-W", "2", "-M", "do", "-s", size.toString(), "1.1.1.1")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            val rc = p.waitFor()
            if (out.contains("invalid option", true) || out.contains("usage", true)) null else rc == 0
        } catch (_: Exception) { null }
        if (ping(1200) != true) return null
        var lo = 1200; var hi = 1472
        if (ping(hi) == true) return hi + 28
        while (hi - lo > 4) {
            val mid = (lo + hi) / 2
            if (ping(mid) == true) lo = mid else hi = mid
        }
        return lo + 28
    }

    // ───────────────────────── التوصيات ─────────────────────────

    /**
     * ping حقيقي من غير root: أندرويد بيسمح بـ "ping sockets" (SOCK_DGRAM + IPPROTO_ICMP)،
     * والكيرنل بيملا الـ identifier والـ checksum.
     */
    private fun pingOnce(env: Env, ip: String, timeoutMs: Int = 3000): Long? {
        val fd = android.system.Os.socket(android.system.OsConstants.AF_INET, android.system.OsConstants.SOCK_DGRAM,
            android.system.OsConstants.IPPROTO_ICMP)
        try {
            runCatching { env.net?.bindSocket(fd) }
            android.system.Os.setsockoptTimeval(fd, android.system.OsConstants.SOL_SOCKET, android.system.OsConstants.SO_RCVTIMEO,
                android.system.StructTimeval.fromMillis(timeoutMs.toLong()))
            val pkt = byteArrayOf(8, 0, 0, 0, 0, 0, 0, 1) + "snitunnel-ping".toByteArray()
            val t0 = System.nanoTime()
            android.system.Os.sendto(fd, pkt, 0, pkt.size, 0, InetAddress.getByName(ip), 0)
            val buf = ByteArray(1500)
            val deadline = t0 + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                val n = android.system.Os.recvfrom(fd, buf, 0, buf.size, 0, null)
                if (n >= 8 && buf[0].toInt() == 0) return (System.nanoTime() - t0) / 1_000_000   // Echo Reply
            }
            return null
        } catch (_: Exception) { return null
        } finally { runCatching { android.system.Os.close(fd) } }
    }

    private fun icmpCheck(env: Env): Pair<State, String> {
        val targets = listOfNotNull("8.8.8.8", "1.1.1.1", env.serverIp)
        val res = targets.associateWith { pingOnce(env, it) }
        val ok = res.filterValues { it != null }
        val line = res.entries.joinToString(" · ") { (ip, ms) -> if (ms != null) "$ip ✓ ${ms}ms" else "$ip ✗" }
        return when {
            ok.isEmpty() -> State.FAIL to "الـ ping مابيعدّيش لأي حاجة ($line)."
            env.serverIp != null && res[env.serverIp] != null -> State.OK to "الـ ping بيوصل للسيرفر نفسه — نفق ICMP ممكن يبقى حل أخير لو كل حاجة اتقفلت. ($line)"
            else -> State.WARN to "الـ ping بيعدّي لبعض العناوين بس ($line)."
        }
    }

    private fun verdicts(cs: List<Check>, env: Env): List<String> {
        fun st(id: String) = cs.firstOrNull { it.id == id }?.state
        val v = mutableListOf<String>()
        val cf = st("cf443") == State.OK || st("cf443") == State.WARN
        val cf80 = st("cf80") == State.OK || st("cf80") == State.WARN
        when (st("direct")) {
            State.FAIL -> v += "IP السيرفر المباشر محجوب: استخدم بروتوكولات Cloudflare فقط (XHTTP، WebSocket، SSH-TLS-Payload). Reality وWireGuard لن يعملا هنا."
            State.OK -> v += "IP السيرفر متاح مباشرة: يمكنك تجربة Reality (أسرع وأصعب في الحجب)."
            else -> {}
        }
        if (cf && cf80) v += "Cloudflare متاح على 443 و80 — كل أوضاع CDN ممكنة."
        else if (cf) v += "Cloudflare يعمل على 443 فقط — استخدم أوضاع TLS."
        else if (cf80) v += "Cloudflare يعمل على 80 فقط — استخدم أوضاع بدون TLS (VLESS 80 / SSH-Proxy-Payload)."
        else v += "Cloudflare لا يعمل على هذه الشبكة — جرّب DNSTT."
        if (st("sni") == State.FAIL) v += "دومينك ${env.domain} محجوب بالـ SNI — استخدم SNI مختلفاً في أوضاع SSH، أو دوميناً آخر على Cloudflare."
        if (st("dns") == State.FAIL) v += "DNS الشبكة متلاعَب به — اضبط VPN DNS في الإعدادات على 1.1.1.1."
        if (st("udp") == State.FAIL) v += "UDP محجوب — في DNSTT اختر وضع DoH أو DoT."
        if (st("ipv6") == State.WARN) v += "IPv6 لا يعمل جيداً — فعّل Block IPv6 لتجنّب التأخير."
        if (st("dnsleak") == State.FAIL) v += "DNS بيتسرّب برّه النفق — فعّل DNS مخصص في الإعدادات أو بلّغني."
        if (st("dnsleak") == State.WARN) v += "IPv6 ممكن يسرّب DNS — فعّل Block IPv6 من الإعدادات."
        if (st("icmp") == State.OK && st("direct") == State.FAIL)
            v += "الـ ping بيوصل لسيرفرك رغم إن TCP عليه محجوب — نفق ICMP ممكن يشتغل كحل أخير."
        return v
    }

    fun reportText(r: Report, header: String): String = buildString {
        appendLine("SNI Tunnel — Network Doctor")
        appendLine(header)
        appendLine("────────────────")
        r.checks.forEach { c ->
            val icon = when (c.state) { State.OK -> "✅"; State.WARN -> "⚠️"; State.FAIL -> "❌"; State.SKIP -> "➖"; State.RUNNING -> "…" }
            appendLine("$icon ${c.title} — ${c.detail}")
        }
        if (r.verdicts.isNotEmpty()) {
            appendLine("────────────────")
            r.verdicts.forEach { appendLine("• $it") }
        }
    }
}
