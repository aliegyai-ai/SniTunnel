package com.redteam.snitunnel.rde.rendezvous

// RDE Phase 4.5 — encode/decode + Ed25519 verify لـEndpointEnvelope.
// الصيغة: JSON مبسّط (مش bincode عشان نسهّل الـinterop مع update-channel/):
//
//   {
//     "endpoints": [ {"transport_id":"...","host":"...","port":443,"sni":"..","extras":{}} ],
//     "issued_at_ms": 1735330000000,
//     "expires_at_ms": 1735934800000,
//     "signature_b64": "..."
//   }
//
// التوقيع على الـJSON بدون حقل signature_b64 (null أو مُحذوف) — UTF-8 canonical.
// يبقى التحقق مغلقاً عند غياب مزوّد Ed25519.

import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

object EnvelopeCodec {

    /** JSON canonical بدون حقل signature_b64 — ده اللي بيتوقّع عليه. */
    fun toSignedBytes(env: EndpointEnvelope): ByteArray {
        val j = encode(env, includeSignature = false)
        return j.toString().toByteArray(Charsets.UTF_8)
    }

    fun encode(env: EndpointEnvelope, includeSignature: Boolean): JSONObject {
        val arr = JSONArray()
        for (e in env.endpoints) {
            val eo = JSONObject()
            eo.put("transport_id", e.transportId)
            eo.put("host", e.host)
            eo.put("port", e.port)
            if (e.sni != null) eo.put("sni", e.sni)
            if (e.extras.isNotEmpty()) {
                val ex = JSONObject()
                for ((k, v) in e.extras) ex.put(k, v)
                eo.put("extras", ex)
            }
            arr.put(eo)
        }
        val o = JSONObject()
        o.put("endpoints", arr)
        o.put("issued_at_ms", env.issuedAtMs)
        o.put("expires_at_ms", env.expiresAtMs)
        if (includeSignature) o.put("signature_b64", env.signatureB64)
        return o
    }

    fun decode(json: String): EndpointEnvelope {
        val o = JSONObject(json)
        val arr = o.getJSONArray("endpoints")
        val eps = (0 until arr.length()).map { i ->
            val eo = arr.getJSONObject(i)
            val extras = eo.optJSONObject("extras")?.let { ex ->
                ex.keys().asSequence().associateWith { k -> ex.getString(k) }
            } ?: emptyMap()
            EndpointRecord(
                transportId = eo.getString("transport_id"),
                host = eo.getString("host"),
                port = eo.getInt("port"),
                sni = eo.optString("sni").takeIf { it.isNotEmpty() },
                extras = extras,
            )
        }
        return EndpointEnvelope(
            endpoints = eps,
            issuedAtMs = o.getLong("issued_at_ms"),
            expiresAtMs = o.getLong("expires_at_ms"),
            signatureB64 = o.optString("signature_b64", ""),
        )
    }

    /** يتحقق من التوقيع ومن التوقيت. يرجع VerifyResult.Ok أو reason تفصيلي. */
    @OptIn(ExperimentalEncodingApi::class)
    fun verify(env: EndpointEnvelope, trustedPubKeyHex: String, nowMs: Long = System.currentTimeMillis()): VerifyResult {
        if (env.signatureB64.isEmpty()) return VerifyResult.NoSignature
        if (env.expiresAtMs <= nowMs) return VerifyResult.Expired(env.expiresAtMs, nowMs)
        if (nowMs < 0 || env.issuedAtMs < 0) return VerifyResult.InvalidTimeRange
        if (env.issuedAtMs - nowMs > 600_000L) return VerifyResult.FutureIssue(env.issuedAtMs, nowMs)
        if (env.issuedAtMs >= env.expiresAtMs) return VerifyResult.InvalidTimeRange

        // توقيع Ed25519 طوله 64 بايت. نفحص الطول قبل فك الترميز، ونرفض التمثيلات غير القياسية.
        if (env.signatureB64.length != 88) return VerifyResult.BadSignatureEncoding
        val sig = try {
            Base64.decode(env.signatureB64)
        } catch (_: IllegalArgumentException) {
            return VerifyResult.BadSignatureEncoding
        }
        if (sig.size != 64 || Base64.encode(sig) != env.signatureB64) return VerifyResult.BadSignatureEncoding
        val pub = parseEd25519PubKey(trustedPubKeyHex) ?: return VerifyResult.BadPubKey

        return try {
            val s = Signature.getInstance("Ed25519")
            s.initVerify(pub)
            s.update(toSignedBytes(env))
            if (s.verify(sig)) VerifyResult.Ok else VerifyResult.SignatureMismatch
        } catch (e: Exception) {
            VerifyResult.VerifierError(e.message ?: e::class.java.simpleName)
        }
    }

    /** Ed25519 pub key من hex (32 bytes). بنبني X509 wrapper يدوي. */
    private fun parseEd25519PubKey(hex: String): PublicKey? {
        if (hex.length != 64 || hex.all { it == '0' }) return null
        if (hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        val raw = ByteArray(32)
        for (i in 0 until 32) {
            raw[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        // X509 prefix لـEd25519 (OID 1.3.101.112): 30 2a 30 05 06 03 2b 65 70 03 21 00
        val prefix = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
        )
        val x509 = prefix + raw
        return try {
            KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(x509))
        } catch (e: Exception) { null }
    }
}

sealed class VerifyResult {
    object Ok : VerifyResult()
    object NoSignature : VerifyResult()
    object InvalidTimeRange : VerifyResult()
    object BadPubKey : VerifyResult()
    object BadSignatureEncoding : VerifyResult()
    object SignatureMismatch : VerifyResult()
    data class Expired(val expiresAtMs: Long, val nowMs: Long) : VerifyResult()
    data class FutureIssue(val issuedAtMs: Long, val nowMs: Long) : VerifyResult()
    data class VerifierError(val detail: String) : VerifyResult()
}
