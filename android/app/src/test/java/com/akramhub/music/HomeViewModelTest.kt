package com.akramhub.music

import com.akramhub.music.auth.StoredSession
import com.akramhub.music.ui.HomeViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun emitsUnauthenticatedThenAuthenticatedAndSignOut() = runTest {
        val repo = FakeSessionRepository()
        val viewModel = HomeViewModel(
            versionName = "0.1.0",
            sessionRepository = repo,
        )

        val collector = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()

        val initial = viewModel.uiState.first { it.isSessionLoaded }
        assertEquals("AKRAM HUB", initial.appTitle)
        assertEquals("0.1.0", initial.versionName)
        assertFalse(initial.isServerConfigured)

        repo.saveSession(
            StoredSession(
                serverUrl = "https://music.tail77353b.ts.net",
                username = "akram",
                password = "secret",
                companionVerified = true,
            ),
        )
        advanceUntilIdle()

        val signedIn = viewModel.uiState.value
        assertTrue(signedIn.isServerConfigured)
        assertEquals("https://music.tail77353b.ts.net", signedIn.serverUrl)
        assertEquals("akram", signedIn.username)
        assertTrue(signedIn.companionVerified)

        viewModel.signOut()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isServerConfigured)

        collector.cancel()
    }
}
