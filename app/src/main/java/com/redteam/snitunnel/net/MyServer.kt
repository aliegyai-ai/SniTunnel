package com.redteam.snitunnel.net

import android.content.Context
import android.util.Base64
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.profile.AwgConf
import com.redteam.snitunnel.profile.CredentialsRepository
import com.redteam.snitunnel.profile.ProfileStore
import com.redteam.snitunnel.profile.ProtocolType
import com.redteam.snitunnel.profile.ServerCard
import com.redteam.snitunnel.profile.ServerCredentials
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.profile.withCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 2.74 «خادمي»: الخادم الخاص بعلي هو أساس التطبيق.
 *
 * - الربط مرة واحدة: عنوان IP + اسم المستخدم + كلمة المرور → دخول SSH مباشر (منفذ 22) →
 *   التطبيق بيضيف مفتاحه (نفس مفتاح اللوحة Ed25519) على الخادم، فمش هيحتاج كلمة المرور تاني.
 * - «اجلب الطرق من الخادم»: بيقرا بطاقة الخادم (make-card.sh) وإعداد Hysteria2 وإعداد AmneziaWG،
 *   ويعمل منهم الطرق كلها باسم يبدأ بـ [PREFIX]. لو اتمسحت أو باظت، الجلب بيرجّعها.
 * - الربط نفسه بيدخل في النسخة الاحتياطية (ملف my_server + مفتاح اللوحة في server_panel).
 *
 * مستكشف المسارات مالوش علاقة بالجزء ده (قرار علي 2026-12-16).
 */
object MyServer {
    private const val TAG = "MyServer"
    const val PREF = "my_server"
    const val PREFIX = "خادمي · "
    const val KEY_COMMENT = "snitunnel-app"

    data class State(
        val paired: Boolean = false,
        val ip: String = "",
        val user: String = "root",
        val domain: String = "",
        val pairedAt: Long = 0,
        val fetchedAt: Long = 0,
        val methods: Int = 0,
        val note: String = ""
    )

    data class Progress(val step: Int, val total: Int, val text: String)

    class Result(val ok: Boolean, val message: String, val methods: List<String> = emptyList(), val warnings: List<String> = emptyList(),
                 /** الخادم رفض كلمة المرور → التطبيق بيعرض «أمر الربط» */
                 val authRefused: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun load(ctx: Context): State {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val s = State(
            paired = p.getBoolean("paired", false),
            ip = p.getString("ip", "").orEmpty(),
            user = p.getString("user", "root").orEmpty().ifBlank { "root" },
            domain = p.getString("domain", "").orEmpty(),
            pairedAt = p.getLong("paired_at", 0),
            fetchedAt = p.getLong("fetched_at", 0),
            methods = p.getInt("methods", 0),
            note = p.getString("note", "").orEmpty()
        )
        _state.value = s
        SshLogin.reset()   // كمان بعد استعادة نسخة احتياطية
        return s
    }

    private fun save(ctx: Context, s: State, pass: String? = null) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().apply {
            putBoolean("paired", s.paired); putString("ip", s.ip); putString("user", s.user)
            putString("domain", s.domain); putLong("paired_at", s.pairedAt); putLong("fetched_at", s.fetchedAt)
            putInt("methods", s.methods); putString("note", s.note)
            if (pass != null) putString("pass", pass)
        }.apply()
        _state.value = s
        SshLogin.reset()
    }

    fun credId(ctx: Context): String? =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("cred_id", null)

    /** إلغاء الربط (مابيمسحش الطرق ولا المفتاح من الخادم) */
    fun unpair(ctx: Context) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply()
        _state.value = State()
        SshLogin.reset()
    }

    /** الطرق اللي اتعملت من الخادم */
    fun methods(ctx: Context): List<ServerProfile> =
        ProfileStore.get(ctx).profiles.value.filter { it.name.startsWith(PREFIX) }

    // ───────────────────────── الدخول ─────────────────────────

    /** IPv4 أو اسم نطاق بسيط */
    fun validAddress(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.contains(' ')) return false
        val parts = t.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }) return true
        return t.contains('.') && t.all { it.isLetterOrDigit() || it == '.' || it == '-' }
    }

    /**
     * بيفتح جلسة SSH للخادم: الأول مباشرة على منفذ 22، ولو فشل (والخادم مربوط من قبل)
     * بيجرّب طرق SSH المحفوظة اللي بتعدّي من Cloudflare (زي لوحة الخادم).
     */
    private class Opened(val sh: ServerShell?, val why: String, val authRefused: Boolean)

    private fun open(ctx: Context, ip: String, user: String, pass: String, allowRoutes: Boolean): Opened {
        val key = PanelKey.getOrCreate(ctx)
        val host = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("host_key", "").orEmpty()
        val tries = mutableListOf<Pair<String, ServerProfile>>()
        tries += "مباشرة (منفذ 22)" to ServerProfile(name = "direct", protocol = ProtocolType.SSH_DIRECT,
            plHost = ip.trim(), plPort = 22, hostKeyFingerprint = host)
        if (allowRoutes) {
            val book = AddressBook
            val best = book.hosts(ctx, 1).firstOrNull() ?: "www.speedtest.net"
            ProfileStore.get(ctx).profiles.value.filter { it.protocol.sshMode != null && it.protocol.implemented }.take(4).forEach { p ->
                tries += p.name to p.copy(
                    plProxy = if (book.isAuto(p.plProxy)) "$best:${p.plProxy.substringAfter(':', "").toIntOrNull() ?: 80}" else p.plProxy,
                    plHost = if (book.isAuto(p.plHost)) best else p.plHost)
            }
        }
        var last = "تعذّر الاتصال بالخادم."
        var auth = false
        for ((label, p) in tries) {
            val sh = ServerShell(p, user.trim(), pass, key)
            try {
                sh.connect()
                AppLog.i(TAG, "دخلت الخادم عن طريق: $label (مفتاح=${sh.viaKey})")
                return Opened(sh, label, false)
            } catch (e: Exception) {
                runCatching { sh.close() }
                val a = isAuth(e)
                if (a) auth = true
                last = "$label: " + why(e, user.trim())
                AppLog.w(TAG, "فشل الدخول $label — ${e.message}")
            }
        }
        // 2.99.37 (#87): كل الطرق فشلت والنفق متصل ← من جوه النفق (عنوان الخادم:22، وبعدين 127.0.0.1:22 من الخادم نفسه)
        if (!auth && ServerShell.tunnelUp()) {
            for (t in listOf(ip.trim() to 22, "127.0.0.1" to 22)) {
                val sh = ServerShell(tries.first().second, user.trim(), pass, key, viaSocks = t)
                try {
                    sh.connect()
                    sh.viaTunnel = true
                    AppLog.i(TAG, "دخلت الخادم من داخل النفق ✓ (مفتاح=${sh.viaKey})")
                    return Opened(sh, "من داخل النفق", false)
                } catch (e: Exception) {
                    runCatching { sh.close() }
                    if (isAuth(e)) { auth = true; last = "من داخل النفق: " + why(e, user.trim()); break }
                    last += " — ومن داخل النفق: " + why(e, user.trim())
                    AppLog.w(TAG, "فشل الدخول من داخل النفق (${if (t.first == "127.0.0.1") "من الخادم نفسه" else "على عنوانه"}) — ${e.message}")
                }
            }
        }
        return Opened(null, last, auth)
    }

    private fun isAuth(e: Throwable): Boolean {
        val l = (e.message.orEmpty() + " " + e.cause?.message.orEmpty()).lowercase()
        return e is net.schmizz.sshj.userauth.UserAuthException || "exhausted available authentication" in l || "auth fail" in l
    }

    /** سبب الفشل بالفصحى (رسائل «خادمي» فقط؛ باقي التطبيق في 2.75) */
    private fun why(e: Throwable, user: String): String {
        val l = (e.message.orEmpty() + " " + e.cause?.message.orEmpty()).lowercase()
        return when {
            isAuth(e) -> if (user == "root") "رفض الخادم الدخول بكلمة المرور للحساب root." else "اسم المستخدم أو كلمة المرور غير صحيحة."
            "mismatch" in l -> "بصمة الخادم لا تطابق المحفوظة، فأُوقف الاتصال للأمان."
            e is java.net.UnknownHostException || "unable to resolve" in l -> "تعذّر العثور على العنوان. تحقّق من كتابته."
            "refused" in l -> "رفض الخادم الاتصال على المنفذ 22. قد تكون خدمة SSH متوقفة."
            "reset" in l || "broken pipe" in l -> "انقطع الاتصال في الطريق. قد تكون الشبكة تحجب SSH؛ جرّب على Wi-Fi."
            "unreachable" in l || "no route" in l -> "لا يوجد طريق إلى الخادم من هذه الشبكة."
            e is java.net.SocketTimeoutException || "timed out" in l || "timeout" in l -> "لم يردّ الخادم في المهلة. قد يكون المنفذ محجوباً على هذه الشبكة؛ جرّب على Wi-Fi."
            else -> ServerFail.of(e)
        }
    }

    /**
     * «أمر الربط»: سطر واحد يُلصق في Termux بعد الدخول للخادم — بيضيف مفتاح التطبيق مرة واحدة.
     * بعده التطبيق بيدخل بالمفتاح من غير كلمة المرور (الخادم يفضل مقفول قدام كلمات المرور).
     */
    fun keyCommand(ctx: Context): String {
        val kp = PanelKey.getOrCreate(ctx)
        val blob = PanelKey.publicBlob(kp)
        val line = "no-agent-forwarding,no-X11-forwarding ssh-ed25519 $blob $KEY_COMMENT"
        return "mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys && " +
            "(grep -qF '$blob $KEY_COMMENT' ~/.ssh/authorized_keys || echo '$line' >> ~/.ssh/authorized_keys) && echo SNITUNNEL_KEY_OK"
    }

    /** بيضيف مفتاح التطبيق على حساب المستخدم في الخادم (مرة واحدة) */
    private fun installKey(ctx: Context, sh: ServerShell): Boolean {
        val kp = PanelKey.getOrCreate(ctx)
        val blob = PanelKey.publicBlob(kp)
        val line = "no-agent-forwarding,no-X11-forwarding ssh-ed25519 $blob $KEY_COMMENT"
        val f = "\$HOME/.ssh/authorized_keys"
        val r = sh.exec("mkdir -p \$HOME/.ssh && chmod 700 \$HOME/.ssh && touch $f && chmod 600 $f && " +
            "(grep -qF '$blob $KEY_COMMENT' $f || echo '$line' >> $f) && echo KEY_OK")
        return "KEY_OK" in r.out
    }

    // ───────────────────────── الربط ─────────────────────────

    suspend fun pair(ctx: Context, ip: String, user: String, pass: String, onProgress: (Progress) -> Unit): Result =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val total = 6
            onProgress(Progress(1, total, "الاتصال بالخادم…"))
            val o = open(ctx, ip, user, pass, allowRoutes = false)
            val sh = o.sh
            if (sh == null) {
                ServerFail.record(ctx, "خادمي", "الربط", o.why)
                return@withContext if (o.authRefused) Result(false, "رفض الخادم الدخول بكلمة المرور. أضف مفتاح التطبيق إلى الخادم مرة واحدة باتباع الخطوات أدناه.", authRefused = true)
                else Result(false, hint(o.why))
            }
            try {
                if (sh.restricted) return@withContext Result(false, "هذا الحساب لا يملك صلاحية تنفيذ الأوامر. استخدم الحساب root.")
                onProgress(Progress(2, total, "تثبيت مفتاح التطبيق على الخادم…"))
                val keyOk = runCatching { installKey(ctx, sh) }.getOrDefault(false)
                ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putString("host_key", sh.fingerprint.orEmpty()).apply()
                val s = State(paired = true, ip = ip.trim(), user = user.trim(), pairedAt = System.currentTimeMillis(),
                    note = if (keyOk) "" else "لم يُثبَّت مفتاح التطبيق — ستُستخدم كلمة المرور")
                // كلمة المرور مابتتحفظش لو المفتاح اتثبّت
                save(ctx, s, pass = if (keyOk) "" else pass)
                val r = fetchWith(ctx, sh, user, pass, onProgress, startStep = 3, total = total)
                val warn = r.warnings + listOfNotNull(if (!keyOk) "لم يُثبَّت مفتاح التطبيق على الخادم؛ ستُطلب كلمة المرور عند الجلب مرة أخرى." else null)
                Result(r.ok, if (r.ok) "تم ربط خادمك ✓ — ${r.message}" else r.message, r.methods, warn)
            } finally { runCatching { sh.close() } }
        }

    /** «اجلب الطرق من الخادم» — بعد الربط */
    suspend fun fetch(ctx: Context, onProgress: (Progress) -> Unit): Result =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val s = load(ctx)
            if (!s.paired) return@withContext Result(false, "الخادم غير مربوط بعد.")
            val pass = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("pass", "").orEmpty()
            onProgress(Progress(1, 5, "الاتصال بالخادم…"))
            val o = open(ctx, s.ip, s.user, pass, allowRoutes = true)
            val sh = o.sh
            if (sh == null) {
                ServerFail.record(ctx, "خادمي", "الجلب", o.why)
                return@withContext if (o.authRefused) Result(false, "رفض الخادم مفتاح التطبيق. أضفه مرة أخرى باتباع الخطوات أدناه.", authRefused = true)
                else Result(false, hint(o.why))
            }
            try {
                if (!sh.viaKey) runCatching { installKey(ctx, sh) }
                fetchWith(ctx, sh, s.user, pass, onProgress, startStep = 2, total = 5)
            } finally { runCatching { sh.close() } }
        }

    private fun hint(why: String): String = "تعذّر الدخول إلى الخادم — $why"

    // ───────────────────────── الجلب ─────────────────────────

    private val LINK = Regex("snitunnel-card://[A-Za-z0-9_=-]+")

    private fun fetchWith(ctx: Context, sh: ServerShell, user: String, pass: String, onProgress: (Progress) -> Unit,
                          startStep: Int, total: Int): Result {
        val warnings = mutableListOf<String>()
        val st = load(ctx)
        var step = startStep

        // ١) بطاقة الخادم
        onProgress(Progress(step++, total, "قراءة بطاقة الخادم…"))
        val card: ServerCard? = run {
            val script = ctx.assets.open("make-card.sh").use { it.readBytes() }
            val b64 = Base64.encodeToString(script, Base64.NO_WRAP)
            val tmp = "/tmp/snitunnel-make-card.sh"
            val r = sh.execRoot("printf %s '$b64' | base64 -d > $tmp && bash $tmp; c=\$?; rm -f $tmp; exit \$c", 120)
            LINK.find(r.out)?.value?.let { ServerCard.parseLink(it) }.also {
                if (it == null) warnings += "بطاقة الخادم: " + (ServerFail.exec(r, timeoutSec = 120) ?: "لم يُخرج الخادم رابط البطاقة")
            }
        }

        // ٢) Hysteria2
        onProgress(Progress(step++, total, "قراءة إعداد Hysteria2…"))
        val hy = runCatching {
            val o = sh.execRoot(
                "c=/etc/hysteria/config.yaml; [ -f \$c ] || exit 3; " +
                "echo PW=\$(grep -A3 '^auth:' \$c | sed -n 's/^ *password: *//p' | head -1); " +
                "echo PIN=\$(openssl x509 -in /etc/hysteria/cert.pem -noout -fingerprint -sha256 2>/dev/null | cut -d= -f2); " +
                "echo HOP=\$(systemctl cat hy2-hop 2>/dev/null | sed -n 's/^ExecStart=.* \\([0-9]*:[0-9]*\\).*/\\1/p' | head -1 | tr : -); " +
                "echo ACT=\$(systemctl is-active hysteria-server 2>/dev/null)")
            if (o.code == 3) null else {
                val m = o.out.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1).trim() } }.toMap()
                if (m["PW"].isNullOrBlank()) null else m
            }
        }.getOrNull()
        if (hy == null) warnings += "Hysteria2 غير مثبّت على الخادم."
        else if (hy["ACT"] != "active") warnings += "خدمة Hysteria2 متوقفة على الخادم (${hy["ACT"]})."

        // ٣) AmneziaWG
        onProgress(Progress(step++, total, "قراءة إعداد AmneziaWG…"))
        val awg = runCatching {
            val c = sh.execRoot("cat ${AwgFetch.CLIENT_PATH} 2>/dev/null")
            if (c.code == 0 && AwgConf.looksLike(c.out)) AwgConf.parse(c.out) else null
        }.getOrNull()
        if (awg == null) warnings += "إعداد AmneziaWG غير موجود على الخادم."

        // ٤) بيانات الخادم + الطرق
        onProgress(Progress(step, total, "إنشاء الطرق…"))
        val repo = CredentialsRepository(ctx)
        val all = repo.loadAll()
        val ip = st.ip.ifBlank { card?.ip.orEmpty() }
        val old = credId(ctx)?.let { id -> all.firstOrNull { it.id == id } }
            ?: all.firstOrNull { it.serverIp == ip && ip.isNotBlank() }
            ?: card?.let { c -> all.firstOrNull { it.domain.equals(c.domain, true) } }
        var cred = (old ?: ServerCredentials(name = "خادمي", domain = card?.domain.orEmpty(), serverIp = ip))
        if (card != null) cred = cred.withCard(card)
        cred = cred.copy(
            serverIp = cred.serverIp.ifBlank { ip },
            sshUser = cred.sshUser.ifBlank { user },
            sshPass = cred.sshPass.ifBlank { pass },
            hostKey = cred.hostKey.ifBlank { sh.fingerprint.orEmpty() },
            hyPassword = hy?.get("PW") ?: cred.hyPassword,
            hyPin = hy?.get("PIN")?.takeIf { it.isNotBlank() } ?: cred.hyPin,
            hyHop = hy?.get("HOP")?.takeIf { it.isNotBlank() } ?: cred.hyHop)
        repo.upsert(cred)
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("cred_id", cred.id).apply()

        val built = build(cred, card, hy != null, awg)
        val store = ProfileStore.get(ctx)
        val existing = store.profiles.value.filter { it.name.startsWith(PREFIX) }
        built.forEach { p ->
            val same = existing.firstOrNull { it.name == p.name }
            store.upsert(if (same != null) p.copy(id = same.id) else p)
        }
        // الطرق اللي اختفت من الخادم بتتشال
        existing.filter { e -> built.none { it.name == e.name } }.forEach { store.delete(it.id) }
        if (store.activeId.value == null || store.get(store.activeId.value ?: "") == null)
            built.firstOrNull()?.let { b -> store.profiles.value.firstOrNull { it.name == b.name }?.let { store.setActive(it.id) } }

        save(ctx, st.copy(paired = true, ip = cred.serverIp, domain = cred.domain, fetchedAt = System.currentTimeMillis(),
            methods = built.size, note = ""))
        AppLog.i(TAG, "جُلبت ${built.size} طريقة من الخادم" + if (warnings.isNotEmpty()) " — ملاحظات: ${warnings.joinToString(" | ")}" else "")
        return if (built.isEmpty()) Result(false, "لم يُعثر على أي طريقة على الخادم.", emptyList(), warnings)
        else Result(true, "تم جلب ${built.size} طريقة.", built.map { it.name.removePrefix(PREFIX) }, warnings)
    }

    /**
     * 2.99.8: الطرق اللي اتجلبت قبل 2.99.8 مافيهاش «XHTTP · HTTP/3» — بتتضاف من «XHTTP · TLS» الموجودة (نفس البيانات +
     * alpn h3) من غير جلب جديد من الخادم (الخادم مش محتاج تغيير). بتتعمل مرة واحدة: لو الاسم موجود مابتتكررش.
     */
    fun addH3Variant(ctx: Context) {
        val store = ProfileStore.get(ctx)
        val all = store.profiles.value
        val name = PREFIX + "VLESS · XHTTP · HTTP/3"
        if (all.any { it.name == name }) return
        val x = all.firstOrNull { it.name == PREFIX + "VLESS · XHTTP · TLS" && it.vNetwork == "xhttp" && it.vAlpn.isBlank() } ?: return
        store.upsert(x.copy(id = java.util.UUID.randomUUID().toString(), name = name, vAlpn = "h3", vFragment = false, vSniMixed = false))
        AppLog.i(TAG, "أُضيفت طريقة «VLESS · XHTTP · HTTP/3» (عبر Cloudflare) من بيانات XHTTP الموجودة")
    }

    /** الطرق من بيانات الخادم (من غير تجربة — التجربة بالاتصال أو بمستكشف المسارات) */
    private fun build(cred: ServerCredentials, card: ServerCard?, hasHy: Boolean, awg: ServerProfile?): List<ServerProfile> {
        val out = mutableListOf<ServerProfile>()
        if (hasHy && cred.serverIp.isNotBlank()) out += ServerProfile(name = PREFIX + "Hysteria2", protocol = ProtocolType.HYSTERIA2,
            credId = cred.id, serverIp = cred.serverIp, hyServer = cred.serverIp, hyPort = 443,
            hyPassword = cred.hyPassword, hyPin = cred.hyPin, hyHop = cred.hyHop)
        if (awg != null) out += awg.copy(name = PREFIX + "AmneziaWG", credId = cred.id)
        if (card != null) {
            CardGen.xrayTemplates(cred, card, CardGen.Flags(cf443 = true, cf80 = false, direct = true, dns = false))
                .filter { !it.vFragment }
                .forEach { p ->
                    val net = when (p.vNetwork) { "xhttp" -> "XHTTP"; "ws" -> "WS"; else -> p.vNetwork.uppercase() }
                    val proto = if (p.protocol == ProtocolType.SHADOWSOCKS) "Shadowsocks" else p.protocol.label
                    // 2.99.8: XHTTP على HTTP/3 (عبر Cloudflare) اسمه مختلف عن XHTTP العادية
                    val sec = if (p.vAlpn.trim() == "h3") "HTTP/3" else "TLS"
                    out += p.copy(name = PREFIX + "$proto · $net · $sec", vServer = AddressBook.AUTO)
                }
            CardGen.realityTemplate(cred, card)?.let { out += it.copy(name = PREFIX + "VLESS · Reality") }
            if (card.ssh?.tls == true && cred.serverIp.isNotBlank() && cred.sshUser.isNotBlank())   // 2.99.55: كلمة المرور مش شرط — الدخول بالمفتاح
                out += ServerProfile(name = PREFIX + "SSH-TLS", protocol = ProtocolType.SSH_TLS, credId = cred.id,
                    serverIp = cred.serverIp, plHost = cred.serverIp, plPort = 443, plSni = card.domain,
                    username = cred.sshUser, password = cred.sshPass, hostKeyFingerprint = cred.hostKey,
                    plUdpgwPort = card.ssh.udpgw)
        }
        // كل طريقة لازم يبقى ليها رقم مختلف — القوالب كانت بتتنسخ من أصل واحد بنفس الرقم فكانت بتمسح بعض (2.74.2)
        return out.distinctBy { it.name }.map { it.copy(id = java.util.UUID.randomUUID().toString()) }
    }
}
