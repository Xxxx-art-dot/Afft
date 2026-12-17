package com.akramhub.music

import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.library.ArtistsViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun startsLoadingThenEmitsSuccess() = runTest {
        val repo = FakeSubsonicRepository()
        val artists = listOf(sampleArtist("ar1", "Cheb Khaled"), sampleArtist("ar2", "Soolking"))
        repo.artistsResult = Result.success(artists)
        val vm = ArtistsViewModel(repo)

        assertEquals(LoadState.Loading, vm.state.value)
        advanceUntilIdle()

        assertEquals(LoadState.Success(artists), vm.state.value)
    }

    @Test
    fun emptyLibraryEmitsEmpty() = runTest {
        val repo = FakeSubsonicRepository()
        val vm = ArtistsViewModel(repo)

        advanceUntilIdle()

        assertEquals(LoadState.Empty, vm.state.value)
    }

    @Test
    fun failureEmitsErrorAndRetryRecovers() = runTest {
        val repo = FakeSubsonicRepository()
        repo.artistsResult = Result.failure(IllegalStateException("Cannot reach server"))
        val vm = ArtistsViewModel(repo)

        advanceUntilIdle()
        assertEquals(LoadState.Error("Cannot reach server"), vm.state.value)

        repo.artistsResult = Result.success(listOf(sampleArtist()))
        vm.retry()
        assertEquals(LoadState.Loading, vm.state.value)
        advanceUntilIdle()

        assertTrue(vm.state.value is LoadState.Success)
        assertEquals(2, repo.artistsCalls)
    }

    @Test
    fun failureWithoutMessageUsesDefaultText() = runTest {
        val repo = FakeSubsonicRepository()
        repo.artistsResult = Result.failure(IllegalStateException())
        val vm = ArtistsViewModel(repo)

        advanceUntilIdle()

        val error = vm.state.value as LoadState.Error
        assertTrue(error.message.isNotBlank())
    }
}
