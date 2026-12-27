package com.redteam.snitunnel.rde.fixtures

// RDE Phase 0.2 — parser للـfixtures في /fixtures/*.raw
// الصيغة: هيدر `# key: value` + أقسام `[section.name]` بسطور `key=value`
// التعليقات (`# ...` ما عدا الهيدر) والسطور الفاضية بتتجاهل داخل الأقسام.

import java.io.File

data class FixtureHeader(
    val problem: Int,
    val source: String,
    val capturedAt: String,       // "pending_reproduction" أو ISO-8601
    val device: String,
    val network: String,
    val appVersion: String,
) {
    val isPendingReproduction: Boolean get() = capturedAt == "pending_reproduction"
}

data class FixtureSection(
    val name: String,              // "input.net_doctor" مثلاً
    val values: Map<String, String>
) {
    fun bool(k: String): Boolean = values[k]?.lowercase() == "true"
    fun int(k: String): Int = values[k]?.toInt() ?: error("missing int: $k in [$name]")
    fun long(k: String): Long = values[k]?.toLong() ?: error("missing long: $k in [$name]")
    fun str(k: String): String = values[k] ?: error("missing str: $k in [$name]")
    fun optStr(k: String): String? = values[k]
    fun has(k: String): Boolean = values.containsKey(k)
}

data class Fixture(
    val header: FixtureHeader,
    val sections: Map<String, FixtureSection>,
) {
    fun section(name: String): FixtureSection =
        sections[name] ?: error("missing section: [$name]")
    fun optSection(name: String): FixtureSection? = sections[name]
    fun sectionsStartingWith(prefix: String): List<FixtureSection> =
        sections.values.filter { it.name.startsWith(prefix) }
}

object FixtureParser {

    fun parse(file: File): Fixture = parse(file.readText(), file.name)

    fun parse(text: String, name: String = "<inline>"): Fixture {
        val lines = text.lines()
        val headerKv = mutableMapOf<String, String>()
        val sections = linkedMapOf<String, LinkedHashMap<String, String>>()
        var currentSection: String? = null
        var inHeader = true

        for ((idx, raw) in lines.withIndex()) {
            val line = raw.trim()

            if (inHeader && line.startsWith("#") && line.contains(":")) {
                // Header lines: `# key: value`
                val body = line.removePrefix("#").trim()
                val colon = body.indexOf(':')
                if (colon > 0) {
                    val k = body.substring(0, colon).trim()
                    val v = body.substring(colon + 1).trim()
                    headerKv[k] = v
                }
                continue
            }

            if (line.startsWith("[") && line.endsWith("]")) {
                inHeader = false
                currentSection = line.substring(1, line.length - 1).trim()
                sections.getOrPut(currentSection) { linkedMapOf() }
                continue
            }

            // Comments and blanks inside the body are ignored.
            if (line.isEmpty() || line.startsWith("#")) continue

            // key=value within a section
            val sect = currentSection ?: continue
            val eq = line.indexOf('=')
            if (eq <= 0) error("malformed line in $name:${idx + 1}: '$raw'")
            val k = line.substring(0, eq).trim()
            val v = line.substring(eq + 1).trim()
            sections.getValue(sect)[k] = v
        }

        val header = FixtureHeader(
            problem     = headerKv["problem"]?.toInt() ?: error("header missing: problem"),
            source      = headerKv["source"] ?: error("header missing: source"),
            capturedAt  = headerKv["captured_at"] ?: error("header missing: captured_at"),
            device      = headerKv["device"] ?: error("header missing: device"),
            network     = headerKv["network"] ?: error("header missing: network"),
            appVersion  = headerKv["app_version"] ?: error("header missing: app_version"),
        )
        return Fixture(
            header = header,
            sections = sections.mapValues { (n, kv) -> FixtureSection(n, kv.toMap()) }
        )
    }

    /** Resolve the repo-root `fixtures/` dir from test working dir. */
    fun loadFromRepoRoot(fileName: String): Fixture {
        val candidates = listOf(
            File("fixtures/$fileName"),
            File("../fixtures/$fileName"),
            File("../../fixtures/$fileName"),
        )
        val found = candidates.firstOrNull { it.exists() }
            ?: error("fixture not found: $fileName (tried: ${candidates.joinToString()})")
        return parse(found)
    }
}
