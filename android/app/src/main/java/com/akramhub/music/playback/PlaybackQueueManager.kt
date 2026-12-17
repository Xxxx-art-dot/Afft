package com.akramhub.music.playback

import com.akramhub.music.subsonic.SubsonicSong

const val DEFAULT_RESTART_THRESHOLD_MS = 3_000L

data class QueueState(val items: List<SubsonicSong> = emptyList(), val currentIndex: Int = -1) {
    val currentSong: SubsonicSong?
        get() = items.getOrNull(currentIndex)

    val hasNext: Boolean
        get() = currentIndex in 0 until items.lastIndex

    val hasPrevious: Boolean
        get() = currentIndex in 1..items.lastIndex
}

sealed interface PreviousTrackAction {
    data object None : PreviousTrackAction

    data object Restart : PreviousTrackAction

    data class MoveTo(val index: Int) : PreviousTrackAction
}

class PlaybackQueueManager {
    var state: QueueState = QueueState()
        private set

    fun setQueue(selected: SubsonicSong, queue: List<SubsonicSong>): QueueState {
        val normalized = if (queue.isEmpty()) listOf(selected) else queue.toList()
        val existingIndex = normalized.indexOfFirst { it.id == selected.id }
        val updated = if (existingIndex >= 0) {
            QueueState(items = normalized, currentIndex = existingIndex)
        } else {
            QueueState(items = listOf(selected) + normalized, currentIndex = 0)
        }
        state = updated
        return updated
    }

    fun moveToIndex(index: Int): QueueState {
        if (index !in state.items.indices) return state
        state = state.copy(currentIndex = index)
        return state
    }

    fun next(): QueueState {
        if (!state.hasNext) return state
        return moveToIndex(state.currentIndex + 1)
    }

    fun previous(): QueueState {
        if (!state.hasPrevious) return state
        return moveToIndex(state.currentIndex - 1)
    }

    fun previousAction(
        positionMs: Long,
        restartThresholdMs: Long = DEFAULT_RESTART_THRESHOLD_MS
    ): PreviousTrackAction {
        if (state.currentSong == null) return PreviousTrackAction.None
        if (positionMs > restartThresholdMs || !state.hasPrevious) {
            return PreviousTrackAction.Restart
        }
        return PreviousTrackAction.MoveTo(state.currentIndex - 1)
    }

    fun clear(): QueueState {
        state = QueueState()
        return state
    }
}
