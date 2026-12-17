package com.akramhub.music

import com.akramhub.music.subsonic.AlbumListType
import com.akramhub.music.subsonic.SubsonicAlbum
import com.akramhub.music.subsonic.SubsonicAlbumDetail
import com.akramhub.music.subsonic.SubsonicArtist
import com.akramhub.music.subsonic.SubsonicArtistDetail
import com.akramhub.music.subsonic.SubsonicRepository
import com.akramhub.music.subsonic.SubsonicSearchResult
import com.akramhub.music.subsonic.SubsonicSong
import kotlinx.coroutines.CompletableDeferred

fun sampleArtist(id: String = "ar1", name: String = "Cheb Khaled") =
    SubsonicArtist(id = id, name = name, albumCount = 2)

fun sampleAlbum(id: String = "al1", name: String = "Kenza", artist: String = "Cheb Khaled") =
    SubsonicAlbum(id = id, name = name, artist = artist, songCount = 2, year = 1999)

fun sampleSong(id: String = "s1", title: String = "Aicha", durationSeconds: Int = 215) =
    SubsonicSong(id = id, title = title, artist = "Cheb Khaled", durationSeconds = durationSeconds)

class FakeSubsonicRepository : SubsonicRepository {
    var artistsResult: Result<List<SubsonicArtist>> = Result.success(emptyList())
    var artistResult: Result<SubsonicArtistDetail> =
        Result.failure(IllegalStateException("artist not configured"))
    var albumListResult: Result<List<SubsonicAlbum>> = Result.success(emptyList())
    var albumResult: Result<SubsonicAlbumDetail> =
        Result.failure(IllegalStateException("album not configured"))
    var searchResult: Result<SubsonicSearchResult> = Result.success(SubsonicSearchResult())
    var searchGate: CompletableDeferred<Unit>? = null

    var artistsCalls: Int = 0
    val requestedArtistIds = mutableListOf<String>()
    val requestedAlbumTypes = mutableListOf<AlbumListType>()
    val requestedAlbumIds = mutableListOf<String>()
    val searchQueries = mutableListOf<String>()

    override suspend fun getArtists(): Result<List<SubsonicArtist>> {
        artistsCalls += 1
        return artistsResult
    }

    override suspend fun getArtist(artistId: String): Result<SubsonicArtistDetail> {
        requestedArtistIds += artistId
        return artistResult
    }

    override suspend fun getAlbumList(
        type: AlbumListType,
        size: Int,
        offset: Int
    ): Result<List<SubsonicAlbum>> {
        requestedAlbumTypes += type
        return albumListResult
    }

    override suspend fun getAlbum(albumId: String): Result<SubsonicAlbumDetail> {
        requestedAlbumIds += albumId
        return albumResult
    }

    override suspend fun search3(
        query: String,
        artistCount: Int,
        albumCount: Int,
        songCount: Int,
        artistOffset: Int,
        albumOffset: Int,
        songOffset: Int
    ): Result<SubsonicSearchResult> {
        searchQueries += query
        searchGate?.await()
        return searchResult
    }

    override suspend fun getCoverArtUrl(coverArtId: String?, size: Int?): String? = null

    override suspend fun getStreamUrl(songId: String?, maxBitRate: Int?, format: String?): String? =
        null
}
