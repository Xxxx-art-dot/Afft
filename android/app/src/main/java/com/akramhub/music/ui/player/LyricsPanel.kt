package com.akramhub.music.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.akramhub.music.R
import com.akramhub.music.lyrics.LrcParser
import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.LyricLine
import com.akramhub.music.ui.common.ErrorView
import kotlin.math.abs
import kotlinx.coroutines.delay

private const val AUTO_SCROLL_RESUME_DELAY_MS = 4_000L
private const val AUTO_SCROLL_MIN_DELTA_PX = 4f
private const val INACTIVE_LINE_ALPHA = 0.55f

@Composable
fun LyricsPanel(
    songId: String,
    positionMs: Long,
    state: LyricsUiState,
    onSeekTo: (Long) -> Unit,
    onRetry: () -> Unit,
    onFetch: () -> Unit,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit = {}
) {
    val effectiveState = if (state.matchesSong(songId)) state else LyricsUiState.Loading(songId)
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (effectiveState) {
            is LyricsUiState.Idle,
            is LyricsUiState.Loading -> {
                val isFetching = (effectiveState as? LyricsUiState.Loading)?.isFetching == true
                LyricsLoadingState(isFetching = isFetching)
            }
            is LyricsUiState.Synced -> SyncedLyricsList(
                songId = songId,
                lines = effectiveState.lines,
                dominantDirection = effectiveState.dominantDirection,
                positionMs = positionMs,
                onSeekTo = onSeekTo,
                onEdit = onEdit
            )
            is LyricsUiState.Plain -> PlainLyricsList(
                songId = songId,
                lines = effectiveState.lines,
                dominantDirection = effectiveState.dominantDirection,
                message = effectiveState.message,
                onEdit = onEdit
            )
            is LyricsUiState.Instrumental -> LyricsMessageState(
                title = stringResource(R.string.lyrics_instrumental_title),
                body = effectiveState.message ?: stringResource(R.string.lyrics_instrumental_body)
            )
            is LyricsUiState.Missing -> LyricsMessageState(
                title = stringResource(R.string.lyrics_missing_title),
                body = stringResource(R.string.lyrics_missing_body),
                actionLabel = stringResource(R.string.lyrics_fetch_action),
                onAction = onFetch,
                secondaryActionLabel = stringResource(R.string.lyrics_edit_sync_action),
                onSecondaryAction = onEdit
            )
            is LyricsUiState.NotFound -> LyricsMessageState(
                title = stringResource(R.string.lyrics_not_found_title),
                body = stringResource(R.string.lyrics_not_found_body),
                actionLabel = stringResource(R.string.action_retry),
                onAction = onFetch,
                secondaryActionLabel = stringResource(R.string.lyrics_edit_sync_action),
                onSecondaryAction = onEdit
            )
            is LyricsUiState.Error -> {
                val detail = if (effectiveState.isAuthError) {
                    "${effectiveState.message}\n${stringResource(R.string.lyrics_auth_error_hint)}"
                } else {
                    effectiveState.message
                }
                ErrorView(message = detail, onRetry = onRetry)
            }
        }
    }
}

@Composable
private fun SyncedLyricsList(
    songId: String,
    lines: List<LyricLine>,
    dominantDirection: LyricDirection,
    positionMs: Long,
    onSeekTo: (Long) -> Unit,
    onEdit: () -> Unit
) {
    val listState = rememberLazyListState()
    val activeIndex = remember(lines, positionMs) {
        LrcParser.findActiveLineIndex(lines, positionMs)
    }
    var autoScrollPaused by remember(songId) { mutableStateOf(false) }
    var isDragging by remember(songId) { mutableStateOf(false) }
    var pauseNonce by remember(songId) { mutableIntStateOf(0) }

    LaunchedEffect(songId) {
        if (activeIndex < 0) {
            listState.scrollToItem(index = 0, scrollOffset = 0)
        }
    }

    LaunchedEffect(listState, songId) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    isDragging = true
                    autoScrollPaused = true
                    pauseNonce += 1
                }
                is DragInteraction.Stop,
                is DragInteraction.Cancel -> {
                    isDragging = false
                    pauseNonce += 1
                }
            }
        }
    }

    LaunchedEffect(pauseNonce, isDragging, autoScrollPaused, songId) {
        if (autoScrollPaused && !isDragging) {
            delay(AUTO_SCROLL_RESUME_DELAY_MS)
            autoScrollPaused = false
        }
    }

    LaunchedEffect(songId, activeIndex, autoScrollPaused) {
        if (autoScrollPaused || activeIndex !in lines.indices) return@LaunchedEffect
        val layoutInfo = listState.layoutInfo
        val viewportHeight = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
        val visibleItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }
        if (visibleItem != null && viewportHeight > 0) {
            val desiredOffset = (viewportHeight / 3) - layoutInfo.beforeContentPadding
            val itemCenter = visibleItem.offset + (visibleItem.size / 2)
            val delta = (itemCenter - desiredOffset).toFloat()
            if (abs(delta) > AUTO_SCROLL_MIN_DELTA_PX) {
                listState.animateScrollBy(delta)
            }
        } else {
            val anchorIndex = (activeIndex - 2).coerceAtLeast(0)
            listState.animateScrollToItem(index = anchorIndex, scrollOffset = 0)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 56.dp, bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            itemsIndexed(
                items = lines,
                key = { index, line -> "$index-${line.timestampMs}" }
            ) { index, line ->
                SyncedLyricRow(
                    text = line.text,
                    dominantDirection = dominantDirection,
                    isActive = index == activeIndex,
                    onClick = {
                        autoScrollPaused = false
                        isDragging = false
                        onSeekTo(line.timestampMs)
                    }
                )
            }
        }
        EditSyncButton(
            onClick = onEdit,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 4.dp)
        )
        if (autoScrollPaused && activeIndex in lines.indices) {
            FilledTonalButton(
                onClick = {
                    autoScrollPaused = false
                    isDragging = false
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            ) {
                Text(text = stringResource(R.string.lyrics_follow_playback))
            }
        }
    }
}

@Composable
private fun SyncedLyricRow(
    text: String,
    dominantDirection: LyricDirection,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val lineDirection = rememberLineLayoutDirection(text, dominantDirection)
    val targetColor = if (isActive) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = INACTIVE_LINE_ALPHA)
    }
    val textColor by animateColorAsState(targetValue = targetColor, label = "lyricLineColor")
    val baseStyle = if (isActive) {
        MaterialTheme.typography.titleLarge
    } else {
        MaterialTheme.typography.titleMedium
    }

    CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
        Text(
            text = text,
            style = baseStyle.copy(textDirection = TextDirection.Content),
            color = textColor,
            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Start,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun PlainLyricsList(
    songId: String,
    lines: List<String>,
    dominantDirection: LyricDirection,
    message: String?,
    onEdit: () -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(songId) {
        listState.scrollToItem(index = 0, scrollOffset = 0)
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.lyrics_plain_notice),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            EditSyncButton(onClick = onEdit)
        }
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(items = lines, key = { index, _ -> index }) { _, line ->
                val lineDirection = rememberLineLayoutDirection(line, dominantDirection)
                CompositionLocalProvider(LocalLayoutDirection provides lineDirection) {
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            textDirection = TextDirection.Content
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Start,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsLoadingState(isFetching: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(24.dp)
    ) {
        CircularProgressIndicator()
        Text(
            text = stringResource(
                if (isFetching) R.string.lyrics_fetching else R.string.lyrics_loading
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun LyricsMessageState(
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(24.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Button(onClick = onAction) {
                Text(text = actionLabel)
            }
        }
        if (secondaryActionLabel != null && onSecondaryAction != null) {
            OutlinedButton(onClick = onSecondaryAction) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = secondaryActionLabel)
            }
        }
    }
}

@Composable
private fun EditSyncButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = modifier
    ) {
        Icon(
            imageVector = Icons.Filled.Edit,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.lyrics_edit_sync_action),
            style = MaterialTheme.typography.labelLarge
        )
    }
}

@Composable
internal fun rememberLineLayoutDirection(
    text: String,
    dominantDirection: LyricDirection
): LayoutDirection {
    val hostDirection = LocalLayoutDirection.current
    return remember(text, dominantDirection, hostDirection) {
        when (LrcParser.detectLineDirection(text)) {
            LyricDirection.RTL -> LayoutDirection.Rtl
            LyricDirection.LTR -> LayoutDirection.Ltr
            LyricDirection.NEUTRAL -> when (dominantDirection) {
                LyricDirection.RTL -> LayoutDirection.Rtl
                LyricDirection.LTR -> LayoutDirection.Ltr
                LyricDirection.NEUTRAL -> hostDirection
            }
        }
    }
}
