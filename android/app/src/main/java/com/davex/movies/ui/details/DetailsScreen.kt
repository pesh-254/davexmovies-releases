@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.davex.movies.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.davex.movies.data.AppGraph
import com.davex.movies.data.auth.AuthState
import com.davex.movies.data.engine.MovieFlixBffEngine
import com.davex.movies.data.local.DownloadKind
import com.davex.movies.data.local.DownloadRecord
import com.davex.movies.data.model.Episode
import com.davex.movies.data.model.HomeSection
import com.davex.movies.data.model.TitleDetails
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.repository.DavexRepository
import com.davex.movies.ui.components.ErrorState
import com.davex.movies.ui.components.LoadingState
import com.davex.movies.ui.components.SectionRail
import com.davex.movies.ui.player.PlayerActivity
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(
    subjectId: String,
    family: String? = null,
    onBack: () -> Unit,
    onItemClick: (TitleItem) -> Unit,
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: DetailsViewModel = viewModel(factory = DetailsViewModel.factory(subjectId, family))
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                DetailsUiState.Loading -> LoadingState()
                is DetailsUiState.Error -> ErrorState(message = current.message, onRetry = viewModel::load)
                is DetailsUiState.Success -> DetailsContent(
                    state = current,
                    family = family,
                    snackbarHostState = snackbarHostState,
                    onItemClick = onItemClick,
                    onSignInClick = onSignInClick,
                )
            }
        }
    }
}

@Composable
private fun DetailsContent(
    state: DetailsUiState.Success,
    family: String?,
    snackbarHostState: SnackbarHostState,
    onItemClick: (TitleItem) -> Unit,
    onSignInClick: () -> Unit,
) {
    val details = state.details
    // Adults items run on Davex's Obito-backed endpoints end to end.
    // Obito items are recognised by their "obito:" subject id wherever
    // they are launched from; anything opened from the Adults section
    // is launched into the player as an adults item.
    val isObitoItem = details.id.startsWith("obito:")
    val isAdultsItem = family == "adults" || isObitoItem
    val context = LocalContext.current
    val bffEngine = remember { MovieFlixBffEngine(context) }
    val scope = rememberCoroutineScope()
    val authState by AppGraph.auth.state.collectAsState()
    val watchlist by AppGraph.settings.watchlist.collectAsState(initial = emptyList())
    val inWatchlist = watchlist.any { it.subjectId == details.id }
    var selectedSeasonIndex by remember(details.id) { mutableIntStateOf(0) }

    // Download flow state: guest gate → quality picker → enqueue.
    var showGate by remember { mutableStateOf(false) }
    var qualityChoices by remember { mutableStateOf<List<Int>?>(null) }
    var pendingDownload by remember { mutableStateOf<Pair<Int?, Int?>?>(null) } // (season, episode)

    fun enqueueDownload(season: Int?, episode: Int?, quality: Int?) {
        val fileName = buildString {
            append(details.title.replace(Regex("[^A-Za-z0-9._-]+"), "_"))
            if (season != null && episode != null) append("_S${season}E${episode}")
            if (quality != null) append("_${quality}p")
            append(".mp4")
        }
        AppGraph.downloads.enqueue(
            DownloadRecord(
                id = "video-${details.id}-${season ?: 0}-${episode ?: 0}-${quality ?: 0}",
                title = details.title,
                subtitle = if (season != null && episode != null) "Season $season · Episode $episode" else quality?.let { "${it}p" },
                posterUrl = details.posterUrl,
                kind = when {
                    isObitoItem -> DownloadKind.ADULT
                    season != null -> DownloadKind.EPISODE
                    else -> DownloadKind.MOVIE
                },
                sourceUrl = if (isObitoItem) {
                    // Reference only: the manager resolves a fresh signed
                    // URL from /adults/download when the download runs.
                    DavexRepository.API_BASE + "adults/download/${details.id}"
                } else {
                    // The manager resolves a fresh MovieFlix BFF runtime URL.
                    ""
                },
                fileName = fileName,
                subjectId = details.id,
                season = season,
                episode = episode,
                quality = quality,
            )
        )
        scope.launch { snackbarHostState.showSnackbar("Download started — see the Downloads tab") }
    }

    fun requestDownload(season: Int?, episode: Int?) {
        if (authState !is AuthState.SignedIn) {
            // The site's guest gate is deliberate product design: guests
            // must sign in before any download starts.
            showGate = true
            return
        }
        scope.launch {
            val qualities = runCatching {
                if (isObitoItem) {
                    NetworkGraph.repository.adultsQualities(details.id)
                } else {
                    bffEngine.resolveStreams(
                        subjectId = details.id,
                        season = season ?: 0,
                        episode = episode ?: 0,
                        preferDownload = true,
                    ).streams.map { it.resolution }.filter { it > 0 }.distinct().sorted()
                }
            }.getOrDefault(emptyList())
            if (qualities.size > 1) {
                pendingDownload = season to episode
                qualityChoices = qualities
            } else {
                enqueueDownload(season, episode, qualities.firstOrNull())
            }
        }
    }

    if (showGate) {
        AlertDialog(
            onDismissRequest = { showGate = false },
            title = { Text("Sign in to download") },
            text = { Text("Downloads are for signed-in users. Sign in to download and watch offline.") },
            confirmButton = {
                Button(onClick = {
                    showGate = false
                    onSignInClick()
                }) { Text("Sign In") }
            },
            dismissButton = {
                TextButton(onClick = { showGate = false }) { Text("Cancel") }
            },
        )
    }

    if (qualityChoices != null) {
        AlertDialog(
            onDismissRequest = { qualityChoices = null },
            title = { Text("Choose quality") },
            text = {
                Column {
                    qualityChoices!!.forEach { quality ->
                        Text(
                            text = "${quality}p",
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val target = pendingDownload
                                    qualityChoices = null
                                    enqueueDownload(target?.first, target?.second, quality)
                                }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { qualityChoices = null }) { Text("Cancel") }
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Header(
                details = details,
                onPlayClick = {
                    val firstSeason = state.seasons.firstOrNull()
                    context.startActivity(
                        PlayerActivity.forSubject(
                            context = context,
                            subjectId = details.id,
                            title = details.title,
                            posterUrl = details.posterUrl,
                            season = if (details.isSeries) firstSeason?.number else null,
                            episode = if (details.isSeries) firstSeason?.episodes?.firstOrNull()?.number else null,
                            kind = if (isAdultsItem) "adults" else "auto",
                        )
                    )
                },
                onDownloadClick = { requestDownload(null, null) },
                inWatchlist = inWatchlist,
                onToggleWatchlist = {
                    scope.launch {
                        val nowIn = AppGraph.settings.toggleWatchlist(
                            com.davex.movies.data.local.WatchlistEntry(
                                subjectId = details.id,
                                title = details.title,
                                posterUrl = details.posterUrl,
                                addedAt = System.currentTimeMillis(),
                            )
                        )
                        snackbarHostState.showSnackbar(
                            if (nowIn) "Added to My List" else "Removed from My List"
                        )
                    }
                },
            )
        }

        if (details.isSeries && state.seasons.isNotEmpty()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("Episodes", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.seasons.forEachIndexed { index, season ->
                            AssistChip(
                                onClick = { selectedSeasonIndex = index },
                                label = { Text("Season ${season.number}") },
                            )
                        }
                    }
                }
            }
            val season = state.seasons.getOrNull(selectedSeasonIndex) ?: state.seasons.first()
            items(season.episodes, key = { "${season.number}-${it.number}" }) { episode ->
                EpisodeRow(
                    episode = episode,
                    onClick = {
                        context.startActivity(
                            PlayerActivity.forSubject(
                                context = context,
                                subjectId = details.id,
                                title = "${details.title} · S${season.number} E${episode.number}",
                                posterUrl = details.posterUrl,
                                season = season.number,
                                episode = episode.number,
                                kind = if (isAdultsItem) "adults" else "auto",
                            )
                        )
                    },
                    onDownloadClick = { requestDownload(season.number, episode.number) },
                )
            }
        }

        if (state.related.isNotEmpty()) {
            item {
                SectionRail(
                    section = HomeSection(title = "More like this", items = state.related),
                    onItemClick = onItemClick,
                )
            }
        }
    }
}

@Composable
private fun Header(
    details: TitleDetails,
    onPlayClick: () -> Unit,
    onDownloadClick: () -> Unit,
    inWatchlist: Boolean = false,
    onToggleWatchlist: () -> Unit = {},
) {
    Column {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (details.backdropUrl != null) {
                AsyncImage(
                    model = details.backdropUrl,
                    contentDescription = details.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, MaterialTheme.colorScheme.background),
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
            ) {
                Text(details.title, style = MaterialTheme.typography.headlineMedium)
                val meta = listOfNotNull(
                    details.year,
                    details.rating?.let { "★ $it" },
                    details.duration,
                    details.contentRating,
                    details.country,
                ).joinToString("  •  ")
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Column(Modifier.padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onPlayClick, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Play")
                }
                OutlinedButton(onClick = onDownloadClick, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Download")
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onToggleWatchlist,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    if (inWatchlist) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                    contentDescription = null,
                )
                Spacer(Modifier.width(8.dp))
                Text(if (inWatchlist) "In My List" else "My List")
            }
            if (details.genres.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    details.genres.forEach { genre ->
                        AssistChip(onClick = {}, label = { Text(genre) })
                    }
                }
            }
            details.overview?.let { overview ->
                Spacer(Modifier.height(14.dp))
                Text(overview, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    onClick: () -> Unit,
    onDownloadClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (episode.thumbnail != null) {
            AsyncImage(
                model = episode.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(width = 96.dp, height = 56.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = "${episode.number}. ${episode.title}",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onDownloadClick) {
            Icon(Icons.Filled.Download, contentDescription = "Download episode")
        }
    }
}
