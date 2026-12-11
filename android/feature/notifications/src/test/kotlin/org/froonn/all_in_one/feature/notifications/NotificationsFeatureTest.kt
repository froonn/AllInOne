package org.froonn.all_in_one.feature.notifications

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.bridge.WsEnvelope
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.notifications.data.NotificationsEventLog
import org.froonn.all_in_one.feature.notifications.data.NotificationsRepository
import org.froonn.all_in_one.feature.notifications.domain.CallNotificationClassifier
import org.froonn.all_in_one.feature.notifications.domain.DndSyncCoordinator
import org.froonn.all_in_one.feature.notifications.domain.OtpCodeExtractor
import org.froonn.all_in_one.feature.notifications.domain.OtpDeduplicator
import org.froonn.all_in_one.feature.notifications.model.CallEventState
import org.froonn.all_in_one.feature.notifications.model.NotificationsSettings
import org.froonn.all_in_one.feature.notifications.sync.DndWsHandler
import org.froonn.all_in_one.feature.notifications.sync.NotificationsBridgeDispatcher
import org.froonn.all_in_one.feature.notifications.sync.SystemDndController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationsFeatureTest {

    @Test
    fun otpExtractorHandlesRuBeEnBankMessagesAndIgnoresNoise() {
        val bankRu = OtpCodeExtractor.extract(
            packageName = "com.samsung.android.messaging",
            title = "Alfa-Bank",
            text = "Оплата 45.50 BYN по карте *8812 от 11.12.2026 14:30. Код подтверждения: 482910. Тел. +375 29 123-45-67",
        )
        assertNotNull(bankRu)
        assertEquals("482910", bankRu?.code)
        assertEquals("Alfa-Bank", bankRu?.sender)

        val githubEn = OtpCodeExtractor.extract(
            packageName = "com.google.android.apps.messaging",
            title = "GitHub",
            text = "Your verification code is 731-904. Do not share it.",
        )
        assertEquals("731904", githubEn?.code)

        val bankBe = OtpCodeExtractor.extract(
            packageName = "com.samsung.android.messaging",
            title = "Беларусбанк",
            text = "Аднаразовы пароль пацвярджэння аплаты 120 PLN: 9104",
        )
        assertEquals("9104", bankBe?.code)

        // Regular message without OTP keywords must not match
        assertNull(
            OtpCodeExtractor.extract(
                packageName = "com.samsung.android.messaging",
                title = "Alex",
                text = "Встретимся в 18:30, квартира 1245",
            ),
        )

        // Own app notifications are always ignored
        assertNull(
            OtpCodeExtractor.extract(
                packageName = "org.froonn.all_in_one",
                title = "AllInOne",
                text = "Verification code: 123456",
            ),
        )
    }

    @Test
    fun callClassifierDetectsNativeAndMessengerCalls() {
        val samsungRinging = CallNotificationClassifier.classifyPosted(
            key = "k1",
            packageName = "com.samsung.android.incallui",
            category = "call",
            title = "Мама",
            text = "Входящий вызов",
            isOngoing = true,
        )
        assertNotNull(samsungRinging)
        assertEquals(CallEventState.RINGING, samsungRinging?.state)
        assertEquals("Phone", samsungRinging?.appName)
        assertEquals("Мама", samsungRinging?.caller)

        val tgOngoing = CallNotificationClassifier.classifyPosted(
            key = "k2",
            packageName = "org.telegram.messenger",
            category = "call",
            title = "Дмитрий",
            text = "Ongoing call · 01:14",
            isOngoing = true,
        )
        assertEquals(CallEventState.ANSWERED, tgOngoing?.state)
        assertEquals("Telegram", tgOngoing?.appName)

        // Regular Telegram chat message is NOT classified as a call
        assertNull(
            CallNotificationClassifier.classifyPosted(
                key = "k3",
                packageName = "org.telegram.messenger",
                category = "msg",
                title = "Дмитрий",
                text = "Привет, как дела?",
                isOngoing = false,
            ),
        )
    }

    @Test
    fun dndSyncPreventsLoopsAndDispatchesCallsAndDeduplicatedOtps() = runTest {
        var now = 1_000_000L
        val clock = object : TimeProvider {
            override fun nowMillis(): Long = now
        }
        val peer = ConnectedPeer("fedora-1", "Fedora GNOME", "linux", BridgeTransport.LOCAL_WIFI, now)
        val broadcasts = mutableListOf<Pair<String, JsonObject>>()
        val messenger = object : BridgeMessenger {
            override val connectionState: StateFlow<BridgeConnectionState> =
                MutableStateFlow(BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(peer)))
                    .asStateFlow()

            override suspend fun broadcast(type: String, payload: JsonObject) {
                broadcasts += type to payload
            }

            override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
        }
        val repo = object : NotificationsRepository {
            private val flow = MutableStateFlow(NotificationsSettings())
            override val settings: Flow<NotificationsSettings> = flow.asStateFlow()
            override suspend fun setForwardCalls(enabled: Boolean) = Unit
            override suspend fun setAutoPauseMediaOnCall(enabled: Boolean) = Unit
            override suspend fun setForwardOtpCodes(enabled: Boolean) = Unit
            override suspend fun setSyncDnd(enabled: Boolean) = Unit
        }
        var dndState = false
        val dndController = object : SystemDndController {
            override fun hasPolicyAccess(): Boolean = true
            override fun isDndEnabled(): Boolean = dndState
            override fun setDndEnabled(enabled: Boolean): Boolean {
                dndState = enabled
                return true
            }
        }
        val coordinator = DndSyncCoordinator()
        val eventLog = NotificationsEventLog()
        val wsHandler = DndWsHandler(repo, dndController, coordinator, eventLog, clock)
        val dispatcher = NotificationsBridgeDispatcher(
            messenger = messenger,
            repository = repo,
            dndCoordinator = coordinator,
            dndController = dndController,
            otpDeduplicator = OtpDeduplicator(),
            eventLog = eventLog,
            timeProvider = clock,
        )

        // 1. Incoming DND=true from Fedora applies locally and replies with dnd.ack
        val replies = mutableListOf<WsEnvelope>()
        wsHandler.onMessage(
            envelope = WsEnvelope(
                id = "dnd-1",
                type = DndWsHandler.TYPE_DND_STATE,
                source = "fedora",
                ts = now,
                payload = buildJsonObject {
                    put("enabled", true)
                    put("source_device", "fedora")
                    put("timestamp", now)
                },
            ),
            peer = peer,
            reply = { replies += it },
        )
        assertTrue(dndState)
        assertEquals(true, replies.single().payload["applied"]?.jsonPrimitive?.booleanOrNull)

        // 2. Immediate Android broadcast echo within 2s debounce window is suppressed
        now += 400L
        assertFalse(dispatcher.dispatchLocalDndChange(true))
        assertTrue(broadcasts.isEmpty())

        // 3. After debounce window, user disables DND on S24 -> broadcasts to Fedora
        now += 3_000L
        assertTrue(dispatcher.dispatchLocalDndChange(false))
        assertEquals(1, broadcasts.size)
        assertEquals(DndWsHandler.TYPE_DND_STATE, broadcasts.last().first)
        assertEquals(false, broadcasts.last().second["enabled"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("s24", broadcasts.last().second["source_device"]?.jsonPrimitive?.content)

        // 4. Call ringing requests auto-pause; call ended clears auto-pause
        assertTrue(dispatcher.dispatchCallEvent(CallEventState.RINGING, "Анна", "Telegram"))
        assertEquals(true, broadcasts.last().second["pause_media"]?.jsonPrimitive?.booleanOrNull)
        assertTrue(dispatcher.dispatchCallEvent(CallEventState.ENDED, "Анна", "Telegram"))
        assertEquals(false, broadcasts.last().second["pause_media"]?.jsonPrimitive?.booleanOrNull)

        // 5. OTP deduplication blocks duplicate within 30s
        val otp = OtpCodeExtractor.extract("sms", "Bank", "Код: 554433")!!
        assertTrue(dispatcher.dispatchOtpMatch(otp))
        now += 5_000L
        assertFalse(dispatcher.dispatchOtpMatch(otp))
    }
}
