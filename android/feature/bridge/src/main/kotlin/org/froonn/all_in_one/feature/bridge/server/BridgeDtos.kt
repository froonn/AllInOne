package org.froonn.all_in_one.feature.bridge.server

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.froonn.all_in_one.core.bridge.BRIDGE_PROTOCOL_VERSION
import org.froonn.all_in_one.feature.bridge.network.NetworkEndpoint

@Serializable
data class PingResponse(
    val ok: Boolean = true,
    val v: Int = BRIDGE_PROTOCOL_VERSION,
    val device: String,
    @SerialName("server_time_ms")
    val serverTimeMs: Long,
)

@Serializable
data class EndpointsResponse(
    val port: Int,
    @SerialName("wg_ip")
    val wireGuardIp: String?,
    @SerialName("local_ips")
    val localIps: List<NetworkEndpoint>,
    @SerialName("webdav_enabled")
    val webDavEnabled: Boolean,
    @SerialName("access_policy")
    val accessPolicy: String,
)

@Serializable
data class StatusResponse(
    val device: String,
    @SerialName("battery_percent")
    val batteryPercent: Int,
    @SerialName("is_charging")
    val isCharging: Boolean,
    @SerialName("webdav_enabled")
    val webDavEnabled: Boolean,
    @SerialName("access_policy")
    val accessPolicy: String,
    @SerialName("connected_peers")
    val connectedPeers: Int,
    @SerialName("uptime_ms")
    val uptimeMs: Long,
)

@Serializable
data class PairingPayload(
    val v: Int = BRIDGE_PROTOCOL_VERSION,
    val device: String,
    val port: Int,
    @SerialName("wg_ip")
    val wireGuardIp: String?,
    @SerialName("local_ips")
    val localIps: List<String>,
    val token: String,
    @SerialName("cert_sha256")
    val certSha256: String,
)
