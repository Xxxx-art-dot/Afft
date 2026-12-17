package com.akramhub.music.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akramhub.music.R
import com.akramhub.music.subsonic.SubsonicAlbum
import com.akramhub.music.ui.common.CoverArt
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.common.LoadStateContent

@Composable
fun ArtistDetailScreen(
    onBack: () -> Unit,
    onAlbumClick: (SubsonicAlbum) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArtistDetailViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val title = (state as? LoadState.Success)?.data?.artist?.name
        ?: stringResource(R.string.library_artist_fallback_title)
    LibraryScaffold(title = title, modifier = modifier, onBack = onBack) { padding ->
        LoadStateContent(
            state = state,
            emptyMessage = stringResource(R.string.library_artist_albums_empty),
            onRetry = viewModel::retry,
            modifier = Modifier.padding(padding)
        ) { detail ->
            AlbumRows(
                albums = detail.albums,
                onAlbumClick = onAlbumClick,
                contentPadding = padding
            )
        }
    }
}

@Composable
private fun AlbumRows(
    albums: List<SubsonicAlbum>,
    onAlbumClick: (SubsonicAlbum) -> Unit,
    contentPadding: PaddingValues
) {
    LazyColumn(contentPadding = contentPadding) {
        items(items = albums, key = { it.id }) { album ->
            ListItem(
                headlineContent = {
                    Text(text = album.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    val tracks = pluralStringResource(
                        R.plurals.library_track_count,
                        album.songCount,
                        album.songCount
                    )
                    Text(text = album.year?.let { "$it \u00b7 $tracks" } ?: tracks)
                },
                leadingContent = {
                    CoverArt(
                        coverArtId = album.coverArtId,
                        fallbackText = album.name,
                        modifier = Modifier.size(56.dp),
                        sizePx = 112
                    )
                },
                modifier = Modifier.clickable { onAlbumClick(album) }
            )
        }
    }
}
