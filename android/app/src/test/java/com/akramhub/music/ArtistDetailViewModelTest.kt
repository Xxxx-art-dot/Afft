package com.akramhub.music

import androidx.lifecycle.SavedStateHandle
import com.akramhub.music.subsonic.SubsonicArtistDetail
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.library.ArtistDetailViewModel
import com.akramhub.music.ui.library.LibraryRoutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistDetailViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun handle(artistId: String = "ar1") =
        SavedStateHandle(mapOf(LibraryRoutes.ARG_ARTIST_ID to artistId))

    @Test
    fun loadsArtistFromNavigationArgument() = runTest {
        val repo = FakeSubsonicRepository()
        val detail = SubsonicArtistDetail(sampleArtist(), listOf(sampleAlbum()))
        repo.artistResult = Result.success(detail)
        val vm = ArtistDetailViewModel(handle("ar42"), repo)

        assertEquals(LoadState.Loading, vm.state.value)
        advanceUntilIdle()

        assertEquals(LoadState.Success(detail), vm.state.value)
        assertEquals(listOf("ar42"), repo.requestedArtistIds)
    }

    @Test
    fun artistWithoutAlbumsEmitsEmpty() = runTest {
        val repo = FakeSubsonicRepository()
        repo.artistResult = Result.success(SubsonicArtistDetail(sampleArtist()))
        val vm = ArtistDetailViewModel(handle(), repo)

        advanceUntilIdle()

        assertEquals(LoadState.Empty, vm.state.value)
    }

    @Test
    fun failureEmitsErrorAndRetryReloads() = runTest {
        val repo = FakeSubsonicRepository()
        repo.artistResult = Result.failure(IllegalStateException("Cannot reach server"))
        val vm = ArtistDetailViewModel(handle(), repo)

        advanceUntilIdle()
        assertEquals(LoadState.Error("Cannot reach server"), vm.state.value)

        val detail = SubsonicArtistDetail(sampleArtist(), listOf(sampleAlbum()))
        repo.artistResult = Result.success(detail)
        vm.retry()
        advanceUntilIdle()

        assertEquals(LoadState.Success(detail), vm.state.value)
        assertEquals(listOf("ar1", "ar1"), repo.requestedArtistIds)
    }
}
