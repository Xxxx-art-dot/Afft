package com.akramhub.music.subsonic

import com.akramhub.music.auth.SubsonicError
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SubsonicEnvelope(
    @SerialName("subsonic-response")
    val subsonicResponse: SubsonicResponseBody
)

@Serializable
data class SubsonicResponseBody(
    val status: String,
    val version: String? = null,
    val error: SubsonicError? = null,
    val artists: ArtistsContainerDto? = null,
    val artist: ArtistDetailDto? = null,
    val albumList2: AlbumList2Dto? = null,
    val album: AlbumDetailDto? = null,
    val searchResult3: SearchResult3Dto? = null
)

@Serializable
data class ArtistsContainerDto(
    val ignoredArticles: String? = null,
    val index: List<ArtistIndexDto>? = null
)

@Serializable
data class ArtistIndexDto(val name: String? = null, val artist: List<ArtistDto>? = null)

@Serializable
data class ArtistDto(
    val id: String,
    val name: String,
    val coverArt: String? = null,
    val albumCount: Int = 0
)

@Serializable
data class ArtistDetailDto(
    val id: String,
    val name: String,
    val coverArt: String? = null,
    val albumCount: Int = 0,
    val album: List<AlbumDto>? = null
)

@Serializable
data class AlbumList2Dto(val album: List<AlbumDto>? = null)

@Serializable
data class AlbumDto(
    val id: String,
    val name: String = "",
    val title: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val songCount: Int = 0,
    val duration: Int = 0,
    val year: Int? = null,
    val genre: String? = null
)

@Serializable
data class AlbumDetailDto(
    val id: String,
    val name: String = "",
    val title: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val songCount: Int = 0,
    val duration: Int = 0,
    val year: Int? = null,
    val genre: String? = null,
    val song: List<SongDto>? = null
)

@Serializable
data class SongDto(
    val id: String,
    val title: String,
    val album: String? = null,
    val albumId: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val duration: Int = 0,
    val bitRate: Int? = null,
    val suffix: String? = null,
    val contentType: String? = null,
    val size: Long? = null
)

@Serializable
data class SearchResult3Dto(
    val artist: List<ArtistDto>? = null,
    val album: List<AlbumDto>? = null,
    val song: List<SongDto>? = null
)

internal fun ArtistDto.toDomain(): SubsonicArtist = SubsonicArtist(
    id = id,
    name = name,
    coverArtId = coverArt,
    albumCount = albumCount
)

internal fun ArtistDetailDto.toDomain(): SubsonicArtistDetail = SubsonicArtistDetail(
    artist = SubsonicArtist(
        id = id,
        name = name,
        coverArtId = coverArt,
        albumCount = albumCount
    ),
    albums = album.orEmpty().map { it.toDomain() }
)

internal fun AlbumDto.toDomain(): SubsonicAlbum = SubsonicAlbum(
    id = id,
    name = name.ifBlank { title.orEmpty() },
    artist = artist,
    artistId = artistId,
    coverArtId = coverArt,
    songCount = songCount,
    durationSeconds = duration,
    year = year,
    genre = genre
)

internal fun AlbumDetailDto.toDomain(): SubsonicAlbumDetail = SubsonicAlbumDetail(
    album = SubsonicAlbum(
        id = id,
        name = name.ifBlank { title.orEmpty() },
        artist = artist,
        artistId = artistId,
        coverArtId = coverArt,
        songCount = songCount,
        durationSeconds = duration,
        year = year,
        genre = genre
    ),
    songs = song.orEmpty().map { it.toDomain() }
)

internal fun SongDto.toDomain(): SubsonicSong = SubsonicSong(
    id = id,
    title = title,
    album = album,
    albumId = albumId,
    artist = artist,
    artistId = artistId,
    coverArtId = coverArt,
    track = track,
    discNumber = discNumber,
    year = year,
    genre = genre,
    durationSeconds = duration,
    bitRate = bitRate,
    suffix = suffix,
    contentType = contentType,
    sizeBytes = size
)

internal fun SearchResult3Dto.toDomain(): SubsonicSearchResult = SubsonicSearchResult(
    artists = artist.orEmpty().map { it.toDomain() },
    albums = album.orEmpty().map { it.toDomain() },
    songs = song.orEmpty().map { it.toDomain() }
)
