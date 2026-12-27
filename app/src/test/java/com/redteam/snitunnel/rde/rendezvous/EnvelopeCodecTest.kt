package com.redteam.snitunnel.rde.rendezvous

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvelopeCodecTest {

    private val sample = EndpointEnvelope(
        endpoints = listOf(
            EndpointRecord(
                transportId = "masque",
                host = "snitunnel.site",
                port = 443,
                sni = "snitunnel.site",
                extras = mapOf("alpn" to "h3"),
            ),
            EndpointRecord(
                transportId = "hysteria2",
                host = "hy2.snitunnel.site",
                port = 443,
                sni = "yt3.ggpht.com",
                extras = emptyMap(),
            ),
        ),
        issuedAtMs = 1_735_330_000_000L,
        expiresAtMs = 1_735_934_800_000L,
        signatureB64 = "",
    )

    @Test fun `encode-decode round-trip preserves envelope`() {
        val encoded = EnvelopeCodec.encode(sample.copy(signatureB64 = "AAAA"), includeSignature = true).toString()
        val decoded = EnvelopeCodec.decode(encoded)
        assertEquals(sample.endpoints, decoded.endpoints)
        assertEquals(sample.issuedAtMs, decoded.issuedAtMs)
        assertEquals(sample.expiresAtMs, decoded.expiresAtMs)
        assertEquals("AAAA", decoded.signatureB64)
    }

    @Test fun `toSignedBytes excludes signature field`() {
        val withSig = sample.copy(signatureB64 = "ANYTHING")
        val withoutSig = sample.copy(signatureB64 = "")
        assertEquals(
            String(EnvelopeCodec.toSignedBytes(withoutSig), Charsets.UTF_8),
            String(EnvelopeCodec.toSignedBytes(withSig), Charsets.UTF_8),
        )
    }

    @Test fun `verify rejects empty signature`() {
        val result = EnvelopeCodec.verify(
            sample,
            trustedPubKeyHex = "00".repeat(32),
            nowMs = 1_735_500_000_000L,
        )
        assertTrue(result is VerifyResult.NoSignature)
    }

    @Test fun `verify rejects expired envelope`() {
        val env = sample.copy(signatureB64 = "AAAA", expiresAtMs = 1_000L)
        val result = EnvelopeCodec.verify(env, "00".repeat(32), nowMs = 1_735_500_000_000L)
        assertTrue(result is VerifyResult.Expired)
    }

    @Test fun `verify rejects future-dated envelope`() {
        val env = sample.copy(signatureB64 = "AAAA", issuedAtMs = Long.MAX_VALUE / 2)
        val result = EnvelopeCodec.verify(env, "00".repeat(32), nowMs = 1_735_500_000_000L)
        assertTrue(result is VerifyResult.FutureIssue)
    }

    @Test fun `verify rejects bad base64 signature`() {
        val env = sample.copy(signatureB64 = "@@@@-not-base64")
        val result = EnvelopeCodec.verify(env, "00".repeat(32), nowMs = sample.issuedAtMs + 1000)
        assertTrue(
            "expected BadSignatureEncoding/SignatureMismatch, got $result",
            result is VerifyResult.BadSignatureEncoding ||
                result is VerifyResult.SignatureMismatch ||
                result is VerifyResult.VerifierError
        )
    }

    @Test fun `decode handles extras map`() {
        val encoded = EnvelopeCodec.encode(sample, includeSignature = false).toString()
        val decoded = EnvelopeCodec.decode(encoded)
        assertEquals("h3", decoded.endpoints[0].extras["alpn"])
        assertTrue(decoded.endpoints[1].extras.isEmpty())
    }
}
