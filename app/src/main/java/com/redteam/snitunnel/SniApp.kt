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
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // أندرويد بيرجّع اللغة الافتراضية مع أي تغيير في الإعدادات — نرجّع الأرقام الإنجليزي
        latinDigits()
    }

    /**
     * 2.88 (طلب علي): الأرقام إنجليزي في كل مكان. String.format و SimpleDateFormat من غير Locale صريح
     * بياخدوا لغة الجهاز، والعربي بيطلّع أرقام هندي (١٢ و١٥:٠٠ في مفكرة الشبكة). بنسيب اللغة زي ما هي
     * ونخلّي نظام الأرقام لاتيني (-u-nu-latn).
     */
    private fun latinDigits() {
        runCatching {
            val cat = java.util.Locale.Category.FORMAT
            val cur = java.util.Locale.getDefault(cat)
            if (cur.getUnicodeLocaleType("nu") != "latn")
                java.util.Locale.setDefault(cat, java.util.Locale.Builder().setLocale(cur).setUnicodeLocaleKeyword("nu", "latn").build())
        }
    }
}
