package com.davex.movies.ui.live

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.davex.movies.data.model.LiveItem
import com.davex.movies.data.remote.NetworkGraph
import com.davex.movies.data.repository.DavexRepository
import com.davex.movies.data.repository.IptvChannel
import com.davex.movies.data.repository.IptvRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class LiveTab { CHANNELS, WWE, FOOTBALL, BASKETBALL }

data class LiveUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val channels: List<IptvChannel> = emptyList(),
    val wwe: List<LiveItem> = emptyList(),
    val football: List<LiveItem> = emptyList(),
    val basketball: List<LiveItem> = emptyList(),
)

class LiveViewModel(
    private val repository: DavexRepository = NetworkGraph.repository,
    private val iptv: IptvRepository = IptvRepository(),
) : ViewModel() {

    private val _state = MutableStateFlow(LiveUiState())
    val state: StateFlow<LiveUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        _state.value = LiveUiState(loading = true)
        viewModelScope.launch {
            runCatching {
                coroutineScope {
                    val channels = async { runCatching { iptv.channels() }.getOrDefault(emptyList()) }
                    val wweSite = async { runCatching { repository.wweCatalogue() }.getOrDefault(emptyList()) }
                    val wweApi = async { runCatching { repository.wweEvents() }.getOrDefault(emptyList()) }
                    val football = async { runCatching { repository.sportsCatalogue("football") }.getOrDefault(emptyList()) }
                    val basketball = async { runCatching { repository.sportsCatalogue("basketball") }.getOrDefault(emptyList()) }
                    val wweMerged = (wweSite.await() + wweApi.await()).distinctBy { it.id }
                    LiveUiState(
                        loading = false,
                        channels = channels.await(),
                        wwe = wweMerged,
                        football = football.await(),
                        basketball = basketball.await(),
                    )
                }
            }.onSuccess { _state.value = it }
                .onFailure { _state.value = LiveUiState(loading = false, error = "Couldn't load live content.") }
        }
    }
}
