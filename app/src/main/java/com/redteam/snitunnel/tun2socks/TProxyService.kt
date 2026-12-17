package com.redteam.snitunnel.tun2socks

/**
 * غلاف JNI لمكتبة hev-socks5-tunnel.
 * المكتبة لازم تتبني بـ PKGNAME=com/redteam/snitunnel/tun2socks و CLSNAME=TProxyService
 * (الـ GitHub Actions workflow بيعمل ده لوحده).
 * التوقيعات لازم تطابق المكتبة بالظبط: start/stop بيرجعوا Boolean.
 */
object TProxyService {
    init {
        System.loadLibrary("hev-socks5-tunnel")
    }

    external fun TProxyStartService(configPath: String, fd: Int): Boolean

    external fun TProxyStopService(): Boolean

    external fun TProxyIsRunning(): Boolean

    /** [tx_packets, tx_bytes, rx_packets, rx_bytes] */
    external fun TProxyGetStats(): LongArray?

    /** 2.99.3 (باتش في hev — native/hev/0001-sndbuf.patch): مخزن الإرسال لكل اتصال SOCKS جديد؛ 0 = زي ما هو */
    external fun TProxySetSndBuf(bytes: Int)
}
