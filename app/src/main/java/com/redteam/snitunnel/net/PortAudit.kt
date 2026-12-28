package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.LynisAudit.Severity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * فحص المنافذ من الموبايل (خطة «أمان السيرفر» — الخطوة 2).
 *
 * من غير Nmap: بنفتح اتصال TCP عادي على كل منفذ (زي فحص المرحلة 1 في مستكشف المسارات) — لو ردّ يبقى مفتوح من بره.
 * UDP مالوش فحص بالطريقة دي (المنفذ المفتوح غالباً مابيردّش)، فبنعرف UDP من `ss` على السيرفر بس.
 *
 * - المنافذ المتوقعة = جدول HANDOFF قسم 3 (اللي النفق محتاجها).
 * - منافذ داخلية = المفروض تبقى جوه السيرفر بس (127.0.0.1).
 * - منافذ خطيرة = قواعد بيانات ولوحات تحكم وبروكسي مفتوح — لو اتفتحت من بره أي حد يقدر يجرّب عليها.
 * - أمر `ss` على السيرفر قراءة بس، وبيقولنا أنهي برنامج فاتح المنفذ.
 *
 * الـ IP مابيتحفظش في التقرير ولا في السجل (الريبو عام والتقرير الشامل بيتبعت).
 */
object PortAudit {

    data class Known(val name: String, val sev: Severity, val why: String)

    /** TCP اللي النفق محتاجه (HANDOFF قسم 3) */
    val EXPECTED_TCP: Map<Int, String> = linkedMapOf(
        22 to "SSH", 80 to "HTTP (ws80 / Cloudflare)", 443 to "SSH-TLS + توزيع SNI (nginx)",
        2443 to "Reality (لو 443 مشغول)", 8443 to "WebSocket (Caddy) / Cloudflare HTTPS", 9443 to "GooseRelay",
        8080 to "Cloudflare HTTP", 8880 to "Cloudflare HTTP", 2052 to "Cloudflare HTTP", 2082 to "Cloudflare HTTP",
        2086 to "Cloudflare HTTP", 2095 to "Cloudflare HTTP", 2053 to "Cloudflare HTTPS", 2083 to "Cloudflare HTTPS",
        2087 to "Cloudflare HTTPS", 2096 to "Cloudflare HTTPS"
    )

    /** UDP اللي النفق محتاجه: Hysteria2 (443 و53 بعد dnstt-to-hy2) وAmneziaWG (51443) */
    val EXPECTED_UDP: Set<Int> = setOf(443, 53, 51443)

    /** المفروض تبقى جوه السيرفر بس */
    val INTERNAL: Map<Int, Known> = mapOf(
        4443 to Known("stunnel الداخلي", Severity.MEDIUM, "يجب أن يستمع stunnel داخل الخادم فقط ويوصل إليه nginx."),
        1080 to Known("hev-socks5-server", Severity.HIGH, "وكيل SOCKS مفتوح للجميع — يمكن لأي شخص استخدام خادمك كوكيل."),
        7300 to Known("badvpn-udpgw", Severity.MEDIUM, "يجب أن يكون udpgw محلياً فقط (يصل إليه النفق من داخل SSH)."),
        10085 to Known("Xray API", Severity.HIGH, "واجهة تحكم Xray — إن كانت مفتوحة فيستطيع أي شخص التحكم في الإعدادات.")
    )

    /** منافذ خطيرة لو مفتوحة من بره */
    val RISKY: Map<Int, Known> = mapOf(
        21 to Known("FTP", Severity.HIGH, "FTP يرسل كلمة المرور بلا تشفير."),
        23 to Known("Telnet", Severity.HIGH, "Telnet دخول من غير تشفير."),
        25 to Known("SMTP (بريد)", Severity.MEDIUM, "خادم بريد مفتوح ممكن يتستغل لإرسال سبام."),
        110 to Known("POP3", Severity.MEDIUM, "بريد من غير تشفير."),
        111 to Known("rpcbind", Severity.MEDIUM, "خدمة قديمة تُستغل في هجمات التضخيم."),
        135 to Known("Windows RPC", Severity.HIGH, "خدمة ويندوز لا حاجة إليها على خادم لينكس."),
        139 to Known("NetBIOS", Severity.HIGH, "مشاركة ملفات ويندوز."),
        445 to Known("SMB", Severity.HIGH, "مشاركة ملفات — من أكثر المنافذ تعرّضاً للهجوم."),
        2375 to Known("Docker API", Severity.HIGH, "واجهة Docker من غير تشفير = تحكم كامل في الخادم."),
        2376 to Known("Docker API (TLS)", Severity.HIGH, "واجهة Docker مفتوحة من الخارج."),
        3000 to Known("لوحة ويب (3000)", Severity.MEDIUM, "غالباً لوحة تحكم أو تطبيق تجريبي."),
        3306 to Known("MySQL", Severity.HIGH, "قاعدة بيانات مفتوحة من الخارج."),
        3389 to Known("RDP", Severity.HIGH, "سطح مكتب بعيد."),
        5000 to Known("لوحة ويب (5000)", Severity.MEDIUM, "غالباً لوحة تحكم أو تطبيق تجريبي."),
        5432 to Known("PostgreSQL", Severity.HIGH, "قاعدة بيانات مفتوحة من الخارج."),
        5900 to Known("VNC", Severity.HIGH, "سطح مكتب بعيد، غالباً بكلمة مرور ضعيف."),
        6379 to Known("Redis", Severity.HIGH, "Redis من غير كلمة مرور افتراضياً."),
        8000 to Known("لوحة ويب (8000)", Severity.MEDIUM, "غالباً لوحة تحكم أو تطبيق تجريبي."),
        8888 to Known("لوحة ويب (8888)", Severity.MEDIUM, "غالباً لوحة تحكم أو تطبيق تجريبي."),
        9000 to Known("لوحة ويب (9000)", Severity.MEDIUM, "غالباً لوحة تحكم (Portainer وغيره)."),
        9090 to Known("لوحة ويب (9090)", Severity.MEDIUM, "غالباً لوحة تحكم (Cockpit/Prometheus)."),
        9200 to Known("Elasticsearch", Severity.HIGH, "قاعدة بيانات مفتوحة من الخارج."),
        10000 to Known("Webmin", Severity.HIGH, "لوحة تحكم كاملة في الخادم."),
        11211 to Known("Memcached", Severity.HIGH, "تُستغل في هجمات التضخيم."),
        27017 to Known("MongoDB", Severity.HIGH, "قاعدة بيانات مفتوحة من الخارج.")
    )

    // ───────────────────────── أوامر السيرفر (قراءة بس) ─────────────────────────

    /**
     * عنوان السيرفر العام (من جدول التوجيه — مابيبعتش ولا حزمة لبره) + المنافذ اللي بيسمع عليها.
     * `ip route get` بيقول العنوان اللي السيرفر بيطلع بيه، وعلى Contabo ده هو الـ IP العام.
     */
    fun listenCmd() =
        "echo \"IP \$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.* src \\([0-9.]*\\).*/\\1/p' | head -n 1)\"; " +
        "echo ---TCP; ss -Htlnp 2>/dev/null | head -n 200; echo ---UDP; ss -Hulnp 2>/dev/null | head -n 200; true"

    data class Listener(val udp: Boolean, val addr: String, val port: Int, val proc: String) {
        /** بيسمع على كل العناوين أو على عنوان مش محلي */
        val public: Boolean get() = !(addr.startsWith("127.") || addr == "::1" || addr == "[::1]" || addr.startsWith("[::ffff:127."))
    }

    data class Server(val ip: String?, val listeners: List<Listener>)

    private val USERS = Regex("""users:\(\("([^"]+)"""")

    fun parseServer(out: String): Server {
        var ip: String? = null
        var udp = false
        val l = ArrayList<Listener>()
        for (raw in out.lines()) {
            val line = raw.trim()
            when {
                line.startsWith("IP ") -> ip = line.removePrefix("IP ").trim().takeIf { AddressPool.v4(it) != null }
                line == "---TCP" -> udp = false
                line == "---UDP" -> udp = true
                line.isBlank() || line.startsWith("---") -> {}
                else -> {
                    // State Recv-Q Send-Q Local:Port Peer:Port [Process] — في UDP أول عمود ممكن يبقى UNCONN
                    val cols = line.split(Regex("\\s+"))
                    val local = cols.getOrNull(3) ?: continue
                    val port = local.substringAfterLast(':').toIntOrNull() ?: continue
                    val addr = local.substringBeforeLast(':').substringBefore('%')
                    l += Listener(udp, addr, port, USERS.find(line)?.groupValues?.get(1).orEmpty())
                }
            }
        }
        return Server(ip, l.distinctBy { "${it.udp}|${it.addr}|${it.port}" })
    }

    // ───────────────────────── الفحص من الموبايل ─────────────────────────

    /** المنافذ اللي هتتفحص: المتوقعة + الداخلية + الخطيرة + أي TCP عام في `ss` */
    fun portsToScan(server: Server?): List<Int> =
        (EXPECTED_TCP.keys + INTERNAL.keys + RISKY.keys +
            server?.listeners.orEmpty().filter { !it.udp && it.public }.map { it.port })
            .filter { it in 1..65535 }.distinct().sorted().take(120)

    /** فتح اتصال TCP على كل منفذ (16 مع بعض) — بيرجّع المنافذ اللي ردّت */
    suspend fun scan(ip: String, ports: List<Int>, timeoutMs: Int = 1500, onProgress: (Int) -> Unit = {}): Set<Int> =
        withContext(Dispatchers.IO) {
            val gate = Semaphore(16)
            var done = 0
            coroutineScope {
                ports.map { p ->
                    async {
                        gate.withPermit {
                            val ok = AddressPool.check(ip, p, timeoutMs) != null
                            synchronized(this@PortAudit) { done++; onProgress(done) }
                            p.takeIf { ok }
                        }
                    }
                }.awaitAll().filterNotNull().toSet()
            }
        }

    // ───────────────────────── النتيجة ─────────────────────────

    data class Finding(val port: Int, val udp: Boolean, val sev: Severity, val title: String, val why: String,
                       val fix: String, val proc: String = "")

    data class Report(
        val date: String,
        val open: List<Int>,
        /** متوقعة ومش بترد من بره */
        val expectedClosed: List<Int>,
        val findings: List<Finding>,
        val scanned: Int
    ) {
        fun count(s: Severity) = findings.count { it.sev == s }

        fun summaryText(): String = buildString {
            appendLine("آخر فحص: $date · فُحص $scanned منفذ TCP")
            appendLine("مفتوحة من الخارج: ${open.joinToString(" ").ifBlank { "-" }}")
            if (expectedClosed.isNotEmpty()) appendLine("متوقعة ولا تردّ: ${expectedClosed.joinToString(" ")}")
            appendLine("خطير ${count(Severity.HIGH)} · متوسط ${count(Severity.MEDIUM)} · بسيط ${count(Severity.LOW)}")
            findings.forEach { f ->
                appendLine("  [${f.sev.label}] ${if (f.udp) "UDP" else "TCP"} ${f.port} ${f.title}${if (f.proc.isNotBlank()) " (${f.proc})" else ""}")
            }
        }.trimEnd()

        fun toJson(): JSONObject = JSONObject().put("date", date).put("scanned", scanned)
            .put("open", JSONArray(open)).put("expectedClosed", JSONArray(expectedClosed))
            .put("findings", JSONArray().apply {
                findings.forEach { f ->
                    put(JSONObject().put("port", f.port).put("udp", f.udp).put("sev", f.sev.name).put("title", f.title)
                        .put("why", f.why).put("fix", f.fix).put("proc", f.proc))
                }
            })

        companion object {
            fun fromJson(o: JSONObject): Report? = runCatching {
                fun ints(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getInt(it) } }.orEmpty()
                val fa = o.optJSONArray("findings") ?: JSONArray()
                Report(o.getString("date"), ints("open"), ints("expectedClosed"),
                    (0 until fa.length()).map { i ->
                        val f = fa.getJSONObject(i)
                        Finding(f.getInt("port"), f.optBoolean("udp"), Severity.valueOf(f.getString("sev")), f.optString("title"),
                            f.optString("why"), f.optString("fix"), f.optString("proc"))
                    }, o.optInt("scanned"))
            }.getOrNull()
        }
    }

    private fun tcpFix(port: Int) =
        "أغلقه من الجدار (ufw deny $port/tcp) أو اجعل البرنامج يستمع على 127.0.0.1 فقط. " +
        "تأكد أولاً أنه لا توجد طريقة اتصال تستخدمه، لأن إغلاق منفذ النفق يقطع الاتصال."

    private fun udpFix(port: Int) =
        "إن كنت لا تحتاج هذا البرنامج فأغلق المنفذ من الجدار (ufw deny $port/udp) أو أوقف الخدمة."

    /**
     * بيقارن اللي اتفتح من الموبايل باللي متوقع:
     * - داخلي أو خطير ومفتوح من بره ← خطير/متوسط حسب الجدول
     * - مفتوح ومش في الجدول ← متوسط
     * - UDP عام في `ss` ومش متوقع ← بسيط (مانقدرش نتأكد من بره)
     */
    fun analyze(date: String, scanned: List<Int>, open: Set<Int>, server: Server?): Report {
        val procOf = server?.listeners.orEmpty().filter { !it.udp }.associate { it.port to it.proc }
        val findings = ArrayList<Finding>()
        open.sorted().forEach { p ->
            val proc = procOf[p].orEmpty()
            when {
                p in EXPECTED_TCP -> {}
                p in INTERNAL -> INTERNAL.getValue(p).let { k ->
                    findings += Finding(p, false, k.sev, "${k.name} مفتوح من الخارج", k.why, tcpFix(p), proc) }
                p in RISKY -> RISKY.getValue(p).let { k ->
                    findings += Finding(p, false, k.sev, "${k.name} مفتوح من الخارج", k.why, tcpFix(p), proc) }
                else -> findings += Finding(p, false, Severity.MEDIUM, "منفذ مفتوح وليس في جدول الخادم",
                    "هذا المنفذ ليس من منافذ النفق. إن لم تعرفه فقد تكون خدمة ثبّتَّها ونسيتها.", tcpFix(p), proc)
            }
        }
        server?.listeners.orEmpty().filter { it.udp && it.public && it.port !in EXPECTED_UDP && it.port !in 20000..40000 }
            .distinctBy { it.port }.forEach { l ->
                val k = INTERNAL[l.port] ?: RISKY[l.port]
                findings += Finding(l.port, true, if (k?.sev == Severity.HIGH) Severity.MEDIUM else Severity.LOW,
                    "${k?.name ?: "برنامج"} يستقبل UDP من الخارج",
                    "لا يمكن فحص UDP من الجوال، فهذا من إفادة الخادم نفسه (ss) — وقد يكون الجدار مغلقه.", udpFix(l.port), l.proc)
            }
        val listening = server?.listeners.orEmpty().filter { !it.udp && it.public }.map { it.port }.toSet()
        // متوقعة ولا تردّ: بس اللي السيرفر بيسمع عليه فعلاً (غير كده الخدمة مش متسطّبة أصلاً)
        val expClosed = EXPECTED_TCP.keys.filter { it !in open && (server == null || it in listening) }.sorted()
        return Report(date, open.sorted(), expClosed,
            findings.sortedWith(compareByDescending<Finding> { it.sev.rank }.thenBy { it.port }), scanned.size)
    }
}
