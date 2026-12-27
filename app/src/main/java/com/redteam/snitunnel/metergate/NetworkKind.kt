package com.redteam.snitunnel.metergate

// Stage 0.0 (docs/redesign.md §3.2) — net_kind gate.
// metergate exception — calibration gate, Stage 0.0, removed at Stage 1b.

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

enum class NetKind { Cellular, Wifi, Other, None }

/** عقد اكتشاف نوع الشبكة — قابل للاستبدال في الاختبارات. */
interface NetworkKindApi {
    fun kind(): NetKind
}

/** القراءة الحقيقية من `ConnectivityManager`. */
class AndroidNetworkKind(private val ctx: Context) : NetworkKindApi {
    override fun kind(): NetKind {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return NetKind.None
        val net = cm.activeNetwork ?: return NetKind.None
        val caps = cm.getNetworkCapabilities(net) ?: return NetKind.None
        // VPN شغّال → مش هنعتبرها خلوي صافي (حتى لو TRANSPORT_CELLULAR كمان موجود)
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return NetKind.Other
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetKind.Cellular
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetKind.Wifi
            else -> NetKind.Other
        }
    }
}
