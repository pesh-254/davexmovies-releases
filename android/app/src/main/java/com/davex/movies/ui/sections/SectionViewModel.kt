package com.davex.movies.ui.sections

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.davex.movies.data.model.HomeSection
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.repository.DavexRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SectionUiState {
    data object Loading : SectionUiState
    data class Error(val message: String) : SectionUiState
    data class Success(
        val sections: List<HomeSection>,
        val searchResults: List<TitleItem>? = null,
    ) : SectionUiState
}

/** One ViewModel for every content family (kids/adults/dramabox/short-tv). */
class SectionViewModel(
    private val family: String,
    private val repository: DavexRepository = NetworkGraph.repository,
) : ViewModel() {

    private val _state = MutableStateFlow<SectionUiState>(SectionUiState.Loading)
    val state: StateFlow<SectionUiState> = _state.asStateFlow()

    private var homeSections: List<HomeSection> = emptyList()
    private var searchJob: kotlinx.coroutines.Job? = null

    init {
        load()
    }

    fun load() {
        _state.value = SectionUiState.Loading
        viewModelScope.launch {
            runCatching { repository.familyHome(family) }
                .onSuccess { sections ->
                    homeSections = sections
                    _state.value = SectionUiState.Success(sections)
                }
                .onFailure { _state.value = SectionUiState.Error("Couldn't load this section.") }
        }
    }

    /** Section-scoped search, Davex's API first — same behaviour as the site. */
    fun search(query: String) {
        searchJob?.cancel()
        if (query.isBlank()) {
            _state.value = SectionUiState.Success(homeSections)
            return
        }
        searchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(350)
            runCatching { repository.familySearch(family, query) }
                .onSuccess { results ->
                    _state.value = SectionUiState.Success(homeSections, searchResults = results)
                }
        }
    }

    companion object {
        fun factory(family: String): ViewModelProvider.Factory = viewModelFactory {
            initializer { SectionViewModel(family) }
        }
    }
}
