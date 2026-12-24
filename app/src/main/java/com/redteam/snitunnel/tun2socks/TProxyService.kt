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

    /** 2.99.64 «منظّم الرفع» (native/hev/0003-pace.patch): سرعة رفع كل التطبيقات بالبايت/ثانية، 0 = من غير تنظيم */
    external fun TProxySetPace(bytesPerSec: Long)

    /** [بايتات الرفع اللي خرجت، كام مرة اتصال استنى دوره] */
    external fun TProxyPaceStats(): LongArray?

    /** 2.99.64 (native/hev/0004-split.patch): منفذ «الاتصال ده تبع مين؟»، ومنفذ المخرج المباشر. 0 = كله من النفق */
    external fun TProxySetSplit(askPort: Int, directPort: Int)
}
