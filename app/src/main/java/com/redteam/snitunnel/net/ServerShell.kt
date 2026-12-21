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
class ServerShell(
    private val p: ServerProfile, private val user: String, private val pass: String,
    /** مفتاح اللوحة (لو موجود بيتجرّب الأول) */
    private val key: java.security.KeyPair? = null,
    /**
     * 2.70 (الصيّاد): بدل الجسر، بيدخل على host:port من جوه النفق الشغّال (SOCKS المحلي 127.0.0.1:1080).
     * بيستخدم من [p] بصمة السيرفر بس.
     */
    private val viaSocks: Pair<String, Int>? = null,
    /** 2.99.44 (#94): اتصال TCP مباشر على host:port (منفذ محلي لنفق DNS مثلاً) — من غير جسر ولا SOCKS، وبصمة [p] بتتأكد */
    private val direct: Pair<String, Int>? = null
) : Closeable {
    companion object {
        const val TAG = "Shell"

        /** ترجمة أخطاء الدخول لرسالة مفهومة (2.72: الأسباب كلها في ServerFail) */
        fun explain(e: Throwable, user: String, triedKey: Boolean): String = ServerFail.connect(e, user, triedKey)

        /** 2.99.37: النفق متصل؟ (SOCKS المحلي 127.0.0.1:1080 شغّال) */
        fun tunnelUp(): Boolean = com.redteam.snitunnel.VpnStateHolder.status.value == com.redteam.snitunnel.VpnStatus.CONNECTED

        /** عنوان IP الخادم المباشر من الطرق المحفوظة (مش Cloudflare) — وجهة الدخول من جوه النفق. مابيتحفظش. */
        fun serverIp(ctx: android.content.Context, p: ServerProfile? = null): String? {
            val creds = com.redteam.snitunnel.profile.CredentialsRepository(ctx).loadAll()
            val all = listOfNotNull(p?.serverIp, p?.plHost) + creds.map { it.serverIp } +
                com.redteam.snitunnel.profile.ProfileStore.get(ctx).profiles.value.flatMap { listOf(it.serverIp, it.vServer, it.plHost) }
            return all.map { it.trim().substringBefore(':') }
                .firstOrNull { AddressPool.v4(it) != null && !AddressPool.isCloudflare(it) }
        }

        /**
         * 2.99.37 (#87): يفتح جلسة على الخادم — بطريق [p] نفسه الأول (زي الأول)، ولو فشل والنفق متصل
         * بيدخل من جوه النفق: IP الخادم:22، وبعدين 127.0.0.1:22 (النفق بيطلع من الخادم نفسه).
         * كده اللوحة والإعداد التلقائي شغّالين حتى لو عنوان الخادم محجوب على الشبكة. بيشتغل على thread خلفي.
         * لو كله فشل بيرمي استثناء رسالته مفهومة (ومن غير «جرّب من داخل النفق» لو جرّبناه فعلاً).
         */
        fun openSmart(ctx: android.content.Context, p: ServerProfile, user: String, pass: String,
                      key: java.security.KeyPair?, tag: String = TAG): ServerShell {
            val first = ServerShell(p, user, pass, key)
            val direct = try { first.connect(); return first } catch (e: Exception) { runCatching { first.close() }; e }
            if (direct is net.schmizz.sshj.userauth.UserAuthException || "mismatch" in direct.message.orEmpty().lowercase()) throw direct
            if (!tunnelUp()) throw direct
            AppLog.i(tag, "الدخول بطريق «${p.name}» فشل (${ServerFail.connect(direct, user, key != null)}) — جارٍ الدخول من داخل النفق")
            val targets = listOfNotNull(serverIp(ctx, p)?.let { it to 22 }, "127.0.0.1" to 22)
            var last: Exception = direct
            for (t in targets) {
                val sh = ServerShell(p, user, pass, key, viaSocks = t)
                try {
                    sh.connect()
                    sh.viaTunnel = true
                    AppLog.i(tag, "دخلت الخادم من داخل النفق ✓ (${if (t.first == "127.0.0.1") "من الخادم نفسه" else "على عنوانه"}:22)")
                    return sh
                } catch (e: Exception) {
                    runCatching { sh.close() }; last = e
                    if (e is net.schmizz.sshj.userauth.UserAuthException) throw e
                }
            }
            throw TunnelTriedException("الطريق المباشر: ${ServerFail.connect(direct, user, key != null)} — ومن داخل النفق: " +
                ServerFail.connect(last, user, key != null).replace(" جرّب من داخل النفق أو على واي فاي.", ""), last)
        }
    }

    /** 2.99.37: فشل حتى من جوه النفق — الرسالة جاهزة */
    class TunnelTriedException(msg: String, cause: Throwable) : Exception(msg, cause)

    /** 2.99.37: الجلسة دخلت من جوه النفق (مش بطريق الخادم المحفوظ) */
    var viaTunnel: Boolean = false

    /** المستخدم الفعلي على السيرفر (من id -un) */
    var whoami: String = ""
        private set
    /** الحساب اتقبل بس مالوش صلاحية تنفيذ أوامر (حساب نفق بس) */
    var restricted: Boolean = false
        private set
    /** دخل بالمفتاح ولا بالباسورد */
    var viaKey: Boolean = false
        private set

    data class Exec(val out: String, val code: Int?)

    /** بيقفل الجسر المحلي (Payload) */
    private var stopBridge: (() -> Unit)? = null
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
        require(viaSocks != null || direct != null || p.protocol.sshMode != null) { "Choose an SSH server | اختر خادم SSH" }
        require(user.isNotBlank() && (pass.isNotBlank() || key != null)) { "SSH username/password missing | بيانات الدخول غير موجودة" }
        val port: Int
        if (viaSocks != null) {
            port = viaSocks.second
        } else if (direct != null) {
            port = direct.second
        } else {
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
            port = b.start()
            stopBridge = { b.stop() }
        }
        CryptoInit.ensure()   // أندرويد فيه BC ناقص (من غير X25519) — لازم نبدّله قبل أي SSH حتى لو النفق ماشتغلش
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
        if (viaSocks != null) c.socketFactory = object : javax.net.SocketFactory() {
            private fun s() = Socket(java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", 1080)))
            override fun createSocket(): Socket = s()
            override fun createSocket(h: String?, pt: Int): Socket = s().apply { connect(java.net.InetSocketAddress(h, pt)) }
            override fun createSocket(h: String?, pt: Int, la: java.net.InetAddress?, lp: Int): Socket = createSocket(h, pt)
            override fun createSocket(h: java.net.InetAddress?, pt: Int): Socket = s().apply { connect(java.net.InetSocketAddress(h, pt)) }
            override fun createSocket(h: java.net.InetAddress?, pt: Int, la: java.net.InetAddress?, lp: Int): Socket = createSocket(h, pt)
        }
        try {
            c.connect(viaSocks?.first ?: direct?.first ?: "127.0.0.1", port)
            c.connection.keepAlive.keepAliveInterval = 15
            var ok = false
            if (key != null) {
                ok = runCatching { c.authPublickey(user, net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper(key)) }.isSuccess
                viaKey = ok
            }
            if (!ok) {
                if (pass.isBlank()) throw net.schmizz.sshj.userauth.UserAuthException("Exhausted available authentication methods")
                c.authPassword(user, pass)
            }
        } catch (e: Exception) {
            runCatching { c.disconnect() }; runCatching { stopBridge?.invoke() }; stopBridge = null
            if (e is net.schmizz.sshj.transport.TransportException && fingerprint != null && expected.isNotEmpty() && fingerprint != expected)
                throw IllegalStateException("Host key mismatch | بصمة الخادم لا تطابق المحفوظة — تم إيقاف الاتصال للأمان")
            throw e
        }
        client = c
        val id = runCatching { exec("id -un; id -u").out.lines().map { it.trim() }.filter { it.isNotEmpty() } }.getOrDefault(emptyList())
        val uid = id.lastOrNull()?.toIntOrNull()
        restricted = uid == null
        whoami = if (uid != null) id.firstOrNull().orEmpty() else user
        isRoot = uid == 0
        AppLog.i(TAG, "متصل بالخادم كـ $whoami (root=$isRoot key=$viaKey restricted=$restricted)")
    }

    /**
     * 2.99.44 (#94): سرعة الطريق نفسه من غير أي خدمة برّه: تنزيل [down] بايت عشوائي من الخادم (head -c من /dev/urandom)
     * ورفع [up] بايت لـ cat. بيرجّع المدة بالمللي ثانية لكل اتجاه (null = ماخلصش في الوقت).
     */
    fun throughput(down: Int, up: Int, timeoutSec: Long = 60): Pair<Long?, Long?> {
        val c = client ?: throw IllegalStateException("not connected")
        val deadline = System.currentTimeMillis() + timeoutSec * 1000
        fun left() = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
        var downMs: Long? = null
        var upMs: Long? = null
        if (down > 0) c.startSession().use { s ->
            val t = System.currentTimeMillis()
            val cmd = s.exec("head -c $down /dev/urandom")
            val buf = ByteArray(16384); var got = 0L
            val input = cmd.inputStream
            while (got < down && System.currentTimeMillis() < deadline) {
                val n = input.read(buf); if (n < 0) break; got += n
            }
            if (got >= down) downMs = System.currentTimeMillis() - t
            runCatching { cmd.join(left(), java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
        if (up > 0 && System.currentTimeMillis() < deadline) c.startSession().use { s ->
            val cmd = s.exec("cat >/dev/null; echo done")
            val t = System.currentTimeMillis()
            val rnd = java.util.Random(); val buf = ByteArray(16384); var sent = 0
            val out = cmd.outputStream
            while (sent < up && System.currentTimeMillis() < deadline) {
                rnd.nextBytes(buf); val n = minOf(buf.size, up - sent); out.write(buf, 0, n); sent += n
            }
            out.flush(); out.close()
            val reply = runCatching {
                val r = cmd.inputStream.bufferedReader()
                r.readLine()
            }.getOrNull()
            if (sent >= up && reply?.trim() == "done") upMs = System.currentTimeMillis() - t
            runCatching { cmd.join(left(), java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
        return downMs to upMs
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

    /**
     * 2.71: يفتح منفذ محلي على الموبايل (127.0.0.1) متحوّل لـ 127.0.0.1:[remotePort] على السيرفر من جوه جلسة SSH دي
     * (زي ssh -L). بيرجّع المنفذ المحلي وحاجة تقفله. لـ iperf3.
     */
    fun forwardLocal(remotePort: Int): Pair<Int, Closeable> {
        val c = client ?: throw IllegalStateException("Not connected")
        val ss = java.net.ServerSocket()
        ss.reuseAddress = true
        ss.bind(java.net.InetSocketAddress("127.0.0.1", 0))
        val params = net.schmizz.sshj.connection.channel.direct.Parameters("127.0.0.1", ss.localPort, "127.0.0.1", remotePort)
        val fwd = c.newLocalPortForwarder(params, ss)
        Thread { runCatching { fwd.listen() } }.apply { isDaemon = true; start() }
        return ss.localPort to Closeable { runCatching { ss.close() } }   // قفل السوكت بيوقّف listen()
    }

    /** 2.71: بيكتب [data] في ملف على السيرفر (cat > path) — لـ /tmp عادةً، وبعدين execRoot ينقله */
    fun putFile(path: String, data: ByteArray, timeoutSec: Long = 120): Boolean {
        val c = client ?: throw IllegalStateException("Not connected")
        c.startSession().use { s ->
            val command = s.exec("cat > ${quote(path)}")
            command.outputStream.use { o -> o.write(data); o.flush() }
            command.join(timeoutSec, TimeUnit.SECONDS)
            return command.exitStatus == 0
        }
    }

    /** أمر بصلاحيات root (sudo -n لو المستخدم مش root) */
    fun execRoot(cmd: String, timeoutSec: Long = 25): Exec =
        exec(if (isRoot) cmd else "sudo -n sh -c ${quote(cmd)}", timeoutSec)

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    override fun close() {
        runCatching { client?.disconnect() }
        client = null
        runCatching { stopBridge?.invoke() }
        stopBridge = null
    }
}

/** تحليل ناتج أوامر لوحة السيرفر */
object ServerPanel {
    /** الخدمات اللي تهم النفق */
    /**
     * اكتشاف الخدمات لوحده: أي خدمة ماسكة منفذ شبكة + أي خدمة فاشلة + الأسماء المعروفة،
     * من غير خدمات النظام العادية. (§ = علامة الدولار في shell)
     */
    val SERVICES_CMD = """{ systemctl list-units --type=service --state=failed --no-legend --plain 2>/dev/null | awk '{print §1}'; \
for p in §(ss -Hltnup 2>/dev/null | grep -o 'pid=[0-9]*' | cut -d= -f2 | sort -u); do grep -o '/system.slice/[^/]*\.service' /proc/§p/cgroup 2>/dev/null | head -1 | sed 's#.*/##'; done; \
systemctl list-unit-files --type=service --no-legend 2>/dev/null | awk '{print §1}' | grep -E '^(xray|ws80|nginx|caddy|ssh|sshd|badvpn|udpgw|dnstt|hev|stunnel|shadowsocks|ss-server|sslocal|goose|masterdns|pingtunnel)'; } \
| grep '\.service§' | grep -vE '^(systemd-|dbus|cron|rsyslog|polkit|snapd|getty|serial-getty|user@|ModemManager|networkd-dispatcher|unattended-upgrades|multipathd|udisks2|accounts-daemon|packagekit|chrony|qemu-guest|apport|irqbalance|thermald|fwupd|setvbuf|plymouth|keyboard-setup|console-setup)' \
| sort -u | while read u; do echo "§u §(systemctl is-active §u 2>/dev/null) §(systemctl show -p ActiveEnterTimestamp --value §u 2>/dev/null)"; done""".replace("§", "${'$'}")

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
