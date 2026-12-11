package org.froonn.all_in_one.feature.metro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DirectionsSubway
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.core.common.formatGroupedDigits
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionDivider
import org.froonn.all_in_one.core.ui.components.SectionHeader
import org.froonn.all_in_one.core.ui.components.StatusPill
import org.froonn.all_in_one.core.ui.theme.AllInOneThemeTokens
import org.froonn.all_in_one.core.ui.theme.monospace
import org.froonn.all_in_one.core.ui.theme.tabular
import org.froonn.all_in_one.feature.metro.R
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroCardAlert
import org.froonn.all_in_one.feature.metro.model.MetroExpiryCalculator
import org.froonn.all_in_one.feature.metro.model.MetroLanguage

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MetroScreen(
    viewModel: MetroViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AllInOneScaffold(
        title = stringResource(R.string.metro_screen_title),
        onNavigateBack = onNavigateBack,
        actions = {
            IconButton(onClick = viewModel::openAddCardSheet) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.metro_add_card_cd),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.cards.isEmpty()) {
                item {
                    EmptyMetroCard(onAddCard = viewModel::openAddCardSheet)
                }
            } else {
                item {
                    val pagerState = rememberPagerState(pageCount = { state.cards.size })
                    val currentCard = state.cards.getOrNull(pagerState.currentPage) ?: state.cards.first()

                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HorizontalPager(
                            state = pagerState,
                            pageSpacing = 12.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) { page ->
                            val card = state.cards[page]
                            TransitCardView(
                                card = card,
                                lowTripsThresholds = state.lowTripsThresholds,
                                lowDaysThresholds = state.lowDaysThresholds,
                                isRefreshing = card.id in state.refreshingCardIds,
                                onRefresh = { viewModel.refreshCard(card.id) },
                                onEdit = { viewModel.openEditCardSheet(card) },
                                onDelete = { viewModel.deleteCard(card.id) },
                            )
                        }

                        if (state.cards.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                repeat(state.cards.size) { index ->
                                    val selected = pagerState.currentPage == index
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 3.dp)
                                            .size(if (selected) 8.dp else 6.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (selected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.outlineVariant
                                                },
                                            ),
                                    )
                                }
                            }
                        }

                        if (state.errorBanner != null) {
                            OfflineWarningBanner(
                                message = state.errorBanner.orEmpty(),
                                hasCache = currentCard.cache != null,
                                onDismiss = viewModel::dismissErrorBanner,
                            )
                        }

                        val detailLines = currentCard.cache?.detailLines.orEmpty()
                        if (detailLines.isNotEmpty()) {
                            SectionHeader(title = stringResource(R.string.metro_section_details))
                            SectionCard {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    detailLines.forEach { line ->
                                        Text(
                                            text = "• $line",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.metro_section_background))
                SectionCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.metro_api_language_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            MetroLanguage.entries.forEachIndexed { index, lang ->
                                SegmentedButton(
                                    selected = state.language == lang,
                                    onClick = { viewModel.setLanguage(lang) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = MetroLanguage.entries.size,
                                    ),
                                    label = { Text(lang.label) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.metro_auto_refresh_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val intervals = listOf(0, 3, 6, 12, 24)
                            intervals.forEach { hours ->
                                val label = if (hours == 0) {
                                    stringResource(R.string.metro_option_off)
                                } else {
                                    stringResource(R.string.metro_option_hours, hours)
                                }
                                FilterChip(
                                    selected = state.autoRefreshIntervalHours == hours,
                                    onClick = { viewModel.setAutoRefreshIntervalHours(hours) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.metro_low_threshold_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.metro_multi_threshold_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = state.lowTripsThresholds.isEmpty(),
                                onClick = viewModel::clearLowTripsThresholds,
                                label = { Text(stringResource(R.string.metro_option_off)) },
                            )
                            val thresholds = listOf(1, 2, 3, 5, 10)
                            thresholds.forEach { threshold ->
                                FilterChip(
                                    selected = threshold in state.lowTripsThresholds,
                                    onClick = { viewModel.toggleLowTripsThreshold(threshold) },
                                    label = { Text(stringResource(R.string.metro_option_lte, threshold)) },
                                )
                            }
                        }
                    }

                    SectionDivider()

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.metro_low_days_label),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.metro_multi_threshold_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = state.lowDaysThresholds.isEmpty(),
                                onClick = viewModel::clearLowDaysThresholds,
                                label = { Text(stringResource(R.string.metro_option_off)) },
                            )
                            val dayThresholds = listOf(1, 3, 5, 7, 14)
                            dayThresholds.forEach { days ->
                                FilterChip(
                                    selected = days in state.lowDaysThresholds,
                                    onClick = { viewModel.toggleLowDaysThreshold(days) },
                                    label = { Text(stringResource(R.string.metro_option_days_lte, days)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val editor = state.editor
    if (editor != null) {
        CardEditorBottomSheet(
            editor = editor,
            onNameChange = viewModel::onEditorNameChanged,
            onNumberChange = viewModel::onEditorNumberChanged,
            onDismiss = viewModel::dismissCardSheet,
            onSave = viewModel::saveEditorCard,
        )
    }
}

@Composable
private fun TransitCardView(
    card: MetroCard,
    lowTripsThresholds: List<Int>,
    lowDaysThresholds: List<Int>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val cache = card.cache
    val alert = MetroExpiryCalculator.evaluateAlert(
        cache = cache,
        lowTripsThresholds = lowTripsThresholds,
        lowDaysThresholds = lowDaysThresholds,
    )

    val (statusLabel, statusTone) = when {
        cache == null -> stringResource(R.string.metro_status_unchecked) to StatusTone.NEUTRAL
        !cache.cardFound -> stringResource(R.string.metro_status_not_found) to StatusTone.ERROR
        alert is MetroCardAlert.Expired -> stringResource(R.string.metro_status_expired) to StatusTone.ERROR
        alert is MetroCardAlert.LowTrips -> stringResource(R.string.metro_status_low_trips) to StatusTone.WARNING
        alert is MetroCardAlert.ExpiringSoon -> stringResource(R.string.metro_status_expiring_soon) to StatusTone.WARNING
        else -> stringResource(R.string.metro_status_active) to StatusTone.ACTIVE
    }

    val headline = when {
        cache == null -> stringResource(R.string.metro_headline_no_data)
        !cache.cardFound -> stringResource(R.string.metro_headline_not_found)
        cache.remainingTrips != null ->
            pluralStringResource(R.plurals.metro_trips_count, cache.remainingTrips, cache.remainingTrips)
        cache.validUntil != null -> stringResource(R.string.metro_valid_until_short, cache.validUntil)
        else -> stringResource(R.string.metro_headline_received)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsSubway,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = card.name.uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(label = statusLabel, tone = statusTone)
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = headline,
                style = MaterialTheme.typography.displaySmall.tabular(),
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (cache?.remainingTrips != null && cache.validUntil != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.metro_valid_until_full, cache.validUntil),
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = formatGroupedDigits(card.number),
                style = MaterialTheme.typography.titleMedium.monospace(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val updatedLabel = cache?.let {
                    stringResource(
                        R.string.metro_updated_full,
                        MetroTimeFormatter.formatRelative(context, it.updatedAtMillis),
                    )
                } ?: stringResource(R.string.metro_tap_refresh)

                Text(
                    text = updatedLabel,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = stringResource(R.string.metro_edit_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.metro_delete_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                    FilledTonalIconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                            onRefresh()
                        },
                        enabled = !isRefreshing,
                        modifier = Modifier.size(40.dp),
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.metro_refresh_cd),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineWarningBanner(
    message: String,
    hasCache: Boolean,
    onDismiss: () -> Unit,
) {
    val warning = AllInOneThemeTokens.statusColors.warning
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = warning.container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = warning.content,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hasCache) {
                        stringResource(R.string.metro_offline_cached_title)
                    } else {
                        stringResource(R.string.metro_offline_failed_title)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = warning.content,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = warning.content.copy(alpha = 0.9f),
                )
            }
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.metro_ok), color = warning.content)
            }
        }
    }
}

@Composable
private fun EmptyMetroCard(onAddCard: () -> Unit) {
    SectionCard {
        Column(modifier = Modifier.padding(20.dp)) {
            Icon(
                imageVector = Icons.Rounded.DirectionsSubway,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.metro_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.metro_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            FilledTonalButton(
                onClick = onAddCard,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.metro_empty_cta))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardEditorBottomSheet(
    editor: CardEditorState,
    onNameChange: (String) -> Unit,
    onNumberChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (editor.editingCardId == null) {
                    stringResource(R.string.metro_editor_title_new)
                } else {
                    stringResource(R.string.metro_editor_title_edit)
                },
                style = MaterialTheme.typography.titleLarge,
            )

            OutlinedTextField(
                value = editor.name,
                onValueChange = onNameChange,
                label = { Text(stringResource(R.string.metro_editor_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            val cardNumberTransformation = remember { CardNumberVisualTransformation() }

            OutlinedTextField(
                value = editor.number,
                onValueChange = onNumberChange,
                label = { Text(stringResource(R.string.metro_editor_number_label)) },
                placeholder = {
                    Text(
                        text = "0000 0000 0000 0000",
                        style = MaterialTheme.typography.titleLarge.monospace().copy(
                            letterSpacing = 1.5.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                },
                supportingText = editor.validationError?.let { error ->
                    { Text(text = error) }
                },
                isError = editor.validationError != null,
                singleLine = true,
                visualTransformation = cardNumberTransformation,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                textStyle = MaterialTheme.typography.titleLarge.monospace().copy(
                    letterSpacing = 1.5.sp,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.metro_editor_cancel))
                }
                Button(
                    onClick = onSave,
                    enabled = editor.number.length == 16,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.metro_editor_save))
                }
            }
        }
    }
}
