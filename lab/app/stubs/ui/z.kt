package com.journeyapps.barcodescanner
class ScanIntentResult { val contents: String? = null }
class ScanContract : androidx.activity.result.contract.ActivityResultContract<ScanOptions, ScanIntentResult>()
class ScanOptions { fun setDesiredBarcodeFormats(vararg s: String) = this; fun setPrompt(s: String) = this; fun setBeepEnabled(b: Boolean) = this; fun setOrientationLocked(b: Boolean) = this; companion object { const val QR_CODE = "QR" } }
