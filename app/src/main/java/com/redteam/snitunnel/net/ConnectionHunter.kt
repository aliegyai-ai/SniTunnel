package com.redteam.snitunnel.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.NetworkMemory
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerGroups
import com.redteam.snitunnel.profile.ServerProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

/**
 * الصيّاد: «دوّر لحد ما يشتغل» لسيرفر واحد.
 *
 * بيجرّب تركيبات (طريقة × عنوان × بورت) بترتيب ذكي، وكل تركيبة بتعدّي على 3 مراحل من الأرخص للأغلى:
 *   1) فتح البورت (TCP)   2) المصافحة (TLS/WebSocket/XHTTP)   3) اتصال كامل + صفحة HTTPS حقيقية من جوه النفق
 * بيقف بس لما المرحلة 3 تنجح، أو لما المستخدم يوقفه، أو لما يوصل لحد الاستهلاك ويسأل.
 * التركيبة الناجحة بتتحفظ لكل شبكة لوحدها، وبتتحط في طريقة «Hunter · الشبكة» وتبقى النشطة.
 *
 * 2.53: طرق Xray اللي بتعدّي عبر Cloudflare (VLESS / Trojan / VMess — WebSocket وXHTTP وغيرهم).
 */
object ConnectionHunter {

    data class Attempt(val label: String, val stage: Int, val ok: Boolean, val note: String = "")

    data class State(
        val running: Boolean = false,
        val serverKey: String = "",
        val net: String = "",
        val round: Int = 0,
        val tried: Int = 0,
        val passed1: Int = 0,
        val passed2: Int = 0,
        val bytes: Long = 0,
        val status: String = "",
        val recent: List<Attempt> = emptyList(),
        val winner: String? = null,
        val budgetHit: Boolean = false,
        val error: String? = null
    )

    const val HUNTER_PREFIX = "⚡ Hunter"
    const val BUDGET_BYTES = 50L * 1024 * 1024

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    private val TLS_PORTS = listOf(443, 2053, 2083, 2087, 2096, 8443)
    private val PLAIN_PORTS = listOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
    private const val PER_ROUND = 60
    private const val PARALLEL = 4
    private val WAITS = longArrayOf(10_000, 30_000, 60_000, 300_000)
    // تقدير تقريبي للاستهلاك (بايت) لكل مرحلة
    private const val COST_TCP = 400L
    private const val COST_PROBE = 6_000L
    private const val COST_FULL = 60_000L
    private const val PREF = "conn_hunter"

    private data class Cand(val base: ServerProfile, val host: String, val port: Int, val why: String) {
        val label get() = "${base.protocol.label} · $host:$port"
    }

    /** الطرق اللي الصيّاد يقدر يدوّر لها في الإصدار ده */
    fun eligible(p: ServerProfile): Boolean =
        (p.protocol == ProtocolType.VLESS || p.protocol == ProtocolType.TROJAN || p.protocol == ProtocolType.VMESS) &&
            !p.vSecurity.equals("reality", true) && !p.name.startsWith(HUNTER_PREFIX)

    fun isRunning() = job?.isActive == true

    fun stop() {
        job?.cancel(); job = null
        _state.value = _state.value.copy(running = false, status = "اتوقف")
    }

    /** [budgetBytes]: حد الاستهلاك — لما يتعدّى الصيّاد بيقف ويسأل (المتابعة بتزوّد الحد) */
    fun start(ctx: Context, serverKey: String, budgetBytes: Long = BUDGET_BYTES) {
        if (isRunning()) return
        val app = ctx.applicationContext
        ServerTester.appContext = app
        ServerTester.nativeLibDir = app.applicationInfo.nativeLibraryDir
        val carried = if (_state.value.serverKey == serverKey && _state.value.budgetHit) _state.value.bytes else 0L
        _state.value = State(running = true, serverKey = serverKey, bytes = carried, status = "بيجهّز…")
        job = scope.launch {
            try { hunt(app, serverKey, carried + budgetBytes) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                AppLog.e("Hunter", "الصيّاد وقع", e)
                _state.value = _state.value.copy(running = false, error = e.message ?: e.toString())
            }
        }
    }

    private fun update(f: (State) -> State) { synchronized(this) { _state.value = f(_state.value) } }

    private fun push(a: Attempt) = update { s -> s.copy(recent = (listOf(a) + s.recent).take(6)) }

    private suspend fun hunt(app: Context, serverKey: String, budget: Long) {
        val store = ProfileStore.get(app)
        val group = ServerGroups.group(store.profiles.value, CredentialsRepository(app).loadAll())
            .firstOrNull { it.key == serverKey }
        val bases = group?.profiles.orEmpty().filter(::eligible)
        if (bases.isEmpty()) {
            update { it.copy(running = false, error = "لا توجد طريقة VLESS أو Trojan أو VMess عبر Cloudflare في هذا السيرفر. شغّل Auto Setup أولاً.") }
            return
        }
        AppLog.i("Hunter", "بدأ الصيّاد لـ ${group!!.name}: ${bases.size} طريقة أساس")
        val triedThisNet = HashSet<String>()
        var lastNet = ""
        var round = 0
        while (currentCoroutineContext().isActive) {
            if (!online(app)) {
                update { it.copy(status = "لا يوجد اتصال بالإنترنت — في الانتظار") }
                delay(10_000); continue
            }
            val (netKey, netLabel) = NetworkMemory.current(app)
            if (netKey != lastNet) { triedThisNet.clear(); lastNet = netKey; round = 0 }
            round++
            update { it.copy(net = netLabel, round = round, status = "الجولة $round على $netLabel") }

            var cands = plan(app, bases, netKey, triedThisNet)
            if (cands.isEmpty()) { triedThisNet.clear(); cands = plan(app, bases, netKey, triedThisNet) }
            var winner: Cand? = null
            for (batch in cands.chunked(PARALLEL)) {
                if (!currentCoroutineContext().isActive) return
                if (_state.value.bytes >= budget) {
                    update { it.copy(running = false, budgetHit = true,
                        status = "وصل لحد الاستهلاك (${_state.value.bytes / (1024 * 1024)} ميجا) — اضغط متابعة لو عايز يكمّل") }
                    AppLog.w("Hunter", "وقف عند حد الاستهلاك")
                    return
                }
                batch.forEach { triedThisNet += key(it) }
                val results = coroutineScope { batch.map { c -> async { c to tryCand(app, c, netKey) } }.awaitAll() }
                winner = results.firstOrNull { it.second }?.first
                if (winner != null) break
            }
            val w = winner
            if (w != null) {
                win(app, serverKey, w, netKey, netLabel)
                return
            }
            val wait = WAITS[minOf(round - 1, WAITS.size - 1)]
            update { it.copy(status = "الجولة $round خلصت من غير نجاح — هيعيد بعد ${wait / 1000} ثانية") }
            AppLog.i("Hunter", "الجولة $round خلصت (${cands.size} تركيبة) — انتظار ${wait / 1000}s")
            delay(wait)
        }
    }

    private fun key(c: Cand) = "${c.base.id}|${c.host}|${c.port}"

    private fun online(app: Context): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        return cm.activeNetwork != null
    }

    /** المراحل التلاتة لتركيبة واحدة — true لو المرحلة 3 نجحت */
    private suspend fun tryCand(app: Context, c: Cand, netKey: String): Boolean {
        val b = c.base
        update { it.copy(tried = it.tried + 1, bytes = it.bytes + COST_TCP) }
        // 1) البورت
        if (AddressPool.check(c.host, c.port, 1500) == null) {
            portStat(app, netKey, c.port, false)
            HunterMemory(app).update(netKey, listOf(c.host to false))
            push(Attempt(c.label, 1, false, "البورت لم يرد")); return false
        }
        update { it.copy(passed1 = it.passed1 + 1, bytes = it.bytes + COST_PROBE) }
        // 2) المصافحة
        val path = when (b.protocol) { ProtocolType.TROJAN -> b.vPath.ifBlank { "/trojan" }; ProtocolType.VMESS -> b.vPath.ifBlank { "/" }; else -> b.vPath.ifBlank { "/vless" } }
        val sni = b.vSni.ifBlank { b.vHost }
        val verify = AddressPool.probeFor(b.vNetwork, b.vSecurity, b.vHost, path, sni)
        if (verify != null && AddressPool.check(c.host, c.port, 3500, verify) == null) {
            portStat(app, netKey, c.port, false)
            HunterMemory(app).update(netKey, listOf(c.host to false))
            push(Attempt(c.label, 2, false, "المصافحة فشلت")); return false
        }
        portStat(app, netKey, c.port, true)
        HunterMemory(app).update(netKey, listOf(c.host to true))
        update { it.copy(passed2 = it.passed2 + 1, bytes = it.bytes + COST_FULL) }
        // 3) اتصال كامل + صفحة حقيقية
        val r = ServerTester.test(b.copy(vServer = c.host, vPort = c.port, backupAddresses = ""))
        AddressBook.record(app, c.host, r.ok, ms = r.totalMs.takeIf { r.ok }, port = c.port)
        if (r.ok) HunterMemory(app).update(netKey, emptyList(), real = listOf(c.host))
        push(Attempt(c.label, 3, r.ok, if (r.ok) "${r.totalMs} ms" else r.summary))
        return r.ok
    }

    /** ترتيب التركيبات: اللي نجح هنا ← جيرانه ← دفتر العناوين ← عينة متوازنة من Cloudflare */
    private fun plan(app: Context, bases: List<ServerProfile>, netKey: String, tried: Set<String>): List<Cand> {
        val rnd = Random()
        val hm = HunterMemory(app)
        val dead = hm.dead(netKey)
        val hosts = LinkedHashMap<String, String>()
        fun add(h: String, why: String) {
            val t = h.trim()
            if (t.isBlank() || AddressBook.isAuto(t)) return
            if (AddressPool.v4(t) != null && HuntPlanner.key24(t) in dead) return
            hosts.putIfAbsent(t, why)
        }
        winners(app, netKey).forEach { add(it.optString("host"), "نجح هنا قبل كده") }
        bases.forEach { add(it.vServer, "عنوان الطريقة") }
        val book = runCatching {
            AddressBook.ranked(app, netKey).filter { AddressBook.health(it, netKey).rank >= AddressBook.Health.OTHER_NET.rank }.map { it.host }
        }.getOrDefault(emptyList())
        book.take(12).forEach { add(it, "دفتر العناوين") }
        hm.good(netKey).take(6).forEach { sub ->
            HuntPlanner.neighbors("$sub.1", n24 = 3, n20 = 2, n16 = 1, rnd = rnd).forEach { (ip, why) -> add(ip, why) }
        }
        HuntPlanner.balanced(24, avoid = dead, rnd = rnd).forEach { add(it, "عينة Cloudflare") }

        val goodPorts = portRank(app, netKey)
        val out = ArrayList<Cand>()
        for (b in bases) {
            val tls = b.vSecurity.equals("tls", true)
            val ports = (listOf(b.vPort) + (if (tls) TLS_PORTS else PLAIN_PORTS)).distinct()
                .sortedByDescending { goodPorts[it] ?: 0 }
                .filter { (goodPorts[it] ?: 0) > -3 || rnd.nextInt(5) == 0 }   // البورتات المقفولة هنا: عينة صغيرة بس
            for ((h, why) in hosts) for (p in ports) out += Cand(b, h, p, why)
        }
        // اللي نجح قبل كده الأول، وبعده الباقي بترتيبه (العنوان أهم من البورت)
        val w = winners(app, netKey).map { "${it.optString("base")}|${it.optString("host")}|${it.optInt("port")}" }.toSet()
        return out.filter { key(it) !in tried }
            .sortedByDescending { if (key(it) in w) 1 else 0 }
            .take(PER_ROUND)
    }

    // ---------- الذاكرة ----------

    private fun sp(app: Context) = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun winners(app: Context, netKey: String): List<JSONObject> = runCatching {
        val a = JSONArray(sp(app).getString("win_$netKey", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    /** نقاط البورت على الشبكة: +1 لكل نجاح، −1 لكل فشل (بين −5 و+5) */
    private fun portRank(app: Context, netKey: String): Map<Int, Int> = runCatching {
        val o = JSONObject(sp(app).getString("ports_$netKey", "{}") ?: "{}")
        o.keys().asSequence().associate { it.toInt() to o.getInt(it) }
    }.getOrDefault(emptyMap())

    @Synchronized
    private fun portStat(app: Context, netKey: String, port: Int, ok: Boolean) {
        val m = portRank(app, netKey).toMutableMap()
        m[port] = ((m[port] ?: 0) + if (ok) 1 else -1).coerceIn(-5, 5)
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k.toString(), v) }
        sp(app).edit().putString("ports_$netKey", o.toString()).apply()
    }

    private fun win(app: Context, serverKey: String, c: Cand, netKey: String, netLabel: String) {
        // 1) ذاكرة الشبكة
        val list = winners(app, netKey).filterNot { it.optString("host") == c.host && it.optInt("port") == c.port }
        val entry = JSONObject().put("base", c.base.id).put("host", c.host).put("port", c.port).put("at", System.currentTimeMillis())
        val arr = JSONArray(); (listOf(entry) + list).take(8).forEach { arr.put(it) }
        sp(app).edit().putString("win_$netKey", arr.toString()).apply()

        // 2) طريقة «Hunter · الشبكة» واحدة لكل سيرفر وشبكة — بتتحدّث كل مرة بدل ما تتكرر
        val store = ProfileStore.get(app)
        val idKey = "pid_${serverKey}_$netKey"
        val id = sp(app).getString(idKey, null)?.takeIf { store.get(it) != null } ?: java.util.UUID.randomUUID().toString()
        val credId = if (serverKey == ServerGroups.OTHER) c.base.credId else serverKey
        val p = c.base.copy(id = id, name = "$HUNTER_PREFIX · $netLabel", vServer = c.host, vPort = c.port,
            backupAddresses = "", credId = credId)
        store.upsert(p)
        store.setActive(p.id)
        sp(app).edit().putString(idKey, p.id).apply()
        AppLog.i("Hunter", "✅ لقى تركيبة شغالة على $netLabel: ${c.label} (${c.why})")
        update { it.copy(running = false, winner = c.label, status = "✅ لقى تركيبة شغالة: ${c.label}") }

        // 3) يوصّل على طول لو إذن الـ VPN متاخد قبل كده
        if (VpnService.prepare(app) == null) {
            val i = Intent(app, com.redteam.snitunnel.vpn.SshVpnService::class.java).apply {
                action = com.redteam.snitunnel.vpn.SshVpnService.ACTION_CONNECT
                putExtra("profileJson", p.toJson().toString())
            }
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) app.startForegroundService(i)
                else app.startService(i)
            }.onFailure { AppLog.w("Hunter", "تعذّر بدء الاتصال تلقائياً", it) }
        }
    }
}
