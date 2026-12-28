package com.redteam.snitunnel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class VpnStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

/** طريقة النقل: SNI مباشر، أو WebSocket ورا CDN (Cloudflare) */
// 2.96: DNSTT وSHADOWSOCKS (sslocal + v2ray-plugin) اتشالوا — برامجهم اتشالت من البناء في 2.67 و2.59 وماكانوش بيتوصلوا
// 2.97: وGOOSE (GooseRelay) اتشال — علي: «شيله»
// 2.99.74: DNSTT رجع (الملاذ الأخير — نفق SSH جوه استعلامات DNS على منفذ 53) — برنامجه اترجّع للبناء بأحدث Go
enum class TransportMode { DIRECT_SNI, WEBSOCKET_CDN, HTTP_PAYLOAD, DNSTT, VLESS, TROJAN, SMART, XRAY, HYSTERIA, AMNEZIAWG, TOR }

/** config بيتبعت للـ Service عن طريق Intent extras */
data class TunnelConfig(
    val serverIp: String,
    val port: Int,
    val username: String,
    val password: String,
    /** قايمة SNI بالترتيب — مستخدمة بس في وضع DIRECT_SNI */
    val sniList: List<String>,
    /** بصمة SSH host key بتاعة السيرفر — بصيغة SHA256:... */
    val hostKeyFingerprint: String,
    val transport: TransportMode = TransportMode.DIRECT_SNI,
    /** رابط الـ WebSocket، زي wss://vpn.domain.com/tun — مستخدم بس في وضع WEBSOCKET_CDN */
    val wsUrl: String = "",
    /** IP واحد أو أكتر (مفصولين بفاصلة) يتصل بيهم مباشرة بدل حل الدومين — لتخطي حجب/تسميم DNS */
    val wsIpOverride: String = "",
    /** سيرفر DNS يتسأل عليه مباشرة (زي 1.1.1.1) بدل DNS الشبكة */
    val wsCustomDns: String = "",
    /** تجزئة أول حزمة TLS (ClientHello) — تجريبي */
    val wsFragmentTls: Boolean = false,

    // SSH-Proxy-Payload / SSH-TLS-Payload — مستخدمة بس في وضع HTTP_PAYLOAD
    val plHost: String = "",
    val plPort: Int = 80,
    val plTls: Boolean = false,
    val plUseProxy: Boolean = true,
    val plUsePayload: Boolean = true,
    /** منفذ badvpn-udpgw على السيرفر — 0 = UDP بالطريقة القديمة (hev-socks5-server) */
    val udpgwPort: Int = 0,
    val udpgwDns: Boolean = false,
    // VLESS (Xray)
    val vServer: String = "",
    val vPort: Int = 80,
    val vUuid: String = "",
    val vPath: String = "/vless",
    val vTls: Boolean = false,
    val vHost: String = "",
    val vSni: String = "",
    val vProto: String = "vless",     // "vless" أو "trojan"
    val vPassword: String = "",       // Trojan
    val backupAddresses: List<String> = emptyList(),
    val vMux: Boolean = true,
    val vFragment: Boolean = false,
    val vSniMixed: Boolean = false,
    val vFragMode: String = "",
    val vEch: Boolean = false,
    /** إعدادات النقل والتأمين لـ Xray (ws/grpc/xhttp/… + tls/reality) */
    val stream: com.redteam.snitunnel.net.XrayStream = com.redteam.snitunnel.net.XrayStream(),
    /** مخارج Xray (واحد أو أكتر لـ Auto) */
    val xrayOuts: List<com.redteam.snitunnel.net.XrayOut> = emptyList(),
    /** وضع Lite: منع QUIC + DNS يحجب الإعلانات — لتوفير الأنبوبة الضيقة */
    val lite: Boolean = false,
    /** توزيع اتصالات Xray على أكتر من عنوان Cloudflare (تجريبي) */
    val multiAddr: Boolean = false,
    /** Auto: سيرفر SSH احتياطي لو كل مخارج Xray فشلت */
    val sshFallback: TunnelConfig? = null,
    val vPayload: String = "",          // بيتبعت قبل اتصال Xray (اختياري)
    val smartVlessPath: String = "/vless",
    val smartTrojanPath: String = "/trojan",
    // SSH-DNSTT (الملاذ الأخير — نفق SSH جوه استعلامات DNS على منفذ 53)
    val dnsttMode: String = "UDP",
    val dnsttResolver: String = "",
    val dnsttNameserver: String = "",
    val dnsttPubkey: String = "",
    /** أحسن resolvers لقاها الباحث على الشبكة الحالية (بيتملا في buildCfg) */
    val dnsttScanned: List<String> = emptyList(),
    // Hysteria2 (QUIC على UDP — زي يوتيوب)
    val hyServer: String = "",
    val hyPort: Int = 443,
    val hyPassword: String = "",
    val hySni: String = "",
    /** بصمة SHA256 لشهادة السيرفر — بتمنع أي حد يعمل نفسه السيرفر */
    val hyPin: String = "",
    /** باسوورد تشويش salamander (اختياري — لازم يطابق السيرفر) */
    val hyObfs: String = "",
    /** تنقّل المنافذ: مدى منافذ UDP (مثلاً 20000-40000) — فاضي = منفذ واحد */
    val hyHop: String = "",
    // AmneziaWG — ملف .conf كامل (من AwgConf.build)
    val awgConf: String = "",
    val awgEndpoint: String = "",
    /** 2.99.57 «أسرع 4 مع بعض»: كل الطرق السريعة للخادم (الأربعة الأوائل بيشتغلوا، والباقي احتياطي). فاضية = طريق واحد عادي */
    val team: List<com.redteam.snitunnel.net.TeamLane> = emptyList(),
    val plSni: String = "",
    val plTlsVersion: String = "DEFAULT",
    val plPayload: String = "",
    /** host:port — لو فاضي بنتصل بـ plHost:plPort */
    val plProxy: String = "",
    /** بيانات Proxy-Authorization (فاضية = من غير مصادقة) */
    val plProxyUser: String = "",
    val plProxyPass: String = ""
)

/** إحصائيات الاستقرار — بتظهر في لوحة السجل */
data class TunnelStats(
    /** وقت آخر اتصال ناجح (0 = مش متصل دلوقتي) */
    val connectedSinceMs: Long = 0,
    val sessions: Int = 0,
    val reconnects: Int = 0,
    val failures: Int = 0,
    /** المدة اللي أخدها آخر اتصال ناجح (مصافحة + مصادقة) */
    val lastConnectMs: Long = 0,
    val lastError: String = "",
    val lastErrorAt: Long = 0,
    val txBytes: Long = 0,
    val rxBytes: Long = 0,
    /** السرعة اللحظية (بايت/ثانية) */
    val txRate: Long = 0,
    val rxRate: Long = 0
) {
    fun summary(now: Long): String {
        val up = if (connectedSinceMs > 0) formatDuration(now - connectedSinceMs) else "—"
        return "مدة الاتصال الحالي: $up | جلسات: $sessions | إعادة اتصال: $reconnects | فشل: $failures | " +
            "آخر اتصال: ${if (lastConnectMs > 0) "${lastConnectMs} ms" else "—"} | " +
            "↑${formatBytes(txBytes)} ↓${formatBytes(rxBytes)}" +
            if (lastError.isNotEmpty()) " | آخر خطأ: $lastError" else ""
    }
}

fun formatDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

/** 2.99.37: معزول LTR (\u2066…\u2069) عشان «161.3 MB» ماتتقلبش جوه جملة عربية («MB 161.3 اليوم») */
fun formatBytes(b: Long): String = "\u2066" + formatBytesRaw(b) + "\u2069"

/** 2.99.38: سرعة «3.6 KB/s» كلها حتة واحدة معزولة — كانت «/3.6 KB» و«s» على سطر لوحدها */
fun formatRate(b: Long): String = "\u2066" + formatBytesRaw(b) + "/s\u2069"

fun formatBytesRaw(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", b / 1024.0)
    b < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", b / 1024.0 / 1024.0)
    else -> String.format(java.util.Locale.US, "%.2f GB", b / 1024.0 / 1024.0 / 1024.0)
}

/** 2.99.54: كام محاولة فشلت ورا بعض على الطريقة المثبّتة على الشبكة دي، وسبب آخر واحدة */
data class PinTry(val fails: Int = 0, val why: String = "")

/** حالة مشتركة بين الـ Service والـ UI */
object VpnStateHolder {
    val status = MutableStateFlow(VpnStatus.DISCONNECTED)
    val message = MutableStateFlow("غير متصل")
    val stats = MutableStateFlow(TunnelStats())
    /** 2.99.29: الطريق للخادم وقع والجلسة الدائمة (keeper) ماسكة الاتصالات لحد ما يرجع */
    val held = MutableStateFlow(false)
    /** 2.99.54 «ثبّت»: محاولات الطريقة المثبّتة */
    val pinTry = MutableStateFlow(PinTry())
    /** 2.99.54: الطريقة اللي متصلين بيها **بإعدادها المحفوظ** (فاضي = مش متصل، أو «أسرع طريق» على الواي فاي) */
    val runningId = MutableStateFlow("")
    /** 2.99.60: مفتاح الطريق المتصل فعلاً ([com.redteam.snitunnel.net.MyWays.key]) — حتى لو مستكشف المسارات غيّر اسم التمويه. فاضي = مش متصل */
    val runningKey = MutableStateFlow("")

    fun updateStats(f: (TunnelStats) -> TunnelStats) = stats.update(f)
}
