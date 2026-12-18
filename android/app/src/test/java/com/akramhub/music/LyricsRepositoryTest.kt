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
import com.akramhub.music.lyrics.LyricsSaveRequestDto
import com.akramhub.music.lyrics.LyricsSaveResponseDto
import com.akramhub.music.lyrics.LyricsSource
import com.akramhub.music.lyrics.MAX_MANUAL_LRC_BYTES
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeLyricsClient : LyricsClient {
    val recordedTokens = mutableListOf<SubsonicToken>()
    val recordedSaves = mutableListOf<Pair<String, LyricsSaveRequestDto>>()
    var getResult: Result<LyricsReadDto> = Result.success(
        LyricsReadDto(songId = "sg-1", status = "missing")
    )
    var fetchResult: Result<LyricsFetchDto> = Result.success(
        LyricsFetchDto(songId = "sg-1", status = "not_found")
    )
    var saveResult: Result<LyricsSaveResponseDto> = Result.success(
        LyricsSaveResponseDto(
            songId = "sg-1",
            status = "synced",
            lrcPath = "song.lrc",
            sizeBytes = 16,
            updatedAt = "2026-12-18T10:15:00+00:00",
            savedBy = "AKRAM",
            scanTriggered = true
        )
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

    override suspend fun saveLyrics(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
        songId: String,
        request: LyricsSaveRequestDto
    ): Result<LyricsSaveResponseDto> {
        recordedTokens += token
        recordedSaves += songId to request
        return saveResult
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

    @Test
    fun saveLyricsMapsSuccessAndValidatesInputs() = runTest {
        val signedOut = DefaultLyricsRepository(FakeLyricsClient(), FakeSessionRepository(null))
        val signedOutErr = signedOut.saveLyrics("sg-1", "hi\n").exceptionOrNull()
        assertTrue(signedOutErr is LyricsException.NotAuthenticated)

        val client = FakeLyricsClient()
        val repo = DefaultLyricsRepository(client, FakeSessionRepository(session))
        assertTrue(repo.saveLyrics(" ", "hi").exceptionOrNull() is IllegalArgumentException)
        assertTrue(
            repo.saveLyrics("sg-1", " \n ").exceptionOrNull() is LyricsException.ValidationError
        )
        assertTrue(
            repo.saveLyrics("sg-1", "a\u0000b").exceptionOrNull() is LyricsException.ValidationError
        )
        val huge = "a".repeat(MAX_MANUAL_LRC_BYTES + 1)
        assertTrue(
            repo.saveLyrics("sg-1", huge).exceptionOrNull() is LyricsException.PayloadTooLarge
        )

        val savedSynced = repo.saveLyrics("sg-1", "[00:02.00]سلام\n").getOrThrow()
        assertEquals("synced", savedSynced.status)
        assertEquals("2026-12-18T10:15:00+00:00", savedSynced.updatedAt)
        assertTrue(savedSynced.scanTriggered)
        val syncedDoc = savedSynced.document as LyricsDocument.Synced
        assertEquals("سلام", syncedDoc.lines.single().text)
        assertEquals("2026-12-18T10:15:00+00:00", syncedDoc.updatedAt)
        assertEquals(
            LyricsSaveRequestDto(
                content = "[00:02.00]سلام\n",
                overwrite = true,
                allowDowngrade = false,
                fullScan = false
            ),
            client.recordedSaves.single().second
        )

        client.saveResult = Result.success(
            LyricsSaveResponseDto(
                songId = "sg-1",
                status = "plain",
                lrcPath = "song.lrc",
                sizeBytes = 6,
                updatedAt = "2026-12-18T10:16:00+00:00",
                savedBy = "AKRAM",
                scanTriggered = true
            )
        )
        val savedPlain = repo.saveLyrics("sg-1", "plain\n", allowDowngrade = true).getOrThrow()
        val plainDoc = savedPlain.document as LyricsDocument.Plain
        assertEquals("plain", plainDoc.text)
        assertEquals("2026-12-18T10:16:00+00:00", plainDoc.updatedAt)
        assertTrue(client.recordedSaves.last().second.allowDowngrade)
    }

    @Test
    fun saveLyricsMapsHttpErrorsAndDowngradeVersusConflict() = runTest {
        val client = FakeLyricsClient()
        val repo = DefaultLyricsRepository(client, FakeSessionRepository(session))

        client.saveResult = Result.failure(LyricsException.Unauthorized("HTTP 401"))
        assertTrue(repo.saveLyrics("sg-1", "hi").exceptionOrNull() is LyricsException.Unauthorized)

        client.saveResult = Result.failure(LyricsException.HttpError(400, "Invalid content"))
        val badReq = repo.saveLyrics("sg-1", "hi").exceptionOrNull()
        assertTrue(badReq is LyricsException.ValidationError)
        assertEquals("Invalid content", badReq?.message)

        client.saveResult = Result.failure(LyricsException.HttpError(404, "Song not found"))
        assertTrue(repo.saveLyrics("sg-1", "hi").exceptionOrNull() is LyricsException.NotFound)

        client.saveResult = Result.failure(LyricsException.HttpError(413, "Too large"))
        assertTrue(
            repo.saveLyrics("sg-1", "hi").exceptionOrNull() is LyricsException.PayloadTooLarge
        )

        val downgradeMsg = "Refusing to overwrite existing synced .lrc with plain lyrics; " +
            "set allow_downgrade=true to replace it."
        client.saveResult = Result.failure(LyricsException.HttpError(409, downgradeMsg))
        val downgradeErr = repo.saveLyrics("sg-1", "hi").exceptionOrNull()
        assertTrue(downgradeErr is LyricsException.DowngradeRequired)
        assertEquals(downgradeMsg, downgradeErr?.message)

        val conflictMsg = "Existing synced .lrc file already exists; set overwrite=true."
        client.saveResult = Result.failure(LyricsException.HttpError(409, conflictMsg))
        val conflictErr = repo.saveLyrics("sg-1", "hi", overwrite = false).exceptionOrNull()
        assertTrue(conflictErr is LyricsException.Conflict)
        assertEquals(conflictMsg, conflictErr?.message)

        client.saveResult = Result.failure(LyricsException.NetworkError("Offline", IOException()))
        assertTrue(repo.saveLyrics("sg-1", "hi").exceptionOrNull() is LyricsException.NetworkError)
    }
}
