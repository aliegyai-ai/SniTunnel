package com.redteam.snitunnel.profile

import android.util.Base64
import org.json.JSONObject

/**
 * بطاقة السيرفر: كل اللي السيرفر بيقدّمه (البروتوكولات والمسارات والمفاتيح العامة)،
 * بيطبعها سكريبت server/make-card.sh كرابط واحد: snitunnel-card://<base64url(JSON)>.
 *
 * البطاقة مافيهاش مفاتيح خاصة ولا باسورد SSH — باسورد SSH بيفضل من بيانات Server Profile اللي في التطبيق.
 * المولّد الذكي (Auto Setup) بيبني منها كل التركيبات الممكنة من الصفر.
 */
data class ServerCard(
    val name: String = "My Server",
    val domain: String = "",
    val ip: String = "",
    val ssh: Ssh? = null,
    val vless: Ws? = null,
    val trojan: Ws? = null,
    val ss: Ws? = null,
    val vmess: Ws? = null,
    val xhttp: XHttp? = null,
    val reality: Reality? = null,
    val dns: Dns? = null,
    val at: Long = 0
) {
    /** ssh عبر ws80 (بورت 80 والبورتات اللي Cloudflare بيعدّيها) و/أو TLS على 443 */
    data class Ssh(val ws: Boolean = true, val tls: Boolean = true, val path: String = "/", val udpgw: Int = 7300)
    /** بروتوكول Xray على WebSocket: secret = UUID أو باسورد أو مفتاح SS */
    data class Ws(val secret: String, val path: String, val method: String = "")
    data class XHttp(val uuid: String, val path: String)
    data class Reality(val uuid: String, val pbk: String, val sid: String, val sni: String, val port: Int = 443)
    data class Dns(val engine: String, val domain: String, val pubkey: String)

    /** أسماء البروتوكولات المتاحة — للعرض */
    fun features(): List<String> = listOfNotNull(
        ssh?.let { "SSH" }, vless?.let { "VLESS" }, trojan?.let { "Trojan" }, ss?.let { "Shadowsocks" },
        vmess?.let { "VMess" }, xhttp?.let { "XHTTP" }, reality?.let { "Reality" },
        dns?.let { if (it.engine == "vaydns") "VayDNS" else "DNSTT" }
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", 1); put("name", name); put("domain", domain); put("ip", ip); put("at", at)
        ssh?.let { put("ssh", JSONObject().put("ws", it.ws).put("tls", it.tls).put("path", it.path).put("udpgw", it.udpgw)) }
        fun ws(k: String, w: Ws?) = w?.let { put(k, JSONObject().put("secret", it.secret).put("path", it.path).put("method", it.method)) }
        ws("vless", vless); ws("trojan", trojan); ws("ss", ss); ws("vmess", vmess)
        xhttp?.let { put("xhttp", JSONObject().put("uuid", it.uuid).put("path", it.path)) }
        reality?.let { put("reality", JSONObject().put("uuid", it.uuid).put("pbk", it.pbk).put("sid", it.sid).put("sni", it.sni).put("port", it.port)) }
        dns?.let { put("dns", JSONObject().put("engine", it.engine).put("domain", it.domain).put("pubkey", it.pubkey)) }
    }

    companion object {
        const val SCHEME = "snitunnel-card://"

        fun fromJson(o: JSONObject): ServerCard {
            fun ws(k: String) = o.optJSONObject(k)?.let { w ->
                Ws(w.optString("secret"), w.optString("path"), w.optString("method")).takeIf { it.secret.isNotBlank() }
            }
            return ServerCard(
                name = o.optString("name", "My Server"),
                domain = o.optString("domain").trim().lowercase(),
                ip = o.optString("ip"),
                ssh = o.optJSONObject("ssh")?.let { Ssh(it.optBoolean("ws", true), it.optBoolean("tls", true), it.optString("path", "/"), it.optInt("udpgw", 7300)) },
                vless = ws("vless"), trojan = ws("trojan"), ss = ws("ss"), vmess = ws("vmess"),
                xhttp = o.optJSONObject("xhttp")?.let { XHttp(it.optString("uuid"), it.optString("path", "/xh")) }?.takeIf { it.uuid.isNotBlank() },
                reality = o.optJSONObject("reality")?.let {
                    Reality(it.optString("uuid"), it.optString("pbk"), it.optString("sid"), it.optString("sni", "www.microsoft.com"), it.optInt("port", 443))
                }?.takeIf { it.uuid.isNotBlank() && it.pbk.isNotBlank() },
                dns = o.optJSONObject("dns")?.let { Dns(it.optString("engine", "dnstt"), it.optString("domain"), it.optString("pubkey")) }
                    ?.takeIf { it.domain.isNotBlank() && it.pubkey.matches(Regex("[0-9a-fA-F]{64}")) },
                at = o.optLong("at")
            )
        }

        /** بيدوّر على رابط بطاقة في أي نص (بيتجاهل المسافات وكسر السطور اللي Termux بيضيفها) */
        fun parseLink(text: String): ServerCard? {
            val i = text.indexOf(SCHEME); if (i < 0) return null
            val b64 = text.substring(i + SCHEME.length).takeWhile { !it.isWhitespace() || it == '\n' || it == '\r' }
                .filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '=' }
            return try {
                val json = String(Base64.decode(b64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
                fromJson(JSONObject(json)).takeIf { it.domain.isNotBlank() }
            } catch (_: Exception) { null }
        }

        fun of(c: ServerCredentials): ServerCard? =
            c.card.takeIf { it.isNotBlank() }?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }
    }
}

/**
 * يدمج البطاقة في بيانات السيرفر: بيكمّل الناقص بس (مابيغيّرش باسورد أو مفتاح شغّال)،
 * ماعدا بيانات DNS (السيرفر هو المرجع فيها) والبطاقة نفسها.
 */
fun ServerCredentials.withCard(c: ServerCard): ServerCredentials = copy(
    domain = domain.ifBlank { c.domain },
    serverIp = c.ip.ifBlank { serverIp },
    vlessUuid = vlessUuid.ifBlank { c.vless?.secret ?: c.xhttp?.uuid ?: "" },
    trojanPass = trojanPass.ifBlank { c.trojan?.secret ?: "" },
    ssKey = ssKey.ifBlank { c.ss?.secret ?: "" },
    dnsttNameserver = c.dns?.domain ?: dnsttNameserver,
    dnsttPubkey = c.dns?.pubkey ?: dnsttPubkey,
    card = c.toJson().toString()
)
