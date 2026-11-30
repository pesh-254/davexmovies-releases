package com.davex.movies.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.davex.movies.data.AppGraph
import com.davex.movies.data.engine.EngineDiagnostics
import com.davex.movies.data.engine.EnginePlayback
import com.davex.movies.data.engine.MovieBoxEngine
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MusicUiState(
    val current: MusicTrack? = null,
    val queue: List<MusicTrack> = emptyList(),
    val upNext: List<MusicTrack> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val videoMode: Boolean = false,
    /** Last playback failure, shown to the user with a retry action.
     *  Set by onPlayerError; cleared when a new play starts or the
     *  player reaches READY — the UI must never imply a track is
     *  playing when it actually errored. */
    val playbackError: String? = null,
)

/**
 * UI-side handle on the PlaybackService's player (via MediaController).
 * YouTube Music tracks are Davex API gateway URLs and are queued whole;
 * legacy native MovieBox subjects are resolved on demand by subject ID
 * to preserve their per-stream cookies.
 */
object MusicController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var appContext: Context? = null
    private var positionJob: Job? = null
    // Auto-recovery bookkeeping (v2.1.8): the gateway can answer a
    // cold track with HTTP 200 and zero bytes, which leaves the
    // player buffering at 0:00 forever without an error. One silent
    // retry per media item with the alternate gateway format
    // (mp4 <-> mp3) runs before any error is surfaced.
    private var autoRetriedMediaId: String? = null
    private var bufferingSinceMs: Long = 0L
    private var activeQueueIndex = 0

    private val _state = MutableStateFlow(MusicUiState())
    val state: StateFlow<MusicUiState> = _state.asStateFlow()

    /** The underlying player for video rendering in the full player. */
    val player: Player? get() = controller

    fun connect(context: Context) {
        appContext = context.applicationContext
        if (controller != null || controllerFuture != null) return
        val token = SessionToken(
            context.applicationContext,
            ComponentName(context.applicationContext, PlaybackService::class.java),
        )
        val future = MediaController.Builder(context.applicationContext, token).buildAsync()
        controllerFuture = future
        future.addListener({
            controller = runCatching { future.get() }.getOrNull()
            controller?.addListener(playerListener)
            syncFromPlayer()
            startPositionLoop()
        }, MoreExecutors.directExecutor())
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = syncFromPlayer()
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY && _state.value.playbackError != null) {
                _state.value = _state.value.copy(playbackError = null)
            }
            syncFromPlayer()
            if (state == Player.STATE_ENDED && _state.value.current?.source == MusicSource.NATIVE) next()
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            bufferingSinceMs = 0L
            if (_state.value.playbackError != null) {
                _state.value = _state.value.copy(playbackError = null)
            }
            syncFromPlayer()
            // The engine signCookie belongs to native tracks only; drop
            // it as soon as anything else takes over.
            val current = currentTrack()
            if (current != null && current.source != MusicSource.NATIVE) {
                EnginePlayback.setCookie(null)
            }
        }
        override fun onRepeatModeChanged(repeatMode: Int) = syncFromPlayer()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = syncFromPlayer()
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // Record WHERE it failed (gateway path + format), not just
            // the exception: audio vs video mode take different gateway
            // contracts, and the v2.1.6 log line could not tell them
            // apart. Then surface it — the UI shows this message with a
            // retry instead of leaving a false "playing" state up.
            val failed = _state.value.current
            val formatLabel = if (_state.value.videoMode) "mp4" else "mp3"
            val path = when {
                failed == null -> "unknown"
                failed.source == MusicSource.YTM ->
                    "music/ytm-stream/${failed.id} format=$formatLabel"

                else -> "engine-native subject=${failed.id}"
            }
            EngineDiagnostics.record(
                "music",
                "playback error ${error.errorCodeName} at $path: ${error.message}",
            )
            // One silent recovery attempt with the alternate gateway
            // format before the user ever sees an error.
            if (alternateFormatRetry("error ${error.errorCodeName}")) {
                syncFromPlayer()
                return
            }
            _state.value = _state.value.copy(
                playbackError = "Playback failed (${error.errorCodeName}). Check your connection and retry.",
            )
            syncFromPlayer()
        }
    }

    fun playQueue(tracks: List<MusicTrack>, startIndex: Int, video: Boolean = false) {
        if (controller == null || tracks.isEmpty()) return
        if (_state.value.playbackError != null) {
            _state.value = _state.value.copy(playbackError = null)
        }
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        val track = tracks[index]
        if (track.source != MusicSource.NATIVE) {
            // YouTube Music queue: every item is a Davex API gateway
            // URL, so the whole queue goes to the session player at
            // once and ExoPlayer advances on its own (autoplay-next),
            // like the website's player.
            activeQueueIndex = index
            _state.value = _state.value.copy(
                queue = tracks,
                upNext = tracks.drop(index + 1).take(12),
                videoMode = video,
            )
            EnginePlayback.setCookie(null)
            // A user-initiated play earns a fresh auto-retry budget.
            autoRetriedMediaId = null
            bufferingSinceMs = 0L
            val player = controller ?: return
            val items = tracks.map { item ->
                item.toMediaItem(video, MusicRepository.streamUrl(item.id, video))
            }
            player.setMediaItems(items, index, 0L)
            player.prepare()
            player.play()
            syncFromPlayer()
            if (tracks.size == 1) extendQueueWithRadio(track)
            return
        }
        if (tracks.any { it.source != MusicSource.NATIVE }) return
        activeQueueIndex = index
        _state.value = _state.value.copy(
            queue = tracks,
            upNext = tracks.drop(index + 1).take(12),
            videoMode = video,
        )
        scope.launch {
            val resolved = resolveNative(track.id) ?: return@launch
            val player = controller ?: return@launch
            EnginePlayback.setCookie(resolved.second)
            player.setMediaItem(track.toMediaItem(video, resolved.first))
            player.prepare()
            player.play()
            syncFromPlayer()
        }
    }

    /**
     * A single-track play gets its Up Next from Obito's radio queue
     * (/youtube/music/next), like the website's player: the songs are
     * appended to the session player's queue and the Up Next list.
     */
    private fun extendQueueWithRadio(track: MusicTrack) {
        scope.launch {
            val radio = runCatching { AppGraph.music.ytmNext(track.id) }
                .getOrDefault(emptyList())
                .filter { it.id != track.id && it.collection == null }
                .take(12)
            if (radio.isEmpty()) return@launch
            // Only extend if that single track is still the queue.
            val currentQueue = _state.value.queue
            if (currentQueue.size != 1 || currentQueue.first().id != track.id) return@launch
            val player = controller ?: return@launch
            player.addMediaItems(
                radio.map { item ->
                    item.toMediaItem(false, MusicRepository.streamUrl(item.id, false))
                }
            )
            _state.value = _state.value.copy(
                queue = currentQueue + radio,
                upNext = radio.take(12),
            )
        }
    }

    private fun loadQueueIndex(index: Int) {
        val current = _state.value
        if (index !in current.queue.indices) return
        if (current.queue[index].source == MusicSource.YTM) {
            // The session player already holds the whole YTM queue.
            activeQueueIndex = index
            controller?.seekTo(index, 0L)
            syncFromPlayer()
        } else {
            playQueue(current.queue, index, current.videoMode)
        }
    }

    /** Engine resolution for a native subject: (stream URL, signCookie). */
    private suspend fun resolveNative(subjectId: String): Pair<String, String?>? {
        val context = appContext ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val result = MovieBoxEngine(context).resolveStreams(subjectId)
                val stream = result.streams.maxByOrNull { it.resolution }
                    ?: result.streams.firstOrNull()
                if (stream == null) {
                    EngineDiagnostics.record("music", "native resolve returned no streams")
                    return@runCatching null
                }
                stream.url to stream.signCookie.ifBlank { result.signCookie }.ifBlank { null }
            }.onFailure {
                EngineDiagnostics.record(
                    "music",
                    "native resolve fail: ${it.javaClass.simpleName}: ${it.message}",
                )
            }.getOrNull()
        }
    }

    fun playSingle(track: MusicTrack) = playQueue(listOf(track), 0)

    /** Play a downloaded file (content:// URI) through the same session. */
    fun playLocalFile(uriString: String, title: String, artist: String) {
        val player = controller ?: return
        EnginePlayback.setCookie(null)
        val track = MusicTrack(
            id = uriString,
            title = title,
            artist = artist,
            source = MusicSource.YTM,
        )
        val item = MediaItem.Builder()
            .setMediaId("LOCAL:$uriString")
            .setUri(Uri.parse(uriString))
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(title).setArtist(artist).build()
            )
            .build()
        player.setMediaItem(item)
        player.prepare()
        player.play()
        _state.value = _state.value.copy(queue = listOf(track), upNext = emptyList(), videoMode = false)
        syncFromPlayer()
    }

    /** Re-run the failed item: YTM queues are rebuilt from the queue
     *  (fresh gateway URLs), native tracks re-resolve, anything else
     *  simply re-prepares. Wired to the error banner's Retry button. */
    fun retryCurrent() {
        val player = controller ?: return
        val queue = _state.value.queue
        val current = _state.value.current
        _state.value = _state.value.copy(playbackError = null)
        if (queue.isNotEmpty() && current != null) {
            val index = queue.indexOfFirst {
                it.id == current.id && it.source == current.source
            }
            playQueue(queue, if (index >= 0) index else 0, _state.value.videoMode)
        } else {
            player.prepare()
            player.play()
        }
        syncFromPlayer()
    }

    fun clearPlaybackError() {
        if (_state.value.playbackError != null) {
            _state.value = _state.value.copy(playbackError = null)
        }
    }

    /**
     * Silent one-shot recovery for a YTM gateway item: rebuild the
     * current media item with the ALTERNATE gateway format (an mp4
     * request retried as mp3, an mp3 request as mp4) and play on.
     * Returns false when the retry does not apply (native/local item)
     * or was already spent on this media item — the caller then
     * surfaces the error, and the manual Retry stays the final
     * fallback. Both attempts land in the diagnostics log.
     */
    private fun alternateFormatRetry(reason: String): Boolean {
        val player = controller ?: return false
        val track = _state.value.current ?: return false
        if (track.source != MusicSource.YTM) return false
        val mediaItem = player.currentMediaItem ?: return false
        val mediaId = mediaItem.mediaId
        // Downloaded files play from content:// URIs, not the gateway.
        if (mediaId.startsWith("LOCAL:") || track.id.startsWith("content://")) return false
        if (autoRetriedMediaId == mediaId) return false
        autoRetriedMediaId = mediaId
        bufferingSinceMs = 0L
        val alternateVideo = !_state.value.videoMode
        val alternateFormat = if (alternateVideo) "mp4" else "mp3"
        EngineDiagnostics.record(
            "music",
            "auto-retry format=$alternateFormat after $reason for music/ytm-stream/${track.id}",
        )
        val alternateUrl = MusicRepository.streamUrl(track.id, alternateVideo)
        player.replaceMediaItem(
            player.currentMediaItemIndex,
            track.toMediaItem(_state.value.videoMode, alternateUrl),
        )
        if (_state.value.playbackError != null) {
            _state.value = _state.value.copy(playbackError = null)
        }
        player.prepare()
        player.play()
        return true
    }

    fun togglePlayPause() {
        val player = controller ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun next() {
        if (_state.value.current?.source == MusicSource.NATIVE) {
            if (activeQueueIndex + 1 < _state.value.queue.size) loadQueueIndex(activeQueueIndex + 1)
        } else {
            controller?.seekToNextMediaItem()
        }
    }

    fun previous() {
        val player = controller ?: return
        if (_state.value.current?.source == MusicSource.NATIVE) {
            if (player.currentPosition > 3_000) player.seekTo(0)
            else if (activeQueueIndex > 0) loadQueueIndex(activeQueueIndex - 1)
        } else if (player.currentPosition > 3_000) {
            player.seekTo(0)
        } else {
            player.seekToPreviousMediaItem()
        }
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs)
    }

    fun playQueueIndex(index: Int) {
        loadQueueIndex(index)
    }

    fun toggleShuffle() {
        val player = controller ?: return
        player.shuffleModeEnabled = !player.shuffleModeEnabled
    }

    fun cycleRepeat() {
        val player = controller ?: return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Re-load the current track as a video item (music video playback). */
    fun switchToVideo() {
        val current = _state.value.current ?: return
        if (current.source == MusicSource.YTM) {
            val player = controller ?: return
            val position = player.currentPosition
            EnginePlayback.setCookie(null)
            player.setMediaItem(
                current.toMediaItem(
                    video = true,
                    overrideUrl = MusicRepository.streamUrl(current.id, video = true),
                ),
                position,
            )
            player.prepare()
            player.play()
            _state.value = _state.value.copy(videoMode = true)
            return
        }
        if (current.source != MusicSource.NATIVE) return
        val position = controller?.currentPosition ?: 0
        scope.launch {
            val resolved = resolveNative(current.id) ?: return@launch
            val player = controller ?: return@launch
            EnginePlayback.setCookie(resolved.second)
            player.setMediaItem(current.toMediaItem(video = true, overrideUrl = resolved.first), position)
            player.prepare()
            player.play()
            _state.value = _state.value.copy(videoMode = true)
        }
    }

    private fun currentTrack(): MusicTrack? {
        val player = controller ?: return null
        val item = player.currentMediaItem ?: return null
        val mediaId = item.mediaId
        val separator = mediaId.indexOf(':')
        if (separator <= 0) return null
        val source = runCatching { MusicSource.valueOf(mediaId.substring(0, separator)) }.getOrNull()
        // "LOCAL:<uri>" items carry the whole mediaId as their track id.
        val id = if (source == null) mediaId else mediaId.substring(separator + 1)
        return _state.value.queue.firstOrNull { it.id == id && (source == null || it.source == source) }
            ?: MusicTrack(
                id = id,
                title = item.mediaMetadata.title?.toString() ?: "Unknown",
                artist = item.mediaMetadata.artist?.toString() ?: "",
                thumbnail = item.mediaMetadata.artworkUri?.toString(),
                source = source ?: MusicSource.YTM,
            )
    }

    private fun syncFromPlayer() {
        val player = controller ?: return
        val queue = _state.value.queue
        val current = currentTrack()
        val index = player.currentMediaItemIndex
        _state.value = _state.value.copy(
            current = current,
            isPlaying = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it > 0 } ?: current?.durationSeconds?.times(1000L) ?: 0,
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            upNext = if (current?.source == MusicSource.NATIVE) {
                queue.drop(activeQueueIndex + 1).take(12)
            } else if (index >= 0 && index + 1 <= queue.size) {
                queue.drop(index + 1).take(12)
            } else {
                _state.value.upNext
            },
        )
    }

    private fun startPositionLoop() {
        positionJob?.cancel()
        positionJob = scope.launch {
            while (true) {
                delay(500)
                val player = controller ?: continue
                // Stall detection: a YTM item stuck BUFFERING at
                // position 0 for over 20s is the gateway's 200/empty
                // answer — no error will ever arrive, so run the same
                // alternate-format retry the error path uses.
                val stalled = player.playbackState == Player.STATE_BUFFERING &&
                    player.playWhenReady &&
                    player.currentPosition <= 0L &&
                    _state.value.current?.source == MusicSource.YTM
                if (stalled) {
                    if (bufferingSinceMs == 0L) {
                        bufferingSinceMs = SystemClock.elapsedRealtime()
                    } else if (SystemClock.elapsedRealtime() - bufferingSinceMs > 20_000) {
                        bufferingSinceMs = 0L
                        EngineDiagnostics.record(
                            "music",
                            "stall>20s at position 0 for music/ytm-stream/${_state.value.current?.id}",
                        )
                        alternateFormatRetry("stall>20s")
                    }
                } else if (bufferingSinceMs != 0L) {
                    bufferingSinceMs = 0L
                }
                if (player.isPlaying) {
                    _state.value = _state.value.copy(
                        positionMs = player.currentPosition.coerceAtLeast(0),
                        durationMs = player.duration.takeIf { it > 0 } ?: _state.value.durationMs,
                    )
                }
            }
        }
    }

    private fun MusicTrack.toMediaItem(video: Boolean, overrideUrl: String): MediaItem {
        return MediaItem.Builder()
            .setMediaId("${source.name}:$id")
            .setUri(Uri.parse(overrideUrl))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setArtworkUri(thumbnail?.let { Uri.parse(it) })
                    .build()
            )
            .build()
    }
}
