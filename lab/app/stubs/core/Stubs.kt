@file:Suppress("UNUSED_PARAMETER")
package com.redteam.snitunnel

/** بدائل اللي مش داخل معمل مستكشف المسارات: الواجهة والخدمة. أي نداء للخدمة هنا مالوش تأثير (المعمل بيجرّب مستكشف المسارات بس) */
class MainActivity : android.app.Activity() { companion object { const val EXTRA_OPEN = "open" } }
object R { object drawable { const val ic_tile = 1 } }
object BuildConfig { const val VERSION_NAME = "lab"; const val VERSION_CODE = 0; const val DEBUG = false }
