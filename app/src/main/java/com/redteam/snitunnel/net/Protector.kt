package com.redteam.snitunnel.net

import java.net.DatagramSocket
import java.net.Socket

/**
 * بيعمل protect() للسوكيتات اللي بتتصل بالشبكة الحقيقية (مش جوه النفق)،
 * عشان ما تعملش loop لما الـ VPN يبقى شغال. VpnService عنده protect()
 * لنوعين: Socket وDatagramSocket، فالواجهة دي بتغطي الاتنين.
 */
interface Protector {
    fun protect(socket: Socket): Boolean
    fun protect(socket: DatagramSocket): Boolean
}
