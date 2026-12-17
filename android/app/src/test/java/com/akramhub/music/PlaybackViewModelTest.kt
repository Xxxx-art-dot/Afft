package com.akramhub.music

import com.akramhub.music.playback.PlaybackController
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.subsonic.SubsonicSong
import com.akramhub.music.ui.player.PlaybackViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakePlaybackController : PlaybackController {
    val mutableState = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = mutableState.asStateFlow()

    var lastPlaySong: SubsonicSong? = null
    var lastPlayQueue: List<SubsonicSong>? = null
    var toggleCalls: Int = 0
    var nextCalls: Int = 0
    var previousCalls: Int = 0
    var lastSeekMs: Long? = null
    var stopCalls: Int = 0

    override fun play(song: SubsonicSong, queue: List<SubsonicSong>) {
        lastPlaySong = song
        lastPlayQueue = queue
    }

    override fun togglePlayPause() {
        toggleCalls += 1
    }

    override fun skipToNext() {
        nextCalls += 1
    }

    override fun skipToPrevious() {
        previousCalls += 1
    }

    override fun seekTo(positionMs: Long) {
        lastSeekMs = positionMs
    }

    override fun stopAndClear() {
        stopCalls += 1
    }
}

class PlaybackViewModelTest {
    @Test
    fun forwardsCommandsAndMirrorsControllerState() {
        val controller = FakePlaybackController()
        val viewModel = PlaybackViewModel(controller)
        val first = sampleSong(id = "s1", title = "Aicha")
        val second = sampleSong(id = "s2", title = "Didi")
        val queue = listOf(first, second)

        assertFalse(viewModel.state.value.isActive)

        viewModel.playTrack(second, queue)
        assertEquals(second, controller.lastPlaySong)
        assertEquals(queue, controller.lastPlayQueue)

        controller.mutableState.value = PlaybackState(
            queue = queue,
            currentIndex = 1,
            isPlaying = true,
            positionMs = 12_000L,
            durationMs = 215_000L
        )
        assertTrue(viewModel.state.value.isPlaying)
        assertEquals(second, viewModel.state.value.currentSong)

        viewModel.togglePlayPause()
        viewModel.skipToNext()
        viewModel.skipToPrevious()
        viewModel.seekTo(45_000L)
        viewModel.stopAndClear()

        assertEquals(1, controller.toggleCalls)
        assertEquals(1, controller.nextCalls)
        assertEquals(1, controller.previousCalls)
        assertEquals(45_000L, controller.lastSeekMs)
        assertEquals(1, controller.stopCalls)
    }
}
