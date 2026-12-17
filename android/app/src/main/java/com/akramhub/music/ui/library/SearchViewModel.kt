package com.akramhub.music.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.subsonic.SubsonicRepository
import com.akramhub.music.subsonic.SubsonicSearchResult
import com.akramhub.music.ui.common.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface SearchState {
    data object Idle : SearchState

    data object Loading : SearchState

    data object Empty : SearchState

    data class Error(val message: String) : SearchState

    data class Success(val result: SubsonicSearchResult) : SearchState
}

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: SubsonicRepository
) :
    ViewModel() {
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _state = MutableStateFlow<SearchState>(SearchState.Idle)
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private val retryTick = MutableStateFlow(0)

    init {
        val debouncedQuery = _query
            .debounce(DEBOUNCE_MILLIS)
            .map { it.trim() }
            .distinctUntilChanged()
        viewModelScope.launch {
            combine(debouncedQuery, retryTick) { text, _ -> text }
                .collectLatest { text -> runSearch(text) }
        }
    }

    fun onQueryChange(value: String) {
        _query.value = value
        if (value.isBlank()) {
            _state.value = SearchState.Idle
        }
    }

    fun retry() {
        retryTick.update { it + 1 }
    }

    private suspend fun runSearch(text: String) {
        if (text.isEmpty()) {
            _state.value = SearchState.Idle
            return
        }
        _state.value = SearchState.Loading
        val outcome = repository.search3(text).fold(
            onSuccess = { result ->
                if (result.isEmpty()) SearchState.Empty else SearchState.Success(result)
            },
            onFailure = { error -> SearchState.Error(error.userMessage()) }
        )
        // Ignore a late response when the user has already cleared or changed the query.
        if (_query.value.trim() == text) {
            _state.value = outcome
        }
    }

    private fun SubsonicSearchResult.isEmpty(): Boolean =
        artists.isEmpty() && albums.isEmpty() && songs.isEmpty()

    companion object {
        const val DEBOUNCE_MILLIS = 300L
    }
}
