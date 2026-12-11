package com.redteam.snitunnel.quick

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import com.redteam.snitunnel.MainActivity

/** نشاط بدون واجهة للاختصار: يطلب صلاحية VPN لو لازم، وبعدين يتصل/يقطع ويقفل */
class ToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (VpnControl.isActive) { VpnControl.disconnect(this); finish(); return }
        val prep = VpnService.prepare(this)
        if (prep != null) startActivityForResult(prep, 1) else go()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) go() else finish()
    }

    private fun go() {
        if (!VpnControl.connect(this)) {
            Toast.makeText(this, "Add a server first | أضف سيرفرًا أولاً", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
