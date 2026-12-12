package com.redteam.snitunnel.net

import android.content.Context
import org.json.JSONObject

/**
 * ذاكرة الهنتر لكل شبكة: كل شبكة صغيرة (/24) اتجرّبت — كام مرة ردّت، كام مرة لأ،
 * وكام مرة وصلت لسيرفرك فعلاً. المرة الجاية بنبدأ بالناجحة وجيرانها،
 * ونتجاهل المقفولة لفترة.
 */
class HunterMemory(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("hunter_mem", Context.MODE_PRIVATE)

    data class Sub(val ok: Int = 0, val fail: Int = 0, val real: Int = 0, val at: Long = 0)

    fun load(net: String): Map<String, Sub> = runCatching {
        val o = JSONObject(sp.getString(net, "{}") ?: "{}")
        o.keys().asSequence().associateWith { k ->
            val a = o.getJSONArray(k); Sub(a.optInt(0), a.optInt(1), a.optInt(2), a.optLong(3))
        }
    }.getOrDefault(emptyMap())

    /** [results] = (العنوان، رد المصافحة؟)، [real] = عناوين وصلت لسيرفرك */
    @Synchronized
    fun update(net: String, results: List<Pair<String, Boolean>>, real: Collection<String> = emptyList()) {
        val m = load(net).toMutableMap(); val now = System.currentTimeMillis()
        results.forEach { (ip, ok) ->
            val k = HuntPlanner.key24(ip); val s = m[k] ?: Sub()
            m[k] = if (ok) s.copy(ok = s.ok + 1, at = now) else s.copy(fail = s.fail + 1, at = now)
        }
        real.forEach { ip -> val k = HuntPlanner.key24(ip); val s = m[k] ?: Sub(); m[k] = s.copy(real = s.real + 1, at = now) }
        // حد أقصى: نحتفظ بأهم 600 شبكة (الناجح الأول وبعده الأحدث)
        val kept = m.entries.sortedWith(compareByDescending<Map.Entry<String, Sub>> { it.value.real }
            .thenByDescending { it.value.ok }.thenByDescending { it.value.at }).take(600)
        val o = JSONObject()
        kept.forEach { (k, s) -> o.put(k, org.json.JSONArray().put(s.ok).put(s.fail).put(s.real).put(s.at)) }
        sp.edit().putString(net, o.toString()).apply()
    }

    /** شبكات اتقفلت (فشلت مرتين ومنجحتش أبداً) في آخر 3 أيام — نتجاهلها */
    fun dead(net: String, now: Long = System.currentTimeMillis()): Set<String> =
        load(net).filter { (_, s) -> s.ok == 0 && s.fail >= 2 && now - s.at < 3 * 24 * 3600_000L }.keys

    /** شبكات نجحت — اللي وصل لسيرفرك الأول */
    fun good(net: String): List<String> =
        load(net).filter { it.value.ok > 0 || it.value.real > 0 }.entries
            .sortedWith(compareByDescending<Map.Entry<String, Sub>> { it.value.real }.thenByDescending { it.value.ok })
            .map { it.key }

    fun clear(net: String) = sp.edit().remove(net).apply()
}
