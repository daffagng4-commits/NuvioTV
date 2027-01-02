package com.nuvio.tv.ui.screens.iptv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.iptv.XtreamAccountStore
import com.nuvio.tv.core.iptv.XtreamChannelPreferencesStore
import com.nuvio.tv.core.iptv.XtreamFavoritesStore
import com.nuvio.tv.core.iptv.XtreamLiveCategory
import com.nuvio.tv.core.iptv.XtreamLiveChannel
import com.nuvio.tv.core.iptv.XtreamRepository
import com.nuvio.tv.ui.screens.player.IptvLiveSessionHolder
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
    val allCategories: List<XtreamLiveCategory> = emptyList(),
    val categories: List<XtreamLiveCategory> = emptyList(),
    val hiddenCategoryIds: Set<String> = emptySet(),
    val showManageHiddenCategories: Boolean = false,
    val selectedCategoryId: String = IptvLiveViewModel.FAVORITES_CATEGORY_ID,
    val rawChannels: List<XtreamLiveChannel> = emptyList(),
    val filteredChannels: List<XtreamLiveChannel> = emptyList(),
    val favoriteIds: Set<Int> = emptySet(),
    val recentChannels: List<XtreamLiveChannel> = emptyList(),
    val resumeChannel: XtreamLiveChannel? = null,
    val pendingFocusStreamId: Int? = null,
    val savedChannelScrollIndex: Int = 0,
    val searchQuery: String = "",
    val isLoadingCategories: Boolean = false,
    val isLoadingChannels: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
class IptvLiveViewModel @Inject constructor(
    private val accountStore: XtreamAccountStore,
    private val favoritesStore: XtreamFavoritesStore,
    private val prefsStore: XtreamChannelPreferencesStore,
    private val xtreamRepository: XtreamRepository,
) : ViewModel() {
    private val initialRecent = prefsStore.recentChannels.value.map { it.toLiveChannel() }
    private val _uiState = MutableStateFlow(
        IptvLiveUiState(
            isConfigured = accountStore.isConfigured.value,
            hiddenCategoryIds = prefsStore.hiddenCategoryIds.value,
            favoriteIds = favoritesStore.favorites.value.map { it.streamId }.toSet(),
            recentChannels = initialRecent,
            resumeChannel = IptvLiveSessionHolder.lastWatchedChannel() ?: initialRecent.firstOrNull(),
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
            prefsStore.recentChannels.collect { recent ->
                val recentLive = recent.map { it.toLiveChannel() }
                _uiState.update { state ->
                    val resume = IptvLiveSessionHolder.lastWatchedChannel() ?: recentLive.firstOrNull()
                    if (state.selectedCategoryId == RECENT_CATEGORY_ID) {
                        state.copy(
                            recentChannels = recentLive,
                            resumeChannel = resume,
                            rawChannels = recentLive,
                            filteredChannels = XtreamRepository.filterChannelsInMemory(recentLive, state.searchQuery),
                        )
                    } else {
                        state.copy(
                            recentChannels = recentLive,
                            resumeChannel = resume,
                        )
                    }
                }
            }
        }

        viewModelScope.launch {
            prefsStore.hiddenCategoryIds.collect { hiddenIds ->
                _uiState.update { state ->
                    state.copy(
                        hiddenCategoryIds = hiddenIds,
                        categories = filterDisplayedCategories(
                            allCategories = state.allCategories,
                            hiddenIds = hiddenIds,
                            showManageHidden = state.showManageHiddenCategories,
                        ),
                    )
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
                        hiddenCategoryIds = prefsStore.hiddenCategoryIds.value,
                        favoriteIds = favoritesStore.favorites.value.map { it.streamId }.toSet(),
                        recentChannels = prefsStore.recentChannels.value.map { it.toLiveChannel() },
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
            result.onSuccess { allCategories ->
                val hiddenIds = prefsStore.hiddenCategoryIds.value
                val visibleCategories = filterDisplayedCategories(
                    allCategories = allCategories,
                    hiddenIds = hiddenIds,
                    showManageHidden = _uiState.value.showManageHiddenCategories,
                )
                _uiState.update { state ->
                    val currentValid = state.selectedCategoryId == FAVORITES_CATEGORY_ID ||
                        state.selectedCategoryId == RECENT_CATEGORY_ID ||
                        visibleCategories.any { it.categoryId == state.selectedCategoryId }
                    val nextSelected = when {
                        currentValid -> state.selectedCategoryId
                        favoritesStore.favorites.value.isNotEmpty() -> FAVORITES_CATEGORY_ID
                        prefsStore.recentChannels.value.isNotEmpty() -> RECENT_CATEGORY_ID
                        visibleCategories.isNotEmpty() -> visibleCategories.first().categoryId
                        else -> FAVORITES_CATEGORY_ID
                    }
                    state.copy(
                        allCategories = allCategories,
                        categories = visibleCategories,
                        selectedCategoryId = nextSelected,
                        isLoadingCategories = false,
                        errorMessage = null,
                    )
                }
                val selectedId = _uiState.value.selectedCategoryId
                if (selectedId == FAVORITES_CATEGORY_ID &&
                    favoritesStore.favorites.value.isEmpty() &&
                    prefsStore.recentChannels.value.isEmpty() &&
                    visibleCategories.isNotEmpty()
                ) {
                    selectCategory(visibleCategories.first().categoryId, forceRefresh = forceRefresh)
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
        if (categoryId == RECENT_CATEGORY_ID) {
            val raw = prefsStore.recentChannels.value.map { it.toLiveChannel() }
            _uiState.update { state ->
                state.copy(
                    selectedCategoryId = RECENT_CATEGORY_ID,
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

    fun toggleHideCategory(categoryId: String) {
        if (categoryId == FAVORITES_CATEGORY_ID || categoryId == RECENT_CATEGORY_ID) return
        val nowHidden = prefsStore.toggleHideCategory(categoryId)
        val state = _uiState.value
        if (nowHidden && !state.showManageHiddenCategories && state.selectedCategoryId == categoryId) {
            val fallback = state.allCategories
                .firstOrNull { it.categoryId !in prefsStore.hiddenCategoryIds.value }
                ?.categoryId
                ?: FAVORITES_CATEGORY_ID
            selectCategory(fallback)
        }
    }

    fun toggleManageHiddenCategories() {
        _uiState.update { state ->
            val next = !state.showManageHiddenCategories
            state.copy(
                showManageHiddenCategories = next,
                categories = filterDisplayedCategories(
                    allCategories = state.allCategories,
                    hiddenIds = state.hiddenCategoryIds,
                    showManageHidden = next,
                ),
            )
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

    fun recordChannelPlayed(channel: XtreamLiveChannel) {
        prefsStore.recordRecent(channel)
        _uiState.update { it.copy(resumeChannel = channel) }
    }

    fun onScreenResumedFromPlayer() {
        val targetStreamId = IptvLiveSessionHolder.consumePendingReturnFocusStreamId() ?: return
        val lastWatched = IptvLiveSessionHolder.lastWatchedChannel()
        val lastCategoryId = IptvLiveSessionHolder.lastWatchedCategoryId()
        val state = _uiState.value
        val resume = lastWatched ?: state.recentChannels.firstOrNull()

        val inFiltered = state.filteredChannels.any { it.streamId == targetStreamId }
        val inRaw = state.rawChannels.any { it.streamId == targetStreamId }

        _uiState.update {
            it.copy(
                resumeChannel = resume,
                pendingFocusStreamId = targetStreamId,
                searchQuery = if (!inFiltered && inRaw) "" else it.searchQuery,
                filteredChannels = if (!inFiltered && inRaw) it.rawChannels else it.filteredChannels,
            )
        }

        if (!inFiltered && !inRaw) {
            val targetCat = when {
                lastCategoryId == FAVORITES_CATEGORY_ID -> FAVORITES_CATEGORY_ID
                lastCategoryId == RECENT_CATEGORY_ID -> RECENT_CATEGORY_ID
                lastCategoryId != null &&
                    lastCategoryId !in prefsStore.hiddenCategoryIds.value &&
                    state.allCategories.any { it.categoryId == lastCategoryId } -> lastCategoryId
                state.recentChannels.any { it.streamId == targetStreamId } -> RECENT_CATEGORY_ID
                else -> null
            }
            if (targetCat != null && targetCat != _uiState.value.selectedCategoryId) {
                selectCategory(targetCat)
            }
        }
    }

    fun clearPendingFocusRestore() {
        _uiState.update { it.copy(pendingFocusStreamId = null) }
    }

    fun updateChannelScrollIndex(index: Int) {
        if (index >= 0) {
            _uiState.update { it.copy(savedChannelScrollIndex = index) }
        }
    }

    fun activeCategoryDisplayName(): String {
        val state = _uiState.value
        return when (state.selectedCategoryId) {
            FAVORITES_CATEGORY_ID -> "Favorites"
            RECENT_CATEGORY_ID -> "Recent"
            else -> state.allCategories.firstOrNull { it.categoryId == state.selectedCategoryId }?.categoryName ?: "Live TV"
        }
    }

    fun refreshAll() {
        xtreamRepository.clearCaches()
        loadCategories(forceRefresh = true)
    }

    fun buildPlaybackUrl(channel: XtreamLiveChannel): String? =
        xtreamRepository.buildPlaybackUrl(channel.streamId)

    private fun filterDisplayedCategories(
        allCategories: List<XtreamLiveCategory>,
        hiddenIds: Set<String>,
        showManageHidden: Boolean,
    ): List<XtreamLiveCategory> = if (showManageHidden) {
        allCategories
    } else {
        allCategories.filterNot { it.categoryId in hiddenIds }
    }

    companion object {
        const val FAVORITES_CATEGORY_ID = "__favorites__"
        const val RECENT_CATEGORY_ID = "__recent__"
    }
}
