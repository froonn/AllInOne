package org.froonn.all_in_one.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.ThemeMode
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.SettingsActionRow
import org.froonn.all_in_one.core.ui.components.SettingsSwitchRow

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
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AllInOneScaffold(
        title = "Настройки",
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
                SectionHeader(title = "Внешний вид")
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
                        title = "Динамические цвета",
                        subtitle = "Material You под обои Galaxy S24",
                        icon = Icons.Rounded.Palette,
                        checked = state.settings.dynamicColor,
                        onCheckedChange = viewModel::setDynamicColor,
                    )
                    SectionDivider()
                    SettingsSwitchRow(
                        title = "AMOLED чёрный",
                        subtitle = "Чисто чёрный фон #000000 в тёмной теме",
                        icon = Icons.Rounded.Contrast,
                        checked = state.settings.amoledBlack,
                        enabled = state.settings.themeMode != ThemeMode.LIGHT,
                        onCheckedChange = viewModel::setAmoledBlack,
                    )
                }
            }

            if (state.featureToggles.isNotEmpty()) {
                item {
                    SectionHeader(title = "Модули на хабе")
                    SectionCard {
                        state.featureToggles.forEachIndexed { index, item ->
                            if (index > 0) SectionDivider()
                            SettingsSwitchRow(
                                title = item.metadata.title,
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
                SectionHeader(title = "Здоровье системы и разрешения")
                SectionCard {
                    state.permissions.forEachIndexed { index, status ->
                        if (index > 0) SectionDivider()
                        SettingsActionRow(
                            title = status.requirement.title,
                            subtitle = status.requirement.rationale,
                            icon = Icons.Rounded.Security,
                            statusLabel = if (status.isGranted) "Выдано" else "Открыть",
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
private fun ThemeModeSelector(
    selected: ThemeMode,
    onSelected: (ThemeMode) -> Unit,
) {
    val options = listOf(
        ThemeMode.SYSTEM to "Система",
        ThemeMode.LIGHT to "Светлая",
        ThemeMode.DARK to "Тёмная",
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
