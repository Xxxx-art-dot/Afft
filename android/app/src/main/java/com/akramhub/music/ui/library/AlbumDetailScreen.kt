package com.akramhub.music.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akramhub.music.R
import com.akramhub.music.subsonic.SubsonicAlbumDetail
import com.akramhub.music.subsonic.SubsonicSong
import com.akramhub.music.ui.common.CoverArt
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.common.LoadStateContent
import com.akramhub.music.ui.common.formatDuration

@Composable
fun AlbumDetailScreen(
    onBack: () -> Unit,
    onTrackSelected: OnTrackSelected,
    modifier: Modifier = Modifier,
    viewModel: AlbumDetailViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val title = (state as? LoadState.Success)?.data?.album?.name
        ?: stringResource(R.string.library_album_fallback_title)
    LibraryScaffold(title = title, modifier = modifier, onBack = onBack) { padding ->
        LoadStateContent(
            state = state,
            emptyMessage = stringResource(R.string.library_album_tracks_empty),
            onRetry = viewModel::retry,
            modifier = Modifier.padding(padding)
        ) { detail ->
            AlbumContent(
                detail = detail,
                onTrackSelected = onTrackSelected,
                contentPadding = padding
            )
        }
    }
}

@Composable
private fun AlbumContent(
    detail: SubsonicAlbumDetail,
    onTrackSelected: OnTrackSelected,
    contentPadding: PaddingValues
) {
    LazyColumn(contentPadding = contentPadding) {
        item(key = "header") {
            AlbumHeader(detail = detail)
        }
        itemsIndexed(items = detail.songs, key = { _, song -> song.id }) { index, song ->
            TrackRow(
                position = song.track ?: (index + 1),
                song = song,
                fallbackArtist = detail.album.artist,
                onClick = { onTrackSelected(song, detail.songs) }
            )
        }
    }
}

@Composable
private fun AlbumHeader(detail: SubsonicAlbumDetail) {
    val album = detail.album
    val totalSeconds = if (album.durationSeconds > 0) {
        album.durationSeconds
    } else {
        detail.songs.sumOf { it.durationSeconds }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArt(
            coverArtId = album.coverArtId,
            fallbackText = album.name,
            modifier = Modifier.size(112.dp),
            sizePx = 300
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = album.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            album.artist?.let { artist ->
                Text(text = artist, style = MaterialTheme.typography.titleSmall)
            }
            val tracks = pluralStringResource(
                R.plurals.library_track_count,
                detail.songs.size,
                detail.songs.size
            )
            val meta = listOfNotNull(album.year?.toString(), tracks, formatDuration(totalSeconds))
            Text(
                text = meta.joinToString(separator = " \u00b7 "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TrackRow(
    position: Int,
    song: SubsonicSong,
    fallbackArtist: String?,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = {
            Text(text = song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            val artist = song.artist ?: fallbackArtist
            if (artist != null) {
                Text(text = artist, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        leadingContent = {
            Text(
                text = position.toString(),
                modifier = Modifier.width(28.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        },
        trailingContent = {
            Text(
                text = formatDuration(song.durationSeconds),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        modifier = Modifier.clickable(onClick = onClick)
    )
}
