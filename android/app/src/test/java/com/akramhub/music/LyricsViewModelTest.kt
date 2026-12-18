package com.akramhub.music

import com.akramhub.music.lyrics.LyricDirection
import com.akramhub.music.lyrics.LyricLine
import com.akramhub.music.lyrics.LyricsDocument
import com.akramhub.music.lyrics.LyricsException
import com.akramhub.music.lyrics.LyricsRepository
import com.akramhub.music.lyrics.MAX_MANUAL_LRC_BYTES
import com.akramhub.music.lyrics.SavedLyrics
import com.akramhub.music.ui.player.LyricsEditorStep
import com.akramhub.music.ui.player.LyricsUiState
import com.akramhub.music.ui.player.LyricsViewModel
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private data class RecordedSave(
    val songId: String,
    val content: String,
    val overwrite: Boolean,
    val allowDowngrade: Boolean,
    val fullScan: Boolean
)

private class FakeLyricsRepository : LyricsRepository {
    val getCalls = mutableListOf<String>()
    val fetchCalls = mutableListOf<Pair<String, Boolean>>()
    val saveCalls = mutableListOf<RecordedSave>()
    val getResults = mutableMapOf<String, Result<LyricsDocument>>()
    var fetchResult: Result<LyricsDocument> = Result.success(LyricsDocument.NotFound("sg-1"))
    var saveResult: Result<SavedLyrics> = Result.success(
        SavedLyrics(
            songId = "s1",
            status = "synced",
            lrcPath = "song.lrc",
            sizeBytes = 10,
            updatedAt = "2026-12-18T10:20:00+00:00",
            overwritten = false,
            existingStatus = "missing",
            scanTriggered = true,
            document = LyricsDocument.Synced(
                songId = "s1",
                lines = listOf(LyricLine(1_000L, "Saved")),
                updatedAt = "2026-12-18T10:20:00+00:00"
            )
        )
    )

    override suspend fun getLyrics(songId: String): Result<LyricsDocument> {
        getCalls += songId
        return getResults[songId] ?: Result.success(LyricsDocument.Missing(songId))
    }

    override suspend fun fetchLyrics(songId: String, force: Boolean): Result<LyricsDocument> {
        fetchCalls += songId to force
        return fetchResult
    }

    override suspend fun saveLyrics(
        songId: String,
        content: String,
        overwrite: Boolean,
        allowDowngrade: Boolean,
        fullScan: Boolean
    ): Result<SavedLyrics> {
        saveCalls += RecordedSave(songId, content, overwrite, allowDowngrade, fullScan)
        return saveResult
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

    @Test
    fun editorSyncUndoNudgeResetAndSaveUpdatesSyncedState() = runTest {
        val repo = FakeLyricsRepository()
        val vm = LyricsViewModel(repo)
        vm.loadLyrics("s1")
        advanceUntilIdle()

        vm.openEditor("s1")
        assertEquals(LyricsEditorStep.EDIT, vm.editorState.value?.step)
        assertFalse(requireNotNull(vm.editorState.value).hasUnsavedChanges)

        // Blank, null byte, and oversize payloads are blocked before advancing.
        vm.startTapToSync()
        assertNotNull(vm.editorState.value?.errorMessage)
        assertEquals(LyricsEditorStep.EDIT, vm.editorState.value?.step)

        vm.updateEditorText("bad\u0000line")
        vm.startTapToSync()
        assertNotNull(vm.editorState.value?.errorMessage)

        vm.updateEditorText("a".repeat(MAX_MANUAL_LRC_BYTES + 1))
        vm.openPlainPreview()
        assertNotNull(vm.editorState.value?.errorMessage)

        vm.updateEditorText("يا رايح\r\nC'est la vie\r\n")
        assertTrue(requireNotNull(vm.editorState.value).hasUnsavedChanges)
        vm.startTapToSync()
        assertEquals(LyricsEditorStep.SYNC, vm.editorState.value?.step)
        assertEquals(2, vm.editorState.value?.lines?.size)

        vm.stampNextLine(1_500L)
        vm.stampNextLine(4_000L)
        assertEquals(2, vm.editorState.value?.stampedCount)
        assertEquals(2, vm.editorState.value?.nextLineIndex)

        // Undo removes the second stamp and returns focus to index 1.
        vm.undoLastStamp()
        assertEquals(1, vm.editorState.value?.stampedCount)
        assertEquals(1, vm.editorState.value?.nextLineIndex)
        assertNull(vm.editorState.value?.lines?.get(1)?.timestampMs)

        // Nudge adjusts by +/- 200ms and clamps at 0.
        vm.nudgeLine(0, -2_000L)
        assertEquals(0L, vm.editorState.value?.lines?.get(0)?.timestampMs)
        vm.nudgeLine(0, 200L)
        assertEquals(200L, vm.editorState.value?.lines?.get(0)?.timestampMs)

        // Re-stamping index 0 and undoing restores previous 200ms timestamp.
        vm.selectSyncLine(0)
        vm.stampNextLine(900L)
        assertEquals(900L, vm.editorState.value?.lines?.get(0)?.timestampMs)
        assertEquals(1, vm.editorState.value?.nextLineIndex)
        vm.undoLastStamp()
        assertEquals(200L, vm.editorState.value?.lines?.get(0)?.timestampMs)

        // Reset clears all stamps; stepping back without changing text keeps later stamps.
        vm.resetStamps()
        assertEquals(0, vm.editorState.value?.stampedCount)
        vm.stampNextLine(1_000L)
        vm.stampNextLine(3_500L)
        vm.stepBackInEditor()
        assertEquals(LyricsEditorStep.EDIT, vm.editorState.value?.step)
        vm.startTapToSync()
        assertEquals(1_000L, vm.editorState.value?.lines?.get(0)?.timestampMs)

        vm.openSyncPreview()
        val preview = requireNotNull(vm.editorState.value)
        assertEquals(LyricsEditorStep.PREVIEW, preview.step)
        assertTrue(preview.generatedIsSynced)
        assertEquals("[00:01.00]يا رايح\n[00:03.50]C'est la vie\n", preview.generatedContent)

        val expectedLines = listOf(LyricLine(1_000L, "يا رايح"), LyricLine(3_500L, "C'est la vie"))
        repo.saveResult = Result.success(
            SavedLyrics(
                songId = "s1",
                status = "synced",
                lrcPath = "track.lrc",
                sizeBytes = 38,
                updatedAt = "2026-12-18T10:25:00+00:00",
                overwritten = false,
                existingStatus = "missing",
                scanTriggered = true,
                document = LyricsDocument.Synced(
                    songId = "s1",
                    lines = expectedLines,
                    updatedAt = "2026-12-18T10:25:00+00:00"
                )
            )
        )
        vm.saveEditorLyrics()
        advanceUntilIdle()

        assertNull(vm.editorState.value)
        val uiState = vm.state.value as LyricsUiState.Synced
        assertEquals(expectedLines, uiState.lines)
        assertEquals("2026-12-18T10:25:00+00:00", uiState.updatedAt)
        val call = repo.saveCalls.single()
        assertEquals("[00:01.00]يا رايح\n[00:03.50]C'est la vie\n", call.content)
        assertTrue(call.overwrite)
        assertFalse(call.allowDowngrade)
    }

    @Test
    fun editorPrefillsSyncedAndHandlesDowngradeConfirmation() = runTest {
        val repo = FakeLyricsRepository()
        repo.getResults["s1"] = Result.success(
            LyricsDocument.Synced("s1", listOf(LyricLine(2_000L, "Line A"), LyricLine(5_000L, "B")))
        )
        val vm = LyricsViewModel(repo)
        vm.loadLyrics("s1")
        advanceUntilIdle()

        vm.openEditor("s1")
        val opened = requireNotNull(vm.editorState.value)
        assertEquals("Line A\nB", opened.rawText)
        assertTrue(opened.existingWasSynced)
        assertFalse(opened.hasUnsavedChanges)

        vm.openPlainPreview()
        repo.saveResult = Result.failure(
            LyricsException.DowngradeRequired("Refusing to overwrite synced with plain")
        )
        vm.saveEditorLyrics()
        advanceUntilIdle()

        assertFalse(requireNotNull(vm.editorState.value).isSaving)
        assertEquals(
            "Refusing to overwrite synced with plain",
            vm.editorState.value?.downgradePromptDetail
        )
        assertFalse(repo.saveCalls.single().allowDowngrade)

        vm.dismissDowngradePrompt()
        assertNull(vm.editorState.value?.downgradePromptDetail)

        repo.saveResult = Result.success(
            SavedLyrics(
                songId = "s1",
                status = "plain",
                lrcPath = "track.lrc",
                sizeBytes = 9,
                updatedAt = "2026-12-18T10:26:00+00:00",
                overwritten = true,
                existingStatus = "synced",
                scanTriggered = true,
                document = LyricsDocument.Plain(
                    songId = "s1",
                    text = "Line A\nB",
                    updatedAt = "2026-12-18T10:26:00+00:00"
                )
            )
        )
        vm.confirmDowngradeAndSave()
        advanceUntilIdle()

        assertNull(vm.editorState.value)
        val plain = vm.state.value as LyricsUiState.Plain
        assertEquals(listOf("Line A", "B"), plain.lines)
        assertEquals("2026-12-18T10:26:00+00:00", plain.updatedAt)
        assertTrue(repo.saveCalls.last().allowDowngrade)
    }

    @Test
    fun editorGuardsUnsavedDiscardAndSurfacesAuthSaveError() = runTest {
        val repo = FakeLyricsRepository()
        val vm = LyricsViewModel(repo)

        vm.openEditor("s1")
        vm.requestCloseEditor()
        assertNull(vm.editorState.value)

        vm.openEditor("s1")
        vm.updateEditorText("Draft line")
        vm.requestCloseEditor()
        assertTrue(requireNotNull(vm.editorState.value).showDiscardConfirm)

        vm.cancelDiscardEditor()
        assertFalse(requireNotNull(vm.editorState.value).showDiscardConfirm)

        vm.openPlainPreview()
        repo.saveResult = Result.failure(LyricsException.Unauthorized("HTTP 401"))
        vm.saveEditorLyrics()
        advanceUntilIdle()

        val afterErr = requireNotNull(vm.editorState.value)
        assertTrue(afterErr.isAuthError)
        assertEquals("HTTP 401", afterErr.errorMessage)
        assertFalse(afterErr.isSaving)

        vm.confirmDiscardEditor()
        assertNull(vm.editorState.value)
    }
}
