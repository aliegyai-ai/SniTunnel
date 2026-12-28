package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import java.util.Locale

/**
 * 2.94 (طلب علي): حد سرعة الإنترنت اللي التطبيق بيدّيه لباقي تطبيقات الموبايل — عشان يوفّر الباقة (الفيديو بينزّل
 * جودته لوحده لما السرعة تقل) وعشان فودافون ماتلاحظش استهلاك كبير. علي: «عاوز السرعة تبدأ من نص ميجا».
 *
 * - حد للتنزيل وحد للرفع (كيلوبت/ثانية): بلا حد / 0.5 / 1 / 2 / 5 / 10 / 20 ميغابت.
 * - «على بيانات الجوال فقط» (الافتراضي): الواي فاي من غير حد.
 * - الحد على كل التطبيقات مع بعض (دلو واحد للتنزيل وواحد للرفع، مشترك بين كل الاتصالات).
 * - بيتطبّق فوراً من غير قطع على: وسيط Xray ([XrayBridge] — VLESS/Trojan/VMess/Shadowsocks 2022/Reality، بس النسخة
 *   اللي الـ VPN شغّالها: مستكشف المسارات وأدوات القياس مش متحدّدين) وSSH ([Socks5Server]/[UdpgwSocks5Server] — TCP).
 *   Hysteria2: إعداد bandwidth بتاعه، من أول اتصال جديد. AmneziaWG:
 *   مش بيعدّوا على كود التطبيق ← مفيش حد.
 * - الخدمة بتنادي [apply] عند الاتصال وعند تغيّر الشبكة، والإعدادات بتناديها عند التغيير.
 */
object SpeedLimit {
    private const val TAG = "SpeedLimit"
    private const val PREF = "speed_limit"

    /** كيلوبت/ثانية — 0 = بلا حد */
    val CHOICES_KBPS = listOf(0, 500, 1000, 2000, 5000, 10000, 20000)

    enum class Dir { DOWN, UP }

    /** دلو توكنز بالدَّين: كل قراءة بتسحب، ولو الرصيد بقى سالب الخيط بينام لحد ما يتسدّد. انفجار 0.5 ثانية بالكتير. */
    class Bucket {
        @Volatile var bytesPerSec: Long = 0L
        private var tokens = 0.0
        private var last = System.nanoTime()

        fun take(n: Int) {
            val r = bytesPerSec
            if (r <= 0 || n <= 0) return
            val waitNs: Long
            synchronized(this) {
                val now = System.nanoTime()
                val cap = maxOf(r * 0.5, 16_384.0)
                tokens = minOf(tokens + (now - last) / 1e9 * r, cap)
                last = now
                tokens -= n
                waitNs = if (tokens < 0) (-tokens / r * 1e9).toLong() else 0L
            }
            if (waitNs > 0) try {
                Thread.sleep(waitNs / 1_000_000, (waitNs % 1_000_000).toInt())
            } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }

    val down = Bucket()
    val up = Bucket()

    fun take(dir: Dir?, n: Int) = when (dir) { Dir.DOWN -> down.take(n); Dir.UP -> up.take(n); null -> Unit }

    /** حجم القراءة: أصغر لما فيه حد عشان التدفق يبقى ناعم (مش دفعات 32 كيلو كل نص ثانية) */
    fun chunk(dir: Dir?, normal: Int): Int {
        val r = when (dir) { Dir.DOWN -> down.bytesPerSec; Dir.UP -> up.bytesPerSec; null -> 0L }
        return if (r in 1 until 1_000_000) minOf(normal, 8 * 1024) else normal
    }

    /**
     * 2.99.3: مخزن الإرسال لكل اتصال وقت حد الرفع (النواة بتضاعفه ← 64 كيلو). أندرويد من غيره بيكبّر المخزن لحد 4 ميجا،
     * فالتطبيقات بترفع بسرعة كاملة في المخزن، وfast.com والعدّاد بيحسبوها مرفوعة (30-40 ميجا والحد نص ميجا)، والزيادة
     * بتطلع بالحد بعدها بدقايق وبتزاحم أي حاجة تانية. بيتطبّق على: tun2socks (hev — كل الطرق) ووسيط Xray.
     */
    const val SNDBUF_BYTES = 32 * 1024

    /**
     * 2.99.4: مخزن الاستقبال على مدخل SOCKS المحلي لكل طريقة (اللي tun2socks بيكتب فيه) وقت حد الرفع. أندرويد بيدي كل
     * اتصال جديد مخزن استقبال حوالي 6 ميجا (إعدادات TCP الافتراضية)، فمخزن الإرسال الصغير في 2.99.3 نقل الكوم بس من ناحية
     * tun2socks لناحية Xray — العدّاد فضل يزيد 30 ميجا والحد نص ميجا (problems.md #57). النواة بتضاعفه ← 64 كيلو.
     */
    const val RCVBUF_BYTES = 32 * 1024

    /** حد رفع شغّال دلوقتي؟ — مدخل SOCKS بياخد [RCVBUF_BYTES] */
    fun upActive() = up.bytesPerSec > 0

    /** [ServerSocket] لمدخل محلي: مخزن استقبال صغير وقت حد الرفع (لازم قبل bind — الاتصالات المقبولة بتورثه) */
    fun smallRcvBuf(ss: java.net.ServerSocket, limited: Boolean) {
        if (limited && (upActive() || UploadPacer.armed)) runCatching { ss.receiveBufferSize = RCVBUF_BYTES }
    }

    /** فيه حد شغّال دلوقتي؟ (بيتحسب عند [apply]) */
    fun isActive() = down.bytesPerSec > 0 || up.bytesPerSec > 0

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    fun downKbps(ctx: Context) = sp(ctx).getInt("down", 0)
    fun upKbps(ctx: Context) = sp(ctx).getInt("up", 0)
    fun cellOnly(ctx: Context) = sp(ctx).getBoolean("cell_only", true)
    fun setDown(ctx: Context, kbps: Int) { sp(ctx).edit().putInt("down", kbps).apply(); changed(ctx) }
    fun setUp(ctx: Context, kbps: Int) { sp(ctx).edit().putInt("up", kbps).apply(); changed(ctx) }
    fun setCellOnly(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("cell_only", v).apply(); changed(ctx) }

    /**
     * 2.99.2: الطرق اللي بتعدّي على وسيط التطبيق (Xray وSOCKS) بتاخد الحد الجديد على طول من الدلوين، لكن Hysteria2
     * الحد بتاعه جوه إعداد Xray (Brutal) وبيتحدد وقت بداية الاتصال بس ← لو متصل بـ Hysteria2 الخدمة بتعيد الاتصال
     * (fast.com رفع 32 ميجا في اتصال اتعمل قبل ما الحد يتغيّر — problems.md #55)
     */
    private fun changed(ctx: Context) {
        // 2.99.3: أي طريقة — منع QUIC ومخزن Xray وحد AmneziaWG بيتحددوا وقت بداية الاتصال
        if (apply(ctx)) com.redteam.snitunnel.vpn.SshVpnService.reconfigureTunnel(ctx, onlyHysteria = false)
    }

    /** الحد شغّال على الشبكة دي؟ */
    fun activeOn(ctx: Context, netKey: String) = !cellOnly(ctx) || netKey.startsWith("cell")

    /** يحسب الحد للشبكة الحالية ويطبّقه على الدلوين — true لو الحد اتغيّر */
    fun apply(ctx: Context, netKey: String? = null): Boolean {
        val k = netKey ?: NetworkMemory.current(ctx).first
        val on = activeOn(ctx, k)
        // 2.99.11: وضع التوفير على طرق Cloudflare ([CfSaver]) بيفرض حد — الأقل بين حده وحد علي (problems.md #63)
        val d = minPos(if (on) downKbps(ctx) else 0, CfSaver.capDownKbps())
        val u = minPos(if (on) upKbps(ctx) else 0, CfSaver.capUpKbps())
        val nd = d * 1000L / 8
        val nu = u * 1000L / 8
        // 2.99.3: مخزن tun2socks للاتصالات الجديدة (بيتطبّق على أي طريقة، من غير إعادة اتصال)
        try { com.redteam.snitunnel.tun2socks.TProxyService.TProxySetSndBuf(if (UploadPacer.arm(ctx, k) || u > 0) SNDBUF_BYTES else 0) } catch (_: Throwable) {}
        if (nd != down.bytesPerSec || nu != up.bytesPerSec) {
            down.bytesPerSec = nd; up.bytesPerSec = nu
            AppLog.i(TAG, if (d == 0 && u == 0) "حد السرعة: بلا حد على هذه الشبكة"
                else "حد السرعة: ↓ ${mbps(d)} · ↑ ${mbps(u)}")
            return true
        }
        return false
    }

    /** أصغر حد موجب (0 = بلا حد) */
    private fun minPos(a: Int, b: Int) = if (a <= 0) b else if (b <= 0) a else minOf(a, b)

    /** الحد المطبَّق دلوقتي (كيلوبت) — 0 = بلا حد */
    fun appliedDownKbps() = (down.bytesPerSec * 8 / 1000).toInt()
    fun appliedUpKbps() = (up.bytesPerSec * 8 / 1000).toInt()

    /** «0.5 ميغابت/ث» / «بلا حد» */
    fun mbps(kbps: Int): String = when {
        kbps <= 0 -> "بلا حد"
        kbps % 1000 == 0 -> "${kbps / 1000} ميغابت/ث"
        else -> String.format(Locale.US, "%.1f ميغابت/ث", kbps / 1000.0)
    }

    /** اسم الاختيار في الإعدادات: «بلا حد» / «0.5» / «2» */
    fun chip(kbps: Int): String = when {
        kbps <= 0 -> "بلا حد"
        kbps % 1000 == 0 -> "${kbps / 1000}"
        else -> String.format(Locale.US, "%.1f", kbps / 1000.0)
    }

    /** سطر للرئيسية لما الحد شغّال: «حد السرعة: ↓ 0.5 · ↑ 1 ميغابت/ث» — فاضي لو مفيش */
    fun homeLine(): String {
        val d = appliedDownKbps(); val u = appliedUpKbps()
        if (d == 0 && u == 0) return ""
        return "حد السرعة: ↓ ${if (d == 0) "بلا حد" else chip(d)} · ↑ ${if (u == 0) "بلا حد" else chip(u)} ميغابت/ث"
    }
}
