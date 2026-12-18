package com.akramhub.music.ui.player

import androidx.lifecycle.ViewModel
import com.akramhub.music.playback.PlaybackController
import com.akramhub.music.playback.PlaybackState
import com.akramhub.music.subsonic.SubsonicSong
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class PlaybackViewModel @Inject constructor(private val controller: PlaybackController) :
    ViewModel() {
    val state: StateFlow<PlaybackState> = controller.state

    fun playTrack(song: SubsonicSong, queue: List<SubsonicSong>) {
        controller.play(song, queue)
    }

    fun togglePlayPause() {
        controller.togglePlayPause()
    }

    fun skipToNext() {
        controller.skipToNext()
    }

    fun skipToPrevious() {
        controller.skipToPrevious()
    }

    fun seekTo(positionMs: Long) {
        controller.seekTo(positionMs)
    }

    fun currentPositionMs(): Long = controller.currentPositionMs()

    fun stopAndClear() {
        controller.stopAndClear()
    }
}
