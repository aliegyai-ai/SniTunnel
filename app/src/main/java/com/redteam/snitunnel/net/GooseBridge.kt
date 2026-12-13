package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * GooseRelay: بيشغّل goose-client (مبني جوه التطبيق كـ libgooseclient.so) كعملية فرعية.
 * goose-client بيفتح SOCKS5 على socksPort، وكل الترافيك بيتبعت HTTPS لـ Google
 * (SNI www.google.com) → Apps Script بتاعك → goose-server على السيرفر (بورت 9443).
 * يعني الموبايل مابيكلّمش غير Google — حتى لو Cloudflare وIP السيرفر محجوبين.
 *
 * التطبيق مستثنى من الـ VPN، والعملية الفرعية بنفس الـ UID، فمش محتاجين protect.
 */
class GooseBridge(
    private val nativeLibDir: String,
    private val workDir: String,
    private val socksPort: Int,
    /** Deployment IDs بتاعة Apps Script (بتبدأ بـ AKfycb) — مفصولين بسطر أو فاصلة */
    private val scriptIds: String,
    /** 64 حرف hex — لازم يطابق tunnel_key اللي على السيرفر */
    private val tunnelKey: String,
    /** IP بتاع Google اللي هنتصل بيه */
    private val googleHost: String = DEFAULT_GOOGLE_HOST,
    /** SNI واحد أو أكتر مفصولين بفاصلة */
    private val sni: String = DEFAULT_SNI
) {
    companion object {
        private const val TAG = "GOOSE"
        const val DEFAULT_GOOGLE_HOST = "216.239.38.120"
        const val DEFAULT_SNI = "www.google.com, mail.google.com, accounts.google.com"

        fun parseIds(raw: String): List<String> =
            raw.split(Regex("[\\s,;]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        /** ترجمة سبب فشل الفحص المسبق لخطوة واضحة بالعربي (من رسائل internal/carrier/diagnose.go) */
        fun explain(raw: String): String {
            val r = raw.lowercase()
            val ar = when {
                "returned http 404" in r -> "الـ Deployment ID غلط أو مش منشور. في Apps Script: Deploy → New deployment، وانسخ الـ ID الجديد."
                "is not public" in r -> "الـ Deployment مش عام. Deploy → Manage deployments → تعديل → Who has access = Anyone."
                "outdated" in r || "protocol mismatch" in r && "apps script" in r -> "Code.gs قديم. الصق goose-Code.gs تاني واعمل New deployment."
                "aes key mismatch" in r -> "الـ tunnel_key مش مطابق للسيرفر. انسخه تاني من آخر goose-setup.sh."
                "vps unreachable" in r || "vps may be unreachable" in r -> "Apps Script مش واصل للسيرفر على 9443. اتأكد إن goose-server شغّال (systemctl status goose-relay) وإن IP السيرفر في Code.gs صح."
                "cannot reach apps script" in r -> "مش قادر أوصل لـ Google من الشبكة دي. جرّب Google IP تاني في Advanced (أي 216.239.x.120)."
                "server protocol mismatch" in r || "outdated goose-server" in r -> "نسخة goose-server قديمة. شغّل goose-setup.sh تاني على السيرفر."
                "quota" in r -> "الـ Deployment خلّص حصته اليومية من Google. ضيف Deployment تاني من حساب Google تاني."
                else -> null
            }
            return ar ?: raw
        }

        /** رسالة خطأ بالعربي لو الإعداد ناقص، أو null لو تمام */
        fun validate(scriptIds: String, tunnelKey: String): String? {
            val ids = parseIds(scriptIds)
            return when {
                ids.isEmpty() -> "حط Deployment ID بتاع Apps Script (بيبدأ بـ AKfycb)"
                ids.any { !it.startsWith("AKfycb") } ->
                    "الـ Deployment ID لازم يبدأ بـ AKfycb — غالباً نسخت Script ID بدل Deployment ID (Deploy → Manage deployments)"
                !tunnelKey.trim().matches(Regex("[0-9a-fA-F]{64}")) ->
                    "الـ tunnel_key لازم يكون 64 حرف hex — انسخه من آخر سطور goose-setup.sh على السيرفر"
                else -> null
            }
        }
    }

    @Volatile private var process: Process? = null
    @Volatile var lastError: String? = null
        private set
    /** نتيجة الفحص المسبق لو فشل (Apps Script / السيرفر / المفتاح) */
    @Volatile var preflight: String? = null
        private set

    fun isAlive(): Boolean = process?.isAlive == true

    /** آخر سطور قالها goose-client — بتتسجّل لو العملية وقفت عشان نعرف السبب */
    private val tail = java.util.ArrayDeque<String>()
    private fun remember(line: String) = synchronized(tail) {
        tail.addLast(body(line)); while (tail.size > 10) tail.removeFirst()
    }
    private fun tailText(): String = synchronized(tail) { tail.joinToString(" | ") }

    /** البورت فاضي؟ (النسخة القديمة سابته) */
    private fun portFree(): Boolean = try {
        java.net.ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", socksPort)) }; true
    } catch (_: Exception) { false }

    fun diag(): String = "google=$googleHost ids=${parseIds(scriptIds).size} port=$socksPort alive=${isAlive()} err=${lastError ?: "-"}"

    fun configJson(): String {
        val ids = JSONArray()
        parseIds(scriptIds).forEachIndexed { i, id ->
            // كل deployment ليه حصة يومية — لو ضفت أكتر من حساب Google حطهم بحسابات مختلفة
            ids.put(JSONObject().put("id", id).put("account", "acct-${i + 1}"))
        }
        val snis = JSONArray()
        sni.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("www.google.com") }.forEach { snis.put(it) }
        return JSONObject()
            .put("socks_host", "127.0.0.1")
            .put("socks_port", socksPort)
            .put("google_host", googleHost.trim().ifBlank { DEFAULT_GOOGLE_HOST })
            .put("sni", snis)
            .put("script_keys", ids)
            .put("tunnel_key", tunnelKey.trim().lowercase())
            // كل deployment لوحده = slot واحد أحسن؛ اتنين وأكتر = 2 (الافتراضي)
            .put("idle_slots_per_bucket", if (parseIds(scriptIds).size <= 1) 1 else 2)
            .put("coalesce_step_ms", 20)
            .toString(2)
    }

    /** بيشيل "10:08:54  CLIENT  INFO    " من أول السطر */
    private fun body(line: String) = line.replace(Regex("^\\d{2}:\\d{2}:\\d{2}\\s+\\S+\\s+\\S+\\s+"), "").trim()

    /** بيشغّل العميل ويستنى بورت SOCKS يفتح */
    /** المهلة 28 ثانية: goose-client بيعمل فحص مسبق (لحد 20 ثانية) قبل ما يفتح SOCKS */
    fun start(readyTimeoutMs: Int = 28000) {
        val bin = File(nativeLibDir, "libgooseclient.so")
        require(bin.exists()) { "libgooseclient.so missing | مكوّن GooseRelay مش موجود في النسخة دي أو المعالج ده. حدّث التطبيق." }
        validate(scriptIds, tunnelKey)?.let { throw IllegalArgumentException(it) }

        val dir = File(workDir.ifBlank { nativeLibDir }, "goose").apply { mkdirs() }
        val cfgFile = File(dir, "client_config_$socksPort.json")
        cfgFile.writeText(configJson())

        // لو نسخة قديمة لسه ماسكة البورت، الجديدة هتقفل فوراً — نستنى لحد 3 ثواني يفضى
        val freeBy = System.currentTimeMillis() + 3000
        while (!portFree() && System.currentTimeMillis() < freeBy) Thread.sleep(150)
        if (!portFree()) throw IOException("بورت $socksPort لسه مشغول بنسخة قديمة من goose-client")
        synchronized(tail) { tail.clear() }

        AppLog.i(TAG, "تشغيل goose-client → Google $googleHost (${parseIds(scriptIds).size} deployment) على 127.0.0.1:$socksPort")
        val pb = ProcessBuilder(bin.absolutePath, "-config", cfgFile.absolutePath)
        pb.redirectErrorStream(true)
        pb.directory(dir)
        pb.environment()["HOME"] = dir.absolutePath
        pb.environment()["NO_COLOR"] = "1"
        val proc = pb.start()
        process = proc

        var inFail = false
        val failLines = mutableListOf<String>()
        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { raw ->
                        // بنشيل رسمة الوزّة وأكواد الألوان
                        val line = raw.replace(Regex("\u001B\\[[0-9;]*m"), "").trim()
                        if (line.isNotBlank() && line.any { it.isLetterOrDigit() && it.code < 0x2800 }) {
                            AppLog.i(TAG, "goose: $line")
                            remember(line)
                            when {
                                line.contains("pre-flight FAILED") -> { inFail = true; failLines.clear() }
                                line.contains("continuing anyway") || line.contains("pre-flight OK") -> {
                                    if (inFail) preflight = "GooseRelay: " + explain(failLines.joinToString(" "))
                                    if (line.contains("pre-flight OK")) preflight = null
                                    inFail = false
                                }
                                inFail -> failLines += body(line)
                            }
                            when {
                                preflight != null && !inFail -> lastError = preflight
                                line.contains("ERROR") || line.contains("fatal", true) -> lastError = body(line)
                                line.contains("HTTP 404") || line.contains("key mismatch", true) -> lastError = body(line)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        // لما العملية تقف: نسجّل كود الخروج وآخر كلامها
        Thread {
            try {
                val code = proc.waitFor()
                Thread.sleep(200)   // نسيب قارئ السجل يلحق آخر السطور
                if (process === proc) {
                    val killed = if (code == 137 || code == 9 || code == 143) " — غالباً أندرويد قفله (توفير بطارية/عمليات في الخلفية)" else ""
                    lastError = "goose-client وقف (exit=$code$killed)" + tailText().takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                    AppLog.w(TAG, lastError!!)
                }
            } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 300) }
                // نتأكد إن النسخة الجديدة هي اللي فاتحة البورت وفضلت عايشة ثانية
                Thread.sleep(1000)
                if (!proc.isAlive) break
                AppLog.i(TAG, "goose-client جاهز على 127.0.0.1:$socksPort" + (preflight?.let { " — تحذير: $it" } ?: ""))
                return
            } catch (_: Exception) {
                if (!proc.isAlive) break
                Thread.sleep(150)
            }
        }
        Thread.sleep(300)
        val why = lastError ?: tailText().ifBlank { "بدون رسالة" }
        stop()
        throw IOException(if (!proc.isAlive) "goose-client وقف فجأة — $why" else "goose-client ماستجابش — $why")
    }

    /** إيقاف نضيف: نستنى العملية تقفل فعلاً (وتسيب البورت) قبل ما نرجع */
    fun stop() {
        val p = process ?: return
        process = null
        try {
            p.destroy()
            val until = System.currentTimeMillis() + 3000
            while (p.isAlive && System.currentTimeMillis() < until) Thread.sleep(100)
        } catch (_: Exception) {}
    }
}
