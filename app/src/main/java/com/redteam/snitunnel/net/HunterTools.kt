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
 *  4) السيرفر شاهد: من جوه النفق بيشغّل tcpdump على السيرفر، والموبايل بيخبط على بورتاته مباشرة —
 *     فبنعرف لكل بورت: وصل؟ ولا اتقفل في السكة؟ الـ IP بتاعك مابيتحفظش في أي حتة.
 *  5) صحة السيرفر: الخدمات شغالة؟ البورتات فاتحة؟ + آخر تقرير Lynis، وNmap وNuclei على السيرفر (لو متثبّتين).
 *
 * كل ده من غير ما يثبّت حاجة على السيرفر — التثبيت بيحصل بس من شاشة أمان السيرفر بعد ما توافق.
 * لا IP السيرفر ولا IP الموبايل بيتحفظ: النتايج كلها بورتات وحالات بس.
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

    /** [cfHost]: عنوان Cloudflare اتأكدنا إنه بيرد (من فحص البورتات) — لفحص الشهادة بـ Nmap */
    suspend fun netCheck(app: Context, netKey: String, cfHost: String?): JSONObject = withContext(Dispatchers.IO) {
        val m = runCatching { NetworkDoctor.forHunter(app) }.getOrElse {
            AppLog.w(TAG, "طبيب الشبكة ماكملش", it); emptyMap()
        }
        val o = JSONObject().put("at", System.currentTimeMillis())
        m.forEach { (k, v) -> o.put(k, v.name) }
        val domain = domain(app)
        if (cfHost != null && domain != null && NmapRunner.available(app)) {
            val issuer = runCatching { NmapRunner.certIssuer(app, cfHost, domain) }.getOrNull()
            if (issuer != null) {
                val known = KNOWN_CA.any { issuer.lowercase().contains(it) }
                o.put("mitm", !known)
                if (!known) AppLog.w(TAG, "شهادة غريبة على Cloudflare: $issuer — غالباً في حد بيفك TLS على الشبكة دي")
            }
            o.put("nmap", true)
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
        val w = witness(app, netKey)
        w?.optJSONObject("udp")?.let { u ->
            if (u.optString("443") == "BLOCKED") out["hy"] = "UDP 443 بيتقفل في السكة (السيرفر ماشافهوش)"
            if (u.optString("51443") == "BLOCKED") out["awg"] = "UDP 51443 بيتقفل في السكة"
            if (u.optString("53") == "BLOCKED") out["hy53"] = "UDP 53 بيتقفل في السكة"
        }
        val h = health(app, serverKey)
        if (h != null && System.currentTimeMillis() - h.optLong("at") < HEALTH_MAX_AGE) {
            val units = h.optJSONObject("units") ?: JSONObject()
            fun down(u: String) = units.optString(u).let { it.isNotEmpty() && it != "active" }
            fun up(u: String) = units.optString(u) == "active"
            if (down("hysteria-server")) out["hy"] = "Hysteria2 واقف على السيرفر"
            if (down("awg-quick@awg0")) out["awg"] = "AmneziaWG واقف على السيرفر"
            if (h.optString("ipfwd") == "0") out["awg"] = "تمرير IP مقفول على السيرفر (AWG محتاجه)"
            if (down("goose-relay")) out["goose"] = "GooseRelay واقف على السيرفر"
            val xrays = listOf("xray", "xray-xhttp", "xray-reality", "ws-bridge", "ws80").filter { units.has(it) }
            val webs = listOf("nginx", "caddy").filter { units.has(it) }
            if ((xrays.isNotEmpty() && xrays.none(::up)) || (webs.isNotEmpty() && webs.none(::up)))
                out["cf"] = "خدمة Cloudflare على السيرفر واقفة"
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

    /** فلتر Nmap لـ SimilarFinder: بيسيب بس العناوين اللي فيها 443 أو 80 مفتوح. null = Nmap مش متاح */
    fun nmapPrefilter(app: Context): ((List<String>) -> Set<String>?)? {
        if (!NmapRunner.available(app)) return null
        return { ips ->
            NmapRunner.openPorts(app, ips, listOf(443, 80), timeoutSec = 30)
                ?.filterValues { it.values.any { o -> o } }?.keys
        }
    }

    // ---------- 4 و5) بعد النجاح: السيرفر من جوه النفق ----------

    data class After(val backups: Int, val healthLine: String, val witnessLine: String)

    /**
     * بيشتغل بعد ما الصيّاد ينجح والـ VPN يوصل. مرة لكل شبكة كل 6 ساعات.
     * [host]: العنوان الناجح لو كان عنوان Cloudflare (للاحتياطي). [serverIp]: في الذاكرة بس.
     */
    suspend fun afterWin(app: Context, group: ServerGroup, netKey: String, host: String?, serverIp: String,
                         onBytes: (Long) -> Unit, onLine: (String) -> Unit): After? = withContext(Dispatchers.IO) {
        val last = sp(app).getLong("after_$netKey", 0L)
        if (System.currentTimeMillis() - last < AFTER_EVERY) return@withContext null
        sp(app).edit().putLong("after_$netKey", System.currentTimeMillis()).apply()
        // 2) احتياطي
        var backups = 0
        if (host != null && AddressPool.v4(host) != null) {
            onLine("بيدوّر على عناوين احتياطي جنب $host…")
            val r = runCatching { SimilarFinder.find(app, host, prefilter = nmapPrefilter(app)) }.getOrNull()
            if (r != null) {
                backups = r.server.size
                onBytes(r.tried * 40_000L)
                AppLog.i(TAG, "احتياطي: ${r.server.size} عنوان شغّال من ${r.tried}")
            }
        }
        // 4 و5) السيرفر
        var hLine = ""; var wLine = ""
        val sh = openThroughTunnel(app, group, serverIp)
        if (sh == null) {
            hLine = "السيرفر: ماقدرتش أدخل عليه من النفق (لوحة السيرفر محتاجة تسجيل دخول مرة)"
        } else try {
            onLine("بيكشف على السيرفر من جوه النفق…")
            val h = runCatching { readHealth(sh) }.getOrNull()
            if (h != null) {
                sp(app).edit().putString("health_${group.key}", h.toString()).apply()
                hLine = healthLine(h)
                runCatching { refreshTools(sh, h) }
            }
            onBytes(20_000)
            if (AddressPool.v4(serverIp) != null) {
                onLine("السيرفر شاهد: بيجرّب بورتاته مباشرة…")
                val w = runCatching { witnessRun(sh, serverIp) }.getOrNull()
                if (w != null) {
                    sp(app).edit().putString("wit_$netKey", w.toString()).apply()
                    wLine = witnessLine(w)
                }
                onBytes(15_000)
            }
        } finally { runCatching { sh.close() } }
        AppLog.i(TAG, "بعد النجاح: احتياطي $backups · $hLine · $wLine")
        After(backups, hLine, wLine)
    }

    /** قبل الجولة: لو على واي فاي وآخر كشف على السيرفر قديم، بيحاول يدخل على السيرفر من طريق لوحة السيرفر العادي (25 ثانية بالكتير) */
    suspend fun healthBeforeHunt(app: Context, group: ServerGroup) = withContext(Dispatchers.IO) {
        val h = health(app, group.key)
        if (h != null && System.currentTimeMillis() - h.optLong("at") < 60 * 60_000L) return@withContext
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (cm == null || cm.isActiveNetworkMetered) return@withContext   // على الداتا: آخر نتيجة محفوظة بس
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
            val sh = ServerShell(resolved, user, pass, key, nativeLibDir = app.applicationInfo.nativeLibraryDir)
            try {
                sh.connect()
                if (!sh.restricted) readHealth(sh)?.let {
                    sp(app).edit().putString("health_${group.key}", it.toString()).apply()
                    AppLog.i(TAG, "كشف السيرفر قبل الجولة: ${healthLine(it)}")
                }
            } catch (e: Exception) {
                AppLog.i(TAG, "كشف السيرفر قبل الجولة ماكملش (هنكمّل بآخر نتيجة): ${e.message}")
            } finally { runCatching { sh.close() } }
        }
    }

    private fun sshProfile(group: ServerGroup): ServerProfile? =
        group.profiles.firstOrNull { it.protocol.sshMode != null && !it.protocol.isDnstt }

    /** SSH للسيرفر من جوه النفق (SOCKS 127.0.0.1:1080): على IP السيرفر، أو 127.0.0.1 لو بصمة السيرفر محفوظة */
    private fun openThroughTunnel(app: Context, group: ServerGroup, serverIp: String): ServerShell? {
        val ssh = sshProfile(group) ?: return null
        val (user, pass) = AwgFetch.savedLogin(app, ssh.id)
        val key = PanelKey.get(app)
        if (pass.isBlank() && key == null) return null
        val targets = buildList {
            if (AddressPool.v4(serverIp) != null) add(serverIp to 22)
            if (ssh.hostKeyFingerprint.isNotBlank()) add("127.0.0.1" to 22)
        }
        for (t in targets) {
            val sh = ServerShell(ssh, user, pass, key, viaSocks = t)
            try {
                sh.connect()
                if (sh.restricted) { sh.close(); return null }
                return sh
            } catch (e: Exception) {
                runCatching { sh.close() }
                AppLog.i(TAG, "الدخول على السيرفر من النفق ماشتغلش: ${ServerShell.explain(e, user, key != null)}")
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
        echo '#HAVE'; command -v nmap >/dev/null 2>&1 && echo nmap; [ -x $TOOLS_DIR/nuclei ] && echo nuclei; command -v tcpdump >/dev/null 2>&1 && echo tcpdump; true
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

    private fun arr(o: JSONObject, k: String): List<String> =
        o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    fun healthLine(h: JSONObject?): String {
        if (h == null) return ""
        val units = h.optJSONObject("units") ?: JSONObject()
        val down = units.keys().asSequence().filter { units.optString(it) != "active" }.toList()
        return buildString {
            append("السيرفر: ")
            append(if (down.isEmpty()) "كل الخدمات شغّالة (${units.length()})" else "واقف: ${down.joinToString(" ")}")
            if (h.optString("tcpfwd") == "no") append(" · ⚠ تمرير SSH مقفول")
            if (h.optString("ipfwd") == "0") append(" · ⚠ تمرير IP مقفول")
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
        if (age in 0 until 6 * 3600) return
        val cmd = buildString {
            append("mkdir -p $HDIR; IP=\$(hostname -I | awk '{print \$1}'); [ -n \"\$IP\" ] || exit 0; ")
            if ("nmap" in have) append("timeout 300 nice -n 15 nmap -sT -sV -Pn -n --top-ports 200 -oG $HDIR/nmap.tmp \$IP >/dev/null 2>&1 && mv $HDIR/nmap.tmp $HDIR/nmap.gnmap; ")
            if ("nuclei" in have) append("[ -d $HDIR/tpl ] && HOME=$HDIR timeout 300 nice -n 15 $TOOLS_DIR/nuclei -duc -silent -nc -jsonl -t $HDIR/tpl -u \$IP:443 -o $HDIR/nuclei.tmp >/dev/null 2>&1; [ -f $HDIR/nuclei.tmp ] && mv $HDIR/nuclei.tmp $HDIR/nuclei.jsonl; ")
        }
        sh.execRoot("nohup sh -c ${q(cmd)} >/dev/null 2>&1 &", 10)
        AppLog.i(TAG, "Nmap/Nuclei اشتغلوا في الخلفية على السيرفر")
    }

    // ---------- 4) السيرفر شاهد ----------

    private val TCP_PORTS = listOf(22, 443, 9443)
    private val UDP_PORTS = listOf(443, 51443, 53)

    /**
     * tcpdump على السيرفر (لو موجود) وفي نفس الوقت الموبايل بيخبط على البورتات من الشبكة الحقيقية.
     * بورتين عشوائيين «علامة» عشان نعرف IP الموبايل العام من بين الزحمة (مابيتحفظش).
     * الحالة لكل بورت: OK (وصل ورجع رد) · NO_REPLY (وصل والرد اتقفل) · BLOCKED (ماوصلش) · ARRIVED (UDP وصل) · UNKNOWN.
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
        if (w.optString("missing") == "tcpdump") return "السيرفر شاهد: محتاج tcpdump على السيرفر (من شاشة أمان السيرفر)"
        fun sym(s: String) = when (s) { "OK", "ARRIVED" -> "✓"; "NO_REPLY" -> "↩✗"; "BLOCKED" -> "✗"; else -> "?" }
        val t = w.optJSONObject("tcp"); val u = w.optJSONObject("udp")
        return buildString {
            append("السيرفر شاف: ")
            t?.keys()?.asSequence()?.sortedBy { it.toInt() }?.forEach { append("TCP$it${sym(t.optString(it))} ") }
            u?.keys()?.asSequence()?.sortedBy { it.toInt() }?.forEach { append("UDP$it${sym(u.optString(it))} ") }
        }.trim()
    }

    // ---------- مساعدات ----------

    private fun domain(app: Context): String? =
        CredentialsRepository(app).loadAll().firstOrNull { it.domain.isNotBlank() }?.domain?.trim()

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun sp(app: Context) = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
}
