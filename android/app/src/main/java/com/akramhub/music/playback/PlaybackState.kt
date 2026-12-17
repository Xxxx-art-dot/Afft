package com.akramhub.music.playback

import com.akramhub.music.subsonic.SubsonicSong

private const val MILLIS_PER_SECOND = 1_000L

data class PlaybackState(
    val queue: List<SubsonicSong> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
) {
    val currentSong: SubsonicSong?
        get() = queue.getOrNull(currentIndex)

    val hasNext: Boolean
        get() = currentIndex in 0 until queue.lastIndex

    val hasPrevious: Boolean
        get() = currentIndex in 1..queue.lastIndex

    val isActive: Boolean
        get() = currentSong != null
}

fun effectiveDurationMs(reportedDurationMs: Long, songDurationSeconds: Int): Long {
    if (reportedDurationMs > 0L) return reportedDurationMs
    return songDurationSeconds.coerceAtLeast(0) * MILLIS_PER_SECOND
}

fun clampSeekPositionMs(positionMs: Long, durationMs: Long): Long {
    if (durationMs <= 0L) return positionMs.coerceAtLeast(0L)
    return positionMs.coerceIn(0L, durationMs)
}

fun playbackProgressFraction(positionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L) return 0f
    return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}
