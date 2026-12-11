package org.froonn.all_in_one.feature.metro.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.feature.metro.data.MetroRepository
import org.froonn.all_in_one.feature.metro.model.MetroCard
import org.froonn.all_in_one.feature.metro.model.MetroLanguage
import org.froonn.all_in_one.feature.metro.model.MetroStorageState
import org.froonn.all_in_one.feature.metro.work.MetroSyncScheduler

data class CardEditorState(
    val editingCardId: String? = null,
    val name: String = "",
    val number: String = "",
    val validationError: String? = null,
)

data class MetroUiState(
    val cards: List<MetroCard> = emptyList(),
    val language: MetroLanguage = MetroLanguage.RU,
    val autoRefreshIntervalHours: Int = 6,
    val lowTripsThresholds: List<Int> = MetroStorageState.DEFAULT_TRIP_THRESHOLDS,
    val lowDaysThresholds: List<Int> = MetroStorageState.DEFAULT_DAY_THRESHOLDS,
    val refreshingCardIds: Set<String> = emptySet(),
    val errorBanner: String? = null,
    val editor: CardEditorState? = null,
) {
    val isAnyRefreshing: Boolean get() = refreshingCardIds.isNotEmpty()
}

class MetroViewModel(
    private val repository: MetroRepository,
    private val syncScheduler: MetroSyncScheduler,
) : ViewModel() {

    private val transientState = MutableStateFlow(TransientMetroState())

    val uiState: StateFlow<MetroUiState> = combine(
        repository.state,
        transientState,
    ) { storage, transient ->
        MetroUiState(
            cards = storage.cards,
            language = storage.language,
            autoRefreshIntervalHours = storage.autoRefreshIntervalHours,
            lowTripsThresholds = storage.effectiveTripThresholds,
            lowDaysThresholds = storage.effectiveDayThresholds,
            refreshingCardIds = transient.refreshingCardIds,
            errorBanner = transient.errorBanner,
            editor = transient.editor,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MetroUiState(),
    )

    fun openAddCardSheet() {
        transientState.update {
            it.copy(editor = CardEditorState(name = "", number = ""))
        }
    }

    fun openEditCardSheet(card: MetroCard) {
        transientState.update {
            it.copy(
                editor = CardEditorState(
                    editingCardId = card.id,
                    name = card.name,
                    number = card.number,
                ),
            )
        }
    }

    fun dismissCardSheet() {
        transientState.update { it.copy(editor = null) }
    }

    fun onEditorNameChanged(value: String) {
        transientState.update { state ->
            state.copy(editor = state.editor?.copy(name = value, validationError = null))
        }
    }

    fun onEditorNumberChanged(value: String) {
        val digitsOnly = value.filter { it.isDigit() }.take(16)
        transientState.update { state ->
            state.copy(editor = state.editor?.copy(number = digitsOnly, validationError = null))
        }
    }

    fun saveEditorCard() {
        val editor = transientState.value.editor ?: return
        viewModelScope.launch {
            val result = if (editor.editingCardId == null) {
                repository.addCard(editor.name, editor.number)
            } else {
                repository.updateCard(editor.editingCardId, editor.name, editor.number)
            }

            when (result) {
                is AppResult.Failure -> {
                    transientState.update { state ->
                        state.copy(editor = state.editor?.copy(validationError = result.error.message))
                    }
                }
                is AppResult.Success -> {
                    transientState.update { it.copy(editor = null, errorBanner = null) }
                    refreshCard(result.value.id)
                }
            }
        }
    }

    fun deleteCard(cardId: String) {
        viewModelScope.launch {
            repository.deleteCard(cardId)
        }
    }

    fun refreshCard(cardId: String) {
        viewModelScope.launch {
            transientState.update {
                it.copy(
                    refreshingCardIds = it.refreshingCardIds + cardId,
                    errorBanner = null,
                )
            }
            val result = repository.refreshCard(cardId)
            transientState.update { state ->
                state.copy(
                    refreshingCardIds = state.refreshingCardIds - cardId,
                    errorBanner = (result as? AppResult.Failure)?.error?.message,
                )
            }
        }
    }

    fun dismissErrorBanner() {
        transientState.update { it.copy(errorBanner = null) }
    }

    fun setLanguage(language: MetroLanguage) {
        viewModelScope.launch {
            repository.setLanguage(language)
        }
    }

    fun setAutoRefreshIntervalHours(hours: Int) {
        viewModelScope.launch {
            repository.setAutoRefreshIntervalHours(hours)
            syncScheduler.schedule(hours)
        }
    }

    fun toggleLowTripsThreshold(threshold: Int) {
        viewModelScope.launch {
            val current = uiState.value.lowTripsThresholds
            val next = if (threshold in current) {
                current - threshold
            } else {
                current + threshold
            }
            repository.setLowTripsThresholds(next)
        }
    }

    fun clearLowTripsThresholds() {
        viewModelScope.launch {
            repository.setLowTripsThresholds(emptyList())
        }
    }

    fun toggleLowDaysThreshold(days: Int) {
        viewModelScope.launch {
            val current = uiState.value.lowDaysThresholds
            val next = if (days in current) {
                current - days
            } else {
                current + days
            }
            repository.setLowDaysThresholds(next)
        }
    }

    fun clearLowDaysThresholds() {
        viewModelScope.launch {
            repository.setLowDaysThresholds(emptyList())
        }
    }

    private data class TransientMetroState(
        val refreshingCardIds: Set<String> = emptySet(),
        val errorBanner: String? = null,
        val editor: CardEditorState? = null,
    )
}
