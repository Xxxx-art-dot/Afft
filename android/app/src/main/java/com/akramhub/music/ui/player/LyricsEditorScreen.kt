package com.akramhub.music.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.akramhub.music.R
import com.akramhub.music.lyrics.EditableLyricLine
import com.akramhub.music.lyrics.LrcFormatter
import com.akramhub.music.lyrics.LrcParser
import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.MAX_MANUAL_LRC_BYTES
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.playback.clampSeekPositionMs
import com.akramhub.music.playback.playbackProgressFraction
import com.akramhub.music.ui.common.formatDurationMs
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val QUICK_SEEK_DELTA_MS = 2_000L
private const val NUDGE_DELTA_MS = 200L
private const val SYNC_POSITION_POLL_MS = 100L
private const val SCROLL_MIN_DELTA_PX = 4f
private const val STEP_COUNT = 3f
private const val UNSTAMPED_ROW_ALPHA = 0.7f

data class LyricsEditorActions(
    val onOpen: (String) -> Unit = {},
    val onTextChange: (String) -> Unit = {},
    val onStartSync: () -> Unit = {},
    val onOpenPlainPreview: () -> Unit = {},
    val onSelectLine: (Int) -> Unit = {},
    val onStampLine: (Long) -> Unit = {},
    val onUndoStamp: () -> Unit = {},
    val onNudgeLine: (Int, Long) -> Unit = { _, _ -> },
    val onResetStamps: () -> Unit = {},
    val onOpenSyncPreview: () -> Unit = {},
    val onStepBack: () -> Unit = {},
    val onRequestClose: () -> Unit = {},
    val onCancelDiscard: () -> Unit = {},
    val onConfirmDiscard: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onConfirmDowngrade: () -> Unit = {},
    val onDismissDowngrade: () -> Unit = {}
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsEditorScreen(
    state: LyricsEditorUiState,
    songTitle: String?,
    playbackState: PlaybackState,
    onReadPositionMs: () -> Long,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    actions: LyricsEditorActions,
    modifier: Modifier = Modifier
) {
    BackHandler(enabled = true) {
        if (!state.isSaving) {
            actions.onStepBack()
        }
    }

    val titleRes = when (state.step) {
        LyricsEditorStep.EDIT -> R.string.lyrics_editor_title_edit
        LyricsEditorStep.SYNC -> R.string.lyrics_editor_title_sync
        LyricsEditorStep.PREVIEW -> R.string.lyrics_editor_title_preview
    }
    val stepLabelRes = when (state.step) {
        LyricsEditorStep.EDIT -> R.string.lyrics_editor_step_edit
        LyricsEditorStep.SYNC -> R.string.lyrics_editor_step_sync
        LyricsEditorStep.PREVIEW -> R.string.lyrics_editor_step_preview
    }
    val stepNumber = when (state.step) {
        LyricsEditorStep.EDIT -> 1
        LyricsEditorStep.SYNC -> 2
        LyricsEditorStep.PREVIEW -> 3
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(titleRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!songTitle.isNullOrBlank()) {
                            Text(
                                text = songTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = actions.onStepBack, enabled = !state.isSaving) {
                        val isRootStep = state.step == LyricsEditorStep.EDIT
                        Icon(
                            imageVector = if (isRootStep) {
                                Icons.Filled.Close
                            } else {
                                Icons.AutoMirrored.Filled.ArrowBack
                            },
                            contentDescription = stringResource(
                                if (isRootStep) {
                                    R.string.lyrics_editor_close
                                } else {
                                    R.string.action_back
                                }
                            )
                        )
                    }
                },
                actions = {
                    if (state.step != LyricsEditorStep.EDIT) {
                        IconButton(onClick = actions.onRequestClose, enabled = !state.isSaving) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.lyrics_editor_close)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StepIndicator(label = stringResource(stepLabelRes), progress = stepNumber / STEP_COUNT)
            when (state.step) {
                LyricsEditorStep.EDIT -> EditLyricsStep(
                    state = state,
                    onTextChange = actions.onTextChange,
                    onStartSync = actions.onStartSync,
                    onSavePlain = actions.onOpenPlainPreview,
                    modifier = Modifier.weight(1f)
                )
                LyricsEditorStep.SYNC -> TapToSyncStep(
                    state = state,
                    playbackState = playbackState,
                    onReadPositionMs = onReadPositionMs,
                    onTogglePlayPause = onTogglePlayPause,
                    onSeekTo = onSeekTo,
                    actions = actions,
                    modifier = Modifier.weight(1f)
                )
                LyricsEditorStep.PREVIEW -> PreviewLyricsStep(
                    state = state,
                    onBack = actions.onStepBack,
                    onSave = actions.onSave,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (state.showDiscardConfirm) {
        DiscardChangesDialog(
            onConfirm = actions.onConfirmDiscard,
            onDismiss = actions.onCancelDiscard
        )
    }

    val downgradeDetail = state.downgradePromptDetail
    if (downgradeDetail != null) {
        DowngradeConfirmDialog(
            detail = downgradeDetail,
            onConfirm = actions.onConfirmDowngrade,
            onDismiss = actions.onDismissDowngrade
        )
    }
}

@Composable
private fun StepIndicator(label: String, progress: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun EditLyricsStep(
    state: LyricsEditorUiState,
    onTextChange: (String) -> Unit,
    onStartSync: () -> Unit,
    onSavePlain: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lineCount = state.lineCount
    val byteCount = state.rawByteCount
    val isOverLimit = byteCount > MAX_MANUAL_LRC_BYTES
    val hasNullByte = state.hasNullByte
    val inlineError = when {
        hasNullByte -> stringResource(R.string.lyrics_editor_null_byte_error)
        isOverLimit -> stringResource(
            R.string.lyrics_editor_size_exceeded,
            byteCount,
            MAX_MANUAL_LRC_BYTES
        )
        else -> state.errorMessage
    }
    val canProceed = lineCount > 0 && !isOverLimit && !hasNullByte && !state.isSaving

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = state.rawText,
            onValueChange = onTextChange,
            label = { Text(text = stringResource(R.string.lyrics_editor_paste_label)) },
            placeholder = { Text(text = stringResource(R.string.lyrics_editor_paste_hint)) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                textDirection = TextDirection.Content
            ),
            isError = inlineError != null,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = pluralStringResource(
                    R.plurals.lyrics_editor_line_count,
                    lineCount,
                    lineCount
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = LrcFormatter.formatKiBProgress(byteCount),
                style = MaterialTheme.typography.labelMedium,
                color = if (isOverLimit) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (!inlineError.isNullOrBlank()) {
            Text(
                text = inlineError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onSavePlain,
                enabled = canProceed,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = stringResource(R.string.lyrics_editor_save_plain),
                    maxLines = 2,
                    textAlign = TextAlign.Center
                )
            }
            Button(
                onClick = onStartSync,
                enabled = canProceed,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = stringResource(R.string.lyrics_editor_start_sync),
                    maxLines = 2,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun TapToSyncStep(
    state: LyricsEditorUiState,
    playbackState: PlaybackState,
    onReadPositionMs: () -> Long,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    actions: LyricsEditorActions,
    modifier: Modifier = Modifier
) {
    val isSameTrack = playbackState.currentSong?.id == state.songId
    val safeDurationMs = if (isSameTrack) playbackState.durationMs.coerceAtLeast(0L) else 0L
    var livePositionMs by remember(state.songId) {
        mutableLongStateOf(if (isSameTrack) playbackState.positionMs else 0L)
    }
    LaunchedEffect(state.songId, isSameTrack, playbackState.isPlaying, playbackState.positionMs) {
        if (!isSameTrack) {
            livePositionMs = 0L
            return@LaunchedEffect
        }
        livePositionMs = onReadPositionMs()
        if (!playbackState.isPlaying) return@LaunchedEffect
        while (isActive) {
            delay(SYNC_POSITION_POLL_MS)
            livePositionMs = onReadPositionMs()
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(state.songId, state.nextLineIndex) {
        val targetIndex = state.nextLineIndex
        if (targetIndex !in state.lines.indices) return@LaunchedEffect
        val layoutInfo = listState.layoutInfo
        val viewportHeight = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
        val visibleItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }
        if (visibleItem != null && viewportHeight > 0) {
            val desiredOffset = (viewportHeight / 3) - layoutInfo.beforeContentPadding
            val itemCenter = visibleItem.offset + (visibleItem.size / 2)
            val delta = (itemCenter - desiredOffset).toFloat()
            if (abs(delta) > SCROLL_MIN_DELTA_PX) {
                listState.animateScrollBy(delta)
            }
        } else {
            val anchor = (targetIndex - 2).coerceAtLeast(0)
            listState.animateScrollToItem(index = anchor, scrollOffset = 0)
        }
    }

    val dominantDirection = remember(state.lines) {
        LrcParser.detectDominantDirection(state.lines.map { it.text })
    }
    val canStamp = isSameTrack && state.nextLineIndex in state.lines.indices
    val handleStamp: () -> Unit = {
        if (canStamp) {
            val stamped = onReadPositionMs()
            livePositionMs = stamped
            actions.onStampLine(stamped)
        }
    }
    val seekBy: (Long) -> Unit = { deltaMs ->
        if (isSameTrack) {
            val target = clampSeekPositionMs(onReadPositionMs() + deltaMs, safeDurationMs)
            livePositionMs = target
            onSeekTo(target)
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!isSameTrack) {
            Text(
                text = stringResource(R.string.lyrics_editor_wrong_track),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        SyncTransportBar(
            positionMs = livePositionMs,
            durationMs = safeDurationMs,
            isPlaying = isSameTrack && playbackState.isPlaying,
            enabled = isSameTrack,
            stampedCount = state.stampedCount,
            totalCount = state.lines.size,
            onSeekBack = { seekBy(-QUICK_SEEK_DELTA_MS) },
            onTogglePlayPause = onTogglePlayPause,
            onSeekForward = { seekBy(QUICK_SEEK_DELTA_MS) }
        )
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(items = state.lines, key = { _, line -> line.id }) { index, line ->
                val isNext = index == state.nextLineIndex
                SyncLineRow(
                    line = line,
                    dominantDirection = dominantDirection,
                    isNext = isNext,
                    onClick = {
                        if (isNext && isSameTrack) handleStamp() else actions.onSelectLine(index)
                    },
                    onNudgeBack = { actions.onNudgeLine(index, -NUDGE_DELTA_MS) },
                    onNudgeForward = { actions.onNudgeLine(index, NUDGE_DELTA_MS) }
                )
            }
        }
        Button(
            onClick = handleStamp,
            enabled = canStamp,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            val labelRes = if (state.nextLineIndex in state.lines.indices) {
                R.string.lyrics_editor_stamp_line
            } else {
                R.string.lyrics_editor_all_stamped
            }
            Text(text = stringResource(labelRes), style = MaterialTheme.typography.titleMedium)
        }
        SyncSecondaryActions(
            canUndo = state.stampHistory.isNotEmpty(),
            canReset = state.stampedCount > 0,
            allStamped = state.lines.isNotEmpty() && state.nextLineIndex >= state.lines.size,
            onUndo = actions.onUndoStamp,
            onReset = actions.onResetStamps,
            onPreview = actions.onOpenSyncPreview
        )
    }
}

@Composable
private fun SyncTransportBar(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    enabled: Boolean,
    stampedCount: Int,
    totalCount: Int,
    onSeekBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekForward: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LinearProgressIndicator(
                progress = { playbackProgressFraction(positionMs, durationMs) },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = LrcFormatter.formatTimestamp(positionMs),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace
                    )
                )
                Text(
                    text = stringResource(
                        R.string.lyrics_editor_stamped_count,
                        stampedCount,
                        totalCount
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatDurationMs(durationMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onSeekBack, enabled = enabled) {
                    Text(text = stringResource(R.string.lyrics_editor_seek_back))
                }
                Spacer(modifier = Modifier.width(16.dp))
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    enabled = enabled,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        painter = painterResource(
                            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
                        ),
                        contentDescription = stringResource(
                            if (isPlaying) R.string.player_pause else R.string.player_play
                        )
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                OutlinedButton(onClick = onSeekForward, enabled = enabled) {
                    Text(text = stringResource(R.string.lyrics_editor_seek_forward))
                }
            }
        }
    }
}

@Composable
private fun SyncLineRow(
    line: EditableLyricLine,
    dominantDirection: LyricDirection,
    isNext: Boolean,
    onClick: () -> Unit,
    onNudgeBack: () -> Unit,
    onNudgeForward: () -> Unit
) {
    val lineDirection = rememberLineLayoutDirection(line.text, dominantDirection)
    val timestampMs = line.timestampMs
    val containerColor = when {
        isNext -> MaterialTheme.colorScheme.primaryContainer
        timestampMs != null -> MaterialTheme.colorScheme.surfaceContainerLow
        else -> MaterialTheme.colorScheme.surface
    }
    val border = if (isNext) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    val contentColor = when {
        isNext -> MaterialTheme.colorScheme.onPrimaryContainer
        timestampMs != null -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = UNSTAMPED_ROW_ALPHA)
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = border,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        textDirection = TextDirection.Content
                    ),
                    fontWeight = if (isNext) FontWeight.Bold else FontWeight.Normal,
                    color = contentColor,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (timestampMs != null) {
                        LrcFormatter.formatTimestamp(timestampMs)
                    } else {
                        stringResource(R.string.lyrics_editor_unstamped_placeholder)
                    },
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    color = if (isNext) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (timestampMs != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onNudgeBack,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text(text = stringResource(R.string.lyrics_editor_nudge_back))
                        }
                        TextButton(
                            onClick = onNudgeForward,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text(text = stringResource(R.string.lyrics_editor_nudge_forward))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncSecondaryActions(
    canUndo: Boolean,
    canReset: Boolean,
    allStamped: Boolean,
    onUndo: () -> Unit,
    onReset: () -> Unit,
    onPreview: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.weight(1f)) {
            Text(text = stringResource(R.string.lyrics_editor_undo))
        }
        TextButton(onClick = onReset, enabled = canReset) {
            Text(text = stringResource(R.string.lyrics_editor_reset))
        }
        if (allStamped) {
            Button(onClick = onPreview, modifier = Modifier.weight(1f)) {
                Text(text = stringResource(R.string.lyrics_editor_preview))
            }
        } else {
            FilledTonalButton(onClick = onPreview, modifier = Modifier.weight(1f)) {
                Text(text = stringResource(R.string.lyrics_editor_preview))
            }
        }
    }
}

@Composable
private fun PreviewLyricsStep(
    state: LyricsEditorUiState,
    onBack: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier
) {
    val previewText = state.generatedContent
    val byteCount = state.generatedByteCount
    val isOverLimit = byteCount > MAX_MANUAL_LRC_BYTES
    val modeLabel = stringResource(
        if (state.generatedIsSynced) {
            R.string.lyrics_editor_mode_synced
        } else {
            R.string.lyrics_editor_mode_plain
        }
    )
    val unstampedCount = if (!state.previewAsPlain && state.stampedCount > 0) {
        (state.lines.size - state.stampedCount).coerceAtLeast(0)
    } else {
        0
    }
    val authHint = stringResource(R.string.lyrics_auth_error_hint)
    val errorText = when {
        isOverLimit -> stringResource(
            R.string.lyrics_editor_size_exceeded,
            byteCount,
            MAX_MANUAL_LRC_BYTES
        )
        state.errorMessage != null && state.isAuthError -> "${state.errorMessage}\n$authHint"
        else -> state.errorMessage
    }
    val canSave = previewText.isNotBlank() && !isOverLimit && !state.isSaving

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = modeLabel, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = LrcFormatter.formatKiBProgress(byteCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isOverLimit) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                if (!state.previewAsPlain && state.lines.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.lyrics_editor_stamped_count,
                            state.stampedCount,
                            state.lines.size
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (unstampedCount > 0) {
                    Text(
                        text = stringResource(
                            R.string.lyrics_editor_partial_sync_note,
                            unstampedCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Text(
                text = previewText,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    textDirection = TextDirection.Content
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp)
            )
        }
        if (!errorText.isNullOrBlank()) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                enabled = !state.isSaving,
                modifier = Modifier.weight(1f)
            ) {
                Text(text = stringResource(R.string.action_back))
            }
            Button(
                onClick = onSave,
                enabled = canSave,
                modifier = Modifier.weight(1f)
            ) {
                if (state.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = LocalContentColor.current,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.lyrics_editor_saving))
                } else {
                    Text(text = stringResource(R.string.lyrics_editor_save_action))
                }
            }
        }
    }
}

@Composable
private fun DiscardChangesDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.lyrics_editor_discard_title)) },
        text = { Text(text = stringResource(R.string.lyrics_editor_discard_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.lyrics_editor_discard_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.lyrics_editor_discard_cancel))
            }
        }
    )
}

@Composable
private fun DowngradeConfirmDialog(detail: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.lyrics_editor_downgrade_title)) },
        text = { Text(text = detail) },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(text = stringResource(R.string.lyrics_editor_downgrade_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.lyrics_editor_cancel))
            }
        }
    )
}
