package com.redteam.snitunnel

import android.app.Application

/** أول حاجة بتشتغل في التطبيق (قبل أي شاشة أو سيرفس) — عشان مسجّل الانهيارات يلقط أي خطأ من البداية */
class SniApp : Application() {
    override fun onCreate() {
        CrashCatcher.install(this)
        super.onCreate()
        AppLog.init(this)
        com.redteam.snitunnel.net.TlsTricks.load(this)
    }
}
