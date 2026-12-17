package com.akramhub.music.subsonic

import com.akramhub.music.auth.SessionRepository
import com.akramhub.music.auth.StoredSession
import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

interface SubsonicRepository {
    suspend fun getArtists(): Result<List<SubsonicArtist>>

    suspend fun getArtist(artistId: String): Result<SubsonicArtistDetail>

    suspend fun getAlbumList(
        type: AlbumListType = AlbumListType.NEWEST,
        size: Int = 20,
        offset: Int = 0
    ): Result<List<SubsonicAlbum>>

    suspend fun getAlbum(albumId: String): Result<SubsonicAlbumDetail>

    suspend fun search3(
        query: String,
        artistCount: Int = 20,
        albumCount: Int = 20,
        songCount: Int = 50,
        artistOffset: Int = 0,
        albumOffset: Int = 0,
        songOffset: Int = 0
    ): Result<SubsonicSearchResult>

    suspend fun getCoverArtUrl(coverArtId: String?, size: Int? = null): String?

    suspend fun getStreamUrl(
        songId: String?,
        maxBitRate: Int? = null,
        format: String? = null
    ): String?
}

@Singleton
class DefaultSubsonicRepository @Inject constructor(
    private val client: SubsonicClient,
    private val sessionRepository: SessionRepository
) : SubsonicRepository {
    override suspend fun getArtists(): Result<List<SubsonicArtist>> =
        withSession { session, token ->
            client.getArtists(
                baseUrl = session.serverUrl,
                username = session.username,
                token = token
            )
        }

    override suspend fun getArtist(artistId: String): Result<SubsonicArtistDetail> {
        if (artistId.isBlank()) {
            return Result.failure(IllegalArgumentException("Artist ID must not be blank"))
        }
        return withSession { session, token ->
            client.getArtist(
                baseUrl = session.serverUrl,
                username = session.username,
                token = token,
                artistId = artistId
            )
        }
    }

    override suspend fun getAlbumList(
        type: AlbumListType,
        size: Int,
        offset: Int
    ): Result<List<SubsonicAlbum>> = withSession { session, token ->
        client.getAlbumList(
            baseUrl = session.serverUrl,
            username = session.username,
            token = token,
            type = type,
            size = size,
            offset = offset
        )
    }

    override suspend fun getAlbum(albumId: String): Result<SubsonicAlbumDetail> {
        if (albumId.isBlank()) {
            return Result.failure(IllegalArgumentException("Album ID must not be blank"))
        }
        return withSession { session, token ->
            client.getAlbum(
                baseUrl = session.serverUrl,
                username = session.username,
                token = token,
                albumId = albumId
            )
        }
    }

    override suspend fun search3(
        query: String,
        artistCount: Int,
        albumCount: Int,
        songCount: Int,
        artistOffset: Int,
        albumOffset: Int,
        songOffset: Int
    ): Result<SubsonicSearchResult> = withSession { session, token ->
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) {
            return@withSession Result.success(SubsonicSearchResult())
        }
        client.search3(
            baseUrl = session.serverUrl,
            username = session.username,
            token = token,
            query = trimmedQuery,
            artistCount = artistCount,
            albumCount = albumCount,
            songCount = songCount,
            artistOffset = artistOffset,
            albumOffset = albumOffset,
            songOffset = songOffset
        )
    }

    override suspend fun getCoverArtUrl(coverArtId: String?, size: Int?): String? {
        if (coverArtId.isNullOrBlank()) return null
        val session = sessionRepository.sessionFlow.first() ?: return null
        val token = SubsonicAuth.createToken(session.password)
        return SubsonicUrlBuilder.coverArtUrl(
            baseUrl = session.serverUrl,
            username = session.username,
            token = token,
            coverArtId = coverArtId,
            size = size
        )
    }

    override suspend fun getStreamUrl(songId: String?, maxBitRate: Int?, format: String?): String? {
        if (songId.isNullOrBlank()) return null
        val session = sessionRepository.sessionFlow.first() ?: return null
        val token = SubsonicAuth.createToken(session.password)
        return SubsonicUrlBuilder.streamUrl(
            baseUrl = session.serverUrl,
            username = session.username,
            token = token,
            songId = songId,
            maxBitRate = maxBitRate,
            format = format
        )
    }

    private suspend fun <T> withSession(
        block: suspend (session: StoredSession, token: SubsonicToken) -> Result<T>
    ): Result<T> {
        val session = sessionRepository.sessionFlow.first()
            ?: return Result.failure(SubsonicException.NotAuthenticated())
        val token = SubsonicAuth.createToken(session.password)
        return block(session, token)
    }
}
