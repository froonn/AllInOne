package org.froonn.all_in_one.feature.share.data

import java.net.Inet4Address
import java.net.NetworkInterface

object LocalAddressResolver {

    /**
     * Picks the best local IPv4 address for displaying a scannable guest web-share URL
     * (preferring Wi-Fi `wlan*`, then hotspot `swlan*`/`ap*`, then USB tether `rndis*`).
     */
    fun findPreferredLanIp(): String? {
        val candidates = mutableListOf<Pair<Int, String>>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return null

        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val name = iface.name.lowercase()
            if (name.startsWith("tun") || name.startsWith("wg") || name.startsWith("rmnet") || name.startsWith("ccmni")) {
                continue
            }

            val priority = when {
                name.startsWith("wlan") -> 1
                name.startsWith("swlan") || name.startsWith("ap") -> 2
                name.startsWith("rndis") || name.startsWith("usb") -> 3
                else -> 4
            }

            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    addr.hostAddress?.let { ip -> candidates += priority to ip }
                }
            }
        }

        return candidates.minByOrNull { it.first }?.second
    }
}
