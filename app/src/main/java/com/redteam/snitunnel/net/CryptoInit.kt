package com.redteam.snitunnel.net

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/**
 * أندرويد فيه نسخة BouncyCastle ناقصة مسجّلة باسم "BC" (مش فيها X25519 وغيره)،
 * فبنستبدلها بالنسخة الكاملة من مكتبة bouncycastle العادية. لازم يتعمل قبل أي
 * استخدام لـ SSHJ (TunnelManager أو HostKeyFetcher)، وآمن إنه يتنادى أكتر من مرة.
 */
object CryptoInit {
    @Volatile private var done = false

    @Synchronized
    fun ensure() {
        if (done) return
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        done = true
    }
}
