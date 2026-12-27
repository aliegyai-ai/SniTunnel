package com.redteam.snitunnel.rde.rendezvous

// RDE Phase 4.5 — RendezvousMesh implementation
// بتنادي كل الـsources بالتوازي، بتتحقق من التواقيع، وبترجّع endpoints مدموجة
// بدون تكرار (unique بـ(transport, host, port, sni)).

import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

class RendezvousMeshImpl(
    private val trustedPubKeyHex: String = TrustedKey.PUBKEY_HEX_PLACEHOLDER,
    override val sources: List<RendezvousSource> = DEFAULT_SOURCES,
    private val perSourceTimeoutMs: Long = 10_000,
) : RendezvousMesh {

    override suspend fun discover(): List<EndpointRecord> = coroutineScope {
        val fetches = sources.map { src ->
            async {
                val env = withTimeoutOrNull(perSourceTimeoutMs) { src.fetch() }
                src.name to env
            }
        }
        val results = fetches.awaitAll()

        val verified = mutableListOf<EndpointRecord>()
        for ((name, env) in results) {
            if (env == null) {
                Log.d(TAG, "$name: no envelope")
                continue
            }
            when (val v = EnvelopeCodec.verify(env, trustedPubKeyHex)) {
                is VerifyResult.Ok -> {
                    Log.d(TAG, "$name: verified, ${env.endpoints.size} endpoints")
                    verified.addAll(env.endpoints)
                }
                else -> {
                    Log.w(TAG, "$name: verify failed: $v")
                }
            }
        }

        // Dedup بـ(transport, host, port, sni)
        return@coroutineScope verified.distinctBy {
            listOf(it.transportId, it.host, it.port, it.sni ?: "")
        }
    }

    companion object {
        private const val TAG = "rde.rendezvous"

        val DEFAULT_SOURCES: List<RendezvousSource> = listOf(
            GithubGistSourceImpl(),
            DoH3TxtSourceImpl(),
            NostrRelaySource(),          // stub
            WebTransportDhtSource(),     // stub
        )
    }
}
