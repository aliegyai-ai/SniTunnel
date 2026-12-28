package com.redteam.snitunnel.net

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.AwgConf
import com.redteam.snitunnel.profile.ServerProfile

/**
 * بيجيب إعداد AmneziaWG من السيرفر مباشرة: بيدخل SSH من نفس طريق سيرفر SSH محفوظ
 * (عبر Cloudflare — فيشتغل حتى لو IP السيرفر محجوب) ويقرا /root/awg-client.conf اللي awg-setup.sh عمله.
 * من غير Termux ومن غير scp.
 */
object AwgFetch {
    private const val TAG = "AwgFetch"
    const val CLIENT_PATH = "/root/awg-client.conf"
    internal const val PREFS = "server_panel"   // نفس بيانات الدخول بتاعة لوحة الخادم

    class Result(val profile: ServerProfile?, val serviceActive: Boolean?, val message: String)

    /** بيانات الدخول المحفوظة من لوحة السيرفر (لو موجودة) */
    fun savedLogin(ctx: Context, sshId: String): Pair<String, String> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return (prefs.getString("user_$sshId", null) ?: "root") to (prefs.getString("pass_$sshId", null) ?: "")
    }

    /** بيشتغل على thread خلفي (بيعمل اتصال شبكة) */
    fun fetch(ctx: Context, ssh: ServerProfile, user: String, pass: String): Result {
        val book = AddressBook
        val best = book.hosts(ctx, 1).firstOrNull() ?: "www.speedtest.net"
        val resolved = ssh.copy(
            plProxy = if (book.isAuto(ssh.plProxy)) "$best:${ssh.plProxy.substringAfter(':', "").toIntOrNull() ?: 80}" else ssh.plProxy,
            plHost = if (book.isAuto(ssh.plHost)) best else ssh.plHost)
        val key = PanelKey.get(ctx)
        // 2.99.37: من جوه النفق لو الطريق المحفوظ فشل
        val sh = try { ServerShell.openSmart(ctx, resolved, user.trim(), pass, key, TAG) } catch (e: Exception) {
            return Result(null, null, ServerFail.record(ctx, TAG, "الدخول للخادم", ServerShell.explain(e, user.trim(), key != null)))
        }
        return try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("user_${ssh.id}", user.trim()).putString("pass_${ssh.id}", pass).apply()
            if (sh.restricted) return Result(null, null, ServerFail.record(ctx, TAG, "جلب إعداد AmneziaWG", "الحساب لا يملك صلاحية تنفيذ الأوامر — استخدم root"))
            val state = sh.execRoot("systemctl is-active awg-quick@awg0 2>/dev/null").out.trim()
            val active = state == "active"
            val cat = sh.execRoot("cat $CLIENT_PATH 2>/dev/null")
            if (cat.code != 0 || !AwgConf.looksLike(cat.out)) {
                return Result(null, active, ServerFail.record(ctx, TAG, "جلب إعداد AmneziaWG",
                    when {
                        cat.code == 0 -> "الملف $CLIENT_PATH موجود لكنه ليس إعداد AmneziaWG صالحاً — أعد تشغيل awg-setup.sh على الخادم"
                        cat.out.isNotBlank() && "no such file" !in cat.out.lowercase() -> ServerFail.exec(cat) ?: "تعذّرت قراءة $CLIENT_PATH"
                        else -> "لم يُعثر على $CLIENT_PATH على الخادم — شغّل awg-setup.sh على الخادم مرة واحدة ثم أعد المحاولة"
                    }))
            }
            val p = AwgConf.parse(cat.out)
            AppLog.i(TAG, "جُلب إعداد AmneziaWG من الخادم (${p.awgEndpoint}) — الخدمة: $state")
            Result(p, active,
                if (active) "تم جلب الإعداد — خدمة AmneziaWG تعمل على الخادم ✓"
                else "تم جلب الإعداد، لكن خدمة AmneziaWG متوقفة على الخادم ($state) — شغّلها من لوحة الخادم (awg-quick@awg0)")
        } catch (e: IllegalArgumentException) {
            Result(null, null, ServerFail.record(ctx, TAG, "قراءة إعداد AmneziaWG", e.message ?: "ملف الإعداد على الخادم غير مكتمل"))
        } catch (e: Exception) {
            Result(null, null, ServerFail.record(ctx, TAG, "الدخول للخادم", ServerShell.explain(e, user.trim(), key != null)))
        } finally {
            runCatching { sh.close() }
        }
    }
}
