package com.redteam.snitunnel.rde.probe

// RDE Phase 1b.2 — SnscanProbeEngine
// Implementation رسمية للـProbeEngine بتشغّل native/snscan عبر SnscanRunner.
// مفيش سوكيت/HTTP هنا — snscan هو اللي بيفتح كله (redesign §2.1).
//
// JSON formats من native/snscan/src/*.rs:
//   dns  → {"host":"x","a":["1.2.3.4"],"rcode":0}  أو  {"host":"x","err":"timeout"}
//   cf   → {"ip":"1.2.3.4","ms":87,"loss":0.0}
//   tls  → {"target":"h:p","r":"hello|alert|other|open|tls_reset|tls_timeout|…","ms":N}
//   quic → {"target":"h:p","r":"open|closed|…"}

import org.json.JSONObject
import kotlinx.coroutines.flow.MutableSharedFlow

class SnscanProbeEngine(
    private val runner: SnscanRunner,
    private val resolverDefault: String = "1.1.1.1",
    /** إشعارات للـUI/telemetry — null = ignore */
    private val events: MutableSharedFlow<ProbeEvent>? = null,
) : ProbeEngine {

    // ---- dns ----
    override suspend fun dns(names: List<String>, resolver: Resolver): Map<String, List<IP>> {
        if (names.isEmpty()) return emptyMap()
        val resolverIp = when (resolver) {
            Resolver.System, Resolver.DoH, Resolver.DoT, Resolver.DoH3 -> resolverDefault
        }
        val args = listOf("--resolver", resolverIp) + names
        val r = runner.run("dns", args)
        emit(ProbeEvent.Finished("dns", r))
        val out = linkedMapOf<String, List<IP>>()
        for (line in r.lines) {
            val o = line.toJsonOrNull() ?: continue
            val host = o.optString("host", "")
            if (host.isEmpty()) continue
            if (o.has("err")) { out[host] = emptyList(); continue }
            val arr = o.optJSONArray("a") ?: continue
            out[host] = (0 until arr.length()).map { IP(arr.getString(it)) }
        }
        return out
    }

    // ---- cf ----
    override suspend fun cf(targets: List<IP>, port: Int): List<Edge> {
        if (targets.isEmpty()) return emptyList()
        // snscan cf بياخد CIDR، فبنحوّل كل IP إلى /32
        val cidrs = targets.flatMap { listOf("--cidr", "${it.v}/32") }
        val args = listOf("--port", port.toString()) + cidrs
        val r = runner.run("cf", args)
        emit(ProbeEvent.Finished("cf", r))
        return r.lines.mapNotNull { line ->
            val o = line.toJsonOrNull() ?: return@mapNotNull null
            val ip = o.optString("ip", "").ifEmpty { return@mapNotNull null }
            Edge(ip = IP(ip), ms = o.optInt("ms", -1), loss = o.optDouble("loss", 0.0))
        }
    }

    // ---- tls ----
    override suspend fun tls(targets: List<IP>, sni: String, opts: TlsOpts): Map<IP, TlsResult> {
        if (targets.isEmpty()) return emptyMap()
        val port = 443
        val targetStrs = targets.map { "${it.v}:$port" }
        val args = listOf("--sni", sni) + targetStrs
        val r = runner.run("tls", args)
        emit(ProbeEvent.Finished("tls", r))
        val out = linkedMapOf<IP, TlsResult>()
        for (line in r.lines) {
            val o = line.toJsonOrNull() ?: continue
            val target = o.optString("target", "")
            if (target.isEmpty()) continue
            val ip = IP(target.substringBefore(":"))
            val ms = o.optInt("ms", 0)
            val code = o.optString("r", "")
            out[ip] = when (code) {
                "hello", "open"      -> TlsResult.Ok(ms, fp = null)
                "alert"              -> TlsResult.SniRefused(ms)
                "tls_timeout", "timeout" -> TlsResult.Timeout(ms)
                "tls_reset", "reset" -> TlsResult.Reset(ms)
                else                 -> TlsResult.Timeout(ms)  // other / dns / refused — ناخدها كتفاصيل بعدين
            }
        }
        return out
    }

    // ---- quic ----
    override suspend fun quic(targets: List<IP>): Map<IP, Reach> {
        if (targets.isEmpty()) return emptyMap()
        val targetStrs = targets.map { "${it.v}:443" }
        val r = runner.run("quic", targetStrs)
        emit(ProbeEvent.Finished("quic", r))
        val out = linkedMapOf<IP, Reach>()
        for (line in r.lines) {
            val o = line.toJsonOrNull() ?: continue
            val target = o.optString("target", "")
            if (target.isEmpty()) continue
            val ip = IP(target.substringBefore(":"))
            out[ip] = when (o.optString("r", "")) {
                "open"            -> Reach.Open
                "closed", "reset" -> Reach.Closed
                "blocked"         -> Reach.Blocked
                else              -> Reach.Unknown
            }
        }
        return out
    }

    // ---- speed ----
    // snscan ما عندهاش command اسمه "speed" في الـv0.3.0 — بنرجّع 0.0 لحد ما
    // snscan v2 (feature flag snscan.v2.enabled) تضيف "speed". التفاصيل في rde-migration.md §1b.2.
    override suspend fun speed(target: IP, cfg: SpeedCfg): Mbps {
        emit(ProbeEvent.Skipped("speed", "أمر snscan speed غير متاح؛ iperf3 لا يزال مستخدماً"))
        return Mbps(0.0)
    }

    private fun emit(e: ProbeEvent) {
        events?.tryEmit(e)
    }

    private fun String.toJsonOrNull(): JSONObject? {
        val t = trim()
        if (!t.startsWith("{")) return null
        return runCatching { JSONObject(t) }.getOrNull()
    }
}

sealed class ProbeEvent {
    data class Finished(val command: String, val result: SnscanResult) : ProbeEvent()
    data class Skipped(val command: String, val reason: String) : ProbeEvent()
}
