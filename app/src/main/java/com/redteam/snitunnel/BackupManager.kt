package com.redteam.snitunnel

import android.content.Context
import android.util.Base64
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ServerCredentials
import com.redteam.snitunnel.profile.ServerProfile
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * نسخة احتياطية كاملة في ملف واحد: طرق الاتصال + بيانات السيرفرات + الإعدادات + ذاكرة الشبكات.
 * التشفير اختياري (AES-256-GCM بمفتاح من الباسوورد عن طريق PBKDF2).
 * الاستيراد بيدمج: نفس الـ id بيتحدّث، والجديد بيتضاف — مفيش حاجة بتتمسح.
 */
object BackupManager {
    const val FORMAT = "snitunnel-backup"
    private const val VERSION = 1
    private const val ITER = 150_000

    /** ملفات الإعدادات اللي بتدخل في النسخة */
    private val PREFS = listOf(
        "settings", "network_memory", "address_book", "resolvers", "autogen", "data_plan",
        "server_panel", "lab", "hunter_mem", "evolve_memory", "workshop",
        // 2.74: ربط «خادمي» و«الطرق المجرَّبة»
        "my_server", "tried_methods", com.redteam.snitunnel.net.MyWays.PREF
    )
    private const val META = "backup_meta"

    class ImportResult(val ok: Boolean, val message: String, val needsPassword: Boolean = false)

    fun looksLike(text: String): Boolean = text.trimStart().startsWith("{") && text.contains("\"$FORMAT\"")

    fun isEncrypted(text: String): Boolean =
        runCatching { JSONObject(text.trim()).has("enc") }.getOrDefault(false)

    fun lastBackupAt(ctx: Context): Long =
        ctx.getSharedPreferences(META, Context.MODE_PRIVATE).getLong("last", 0L)

    fun markBackedUp(ctx: Context) {
        ctx.getSharedPreferences(META, Context.MODE_PRIVATE).edit().putLong("last", System.currentTimeMillis()).apply()
    }

    fun fileName(): String =
        "snitunnel-backup-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".json"

    // ---------- تصدير ----------

    fun export(ctx: Context, password: String?): String {
        val body = JSONObject().apply {
            put("format", FORMAT); put("version", VERSION)
            put("created", System.currentTimeMillis())
            put("appVersion", BuildConfig.VERSION_NAME)
            put("profiles", JSONArray().also { a -> ProfileRepository(ctx).loadAll().forEach { a.put(it.toJson()) } })
            put("credentials", JSONArray().also { a -> CredentialsRepository(ctx).loadAll().forEach { a.put(it.toJson()) } })
            put("activeId", ProfileStore.get(ctx).activeId.value ?: "")
            put("prefs", JSONObject().also { o -> PREFS.forEach { name -> o.put(name, dumpPrefs(ctx, name)) } })
        }
        if (password.isNullOrEmpty()) return body.toString(2)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val (kdf, key) = deriveKey(password, salt, null)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val data = c.doFinal(body.toString().toByteArray(Charsets.UTF_8))
        return JSONObject().apply {
            put("format", FORMAT); put("version", VERSION)
            put("enc", "AES-256-GCM"); put("kdf", kdf); put("iter", ITER)
            put("salt", b64(salt)); put("iv", b64(iv)); put("data", b64(data))
        }.toString(2)
    }

    // ---------- استيراد ----------

    fun import(ctx: Context, text: String, password: String?): ImportResult {
        val outer = try { JSONObject(text.trim()) } catch (_: Exception) {
            return ImportResult(false, "الملف ليس نسخة احتياطية صالحة.")
        }
        if (outer.optString("format") != FORMAT) return ImportResult(false, "الملف ليس نسخة احتياطية من SNI Tunnel.")
        val body = if (outer.has("enc")) {
            if (password.isNullOrEmpty()) return ImportResult(false, "النسخة مشفّرة — أدخل كلمة المرور.", needsPassword = true)
            try {
                val salt = unb64(outer.getString("salt"))
                val (_, key) = deriveKey(password, salt, outer.optString("kdf"), outer.optInt("iter", ITER))
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, unb64(outer.getString("iv"))))
                JSONObject(String(c.doFinal(unb64(outer.getString("data"))), Charsets.UTF_8))
            } catch (_: Exception) {
                return ImportResult(false, "كلمة المرور غير صحيحة أو الملف تالف.", needsPassword = true)
            }
        } else outer

        val store = ProfileStore.get(ctx)
        val creds = CredentialsRepository(ctx)
        var nP = 0; var nC = 0; var nS = 0
        body.optJSONArray("credentials")?.let { a ->
            for (i in 0 until a.length()) runCatching { creds.upsert(ServerCredentials.fromJson(a.getJSONObject(i))); nC++ }
        }
        body.optJSONArray("profiles")?.let { a ->
            for (i in 0 until a.length()) runCatching { store.upsert(ServerProfile.fromJson(a.getJSONObject(i))); nP++ }
        }
        body.optJSONObject("prefs")?.let { o ->
            o.keys().forEach { name -> if (name in PREFS) runCatching { restorePrefs(ctx, name, o.getJSONObject(name)); nS++ } }
        }
        body.optString("activeId").takeIf { it.isNotBlank() && store.get(it) != null }?.let { id ->
            if (store.activeId.value == null || store.get(store.activeId.value!!) == null) store.setActive(id)
        }
        AppLog.i("Backup", "استيراد نسخة احتياطية: $nP طريقة، $nC خادم، $nS ملف إعدادات")
        return ImportResult(true, "تم الاستيراد: $nP طريقة اتصال، و$nC خادم، والإعدادات.")
    }

    // ---------- أدوات ----------

    private fun deriveKey(password: String, salt: ByteArray, kdf: String?, iter: Int = ITER): Pair<String, SecretKeySpec> {
        val algos = if (kdf.isNullOrBlank()) listOf("PBKDF2WithHmacSHA256", "PBKDF2WithHmacSHA1") else listOf(kdf)
        var last: Exception? = null
        for (a in algos) {
            try {
                val f = SecretKeyFactory.getInstance(a)
                val bytes = f.generateSecret(PBEKeySpec(password.toCharArray(), salt, iter, 256)).encoded
                return a to SecretKeySpec(bytes, "AES")
            } catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("no kdf")
    }

    private fun dumpPrefs(ctx: Context, name: String): JSONObject {
        val o = JSONObject()
        ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
            val e = when (v) {
                is String -> JSONObject().put("t", "s").put("v", v)
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                else -> null
            }
            if (e != null) o.put(k, e)
        }
        return o
    }

    private fun restorePrefs(ctx: Context, name: String, o: JSONObject) {
        val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        o.keys().forEach { k ->
            val e = o.optJSONObject(k) ?: return@forEach
            when (e.optString("t")) {
                "s" -> ed.putString(k, e.optString("v"))
                "b" -> ed.putBoolean(k, e.optBoolean("v"))
                "i" -> ed.putInt(k, e.optInt("v"))
                "l" -> ed.putLong(k, e.optLong("v"))
                "f" -> ed.putFloat(k, e.optDouble("v").toFloat())
                "ss" -> e.optJSONArray("v")?.let { a -> ed.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
            }
        }
        ed.apply()
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
}
