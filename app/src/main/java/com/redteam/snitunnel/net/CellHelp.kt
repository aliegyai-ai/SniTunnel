package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.AppSettings
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.profile.ServerProfile
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket

/**
 * 2.99.58 — «بيانات الجوال تساعد الواي فاي» (علي: «ضيف زرار الداتا في 2.99.58»، problems.md #118).
 * طريق زيادة في «التنزيل المتوازي» بيطلع من بيانات الجوال والواي فاي شغّال: بيكمّل السرعة لحد 5 Mbps لو الواي فاي ضعف،
 * وبيشيل اللي مفتوح لو الواي فاي وقع. مقفول افتراضياً، وبحد يومي. [TeamBond] هو اللي بيقرر إمتى، وده بيجيب الشبكة ويعدّ.
 */
interface CellHelp {
    val on: Boolean
    /** الحد اليومي بالبايت */
    val cap: Long
    /** اللي اتصرف النهارده (بعناوين الحزم، زي ما الباقة بتتحسب) */
    val used: Long
    fun spend(bytes: Long)
    /** null = بيانات الجوال مش جاهزة. نفس الكائن طول ما هي نفس الشبكة */
    val via: Via?
    /** يطلب بيانات الجوال من أندرويد أو يسيبها. تكرار نفس الطلب مابيعملش حاجة */
    fun hold(want: Boolean)
    /** طرق الخادم اللي تنفع على بيانات الجوال، الأنجح الأول */
    val ways: List<ServerProfile>
}

/** عدّاد يوم بيومه. منطق صافي: القراءة والحفظ والتاريخ من برّه */
class DayMeter(read: () -> Pair<String, Long>, private val write: (String, Long) -> Unit, private val today: () -> String) {
    private var day: String; private var sum: Long; private var saved: Long
    init { read().let { day = it.first; sum = it.second; saved = it.second } }

    @Synchronized fun used(): Long { roll(); return sum }
    /** الحفظ كل ربع ميجا (وأول ما اليوم يتغيّر): لو التطبيق اتقفل فجأة مابيضيعش أكتر من كده */
    @Synchronized fun add(n: Long) { roll(); if (n <= 0) return; sum += n; if (sum - saved >= 250_000) flush() }
    @Synchronized fun flush() { if (sum != saved) { saved = sum; write(day, sum) } }
    private fun roll() { val t = today(); if (t != day) { day = t; sum = 0; saved = 0; write(t, 0) } }
}

class PhoneCell(context: Context, override val ways: List<ServerProfile>) : CellHelp {
    companion object {
        private const val TAG = "CELL"
        /** الاختيارات في الشاشة (ميغابايت) */
        val CAPS = listOf(100, 300, 500, 1000, 3000)
        @Volatile private var meter: DayMeter? = null

        private fun meter(ctx: Context): DayMeter = meter ?: synchronized(this) { meter ?: run {
            val sp = ctx.applicationContext.getSharedPreferences("cell_help", Context.MODE_PRIVATE)
            DayMeter({ sp.getString("day", "").orEmpty() to sp.getLong("used", 0) }, { d, n -> sp.edit().putString("day", d).putLong("used", n).apply() },
                { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }).also { meter = it }
        } }
        fun usedToday(ctx: Context): Long = meter(ctx).used()
    }

    private class NetVia(val net: Network) : Via {
        override fun bind(s: Socket) = net.bindSocket(s)
        override fun bind(s: DatagramSocket) = net.bindSocket(s)
        override fun resolve(host: String): InetAddress = net.getAllByName(host).let { a -> a.firstOrNull { it.address.size == 4 } ?: a.first() }
    }

    private val app = context.applicationContext
    private val st = AppSettings(app)
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private var ask: ConnectivityManager.NetworkCallback? = null
    @Volatile private var got: NetVia? = null

    override val on get() = st.cellHelpOn
    override val cap get() = st.cellHelpMb * 1_000_000L
    override val used get() = usedToday(app)
    override fun spend(bytes: Long) = meter(app).add(bytes)
    override val via: Via? get() = got

    @Synchronized override fun hold(want: Boolean) {
        val old = ask
        if (want == (old != null)) return
        if (old != null) {
            ask = null; got = null; NetworkMemory.cellHeld = false; meter(app).flush()
            runCatching { cm.unregisterNetworkCallback(old) }
            AppLog.i(TAG, "تُركت بيانات الجوال (استُهلك اليوم ${used / 1_000_000} ميغابايت)")
            return
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { if (ask === this && got?.net != network) { got = NetVia(network); AppLog.i(TAG, "بيانات الجوال جاهزة لمساعدة الواي فاي") } }
            override fun onLost(network: Network) { if (got?.net == network) { got = null; AppLog.i(TAG, "فُقدت بيانات الجوال") } }
        }
        try {
            // قبل الطلب: ظهور بيانات الجوال مايتحسبش «الشبكة اتغيّرت»
            NetworkMemory.cellHeld = true; ask = cb
            cm.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
        } catch (e: Exception) { ask = null; NetworkMemory.cellHeld = false; AppLog.w(TAG, "تعذّر طلب بيانات الجوال", e) }
    }
}
