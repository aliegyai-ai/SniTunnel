package com.redteam.snitunnel.net

/**
 * التقاط الحركة على السيرفر (tcpdump) — زي Wireshark بس من التطبيق.
 *
 * بنلتقط رؤوس الباكتات بس (أول 160 بايت، من غير محتوى)، لباكتات فتح/قفل الاتصال (SYN/RST/FIN)
 * وطلبات DNS — دي اللي بتقول مين وصل، ومين اتقفل، وإزاي. الالتقاط بيشتغل في الخلفية على السيرفر
 * لمدة محددة، فتقدر تسيب اللوحة وتجرّب من الموبايل وترجع تشوف النتيجة.
 */
object ServerCapture {
    const val FILE = "/tmp/snt-cap.pcap"
    private const val LOG = "/tmp/snt-cap.log"
    private const val FILTER = "'(tcp[tcpflags] & (tcp-syn|tcp-rst|tcp-fin) != 0) or udp port 53'"

    fun checkCmd() = "command -v tcpdump >/dev/null 2>&1 && echo HAVE || echo MISSING"
    fun installCmd() = "DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tcpdump >/dev/null 2>&1 && echo OK || echo FAIL"

    private const val PID = "/tmp/snt-cap.pid"

    /**
     * بنتابع الالتقاط برقم العملية (PID) في ملف — مش بالاسم: أوامر زي pkill -f 'tcpdump…snt-cap'
     * كانت بتلاقي الـ shell اللي بيشغّل الأمر نفسه (سطر أوامره فيه نفس الكلمات) وتقفله.
     * stdin/stdout/stderr للعملية في الخلفية متحوّلين، عشان جلسة SSH ماتفضلش مستنياها.
     */
    fun startCmd(seconds: Int) =
        "P=\$(cat $PID 2>/dev/null); [ -n \"\$P\" ] && kill -INT \$P 2>/dev/null && sleep 1; " +
        "rm -f $FILE $LOG $PID; " +
        "nohup timeout ${seconds.coerceIn(10, 300)} tcpdump -i any -nn -s 160 -c 50000 -w $FILE $FILTER >$LOG 2>&1 </dev/null & " +
        "echo \$! > $PID; sleep 1; " +
        "pgrep -P \$(cat $PID) -x tcpdump >/dev/null 2>&1 && echo STARTED || { echo FAILED; cat $LOG; }"

    fun statusCmd() =
        // شغّال = لسه فيه tcpdump ابن للعملية دي (مش بس إن رقمها موجود — ممكن تكون zombie)
        "P=\$(cat $PID 2>/dev/null); if [ -n \"\$P\" ] && pgrep -P \$P -x tcpdump >/dev/null 2>&1; then echo RUNNING; else echo DONE; fi; " +
        "stat -c %s $FILE 2>/dev/null || echo 0"

    fun stopCmd() = "P=\$(cat $PID 2>/dev/null); [ -n \"\$P\" ] && { pkill -INT -P \$P -x tcpdump 2>/dev/null; kill -INT \$P 2>/dev/null; }; sleep 1; echo STOPPED"

    /** IPs بتاعة السيرفر (عشان نعرف الاتجاه) + سطور الباكتات (لحد 8000) */
    fun readCmd() = "echo \"IPS: $(hostname -I 2>/dev/null)\"; tcpdump -nn -tt -r $FILE 2>/dev/null | head -n 8000"

    fun downloadCmd() = "base64 -w0 $FILE 2>/dev/null"

    // ───────────────────────── التحليل ─────────────────────────

    data class Endpoint(val ip: String, val port: Int)

    data class Packet(val t: Double, val src: Endpoint, val dst: Endpoint, val flags: String?, val udp: Boolean)

    data class Summary(
        val packets: Int,
        val seconds: Double,
        val synIn: Int, val synAckOut: Int,
        val rstIn: Int, val rstOut: Int,
        val finIn: Int, val finOut: Int,
        val dnsIn: Int,
        val synByPort: List<Pair<Int, Int>>,
        val topSources: List<Triple<String, Int, Boolean>>,   // ip, عدد الاتصالات، Cloudflare؟
        val topResolvers: List<Pair<String, Int>>,
        val cfSyn: Int, val otherSyn: Int,
        val insights: List<String>
    )

    // مثال سطر (-i any): 1734012345.123456 eth0 In  IP 104.23.1.2.51234 > 203.0.113.10.443: Flags [S], seq 1, …
    private val LINE = Regex("""^(\d+\.\d+)\s+(?:\S+\s+(?:In|Out|M|P)\s+)?IP6?\s+(\S+)\s+>\s+(\S+):\s+(.*)$""")
    private val FLAGS = Regex("""Flags \[([^\]]*)]""")

    private fun endpoint(s: String): Endpoint? {
        val i = s.lastIndexOf('.'); if (i <= 0) return null
        val port = s.substring(i + 1).toIntOrNull() ?: return null
        return Endpoint(s.substring(0, i), port)
    }

    fun parse(lines: List<String>): Pair<Set<String>, List<Packet>> {
        val ips = lines.firstOrNull { it.startsWith("IPS:") }?.removePrefix("IPS:")?.trim()?.split(Regex("\\s+"))
            ?.filter { it.isNotBlank() }?.toSet().orEmpty()
        val pkts = lines.mapNotNull { l ->
            val m = LINE.find(l.trim()) ?: return@mapNotNull null
            val src = endpoint(m.groupValues[2]) ?: return@mapNotNull null
            val dst = endpoint(m.groupValues[3].trimEnd(':')) ?: return@mapNotNull null
            val rest = m.groupValues[4]
            val flags = FLAGS.find(rest)?.groupValues?.get(1)
            Packet(m.groupValues[1].toDouble(), src, dst, flags, flags == null && (rest.contains("UDP") || src.port == 53 || dst.port == 53 || rest.firstOrNull()?.isDigit() == true))
        }
        return ips to pkts
    }

    /** نطاقات Cloudflare المعروفة (IPv4) — عشان نفرّق بين حركة Cloudflare وحركة مباشرة */
    private val CF = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18", "108.162.192.0/18",
        "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
        "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22"
    ).map { cidr -> val (a, b) = cidr.split('/'); ip4(a)!! to b.toInt() }

    private fun ip4(s: String): Long? {
        val p = s.split('.'); if (p.size != 4) return null
        var v = 0L; for (x in p) { val n = x.toIntOrNull() ?: return null; if (n !in 0..255) return null; v = (v shl 8) or n.toLong() }
        return v
    }

    fun isCloudflare(ip: String): Boolean {
        val v = ip4(ip) ?: return false
        return CF.any { (net, bits) -> val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL; (v and mask) == (net and mask) }
    }

    fun summarize(lines: List<String>): Summary {
        val (serverIps, pkts) = parse(lines)
        // لو مالقيناش IPs السيرفر، نخمّن: الوجهة الأكتر تكراراً لـ SYN
        val mine = serverIps.ifEmpty {
            pkts.filter { it.flags == "S" }.groupingBy { it.dst.ip }.eachCount().maxByOrNull { it.value }?.key?.let { setOf(it) }.orEmpty()
        }
        fun inbound(p: Packet) = p.dst.ip in mine
        fun outbound(p: Packet) = p.src.ip in mine

        val tcp = pkts.filter { it.flags != null }
        val synIn = tcp.filter { inbound(it) && it.flags == "S" }
        val synAckOut = tcp.count { outbound(it) && it.flags == "S." }
        val rstIn = tcp.count { inbound(it) && it.flags!!.contains('R') }
        val rstOut = tcp.count { outbound(it) && it.flags!!.contains('R') }
        val finIn = tcp.count { inbound(it) && it.flags!!.contains('F') }
        val finOut = tcp.count { outbound(it) && it.flags!!.contains('F') }
        val dns = pkts.filter { it.udp && inbound(it) && it.dst.port == 53 }

        val byPort = synIn.groupingBy { it.dst.port }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }.take(8)
        val bySrc = synIn.groupingBy { it.src.ip }.eachCount().entries.sortedByDescending { it.value }
            .map { Triple(it.key, it.value, isCloudflare(it.key)) }.take(8)
        val resolvers = dns.groupingBy { it.src.ip }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }.take(6)
        val cfSyn = synIn.count { isCloudflare(it.src.ip) }
        val otherSyn = synIn.size - cfSyn
        val secs = if (pkts.size >= 2) pkts.last().t - pkts.first().t else 0.0

        val ins = ArrayList<String>()
        if (pkts.isEmpty()) ins += "لم تُلتقط أي حزمة — جرّب الاتصال من الجوال أثناء الالتقاط."
        if (cfSyn > 0) ins += "Cloudflare يصل إلى الخادم ✓ ($cfSyn اتصال جديد)."
        else if (pkts.isNotEmpty()) ins += "لم يصل أي اتصال من Cloudflare في هذا الوقت — إن كنت تجرّب خادم Cloudflare فالحجب قبل أن يصل إلى Cloudflare، أو أن Cloudflare لا يصل إلى الخادم."
        if (otherSyn > 0) ins += "يوجد $otherSyn اتصال مباشر (ليس من Cloudflare) — أي أن هناك طرقاً تصل إلى الخادم دون Cloudflare."
        if (dns.isNotEmpty()) ins += "طلبات DNS تصل (${dns.size} من ${resolvers.size} resolver) — DNSTT واصل ✓."
        // المحاولات اللي السيرفر ماردّش عليها خالص (لا قبول ولا RST)
        val silent = (synIn.size - synAckOut - rstOut).coerceAtLeast(0)
        if (silent >= 3 && silent > synIn.size / 5) ins += "لم يردّ الخادم إطلاقاً على $silent من ${synIn.size} محاولة — غالباً الجدار الناري يُسقط الحزم."
        if (rstOut >= 3) {
            val ports = synIn.filter { s -> tcp.any { outbound(it) && it.flags!!.contains('R') && it.src.port == s.dst.port && it.dst.port == s.src.port } }
                .map { it.dst.port }.distinct()
            ins += "الخادم رفض $rstOut اتصال بـ RST" + (if (ports.isNotEmpty()) " على منفذ ${ports.joinToString()}" else "") + " — لا يوجد خدمة تعمل على هذا المنفذ."
        }
        if (rstIn >= 5) ins += "يوجد $rstIn اتصال أغلقه الطرف الآخر بـ RST — قد يكون قطعاً من الشبكة أو أن العميل ألغاه."
        return Summary(pkts.size, secs, synIn.size, synAckOut, rstIn, rstOut, finIn, finOut, dns.size,
            byPort, bySrc, resolvers, cfSyn, otherSyn, ins)
    }

    fun decodeBase64(s: String): ByteArray {
        val t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val clean = s.filter { it in t || it == '=' }
        val out = java.io.ByteArrayOutputStream(clean.length * 3 / 4)
        var i = 0
        while (i + 4 <= clean.length) {
            val c = IntArray(4) { k -> if (clean[i + k] == '=') -1 else t.indexOf(clean[i + k]) }
            val n = ((c[0] and 63) shl 18) or ((c[1] and 63) shl 12) or ((if (c[2] < 0) 0 else c[2]) shl 6) or (if (c[3] < 0) 0 else c[3])
            out.write(n shr 16 and 0xff)
            if (c[2] >= 0) out.write(n shr 8 and 0xff)
            if (c[3] >= 0) out.write(n and 0xff)
            i += 4
        }
        return out.toByteArray()
    }
}
