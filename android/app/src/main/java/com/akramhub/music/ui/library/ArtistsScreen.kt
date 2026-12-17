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
import com.akramhub.music.subsonic.SubsonicArtist
import com.akramhub.music.ui.common.CoverArt
import com.akramhub.music.ui.common.LoadStateContent

@Composable
fun ArtistsScreen(
    onArtistClick: (SubsonicArtist) -> Unit,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArtistsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LibraryScaffold(
        title = stringResource(R.string.library_tab_artists),
        modifier = modifier,
        actions = { AccountAction(onClick = onOpenAccount) }
    ) { padding ->
        LoadStateContent(
            state = state,
            emptyMessage = stringResource(R.string.library_artists_empty),
            onRetry = viewModel::retry,
            modifier = Modifier.padding(padding)
        ) { artists ->
            ArtistList(
                artists = artists,
                onArtistClick = onArtistClick,
                contentPadding = padding
            )
        }
    }
}

@Composable
private fun ArtistList(
    artists: List<SubsonicArtist>,
    onArtistClick: (SubsonicArtist) -> Unit,
    contentPadding: PaddingValues
) {
    LazyColumn(contentPadding = contentPadding) {
        items(items = artists, key = { it.id }) { artist ->
            ListItem(
                headlineContent = {
                    Text(text = artist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text(
                        text = pluralStringResource(
                            R.plurals.library_album_count,
                            artist.albumCount,
                            artist.albumCount
                        )
                    )
                },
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
}
