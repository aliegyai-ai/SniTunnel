package com.redteam.snitunnel

import android.content.Context
import android.os.Build
import com.redteam.snitunnel.net.AddressBook
import com.redteam.snitunnel.net.ConnectionHunter
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.ui.components.displayAddress
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * تقرير شامل بضغطة واحدة: الشبكة، والحالة، والطرق ونتايجها هنا، وآخر محاولات مستكشف المسارات،
 * وآخر فحص للشبكة، وآخر فحص أمان للسيرفر، والسجل — في نص واحد ينفع يتلصق في أي نموذج ذكاء اصطناعي.
 *
 * قبل ما يطلع بيتشال منه: IP السيرفر، والدومين، واسم مستخدم SSH، وكل باسوورد أو UUID أو مفتاح
 * (أي قيمة في بيانات السيرفرات اسمها فيه pass/uuid/key/secret/token/pin/obfs/auth…)،
 * وأي UUID أو نص Base64 طويل في السجل.
 */
object FullReport {
    private const val PREF = "full_report"
    /** 2.98.1: أقل من 20000 (حد اللصق) بهامش — الإخفاء ([server-ip] بدل العنوان) ممكن يطوّل النص شوية */
    const val MAX_CHARS = 19000

    /** آخر تقرير لدكتور الشبكة (بيتحفظ من شاشة Network Doctor) */
    /** 2.99.9: آخر «تشخيص Cloudflare» */
    fun saveCfDiag(ctx: Context, text: String) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("cfdiag", text).apply()

    fun saveDoctor(ctx: Context, text: String) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("doctor", text).putLong("doctorAt", System.currentTimeMillis()).apply()

    private val SECRET_KEY = Regex("pass|uuid|key|secret|token|pin|obfs|auth|psk|priv|sig|cert|user", RegexOption.IGNORE_CASE)
    private val UUID_RE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val B64_RE = Regex("[A-Za-z0-9+/_=-]{32,}")

    private fun harvest(o: JSONObject, out: MutableSet<String>) {
        for (k in o.keys()) {
            when (val v = o.opt(k)) {
                is JSONObject -> harvest(v, out)
                is String -> if (v.length >= 4 && SECRET_KEY.containsMatchIn(k)) out += v.trim()
            }
        }
    }

    /** القيم اللي لازم تتشال + بديلها */
    private fun secrets(ctx: Context): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val creds = CredentialsRepository(ctx).loadAll()
        creds.forEach { c ->
            if (c.serverIp.isNotBlank()) out += c.serverIp.trim() to "[server-ip]"
            if (c.domain.isNotBlank()) out += c.domain.trim() to "[domain]"
        }
        val vals = mutableSetOf<String>()
        creds.forEach { harvest(it.toJson(), vals) }
        ProfileStore.get(ctx).profiles.value.forEach { harvest(it.toJson(), vals) }
        // كلمات عادية مش أسرار (زي اسم المستخدم tunnel) — لو اتعاملت كسر كانت بتمسح كلام عادي من التقرير
        val common = setOf("none", "auto", "true", "false", "default", "random", "chrome", "firefox", "safari",
            "tunnel", "ubuntu", "debian", "client", "server", "custom", "stream", "direct", "manual", "android")
        vals.filter { it.length >= 6 && it.lowercase() !in common }.forEach { out += it to "[secret]" }
        // الأطول الأول عشان مانقطعش قيمة جوه قيمة
        return out.distinctBy { it.first }.sortedByDescending { it.first.length }
    }

    /**
     * القيمة بتتشال بس لما تكون كلمة لوحدها، مش جزء من كلمة أكبر:
     * من غير كده قيمة فيها "Tunnel" كانت بتخلّي اسم التطبيق يطلع «Sni[secret]» (problems.md #18).
     */
    private fun wholeToken(v: String) =
        Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(v) + "(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)

    fun mask(ctx: Context, text: String): String {
        var t = text
        secrets(ctx).forEach { (v, r) -> t = wholeToken(v).replace(t, Regex.escapeReplacement(r)) }
        t = UUID_RE.replace(t, "[uuid]")
        t = B64_RE.replace(t, "[key]")
        return t
    }

    fun build(ctx: Context, withLogs: Boolean = true): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val (netKey, netLabel) = NetworkMemory.current(ctx)
        val store = ProfileStore.get(ctx)
        val profiles = store.profiles.value
        val active = profiles.firstOrNull { it.id == store.activeId.value }
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "?" }
        val raw = buildString {
            appendLine("=== تقرير SniTunnel ===")
            appendLine("النسخة: $ver · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("الوقت: ${fmt.format(Date())}")
            appendLine("الشبكة: $netLabel ($netKey)")
            appendLine()
            appendLine("--- الحالة ---")
            appendLine("الاتصال: ${VpnStateHolder.status.value} · ${VpnStateHolder.message.value}")
            appendLine(VpnStateHolder.stats.value.summary(System.currentTimeMillis()))
            active?.let { appendLine("الطريقة المختارة: ${it.name} · ${it.protocol.label} · ${it.displayAddress()}") }
            appendLine("وضع الاتصال: " + (store.pinned?.let { "📌 ثابت على ${it.name}" } ?: "تلقائي"))
            // 2.99.92 (#172): الأسماء الاحتياطية لـ Hysteria2 على الشبكة دي
            active?.takeIf { it.protocol.isHysteria }?.let { a ->
                val rows = runCatching { com.redteam.snitunnel.net.HyNames.rows(ctx, netKey, a) }.getOrDefault(emptyList())
                appendLine("أسماء Hysteria2 الاحتياطية هنا: " + if (rows.isEmpty()) "لا شيء بعد" else rows.take(6).joinToString(" | ") { "${it.first} (${it.second})" })
            }
            appendLine()
            // 2.99.59 (problems.md #120): ليه الاتصال بيموت والهاتف سايب
            appendLine("--- صحة التطبيق ---")
            runCatching {
                AppHealth.checks(ctx).forEach { appendLine((when (it.st) { AppHealth.St.OK -> "✓ "; AppHealth.St.BAD -> "✗ "; else -> "! " }) + it.title + (if (it.st == AppHealth.St.OK) "" else ": ${it.line}")) }
                AppHealth.exits(ctx).forEach { appendLine("أُغلق ${fmt.format(Date(it.at))}: ${it.why}") }
                appendLine(AppHealth.load(ctx))
            }
            appendLine()
            // 2.99.40 (problems.md #90): الأخطاء والتحذيرات مجمّعة — السجل تحت بيتقصّ من أقدمه، فالأخطاء القديمة كانت بتضيع من التقرير
            run {
                val now = System.currentTimeMillis()
                val lines = AppLog.entries.value.filter { it.level != LogLevel.INFO }.map {
                    com.redteam.snitunnel.net.RouteMath.Line(it.time, it.level == LogLevel.ERROR, it.tag, it.msg)
                }
                val since = now - 24 * 3_600_000L
                val g = com.redteam.snitunnel.net.RouteMath.groups(lines, since)
                val oldest = AppLog.entries.value.firstOrNull()?.time ?: now
                val hm = SimpleDateFormat("HH:mm", Locale.US)
                appendLine("--- الأخطاء والتحذيرات — آخر 24 ساعة (مجمّعة) ---")
                val hourAgo = now - 3_600_000L
                val e1 = lines.count { it.error && it.time >= hourAgo }; val w1 = lines.count { !it.error && it.time >= hourAgo }
                val e24 = g.filter { it.error }.sumOf { it.count }; val w24 = g.filter { !it.error }.sumOf { it.count }
                appendLine("آخر ساعة: $e1 خطأ · $w1 تحذير | آخر 24 ساعة: $e24 خطأ · $w24 تحذير" +
                    if (oldest > since) " (السجل المحفوظ يبدأ ${fmt.format(Date(oldest))})" else "")
                if (g.isEmpty()) appendLine("لا شيء")
                val errs = g.filter { it.error }.take(10); val warns = g.filter { !it.error }.take(8)
                (errs + warns).forEach { x ->
                    appendLine("• ${if (x.error) "خطأ" else "تحذير"} · ${x.tag} · ×${x.count} · آخرها ${hm.format(Date(x.lastAt))}: ${x.example}")
                }
                val more = g.size - errs.size - warns.size
                if (more > 0) appendLine("… و$more نوع آخر")
                appendLine()
            }
            appendLine("--- الطرق على هذه الشبكة ---")
            val st = NetworkMemory.stats(ctx, netKey)
            // النتيجة بالكلام (مش ✓1 ✗1 ~0) عشان العربي والأرقام مايتلخبطوش في السطر،
            // وعلامة LRM قبل الـ ms عشان الرقم مايتشدّش للكلام العربي اللي قبله (problems.md #19)
            profiles.forEach { p ->
                val s = st[p.id]
                appendLine("• ${p.name} [${p.protocol.label}] ${p.displayAddress()} → " +
                    (if (s == null || !s.tried) "لم تُجرَّب" else "نجح ${s.ok} · فشل ${s.fail} · انقطع ${s.drops} · \u200E${s.avgConnectMs}ms") +
                    // 2.99.40 (#90): البديل التلقائي بيتخطّاها لحد التاريخ ده
                    (if (s != null && com.redteam.snitunnel.net.RouteMath.isDead(s.ok, s.fail, s.lastFailAt, System.currentTimeMillis()))
                        " · لا تعمل هنا (تُتخطّى حتى ${fmt.format(Date(com.redteam.snitunnel.net.RouteMath.deadUntil(s.lastFailAt)))})" else ""))
            }
            // 2.99.60 (problems.md #121): «طرقي» زي ما هي ظاهرة + آخر «قِس الفرق»
            appendLine()
            runCatching { appendLine(com.redteam.snitunnel.net.MyWays.report(ctx)) }
            com.redteam.snitunnel.net.TeamGain.load(ctx, netKey)?.let { g ->
                appendLine("طريق واحد أم ${g.ways} معاً (${fmt.format(Date(g.at))}): ${"%.1f".format(Locale.US, g.one)} مقابل ${"%.1f".format(Locale.US, g.all)} Mbps${if (g.parallel) " مع التنزيل المتوازي" else ""}")
            }
            // 2.99.94 (problems.md #174): «جلستان معاً»
            AppSettings(ctx).let { s -> if (s.dualMode != com.redteam.snitunnel.net.DualMode.OFF) appendLine("جلستان معاً: ${s.dualMode} · منع الرجوع=${s.dualStrict}" + (com.redteam.snitunnel.net.DualBridge.view.value?.let { v ->
                " · النشطة=${v.active} · 1: ${v.one.st} ${com.redteam.snitunnel.formatBytes(v.one.bytes)} · 2: ${v.two.st} ${com.redteam.snitunnel.formatBytes(v.two.bytes)} · ${v.note}" } ?: " · غير متصل")) }
            // 2.99.68 (problems.md #132): السرب وصل لكام، وليه وقف
            if (AppSettings(ctx).swarmOn) appendLine("السرب" + (com.redteam.snitunnel.net.TeamBridge.view.value?.swarm?.let { " (الآن): ${it.report()}" }
                ?: com.redteam.snitunnel.net.TeamBridge.lastSwarm?.let { (at, v) -> " (${fmt.format(Date(at))}): ${v.report()}" } ?: ": مفعّل، ولم يعمل بعد منذ فتح التطبيق"))
            val hunt = ConnectionHunter.state.value
            if (hunt.serverKey.isNotBlank()) {
                appendLine()
                appendLine("--- مستكشف المسارات ---")
                appendLine("${hunt.status} · جولة ${hunt.round} · ${hunt.tried} تجربة · ${"%.1f".format(Locale.US, hunt.bytes / 1048576.0)} ميغابايت" +
                    (hunt.winner?.let { " · الفايز: $it" } ?: "") + (hunt.error?.let { " · خطأ: $it" } ?: ""))
                hunt.recent.forEach { a -> appendLine("  ${if (a.ok) "✓" else "✗"} [${a.stage}] ${a.label}${if (a.note.isNotBlank()) " — " + a.note else ""}") }
                if (hunt.checkedRoutes > 0) appendLine("الطرق المحفوظة: ${hunt.liveRoutes} من ${hunt.checkedRoutes} تعمل الآن")   // 2.99.53
                if (hunt.preCheck.isNotBlank()) appendLine(hunt.preCheck)
                // 2.89: قفلات/فتحات Cloudflare على الشبكة دي (آخر 24 ساعة)
                // 2.93: + «آخر نجاح» — السطر كان بيبيّن القفل بس (الفتح بيتسجّل بس لو كان فيه حكم قفل شغّال وقتها)
                run {
                    val flips = com.redteam.snitunnel.net.ConnectionHunter.cfFlips(ctx, netKey)
                    val okAt = com.redteam.snitunnel.net.ConnectionHunter.cfLastOk(ctx, netKey)
                    val okTxt = if (okAt <= 0) "" else java.text.SimpleDateFormat(
                        if (System.currentTimeMillis() - okAt < 24 * 3600_000L) "HH:mm" else "MM-dd HH:mm", java.util.Locale.US
                    ).format(java.util.Date(okAt))
                    if (flips.isNotBlank() || okTxt.isNotEmpty())
                        appendLine("Cloudflare (قفل ✗ / فتح ✓): ${flips.ifBlank { "—" }}" + if (okTxt.isNotEmpty()) " · آخر نجاح: $okTxt" else "")
                }
                if (hunt.tools.isNotBlank()) appendLine(hunt.tools)
            }
            // 2.99.62 (problems.md #123): رقم الهاتف على الشبكة بيفرق؟ والمشاركة
            runCatching { com.redteam.snitunnel.net.CellNumber.report(ctx, com.redteam.snitunnel.net.HuntMap.cellNet(ctx)) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { appendLine(); appendLine(it) }
            com.redteam.snitunnel.net.TunnelShare.state.value.takeIf { it.on }?.let { appendLine("شارك النفق: ${it.addrs.size} عنوان · ${it.devices} أجهزة" + if (it.error.isBlank()) "" else " · ${it.error}") }
            // 2.99.61 (problems.md #122): كل محطة وصلت لفين
            runCatching { com.redteam.snitunnel.net.HuntMap.report(ctx, com.redteam.snitunnel.net.MyServer.credId(ctx)) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { appendLine(); appendLine(it) }
            com.redteam.snitunnel.net.WifiHunter.report(ctx, netKey).takeIf { it.isNotBlank() }?.let { appendLine(); appendLine(it) }
            // 2.71: حالة كل أداة (✓ اشتغلت · ✗ فشلت · — مش موجودة · · اتخطّت)
            com.redteam.snitunnel.net.ToolBox.Log.lines().takeIf { it.isNotEmpty() }?.let { l ->
                appendLine()
                appendLine("--- أدوات مستكشف المسارات ---")
                l.forEach { appendLine(it) }
            }
            appendLine()
            appendLine("--- التقليم (الاستخدام على الهاتف) ---")   // 2.99.48
            runCatching {
                UsageMeter.reportLines(ctx, com.redteam.snitunnel.ui.screens.lab.LAB_TOOLS.associate { it.route to it.title },
                    com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.value.map { it.id to it.name })
            }.getOrDefault(emptyList()).forEach { appendLine(it) }
            appendLine()
            appendLine("--- دفتر العناوين ---")
            val counts = AddressBook.items.value.groupingBy { AddressBook.displayHealth(it, netKey) }.eachCount()
            appendLine(counts.entries.sortedByDescending { it.key.rank }.joinToString(" · ") { "${it.key}: ${it.value}" })
            val prefs = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            prefs.getString("doctor", null)?.let {
                appendLine()
                appendLine("--- آخر فحص للشبكة (${fmt.format(Date(prefs.getLong("doctorAt", 0)))}) ---")
                appendLine(it.trim())
            }
            com.redteam.snitunnel.net.CfIps.summary()?.let {
                appendLine()
                appendLine("--- عناوين Cloudflare على هذه الشبكة ---")
                appendLine(it)
            }
            appendLine()
            appendLine("--- حاجب الإعلانات ---")
            appendLine(com.redteam.snitunnel.net.AdBlock.summary())
            com.redteam.snitunnel.net.CfSaver.summary()?.let {
                appendLine()
                appendLine("--- وضع التوفير على طرق Cloudflare ---")
                appendLine(it)
            }
            // 2.99.36: آخر «مكان الحجب» على الشبكة الحالية
            com.redteam.snitunnel.net.CensorLocator.last(ctx)?.let {
                appendLine()
                appendLine("--- آخر مكان الحجب ---")
                appendLine(com.redteam.snitunnel.net.CensorLocator.text(it).trim())
            }
            // 2.99.50: المحقّق على الشبكة الحالية
            com.redteam.snitunnel.net.Investigator.report(ctx, NetworkMemory.current(ctx).first)?.let {
                appendLine()
                appendLine("--- المحقّق ---")
                appendLine(it)
            }
            prefs.getString("cfdiag", null)?.let {
                appendLine()
                appendLine("--- آخر تشخيص Cloudflare ---")
                appendLine(it.trim())
            }
            // 2.85: آخر قياس للمحرّكات (المرحلة 0 من خطة Rust)
            com.redteam.snitunnel.net.EngineBench.history(ctx).firstOrNull()?.let {
                appendLine()
                appendLine("--- آخر قياس للمحرّكات ---")
                appendLine(com.redteam.snitunnel.net.EngineBench.text(it).trim())
            }
            com.redteam.snitunnel.net.SecurityHistory.lastSummary(ctx)?.let {
                appendLine()
                appendLine("--- أمان الخادم (آخر فحص Lynis) ---")
                appendLine(it.trim())
            }
            com.redteam.snitunnel.net.SecurityHistory.lastPortsSummary(ctx)?.let {
                appendLine()
                appendLine("--- أمان الخادم (آخر فحص منافذ من الجوال) ---")
                appendLine(it.trim())
            }
            // 2.72: عمر التركيبات على الشبكة دي والاحتياطي
            // 2.99.22 (problems.md #72): أسماء يوتيوب لـ Reality على الشبكة دي (بترتيب التجربة)
            com.redteam.snitunnel.net.RealitySni.reportLines(ctx, netKey).takeIf { it.isNotEmpty() }?.let { l ->
                appendLine()
                appendLine("--- Reality: الأسماء على هذه الشبكة (بترتيب التجربة) ---")
                l.forEach { appendLine(it) }
            }
            com.redteam.snitunnel.net.ComboLife.reportLines(ctx, netKey).takeIf { it.isNotEmpty() }?.let { l ->
                appendLine()
                appendLine("--- التركيبات على هذه الشبكة (عمرها والاحتياطي) ---")
                l.forEach { appendLine(it) }
            }
            // 2.72: آخر أخطاء أدوات السيرفر بأسبابها
            com.redteam.snitunnel.net.ServerFail.recent(ctx).takeIf { it.isNotEmpty() }?.let { l ->
                appendLine()
                appendLine("--- آخر أخطاء أدوات الخادم ---")
                l.take(10).forEach { e -> appendLine("${fmt.format(Date(e.at))} · ${e.tool} · ${e.step}: ${e.reason}") }
            }
            if (withLogs) {
                appendLine()
                appendLine("--- السجل (أحدث السطور، حتى 200) ---")
            }
        }
        val head = mask(ctx, raw)
        if (!withLogs) return head
        // 2.98.1: اللصق في المحادثة بيقطع عند 20000 حرف — فالتقرير كله بيفضل تحت MAX_CHARS، والسجل هو اللي بيتقصّ من أقدمه
        // (التقرير قبل كده كان بيتقطع من آخره، فأحدث السطور — اللي فيها سبب المشكلة — كانت بتروح)
        return head + mask(ctx, AppLog.dump(onlyProblems = false, maxLines = 200, maxChars = (MAX_CHARS - head.length).coerceAtLeast(3000)))
    }
}
