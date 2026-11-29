package com.davex.movies.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.davex.movies.data.AppGraph
import com.davex.movies.data.auth.AuthState
import com.davex.movies.data.local.DownloadKind
import com.davex.movies.data.local.DownloadRecord
import com.davex.movies.data.local.DownloadStatus
import com.davex.movies.music.MusicController
import com.davex.movies.ui.player.PlayerActivity
import kotlinx.coroutines.launch

/**
 * Downloads: files saved to the device Downloads folder via MediaStore,
 * listed here with progress and offline playback through the same
 * players. Mirrors the website's Downloads page — including the
 * deliberate guest gate (downloads are a signed-in feature).
 */
@Composable
fun DownloadsScreen(
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val authState by AppGraph.auth.state.collectAsState()
    val downloads by AppGraph.settings.downloads.collectAsState(initial = emptyList())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    if (authState !is AuthState.SignedIn) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Sign in to download",
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Downloads are for signed-in users. Sign in to download movies, episodes and music for offline watching.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onSignInClick) { Text("Sign In") }
        }
        return
    }

    if (downloads.isEmpty()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("No downloads yet", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Movies, episodes and music you download will appear here and play offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(downloads, key = { it.id }) { record ->
            DownloadRow(
                record = record,
                onPlay = {
                    val uri = record.localUri ?: return@DownloadRow
                    when (record.kind) {
                        DownloadKind.MUSIC_AUDIO -> MusicController.playLocalFile(
                            uriString = uri,
                            title = record.title,
                            artist = record.subtitle ?: "",
                        )

                        else -> context.startActivity(
                            PlayerActivity.forUrl(context, uri, record.title)
                        )
                    }
                },
                onDelete = {
                    scope.launch { AppGraph.downloads.delete(record) }
                },
            )
        }
    }
}

@Composable
private fun DownloadRow(
    record: DownloadRecord,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = record.status == DownloadStatus.DONE) { onPlay() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (record.posterUrl != null) {
                AsyncImage(
                    model = record.posterUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (record.status == DownloadStatus.DONE) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f))
                        .fillMaxSize()
                        .padding(14.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = record.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val statusText = when (record.status) {
                DownloadStatus.QUEUED -> "Queued"
                DownloadStatus.RUNNING -> "Downloading… ${(record.progress * 100).toInt()}%"
                DownloadStatus.DONE -> listOfNotNull(
                    record.subtitle,
                    record.totalBytes.takeIf { it > 0 }?.let { formatBytes(it) },
                ).joinToString(" · ").ifBlank { "Ready to play" }

                DownloadStatus.FAILED -> "Failed — delete and try again"
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (record.status == DownloadStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (record.status == DownloadStatus.RUNNING || record.status == DownloadStatus.QUEUED) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { record.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, contentDescription = "Delete download")
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) "%.1f GB".format(mb / 1024) else "%.0f MB".format(mb)
}
