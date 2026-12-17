package com.akramhub.music

import com.akramhub.music.subsonic.AlbumListType
import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.library.AlbumsViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadsNewestAlbumsByDefault() = runTest {
        val repo = FakeSubsonicRepository()
        val albums = listOf(sampleAlbum("al1"), sampleAlbum("al2", "Sahra"))
        repo.albumListResult = Result.success(albums)
        val vm = AlbumsViewModel(repo)

        assertEquals(LoadState.Loading, vm.uiState.value.content)
        advanceUntilIdle()

        assertEquals(AlbumListType.NEWEST, vm.uiState.value.selectedType)
        assertEquals(LoadState.Success(albums), vm.uiState.value.content)
        assertEquals(listOf(AlbumListType.NEWEST), repo.requestedAlbumTypes)
    }

    @Test
    fun selectingTypeReloadsWithLoadingState() = runTest {
        val repo = FakeSubsonicRepository()
        repo.albumListResult = Result.success(listOf(sampleAlbum()))
        val vm = AlbumsViewModel(repo)
        advanceUntilIdle()

        vm.selectType(AlbumListType.ALPHABETICAL_BY_NAME)

        assertEquals(AlbumListType.ALPHABETICAL_BY_NAME, vm.uiState.value.selectedType)
        assertEquals(LoadState.Loading, vm.uiState.value.content)
        advanceUntilIdle()

        assertEquals(LoadState.Success(listOf(sampleAlbum())), vm.uiState.value.content)
        assertEquals(
            listOf(AlbumListType.NEWEST, AlbumListType.ALPHABETICAL_BY_NAME),
            repo.requestedAlbumTypes
        )
    }

    @Test
    fun selectingSameTypeDoesNotReload() = runTest {
        val repo = FakeSubsonicRepository()
        val vm = AlbumsViewModel(repo)
        advanceUntilIdle()

        vm.selectType(AlbumListType.NEWEST)
        advanceUntilIdle()

        assertEquals(1, repo.requestedAlbumTypes.size)
    }

    @Test
    fun emptyListEmitsEmpty() = runTest {
        val repo = FakeSubsonicRepository()
        val vm = AlbumsViewModel(repo)

        advanceUntilIdle()

        assertEquals(LoadState.Empty, vm.uiState.value.content)
    }

    @Test
    fun failureEmitsErrorAndRetryKeepsSelectedType() = runTest {
        val repo = FakeSubsonicRepository()
        repo.albumListResult = Result.failure(IllegalStateException("Cannot reach server"))
        val vm = AlbumsViewModel(repo)
        advanceUntilIdle()
        assertEquals(LoadState.Error("Cannot reach server"), vm.uiState.value.content)

        vm.selectType(AlbumListType.RANDOM)
        advanceUntilIdle()
        repo.albumListResult = Result.success(listOf(sampleAlbum()))
        vm.retry()
        advanceUntilIdle()

        assertEquals(AlbumListType.RANDOM, vm.uiState.value.selectedType)
        assertEquals(LoadState.Success(listOf(sampleAlbum())), vm.uiState.value.content)
        assertEquals(AlbumListType.RANDOM, repo.requestedAlbumTypes.last())
    }
}
