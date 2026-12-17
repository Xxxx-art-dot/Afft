package com.akramhub.music.subsonic

enum class AlbumListType(val apiValue: String) {
    RANDOM("random"),
    NEWEST("newest"),
    HIGHEST("highest"),
    FREQUENT("frequent"),
    RECENT("recent"),
    ALPHABETICAL_BY_NAME("alphabeticalByName"),
    ALPHABETICAL_BY_ARTIST("alphabeticalByArtist"),
    STARRED("starred")
}

data class SubsonicArtist(
    val id: String,
    val name: String,
    val coverArtId: String? = null,
    val albumCount: Int = 0
)

data class SubsonicAlbum(
    val id: String,
    val name: String,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArtId: String? = null,
    val songCount: Int = 0,
    val durationSeconds: Int = 0,
    val year: Int? = null,
    val genre: String? = null
)

data class SubsonicSong(
    val id: String,
    val title: String,
    val album: String? = null,
    val albumId: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArtId: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val durationSeconds: Int = 0,
    val bitRate: Int? = null,
    val suffix: String? = null,
    val contentType: String? = null,
    val sizeBytes: Long? = null
)

data class SubsonicArtistDetail(
    val artist: SubsonicArtist,
    val albums: List<SubsonicAlbum> = emptyList()
)

data class SubsonicAlbumDetail(
    val album: SubsonicAlbum,
    val songs: List<SubsonicSong> = emptyList()
)

data class SubsonicSearchResult(
    val artists: List<SubsonicArtist> = emptyList(),
    val albums: List<SubsonicAlbum> = emptyList(),
    val songs: List<SubsonicSong> = emptyList()
)

sealed class SubsonicException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause) {
    class NotAuthenticated : SubsonicException("Not signed in")

    class ApiError(val code: Int?, detail: String) : SubsonicException(detail)

    class HttpError(val statusCode: Int, detail: String) : SubsonicException(detail)

    class NetworkError(detail: String, cause: Throwable) : SubsonicException(detail, cause)

    class EmptyBodyError(detail: String) : SubsonicException(detail)
}
