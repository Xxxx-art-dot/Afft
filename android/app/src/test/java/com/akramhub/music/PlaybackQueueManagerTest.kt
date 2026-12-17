package com.akramhub.music

import com.akramhub.music.playback.PlaybackQueueManager
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.playback.PreviousTrackAction
import com.akramhub.music.playback.clampSeekPositionMs
import com.akramhub.music.playback.effectiveDurationMs
import com.akramhub.music.playback.playbackProgressFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueManagerTest {
    private val first = sampleSong(id = "s1", title = "Aicha", durationSeconds = 215)
    private val second = sampleSong(id = "s2", title = "Didi", durationSeconds = 298)
    private val third = sampleSong(id = "s3", title = "Oran", durationSeconds = 180)

    @Test
    fun startsEmptyWithNoCurrentSong() {
        val manager = PlaybackQueueManager()

        assertTrue(manager.state.items.isEmpty())
        assertEquals(-1, manager.state.currentIndex)
        assertNull(manager.state.currentSong)
        assertFalse(manager.state.hasNext)
        assertFalse(manager.state.hasPrevious)
        assertEquals(PreviousTrackAction.None, manager.previousAction(positionMs = 0L))
    }

    @Test
    fun setQueueSelectsMatchingSongAndCopiesInputList() {
        val manager = PlaybackQueueManager()
        val input = mutableListOf(first, second, third)

        val state = manager.setQueue(selected = second, queue = input)
        input.clear()

        assertEquals(listOf(first, second, third), state.items)
        assertEquals(1, state.currentIndex)
        assertEquals(second, state.currentSong)
        assertTrue(state.hasNext)
        assertTrue(state.hasPrevious)
    }

    @Test
    fun setQueueHandlesEmptyQueueAndMissingSelectedSong() {
        val manager = PlaybackQueueManager()

        val single = manager.setQueue(selected = first, queue = emptyList())
        assertEquals(listOf(first), single.items)
        assertEquals(0, single.currentIndex)
        assertFalse(single.hasNext)
        assertFalse(single.hasPrevious)

        val prepended = manager.setQueue(selected = third, queue = listOf(first, second))
        assertEquals(listOf(third, first, second), prepended.items)
        assertEquals(0, prepended.currentIndex)
        assertEquals(third, prepended.currentSong)
    }

    @Test
    fun nextPreviousAndMoveToIndexClampWithinBounds() {
        val manager = PlaybackQueueManager()
        manager.setQueue(selected = first, queue = listOf(first, second, third))

        assertEquals(0, manager.previous().currentIndex)
        assertEquals(1, manager.next().currentIndex)
        assertEquals(2, manager.next().currentIndex)
        assertEquals(2, manager.next().currentIndex)

        assertEquals(2, manager.moveToIndex(-1).currentIndex)
        assertEquals(2, manager.moveToIndex(99).currentIndex)
        assertEquals(0, manager.moveToIndex(0).currentIndex)
        assertEquals(first, manager.state.currentSong)
    }

    @Test
    fun previousActionRestartsPastThresholdOrAtStartAndMovesBackOtherwise() {
        val manager = PlaybackQueueManager()
        manager.setQueue(selected = first, queue = listOf(first, second))

        assertEquals(PreviousTrackAction.Restart, manager.previousAction(positionMs = 500L))

        manager.next()
        assertEquals(PreviousTrackAction.Restart, manager.previousAction(positionMs = 3_001L))
        assertEquals(PreviousTrackAction.MoveTo(0), manager.previousAction(positionMs = 3_000L))
        assertEquals(PreviousTrackAction.MoveTo(0), manager.previousAction(positionMs = 0L))
    }

    @Test
    fun clearResetsQueueAndIndex() {
        val manager = PlaybackQueueManager()
        manager.setQueue(selected = second, queue = listOf(first, second))

        val cleared = manager.clear()
        assertTrue(cleared.items.isEmpty())
        assertEquals(-1, cleared.currentIndex)
        assertNull(cleared.currentSong)
    }

    @Test
    fun durationSeekAndProgressHelpersHandleEdgeCases() {
        assertEquals(215_000L, effectiveDurationMs(Long.MIN_VALUE + 1, songDurationSeconds = 215))
        assertEquals(120_500L, effectiveDurationMs(120_500L, songDurationSeconds = 215))
        assertEquals(0L, effectiveDurationMs(0L, songDurationSeconds = -10))

        assertEquals(0L, clampSeekPositionMs(-500L, durationMs = 10_000L))
        assertEquals(5_000L, clampSeekPositionMs(5_000L, durationMs = 10_000L))
        assertEquals(10_000L, clampSeekPositionMs(15_000L, durationMs = 10_000L))
        assertEquals(4_000L, clampSeekPositionMs(4_000L, durationMs = 0L))
        assertEquals(0L, clampSeekPositionMs(-1L, durationMs = 0L))

        assertEquals(0f, playbackProgressFraction(5_000L, durationMs = 0L), 0.0001f)
        assertEquals(0.25f, playbackProgressFraction(25_000L, durationMs = 100_000L), 0.0001f)
        assertEquals(1f, playbackProgressFraction(150_000L, durationMs = 100_000L), 0.0001f)
        assertEquals(0f, playbackProgressFraction(-100L, durationMs = 100_000L), 0.0001f)
    }

    @Test
    fun playbackStateExposesDerivedQueueFlags() {
        val idle = PlaybackState()
        assertFalse(idle.isActive)
        assertFalse(idle.hasNext)
        assertFalse(idle.hasPrevious)
        assertNull(idle.currentSong)

        val active = PlaybackState(queue = listOf(first, second, third), currentIndex = 1)
        assertTrue(active.isActive)
        assertTrue(active.hasNext)
        assertTrue(active.hasPrevious)
        assertEquals(second, active.currentSong)

        val outOfRange = PlaybackState(queue = listOf(first), currentIndex = 5)
        assertFalse(outOfRange.isActive)
        assertFalse(outOfRange.hasPrevious)
        assertFalse(outOfRange.hasNext)
        assertNull(outOfRange.currentSong)
    }
}
