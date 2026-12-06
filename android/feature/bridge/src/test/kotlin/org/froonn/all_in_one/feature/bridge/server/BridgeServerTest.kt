package org.froonn.all_in_one.feature.bridge.server

import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.net.ServerSocket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import org.froonn.all_in_one.core.bridge.BridgeAccessPolicy
import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.core.bridge.BridgeWsHandler
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.bridge.crypto.SecretProtector
import org.froonn.all_in_one.feature.bridge.crypto.TlsIdentityManager
import org.froonn.all_in_one.feature.bridge.data.BridgeSettings
import org.froonn.all_in_one.feature.bridge.network.InterfaceKind
import org.froonn.all_in_one.feature.bridge.network.NetworkEndpoint
import org.froonn.all_in_one.feature.bridge.network.NetworkInterfaceScanner
import org.froonn.all_in_one.feature.bridge.network.ScannedNetworkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BridgeServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private val fakeProtector = object : SecretProtector {
        override fun encrypt(plainText: String): String = plainText
        override fun decrypt(cipherText: String): String = cipherText
    }

    private val fakeScanner = object : NetworkInterfaceScanner {
        override fun scan(manualWireGuardIp: String?) = ScannedNetworkState(
            wireGuardIp = "10.8.0.2",
            localEndpoints = listOf(NetworkEndpoint("wlan0", "192.168.1.42", InterfaceKind.WIFI)),
        )
    }

    private val fakeTelemetry = object : DeviceTelemetryProvider {
        override fun readBattery() = BatteryTelemetry(percent = 84, isCharging = true)
    }

    private val fixedTime = object : TimeProvider {
        override fun nowMillis(): Long = 1_733_500_000_000L
    }

    @Test
    fun enforcesBearerAuthServesCoreEndpointsAndCustomRoutes() = testApplication {
        val identityManager = TlsIdentityManager(tempFolder.newFolder("id1"), fakeProtector)
        val token = identityManager.getOrCreateIdentity().bearerToken

        val customContributor = object : BridgeRouteContributor {
            override fun registerAuthenticatedRoutes(route: Route) {
                route.get("/api/custom-ping") { call.respondText("custom-ok") }
            }
        }

        val bridgeServer = BridgeServer(
            identityManager = identityManager,
            networkScanner = fakeScanner,
            telemetryProvider = fakeTelemetry,
            timeProvider = fixedTime,
            routeContributors = listOf(customContributor),
        )
        bridgeServer.updateSettings(BridgeSettings(deviceName = "Galaxy S24", webDavEnabled = true))

        application {
            bridgeServer.configureApplication(this)
        }

        // Unauthenticated -> 401
        val unauth = client.get("/api/ping")
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        // Wrong token -> 401
        val badToken = client.get("/api/ping") {
            header(HttpHeaders.Authorization, "Bearer invalid")
        }
        assertEquals(HttpStatusCode.Unauthorized, badToken.status)

        // Valid token -> 200 on /api/ping, /api/endpoints, /api/status, and contributor route
        val ping = client.get("/api/ping") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, ping.status)
        val pingDto = json.decodeFromString<PingResponse>(ping.bodyAsText())
        assertTrue(pingDto.ok)
        assertEquals("Galaxy S24", pingDto.device)

        val endpoints = client.get("/api/endpoints") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, endpoints.status)
        val endpointsDto = json.decodeFromString<EndpointsResponse>(endpoints.bodyAsText())
        assertEquals("10.8.0.2", endpointsDto.wireGuardIp)
        assertEquals(1, endpointsDto.localIps.size)

        val status = client.get("/api/status") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, status.status)
        val statusDto = json.decodeFromString<StatusResponse>(status.bodyAsText())
        assertEquals(84, statusDto.batteryPercent)
        assertTrue(statusDto.isCharging)

        val custom = client.get("/api/custom-ping") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, custom.status)
        assertEquals("custom-ok", custom.bodyAsText())
    }

    @Test
    fun webSocketSendsHelloHandlesPingAndDispatchesToFeatureHandler() = testApplication {
        val identityManager = TlsIdentityManager(tempFolder.newFolder("id2"), fakeProtector)
        val token = identityManager.getOrCreateIdentity().bearerToken

        val echoHandler = object : BridgeWsHandler {
            override val handledPrefixes = setOf("clipboard.")
            override suspend fun onMessage(
                envelope: WsEnvelope,
                peer: ConnectedPeer,
                reply: suspend (WsEnvelope) -> Unit,
            ) {
                reply(
                    envelope.copy(
                        type = "clipboard.ack",
                        source = "s24",
                    ),
                )
            }
        }

        val bridgeServer = BridgeServer(
            identityManager = identityManager,
            networkScanner = fakeScanner,
            telemetryProvider = fakeTelemetry,
            timeProvider = fixedTime,
            wsHandlers = listOf(echoHandler),
        )

        application {
            bridgeServer.configureApplication(this)
        }

        val wsClient = createClient { install(ClientWebSockets) }
        wsClient.webSocket(
            path = "/ws",
            request = {
                header(HttpHeaders.Authorization, "Bearer $token")
                header(BridgeServer.HEADER_PEER_ID, "fedora-1")
                header(BridgeServer.HEADER_PEER_NAME, "Fedora GNOME")
                header(BridgeServer.HEADER_PEER_PLATFORM, "linux")
            },
        ) {
            val helloText = (incoming.receive() as Frame.Text).readText()
            val hello = json.decodeFromString<WsEnvelope>(helloText)
            assertEquals("system.hello", hello.type)
            assertEquals("fedora-1", hello.payload["peer_id"]?.jsonPrimitive?.content)

            // Built-in system.ping -> system.pong
            val pingEnv = WsEnvelope(id = "p-1", type = "system.ping", source = "fedora", ts = 100L)
            send(Frame.Text(json.encodeToString(pingEnv)))
            val pong = json.decodeFromString<WsEnvelope>((incoming.receive() as Frame.Text).readText())
            assertEquals("system.pong", pong.type)

            // Feature handler dispatch
            val clipEnv = WsEnvelope(
                id = "c-1",
                type = "clipboard.push",
                source = "fedora",
                ts = 200L,
                payload = buildJsonObject { put("text", "2FA-9911") },
            )
            send(Frame.Text(json.encodeToString(clipEnv)))
            val ack = json.decodeFromString<WsEnvelope>((incoming.receive() as Frame.Text).readText())
            assertEquals("clipboard.ack", ack.type)
            assertEquals("2FA-9911", ack.payload["text"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun enforcesWireGuardOnlyAccessPolicyCorrectly() {
        assertTrue(
            BridgeAccessControl.isAllowedByPolicy(
                policy = BridgeAccessPolicy.WIREGUARD_ONLY,
                localAddress = "10.8.0.2",
                remoteAddress = "10.8.0.1",
                wireGuardIp = "10.8.0.2",
            ),
        )
        assertTrue(
            BridgeAccessControl.isAllowedByPolicy(
                policy = BridgeAccessPolicy.WIREGUARD_ONLY,
                localAddress = "127.0.0.1",
                remoteAddress = "127.0.0.1",
                wireGuardIp = "10.8.0.2",
            ),
        )
        assertFalse(
            BridgeAccessControl.isAllowedByPolicy(
                policy = BridgeAccessPolicy.WIREGUARD_ONLY,
                localAddress = "192.168.1.42",
                remoteAddress = "192.168.1.10",
                wireGuardIp = "10.8.0.2",
            ),
        )
    }

    @Test
    fun servesRealHttpsWithMatchingSha256CertificateFingerprint() {
        val identityManager = TlsIdentityManager(tempFolder.newFolder("id-tls"), fakeProtector)
        val identity = identityManager.getOrCreateIdentity()
        val freePort = ServerSocket(0).use { it.localPort }

        val server = BridgeServer(
            identityManager = identityManager,
            networkScanner = fakeScanner,
            telemetryProvider = fakeTelemetry,
            timeProvider = fixedTime,
        )

        try {
            server.start(
                settings = BridgeSettings(port = freePort, deviceName = "Galaxy S24"),
                host = "127.0.0.1",
            )

            var observedSha256: String? = null
            val tofuTrustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull() ?: error("No server cert")
                    observedSha256 = TlsIdentityManager.sha256Hex(leaf.encoded)
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(tofuTrustManager), SecureRandom())
            }

            val okHttp = OkHttpClient.Builder()
                .sslSocketFactory(sslContext.socketFactory, tofuTrustManager)
                .hostnameVerifier { _, _ -> true }
                .build()

            val request = Request.Builder()
                .url("https://127.0.0.1:$freePort/api/ping")
                .header("Authorization", "Bearer ${identity.bearerToken}")
                .build()

            okHttp.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals(identity.certSha256Hex, observedSha256)
                val dto = json.decodeFromString<PingResponse>(response.body?.string().orEmpty())
                assertTrue(dto.ok)
            }
        } finally {
            server.stop()
        }
    }
}
