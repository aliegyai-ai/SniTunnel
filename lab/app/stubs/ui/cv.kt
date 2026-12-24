package androidx.core.view
class Ctl { var isAppearanceLightNavigationBars = false; var isAppearanceLightStatusBars = false }
object WindowCompat { fun getInsetsController(w: android.view.Window, v: android.view.View) = Ctl() }
