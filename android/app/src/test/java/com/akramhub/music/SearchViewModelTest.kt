package com.akramhub.music

import com.akramhub.music.subsonic.SubsonicSearchResult
import com.akramhub.music.ui.library.SearchState
import com.akramhub.music.ui.library.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val result = SubsonicSearchResult(
        artists = listOf(sampleArtist()),
        albums = listOf(sampleAlbum()),
        songs = listOf(sampleSong())
    )

    @Test
    fun blankQueryStaysIdleWithoutCallingRepository() = runTest {
        val repo = FakeSubsonicRepository()
        val vm = SearchViewModel(repo)

        vm.onQueryChange("   ")
        advanceUntilIdle()

        assertEquals(SearchState.Idle, vm.state.value)
        assertTrue(repo.searchQueries.isEmpty())
    }

    @Test
    fun queryEmitsLoadingThenGroupedSuccess() = runTest {
        val repo = FakeSubsonicRepository()
        repo.searchResult = Result.success(result)
        repo.searchGate = CompletableDeferred()
        val vm = SearchViewModel(repo)

        vm.onQueryChange("  khaled ")
        advanceUntilIdle()
        assertEquals(SearchState.Loading, vm.state.value)

        repo.searchGate?.complete(Unit)
        advanceUntilIdle()

        val success = vm.state.value as SearchState.Success
        assertEquals(1, success.result.artists.size)
        assertEquals(1, success.result.albums.size)
        assertEquals(1, success.result.songs.size)
        assertEquals(listOf("khaled"), repo.searchQueries)
    }

    @Test
    fun rapidTypingIsDebouncedIntoOneSearch() = runTest {
        val repo = FakeSubsonicRepository()
        repo.searchResult = Result.success(result)
        val vm = SearchViewModel(repo)

        vm.onQueryChange("k")
        advanceTimeBy(100)
        vm.onQueryChange("kh")
        advanceTimeBy(100)
        vm.onQueryChange("khal")
        advanceUntilIdle()

        assertEquals(listOf("khal"), repo.searchQueries)
        assertTrue(vm.state.value is SearchState.Success)
    }

    @Test
    fun noMatchesEmitsEmpty() = runTest {
        val repo = FakeSubsonicRepository()
        val vm = SearchViewModel(repo)

        vm.onQueryChange("zzz")
        advanceUntilIdle()

        assertEquals(SearchState.Empty, vm.state.value)
    }

    @Test
    fun failureEmitsErrorAndRetryRecovers() = runTest {
        val repo = FakeSubsonicRepository()
        repo.searchResult = Result.failure(IllegalStateException("Cannot reach server"))
        val vm = SearchViewModel(repo)

        vm.onQueryChange("raï")
        advanceUntilIdle()
        assertEquals(SearchState.Error("Cannot reach server"), vm.state.value)

        repo.searchResult = Result.success(result)
        vm.retry()
        advanceUntilIdle()

        assertTrue(vm.state.value is SearchState.Success)
        assertEquals(listOf("raï", "raï"), repo.searchQueries)
    }

    @Test
    fun clearingQueryReturnsToIdle() = runTest {
        val repo = FakeSubsonicRepository()
        repo.searchResult = Result.success(result)
        val vm = SearchViewModel(repo)
        vm.onQueryChange("khaled")
        advanceUntilIdle()
        assertTrue(vm.state.value is SearchState.Success)

        vm.onQueryChange("")
        assertEquals(SearchState.Idle, vm.state.value)
        advanceUntilIdle()

        assertEquals(SearchState.Idle, vm.state.value)
        assertEquals("", vm.query.value)
    }
}
