package com.redteam.snitunnel.profile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * تخزين بروفايلات السيرفرات في ملف JSON واحد (filesDir/profiles.json).
 * ملحوظة أمان: الباسورد بيتخزن هنا نص عادي حالياً — نفس وضع الإصدارات
 * القديمة (SharedPreferences). التشفير جاي في مرحلة المميزات الاحترافية.
 */
class ProfileRepository(context: Context) {
    private val file = File(context.applicationContext.filesDir, "profiles.json")

    fun loadAll(): List<ServerProfile> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { ServerProfile.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) { emptyList() }
    }

    fun saveAll(profiles: List<ServerProfile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }

    fun upsert(profile: ServerProfile) {
        val all = loadAll().toMutableList()
        val idx = all.indexOfFirst { it.id == profile.id }
        if (idx >= 0) all[idx] = profile else all.add(profile)
        saveAll(all)
    }

    fun delete(id: String) {
        saveAll(loadAll().filterNot { it.id == id })
    }

    fun getActiveId(context: Context): String? =
        context.getSharedPreferences("tunnel", Context.MODE_PRIVATE).getString("active_profile_id", null)

    /** 2.99.54 «ثبّت»: null = تلقائي */
    fun getPinnedId(context: Context): String? =
        context.getSharedPreferences("tunnel", Context.MODE_PRIVATE).getString("pinned_profile_id", null)

    fun setPinnedId(context: Context, id: String?) {
        context.getSharedPreferences("tunnel", Context.MODE_PRIVATE).edit().putString("pinned_profile_id", id).apply()
    }

    fun setActiveId(context: Context, id: String) {
        context.getSharedPreferences("tunnel", Context.MODE_PRIVATE).edit().putString("active_profile_id", id).apply()
    }
}
