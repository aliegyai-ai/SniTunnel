package com.redteam.snitunnel

import android.content.Context

/** إعدادات عامة للتطبيق (المرحلة 2) — محفوظة في SharedPreferences */
class AppSettings(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var mtu: Int
        get() = sp.getInt("mtu", 1400)
        set(v) = sp.edit().putInt("mtu", v.coerceIn(1280, 1500)).apply()

    /** DNS للـ VPN — فاضي = التلقائي (حسب البروتوكول) */
    var vpnDns: String
        get() = sp.getString("vpn_dns", "") ?: ""
        set(v) = sp.edit().putString("vpn_dns", v.trim()).apply()

    /** IPv6: لو مقفول بنقفل IPv6 جوه النفق عشان مايسرّبش برّه الـ VPN */
    var blockIpv6: Boolean
        get() = sp.getBoolean("block_ipv6", true)
        set(v) = sp.edit().putBoolean("block_ipv6", v).apply()

    /** الشبكة المحلية (راوتر، طابعة، 192.168.x.x) تفضل برّه النفق */
    var bypassLan: Boolean
        get() = sp.getBoolean("bypass_lan", true)
        set(v) = sp.edit().putBoolean("bypass_lan", v).apply()

    /** off = كل التطبيقات | include = المختارين بس | exclude = الكل ما عدا المختارين */
    var perAppMode: String
        get() = sp.getString("per_app_mode", "off") ?: "off"
        set(v) = sp.edit().putString("per_app_mode", v).apply()

    var perAppList: Set<String>
        get() = sp.getStringSet("per_app_list", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("per_app_list", v).apply()

    var confirmDelete: Boolean
        get() = sp.getBoolean("confirm_delete", true)
        set(v) = sp.edit().putBoolean("confirm_delete", v).apply()
}
