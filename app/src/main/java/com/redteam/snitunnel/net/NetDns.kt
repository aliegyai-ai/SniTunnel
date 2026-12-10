package com.redteam.snitunnel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet6Address

/**
 * سيرفرات DNS بتاعة الشبكة الحقيقية (فودافون / الراوتر) — مش الـ VPN بتاعنا.
 * بتستخدم في DNSTT: شبكات الموبايل غالباً بتحجب DNSTT على Google/Cloudflare،
 * لكن صعب تحجبه على الـ DNS بتاعها هي.
 */
object NetDns {
    fun servers(ctx: Context): List<String> = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val nets = buildList {
            cm.activeNetwork?.let { add(it) }
            @Suppress("DEPRECATION")
            cm.allNetworks.forEach { if (it !in this) add(it) }
        }
        nets.filter { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@filter false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }.flatMap { n -> cm.getLinkProperties(n)?.dnsServers ?: emptyList() }
            .sortedBy { if (it is Inet6Address) 1 else 0 }
            .mapNotNull { a ->
                val h = a.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                if (a is Inet6Address) "[$h]:53" else "$h:53"
            }
            .distinct()
    } catch (_: Exception) {
        emptyList()
    }
}
