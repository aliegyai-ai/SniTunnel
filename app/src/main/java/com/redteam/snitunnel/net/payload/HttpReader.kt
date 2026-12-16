package com.redteam.snitunnel.net.payload

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * قارئ ردود HTTP مشترك بين الجسر الحقيقي والورشة.
 *
 * لو البايلود فيه أكتر من طلب (مثلاً طلب لموقع وبعده طلب WebSocket)، كل طلب ليه رد،
 * والردود اللي في النص ممكن يكون ليها جسم (Content-Length أو chunked) — لازم نعدّيه
 * قبل ما نقرا الرد اللي بعده، وإلا جسم الرد هيتقري على إنه بانر SSH.
 */
object HttpReader {
    const val MAX_HEADER = 32 * 1024
    const val MAX_SKIP_BODY = 2 * 1024 * 1024

    /** رد مرفوض (مش 1xx/2xx) — معاه الهيدرز وأي بايتات جت بعدها */
    class Rejected(val line: String, val header: String, val rest: ByteArray) : IOException(line)

    data class Result(val lastLine: String, val allHeaders: String, val rest: ByteArray, val responses: Int)

    /**
     * @param expected عدد الطلبات في البايلود (PayloadScript.countRequests)
     * @param onResponse بيتنادى مع كل رد (السطر الأول، هيدرز الرد ده)
     */
    fun readResponses(
        ins: InputStream, expected: Int,
        /** بيغيّر مهلة القراءة ويرجّع القديمة (null = مفيش تحكم) — للانتظار القصير تحت */
        setTimeout: ((Int) -> Int)? = null,
        onResponse: (line: String, header: String, good: Boolean) -> Unit = { _, _, _ -> }
    ): Result {
        var pending = ByteArray(0)
        val all = StringBuilder()
        var n = 0
        var softWait = false   // الرد الذي فات مالوش جسم معروف: ممكن الخادم مايردّش على الطلب الذي بعده
        var lastLine = ""
        while (true) {
            if (softWait) {
                softWait = false
                // ممكن السيرفر مايردّش على الطلب الجاي: نستنى أول بايتات مهلة قصيرة، ونبص هي إيه
                val first = softPeek(ins, setTimeout!!)
                    ?: return Result(lastLine, all.toString(), ByteArray(0), n)    // لا يوجد شيء: الذي فات هو الأخير
                // مش رد HTTP (مثلاً بانر SSH): بيانات خام — نرجّعها كاملة من غير ما يضيع منها حاجة
                if (!couldBeHttp(first)) return Result(lastLine, all.toString(), first, n)
                pending = first
            }
            val (h, rest) = readHeaders(ins, pending)
            n++
            val line = h.substringBefore("\r\n").trim()
            if (all.isNotEmpty()) all.append("\n\n")
            all.append(h)
            val code = line.split(" ").getOrNull(1)?.toIntOrNull()
            val good = code != null && (code == 101 || code in 200..299)
            onResponse(line, h, good)
            lastLine = line
            if (!good) throw Rejected(line, h, rest)
            // 101 = بعده stream خام (WebSocket/SSH)
            if (code == 101) return Result(line, all.toString(), rest, n)
            // لسه فيه طلبات مستنية رد: نعدّي جسم الرد ده ونكمّل
            if (n < expected) {
                val framed = hasBodyFraming(h)
                pending = skipBody(ins, rest, h, code!!)
                // مالوش جسم معروف، واللي بعده بيانات خام مش رد HTTP: يبقى ده الأخير فعلاً
                if (!framed && pending.isNotEmpty() && !startsWithHttp(pending)) return Result(line, all.toString(), pending, n)
                // مالوش جسم معروف ومفيش حاجة لسه: نستنى الرد الجاي مهلة قصيرة بس
                softWait = !framed && pending.isEmpty() && setTimeout != null
                continue
            }
            // لو اللي بعده رد HTTP تاني (عدّنا الطلبات غلط) نقراه برضه
            if (startsWithHttp(rest)) { pending = rest; continue }
            return Result(line, all.toString(), rest, n)
        }
    }

    const val SOFT_WAIT_MS = 3000

    /** أول بايتات توصل خلال المهلة القصيرة (null = مفيش حاجة وصلت). بيرجّع المهلة الأصلية في الآخر */
    private fun softPeek(ins: InputStream, setTimeout: (Int) -> Int): ByteArray? {
        val old = setTimeout(SOFT_WAIT_MS)
        try {
            val buf = ByteArrayOutputStream(); val tmp = ByteArray(4096)
            while (true) {
                val r = try { ins.read(tmp) } catch (e: java.net.SocketTimeoutException) {
                    return if (buf.size() == 0) null else buf.toByteArray()
                }
                if (r < 0) { if (buf.size() == 0) throw IOException("الخادم قفل الاتصال من غير ما يرد"); return buf.toByteArray() }
                buf.write(tmp, 0, r)
                // كفاية نعرف هل بيبدأ بـ HTTP/ ولا لأ
                if (buf.size() >= 5 || !couldBeHttp(buf.toByteArray())) return buf.toByteArray()
            }
        } finally { setTimeout(old) }
    }

    /** البايتات دي ممكن تكون بداية رد HTTP؟ */
    private fun couldBeHttp(b: ByteArray): Boolean {
        val p = "HTTP/"; val n = minOf(b.size, p.length)
        for (i in 0 until n) if (b[i] != p[i].code.toByte()) return false
        return true
    }

    private fun startsWithHttp(b: ByteArray) = b.size >= 5 && String(b, 0, 5, Charsets.ISO_8859_1) == "HTTP/"

    private fun hasBodyFraming(header: String): Boolean {
        val l = header.lowercase()
        return Regex("(?m)^content-length:").containsMatchIn(l) || Regex("(?m)^transfer-encoding:.*chunked").containsMatchIn(l)
    }

    /** بيقرا لحد \r\n\r\n — بيرجّع الهيدرز والبايتات اللي بعدها */
    fun readHeaders(ins: InputStream, initial: ByteArray): Pair<String, ByteArray> {
        val buf = ByteArrayOutputStream(); buf.write(initial)
        val tmp = ByteArray(4096)
        while (true) {
            val d = buf.toByteArray()
            val end = indexOfCrlfCrlf(d)
            if (end >= 0) return String(d, 0, end, Charsets.ISO_8859_1) to d.copyOfRange(end + 4, d.size)
            if (d.size > MAX_HEADER) throw IOException("ردّ طويل بلا نهاية للترويسات")
            val r = ins.read(tmp)
            if (r < 0) throw IOException(if (d.isEmpty()) "الخادم قفل الاتصال من غير ما يرد"
                else "الخادم قفل الاتصال في نص الرد: ${String(d, Charsets.ISO_8859_1).take(80)}")
            buf.write(tmp, 0, r)
        }
    }

    /** بيعدّي جسم الرد ويرجّع البايتات اللي بعده (بداية الرد الجاي) */
    fun skipBody(ins: InputStream, rest: ByteArray, header: String, code: Int): ByteArray {
        if (code == 204 || code == 304 || code in 100..199) return rest
        val lower = header.lowercase()
        val cl = Regex("(?m)^content-length:\\s*(\\d+)").find(lower)?.groupValues?.get(1)?.toLongOrNull()
        val chunked = Regex("(?m)^transfer-encoding:.*chunked").containsMatchIn(lower)
        return when {
            chunked -> skipChunked(ins, rest)
            cl != null -> skipExactly(ins, rest, cl.coerceAtMost(MAX_SKIP_BODY.toLong()).toInt())
            else -> rest   // لا يوجد طول معروف: نفترض لا يوجد جسم (مثل 200 Connection established)
        }
    }

    private fun skipExactly(ins: InputStream, rest: ByteArray, n: Int): ByteArray {
        if (rest.size >= n) return rest.copyOfRange(n, rest.size)
        var need = n - rest.size
        val tmp = ByteArray(8192)
        while (need > 0) {
            val r = ins.read(tmp, 0, minOf(tmp.size, need))
            if (r < 0) throw IOException("الخادم قفل الاتصال في نص جسم الرد")
            need -= r
        }
        return ByteArray(0)
    }

    /** chunked: حجم بالـ hex + \r\n + بيانات + \r\n … لحد حجم 0 وسطر فاضي */
    private fun skipChunked(ins: InputStream, rest: ByteArray): ByteArray {
        val src = Src(ins, rest)
        var total = 0L
        while (true) {
            val sizeLine = src.readLine() ?: throw IOException("chunked ناقص")
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("chunked غلط: $sizeLine")
            if (size == 0L) {
                // trailers لحد سطر فاضي
                while (true) { val t = src.readLine() ?: break; if (t.isEmpty()) break }
                return src.remaining()
            }
            total += size
            if (total > MAX_SKIP_BODY) throw IOException("جسم الرد كبير جداً")
            src.skip(size)
            src.readLine()   // \r\n بعد البيانات
        }
    }

    /** مصدر بايتات: الباقي من الـ buffer الأول وبعده الـ stream */
    private class Src(val ins: InputStream, initial: ByteArray) {
        private var buf = initial; private var pos = 0
        private fun fill(): Boolean {
            val tmp = ByteArray(8192); val r = ins.read(tmp)
            if (r < 0) return false
            buf = tmp.copyOf(r); pos = 0; return true
        }
        fun readByte(): Int { if (pos >= buf.size && !fill()) return -1; return buf[pos++].toInt() and 0xff }
        fun readLine(): String? {
            val sb = StringBuilder()
            while (true) {
                val b = readByte(); if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                if (b == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(b.toChar())
                if (sb.length > 8192) throw IOException("سطر طويل جداً في chunked")
            }
        }
        fun skip(n: Long) {
            var left = n
            while (left > 0) {
                if (pos >= buf.size && !fill()) throw IOException("الخادم قفل في نص الـ chunk")
                val take = minOf(left, (buf.size - pos).toLong()).toInt()
                pos += take; left -= take
            }
        }
        fun remaining(): ByteArray = if (pos < buf.size) buf.copyOfRange(pos, buf.size) else ByteArray(0)
    }

    private fun indexOfCrlfCrlf(d: ByteArray): Int {
        for (i in 0..d.size - 4) if (d[i] == 13.toByte() && d[i + 1] == 10.toByte() && d[i + 2] == 13.toByte() && d[i + 3] == 10.toByte()) return i
        return -1
    }
}
