package com.redteam.snitunnel.rde.rendezvous

// RDE Phase 4.5 — GithubGistSource implementation
// بيجيب envelope موقّع من raw gist URL ثابت. الأبسط من الـ4 sources.
// الـowner هو aliegyai-ai (حساب علي). التحديث = push على الـgist.

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class GithubGistSourceImpl(
    private val gistRawUrl: String = DEFAULT_RAW_URL,
    private val client: OkHttpClient = DEFAULT_CLIENT,
) : RendezvousSource {

    override val name: String = "gh_gist"

    override suspend fun fetch(): EndpointEnvelope? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(gistRawUrl)
            .header("User-Agent", "snitunnel-rde/0.1")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body?.string()?.trim() ?: return@withContext null
            if (body.isEmpty()) return@withContext null
            try {
                EnvelopeCodec.decode(body)
            } catch (e: Exception) {
                null
            }
        }
    }

    companion object {
        const val DEFAULT_RAW_URL =
            "https://gist.githubusercontent.com/aliegyai-ai/snitunnel-rendezvous/raw/current.json"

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
