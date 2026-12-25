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
 * كل بروتوكول بيقدّمه السيرفر × عناوين الدفتر × المنافذ اللي Cloudflare بيعدّيها × بايلودات بتتطوّر.
 */
object CardGen {
    private const val TAG = "CardGen"

    /** "عائلة" الإعداد — عشان نختار أحسن 3 من عائلات مختلفة (لو واحدة اتقفلت التانية تفضل) */
    fun family(p: ServerProfile): String = when {
        p.protocol == ProtocolType.SSH_DNSTT -> "dns"
        p.protocol == ProtocolType.GOOSE -> "goose"
        p.protocol == ProtocolType.TOR -> "tor"
        p.protocol == ProtocolType.HYSTERIA2 -> "hysteria"
        p.protocol == ProtocolType.AMNEZIAWG -> "amneziawg"
        p.protocol.sshMode != null -> if (p.protocol.usesTls) "ssh-tls" else "ssh-http"
        p.vSecurity.equals("reality", true) -> "reality"
        p.vNetwork == "xhttp" && p.vAlpn.trim() == "h3" -> "xhttp-h3"   // 2.99.8: UDP (QUIC) — طريق مختلف عن XHTTP على TCP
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

    /** قوالب Xray (من غير عنوان/منفذ لسه) */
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
        // 2.99.8 (علي: «موافق»): نفس XHTTP بس على HTTP/3 — QUIC بشكل Chrome لعنوان Cloudflare (443 بس، ومن غير Fragment).
        // الخادم مش محتاج تغيير: Cloudflare بيكلّمه على HTTP/2 أو 1.1، وHTTP/3 شغّال على النطاق (اتأكد 2026-12-18)
        card.xhttp?.let { if (f.cf443) out += base.copy(protocol = ProtocolType.VLESS, vUuid = it.uuid, vPath = it.path,
            vNetwork = "xhttp", vSecurity = "tls", vPort = 443, vMux = false, vAlpn = "h3") }
        return out
    }

    fun realityTemplate(cred: ServerCredentials, card: ServerCard): ServerProfile? = card.reality?.let { r ->
        ServerProfile(name = "gen", protocol = ProtocolType.VLESS, credId = cred.id, serverIp = card.ip,
            vServer = card.ip, vPort = r.port, vUuid = r.uuid, vNetwork = "tcp", vSecurity = "reality",
            vFlow = "xtls-rprx-vision", vSni = r.sni, vHost = r.sni, vPbk = r.pbk, vSid = r.sid, vFp = "chrome",
            vMux = false, username = cred.sshUser, password = cred.sshPass)
    }?.takeIf { card.ip.isNotBlank() }

    /** 2.99.74: DNSTT من البطاقة (الملاذ الأخير) — محتاج حساب النفق والدومين المفوّض ومفتاحه العام */
    fun dnsttTemplate(cred: ServerCredentials, card: ServerCard): ServerProfile? = card.dns
        ?.takeIf { it.engine == "dnstt" && it.domain.isNotBlank() && it.pubkey.isNotBlank() && cred.sshUser.isNotBlank() }
        ?.let { d ->
            ServerProfile(name = "gen", protocol = ProtocolType.SSH_DNSTT, credId = cred.id, serverIp = card.ip,
                username = cred.sshUser, password = cred.sshPass, hostKeyFingerprint = cred.hostKey,
                plUdpgwPort = card.ssh?.udpgw ?: 7300, dnsttNameserver = d.domain, dnsttPubkey = d.pubkey)
        }

    // ───────────────────────── البايلود المتطوّر ─────────────────────────

    /** الجيل الأول: قوالب Payload Lab (من غير CONNECT) */
    private val SEEDS: List<String> = PayloadLab.TEMPLATES.map { it.body }.filter { !it.startsWith("CONNECT") }

    data class PayloadHit(val payload: String, val ms: Long)

    /**
     * يطوّر البايلود على عنوان ومنفذ معيّنين بالمطوّر الجيني (أجيال + تزاوج + تعديلات + إعادة اختبار الأحسن).
     * بيبدأ من أحسن بايلودات اتحفظت للشبكة دي من قبل (لو memory متبعتة)، وبيحفظ الأحسن في الآخر.
     * النجاح = سيرفر SSH ردّ فعلاً (بانر SSH)، مش بس إن الاتصال اتفتح.
     */
    suspend fun evolvePayloads(domain: String, address: String, port: Int, tls: Boolean,
                               memory: com.redteam.snitunnel.net.payload.EvolveMemory? = null, netKey: String = "",
                               onTry: () -> Unit = {}): List<PayloadHit> {
        val remembered = if (memory != null && netKey.isNotBlank()) memory.load(netKey, tls).map { it.payload } else emptyList()
        // في وضع TLS الـ Host لازم يبقى الدومين صريح (labConfig بيبدّل [host])، فالبذور زي ما هي
        val seeds = (remembered + SEEDS).distinct()
        val ev = com.redteam.snitunnel.net.payload.Evolver(
            com.redteam.snitunnel.net.payload.Evolver.Config(population = 8, generations = if (remembered.isNotEmpty()) 2 else 3,
                elites = 3, concurrency = 4, requireSuccess = true))
        val res = ev.evolve(seeds) { pl ->
            val r = runCatching { PayloadLab.trace(labConfig(domain, address, port, tls, pl)) }.getOrNull()
            onTry()
            if (r == null) com.redteam.snitunnel.net.payload.Evolver.Trial(com.redteam.snitunnel.net.payload.Outcome.ERROR, 0)
            else com.redteam.snitunnel.net.payload.Evolver.Trial(r.outcome, r.totalMs)
        }
        if (memory != null && netKey.isNotBlank()) memory.save(netKey, tls, res)
        val hits = res.filter { it.okRate > 0 }.map { PayloadHit(it.payload, it.avgMs) }
        AppLog.i(TAG, "حمولة على $address:$port tls=$tls — جرّبت ${res.size}، نجح ${hits.size}" +
            if (remembered.isNotEmpty()) " (بدأت من ${remembered.size} محفوظين للشبكة)" else "")
        return hits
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
