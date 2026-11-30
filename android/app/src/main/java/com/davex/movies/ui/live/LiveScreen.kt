package com.davex.movies.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.davex.movies.data.model.LiveItem
import com.davex.movies.ui.components.ErrorState
import com.davex.movies.ui.components.LoadingState
import com.davex.movies.ui.components.WideCard
import com.davex.movies.ui.player.PlayerActivity

/**
 * Live TV + Sports/WWE, mirroring the website's Live page: IPTV channels
 * (iptv-org index, Kenya first), WWE events, and Football/Basketball
 * catalogues from the site's /api layer — everything plays in the same
 * video player.
 */
@Composable
fun LiveScreen(
    modifier: Modifier = Modifier,
    viewModel: LiveViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var tab by remember { mutableStateOf(LiveTab.CHANNELS) }
    var channelQuery by remember { mutableStateOf("") }

    fun playLiveItem(item: LiveItem) {
        val intent = when {
            item.streamUrl != null -> PlayerActivity.forUrl(context, item.streamUrl, item.title)
            item.subjectId != null -> PlayerActivity.forSubject(
                context = context,
                subjectId = item.subjectId,
                title = item.title,
                kind = "live",
            )
            else -> return
        }
        context.startActivity(intent)
    }

    Column(modifier = modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp) {
            LiveTab.entries.forEach { entry ->
                Tab(
                    selected = tab == entry,
                    onClick = { tab = entry },
                    text = {
                        Text(
                            when (entry) {
                                LiveTab.CHANNELS -> "Live TV"
                                LiveTab.WWE -> "WWE"
                                LiveTab.FOOTBALL -> "Football"
                                LiveTab.BASKETBALL -> "Basketball"
                            }
                        )
                    },
                )
            }
        }

        when {
            state.loading -> LoadingState()
            state.error != null -> ErrorState(message = state.error!!, onRetry = viewModel::load)
            else -> {
                when (tab) {
                    LiveTab.CHANNELS -> {
                        Column(Modifier.fillMaxSize()) {
                            OutlinedTextField(
                                value = channelQuery,
                                onValueChange = { channelQuery = it },
                                placeholder = { Text("Search channels") },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                            val channels = if (channelQuery.isBlank()) {
                                state.channels
                            } else {
                                state.channels.filter { it.name.contains(channelQuery, ignoreCase = true) }
                            }
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 160.dp),
                                contentPadding = PaddingValues(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                itemsIndexed(channels, key = { index, channel -> index to channel.url }) { _, channel ->
                                    WideCard(
                                        title = channel.name,
                                        imageUrl = channel.logo,
                                        badge = channel.group,
                                        onClick = {
                                            context.startActivity(
                                                PlayerActivity.forUrl(context, channel.url, channel.name)
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }

                    LiveTab.WWE -> LiveGrid(state.wwe, ::playLiveItem)
                    LiveTab.FOOTBALL -> LiveGrid(state.football, ::playLiveItem)
                    LiveTab.BASKETBALL -> LiveGrid(state.basketball, ::playLiveItem)
                }
            }
        }
    }
}

@Composable
private fun LiveGrid(items: List<LiveItem>, onClick: (LiveItem) -> Unit) {
    if (items.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Nothing here right now — check back soon.")
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 160.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(items, key = { index, item -> index to item.id }) { _, item ->
            WideCard(
                title = item.title,
                imageUrl = item.imageUrl,
                badge = item.badge,
                onClick = { onClick(item) },
            )
        }
    }
}
