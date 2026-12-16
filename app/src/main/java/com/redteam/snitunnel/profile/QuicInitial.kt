package com.redteam.snitunnel.profile

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * بيبني حزمة QUIC Initial حقيقية (QUIC v1 — RFC 9000/9001) فيها TLS ClientHello باسم الموقع (SNI) اللي تختاره،
 * بنفس شكل حزم يوتيوب وفودافون الجاهزة بالظبط (نفس الامتدادات وALPN h3 ونفس الطول 1200 بايت).
 * أي جهاز بيفحص الشبكة بيقدر يفك تشفير الحزمة دي (مفاتيح Initial معروفة) ويشوف جواها اسم الموقع.
 *
 * كل مرة بتتبني بمعرّفات ومفاتيح عشوائية جديدة — زي المتصفح الحقيقي.
 */
object QuicInitial {
    private val SALT = hex("38762cf7f55934b34d179ae6a4c80cadccbb7f0a")
    private const val DATAGRAM = 1200
    private val rnd = SecureRandom()

    /** اسم موقع صالح كـ SNI؟ */
    fun validSni(name: String): Boolean {
        val n = name.trim()
        return n.length in 3..253 && n.contains('.') &&
            Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$").matches(n)
    }

    /** الحزمة كاملة (1200 بايت) بصيغة I1 بتاعة AmneziaWG: <b 0x…> */
    fun i1(sni: String): String = "<b 0x" + toHex(build(sni)) + ">"

    fun build(sni: String): ByteArray {
        val name = sni.trim().lowercase()
        require(validSni(name)) { "اسم الموقع غير صالح: $sni" }
        val dcid = random(8)
        val scid = random(8)
        val hello = clientHello(name, scid)

        // CRYPTO frame (type 6, offset 0, length) — من غير PADDING جوه الحزمة، والباقي أصفار بعدها (زي الحزم الجاهزة)
        val payload = ByteArrayOutputStream().apply {
            write(0x06); write(varint(0)); write(varint(hello.size.toLong())); write(hello)
        }.toByteArray()

        val pnLen = 2
        val length = pnLen + payload.size + 16
        val header = ByteArrayOutputStream().apply {
            write(0xC0 or (pnLen - 1))          // Long header، نوع Initial، رقم الحزمة 2 بايت
            write(byteArrayOf(0, 0, 0, 1))      // QUIC v1
            write(dcid.size); write(dcid)
            write(scid.size); write(scid)
            write(0)                            // لا يوجد token
            write(varint2(length))
            write(byteArrayOf(0, 0))            // packet number = 0
        }.toByteArray()
        val pnOffset = header.size - pnLen

        // مفاتيح Initial للعميل (مشتقة من DCID)
        val initial = hmac(SALT, dcid)
        val secret = expandLabel(initial, "client in", 32)
        val key = expandLabel(secret, "quic key", 16)
        val iv = expandLabel(secret, "quic iv", 12)
        val hp = expandLabel(secret, "quic hp", 16)

        val gcm = Cipher.getInstance("AES/GCM/NoPadding")
        gcm.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) // nonce = iv xor pn(0)
        gcm.updateAAD(header)
        val sealed = gcm.doFinal(payload)

        val packet = header + sealed
        // حماية الهيدر
        val sample = packet.copyOfRange(pnOffset + 4, pnOffset + 20)
        val ecb = Cipher.getInstance("AES/ECB/NoPadding")
        ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hp, "AES"))
        val mask = ecb.doFinal(sample)
        packet[0] = (packet[0].toInt() xor (mask[0].toInt() and 0x0f)).toByte()
        for (i in 0 until pnLen) packet[pnOffset + i] = (packet[pnOffset + i].toInt() xor mask[1 + i].toInt()).toByte()

        require(packet.size <= DATAGRAM) { "اسم الموقع طويل جداً" }
        return packet.copyOf(DATAGRAM)   // أصفار حتى 1200 بايت
    }

    // ───────────────────────── TLS ClientHello ─────────────────────────

    private fun clientHello(sni: String, scid: ByteArray): ByteArray {
        val ext = ByteArrayOutputStream()
        // key_share: x25519 + secp256r1 (نفس ترتيب الحزم الجاهزة)
        val x25519 = random(32)
        val p256 = p256Point()
        val shares = ByteArrayOutputStream().apply {
            write(u16(0x001d)); write(u16(x25519.size)); write(x25519)
            write(u16(0x0017)); write(u16(p256.size)); write(p256)
        }.toByteArray()
        ext.write(extension(0x0033, u16(shares.size) + shares))
        ext.write(extension(0x002b, hex("020304")))                                   // supported_versions: TLS 1.3
        ext.write(extension(0x000d, hex("0012040308040401050308050501020108070808"))) // signature_algorithms
        ext.write(extension(0x000a, hex("0006001d00170018")))                         // supported_groups
        val host = sni.toByteArray(Charsets.US_ASCII)
        val sniList = byteArrayOf(0) + u16(host.size) + host
        ext.write(extension(0x0000, u16(sniList.size) + sniList))                     // server_name
        ext.write(extension(0x0010, hex("0003026833")))                               // ALPN: h3
        ext.write(extension(0x0039, transportParams(scid)))                           // quic_transport_parameters
        val exts = ext.toByteArray()

        val body = ByteArrayOutputStream().apply {
            write(hex("0303"))                       // legacy_version
            write(random(32))                        // random
            write(0)                                 // session id فاضي (مثل QUIC)
            write(hex("0006130213011303"))           // cipher suites
            write(hex("0100"))                       // compression: null
            write(u16(exts.size)); write(exts)
        }.toByteArray()
        return byteArrayOf(0x01, (body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()) + body
    }

    /** نفس معاملات النقل اللي في حزمة يوتيوب الجاهزة، مع initial_source_connection_id = SCID الجديد */
    private fun transportParams(scid: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        fun p(id: Int, v: ByteArray) { write(varint(id.toLong())); write(varint(v.size.toLong())); write(v) }
        p(0x01, hex("8000ea60"))     // max_idle_timeout
        p(0x04, hex("80100000"))     // initial_max_data
        p(0x05, hex("80100000"))
        p(0x06, hex("80100000"))
        p(0x07, hex("80100000"))
        p(0x08, hex("4080"))         // initial_max_streams_bidi
        p(0x09, hex("4080"))
        p(0x0a, hex("03"))
        p(0x0b, hex("19"))
        p(0x0e, hex("08"))
        p(0x0f, scid)                // initial_source_connection_id
        p(0x11, hex("00000001000000016b3343cf")) // version_information (v1 + نسخة GREASE مثل الأصل)
    }.toByteArray()

    /** مفتاح عام حقيقي على منحنى P-256 (65 بايت 04||X||Y)، ولو مش متاح نقطة عشوائية بنفس الشكل */
    private fun p256Point(): ByteArray = try {
        val g = java.security.KeyPairGenerator.getInstance("EC")
        g.initialize(java.security.spec.ECGenParameterSpec("secp256r1"), rnd)
        val pub = g.generateKeyPair().public as java.security.interfaces.ECPublicKey
        byteArrayOf(4) + fixed32(pub.w.affineX) + fixed32(pub.w.affineY)
    } catch (_: Exception) {
        byteArrayOf(4) + random(64)
    }

    private fun fixed32(v: java.math.BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    // ───────────────────────── أدوات ─────────────────────────

    private fun extension(type: Int, data: ByteArray) = u16(type) + u16(data.size) + data
    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun varint(v: Long): ByteArray = when {
        v < 64 -> byteArrayOf(v.toByte())
        v < 16384 -> varint2(v.toInt())
        v < 1073741824 -> byteArrayOf((0x80 or (v shr 24).toInt()).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        else -> throw IllegalArgumentException("varint")
    }
    private fun varint2(v: Int) = byteArrayOf((0x40 or (v shr 8)).toByte(), v.toByte())

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    /** HKDF-Expand-Label (TLS 1.3) — طول الناتج ≤ 32 فكفاية بلوك واحد */
    private fun expandLabel(secret: ByteArray, label: String, len: Int): ByteArray {
        val full = ("tls13 $label").toByteArray(Charsets.US_ASCII)
        val info = u16(len) + byteArrayOf(full.size.toByte()) + full + byteArrayOf(0)
        return hmac(secret, info + byteArrayOf(1)).copyOf(len)
    }

    private fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun toHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
