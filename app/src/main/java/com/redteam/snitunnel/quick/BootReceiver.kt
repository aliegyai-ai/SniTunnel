package com.redteam.snitunnel.quick

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.AppSettings

/** اتصال تلقائي بعد تشغيل الموبايل (لو الخيار مفعّل وصلاحية VPN متاحة) */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val a = intent.action ?: return
        if (a != Intent.ACTION_BOOT_COMPLETED && a != Intent.ACTION_MY_PACKAGE_REPLACED &&
            a != "android.intent.action.QUICKBOOT_POWERON") return
        AppLog.init(ctx)
        if (!AppSettings(ctx).connectOnBoot) return
        if (a == Intent.ACTION_MY_PACKAGE_REPLACED && !AppSettings(ctx).wasConnected) return
        if (!VpnControl.connect(ctx)) AppLog.w("Boot", "Auto-connect skipped (no VPN permission or no server) | تم تخطّي الاتصال التلقائي")
        else AppLog.i("Boot", "Auto-connect on boot | اتصال تلقائي عند الإقلاع")
    }
}
