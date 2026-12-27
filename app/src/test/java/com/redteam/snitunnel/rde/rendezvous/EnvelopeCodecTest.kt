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
        assertEquals(VerifyResult.BadSignatureEncoding, result)
    }

    // Test only the rejection path. No signing material or external requests.
    private val dummy = sample.copy(signatureB64 = "A".repeat(86) + "==")

    @Test fun `expiry instant is already outside the validity window`() {
        val result = EnvelopeCodec.verify(dummy, "", dummy.expiresAtMs)
        assertTrue(result is VerifyResult.Expired)
    }

    @Test fun `invalid time windows cannot pass during clock skew allowance`() {
        val now = dummy.issuedAtMs
        for (start in listOf(-1L, now + 1, now + 2)) {
            val invalid = dummy.copy(issuedAtMs = start, expiresAtMs = now + 1)
            assertEquals(VerifyResult.InvalidTimeRange, EnvelopeCodec.verify(invalid, "", now))
        }
    }

    @Test fun `large timestamps cannot overflow the clock skew check`() {
        val nearEnd = dummy.copy(issuedAtMs = Long.MAX_VALUE - 1, expiresAtMs = Long.MAX_VALUE)
        assertEquals(VerifyResult.BadPubKey, EnvelopeCodec.verify(nearEnd, "", Long.MAX_VALUE - 2))
    }

    @Test fun `missing malformed and placeholder keys are rejected without throwing`() {
        for (bad in listOf("", "0".repeat(64), "z".repeat(64), "-1".repeat(32), "+1".repeat(32))) {
            assertEquals(VerifyResult.BadPubKey, EnvelopeCodec.verify(dummy, bad, dummy.issuedAtMs))
        }
    }

    @Test fun `reject wrong byte count malformed padding and non canonical encodings`() {
        for (bad in listOf("A".repeat(88), "!".repeat(88), "A".repeat(85) + "B==", "A".repeat(3000))) {
            val env = dummy.copy(signatureB64 = bad)
            assertEquals(VerifyResult.BadSignatureEncoding, EnvelopeCodec.verify(env, "", env.issuedAtMs))
        }
    }

    @Test fun `decode handles extras map`() {
        val encoded = EnvelopeCodec.encode(sample, includeSignature = false).toString()
        val decoded = EnvelopeCodec.decode(encoded)
        assertEquals("h3", decoded.endpoints[0].extras["alpn"])
        assertTrue(decoded.endpoints[1].extras.isEmpty())
    }
}
