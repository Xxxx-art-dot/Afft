package com.akramhub.music

import com.akramhub.music.auth.StoredSession
import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import com.akramhub.music.subsonic.AlbumListType
import com.akramhub.music.subsonic.DefaultSubsonicRepository
import com.akramhub.music.subsonic.SubsonicAlbum
import com.akramhub.music.subsonic.SubsonicAlbumDetail
import com.akramhub.music.subsonic.SubsonicArtist
import com.akramhub.music.subsonic.SubsonicArtistDetail
import com.akramhub.music.subsonic.SubsonicClient
import com.akramhub.music.subsonic.SubsonicException
import com.akramhub.music.subsonic.SubsonicSearchResult
import com.akramhub.music.subsonic.SubsonicSong
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeSubsonicClient : SubsonicClient {
    val recordedTokens = mutableListOf<SubsonicToken>()
    var lastBaseUrl: String? = null
    var lastUsername: String? = null
    var artistsResult: Result<List<SubsonicArtist>> = Result.success(
        listOf(SubsonicArtist(id = "ar-1", name = "Cheb Hasni", albumCount = 2))
    )
    var artistDetailResult: Result<SubsonicArtistDetail> = Result.success(
        SubsonicArtistDetail(
            artist = SubsonicArtist(id = "ar-1", name = "Cheb Hasni"),
            albums = listOf(SubsonicAlbum(id = "al-1", name = "El Visa"))
        )
    )
    var albumListResult: Result<List<SubsonicAlbum>> = Result.success(
        listOf(SubsonicAlbum(id = "al-1", name = "El Visa"))
    )
    var albumDetailResult: Result<SubsonicAlbumDetail> = Result.success(
        SubsonicAlbumDetail(
            album = SubsonicAlbum(id = "al-1", name = "El Visa"),
            songs = listOf(SubsonicSong(id = "sg-1", title = "El Visa"))
        )
    )
    var searchResult: Result<SubsonicSearchResult> = Result.success(
        SubsonicSearchResult(songs = listOf(SubsonicSong(id = "sg-1", title = "El Visa")))
    )

    override suspend fun getArtists(
        baseUrl: String,
        username: String,
        token: SubsonicToken
    ): Result<List<SubsonicArtist>> {
        record(baseUrl, username, token)
        return artistsResult
    }

    override suspend fun getArtist(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        artistId: String
    ): Result<SubsonicArtistDetail> {
        record(baseUrl, username, token)
        return artistDetailResult
    }

    override suspend fun getAlbumList(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        type: AlbumListType,
        size: Int,
        offset: Int
    ): Result<List<SubsonicAlbum>> {
        record(baseUrl, username, token)
        return albumListResult
    }

    override suspend fun getAlbum(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        albumId: String
    ): Result<SubsonicAlbumDetail> {
        record(baseUrl, username, token)
        return albumDetailResult
    }

    override suspend fun search3(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        query: String,
        artistCount: Int,
        albumCount: Int,
        songCount: Int,
        artistOffset: Int,
        albumOffset: Int,
        songOffset: Int
    ): Result<SubsonicSearchResult> {
        record(baseUrl, username, token)
        return searchResult
    }

    private fun record(baseUrl: String, username: String, token: SubsonicToken) {
        lastBaseUrl = baseUrl
        lastUsername = username
        recordedTokens += token
    }
}

class SubsonicRepositoryTest {
    private val sampleSession = StoredSession(
        serverUrl = "https://music.tail77353b.ts.net",
        username = "akram",
        password = "super-secret-password",
        companionVerified = true
    )

    @Test
    fun failsWithNotAuthenticatedWhenNoSessionStored() = runTest {
        val client = FakeSubsonicClient()
        val repo = DefaultSubsonicRepository(client, FakeSessionRepository(initial = null))

        assertTrue(repo.getArtists().exceptionOrNull() is SubsonicException.NotAuthenticated)
        assertTrue(repo.getArtist("ar-1").exceptionOrNull() is SubsonicException.NotAuthenticated)
        assertTrue(repo.getAlbumList().exceptionOrNull() is SubsonicException.NotAuthenticated)
        assertTrue(repo.getAlbum("al-1").exceptionOrNull() is SubsonicException.NotAuthenticated)
        assertTrue(repo.search3("hasni").exceptionOrNull() is SubsonicException.NotAuthenticated)
        assertNull(repo.getCoverArtUrl("al-1", size = 300))
        assertNull(repo.getStreamUrl("sg-1"))
        assertTrue(client.recordedTokens.isEmpty())
    }

    @Test
    fun mintsFreshPerRequestTokenAndForwardsSessionCredentials() = runTest {
        val client = FakeSubsonicClient()
        val repo = DefaultSubsonicRepository(client, FakeSessionRepository(sampleSession))

        val artists = repo.getArtists()
        val albums = repo.getAlbumList(type = AlbumListType.RECENT, size = 10, offset = 0)
        val search = repo.search3("  hasni  ")

        assertTrue(artists.isSuccess)
        assertTrue(albums.isSuccess)
        assertTrue(search.isSuccess)
        assertEquals(sampleSession.serverUrl, client.lastBaseUrl)
        assertEquals(sampleSession.username, client.lastUsername)
        assertEquals(3, client.recordedTokens.size)
        client.recordedTokens.forEach { issued ->
            assertEquals(SubsonicAuth.md5Hex(sampleSession.password + issued.salt), issued.token)
        }
        assertNotEquals(client.recordedTokens[0].salt, client.recordedTokens[1].salt)
    }

    @Test
    fun handlesBlankIdsBlankSearchAndPropagatesClientErrors() = runTest {
        val client = FakeSubsonicClient().apply {
            artistsResult = Result.failure(SubsonicException.ApiError(40, "Wrong credentials"))
        }
        val repo = DefaultSubsonicRepository(client, FakeSessionRepository(sampleSession))

        assertTrue(repo.getArtist("   ").exceptionOrNull() is IllegalArgumentException)
        assertTrue(repo.getAlbum("").exceptionOrNull() is IllegalArgumentException)

        val blankSearch = repo.search3("   ")
        assertTrue(blankSearch.isSuccess)
        assertTrue(blankSearch.getOrThrow().songs.isEmpty())
        assertTrue(client.recordedTokens.isEmpty())

        val failedArtists = repo.getArtists()
        val apiError = failedArtists.exceptionOrNull() as SubsonicException.ApiError
        assertEquals(40, apiError.code)
        assertEquals("Wrong credentials", apiError.message)
    }

    @Test
    fun buildsCoverArtUrlFromStoredSessionWithPerRequestToken() = runTest {
        val client = FakeSubsonicClient()
        val repo = DefaultSubsonicRepository(client, FakeSessionRepository(sampleSession))

        val first = requireNotNull(repo.getCoverArtUrl("al-1", size = 400)).toHttpUrl()
        val second = requireNotNull(repo.getCoverArtUrl("al-1", size = 400)).toHttpUrl()

        assertEquals("al-1", first.queryParameter("id"))
        assertEquals("400", first.queryParameter("size"))
        assertEquals("akram", first.queryParameter("u"))
        val firstSalt = requireNotNull(first.queryParameter("s"))
        val firstToken = requireNotNull(first.queryParameter("t"))
        assertEquals(SubsonicAuth.md5Hex(sampleSession.password + firstSalt), firstToken)

        val secondSalt = requireNotNull(second.queryParameter("s"))
        assertNotEquals(firstSalt, secondSalt)
        assertNull(repo.getCoverArtUrl(null))
        assertNull(repo.getCoverArtUrl("  "))
    }

    @Test
    fun buildsStreamUrlFromStoredSessionWithPerRequestToken() = runTest {
        val client = FakeSubsonicClient()
        val repo = DefaultSubsonicRepository(client, FakeSessionRepository(sampleSession))

        val first = requireNotNull(
            repo.getStreamUrl("sg-7", maxBitRate = 192, format = "mp3")
        ).toHttpUrl()
        val second = requireNotNull(repo.getStreamUrl("sg-7")).toHttpUrl()

        assertEquals(listOf("rest", "stream.view"), first.pathSegments)
        assertEquals("sg-7", first.queryParameter("id"))
        assertEquals("192", first.queryParameter("maxBitRate"))
        assertEquals("mp3", first.queryParameter("format"))
        assertEquals("akram", first.queryParameter("u"))
        assertNull(first.queryParameter("f"))

        val firstSalt = requireNotNull(first.queryParameter("s"))
        val firstToken = requireNotNull(first.queryParameter("t"))
        assertEquals(SubsonicAuth.md5Hex(sampleSession.password + firstSalt), firstToken)

        val secondSalt = requireNotNull(second.queryParameter("s"))
        val secondToken = requireNotNull(second.queryParameter("t"))
        assertNotEquals(firstSalt, secondSalt)
        assertEquals(SubsonicAuth.md5Hex(sampleSession.password + secondSalt), secondToken)
        assertNull(second.queryParameter("maxBitRate"))
        assertNull(second.queryParameter("format"))
        assertNull(repo.getStreamUrl(null))
        assertNull(repo.getStreamUrl("   "))
    }
}
