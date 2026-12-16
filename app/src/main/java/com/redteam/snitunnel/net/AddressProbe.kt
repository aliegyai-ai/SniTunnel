package com.redteam.snitunnel.net

import com.redteam.snitunnel.net.payload.EngineResult
import com.redteam.snitunnel.net.payload.Outcome
import com.redteam.snitunnel.net.payload.PayloadEngine

/**
 * الفحص الحقيقي لعنوان: بنبعت طلب WebSocket من خلال العنوان لسيرفرك، والعنوان يتحسب شغّال
 * بس لو بانر SSH رجع من سيرفرك (يعني الطريق رايح وجاي فعلاً).
 *
 * - SERVER  = سيرفرك رد (أخضر)
 * - CF_ONLY = Cloudflare (أو المشغّل) بيرد بس الطلب مش واصل لسيرفرك (أصفر) — والسبب في [Result.reason]
 * - DEAD    = مقطوع أو مفيش رد (أحمر)
 */
object AddressProbe {
    enum class Verdict { SERVER, CF_ONLY, DEAD }

    data class Result(
        val verdict: Verdict,
        val ms: Long?,
        val reason: String,
        /** المنفذ اللي نجح (443 أو 80) */
        val port: Int? = null,
        /** مركز بيانات Cloudflare اللي رد (من cf-ray) — مثلاً MRS */
        val colo: String = ""
    ) {
        val ok get() = verdict == Verdict.SERVER
    }

    const val WS_PAYLOAD = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"

    /** نتيجة محاولة واحدة → حكم */
    internal fun classify(r: EngineResult): Verdict = when (r.outcome) {
        Outcome.REACHED_SSH -> Verdict.SERVER
        Outcome.CF_ERROR, Outcome.REJECTED, Outcome.HTTP_OK, Outcome.CARRIER_PAGE -> Verdict.CF_ONLY
        // المصافحة نجحت بس محدش رد على الطلب: Cloudflare موجود والطريق لسيرفرك مقفول
        Outcome.TIMEOUT, Outcome.RESET, Outcome.ERROR ->
            if (r.phases.any { it.name == "TLS" && it.ok }) Verdict.CF_ONLY else Verdict.DEAD
        Outcome.TLS_FAIL, Outcome.TCP_FAIL, Outcome.DNS_FAIL -> Verdict.DEAD
    }

    internal fun reasonOf(r: EngineResult, port: Int): String = when (r.outcome) {
        Outcome.CF_ERROR -> "Cloudflare رد ${r.code ?: "52x"} — غير واصل إلى خادمك"
        Outcome.REJECTED -> "رُفض (${r.code ?: "?"}) على $port"
        Outcome.HTTP_OK -> "رد ${r.code ?: "HTTP"} من غير SSH"
        Outcome.CARRIER_PAGE -> "المشغّل خطف الطلب (صفحته)"
        Outcome.TIMEOUT -> if (r.phases.any { it.name == "TLS" && it.ok }) "لا يصل إلى خادمك (نجحت المصافحة لكن لم يصل أي رد)" else "لا يصل إلى خادمك (لا يوجد رد)"
        Outcome.RESET -> "أُغلق الاتصال فجأة"
        else -> r.verdict
    }

    /** "cf-ray: 8f1a2b3c4d5e6f70-MRS" → MRS */
    internal fun coloOf(headers: String?): String =
        Regex("(?im)^cf-ray:\\s*\\S+-([A-Z]{3})\\s*$").find(headers ?: "")?.groupValues?.get(1) ?: ""

    /**
     * يفحص [host] لسيرفرك [domain]. [preferPort] = المنفذ اللي يتجرّب الأول (443 أو 80) —
     * مفيد للعناوين الشبيهة بعنوان نجح على منفذ معيّن.
     */
    fun real(
        host: String, domain: String, preferPort: Int = 80,
        engine: PayloadEngine = PayloadEngine(null, connectTimeoutMs = 3500, readTimeoutMs = 4500, bannerTimeoutMs = 3500),
        ports: (Int) -> Int = { it }
    ): Result {
        val order = if (preferPort == 80) listOf(80, 443) else listOf(443, 80)
        var best: Pair<EngineResult, Int>? = null
        for (p in order) {
            val tls = p == 443
            val r = engine.run(PayloadEngine.Request(
                tcpHost = host, tcpPort = ports(p), sshHost = domain, sshPort = p,
                payload = WS_PAYLOAD, useProxy = !tls, useTls = tls, sni = domain))
            val v = classify(r)
            if (v == Verdict.SERVER)
                return Result(Verdict.SERVER, r.totalMs, "خادمك رد على $p", p, coloOf(r.headers))
            // نحتفظ بأوضح رد (أصفر أحسن من أحمر)
            if (best == null || (v == Verdict.CF_ONLY && classify(best.first) != Verdict.CF_ONLY)) best = r to p
            // لو مفيش TCP خالص على أول منفذ، التاني غالباً هيفشل برضه — بس بنجرّبه (فودافون أحياناً بتقفل 443 بس)
        }
        val (r, p) = best!!
        val v = classify(r)
        return Result(v, if (v == Verdict.CF_ONLY) r.totalMs else null, reasonOf(r, p), null, coloOf(r.headers))
    }

    // ───────────────────────── كـ SNI ─────────────────────────

    /**
     * نتيجة اختبار اسم كـ SNI: state = "ok" (عدّى ووصل لسيرفرك) | "blocked" (الاتصال اتقطع بعد الاسم)
     * | "fail" (عدّى بس مفيش SSH — مشكلة في السيرفر) | "ipdown" (IP السيرفر نفسه مش واصل — مالوش دعوة بالاسم)
     */
    data class SniResult(val state: String, val ms: Long?, val reason: String) {
        val ok get() = state == "ok"
    }

    /** IP السيرفر واصل على 443؟ (قبل ما نحكم على الأسماء) */
    fun ipReachable(ip: String, port: Int = 443, timeoutMs: Int = 4000): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), timeoutMs) }; true
    } catch (_: Exception) { false }

    /**
     * الاسم كـ SNI: بنتصل بـ IP سيرفرك على 443 ونكتب في المصافحة [name] بدل اسم سيرفرك،
     * ونستنى بانر SSH (السيرفر بيبعت أي اسم غير دومينه لـ stunnel ← SSH).
     */
    fun sni(
        name: String, serverIp: String, port: Int = 443,
        engine: PayloadEngine = PayloadEngine(null, connectTimeoutMs = 4000, readTimeoutMs = 4500, bannerTimeoutMs = 4000),
        ports: (Int) -> Int = { it }
    ): SniResult {
        val r = engine.run(PayloadEngine.Request(
            tcpHost = serverIp, tcpPort = ports(port), sshHost = serverIp, sshPort = port,
            payload = "", useProxy = false, useTls = true, sni = name))
        val tcpOk = r.phases.any { it.name == "TCP" && it.ok }
        val tlsOk = r.phases.any { it.name == "TLS" && it.ok }
        return when {
            r.outcome == Outcome.REACHED_SSH -> SniResult("ok", r.totalMs, "عدّى ووصل لخادمك")
            !tcpOk -> SniResult("ipdown", null, "عنوان IP الخادم نفسه غير واصل — والمشكلة ليست في الاسم")
            !tlsOk -> SniResult("blocked", null, "انقطع الاتصال فور إرسال الاسم — غالباً هذا الاسم محجوب كاسم SNI")
            else -> SniResult("fail", r.totalMs, "مرّ الاسم لكن الخادم لم يُعد SSH — راجع stunnel على الخادم")
        }
    }
}
