package org.froonn.all_in_one.core.bridge

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

const val BRIDGE_PROTOCOL_VERSION = 1
const val DEFAULT_BRIDGE_PORT = 8443

@Serializable
data class WsEnvelope(
    val v: Int = BRIDGE_PROTOCOL_VERSION,
    val id: String,
    val type: String,
    val source: String,
    val ts: Long,
    val payload: JsonObject = JsonObject(emptyMap()),
)

enum class BridgeTransport {
    NONE,
    USB,
    LOCAL_WIFI,
    WIREGUARD,
}

enum class BridgeAccessPolicy {
    LAN_AND_WIREGUARD,
    WIREGUARD_ONLY,
}

data class ConnectedPeer(
    val peerId: String,
    val name: String,
    val platform: String,
    val transport: BridgeTransport,
    val connectedAtMillis: Long,
)

data class BridgeConnectionState(
    val isRunning: Boolean = false,
    val isAvailable: Boolean = false,
    val port: Int = DEFAULT_BRIDGE_PORT,
    val activeTransport: BridgeTransport = BridgeTransport.NONE,
    val latencyMs: Int? = null,
    val webDavEnabled: Boolean = false,
    val accessPolicy: BridgeAccessPolicy = BridgeAccessPolicy.LAN_AND_WIREGUARD,
    val peers: List<ConnectedPeer> = emptyList(),
)
