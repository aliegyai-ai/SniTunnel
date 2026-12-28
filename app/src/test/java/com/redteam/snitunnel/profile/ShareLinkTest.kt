package com.redteam.snitunnel.profile

import com.redteam.snitunnel.net.MyWays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 2.99.67 (problems.md #131): الرابط اللي علامة «مشاركة» بتطلّعه لازم يرجّع نفس الطريق بالظبط عند اللي يستورده. كل البيانات هنا وهمية */
class ShareLinkTest {
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val cf = ServerProfile(name = "Cloudflare", protocol = ProtocolType.VLESS, vServer = "198.51.100.7", vPort = 443, vUuid = uuid, vSecurity = "tls", vHost = "a.example.com", vSni = "a.example.com", vPath = "/x+y")
    private val all = mapOf(
        "WS" to cf,
        "WS من غير mux" to cf.copy(vMux = false),   // كل طرق مستكشف الواي فاي كده
        "HTTP/3" to cf.copy(vNetwork = "xhttp", vAlpn = "h3", vMux = false),
        "Reality" to cf.copy(vNetwork = "tcp", vSecurity = "reality", vPbk = "pbk", vSid = "ab", vFlow = "xtls-rprx-vision", vMux = false, vHost = "www.example.org", vSni = "www.example.org"),
        "Trojan" to cf.copy(protocol = ProtocolType.TROJAN, vUuid = "", vPassword = "p@ss#1 2"),
        "VMess" to cf.copy(protocol = ProtocolType.VMESS),
        "Shadowsocks" to cf.copy(protocol = ProtocolType.SHADOWSOCKS, vUuid = "", ssPassword = "pw", vSsPath = "/ss"),
        "Hysteria2" to ServerProfile(name = "يوتيوب", protocol = ProtocolType.HYSTERIA2, hyServer = "198.51.100.8", hyPassword = "pw", hySni = "www.youtube.com", hyPin = "aa", hyObfs = "o", hyHop = "20000-50000"),
        "AmneziaWG" to ServerProfile(name = "واتساب", protocol = ProtocolType.AMNEZIAWG, awgEndpoint = "198.51.100.9:51820", awgPrivateKey = "k", awgPublicKey = "p", awgPsk = "s", awgJc = "4", awgH1 = "1", awgI1Mode = "sni", awgI1Sni = "www.whatsapp.com", awgCut = 9),
        "SSH-TLS" to ServerProfile(name = "خادمي", protocol = ProtocolType.SSH_TLS, plHost = "a.example.com", plPort = 443, plSni = "a.example.com", username = "u", password = "p"),
        "SSH-Payload" to ServerProfile(name = "فودافون", protocol = ProtocolType.SSH_PAYLOAD, plProxy = "198.51.100.10:80", plPayload = "GET / HTTP/1.1[crlf]Host: x[crlf][crlf]", username = "u", password = "p")
    )
    /** كل خانات الإعداد، غير الرقم والربط بالخادم (بيتغيّروا عند اللي يستورد) */
    private fun fields(p: ServerProfile) = p.toJson().let { o -> o.keys().asSequence().filter { it != "id" && it != "credId" }.associateWith { o.get(it).toString() } }
    private fun lost(p: ServerProfile, link: String): Set<String> {
        val r = ShareLink.parse(link); assertNotNull(r.error, r.profile)
        val a = fields(p); val b = fields(r.profile!!)
        return (a.keys + b.keys).filter { a[it] != b[it] }.toSet()
    }

    @Test fun everyKindComesBackAsTheSameWay() = all.forEach { (k, p) ->
        val r = ShareLink.parse(ShareLink.export(p))
        assertNotNull("$k: ${r.error}", r.profile)
        assertEquals(k, MyWays.key(p), MyWays.key(r.profile!!)); assertEquals(k, p.name, r.profile!!.name)
    }

    /** Reality مابيستخدمش العنوان والمسار بتوع WS، وShadowsocks ليه مسار لوحده: دول مش بيتبعتوا، ومش بيفرقوا */
    @Test fun nothingLostInTheLink() = assertEquals(mapOf("Reality" to setOf("vPath", "vHost"), "Shadowsocks" to setOf("vPath")),
        all.mapValues { (_, p) -> lost(p, ShareLink.export(p)) }.filterValues { it.isNotEmpty() })

    /** الرابط الكامل بيرجّع كل خانة زي ما هي */
    @Test fun fullLinkKeepsEverything() = all.forEach { (k, p) -> assertEquals(k, emptySet<String>(), lost(p, ShareLink.exportFull(p))) }

    /** من غير تقنيات: الرابط يفضل قياسي عشان يفتح في التطبيقات التانية. ومع تقنية: القياسي لسه موجود لمن يطلبه */
    @Test fun standardLinkStaysForOtherApps() {
        listOf("WS" to "vless://", "Trojan" to "trojan://", "VMess" to "vmess://", "Shadowsocks" to "ss://", "Hysteria2" to ShareLink.APP_SCHEME, "AmneziaWG" to ShareLink.APP_SCHEME)
            .forEach { (k, scheme) -> assertEquals(k, scheme, ShareLink.export(all.getValue(k)).substringBefore("://") + "://") }
        val t = cf.copy(vFragment = true)
        // رابط من تطبيق تاني (من غير خانة mux) بيفضل زي ما كان
        assertEquals(true, ShareLink.parse("vless://$uuid@a.example.com:443?type=ws&security=tls&path=%2Fx#n").profile!!.vMux)
        assertEquals("vless", ShareLink.plain(t)!!.substringBefore("://")); assertEquals(ShareLink.APP_SCHEME, ShareLink.export(t).substringBefore("://") + "://")
    }

    /** التقنيات (تقسيم، حروف مختلطة، ECH) مالهاش مكان في الرابط القياسي: من غيرها الطريق ممكن مايفتحش عند اللي استلمه */
    @Test fun tricksSurvive() {
        val t = mapOf("fragment" to cf.copy(vFragment = true, vFragMode = "tiny"), "mixed" to cf.copy(vSniMixed = true), "ech" to cf.copy(vEch = true), "payload" to cf.copy(vPayload = "GET / HTTP/1.1[crlf][crlf]"))
        assertEquals(emptyMap<String, Set<String>>(), t.mapValues { (_, p) -> lost(p, ShareLink.export(p)) }.filterValues { it.isNotEmpty() })
    }
}
