package com.davex.movies.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.davex.movies.data.AppGraph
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
)

/**
 * UI-side handle on the PlaybackService's player (via MediaController).
 * Owns the queue + Up Next radio logic, exactly like the website's
 * MusicPlayerContext: starting a song loads its radio mix behind it so
 * playback never dead-ends.
 */
object MusicController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var appContext: Context? = null
    private var positionJob: Job? = null
    private var radioSeedId: String? = null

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
        override fun onPlaybackStateChanged(state: Int) = syncFromPlayer()
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncFromPlayer()
            // The engine signCookie belongs to native tracks only; drop
            // it as soon as anything else takes over.
            val current = currentTrack()
            if (current != null && current.source != MusicSource.NATIVE) {
                EnginePlayback.setCookie(null)
            }
            maybeExtendWithRadio()
        }
        override fun onRepeatModeChanged(repeatMode: Int) = syncFromPlayer()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = syncFromPlayer()
    }

    fun playQueue(tracks: List<MusicTrack>, startIndex: Int, video: Boolean = false) {
        if (controller == null || tracks.isEmpty()) return
        val startTrack = tracks.getOrNull(startIndex)
        if (startTrack != null && startTrack.source == MusicSource.NATIVE) {
            // Native tracks resolve through the on-device engine first;
            // on any failure the API stream URLs below are used as-is.
            scope.launch {
                val resolved = resolveNative(startTrack.id)
                if (controller == null) return@launch
                if (resolved != null) {
                    EnginePlayback.setCookie(resolved.second)
                    val items = tracks.mapIndexed { index, track ->
                        if (index == startIndex) track.toMediaItem(video, resolved.first)
                        else track.toMediaItem(video)
                    }
                    startPlayback(tracks, startIndex, video, items)
                } else {
                    EnginePlayback.setCookie(null)
                    startPlayback(tracks, startIndex, video, tracks.map { it.toMediaItem(video) })
                }
            }
            return
        }
        EnginePlayback.setCookie(null)
        startPlayback(tracks, startIndex, video, tracks.map { it.toMediaItem(video) })
    }

    private fun startPlayback(
        tracks: List<MusicTrack>,
        startIndex: Int,
        video: Boolean,
        items: List<MediaItem>,
    ) {
        val player = controller ?: return
        radioSeedId = null
        player.setMediaItems(items, startIndex, 0L)
        player.prepare()
        player.play()
        _state.value = _state.value.copy(
            queue = tracks,
            upNext = emptyList(),
            videoMode = video,
        )
        syncFromPlayer()
        maybeExtendWithRadio(force = true)
    }

    /** Engine resolution for a native subject: (stream URL, signCookie). */
    private suspend fun resolveNative(subjectId: String): Pair<String, String?>? {
        val context = appContext ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val result = MovieBoxEngine(context).resolveStreams(subjectId)
                val stream = result.streams.maxByOrNull { it.resolution }
                    ?: result.streams.firstOrNull()
                    ?: return@runCatching null
                stream.url to stream.signCookie.ifBlank { result.signCookie }.ifBlank { null }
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
        radioSeedId = null
        player.setMediaItem(item)
        player.prepare()
        player.play()
        _state.value = _state.value.copy(queue = listOf(track), upNext = emptyList(), videoMode = false)
        syncFromPlayer()
    }

    fun togglePlayPause() {
        val player = controller ?: return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun next() {
        controller?.seekToNextMediaItem()
    }

    fun previous() {
        val player = controller ?: return
        if (player.currentPosition > 3_000) player.seekTo(0) else player.seekToPreviousMediaItem()
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs)
    }

    fun playQueueIndex(index: Int) {
        controller?.seekToDefaultPosition(index)
        controller?.play()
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
        val queue = _state.value.queue
        val index = queue.indexOfFirst { it.id == current.id && it.source == current.source }
        if (index < 0) return
        val position = controller?.currentPosition ?: 0
        if (current.source == MusicSource.NATIVE) {
            scope.launch {
                val resolved = resolveNative(current.id)
                val player = controller ?: return@launch
                val items = if (resolved != null) {
                    EnginePlayback.setCookie(resolved.second)
                    queue.mapIndexed { i, track ->
                        if (i == index) track.toMediaItem(video = true, overrideUrl = resolved.first)
                        else track.toMediaItem(video = true)
                    }
                } else {
                    EnginePlayback.setCookie(null)
                    queue.map { it.toMediaItem(video = true) }
                }
                player.setMediaItems(items, index, position)
                player.prepare()
                player.play()
                _state.value = _state.value.copy(videoMode = true)
            }
            return
        }
        val player = controller ?: return
        player.setMediaItems(queue.map { it.toMediaItem(video = true) }, index, position)
        player.prepare()
        player.play()
        _state.value = _state.value.copy(videoMode = true)
    }

    private fun maybeExtendWithRadio(force: Boolean = false) {
        val player = controller ?: return
        val current = currentTrack() ?: return
        if (current.source != MusicSource.YTM) return
        val remaining = player.mediaItemCount - player.currentMediaItemIndex
        if (!force && remaining > 2) return
        if (radioSeedId == current.id && !force) return
        radioSeedId = current.id
        scope.launch(Dispatchers.IO) {
            val radio = runCatching { AppGraph.music.radio(current.id) }.getOrDefault(emptyList())
            if (radio.isEmpty()) return@launch
            launch(Dispatchers.Main) {
                val existing = _state.value.queue.map { it.id }.toSet()
                val fresh = radio.filter { it.id !in existing }
                if (fresh.isEmpty()) return@launch
                controller?.addMediaItems(fresh.map { it.toMediaItem(_state.value.videoMode) })
                _state.value = _state.value.copy(
                    queue = _state.value.queue + fresh,
                    upNext = fresh,
                )
            }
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
            upNext = if (index >= 0 && index + 1 <= queue.size) {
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
                if (player.isPlaying) {
                    _state.value = _state.value.copy(
                        positionMs = player.currentPosition.coerceAtLeast(0),
                        durationMs = player.duration.takeIf { it > 0 } ?: _state.value.durationMs,
                    )
                }
            }
        }
    }

    private fun MusicTrack.toMediaItem(video: Boolean, overrideUrl: String? = null): MediaItem {
        val url = overrideUrl
            ?: if (video) MusicRepository.videoUrl(this) else MusicRepository.audioUrl(this)
        return MediaItem.Builder()
            .setMediaId("${source.name}:$id")
            .setUri(Uri.parse(url))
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
