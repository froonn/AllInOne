package org.froonn.all_in_one.settings

import android.content.Intent
import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.froonn.all_in_one.core.data.locale.AppLocaleManager
import org.froonn.all_in_one.core.data.permissions.SystemPermissionInspector
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.model.AppLanguage
import org.froonn.all_in_one.core.model.AppSettings
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.PermissionStatus
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.core.model.ThemeMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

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
    fun updatesThemeLanguageAndRefreshesPermissions() = runTest {
        val repo = InMemorySettingsRepo()
        val inspector = FakePermissionInspector(granted = mutableSetOf(SystemPermissionId.POST_NOTIFICATIONS))
        val localeManager = FakeLocaleManager()

        val viewModel = SettingsViewModel(
            plugins = emptyList(),
            settingsRepository = repo,
            permissionInspector = inspector,
            localeManager = localeManager,
        )

        viewModel.uiState.test {
            val initial = awaitItem()
            assertEquals(AppLanguage.SYSTEM, initial.currentLanguage)
            assertTrue(
                initial.permissions
                    .first { it.requirement.id == SystemPermissionId.POST_NOTIFICATIONS }
                    .isGranted,
            )

            viewModel.setThemeMode(ThemeMode.DARK)
            viewModel.setAmoledBlack(true)
            viewModel.setAppLanguage(AppLanguage.ENGLISH)
            advanceUntilIdle()

            var updated = awaitItem()
            while (!updated.settings.amoledBlack || updated.currentLanguage != AppLanguage.ENGLISH) {
                updated = awaitItem()
            }
            assertEquals(ThemeMode.DARK, updated.settings.themeMode)
            assertTrue(updated.settings.amoledBlack)
            assertEquals(AppLanguage.ENGLISH, updated.currentLanguage)
            assertEquals(AppLanguage.ENGLISH, localeManager.current)

            viewModel.setAppLanguage(AppLanguage.POLISH)
            advanceUntilIdle()
            val polishUpdated = awaitItem()
            assertEquals(AppLanguage.POLISH, polishUpdated.currentLanguage)
            assertEquals(AppLanguage.POLISH, localeManager.current)
            assertEquals(AppLanguage.POLISH, AppLanguage.fromTag("pl-PL"))

            inspector.granted += SystemPermissionId.MANAGE_EXTERNAL_STORAGE
            viewModel.refreshSystemState()
            advanceUntilIdle()

            val refreshed = awaitItem()
            assertTrue(
                refreshed.permissions
                    .first { it.requirement.id == SystemPermissionId.MANAGE_EXTERNAL_STORAGE }
                    .isGranted,
            )

            cancelAndIgnoreRemainingEvents()
        }
    }
}

private class InMemorySettingsRepo : AppSettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state.asStateFlow()

    override suspend fun setThemeMode(mode: ThemeMode) {
        state.value = state.value.copy(themeMode = mode)
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        state.value = state.value.copy(dynamicColor = enabled)
    }

    override suspend fun setAmoledBlack(enabled: Boolean) {
        state.value = state.value.copy(amoledBlack = enabled)
    }

    override suspend fun setFeatureVisible(id: FeatureId, visible: Boolean) {
        val next = state.value.hiddenFeatureIds.toMutableSet()
        if (visible) next.remove(id.value) else next.add(id.value)
        state.value = state.value.copy(hiddenFeatureIds = next)
    }

    override suspend fun setFeatureOrder(order: List<FeatureId>) {
        state.value = state.value.copy(featureOrder = order.map { it.value })
    }
}

private class FakePermissionInspector(
    val granted: MutableSet<SystemPermissionId>,
) : SystemPermissionInspector {
    override fun check(requirement: PermissionRequirement): PermissionStatus =
        PermissionStatus(requirement, requirement.id in granted)

    override fun createSettingsIntent(id: SystemPermissionId): Intent = Intent()
}

private class FakeLocaleManager : AppLocaleManager {
    var current: AppLanguage = AppLanguage.SYSTEM
    override fun getCurrentLanguage(): AppLanguage = current
    override fun setLanguage(language: AppLanguage) {
        current = language
    }
}
