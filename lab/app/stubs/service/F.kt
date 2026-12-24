package com.redteam.snitunnel.tun2socks
/** بدل مكتبة hev: بتعدّ البدايات والوقفات بس */
object TProxyService {
    @JvmField @Volatile var on = false; @JvmField @Volatile var starts = 0
    fun TProxyStartService(configPath: String, fd: Int): Boolean { if (on) return false; on = true; starts++; return true }
    fun TProxyStopService(): Boolean { on = false; return true }
    fun TProxyIsRunning() = on
    fun TProxyGetStats(): LongArray? = longArrayOf(0, 0, 0, 0)
    fun TProxySetSndBuf(bytes: Int) {}
    fun TProxySetPace(bytesPerSec: Long) {}
    fun TProxyPaceStats(): LongArray? = null
    fun TProxySetSplit(askPort: Int, directPort: Int) {}
}
