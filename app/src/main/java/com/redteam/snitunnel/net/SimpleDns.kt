package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random

/**
 * عميل DNS مبسّط (UDP، A records بس) بيسأل سيرفر DNS محدد بالـ IP مباشرة
 * (زي 1.1.1.1 أو 8.8.8.8)، مش الـ DNS الافتراضي بتاع الشبكة/الـ ISP.
 * الغرض: لو الـ ISP بيعمل DNS poisoning لدومين Cloudflare، بنتخطاه.
 * السوكيت بيتعمله protect() عشان يشتغل صح حتى لو النفق شغال (وقت إعادة الاتصال).
 */
object SimpleDns {

    fun resolveA(dnsServer: String, host: String, protector: Protector, timeoutMs: Int = 4000): List<InetAddress> {
        val id = Random.nextInt(0, 0xFFFF)
        val query = buildQuery(id, host)
        val socket = DatagramSocket()
        try {
            protector.protect(socket)
            socket.soTimeout = timeoutMs
            val addr = InetAddress.getByName(dnsServer)
            socket.send(DatagramPacket(query, query.size, InetSocketAddress(addr, 53)))

            val buf = ByteArray(512)
            val packet = DatagramPacket(buf, buf.size)
            socket.receive(packet)
            val ips = parseResponse(buf, packet.length, id)
            AppLog.i("DNS", "استعلام $dnsServer عن $host → ${ips.joinToString { it.hostAddress ?: "?" }}")
            return ips
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun buildQuery(id: Int, host: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) }
        u16(id)
        u16(0x0100)   // standard query, recursion desired
        u16(1); u16(0); u16(0); u16(0)   // QDCOUNT=1, ANCOUNT/NSCOUNT/ARCOUNT=0
        for (label in host.split(".")) {
            val b = label.toByteArray(Charsets.US_ASCII)
            out.write(b.size); out.write(b)
        }
        out.write(0)      // نهاية الاسم
        u16(1); u16(1)    // QTYPE=A, QCLASS=IN
        return out.toByteArray()
    }

    private fun parseResponse(buf: ByteArray, len: Int, expectedId: Int): List<InetAddress> {
        if (len < 12) return emptyList()
        fun u16(off: Int) = ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
        if (u16(0) != expectedId) return emptyList()
        val ancount = u16(6)
        var pos = 12
        // تخطي اسم السؤال
        pos = skipName(buf, pos)
        pos += 4 // QTYPE + QCLASS
        val out = ArrayList<InetAddress>()
        repeat(ancount) {
            if (pos >= len) return@repeat
            pos = skipName(buf, pos)
            if (pos + 10 > len) return@repeat
            val type = u16(pos)
            val rdlen = u16(pos + 8)
            val rdataStart = pos + 10
            if (type == 1 && rdlen == 4 && rdataStart + 4 <= len) {
                out += InetAddress.getByAddress(buf.copyOfRange(rdataStart, rdataStart + 4))
            }
            pos = rdataStart + rdlen
        }
        return out
    }

    private fun skipName(buf: ByteArray, start: Int): Int {
        var pos = start
        while (pos < buf.size) {
            val len = buf[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if (len and 0xC0 == 0xC0) return pos + 2   // compression pointer
            pos += 1 + len
        }
        return pos
    }
}
