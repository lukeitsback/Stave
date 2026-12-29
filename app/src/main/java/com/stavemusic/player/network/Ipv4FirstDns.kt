package com.stavemusic.player.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Keeps IPv6 available as a fallback, but avoids long connection stalls on networks whose
 * advertised IPv6 route cannot actually reach some music and artwork CDNs.
 */
object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        Dns.SYSTEM.lookup(hostname).sortedBy { address ->
            if (address is Inet4Address) 0 else 1
        }
}
