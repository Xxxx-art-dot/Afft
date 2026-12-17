package com.akramhub.music.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.subsonic.SubsonicArtist
import com.akramhub.music.subsonic.SubsonicRepository
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.common.toLoadState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class ArtistsViewModel @Inject constructor(
    private val repository: SubsonicRepository
) :
    ViewModel() {
    private val _state = MutableStateFlow<LoadState<List<SubsonicArtist>>>(LoadState.Loading)
    val state: StateFlow<LoadState<List<SubsonicArtist>>> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        load()
    }

    fun retry() {
        load()
    }

    private fun load() {
        loadJob?.cancel()
        _state.value = LoadState.Loading
        loadJob = viewModelScope.launch {
            _state.value = repository.getArtists().toLoadState { it.isEmpty() }
        }
    }
}
