/** One <كلاس> <تجارب بمسافات أو فاضي = الكل> */
object One { @JvmStatic fun main(a: Array<String>) { var bad = 0; val c = Class.forName(a[0])
    val all = c.methods.filter { it.isAnnotationPresent(org.junit.Test::class.java) }.map { it.name }.sorted()
    for (m in a.getOrElse(1) { "" }.split(' ').filter { it.isNotEmpty() }.ifEmpty { all }) {
        val r = org.junit.runner.JUnitCore().run(org.junit.runner.Request.method(c, m)); println((if (r.wasSuccessful()) "✔ نجح " else "✖ فشل ") + m + " · ${r.runTime / 1000.0}s")
        r.failures.forEach { bad++; println("   " + it.trace.lines().take(12).joinToString("\n   ")) } }
    println("===== ${if (bad == 0) "كله نجح" else "فشل $bad"}"); System.exit(minOf(bad, 100)) } }
