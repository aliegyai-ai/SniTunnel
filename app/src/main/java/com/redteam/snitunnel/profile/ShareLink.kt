package com.redteam.snitunnel.profile

import android.util.Base64
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/**
 * استيراد وتصدير السيرفرات كلينكات مشاركة:
 *  • vless:// وvmess:// وtrojan:// وss:// — الصيغ القياسية المتوافقة مع باقي التطبيقات (v2rayN / NekoBox …)
 *  • ssh://user:pass@host:port — SSH مباشر
 *  • snitunnel:// — نسخة كاملة من الإعداد (بتحفظ كل الخانات: Payload وDNSTT والعناوين الاحتياطية …)
 *
 * كل لينك بيتحوّل لـ ServerProfile جديد (id جديد). اللينكات اللي فيها خصائص مش مدعومة
 * بترجع خطأ واضح بدل ما تتحوّل لإعداد غلط بصمت.
 */
object ShareLink {

    class Result(val profile: ServerProfile?, val error: String? = null, val source: String = "")

    const val APP_SCHEME = "snitunnel://"

    /** بيطلّع كل اللينكات الموجودة في نص (سطر لكل لينك أو مفصولة بمسافات) ويحوّل كل واحد */
    fun parseAll(text: String): List<Result> =
        text.split(Regex("\\s+"))
            .map { it.trim().trim(',', ';', '"', '\'') }
            .filter { it.contains("://") }
            .map { link -> parse(link) }

    fun parse(link: String): Result {
        val src = link.trim()
        return try {
            val scheme = src.substringBefore("://").lowercase()
            when (scheme) {
                "vless" -> parseUserInfoLink(src, "vless")
                "trojan" -> parseUserInfoLink(src, "trojan")
                "vmess" -> parseVmess(src)
                "ss" -> parseShadowsocks(src)
                "ssh" -> parseSsh(src)
                "snitunnel" -> parseApp(src)
                else -> Result(null, "Unsupported link type '$scheme' | نوع الرابط غير مدعوم: $scheme", src)
            }
        } catch (e: Exception) {
            Result(null, "Invalid link | رابط غير صالح (${e.message ?: e.javaClass.simpleName})", src)
        }
    }

    // ───────────────────────── vless:// و trojan:// ─────────────────────────

    private class Parts(
        val userInfo: String, val host: String, val port: Int?,
        val params: Map<String, String>, val name: String
    )

    private fun splitLink(src: String): Parts {
        val rest = src.substringAfter("://")
        val name = pctDecode(rest.substringAfter('#', ""))
        val noFrag = rest.substringBefore('#')
        val query = noFrag.substringAfter('?', "")
        val main = noFrag.substringBefore('?').trimEnd('/')
        val userInfo = if (main.contains('@')) pctDecode(main.substringBeforeLast('@')) else ""
        val hostPort = main.substringAfterLast('@')
        val host: String
        var port: Int? = null
        if (hostPort.startsWith("[")) { // IPv6
            host = hostPort.substringAfter('[').substringBefore(']')
            port = hostPort.substringAfter("]:", "").toIntOrNull()
        } else {
            host = hostPort.substringBeforeLast(':')
            port = if (hostPort.contains(':')) hostPort.substringAfterLast(':').toIntOrNull() else null
        }
        require(host.isNotBlank()) { "missing host" }
        val params = query.split('&').filter { it.contains('=') }
            .associate { pctDecode(it.substringBefore('=')).lowercase() to pctDecode(it.substringAfter('=')) }
        return Parts(userInfo, host, port, params, name)
    }

    private val NETWORKS = setOf("ws", "tcp", "grpc", "httpupgrade", "xhttp")

    /** يطبّق خصائص النقل والتأمين المشتركة بين vless/trojan/vmess على البروفايل. يرجّع (profile, error) */
    private fun applyStream(
        base: ServerProfile, host: String, port: Int?, network0: String, security0: String,
        wsHost: String, sni0: String, path0: String, serviceName: String, authority: String,
        flow: String, fp: String, alpn: String, pbk: String, sid: String, spx: String,
        mode: String, headerType: String
    ): Pair<ServerProfile?, String?> {
        var network = network0.lowercase().ifBlank { "tcp" }
        if (network == "splithttp") network = "xhttp"
        if (network !in NETWORKS)
            return null to "Unsupported transport '$network' | نوع النقل غير مدعوم: $network"
        if (network == "tcp" && headerType.isNotBlank() && headerType != "none")
            return null to "Unsupported TCP header '$headerType' | ترويسة TCP غير مدعومة"
        val security = security0.lowercase().ifBlank { "none" }
        if (security != "tls" && security != "none" && security != "reality")
            return null to "Unsupported security '$security' | نوع التأمين غير مدعوم: $security"
        if (security == "reality" && pbk.isBlank())
            return null to "Reality link has no public key (pbk) | رابط Reality بدون مفتاح عام"
        if (flow.isNotBlank() && flow != "xtls-rprx-vision")
            return null to "Unsupported flow '$flow' | قيمة flow غير مدعومة"
        val tlsLike = security != "none"
        val finalPort = port ?: if (tlsLike) 443 else 80
        val hostHdr = wsHost.ifBlank { authority }.ifBlank { host }
        val sni = sni0.ifBlank { hostHdr }
        val path = if (network == "ws" || network == "httpupgrade" || network == "xhttp") path0.ifBlank { "/" } else base.vPath
        return base.copy(
            vServer = host, vPort = finalPort, vNetwork = network, vSecurity = security,
            vHost = hostHdr, vSni = sni, vPath = path,
            vServiceName = if (network == "grpc") serviceName.ifBlank { path0.trim('/') } else "",
            vFlow = flow, vFp = fp.ifBlank { "chrome" }, vAlpn = alpn,
            vPbk = pbk, vSid = sid, vSpx = spx,
            vXhttpMode = mode.ifBlank { "auto" },
            vMux = if (network == "grpc" || network == "xhttp" || flow.isNotBlank()) false else base.vMux
        ) to null
    }

    private fun parseUserInfoLink(src: String, proto: String): Result {
        val l = splitLink(src)
        val g = { k: String -> l.params[k].orEmpty() }
        if (proto == "vless") {
            val enc = g("encryption").ifBlank { "none" }.lowercase()
            if (enc != "none") return Result(null, "Unsupported VLESS encryption '$enc' | تشفير VLESS غير مدعوم", src)
            if (!l.userInfo.matches(Regex("[0-9a-fA-F-]{32,36}")))
                return Result(null, "Invalid UUID | معرّف UUID غير صالح", src)
        } else if (l.userInfo.isBlank()) {
            return Result(null, "Missing password | كلمة المرور غير موجودة", src)
        }
        val base = ServerProfile(
            name = l.name.ifBlank { "${l.host}:${l.port ?: ""}".trimEnd(':') },
            protocol = if (proto == "vless") ProtocolType.VLESS else ProtocolType.TROJAN,
            vUuid = if (proto == "vless") l.userInfo else "",
            vPassword = if (proto == "trojan") l.userInfo else "",
            vMux = g("mux") != "0"
        )
        val (p, err) = applyStream(
            base, l.host, l.port,
            network0 = g("type").ifBlank { if (proto == "trojan") "tcp" else "tcp" },
            security0 = g("security").ifBlank { if (proto == "trojan") "tls" else "none" },
            wsHost = g("host"), sni0 = g("sni").ifBlank { g("peer") }, path0 = g("path"),
            serviceName = g("servicename"), authority = g("authority"),
            flow = g("flow"), fp = g("fp"), alpn = g("alpn"), pbk = g("pbk"), sid = g("sid"), spx = g("spx"),
            mode = g("mode"), headerType = g("headertype")
        )
        if (p == null) return Result(null, err, src)
        return Result(p.copy(name = l.name.ifBlank { "${p.vServer}:${p.vPort}" }), source = src)
    }

    // ───────────────────────── vmess:// (صيغة v2rayN) ─────────────────────────

    private fun parseVmess(src: String): Result {
        val o = JSONObject(b64Decode(src.substringAfter("://").substringBefore('#')))
        val s = { k: String -> o.optString(k, "").trim() }
        val id = s("id")
        if (!id.matches(Regex("[0-9a-fA-F-]{32,36}"))) return Result(null, "Invalid UUID | معرّف UUID غير صالح", src)
        val net = s("net").lowercase().ifBlank { "tcp" }
        val tls = s("tls").lowercase()
        val base = ServerProfile(
            name = s("ps"), protocol = ProtocolType.VMESS, vUuid = id,
            vCipher = s("scy").ifBlank { "auto" }
        )
        val (p, err) = applyStream(
            base, s("add"), o.optString("port", "").toIntOrNull(),
            network0 = net, security0 = if (tls == "tls") "tls" else "none",
            wsHost = s("host"), sni0 = s("sni"), path0 = s("path"),
            serviceName = s("path"), authority = "",
            flow = "", fp = s("fp"), alpn = s("alpn"), pbk = "", sid = "", spx = "",
            mode = "", headerType = s("type")
        )
        if (p == null) return Result(null, err, src)
        if (p.vServer.isBlank()) return Result(null, "Missing address | العنوان غير موجود", src)
        return Result(p.copy(name = base.name.ifBlank { "${p.vServer}:${p.vPort}" }), source = src)
    }

    // ───────────────────────── ss:// ─────────────────────────

    private fun parseShadowsocks(src: String): Result {
        val rest = src.substringAfter("://")
        val name = pctDecode(rest.substringAfter('#', ""))
        val noFrag = rest.substringBefore('#')
        val query = noFrag.substringAfter('?', "")
        val main = noFrag.substringBefore('?').trimEnd('/')
        val method: String; val password: String; val host: String; val port: Int
        if (main.contains('@')) {
            val ui = main.substringBeforeLast('@')
            val decoded = if (ui.contains(':')) pctDecode(ui) else b64Decode(pctDecode(ui))
            method = decoded.substringBefore(':'); password = decoded.substringAfter(':')
            val hp = main.substringAfterLast('@')
            host = hp.substringBeforeLast(':'); port = hp.substringAfterLast(':').toInt()
        } else { // الصيغة القديمة: base64(method:password@host:port)
            val decoded = b64Decode(main)
            method = decoded.substringBefore(':')
            val afterMethod = decoded.substringAfter(':')
            password = afterMethod.substringBeforeLast('@')
            val hp = afterMethod.substringAfterLast('@')
            host = hp.substringBeforeLast(':'); port = hp.substringAfterLast(':').toInt()
        }
        if (host.isBlank() || password.isBlank()) return Result(null, "Invalid Shadowsocks link | رابط Shadowsocks ناقص", src)

        var tls = false; var wsHost = host; var path = "/ss"
        val pluginRaw = query.split('&').firstOrNull { it.startsWith("plugin=") }?.substringAfter('=')?.let { pctDecode(it) }
        if (pluginRaw != null) {
            val parts = pluginRaw.split(';')
            val pname = parts.first()
            if (!pname.contains("v2ray-plugin") && !pname.contains("xray-plugin"))
                return Result(null, "Unsupported plugin '$pname' | الإضافة غير مدعومة: $pname", src)
            val kv = parts.drop(1).associate { it.substringBefore('=') to it.substringAfter('=', "") }
            if (kv["mode"] != null && kv["mode"] != "websocket")
                return Result(null, "Unsupported plugin mode | وضع الإضافة غير مدعوم", src)
            tls = parts.contains("tls")
            kv["host"]?.takeIf { it.isNotBlank() }?.let { wsHost = it }
            kv["path"]?.takeIf { it.isNotBlank() }?.let { path = it }
        } else {
            return Result(null, "Shadowsocks without WebSocket plugin is unsupported | يلزم plugin=v2ray-plugin (WebSocket)", src)
        }
        val p = ServerProfile(
            name = name.ifBlank { "$host:$port" },
            protocol = ProtocolType.SHADOWSOCKS,
            vServer = host, vPort = port,
            vSecurity = if (tls) "tls" else "none",
            vHost = wsHost, vSni = wsHost, vSsPath = path,
            ssPassword = password, ssMethod = method
        )
        return Result(p, source = src)
    }

    // ───────────────────────── ssh:// ─────────────────────────

    private fun parseSsh(src: String): Result {
        val l = splitLink(src)
        val user = l.userInfo.substringBefore(':').ifBlank { "root" }
        val pass = l.userInfo.substringAfter(':', "")
        val port = l.port ?: 22
        val p = ServerProfile(
            name = l.name.ifBlank { "${l.host}:$port" },
            protocol = ProtocolType.SSH_DIRECT,
            plHost = l.host, plPort = port, username = user, password = pass,
            serverIp = l.host
        )
        return Result(p, source = src)
    }

    // ───────────────────────── snitunnel:// (نسخة كاملة) ─────────────────────────

    private fun parseApp(src: String): Result {
        val json = JSONObject(b64Decode(src.substringAfter("://")))
        val p = ServerProfile.fromJson(json).copy(id = UUID.randomUUID().toString(), credId = "")
        return Result(p, source = src)
    }

    // ───────────────────────── التصدير ─────────────────────────

    /** لينك قياسي (vless/trojan/ss) لو الإعداد يتحوّل له بدون فقد، وإلا snitunnel:// الكامل */
    fun export(p: ServerProfile): String = plain(p)?.takeIf { !tricky(p) } ?: exportFull(p)

    /** اللينك القياسي اللي التطبيقات التانية بتفهمه، أو null لو النوع ده مالوش لينك قياسي */
    fun plain(p: ServerProfile): String? = standard(p)

    /** 2.99.67 (problems.md #131): تقنيات مالهاش مكان في اللينك القياسي. من غيرها الطريق ممكن مايفتحش عند اللي استلمه */
    fun tricky(p: ServerProfile) = p.vFragment || p.vSniMixed || p.vEch || p.vPayload.isNotBlank()

    fun exportFull(p: ServerProfile): String {
        val o = p.toJson().apply { remove("id"); remove("credId") }
        return APP_SCHEME + b64Encode(o.toString())
    }

    private fun standard(p: ServerProfile): String? {
        val name = enc(p.name)
        fun q(vararg kv: Pair<String, String>) = kv.filter { it.second.isNotEmpty() }
            .joinToString("&") { "${it.first}=${enc(it.second)}" }
        val sec = p.vSecurity.lowercase().ifBlank { "none" }
        val tls = sec == "tls"
        /** معاملات النقل/التأمين المشتركة */
        fun streamQ(): String {
            val net = p.vNetwork.ifBlank { "ws" }
            val withPath = net == "ws" || net == "httpupgrade" || net == "xhttp"
            return q(
                "security" to sec,
                "sni" to (if (sec != "none") p.vSni else ""),
                "fp" to (if (sec != "none" && p.vFp != "chrome") p.vFp else if (sec == "reality") "chrome" else ""),
                "alpn" to p.vAlpn,
                "pbk" to p.vPbk, "sid" to p.vSid, "spx" to p.vSpx, "flow" to p.vFlow,
                "type" to net,
                "host" to (if (net == "tcp" || net == "grpc") "" else p.vHost),
                "path" to (if (withPath) p.vPath.ifBlank { "/" } else ""),
                "serviceName" to (if (net == "grpc") p.vServiceName else ""),
                "authority" to (if (net == "grpc") p.vHost else ""),
                "mode" to (if (net == "xhttp") p.vXhttpMode else ""),
                // 2.99.67: مش من الصيغة القياسية. التطبيقات التانية بتتجاهل الخانة اللي ماتعرفهاش
                "mux" to (if (p.vMux || net == "grpc" || net == "xhttp" || p.vFlow.isNotBlank()) "" else "0")
            )
        }
        return when (p.protocol) {
            ProtocolType.VLESS -> {
                if (p.vUuid.isBlank()) return null
                "vless://${p.vUuid}@${hostForUrl(p.vServer)}:${p.vPort}?encryption=none&" + streamQ() + "#$name"
            }
            ProtocolType.TROJAN -> {
                if (p.vPassword.isBlank()) return null
                "trojan://${enc(p.vPassword)}@${hostForUrl(p.vServer)}:${p.vPort}?" + streamQ() + "#$name"
            }
            ProtocolType.VMESS -> {
                if (p.vUuid.isBlank() || sec == "reality") return null
                val net = p.vNetwork.ifBlank { "ws" }
                val o = JSONObject().put("v", "2").put("ps", p.name).put("add", p.vServer).put("port", p.vPort.toString())
                    .put("id", p.vUuid).put("aid", "0").put("scy", p.vCipher.ifBlank { "auto" })
                    .put("net", net).put("type", "none")
                    .put("host", if (net == "tcp") "" else p.vHost)
                    .put("path", when (net) { "grpc" -> p.vServiceName; "tcp" -> ""; else -> p.vPath })
                    .put("tls", if (tls) "tls" else "").put("sni", if (tls) p.vSni else "")
                    .put("alpn", p.vAlpn).put("fp", if (tls) p.vFp else "")
                "vmess://" + b64Encode(o.toString(), urlSafe = false)
            }
            ProtocolType.SHADOWSOCKS -> {
                if (p.ssPassword.isBlank()) return null
                val ui = b64Encode("${p.ssMethod}:${p.ssPassword}", urlSafe = true)
                val plugin = buildString {
                    append("v2ray-plugin;mode=websocket")
                    if (tls) append(";tls")
                    append(";host=${p.vHost};path=${p.vSsPath.ifBlank { "/ss" }}")
                }
                "ss://$ui@${hostForUrl(p.vServer)}:${p.vPort}/?plugin=${enc(plugin)}#$name"
            }
            else -> null
        }
    }

    // ───────────────────────── أدوات ─────────────────────────

    private fun hostForUrl(h: String) = if (h.contains(':') && !h.startsWith("[")) "[$h]" else h

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** فك percent-encoding فقط (من غير تحويل + لمسافة، لأن المسارات ممكن يكون فيها +) */
    fun pctDecode(s: String): String {
        if (!s.contains('%')) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        val b = s.toByteArray(Charsets.UTF_8)
        while (i < b.size) {
            val c = b[i].toInt().toChar()
            if (c == '%' && i + 2 < b.size) {
                val h = String(b, i + 1, 2, Charsets.US_ASCII).toIntOrNull(16)
                if (h != null) { out.write(h); i += 3; continue }
            }
            out.write(b[i].toInt()); i++
        }
        return out.toString("UTF-8")
    }

    private fun b64Decode(s: String): String {
        val clean = s.trim().replace('-', '+').replace('_', '/')
        return String(Base64.decode(clean, Base64.DEFAULT or Base64.NO_WRAP), Charsets.UTF_8)
    }

    private fun b64Encode(s: String, urlSafe: Boolean = true): String {
        val flags = Base64.NO_WRAP or Base64.NO_PADDING or (if (urlSafe) Base64.URL_SAFE else 0)
        return Base64.encodeToString(s.toByteArray(Charsets.UTF_8), flags)
    }
}
