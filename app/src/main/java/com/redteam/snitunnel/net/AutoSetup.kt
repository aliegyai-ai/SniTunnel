package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerCard
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * Auto Setup + المولّد الذكي:
 * طبيب الشبكة ← عناوين (دفتر العناوين + صيد Cloudflare) ← توليد كل التركيبات من بطاقة السيرفر
 * (وبايلودات بتتطوّر) + أنواع سيرفراتك المحفوظة ← اختبار سريع للكل ← اختبار حقيقي لأحسن 10
 * ← قياس سرعة لأحسن 4 ← حفظ أحسن 3 من عائلات مختلفة.
 *
 * quick = نسخة خفيفة للعلاج الذاتي (من غير صيد ولا قياس سرعة).
 * full = يتجاهل ذاكرة الشبكة ويجرّب حتى اللي فشل من قبل.
 */
object AutoSetup {
    private const val TAG = "AutoSetup"
    const val PREFIX = "Auto · "

    enum class Stage { DOCTOR, HUNT, GEN, PORTS, TEST, SPEED, SAVE, DONE }

    data class Progress(val stage: Stage, val text: String, val fraction: Float)

    data class Candidate(val profile: ServerProfile, val desc: String, val result: TestResult? = null, val quickMs: Long? = null,
                         /** سيرفر إنت عامله بإيدك — بيتجرّب ويترتّب، بس مابيتنسخش كسيرفر Auto */
                         val manual: Boolean = false)

    data class Outcome(
        val netLabel: String,
        val verdicts: List<String>,
        val addresses: List<String>,
        val ranked: List<Candidate>,
        val saved: List<ServerProfile>,
        val notes: List<String> = emptyList(),
        val generated: Int = 0
    )

    /** وصف قصير للإعداد */
    fun describe(p: ServerProfile): String = when {
        p.protocol.isXray -> buildString {
            append(p.protocol.label)
            if (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN || p.protocol == ProtocolType.VMESS)
                append(" ").append(when (p.vNetwork.ifBlank { "ws" }) { "ws" -> "WS"; "xhttp" -> "XHTTP"; "grpc" -> "gRPC"; "httpupgrade" -> "HTTPUpgrade"; else -> "TCP" })
            append(" · ").append(p.vServer).append(":").append(p.vPort)
            if (!p.vSecurity.equals("none", true)) append(" ").append(p.vSecurity.uppercase(Locale.US))
            if (p.vFragment) append(" · Fragment")
        }
        p.protocol.sshMode != null -> "${p.protocol.label} · " + (if (p.protocol.usesProxy) p.plProxy else "${p.plHost}:${p.plPort}") +
            (if (p.protocol.usesPayload) " · payload#${(p.plPayload.hashCode() and 0xfff).toString(16)}" else "")
        p.protocol.isDnstt -> "${p.protocol.label} · ${p.dnsttNameserver}"
        p.protocol.isGoose -> "GooseRelay · Google"
        else -> p.protocol.label
    }

    /** مفتاح نوع الإعداد — قالب واحد لكل نوع (للسيرفرات المحفوظة) */
    private fun kind(p: ServerProfile) = when {
        p.protocol.isXray -> "${p.protocol}|${p.vNetwork.ifBlank { "ws" }}|${p.vSecurity.lowercase()}"
        else -> p.protocol.name
    }

    /** بطاقة السيرفر الحالية (لو موجودة) */
    /** دومين السيرفر نفسه (عشان مانستخدموش كعنوان — ده بيتحط في SNI/Host مش في العنوان) */
    private fun cc0Domain(ctx: Context): String = card(ctx)?.second?.domain?.lowercase()?.takeIf { it.isNotBlank() } ?: "\u0000"

    fun card(ctx: Context) = CredentialsRepository(ctx).loadAll()
        .firstNotNullOfOrNull { c -> ServerCard.of(c)?.let { c to it } }

    suspend fun run(ctx: Context, full: Boolean = false, quick: Boolean = false,
                    onProgress: (Progress) -> Unit): Outcome = withContext(Dispatchers.IO) {
        val store = ProfileStore.get(ctx)
        val (netKey, netLabel) = NetworkMemory.current(ctx)
        ServerTester.appContext = ctx.applicationContext
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir
        val notes = mutableListOf<String>()

        // ١) طبيب الشبكة
        onProgress(Progress(Stage.DOCTOR, "Checking the network…", 0.02f))
        val doctor = NetworkDoctor.run(ctx) { }
        fun ok(id: String) = doctor.checks.firstOrNull { it.id == id }?.state.let { it == NetworkDoctor.State.OK || it == NetworkDoctor.State.WARN }
        val cf443 = ok("cf443"); val cf80 = ok("cf80")
        // لو Doctor قال Cloudflare مقفول: مانصدّقش على طول — نجرّب عينة صغيرة من تركيبات Cloudflare (الفحص السريع بياخد ثواني)
        val cfDoubt = !cf443 && !cf80
        val directOk = doctor.checks.firstOrNull { it.id == "direct" }?.state.let { it == NetworkDoctor.State.OK || it == NetworkDoctor.State.WARN }

        // ٢) العناوين: الدفتر (مرتّب للشبكة دي) + صيد جديد
        onProgress(Progress(Stage.HUNT, "Hunting Cloudflare addresses…", 0.1f))
        if (!quick && (cf443 || cf80)) CloudflareHunter.hunt(ctx, CloudflareHunter.Mode.QUICK) { hp ->
            onProgress(Progress(Stage.HUNT, "Hunting ${hp.stage} ${hp.done}/${hp.total}…", 0.1f + 0.18f * hp.done / hp.total.coerceAtLeast(1)))
        }
        val manualProfiles = store.profiles.value.filter { it.protocol.implemented && !it.name.startsWith(PREFIX) }
        val manualHosts = manualProfiles.flatMap { listOf(it.vServer, it.plProxy, it.plHost) }
            .map { it.trim().substringBefore(':').lowercase() }
            .filter { it.contains('.') && AddressPool.v4(it) == null && it != "auto" && !it.endsWith(cc0Domain(ctx)) }
        val addrs = (manualHosts + AddressBook.hosts(ctx, 6)).distinct()
            .ifEmpty { listOf("www.speedtest.net", "www.payfort.com") }
            .take(if (quick) 2 else 3)

        // ٣) التوليد من بطاقة السيرفر
        onProgress(Progress(Stage.GEN, "Building configs…", 0.3f))
        val pool = mutableListOf<Candidate>()
        val cc = card(ctx)
        if (cc != null) {
            val (cred, card) = cc
            val f = CardGen.Flags(cf443 || cfDoubt, cf80 || cfDoubt, directOk, dns = full || cfDoubt)
            // اكتشاف المنافذ: نجرّب كل منافذ Cloudflare بقالب واحد وعنوان واحد (بالتوازي)،
            // ونبني التركيبات على اللي وصل لسيرفرنا بس — بدل ما نضاعف التركيبات على منافذ ميتة
            val openPorts = if (quick || cfDoubt) emptyMap() else {
                onProgress(Progress(Stage.GEN, "Discovering Cloudflare ports…", 0.31f))
                discoverPorts(CardGen.xrayTemplates(cred, card, f), addrs.first())
            }
            if (openPorts.isNotEmpty()) {
                val extra = openPorts.filterKeys { it != 80 && it != 443 }
                if (extra.isNotEmpty()) notes += "منافذ Cloudflare الإضافية العاملة على هذه الشبكة: " +
                    extra.entries.sortedBy { it.value }.joinToString { "${it.key} (${it.value}ms)" }
            }
            val ports = { tls: Boolean ->
                val all = if (tls) PayloadLab.CF_TLS_PORTS else PayloadLab.CF_HTTP_PORTS
                val found = all.filter { it in openPorts }.sortedBy { openPorts[it] }
                // لو الاكتشاف مالقاش حاجة (أو اتخطّى) نرجع للمنفذ الأساسي
                (found.ifEmpty { listOf(all.first()) }).take(if (quick || cfDoubt) 1 else 3)
            }
            val xAddrs = if (cfDoubt) addrs.take(2) else addrs
            if (cfDoubt) notes += "أفاد الطبيب بأن Cloudflare مغلق — جرّبتُ عيّنة صغيرة من تركيبات Cloudflare أيضاً للتأكد."
            CardGen.xrayTemplates(cred, card, f).forEach { t ->
                for (a in xAddrs) for (port in ports(!t.vSecurity.equals("none", true)))
                    pool += Candidate(t.copy(vServer = a, vPort = port), "")
            }
            if (directOk) CardGen.realityTemplate(cred, card)?.let { pool += Candidate(it, "") }
            val sshOk = cred.sshUser.isNotBlank() && cred.sshPass.isNotBlank()
            if (card.ssh != null && !sshOk) notes += "تخطّى SSH: لا يوجد اسم مستخدم وكلمة مرور للنفق في ملف الخادم."
            if (card.ssh != null && sshOk) {
                val modes = listOfNotNull(if ((cf443 || cfDoubt) && card.ssh.tls) true else null, if (cf80 || cfDoubt) false else null)
                var tries = 0
                for (tls in modes) {
                    val port = ports(tls).first()   // أسرع منفذ يعمل (443/80 لو لا يوجد غيرهم)
                    val hits = CardGen.evolvePayloads(card.domain, addrs.first(), port, tls,
                        memory = com.redteam.snitunnel.net.payload.EvolveMemory(ctx), netKey = netKey) {
                        tries++; onProgress(Progress(Stage.GEN, "Evolving payloads… ($tries)", 0.3f + 0.1f * minOf(tries, 20) / 20f))
                    }
                    for (h in hits.take(2)) for ((i, a) in addrs.take(2).withIndex())
                        pool += Candidate(CardGen.sshTemplate(cred, card, a, port, tls, h.payload), "", quickMs = if (i == 0) h.ms else null)
                }
            }
            if (f.dns && ProtocolType.SSH_DNSTT.implemented) CardGen.dnsTemplate(cred, card)?.let {
                // قبل اختبار DNSTT: نلاقي أحسن resolvers على الشبكة دي (لو مافيش فحص حديث)
                val r = if (!ResolverScanner.isFresh(ctx)) {
                    onProgress(Progress(Stage.GEN, "Scanning DNS resolvers…", 0.4f))
                    ResolverScanner.scan(ctx, it.dnsttNameserver)
                } else ResolverScanner.saved(ctx)
                val best = r.filter { x -> x.usable }.minByOrNull { x -> x.ms }
                notes += "باحث الـ resolvers: ${r.count { x -> x.usable }} يعمل من ${r.size} على هذه الشبكة" +
                    (best?.let { b -> " — الأسرع ${b.ip} (${b.ms}ms)." } ?: ".")
                pool += Candidate(it, "")
            }
        } else notes += "لا توجد بطاقة خادم — سأجرّب أنواع خوادمك المحفوظة فقط. شغّل make-card.sh على الخادم ليبني المولّد كل شيء من الصفر."

        // ٣ب) أنواع سيرفراتك المحفوظة (من غير سيرفرات Auto) — للعائلات اللي البطاقة ماغطّتهاش
        val covered = pool.map { CardGen.family(it.profile) }.toSet()
        store.profiles.value
            .filter { it.protocol.implemented && !it.name.startsWith(PREFIX) }
            .filter { p ->
                when {
                    p.protocol.isXray && p.vSecurity.equals("reality", true) -> directOk
                    p.protocol.isXray && p.vSecurity.equals("none", true) -> cf80 || cfDoubt
                    p.protocol.isXray -> cf443 || cfDoubt
                    p.protocol.sshMode != null && p.protocol.usesTls -> cf443 || cfDoubt
                    p.protocol.sshMode != null -> cf80 || directOk || cfDoubt
                    p.protocol.isDnstt -> full || cfDoubt
                    else -> true
                }
            }
            .groupBy { kind(it) }.map { it.value.first() }
            .filter { CardGen.family(it) !in covered }
            .forEach { t ->
                when {
                    t.protocol.isXray && !t.vSecurity.equals("reality", true) ->
                        for (a in addrs.take(2)) pool += Candidate(t.copy(vServer = a), "")
                    t.protocol.usesProxy ->
                        for (a in addrs.take(2)) pool += Candidate(t.copy(plProxy = "$a:${t.plProxy.substringAfterLast(':', "80")}"), "")
                    else -> pool += Candidate(t, "")
                }
            }

        // ذاكرة الشبكة: اللي فشل مرتين هنا الأسبوع ده مايتجرّبش (إلا في الفحص الكامل)
        val unique = pool.distinctBy { CardGen.signature(it.profile) }
        val fresh = if (full) unique else unique.filterNot { CardGen.shouldSkip(ctx, netKey, CardGen.signature(it.profile)) }
        val skipped = unique.size - fresh.size
        if (skipped > 0) notes += "تخطّيتُ $skipped تركيبة فشلت من قبل على هذه الشبكة (فعّل «فحص كامل» إن أردت تجربتها)."
        AppLog.i(TAG, "شبكة $netLabel: cf443=$cf443 cf80=$cf80 direct=$directOk بطاقة=${cc != null} تركيبات=${fresh.size} عناوين=$addrs")

        // ٤) اختبار سريع للكل (مصافحة بتتأكد إن الطلب وصل لسيرفرك)
        onProgress(Progress(Stage.PORTS, "Quick test 0/${fresh.size}…", 0.42f))
        val sem = Semaphore(8); var done = 0
        val quickRes = coroutineScope {
            fresh.map { c -> async(Dispatchers.IO) { sem.withPermit {
                val ms = c.quickMs ?: quickProbe(c.profile)
                synchronized(this@AutoSetup) { done++ }
                onProgress(Progress(Stage.PORTS, "Quick test $done/${fresh.size}…", 0.42f + 0.13f * done / fresh.size.coerceAtLeast(1)))
                c.copy(desc = describe(c.profile), quickMs = ms)
            } } }.awaitAll()
        }
        // لو كله فشل يبقى النت نفسه واقع — مانسجّلش فشل على التركيبات (عشان ماتتخطّاش أسبوع ظلم)
        val probed = quickRes.filter { it.quickMs != SKIP_PROBE }
        if (probed.any { it.quickMs != null }) CardGen.remember(ctx, netKey,
            probed.associate { CardGen.signature(it.profile) to (it.quickMs != null) })
        val quickAllFailed = probed.isNotEmpty() && probed.none { it.quickMs != null }
        // DNS/الأنواع اللي مالهاش فحص سريع بتعدّي على طول للاختبار الحقيقي
        val passed = quickRes.filter { it.quickMs != null }.sortedBy { if (it.quickMs == SKIP_PROBE) Long.MAX_VALUE else it.quickMs }
        // تنويع: أحسن واحد من كل عائلة الأول، وبعدين الباقي بالأسرع
        val byFamily = passed.groupBy { CardGen.family(it.profile) }
        val diverse = (byFamily.values.map { it.first() } + passed).distinctBy { CardGen.signature(it.profile) }
        // سيرفرات Auto القديمة للشبكة دي بتتعاد تجربتها مع المرشحين — اللي يفشل بس هو اللي يتمسح
        val label = netLabel.replace("Mobile data · ", "")
        val oldAuto = store.profiles.value.filter { it.name.startsWith("$PREFIX$label") }
        val oldCands = oldAuto.map { Candidate(it, describe(it), quickMs = SKIP_PROBE) }
        val manualCands = manualProfiles.take(if (quick) 3 else 6).map { Candidate(it, "★ ${it.name} · " + describe(it), quickMs = SKIP_PROBE, manual = true) }
        val finalists = (manualCands + oldCands + diverse.take(if (quick) 6 else 10)).distinctBy { CardGen.signature(it.profile) }

        // ٥) اختبار حقيقي (نفق فعلي) لأحسن 10
        val tested = mutableListOf<Candidate>()
        finalists.forEachIndexed { i, c ->
            onProgress(Progress(Stage.TEST, "Testing ${i + 1}/${finalists.size}: ${c.desc}", 0.55f + 0.25f * i / finalists.size.coerceAtLeast(1)))
            tested += c.copy(result = ServerTester.test(c.profile))
        }
        if (tested.any { it.result?.ok == true })
            CardGen.remember(ctx, netKey, tested.associate { CardGen.signature(it.profile) to (it.result?.ok == true) })
        val okOnes = tested.filter { it.result?.ok == true }.sortedBy { it.result!!.latencyMs }
        if (quickAllFailed && okOnes.isEmpty())
            notes += "لم تعمل أي تركيبة — غالباً الإنترنت نفسه متوقف الآن، لذلك لم أسجّل فشلاً على أي منها."
        else if (quickAllFailed)
            notes += "التركيبات الجديدة لم تردّ في الفحص السريع، لكن ${okOnes.size} عملت في الاختبار الحقيقي."
        // 2.72: لو مفيش ولا طريقة اشتغلت، أكتر سبب فشل يتكتب (في الملاحظات والسجل والتقرير)
        if (okOnes.isEmpty()) {
            val top = tested.mapNotNull { t -> t.result?.let { r -> r.steps.lastOrNull { !it.ok }?.text ?: r.summary } }
                .map { it.lineSequence().first().take(110) }.groupingBy { it }.eachCount().maxByOrNull { it.value }
            val why = top?.let { "أكثر سبب: ${it.key} (${it.value} من ${tested.size})" }
                ?: if (tested.isEmpty()) "لا توجد تركيبات مُجرَّبة (البطاقة ناقصة أو جميع التركيبات تُخطّيت)" else "سبب غير معروف"
            notes += "سبب الفشل — $why"
            ServerFail.record(ctx, "Auto Setup", "ولا طريقة اشتغلت على $netLabel", why)
        }

        // ٦) السرعة لأحسن 4
        val withSpeed = if (quick) okOnes else okOnes.take(4).mapIndexed { i, c ->
            onProgress(Progress(Stage.SPEED, "Speed ${i + 1}/${minOf(4, okOnes.size)}: ${c.desc}", 0.8f + 0.17f * i / 4f))
            val r = ServerTester.test(c.profile, measureSpeed = true)
            c.copy(result = if (r.ok) r else c.result)
        } + okOnes.drop(4)
        fun score(c: Candidate): Double { val r = c.result ?: return -1.0; return (r.mbps ?: 0.0) - r.latencyMs / 1000.0 }
        val okRanked = withSpeed.sortedByDescending { score(it) }
        val ranked = okRanked + tested.filter { it.result?.ok != true } +
            quickRes.filter { it.quickMs == null }.map { it.copy(result = null) }

        // ٧) الحفظ: أحسن 3 من عائلات مختلفة كسيرفرات "Auto · الشبكة #n"
        onProgress(Progress(Stage.SAVE, "Saving best configs…", 0.97f))
        val autoRanked = okRanked.filter { !it.manual }
        val pick = (autoRanked.groupBy { CardGen.family(it.profile) }.values.map { it.first() }
            .sortedByDescending { score(it) } + autoRanked).distinctBy { CardGen.signature(it.profile) }.take(3)
        val pickSigs = pick.map { CardGen.signature(it.profile) }.toSet()
        val failedIds = tested.filter { it.result?.ok != true }.map { it.profile.id }.toSet()
        var kept = 0
        if (pick.isNotEmpty() || failedIds.isNotEmpty()) oldAuto.forEach { o ->
            when {
                o.id in failedIds -> store.delete(o.id)                                   // اتجرّب وفشل
                CardGen.signature(o) in pickSigs -> store.delete(o.id)                    // هيتحفظ تاني كجديد
                kept >= 3 -> store.delete(o.id)                                            // بحد أقصى 3 قديم
                else -> { kept++; store.upsert(o.copy(name = "$PREFIX$label · قديم $kept")) }   // ماتجربش أو مش من الأفضل — نسيبه
            }
        }
        if (kept > 0) notes += "أبقيتُ $kept من خوادم Auto القديمة لهذه الشبكة (اسمها «قديم») لأنها لم تفشل."
        val saved = pick.mapIndexed { i, c ->
            val p = c.profile.copy(id = UUID.randomUUID().toString(), name = "$PREFIX$label #${i + 1}")
            store.upsert(p)
            NetworkMemory.recordSuccess(ctx, netKey, p.id, c.result!!.latencyMs)
            p
        }
        val bestManual = okRanked.firstOrNull()?.takeIf { it.manual }
        if (bestManual != null) {
            store.setActive(bestManual.profile.id)
            NetworkMemory.recordSuccess(ctx, netKey, bestManual.profile.id, bestManual.result!!.latencyMs)
            notes += "الأفضل على هذه الشبكة خادمك «${bestManual.profile.name}» — خليته هو النشط."
        } else saved.firstOrNull()?.let { store.setActive(it.id) }
        onProgress(Progress(Stage.DONE, "Done", 1f))
        Outcome(netLabel, doctor.verdicts, addrs, ranked, saved, notes, generated = fresh.size)
    }

    /** بيرجّع المنافذ اللي وصلت لسيرفرنا فعلاً (port → ms) — قالب TLS لمنافذ HTTPS وقالب HTTP لمنافذ HTTP */
    private suspend fun discoverPorts(templates: List<ServerProfile>, addr: String): Map<Int, Long> = coroutineScope {
        val tlsT = templates.firstOrNull { it.vSecurity.equals("tls", true) && it.vNetwork.ifBlank { "ws" } == "ws" }
        val httpT = templates.firstOrNull { it.vSecurity.equals("none", true) && it.vNetwork.ifBlank { "ws" } == "ws" }
        val jobs = (tlsT?.let { t -> PayloadLab.CF_TLS_PORTS.map { p -> p to t } }.orEmpty() +
                    httpT?.let { t -> PayloadLab.CF_HTTP_PORTS.map { p -> p to t } }.orEmpty())
        jobs.map { (p, t) -> async(Dispatchers.IO) { p to runCatching { quickProbe(t.copy(vServer = addr, vPort = p)) }.getOrNull() } }
            .awaitAll().mapNotNull { (p, ms) -> ms?.takeIf { it >= 0 }?.let { p to it } }.toMap()
    }

    /** قيمة خاصة: النوع ده مالوش فحص سريع (DNS / Reality) — يعدّي للاختبار الحقيقي */
    private const val SKIP_PROBE = -1L

    /** فحص سريع: Xray بفحص المسار (101/رد HTTP من سيرفرك)، وSSH بـ Payload Lab (لازم بانر SSH) */
    private fun quickProbe(p: ServerProfile): Long? = when {
        p.protocol.isDnstt -> SKIP_PROBE
        p.protocol.isXray && p.vSecurity.equals("reality", true) ->
            AddressPool.check(p.vServer, p.vPort, 5000)?.let { SKIP_PROBE }
        p.protocol.isXray -> {
            val path = when (p.protocol) {
                ProtocolType.SHADOWSOCKS -> p.vSsPath; else -> if (p.vNetwork == "grpc") p.vServiceName else p.vPath
            }
            val probe = AddressPool.probeFor(p.vNetwork.ifBlank { "ws" }, p.vSecurity.lowercase(), p.vHost, path, p.vSni.ifBlank { p.vHost })
            AddressPool.check(p.vServer, p.vPort, 5000, probe)
        }
        p.protocol.sshMode != null && p.protocol.usesPayload -> runCatching {
            PayloadLab.run(LabConfig(host = p.plHost, port = p.plPort, proxy = p.plProxy, useProxy = p.protocol.usesProxy,
                usePayload = true, useTls = p.protocol.usesTls, sni = p.plSni, tlsVersion = p.plTlsVersion, payload = p.plPayload))
                .takeIf { it.ok && !it.sshBanner.isNullOrBlank() }?.totalMs
        }.getOrNull()
        else -> SKIP_PROBE
    }
}
