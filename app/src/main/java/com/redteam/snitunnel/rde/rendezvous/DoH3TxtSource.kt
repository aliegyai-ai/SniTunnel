package com.redteam.snitunnel.rde.rendezvous

// RDE Phase 4.5 — DoH TXT Source implementation
// بيستعلم عن TXT record لـ_snitunnel.cf-dns.com عبر Cloudflare DoH.
// (DoH3 / HTTP/3 لسه مش مدعوم في OkHttp 4.x — نستعمل DoH العادي دلوقتي
//  وننقل لـDoH3 لو مكتبة Android HTTP/3 ثابتة وصلت).
//
// الـTXT value = base64 لـJSON envelope. لو value طويل، بيتقسّم على كذا TXT
// وبنوصلهم بالترتيب.

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import android.util.Base64
import java.util.concurrent.TimeUnit

class DoH3TxtSourceImpl(
    private val dohUrl: String = DEFAULT_DOH_URL,
    private val qname: String = DEFAULT_QNAME,
    private val client: OkHttpClient = DEFAULT_CLIENT,
) : RendezvousSource {

    override val name: String = "doh3_txt"

    override suspend fun fetch(): EndpointEnvelope? = withContext(Dispatchers.IO) {
        val url = "$dohUrl?name=$qname&type=TXT"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body?.string() ?: return@withContext null
            parseDohJson(body)
        }
    }

    private fun parseDohJson(body: String): EndpointEnvelope? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val answers = o.optJSONArray("Answer") ?: return null
        // كل answer.data سطر "chunk"؛ TXT متقسّم ممكن يكون "a" + "b" على كذا record
        // أو داخل record واحد "\"part1\" \"part2\"" (TXT concatenation).
        val chunks = mutableListOf<String>()
        for (i in 0 until answers.length()) {
            val ao = answers.optJSONObject(i) ?: continue
            val data = ao.optString("data", "").trim().trim('"')
            if (data.isEmpty()) continue
            // لو فيه مسافة بين chunks مغلّفة بـ"..."، نفصلهم
            if (data.contains("\" \"")) {
                data.split("\" \"").forEach { chunks.add(it.trim('"')) }
            } else {
                chunks.add(data)
            }
        }
        if (chunks.isEmpty()) return null

        val b64 = chunks.joinToString("")
        val jsonBytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return null
        val json = runCatching { String(jsonBytes, Charsets.UTF_8) }.getOrNull() ?: return null
        return runCatching { EnvelopeCodec.decode(json) }.getOrNull()
    }

    companion object {
        const val DEFAULT_DOH_URL = "https://cloudflare-dns.com/dns-query"
        const val DEFAULT_QNAME = "_snitunnel.cf-dns.com"

        val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}
