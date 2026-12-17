package com.akramhub.music.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akramhub.music.R
import com.akramhub.music.subsonic.SubsonicAlbum
import com.akramhub.music.subsonic.SubsonicArtist
import com.akramhub.music.subsonic.SubsonicSearchResult
import com.akramhub.music.subsonic.SubsonicSong
import com.akramhub.music.ui.common.CoverArt
import com.akramhub.music.ui.common.EmptyView
import com.akramhub.music.ui.common.ErrorView
import com.akramhub.music.ui.common.LoadingView
import com.akramhub.music.ui.common.formatDuration

@Composable
fun SearchScreen(
    onArtistClick: (SubsonicArtist) -> Unit,
    onAlbumClick: (SubsonicAlbum) -> Unit,
    onTrackSelected: OnTrackSelected,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SearchViewModel = hiltViewModel()
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    LibraryScaffold(
        title = stringResource(R.string.library_tab_search),
        modifier = modifier,
        actions = { AccountAction(onClick = onOpenAccount) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
        ) {
            SearchField(
                query = query,
                onQueryChange = viewModel::onQueryChange,
                focusManager = focusManager
            )
            Box(modifier = Modifier.weight(1f)) {
                SearchBody(
                    state = state,
                    query = query,
                    onRetry = viewModel::retry,
                    onArtistClick = onArtistClick,
                    onAlbumClick = onAlbumClick,
                    onTrackSelected = onTrackSelected,
                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())
                )
            }
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    focusManager: FocusManager
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        label = { Text(text = stringResource(R.string.search_label)) },
        leadingIcon = { Icon(imageVector = Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.search_clear)
                    )
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
    )
}

@Composable
private fun SearchBody(
    state: SearchState,
    query: String,
    onRetry: () -> Unit,
    onArtistClick: (SubsonicArtist) -> Unit,
    onAlbumClick: (SubsonicAlbum) -> Unit,
    onTrackSelected: OnTrackSelected,
    contentPadding: PaddingValues
) {
    when (state) {
        is SearchState.Idle -> EmptyView(message = stringResource(R.string.search_hint))
        is SearchState.Loading -> LoadingView()
        is SearchState.Empty -> EmptyView(
            message = stringResource(R.string.search_no_results, query.trim())
        )
        is SearchState.Error -> ErrorView(message = state.message, onRetry = onRetry)
        is SearchState.Success -> SearchResults(
            result = state.result,
            onArtistClick = onArtistClick,
            onAlbumClick = onAlbumClick,
            onTrackSelected = onTrackSelected,
            contentPadding = contentPadding
        )
    }
}

@Composable
private fun SearchResults(
    result: SubsonicSearchResult,
    onArtistClick: (SubsonicArtist) -> Unit,
    onAlbumClick: (SubsonicAlbum) -> Unit,
    onTrackSelected: OnTrackSelected,
    contentPadding: PaddingValues
) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
        if (result.artists.isNotEmpty()) {
            item(key = "header-artists") {
                SectionHeader(text = stringResource(R.string.search_section_artists))
            }
            items(items = result.artists, key = { "artist-${it.id}" }) { artist ->
                ListItem(
                    headlineContent = { SingleLineText(artist.name) },
                    leadingContent = {
                        CoverArt(
                            coverArtId = artist.coverArtId,
                            fallbackText = artist.name,
                            modifier = Modifier.size(48.dp),
                            sizePx = 96
                        )
                    },
                    modifier = Modifier.clickable { onArtistClick(artist) }
                )
            }
        }
        if (result.albums.isNotEmpty()) {
            item(key = "header-albums") {
                SectionHeader(text = stringResource(R.string.search_section_albums))
            }
            items(items = result.albums, key = { "album-${it.id}" }) { album ->
                ListItem(
                    headlineContent = { SingleLineText(album.name) },
                    supportingContent = { album.artist?.let { SingleLineText(it) } },
                    leadingContent = {
                        CoverArt(
                            coverArtId = album.coverArtId,
                            fallbackText = album.name,
                            modifier = Modifier.size(48.dp),
                            sizePx = 96
                        )
                    },
                    modifier = Modifier.clickable { onAlbumClick(album) }
                )
            }
        }
        if (result.songs.isNotEmpty()) {
            item(key = "header-songs") {
                SectionHeader(text = stringResource(R.string.search_section_songs))
            }
            items(items = result.songs, key = { "song-${it.id}" }) { song ->
                SongRow(
                    song = song,
                    onClick = { onTrackSelected(song, result.songs) }
                )
            }
        }
    }
}

@Composable
private fun SongRow(song: SubsonicSong, onClick: () -> Unit) {
    ListItem(
        headlineContent = { SingleLineText(song.title) },
        supportingContent = {
            val subtitle = listOfNotNull(song.artist, song.album).joinToString(" \u00b7 ")
            if (subtitle.isNotEmpty()) {
                SingleLineText(subtitle)
            }
        },
        leadingContent = {
            CoverArt(
                coverArtId = song.coverArtId,
                fallbackText = song.title,
                modifier = Modifier.size(48.dp),
                sizePx = 96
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

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
    )
}

@Composable
private fun SingleLineText(text: String) {
    Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
