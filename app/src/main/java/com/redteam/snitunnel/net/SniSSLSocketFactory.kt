package com.redteam.snitunnel.net

import java.net.InetAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SSLSocketFactory بيحط SNI مختلف عن الدومين الحقيقي في الـ ClientHello.
 * الـ TLS الخارجي تمويه فقط؛ الأمان الحقيقي من التحقق من SSH host key.
 */
class SniSSLSocketFactory(
    private val spoofedSni: String,
    private val trustAll: Boolean = true
) : SSLSocketFactory() {

    /** آخر سوكيت اتعمل — بنعمله protect() بعد الاتصال */
    @Volatile
    var lastSocket: SSLSocket? = null
        private set

    private val context: SSLContext = SSLContext.getInstance("TLS").apply {
        val tm: Array<TrustManager>? = if (trustAll) {
            arrayOf(object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
        } else null
        init(null, tm, java.security.SecureRandom())
    }

    private val delegate: SSLSocketFactory = context.socketFactory

    private fun applySni(socket: Socket): Socket {
        val ssl = socket as SSLSocket
        val params = ssl.sslParameters
        params.serverNames = listOf(SNIHostName(spoofedSni))
        if (trustAll) params.endpointIdentificationAlgorithm = null
        ssl.sslParameters = params
        ssl.useClientMode = true
        lastSocket = ssl
        return ssl
    }

    override fun createSocket(): Socket = applySni(delegate.createSocket())

    override fun createSocket(host: String?, port: Int): Socket =
        applySni(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        applySni(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        applySni(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        applySni(delegate.createSocket(address, port, localAddress, localPort))

    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
        applySni(delegate.createSocket(s, host, port, autoClose))

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
}
