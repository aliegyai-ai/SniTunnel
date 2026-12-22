package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ServerGroup
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * أدوات الصيّاد (2.70) — كل حاجة هنا هدفها واحد: الصيّاد يلاقي طريقة شغّالة أسرع.
 *
 *  1) طبيب الشبكة قبل الجولة: إيه المحجوب على الشبكة دي (DNS، TLS لـ Cloudflare، فلتر الأسماء، IP السيرفر، UDP، QUIC)
 *     + Nmap بيشوف شهادة Cloudflare (لو في حد بيفك TLS في النص). الطرق اللي هتقع بتتأخر (مابتتشالش).
 *  2) عناوين احتياطي: بعد النجاح، Nmap بيفحص جيران العنوان الناجح بسرعة، والتأكيد بـ AddressProbe، والكويس بيدخل الدفتر.
 *  3) أسماء أوسع لـ Hysteria2 (SNI) وAmneziaWG (I1) مع ذاكرة لكل شبكة (+2 نجاح، −1 فشل).
 *  4) السيرفر شاهد: من جوه النفق بيشغّل tcpdump على السيرفر، والموبايل بيخبط على منافذه مباشرة —
 *     فبنعرف لكل منفذ: وصل؟ ولا اتقفل في السكة؟ الـ IP بتاعك مابيتحفظش في أي حتة.
 *  5) صحة السيرفر: الخدمات شغالة؟ المنافذ فاتحة؟ + آخر تقرير Lynis، وNmap وNuclei على السيرفر (لو متثبّتين).
 *
 * كل ده من غير ما يثبّت حاجة على السيرفر — التثبيت بيحصل بس من شاشة أمان السيرفر بعد ما توافق.
 * لا IP السيرفر ولا IP الموبايل بيتحفظ: النتايج كلها منافذ وحالات بس.
 */
object HunterTools {
    private const val TAG = "HunterTools"
    private const val PREF = "conn_hunter"
    private const val NET_TTL = 30 * 60_000L
    private const val AFTER_EVERY = 6 * 60 * 60_000L
    private const val HEALTH_MAX_AGE = 24 * 60 * 60_000L

    // ---------- 1) طبيب الشبكة ----------

    /** أسماء الفحوصات للعرض */
    private val NET_LABEL = linkedMapOf("dns" to "DNS", "cf443" to "Cloudflare", "sni" to "الاسم", "direct" to "مباشر",
        "udp" to "UDP", "quic" to "QUIC")

    /** شهادات الجهات المعروفة — لو الشهادة اللي راجعة من حد تاني، غالباً في حد بيفك TLS في النص */
    private val KNOWN_CA = listOf("google trust", "let's encrypt", "lets encrypt", "digicert", "sectigo", "globalsign",
        "cloudflare", "zerossl", "baltimore", "ssl.com", "isrg", "gts ", "comodo", "entrust", "amazon")

    fun netResult(app: Context, netKey: String): JSONObject? =
        sp(app).getString("net_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun netFresh(app: Context, netKey: String) =
        netResult(app, netKey)?.let { System.currentTimeMillis() - it.optLong("at") < NET_TTL } == true

    /** [cfHost]: عنوان Cloudflare اتأكدنا إنه بيرد (من فحص المنافذ) — لفحص الشهادة بـ Nmap */
    suspend fun netCheck(app: Context, netKey: String, cfHost: String?): JSONObject = withContext(Dispatchers.IO) {
        val m = runCatching { NetworkDoctor.forHunter(app) }.getOrElse {
            AppLog.w(TAG, "لم يكتمل طبيب الشبكة", it); emptyMap()
        }
        val o = JSONObject().put("at", System.currentTimeMillis())
        m.forEach { (k, v) -> o.put(k, v.name) }
        val domain = domain(app)
        // 2.96: قراية الشهادة بقت من غير Nmap (TLS بتاع أندرويد) — فبتشتغل حتى لو Nmap مش موجود
        if (cfHost != null && domain != null) {
            val issuer = runCatching { certIssuer(cfHost, domain) }.getOrNull()
            if (issuer != null) {
                val known = KNOWN_CA.any { issuer.lowercase().contains(it) }
                o.put("mitm", !known)
                if (!known) AppLog.w(TAG, "شهادة غريبة على Cloudflare: $issuer — غالباً هناك من يفكّ TLS على هذه الشبكة")
            }
        }
        // 2.72 (#5): لو كل الفحوص فشلت (ولا واحد نجح) غالباً النت نفسه واقع — النتيجة مابتتحفظش عشان مانحكمش على الشبكة غلط
        val states = m.values.map { it.name }
        if (states.isNotEmpty() && states.none { it == "OK" || it == "WARN" }) {
            AppLog.w(TAG, "طبيب الشبكة: فشلت جميع الفحوص — غالباً الإنترنت متوقف، لذلك لم تُحفظ النتيجة وسيُعاد في الجولة القادمة")
            return@withContext o.put("unsaved", true)
        }
        sp(app).edit().putString("net_$netKey", o.toString()).apply()
        o
    }

    fun netLine(o: JSONObject?): String {
        if (o == null) return ""
        val parts = NET_LABEL.mapNotNull { (k, l) ->
            when (o.optString(k)) {
                "OK" -> "$l✓"; "WARN" -> "$l~"; "FAIL" -> "$l✗"; else -> null
            }
        }
        return buildString {
            append("الشبكة: ").append(parts.joinToString(" "))
            if (o.optBoolean("mitm")) append(" · ⚠ شهادة غريبة (فك TLS)")
        }
    }

    private fun bad(o: JSONObject?, k: String) = o?.optString(k) == "FAIL"

    // ---------- التأخير (من 1 و4 و5) ----------

    /**
     * أنهي مجموعات تتأخر في الجولة: "hy" (Hysteria2)، "hy53" (UDP 53)، "awg"، "goose"، "cf" (عبر Cloudflare).
     * بترجع السبب لكل واحدة عشان يتعرض.
     */
    fun later(app: Context, netKey: String, serverKey: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val net = netResult(app, netKey)
        if (bad(net, "quic") || bad(net, "udp")) out["hy"] = "QUIC/UDP محجوب على الشبكة"
        if (bad(net, "udp")) out["awg"] = "UDP محجوب على الشبكة"
        if (bad(net, "cf443")) out["cf"] = "Cloudflare محجوب على الشبكة"
        dnsResult(app, netKey)?.let { d ->
            if (d.has("udp53") && !d.optBoolean("udp53")) out["hy53"] = "فحص DNS: لا يوجد DNS خارج الشبكة على UDP 53"
        }
        val w = witness(app, netKey)
        w?.optJSONObject("udp")?.let { u ->
            if (u.optString("443") == "BLOCKED") out["hy"] = "UDP 443 يُغلق في الطريق (لم يصل إلى الخادم)"
            if (u.optString("51443") == "BLOCKED") out["awg"] = "UDP 51443 يُغلق في الطريق"
            if (u.optString("53") == "BLOCKED") out["hy53"] = "UDP 53 يُغلق في الطريق"
        }
        // 2.99.50: المحقّق شاف الطريق مفتوح ← كلام طبيب الشبكة والشاهد القديم عن UDP مالوش لازمة
        Investigator.verdict(app, netKey)?.let { v ->
            if (InvestigatorRules.udpOpen(v)) out.remove("hy")
            if (InvestigatorRules.rank(v, InvestigatorRules.Way(InvestigatorRules.Path.AWG, -1)) == 0) out.remove("awg")
        }
        val h = health(app, serverKey)
        if (h != null && System.currentTimeMillis() - h.optLong("at") < HEALTH_MAX_AGE) {
            val units = h.optJSONObject("units") ?: JSONObject()
            fun down(u: String) = units.optString(u).let { it.isNotEmpty() && it != "active" }
            fun up(u: String) = units.optString(u) == "active"
            if (down("hysteria-server")) out["hy"] = "Hysteria2 متوقف على الخادم"
            if (down("awg-quick@awg0")) out["awg"] = "AmneziaWG متوقف على الخادم"
            if (h.optString("ipfwd") == "0") out["awg"] = "تمرير IP مغلق على الخادم (AWG محتاجه)"
            if (down("goose-relay")) out["goose"] = "GooseRelay متوقف على الخادم"
            val xrays = listOf("xray", "xray-xhttp", "xray-reality", "ws-bridge", "ws80").filter { units.has(it) }
            val webs = listOf("nginx", "caddy").filter { units.has(it) }
            if ((xrays.isNotEmpty() && xrays.none(::up)) || (webs.isNotEmpty() && webs.none(::up)))
                out["cf"] = "خدمة Cloudflare على الخادم متوقفة"
        }
        return out
    }

    // ---------- 3) الأسماء ----------

    /** أسماء زيادة بتتجرّب على Hysteria2 وAmneziaWG (مواقع مشهورة غالباً مش محجوبة) */
    val EXTRA_NAMES = listOf("www.youtube.com", "yt3.ggpht.com", "i.ytimg.com", "www.google.com", "www.gstatic.com",
        "play.googleapis.com", "lh3.googleusercontent.com", "redirector.googlevideo.com", "www.cloudflare.com",
        "speed.cloudflare.com")

    private fun nameStats(app: Context, netKey: String, kind: String): JSONObject =
        runCatching { JSONObject(sp(app).getString("names_${netKey}_$kind", "{}") ?: "{}") }.getOrDefault(JSONObject())

    /** الأسماء للجولة: أحسن 3 بالنقاط على الشبكة دي + اسمين أقل حاجة اتجرّبت (عشان نكتشف جديد) */
    fun pickNames(app: Context, netKey: String, kind: String, fixed: List<String>, pool: List<String>): List<String> {
        val st = nameStats(app, netKey, kind)
        val all = (fixed + pool).filter { it.isNotBlank() }.distinct()
        fun score(n: String) = st.optJSONObject(n)?.optInt("s") ?: 0
        fun tries(n: String) = st.optJSONObject(n)?.optInt("n") ?: 0
        val top = all.filter { score(it) > 0 }.sortedByDescending(::score).take(3)
        val fresh = all.filter { it !in top && score(it) > -3 }.sortedWith(compareBy<String> { tries(it) }.thenBy { all.indexOf(it) }).take(2)
        return (fixed.filter { it.isNotBlank() } + top + fresh).distinct()
    }

    @Synchronized
    fun nameResult(app: Context, netKey: String, kind: String, name: String, ok: Boolean) {
        val st = nameStats(app, netKey, kind)
        val e = st.optJSONObject(name) ?: JSONObject()
        e.put("s", (e.optInt("s") + if (ok) 2 else -1).coerceIn(-5, 10)).put("n", e.optInt("n") + 1)
        st.put(name, e)
        sp(app).edit().putString("names_${netKey}_$kind", st.toString()).apply()
    }

    // ---------- 2) عناوين احتياطي ----------

    /**
     * مين مصدر شهادة TLS على host:443 باسم [sni] — null لو مافيش رد. 2.96: بـ TLS بتاع أندرويد :
     * بنقبل أي شهادة عشان نقراها بس (مفيش بيانات بتتبعت)، والناتج زي «CN=R3,O=Let's Encrypt,C=US».
     */
    private fun certIssuer(host: String, sni: String): String? = runCatching {
        val trustAll = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
        val sc = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
        java.net.Socket().use { raw ->
            raw.connect(java.net.InetSocketAddress(host, 443), 8000)
            raw.soTimeout = 8000
            (sc.socketFactory.createSocket(raw, sni, 443, false) as javax.net.ssl.SSLSocket).use { s ->
                s.sslParameters = s.sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName(sni)) }
                s.startHandshake()
                (s.session.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate)?.issuerX500Principal?.name
            }
        }
    }.onFailure { AppLog.i(TAG, "لم تُقرأ شهادة $host باسم $sni: ${it.javaClass.simpleName}") }.getOrNull()

    // ---------- 4 و5) بعد النجاح: السيرفر من جوه النفق ----------

    data class After(val backups: Int, val healthLine: String, val witnessLine: String, val mbps: Double? = null)

    /**
     * بيشتغل بعد ما الصيّاد ينجح والـ VPN يفضل واصل دقيقتين. الاحتياطي والكشف مرة لكل شبكة كل 6 ساعات،
     * وiperf3 (سرعة الطريق الناجح، 3 ميجا) كل مرة.
     * [host]: العنوان الناجح لو كان عنوان Cloudflare (للاحتياطي). [serverIp]: في الذاكرة بس.
     */
    suspend fun afterWin(app: Context, group: ServerGroup, netKey: String, host: String?, serverIp: String,
                         onBytes: (Long) -> Unit, onLine: (String) -> Unit): After? = withContext(Dispatchers.IO) {
        val last = sp(app).getLong("after_$netKey", 0L)
        val full = System.currentTimeMillis() - last >= AFTER_EVERY
        if (full) sp(app).edit().putLong("after_$netKey", System.currentTimeMillis()).apply()
        // 2) احتياطي
        var backups = 0
        if (full && host != null && AddressPool.v4(host) != null) {
            onLine("جارٍ البحث عن عناوين احتياطية بجوار $host…")
            val r = runCatching { SimilarFinder.find(app, host) }.getOrNull()
            if (r != null) {
                backups = r.server.size
                onBytes(r.tried * 40_000L)
                AppLog.i(TAG, "احتياطي: ${r.server.size} عنوان يعمل من ${r.tried}")
            }
        }
        // 4 و5) السيرفر + iperf3
        var hLine = ""; var wLine = ""; var mbps: Double? = null
        val sh = openThroughTunnel(app, group, serverIp)
        if (sh == null) {
            // 2.72: السبب الحقيقي (باسوورد ناقص، منفذ 22 مش واصل من جوه النفق، …) من آخر محاولة
            val why = lastOpenWhy ?: "لوحة الخادم محتاجة تسجيل دخول مرة"
            hLine = "الخادم: تعذّر الدخول إليه عبر النفق — $why"
            ServerFail.record(app, "الصيّاد", "الدخول للخادم من النفق", why)
            listOf("Lynis (الخادم)", "tcpdump (الخادم)", "iperf3").forEach {
                ToolBox.Log.set(it, ToolBox.St.FAIL, "تعذّر الدخول إلى الخادم عبر النفق: $why")
            }
        } else try {
            onLine("جارٍ الكشف على الخادم من داخل النفق…")
            val h = if (full || health(app, group.key) == null) runCatching { readHealth(sh) }
                .onFailure { ServerFail.record(app, "الصيّاد", "صحة الخادم", ServerFail.of(it)) }.getOrNull() else health(app, group.key)
            if (h != null) {
                if (full) sp(app).edit().putString("health_${group.key}", h.toString()).apply()
                hLine = healthLine(h)
                val have = arr(h, "have")
                ToolBox.Log.set("Lynis (الخادم)", if ("lynis" in have) ToolBox.St.OK else ToolBox.St.MISSING,
                    if ("lynis" in have) "قُرئ التقرير (${arr(h, "lynis").size} ملاحظة تخص الأنفاق)" else "لا يوجد تقرير — شغّله من «أمان الخادم»")
                if ("nuclei" !in have) ToolBox.Log.set("Nuclei (الخادم)", ToolBox.St.MISSING, "غير مثبّت على الخادم")
                if ("rts" !in have) ToolBox.Log.set("RealiTLScanner (الخادم)", ToolBox.St.MISSING, "غير مثبّت على الخادم")
                else ToolBox.Log.set("RealiTLScanner (الخادم)", ToolBox.St.OK, "متثبّت — زر «دوّر على أسماء Reality» في بطاقة الأدوات")
                if (full) runCatching { refreshTools(sh, h) }
                // iperf3: سرعة الطريق الناجح
                if ("iperf3" !in have) ToolBox.Log.set("iperf3", ToolBox.St.MISSING, "غير مثبّت على الخادم")
                else if (!ToolBox.has(app, "iperf3")) ToolBox.Log.set("iperf3", ToolBox.St.MISSING, "غير موجود في هذه النسخة")
                else {
                    onLine("iperf3 يقيس سرعة الطريق…")
                    mbps = ToolBox.Log.track("iperf3", "جارٍ قياس السرعة (3 ميغابايت)", { "%.1f ميجابت/ث".format(it) }) {
                        runCatching { iperfRun(app, sh) }.onFailure { ServerFail.record(app, "الصيّاد", "iperf3", ServerFail.of(it)) }.getOrNull()
                    }
                    onBytes(3_200_000)
                }
            }
            onBytes(20_000)
            if (full && AddressPool.v4(serverIp) != null) {
                onLine("الخادم يشاهد: يجرّب منافذه مباشرة…")
                ToolBox.Log.set("tcpdump (الخادم)", ToolBox.St.RUNNING, "الخادم شاهد")
                val w = runCatching { witnessRun(sh, serverIp) }
                    .onFailure { ServerFail.record(app, "الصيّاد", "الخادم شاهد", ServerFail.of(it)) }.getOrNull()
                if (w != null) {
                    sp(app).edit().putString("wit_$netKey", w.toString()).apply()
                    wLine = witnessLine(w)
                    if (w.optString("missing") == "tcpdump") ToolBox.Log.set("tcpdump (الخادم)", ToolBox.St.MISSING, "غير مثبّت على الخادم")
                    else ToolBox.Log.set("tcpdump (الخادم)", ToolBox.St.OK, wLine.removePrefix("الخادم شاهد: "))
                } else ToolBox.Log.set("tcpdump (الخادم)", ToolBox.St.FAIL, "لم تصل نتيجة")
                onBytes(15_000)
            } else if (!full) ToolBox.Log.set("tcpdump (الخادم)", ToolBox.St.SKIP, "اشتغل من أقل من 6 ساعات")
        } finally { runCatching { sh.close() } }
        AppLog.i(TAG, "بعد النجاح: احتياطي $backups · $hLine · $wLine" + (mbps?.let { " · iperf3 %.1f Mbps".format(it) } ?: ""))
        After(backups, hLine, wLine, mbps)
    }

    /** iperf3 على السيرفر (127.0.0.1 بس، مرة واحدة، 25 ثانية) + منفذ محوّل من جوه SSH + iperf3 على الموبايل */
    private suspend fun iperfRun(app: Context, sh: ServerShell): Double? {
        val port = 45200 + java.util.Random().nextInt(700)
        sh.execRoot("nohup timeout 25 iperf3 -s -1 -B 127.0.0.1 -p $port >/dev/null 2>&1 &", 10)
        delay(1200)
        val (local, close) = sh.forwardLocal(port)
        return try { ToolBox.iperf(app, local) } finally { runCatching { close.close() } }
    }

    /** قبل الجولة: لو على واي فاي وآخر كشف على السيرفر قديم، بيحاول يدخل على السيرفر من طريق لوحة السيرفر العادي (25 ثانية بالكتير) */
    suspend fun healthBeforeHunt(app: Context, group: ServerGroup) = withContext(Dispatchers.IO) {
        val h = health(app, group.key)
        if (h != null && System.currentTimeMillis() - h.optLong("at") < 60 * 60_000L) return@withContext
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (cm == null || cm.isActiveNetworkMetered) return@withContext   // على البيانات: آخر نتيجة محفوظة بس
        val ssh = sshProfile(group) ?: return@withContext
        val (user, pass) = AwgFetch.savedLogin(app, ssh.id)
        val key = PanelKey.get(app)
        if (pass.isBlank() && key == null) return@withContext
        withTimeoutOrNull(25_000) {
            val book = AddressBook
            val best = book.hosts(app, 1).firstOrNull() ?: "www.speedtest.net"
            val resolved = ssh.copy(
                plProxy = if (book.isAuto(ssh.plProxy)) "$best:${ssh.plProxy.substringAfter(':', "").toIntOrNull() ?: 80}" else ssh.plProxy,
                plHost = if (book.isAuto(ssh.plHost)) best else ssh.plHost)
            val sh = ServerShell(resolved, user, pass, key)
            try {
                sh.connect()
                if (!sh.restricted) readHealth(sh)?.let {
                    sp(app).edit().putString("health_${group.key}", it.toString()).apply()
                    AppLog.i(TAG, "كشف الخادم قبل الجولة: ${healthLine(it)}")
                }
            } catch (e: Exception) {
                ServerFail.record(app, "الصيّاد", "كشف الخادم قبل الجولة (سنكمل بآخر نتيجة)", ServerShell.explain(e, user, key != null))
                Unit
            } finally { runCatching { sh.close() } }
        }
    }

    /**
     * 2.82 (فكرة 2 — «الخادم شاهد» قبل البحث): مرة كل 6 ساعات لكل شبكة، لو قدرنا ندخل الخادم من الشبكة دي مباشرة.
     * الخادم بيسمع (tcpdump) والموبايل بيخبط على منافذه — فنعرف: الطلب بيوصل والرد بيتحجب؟ ولا مابيوصلش أصلاً؟
     * (على كل الشبكات حتى الداتا — حوالي 30 كيلو). null = مفيش خادم مربوط أو ماقدرناش ندخله.
     */
    suspend fun witnessBeforeHunt(app: Context, group: ServerGroup, netKey: String, serverIp: String): JSONObject? = withContext(Dispatchers.IO) {
        if (AddressPool.v4(serverIp) == null) return@withContext null
        witness(app, netKey)?.let { if (System.currentTimeMillis() - it.optLong("at") < AFTER_EVERY) return@withContext it }
        val ssh = sshProfile(group) ?: return@withContext null
        val (user, pass) = AwgFetch.savedLogin(app, ssh.id)
        val key = PanelKey.get(app)
        if (pass.isBlank() && key == null) return@withContext null
        withTimeoutOrNull(60_000) {
            val book = AddressBook
            val best = book.hosts(app, 1).firstOrNull() ?: "www.speedtest.net"
            val resolved = ssh.copy(
                plProxy = if (book.isAuto(ssh.plProxy)) "$best:${ssh.plProxy.substringAfter(':', "").toIntOrNull() ?: 80}" else ssh.plProxy,
                plHost = if (book.isAuto(ssh.plHost)) best else ssh.plHost)
            val sh = ServerShell(resolved, user, pass, key)
            try {
                sh.connect()
                if (sh.restricted) null
                else witnessRun(sh, serverIp)?.also {
                    sp(app).edit().putString("wit_$netKey", it.toString()).apply()
                    AppLog.i(TAG, "الخادم شاهد قبل البحث: ${witnessLine(it)}")
                }
            } catch (e: Exception) {
                AppLog.i(TAG, "الخادم شاهد قبل البحث: تعذّر الدخول إلى الخادم من هذه الشبكة (${e.javaClass.simpleName})")
                null
            } finally { runCatching { sh.close() } }
        }
    }

    /**
     * 2.99.50 (المحقّق): أمر قراءة على الخادم — من جوه النفق لو متصل، وإلا بالدخول المباشر. null = ماقدرناش ندخل.
     */
    fun askServer(app: Context, group: ServerGroup, serverIp: String, cmd: String): String? {
        val sh = if (ServerShell.tunnelUp()) openThroughTunnel(app, group, serverIp) else runCatching { openDirect(app, group) }.getOrNull()
        return sh?.let { s -> try { s.execRoot(cmd, 20).out } catch (e: Exception) { null } finally { runCatching { s.close() } } }
    }

    private fun openDirect(app: Context, group: ServerGroup): ServerShell? {
        val ssh = sshProfile(group) ?: return null
        val (user, pass) = AwgFetch.savedLogin(app, ssh.id)
        val key = PanelKey.get(app)
        if (pass.isBlank() && key == null) return null
        val best = AddressBook.hosts(app, 1).firstOrNull() ?: "www.speedtest.net"
        val sh = ServerShell(ssh.copy(
            plProxy = if (AddressBook.isAuto(ssh.plProxy)) "$best:${ssh.plProxy.substringAfter(':', "").toIntOrNull() ?: 80}" else ssh.plProxy,
            plHost = if (AddressBook.isAuto(ssh.plHost)) best else ssh.plHost), user, pass, key)
        return try { sh.connect(); if (sh.restricted) { sh.close(); null } else sh } catch (e: Exception) { runCatching { sh.close() }; null }
    }

    private fun sshProfile(group: ServerGroup): ServerProfile? =
        group.profiles.firstOrNull { it.protocol.sshMode != null && !it.protocol.isDnstt }

    /** SSH للسيرفر من جوه النفق (SOCKS 127.0.0.1:1080): على IP السيرفر، أو 127.0.0.1 لو بصمة السيرفر محفوظة */
    /** 2.72: سبب آخر فشل في [openThroughTunnel] */
    @Volatile private var lastOpenWhy: String? = null

    private fun openThroughTunnel(app: Context, group: ServerGroup, serverIp: String): ServerShell? {
        lastOpenWhy = null
        val ssh = sshProfile(group) ?: run { lastOpenWhy = "لا يوجد طريقة SSH في هذا الخادم (محتاجها لكي الدخول)"; return null }
        val (user, pass) = AwgFetch.savedLogin(app, ssh.id)
        val key = PanelKey.get(app)
        if (pass.isBlank() && key == null) { lastOpenWhy = "لا يوجد كلمة مرور محفوظ — افتح لوحة الخادم وسجّل دخول مرة"; return null }
        val targets = buildList {
            if (AddressPool.v4(serverIp) != null) add(serverIp to 22)
            if (ssh.hostKeyFingerprint.isNotBlank()) add("127.0.0.1" to 22)
        }
        for (t in targets) {
            val sh = ServerShell(ssh, user, pass, key, viaSocks = t)
            try {
                sh.connect()
                if (sh.restricted) { sh.close(); lastOpenWhy = "الحساب ($user) لا يملك صلاحية تنفيذ الأوامر — استخدم root"; return null }
                return sh
            } catch (e: Exception) {
                runCatching { sh.close() }
                lastOpenWhy = ServerShell.explain(e, user, key != null)
                AppLog.i(TAG, "لم ينجح الدخول إلى الخادم عبر النفق (${t.first}:${t.second}): $lastOpenWhy")
            }
        }
        return null
    }

    // ---------- 5) صحة السيرفر ----------

    const val UNITS = "hysteria-server xray xray-xhttp xray-reality ws-bridge ws80 nginx caddy goose-relay awg-quick@awg0"
    private const val HDIR = "/root/.snt-hunter"
    const val TOOLS_DIR = "/opt/snt-tools"

    /** أمر واحد بيرجّع كل اللي الصيّاد محتاجه عن السيرفر — قراءة بس */
    internal fun healthCmd() = """
        echo '#UNITS'; for u in $UNITS; do printf '%s %s %s\n' "${'$'}u" "${'$'}(systemctl show -p LoadState --value ${'$'}u 2>/dev/null)" "${'$'}(systemctl is-active ${'$'}u 2>/dev/null)"; done
        echo '#LISTEN'; ss -Hlntu 2>/dev/null | awk '{n=${'$'}5; sub(/.*:/,"",n); print ${'$'}1, n}' | sort -u
        echo '#SYS'; echo "ipfwd ${'$'}(sysctl -n net.ipv4.ip_forward 2>/dev/null)"; echo "tcpfwd ${'$'}(sshd -T 2>/dev/null | awk '/^allowtcpforwarding/{print ${'$'}2}')"
        echo '#LYNIS'; grep -E '^(warning|suggestion)\[\]=' /root/.snt-lynis/report.dat 2>/dev/null | head -80
        echo '#NMAP'; grep -o 'Ports: .*' $HDIR/nmap.gnmap 2>/dev/null | head -3; [ -f $HDIR/nmap.gnmap ] && echo "age ${'$'}(( ${'$'}(date +%s) - ${'$'}(stat -c %Y $HDIR/nmap.gnmap) ))"
        echo '#NUCLEI'; grep -o '"template-id":"[^"]*"' $HDIR/nuclei.jsonl 2>/dev/null | sort -u | head -20
        echo '#HAVE'; [ -S /run/snitunnel-witness/sock ] && echo witness; command -v nmap >/dev/null 2>&1 && echo nmap; [ -x $TOOLS_DIR/nuclei ] && echo nuclei; command -v tcpdump >/dev/null 2>&1 && echo tcpdump; command -v iperf3 >/dev/null 2>&1 && echo iperf3; [ -x $TOOLS_DIR/RealiTLScanner ] && echo rts; [ -f /root/.snt-lynis/report.dat ] && echo lynis; true
    """.trimIndent()

    private fun readHealth(sh: ServerShell): JSONObject? {
        val out = sh.execRoot(healthCmd(), 40).out
        if (!out.contains("#UNITS")) return null
        return parseHealth(out)
    }

    internal fun parseHealth(out: String): JSONObject {
        val sec = HashMap<String, MutableList<String>>(); var cur = ""
        out.lines().forEach { l ->
            val t = l.trim()
            if (t.startsWith("#") && t.length < 12) { cur = t.drop(1); sec.getOrPut(cur) { ArrayList() } }
            else if (t.isNotEmpty() && cur.isNotEmpty()) sec.getOrPut(cur) { ArrayList() } += t
        }
        val units = JSONObject()
        sec["UNITS"].orEmpty().forEach { l ->
            val p = l.split(Regex("\\s+"))
            if (p.size >= 3 && p[1] == "loaded") units.put(p[0], p[2])
        }
        val listen = JSONArray(); sec["LISTEN"].orEmpty().forEach { l ->
            val p = l.split(Regex("\\s+")); if (p.size == 2 && p[1].toIntOrNull() != null) listen.put("${p[0]}:${p[1]}")
        }
        val sys = sec["SYS"].orEmpty().associate { it.substringBefore(' ') to it.substringAfter(' ', "").trim() }
        val lynis = JSONArray()
        sec["LYNIS"].orEmpty().forEach { l ->
            val v = l.substringAfter("[]=")
            val id = v.substringBefore('|')
            val text = v.split('|').getOrNull(1).orEmpty()
            // الحاجات اللي ممكن توقف الأنفاق لو اتصلّحت غلط
            if (text.contains("AllowTcpForwarding", true) || text.contains("forwarding", true) || id.startsWith("FIRE") ||
                text.contains("PermitTunnel", true)) lynis.put("$id ${text.take(60)}")
        }
        val nmapPorts = JSONArray()
        sec["NMAP"].orEmpty().filter { it.startsWith("Ports:") }.forEach { l ->
            l.removePrefix("Ports:").split(",").map { it.trim() }.forEach { e ->
                val f = e.split('/')
                if (f.size >= 5 && f[1] == "open") nmapPorts.put("${f[0]}/${f[2]} ${f[4]}".trim())
            }
        }
        val nmapAge = sec["NMAP"].orEmpty().firstOrNull { it.startsWith("age ") }?.removePrefix("age ")?.toLongOrNull()
        val nuclei = JSONArray(); sec["NUCLEI"].orEmpty().forEach { nuclei.put(it.substringAfter(":\"").removeSuffix("\"")) }
        val have = JSONArray(); sec["HAVE"].orEmpty().forEach { have.put(it) }
        return JSONObject().put("at", System.currentTimeMillis()).put("units", units).put("listen", listen)
            .put("ipfwd", sys["ipfwd"].orEmpty()).put("tcpfwd", sys["tcpfwd"].orEmpty())
            .put("lynis", lynis).put("nmap", nmapPorts).put("nmapAge", nmapAge ?: -1).put("nuclei", nuclei).put("have", have)
    }

    fun health(app: Context, serverKey: String): JSONObject? =
        sp(app).getString("health_$serverKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** 2.99.50: آخر كشف على الخادم لقى خدمة «الشاهد» شغّالة؟ */
    fun hasWitness(app: Context, serverKey: String) = health(app, serverKey)?.let { "witness" in arr(it, "have") } == true

    private fun arr(o: JSONObject, k: String): List<String> =
        o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    fun healthLine(h: JSONObject?): String {
        if (h == null) return ""
        val units = h.optJSONObject("units") ?: JSONObject()
        val down = units.keys().asSequence().filter { units.optString(it) != "active" }.toList()
        return buildString {
            append("الخادم: ")
            append(if (down.isEmpty()) "كل الخدمات تعمل (${units.length()})" else "متوقف: ${down.joinToString(" ")}")
            if (h.optString("tcpfwd") == "no") append(" · ⚠ تمرير SSH مغلق")
            if (h.optString("ipfwd") == "0") append(" · ⚠ تمرير IP مغلق")
            val nuc = arr(h, "nuclei"); if (nuc.isNotEmpty()) append(" · Nuclei: ${nuc.joinToString(" ")}")
            val ly = arr(h, "lynis"); if (ly.isNotEmpty()) append(" · Lynis: ${ly.size} ملاحظة تخص الأنفاق")
        }
    }

    /**
     * Nmap وNuclei على السيرفر في الخلفية (لو متثبّتين بس، بـ nice وtimeout) لو نتيجتهم أقدم من 6 ساعات.
     * Nmap على IP السيرفر نفسه (-sT -sV)، وNuclei بقوالب الشهادات اللي التطبيق رافعها (من غير تحديث من النت).
     */
    private fun refreshTools(sh: ServerShell, h: JSONObject) {
        val have = arr(h, "have")
        if ("nmap" !in have && "nuclei" !in have) return
        val age = h.optLong("nmapAge", -1)
        if (age in 0 until 6 * 3600) {
            if ("nuclei" in have) ToolBox.Log.set("Nuclei (الخادم)", ToolBox.St.OK,
                arr(h, "nuclei").let { if (it.isEmpty()) "آخر فحص نضيف" else "وجد: ${it.joinToString(" ")}" })
            return
        }
        val cmd = buildString {
            append("mkdir -p $HDIR; IP=\$(hostname -I | awk '{print \$1}'); [ -n \"\$IP\" ] || exit 0; ")
            if ("nmap" in have) append("timeout 300 nice -n 15 nmap -sT -sV -Pn -n --top-ports 200 -oG $HDIR/nmap.tmp \$IP >/dev/null 2>&1 && mv $HDIR/nmap.tmp $HDIR/nmap.gnmap; ")
            if ("nuclei" in have) append("[ -d $HDIR/tpl ] && HOME=$HDIR timeout 300 nice -n 15 $TOOLS_DIR/nuclei -duc -silent -nc -jsonl -t $HDIR/tpl -u \$IP:443 -o $HDIR/nuclei.tmp >/dev/null 2>&1; [ -f $HDIR/nuclei.tmp ] && mv $HDIR/nuclei.tmp $HDIR/nuclei.jsonl; ")
        }
        sh.execRoot("nohup sh -c ${q(cmd)} >/dev/null 2>&1 &", 10)
        if ("nuclei" in have) ToolBox.Log.set("Nuclei (الخادم)", ToolBox.St.OK, "عمل في الخلفية على الخادم — نتيجته في الجولة الجاية")
        AppLog.i(TAG, "Nmap/Nuclei اشتغلوا في الخلفية على الخادم")
    }

    // ---------- 4) السيرفر شاهد ----------

    private val TCP_PORTS = listOf(22, 443, 9443)
    private val UDP_PORTS = listOf(443, 51443, 53)

    /**
     * tcpdump على السيرفر (لو موجود) وفي نفس الوقت الموبايل بيخبط على المنافذ من الشبكة الحقيقية.
     * منفذين عشوائيين «علامة» عشان نعرف IP الموبايل العام من بين الزحمة (مابيتحفظش).
     * الحالة لكل منفذ: OK (وصل ورجع رد) · NO_REPLY (وصل والرد اتقفل) · BLOCKED (ماوصلش) · ARRIVED (UDP وصل) · UNKNOWN.
     */
    private suspend fun witnessRun(sh: ServerShell, serverIp: String): JSONObject? = coroutineScope {
        val rnd = java.util.Random()
        val mT = 41000 + rnd.nextInt(8000); val mU = 49100 + rnd.nextInt(800)
        val tcpF = (TCP_PORTS + mT).joinToString(" or ") { "dst port $it" }
        val udpF = (UDP_PORTS + mU).joinToString(" or ") { "dst port $it" }
        val filter = "(tcp[tcpflags] & (tcp-syn|tcp-ack) == tcp-syn and ($tcpF)) or (udp and ($udpF))"
        val cmd = "command -v tcpdump >/dev/null 2>&1 || { echo NOTCPDUMP; exit 0; }; echo \"#SELF \$(hostname -I)\"; " +
            "timeout 22 tcpdump -i any -nn -l -c 2000 ${q(filter)} 2>/dev/null; true"
        val server = async(Dispatchers.IO) { runCatching { sh.execRoot(cmd, 40).out }.getOrNull() }
        delay(4000)
        val addr = InetAddress.getByName(serverIp)
        val phoneTcp = (TCP_PORTS + mT).map { p -> async(Dispatchers.IO) {
            p to try { Socket().use { it.connect(InetSocketAddress(addr, p), 5000) }; true }
                 catch (e: java.net.ConnectException) { true }   // RST = في رد
                 catch (e: Exception) { false }
        } }.awaitAll().toMap()
        withContext(Dispatchers.IO) {
            runCatching {
                DatagramSocket().use { ds ->
                    repeat(3) { (UDP_PORTS + mU).forEach { p ->
                        val b = ByteArray(24).also { rnd.nextBytes(it) }
                        runCatching { ds.send(DatagramPacket(b, b.size, addr, p)) }
                    }; Thread.sleep(300) }
                }
            }
        }
        val out = server.await() ?: return@coroutineScope null
        if (out.contains("NOTCPDUMP")) return@coroutineScope JSONObject().put("at", System.currentTimeMillis()).put("missing", "tcpdump")
        parseWitness(out, mT, mU, phoneTcp)
    }

    internal fun parseWitness(out: String, mT: Int, mU: Int, phoneTcp: Map<Int, Boolean>): JSONObject {
        val self = out.lines().firstOrNull { it.startsWith("#SELF") }?.removePrefix("#SELF")?.trim()?.split(Regex("\\s+")).orEmpty().toSet()
        val re = Regex("(?:IP|IP6) ([0-9a-fA-F.:]+)\\.(\\d+) > ([0-9a-fA-F.:]+)\\.(\\d+): (.*)")
        data class Pkt(val src: String, val dport: Int, val udp: Boolean)
        val pk = out.lines().mapNotNull { l ->
            val m = re.find(l) ?: return@mapNotNull null
            val src = m.groupValues[1]
            if (src in self) return@mapNotNull null
            val rest = m.groupValues[5]
            Pkt(src, m.groupValues[4].toIntOrNull() ?: return@mapNotNull null, rest.startsWith("UDP") || !rest.startsWith("Flags"))
        }
        val meT = pk.firstOrNull { !it.udp && it.dport == mT }?.src
        val meU = pk.firstOrNull { it.udp && it.dport == mU }?.src
        val tcp = JSONObject()
        for (p in TCP_PORTS) {
            val seen = meT != null && pk.any { !it.udp && it.src == meT && it.dport == p }
            val st = when {
                meT == null && phoneTcp.values.none { it } -> "BLOCKED"
                meT == null -> "UNKNOWN"
                seen && phoneTcp[p] == true -> "OK"
                seen -> "NO_REPLY"
                else -> "BLOCKED"
            }
            tcp.put(p.toString(), st)
        }
        val udp = JSONObject()
        for (p in UDP_PORTS) {
            val st = when {
                meU == null -> "BLOCKED"
                pk.any { it.udp && it.src == meU && it.dport == p } -> "ARRIVED"
                else -> "BLOCKED"
            }
            udp.put(p.toString(), st)
        }
        // نفس IP لـ TCP وUDP؟ (مش بنحفظ الـ IP، بس المقارنة)
        return JSONObject().put("at", System.currentTimeMillis()).put("tcp", tcp).put("udp", udp)
            .put("sameIp", meT != null && meT == meU)
    }

    fun witness(app: Context, netKey: String): JSONObject? =
        sp(app).getString("wit_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun witnessLine(w: JSONObject?): String {
        if (w == null) return ""
        if (w.optString("missing") == "tcpdump") return "الخادم شاهد: محتاج tcpdump على الخادم (من شاشة أمان الخادم)"
        fun sym(s: String) = when (s) { "OK", "ARRIVED" -> "✓"; "NO_REPLY" -> "↩✗"; "BLOCKED" -> "✗"; else -> "?" }
        val t = w.optJSONObject("tcp"); val u = w.optJSONObject("udp")
        return buildString {
            append("الخادم شاهد: ")
            t?.keys()?.asSequence()?.sortedBy { it.toInt() }?.forEach { append("TCP$it${sym(t.optString(it))} ") }
            u?.keys()?.asSequence()?.sortedBy { it.toInt() }?.forEach { append("UDP$it${sym(u.optString(it))} ") }
        }.trim()
    }

    // ---------- 2.71: Xray TLS ping وdnsx وCloudflareSpeedTest ----------

    private const val CFST_TTL = 24 * 60 * 60_000L

    fun tlsResult(app: Context, netKey: String): JSONObject? =
        sp(app).getString("tlsping_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** الأسماء اللي Xray TLS ping قال إنها بتتقطع على الشبكة دي (والمنفذ مفتوح) */
    fun tlsBlocked(app: Context, netKey: String): Boolean =
        tlsResult(app, netKey)?.optJSONObject("res")?.let { r -> r.keys().asSequence().any { r.optString(it) == "BLOCKED" } } == true

    /**
     * Xray TLS ping: مصافحة TLS حقيقية بكل اسم (SNI) على عنوان Cloudflare اتأكدنا إنه بيرد.
     * لو الاسم بيتقطع والمنفذ مفتوح = فلتر أسماء → حيل TLS بتتقدّم في الجولة.
     */
    suspend fun tlsCheck(app: Context, netKey: String, cfHost: String, snis: List<String>, port: Int): JSONObject? = withContext(Dispatchers.IO) {
        if (!ToolBox.has(app, "xray") || snis.isEmpty()) return@withContext null
        val ip = runCatching { InetAddress.getByName(cfHost).hostAddress }.getOrNull() ?: return@withContext null
        val res = JSONObject()
        snis.distinct().take(4).forEach { n -> ToolBox.tlsPing(app, ip, n, port)?.let { res.put(n, it.name) } }
        if (res.length() == 0) return@withContext null
        val o = JSONObject().put("at", System.currentTimeMillis()).put("port", port).put("res", res)
        // 2.72 (#5): كل الأسماء «المنفذ مارِدّش» = العنوان أو النت واقع، مش فلتر أسماء — مابنحفظش
        if (res.keys().asSequence().all { res.optString(it) == "NOPORT" }) {
            AppLog.w(TAG, "TLS ping: لم يردّ المنفذ $port على أي اسم — لم تُحفظ النتيجة")
            return@withContext o.put("unsaved", true)
        }
        sp(app).edit().putString("tlsping_$netKey", o.toString()).apply()
        o
    }

    fun tlsLine(o: JSONObject?): String {
        val r = o?.optJSONObject("res") ?: return ""
        fun sym(v: String) = when (v) { "OK", "CERT" -> "✓"; "BLOCKED" -> "✗ (انقطع)"; "NOPORT" -> "✗ (المنفذ)"; else -> "?" }
        return "TLS ping: " + r.keys().asSequence().joinToString(" · ") { "$it ${sym(r.optString(it))}" }
    }

    fun dnsResult(app: Context, netKey: String): JSONObject? =
        sp(app).getString("dnsx_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /**
     * dnsx: يسأل 1.1.1.1 و8.8.8.8 و9.9.9.9 عن أسماء الطرق + google.com، ويقارن بـ DNS الشبكة نفسها.
     * udp53 = في سيرفر DNS بره الشبكة رد (UDP 53 مفتوح). العناوين الحقيقية بتدخل الجولة.
     */
    suspend fun dnsCheck(app: Context, netKey: String, names: List<String>): JSONObject? = withContext(Dispatchers.IO) {
        if (!ToolBox.has(app, ToolBox.ENGINE)) return@withContext null
        val hosts = (names.map { it.trim().lowercase() }.filter { it.contains('.') && AddressPool.v4(it) == null && !AddressBook.isAuto(it) } +
            "www.google.com").distinct().take(8)
        val per = ToolBox.RESOLVERS.associateWith { r -> ToolBox.dnsQuery(app, hosts, r) }
        if (per.values.all { it == null }) return@withContext null
        val answered = per.values.filterNotNull().any { it.isNotEmpty() }
        val real = HashMap<String, MutableSet<String>>()
        per.values.filterNotNull().forEach { m -> m.forEach { (h, ips) -> real.getOrPut(h) { LinkedHashSet() } += ips.filterNot(ToolBox::bogon) } }
        val fake = JSONArray(); val ips = JSONArray()
        for (h in hosts) {
            val sys = runCatching { InetAddress.getAllByName(h).mapNotNull { it.hostAddress }.filter { AddressPool.v4(it) != null } }.getOrDefault(emptyList())
            val r = real[h].orEmpty()
            if (sys.isNotEmpty() && (sys.all(ToolBox::bogon) || (r.isNotEmpty() && h == "www.google.com" && sys.none { it in r } && sys.any(ToolBox::bogon))))
                fake.put(h)
            if (h != "www.google.com") r.take(3).forEach { ips.put(it) }
        }
        val o = JSONObject().put("at", System.currentTimeMillis()).put("udp53", answered).put("fake", fake).put("ips", ips)
        sp(app).edit().putString("dnsx_$netKey", o.toString()).apply()
        o
    }

    fun dnsLine(o: JSONObject?): String {
        if (o == null) return ""
        return buildString {
            append("فحص DNS: ").append(if (o.optBoolean("udp53")) "DNS خارج الشبكة ✓" else "DNS خارج الشبكة ✗ (UDP 53 مغلق)")
            o.optJSONArray("fake")?.takeIf { it.length() > 0 }?.let { append(" · ⚠ إجابات مزيّفة لـ ${it.length()} اسم") }
            o.optJSONArray("ips")?.takeIf { it.length() > 0 }?.let { append(" · ${it.length()} عنوان حقيقي للجولة") }
        }
    }

    fun dnsIps(app: Context, netKey: String): List<String> =
        dnsResult(app, netKey)?.optJSONArray("ips")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    fun cfstResult(app: Context, netKey: String): JSONObject? =
        sp(app).getString("cfst_$netKey", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun cfstFresh(app: Context, netKey: String) =
        cfstResult(app, netKey)?.let { System.currentTimeMillis() - it.optLong("at") < CFST_TTL } == true

    /** CloudflareSpeedTest على [port]: أسرع عناوين Cloudflare على الشبكة دي (بتتحفظ 24 ساعة) */
    suspend fun cfstRun(app: Context, netKey: String, port: Int): JSONObject? = withContext(Dispatchers.IO) {
        val l = ToolBox.cfScan(app, port) ?: return@withContext null
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("ip", it.ip).put("ms", it.ms)) }
        val o = JSONObject().put("at", System.currentTimeMillis()).put("port", port).put("ips", a)
        // 2.72 (#5): ولا عنوان ردّ = غالباً النت واقع أو المنفذ مقفول كله — مابنحفظش (وإلا كان هيتخطّى 24 ساعة على الفاضي)
        if (l.isEmpty()) {
            // 2.75.2: «مالقاش» بيتفتكر ساعة (كان بيتعاد كل جولة ويصرف 3 ميجا كل مرة)
            sp(app).edit().putLong("cfst_empty_$netKey", System.currentTimeMillis()).apply()
            AppLog.w(TAG, "فحص Cloudflare: لم يردّ أي عنوان على المنفذ $port — لن يُعاد قبل ساعة على هذه الشبكة")
            return@withContext o.put("unsaved", true)
        }
        sp(app).edit().remove("cfst_empty_$netKey").apply()
        sp(app).edit().putString("cfst_$netKey", o.toString()).apply()
        o
    }

    /** 2.75.2: آخر تشغيل مالقاش حاجة من أقل من ساعة */
    fun cfstEmptyRecently(app: Context, netKey: String): Boolean =
        System.currentTimeMillis() - sp(app).getLong("cfst_empty_$netKey", 0) < 60 * 60_000L

    fun cfstIps(app: Context, netKey: String): List<String> =
        cfstResult(app, netKey)?.optJSONArray("ips")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("ip") } }.orEmpty()

    fun cfstLine(o: JSONObject?): String {
        val a = o?.optJSONArray("ips") ?: return ""
        if (a.length() == 0) return "فحص Cloudflare: لم يجد عنواناً سريعاً على المنفذ ${o.optInt("port")}" +
            (if (o.optBoolean("unsaved")) " (لن يُعاد قبل ساعة)" else "")
        return "فحص Cloudflare: ${a.length()} عنوان على منفذ ${o.optInt("port")} (أسرعهم ${a.optJSONObject(0)?.optInt("ms")} ms)"
    }

    // ---------- مساعدات ----------

    private fun domain(app: Context): String? =
        CredentialsRepository(app).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim()

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun sp(app: Context) = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
}
