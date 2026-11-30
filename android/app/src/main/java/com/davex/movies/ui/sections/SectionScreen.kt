package com.davex.movies.ui.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.davex.movies.data.AppGraph
import com.davex.movies.data.model.TitleItem
import com.davex.movies.ui.components.ErrorState
import com.davex.movies.ui.components.LoadingState
import com.davex.movies.ui.components.PosterCard
import com.davex.movies.ui.components.SectionRail
import kotlinx.coroutines.launch

/**
 * A content-family screen (Kids / Adults / DramaBox / ShortTV): family
 * home shelves plus a section-scoped search, mirroring the website's
 * SectionBrowse pages. Adults sits behind the one-time 18+ gate, exactly
 * like the site.
 */
@Composable
fun SectionScreen(
    family: String,
    label: String,
    onItemClick: (TitleItem, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (family == "adults") {
        val unlocked by AppGraph.settings.adultsUnlocked.collectAsState(initial = false)
        if (!unlocked) {
            AdultsGate()
            return
        }
    }
    SectionContent(family = family, label = label, onItemClick = onItemClick, modifier = modifier)
}

@Composable
private fun AdultsGate() {
    val scope = rememberCoroutineScope()
    var dismissed by remember { mutableStateOf(false) }
    if (dismissed) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("This section is for adults only (18+).")
        }
        return
    }
    AlertDialog(
        onDismissRequest = { dismissed = true },
        title = { Text("Adults 18+") },
        text = { Text("This section contains adult content. You must be 18 or older to enter.") },
        confirmButton = {
            Button(onClick = {
                scope.launch { AppGraph.settings.setAdultsUnlocked() }
            }) { Text("I am 18+") }
        },
        dismissButton = {
            TextButton(onClick = { dismissed = true }) { Text("Go back") }
        },
    )
}

@Composable
private fun SectionContent(
    family: String,
    label: String,
    onItemClick: (TitleItem, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: SectionViewModel = viewModel(factory = SectionViewModel.factory(family))
    val state by viewModel.state.collectAsState()
    var query by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                viewModel.search(it)
            },
            placeholder = { Text("Search in $label") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
        when (val current = state) {
            SectionUiState.Loading -> LoadingState()
            is SectionUiState.Error -> ErrorState(message = current.message, onRetry = viewModel::load)
            is SectionUiState.Success -> {
                val results = current.searchResults
                if (results != null) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 110.dp),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(results, key = { index, item -> index to item.id }) { _, item ->
                            PosterCard(item = item, onClick = { onItemClick(it, family) })
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(
                            if (family == "adults") 18.dp else 26.dp
                        ),
                    ) {
                        current.sections.forEachIndexed { index, section ->
                            if (family == "adults" && index == 0 && section.items.isNotEmpty()) {
                                // Adults lead section: it must cover
                                // downwards, not just sideways — a
                                // 3-column poster grid over the section's
                                // full item list (title row + one lazy
                                // item per grid row). Keyed on the Adults
                                // family + first position only; every
                                // other section keeps its rail.
                                item(key = "lead-title-${section.title}") {
                                    Text(
                                        text = section.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                                val rows = section.items.chunked(3)
                                items(rows, key = { row -> "lead-${row.first().id}" }) { rowItems ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        rowItems.forEach { gridItem ->
                                            PosterCard(
                                                item = gridItem,
                                                onClick = { onItemClick(it, family) },
                                                modifier = Modifier.weight(1f),
                                                fillWidth = true,
                                            )
                                        }
                                        repeat(3 - rowItems.size) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            } else {
                                item(key = "rail-$index-${section.title}") {
                                    SectionRail(
                                        section = section,
                                        onItemClick = { onItemClick(it, family) },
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
