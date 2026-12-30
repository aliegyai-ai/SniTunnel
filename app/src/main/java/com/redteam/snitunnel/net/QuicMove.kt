package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.vpn.TunnelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 2.99.95 «نقل الجلسة» (problems.md #175): اتصال QUIC بيتفتح من جوه الجلسة 1 وبيتنقل للطريق المباشر (native/keeper/quicmove).
 * تجربة بس: بتقول الشبكة بتعدّي اتصال ماشافتش مصافحته ولا لأ. الطرف التاني: server/move-test.sh
 */
object QuicMove {
    private const val TAG = "MOVE"
    data class Step(val e: String, val ok: Boolean, val ms: Long, val bytes: Long, val inPackets: Long, val name: String, val err: String)
    enum class Tone { GOOD, BAD, UNSURE }
    data class Verdict(val tone: Tone, val title: String, val more: String)

    fun parse(line: String): Step? = runCatching { JSONObject(line) }.getOrNull()?.takeIf { it.optString("e").isNotBlank() && it.optString("e") != "end" }?.let {
        Step(it.getString("e"), it.optBoolean("ok"), it.optLong("ms"), it.optLong("bytes"), it.optLong("in"), it.optString("name"), it.optString("err")) }

    fun validCode(s: String) = Regex("snmove1\\.[A-Za-z0-9_-]{40,}").matches(s.trim())

    /** الاسم الظاهر في مصافحة الطريق ده */
    fun nameOf(p: ServerProfile?): String = when { p == null -> ""; p.protocol.isHysteria -> p.hySni; else -> p.vSni.ifBlank { p.vHost } }.trim()
        .takeIf { it.matches(Regex("[A-Za-z0-9.-]{1,253}")) }.orEmpty()

    /** [known] = الاسم اللي معروف إنه بيعدّي (بتاع الجلسة 1)، [wanted] = اسم الجلسة 2 */
    fun verdict(steps: List<Step>, known: String, wanted: String): Verdict {
        fun s(e: String) = steps.firstOrNull { it.e == e }
        val open = s("open"); val probe = s("probe"); val down = s("down"); val hold = s("hold")
        val direct = steps.filter { it.e == "direct" }; val base = direct.firstOrNull { it.name == known }; val own = direct.firstOrNull { it.name == wanted && wanted != known }
        val ownNote = if (own?.ok == true) " والاتصال العادي باسم الجلسة 2 يفتح مباشرة على هذه الشبكة، فقد لا تحتاج إلى النقل." else ""
        return when {
            open == null || !open.ok -> Verdict(Tone.UNSURE, "لم تبدأ التجربة", "لم تصل المصافحة إلى خادم التجربة عبر الجلسة 1. تأكد أن برنامج التجربة يعمل على الخادم، وأن الكود هو الأحدث.")
            probe?.ok == true && down?.ok == true && hold?.ok == true -> Verdict(Tone.GOOD, "نجح النقل", "فُتحت الجلسة عبر الجلسة 1، ثم انتقلت إلى الطريق المباشر واستمرت بعد فصل الجلسة 1.$ownNote")
            probe?.ok == true -> Verdict(Tone.BAD, "انتقلت ثم توقفت", "مرّت بداية الاتصال على الطريق المباشر، ثم توقف بعد ${com.redteam.snitunnel.formatBytes(down?.bytes ?: 0)}.$ownNote")
            probe == null -> Verdict(Tone.UNSURE, "لم تكتمل التجربة", "توقفت التجربة قبل تجربة الطريق المباشر. أعدها.")
            base?.ok == true -> Verdict(Tone.BAD, "الشبكة لا تمرّر الاتصال المنقول", "الاتصال العادي مرّ على المنفذ نفسه، أما المنقول فلم يصل منه رد. هذه الفكرة لا تعمل على هذه الشبكة.$ownNote")
            own?.ok == true -> Verdict(Tone.BAD, "الشبكة لا تمرّر الاتصال المنقول", "المنقول لم يصل منه رد.$ownNote")
            else -> Verdict(Tone.UNSURE, "النتيجة غير حاسمة", "لم يمر أي اتصال مباشر إلى هذا المنفذ، حتى العادي. قد يكون المنفذ نفسه محجوباً. شغّل برنامج الخادم على منفذ آخر وأعد التجربة.")
        }
    }

    /** [onPhase] سطر للشاشة، [onStep] كل نتيجة أول ما توصل. بيرمي لو الجلسة 1 مااتفتحتش */
    suspend fun run(ctx: Context, one: ServerProfile, code: String, names: List<String>, mb: Int, onPhase: (String) -> Unit, onStep: (Step) -> Unit) = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext; ServerTester.appContext = app
        val lib = app.applicationInfo.nativeLibraryDir; val work = app.cacheDir.absolutePath
        val store = com.redteam.snitunnel.profile.ProfileStore.get(app); val net = com.redteam.snitunnel.NetworkMemory.current(app).first
        val cfg = AddressBook.applyAuto(app, com.redteam.snitunnel.vpn.ConfigBuilder.build(RealitySni.pick(app, one, net)) { store.get(it) }).copy(sshFallback = null)
        val port = Race.freePorts(1)[0]
        val mgr = TunnelManager(protector = object : Protector { override fun protect(socket: java.net.Socket) = true; override fun protect(socket: java.net.DatagramSocket) = true }, nativeLibDir = lib, workDir = work, socksPort = port, trial = true)
        var p: Process? = null
        try {
            onPhase("جارٍ فتح الجلسة 1…")
            mgr.connect(cfg)
            onPhase("جارٍ التجربة…")
            p = ProcessBuilder(File(lib, KeeperBridge.BIN).path, "move", "-via", "127.0.0.1:$port", "-names", names.filter { it.isNotBlank() }.distinct().joinToString(","), "-mb", "$mb").redirectErrorStream(true).start()
            val x = p
            x.outputStream.use { it.write((code.trim() + "\n").toByteArray()) }   // stdin: الكود فيه مفتاح
            val t = Thread { runCatching { x.inputStream.bufferedReader().forEachLine { l -> parse(l)?.let { s ->
                AppLog.i(TAG, "${s.e}${if (s.name.isNotBlank()) " ${s.name}" else ""}: ${if (s.ok) "نجح" else "فشل"} · ${s.ms}ms · ${s.bytes} بايت · حزم راجعة ${s.inPackets} ${s.err}"); onStep(s) } } } }.apply { isDaemon = true; start() }
            if (!x.waitFor(200, TimeUnit.SECONDS)) x.destroyForcibly()
            t.join(2000)
        } finally { p?.let { LocalPort.kill(it) }; runCatching { mgr.disconnect() } }
    }
}
