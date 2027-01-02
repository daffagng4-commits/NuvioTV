package com.nuvio.tv.ui.screens.iptv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.iptv.XtreamAccountStore
import com.nuvio.tv.core.iptv.XtreamFavoritesStore
import com.nuvio.tv.core.iptv.XtreamLiveCategory
import com.nuvio.tv.core.iptv.XtreamLiveChannel
import com.nuvio.tv.core.iptv.XtreamRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class IptvLiveUiState(
    val isConfigured: Boolean = false,
    val categories: List<XtreamLiveCategory> = emptyList(),
    val selectedCategoryId: String = IptvLiveViewModel.FAVORITES_CATEGORY_ID,
    val rawChannels: List<XtreamLiveChannel> = emptyList(),
    val filteredChannels: List<XtreamLiveChannel> = emptyList(),
    val favoriteIds: Set<Int> = emptySet(),
    val searchQuery: String = "",
    val isLoadingCategories: Boolean = false,
    val isLoadingChannels: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
class IptvLiveViewModel @Inject constructor(
    private val accountStore: XtreamAccountStore,
    private val favoritesStore: XtreamFavoritesStore,
    private val xtreamRepository: XtreamRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        IptvLiveUiState(
            isConfigured = accountStore.isConfigured.value,
            favoriteIds = favoritesStore.favorites.value.map { it.streamId }.toSet(),
        ),
    )
    val uiState: StateFlow<IptvLiveUiState> = _uiState.asStateFlow()

    private var channelLoadJob: Job? = null

    init {
        viewModelScope.launch {
            favoritesStore.favorites.collect { favorites ->
                val ids = favorites.map { it.streamId }.toSet()
                _uiState.update { state ->
                    if (state.selectedCategoryId == FAVORITES_CATEGORY_ID) {
                        val raw = favorites.map { it.toLiveChannel() }
                        state.copy(
                            favoriteIds = ids,
                            rawChannels = raw,
                            filteredChannels = XtreamRepository.filterChannelsInMemory(raw, state.searchQuery),
                        )
                    } else {
                        state.copy(favoriteIds = ids)
                    }
                }
            }
        }

        viewModelScope.launch {
            accountStore.isConfigured.collect { configured ->
                _uiState.update { it.copy(isConfigured = configured) }
                if (configured) {
                    loadCategories(forceRefresh = false)
                } else {
                    channelLoadJob?.cancel()
                    xtreamRepository.clearCaches()
                    _uiState.value = IptvLiveUiState(
                        isConfigured = false,
                        favoriteIds = favoritesStore.favorites.value.map { it.streamId }.toSet(),
                    )
                }
            }
        }
    }

    fun loadCategories(forceRefresh: Boolean = false) {
        if (!accountStore.isConfigured.value) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCategories = true, errorMessage = null) }
            val result = xtreamRepository.getLiveCategories(forceRefresh = forceRefresh)
            result.onSuccess { categories ->
                _uiState.update { state ->
                    val currentValid = state.selectedCategoryId == FAVORITES_CATEGORY_ID ||
                        categories.any { it.categoryId == state.selectedCategoryId }
                    val nextSelected = when {
                        currentValid -> state.selectedCategoryId
                        favoritesStore.favorites.value.isNotEmpty() -> FAVORITES_CATEGORY_ID
                        categories.isNotEmpty() -> categories.first().categoryId
                        else -> FAVORITES_CATEGORY_ID
                    }
                    state.copy(
                        categories = categories,
                        selectedCategoryId = nextSelected,
                        isLoadingCategories = false,
                        errorMessage = null,
                    )
                }
                val selectedId = _uiState.value.selectedCategoryId
                if (selectedId == FAVORITES_CATEGORY_ID && favoritesStore.favorites.value.isEmpty() && categories.isNotEmpty()) {
                    selectCategory(categories.first().categoryId, forceRefresh = forceRefresh)
                } else {
                    selectCategory(selectedId, forceRefresh = forceRefresh)
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        isLoadingCategories = false,
                        errorMessage = error.message ?: "Gagal memuat kategori Live TV.",
                    )
                }
            }
        }
    }

    fun selectCategory(categoryId: String, forceRefresh: Boolean = false) {
        channelLoadJob?.cancel()
        if (categoryId == FAVORITES_CATEGORY_ID) {
            val raw = favoritesStore.favorites.value.map { it.toLiveChannel() }
            _uiState.update { state ->
                state.copy(
                    selectedCategoryId = FAVORITES_CATEGORY_ID,
                    rawChannels = raw,
                    filteredChannels = XtreamRepository.filterChannelsInMemory(raw, state.searchQuery),
                    isLoadingChannels = false,
                    errorMessage = null,
                )
            }
            return
        }

        if (!accountStore.isConfigured.value) return
        _uiState.update {
            it.copy(
                selectedCategoryId = categoryId,
                isLoadingChannels = true,
                errorMessage = null,
            )
        }
        channelLoadJob = viewModelScope.launch {
            val result = xtreamRepository.getLiveChannelsByCategory(categoryId, forceRefresh = forceRefresh)
            result.onSuccess { channels ->
                _uiState.update { state ->
                    if (state.selectedCategoryId != categoryId) return@update state
                    state.copy(
                        rawChannels = channels,
                        filteredChannels = XtreamRepository.filterChannelsInMemory(channels, state.searchQuery),
                        isLoadingChannels = false,
                        errorMessage = null,
                    )
                }
            }.onFailure { error ->
                _uiState.update { state ->
                    if (state.selectedCategoryId != categoryId) return@update state
                    state.copy(
                        rawChannels = emptyList(),
                        filteredChannels = emptyList(),
                        isLoadingChannels = false,
                        errorMessage = error.message ?: "Gagal memuat channel.",
                    )
                }
            }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filteredChannels = XtreamRepository.filterChannelsInMemory(state.rawChannels, query),
            )
        }
    }

    fun toggleFavorite(channel: XtreamLiveChannel) {
        favoritesStore.toggleFavorite(channel)
    }

    fun refreshAll() {
        xtreamRepository.clearCaches()
        loadCategories(forceRefresh = true)
    }

    fun buildPlaybackUrl(channel: XtreamLiveChannel): String? =
        xtreamRepository.buildPlaybackUrl(channel.streamId)

    companion object {
        const val FAVORITES_CATEGORY_ID = "__favorites__"
    }
}
