package org.froonn.all_in_one.feature.clipboard.ui

import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import org.froonn.all_in_one.core.bridge.BridgeConnectionState
import org.froonn.all_in_one.core.bridge.BridgeMessenger
import org.froonn.all_in_one.core.bridge.BridgeTransport
import org.froonn.all_in_one.core.bridge.ConnectedPeer
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.clipboard.data.ClipboardRepository
import org.froonn.all_in_one.feature.clipboard.data.SystemClipboardAdapter
import org.froonn.all_in_one.feature.clipboard.model.ClipboardDirection
import org.froonn.all_in_one.feature.clipboard.model.ClipboardHistoryItem
import org.froonn.all_in_one.feature.clipboard.model.ClipboardPushOutcome
import org.froonn.all_in_one.feature.clipboard.model.ClipboardStorageState
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardLoopGuard
import org.froonn.all_in_one.feature.clipboard.sync.ClipboardSyncManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun sendsDraftClearsInputAndCopiesHistoryItem() = runTest {
        val peer = ConnectedPeer("fedora-1", "Fedora", "linux", BridgeTransport.USB, 1_000L)
        val messenger = object : BridgeMessenger {
            override val connectionState: StateFlow<BridgeConnectionState> =
                MutableStateFlow(BridgeConnectionState(isRunning = true, isAvailable = true, peers = listOf(peer)))
                    .asStateFlow()
            val sent = mutableListOf<String>()
            override suspend fun broadcast(type: String, payload: JsonObject) {
                sent += type
            }
            override suspend fun sendToPeer(peerId: String, type: String, payload: JsonObject) = Unit
        }
        val repo = InMemoryClipboardRepository()
        val clipboard = object : SystemClipboardAdapter {
            var value: String? = "from-system"
            override fun readText(): String? = value
            override fun writeText(text: String, sensitive: Boolean) {
                value = text
            }
        }
        val syncManager = ClipboardSyncManager(
            messenger = messenger,
            repository = repo,
            systemClipboard = clipboard,
            loopGuard = ClipboardLoopGuard(),
            timeProvider = object : TimeProvider {
                override fun nowMillis(): Long = 100_000L
            },
        )
        val viewModel = ClipboardViewModel(messenger, repo, syncManager)

        viewModel.effects.test {
            viewModel.onDraftChanged("git status")
            viewModel.sendDraftText()
            advanceUntilIdle()

            val effect = awaitItem()
            assertTrue(effect is ClipboardEffect.ShowOutcome)
            assertEquals(
                ClipboardPushOutcome.Sent(peerCount = 1, charCount = 10),
                (effect as ClipboardEffect.ShowOutcome).outcome,
            )
            assertEquals(1, messenger.sent.size)
            assertEquals("git status", repo.mutable.value.items.single().text)

            val savedItem = repo.mutable.value.items.single()
            viewModel.copyHistoryItem(savedItem)
            assertEquals(ClipboardEffect.CopiedLocally, awaitItem())
            assertEquals("git status", clipboard.value)

            cancelAndIgnoreRemainingEvents()
        }
    }
}

private class InMemoryClipboardRepository : ClipboardRepository {
    val mutable = MutableStateFlow(ClipboardStorageState())
    override val state: Flow<ClipboardStorageState> = mutable.asStateFlow()

    override suspend fun recordItem(
        text: String,
        direction: ClipboardDirection,
        peerName: String,
        timestampMillis: Long,
        isSensitive: Boolean,
    ) {
        val item = ClipboardHistoryItem(
            id = "id-${mutable.value.items.size + 1}",
            text = text,
            direction = direction,
            peerName = peerName,
            timestampMillis = timestampMillis,
            isSensitive = isSensitive,
        )
        mutable.value = mutable.value.copy(items = listOf(item) + mutable.value.items)
    }

    override suspend fun deleteItem(id: String) {
        mutable.value = mutable.value.copy(items = mutable.value.items.filterNot { it.id == id })
    }

    override suspend fun clearHistory() {
        mutable.value = mutable.value.copy(items = emptyList())
    }

    override suspend fun setAutoApplyIncoming(enabled: Boolean) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(autoApplyIncoming = enabled))
    }

    override suspend fun setAutoPushOnResume(enabled: Boolean) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(autoPushOnResume = enabled))
    }

    override suspend fun setKeepHistory(enabled: Boolean) {
        mutable.value = mutable.value.copy(settings = mutable.value.settings.copy(keepHistory = enabled))
    }
}
