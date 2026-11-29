package com.davex.movies.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.repository.DavexRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val popular: List<String> = emptyList(),
    val suggestions: List<TitleItem> = emptyList(),
    val results: List<TitleItem> = emptyList(),
    val isSearching: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
)

class SearchViewModel(
    private val repository: DavexRepository = NetworkGraph.repository,
) : ViewModel() {

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var debounceJob: Job? = null
    private var nextPage: Int? = null
    private var loadingPage = false

    init {
        viewModelScope.launch {
            runCatching { repository.popularSearches() }
                .onSuccess { terms -> _state.update { it.copy(popular = terms) } }
        }
    }

    fun onQueryChange(raw: String) {
        _state.update { it.copy(query = raw, error = null) }
        debounceJob?.cancel()
        val query = raw.trim()
        if (query.isEmpty()) {
            _state.update { it.copy(results = emptyList(), suggestions = emptyList(), isSearching = false) }
            nextPage = null
            return
        }
        debounceJob = viewModelScope.launch {
            delay(400)
            launchSuggestions(query)
            runSearch(query, page = 1)
        }
    }

    fun submitPopular(term: String) {
        _state.update { it.copy(query = term) }
        debounceJob?.cancel()
        debounceJob = viewModelScope.launch {
            runSearch(term, page = 1)
        }
    }

    fun loadMore() {
        val query = _state.value.query.trim()
        val page = nextPage ?: return
        if (query.isEmpty() || loadingPage) return
        loadingPage = true
        viewModelScope.launch {
            runSearch(query, page = page)
            loadingPage = false
        }
    }

    private fun launchSuggestions(query: String) {
        viewModelScope.launch {
            runCatching { repository.suggestions(query) }
                .onSuccess { items ->
                    if (_state.value.query.trim() == query) {
                        _state.update { it.copy(suggestions = items) }
                    }
                }
        }
    }

    private suspend fun runSearch(query: String, page: Int) {
        _state.update { it.copy(isSearching = true) }
        runCatching { repository.search(query, page) }
            .onSuccess { result ->
                if (_state.value.query.trim() != query) return@onSuccess
                nextPage = if (result.hasMore) (result.nextPage ?: page + 1) else null
                _state.update { current ->
                    current.copy(
                        results = if (page == 1) result.items else current.results + result.items,
                        hasMore = result.hasMore,
                        isSearching = false,
                        error = null,
                    )
                }
            }
            .onFailure {
                if (_state.value.query.trim() == query) {
                    _state.update { it.copy(isSearching = false, error = "Search failed. Try again.") }
                }
            }
    }
}
