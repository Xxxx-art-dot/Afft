package com.akramhub.music.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.akramhub.music.lyrics.EditableLyricLine
import com.akramhub.music.lyrics.LrcFormatter
import com.akramhub.music.lyrics.LrcParser
import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.LyricLine
import com.akramhub.music.lyrics.LyricsDocument
import com.akramhub.music.lyrics.LyricsException
import com.akramhub.music.lyrics.LyricsRepository
import com.akramhub.music.lyrics.MAX_MANUAL_LRC_BYTES
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface LyricsUiState {
    data object Idle : LyricsUiState

    data class Loading(val songId: String, val isFetching: Boolean = false) : LyricsUiState

    data class Synced(
        val songId: String,
        val lines: List<LyricLine>,
        val dominantDirection: LyricDirection,
        val updatedAt: String? = null
    ) : LyricsUiState

    data class Plain(
        val songId: String,
        val lines: List<String>,
        val dominantDirection: LyricDirection,
        val message: String? = null,
        val updatedAt: String? = null
    ) : LyricsUiState

    data class Instrumental(val songId: String, val message: String? = null) : LyricsUiState

    data class Missing(val songId: String) : LyricsUiState

    data class NotFound(val songId: String, val message: String? = null) : LyricsUiState

    data class Error(val songId: String, val message: String, val isAuthError: Boolean = false) :
        LyricsUiState
}

internal fun LyricsUiState.matchesSong(songId: String): Boolean = when (this) {
    is LyricsUiState.Idle -> false
    is LyricsUiState.Loading -> this.songId == songId
    is LyricsUiState.Synced -> this.songId == songId
    is LyricsUiState.Plain -> this.songId == songId
    is LyricsUiState.Instrumental -> this.songId == songId
    is LyricsUiState.Missing -> this.songId == songId
    is LyricsUiState.NotFound -> this.songId == songId
    is LyricsUiState.Error -> this.songId == songId
}

enum class LyricsEditorStep {
    EDIT,
    SYNC,
    PREVIEW
}

data class StampHistoryEntry(val lineIndex: Int, val previousTimestampMs: Long?)

data class LyricsEditorUiState(
    val songId: String,
    val step: LyricsEditorStep = LyricsEditorStep.EDIT,
    val rawText: String = "",
    val initialText: String = "",
    val lines: List<EditableLyricLine> = emptyList(),
    val nextLineIndex: Int = 0,
    val stampHistory: List<StampHistoryEntry> = emptyList(),
    val previewAsPlain: Boolean = false,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val isAuthError: Boolean = false,
    val downgradePromptDetail: String? = null,
    val showDiscardConfirm: Boolean = false,
    val existingWasSynced: Boolean = false
) {
    val lineCount: Int
        get() = LrcFormatter.splitLines(rawText).size

    val rawByteCount: Int
        get() = LrcFormatter.utf8ByteCount(LrcFormatter.formatPlain(rawText))

    val hasNullByte: Boolean
        get() = '\u0000' in rawText

    val generatedContent: String
        get() = if (previewAsPlain) {
            LrcFormatter.formatPlain(LrcFormatter.stripTimestamps(rawText))
        } else {
            LrcFormatter.formatLrc(lines)
        }

    val generatedByteCount: Int
        get() = LrcFormatter.utf8ByteCount(generatedContent)

    val stampedCount: Int
        get() = lines.count { it.timestampMs != null }

    val generatedIsSynced: Boolean
        get() = !previewAsPlain && stampedCount > 0

    val hasUnsavedChanges: Boolean
        get() = rawText != initialText || lines.any { it.timestampMs != null }
}

private const val DEFAULT_DOWNGRADE_MESSAGE =
    "This will replace existing synced lyrics with plain text."

@HiltViewModel
class LyricsViewModel @Inject constructor(private val repository: LyricsRepository) : ViewModel() {
    private val _state = MutableStateFlow<LyricsUiState>(LyricsUiState.Idle)
    val state: StateFlow<LyricsUiState> = _state.asStateFlow()

    private val _editorState = MutableStateFlow<LyricsEditorUiState?>(null)
    val editorState: StateFlow<LyricsEditorUiState?> = _editorState.asStateFlow()

    private var activeSongId: String? = null
    private var loadJob: Job? = null
    private var saveJob: Job? = null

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

    fun openEditor(songId: String) {
        val trimmedId = songId.trim()
        if (trimmedId.isEmpty()) return
        val current = _state.value
        val matching = if (current.matchesSong(trimmedId)) current else null
        val prefill = when (matching) {
            is LyricsUiState.Synced -> LrcFormatter.prefillFromSynced(matching.lines)
            is LyricsUiState.Plain -> LrcFormatter.prefillFromPlain(matching.lines)
            else -> ""
        }
        val wasSynced = matching is LyricsUiState.Synced
        saveJob?.cancel()
        _editorState.value = LyricsEditorUiState(
            songId = trimmedId,
            rawText = prefill,
            initialText = prefill,
            existingWasSynced = wasSynced
        )
    }

    fun updateEditorText(text: String) {
        _editorState.update { editor ->
            editor?.copy(rawText = text, errorMessage = null, isAuthError = false)
        }
    }

    fun startTapToSync() {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        val validationError = validateRawEditorText(editor.rawText)
        if (validationError != null) {
            setEditorError(validationError)
            return
        }
        val cleaned = LrcFormatter.splitLines(LrcFormatter.stripTimestamps(editor.rawText))
        val unchanged = editor.lines.map { it.text } == cleaned
        val nextLines = if (unchanged) {
            editor.lines
        } else {
            cleaned.mapIndexed { index, text ->
                EditableLyricLine(id = index.toLong(), text = text)
            }
        }
        _editorState.value = editor.copy(
            step = LyricsEditorStep.SYNC,
            lines = nextLines,
            nextLineIndex = if (unchanged) editor.nextLineIndex else 0,
            stampHistory = if (unchanged) editor.stampHistory else emptyList(),
            previewAsPlain = false,
            errorMessage = null,
            isAuthError = false
        )
    }

    fun openPlainPreview() {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        val validationError = validateRawEditorText(editor.rawText)
        if (validationError != null) {
            setEditorError(validationError)
            return
        }
        _editorState.value = editor.copy(
            step = LyricsEditorStep.PREVIEW,
            previewAsPlain = true,
            errorMessage = null,
            isAuthError = false,
            downgradePromptDetail = null
        )
    }

    fun selectSyncLine(index: Int) {
        _editorState.update { editor ->
            if (editor == null || index !in editor.lines.indices) {
                editor
            } else {
                editor.copy(nextLineIndex = index)
            }
        }
    }

    fun stampNextLine(positionMs: Long) {
        _editorState.update { editor ->
            if (editor == null || editor.nextLineIndex !in editor.lines.indices) {
                return@update editor
            }
            val target = editor.nextLineIndex
            val clamped = positionMs.coerceAtLeast(0L)
            val existing = editor.lines[target]
            val updatedLines = editor.lines.toMutableList()
            updatedLines[target] = existing.copy(timestampMs = clamped)
            val nextUnstamped = (target + 1 until updatedLines.size)
                .firstOrNull { updatedLines[it].timestampMs == null }
            val nextIndex = nextUnstamped ?: (target + 1).coerceAtMost(updatedLines.size)
            val historyEntry = StampHistoryEntry(
                lineIndex = target,
                previousTimestampMs = existing.timestampMs
            )
            editor.copy(
                lines = updatedLines,
                nextLineIndex = nextIndex,
                stampHistory = editor.stampHistory + historyEntry,
                errorMessage = null
            )
        }
    }

    fun undoLastStamp() {
        _editorState.update { editor ->
            val last = editor?.stampHistory?.lastOrNull() ?: return@update editor
            if (last.lineIndex !in editor.lines.indices) return@update editor
            val updatedLines = editor.lines.toMutableList()
            updatedLines[last.lineIndex] = updatedLines[last.lineIndex].copy(
                timestampMs = last.previousTimestampMs
            )
            editor.copy(
                lines = updatedLines,
                nextLineIndex = last.lineIndex,
                stampHistory = editor.stampHistory.dropLast(1)
            )
        }
    }

    fun nudgeLine(index: Int, deltaMs: Long) {
        _editorState.update { editor ->
            if (editor == null || index !in editor.lines.indices) return@update editor
            val currentTs = editor.lines[index].timestampMs ?: return@update editor
            val updatedLines = editor.lines.toMutableList()
            updatedLines[index] = editor.lines[index].copy(
                timestampMs = (currentTs + deltaMs).coerceAtLeast(0L)
            )
            editor.copy(lines = updatedLines)
        }
    }

    fun resetStamps() {
        _editorState.update { editor ->
            editor?.copy(
                lines = editor.lines.map { it.copy(timestampMs = null) },
                nextLineIndex = 0,
                stampHistory = emptyList()
            )
        }
    }

    fun openSyncPreview() {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        if (editor.lines.isEmpty()) {
            setEditorError("Add at least one line of lyrics first.")
            return
        }
        _editorState.value = editor.copy(
            step = LyricsEditorStep.PREVIEW,
            previewAsPlain = false,
            errorMessage = null,
            isAuthError = false,
            downgradePromptDetail = null
        )
    }

    fun stepBackInEditor() {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        when (editor.step) {
            LyricsEditorStep.PREVIEW -> {
                val target = if (editor.previewAsPlain || editor.lines.isEmpty()) {
                    LyricsEditorStep.EDIT
                } else {
                    LyricsEditorStep.SYNC
                }
                _editorState.value = editor.copy(
                    step = target,
                    errorMessage = null,
                    isAuthError = false,
                    downgradePromptDetail = null
                )
            }
            LyricsEditorStep.SYNC -> {
                _editorState.value = editor.copy(
                    step = LyricsEditorStep.EDIT,
                    errorMessage = null,
                    isAuthError = false
                )
            }
            LyricsEditorStep.EDIT -> requestCloseEditor()
        }
    }

    fun requestCloseEditor() {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        if (editor.hasUnsavedChanges) {
            _editorState.value = editor.copy(showDiscardConfirm = true)
        } else {
            _editorState.value = null
        }
    }

    fun cancelDiscardEditor() {
        _editorState.update { it?.copy(showDiscardConfirm = false) }
    }

    fun confirmDiscardEditor() {
        saveJob?.cancel()
        _editorState.value = null
    }

    fun dismissDowngradePrompt() {
        _editorState.update { it?.copy(downgradePromptDetail = null) }
    }

    fun confirmDowngradeAndSave() {
        saveEditorLyrics(allowDowngrade = true)
    }

    fun saveEditorLyrics(allowDowngrade: Boolean = false) {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        val content = editor.generatedContent
        if (content.isBlank()) {
            setEditorError("Lyrics must not be empty.")
            return
        }
        if ('\u0000' in content) {
            setEditorError("Lyrics cannot contain null characters.")
            return
        }
        if (LrcFormatter.utf8ByteCount(content) > MAX_MANUAL_LRC_BYTES) {
            setEditorError("Lyrics exceed the 256 KiB limit.")
            return
        }
        _editorState.value = editor.copy(
            isSaving = true,
            errorMessage = null,
            isAuthError = false,
            downgradePromptDetail = null
        )
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            val result = repository.saveLyrics(
                songId = editor.songId,
                content = content,
                overwrite = true,
                allowDowngrade = allowDowngrade,
                fullScan = false
            )
            result.fold(
                onSuccess = { saved ->
                    if (activeSongId == null || activeSongId == saved.songId) {
                        loadJob?.cancel()
                        activeSongId = saved.songId
                        _state.value = saved.document.toUiState()
                    }
                    _editorState.value = null
                },
                onFailure = { throwable ->
                    handleSaveFailure(throwable)
                }
            )
        }
    }

    private fun handleSaveFailure(throwable: Throwable) {
        _editorState.update { current ->
            if (current == null) return@update null
            if (throwable is LyricsException.DowngradeRequired) {
                val detail = throwable.message?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_DOWNGRADE_MESSAGE
                current.copy(isSaving = false, downgradePromptDetail = detail)
            } else {
                val isAuth = throwable is LyricsException.Unauthorized ||
                    throwable is LyricsException.NotAuthenticated
                val message = throwable.message?.takeIf { it.isNotBlank() }
                    ?: "Unable to save lyrics"
                current.copy(isSaving = false, errorMessage = message, isAuthError = isAuth)
            }
        }
    }

    private fun validateRawEditorText(rawText: String): String? {
        if ('\u0000' in rawText) return "Lyrics cannot contain null characters."
        val stripped = LrcFormatter.stripTimestamps(rawText)
        val formatted = LrcFormatter.formatPlain(stripped)
        if (formatted.isEmpty()) return "Add at least one line of lyrics first."
        if (LrcFormatter.utf8ByteCount(formatted) > MAX_MANUAL_LRC_BYTES) {
            return "Lyrics exceed the 256 KiB limit."
        }
        return null
    }

    private fun setEditorError(message: String) {
        _editorState.update { it?.copy(errorMessage = message, isAuthError = false) }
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
            dominantDirection = LrcParser.detectDominantDirection(lines.map { it.text }),
            updatedAt = updatedAt
        )
        is LyricsDocument.Plain -> {
            val plainLines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            LyricsUiState.Plain(
                songId = songId,
                lines = plainLines,
                dominantDirection = LrcParser.detectDominantDirection(plainLines),
                message = message,
                updatedAt = updatedAt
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
