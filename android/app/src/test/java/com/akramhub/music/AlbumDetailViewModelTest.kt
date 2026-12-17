package com.akramhub.music

import androidx.lifecycle.SavedStateHandle
import com.akramhub.music.subsonic.SubsonicAlbumDetail
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.library.AlbumDetailViewModel
import com.akramhub.music.ui.library.LibraryRoutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumDetailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun handle(albumId: String = "al1") =
        SavedStateHandle(mapOf(LibraryRoutes.ARG_ALBUM_ID to albumId))

    @Test
    fun loadsAlbumTracksFromNavigationArgument() = runTest {
        val repo = FakeSubsonicRepository()
        val detail = SubsonicAlbumDetail(
            album = sampleAlbum(),
            songs = listOf(sampleSong("s1", "Aicha"), sampleSong("s2", "Didi"))
        )
        repo.albumResult = Result.success(detail)
        val vm = AlbumDetailViewModel(handle("al7"), repo)

        assertEquals(LoadState.Loading, vm.state.value)
        advanceUntilIdle()

        assertEquals(LoadState.Success(detail), vm.state.value)
        assertEquals(listOf("al7"), repo.requestedAlbumIds)
    }

    @Test
    fun albumWithoutTracksEmitsEmpty() = runTest {
        val repo = FakeSubsonicRepository()
        repo.albumResult = Result.success(SubsonicAlbumDetail(album = sampleAlbum()))
        val vm = AlbumDetailViewModel(handle(), repo)

        advanceUntilIdle()

        assertEquals(LoadState.Empty, vm.state.value)
    }

    @Test
    fun failureEmitsErrorAndRetryReloads() = runTest {
        val repo = FakeSubsonicRepository()
        repo.albumResult = Result.failure(IllegalStateException("Cannot reach server"))
        val vm = AlbumDetailViewModel(handle(), repo)

        advanceUntilIdle()
        assertEquals(LoadState.Error("Cannot reach server"), vm.state.value)

        val detail = SubsonicAlbumDetail(sampleAlbum(), listOf(sampleSong()))
        repo.albumResult = Result.success(detail)
        vm.retry()
        advanceUntilIdle()

        assertEquals(LoadState.Success(detail), vm.state.value)
        assertEquals(listOf("al1", "al1"), repo.requestedAlbumIds)
    }
}
