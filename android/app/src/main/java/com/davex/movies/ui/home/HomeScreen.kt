package com.davex.movies.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.davex.movies.data.AppGraph
import com.davex.movies.data.model.TitleItem
import com.davex.movies.ui.components.ContinueWatchingCard
import com.davex.movies.ui.components.ErrorState
import com.davex.movies.ui.components.LoadingState
import com.davex.movies.ui.components.SectionRail
import kotlinx.coroutines.launch
import com.davex.movies.ui.navigation.AppSection
import com.davex.movies.ui.player.PlayerActivity

/**
 * Home, mirroring the website's Index page: a hero banner carousel, the
 * category tabs (All / Movies / Series / Anime), a sections shortcut row,
 * a Continue Watching rail (local resume data), then the catalogue rails
 * from Davex's API.
 */
@Composable
fun HomeScreen(
    onItemClick: (TitleItem) -> Unit,
    onSectionClick: (AppSection) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val category by viewModel.category.collectAsState()
    val continueWatching by viewModel.continueWatching.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item { SectionsRow(onSectionClick = onSectionClick) }

        item {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HOME_CATEGORIES.forEach { entry ->
                    val selected = entry == category
                    AssistChip(
                        onClick = { viewModel.selectCategory(entry) },
                        label = { Text(entry.label) },
                        colors = if (selected) {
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
        }

        when (val current = state) {
            HomeUiState.Loading -> item {
                Box(Modifier.fillMaxWidth().height(300.dp)) { LoadingState() }
            }
            is HomeUiState.Error -> item {
                Box(Modifier.fillMaxWidth().height(300.dp)) {
                    ErrorState(message = current.message, onRetry = viewModel::load)
                }
            }

            is HomeUiState.Success -> {
                val heroItems = current.sections.firstOrNull()?.items?.take(8).orEmpty()
                if (heroItems.isNotEmpty()) {
                    item { HeroBanner(items = heroItems, onItemClick = onItemClick) }
                }

                if (continueWatching.isNotEmpty()) {
                    item {
                        Column {
                            Text(
                                text = "Continue Watching",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                            Spacer(Modifier.height(10.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(continueWatching, key = { "${it.subjectId}-${it.season}-${it.episode}" }) { entry ->
                                    ContinueWatchingCard(
                                        entry = entry,
                                        onClick = {
                                            context.startActivity(
                                                PlayerActivity.forSubject(
                                                    context = context,
                                                    subjectId = entry.subjectId,
                                                    title = entry.title,
                                                    posterUrl = entry.posterUrl,
                                                    season = entry.season,
                                                    episode = entry.episode,
                                                )
                                            )
                                        },
                                        onRemove = {
                                            scope.launch {
                                                AppGraph.settings.removeContinueWatching(
                                                    entry.subjectId,
                                                    entry.season,
                                                    entry.episode,
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                items(current.sections, key = { it.title }) { section ->
                    SectionRail(section = section, onItemClick = onItemClick)
                }
            }
        }
    }
}

@Composable
private fun HeroBanner(
    items: List<TitleItem>,
    onItemClick: (TitleItem) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { items.size })
    Column {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) { page ->
            val item = items[page]
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onItemClick(item) },
            ) {
                if (item.posterUrl != null) {
                    AsyncImage(
                        model = item.posterUrl,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                            )
                        ),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(14.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = listOfNotNull(item.year, item.rating?.let { "★ $it" })
                        .joinToString("  •  ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.75f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { onItemClick(item) }) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Text("Play")
                    }
                }
            }
        }
        if (items.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                items.indices.forEach { index ->
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .height(4.dp)
                            .width(if (pagerState.currentPage == index) 18.dp else 8.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (pagerState.currentPage == index) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionsRow(onSectionClick: (AppSection) -> Unit) {
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppSection.entries.forEach { section ->
            AssistChip(
                onClick = { onSectionClick(section) },
                label = { Text(section.label) },
            )
        }
    }
}
