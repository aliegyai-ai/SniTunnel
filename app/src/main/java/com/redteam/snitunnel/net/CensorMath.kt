package com.redteam.snitunnel.net

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * 2.99.36 (#86): الحسابات الصافية لـ«مكان الحجب» — من غير أندرويد عشان تتختبر في CI.
 *
 * الفكرة: رسالة ClientHello باسم محجوب بتتبعت بـ TTL محدود (عدد قفزات). لو جهاز الحجب على بُعد k قفزة،
 * فأي TTL أقل من k الرسالة بتموت قبل ما توصله (مافيش رد)، ومن k وطالع هو بيشوفها ويحقن RST أو يقفل الاتصال.
 * فأول TTL بيجيب «قطع» = مكان الحجب. ونفس الفكرة باسم عادي: أول TTL بيجيب رد من الخادم = بُعد الخادم.
 */
object CensorMath {
    /** رد المجس الواحد */
    enum class Reply { DATA, RESET, CLOSED, TIMEOUT, NOCONNECT }

    fun injected(r: Reply?) = r == Reply.RESET || r == Reply.CLOSED

    /**
     * أقرب قفزة بيبدأ عندها القطع وبيستمر: أول k فيها قطع، والقفزة اللي بعدها (لو اتقاست) قطع كمان —
     * عشان RST واحد عشوائي من راوتر في النص مايتحسبش جهاز حجب.
     */
    fun censorHop(byTtl: Map<Int, Reply>): Int? {
        val ks = byTtl.keys.sorted()
        for ((i, k) in ks.withIndex()) {
            if (!injected(byTtl[k])) continue
            val next = ks.getOrNull(i + 1) ?: return k
            if (injected(byTtl[next])) return k
        }
        return null
    }

    /** أول قفزة جاب فيها الخادم رد (بيانات) */
    fun serverHop(byTtl: Map<Int, Reply>): Int? = byTtl.keys.sorted().firstOrNull { byTtl[it] == Reply.DATA }

    /** مكان الحجب بالكلام: جنبك، جوه شبكة المشغّل، ولا عند البوابة قبل الخادم */
    fun where(censor: Int, server: Int?): String = when {
        censor <= 2 -> "ملاصق لك (أول قفزتين) — غالباً جهاز الفحص عند برج أو بوابة المشغّل نفسها"
        server == null -> "على بُعد $censor قفزة"
        censor >= server -> "عند الخادم أو بعده — الحجب غالباً ليس من شبكتك"
        censor * 2 <= server -> "داخل شبكة المشغّل (القفزة $censor من $server)"
        else -> "قرب البوابة الدولية (القفزة $censor من $server)"
    }

    // ───────────────────────── ClientHello ─────────────────────────

    private val rnd = SecureRandom()

    /**
     * ClientHello عادي (TLS 1.3 مع 1.2) فيه الاسم — كفاية إن فاحص الأسماء يقراه، ومش لازم يكمّل مصافحة.
     * key_share عشوائي (32 بايت) عشان الشكل يبقى طبيعي.
     */
    fun clientHello(sni: String): ByteArray {
        val ext = ByteArrayOutputStream()
        val host = sni.toByteArray(Charsets.US_ASCII)
        val sniList = byteArrayOf(0) + u16(host.size) + host
        ext.write(extension(0x0000, u16(sniList.size) + sniList))                     // server_name
        ext.write(extension(0x000a, hex("0006001d00170018")))                         // supported_groups
        ext.write(extension(0x000b, hex("0100")))                                     // ec_point_formats
        ext.write(extension(0x000d, hex("0012040308040401050308050501020108070808"))) // signature_algorithms
        ext.write(extension(0x0010, hex("000c02683208687474702f312e31")))             // ALPN: h2, http/1.1
        ext.write(extension(0x002b, hex("0403040303")))                               // supported_versions: 1.3, 1.2
        ext.write(extension(0x002d, hex("0101")))                                     // psk_key_exchange_modes
        val share = random(32)
        val shares = u16(0x001d) + u16(share.size) + share
        ext.write(extension(0x0033, u16(shares.size) + shares))                       // key_share: x25519
        val exts = ext.toByteArray()
        val sid = random(32)
        // cipher suites: TLS_AES_128_GCM, TLS_AES_256_GCM, TLS_CHACHA20, ECDHE-ECDSA-AES128-GCM, ECDHE-RSA-AES128-GCM
        val b = ByteArrayOutputStream().apply {
            write(hex("0303")); write(random(32))
            write(sid.size); write(sid)
            write(hex("000a130113021303c02bc02f"))
            write(hex("0100"))
            write(u16(exts.size)); write(exts)
        }.toByteArray()
        val hs = byteArrayOf(0x01, (b.size shr 16).toByte(), (b.size shr 8).toByte(), b.size.toByte()) + b
        return byteArrayOf(0x16, 0x03, 0x01) + u16(hs.size) + hs
    }

    /** يطلّع الاسم من ClientHello (للاختبار) — null لو الشكل غلط */
    fun sniOf(rec: ByteArray): String? = runCatching {
        fun u16at(i: Int) = ((rec[i].toInt() and 0xff) shl 8) or (rec[i + 1].toInt() and 0xff)
        if (rec[0] != 0x16.toByte() || rec[5] != 0x01.toByte()) return null
        if (u16at(3) != rec.size - 5) return null
        var i = 5 + 4 + 2 + 32
        i += 1 + (rec[i].toInt() and 0xff)       // session id
        i += 2 + u16at(i)                        // cipher suites
        i += 1 + (rec[i].toInt() and 0xff)       // compression
        val end = i + 2 + u16at(i); i += 2
        while (i < end) {
            val type = u16at(i); val len = u16at(i + 2)
            if (type == 0) {
                val n = u16at(i + 7)
                return String(rec, i + 9, n, Charsets.US_ASCII)
            }
            i += 4 + len
        }
        null
    }.getOrNull()

    private fun extension(type: Int, data: ByteArray) = u16(type) + u16(data.size) + data
    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
