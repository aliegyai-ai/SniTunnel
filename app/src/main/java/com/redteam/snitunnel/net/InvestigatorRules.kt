package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.AwgShapes

/**
 * 2.99.50 (problems.md #100): حكم «المحقّق» ← كلام مفهوم وترتيب لمستكشف المسارات. Kotlin صافي من غير أندرويد عشان يتختبر في CI.
 * الحكم نفسه بيتحسب في native/witness/brain.go (نفس أسماء الأنواع).
 *
 * الترتيب بس: المتوقّع يعدّي الأول، وبعده اللي مانعرفش عنه (Cloudflare)، والمتوقّع يتحجب في الآخر. **مفيش طريقة بتتلغي.**
 */
object InvestigatorRules {
    /** [sets] = التفسيرات الممكنة (واحد غالباً، وأكتر لو مايتفرقوش عن بعض). [name] = الاسم اللي اتجرّب */
    data class Verdict(val status: String, val sets: List<Set<String>>, val name: String,
                       val tcpPort: Int = 443, val udpPort: Int = 443) {
        val usable get() = status == "ok" && sets.isNotEmpty()
    }

    enum class Path { HYSTERIA, AWG, DIRECT_TLS, OTHER }

    /**
     * طريقة زي ما الشبكة بتشوفها. [port] = 0 لو بيتنقّل بين منافذ. [name] = فاضي لو بيتغيّر لوحده.
     * [frag] (2.99.51) = شكل تقسيم أول رسالة ([TlsTricks.FRAG_MODES]، فاضي = الافتراضي، null = من غير تقسيم).
     * [reality] = false لـ SSH-TLS: شكل أول رسالة مختلف، فمش في جدول التوأم.
     * [cut] و[mtu] (2.99.52) = شكل حزم AmneziaWG ([com.redteam.snitunnel.profile.AwgShapes]).
     */
    data class Way(val path: Path, val port: Int = 0, val name: String = "", val obfs: Boolean = false, val trick: Boolean = false,
                   val frag: String? = null, val reality: Boolean = true,
                   val cut: Int = 0, val mtu: Int = 1280)

    private val UDP_ALL = setOf("udp_up", "udp_down", "udp_first", "udp_first_ok", "udp_big")

    /** الطريقة دي بتتحجب تحت [rules]؟ null = مانعرفش */
    fun blocked(rules: Set<String>, w: Way, v: Verdict): Boolean? = when (w.path) {
        Path.AWG -> when {
            rules.any { it == "udp_up" || it == "udp_down" || it == "udp_first" } -> true
            "udp_first_ok" in rules && w.cut != 1 -> true
            "udp_big" in rules && w.mtu > AwgShapes.SMALL -> true
            "udp_443" in rules && w.port == v.udpPort -> true
            "udp_443" in rules && w.port == 0 -> null
            "quic_only" in rules -> if (w.cut == 1) true else null    // أول حزمة منه شكلها QUIC — ممكن تعدّي (ومع منفذ لكل حزمة مالهاش مكان)
            "udp_big" in rules && w.mtu > AwgShapes.TINY -> null      // الحد نفسه مش معروف
            else -> false
        }
        Path.HYSTERIA -> when {
            rules.any { it in UDP_ALL } -> true
            "udp_443" in rules && w.port == v.udpPort -> true
            "udp_443" in rules && w.port == 0 -> null
            "no_quic" in rules -> !w.obfs
            "quic_only" in rules -> w.obfs
            else -> false
        }
        Path.DIRECT_TLS -> when {
            "tcp_up" in rules || "tcp_down" in rules -> true
            "tcp_443" in rules && w.port == v.tcpPort -> true
            "sni_reset" in rules || "sni_drop" in rules -> when {
                w.name.isBlank() || w.trick || w.frag != null -> null
                else -> w.name.equals(v.name, true)
            }
            "sni_other" in rules -> if (w.name.equals(v.name, true) && w.frag == null) false else null   // متقسّمة: ممكن يمنع اللي مايعرفش يقراه
            else -> false
        }
        Path.OTHER -> null
    }

    /** 0 = متوقّع يعدّي · 1 = مانعرفش · 2 = متوقّع يتحجب */
    fun rank(v: Verdict?, w: Way): Int {
        if (v == null || !v.usable) return 1
        val r = v.sets.map { blocked(it, w, v) }
        return when { r.all { it == false } -> 0; r.all { it == true } -> 2; else -> 1 }
    }

    /** Hysteria2 على منفذه الأساسي متوقّع يعدّي */
    fun udpOpen(v: Verdict?) = v != null && rank(v, Way(Path.HYSTERIA, v.udpPort)) == 0
    fun nameFilter(v: Verdict?) = v != null && v.usable && v.sets.all { s -> s.any { it.startsWith("sni_") } }

    // ---------- الكلام (فصحى) ----------

    private fun iso(s: Any) = "\u2068$s\u2069"

    private fun say(rule: String, v: Verdict): String = when (rule) {
        "none" -> "لا حجب على الطريق المباشر إلى خادمك"
        "tcp_up" -> "طلبات TCP لا تصل إلى خادمك"
        "tcp_down" -> "طلبات TCP تصل إلى خادمك، لكن الرد يُحجب في الطريق"
        "sni_reset" -> "تقطع الشبكة الاتصال عند قراءة الاسم ${iso(v.name)}"
        "sni_drop" -> "تُسقط الشبكة الاتصال بصمت عند قراءة الاسم ${iso(v.name)}"
        "sni_other" -> "تمنع الشبكة بعض أسماء المواقع، والاسم ${iso(v.name)} يمرّ"
        "tls_only" -> "تمنع الشبكة أي اتصال TCP لا يبدأ بـ TLS"
        "tcp_443" -> "المنفذ ${iso(v.tcpPort)} مغلق على TCP، والمنفذ الآخر يعمل"
        "udp_up" -> "حزم UDP لا تصل إلى خادمك"
        "udp_down" -> "حزم UDP تصل إلى خادمك، لكن الرد يُحجب في الطريق"
        "udp_first" -> "تمرّر الشبكة أول حزمة فقط من كل اتصال UDP، ودون رد"
        "udp_first_ok" -> "تمرّر الشبكة أول حزمة فقط من كل اتصال UDP"
        "quic_only" -> "تمنع الشبكة أي UDP ليس بشكل QUIC"
        "no_quic" -> "تمنع الشبكة QUIC، وباقي UDP يمرّ"
        "udp_big" -> "تمنع الشبكة حزم UDP الكبيرة"
        "udp_443" -> "المنفذ ${iso(v.udpPort)} مغلق على UDP، والمنفذ الآخر يعمل"
        else -> rule
    }

    private fun sayAll(s: Set<String>, v: Verdict): String =
        if ("tcp_up" in s && "udp_up" in s) "عنوان خادمك محجوب بالكامل على هذه الشبكة" else s.joinToString("، و") { say(it, v) }

    /** السطر اللي بيظهر في كارت مستكشف المسارات */
    fun line(v: Verdict): String {
        if (v.status == "wait") return "المحقّق: ينتظر تقرير الخادم — يصل مع أول اتصال ناجح"
        if (!v.usable) return "المحقّق: نوع الحجب غير معروف — يعمل مستكشف المسارات وفق ترتيبه المعتاد"
        val hy = rank(v, Way(Path.HYSTERIA, v.udpPort)); val awg = rank(v, Way(Path.AWG, 51443))
        val tls = rank(v, Way(Path.DIRECT_TLS, v.tcpPort, v.name)); val tlsAlt = rank(v, Way(Path.DIRECT_TLS, -1, v.name))
        val first = listOfNotNull(
            "Hysteria2".takeIf { hy == 0 }, "AmneziaWG".takeIf { awg == 0 },
            when { tls == 0 -> "Reality"; tlsAlt == 0 -> "Reality على منفذ آخر"; nameFilter(v) -> "Reality باسم آخر"; else -> null })
        val go = if (first.isEmpty()) "سيبدأ مستكشف المسارات بطرق Cloudflare" else "سيبدأ مستكشف المسارات بـ ${first.joinToString(" و") { iso(it) }}"
        return "المحقّق: " + v.sets.joinToString("، أو ") { sayAll(it, v) } + ". $go."
    }

    /** تفاصيل ⓘ: كل تجربة ونتيجتها. [facts] من البرنامج: «T1:++++- U2:++--…» (+ حصل، - لم يحصل، ? غير معروف) */
    fun details(v: Verdict, facts: String): String {
        val seen = LinkedHashMap<String, String>()
        facts.split(' ').forEach { t ->
            val id = t.substringBefore(':'); val f = t.substringAfter(':', "")
            // المتكررة: الأوضح نتيجةً (نجاح كامل يكفي مرة واحدة)
            if (f.isNotEmpty() && seen[id]?.let { passed(id, it) } != true) seen[id] = f
        }
        val names = linkedMapOf(
            "T1" to "TCP ${v.tcpPort} · TLS باسم ${iso(v.name)}", "T2" to "TCP ${v.tcpPort} · TLS باسم موقع آخر",
            "T3" to "TCP ${v.tcpPort} · بيانات ليست TLS", "T4" to "TCP على منفذ آخر", "U1" to "UDP ${v.udpPort} · بشكل QUIC",
            "U2" to "UDP ${v.udpPort} · 6 حزم متتالية", "U3" to "UDP ${v.udpPort} · حزمة صغيرة", "U4" to "UDP على منفذ آخر",
            "U5" to "UDP ${v.udpPort} · حزمة كبيرة")
        return names.entries.mapNotNull { (id, n) -> seen[id]?.let { "• $n: ${outcome(id, it)}" } }.joinToString("\n")
    }

    private fun passed(id: String, f: String) =
        if (id.startsWith("T")) f.length == 5 && f.take(4) == "++++" && f[4] != '+' else f.isNotEmpty() && f.all { it == '+' }

    private fun outcome(id: String, f: String): String {
        if (passed(id, f)) return "✓ وصلت وعاد الرد"
        if (id.startsWith("T")) return when {
            f.length < 5 -> "لم تُحسم"
            f[0] == '-' -> "✗ لم تصل إلى الخادم"
            f[1] == '-' -> if (f[0] == '+') "✗ وصلت ولم يعد الرد" else "✗ لا رد"
            f[4] == '+' -> "✗ قُطع الاتصال بعد إرسال الاسم"
            f[2] == '-' -> "✗ بدأ الاتصال ثم سقطت بياناته"
            f[3] == '-' -> if (f[2] == '+') "✗ وصلت البيانات ولم يعد الرد" else "✗ لا رد على البيانات"
            else -> "لم تُحسم (لا خدمة على هذا المنفذ)"
        }
        val up = f.filterIndexed { i, _ -> i % 2 == 0 }; val dn = f.filterIndexed { i, _ -> i % 2 == 1 }
        val n = up.length; val arrived = up.count { it == '+' }; val back = dn.count { it == '+' }
        return when {
            '?' in up && back == 0 -> "✗ لا رد"
            n > 1 -> "✗ وصل $arrived من $n وعاد $back"
            arrived == 0 -> "✗ لم تصل إلى الخادم"
            else -> "✗ وصلت ولم يعد الرد"
        }
    }
}
