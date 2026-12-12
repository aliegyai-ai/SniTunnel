package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerCard
import com.redteam.snitunnel.profile.ServerCredentials
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

/**
 * المولّد الذكي: بيبني إعدادات الاتصال من الصفر من بطاقة السيرفر —
 * كل بروتوكول بيقدّمه السيرفر × عناوين الدفتر × البورتات اللي Cloudflare بيعدّيها × بايلودات بتتطوّر.
 */
object CardGen {
    private const val TAG = "CardGen"

    /** "عائلة" الإعداد — عشان نختار أحسن 3 من عائلات مختلفة (لو واحدة اتقفلت التانية تفضل) */
    fun family(p: ServerProfile): String = when {
        p.protocol == ProtocolType.SSH_DNSTT -> "dns"
        p.protocol == ProtocolType.GOOSE -> "goose"
        p.protocol.sshMode != null -> if (p.protocol.usesTls) "ssh-tls" else "ssh-http"
        p.vSecurity.equals("reality", true) -> "reality"
        p.vNetwork == "xhttp" -> "xhttp"
        else -> "${p.protocol.name.lowercase()}-${if (p.vSecurity.equals("none", true)) "http" else "tls"}"
    }

    /** بصمة التركيبة — بتتسجّل في ذاكرة الشبكة */
    fun signature(p: ServerProfile): String = when {
        p.protocol.isXray -> "${family(p)}|${p.vServer}|${p.vPort}" + if (p.vFragment) "|frag" else ""
        p.protocol.sshMode != null -> "${family(p)}|${p.plProxy.ifBlank { "${p.plHost}:${p.plPort}" }}|${p.plPayload.hashCode()}"
        else -> family(p)
    }

    // ───────────────────────── القوالب ─────────────────────────

    data class Flags(val cf443: Boolean, val cf80: Boolean, val direct: Boolean, val dns: Boolean)

    /** قوالب Xray (من غير عنوان/بورت لسه) */
    fun xrayTemplates(cred: ServerCredentials, card: ServerCard, f: Flags): List<ServerProfile> {
        val d = card.domain
        val base = ServerProfile(name = "gen", credId = cred.id, serverIp = card.ip, vHost = d, vSni = d,
            username = cred.sshUser, password = cred.sshPass, hostKeyFingerprint = cred.hostKey, vMux = true)
        val out = mutableListOf<ServerProfile>()
        fun both(p: ServerProfile) {
            if (f.cf443) out += p.copy(vSecurity = "tls", vPort = 443)
            if (f.cf80) out += p.copy(vSecurity = "none", vPort = 80)
        }
        card.vless?.let { both(base.copy(protocol = ProtocolType.VLESS, vUuid = it.secret, vPath = it.path, vNetwork = "ws")) }
        card.trojan?.let { if (f.cf443) out += base.copy(protocol = ProtocolType.TROJAN, vPassword = it.secret, vPath = it.path,
            vNetwork = "ws", vSecurity = "tls", vPort = 443) }
        card.vmess?.let { both(base.copy(protocol = ProtocolType.VMESS, vUuid = it.secret, vPath = it.path, vNetwork = "ws")) }
        card.ss?.let { both(base.copy(protocol = ProtocolType.SHADOWSOCKS, ssPassword = it.secret, vSsPath = it.path, vNetwork = "ws")) }
        card.xhttp?.let { if (f.cf443) out += base.copy(protocol = ProtocolType.VLESS, vUuid = it.uuid, vPath = it.path,
            vNetwork = "xhttp", vSecurity = "tls", vPort = 443, vMux = false) }
        // نسخة Fragment من كل قالب TLS — لو الشبكة بتقرا الـ SNI وتقطع
        out += out.filter { it.vSecurity == "tls" }.map { it.copy(vFragment = true) }
        return out
    }

    fun realityTemplate(cred: ServerCredentials, card: ServerCard): ServerProfile? = card.reality?.let { r ->
        ServerProfile(name = "gen", protocol = ProtocolType.VLESS, credId = cred.id, serverIp = card.ip,
            vServer = card.ip, vPort = r.port, vUuid = r.uuid, vNetwork = "tcp", vSecurity = "reality",
            vFlow = "xtls-rprx-vision", vSni = r.sni, vHost = r.sni, vPbk = r.pbk, vSid = r.sid, vFp = "chrome",
            vMux = false, username = cred.sshUser, password = cred.sshPass)
    }?.takeIf { card.ip.isNotBlank() }

    fun dnsTemplate(cred: ServerCredentials, card: ServerCard): ServerProfile? = card.dns?.let { n ->
        ServerProfile(name = "gen", protocol = ProtocolType.SSH_DNSTT, credId = cred.id,
            username = cred.sshUser, password = cred.sshPass, hostKeyFingerprint = cred.hostKey,
            dnsttNameserver = n.domain, dnsttPubkey = n.pubkey, dnsttResolver = "auto",
            plUdpgwPort = card.ssh?.udpgw ?: 7300)
    }?.takeIf { cred.sshUser.isNotBlank() && cred.sshPass.isNotBlank() }

    // ───────────────────────── البايلود المتطوّر ─────────────────────────

    /** الجيل الأول: قوالب Payload Lab (من غير CONNECT) */
    private val SEEDS: List<String> = PayloadLab.TEMPLATES.map { it.body }.filter { !it.startsWith("CONNECT") }

    /** تعديلات صغيرة على بايلود ناجح — الجيل التاني */
    fun mutate(p: String): List<String> {
        val end = "[crlf][crlf]"
        fun addHeader(h: String) = if (p.contains(h.substringBefore(':') + ":", true)) null
            else p.substring(0, p.lastIndexOf(end)) + "[crlf]$h" + end
        return listOfNotNull(
            addHeader("Connection: Upgrade"),
            addHeader("User-Agent: [ua]"),
            if (p.startsWith("GET / ")) p.replaceFirst("GET / ", "GET /?ed=2048 ") else null,
            if (p.contains("Upgrade: websocket")) p.replace("Upgrade: websocket", "Upgrade: WebSocket") else null,
            addHeader("Cache-Control: no-cache")
        ).filter { it != p && it.endsWith(end) }.distinct()
    }

    data class PayloadHit(val payload: String, val ms: Long)

    /**
     * يطوّر البايلود على عنوان وبورت معيّنين: يجرّب البذور، وبعدين يعدّل في أحسن 2 ويجرّب التعديلات.
     * الاختبار بيتأكد إن سيرفر SSH ردّ فعلاً (مش بس إن الاتصال اتفتح).
     */
    suspend fun evolvePayloads(domain: String, address: String, port: Int, tls: Boolean,
                               onTry: () -> Unit = {}): List<PayloadHit> = coroutineScope {
        val sem = Semaphore(4)
        suspend fun tryAll(list: List<String>): List<PayloadHit> = list.map { pl ->
            async(Dispatchers.IO) { sem.withPermit {
                val r = runCatching { PayloadLab.run(labConfig(domain, address, port, tls, pl)) }.getOrNull()
                onTry()
                if (r != null && r.ok && !r.sshBanner.isNullOrBlank()) PayloadHit(pl, r.totalMs) else null
            } }
        }.awaitAll().filterNotNull()

        val gen0 = tryAll(SEEDS).sortedBy { it.ms }
        if (gen0.isEmpty()) return@coroutineScope emptyList()
        val gen1 = tryAll(gen0.take(2).flatMap { mutate(it.payload) }.filter { m -> gen0.none { it.payload == m } })
        (gen0 + gen1).sortedBy { it.ms }.distinctBy { it.payload }.also {
            AppLog.i(TAG, "بايلود على $address:$port tls=$tls — جيل0 ${gen0.size} نجح، جيل1 ${gen1.size} نجح")
        }
    }

    /**
     * HTTP (80…): TCP لعنوان Cloudflare كـ proxy، والبايلود عادي و Host = دومينك ([host]).
     * TLS (443…): TCP لعنوان Cloudflare مباشرة + TLS بـ SNI دومينك، والبايلود جوه TLS —
     * والـ Host مكتوب صراحةً (لأن [host] هنا هيبقى عنوان IP وCloudflare هيرفضه).
     * (في وضع proxy البايلود بيتبعت قبل TLS، فماينفعش مع 443.)
     */
    fun labConfig(domain: String, address: String, port: Int, tls: Boolean, payload: String) =
        if (tls) LabConfig(host = address, port = port, proxy = "", useProxy = false, usePayload = true, useTls = true,
            sni = domain, tlsVersion = "DEFAULT", payload = payload.replace("[host]", domain))
        else LabConfig(host = domain, port = port, proxy = "$address:$port", useProxy = true, usePayload = true, useTls = false,
            sni = domain, tlsVersion = "DEFAULT", payload = payload)

    fun sshTemplate(cred: ServerCredentials, card: ServerCard, address: String, port: Int, tls: Boolean, payload: String): ServerProfile {
        val base = ServerProfile(name = "gen", credId = cred.id, serverIp = card.ip, username = cred.sshUser, password = cred.sshPass,
            hostKeyFingerprint = cred.hostKey, plSni = card.domain, plUdpgwPort = card.ssh?.udpgw ?: 7300)
        return if (tls) base.copy(protocol = ProtocolType.SSH_TLS_PAYLOAD, plHost = address, plPort = port,
                plProxy = "", plPayload = payload.replace("[host]", card.domain))
            else base.copy(protocol = ProtocolType.SSH_PAYLOAD, plHost = card.domain, plPort = port,
                plProxy = "$address:$port", plPayload = payload)
    }

    // ───────────────────────── ذاكرة الشبكة ─────────────────────────

    private const val PREF = "autogen"
    private const val WEEK = 7 * 24 * 3600_000L

    private fun mem(ctx: Context, net: String): JSONObject = try {
        JSONObject(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("m_$net", "{}")!!)
    } catch (_: Exception) { JSONObject() }

    /** تركيبة فشلت مرتين على الشبكة دي في آخر أسبوع → نفوّتها (إلا في الفحص الكامل) */
    fun shouldSkip(ctx: Context, net: String, sig: String): Boolean {
        val o = mem(ctx, net).optJSONObject(sig) ?: return false
        return o.optInt("f") >= 2 && System.currentTimeMillis() - o.optLong("at") < WEEK
    }

    @Synchronized
    fun remember(ctx: Context, net: String, results: Map<String, Boolean>) {
        val m = mem(ctx, net); val now = System.currentTimeMillis()
        results.forEach { (sig, ok) ->
            val o = m.optJSONObject(sig) ?: JSONObject()
            if (ok) o.put("f", 0).put("ok", o.optInt("ok") + 1) else o.put("f", o.optInt("f") + 1)
            m.put(sig, o.put("at", now))
        }
        // نشيل القديم عشان الملف مايكبرش
        m.keys().asSequence().toList().forEach { k -> if (now - (m.optJSONObject(k)?.optLong("at") ?: 0) > 4 * WEEK) m.remove(k) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("m_$net", m.toString()).apply()
    }

    fun forget(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
}
