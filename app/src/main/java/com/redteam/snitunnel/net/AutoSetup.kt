package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * معالج الإعداد التلقائي لكل شبكة:
 * طبيب الشبكة ← صيد عناوين Cloudflare ← فحص البورتات ← تجربة كل أنواع سيرفراتك المحفوظة
 * على أحسن عنوان وبورت ← حفظ أحسن 3 كسيرفرات جاهزة للشبكة دي.
 */
object AutoSetup {
    private const val TAG = "AutoSetup"
    const val PREFIX = "Auto · "

    enum class Stage { DOCTOR, HUNT, PORTS, TEST, SPEED, SAVE, DONE }

    data class Progress(val stage: Stage, val text: String, val fraction: Float)

    data class Candidate(val profile: ServerProfile, val desc: String, val result: TestResult? = null)

    data class Outcome(
        val netLabel: String,
        val verdicts: List<String>,
        val addresses: List<String>,
        val ranked: List<Candidate>,
        val saved: List<ServerProfile>
    )

    /** وصف قصير للإعداد */
    fun describe(p: ServerProfile): String = when {
        p.protocol.isXray -> buildString {
            append(p.protocol.label)
            if (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN || p.protocol == ProtocolType.VMESS)
                append(" ").append(when (p.vNetwork.ifBlank { "ws" }) { "ws" -> "WS"; "xhttp" -> "XHTTP"; "grpc" -> "gRPC"; "httpupgrade" -> "HTTPUpgrade"; else -> "TCP" })
            append(" · ").append(p.vServer).append(":").append(p.vPort)
            if (!p.vSecurity.equals("none", true)) append(" ").append(p.vSecurity.uppercase(Locale.US))
        }
        p.protocol.sshMode != null -> "${p.protocol.label} · " + (if (p.protocol.usesProxy) p.plProxy else "${p.plHost}:${p.plPort}")
        else -> p.protocol.label
    }

    /** مفتاح نوع الإعداد — قالب واحد لكل نوع */
    private fun kind(p: ServerProfile) = when {
        p.protocol.isXray -> "${p.protocol}|${p.vNetwork.ifBlank { "ws" }}|${p.vSecurity.lowercase()}"
        p.protocol.sshMode != null -> p.protocol.name
        else -> p.protocol.name
    }

    suspend fun run(ctx: Context, onProgress: (Progress) -> Unit): Outcome = withContext(Dispatchers.IO) {
        val store = ProfileStore.get(ctx)
        val (netKey, netLabel) = NetworkMemory.current(ctx)
        ServerTester.appContext = ctx.applicationContext
        ServerTester.nativeLibDir = ctx.applicationInfo.nativeLibraryDir

        // ١) طبيب الشبكة
        onProgress(Progress(Stage.DOCTOR, "Checking the network…", 0.02f))
        val doctor = NetworkDoctor.run(ctx) { }
        fun ok(id: String) = doctor.checks.firstOrNull { it.id == id }?.state == NetworkDoctor.State.OK
        val cf443 = ok("cf443"); val cf80 = ok("cf80")
        val directOk = doctor.checks.firstOrNull { it.id == "direct" }?.state.let { it == NetworkDoctor.State.OK || it == NetworkDoctor.State.WARN }

        // ٢) صيد العناوين
        onProgress(Progress(Stage.HUNT, "Hunting Cloudflare addresses…", 0.12f))
        val hits = if (cf443 || cf80) CloudflareHunter.hunt(ctx, sample = 80, speedTop = 4) { d, t, _ ->
            onProgress(Progress(Stage.HUNT, "Hunting $d/$t…", 0.12f + 0.2f * d / t.coerceAtLeast(1)))
        } else emptyList()
        val addrs = (hits.map { it.ip } + com.redteam.snitunnel.AppSettings(ctx).workingAddresses).distinct().take(3)

        // ٣) القوالب: نوع واحد من كل نوع من سيرفراتك المحفوظة (من غير سيرفرات Auto القديمة)
        val templates = store.profiles.value
            .filter { it.protocol.implemented && !it.name.startsWith(PREFIX) }
            .filter { p ->
                when {
                    p.protocol.isXray && p.vSecurity.equals("reality", true) -> directOk
                    p.protocol.isXray && p.vSecurity.equals("none", true) -> cf80
                    p.protocol.isXray -> cf443
                    p.protocol.sshMode != null && p.protocol.usesTls -> cf443
                    p.protocol.sshMode != null -> cf80 || directOk
                    p.protocol.isDnstt -> !cf443 && !cf80          // DNSTT بس لو Cloudflare مقفول
                    else -> true
                }
            }
            .groupBy { kind(it) }.map { it.value.first() }
        AppLog.i(TAG, "شبكة $netLabel: cf443=$cf443 cf80=$cf80 direct=$directOk قوالب=${templates.size} عناوين=$addrs")

        // ٤) المرشحين: كل قالب × أحسن عنوانين (للأنواع اللي بتعدّي من Cloudflare) × البورتات اللي فاتحة
        onProgress(Progress(Stage.PORTS, "Checking ports…", 0.35f))
        val candidates = mutableListOf<ServerProfile>()
        coroutineScope {
            templates.map { t ->
                async {
                    val list = mutableListOf<ServerProfile>()
                    if (t.protocol.isXray && !t.vSecurity.equals("reality", true) && addrs.isNotEmpty()) {
                        val tls = !t.vSecurity.equals("none", true)
                        val ports = (listOf(t.vPort) + if (tls) PayloadLab.CF_TLS_PORTS else PayloadLab.CF_HTTP_PORTS).distinct()
                        val probe = AddressPool.probeFor(t.vNetwork.ifBlank { "ws" }, t.vSecurity.lowercase(), t.vHost,
                            if (t.vNetwork == "grpc") t.vServiceName else t.vPath, t.vSni.ifBlank { t.vHost })
                        val goodPorts = ports.filter { port -> AddressPool.check(addrs.first(), port, 5000, probe) != null }.take(2)
                        for (a in addrs.take(2)) for (port in goodPorts.ifEmpty { listOf(t.vPort) })
                            list += t.copy(vServer = a, vPort = port)
                    } else if (t.protocol.usesProxy && addrs.isNotEmpty()) {
                        for (a in addrs.take(2)) list += t.copy(plProxy = "$a:${t.plProxy.substringAfterLast(':', "80")}")
                    } else list += t
                    synchronized(candidates) { candidates += list }
                }
            }.awaitAll()
        }
        val unique = candidates.distinctBy { describe(it) }.take(14)

        // ٥) اختبار حقيقي سريع لكل مرشح، وبعدين قياس السرعة لأحسن 4
        val tested = mutableListOf<Candidate>()
        unique.forEachIndexed { i, c ->
            onProgress(Progress(Stage.TEST, "Testing ${i + 1}/${unique.size}: ${describe(c)}", 0.4f + 0.35f * i / unique.size.coerceAtLeast(1)))
            val r = ServerTester.test(c)
            tested += Candidate(c, describe(c), r)
        }
        val okOnes = tested.filter { it.result?.ok == true }.sortedBy { it.result!!.latencyMs }
        val speedTop = okOnes.take(4)
        val withSpeed = speedTop.mapIndexed { i, c ->
            onProgress(Progress(Stage.SPEED, "Speed ${i + 1}/${speedTop.size}: ${c.desc}", 0.75f + 0.2f * i / speedTop.size.coerceAtLeast(1)))
            val r = ServerTester.test(c.profile, measureSpeed = true)
            c.copy(result = if (r.ok) r else c.result)
        }
        // الترتيب: السرعة الفعلية (مع خصم بسيط للاستجابة العالية)، وبعدين الباقي الشغال، وبعدين الفاشل
        fun score(c: Candidate): Double { val r = c.result ?: return -1.0; return (r.mbps ?: 0.0) - r.latencyMs / 1000.0 }
        val ranked = withSpeed.sortedByDescending { score(it) } + okOnes.drop(4) + tested.filter { it.result?.ok != true }

        // ٦) الحفظ: أحسن 3 كسيرفرات "Auto · الشبكة #n" (بتستبدل نسخ الشبكة دي القديمة)
        onProgress(Progress(Stage.SAVE, "Saving best configs…", 0.97f))
        val label = netLabel.replace("Mobile data · ", "")
        store.profiles.value.filter { it.name.startsWith("$PREFIX$label #") }.forEach { store.delete(it.id) }
        val saved = ranked.filter { it.result?.ok == true }.take(3).mapIndexed { i, c ->
            val p = c.profile.copy(id = UUID.randomUUID().toString(), name = "$PREFIX$label #${i + 1}")
            store.upsert(p)
            NetworkMemory.recordSuccess(ctx, netKey, p.id, c.result!!.latencyMs)
            p
        }
        saved.firstOrNull()?.let { store.setActive(it.id) }
        onProgress(Progress(Stage.DONE, "Done", 1f))
        Outcome(netLabel, doctor.verdicts, addrs, ranked, saved)
    }
}
