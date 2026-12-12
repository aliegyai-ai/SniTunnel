package com.redteam.snitunnel.net

import java.util.Random

/**
 * تخطيط المرشحين للهنتر والبحث عن الشبيه — حسابات بس (من غير شبكة) عشان تتختبر.
 *
 * - [balanced]: عينة متوازنة من كل نطاقات Cloudflare (كل نطاق ياخد نصيب، مش النطاقات الكبيرة بس)
 * - [neighbors]: جيران عنوان ناجح — نفس الـ /24، وبعدين /20، وبعدين /16 (جوه نطاق Cloudflare نفسه)
 * - [registrable] و[expandNames]: النطاقات الفرعية لدومين من أسماء شهادته
 */
object HuntPlanner {
    data class Range(val cidr: String, val base: Long, val bits: Int) {
        val size: Long get() = 1L shl (32 - bits)
        val subnets: Int get() = (size / 256).coerceAtLeast(1).toInt()
        operator fun contains(ip: Long) = ip >= base && ip < base + size
        /** اسم قصير للعرض: أول جزئين (مثلاً 104.16) */
        val label: String get() = cidr.substringBefore('/').split('.').take(2).joinToString(".")
    }

    val ranges: List<Range> = AddressPool.CF_V4.map { c ->
        val (b, bits) = c.split('/'); Range(c, AddressPool.v4(b)!!, bits.toInt())
    }

    fun str(ip: Long) = "${ip shr 24 and 0xFF}.${ip shr 16 and 0xFF}.${ip shr 8 and 0xFF}.${ip and 0xFF}"

    /** "104.16.5.20" → "104.16.5" */
    fun key24(ip: String) = ip.substringBeforeLast('.')

    fun rangeOf(ip: String): Range? = AddressPool.v4(ip)?.let { v -> ranges.firstOrNull { v in it } }

    private fun host(net24: Long, rnd: Random, not: Long = -1): Long {
        repeat(8) { val h = net24 + 1 + rnd.nextInt(254); if (h != not) return h }
        return net24 + 1 + rnd.nextInt(254)
    }

    /**
     * [n] عنوان موزّعين على كل النطاقات: كل نطاق ياخد نصيب متساوي (أو كل شبكاته لو أصغر)،
     * والباقي بيتوزّع على الكبير. عنوان واحد من كل /24 مختلفة، ومن غير الـ /24 اللي في [avoid].
     */
    fun balanced(n: Int, avoid: Set<String> = emptySet(), rnd: Random = Random()): List<String> {
        if (n <= 0) return emptyList()
        val quota = IntArray(ranges.size)
        var left = n
        // جولات: كل نطاق ياخد واحد في كل جولة لحد ما يخلص نصيبه أو شبكاته
        while (left > 0) {
            var gave = false
            for (i in ranges.indices) {
                if (left == 0) break
                if (quota[i] < ranges[i].subnets) { quota[i]++; left--; gave = true }
            }
            if (!gave) break
        }
        val out = LinkedHashSet<String>()
        ranges.forEachIndexed { i, r ->
            val used = HashSet<Long>()
            var guard = 0
            var got = 0
            while (got < quota[i] && guard++ < quota[i] * 20 + 20) {
                val net = r.base + (rnd.nextInt(r.subnets).toLong() shl 8)
                if (!used.add(net)) continue
                val ip = str(host(net, rnd))
                if (key24(ip) in avoid) continue
                if (out.add(ip)) got++
            }
        }
        return out.toList()
    }

    /**
     * جيران [ip] مرتّبين من الأقرب: [n24] من نفس الـ /24، و[n20] من /24 تانية في نفس الـ /20،
     * و[n16] من نفس الـ /16 — كله جوه نطاق Cloudflare اللي فيه العنوان (لو مش Cloudflare: الـ /24 بس).
     * بيرجّع (العنوان، السبب).
     */
    fun neighbors(ip: String, n24: Int = 6, n20: Int = 4, n16: Int = 2,
                  avoid: Set<String> = emptySet(), rnd: Random = Random()): List<Pair<String, String>> {
        val v = AddressPool.v4(ip) ?: return emptyList()
        val own24 = v and 0xFFFFFF00
        val r = ranges.firstOrNull { v in it }
        val out = LinkedHashMap<String, String>()
        var guard = 0
        while (out.size < n24 && guard++ < n24 * 10) {
            val h = str(host(own24, rnd, v)); if (h != ip) out.putIfAbsent(h, "جار $ip")
        }
        if (r == null) return out.toList()
        fun around(bits: Int, count: Int, why: String) {
            val mask = (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
            val blockBase = maxOf(v and mask, r.base)
            val blockEnd = minOf((v and mask) + (1L shl (32 - bits)), r.base + r.size)
            val nets = ((blockEnd - blockBase) / 256).toInt()
            if (nets <= 1) return
            var added = 0; var g = 0
            while (added < count && g++ < count * 20) {
                val net = blockBase + (rnd.nextInt(nets).toLong() shl 8)
                if (net == own24) continue
                val h = str(host(net, rnd))
                if (key24(h) in avoid || out.containsKey(h)) continue
                out[h] = why; added++
            }
        }
        around(20, n20, "قريب من $ip")
        around(16, n16, "نفس نطاق $ip")
        return out.toList()
    }

    private val DOMAIN = Regex("^(?=.{3,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")

    private val SECOND_LEVEL = setOf("com", "net", "org", "gov", "edu", "co", "ac", "sch", "mil")

    /** الدومين الأساسي: cdn.x.com → x.com ، a.b.com.eg → b.com.eg */
    fun registrable(domain: String): String {
        val p = domain.lowercase().trim('.').split('.')
        if (p.size <= 2) return p.joinToString(".")
        val tld = p.last(); val sld = p[p.size - 2]
        val n = if (tld.length == 2 && sld in SECOND_LEVEL) 3 else 2
        return p.takeLast(n).joinToString(".")
    }

    /** بادئات شائعة بتتجرّب مكان النجمة في "*.x.com" */
    val COMMON = listOf("www", "cdn", "static", "api", "m", "img", "assets", "media", "app", "web")

    /**
     * أسماء الشهادة → نطاقات فرعية تحت نفس الدومين الأساسي بتاع [seed] (من غير [seed] نفسه).
     * "*.x.com" بتتحوّل لبادئات شائعة.
     */
    fun expandNames(sans: List<String>, seed: String, max: Int = 16): List<String> {
        val base = registrable(seed)
        val out = LinkedHashSet<String>()
        fun ok(n: String) = (n == base || n.endsWith(".$base")) && n != seed.lowercase()
        val names = sans.map { it.lowercase().trim().trimEnd('.') }
        // الأسماء الصريحة الأول (دي موجودة فعلاً)، وبعدها الدومين الأساسي، وبعدها تخمين النجمة
        names.filter { !it.startsWith("*.") && ok(it) }.forEach { out += it }
        if (ok(base)) out += base
        names.filter { it.startsWith("*.") }.map { it.removePrefix("*.") }.forEach { parent ->
            if (ok(parent)) out += parent
            COMMON.forEach { c -> "$c.$parent".takeIf { ok(it) }?.let(out::add) }
        }
        return out.filter { DOMAIN.matches(it) }.take(max)
    }
}
