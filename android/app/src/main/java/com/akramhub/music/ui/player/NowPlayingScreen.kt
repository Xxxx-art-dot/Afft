package com.akramhub.music.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.akramhub.music.R
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.subsonic.SubsonicSong
import com.akramhub.music.ui.common.EmptyView
import com.akramhub.music.ui.common.formatDurationMs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    state: PlaybackState,
    lyricsState: LyricsUiState,
    onNavigateBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onLoadLyrics: (String) -> Unit,
    onRetryLyrics: () -> Unit,
    onFetchLyrics: (String) -> Unit,
    modifier: Modifier = Modifier,
    editorState: LyricsEditorUiState? = null,
    editorActions: LyricsEditorActions = LyricsEditorActions(),
    onReadPlaybackPositionMs: () -> Long = { state.positionMs }
) {
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    val song = state.currentSong

    LaunchedEffect(song?.id, showLyrics) {
        if (showLyrics && song != null) {
            onLoadLyrics(song.id)
        }
    }

    if (editorState != null) {
        val editedSongTitle = state.queue.firstOrNull { it.id == editorState.songId }?.title
        LyricsEditorScreen(
            state = editorState,
            songTitle = editedSongTitle,
            playbackState = state,
            onReadPositionMs = onReadPlaybackPositionMs,
            onTogglePlayPause = onTogglePlayPause,
            onSeekTo = onSeekTo,
            actions = editorActions,
            modifier = modifier
        )
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.player_now_playing)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_expand_more),
                            contentDescription = stringResource(R.string.player_collapse)
                        )
                    }
                },
                actions = {
                    if (song != null) {
                        IconButton(onClick = { showLyrics = !showLyrics }) {
                            val label = if (showLyrics) {
                                R.string.lyrics_hide
                            } else {
                                R.string.lyrics_show
                            }
                            val tint = if (showLyrics) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                LocalContentColor.current
                            }
                            Icon(
                                painter = painterResource(R.drawable.ic_lyrics),
                                contentDescription = stringResource(label),
                                tint = tint
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (song == null) {
            EmptyView(
                message = stringResource(R.string.player_nothing_playing),
                modifier = Modifier.padding(innerPadding)
            )
        } else {
            NowPlayingContent(
                song = song,
                state = state,
                showLyrics = showLyrics,
                lyricsState = lyricsState,
                onTogglePlayPause = onTogglePlayPause,
                onSkipNext = onSkipNext,
                onSkipPrevious = onSkipPrevious,
                onSeekTo = onSeekTo,
                onRetryLyrics = onRetryLyrics,
                onFetchLyrics = { onFetchLyrics(song.id) },
                onEditLyrics = { editorActions.onOpen(song.id) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            )
        }
    }
}

@Composable
private fun NowPlayingContent(
    song: SubsonicSong,
    state: PlaybackState,
    showLyrics: Boolean,
    lyricsState: LyricsUiState,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    onFetchLyrics: () -> Unit,
    onEditLyrics: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (showLyrics) {
            LyricsPanel(
                songId = song.id,
                positionMs = state.positionMs,
                state = lyricsState,
                onSeekTo = onSeekTo,
                onRetry = onRetryLyrics,
                onFetch = onFetchLyrics,
                onEdit = onEditLyrics,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                PlayerArtwork(
                    coverArtId = song.coverArtId,
                    title = song.title,
                    sizePx = 600,
                    iconSize = 72.dp,
                    cornerRadius = 16.dp,
                    modifier = Modifier
                        .sizeIn(maxWidth = 340.dp, maxHeight = 340.dp)
                        .aspectRatio(1f)
                )
            }
        }
        TrackMetadata(song = song, state = state, compact = showLyrics)
        ProgressSection(
            songId = song.id,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            onSeekTo = onSeekTo
        )
        TransportControls(
            state = state,
            onTogglePlayPause = onTogglePlayPause,
            onSkipNext = onSkipNext,
            onSkipPrevious = onSkipPrevious
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun TrackMetadata(song: SubsonicSong, state: PlaybackState, compact: Boolean = false) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val titleStyle = if (compact) {
            MaterialTheme.typography.titleLarge
        } else {
            MaterialTheme.typography.headlineSmall
        }
        Text(
            text = song.title,
            style = titleStyle,
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        val subtitle = listOfNotNull(song.artist, song.album)
            .joinToString(separator = " \u00b7 ")
            .ifEmpty { stringResource(R.string.player_unknown_artist) }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        if (state.queue.size > 1 && state.currentIndex >= 0) {
            Text(
                text = stringResource(
                    R.string.player_queue_position,
                    state.currentIndex + 1,
                    state.queue.size
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.errorMessage?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun ProgressSection(
    songId: String,
    positionMs: Long,
    durationMs: Long,
    onSeekTo: (Long) -> Unit
) {
    var dragPosition by remember(songId) { mutableStateOf<Float?>(null) }
    val safeDurationMs = durationMs.coerceAtLeast(0L)
    val sliderMax = safeDurationMs.toFloat().coerceAtLeast(1f)
    val displayedMs = dragPosition?.toLong() ?: positionMs.coerceIn(0L, safeDurationMs)
    val sliderValue = displayedMs.toFloat().coerceIn(0f, sliderMax)

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = sliderValue,
            onValueChange = { dragPosition = it },
            onValueChangeFinished = {
                val target = dragPosition?.toLong()
                dragPosition = null
                if (target != null) {
                    onSeekTo(target)
                }
            },
            valueRange = 0f..sliderMax,
            enabled = safeDurationMs > 0L,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDurationMs(displayedMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = formatDurationMs(safeDurationMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TransportControls(
    state: PlaybackState,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val canPrevious = state.hasPrevious || state.positionMs > 0L
        IconButton(
            onClick = onSkipPrevious,
            enabled = canPrevious,
            modifier = Modifier.size(56.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_skip_previous),
                contentDescription = stringResource(R.string.player_skip_previous),
                modifier = Modifier.size(36.dp)
            )
        }
        FilledIconButton(
            onClick = onTogglePlayPause,
            modifier = Modifier.size(72.dp)
        ) {
            if (state.isBuffering && !state.isPlaying) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = LocalContentColor.current,
                    strokeWidth = 3.dp
                )
            } else {
                val icon = if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
                val label = if (state.isPlaying) R.string.player_pause else R.string.player_play
                Icon(
                    painter = painterResource(icon),
                    contentDescription = stringResource(label),
                    modifier = Modifier.size(36.dp)
                )
            }
        }
        IconButton(
            onClick = onSkipNext,
            enabled = state.hasNext,
            modifier = Modifier.size(56.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_skip_next),
                contentDescription = stringResource(R.string.player_skip_next),
                modifier = Modifier.size(36.dp)
            )
        }
    }
}
