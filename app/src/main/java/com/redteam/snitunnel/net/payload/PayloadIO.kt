package com.redteam.snitunnel.net.payload

import org.json.JSONArray
import org.json.JSONObject

/**
 * استيراد وتصدير البايلودات.
 *  - صيغتنا: JSON فيه اسم + بايلود لكل واحد (للنسخ الاحتياطي ونقل المكتبة كاملة).
 *  - صيغة الرموز النصية المشهورة (زي HTTP Injector): المحرّك بيفهم رموزها أصلاً،
 *    فالاستيراد بيظبط شكل النص بس، والتصدير بيحوّل رموزنا اللي مالهاش مقابل.
 */
object PayloadIO {
    const val FORMAT = "snitunnel-payloads"

    data class Item(val name: String, val payload: String)
    data class ImportResult(val items: List<Item>, val notes: List<String>)

    fun exportJson(items: List<Item>): String {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("name", it.name).put("payload", it.payload)) }
        return JSONObject().put("format", FORMAT).put("v", 1).put("items", a).toString(2)
    }

    /** بيفهم: JSON بتاعنا، أو بايلود واحد نصي، أو كذا بايلود كل واحد في سطر */
    fun import(raw: String): ImportResult {
        val text = raw.trim().removePrefix("﻿")
        if (text.isEmpty()) return ImportResult(emptyList(), listOf("النص فارغ"))
        if (text.startsWith("{")) runCatching {
            val o = JSONObject(text)
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { i ->
                val it = arr.optJSONObject(i) ?: return@mapNotNull null
                val p = it.optString("payload").takeIf { s -> s.isNotBlank() } ?: return@mapNotNull null
                Item(it.optString("name").ifBlank { "Imported ${i + 1}" }, p)
            }
            if (items.isNotEmpty()) return ImportResult(items, notesFor(items.map { it.payload }))
        }
        // نص: سطور منفصلة = بايلودات منفصلة (لو كل سطر فيه رموز)، وإلا بايلود واحد متعدد السطور
        val lines = text.split('\n').map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        // كذا بايلود = كل سطر بايلود كامل بالرموز (فيه نهاية سطر بالرمز أو CONNECT جاهز)
        val multi = lines.size > 1 && lines.all { looksLikeTokenized(it) }
        val payloads = if (multi) lines.map { normalize(it) } else listOf(normalize(text))
        val items = payloads.mapIndexed { i, p -> Item(if (payloads.size == 1) "Imported" else "Imported ${i + 1}", p) }
        return ImportResult(items, notesFor(payloads))
    }

    private fun looksLikeTokenized(l: String) =
        Regex("""\[(crlf|crlf\*2|lf|netData|realData|real_raw|raw)]""", RegexOption.IGNORE_CASE).containsMatchIn(l)

    /**
     * يظبط شكل البايلود:
     *  - يشيل علامات التنصيص حوالينه
     *  - لو اتلصق كطلب HTTP حقيقي بسطور (من غير [crlf])، يحوّل السطور لـ [crlf]
     *  - يحوّل اختصارات الترميز %0D%0A ورمز \r\n المكتوب نصّاً
     */
    fun normalize(s: String): String {
        var p = s.trim()
        if ((p.startsWith('"') && p.endsWith('"')) || (p.startsWith('\'') && p.endsWith('\''))) p = p.substring(1, p.length - 1)
        p = p.replace("%0D%0A", "[crlf]", true).replace("%0d%0a", "[crlf]")
            .replace("\\r\\n", "[crlf]").replace("\\n", "[lf]").replace("\\r", "[cr]")
        if (!p.contains("[crlf]") && !p.contains("[lf]") && (p.contains('\n'))) {
            // طلب مكتوب بسطور حقيقية: كل سطر ينتهي بـ [crlf]، والسطر الفاضي = [crlf] إضافية
            p = p.replace("\r\n", "\n").split('\n').joinToString("[crlf]") { it.trimEnd() }
            if (!p.endsWith("[crlf][crlf]")) p = p.removeSuffix("[crlf]") + "[crlf][crlf]"
        }
        return p
    }

    private fun notesFor(ps: List<String>): List<String> {
        val unknown = ps.flatMap { PayloadScript.unknownTokens(it) }.distinct()
        val out = ArrayList<String>()
        if (unknown.isNotEmpty()) out += "رموز غير معروفة ستُرسَل كما هي: ${unknown.joinToString(" ")}"
        if (ps.any { it.contains("[delay_split]", true) }) out += "[delay_split] ينتظر ${PayloadScript.DELAY_SPLIT_MS}ms لدينا — عدّله بـ [delay=N] عند الحاجة"
        return out
    }

    /**
     * تصدير لصيغة الرموز النصية لتطبيقات تانية: الرموز المشتركة بتفضل زي ما هي،
     * والرموز اللي عندنا بس بتتحوّل لأقرب حاجة (مع ملاحظة).
     */
    fun exportTokens(p: String, sni: String): Pair<String, List<String>> {
        val notes = ArrayList<String>()
        var out = p
        Regex("""\[delay=(\d+)]""").findAll(p).map { it.value }.distinct().forEach { tok ->
            val ms = tok.substringAfter('=').trimEnd(']').toLongOrNull() ?: 0
            val rep = if (ms == 0L) "[instant_split]" else if (ms >= 700) "[delay_split]" else "[split]"
            out = out.replace(tok, rep); notes += "$tok صار $rep"
        }
        Regex("""\[rotate=([^\]]*)]""").findAll(out).toList().forEach { m ->
            val rep = "[rotate=" + m.groupValues[1].replace('|', ';') + "]"
            out = out.replace(m.value, rep)
        }
        if (out.contains("[sni]")) { out = out.replace("[sni]", sni); notes += "[sni] كُتب صراحةً ($sni)" }
        if (Regex("""\[rand(=\d+)?]""").containsMatchIn(out)) {
            out = out.replace(Regex("""\[rand(=\d+)?]"""), "x7k2p9"); notes += "[rand] لا مقابل له — وُضع نص ثابت"
        }
        return out to notes
    }
}

/** سجل تجارب الورشة (آخر 60) — بيتحفظ عشان ترجعله */
object WorkshopHistory {
    const val MAX = 60

    data class Entry(
        val at: Long, val payload: String, val target: String, val tls: Boolean, val sni: String,
        val outcome: Outcome, val code: Int?, val ms: Long, val verdict: String
    ) {
        fun toJson(): JSONObject = JSONObject().put("at", at).put("p", payload).put("t", target).put("tls", tls)
            .put("sni", sni).put("o", outcome.name).put("c", code ?: -1).put("ms", ms).put("v", verdict)

        companion object {
            fun from(o: JSONObject) = Entry(
                o.optLong("at"), o.optString("p"), o.optString("t"), o.optBoolean("tls"), o.optString("sni"),
                runCatching { Outcome.valueOf(o.optString("o")) }.getOrDefault(Outcome.ERROR),
                o.optInt("c", -1).takeIf { it >= 0 }, o.optLong("ms"), o.optString("v")
            )
        }
    }

    fun decode(json: String?): List<Entry> = runCatching {
        val a = JSONArray(json ?: "[]"); (0 until a.length()).map { Entry.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun encode(list: List<Entry>): String = JSONArray().also { a -> list.take(MAX).forEach { a.put(it.toJson()) } }.toString()

    fun add(list: List<Entry>, e: Entry): List<Entry> = (listOf(e) + list).take(MAX)
}
