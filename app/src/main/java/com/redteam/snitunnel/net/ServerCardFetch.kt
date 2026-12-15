package com.redteam.snitunnel.net

import android.content.Context
import android.util.Base64
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ServerCard
import com.redteam.snitunnel.profile.ServerCredentials
import com.redteam.snitunnel.profile.withCard

/**
 * «جلب بطاقة السيرفر» من لوحة السيرفر:
 * بيرفع make-card.sh (متضمّن في التطبيق وقت البناء من server/make-card.sh) على السيرفر،
 * يشغّله كـ root، ياخد رابط snitunnel-card:// من الناتج، ويحفظه زي «Import from Clipboard» بالظبط.
 * كده مفيش داعي لـ Termux ولا لنسخ ولصق.
 */
object ServerCardFetch {
    class Result(val ok: Boolean, val message: String)

    private val LINK = Regex("snitunnel-card://[A-Za-z0-9_=-]+")
    private const val TMP = "/tmp/snitunnel-make-card.sh"

    fun fetch(ctx: Context, sh: ServerShell): Result {
        val script = ctx.assets.open("make-card.sh").use { it.readBytes() }
        val b64 = Base64.encodeToString(script, Base64.NO_WRAP)
        val r = sh.execRoot("printf %s '$b64' | base64 -d > $TMP && bash $TMP; c=\$?; rm -f $TMP; exit \$c", 120)

        val link = LINK.find(r.out)?.value
            ?: return Result(false, ServerFail.record(ctx, "Server Card", "make-card.sh", explain(r)))
        val card = ServerCard.parseLink(link)
            ?: return Result(false, ServerFail.record(ctx, "Server Card", "قراءة البطاقة",
                "الرابط اللي طلع من السيرفر ناقص أو بايظ. شغّل make-card.sh يدوياً وتحقّق من الناتج."))

        val repo = CredentialsRepository(ctx)
        val all = repo.loadAll()
        val base = all.firstOrNull { it.domain.equals(card.domain, true) } ?: all.firstOrNull()
            ?: ServerCredentials(name = card.name, domain = card.domain)
        repo.upsert(base.withCard(card))
        return Result(true, "تم حفظ بطاقة السيرفر (${card.domain}): ${card.features().joinToString(" · ")}. افتح المختبر ← Auto Setup لإنشاء السيرفرات.")
    }

    private fun explain(r: ServerShell.Exec): String {
        val out = r.out
        val o = out.lowercase()
        return when {
            "كـ root" in out || "a password is required" in o || "sudo:" in o ->
                "السكربت يحتاج صلاحيات root. اقطع الاتصال وادخل بحساب root."
            "محتاج python3" in out || "python3: not found" in o ->
                "python3 غير مثبّت على السيرفر. نفّذ: apt install -y python3 ثم أعد المحاولة."
            "base64: not found" in o ->
                "الأمر base64 غير موجود على السيرفر. نفّذ: apt install -y coreutils ثم أعد المحاولة."
            else -> "لم يُخرج السيرفر رابط بطاقة" + (ServerFail.exec(r, timeoutSec = 120)?.let { " — $it" } ?: "") +
                ". آخر الناتج:\n" + out.lines().filter { it.isNotBlank() }.takeLast(6).joinToString("\n").take(400)
        }
    }
}
