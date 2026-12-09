package com.redteam.snitunnel.net

import android.util.Base64
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate

/**
 * بيجيب شهادة TLS الذاتية التوقيع (self-signed) اللي سيرفر v2ray-plugin بيقدّمها،
 * عشان نحطها كـ certRaw في plugin-opts بتاع Shadowsocks بدل خيار "skip-cert-verify"
 * اللي مش موجود أصلاً في v2ray-plugin الرسمي (ده كان سبب فشل التحقق من الشهادة
 * وظهور "tls: bad certificate" في لوج السيرفر رغم إن الاتصال كان بيبدأ بنجاح).
 */
object TlsCertFetcher {

    /** يرجّع الشهادة بصيغة base64 بدون PEM headers (نفس صيغة certRaw بتاعة v2ray-plugin). */
    fun fetch(host: String, port: Int, sni: String, timeoutMs: Int = 8000): String {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(tm), java.security.SecureRandom())

        val raw = java.net.Socket()
        raw.connect(java.net.InetSocketAddress(host, port), timeoutMs)
        raw.soTimeout = timeoutMs
        var ssl: SSLSocket? = null
        try {
            ssl = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            val params = ssl.sslParameters
            params.serverNames = listOf(SNIHostName(sni))
            ssl.sslParameters = params
            ssl.useClientMode = true
            ssl.startHandshake()
            val chain = ssl.session.peerCertificates
            val leaf = chain.firstOrNull() as? X509Certificate
                ?: throw IllegalStateException("السيرفر ما بعتش شهادة")
            return Base64.encodeToString(leaf.encoded, Base64.NO_WRAP)
        } finally {
            try { ssl?.close() } catch (_: Exception) {}
            try { raw.close() } catch (_: Exception) {}
        }
    }
}
