package org.froonn.all_in_one.feature.bridge.network

import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class InterfaceKind(val wireName: String) {
    @SerialName("wifi")
    WIFI("wifi"),

    @SerialName("hotspot")
    HOTSPOT("hotspot"),

    @SerialName("usb_tether")
    USB_TETHER("usb_tether"),

    @SerialName("wireguard")
    WIREGUARD("wireguard"),

    @SerialName("other")
    OTHER("other"),
}

@Serializable
data class NetworkEndpoint(
    @SerialName("interface")
    val interfaceName: String,
    val address: String,
    val kind: InterfaceKind,
)

data class ScannedNetworkState(
    val wireGuardIp: String?,
    val localEndpoints: List<NetworkEndpoint>,
)

interface NetworkInterfaceScanner {
    fun scan(manualWireGuardIp: String? = null): ScannedNetworkState
}

class SystemNetworkInterfaceScanner : NetworkInterfaceScanner {

    override fun scan(manualWireGuardIp: String?): ScannedNetworkState {
        val discovered = mutableListOf<NetworkEndpoint>()

        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }
            .getOrNull()
            .orEmpty()

        for (iface in interfaces) {
            val isActive = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!isActive) continue

            val name = iface.name.orEmpty()
            val ipv4Addresses = iface.inetAddresses.toList()
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }

            for (addr in ipv4Addresses) {
                val host = addr.hostAddress ?: continue
                discovered += NetworkEndpoint(
                    interfaceName = name,
                    address = host,
                    kind = classifyInterface(name),
                )
            }
        }

        val detectedWg = discovered.firstOrNull { it.kind == InterfaceKind.WIREGUARD }?.address
        val resolvedWg = detectedWg ?: manualWireGuardIp?.trim()?.takeIf { it.isNotEmpty() }
        val localOnly = discovered.filterNot { it.kind == InterfaceKind.WIREGUARD }

        return ScannedNetworkState(
            wireGuardIp = resolvedWg,
            localEndpoints = localOnly,
        )
    }

    companion object {
        fun classifyInterface(interfaceName: String): InterfaceKind {
            val lower = interfaceName.lowercase()
            return when {
                lower.startsWith("tun") || lower.startsWith("wg") -> InterfaceKind.WIREGUARD
                lower.startsWith("swlan") || lower.startsWith("ap") -> InterfaceKind.HOTSPOT
                lower.startsWith("rndis") || lower.startsWith("usb") -> InterfaceKind.USB_TETHER
                lower.startsWith("wlan") || lower.startsWith("eth") -> InterfaceKind.WIFI
                else -> InterfaceKind.OTHER
            }
        }
    }
}
