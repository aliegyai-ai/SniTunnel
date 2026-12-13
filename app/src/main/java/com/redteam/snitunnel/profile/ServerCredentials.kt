package com.redteam.snitunnel.profile

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Server Profile: بيانات السيرفر الثابتة (الدومين، الحسابات، المفاتيح) تُكتب مرة واحدة،
 * ثم تُختار من قائمة عند إنشاء أي إعداد اتصال فتُملأ الحقول تلقائياً.
 */
data class ServerCredentials(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "My Server",
    val domain: String = "snitunnel.site",
    val serverIp: String = "",
    val sshUser: String = "",
    val sshPass: String = "",
    val hostKey: String = "",
    val vlessUuid: String = "",
    val trojanPass: String = "",
    val dnsttNameserver: String = "",
    val dnsttPubkey: String = "",
    /** مفتاح Shadowsocks 2022 (base64) */
    val ssKey: String = "",
    /** Hysteria2: الباسوورد وبصمة الشهادة — من آخر سطور hy2-setup.sh */
    val hyPassword: String = "",
    val hyPin: String = "",
    /** مدى تنقّل البورتات (HOP=… من hy2-setup.sh) */
    val hyHop: String = "",
    /** بطاقة السيرفر (JSON) — من make-card.sh */
    val card: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("domain", domain); put("serverIp", serverIp)
        put("sshUser", sshUser); put("sshPass", sshPass); put("hostKey", hostKey)
        put("vlessUuid", vlessUuid); put("trojanPass", trojanPass)
        put("dnsttNameserver", dnsttNameserver); put("dnsttPubkey", dnsttPubkey); put("ssKey", ssKey)
        put("hyPassword", hyPassword); put("hyPin", hyPin); put("hyHop", hyHop)
        put("card", card)
    }

    companion object {
        fun fromJson(o: JSONObject) = ServerCredentials(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", "My Server"),
            domain = o.optString("domain", ""),
            serverIp = o.optString("serverIp", ""),
            sshUser = o.optString("sshUser", ""),
            sshPass = o.optString("sshPass", ""),
            hostKey = o.optString("hostKey", ""),
            vlessUuid = o.optString("vlessUuid", ""),
            trojanPass = o.optString("trojanPass", ""),
            dnsttNameserver = o.optString("dnsttNameserver", ""),
            dnsttPubkey = o.optString("dnsttPubkey", ""),
            ssKey = o.optString("ssKey", ""),
            hyPassword = o.optString("hyPassword", ""),
            hyPin = o.optString("hyPin", ""),
            hyHop = o.optString("hyHop", ""),
            card = o.optString("card", "")
        )
    }
}

/** يطبّق بيانات Server Profile على إعداد اتصال (لا يمسح قيمة موجودة بقيمة فارغة) */
fun ServerProfile.applyCredentials(c: ServerCredentials): ServerProfile {
    fun pick(new: String, old: String) = new.ifBlank { old }
    val d = c.domain.trim()
    return copy(
        credId = c.id,
        username = pick(c.sshUser, username),
        password = pick(c.sshPass, password),
        hostKeyFingerprint = pick(c.hostKey, hostKeyFingerprint),
        serverIp = pick(c.serverIp, serverIp),
        plHost = pick(d, plHost),
        plSni = pick(d, plSni),
        vHost = pick(d, vHost),
        vSni = pick(d, vSni),
        vUuid = pick(c.vlessUuid, vUuid),
        vPassword = pick(c.trojanPass, vPassword),
        dnsttNameserver = pick(c.dnsttNameserver, dnsttNameserver),
        dnsttPubkey = pick(c.dnsttPubkey, dnsttPubkey),
        ssPassword = pick(c.ssKey, ssPassword),
        hyServer = pick(c.serverIp, hyServer),
        hyPassword = pick(c.hyPassword, hyPassword),
        hyPin = pick(c.hyPin, hyPin),
        hyHop = pick(c.hyHop, hyHop)
    )
}

class CredentialsRepository(context: Context) {
    private val file = File(context.applicationContext.filesDir, "credentials.json")

    fun loadAll(): List<ServerCredentials> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { ServerCredentials.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveAll(list: List<ServerCredentials>) {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }

    fun get(id: String?): ServerCredentials? = id?.let { i -> loadAll().firstOrNull { it.id == i } }

    fun upsert(c: ServerCredentials) {
        val all = loadAll().toMutableList()
        val i = all.indexOfFirst { it.id == c.id }
        if (i >= 0) all[i] = c else all.add(c)
        saveAll(all)
    }

    fun delete(id: String) = saveAll(loadAll().filterNot { it.id == id })

    /** أول تشغيل: يجمع البيانات من الإعدادات الموجودة في Server Profile واحد تلقائياً */
    fun seedFrom(profiles: List<ServerProfile>) {
        if (file.exists() || profiles.isEmpty()) return
        fun first(sel: (ServerProfile) -> String) = profiles.map(sel).firstOrNull { it.isNotBlank() } ?: ""
        val seeded = ServerCredentials(
            name = "My Server",
            domain = first { it.vHost }.ifBlank { first { it.plHost } }.ifBlank { "snitunnel.site" },
            serverIp = first { it.serverIp },
            sshUser = first { it.username.takeIf { u -> u != "root" } ?: "" },
            sshPass = first { it.password },
            hostKey = first { it.hostKeyFingerprint },
            vlessUuid = first { it.vUuid },
            trojanPass = first { it.vPassword },
            dnsttNameserver = first { it.dnsttNameserver },
            dnsttPubkey = first { it.dnsttPubkey }
        )
        saveAll(listOf(seeded))
    }
}
