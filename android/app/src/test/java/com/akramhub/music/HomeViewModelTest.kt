package com.akramhub.music

import com.akramhub.music.ui.HomeViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeViewModelTest {
    @Test
    fun initialStateExposesTitleAndVersion() {
        val viewModel = HomeViewModel(versionName = "0.1.0")
        val state = viewModel.uiState.value

        assertEquals("AKRAM HUB", state.appTitle)
        assertEquals("0.1.0", state.versionName)
        assertFalse(state.isServerConfigured)
    }
}
