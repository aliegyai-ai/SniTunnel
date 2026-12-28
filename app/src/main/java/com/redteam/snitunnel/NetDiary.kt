package com.redteam.snitunnel

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * مفكرة الشبكة: لكل شبكة ولكل طريقة، عدد النجاح والفشل في كل ساعة من اليوم (0–23).
 * بتتسجّل مع كل محاولة اتصال (من NetworkMemory)، وبتتعرض في Tools ← مفكرة الشبكة
 * عشان يبان مثلاً إن طريقة بتشتغل الصبح وتتقفل بالليل.
 * (ترتيب مستكشف المسارات والسيرفرات بيستخدم أصلاً فترات اليوم الأربعة من NetworkMemory.bucket)
 */
object NetDiary {
    private const val PREF = "net_diary"

    data class Cell(val ok: Int, val fail: Int) {
        val total get() = ok + fail
        val rate get() = if (total == 0) -1.0 else ok.toDouble() / total
    }

    fun hourNow(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    @Synchronized
    private fun load(ctx: Context): JSONObject = try {
        JSONObject(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("d", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    @Synchronized
    private fun save(ctx: Context, o: JSONObject) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("d", o.toString()).apply()
    }

    @Synchronized
    fun record(ctx: Context, net: String, profileId: String, ok: Boolean) {
        if (profileId.isBlank() || net == "none" || net.contains('@')) return
        val root = load(ctx)
        val n = root.optJSONObject(net) ?: JSONObject().also { root.put(net, it) }
        val arr = n.optJSONArray(profileId) ?: JSONArray().also { a -> repeat(24) { a.put(JSONArray().put(0).put(0)) }; n.put(profileId, a) }
        val h = hourNow()
        val c = arr.optJSONArray(h) ?: JSONArray().put(0).put(0)
        if (ok) c.put(0, c.optInt(0) + 1) else c.put(1, c.optInt(1) + 1)
        arr.put(h, c)
        save(ctx, root)
    }

    /** الشبكات اللي ليها بيانات */
    fun nets(ctx: Context): List<String> = load(ctx).keys().asSequence().toList()

    /** profileId → 24 خانة */
    fun grid(ctx: Context, net: String): Map<String, List<Cell>> {
        val n = load(ctx).optJSONObject(net) ?: return emptyMap()
        return n.keys().asSequence().associateWith { id ->
            val a = n.optJSONArray(id)
            (0 until 24).map { h -> a?.optJSONArray(h)?.let { Cell(it.optInt(0), it.optInt(1)) } ?: Cell(0, 0) }
        }
    }

    fun clear(ctx: Context, net: String) {
        val root = load(ctx); root.remove(net); save(ctx, root)
    }
}
