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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.clip
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.davex.movies.data.AppGraph
import com.davex.movies.data.engine.BingrApi
import com.davex.movies.data.engine.EngineDiagnostics
import com.davex.movies.data.engine.EnginePlayback
import com.davex.movies.data.engine.MovieBoxEngine
import com.davex.movies.data.local.ContinueWatchingEntry
import com.davex.movies.data.model.TitleDetails
import com.davex.movies.data.model.Season
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.model.CaptionTrack
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.ui.theme.DavexPrimary
import com.davex.movies.ui.theme.DavexTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Full-screen video player (Media3/ExoPlayer):
 *  - subject mode: resolves the stream on-device via MovieBoxEngine,
 *    falling back to Bingr when MovieBox returns no streams,
 *    quality switch from the resolved streams, engine subtitles,
 *    resume position + Continue Watching bookkeeping. Live mode
 *    still resolves via the API.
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
    private var playbackSeason: Int? = null
    private var playbackEpisode: Int? = null

    private val subjectId: String? get() = intent.getStringExtra(EXTRA_SUBJECT_ID)
    private val season: Int? get() = if (intent.hasExtra(EXTRA_SEASON)) intent.getIntExtra(EXTRA_SEASON, 1) else null
    private val episode: Int? get() = if (intent.hasExtra(EXTRA_EPISODE)) intent.getIntExtra(EXTRA_EPISODE, 1) else null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val directUrl = intent.getStringExtra(EXTRA_URL)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "DavexMovies"
        val kind = intent.getStringExtra(EXTRA_KIND) ?: "auto"
        playbackSeason = season
        playbackEpisode = episode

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
                    onSelectionChanged = { selectedSeason, selectedEpisode ->
                        if (playbackSeason != selectedSeason || playbackEpisode != selectedEpisode) {
                            saveProgress()
                            playbackSeason = selectedSeason
                            playbackEpisode = selectedEpisode
                        }
                    },
                    onOpenSubject = { item ->
                        startActivity(
                            PlayerActivity.forSubject(
                                context = this@PlayerActivity,
                                subjectId = item.id,
                                title = item.title,
                                posterUrl = item.posterUrl,
                            ),
                        )
                    },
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
                        season = playbackSeason,
                        episode = playbackEpisode,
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
    onSelectionChanged: (Int?, Int?) -> Unit,
    onOpenSubject: (TitleItem) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val repository = remember { NetworkGraph.repository }
    val engine = remember { MovieBoxEngine(context) }
    val bingr = remember { BingrApi() }
    // Adults items resolve through Davex's API (/adults/stream), never
    // the on-device engine: Obito items carry "obito:" subject ids, and
    // anything launched from the Adults section arrives with
    // kind == "adults". Numeric MovieBox adult subjects (no prefix)
    // still resolve on-device like any other MovieBox title.
    val isObitoItem = subjectId?.startsWith("obito:") == true
    val isAdultsItem = isObitoItem || kind == "adults"
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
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
    var streamSource by remember { mutableStateOf<String?>(null) }
    var engineTried by remember { mutableStateOf(false) }
    var titleDetails by remember { mutableStateOf<TitleDetails?>(null) }
    var recommendations by remember { mutableStateOf<List<TitleItem>>(emptyList()) }
    var recommendationsLoading by remember { mutableStateOf(subjectId != null) }
    var selectedContentTab by remember { mutableStateOf(0) }
    var seasons by remember { mutableStateOf<List<Season>>(emptyList()) }
    var selectedSeasonNumber by remember { mutableStateOf(season ?: 0) }
    var selectedEpisodeNumber by remember { mutableStateOf(episode ?: 0) }
    var seasonsLoaded by remember { mutableStateOf(subjectId == null || kind == "live") }
    var preserveCurrentPosition by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var captionTracks by remember { mutableStateOf<List<CaptionTrack>>(emptyList()) }
    var audioTrackGroups by remember { mutableStateOf<List<Tracks.Group>>(emptyList()) }
    var textTrackGroups by remember { mutableStateOf<List<Tracks.Group>>(emptyList()) }
    var qualityMenu by remember { mutableStateOf(false) }
    var captionMenu by remember { mutableStateOf(false) }
    var audioMenu by remember { mutableStateOf(false) }
    var seasonMenu by remember { mutableStateOf(false) }
    var episodeMenu by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    val expandedPlayer = inPip || isFullscreen || isLandscape
    val selectedSeason = seasons.firstOrNull { it.number == selectedSeasonNumber }
    val availableEpisodes = selectedSeason?.episodes.orEmpty()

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

    fun selectEpisode(seasonNumber: Int, episodeNumber: Int) {
        val targetSeason = seasons.firstOrNull { it.number == seasonNumber } ?: return
        val targetEpisode = targetSeason.episodes.firstOrNull { it.number == episodeNumber } ?: return
        seasonMenu = false
        episodeMenu = false
        if (targetSeason.number == selectedSeasonNumber && targetEpisode.number == selectedEpisodeNumber) {
            showControls()
            return
        }

        onSelectionChanged(
            targetSeason.number.takeIf { it > 0 },
            targetEpisode.number.takeIf { it > 0 },
        )
        selectedSeasonNumber = targetSeason.number
        selectedEpisodeNumber = targetEpisode.number
        currentQuality = null
        qualities = emptyList()
        engineResult = null
        streamSource = null
        engineTried = false
        captionTracks = emptyList()
        audioTrackGroups = emptyList()
        textTrackGroups = emptyList()
        preserveCurrentPosition = false
        player.trackSelectionParameters = TrackSelectionParameters.DEFAULT
        qualityMenu = false
        captionMenu = false
        audioMenu = false
        loading = true
        error = null
        player.stop()
        player.clearMediaItems()
        showControls()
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

            override fun onTracksChanged(tracks: Tracks) {
                audioTrackGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                textTrackGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                // Like the web: controls stay up while paused.
                if (!playing) controlsVisible = true
            }

            override fun onPlayerError(playerError: androidx.media3.common.PlaybackException) {
                loading = false
                EngineDiagnostics.record(
                    "player",
                    "playback error: ${playerError.errorCodeName}: ${playerError.message}",
                )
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
    LaunchedEffect(controlsVisible, isPlaying, locked, controlsStamp, qualityMenu, captionMenu, audioMenu, speedMenu, seasonMenu, episodeMenu) {
        if (controlsVisible && isPlaying && !locked && !qualityMenu && !captionMenu && !audioMenu && !speedMenu && !seasonMenu && !episodeMenu) {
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

    LaunchedEffect(subjectId) {
        if (subjectId == null) return@LaunchedEffect
        recommendationsLoading = true
        titleDetails = suspendRunCatching {
            if (isAdultsItem) repository.familyDetails("adults", subjectId)
            else repository.details(subjectId)
        }.getOrNull()
        recommendations = if (isAdultsItem) {
            emptyList()
        } else {
            titleDetails?.let { details ->
                suspendRunCatching { repository.related(details) }
                    .getOrDefault(emptyList())
                    .filter { it.id != subjectId }
                    .take(24)
            }.orEmpty()
        }
        recommendationsLoading = false
    }

    LaunchedEffect(subjectId, kind) {
        if (subjectId == null || kind == "live" || isAdultsItem) {
            seasonsLoaded = true
            return@LaunchedEffect
        }
        seasonsLoaded = false
        seasons = suspendRunCatching { repository.seasons(subjectId) }.getOrDefault(emptyList())
        val chosenSeason = seasons.firstOrNull { it.number == selectedSeasonNumber } ?: seasons.firstOrNull()
        if (chosenSeason != null) {
            selectedSeasonNumber = chosenSeason.number
            selectedEpisodeNumber = chosenSeason.episodes
                .firstOrNull { it.number == selectedEpisodeNumber }?.number
                ?: chosenSeason.episodes.firstOrNull()?.number
                ?: 0
            onSelectionChanged(
                chosenSeason.number.takeIf { it > 0 },
                selectedEpisodeNumber.takeIf { it > 0 },
            )
        }
        seasonsLoaded = true
    }

    LaunchedEffect(subjectId, directUrl, currentQuality, selectedSeasonNumber, selectedEpisodeNumber, seasonsLoaded, reloadKey) {
        loading = true
        error = null
        if (subjectId != null && kind != "live" && !seasonsLoaded) return@LaunchedEffect
        suspendRunCatching {
            if (directUrl != null) {
                EnginePlayback.setCookie(null)
                player.setMediaItem(MediaItem.fromUri(Uri.parse(directUrl)))
                player.prepare()
                player.play()
            } else if (subjectId != null) {
                // On-device engine first: the phone resolves the stream
                // directly from MovieBox (its own connection is served,
                // the server's is walled). When MovieBox fails or
                // returns no streams, fall back to Bingr (matched by
                // title/year) — a failed resolution on both shows an
                // error with Retry.
                // Obito (Adults) items are the exception: they resolve
                // through Davex's API below and never touch the engine.
                if (kind != "live" && !isObitoItem && !engineTried) {
                    engineTried = true
                    // A series play must never resolve with ep=0: when
                    // a season is chosen but no episode is (empty
                    // seasons payload, race before the picker lands),
                    // play that season's first episode. Movies keep
                    // season/episode 0. The engine coerces the same
                    // way as a backstop.
                    val effectiveEpisodeNumber = when {
                        selectedEpisodeNumber > 0 -> selectedEpisodeNumber
                        selectedSeasonNumber > 0 ->
                            seasons.firstOrNull { it.number == selectedSeasonNumber }
                                ?.episodes?.firstOrNull()?.number ?: 1
                        else -> selectedEpisodeNumber
                    }
                    val movieBoxResult = try {
                        engine.resolveStreams(subjectId, selectedSeasonNumber, effectiveEpisodeNumber)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        EngineDiagnostics.record("bingr", "moviebox fail: ${error.message}")
                        null
                    }
                    currentCoroutineContext().ensureActive()
                    if (movieBoxResult != null && movieBoxResult.streams.isNotEmpty()) {
                        engineResult = movieBoxResult
                        streamSource = "MovieBox"
                    } else {
                        // Bingr fallback: same season/episode the engine
                        // was called with, so series fallback works too.
                        // titleDetails may not have landed yet (it loads
                        // in a parallel LaunchedEffect), so fetch it here
                        // when needed. Movies/series only — Adults and
                        // live never reach this branch.
                        val details = titleDetails
                            ?: suspendRunCatching { repository.details(subjectId) }.getOrNull()
                        val bingrResult = details?.let { info ->
                            suspendRunCatching {
                                bingr.resolveStreamsForTitle(
                                    info.title,
                                    info.year,
                                    info.isSeries,
                                    selectedSeasonNumber,
                                    effectiveEpisodeNumber,
                                )
                            }.onFailure { failure ->
                                EngineDiagnostics.record("bingr", "fallback fail: ${failure.message}")
                            }.getOrNull()
                        }
                        currentCoroutineContext().ensureActive()
                        if (bingrResult != null && bingrResult.streams.isNotEmpty()) {
                            engineResult = bingrResult
                            streamSource = "Bingr"
                            EngineDiagnostics.record(
                                "bingr",
                                "fallback ok: ${bingrResult.streams.size} stream(s)",
                            )
                        } else {
                            streamSource = null
                        }
                    }
                }
                val resolved = if (kind == "live") null else engineResult
                val resumeAt = if (preserveCurrentPosition) {
                    player.currentPosition
                } else {
                    suspendRunCatching {
                        AppGraph.settings.savedPosition(
                            subjectId,
                            selectedSeasonNumber.takeIf { it > 0 },
                            selectedEpisodeNumber.takeIf { it > 0 },
                        )
                    }.getOrDefault(0L)
                }
                preserveCurrentPosition = false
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
                    // Bingr HLS wants a browser UA + Referer, no Cookie.
                    // setCookie(null) above cleared the properties, so
                    // this must run after it.
                    if (streamSource == "Bingr") EnginePlayback.setBingrHeaders()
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
                } else if (isObitoItem) {
                    // Adults (Obito) playback via Davex's API: a direct
                    // MP4 from /adults/stream — no engine, no cookie.
                    EnginePlayback.setCookie(null)
                    val info = repository.adultsPlayInfo(
                        subjectId,
                        selectedSeasonNumber.takeIf { it > 0 },
                        selectedEpisodeNumber.takeIf { it > 0 },
                        currentQuality,
                    )
                    qualities = info.availableQualities
                    if (currentQuality == null) currentQuality = info.resolution
                    itemBuilder = MediaItem.Builder().setUri(Uri.parse(info.url))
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
                    throw IllegalStateException("Could not load the stream from MovieBox or Bingr. Check your connection and retry.")
                }
                if (captionTracks.isEmpty() && kind != "live" && !isAdultsItem) {
                    captionTracks = suspendRunCatching {
                        repository.captions(
                            subjectId,
                            selectedSeasonNumber.takeIf { it > 0 },
                            selectedEpisodeNumber.takeIf { it > 0 },
                        )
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

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            modifier = if (expandedPlayer) {
                Modifier.fillMaxSize()
            } else {
                Modifier.fillMaxWidth().fillMaxHeight(0.5f)
            },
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
                                            preserveCurrentPosition = true
                                            currentQuality = quality
                                            reloadKey++
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                if (captionTracks.isNotEmpty() || textTrackGroups.isNotEmpty()) {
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
                            textTrackGroups.forEachIndexed { groupIndex, group ->
                                (0 until group.length).forEach { trackIndex ->
                                    val format = group.getTrackFormat(trackIndex)
                                    val label = format.label?.toString()?.takeIf { it.isNotBlank() }
                                        ?: format.language?.takeIf { it != "und" }
                                        ?: "Subtitle ${groupIndex + 1}.${trackIndex + 1}"
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            captionMenu = false
                                            player.trackSelectionParameters = player.trackSelectionParameters
                                                .buildUpon()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                .setOverrideForType(
                                                    TrackSelectionOverride(group.mediaTrackGroup, trackIndex),
                                                )
                                                .build()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (audioTrackGroups.isNotEmpty()) {
                    Box {
                        IconButton(onClick = { audioMenu = true }) {
                            Icon(Icons.Filled.VolumeUp, contentDescription = "Audio track", tint = Color.White)
                        }
                        DropdownMenu(expanded = audioMenu, onDismissRequest = { audioMenu = false }) {
                            audioTrackGroups.forEachIndexed { groupIndex, group ->
                                (0 until group.length).forEach { trackIndex ->
                                    val format = group.getTrackFormat(trackIndex)
                                    val label = format.label?.toString()?.takeIf { it.isNotBlank() }
                                        ?: format.language?.takeIf { it != "und" }
                                        ?: "Audio ${groupIndex + 1}.${trackIndex + 1}"
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            audioMenu = false
                                            player.trackSelectionParameters = player.trackSelectionParameters
                                                .buildUpon()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                                                .setOverrideForType(
                                                    TrackSelectionOverride(group.mediaTrackGroup, trackIndex),
                                                )
                                                .build()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                IconButton(onClick = onToggleOrientation) {
                    Icon(Icons.Filled.ScreenRotation, contentDescription = "Rotate", tint = Color.White)
                }
                IconButton(onClick = { isFullscreen = !isFullscreen; showControls() }) {
                    Icon(
                        if (isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                        contentDescription = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                        tint = Color.White,
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    IconButton(onClick = onEnterPip) {
                        Icon(Icons.Filled.PictureInPictureAlt, contentDescription = "Picture in picture", tint = Color.White)
                    }
                }
            }
            }

            if (subjectId != null && kind != "live" && selectedSeason != null && availableEpisodes.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = 56.dp, start = 8.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        Text(
                            text = "Season ${selectedSeason.number} ▾",
                            color = Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .clickable { seasonMenu = true; showControls() }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                        DropdownMenu(
                            expanded = seasonMenu,
                            onDismissRequest = { seasonMenu = false; showControls() },
                        ) {
                            seasons.forEach { candidate ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (candidate.number == selectedSeason.number) "Season ${candidate.number} ✓"
                                            else "Season ${candidate.number}",
                                        )
                                    },
                                    enabled = candidate.episodes.isNotEmpty(),
                                    onClick = {
                                        val firstEpisode = candidate.episodes.firstOrNull()
                                        if (firstEpisode != null) {
                                            selectEpisode(candidate.number, firstEpisode.number)
                                        } else {
                                            seasonMenu = false
                                            showControls()
                                        }
                                    },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.size(8.dp))

                    Box {
                        Text(
                            text = "Episode $selectedEpisodeNumber ▾",
                            color = Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .clickable { episodeMenu = true; showControls() }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                        DropdownMenu(
                            expanded = episodeMenu,
                            onDismissRequest = { episodeMenu = false; showControls() },
                        ) {
                            availableEpisodes.forEach { candidate ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (candidate.number == selectedEpisodeNumber) "E${candidate.number} · ${candidate.title} ✓"
                                            else "E${candidate.number} · ${candidate.title}",
                                            maxLines = 1,
                                        )
                                    },
                                    onClick = { selectEpisode(selectedSeason.number, candidate.number) },
                                )
                            }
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
                // The engine's last steps, small and screenshot-able:
                // this is what support needs when a stream fails.
                val diagTail = EngineDiagnostics.summary(10)
                if (diagTail.isNotBlank()) {
                    Text(
                        text = diagTail,
                        color = Color.Gray,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(EngineDiagnostics.summary(50)))
                        },
                    ) {
                        Text("Copy diagnostics", color = Color.LightGray, fontSize = 12.sp)
                    }
                }
            }
        }
        }

        if (!expandedPlayer) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                        )
                        titleDetails?.year?.takeIf { it.isNotBlank() }?.let { year ->
                            Spacer(Modifier.height(4.dp))
                            Text(year, color = Color.LightGray, fontSize = 13.sp)
                        }
                        streamSource?.let { source ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Playing via $source",
                                color = Color.LightGray,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        listOf("For you", "Details").forEachIndexed { index, label ->
                            Column(Modifier.clickable { selectedContentTab = index }) {
                                Text(
                                    text = label,
                                    color = if (selectedContentTab == index) Color.White else Color.LightGray,
                                    fontSize = 15.sp,
                                    fontWeight = if (selectedContentTab == index) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Spacer(Modifier.height(8.dp))
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .background(if (selectedContentTab == index) Color.White else Color.Transparent),
                                )
                            }
                        }
                    }
                }

                if (selectedContentTab == 0) {
                    if (recommendationsLoading) {
                        item {
                            Text(
                                "Finding more to watch…",
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = Color.LightGray,
                            )
                        }
                    } else if (recommendations.isEmpty()) {
                        item {
                            Text(
                                "No recommendations available right now.",
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = Color.LightGray,
                            )
                        }
                    } else {
                        items(recommendations.chunked(3)) { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowItems.forEach { item ->
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF171717))
                                            .clickable { onOpenSubject(item) },
                                    ) {
                                        if (item.posterUrl != null) {
                                            AsyncImage(
                                                model = item.posterUrl,
                                                contentDescription = item.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                                                    .background(Color.DarkGray),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(item.title, color = Color.White, fontSize = 12.sp)
                                            }
                                        }
                                        Text(
                                            text = item.title,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                } else {
                    item {
                        Text(
                            text = titleDetails?.overview?.takeIf { it.isNotBlank() }
                                ?: "No details are available.",
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            color = Color.LightGray,
                            fontSize = 14.sp,
                        )
                    }
                }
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

private suspend fun <T> suspendRunCatching(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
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
