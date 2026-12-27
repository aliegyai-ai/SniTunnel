package com.redteam.snitunnel.rde.updates

// RDE Phase 5 — Signed Update Channel (إضافة من خطة Claude الأصلية)
// تحديثات لـtransport profiles (SNIs, shapes, endpoints) منفصلة عن الـAPK.
// Minisign (Ed25519) + sigstore transparency log. تحديث في ثواني بدل Google Play review cycle.
//
// لو MASQUE اتحجب فجأة، تحديث الـprofiles بيوصل فوراً بدون release جديد.
//
// feature flag: profile_updates.enabled=false

interface ProfileUpdates {
    suspend fun check(): UpdateCheck
    suspend fun apply(bundle: ProfileBundle): ApplyResult
    fun currentVersion(): Long           // epoch ms of applied bundle
    fun lastCheckAt(): Long
}

sealed class UpdateCheck {
    object UpToDate : UpdateCheck()
    data class NewAvailable(val bundle: ProfileBundle) : UpdateCheck()
    data class CheckFailed(val reason: String) : UpdateCheck()
}

data class ProfileBundle(
    val version: Long,                   // monotonic
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val transports: List<TransportProfile>,
    val minisignSignature: String,       // base64
    val sigstoreEntry: String?,          // transparency log entry URL
)

data class TransportProfile(
    val transportId: String,              // matches TransportRegistry.id
    val recommendedSnis: List<String>,
    val recommendedPorts: List<Int>,
    val recommendedShape: String?,        // "chrome_120" مثلاً
    val notes: String?,
)

sealed class ApplyResult {
    object Ok : ApplyResult()
    data class SignatureInvalid(val detail: String) : ApplyResult()
    data class VersionReplay(val currentVersion: Long, val attemptedVersion: Long) : ApplyResult()
    data class SchemaIncompatible(val reason: String) : ApplyResult()
}

/** Trusted public key مثبّت في الـAPK — Rotation = release جديد. */
object UpdatesTrustedKey {
    const val MINISIGN_PUBKEY_PLACEHOLDER = "RWQ" + "A".repeat(42) + "=="
}

// stub
class NotYetWiredProfileUpdates : ProfileUpdates {
    override suspend fun check(): UpdateCheck = UpdateCheck.CheckFailed("5 لسه مش موصّلة")
    override suspend fun apply(bundle: ProfileBundle): ApplyResult =
        throw NotImplementedError("ProfileUpdates: 5 لسه مش موصّلة")
    override fun currentVersion(): Long = 0L
    override fun lastCheckAt(): Long = 0L
}
