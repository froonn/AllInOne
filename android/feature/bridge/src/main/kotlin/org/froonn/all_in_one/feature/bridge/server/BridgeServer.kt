package org.froonn.all_in_one.feature.bridge.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.origin
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BRIDGE_PROTOCOL_VERSION
import org.froonn.all_in_one.core.bridge.BridgeAccessPolicy
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.bridge.WsMessageRouter
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.bridge.crypto.BridgeIdentity
import org.froonn.all_in_one.feature.bridge.crypto.TlsIdentityManager
import org.froonn.all_in_one.feature.bridge.data.BridgeSettings
import org.froonn.all_in_one.feature.bridge.network.NetworkInterfaceScanner
import org.froonn.all_in_one.feature.bridge.webdav.WebDavEngine

private data class ActivePeerSession(
    val peer: ConnectedPeer,
    val session: DefaultWebSocketServerSession,
)

class BridgeServer(
    private val identityManager: TlsIdentityManager,
    private val networkScanner: NetworkInterfaceScanner,
    private val telemetryProvider: DeviceTelemetryProvider,
    private val timeProvider: TimeProvider,
    private val wsHandlers: List<BridgeWsHandler> = emptyList(),
    private val routeContributors: List<BridgeRouteContributor> = emptyList(),
) : BridgeMessenger {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val wsRouter = WsMessageRouter(wsHandlers)
    private val webDavEngine = WebDavEngine(
        settingsProvider = { currentSettings },
        timeProvider = timeProvider,
    )
    private val sessions = ConcurrentHashMap<String, ActivePeerSession>()
    private val engineLock = Any()

    @Volatile
    private var currentSettings: BridgeSettings = BridgeSettings()

    @Volatile
    private var startedAtMillis: Long = 0L

    private var serverEngine: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null

    private val _connectionState = MutableStateFlow(
        BridgeConnectionState(
            isRunning = false,
            isAvailable = true,
        ),
    )
    override val connectionState: StateFlow<BridgeConnectionState> = _connectionState.asStateFlow()

    fun updateSettings(settings: BridgeSettings) {
        currentSettings = settings
        _connectionState.update { state ->
            state.copy(
                port = settings.port,
                webDavEnabled = settings.webDavEnabled,
                accessPolicy = settings.accessPolicy,
            )
        }
    }

    fun start(settings: BridgeSettings, host: String = "0.0.0.0"): Int = synchronized(engineLock) {
        updateSettings(settings)
        serverEngine?.let { return settings.port }

        val identity = identityManager.getOrCreateIdentity()
        startedAtMillis = timeProvider.nowMillis()

        val engine = embeddedServer(
            factory = Netty,
            configure = {
                // Disable HTTP/2 ALPN on Netty: Android Conscrypt + JdkAlpnSslEngine throws
                // AssertionError when a TLS client omits the ALPN extension.
                enableHttp2 = false
                sslConnector(
                    keyStore = identity.keyStore,
                    keyAlias = identity.keyAlias,
                    keyStorePassword = { identity.keyPassword },
                    privateKeyPassword = { identity.keyPassword },
                ) {
                    this.host = host
                    this.port = settings.port
                    this.keyStorePath = identity.keyStoreFile
                    this.enabledProtocols = listOf("TLSv1.3", "TLSv1.2")
                }
            },
        ) {
            configureApplication(this)
        }

        engine.start(wait = false)
        serverEngine = engine

        _connectionState.update {
            it.copy(
                isRunning = true,
                isAvailable = true,
                port = settings.port,
                webDavEnabled = settings.webDavEnabled,
                accessPolicy = settings.accessPolicy,
                activeTransport = BridgeTransport.NONE,
                peers = emptyList(),
            )
        }
        settings.port
    }

    fun stop() = synchronized(engineLock) {
        val engine = serverEngine ?: return
        serverEngine = null
        sessions.clear()
        runCatching { engine.stop(gracePeriodMillis = 300, timeoutMillis = 1_500) }
        _connectionState.update {
            it.copy(
                isRunning = false,
                activeTransport = BridgeTransport.NONE,
                latencyMs = null,
                peers = emptyList(),
            )
        }
    }

    override suspend fun broadcast(type: String, payload: JsonObject) {
        val envelope = buildServerEnvelope(type, payload)
        val encoded = json.encodeToString(envelope)
        for ((peerId, active) in sessions) {
            runCatching { active.session.send(Frame.Text(encoded)) }
                .onFailure { sessions.remove(peerId) }
        }
        refreshPeersState()
    }

    override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) {
        val active = sessions[peerId] ?: return
        val envelope = buildServerEnvelope(type, payload)
        val encoded = json.encodeToString(envelope)
        runCatching { active.session.send(Frame.Text(encoded)) }
            .onFailure {
                sessions.remove(peerId)
                refreshPeersState()
            }
    }

    internal fun configureApplication(application: Application) {
        application.install(ContentNegotiation) {
            json(json)
        }
        application.install(WebSockets) {
            pingPeriod = 30.seconds
            timeout = 15.seconds
            maxFrameSize = 16L * 1024 * 1024
        }

        application.routing {
            for (contributor in routeContributors) {
                contributor.registerPublicRoutes(this)
            }

            // All authenticated endpoints (/api/*, /ws, and contributor routes)
            authenticatedScope {
                route("/api") {
                    get("/ping") {
                        call.respond(
                            PingResponse(
                                ok = true,
                                v = BRIDGE_PROTOCOL_VERSION,
                                device = currentSettings.deviceName,
                                serverTimeMs = timeProvider.nowMillis(),
                            ),
                        )
                    }

                    get("/endpoints") {
                        val net = networkScanner.scan(currentSettings.manualWireGuardIp)
                        call.respond(
                            EndpointsResponse(
                                port = currentSettings.port,
                                wireGuardIp = net.wireGuardIp,
                                localIps = net.localEndpoints,
                                webDavEnabled = currentSettings.webDavEnabled,
                                accessPolicy = currentSettings.accessPolicy.name,
                            ),
                        )
                    }

                    get("/status") {
                        val battery = telemetryProvider.readBattery()
                        val uptime = if (startedAtMillis > 0L) {
                            (timeProvider.nowMillis() - startedAtMillis).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        call.respond(
                            StatusResponse(
                                device = currentSettings.deviceName,
                                batteryPercent = battery.percent,
                                isCharging = battery.isCharging,
                                webDavEnabled = currentSettings.webDavEnabled,
                                accessPolicy = currentSettings.accessPolicy.name,
                                connectedPeers = sessions.size,
                                uptimeMs = uptime,
                            ),
                        )
                    }
                }

                webSocket("/ws") {
                    handleWebSocketSession(this)
                }

                route("/dav") {
                    handle { webDavEngine.handle(call) }
                    route("{...}") {
                        handle { webDavEngine.handle(call) }
                    }
                }

                for (contributor in routeContributors) {
                    contributor.registerAuthenticatedRoutes(this)
                }
            }
        }
    }

    private val bridgeAuthPlugin = createRouteScopedPlugin(name = "BridgeAuthPlugin") {
        onCall { call ->
            enforceAccessAndAuth(call)
        }
    }

    private fun Route.authenticatedScope(build: Route.() -> Unit) {
        val guarded = createChild(object : io.ktor.server.routing.RouteSelector() {
            override suspend fun evaluate(
                context: io.ktor.server.routing.RoutingResolveContext,
                segmentIndex: Int,
            ) = io.ktor.server.routing.RouteSelectorEvaluation.Transparent
        })

        guarded.install(bridgeAuthPlugin)
        guarded.build()
    }

    private suspend fun enforceAccessAndAuth(call: ApplicationCall): Boolean {
        val net = networkScanner.scan(currentSettings.manualWireGuardIp)
        val allowed = BridgeAccessControl.isAllowedByPolicy(
            policy = currentSettings.accessPolicy,
            localAddress = call.request.origin.localAddress,
            remoteAddress = call.request.origin.remoteAddress,
            wireGuardIp = net.wireGuardIp,
        )
        if (!allowed) {
            call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Access restricted to WireGuard/USB"))
            return false
        }

        val token = BridgeAccessControl.extractBearerToken(call.request.headers[HttpHeaders.Authorization])
        val identity: BridgeIdentity = identityManager.getOrCreateIdentity()
        if (!identity.verifyBearerToken(token)) {
            call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Invalid or missing Bearer token"))
            return false
        }
        return true
    }

    private suspend fun handleWebSocketSession(session: DefaultWebSocketServerSession) {
        val call = session.call
        val net = networkScanner.scan(currentSettings.manualWireGuardIp)
        val peerId = call.request.headers[HEADER_PEER_ID]?.takeIf { it.isNotBlank() }
            ?: "peer-${UUID.randomUUID().toString().take(8)}"
        val peerName = call.request.headers[HEADER_PEER_NAME]?.takeIf { it.isNotBlank() } ?: peerId
        val platform = call.request.headers[HEADER_PEER_PLATFORM]?.takeIf { it.isNotBlank() } ?: "unknown"
        val transport = BridgeAccessControl.classifyTransport(
            localAddress = call.request.origin.localAddress,
            remoteAddress = call.request.origin.remoteAddress,
            wireGuardIp = net.wireGuardIp,
        )

        val peer = ConnectedPeer(
            peerId = peerId,
            name = peerName,
            platform = platform,
            transport = transport,
            connectedAtMillis = timeProvider.nowMillis(),
        )

        sessions[peerId] = ActivePeerSession(peer = peer, session = session)
        refreshPeersState()
        wsRouter.notifyPeerConnected(peer)

        try {
            val hello = buildServerEnvelope(
                type = "system.hello",
                payload = buildJsonObject {
                    put("device", currentSettings.deviceName)
                    put("v", BRIDGE_PROTOCOL_VERSION)
                    put("peer_id", peerId)
                },
            )
            session.send(Frame.Text(json.encodeToString(hello)))

            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val envelope = runCatching {
                    json.decodeFromString<WsEnvelope>(frame.readText())
                }.getOrNull() ?: continue

                if (envelope.type == "system.ping") {
                    val pong = buildServerEnvelope(
                        type = "system.pong",
                        payload = buildJsonObject { put("reply_to", envelope.id) },
                    )
                    session.send(Frame.Text(json.encodeToString(pong)))
                    continue
                }

                wsRouter.dispatch(envelope, peer) { replyEnvelope ->
                    session.send(Frame.Text(json.encodeToString(replyEnvelope)))
                }
            }
        } finally {
            sessions.remove(peerId)
            refreshPeersState()
            wsRouter.notifyPeerDisconnected(peerId)
        }
    }

    private fun buildServerEnvelope(type: String, payload: JsonObject): WsEnvelope =
        WsEnvelope(
            v = BRIDGE_PROTOCOL_VERSION,
            id = UUID.randomUUID().toString(),
            type = type,
            source = "s24",
            ts = timeProvider.nowMillis(),
            payload = payload,
        )

    private fun refreshPeersState() {
        val connected = sessions.values.map { it.peer }
        val primaryTransport = when {
            connected.any { it.transport == BridgeTransport.USB } -> BridgeTransport.USB
            connected.any { it.transport == BridgeTransport.LOCAL_WIFI } -> BridgeTransport.LOCAL_WIFI
            connected.any { it.transport == BridgeTransport.WIREGUARD } -> BridgeTransport.WIREGUARD
            else -> BridgeTransport.NONE
        }
        _connectionState.update {
            it.copy(
                peers = connected,
                activeTransport = primaryTransport,
            )
        }
    }

    companion object {
        const val HEADER_PEER_ID = "X-AllInOne-Peer-Id"
        const val HEADER_PEER_NAME = "X-AllInOne-Peer-Name"
        const val HEADER_PEER_PLATFORM = "X-AllInOne-Peer-Platform"
    }
}
