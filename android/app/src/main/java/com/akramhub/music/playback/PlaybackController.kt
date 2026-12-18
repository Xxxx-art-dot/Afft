package com.akramhub.music.playback

import com.akramhub.music.subsonic.SubsonicSong
import kotlinx.coroutines.flow.StateFlow

interface PlaybackController {
    val state: StateFlow<PlaybackState>

    fun play(song: SubsonicSong, queue: List<SubsonicSong>)

    fun togglePlayPause()

    fun skipToNext()

    fun skipToPrevious()

    fun seekTo(positionMs: Long)

    fun currentPositionMs(): Long = state.value.positionMs

    fun stopAndClear()
}
