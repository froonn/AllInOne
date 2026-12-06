package org.froonn.all_in_one.settings

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.data.locale.AppLocaleManager
import org.froonn.all_in_one.core.data.permissions.SystemPermissionInspector
import org.froonn.all_in_one.core.data.permissions.defaultCorePermissionRequirements
import org.froonn.all_in_one.core.data.settings.AppSettingsRepository
import org.froonn.all_in_one.core.model.AppLanguage
import org.froonn.all_in_one.core.model.AppSettings
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.FeatureMetadata
import org.froonn.all_in_one.core.model.PermissionRequirement
import org.froonn.all_in_one.core.model.PermissionStatus
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.core.model.ThemeMode
import org.froonn.all_in_one.core.ui.plugin.FeaturePlugin

data class FeatureToggleItem(
    val metadata: FeatureMetadata,
    val isVisible: Boolean,
)

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val currentLanguage: AppLanguage = AppLanguage.SYSTEM,
    val featureToggles: List<FeatureToggleItem> = emptyList(),
    val permissions: List<PermissionStatus> = emptyList(),
)

class SettingsViewModel(
    private val plugins: List<FeaturePlugin>,
    private val settingsRepository: AppSettingsRepository,
    private val permissionInspector: SystemPermissionInspector,
    private val localeManager: AppLocaleManager,
) : ViewModel() {

    private val allRequirements: List<PermissionRequirement> = buildList {
        val byId = linkedMapOf<SystemPermissionId, PermissionRequirement>()
        for (req in defaultCorePermissionRequirements()) {
            byId[req.id] = req
        }
        for (plugin in plugins) {
            for (req in plugin.requiredPermissions) {
                val existing = byId[req.id]
                byId[req.id] = if (existing == null) {
                    req
                } else {
                    existing.copy(
                        requiredBy = existing.requiredBy + req.requiredBy,
                        isOptional = existing.isOptional && req.isOptional,
                    )
                }
            }
        }
        addAll(byId.values)
    }

    private val permissionsState = MutableStateFlow(permissionInspector.checkAll(allRequirements))
    private val languageState = MutableStateFlow(localeManager.getCurrentLanguage())

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings,
        languageState,
        permissionsState,
    ) { settings, language, permissions ->
        val toggles = plugins
            .sortedBy { it.metadata.defaultOrder }
            .map { plugin ->
                FeatureToggleItem(
                    metadata = plugin.metadata,
                    isVisible = plugin.metadata.id.value !in settings.hiddenFeatureIds,
                )
            }
        SettingsUiState(
            settings = settings,
            currentLanguage = language,
            featureToggles = toggles,
            permissions = permissions,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            currentLanguage = languageState.value,
            permissions = permissionsState.value,
        ),
    )

    fun refreshSystemState() {
        permissionsState.value = permissionInspector.checkAll(allRequirements)
        languageState.value = localeManager.getCurrentLanguage()
    }

    fun setAppLanguage(language: AppLanguage) {
        languageState.value = language
        localeManager.setLanguage(language)
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    fun setAmoledBlack(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAmoledBlack(enabled) }
    }

    fun setFeatureVisible(id: FeatureId, visible: Boolean) {
        viewModelScope.launch { settingsRepository.setFeatureVisible(id, visible) }
    }

    fun createPermissionSettingsIntent(id: SystemPermissionId): Intent =
        permissionInspector.createSettingsIntent(id)
}
