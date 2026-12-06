package org.froonn.all_in_one.feature.bridge.server

import org.froonn.all_in_one.core.bridge.BridgeAccessPolicy
import org.froonn.all_in_one.core.bridge.BridgeTransport

object BridgeAccessControl {

    fun extractBearerToken(authorizationHeader: String?): String? {
        if (authorizationHeader.isNullOrBlank()) return null
        val trimmed = authorizationHeader.trim()
        if (!trimmed.startsWith("Bearer ", ignoreCase = true)) return null
        return trimmed.substring(7).trim().takeIf { it.isNotEmpty() }
    }

    fun isAllowedByPolicy(
        policy: BridgeAccessPolicy,
        localAddress: String?,
        remoteAddress: String?,
        wireGuardIp: String?,
    ): Boolean {
        if (policy == BridgeAccessPolicy.LAN_AND_WIREGUARD) return true

        val local = normalizeHost(localAddress)
        val remote = normalizeHost(remoteAddress)
        val wg = normalizeHost(wireGuardIp)

        // Loopback is always allowed for local USB adb forward tunnels.
        if (isLoopback(local) || isLoopback(remote)) return true

        // Allow requests arriving on the WireGuard tunnel address.
        if (wg != null && local == wg) return true

        return false
    }

    fun classifyTransport(
        localAddress: String?,
        remoteAddress: String?,
        wireGuardIp: String?,
    ): BridgeTransport {
        val local = normalizeHost(localAddress)
        val remote = normalizeHost(remoteAddress)
        val wg = normalizeHost(wireGuardIp)

        return when {
            isLoopback(local) || isLoopback(remote) -> BridgeTransport.USB
            wg != null && local == wg -> BridgeTransport.WIREGUARD
            else -> BridgeTransport.LOCAL_WIFI
        }
    }

    private fun normalizeHost(host: String?): String? =
        host?.trim()?.removePrefix("[")?.removeSuffix("]")?.substringBefore('%')?.takeIf { it.isNotEmpty() }

    private fun isLoopback(host: String?): Boolean =
        host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1" || host.equals("localhost", ignoreCase = true)
}
