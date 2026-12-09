package com.redteam.snitunnel.net

import java.io.OutputStream
import java.net.Socket

/**
 * غلاف حوالين Socket خام بيقسّم أول كتابة بس (ClientHello بتاع TLS) لعدة
 * قطع صغيرة مع تأخير بسيط بينهم، بدل ما تتبعت في حزمة واحدة.
 * الهدف: بعض أجهزة الـ DPI بتدوّر على اسم الدومين (SNI) كامل في أول حزمة؛
 * تقسيمه بيمنعها من مطابقته، من غير ما يأثر على البروتوكول نفسه
 * (TCP بيجمّع البايتات تاني عند الطرف التاني زي ما هي).
 * اختياري ومعطّل بالافتراضي.
 */
class FragmentingSocket(private val delegate: Socket) : Socket() {
    private var firstWrite = true

    override fun getOutputStream(): OutputStream {
        val real = delegate.getOutputStream()
        return object : OutputStream() {
            override fun write(b: Int) = real.write(b)
            override fun write(b: ByteArray) = write(b, 0, b.size)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (firstWrite && len > 8) {
                    firstWrite = false
                    // نقطة تقسيم عشوائية قريبة من النص، بعيد عن أول وآخر بايت
                    val cut = (len / 3).coerceAtLeast(1) + (System.nanoTime() % (len / 3).coerceAtLeast(1)).toInt()
                    real.write(b, off, cut)
                    real.flush()
                    try { Thread.sleep(8) } catch (_: InterruptedException) {}
                    real.write(b, off + cut, len - cut)
                } else {
                    real.write(b, off, len)
                }
            }
            override fun flush() = real.flush()
            override fun close() = real.close()
        }
    }

    override fun getInputStream() = delegate.getInputStream()
    override fun connect(endpoint: java.net.SocketAddress?) = delegate.connect(endpoint)
    override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) = delegate.connect(endpoint, timeout)
    override fun bind(bindpoint: java.net.SocketAddress?) = delegate.bind(bindpoint)
    override fun close() = delegate.close()
    override fun isConnected(): Boolean = delegate.isConnected
    override fun isClosed(): Boolean = delegate.isClosed
    override fun setTcpNoDelay(on: Boolean) = delegate.setTcpNoDelay(on)
    override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
    override fun setSoTimeout(timeout: Int) = delegate.setSoTimeout(timeout)
    override fun getSoTimeout(): Int = delegate.soTimeout
}
