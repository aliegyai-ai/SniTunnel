package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 2.99.9 «تشخيص Cloudflare» (علي: «نعم» 2026-12-18 07:17): طرق Cloudflare على TCP بتتقطّع على فودافون — فين بالظبط؟
 * لكل عنوان (من دفتر العناوين + عناوين Cloudflare عشوائية) 3 مرات، كل مرحلة لوحدها:
 *  1. TCP: الوصول لعنوان Cloudflare.
 *  2. TLS باسم نطاقنا — ومعاه TLS باسم العنوان نفسه (لو اسم موقع) للمقارنة: لو اسم الموقع بيعدّي واسمنا لأ = فلتر بالاسم.
 *  3. القناة: طلب WebSocket (101) على مسار VLESS زي التطبيق بالظبط.
 *  4. الاستمرار: على أحسن عنوانين — اتصال VLESS حقيقي جوه القناة، وطلب صغير (generate_204) كل 5 ثواني لمدة 40 ثانية.
 * التطبيق مستثنى من الـ VPN، فالتشخيص على الشبكة الحقيقية. الاستهلاك صغير (أقل من 1 ميجا).
 */
object CfDiag {
    private const val TAG = "CfDiag"
    private const val ROUNDS = 3
    private const val TIMEOUT = 6000
    private const val HOLD_SECS = 40
    private const val HOLD_EVERY = 5

    class Stage {
        var ok = 0; var fail = 0; val ms = ArrayList<Long>(); val why = LinkedHashMap<String, Int>()
        fun pass(t: Long) { ok++; ms += t }
        fun bad(w: String) { fail++; why[w] = (why[w] ?: 0) + 1 }
        val tried get() = ok + fail
        fun line(): String = if (tried == 0) "—" else buildString {
            append("$ok/$tried")
            if (ms.isNotEmpty()) append(" (${ms.sorted()[ms.size / 2]}ms)")
            if (why.isNotEmpty()) append(" ✗ " + why.entries.joinToString("، ") { "${it.key}×${it.value}" })
        }
    }

    class Row(val front: String, val ip: String) {
        val tcp = Stage(); val tlsOurs = Stage(); val tlsFront = Stage(); val chan = Stage()
        var hold: String? = null
        var holdOk = 0; var holdTried = 0; var holdCutAt: Int? = null
    }

    data class Result(val at: Long, val net: String, val method: String, val rows: List<Row>, val verdicts: List<String>)

    /** الطريقة اللي بنقلّدها: VLESS · WS · TLS من «خادمي» (هي اللي الاستمرار بيحتاج بياناتها) */
    fun pickProfile(ctx: Context): ServerProfile? {
        val all = ProfileStore.get(ctx).profiles.value
        return all.firstOrNull { it.name.startsWith(MyServer.PREFIX) && it.protocol == ProtocolType.VLESS && it.vNetwork == "ws" && it.vSecurity == "tls" }
            ?: all.firstOrNull { it.protocol == ProtocolType.VLESS && it.vNetwork == "ws" && it.vSecurity == "tls" && it.vUuid.isNotBlank() }
    }

    fun run(ctx: Context, onStep: (String) -> Unit): Result? {
        val p = pickProfile(ctx) ?: return null
        val host = p.vHost.ifBlank { p.vSni }
        val sni = p.vSni.ifBlank { host }
        val path = p.vPath.ifBlank { "/" }
        val netLabel = AddressBook.net(ctx).second
        AppLog.i(TAG, "تشخيص Cloudflare على $netLabel — الطريقة ${p.name}")

        // العناوين: أحسن 6 من الدفتر على الشبكة دي + عنوانين ثابتين + 2 عشوائي من Cloudflare
        onStep("تجهيز العناوين…")
        val fronts = (AddressBook.ranked(ctx).map { it.host.substringBefore(':') }.filter { it.isNotBlank() && it != AddressBook.AUTO }.take(6) +
            listOf("www.speedtest.net", "www.payfort.com")).distinct()
        val rows = ArrayList<Row>()
        val seen = HashSet<String>()
        for (f in fronts) {
            val ip = runCatching { InetAddress.getAllByName(f).firstOrNull { it.address.size == 4 }?.hostAddress }.getOrNull() ?: continue
            if (!AddressPool.isCloudflare(ip) || !seen.add(ip)) continue
            rows += Row(f, ip)
            if (rows.size >= 6) break
        }
        AddressPool.randomCloudflare(2).forEach { if (seen.add(it)) rows += Row(it, it) }

        // المراحل 1–3: كل العناوين مع بعض، 3 مرات لكل عنوان
        onStep("المراحل 1–3 على ${rows.size} عنوان (3 مرات لكل عنوان)…")
        val threads = rows.map { r ->
            Thread {
                repeat(ROUNDS) { i ->
                    stages(r, host, sni, path)
                    if (i < ROUNDS - 1) Thread.sleep(700)
                }
            }.apply { isDaemon = true; start() }
        }
        threads.forEach { it.join(ROUNDS * 3L * (TIMEOUT + 1000)) }

        // المرحلة 4: الاستمرار على أحسن عنوانين عدّوا القناة
        val best = rows.filter { it.chan.ok > 0 }.sortedWith(compareByDescending<Row> { it.chan.ok }.thenBy { it.chan.ms.minOrNull() ?: Long.MAX_VALUE }).take(2)
        if (best.isNotEmpty() && p.vUuid.isNotBlank()) {
            onStep("المرحلة 4: الاستمرار ($HOLD_SECS ثانية على ${best.size} عنوان)…")
            best.map { r -> Thread { hold(r, host, sni, path, p.vUuid) }.apply { isDaemon = true; start() } }
                .forEach { it.join((HOLD_SECS + 30) * 1000L) }
        }
        val res = Result(System.currentTimeMillis(), netLabel, p.name.removePrefix(MyServer.PREFIX), rows,
            verdicts(rows, best.isNotEmpty()) + listOfNotNull(CfIps.summary()?.let { "ذاكرة العناوين على هذه الشبكة: $it" }))
        AppLog.i(TAG, "تشخيص Cloudflare انتهى — " + res.verdicts.joinToString(" | "))
        return res
    }

    private fun connect(ip: String): Pair<Socket, Long> {
        val t = System.nanoTime()
        val s = Socket()
        try { AddressPool.tcpConnect(s, ip, 443, TIMEOUT) } catch (e: Exception) { runCatching { s.close() }; throw e }
        s.soTimeout = TIMEOUT
        return s to (System.nanoTime() - t) / 1_000_000
    }

    private fun tls(raw: Socket, name: String, verify: Boolean): SSLSocket {
        val f = SSLSocketFactory.getDefault() as SSLSocketFactory
        val s = f.createSocket(raw, name, 443, true) as SSLSocket
        s.startHandshake()
        if (verify && !javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(name, s.session))
            throw javax.net.ssl.SSLPeerUnverifiedException("cert")
        return s
    }

    /** سبب الفشل بكلام مفهوم — [afterName] = الفشل حصل بعد ما بعتنا الاسم */
    private fun why(e: Throwable, afterName: Boolean): String {
        val m = (e.message ?: "").lowercase()
        return when {
            e is java.net.SocketTimeoutException -> if (afterName) "تجاهل بعد الاسم" else "مهلة"
            e is javax.net.ssl.SSLPeerUnverifiedException || "cert" in m || "trust" in m -> "شهادة غريبة"
            "refused" in m -> "رفض"
            "reset" in m || "closed" in m || "eof" in m || "broken pipe" in m || e is java.io.EOFException ->
                if (afterName) "قطع بعد الاسم" else "قطع"
            "unreachable" in m || "no route" in m -> "لا طريق"
            else -> e.javaClass.simpleName
        }
    }

    private fun stages(r: Row, host: String, sni: String, path: String) {
        // 1+2+3 على نفس الاتصال (زي التطبيق)
        val (raw, ms) = try { connect(r.ip) } catch (e: Exception) { r.tcp.bad(why(e, false)); return }
        r.tcp.pass(ms)
        try {
            val t0 = System.nanoTime()
            val s = try { tls(raw, sni, verify = true) } catch (e: Exception) { r.tlsOurs.bad(why(e, true)); null }
            if (s != null) {
                r.tlsOurs.pass((System.nanoTime() - t0) / 1_000_000)
                val t1 = System.nanoTime()
                try {
                    val code = wsUpgrade(s, host, path)
                    if (code == 101) r.chan.pass((System.nanoTime() - t1) / 1_000_000) else r.chan.bad("رد $code")
                } catch (e: Exception) { r.chan.bad(why(e, false)) }
            }
        } finally { runCatching { raw.close() } }
        // 2ب: نفس العنوان باسم الموقع نفسه — للمقارنة بس
        if (r.front != r.ip) {
            val (raw2, _) = try { connect(r.ip) } catch (_: Exception) { return }
            try {
                val t = System.nanoTime()
                tls(raw2, r.front, verify = false)
                r.tlsFront.pass((System.nanoTime() - t) / 1_000_000)
            } catch (e: Exception) { r.tlsFront.bad(why(e, true)) } finally { runCatching { raw2.close() } }
        }
    }

    /** طلب WebSocket — بيرجّع كود الرد (101 = القناة اتفتحت) */
    private fun wsUpgrade(s: Socket, host: String, path: String): Int {
        val req = "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
        s.getOutputStream().apply { write(req.toByteArray()); flush() }
        val inp = s.getInputStream()
        val head = StringBuilder()
        while (head.length < 4096 && !head.endsWith("\r\n\r\n")) {
            val b = inp.read(); if (b < 0) break
            head.append(b.toChar())
        }
        return head.lineSequence().firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
    }

    // ---------- المرحلة 4: VLESS حقيقي جوه WebSocket ----------

    private fun hold(r: Row, host: String, sni: String, path: String, uuid: String) {
        val t0 = System.currentTimeMillis()
        var sock: Socket? = null
        try {
            val (raw, _) = connect(r.ip); sock = raw
            val s = tls(raw, sni, verify = true)
            s.soTimeout = 10000
            if (wsUpgrade(s, host, path) != 101) { r.hold = "لم تُفتح القناة"; return }
            val out = s.getOutputStream(); val inp = s.getInputStream()
            val get = "GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nUser-Agent: Mozilla/5.0\r\nConnection: keep-alive\r\n\r\n".toByteArray()
            wsSend(out, vlessHeader(uuid, "www.gstatic.com", 80) + get)
            var first = true
            val buf = StringBuilder()
            while (true) {
                r.holdTried++
                // رد VLESS (أول مرة: بايت الإصدار + طول الإضافات) وبعده رد HTTP
                val deadline = System.currentTimeMillis() + 10000
                var got = false
                while (System.currentTimeMillis() < deadline) {
                    val data = wsRead(inp) ?: throw java.io.EOFException("closed")
                    var off = 0
                    if (first && data.size >= 2) { off = 2 + (data[1].toInt() and 0xFF); first = false }
                    if (off < data.size) buf.append(String(data, off, data.size - off, Charsets.ISO_8859_1))
                    val i = buf.indexOf("HTTP/1.1 204")
                    if (i >= 0) { val end = buf.indexOf("\r\n\r\n", i); if (end >= 0) { buf.delete(0, end + 4); got = true; break } }
                }
                if (!got) throw java.net.SocketTimeoutException("no reply")
                r.holdOk++
                val el = ((System.currentTimeMillis() - t0) / 1000).toInt()
                if (el >= HOLD_SECS) break
                Thread.sleep(HOLD_EVERY * 1000L)
                wsSend(out, get)
            }
            r.hold = "✓ استمر يعمل $HOLD_SECS ثانية (${r.holdOk}/${r.holdTried} طلب)"
        } catch (e: Exception) {
            val el = ((System.currentTimeMillis() - t0) / 1000).toInt()
            r.holdCutAt = el
            r.hold = "✗ انقطع بعد $el ثانية (نجح ${r.holdOk}/${r.holdTried} طلب) — ${why(e, false)}"
        } finally { runCatching { sock?.close() } }
    }

    private fun vlessHeader(uuid: String, dst: String, port: Int): ByteArray {
        val hex = uuid.replace("-", "")
        val id = ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        val d = dst.toByteArray()
        return byteArrayOf(0) + id + byteArrayOf(0, 1, (port shr 8).toByte(), port.toByte(), 2, d.size.toByte()) + d
    }

    /** إطار WebSocket ثنائي من العميل (لازم مقنّع) */
    private fun wsSend(out: OutputStream, payload: ByteArray) {
        val h = java.io.ByteArrayOutputStream()
        h.write(0x82)
        when {
            payload.size < 126 -> h.write(0x80 or payload.size)
            payload.size < 65536 -> { h.write(0x80 or 126); h.write(payload.size shr 8); h.write(payload.size and 0xFF) }
            else -> throw IllegalArgumentException("big")
        }
        val mask = ByteArray(4).also { java.security.SecureRandom().nextBytes(it) }
        h.write(mask)
        h.write(ByteArray(payload.size) { i -> (payload[i].toInt() xor mask[i % 4].toInt()).toByte() })
        out.write(h.toByteArray()); out.flush()
    }

    /** إطار بيانات من الخادم (بيتخطّى ping/pong) — null = الخادم قفل */
    private fun wsRead(inp: InputStream): ByteArray? {
        while (true) {
            val b0 = inp.read(); if (b0 < 0) return null
            val b1 = inp.read(); if (b1 < 0) return null
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((read1(inp) shl 8) or read1(inp)).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or read1(inp).toLong() } }
            val mask = if ((b1 and 0x80) != 0) ByteArray(4) { read1(inp).toByte() } else null
            if (len > 1_000_000) throw java.io.IOException("frame")
            val data = ByteArray(len.toInt())
            var o = 0
            while (o < data.size) { val n = inp.read(data, o, data.size - o); if (n < 0) return null; o += n }
            if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (b0 and 0x0F) {
                8 -> return null
                0, 1, 2 -> return data
                else -> continue
            }
        }
    }

    private fun read1(inp: InputStream): Int { val b = inp.read(); if (b < 0) throw java.io.EOFException(); return b }

    // ---------- الخلاصة ----------

    private fun verdicts(rows: List<Row>, held: Boolean): List<String> {
        val v = ArrayList<String>()
        val tcpOk = rows.sumOf { it.tcp.ok }; val tcpAll = rows.sumOf { it.tcp.tried }
        val ours = rows.sumOf { it.tlsOurs.ok }; val oursAll = rows.sumOf { it.tlsOurs.tried }
        val front = rows.sumOf { it.tlsFront.ok }; val frontAll = rows.sumOf { it.tlsFront.tried }
        val chan = rows.sumOf { it.chan.ok }; val chanAll = rows.sumOf { it.chan.tried }
        if (tcpAll == 0 || rows.isEmpty()) return listOf("لم يُجرَّب أي عنوان Cloudflare (مشكلة DNS؟)")
        if (tcpOk * 2 < tcpAll) v += "المرحلة 1: الوصول إلى عناوين Cloudflare نفسها ضعيف ($tcpOk/$tcpAll) — حجب أو إبطاء بالعنوان"
        if (oursAll > 0 && ours * 2 < oursAll) {
            v += if (frontAll > 0 && front * 2 >= frontAll)
                "المرحلة 2: اسم نطاقك يُحجب ($ours/$oursAll) واسم الموقع على العنوان نفسه يمر ($front/$frontAll) — حجب بالاسم"
            else "المرحلة 2: يفشل TLS عموماً على هذه العناوين (باسمنا $ours/$oursAll · باسم الموقع $front/$frontAll)"
        }
        if (chanAll > 0 && chan * 2 < chanAll) v += "المرحلة 3: مرّ الاسم لكن القناة لم تُفتح ($chan/$chanAll) — المشكلة بين Cloudflare والخادم أو في شكل الطلب"
        rows.filter { it.holdCutAt != null }.forEach { v += "المرحلة 4: انقطع الاتصال بعد ${it.holdCutAt} ثانية على ${it.front}" }
        val slow = rows.flatMap { it.tlsOurs.ms }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        if (slow != null && slow > 1500) v += "المصافحة باسمنا بطيئة (الوسيط ${slow}ms) — وهذا سبب بطء الاتصال"
        if (v.isEmpty()) v += if (held) "نجحت كل المراحل ✓ — الانقطاع غير ظاهر الآن (أعد التشخيص حين تفشل الطرق)"
            else "نجحت المراحل 1–3 ✓"
        return v
    }

    fun text(r: Result): String = buildString {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        appendLine("تشخيص Cloudflare — ${fmt.format(Date(r.at))} — ${r.net} — الطريقة: ${r.method}")
        r.verdicts.forEach { appendLine("• $it") }
        r.rows.forEach { w ->
            val name = if (w.front == w.ip) "${w.ip} (عشوائي)" else "${w.front} → ${w.ip}"
            appendLine("$name: TCP ${w.tcp.line()} · TLS باسمنا ${w.tlsOurs.line()}" +
                (if (w.front != w.ip) " · TLS باسم الموقع ${w.tlsFront.line()}" else "") +
                " · القناة ${w.chan.line()}" + (w.hold?.let { " · الاستمرار $it" } ?: ""))
        }
    }
}
