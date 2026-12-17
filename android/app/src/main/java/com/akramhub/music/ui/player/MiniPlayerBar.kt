package com.akramhub.music.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.akramhub.music.R
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.playback.playbackProgressFraction
import com.akramhub.music.ui.common.CoverArt

@Composable
fun MiniPlayerBar(
    state: PlaybackState,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    includeNavigationBarPadding: Boolean = false
) {
    val song = state.currentSong ?: return
    val contentModifier = if (includeNavigationBarPadding) {
        Modifier.navigationBarsPadding()
    } else {
        Modifier
    }
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Column(modifier = contentModifier) {
            MiniPlayerProgress(state = state)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenNowPlaying)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlayerArtwork(
                    coverArtId = song.coverArtId,
                    title = song.title,
                    sizePx = 96,
                    iconSize = 24.dp,
                    cornerRadius = 8.dp,
                    modifier = Modifier.size(44.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = song.artist ?: stringResource(R.string.player_unknown_artist),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val icon = if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play_arrow
                val label = if (state.isPlaying) R.string.player_pause else R.string.player_play
                IconButton(onClick = onTogglePlayPause) {
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = stringResource(label)
                    )
                }
                IconButton(onClick = onSkipNext, enabled = state.hasNext) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_next),
                        contentDescription = stringResource(R.string.player_skip_next)
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerProgress(state: PlaybackState) {
    val barModifier = Modifier
        .fillMaxWidth()
        .height(2.dp)
    if (state.isBuffering && !state.isPlaying) {
        LinearProgressIndicator(modifier = barModifier)
    } else {
        val progress = playbackProgressFraction(state.positionMs, state.durationMs)
        LinearProgressIndicator(progress = { progress }, modifier = barModifier)
    }
}

@Composable
internal fun PlayerArtwork(
    coverArtId: String?,
    title: String,
    sizePx: Int,
    iconSize: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier
) {
    if (!coverArtId.isNullOrBlank()) {
        CoverArt(
            coverArtId = coverArtId,
            fallbackText = title,
            modifier = modifier.clip(RoundedCornerShape(cornerRadius)),
            sizePx = sizePx
        )
    } else {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(cornerRadius),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_music_note),
                    contentDescription = null,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}
