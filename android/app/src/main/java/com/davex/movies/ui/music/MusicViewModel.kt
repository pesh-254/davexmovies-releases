package com.davex.movies.ui.music

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davex.movies.data.AppGraph
import com.davex.movies.music.MovieBoxMusicShelf
import com.davex.movies.music.MusicTrack
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MusicUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val shelves: List<MovieBoxMusicShelf> = emptyList(),
    /** Non-null while a search query or category chip is active. */
    val resultTitle: String? = null,
    val results: List<MusicTrack> = emptyList(),
    val resultsLoading: Boolean = false,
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
            val shelves = runCatching { AppGraph.music.nativeShelves() }.getOrDefault(emptyList())
            _state.value = _state.value.copy(
                loading = false,
                error = if (shelves.isEmpty()) "Couldn't load MovieBox Music." else null,
                shelves = shelves,
            )
        }
    }

    /** Category chip: null query returns to the MovieBox Music category feed. */
    fun selectCategory(label: String, query: String?) {
        searchJob?.cancel()
        if (query == null) {
            _state.value = _state.value.copy(resultTitle = null, results = emptyList())
            return
        }
        _state.value = _state.value.copy(resultTitle = label, resultsLoading = true)
        searchJob = viewModelScope.launch {
            val results = runCatching { AppGraph.music.nativeSearch(query) }.getOrDefault(emptyList())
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
            val results = runCatching { AppGraph.music.nativeSearch(query) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(results = results, resultsLoading = false)
        }
    }
}
