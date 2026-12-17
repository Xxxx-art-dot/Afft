package com.akramhub.music

import com.akramhub.music.ui.common.LoadState
import com.akramhub.music.ui.common.formatDuration
import com.akramhub.music.ui.common.formatDurationMs
import com.akramhub.music.ui.common.placeholderInitial
import com.akramhub.music.ui.common.toLoadState
import org.junit.Assert.assertEquals
import org.junit.Test

class UiHelpersTest {
    @Test
    fun formatDurationUsesMinutesAndSeconds() {
        assertEquals("0:00", formatDuration(0))
        assertEquals("1:05", formatDuration(65))
        assertEquals("10:00", formatDuration(600))
    }

    @Test
    fun formatDurationIncludesHoursWhenNeeded() {
        assertEquals("1:02:05", formatDuration(3725))
    }

    @Test
    fun formatDurationClampsNegativeValues() {
        assertEquals("0:00", formatDuration(-5))
    }

    @Test
    fun formatDurationMsConvertsAndClamps() {
        assertEquals("0:00", formatDurationMs(-1_500L))
        assertEquals("0:00", formatDurationMs(999L))
        assertEquals("1:05", formatDurationMs(65_900L))
        assertEquals("1:02:05", formatDurationMs(3_725_000L))
    }

    @Test
    fun placeholderInitialUsesFirstLetterOrDigit() {
        assertEquals("A", placeholderInitial("aicha"))
        assertEquals("R", placeholderInitial("  \"rap dz\""))
        assertEquals("?", placeholderInitial(""))
    }

    @Test
    fun toLoadStateMapsSuccessEmptyAndFailure() {
        val success = Result.success(listOf(1)).toLoadState { it.isEmpty() }
        assertEquals(LoadState.Success(listOf(1)), success)
        val empty = Result.success(emptyList<Int>()).toLoadState { it.isEmpty() }
        assertEquals(LoadState.Empty, empty)
        assertEquals(
            LoadState.Error("boom"),
            Result.failure<List<Int>>(IllegalStateException("boom")).toLoadState()
        )
    }
}
