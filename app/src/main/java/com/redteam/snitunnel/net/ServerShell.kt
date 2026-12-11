package com.redteam.snitunnel.net

import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.ServerProfile
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.io.Closeable
import java.net.DatagramSocket
import java.net.Socket
import java.security.PublicKey
import java.util.concurrent.TimeUnit

/**
 * جلسة SSH إدارية للسيرفر — بتعدّي من نفس طريق سيرفر SSH المحفوظ (Payload / TLS / Proxy عبر Cloudflare)،
 * فبتشتغل حتى لو IP السيرفر المباشر محجوب.
 */
class ServerShell(private val p: ServerProfile, private val user: String, private val pass: String) : Closeable {
    companion object { const val TAG = "Shell" }

    data class Exec(val out: String, val code: Int?)

    private var bridge: PayloadSshBridge? = null
    private var client: SSHClient? = null
    var fingerprint: String? = null
        private set
    /** null = root؛ غير كده بنستخدم sudo -n */
    var isRoot: Boolean = false
        private set

    private val noProtect = object : Protector {
        override fun protect(socket: Socket) = true
        override fun protect(socket: DatagramSocket) = true
    }

    val connected get() = client?.let { it.isConnected && it.isAuthenticated } == true

    fun connect() {
        require(p.protocol.sshMode != null) { "Choose an SSH server | اختر سيرفر SSH" }
        require(user.isNotBlank() && pass.isNotBlank()) { "SSH username/password missing | بيانات الدخول غير موجودة" }
        val b = PayloadSshBridge(
            host = p.plHost.trim(), port = p.plPort,
            proxy = if (p.protocol.usesProxy) p.plProxy.trim() else "",
            useProxy = p.protocol.usesProxy, usePayload = p.protocol.usesPayload,
            useTls = p.protocol.usesTls, sni = p.plSni.trim(), tlsVersion = p.plTlsVersion,
            payload = p.plPayload,
            proxyUser = if (p.plProxyAuth) p.plProxyUser.trim() else "",
            proxyPass = if (p.plProxyAuth) p.plProxyPass.trim() else "",
            protector = noProtect
        )
        val port = b.start()
        bridge = b
        val conf = DefaultConfig()
        conf.keepAliveProvider = net.schmizz.keepalive.KeepAliveProvider.KEEP_ALIVE
        val c = SSHClient(conf)
        c.connectTimeout = 20000
        c.timeout = 30000
        val expected = p.hostKeyFingerprint.trim()
        c.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String?, port: Int, key: PublicKey): Boolean {
                val fp = HostKeyFetcher.fingerprint(key)
                fingerprint = fp
                return expected.isEmpty() || fp == expected
            }
            override fun findExistingAlgorithms(hostname: String?, port: Int): MutableList<String> = mutableListOf()
        })
        try {
            c.connect("127.0.0.1", port)
            c.connection.keepAlive.keepAliveInterval = 15
            c.authPassword(user, pass)
        } catch (e: Exception) {
            runCatching { c.disconnect() }; b.stop(); bridge = null
            if (e is net.schmizz.sshj.transport.TransportException && fingerprint != null && expected.isNotEmpty() && fingerprint != expected)
                throw IllegalStateException("Host key mismatch | بصمة السيرفر لا تطابق المحفوظة — تم إيقاف الاتصال للأمان")
            throw e
        }
        client = c
        isRoot = exec("id -u").out.trim() == "0"
        AppLog.i(TAG, "متصل بالسيرفر كـ $user (root=$isRoot)")
    }

    /** ينفّذ أمر ويرجّع الناتج (stdout + stderr) وكود الخروج */
    fun exec(cmd: String, timeoutSec: Long = 25): Exec {
        val c = client ?: throw IllegalStateException("Not connected")
        c.startSession().use { s ->
            val command = s.exec(cmd)
            val out = command.inputStream.bufferedReader().readText()
            val err = command.errorStream.bufferedReader().readText()
            command.join(timeoutSec, TimeUnit.SECONDS)
            return Exec((out + err).trimEnd(), command.exitStatus)
        }
    }

    /** أمر بصلاحيات root (sudo -n لو المستخدم مش root) */
    fun execRoot(cmd: String, timeoutSec: Long = 25): Exec =
        exec(if (isRoot) cmd else "sudo -n sh -c ${quote(cmd)}", timeoutSec)

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    override fun close() {
        runCatching { client?.disconnect() }
        client = null
        runCatching { bridge?.stop() }
        bridge = null
    }
}

/** تحليل ناتج أوامر لوحة السيرفر */
object ServerPanel {
    /** الخدمات اللي تهم النفق */
    const val SERVICES_CMD = """for u in ${'$'}(systemctl list-unit-files --type=service --no-legend 2>/dev/null | awk '{print ${'$'}1}' | grep -E '^(xray|ws80|nginx|caddy|ssh|sshd|badvpn|udpgw|dnstt|hev|stunnel|shadowsocks|ss-server|sslocal)'); do echo "${'$'}u ${'$'}(systemctl is-active ${'$'}u 2>/dev/null) ${'$'}(systemctl show -p ActiveEnterTimestamp --value ${'$'}u 2>/dev/null)"; done"""

    const val METRICS_CMD = """IF=${'$'}(ip route show default 2>/dev/null | awk '{print ${'$'}5; exit}'); [ -z "${'$'}IF" ] && IF=${'$'}(ls /sys/class/net | grep -v '^lo${'$'}' | head -1); echo "IF=${'$'}IF"
echo "LOAD=${'$'}(cut -d' ' -f1-3 /proc/loadavg)"; echo "CPUS=${'$'}(nproc)"
head -1 /proc/stat | awk '{t=0; for(i=2;i<=NF;i++) t+=${'$'}i; print "CPU="t" "${'$'}5}'
free -m | awk 'NR==2{print "MEM="${'$'}3" "${'$'}2}'
df -h / | awk 'NR==2{print "DISK="${'$'}3"/"${'$'}2" ("${'$'}5")"}'
echo "UP=${'$'}(uptime -p 2>/dev/null)"
echo "CONN=${'$'}(ss -Htn state established 2>/dev/null | wc -l)"
grep -E "^ *${'$'}IF:" /proc/net/dev | sed 's/.*://' | awk '{print "NET="${'$'}1" "${'$'}9}'
command -v vnstat >/dev/null && vnstat --oneline 2>/dev/null | awk -F';' '{print "MONTH="${'$'}11}'"""

    data class Service(val name: String, val state: String, val since: String) {
        val active get() = state == "active"
    }

    data class Metrics(
        val load: String = "", val cpus: Int = 1, val cpuTotal: Long = 0, val cpuIdle: Long = 0,
        val memUsed: Long = 0, val memTotal: Long = 0, val disk: String = "", val uptime: String = "",
        val conns: Int = 0, val rx: Long = 0, val tx: Long = 0, val month: String = "", val at: Long = System.currentTimeMillis()
    )

    fun parseServices(out: String): List<Service> = out.lines().mapNotNull { l ->
        val parts = l.trim().split(" ", limit = 3)
        if (parts.size < 2 || !parts[0].endsWith(".service")) null
        else Service(parts[0].removeSuffix(".service"), parts[1], parts.getOrElse(2) { "" })
    }.sortedWith(compareBy({ it.active }, { it.name }))

    fun parseMetrics(out: String): Metrics {
        val m = out.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1).trim() } }.toMap()
        val cpu = m["CPU"]?.split(" ")
        val mem = m["MEM"]?.split(" ")
        val net = m["NET"]?.split(" ")
        return Metrics(
            load = m["LOAD"].orEmpty(), cpus = m["CPUS"]?.toIntOrNull() ?: 1,
            cpuTotal = cpu?.getOrNull(0)?.toLongOrNull() ?: 0, cpuIdle = cpu?.getOrNull(1)?.toLongOrNull() ?: 0,
            memUsed = mem?.getOrNull(0)?.toLongOrNull() ?: 0, memTotal = mem?.getOrNull(1)?.toLongOrNull() ?: 0,
            disk = m["DISK"].orEmpty(), uptime = m["UP"].orEmpty().removePrefix("up "),
            conns = m["CONN"]?.toIntOrNull() ?: 0,
            rx = net?.getOrNull(0)?.toLongOrNull() ?: 0, tx = net?.getOrNull(1)?.toLongOrNull() ?: 0,
            month = m["MONTH"].orEmpty()
        )
    }

    /** نسبة استخدام المعالج بين قراءتين */
    fun cpuPercent(a: Metrics, b: Metrics): Int? {
        val dt = b.cpuTotal - a.cpuTotal; val di = b.cpuIdle - a.cpuIdle
        return if (dt > 0) (100 * (dt - di) / dt).toInt().coerceIn(0, 100) else null
    }

    fun logsCmd(unit: String, errorsOnly: Boolean) =
        "journalctl -u $unit -n 60 --no-pager -o short-iso ${if (errorsOnly) "-p warning" else ""} 2>&1 | tail -n 60"

    /** إعادة التشغيل بتتأجل ثانيتين عشان الأمر يرجع الأول — لو الجلسة نفسها بتعدّي من الخدمة دي */
    fun restartCmd(unit: String) = "nohup sh -c 'sleep 2; systemctl restart $unit' >/dev/null 2>&1 &"

    /** خدمات بتشيل اتصالك الحالي — إعادة تشغيلها هتقطع النفق لحظياً */
    fun disruptive(unit: String) = unit.startsWith("ws80") || unit == "nginx" || unit.startsWith("ssh") || unit == "xray"
}
