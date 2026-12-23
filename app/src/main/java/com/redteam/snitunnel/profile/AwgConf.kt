package com.redteam.snitunnel.profile

import android.util.Base64

/**
 * تحويل بين ملف .conf بتاع AmneziaWG (نفس صيغة تطبيق AmneziaWG وawg-setup.sh) وبين ServerProfile.
 * الاستيراد بيقرا الملف خانة خانة، والبناء بيكتب ملف كامل من الخانات عشان المحرّك (libawg.so) يقراه.
 */
object AwgConf {

    /** النص شكله ملف AmneziaWG/WireGuard؟ */
    fun looksLike(text: String): Boolean =
        text.contains("[Interface]", ignoreCase = true) && text.contains("[Peer]", ignoreCase = true)

    private val obfKeys = listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4")
    private val extraKeys = listOf("i2", "i3", "i4", "i5")
    /** 2.99.52: شكل الحزم (native/awgsocks/shape.go) — تعليق، فأي تطبيق AmneziaWG تاني بيتجاهله */
    private val SHAPE = Regex("^#shape\\b.*\\bcut=(\\d+)")

    /** بيحوّل ملف .conf لبروفايل جديد — بيرمي IllegalArgumentException برسالة واضحة لو فيه خانة أساسية ناقصة */
    fun parse(text: String, name: String = ""): ServerProfile {
        val iface = linkedMapOf<String, String>()
        val peer = linkedMapOf<String, String>()
        val extra = StringBuilder()
        var section = ""
        var peers = 0
        var cut = 0
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            SHAPE.find(line)?.let { cut = it.groupValues[1].toIntOrNull() ?: 0 }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@forEach
            if (line.startsWith("[")) {
                section = line.trim('[', ']', ' ').lowercase()
                if (section == "peer") peers++
                return@forEach
            }
            val eq = line.indexOf('=')
            if (eq < 0) return@forEach
            val k = line.substring(0, eq).trim().lowercase()
            val v = line.substring(eq + 1).trim()
            when (section) {
                "interface" -> {
                    if (k in extraKeys) extra.append(line.substring(0, eq).trim()).append(" = ").append(v).append('\n')
                    else iface[k] = v
                }
                "peer" -> if (peers == 1) peer[k] = v
            }
        }
        val priv = iface["privatekey"].orEmpty()
        val pub = peer["publickey"].orEmpty()
        val ep = peer["endpoint"].orEmpty()
        require(priv.isNotBlank()) { "الملف ينقصه PrivateKey في قسم [Interface]" }
        require(pub.isNotBlank()) { "الملف ينقصه PublicKey في قسم [Peer]" }
        require(ep.isNotBlank()) { "الملف ينقصه Endpoint في قسم [Peer]" }

        val i1 = iface["i1"]
        val mode = AwgPresets.detect(i1)
        val host = ep.substringBeforeLast(':')
        return ServerProfile(
            name = name.ifBlank {
                "AWG · $host" + when (mode) {
                    AwgPresets.YOUTUBE -> " · YouTube"
                    AwgPresets.VODAFONE -> " · Vodafone"
                    else -> ""
                }
            },
            protocol = ProtocolType.AMNEZIAWG,
            awgEndpoint = ep,
            awgPrivateKey = priv,
            awgPublicKey = pub,
            awgPsk = peer["presharedkey"].orEmpty(),
            awgAddress = iface["address"] ?: "10.66.66.2/32",
            awgDns = iface["dns"] ?: "1.1.1.1, 8.8.8.8",
            awgMtu = iface["mtu"]?.toIntOrNull() ?: 1280,
            awgCut = cut.coerceIn(0, 1000),
            awgKeepalive = peer["persistentkeepalive"]?.toIntOrNull() ?: 25,
            awgJc = iface["jc"].orEmpty(), awgJmin = iface["jmin"].orEmpty(), awgJmax = iface["jmax"].orEmpty(),
            awgS1 = iface["s1"].orEmpty(), awgS2 = iface["s2"].orEmpty(),
            awgS3 = iface["s3"].orEmpty(), awgS4 = iface["s4"].orEmpty(),
            awgH1 = iface["h1"].orEmpty(), awgH2 = iface["h2"].orEmpty(),
            awgH3 = iface["h3"].orEmpty(), awgH4 = iface["h4"].orEmpty(),
            awgI1Mode = mode,
            awgI1Custom = if (mode == AwgPresets.CUSTOM) i1.orEmpty() else "",
            awgExtra = extra.toString().trim()
        )
    }

    /** بيكتب ملف .conf كامل من خانات البروفايل */
    fun build(p: ServerProfile): String = buildString {
        if (p.awgCut > 0) append("#shape cut=").append(p.awgCut).append('\n')
        append("[Interface]\n")
        append("PrivateKey = ").append(p.awgPrivateKey.trim()).append('\n')
        append("Address = ").append(p.awgAddress.trim().ifBlank { "10.66.66.2/32" }).append('\n')
        append("DNS = ").append(p.awgDns.trim().ifBlank { "1.1.1.1, 8.8.8.8" }).append('\n')
        append("MTU = ").append(p.awgMtu).append('\n')
        listOf("Jc" to p.awgJc, "Jmin" to p.awgJmin, "Jmax" to p.awgJmax,
            "S1" to p.awgS1, "S2" to p.awgS2, "S3" to p.awgS3, "S4" to p.awgS4,
            "H1" to p.awgH1, "H2" to p.awgH2, "H3" to p.awgH3, "H4" to p.awgH4
        ).forEach { (k, v) -> if (v.isNotBlank()) append(k).append(" = ").append(v.trim()).append('\n') }
        AwgPresets.i1For(p.awgI1Mode, p.awgI1Custom, p.awgI1Sni)?.let { append("I1 = ").append(it).append('\n') }
        p.awgExtra.lineSequence().map { it.trim() }.filter { it.contains('=') }.forEach { append(it).append('\n') }
        append("\n[Peer]\n")
        append("PublicKey = ").append(p.awgPublicKey.trim()).append('\n')
        if (p.awgPsk.isNotBlank()) append("PresharedKey = ").append(p.awgPsk.trim()).append('\n')
        append("Endpoint = ").append(p.awgEndpoint.trim()).append('\n')
        append("AllowedIPs = 0.0.0.0/0\n")
        if (p.awgKeepalive > 0) append("PersistentKeepalive = ").append(p.awgKeepalive).append('\n')
    }

    private fun validKey(k: String): Boolean = try {
        Base64.decode(k.trim(), Base64.DEFAULT).size == 32
    } catch (_: Exception) { false }

    /** رسالة خطأ واضحة لو فيه خانة غلط، أو null لو الإعداد سليم */
    fun validate(p: ServerProfile): String? {
        val ep = p.awgEndpoint.trim()
        val port = ep.substringAfterLast(':', "").toIntOrNull()
        return when {
            ep.isBlank() -> "أدخل عنوان الخادم بالصيغة IP:Port (مثل 1.2.3.4:51443)"
            !ep.contains(':') || port == null || port !in 1..65535 -> "صيغة Endpoint غير صحيحة — المطلوب IP:Port"
            p.awgPrivateKey.isBlank() -> "أدخل Private Key (من ملف awg-client.conf)"
            !validKey(p.awgPrivateKey) -> "Private Key غير صحيح — يجب أن يكون مفتاحاً بصيغة base64 (44 حرفاً)"
            p.awgPublicKey.isBlank() -> "أدخل Public Key الخاص بالخادم"
            !validKey(p.awgPublicKey) -> "Public Key غير صحيح — يجب أن يكون مفتاحاً بصيغة base64 (44 حرفاً)"
            p.awgPsk.isNotBlank() && !validKey(p.awgPsk) -> "مفتاح Preshared غير صحيح — اتركه فارغاً أو انسخه كاملاً"
            p.awgMtu !in 576..1500 -> "قيمة MTU يجب أن تكون بين 576 و1500"
            p.awgCut !in 0..1000 -> "عدد الحزم لكل منفذ يجب أن يكون بين 0 و1000"
            listOf(p.awgJc, p.awgJmin, p.awgJmax, p.awgS1, p.awgS2, p.awgS3, p.awgS4)
                .any { it.isNotBlank() && it.trim().toIntOrNull() == null } -> "قيم Jc وJmin وJmax وS1–S4 يجب أن تكون أرقاماً"
            listOf(p.awgH1, p.awgH2, p.awgH3, p.awgH4)
                .any { it.isNotBlank() && !Regex("^\\d+(-\\d+)?$").matches(it.trim()) } -> "قيم H1–H4 يجب أن تكون رقماً أو نطاقاً مثل 100-200"
            p.awgI1Mode == AwgPresets.CUSTOM && p.awgI1Custom.isBlank() -> "اخترت حزمة I1 مخصصة لكن الخانة فارغة"
            p.awgI1Mode == AwgPresets.SNI && !QuicInitial.validSni(p.awgI1Sni) -> "اكتب اسم موقع صحيح لحزمة I1 (مثل www.google.com)"
            else -> null
        }
    }
}
