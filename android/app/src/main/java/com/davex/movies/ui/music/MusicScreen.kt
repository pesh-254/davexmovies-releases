package com.davex.movies.ui.music

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.davex.movies.data.AppGraph
import com.davex.movies.data.auth.AuthState
import com.davex.movies.data.local.DownloadKind
import com.davex.movies.data.local.DownloadRecord
import com.davex.movies.music.MUSIC_CATEGORIES
import com.davex.movies.music.MusicController
import com.davex.movies.music.MusicRepository
import com.davex.movies.music.MusicSource
import com.davex.movies.music.MusicTrack
import com.davex.movies.music.YtmShelfItem
import com.davex.movies.ui.components.ErrorState
import com.davex.movies.ui.components.LoadingState
import kotlinx.coroutines.launch

/**
 * Music home, mirroring the website's Music page: category chips on top,
 * Davex's native catalogue shelves first (badged DAVEX), then the YouTube
 * Music shelves; search merges native results ahead of YTM results.
 * Playback runs through MusicController (MediaSessionService), so the
 * now-playing bar + notification survive leaving this screen.
 */
@Composable
fun MusicScreen(
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    viewModel: MusicViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Trending") }

    // Media notifications need a runtime grant on Android 13+.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result ignored — playback works without the notification */ }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    BackHandler(enabled = state.collection != null) { viewModel.closeCollection() }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                viewModel.search(it)
            },
            placeholder = { Text("Search songs, artists…") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )

        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MUSIC_CATEGORIES.forEach { category ->
                AssistChip(
                    onClick = {
                        selectedCategory = category.label
                        viewModel.selectCategory(category.label, category.query)
                    },
                    label = { Text(category.label) },
                    colors = if (selectedCategory == category.label) {
                        AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            labelColor = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        AssistChipDefaults.assistChipColors()
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        when {
            state.collection != null -> CollectionView(
                state = state,
                snackbarHostState = snackbarHostState,
                onBack = viewModel::closeCollection,
            )

            state.resultTitle != null -> {
                if (state.resultsLoading) {
                    LoadingState()
                } else {
                    TrackList(
                        tracks = state.results,
                        snackbarHostState = snackbarHostState,
                    )
                }
            }

            state.loading -> LoadingState()
            state.error != null -> ErrorState(message = state.error!!, onRetry = viewModel::loadHome)
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                state.nativeShelves.forEach { (title, tracks) ->
                    item(key = "native-$title") {
                        Column {
                            ShelfTitle(title = title, davexBadge = true)
                            Spacer(Modifier.height(8.dp))
                            tracks.take(6).forEach { track ->
                                TrackRow(
                                    track = track,
                                    onClick = { MusicController.playQueue(tracks, tracks.indexOf(track)) },
                                    snackbarHostState = snackbarHostState,
                                )
                            }
                            if (tracks.size > 1) {
                                Text(
                                    text = "Play all",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier
                                        .clickable { MusicController.playQueue(tracks, 0) }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
                state.ytmShelves.forEach { shelf ->
                    item(key = "ytm-${shelf.title}") {
                        Column {
                            ShelfTitle(title = shelf.title, davexBadge = false)
                            Spacer(Modifier.height(10.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(shelf.items, key = { "${it.kind}-${it.id}" }) { item ->
                                    YtmShelfTile(
                                        item = item,
                                        onClick = {
                                            when (item.kind) {
                                                "song", "video" -> MusicController.playQueue(
                                                    shelf.items
                                                        .filter { it.kind == "song" || it.kind == "video" }
                                                        .map { it.toTrack() },
                                                    shelf.items
                                                        .filter { it.kind == "song" || it.kind == "video" }
                                                        .indexOfFirst { it.id == item.id }
                                                        .coerceAtLeast(0),
                                                )

                                                "album", "playlist" -> viewModel.openCollection(
                                                    item.kind, item.id, item.title
                                                )

                                                else -> viewModel.search(item.title)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfTitle(title: String, davexBadge: Boolean) {
    Row(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, style = MaterialTheme.typography.titleMedium)
        if (davexBadge) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = "DAVEX",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun CollectionView(
    state: MusicUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
) {
    val collection = state.collection ?: return
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = collection.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.collectionLoading) {
            LoadingState()
        } else {
            TrackList(tracks = collection.tracks, snackbarHostState = snackbarHostState)
        }
    }
}

@Composable
private fun TrackList(
    tracks: List<MusicTrack>,
    snackbarHostState: SnackbarHostState,
) {
    if (tracks.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No tracks found.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(tracks, key = { "${it.source}-${it.id}" }) { track ->
            TrackRow(
                track = track,
                onClick = { MusicController.playQueue(tracks, tracks.indexOf(track)) },
                snackbarHostState = snackbarHostState,
            )
        }
    }
}

@Composable
fun TrackRow(
    track: MusicTrack,
    onClick: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val musicState by MusicController.state.collectAsState()
    val isCurrent = musicState.current?.id == track.id && musicState.current?.source == track.source
    val scope = rememberCoroutineScope()
    val authState by AppGraph.auth.state.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }

    fun download(video: Boolean) {
        if (authState !is AuthState.SignedIn) {
            scope.launch { snackbarHostState.showSnackbar("Sign in to download") }
            return
        }
        AppGraph.downloads.enqueue(
            DownloadRecord(
                id = "music-${track.source}-${track.id}-${if (video) "v" else "a"}",
                title = track.title,
                subtitle = track.artist,
                posterUrl = track.thumbnail,
                kind = if (video) DownloadKind.MUSIC_VIDEO else DownloadKind.MUSIC_AUDIO,
                sourceUrl = MusicRepository.downloadUrl(track, video),
                fileName = track.title.replace(Regex("[^A-Za-z0-9._-]+"), "_") + if (video) ".mp4" else ".mp3",
            )
        )
        scope.launch { snackbarHostState.showSnackbar("Download started") }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (track.thumbnail != null) {
                AsyncImage(
                    model = track.thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isCurrent) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f))
                        .fillMaxSize()
                        .padding(12.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(track.artist, track.durationLabel).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Download audio") },
                    onClick = {
                        menuOpen = false
                        download(video = false)
                    },
                )
                DropdownMenuItem(
                    text = { Text("Download video") },
                    onClick = {
                        menuOpen = false
                        download(video = true)
                    },
                )
            }
        }
    }
}

@Composable
private fun YtmShelfTile(
    item: YtmShelfItem,
    onClick: () -> Unit,
) {
    val isRound = item.kind == "artist"
    Column(
        modifier = Modifier
            .width(118.dp)
            .clickable { onClick() },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .size(118.dp)
                .clip(if (isRound) RoundedCornerShape(59.dp) else RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (item.thumbnail != null) {
                AsyncImage(
                    model = item.thumbnail,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        item.subtitle?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun YtmShelfItem.toTrack(): MusicTrack = MusicTrack(
    id = id,
    title = title,
    artist = subtitle ?: "YouTube Music",
    durationSeconds = durationSeconds,
    thumbnail = thumbnail,
    source = MusicSource.YTM,
)
