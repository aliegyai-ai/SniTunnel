package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.TunnelConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.OpenFailException
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import java.io.IOException
import java.security.KeyPair

/**
 * 2.99.55 (problems.md #111): دخول طرق SSH (النفق) بـ **مفتاح التطبيق** — نفس المفتاح اللي «خادمي» بيدخل بيه اللوحة.
 *
 * خادم علي مقفول قدام كلمات المرور (مقصود، #27)، وطرق SSH كانت بتجرّب كلمة المرور بس، فكانت بتترفض على أي شبكة
 * وبأي اسم («Exhausted available authentication methods»). المفتاح بيتجرّب على الخادم المربوط بس، وكلمة المرور احتياطي.
 */
object SshLogin {
    private const val TAG = "SshLogin"

    /** الخادم المربوط: حساب الدخول، والمفتاح، وعنوانه وبصمته (عشان المفتاح مايتعرضش على خادم تاني) */
    class Mine(val user: String, val key: KeyPair, val ip: String, val hostKey: String)

    /** المفتاح اترفض وحساب النفق غير حساب المفتاح ← SSH مابيسمحش بتغيير الحساب في نفس الجلسة، فلازم جلسة جديدة بكلمة المرور */
    class KeyRefused : IOException("App key refused")

    @Volatile private var app: Context? = null
    @Volatile private var loaded = false

    /** بيتقري أول مرة طريقة SSH تتصل (مش وقت فتح التطبيق — حساب المفتاح مش ببلاش) */
    @Volatile var mine: Mine? = null
        get() { if (!loaded) app?.let { read(it) }; return field }
        set(v) { field = v; loaded = true }

    fun init(ctx: Context) { app = ctx.applicationContext }

    /** بعد أي ربط أو إلغاء ربط أو استعادة نسخة احتياطية */
    fun reset() { loaded = false }

    private fun read(ctx: Context) {
        val p = ctx.getSharedPreferences(MyServer.PREF, Context.MODE_PRIVATE)
        val key = if (p.getBoolean("paired", false)) PanelKey.get(ctx) else null
        mine = key?.let {
            Mine(p.getString("user", "root").orEmpty().ifBlank { "root" }, it,
                p.getString("ip", "").orEmpty().trim(), p.getString("host_key", "").orEmpty().trim())
        }
    }

    /** المفتاح لو الإعداد ده رايح للخادم المربوط (بالبصمة أو بالعنوان)، وإلا null */
    fun keyFor(cfg: TunnelConfig, m: Mine? = mine): Mine? = m?.takeIf {
        (it.hostKey.isNotBlank() && it.hostKey == cfg.hostKeyFingerprint) ||
            (it.ip.isNotBlank() && (it.ip == cfg.serverIp.trim() || it.ip == cfg.plHost.trim()))
    }

    /** بعد [SSHClient.connect] (يعني بصمة الخادم اتأكدت) */
    fun auth(client: SSHClient, cfg: TunnelConfig, useKey: Boolean) {
        val m = if (useKey) keyFor(cfg) else null
        if (m != null) {
            val ok = try { client.authPublickey(m.user, KeyPairWrapper(m.key)); true } catch (e: UserAuthException) { false }
            if (ok) { AppLog.i(TAG, "دخول SSH بمفتاح التطبيق ✓"); checkForwarding(client); return }
            AppLog.w(TAG, "رفض الخادم مفتاح التطبيق — تُجرَّب كلمة المرور")
            if (m.user != cfg.username && cfg.password.isNotBlank()) throw KeyRefused()
        }
        if (cfg.password.isBlank()) throw UserAuthException("Exhausted available authentication methods")
        client.authPassword(cfg.username, cfg.password)
    }

    /** [block] بالمفتاح، ولو اترفض والحساب مختلف ← مرة تانية بجلسة جديدة بكلمة المرور */
    fun <T> withFallback(block: (useKey: Boolean) -> T): T = try { block(true) } catch (e: Exception) {
        if (generateSequence<Throwable>(e) { it.cause }.take(5).none { it is KeyRefused }) throw e
        block(false)
    }

    /**
     * المفتاح ممكن يكون متسجّل على الخادم بسطر اللوحة القديم (no-port-forwarding، [PanelKey.authorizedLine]):
     * الدخول ينجح ومفيش أي موقع يفتح. نكتشفها هنا ونقولها بدل «متصل» من غير نت.
     */
    private fun checkForwarding(client: SSHClient) {
        try { client.newDirectConnection("127.0.0.1", 22).close() }
        catch (e: OpenFailException) {
            if (e.reason == OpenFailException.Reason.ADMINISTRATIVELY_PROHIBITED)
                throw IOException("قبل الخادم مفتاح التطبيق، لكنه يمنع تمرير الاتصالات به (port forwarding)", e)
        }
    }
}
