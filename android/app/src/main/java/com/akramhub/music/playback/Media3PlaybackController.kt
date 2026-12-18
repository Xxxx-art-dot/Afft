package com.akramhub.music.playback

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.akramhub.music.subsonic.SubsonicSong
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val PROGRESS_POLL_INTERVAL_MS = 500L

@Singleton
class Media3PlaybackController @Inject constructor(@ApplicationContext context: Context) :
    PlaybackController {
    private val appContext = context.applicationContext
    private val queueManager = PlaybackQueueManager()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingAction: ((MediaController) -> Unit)? = null
    private var progressJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromPlayer(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            updateProgressPolling(false)
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = formatPlaybackError(error.errorCode)
                )
            }
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (this@Media3PlaybackController.controller === controller) {
                controller.removeListener(playerListener)
                this@Media3PlaybackController.controller = null
                controllerFuture = null
            }
            updateProgressPolling(false)
            _state.update { it.copy(isPlaying = false, isBuffering = false) }
        }
    }

    override fun play(song: SubsonicSong, queue: List<SubsonicSong>) {
        scope.launch {
            val updated = queueManager.setQueue(song, queue)
            startQueue(updated, startPositionMs = 0L)
        }
    }

    override fun togglePlayPause() {
        scope.launch {
            val active = controller
            if (active == null || !active.isConnected) {
                val current = queueManager.state
                if (current.currentSong != null) {
                    startQueue(current, startPositionMs = _state.value.positionMs)
                }
                return@launch
            }
            if (active.isPlaying) {
                active.pause()
            } else {
                if (active.playbackState == Player.STATE_ENDED) {
                    active.seekTo(0L)
                }
                active.prepare()
                active.play()
            }
        }
    }

    override fun skipToNext() {
        scope.launch {
            runWithController(connectIfNeeded = false) { player ->
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.play()
                }
            }
        }
    }

    override fun skipToPrevious() {
        scope.launch {
            runWithController(connectIfNeeded = false) { player ->
                when (val action = queueManager.previousAction(player.currentPosition)) {
                    is PreviousTrackAction.None -> return@runWithController
                    is PreviousTrackAction.Restart -> {
                        player.seekTo(0L)
                        _state.update { it.copy(positionMs = 0L) }
                    }
                    is PreviousTrackAction.MoveTo -> {
                        queueManager.moveToIndex(action.index)
                        if (player.hasPreviousMediaItem()) {
                            player.seekToPreviousMediaItem()
                        } else {
                            player.seekTo(action.index, 0L)
                        }
                        _state.update { it.copy(currentIndex = action.index, positionMs = 0L) }
                    }
                }
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        scope.launch {
            runWithController(connectIfNeeded = false) { player ->
                val song = queueManager.state.currentSong
                val duration = effectiveDurationMs(player.duration, song?.durationSeconds ?: 0)
                val target = clampSeekPositionMs(positionMs, duration)
                player.seekTo(target)
                _state.update { it.copy(positionMs = target) }
            }
        }
    }

    override fun currentPositionMs(): Long {
        val active = controller ?: return _state.value.positionMs
        if (!active.isConnected || Looper.myLooper() != Looper.getMainLooper()) {
            return _state.value.positionMs
        }
        val song = queueManager.state.currentSong
        val duration = effectiveDurationMs(active.duration, song?.durationSeconds ?: 0)
        return clampSeekPositionMs(active.currentPosition, duration)
    }

    override fun stopAndClear() {
        scope.launch {
            pendingAction = null
            updateProgressPolling(false)
            queueManager.clear()
            val active = controller
            controller = null
            active?.removeListener(playerListener)
            if (active != null && active.isConnected) {
                active.stop()
                active.clearMediaItems()
            }
            val future = controllerFuture
            controllerFuture = null
            if (future != null) {
                MediaController.releaseFuture(future)
            }
            _state.value = PlaybackState()
        }
    }

    private fun startQueue(queueState: QueueState, startPositionMs: Long) {
        val currentSong = queueState.currentSong ?: return
        val initialDurationMs = effectiveDurationMs(0L, currentSong.durationSeconds)
        val safePositionMs = clampSeekPositionMs(startPositionMs, initialDurationMs)
        _state.value = PlaybackState(
            queue = queueState.items,
            currentIndex = queueState.currentIndex,
            isPlaying = false,
            isBuffering = true,
            positionMs = safePositionMs,
            durationMs = initialDurationMs,
            errorMessage = null
        )
        val mediaItems = queueState.items.map { it.toMediaItem() }
        val startIndex = queueState.currentIndex
        runWithController(connectIfNeeded = true) { player ->
            player.setMediaItems(mediaItems, startIndex, safePositionMs)
            player.prepare()
            player.play()
        }
    }

    private fun runWithController(connectIfNeeded: Boolean, action: (MediaController) -> Unit) {
        val active = controller
        if (active != null && active.isConnected) {
            action(active)
            return
        }
        if (!connectIfNeeded) return
        pendingAction = action
        ensureControllerConnecting()
    }

    private fun ensureControllerConnecting() {
        val existing = controllerFuture
        if (existing != null && !existing.isCancelled && !existing.isDone) return
        if (existing != null) {
            controller?.removeListener(playerListener)
            controller = null
            MediaController.releaseFuture(existing)
            controllerFuture = null
        }
        val component = ComponentName(appContext, PlaybackService::class.java)
        val token = SessionToken(appContext, component)
        val future = MediaController.Builder(appContext, token)
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture = future
        val listener = Runnable { onControllerReady(future) }
        future.addListener(listener, ContextCompat.getMainExecutor(appContext))
    }

    private fun onControllerReady(future: ListenableFuture<MediaController>) {
        if (controllerFuture !== future) {
            MediaController.releaseFuture(future)
            return
        }
        val connected = try {
            future.get()
        } catch (_: CancellationException) {
            controllerFuture = null
            return
        } catch (_: Exception) {
            controllerFuture = null
            pendingAction = null
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = "Unable to connect to playback service"
                )
            }
            return
        }
        controller = connected
        connected.addListener(playerListener)
        val action = pendingAction
        pendingAction = null
        if (action != null) {
            action(connected)
        } else {
            syncFromPlayer(connected)
        }
    }

    private fun syncFromPlayer(player: Player) {
        val mediaIndex = player.currentMediaItemIndex
        val mediaCount = player.mediaItemCount
        if (mediaCount == 0 && queueManager.state.items.isEmpty()) {
            _state.update {
                it.copy(isPlaying = false, isBuffering = false, positionMs = 0L, durationMs = 0L)
            }
            updateProgressPolling(false)
            return
        }
        val expectedItem = queueManager.state.items.getOrNull(mediaIndex)
        val currentMediaId = player.currentMediaItem?.mediaId
        val matchesQueue = mediaCount > 0 &&
            currentMediaId != null &&
            expectedItem?.id == currentMediaId
        val queueState = if (matchesQueue) {
            queueManager.moveToIndex(mediaIndex)
        } else {
            queueManager.state
        }
        val currentSong = queueState.currentSong
        val duration = effectiveDurationMs(player.duration, currentSong?.durationSeconds ?: 0)
        val position = clampSeekPositionMs(player.currentPosition, duration)
        val isBuffering = player.playbackState == Player.STATE_BUFFERING
        val isPlaying = player.isPlaying
        val clearError = isPlaying || player.playbackState == Player.STATE_READY
        _state.update { previous ->
            previous.copy(
                queue = queueState.items,
                currentIndex = queueState.currentIndex,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                positionMs = position,
                durationMs = duration,
                errorMessage = if (clearError) null else previous.errorMessage
            )
        }
        updateProgressPolling(isPlaying)
    }

    private fun updateProgressPolling(isPlaying: Boolean) {
        if (isPlaying) {
            if (progressJob?.isActive == true) return
            progressJob = scope.launch {
                while (isActive) {
                    val active = controller
                    if (active == null || !active.isConnected || !active.isPlaying) break
                    val song = queueManager.state.currentSong
                    val duration = effectiveDurationMs(active.duration, song?.durationSeconds ?: 0)
                    val position = clampSeekPositionMs(active.currentPosition, duration)
                    _state.update { it.copy(positionMs = position, durationMs = duration) }
                    delay(PROGRESS_POLL_INTERVAL_MS)
                }
            }
        } else {
            progressJob?.cancel()
            progressJob = null
        }
    }
}

private fun SubsonicSong.toMediaItem(): MediaItem {
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(metadata)
        .build()
}

private fun formatPlaybackError(errorCode: Int): String = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "Network connection failed"
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Network connection timed out"
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Server returned an error"
    else -> "Playback failed"
}
