package org.froonn.all_in_one.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.R
import org.froonn.all_in_one.core.model.AppLanguage
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.SystemPermissionId
import org.froonn.all_in_one.core.model.ThemeMode
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsActionRow
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow
import org.froonn.all_in_one.core.ui.text.asString

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AllInOneScaffold(
        title = stringResource(R.string.settings_title),
        onNavigateBack = onNavigateBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionHeader(title = stringResource(R.string.settings_section_appearance))
                SectionCard {
                    Column(
                        modifier = Modifier.padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = 16.dp,
                            bottom = 8.dp,
                        ),
                    ) {
                        ThemeModeSelector(
                            selected = state.settings.themeMode,
                            onSelected = viewModel::setThemeMode,
                        )
                    }
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_dynamic_color_title),
                        subtitle = stringResource(R.string.settings_dynamic_color_subtitle),
                        icon = Icons.Rounded.Palette,
                        checked = state.settings.dynamicColor,
                        onCheckedChange = viewModel::setDynamicColor,
                    )
                    SectionDivider()
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_amoled_title),
                        subtitle = stringResource(R.string.settings_amoled_subtitle),
                        icon = Icons.Rounded.Contrast,
                        checked = state.settings.amoledBlack,
                        enabled = state.settings.themeMode != ThemeMode.LIGHT,
                        onCheckedChange = viewModel::setAmoledBlack,
                    )
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.settings_section_language))
                SectionCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_language_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val options = listOf(
                                AppLanguage.SYSTEM to stringResource(R.string.settings_language_system),
                                AppLanguage.RUSSIAN to stringResource(R.string.settings_language_ru),
                                AppLanguage.BELARUSIAN to stringResource(R.string.settings_language_be),
                                AppLanguage.ENGLISH to stringResource(R.string.settings_language_en),
                            )
                            options.forEach { (language, label) ->
                                FilterChip(
                                    selected = state.currentLanguage == language,
                                    onClick = { viewModel.setAppLanguage(language) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }
            }

            if (state.featureToggles.isNotEmpty()) {
                item {
                    SectionHeader(title = stringResource(R.string.settings_section_hub_modules))
                    SectionCard {
                        state.featureToggles.forEachIndexed { index, item ->
                            if (index > 0) SectionDivider()
                            SettingsSwitchRow(
                                title = item.metadata.title.asString(),
                                checked = item.isVisible,
                                onCheckedChange = { visible ->
                                    viewModel.setFeatureVisible(item.metadata.id, visible)
                                },
                            )
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.settings_section_permissions))
                SectionCard {
                    state.permissions.forEachIndexed { index, status ->
                        if (index > 0) SectionDivider()
                        val (permTitle, permRationale) = localizedPermissionStrings(status.requirement.id)
                        SettingsActionRow(
                            title = permTitle,
                            subtitle = permRationale,
                            icon = Icons.Rounded.Security,
                            statusLabel = if (status.isGranted) {
                                stringResource(R.string.settings_permission_granted)
                            } else {
                                stringResource(R.string.settings_permission_open)
                            },
                            statusTone = if (status.isGranted) {
                                StatusTone.ACTIVE
                            } else if (status.requirement.isOptional) {
                                StatusTone.WARNING
                            } else {
                                StatusTone.ERROR
                            },
                            onClick = {
                                val intent = viewModel.createPermissionSettingsIntent(
                                    status.requirement.id,
                                )
                                runCatching { context.startActivity(intent) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun localizedPermissionStrings(id: SystemPermissionId): Pair<String, String> = when (id) {
    SystemPermissionId.POST_NOTIFICATIONS ->
        stringResource(R.string.perm_notifications_title) to stringResource(R.string.perm_notifications_rationale)
    SystemPermissionId.IGNORE_BATTERY_OPTIMIZATIONS ->
        stringResource(R.string.perm_battery_title) to stringResource(R.string.perm_battery_rationale)
    SystemPermissionId.MANAGE_EXTERNAL_STORAGE ->
        stringResource(R.string.perm_storage_title) to stringResource(R.string.perm_storage_rationale)
    SystemPermissionId.ACCESS_NOTIFICATION_POLICY ->
        stringResource(R.string.perm_dnd_title) to stringResource(R.string.perm_dnd_rationale)
    SystemPermissionId.NOTIFICATION_LISTENER ->
        stringResource(R.string.perm_listener_title) to stringResource(R.string.perm_listener_rationale)
}

@Composable
private fun ThemeModeSelector(
    selected: ThemeMode,
    onSelected: (ThemeMode) -> Unit,
) {
    val options = listOf(
        ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
        ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
        ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
    )

    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (mode, label) ->
            SegmentedButton(
                selected = selected == mode,
                onClick = { onSelected(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                label = { Text(label) },
            )
        }
    }
}
