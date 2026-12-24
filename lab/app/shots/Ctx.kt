package shots
import java.lang.reflect.Proxy

/** Context وهمي: إعدادات في الذاكرة بس */
class Ctx : android.content.ContextWrapper(null) {
    val all = HashMap<String, HashMap<String, Any?>>()
    override fun getApplicationContext() = this
    // الشبكة من stubs/android (واي فاي شغّال)
    override fun getSystemServiceName(c: Class<*>) = c.name
    override fun getSystemService(n: String): Any? = if (n.endsWith("ConnectivityManager") || n == "connectivity") android.net.ConnectivityManager::class.java.getConstructor().newInstance() else null
    override fun getFilesDir() = java.io.File("files").apply { mkdirs() }
    override fun getSharedPreferences(n: String, m: Int): android.content.SharedPreferences {
        val d = all.getOrPut(n) { HashMap() }
        lateinit var ed: android.content.SharedPreferences.Editor
        ed = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(android.content.SharedPreferences.Editor::class.java)) { _, mm, a -> when {
            mm.name.startsWith("put") -> { d[a[0] as String] = a[1]; ed }; mm.name == "remove" -> { d.remove(a[0]); ed }; mm.name == "commit" -> true; mm.name == "apply" -> null; else -> ed } } as android.content.SharedPreferences.Editor
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(android.content.SharedPreferences::class.java)) { _, mm, a -> when (mm.name) {
            "edit" -> ed; "contains" -> d.containsKey(a[0]); "getAll" -> d; else -> if (mm.name.startsWith("get")) d[a[0]] ?: a[1] else null } } as android.content.SharedPreferences
    }
}
