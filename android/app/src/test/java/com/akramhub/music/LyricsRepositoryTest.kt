package com.akramhub.music

import com.akramhub.music.auth.StoredSession
import com.akramhub.music.auth.SubsonicAuth
import com.akramhub.music.auth.SubsonicToken
import com.akramhub.music.lyrics.DefaultLyricsRepository
import com.akramhub.music.lyrics.LyricsClient
import com.akramhub.music.lyrics.LyricsDocument
import com.akramhub.music.lyrics.LyricsException
import com.akramhub.music.lyrics.LyricsFetchDto
import com.akramhub.music.lyrics.LyricsReadDto
import com.akramhub.music.lyrics.LyricsSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeLyricsClient : LyricsClient {
    val recordedTokens = mutableListOf<SubsonicToken>()
    var getResult: Result<LyricsReadDto> = Result.success(
        LyricsReadDto(songId = "sg-1", status = "missing")
    )
    var fetchResult: Result<LyricsFetchDto> = Result.success(
        LyricsFetchDto(songId = "sg-1", status = "not_found")
    )

    override suspend fun getLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String
    ): Result<LyricsReadDto> {
        recordedTokens += token
        return getResult
    }

    override suspend fun fetchLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String,
        force: Boolean
    ): Result<LyricsFetchDto> {
        recordedTokens += token
        return fetchResult
    }
}

class LyricsRepositoryTest {
    private val session = StoredSession(
        serverUrl = "https://music.tail77353b.ts.net",
        username = "AKRAM",
        password = "test-password",
        companionVerified = true
    )

    @Test
    fun failsWhenSignedOutOrBlankSongId() = runTest {
        val repo = DefaultLyricsRepository(FakeLyricsClient(), FakeSessionRepository(null))
        assertTrue(repo.getLyrics("sg-1").exceptionOrNull() is LyricsException.NotAuthenticated)
        assertTrue(repo.fetchLyrics("sg-1").exceptionOrNull() is LyricsException.NotAuthenticated)

        val authedRepo = DefaultLyricsRepository(FakeLyricsClient(), FakeSessionRepository(session))
        assertTrue(authedRepo.getLyrics("   ").exceptionOrNull() is IllegalArgumentException)
        assertTrue(authedRepo.fetchLyrics("").exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun mapsAllReadStatusesAndGeneratesFreshTokens() = runTest {
        val client = FakeLyricsClient()
        val repo = DefaultLyricsRepository(client, FakeSessionRepository(session))

        client.getResult = Result.success(
            LyricsReadDto(
                songId = "sg-1",
                status = "synced",
                lrcPath = "song.lrc",
                content = "[00:02.00] سلام\n"
            )
        )
        val synced = repo.getLyrics("sg-1").getOrThrow() as LyricsDocument.Synced
        assertEquals(1, synced.lines.size)
        assertEquals(2_000L, synced.lines.first().timestampMs)
        assertEquals("سلام", synced.lines.first().text)
        assertEquals(LyricsSource.LOCAL, synced.source)

        client.getResult = Result.success(
            LyricsReadDto(songId = "sg-1", status = "plain", content = "Just words")
        )
        val plain = repo.getLyrics("sg-1").getOrThrow() as LyricsDocument.Plain
        assertEquals("Just words", plain.text)

        client.getResult = Result.success(LyricsReadDto(songId = "sg-1", status = "missing"))
        assertTrue(repo.getLyrics("sg-1").getOrThrow() is LyricsDocument.Missing)

        client.getResult = Result.success(LyricsReadDto(songId = "sg-1", status = "weird"))
        assertTrue(repo.getLyrics("sg-1").exceptionOrNull() is LyricsException.ParseError)

        assertEquals(4, client.recordedTokens.size)
        assertNotEquals(client.recordedTokens[0].salt, client.recordedTokens[1].salt)
        val firstToken = client.recordedTokens[0]
        assertEquals(SubsonicAuth.md5Hex(session.password + firstToken.salt), firstToken.token)
    }

    @Test
    fun mapsAllFetchStatuses() = runTest {
        val client = FakeLyricsClient()
        val repo = DefaultLyricsRepository(client, FakeSessionRepository(session))

        client.fetchResult = Result.success(
            LyricsFetchDto(
                songId = "sg-1",
                status = "synced",
                source = "lrclib",
                syncedLyrics = "[00:05.00] Hello\n"
            )
        )
        val synced = repo.fetchLyrics("sg-1").getOrThrow() as LyricsDocument.Synced
        assertEquals(LyricsSource.LRCLIB, synced.source)
        assertEquals("Hello", synced.lines.single().text)

        client.fetchResult = Result.success(
            LyricsFetchDto(
                songId = "sg-1",
                status = "plain",
                source = "lrclib",
                plainLyrics = "Untimed text",
                message = "Plain only"
            )
        )
        val plain = repo.fetchLyrics("sg-1").getOrThrow() as LyricsDocument.Plain
        assertEquals("Untimed text", plain.text)
        assertEquals("Plain only", plain.message)

        client.fetchResult = Result.success(
            LyricsFetchDto(songId = "sg-1", status = "instrumental", instrumental = true)
        )
        assertTrue(repo.fetchLyrics("sg-1").getOrThrow() is LyricsDocument.Instrumental)

        client.fetchResult = Result.success(
            LyricsFetchDto(songId = "sg-1", status = "not_found", message = "No match")
        )
        assertTrue(repo.fetchLyrics("sg-1").getOrThrow() is LyricsDocument.NotFound)

        client.fetchResult = Result.success(
            LyricsFetchDto(songId = "sg-1", status = "exists", existingStatus = "synced")
        )
        val exists = repo.fetchLyrics("sg-1").getOrThrow() as LyricsDocument.Exists
        assertEquals("synced", exists.existingStatus)
    }
}
