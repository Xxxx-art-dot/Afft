package com.akramhub.music

import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.LyricLine
import com.akramhub.music.lyrics.LyricsDocument
import com.akramhub.music.lyrics.LyricsException
import com.akramhub.music.lyrics.LyricsRepository
import com.akramhub.music.ui.player.LyricsUiState
import com.akramhub.music.ui.player.LyricsViewModel
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private class FakeLyricsRepository : LyricsRepository {
    val getCalls = mutableListOf<String>()
    val fetchCalls = mutableListOf<Pair<String, Boolean>>()
    val getResults = mutableMapOf<String, Result<LyricsDocument>>()
    var fetchResult: Result<LyricsDocument> = Result.success(LyricsDocument.NotFound("sg-1"))

    override suspend fun getLyrics(songId: String): Result<LyricsDocument> {
        getCalls += songId
        return getResults[songId] ?: Result.success(LyricsDocument.Missing(songId))
    }

    override suspend fun fetchLyrics(songId: String, force: Boolean): Result<LyricsDocument> {
        fetchCalls += songId to force
        return fetchResult
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadsCachesSameSongAndReloadsOnSongChangeOrRetry() = runTest {
        val repo = FakeLyricsRepository()
        val lines = listOf(LyricLine(1_000L, "يا رايح"), LyricLine(4_000L, "وين مسافر"))
        repo.getResults["s1"] = Result.success(LyricsDocument.Synced("s1", lines))
        repo.getResults["s2"] = Result.success(LyricsDocument.Missing("s2"))
        val vm = LyricsViewModel(repo)

        assertEquals(LyricsUiState.Idle, vm.state.value)

        vm.loadLyrics("s1")
        advanceUntilIdle()
        val synced = vm.state.value as LyricsUiState.Synced
        assertEquals(lines, synced.lines)
        assertEquals(LyricDirection.RTL, synced.dominantDirection)

        vm.loadLyrics("s1")
        advanceUntilIdle()
        assertEquals(listOf("s1"), repo.getCalls)

        vm.retry()
        advanceUntilIdle()
        assertEquals(listOf("s1", "s1"), repo.getCalls)

        vm.loadLyrics("s2")
        advanceUntilIdle()
        assertEquals(LyricsUiState.Missing("s2"), vm.state.value)
    }

    @Test
    fun fetchTransitionsAcrossSyncedPlainInstrumentalNotFoundAndExists() = runTest {
        val repo = FakeLyricsRepository()
        val vm = LyricsViewModel(repo)

        repo.fetchResult = Result.success(LyricsDocument.NotFound("s1"))
        vm.fetchLyrics("s1")
        assertEquals(LyricsUiState.Loading("s1", isFetching = true), vm.state.value)
        advanceUntilIdle()
        assertTrue(vm.state.value is LyricsUiState.NotFound)

        repo.fetchResult = Result.success(LyricsDocument.Instrumental("s1"))
        vm.fetchLyrics("s1")
        advanceUntilIdle()
        assertTrue(vm.state.value is LyricsUiState.Instrumental)

        repo.fetchResult = Result.success(LyricsDocument.Plain("s1", "Line 1\nLine 2"))
        vm.fetchLyrics("s1")
        advanceUntilIdle()
        val plain = vm.state.value as LyricsUiState.Plain
        assertEquals(listOf("Line 1", "Line 2"), plain.lines)
        assertEquals(LyricDirection.LTR, plain.dominantDirection)

        val existingLines = listOf(LyricLine(2_000L, "Saved earlier"))
        repo.getResults["s1"] = Result.success(LyricsDocument.Synced("s1", existingLines))
        repo.fetchResult = Result.success(LyricsDocument.Exists("s1", existingStatus = "synced"))
        vm.fetchLyrics("s1")
        advanceUntilIdle()
        assertEquals(existingLines, (vm.state.value as LyricsUiState.Synced).lines)
        assertEquals(listOf("s1"), repo.getCalls)
    }

    @Test
    fun mapsAuthAndNetworkErrorsAndAllowsRetry() = runTest {
        val repo = FakeLyricsRepository()
        repo.getResults["s1"] = Result.failure(LyricsException.Unauthorized("HTTP 401"))
        val vm = LyricsViewModel(repo)

        vm.loadLyrics("s1")
        advanceUntilIdle()
        val authErr = vm.state.value as LyricsUiState.Error
        assertTrue(authErr.isAuthError)

        repo.getResults["s1"] = Result.failure(
            LyricsException.NetworkError("Offline", IOException("down"))
        )
        vm.retry()
        advanceUntilIdle()
        val netErr = vm.state.value as LyricsUiState.Error
        assertFalse(netErr.isAuthError)
        assertEquals("Offline", netErr.message)
    }
}
