package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.net.InvestigatorRules.Verdict
import com.redteam.snitunnel.profile.ServerGroup
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 2.99.50 — «المحقّق» (problems.md #100، docs/investigator-design.md — علي: «موافق، نفّذ المحقّق في 2.99.50»).
 *
 * قبل ما مستكشف المسارات يجرّب: رسايل صغيرة للخادم، وخدمة «الشاهد» عليه (server/witness.sh) بتقول إيه اللي وصل. من الفرق بيطلع نوع
 * الحجب، ومستكشف المسارات بيبدأ باللي بيعدّي منه ([InvestigatorRules]). البرنامج نفسه Go جوه libkeeper.so (native/witness).
 *  - بيشتغل أول جولة مستكشف المسارات بس (علي هو اللي بيشغّله)، ومرة كل 6 ساعات لكل شبكة.
 *  - المفتاح مشتق من UUID الخادم أو كلمة مرور Hysteria2، فمفيش حاجة تتنسخ بين الموبايل والخادم.
 *  - لو الشاهد مش متركّب ← مستكشف المسارات زي الأول بالظبط («الخادم شاهد» القديم).
 *  - لو صوت الشاهد مش واصل، التقرير بيتجاب بالدخول للخادم — دلوقتي، أو مع أول اتصال ناجح.
 */
object Investigator {
    private const val TAG = "Investigator"
    private const val BIN = "keeper"
    private const val TTL = 6 * 60 * 60_000L
    /** الشاهد بيفتكر 30 دقيقة */
    private const val KEEP_MS = 28 * 60_000L
    private const val CONTROL = "8.8.8.8:443"
    private const val WITNESS = "/usr/local/bin/snitunnel-witness"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var waiting: Job? = null

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("investigator", Context.MODE_PRIVATE)

    data class Found(val at: Long, val verdict: Verdict, val facts: String, val kb: Double, val sec: Double) {
        val line get() = InvestigatorRules.line(verdict)
        /** لسه ينفع نرتّب بيه */
        val fresh get() = System.currentTimeMillis() - at < TTL
        fun more(): String = buildString {
            appendLine("أرسل الهاتف تجارب صغيرة إلى خادمك، وقال الخادم ما الذي وصله منها:")
            appendLine()
            appendLine(InvestigatorRules.details(verdict, facts))
            appendLine()
            if (verdict.status == "unknown") appendLine("لا يوجد نوع حجب معروف يفسّر هذه النتائج، فلا يخمّن المحقّق.")
            appendLine("الحكم يغيّر ترتيب التجارب فقط، ولا يلغي أي طريقة. يُعاد كل 6 ساعات لكل شبكة عند تشغيل مستكشف المسارات.")
            append("استهلك $kb كيلوبايت في $sec ثانية.")
        }
    }

    fun last(ctx: Context, netKey: String): Found? = runCatching {
        val o = JSONObject(sp(ctx).getString("r_$netKey", null) ?: return null)
        val sets = ArrayList<Set<String>>()
        fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }.toSet()
        o.optJSONArray("rules")?.let { sets += strings(it) }
        o.optJSONArray("alts")?.let { a -> for (i in 0 until a.length()) sets += strings(a.getJSONArray(i)) }
        Found(o.getLong("at"), Verdict(o.optString("status"), sets, o.optString("name"), o.optInt("tcp", 443), o.optInt("udp", 443)),
            o.optString("facts"), o.optDouble("kb", 0.0), o.optDouble("sec", 0.0))
    }.getOrNull()

    /** الحكم اللي مستكشف المسارات يرتّب بيه دلوقتي (أو null) */
    fun verdict(ctx: Context, netKey: String): Verdict? =
        last(ctx, netKey)?.takeIf { it.fresh }?.verdict?.takeIf { it.usable }

    // ---------- المفتاح ----------

    private val UUID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

    /** نفس شرط الخادم (wire.go goodSecret): سر عشوائي طويل بس */
    private fun secrets(bases: List<ServerProfile>): List<String> =
        (bases.filter { it.protocol.isXray }.map { it.vUuid.trim() }.filter { UUID.matches(it) } +
            bases.filter { it.protocol.isHysteria }.map { it.hyPassword.trim() }.filter { it.length >= 16 }).distinct().take(2)

    private fun seenKey(secret: String) = "seen_" + MessageDigest.getInstance("SHA-256").digest(secret.toByteArray())
        .take(4).joinToString("") { "%02x".format(it) }

    // ---------- التحقيق ----------

    private fun json(o: ToolBox.Out?): JSONObject? =
        o?.out?.lineSequence()?.lastOrNull { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }

    /**
     * أول جولة على الشبكة. true = فيه نتيجة من المحقّق (أو بيستناها)، false = الشاهد مش موجود ← الطريقة القديمة.
     * [changedAt] = آخر مرة العقل رصد تغيّر في الحجب: نتيجة أقدم منه بتتعاد. [onLate] = التقرير وصل متأخر.
     */
    suspend fun beforeHunt(app: Context, group: ServerGroup, bases: List<ServerProfile>, netKey: String, serverIp: String,
                           changedAt: Long, onLate: () -> Unit): Boolean = withContext(Dispatchers.IO) {
        if (!ToolBox.has(app, BIN) || AddressPool.v4(serverIp) == null) return@withContext false
        last(app, netKey)?.let {
            if (it.verdict.status != "wait" && System.currentTimeMillis() - it.at < TTL && it.at > changedAt) return@withContext true
        }
        val keys = secrets(bases)
        if (keys.isEmpty()) return@withContext false
        val secret = keys.firstOrNull { sp(app).contains(seenKey(it)) }
            ?: keys.firstOrNull { k ->
                // أول مرة: «الشاهد موجود؟» بأقل من كيلو
                json(ToolBox.run(app, BIN, listOf("witness", "probe", "-hello", "-ip", serverIp), 12, env = mapOf("WITNESS_SECRET" to k)))
                    ?.optBoolean("seen") == true
            }
            // الشبكة قافلة كل حاجة لدرجة إن صوته مش واصل، بس كشف الخادم (SSH) قال إنه شغّال
            ?: keys.first().takeIf { HunterTools.hasWitness(app, group.key) } ?: return@withContext false
        sp(app).edit().putLong(seenKey(secret), System.currentTimeMillis()).apply()

        val reality = bases.firstOrNull { it.protocol.isXray && it.vSecurity.equals("reality", true) }?.let { RealitySni.pick(app, it, netKey) }
        val hy = bases.firstOrNull { it.protocol.isHysteria }
        val awg = bases.firstOrNull { it.protocol.isAwg }
        val quic = hy?.hySni?.trim().orEmpty().ifBlank { "www.youtube.com" }
        val name = reality?.vSni?.trim().orEmpty().ifBlank { quic }
        val tcp = reality?.vPort ?: 443
        val udp = hy?.hyPort?.takeIf { it != 53 } ?: 443
        val udpAlt = awg?.awgEndpoint?.substringAfterLast(':', "")?.toIntOrNull()?.takeIf { it != udp } ?: if (udp == 51443) 443 else 51443
        val state = File(app.cacheDir, "investigator_state.json")
        waiting?.cancel()
        val r = json(ToolBox.run(app, BIN, listOf("witness", "probe", "-ip", serverIp, "-tls", "$tcp",
            "-tls-alt", if (tcp == 5228) "443" else "5228", "-udp", "$udp", "-udp-alt", "$udpAlt", "-name", name,
            "-other", if (name.equals("www.microsoft.com", true)) "www.apple.com" else "www.microsoft.com",
            "-quic", quic, "-control", CONTROL, "-state", state.absolutePath), 80, env = mapOf("WITNESS_SECRET" to secret)))
            ?: return@withContext false
        if (r.optString("status") == "nonet") return@withContext true
        val pending = r.optBoolean("pending")
        // من غير الخادم مانعرفش: UDP ساكت عشان محجوب، ولا الخدمة نفسها واقفة؟ فمابنرتّبش بيه لحد ما التقرير ييجي
        if (pending) r.put("status", "wait")
        r.put("at", System.currentTimeMillis()).put("name", name).put("tcp", tcp).put("udp", udp)
        save(app, netKey, r)
        if (pending) {
            val sid = r.optString("sid")
            if (Regex("[0-9a-f]{8}").matches(sid)) waiting = scope.launch { late(app, group, serverIp, netKey, sid, secret, state, r, onLate) }
        }
        true
    }

    private fun save(app: Context, netKey: String, r: JSONObject) {
        sp(app).edit().putString("r_$netKey", r.toString()).apply()
        last(app, netKey)?.let { AppLog.i(TAG, "${it.line} [${r.optString("done")} · ${it.kb} كيلو · ${it.sec} ث]") }
    }

    /** تقرير الخادم بالدخول ليه: دلوقتي، ولو مانفعش مع أول اتصال ناجح (الشاهد بيفتكر 30 دقيقة) */
    private suspend fun late(app: Context, group: ServerGroup, serverIp: String, netKey: String, sid: String, secret: String,
                             state: File, first: JSONObject, onLate: () -> Unit) {
        withTimeoutOrNull(KEEP_MS) {
            val cmd = "$WITNESS report $sid 2>&1; true"
            var out = HunterTools.askServer(app, group, serverIp, cmd)
            while (out == null) {
                if (VpnStateHolder.status.value == VpnStatus.CONNECTED) delay(120_000)   // متصل والدخول فشل — بهدوء
                VpnStateHolder.status.first { it == VpnStatus.CONNECTED }
                delay(12_000)
                out = HunterTools.askServer(app, group, serverIp, cmd)
            }
            val rep = out.lineSequence().firstOrNull { it.startsWith("{") && it.contains("\"report\"") }
            if (rep == null) {
                AppLog.w(TAG, "المحقّق: خدمة الشاهد لا تعمل على الخادم")
                sp(app).edit().remove(seenKey(secret)).remove("r_$netKey").apply()
                onLate()
                return@withTimeoutOrNull
            }
            val j = json(ToolBox.run(app, BIN, listOf("witness", "judge", "-state", state.absolutePath, rep), 10)) ?: return@withTimeoutOrNull
            for (k in listOf("kb", "sec", "at", "name", "tcp", "udp")) j.put(k, first.opt(k))
            save(app, netKey, j)
            onLate()
        }
        state.delete()
    }

    /** للتقرير الشامل */
    fun report(ctx: Context, netKey: String): String? = last(ctx, netKey)?.let {
        "${it.line}\n${InvestigatorRules.details(it.verdict, it.facts)}\nخام: ${it.facts}\nقبل ${(System.currentTimeMillis() - it.at) / 60_000} دقيقة" +
            ConnectionHunter.twinReport(ctx, netKey)?.let { t -> "\n$t" }.orEmpty()
    }
}
