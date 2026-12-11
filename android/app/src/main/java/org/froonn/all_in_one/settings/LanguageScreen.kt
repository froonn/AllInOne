package org.froonn.all_in_one.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.R
import org.froonn.all_in_one.core.model.AppLanguage
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider

private data class LanguageOption(
    val language: AppLanguage,
    val nativeTitle: String,
    val localizedSubtitle: String,
)

@Composable
fun LanguageScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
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

    val options = listOf(
        LanguageOption(
            language = AppLanguage.SYSTEM,
            nativeTitle = stringResource(R.string.settings_language_system),
            localizedSubtitle = stringResource(R.string.settings_language_system_desc),
        ),
        LanguageOption(
            language = AppLanguage.ENGLISH,
            nativeTitle = stringResource(R.string.settings_language_en),
            localizedSubtitle = stringResource(R.string.settings_language_en_desc),
        ),
        LanguageOption(
            language = AppLanguage.RUSSIAN,
            nativeTitle = stringResource(R.string.settings_language_ru),
            localizedSubtitle = stringResource(R.string.settings_language_ru_desc),
        ),
        LanguageOption(
            language = AppLanguage.BELARUSIAN,
            nativeTitle = stringResource(R.string.settings_language_be),
            localizedSubtitle = stringResource(R.string.settings_language_be_desc),
        ),
        LanguageOption(
            language = AppLanguage.POLISH,
            nativeTitle = stringResource(R.string.settings_language_pl),
            localizedSubtitle = stringResource(R.string.settings_language_pl_desc),
        ),
    )

    AllInOneScaffold(
        title = stringResource(R.string.settings_section_language),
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
                SectionCard {
                    Text(
                        text = stringResource(R.string.settings_section_language),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(
                            start = 18.dp,
                            end = 18.dp,
                            top = 16.dp,
                            bottom = 6.dp,
                        ),
                    )
                    options.forEachIndexed { index, option ->
                        if (index > 0) SectionDivider()
                        LanguageRadioRow(
                            nativeTitle = option.nativeTitle,
                            localizedSubtitle = option.localizedSubtitle,
                            selected = state.currentLanguage == option.language,
                            onClick = { viewModel.setAppLanguage(option.language) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageRadioRow(
    nativeTitle: String,
    localizedSubtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = nativeTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = localizedSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
