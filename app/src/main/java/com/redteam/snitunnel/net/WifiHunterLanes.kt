package com.redteam.snitunnel.net

import com.redteam.snitunnel.profile.ServerProfile
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap

/**
 * الطرق في محرّك «السباق» ([Race]): Xray واحد فيه كل الطرق وكل طريق له منفذ، وAmneziaWG برنامج لوحده بيقوم في دوره
 * (نفس المفتاح ماينفعش يشتغل مرتين مع بعض). [profileOf] بيرجّع إعداد الطريق من اسمه.
 */
class WifiHunterLanes(private val busy: (ServerProfile) -> Boolean = { false }, private val profileOf: (String) -> ServerProfile?) : WifiLanes {
    private val sessions = ConcurrentHashMap<String, Race.Session>()
    @Volatile private var over = false

    override suspend fun prepare(ways: List<WifiWay>) {
        val new = ways.filter { !it.solo && !sessions.containsKey(it.id) }.mapNotNull { w -> profileOf(w.id)?.takeIf(Race::can)?.let { RaceLane(w.id, it) } }
        if (new.isNotEmpty()) start(new)
    }

    /** بيقيس السرعة، فالطرق بتطلع على الشبكة مباشرة من غير عدّاد (tap = false) */
    private suspend fun start(lanes: List<RaceLane>): Race.Session {
        val s = Race.open(lanes, tap = false)
        if (over) { s.close(); throw IOException("وقف") }
        lanes.forEach { sessions[it.id] = s }
        return s
    }

    override suspend fun open(w: WifiWay): Proxy = try {
        // النفق نفسه اتوصّل على AmneziaWG والقياس شغّال: محرّك تاني بنفس المفتاح بيقطعه
        if (w.solo && profileOf(w.id)?.let(busy) == true) throw IOException("AmneziaWG in use")
        val s = sessions[w.id] ?: start(listOf(RaceLane(w.id, profileOf(w.id) ?: throw IOException("no such way"))))
        if (!s.begin(w.id, HANDSHAKE_SEC) || s.port(w.id) == 0) throw IOException("lane did not open")
        ServerTester.socksProxy(s.port(w.id))
    } catch (e: java.util.concurrent.CancellationException) { throw e
    } catch (e: Exception) { throw e as? IOException ?: IOException(e.message, e) }

    /** طرق Xray مفتوحة ببلاش (مابتبعتش حاجة لوحدها)، فاللي بيتقفل هو AmneziaWG */
    override fun close(w: WifiWay) { if (w.solo) sessions.remove(w.id)?.let { it.release(w.id); it.close() } }

    /** المحرّك اللي كل طرقه خلصت بيتقفل (البحث العميق = عشرات الدفعات) */
    override fun retire(ways: List<WifiWay>) {
        val gone = ways.mapNotNull { sessions.remove(it.id) }.toSet()
        val used = sessions.values.toSet()
        gone.filter { it !in used }.forEach { it.close() }
    }

    fun closeAll() { over = true; sessions.values.toSet().forEach { it.close() }; sessions.clear() }

    private companion object { const val HANDSHAKE_SEC = 4 }
}
