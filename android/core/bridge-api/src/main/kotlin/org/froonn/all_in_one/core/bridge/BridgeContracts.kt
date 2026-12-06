package org.froonn.all_in_one.core.bridge

import io.ktor.server.routing.Route
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

/**
 * Extension point for feature modules that expose additional HTTP endpoints on the shared Ktor server.
 */
interface BridgeRouteContributor {
    /** Routes protected by the shared Bearer token and access policy. */
    fun registerAuthenticatedRoutes(route: Route) {}

    /** Public routes that manage their own one-time token authentication (e.g. /share/{token}). */
    fun registerPublicRoutes(route: Route) {}
}

/**
 * Extension point for feature modules that process messages arriving over the shared WSS /ws channel.
 */
interface BridgeWsHandler {
    /** Exact message types or dot-terminated prefixes, e.g. "clipboard." or "remote.ping". */
    val handledPrefixes: Set<String>

    suspend fun onMessage(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    )

    suspend fun onPeerConnected(peer: ConnectedPeer) {}
    suspend fun onPeerDisconnected(peerId: String) {}
}

/**
 * Extension point for feature modules that need to push events to connected desktop companions.
 */
interface BridgeMessenger {
    val connectionState: StateFlow<BridgeConnectionState>

    suspend fun broadcast(type: String, payload: JsonObject = JsonObject(emptyMap()))
    suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject = JsonObject(emptyMap()))
}

/**
 * High-level lifecycle handle used by the Hub banner and Quick Settings Tile.
 */
interface BridgeController {
    val connectionState: StateFlow<BridgeConnectionState>

    fun start()
    fun stop()
    fun toggle() {
        if (connectionState.value.isRunning) stop() else start()
    }
}

/**
 * Default placeholder implementation used before :feature:bridge is wired in.
 */
class NoOpBridgeController : BridgeController, BridgeMessenger {
    private val _state = MutableStateFlow(BridgeConnectionState(isRunning = false, isAvailable = false))
    override val connectionState: StateFlow<BridgeConnectionState> = _state.asStateFlow()

    override fun start() = Unit
    override fun stop() = Unit
    override suspend fun broadcast(type: String, payload: JsonObject) = Unit
    override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
}

/**
 * Dispatches incoming WebSocket envelopes to registered [BridgeWsHandler]s by matching type prefixes.
 */
class WsMessageRouter(
    private val handlers: List<BridgeWsHandler>,
) {
    suspend fun dispatch(
        envelope: WsEnvelope,
        peer: ConnectedPeer,
        reply: suspend (WsEnvelope) -> Unit,
    ): Int {
        val matching = handlers.filter { handler ->
            handler.handledPrefixes.any { prefix ->
                envelope.type == prefix || envelope.type.startsWith(prefix)
            }
        }
        for (handler in matching) {
            handler.onMessage(envelope, peer, reply)
        }
        return matching.size
    }

    suspend fun notifyPeerConnected(peer: ConnectedPeer) {
        for (handler in handlers) {
            handler.onPeerConnected(peer)
        }
    }

    suspend fun notifyPeerDisconnected(peerId: String) {
        for (handler in handlers) {
            handler.onPeerDisconnected(peerId)
        }
    }
}
