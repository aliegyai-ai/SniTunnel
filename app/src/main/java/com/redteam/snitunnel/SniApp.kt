package com.redteam.snitunnel

import android.app.Application
import android.content.res.Configuration

/** أول حاجة بتشتغل في التطبيق (قبل أي شاشة أو سيرفس) — عشان مسجّل الانهيارات يلقط أي خطأ من البداية */
class SniApp : Application() {
    override fun onCreate() {
        CrashCatcher.install(this)
        latinDigits()
        super.onCreate()
        AppLog.init(this)
        com.redteam.snitunnel.net.TlsTricks.load(this)
        com.redteam.snitunnel.net.SshLogin.init(this)   // 2.99.55: طرق SSH بمفتاح التطبيق
        com.redteam.snitunnel.net.HyQuic.load(this)
        com.redteam.snitunnel.net.CfIps.init(this)
        com.redteam.snitunnel.net.CfSaver.init(this)   // 2.99.11: وضع التوفير على طرق Cloudflare
        com.redteam.snitunnel.net.AdBlock.init(this)   // 2.99.18: حاجب الإعلانات جوه النفق
        runCatching { com.redteam.snitunnel.net.RealitySni.makePrimaryOnce(this) }   // 2.99.22: Reality الوضع الأساسي
        // 2.99.10: ذاكرة عناوين Cloudflare لكل شبكة   // 2.99.2: شكل اتصال QUIC بتاع Hysteria2 (تجربة)
        // 2.98.1: مكان المكوّنات من أول لحظة — أي أداة (القياس، الاختبار، مستكشف المسارات) تلاقيه حتى لو ماحدش فتح شاشة بتضبطه
        com.redteam.snitunnel.net.ServerTester.nativeLibDir = applicationInfo.nativeLibraryDir
        // 2.99.8: طريقة «XHTTP · HTTP/3» للي جلب طرق خادمه قبل النسخة دي (من غير جلب جديد)
        Thread({ runCatching { com.redteam.snitunnel.net.MyServer.addH3Variant(this) } }, "add-h3").apply { isDaemon = true; start() }
        // 2.99.91 (#171): تنضيف «طرقي» من الطرق اللي ما نجحتش أبداً — مرة في اليوم بالكتير
        Thread({ runCatching { com.redteam.snitunnel.net.WayPrune.maybe(this) }.onFailure { AppLog.w("WayPrune", "التنضيف", it) } }, "way-prune").apply { isDaemon = true; start() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // أندرويد بيرجّع اللغة الافتراضية مع أي تغيير في الإعدادات — نرجّع الأرقام الإنجليزي
        latinDigits()
    }

    private fun latinDigits() = forceLatinDigits()
}

/**
 * 2.88/2.89 (طلب علي): الأرقام إنجليزي في كل مكان. String.format وSimpleDateFormat من غير Locale صريح بياخدوا لغة
 * الجهاز، والعربي بيطلّع أرقام هندي (١٫٤). محاولة 2.88 (عربي بأرقام لاتينية -u-nu-latn) ماشتغلتش على موبايل علي —
 * فبقت Locale.US لتنسيق الأرقام والتواريخ (اللغة نفسها والكلام زي ما هم)، وبتتعاد في فتح الشاشة والخدمة لأن أندرويد
 * ممكن يرجّع الافتراضي.
 */
fun forceLatinDigits() {
    runCatching {
        val cat = java.util.Locale.Category.FORMAT
        if (java.util.Locale.getDefault(cat) != java.util.Locale.US) java.util.Locale.setDefault(cat, java.util.Locale.US)
    }
}
