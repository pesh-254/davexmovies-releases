package com.davex.movies.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.davex.movies.data.AppGraph
import com.davex.movies.data.auth.AuthState
import com.davex.movies.data.local.DownloadKind
import com.davex.movies.data.local.DownloadRecord
import com.davex.movies.music.MusicController
import com.davex.movies.music.MusicRepository
import com.davex.movies.music.MusicSource
import com.davex.movies.music.MusicTrack
import kotlinx.coroutines.launch

/**
 * The persistent now-playing bar + full player, mirroring the website's
 * MusicPlayer: the bar sits above the bottom navigation on every screen;
 * tapping it opens the full player with seek, shuffle/repeat, the queue
 * and Up Next (radio) list, lyrics and a music-video toggle.
 */
@Composable
fun NowPlayingBar(onOpenPlayer: () -> Unit) {
    val state by MusicController.state.collectAsState()
    val track = state.current ?: return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onOpenPlayer() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (track.thumbnail != null) {
                AsyncImage(
                    model = track.thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { MusicController.previous() }) {
            Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous")
        }
        IconButton(onClick = { MusicController.togglePlayPause() }) {
            Icon(
                if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (state.isPlaying) "Pause" else "Play",
            )
        }
        IconButton(onClick = { MusicController.next() }) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Next")
        }
    }
    // Thin progress line under the bar, like the site's player.
    val progress = if (state.durationMs > 0) {
        (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress)
                .height(2.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
fun MusicFullPlayer(onClose: () -> Unit) {
    val state by MusicController.state.collectAsState()
    val track = state.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lyrics by remember { mutableStateOf<String?>(null) }
    var showLyrics by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf<Float?>(null) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // No window dim: the player is a full-brightness surface like
        // the website's — the default Dialog dim bled through the
        // uncovered window strips and washed the whole screen out.
        // (DialogProperties has no dimAmount; set it on the window.)
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            (dialogView.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
            onDispose { }
        }
        // Surface pins the background AND the content color, so every
        // title, time label and control renders at full opacity
        // instead of inheriting the dialog window's dimmed defaults.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Close player")
                }
                Text(
                    text = "Now Playing",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (track != null && track.source == MusicSource.YTM) {
                    TextButton(onClick = {
                        scope.launch {
                            lyrics = runCatching { AppGraph.music.lyrics(track.id) }.getOrNull()
                            showLyrics = true
                        }
                    }) { Text("Lyrics") }
                    IconButton(onClick = { downloadTrack(context, track) }) {
                        Icon(Icons.Filled.Download, contentDescription = "Download")
                    }
                }
                if (track != null && !state.videoMode) {
                    TextButton(onClick = { MusicController.switchToVideo() }) { Text("Video") }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (state.videoMode && MusicController.player != null) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = MusicController.player
                            useController = false
                        }
                    },
                    update = { it.player = MusicController.player },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (track?.thumbnail != null) {
                        AsyncImage(
                            model = hdArtworkUrl(track.thumbnail),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                text = track?.title ?: "",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track?.artist ?: "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(8.dp))
            val duration = state.durationMs.coerceAtLeast(1)
            Slider(
                value = seeking ?: (state.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                onValueChange = { seeking = it },
                onValueChangeFinished = {
                    seeking?.let { MusicController.seekTo((it * duration).toLong()) }
                    seeking = null
                },
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                ),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    formatTime(state.positionMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    formatTime(state.durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { MusicController.toggleShuffle() }) {
                    Icon(
                        Icons.Filled.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (state.shuffle) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { MusicController.previous() }) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(34.dp))
                }
                IconButton(
                    onClick = { MusicController.togglePlayPause() },
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(32.dp))
                        .background(MaterialTheme.colorScheme.primary),
                ) {
                    Icon(
                        if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (state.isPlaying) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(34.dp),
                    )
                }
                IconButton(onClick = { MusicController.next() }) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "Next", modifier = Modifier.size(34.dp))
                }
                IconButton(onClick = { MusicController.cycleRepeat() }) {
                    Icon(
                        if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        contentDescription = "Repeat",
                        tint = if (state.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (state.upNext.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Up Next",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(state.upNext, key = { "${it.source}-${it.id}" }) { next ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val index = state.queue.indexOfFirst {
                                        it.id == next.id && it.source == next.source
                                    }
                                    if (index >= 0) MusicController.playQueueIndex(index)
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = next.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = next.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            next.durationLabel?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        }
    }

    if (showLyrics) {
        AlertDialog(
            onDismissRequest = { showLyrics = false },
            title = { Text("Lyrics") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(lyrics ?: "No lyrics found for this track.")
                }
            },
            confirmButton = {
                TextButton(onClick = { showLyrics = false }) { Text("Close") }
            },
        )
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

/**
 * YTM thumbnails arrive at list size (=w60-h60); ask Google's image
 * CDN for a player-sized render so the full-player artwork is crisp
 * instead of an upscaled blur. Non-Google URLs pass through as-is.
 */
private fun hdArtworkUrl(url: String?): String? {
    if (url == null || !url.contains("googleusercontent.com")) return url
    return url
        .replace(Regex("=w\\d+-h\\d+(-[a-z0-9-]+)?"), "=w540-h540-l90-rj")
        .replace(Regex("=s\\d+(-[a-z0-9-]+)?"), "=s540")
}

/**
 * Music download through Davex's API gateway (ytm-stream with dl=1),
 * under the same sign-in rule as video downloads: guests are told to
 * sign in instead of starting a download.
 */
private fun downloadTrack(context: android.content.Context, track: MusicTrack) {
    if (AppGraph.auth.state.value !is AuthState.SignedIn) {
        android.widget.Toast.makeText(
            context,
            "Sign in to download",
            android.widget.Toast.LENGTH_SHORT,
        ).show()
        return
    }
    val fileName = track.title.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(80) + ".mp3"
    AppGraph.downloads.enqueue(
        DownloadRecord(
            id = "music-${track.id}",
            title = track.title,
            subtitle = track.artist,
            posterUrl = track.thumbnail,
            kind = DownloadKind.MUSIC_AUDIO,
            sourceUrl = MusicRepository.downloadUrl(track.id),
            fileName = fileName,
        )
    )
    android.widget.Toast.makeText(
        context,
        "Download started — see the Downloads tab",
        android.widget.Toast.LENGTH_SHORT,
    ).show()
}
