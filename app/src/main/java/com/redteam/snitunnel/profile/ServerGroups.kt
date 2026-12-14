package com.redteam.snitunnel.profile

/**
 * «ملف السيرفر»: بيجمّع طرق الاتصال (ServerProfile) تحت السيرفر الحقيقي اللي بتوصل له (ServerCredentials).
 *
 * التجميع محسوب وقت العرض بس — مفيش أي تعديل على البيانات المحفوظة، فمستحيل التحديث يضيّع سيرفر.
 * الربط بالترتيب ده:
 *  1. credId في الطريقة = id السيرفر (اللي Auto Setup والمولّد بيحطوه)
 *  2. أي عنوان أو اسم في الطريقة = دومين السيرفر (أو نطاق فرعي منه) أو الـ IP بتاعه
 *  3. اللي مالوش سيرفر معروف بيروح لـ «سيرفرات أخرى»
 */
data class ServerGroup(
    val key: String,
    val name: String,
    val domain: String,
    val cred: ServerCredentials?,
    val profiles: List<ServerProfile>
)

object ServerGroups {
    const val OTHER = "_other"

    private fun hostOf(s: String): String {
        var h = s.trim().lowercase()
        if ("://" in h) h = h.substringAfter("://")
        h = h.substringBefore('/').substringBefore('?')
        if (h.startsWith("[")) return h.substringAfter('[').substringBefore(']')
        if (h.count { it == ':' } == 1) h = h.substringBefore(':')
        return h
    }

    /** كل العناوين والأسماء اللي الطريقة بتستخدمها */
    fun hostsOf(p: ServerProfile): Set<String> = listOf(
        p.serverIp, p.plHost, p.plSni, p.vHost, p.vSni, p.vServer, p.dnsttNameserver,
        p.hyServer, p.awgEndpoint, p.ssServer, p.wsUrl
    ).map(::hostOf).filter { it.isNotBlank() }.toSet()

    private fun matches(c: ServerCredentials, p: ServerProfile): Boolean {
        val d = c.domain.trim().lowercase()
        val ip = c.serverIp.trim()
        return hostsOf(p).any { h ->
            (d.isNotBlank() && (h == d || h.endsWith(".$d"))) || (ip.isNotBlank() && h == ip)
        }
    }

    fun group(profiles: List<ServerProfile>, creds: List<ServerCredentials>): List<ServerGroup> {
        val owner = HashMap<String, String>()   // profile id -> cred id
        val credIds = creds.map { it.id }.toSet()
        profiles.forEach { p -> if (p.credId in credIds) owner[p.id] = p.credId }
        profiles.filter { it.id !in owner }.forEach { p ->
            creds.firstOrNull { matches(it, p) }?.let { owner[p.id] = it.id }
        }
        val groups = creds.map { c ->
            ServerGroup(c.id, c.name, c.domain, c, profiles.filter { owner[it.id] == c.id })
        }
        val rest = profiles.filter { it.id !in owner }
        return if (rest.isEmpty()) groups
        else groups + ServerGroup(OTHER, "Other servers", "", null, rest)
    }
}
