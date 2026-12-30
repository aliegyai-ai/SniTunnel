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

    /**
     * 2.99.34 «خارج التمويه»: تطبيقات بره النفق لكل نوع شبكة ("cell" / "wifi").
     * بتشتغل مع «كل التطبيقات» و«تجاوز المحددة» (مش مع «المحددة فقط»)، وبتتطبّق من الاتصال الجاي.
     */
    fun bypassApps(type: String): Set<String> = sp.getStringSet("bypass_$type", emptySet())?.toSet() ?: emptySet()
    fun setBypassApps(type: String, v: Set<String>) = sp.edit().putStringSet("bypass_$type", v).apply()

    /** وضع Lite: off | always. (2.96: «dnstt» — تلقائي مع DNSTT — بقى off لأن DNSTT اتشال) */
    var liteMode: String
        get() = (sp.getString("lite_mode", "off") ?: "off").let { if (it == "dnstt") "off" else it }
        set(v) = sp.edit().putString("lite_mode", v).apply()

    /** اتصال تلقائي بالسيرفر النشط بعد تشغيل الموبايل */
    var connectOnBoot: Boolean
        get() = sp.getBoolean("connect_on_boot", false)
        set(v) = sp.edit().putBoolean("connect_on_boot", v).apply()

    /** كان متصل آخر مرة؟ (عشان نرجع نتصل بعد تحديث التطبيق) */
    var wasConnected: Boolean
        get() = sp.getBoolean("was_connected", false)
        set(v) = sp.edit().putBoolean("was_connected", v).apply()

    /** لو السيرفر المختار فشل، جرّب أنجح سيرفرين على الشبكة الحالية */
    var autoFallback: Boolean
        get() = sp.getBoolean("auto_fallback", true)
        set(v) = sp.edit().putBoolean("auto_fallback", v).apply()

    /** لو الاتصال فشل أو وقع ومارجعش: مستكشف المسارات يدوّر على تركيبة شغالة لوحده */
    var autoHunt: Boolean
        // 2.99.39 (قرار علي): مستكشف المسارات مايشتغلش غير لما علي يشغّله — مقفول افتراضياً، واتقفل مرة واحدة عند الترقية
        get() {
            if (!sp.getBoolean("hunt_manual_2_99_39", false))
                sp.edit().putBoolean("auto_hunt", false).putBoolean("hunt_manual_2_99_39", true).apply()
            return sp.getBoolean("auto_hunt", false)
        }
        set(v) = sp.edit().putBoolean("auto_hunt", v).apply()

    /**
     * 2.99.31: «عقل مستكشف المسارات» (HunterBrain — problems.md #80) يرتّب التركيبات ويوقف الجولة اللي مالهاش أمل. مقفول = الترتيب القديم
     * (HuntOdds) والعقل بيفضل يتعلّم في الخلفية.
     */
    var hunterBrain: Boolean
        get() = sp.getBoolean("hunter_brain", true)
        set(v) = sp.edit().putBoolean("hunter_brain", v).apply()

    /** 2.99.20: منع نوم الهاتف أثناء الاتصال (Wake Lock) — مقفول افتراضياً لأنه بيصرف بطارية */
    var keepAwake: Boolean
        get() = sp.getBoolean("keep_awake", false)
        set(v) = sp.edit().putBoolean("keep_awake", v).apply()

    /** 2.99.25: «الجلسة الدائمة» (keeper — problems.md #77) — مقفولة افتراضياً لحد ما تتجرّب على موبايل علي */
    var keeperOn: Boolean
        get() = sp.getBoolean("keeper_on", false)
        set(v) = sp.edit().putBoolean("keeper_on", v).apply()

    /** 2.99.58: «التنزيل المتوازي» — اتصال واحد متقسّم على أسرع 4 طرق (problems.md #118). مقفول افتراضياً */
    var parallelOn: Boolean
        get() = sp.getBoolean("parallel_on", false)
        set(v) = sp.edit().putBoolean("parallel_on", v).apply()

    /** 2.99.68 «السرب»: التنزيل المتوازي على لحد 24 عنوان بدل 4 (problems.md #132). مقفول افتراضياً، ومحتاج [parallelOn] */
    var swarmOn: Boolean
        get() = sp.getBoolean("swarm_on", false)
        set(v) = sp.edit().putBoolean("swarm_on", v).apply()

    /** 2.99.94 «جلستان معاً» (problems.md #174): جنب بعض أو واحدة جوه التانية. مقفولة افتراضياً */
    var dualMode: com.redteam.snitunnel.net.DualMode
        get() = com.redteam.snitunnel.net.DualMode.of(sp.getString("dual_mode", null))
        set(v) = sp.edit().putString("dual_mode", v.name).apply()
    var dualOne: String
        get() = sp.getString("dual_one", "").orEmpty()
        set(v) = sp.edit().putString("dual_one", v).apply()
    var dualTwo: String
        get() = sp.getString("dual_two", "").orEmpty()
        set(v) = sp.edit().putString("dual_two", v).apply()
    /** 2.99.95: نسخ الطرق المعمولة لجلسة بعينها — تعديلها مابيلمسش الأصل */
    var dualOwn: Set<String>
        get() = sp.getStringSet("dual_own", emptySet()).orEmpty().toSet()
        set(v) = sp.edit().putStringSet("dual_own", v).apply()
    /** «منع الرجوع إلى الجلسة 1» — جنب بعض بس */
    var dualStrict: Boolean
        get() = sp.getBoolean("dual_strict", false)
        set(v) = sp.edit().putBoolean("dual_strict", v).apply()

    /** 2.99.58: «بيانات الجوال تساعد الواي فاي». مقفولة افتراضياً، وبحد يومي [cellHelpMb] */
    var cellHelpOn: Boolean
        get() = sp.getBoolean("cell_help_on", false)
        set(v) = sp.edit().putBoolean("cell_help_on", v).apply()
    var cellHelpMb: Int
        get() = sp.getInt("cell_help_mb", 300)
        set(v) = sp.edit().putInt("cell_help_mb", v).apply()

    /** Xray: فتح الاتصالات على 3 عناوين Cloudflare بدل واحد (تجريبي) */
    var multiAddress: Boolean
        get() = sp.getBoolean("multi_address", false)
        set(v) = sp.edit().putBoolean("multi_address", v).apply()

    var confirmDelete: Boolean
        get() = sp.getBoolean("confirm_delete", true)
        set(v) = sp.edit().putBoolean("confirm_delete", v).apply()

    /** العناوين التي نجحت في آخر فحص — تظهر في قوائم Address/Proxy */
    // بقت بتقرا وتكتب في دفتر العناوين — مرتّبة لأحسن عناوين الشبكة الحالية
    private val appCtx = context.applicationContext
    var workingAddresses: List<String>
        get() = com.redteam.snitunnel.net.AddressBook.hosts(appCtx, 40)
        set(v) { com.redteam.snitunnel.net.AddressBook.add(appCtx, v, "scan") }

    /**
     * عناوين نجحت في فحص على الشبكة الحالية. [real]=true لو الفحص وصل لسيرفرك فعلاً (رد 101/SSH)؛
     * false لو كان مصافحة TLS بس — ساعتها بتتسجّل أصفر لحد ما الفحص الحقيقي يأكّد.
     */
    fun addWorking(list: List<String>, real: Boolean = true) {
        if (list.isEmpty()) return
        com.redteam.snitunnel.net.AddressBook.add(appCtx, list, "scan")
        list.forEach {
            if (real) com.redteam.snitunnel.net.AddressBook.record(appCtx, it, true, why = "نجح في Scanner")
            else com.redteam.snitunnel.net.AddressBook.recordCf(appCtx, it, "مصافحة TLS فقط — لم يُتأكَّد بعد أنه يصل إلى خادمك")
        }
    }

    /** مكتبة Payload: الاسم ← النص (المحفوظة من المستخدم) */
    var savedPayloads: Map<String, String>
        get() = try {
            val o = org.json.JSONObject(sp.getString("payloads", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.getString(it) }
        } catch (_: Exception) { emptyMap() }
        set(v) = sp.edit().putString("payloads", org.json.JSONObject(v).toString()).apply()

    companion object {
        val BUILTIN_PAYLOADS = linkedMapOf(
            "WebSocket" to "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]",
            "Speedtest" to "GET /cdn-cgi/trace HTTP/1.1[crlf]Host: Www.speedtest.net[crlf]Connection: Keep-Alive[crlf][crlf]GET-RAY / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]"
        )
    }
}
