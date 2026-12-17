package com.akramhub.music.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akramhub.music.R
import com.akramhub.music.subsonic.AlbumListType
import com.akramhub.music.subsonic.SubsonicAlbum
import com.akramhub.music.ui.common.CoverArt
import com.akramhub.music.ui.common.LoadStateContent

private val albumTypeOptions = listOf(
    AlbumListType.NEWEST,
    AlbumListType.RECENT,
    AlbumListType.FREQUENT,
    AlbumListType.RANDOM,
    AlbumListType.ALPHABETICAL_BY_NAME,
    AlbumListType.ALPHABETICAL_BY_ARTIST
)

private fun AlbumListType.labelRes(): Int = when (this) {
    AlbumListType.NEWEST -> R.string.albums_type_newest
    AlbumListType.RANDOM -> R.string.albums_type_random
    AlbumListType.HIGHEST -> R.string.albums_type_highest
    AlbumListType.FREQUENT -> R.string.albums_type_frequent
    AlbumListType.RECENT -> R.string.albums_type_recent
    AlbumListType.ALPHABETICAL_BY_NAME -> R.string.albums_type_by_name
    AlbumListType.ALPHABETICAL_BY_ARTIST -> R.string.albums_type_by_artist
    AlbumListType.STARRED -> R.string.albums_type_starred
}

@Composable
fun AlbumsScreen(
    onAlbumClick: (SubsonicAlbum) -> Unit,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AlbumsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LibraryScaffold(
        title = stringResource(R.string.library_tab_albums),
        modifier = modifier,
        actions = { AccountAction(onClick = onOpenAccount) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
        ) {
            AlbumTypeChips(selected = uiState.selectedType, onSelect = viewModel::selectType)
            Box(modifier = Modifier.weight(1f)) {
                LoadStateContent(
                    state = uiState.content,
                    emptyMessage = stringResource(R.string.library_albums_empty),
                    onRetry = viewModel::retry
                ) { albums ->
                    AlbumGrid(
                        albums = albums,
                        onAlbumClick = onAlbumClick,
                        bottomPadding = padding.calculateBottomPadding()
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumTypeChips(selected: AlbumListType, onSelect: (AlbumListType) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items = albumTypeOptions, key = { it.apiValue }) { type ->
            FilterChip(
                selected = type == selected,
                onClick = { onSelect(type) },
                label = { Text(text = stringResource(type.labelRes())) }
            )
        }
    }
}

@Composable
private fun AlbumGrid(
    albums: List<SubsonicAlbum>,
    onAlbumClick: (SubsonicAlbum) -> Unit,
    bottomPadding: Dp
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = 4.dp,
            bottom = bottomPadding + 12.dp
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        items(items = albums, key = { it.id }) { album ->
            AlbumCard(album = album, onClick = { onAlbumClick(album) })
        }
    }
}

@Composable
private fun AlbumCard(album: SubsonicAlbum, onClick: () -> Unit) {
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        CoverArt(
            coverArtId = album.coverArtId,
            fallbackText = album.name,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            sizePx = 400
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = album.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = album.artist.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
