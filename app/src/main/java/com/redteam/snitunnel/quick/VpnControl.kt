package com.redteam.snitunnel.quick

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.VpnStateHolder
import com.redteam.snitunnel.VpnStatus
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.vpn.SshVpnService

/** تشغيل/إيقاف الـ VPN من برّه الشاشة الرئيسية (Quick Tile، الاختصار، التشغيل مع الإقلاع) */
object VpnControl {
    private const val TAG = "Control"

    val isActive: Boolean
        get() = VpnStateHolder.status.value.let { it == VpnStatus.CONNECTED || it == VpnStatus.CONNECTING }

    /** صلاحية VPN متاحة من غير ما نسأل المستخدم؟ */
    fun hasPermission(ctx: Context): Boolean = VpnService.prepare(ctx) == null

    /** يتصل بالسيرفر النشط ([exact] = المستخدم داس على الطريقة دي بعينها). يرجّع false لو مفيش سيرفر أو مفيش صلاحية VPN */
    fun connect(ctx: Context, exact: Boolean = false): Boolean {
        if (!hasPermission(ctx)) return false
        val p = ProfileStore.get(ctx).active ?: run {
            AppLog.w(TAG, "No active server | لا يوجد خادم نشط"); return false
        }
        val i = Intent(ctx, SshVpnService::class.java).apply {
            action = SshVpnService.ACTION_CONNECT
            putExtra("profileJson", p.toJson().toString())
            if (exact) putExtra(SshVpnService.EXTRA_BY, SshVpnService.BY_USER)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        return true
    }

    fun disconnect(ctx: Context) {
        ctx.startService(Intent(ctx, SshVpnService::class.java).apply { action = SshVpnService.ACTION_DISCONNECT })
    }

    /** true = بدأ اتصال أو قطع. false = محتاج المستخدم يفتح التطبيق (صلاحية/سيرفر) */
    fun toggle(ctx: Context): Boolean =
        if (isActive) { disconnect(ctx); true } else connect(ctx)
}
