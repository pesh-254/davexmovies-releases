package com.davex.movies.ui.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.davex.movies.data.model.Season
import com.davex.movies.data.model.TitleDetails
import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.repository.DavexRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface DetailsUiState {
    data object Loading : DetailsUiState
    data class Error(val message: String) : DetailsUiState
    data class Success(
        val details: TitleDetails,
        val seasons: List<Season> = emptyList(),
        val related: List<TitleItem> = emptyList(),
    ) : DetailsUiState
}

class DetailsViewModel(
    private val subjectId: String,
    private val family: String? = null,
    private val repository: DavexRepository = NetworkGraph.repository,
) : ViewModel() {

    private val _state = MutableStateFlow<DetailsUiState>(DetailsUiState.Loading)
    val state: StateFlow<DetailsUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        _state.value = DetailsUiState.Loading
        viewModelScope.launch {
            runCatching {
                if (family != null) repository.familyDetails(family, subjectId)
                else repository.details(subjectId)
            }
                .onSuccess { details ->
                    _state.value = DetailsUiState.Success(details)
                    loadExtras(details)
                }
                .onFailure {
                    _state.value = DetailsUiState.Error("Couldn't load this title.")
                }
        }
    }

    /** Seasons + related titles are best-effort: the page works without them. */
    private fun loadExtras(details: TitleDetails) {
        if (details.isSeries) {
            viewModelScope.launch {
                runCatching {
                    if (family != null) repository.familySeasons(family, details.id)
                    else repository.seasons(details.id)
                }
                    .onSuccess { seasons -> updateSuccess { it.copy(seasons = seasons) } }
            }
        }
        viewModelScope.launch {
            runCatching { repository.related(details) }
                .onSuccess { related -> updateSuccess { it.copy(related = related) } }
        }
    }

    private fun updateSuccess(transform: (DetailsUiState.Success) -> DetailsUiState.Success) {
        val current = _state.value
        if (current is DetailsUiState.Success) _state.value = transform(current)
    }

    companion object {
        fun factory(subjectId: String, family: String? = null): ViewModelProvider.Factory = viewModelFactory {
            initializer { DetailsViewModel(subjectId, family) }
        }
    }
}
