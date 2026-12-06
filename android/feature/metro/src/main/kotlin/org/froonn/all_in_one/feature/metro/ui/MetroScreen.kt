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
import androidx.compose.runtime.remember
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroLanguage
import org.froonn.all_in_one.feature.metro.model.formatTripsCountRu

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MetroScreen(
    viewModel: MetroViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AllInOneScaffold(
        title = "Проездной метро",
        onNavigateBack = onNavigateBack,
        actions = {
            IconButton(onClick = viewModel::openAddCardSheet) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Добавить карту",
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
                                lowTripsThreshold = state.lowTripsThreshold,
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
                            SectionHeader(title = "Детали по карте")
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
                SectionHeader(title = "Фон и уведомления")
                SectionCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Язык ответа metropoliten.by",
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
                            text = "Фоновое автообновление",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val intervals = listOf(0 to "Выкл", 3 to "3 ч", 6 to "6 ч", 12 to "12 ч", 24 to "24 ч")
                            intervals.forEach { (hours, label) ->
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
                            text = "Напоминать при остатке",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val thresholds = listOf(0 to "Выкл", 2 to "≤ 2", 3 to "≤ 3", 5 to "≤ 5")
                            thresholds.forEach { (threshold, label) ->
                                FilterChip(
                                    selected = state.lowTripsThreshold == threshold,
                                    onClick = { viewModel.setLowTripsThreshold(threshold) },
                                    label = { Text(label) },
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
    lowTripsThreshold: Int,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val cache = card.cache

    val (statusLabel, statusTone) = when {
        cache == null -> "Не проверялась" to StatusTone.NEUTRAL
        !cache.cardFound -> "Не найдена" to StatusTone.ERROR
        cache.remainingTrips != null && lowTripsThreshold > 0 && cache.remainingTrips <= lowTripsThreshold ->
            "Мало поездок" to StatusTone.WARNING
        else -> "Актуально" to StatusTone.ACTIVE
    }

    val headline = when {
        cache == null -> "Нет данных"
        !cache.cardFound -> "Карта не найдена"
        cache.remainingTrips != null -> formatTripsCountRu(cache.remainingTrips)
        cache.validUntil != null -> "до ${cache.validUntil}"
        else -> "Данные получены"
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
                    text = "Действует до ${cache.validUntil}",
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
                Text(
                    text = cache?.let {
                        "Обновлено ${MetroTimeFormatter.formatRelative(it.updatedAtMillis)}"
                    } ?: "Нажмите ↻ для проверки",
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
                            contentDescription = "Редактировать карту",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Удалить карту",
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
                                contentDescription = "Обновить остаток",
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
                    text = if (hasCache) "Показан оффлайн-кэш" else "Не удалось обновить",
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
                Text("Ок", color = warning.content)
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
                text = "Добавьте проездной Минского метро",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Введите 16 цифр с карты — остаток поездок и срок действия сохраняются в оффлайн-кэш и доступны прямо в метро без сети.",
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
                Text("Добавить карту")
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
                text = if (editor.editingCardId == null) "Новая карта метро" else "Редактировать карту",
                style = MaterialTheme.typography.titleLarge,
            )

            OutlinedTextField(
                value = editor.name,
                onValueChange = onNameChange,
                label = { Text("Название (например, Основная)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            val cardNumberTransformation = remember { CardNumberVisualTransformation() }

            OutlinedTextField(
                value = editor.number,
                onValueChange = onNumberChange,
                label = { Text("Номер карты") },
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
                    Text("Отмена")
                }
                Button(
                    onClick = onSave,
                    enabled = editor.number.length == 16,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Сохранить")
                }
            }
        }
    }
}
