package com.akramhub.music.ui.library

import android.net.Uri

object LibraryRoutes {
    const val ARTISTS = "artists"
    const val ALBUMS = "albums"
    const val SEARCH = "search"
    const val ACCOUNT = "account"
    const val NOW_PLAYING = "now_playing"

    const val ARG_ARTIST_ID = "artistId"
    const val ARG_ALBUM_ID = "albumId"

    const val ARTIST_DETAIL = "artist/{$ARG_ARTIST_ID}"
    const val ALBUM_DETAIL = "album/{$ARG_ALBUM_ID}"

    fun artistDetail(artistId: String): String = "artist/${Uri.encode(artistId)}"

    fun albumDetail(albumId: String): String = "album/${Uri.encode(albumId)}"
}
