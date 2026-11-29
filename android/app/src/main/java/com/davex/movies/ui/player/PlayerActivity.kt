package com.davex.movies.ui.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.davex.movies.data.AppGraph
import com.davex.movies.data.engine.EnginePlayback
import com.davex.movies.data.engine.MovieBoxEngine
import com.davex.movies.data.local.ContinueWatchingEntry
import com.davex.movies.data.model.CaptionTrack
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.ui.theme.DavexPrimary
import com.davex.movies.ui.theme.DavexTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen video player (Media3/ExoPlayer):
 *  - subject mode: resolves the stream on-device via MovieBoxEngine
 *    (no API fallback), quality switch from the engine's streams,
 *    engine subtitles, resume position + Continue Watching
 *    bookkeeping. Live mode still resolves via the API.
 *  - direct mode: plays a URL as-is (live channels, sports streams,
 *    downloaded files, music videos).
 * PiP is supported via the PiP button / leaving the activity.
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBJECT_ID = "subject_id"
        private const val EXTRA_SEASON = "season"
        private const val EXTRA_EPISODE = "episode"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_POSTER = "poster"

        fun forSubject(
            context: Context,
            subjectId: String,
            title: String,
            posterUrl: String? = null,
            season: Int? = null,
            episode: Int? = null,
            kind: String = "auto",
        ): Intent = Intent(context, PlayerActivity::class.java).apply {
            putExtra(EXTRA_SUBJECT_ID, subjectId)
            putExtra(EXTRA_TITLE, title)
            posterUrl?.let { putExtra(EXTRA_POSTER, it) }
            season?.let { putExtra(EXTRA_SEASON, it) }
            episode?.let { putExtra(EXTRA_EPISODE, it) }
            putExtra(EXTRA_KIND, kind)
        }

        fun forUrl(context: Context, url: String, title: String): Intent =
            Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
            }
    }

    private var player: ExoPlayer? = null
    private var inPip by mutableStateOf(false)

    private val subjectId: String? get() = intent.getStringExtra(EXTRA_SUBJECT_ID)
    private val season: Int? get() = if (intent.hasExtra(EXTRA_SEASON)) intent.getIntExtra(EXTRA_SEASON, 1) else null
    private val episode: Int? get() = if (intent.hasExtra(EXTRA_EPISODE)) intent.getIntExtra(EXTRA_EPISODE, 1) else null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val directUrl = intent.getStringExtra(EXTRA_URL)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "DavexMovies"
        val kind = intent.getStringExtra(EXTRA_KIND) ?: "auto"

        setContent {
            DavexTheme {
                PlayerScreen(
                    title = title,
                    directUrl = directUrl,
                    subjectId = subjectId,
                    season = season,
                    episode = episode,
                    kind = kind,
                    inPip = inPip,
                    onPlayerCreated = { player = it },
                    onBack = { finish() },
                    onEnterPip = { enterPip() },
                    onToggleOrientation = { toggleOrientation() },
                )
            }
        }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    private fun toggleOrientation() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (!inPip) player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun saveProgress() {
        val id = subjectId ?: return
        val exo = player ?: return
        val duration = exo.duration
        val position = exo.currentPosition
        if (duration <= 0 || position <= 0) return
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        lifecycleScope.launch {
            runCatching {
                AppGraph.settings.saveProgress(
                    ContinueWatchingEntry(
                        subjectId = id,
                        title = title,
                        posterUrl = intent.getStringExtra(EXTRA_POSTER),
                        season = season,
                        episode = episode,
                        positionMs = position,
                        durationMs = duration,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        }
    }
}

@Composable
private fun PlayerScreen(
    title: String,
    directUrl: String?,
    subjectId: String?,
    season: Int?,
    episode: Int?,
    kind: String,
    inPip: Boolean,
    onPlayerCreated: (ExoPlayer) -> Unit,
    onBack: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleOrientation: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember { NetworkGraph.repository }
    val engine = remember { MovieBoxEngine(context) }
    val player = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(EnginePlayback.mediaSourceFactory(context))
            .build().also(onPlayerCreated)
    }

    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var qualities by remember { mutableStateOf<List<Int>>(emptyList()) }
    var currentQuality by remember { mutableStateOf<Int?>(null) }
    var engineResult by remember { mutableStateOf<MovieBoxEngine.EngineResult?>(null) }
    var engineTried by remember { mutableStateOf(false) }
    var captionTracks by remember { mutableStateOf<List<CaptionTrack>>(emptyList()) }
    var qualityMenu by remember { mutableStateOf(false) }
    var captionMenu by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }

    // ── Custom controller state (mirrors the web VideoPlayer) ──────────
    var controlsVisible by remember { mutableStateOf(true) }
    var controlsStamp by remember { mutableStateOf(0) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var scrubPosition by remember { mutableStateOf<Long?>(null) }
    var muted by remember { mutableStateOf(false) }
    var savedVolume by remember { mutableFloatStateOf(1f) }
    var speed by remember { mutableFloatStateOf(1f) }
    var speedMenu by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var skipFeedback by remember { mutableStateOf<String?>(null) }

    fun showControls() {
        controlsVisible = true
        controlsStamp++
    }

    fun togglePlayPause() {
        if (player.isPlaying) player.pause() else player.play()
        showControls()
    }

    fun skipBy(deltaMs: Long) {
        val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + deltaMs).coerceIn(0L, duration))
        skipFeedback = if (deltaMs < 0) "left" else "right"
        showControls()
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) loading = false
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                // Like the web: controls stay up while paused.
                if (!playing) controlsVisible = true
            }

            override fun onPlayerError(playerError: androidx.media3.common.PlaybackException) {
                loading = false
                error = playerError.message ?: "Playback failed"
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    // Position/buffer poll for the seek bar and time labels.
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0)
            durationMs = player.duration.takeIf { it > 0 } ?: 0L
            bufferedMs = player.bufferedPosition.coerceAtLeast(0)
            delay(500)
        }
    }

    // Auto-hide while playing (web behaviour, ~3.5s); any interaction
    // bumps controlsStamp and restarts the countdown.
    LaunchedEffect(controlsVisible, isPlaying, locked, controlsStamp, qualityMenu, captionMenu, speedMenu) {
        if (controlsVisible && isPlaying && !locked && !qualityMenu && !captionMenu && !speedMenu) {
            delay(3500)
            controlsVisible = false
        }
    }

    LaunchedEffect(skipFeedback) {
        if (skipFeedback != null) {
            delay(650)
            skipFeedback = null
        }
    }

    LaunchedEffect(subjectId, directUrl, currentQuality, reloadKey) {
        loading = true
        error = null
        runCatching {
            if (directUrl != null) {
                EnginePlayback.setCookie(null)
                player.setMediaItem(MediaItem.fromUri(Uri.parse(directUrl)))
                player.prepare()
                player.play()
            } else if (subjectId != null) {
                // On-device engine ONLY: the phone resolves the stream
                // directly from MovieBox (its own connection is served,
                // the server's is walled). There is no API fallback —
                // a failed resolution shows an error with Retry.
                if (kind != "live" && !engineTried) {
                    engineTried = true
                    runCatching {
                        engine.resolveStreams(subjectId, season ?: 0, episode ?: 0)
                    }.onSuccess { result ->
                        if (result.streams.isNotEmpty()) engineResult = result
                    }
                }
                val resolved = if (kind == "live") null else engineResult
                val resumeAt = if (reloadKey == 0) {
                    runCatching { AppGraph.settings.savedPosition(subjectId, season, episode) }.getOrDefault(0L)
                } else {
                    player.currentPosition
                }
                val itemBuilder: MediaItem.Builder
                if (resolved != null) {
                    val resolutions = resolved.streams.map { it.resolution }
                        .filter { it > 0 }.distinct().sortedDescending()
                    qualities = resolutions
                    val selected = currentQuality ?: resolutions.firstOrNull()
                        ?: resolved.streams.maxOfOrNull { it.resolution } ?: 0
                    if (currentQuality == null) currentQuality = selected
                    val stream = resolved.streams.firstOrNull { it.resolution == selected }
                        ?: resolved.streams.filter { it.resolution <= selected }
                            .maxByOrNull { it.resolution }
                        ?: resolved.streams.maxByOrNull { it.resolution }
                        ?: resolved.streams.first()
                    EnginePlayback.setCookie(
                        stream.signCookie.ifBlank { resolved.signCookie }.ifBlank { null }
                    )
                    if (captionTracks.isEmpty() && resolved.subtitles.isNotEmpty()) {
                        captionTracks = resolved.subtitles.map { sub ->
                            CaptionTrack(
                                label = sub.label.ifBlank { sub.lang.ifBlank { "Subtitle" } },
                                language = sub.lang.ifBlank { null },
                                url = sub.url,
                            )
                        }
                    }
                    itemBuilder = MediaItem.Builder().setUri(Uri.parse(stream.url))
                } else if (kind == "live") {
                    EnginePlayback.setCookie(null)
                    val info = repository.livePlayInfo(subjectId)
                    qualities = info.availableQualities
                    if (currentQuality == null) currentQuality = info.resolution
                    itemBuilder = MediaItem.Builder().setUri(Uri.parse(info.url))
                } else {
                    // Engine-only playback: the API /play path is walled
                    // and only stalls into a timeout, so a failed engine
                    // resolution surfaces as an error the user can retry.
                    throw IllegalStateException("Could not load the stream. Check your connection and retry.")
                }
                if (captionTracks.isEmpty() && kind != "live") {
                    captionTracks = runCatching {
                        repository.captions(subjectId, season, episode)
                    }.getOrDefault(emptyList())
                }
                val subtitleConfigurations = captionTracks.map { track ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url))
                        .setMimeType(
                            if (track.url.contains(".srt", ignoreCase = true)) {
                                MimeTypes.APPLICATION_SUBRIP
                            } else {
                                MimeTypes.TEXT_VTT
                            }
                        )
                        .setLanguage(track.language)
                        .setLabel(track.label)
                        .build()
                }
                if (subtitleConfigurations.isNotEmpty()) {
                    itemBuilder.setSubtitleConfigurations(subtitleConfigurations)
                }
                player.setMediaItem(itemBuilder.build(), resumeAt)
                player.prepare()
                player.play()
            }
        }.onFailure {
            loading = false
            error = it.message ?: "Could not load the stream"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    // The Compose overlay below is the controller (same
                    // control set/look as the web player); the stock
                    // Media3 controller stays off.
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPip) {
            // ── Gesture layer: tap toggles the controls, double-tap on
            // the left/right thirds seeks -/+10s (web behaviour). ──────
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(player) {
                        detectTapGestures(
                            onTap = {
                                if (!locked) {
                                    if (controlsVisible) controlsVisible = false else showControls()
                                }
                            },
                            onDoubleTap = { offset ->
                                if (!locked) {
                                    when {
                                        offset.x < size.width / 3f -> skipBy(-10_000)
                                        offset.x > size.width * 2f / 3f -> skipBy(10_000)
                                        else -> togglePlayPause()
                                    }
                                }
                            },
                        )
                    },
            )

            // ── Skip feedback flash (-10s / +10s on the tapped side). ───
            if (skipFeedback != null) {
                Box(
                    modifier = Modifier
                        .align(if (skipFeedback == "left") Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 40.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = if (skipFeedback == "left") "-10s" else "+10s",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (locked) {
                // Locked: everything hides except the unlock button.
                IconButton(
                    onClick = { locked = false; showControls() },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape),
                ) {
                    Icon(Icons.Filled.LockOpen, contentDescription = "Unlock", tint = Color.White)
                }
            }

            if (controlsVisible && !locked) {
            // ── Top bar over a gradient scrim (kept from before: back,
            // title, quality, subtitles, rotate, PiP). ─────────────────
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)
                        )
                    ),
            ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (qualities.size > 1) {
                    Box {
                        IconButton(onClick = { qualityMenu = true }) {
                            Icon(Icons.Filled.HighQuality, contentDescription = "Quality", tint = Color.White)
                        }
                        DropdownMenu(expanded = qualityMenu, onDismissRequest = { qualityMenu = false }) {
                            qualities.forEach { quality ->
                                DropdownMenuItem(
                                    text = { Text(if (quality == currentQuality) "${quality}p ✓" else "${quality}p") },
                                    onClick = {
                                        qualityMenu = false
                                        if (quality != currentQuality) {
                                            currentQuality = quality
                                            reloadKey++
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                if (captionTracks.isNotEmpty()) {
                    Box {
                        IconButton(onClick = { captionMenu = true }) {
                            Icon(Icons.Filled.ClosedCaption, contentDescription = "Subtitles", tint = Color.White)
                        }
                        DropdownMenu(expanded = captionMenu, onDismissRequest = { captionMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Off") },
                                onClick = {
                                    captionMenu = false
                                    player.trackSelectionParameters = player.trackSelectionParameters
                                        .buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                                },
                            )
                            captionTracks.forEachIndexed { index, track ->
                                DropdownMenuItem(
                                    text = { Text(track.label) },
                                    onClick = {
                                        captionMenu = false
                                        selectSubtitleTrack(player, index)
                                    },
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = onToggleOrientation) {
                    Icon(Icons.Filled.ScreenRotation, contentDescription = "Rotate", tint = Color.White)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    IconButton(onClick = onEnterPip) {
                        Icon(Icons.Filled.PictureInPictureAlt, contentDescription = "Picture in picture", tint = Color.White)
                    }
                }
            }
            }

            // ── Centre row: -10s, big play/pause, +10s. ────────────────
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                IconButton(
                    onClick = { skipBy(-10_000) },
                    modifier = Modifier
                        .size(52.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(
                        Icons.Filled.Replay10,
                        contentDescription = "Back 10 seconds",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(
                    onClick = { togglePlayPause() },
                    modifier = Modifier
                        .size(76.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.White,
                        modifier = Modifier.size(46.dp),
                    )
                }
                IconButton(
                    onClick = { skipBy(10_000) },
                    modifier = Modifier
                        .size(52.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    Icon(
                        Icons.Filled.Forward10,
                        contentDescription = "Forward 10 seconds",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }

            // ── Bottom bar over a gradient scrim: seek slider with
            // buffered indication + time labels, then the web's second
            // row (play/pause, mute, speed, lock). Rotate already lives
            // in the top bar. ───────────────────────────────────────────
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
                        )
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = formatTime(scrubPosition ?: positionMs),
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center,
                        ) {
                            // Buffered track behind the (transparent)
                            // inactive side of the slider.
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .background(Color.White.copy(alpha = 0.18f)),
                            )
                            if (durationMs > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .fillMaxWidth((bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f))
                                        .height(3.dp)
                                        .background(Color.White.copy(alpha = 0.4f)),
                                )
                            }
                            Slider(
                                value = (scrubPosition ?: positionMs).toFloat(),
                                onValueChange = { value ->
                                    scrubPosition = value.toLong()
                                    showControls()
                                },
                                onValueChangeFinished = {
                                    scrubPosition?.let { player.seekTo(it) }
                                    scrubPosition = null
                                },
                                valueRange = 0f..maxOf(durationMs, 1L).toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = DavexPrimary,
                                    activeTrackColor = DavexPrimary,
                                    inactiveTrackColor = Color.Transparent,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            text = formatTime(durationMs),
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { togglePlayPause() }) {
                            Icon(
                                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.White,
                            )
                        }
                        IconButton(
                            onClick = {
                                if (muted) {
                                    player.volume = savedVolume
                                    muted = false
                                } else {
                                    savedVolume = if (player.volume > 0f) player.volume else 1f
                                    player.volume = 0f
                                    muted = true
                                }
                                showControls()
                            },
                        ) {
                            Icon(
                                if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                contentDescription = if (muted) "Unmute" else "Mute",
                                tint = Color.White,
                            )
                        }
                        Box {
                            IconButton(onClick = { speedMenu = true; showControls() }) {
                                Icon(Icons.Filled.Speed, contentDescription = "Playback speed", tint = Color.White)
                            }
                            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (rate == speed) {
                                                    "${trimSpeed(rate)}× ✓"
                                                } else {
                                                    "${trimSpeed(rate)}×"
                                                }
                                            )
                                        },
                                        onClick = {
                                            speedMenu = false
                                            speed = rate
                                            player.setPlaybackSpeed(rate)
                                            showControls()
                                        },
                                    )
                                }
                            }
                        }
                        Text(
                            text = "${trimSpeed(speed)}×",
                            color = Color.White,
                            fontSize = 12.sp,
                        )
                        Box(modifier = Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                locked = true
                                controlsVisible = false
                            },
                        ) {
                            Icon(Icons.Filled.Lock, contentDescription = "Lock controls", tint = Color.White)
                        }
                    }
                }
            }
            }
        }

        if (loading && error == null) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        if (error != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = error!!, color = Color.White)
                Button(onClick = { engineTried = false; reloadKey++ }) { Text("Retry") }
            }
        }
    }
}

/** "1:23:45" / "3:45" style label for the seek bar (web format). */
private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSec = ms / 1000
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** "1" / "1.25" / "0.5" — no trailing ".0" on whole speeds. */
private fun trimSpeed(rate: Float): String =
    if (rate == rate.toLong().toFloat()) rate.toLong().toString() else rate.toString()

/** Point ExoPlayer at the [index]-th text track group from /captions. */
private fun selectSubtitleTrack(player: ExoPlayer, index: Int) {
    val textGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val group = textGroups.getOrNull(index) ?: textGroups.firstOrNull() ?: return
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        .build()
}
