import com.redteam.snitunnel.net.*
import java.io.*
import java.nio.*
import java.nio.channels.FileChannel
/** منظّم التطبيق نفسه (PaceLoop + PaceBrain) على hev الحقيقي في المعمل. P <ctl> <iface> <host> <port> [rate] [base] */
fun main(a: Array<String>) {
    val m = RandomAccessFile(a[0], "rw").channel.map(FileChannel.MapMode.READ_WRITE, 0, 24).order(ByteOrder.LITTLE_ENDIAN)
    val st = "/sys/class/net/${a[1]}/statistics/"; fun n(f: String) = File(st + f).readText().trim().toLong()
    val t0 = System.nanoTime(); var k = 0; var w0 = 0L; var h0 = 0L; var z0 = 0L
    val b = PaceBrain(a.getOrNull(4)?.toDouble() ?: 0.0, a.getOrNull(5)?.toInt() ?: 0)
    PaceLoop(b, TcpRtt(a[2], a[3].toInt()), { m.putLong(0, it) }, { longArrayOf(m.getLong(8), m.getLong(16), n("rx_bytes")) }, { n("tx_bytes") }) { x, on ->
        if (k++ % 4 == 0 || !on) { val w = n("tx_bytes"); val h = m.getLong(8); val z = System.nanoTime(); val d = (z - z0) / 8e3; println("%5.1f %-9s %.2f Mbps → %.2f زيادة %d أساس %d سلك %.2f hev %.2f انتظار %d".format((z - t0) / 1e9, x.state, x.rate * 8 / 1e6, m.getLong(0) * 8 / 1e6, x.bloat, x.base, (w - w0) / d, (h - h0) / d, m.getLong(16))); w0 = w; h0 = h; z0 = z } }
    Thread.sleep(600_000)
}
