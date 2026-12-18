package com.akramhub.music.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.lyrics.LrcParser
import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.LyricLine
import com.akramhub.music.lyrics.LyricsDocument
import com.akramhub.music.lyrics.LyricsException
import com.akramhub.music.lyrics.LyricsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface LyricsUiState {
    data object Idle : LyricsUiState

    data class Loading(val songId: String, val isFetching: Boolean = false) : LyricsUiState

    data class Synced(
        val songId: String,
        val lines: List<LyricLine>,
        val dominantDirection: LyricDirection
    ) : LyricsUiState

    data class Plain(
        val songId: String,
        val lines: List<String>,
        val dominantDirection: LyricDirection,
        val message: String? = null
    ) : LyricsUiState

    data class Instrumental(val songId: String, val message: String? = null) : LyricsUiState

    data class Missing(val songId: String) : LyricsUiState

    data class NotFound(val songId: String, val message: String? = null) : LyricsUiState

    data class Error(
        val songId: String,
        val message: String,
        val isAuthError: Boolean = false
    ) : LyricsUiState
}

@HiltViewModel
class LyricsViewModel @Inject constructor(private val repository: LyricsRepository) : ViewModel() {
    private val _state = MutableStateFlow<LyricsUiState>(LyricsUiState.Idle)
    val state: StateFlow<LyricsUiState> = _state.asStateFlow()

    private var activeSongId: String? = null
    private var loadJob: Job? = null

    fun loadLyrics(songId: String, forceReload: Boolean = false) {
        val trimmedId = songId.trim()
        if (trimmedId.isEmpty()) {
            loadJob?.cancel()
            activeSongId = null
            _state.value = LyricsUiState.Idle
            return
        }
        val current = _state.value
        val alreadyLoaded = activeSongId == trimmedId &&
            current !is LyricsUiState.Idle &&
            current !is LyricsUiState.Error
        if (!forceReload && alreadyLoaded) return

        loadJob?.cancel()
        activeSongId = trimmedId
        loadJob = viewModelScope.launch {
            performLoad(trimmedId)
        }
    }

    fun retry() {
        val songId = activeSongId ?: return
        loadLyrics(songId, forceReload = true)
    }

    fun fetchLyrics(songId: String, force: Boolean = false) {
        val trimmedId = songId.trim()
        if (trimmedId.isEmpty()) return

        loadJob?.cancel()
        activeSongId = trimmedId
        _state.value = LyricsUiState.Loading(songId = trimmedId, isFetching = true)
        loadJob = viewModelScope.launch {
            val result = repository.fetchLyrics(trimmedId, force = force)
            result.fold(
                onSuccess = { document ->
                    if (document is LyricsDocument.Exists) {
                        performLoad(trimmedId)
                    } else {
                        _state.value = document.toUiState()
                    }
                },
                onFailure = { throwable ->
                    _state.value = mapError(trimmedId, throwable)
                }
            )
        }
    }

    private suspend fun performLoad(songId: String) {
        _state.value = LyricsUiState.Loading(songId = songId, isFetching = false)
        val result = repository.getLyrics(songId)
        _state.value = result.fold(
            onSuccess = { document -> document.toUiState() },
            onFailure = { throwable -> mapError(songId, throwable) }
        )
    }

    private fun LyricsDocument.toUiState(): LyricsUiState = when (this) {
        is LyricsDocument.Synced -> LyricsUiState.Synced(
            songId = songId,
            lines = lines,
            dominantDirection = LrcParser.detectDominantDirection(lines.map { it.text })
        )
        is LyricsDocument.Plain -> {
            val plainLines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            LyricsUiState.Plain(
                songId = songId,
                lines = plainLines,
                dominantDirection = LrcParser.detectDominantDirection(plainLines),
                message = message
            )
        }
        is LyricsDocument.Instrumental -> LyricsUiState.Instrumental(
            songId = songId,
            message = message
        )
        is LyricsDocument.Missing -> LyricsUiState.Missing(songId = songId)
        is LyricsDocument.NotFound -> LyricsUiState.NotFound(songId = songId, message = message)
        is LyricsDocument.Exists -> LyricsUiState.Error(
            songId = songId,
            message = message ?: "Lyrics already exist on server; retry to reload."
        )
    }

    private fun mapError(songId: String, throwable: Throwable): LyricsUiState.Error {
        val isAuthError = throwable is LyricsException.Unauthorized ||
            throwable is LyricsException.NotAuthenticated
        val message = throwable.message?.takeIf { it.isNotBlank() } ?: "Unable to load lyrics"
        return LyricsUiState.Error(songId = songId, message = message, isAuthError = isAuthError)
    }
}
