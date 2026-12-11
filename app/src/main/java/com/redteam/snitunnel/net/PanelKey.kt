package com.redteam.snitunnel.net

import android.content.Context
import android.util.Base64
import net.i2p.crypto.eddsa.EdDSAPrivateKey
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import net.schmizz.sshj.common.Buffer
import java.security.KeyPair
import java.security.SecureRandom

/**
 * مفتاح SSH خاص بلوحة السيرفر (Ed25519) — بيتعمل مرة واحدة ويتحفظ جوه التطبيق.
 * السيرفر بيمنع دخول root بالباسورد (PermitRootLogin without-password)، فاللوحة بتدخل بالمفتاح ده.
 *
 * سطر authorized_keys مقيّد بـ from="127.0.0.1,::1": اللوحة بتوصل للسيرفر من جوه النفق
 * (Cloudflare → ws80 → 127.0.0.1:22)، فالمفتاح مايشتغلش لو حد حاول يستخدمه مباشرة من النت.
 */
object PanelKey {
    private const val PREF = "server_panel"
    private const val KEY_SEED = "panel_key_seed"
    const val COMMENT = "snitunnel-panel"
    private val SPEC = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)

    fun fromSeed(seed: ByteArray): KeyPair {
        val privSpec = EdDSAPrivateKeySpec(seed, SPEC)
        return KeyPair(EdDSAPublicKey(EdDSAPublicKeySpec(privSpec.a, SPEC)), EdDSAPrivateKey(privSpec))
    }

    fun get(ctx: Context): KeyPair? {
        val s = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_SEED, null) ?: return null
        return runCatching { fromSeed(Base64.decode(s, Base64.NO_WRAP)) }.getOrNull()
    }

    fun getOrCreate(ctx: Context): KeyPair = get(ctx) ?: run {
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_SEED, Base64.encodeToString(seed, Base64.NO_WRAP)).apply()
        fromSeed(seed)
    }

    /** المفتاح العام بصيغة OpenSSH من غير تعليق: "ssh-ed25519 AAAA…" */
    fun publicBlob(kp: KeyPair): String {
        val bytes = Buffer.PlainBuffer().putPublicKey(kp.public).compactData
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }

    fun authorizedLine(kp: KeyPair): String =
        "from=\"127.0.0.1,::1\",no-port-forwarding,no-agent-forwarding,no-X11-forwarding ssh-ed25519 ${publicBlob(kp)} $COMMENT"

    /** أمر واحد يتلصق في Termux على السيرفر (كـ root) — بيضيف المفتاح مرة واحدة بس */
    fun setupCommand(kp: KeyPair): String {
        val blob = publicBlob(kp)
        val line = authorizedLine(kp)
        return "mkdir -p /root/.ssh && chmod 700 /root/.ssh && touch /root/.ssh/authorized_keys && " +
            "chmod 600 /root/.ssh/authorized_keys && " +
            "(grep -qF '$blob' /root/.ssh/authorized_keys || echo '$line' >> /root/.ssh/authorized_keys) && " +
            "echo 'OK - panel key added'"
    }
}
