package com.davex.movies.ui.music

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davex.movies.data.AppGraph
import com.davex.movies.music.MusicTrack
import com.davex.movies.music.YtmShelf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MusicCollection(
    val title: String,
    val tracks: List<MusicTrack>,
)

data class MusicUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val nativeShelves: List<Pair<String, List<MusicTrack>>> = emptyList(),
    val ytmShelves: List<YtmShelf> = emptyList(),
    /** Non-null while a search query or category chip is active. */
    val resultTitle: String? = null,
    val results: List<MusicTrack> = emptyList(),
    val resultsLoading: Boolean = false,
    val collection: MusicCollection? = null,
    val collectionLoading: Boolean = false,
)

class MusicViewModel : ViewModel() {

    private val _state = MutableStateFlow(MusicUiState())
    val state: StateFlow<MusicUiState> = _state.asStateFlow()
    private var searchJob: Job? = null

    init {
        loadHome()
    }

    fun loadHome() {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            val native = runCatching { AppGraph.music.nativeShelves() }.getOrDefault(emptyList())
            val ytm = runCatching { AppGraph.music.ytmShelves() }.getOrDefault(emptyList())
            _state.value = _state.value.copy(
                loading = false,
                error = if (native.isEmpty() && ytm.isEmpty()) "Couldn't load music." else null,
                nativeShelves = native,
                ytmShelves = ytm,
            )
        }
    }

    /** Category chip: null query = back to the shelves home. */
    fun selectCategory(label: String, query: String?) {
        searchJob?.cancel()
        if (query == null) {
            _state.value = _state.value.copy(resultTitle = null, results = emptyList())
            return
        }
        _state.value = _state.value.copy(resultTitle = label, resultsLoading = true)
        searchJob = viewModelScope.launch {
            val results = runCatching { AppGraph.music.ytmSearch(query) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(results = results, resultsLoading = false)
        }
    }

    fun search(query: String) {
        searchJob?.cancel()
        if (query.isBlank()) {
            _state.value = _state.value.copy(resultTitle = null, results = emptyList())
            return
        }
        _state.value = _state.value.copy(resultTitle = "Results for \"$query\"", resultsLoading = true)
        searchJob = viewModelScope.launch {
            delay(400)
            // Native catalogue first, then the YTM catalogue — like the site.
            val native = runCatching { AppGraph.music.nativeSearch(query) }.getOrDefault(emptyList())
            val ytm = runCatching { AppGraph.music.ytmSearch(query) }.getOrDefault(emptyList())
            val seen = native.map { it.id }.toSet()
            _state.value = _state.value.copy(
                results = native + ytm.filter { it.id !in seen },
                resultsLoading = false,
            )
        }
    }

    fun openCollection(kind: String, id: String, title: String) {
        _state.value = _state.value.copy(collectionLoading = true, collection = MusicCollection(title, emptyList()))
        viewModelScope.launch {
            val tracks = runCatching { AppGraph.music.ytmCollection(kind, id) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(
                collection = MusicCollection(title, tracks),
                collectionLoading = false,
            )
        }
    }

    fun closeCollection() {
        _state.value = _state.value.copy(collection = null, collectionLoading = false)
    }
}
