package com.redteam.snitunnel.net

import android.util.Base64
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey

/** يجيب بصمة SSH Host Key (SHA256) من سيرفر بدون أي تسجيل دخول — مفيد لملء خانة Host Key في شاشة تعديل السيرفر. */
object HostKeyFetcher {

    /** يرجّع نص البصمة بصيغة "SHA256:xxxx" أو يرمي استثناء لو فشل الاتصال. */
    fun fetch(host: String, port: Int, timeoutMs: Int = 8000): String {
        CryptoInit.ensure()
        val client = SSHClient()
        client.connectTimeout = timeoutMs
        client.timeout = timeoutMs
        var captured: String? = null
        client.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String?, port: Int, key: PublicKey): Boolean {
                captured = fingerprint(key)
                return true // بنقبل مؤقتاً بس عشان نقرا المفتاح، مفيش أي بيانات حساسة بتتبعت
            }
            override fun findExistingAlgorithms(hostname: String?, port: Int): MutableList<String> =
                mutableListOf()
        })
        try {
            client.connect(host, port)
        } finally {
            try { client.disconnect() } catch (_: Exception) {}
        }
        return captured ?: throw IllegalStateException("السيرفر ما بعتش مفتاح")
    }

    private fun fingerprint(key: PublicKey): String {
        val buf = Buffer.PlainBuffer()
        buf.putPublicKey(key)
        val blob = buf.compactData
        val digest = MessageDigest.getInstance("SHA-256").digest(blob)
        val b64 = Base64.encodeToString(digest, Base64.NO_PADDING or Base64.NO_WRAP)
        return "SHA256:$b64"
    }
}
