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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.davex.movies.ui.theme.DavexTheme
import kotlinx.coroutines.launch

/**
 * Full-screen video player (Media3/ExoPlayer):
 *  - subject mode: resolves GET /play/{id}, quality switch from
 *    available_qualities, subtitles from GET /captions/{id}, resume
 *    position + Continue Watching bookkeeping.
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

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) loading = false
            }

            override fun onPlayerError(playerError: androidx.media3.common.PlaybackException) {
                loading = false
                error = playerError.message ?: "Playback failed"
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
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
                // On-device engine first: the phone resolves the stream
                // directly from MovieBox (its own connection is served,
                // the server's is walled). Any engine failure leaves
                // engineResult null and the API /play flow below runs
                // completely unchanged as the fallback.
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
                    EnginePlayback.setCookie(resolved.signCookie.ifBlank { null })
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
                } else {
                    EnginePlayback.setCookie(null)
                    val info = if (kind == "live") {
                        repository.livePlayInfo(subjectId)
                    } else {
                        repository.playInfo(subjectId, resolution = currentQuality, season = season, episode = episode, kind = kind)
                    }
                    qualities = info.availableQualities
                    if (currentQuality == null) currentQuality = info.resolution
                    itemBuilder = MediaItem.Builder().setUri(Uri.parse(info.url))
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
                    useController = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            update = { view -> view.useController = !inPip },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPip) {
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
                Button(onClick = { reloadKey++ }) { Text("Retry") }
            }
        }
    }
}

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
