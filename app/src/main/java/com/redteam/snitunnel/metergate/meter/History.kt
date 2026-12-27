package com.redteam.snitunnel.metergate.meter

// Meter v2 — History store. interface للاختبار، SQLite impl للإنتاج.
// metergate exception — observation tool, Stage 0.3, removed at Stage 1b.

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.redteam.snitunnel.metergate.NetKind
import org.json.JSONArray
import org.json.JSONObject

/** العقد العام للتخزين. In-memory impl للـunit tests؛ SQLite impl للإنتاج. */
interface History {
    fun save(m: Measurement)
    fun update(m: Measurement)
    fun get(id: String): Measurement?
    fun list(filter: MeasurementFilter = MeasurementFilter()): List<Measurement>
    fun count(): Int
    fun lastAt(): String?
    fun clear()
    fun exportJson(): String
    /** يرجّع عدد الـrecords اللي اتضافت. existing (same id) بتُحدّث. */
    fun importJson(json: String): Int
}

// ======================================================================
// In-memory (للـtests و offline simulate)
// ======================================================================

class InMemoryHistory : History {
    private val store = LinkedHashMap<String, Measurement>()
    override fun save(m: Measurement) { store[m.id] = m }
    override fun update(m: Measurement) { store[m.id] = m }
    override fun get(id: String): Measurement? = store[id]
    override fun list(filter: MeasurementFilter): List<Measurement> =
        store.values.reversed().filter { match(it, filter) }.take(filter.limit)
    override fun count(): Int = store.size
    override fun lastAt(): String? = store.values.lastOrNull()?.timestamp
    override fun clear() { store.clear() }
    override fun exportJson(): String = JsonCodec.exportJson(store.values.toList())
    override fun importJson(json: String): Int {
        val list = JsonCodec.importJson(json)
        list.forEach { store[it.id] = it }
        return list.size
    }
    private fun match(m: Measurement, f: MeasurementFilter): Boolean {
        if (f.methodology != null && m.methodology != f.methodology) return false
        if (f.verdict != null && m.verdict != f.verdict) return false
        if (f.netKind != null && m.netKind != f.netKind) return false
        if (f.candidateUrl != null && m.candidate.url != f.candidateUrl) return false
        if (f.sinceIso != null && m.timestamp < f.sinceIso) return false
        return true
    }
}

// ======================================================================
// SQLite impl (الإنتاج)
// ======================================================================

internal class MeterDbHelper(ctx: Context) : SQLiteOpenHelper(ctx, "metergate_v2.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE measurements (
              id TEXT PRIMARY KEY,
              ts TEXT NOT NULL,
              candidate_json TEXT NOT NULL,
              methodology TEXT NOT NULL,
              net_kind TEXT NOT NULL,
              raw_json TEXT NOT NULL,
              verdict TEXT NOT NULL,
              verdict_source TEXT NOT NULL,
              confidence REAL NOT NULL,
              notes TEXT,
              override_json TEXT
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_ts ON measurements(ts)")
        db.execSQL("CREATE INDEX idx_methodology ON measurements(methodology)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {
        // في المستقبل. v1 → v2 migration.
    }
}

class SqliteHistory(ctx: Context) : History {
    private val helper = MeterDbHelper(ctx.applicationContext)

    override fun save(m: Measurement) {
        helper.writableDatabase.insertWithOnConflict(
            "measurements", null, toRow(m), SQLiteDatabase.CONFLICT_REPLACE
        )
    }
    override fun update(m: Measurement) = save(m)

    override fun get(id: String): Measurement? {
        helper.readableDatabase.rawQuery("SELECT * FROM measurements WHERE id = ?", arrayOf(id)).use {
            if (it.moveToFirst()) return fromRow(it)
        }
        return null
    }

    override fun list(filter: MeasurementFilter): List<Measurement> {
        val w = StringBuilder(); val args = mutableListOf<String>()
        fun add(cond: String, v: String) {
            if (w.isNotEmpty()) w.append(" AND "); w.append(cond); args += v
        }
        filter.methodology?.let { add("methodology = ?", it.name) }
        filter.verdict?.let { add("verdict = ?", it.name) }
        filter.netKind?.let { add("net_kind = ?", it.name) }
        filter.candidateUrl?.let { add("candidate_json LIKE ?", "%\"url\":\"$it\"%") }
        filter.sinceIso?.let { add("ts >= ?", it) }
        val sql = "SELECT * FROM measurements" + (if (w.isEmpty()) "" else " WHERE $w") +
            " ORDER BY ts DESC LIMIT ${filter.limit.coerceIn(1, 1000)}"
        val out = mutableListOf<Measurement>()
        helper.readableDatabase.rawQuery(sql, args.toTypedArray()).use {
            while (it.moveToNext()) out += fromRow(it)
        }
        return out
    }

    override fun count(): Int {
        helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM measurements", null).use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    override fun lastAt(): String? {
        helper.readableDatabase.rawQuery("SELECT ts FROM measurements ORDER BY ts DESC LIMIT 1", null).use {
            return if (it.moveToFirst()) it.getString(0) else null
        }
    }

    override fun clear() {
        helper.writableDatabase.delete("measurements", null, null)
    }

    override fun exportJson(): String {
        val all = list(MeasurementFilter(limit = 1000))
        return JsonCodec.exportJson(all)
    }

    override fun importJson(json: String): Int {
        val list = JsonCodec.importJson(json)
        helper.writableDatabase.beginTransaction()
        try {
            list.forEach { save(it) }
            helper.writableDatabase.setTransactionSuccessful()
        } finally {
            helper.writableDatabase.endTransaction()
        }
        return list.size
    }

    private fun toRow(m: Measurement): ContentValues = ContentValues().apply {
        put("id", m.id); put("ts", m.timestamp)
        put("candidate_json", JsonCodec.candidate(m.candidate).toString())
        put("methodology", m.methodology.name); put("net_kind", m.netKind.name)
        put("raw_json", JsonCodec.raw(m.raw).toString())
        put("verdict", m.verdict.name); put("verdict_source", m.verdictSource.name)
        put("confidence", m.confidence); put("notes", m.notes)
        put("override_json", m.userOverride?.let { JsonCodec.override(it).toString() })
    }

    private fun fromRow(c: android.database.Cursor): Measurement {
        fun col(n: String) = c.getColumnIndexOrThrow(n)
        return Measurement(
            id = c.getString(col("id")),
            timestamp = c.getString(col("ts")),
            candidate = JsonCodec.candidateOf(JSONObject(c.getString(col("candidate_json")))),
            methodology = Methodology.valueOf(c.getString(col("methodology"))),
            netKind = NetKind.valueOf(c.getString(col("net_kind"))),
            raw = JsonCodec.rawOf(JSONObject(c.getString(col("raw_json")))),
            verdict = Verdict.valueOf(c.getString(col("verdict"))),
            verdictSource = VerdictSource.valueOf(c.getString(col("verdict_source"))),
            confidence = c.getDouble(col("confidence")),
            notes = if (c.isNull(col("notes"))) null else c.getString(col("notes")),
            userOverride = if (c.isNull(col("override_json"))) null
                else JsonCodec.overrideOf(JSONObject(c.getString(col("override_json"))))
        )
    }
}

// ======================================================================
// JSON codec (shared)
// ======================================================================

internal object JsonCodec {
    fun candidate(c: Candidate) = JSONObject().put("label", c.label).put("url", c.url)
    fun candidateOf(o: JSONObject) = Candidate(o.getString("label"), o.getString("url"))

    fun raw(r: Map<String, Long>): JSONObject {
        val o = JSONObject()
        r.entries.sortedBy { it.key }.forEach { o.put(it.key, it.value) }
        return o
    }
    fun rawOf(o: JSONObject): Map<String, Long> {
        val m = linkedMapOf<String, Long>()
        o.keys().forEach { m[it] = o.optLong(it) }
        return m
    }

    fun override(u: UserOverride) = JSONObject()
        .put("reason", u.reason).put("by", u.by).put("at", u.at)
    fun overrideOf(o: JSONObject) = UserOverride(
        reason = o.optString("reason", ""),
        by = o.optString("by", ""),
        at = o.optString("at", "")
    )

    fun measurement(m: Measurement): JSONObject = JSONObject()
        .put("id", m.id).put("ts", m.timestamp)
        .put("candidate", candidate(m.candidate))
        .put("methodology", m.methodology.name).put("net_kind", m.netKind.name)
        .put("raw", raw(m.raw))
        .put("verdict", m.verdict.name).put("verdict_source", m.verdictSource.name)
        .put("confidence", m.confidence).put("notes", m.notes ?: JSONObject.NULL)
        .put("override", m.userOverride?.let { override(it) } ?: JSONObject.NULL)

    fun measurementOf(o: JSONObject): Measurement = Measurement(
        id = o.getString("id"), timestamp = o.getString("ts"),
        candidate = candidateOf(o.getJSONObject("candidate")),
        methodology = Methodology.valueOf(o.getString("methodology")),
        netKind = NetKind.valueOf(o.getString("net_kind")),
        raw = rawOf(o.getJSONObject("raw")),
        verdict = Verdict.valueOf(o.getString("verdict")),
        verdictSource = VerdictSource.valueOf(o.getString("verdict_source")),
        confidence = o.getDouble("confidence"),
        notes = if (o.isNull("notes")) null else o.optString("notes", null),
        userOverride = if (o.isNull("override")) null else overrideOf(o.getJSONObject("override"))
    )

    fun exportJson(list: List<Measurement>): String {
        val arr = JSONArray()
        list.forEach { arr.put(measurement(it)) }
        return JSONObject()
            .put("version", 1)
            .put("exported_at", nowIso())
            .put("count", list.size)
            .put("measurements", arr)
            .toString(2)
    }

    fun importJson(json: String): List<Measurement> {
        val o = JSONObject(json)
        val arr = o.getJSONArray("measurements")
        return (0 until arr.length()).map { measurementOf(arr.getJSONObject(it)) }
    }

    fun nowIso(): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return fmt.format(java.util.Date())
    }
}
