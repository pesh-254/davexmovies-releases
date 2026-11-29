package com.davex.movies.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davex.movies.data.AppGraph
import com.davex.movies.data.local.ContinueWatchingEntry
import com.davex.movies.data.model.HomeSection
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.repository.DavexRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface HomeUiState {
    data object Loading : HomeUiState
    data class Error(val message: String) : HomeUiState
    data class Success(val sections: List<HomeSection>) : HomeUiState
}

/** Category tabs on Home, matching the website: All / Movies / Series / Anime. */
data class HomeCategory(val label: String, val tab: Int)

val HOME_CATEGORIES = listOf(
    HomeCategory("All", 0),
    HomeCategory("Movies", 1),
    HomeCategory("Series", 2),
    HomeCategory("Anime", 7),
)

class HomeViewModel(
    private val repository: DavexRepository = NetworkGraph.repository,
) : ViewModel() {

    private val _state = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private val _category = MutableStateFlow(HOME_CATEGORIES.first())
    val category: StateFlow<HomeCategory> = _category.asStateFlow()

    val continueWatching: StateFlow<List<ContinueWatchingEntry>> =
        AppGraph.settings.continueWatching
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        load()
    }

    fun selectCategory(category: HomeCategory) {
        if (category == _category.value) return
        _category.value = category
        load()
    }

    fun load() {
        _state.value = HomeUiState.Loading
        viewModelScope.launch {
            runCatching { repository.homeSections(tab = _category.value.tab) }
                .onSuccess { sections ->
                    _state.value = if (sections.isEmpty()) {
                        HomeUiState.Error("No titles came back. Pull to retry.")
                    } else {
                        HomeUiState.Success(sections)
                    }
                }
                .onFailure {
                    _state.value = HomeUiState.Error("Couldn't load the catalogue. Check your connection.")
                }
        }
    }
}
