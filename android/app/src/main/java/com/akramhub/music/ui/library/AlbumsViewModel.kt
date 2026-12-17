package com.akramhub.music.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.subsonic.AlbumListType
import com.akramhub.music.subsonic.SubsonicAlbum
import com.akramhub.music.subsonic.SubsonicRepository
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.common.toLoadState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AlbumsUiState(
    val selectedType: AlbumListType = AlbumListType.NEWEST,
    val content: LoadState<List<SubsonicAlbum>> = LoadState.Loading
)

@HiltViewModel
class AlbumsViewModel @Inject constructor(
    private val repository: SubsonicRepository
) :
    ViewModel() {
    private val _uiState = MutableStateFlow(AlbumsUiState())
    val uiState: StateFlow<AlbumsUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    init {
        load(AlbumListType.NEWEST)
    }

    fun selectType(type: AlbumListType) {
        if (type == _uiState.value.selectedType) return
        load(type)
    }

    fun retry() {
        load(_uiState.value.selectedType)
    }

    private fun load(type: AlbumListType) {
        loadJob?.cancel()
        _uiState.value = AlbumsUiState(selectedType = type, content = LoadState.Loading)
        loadJob = viewModelScope.launch {
            val content = repository.getAlbumList(type = type, size = PAGE_SIZE)
                .toLoadState { it.isEmpty() }
            _uiState.update { it.copy(content = content) }
        }
    }

    companion object {
        const val PAGE_SIZE = 100
    }
}
