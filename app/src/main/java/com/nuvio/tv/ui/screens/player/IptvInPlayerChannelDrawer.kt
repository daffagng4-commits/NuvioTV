@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.core.iptv.XtreamChannelPreferencesStore
import com.nuvio.tv.core.iptv.XtreamFavoritesStore
import com.nuvio.tv.core.iptv.XtreamLiveCategory
import com.nuvio.tv.core.iptv.XtreamLiveChannel
import com.nuvio.tv.core.iptv.XtreamRepository
import com.nuvio.tv.ui.screens.iptv.IptvLiveViewModel
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class IptvDrawerUiState(
    val categories: List<XtreamLiveCategory> = emptyList(),
    val activeCategoryId: String = IptvLiveViewModel.FAVORITES_CATEGORY_ID,
    val activeCategoryName: String = "Live TV",
    val channels: List<XtreamLiveChannel> = emptyList(),
    val isLoadingChannels: Boolean = false,
    val focusedStreamId: Int? = null,
    val focusedEpg: com.nuvio.tv.core.iptv.XtreamShortEpgSummary = com.nuvio.tv.core.iptv.XtreamShortEpgSummary(),
)

@HiltViewModel
class IptvInPlayerDrawerViewModel @Inject constructor(
    private val xtreamRepository: XtreamRepository,
    private val favoritesStore: XtreamFavoritesStore,
    private val prefsStore: XtreamChannelPreferencesStore,
) : ViewModel() {
    private val initialSession = IptvLiveSessionHolder.activeSession()
    private val _uiState = MutableStateFlow(
        IptvDrawerUiState(
            activeCategoryId = initialSession?.categoryId ?: IptvLiveViewModel.FAVORITES_CATEGORY_ID,
            activeCategoryName = initialSession?.categoryName ?: "Live TV",
            channels = initialSession?.channels.orEmpty(),
        ),
    )
    val uiState: StateFlow<IptvDrawerUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var epgFocusJob: Job? = null

    fun onChannelFocused(streamId: Int) {
        if (_uiState.value.focusedStreamId == streamId) return
        epgFocusJob?.cancel()
        _uiState.update {
            it.copy(
                focusedStreamId = streamId,
                focusedEpg = com.nuvio.tv.core.iptv.XtreamShortEpgSummary(),
            )
        }
        epgFocusJob = viewModelScope.launch {
            delay(500L)
            val summary = xtreamRepository.getShortEpg(streamId = streamId, limit = 2)
            _uiState.update { state ->
                if (state.focusedStreamId != streamId) return@update state
                state.copy(focusedEpg = summary)
            }
        }
    }

    fun syncFromActiveSessionAndLoadCategories() {
        val session = IptvLiveSessionHolder.activeSession()
        if (session != null && session.channels.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    activeCategoryId = session.categoryId ?: it.activeCategoryId,
                    activeCategoryName = session.categoryName ?: it.activeCategoryName,
                    channels = session.channels,
                    isLoadingChannels = false,
                )
            }
        }
        viewModelScope.launch {
            val result = xtreamRepository.getLiveCategories(forceRefresh = false)
            result.onSuccess { allCats ->
                val hidden = prefsStore.hiddenCategoryIds.value
                _uiState.update { state ->
                    state.copy(categories = allCats.filterNot { it.categoryId in hidden })
                }
            }
        }
    }

    fun selectCategory(categoryId: String, categoryName: String) {
        loadJob?.cancel()
        when (categoryId) {
            IptvLiveViewModel.FAVORITES_CATEGORY_ID -> {
                _uiState.update {
                    it.copy(
                        activeCategoryId = categoryId,
                        activeCategoryName = categoryName,
                        channels = favoritesStore.favorites.value.map { fav -> fav.toLiveChannel() },
                        isLoadingChannels = false,
                    )
                }
            }
            IptvLiveViewModel.RECENT_CATEGORY_ID -> {
                _uiState.update {
                    it.copy(
                        activeCategoryId = categoryId,
                        activeCategoryName = categoryName,
                        channels = prefsStore.recentChannels.value.map { rec -> rec.toLiveChannel() },
                        isLoadingChannels = false,
                    )
                }
            }
            else -> {
                _uiState.update {
                    it.copy(
                        activeCategoryId = categoryId,
                        activeCategoryName = categoryName,
                        isLoadingChannels = true,
                    )
                }
                loadJob = viewModelScope.launch {
                    val result = xtreamRepository.getLiveChannelsByCategory(categoryId, forceRefresh = false)
                    result.onSuccess { list ->
                        _uiState.update { state ->
                            if (state.activeCategoryId != categoryId) return@update state
                            state.copy(channels = list, isLoadingChannels = false)
                        }
                    }.onFailure {
                        _uiState.update { state ->
                            if (state.activeCategoryId != categoryId) return@update state
                            state.copy(channels = emptyList(), isLoadingChannels = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun IptvInPlayerChannelDrawer(
    currentStreamId: Int?,
    previousChannelName: String?,
    onSelectChannel: (
        channel: XtreamLiveChannel,
        categoryId: String?,
        categoryName: String?,
        channels: List<XtreamLiveChannel>,
    ) -> Unit,
    onRecallPrevious: () -> Unit,
    onDismiss: () -> Unit,
    viewModel: IptvInPlayerDrawerViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val listState = rememberLazyListState()
    val focusRequesters = remember { mutableMapOf<Int, FocusRequester>() }

    LaunchedEffect(uiState.channels) {
        val validIds = uiState.channels.mapTo(HashSet()) { it.streamId }
        focusRequesters.keys.retainAll(validIds)
    }
    val favLabel = stringResource(R.string.iptv_live_favorites_category, 0).substringBefore(" (")
    val recentLabel = stringResource(R.string.iptv_live_recent_category, 0).substringBefore(" (")

    LaunchedEffect(Unit) {
        viewModel.syncFromActiveSessionAndLoadCategories()
    }

    LaunchedEffect(currentStreamId, uiState.channels, uiState.isLoadingChannels) {
        if (uiState.isLoadingChannels || uiState.channels.isEmpty()) return@LaunchedEffect
        val targetId = currentStreamId ?: uiState.channels.first().streamId
        val targetIndex = uiState.channels.indexOfFirst { it.streamId == targetId }.coerceAtLeast(0)
        runCatching { listState.scrollToItem(targetIndex) }
        repeat(2) { withFrameNanos { } }
        repeat(6) {
            val req = focusRequesters[targetId] ?: focusRequesters[uiState.channels.first().streamId]
            if (req != null && runCatching { req.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(20)
            withFrameNanos { }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(4f),
    ) {
        // Clickable scrim to close drawer without stopping live video
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.25f))
                .clickable(onClick = onDismiss),
        )

        // Transparent left overlay panel
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(360.dp)
                .fillMaxHeight()
                .background(Color(0xE60B0F17))
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header + Quick Recall chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = uiState.activeCategoryName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!previousChannelName.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onRecallPrevious,
                        colors = ButtonDefaults.colors(
                            containerColor = Color(0xFF1F2937),
                            focusedContainerColor = Color.White,
                            contentColor = Color.White,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.player_iptv_recall_chip, previousChannelName),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Compact category switcher row (strict lazy-load, LRU max 3)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                item(key = "drawer_fav") {
                    DrawerCategoryChip(
                        label = "★ $favLabel",
                        selected = uiState.activeCategoryId == IptvLiveViewModel.FAVORITES_CATEGORY_ID,
                        onClick = { viewModel.selectCategory(IptvLiveViewModel.FAVORITES_CATEGORY_ID, favLabel) },
                    )
                }
                item(key = "drawer_recent") {
                    DrawerCategoryChip(
                        label = "⏱ $recentLabel",
                        selected = uiState.activeCategoryId == IptvLiveViewModel.RECENT_CATEGORY_ID,
                        onClick = { viewModel.selectCategory(IptvLiveViewModel.RECENT_CATEGORY_ID, recentLabel) },
                    )
                }
                items(
                    items = uiState.categories,
                    key = { "drawer_cat_${it.categoryId}" },
                ) { cat ->
                    DrawerCategoryChip(
                        label = cat.categoryName,
                        selected = uiState.activeCategoryId == cat.categoryId,
                        onClick = { viewModel.selectCategory(cat.categoryId, cat.categoryName) },
                    )
                }
            }

            // Channel list
            when {
                uiState.isLoadingChannels -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.iptv_live_loading_channels),
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextSecondary,
                        )
                    }
                }
                uiState.channels.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.player_iptv_drawer_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextSecondary,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        items(
                            items = uiState.channels,
                            key = { "drawer_ch_${it.streamId}" },
                        ) { channel ->
                            val isCurrent = channel.streamId == currentStreamId
                            val req = remember(channel.streamId) {
                                FocusRequester().also { focusRequesters[channel.streamId] = it }
                            }
                            DrawerChannelRow(
                                channel = channel,
                                isCurrent = isCurrent,
                                focusRequester = req,
                                onFocused = { viewModel.onChannelFocused(channel.streamId) },
                                onClick = {
                                    onSelectChannel(
                                        channel,
                                        uiState.activeCategoryId,
                                        uiState.activeCategoryName,
                                        uiState.channels,
                                    )
                                },
                            )
                        }
                    }
                    if (!uiState.focusedEpg.isEmpty) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            uiState.focusedEpg.now?.let { now ->
                                Text(
                                    text = "${stringResource(R.string.iptv_osd_now_label)}: ${now.title}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            uiState.focusedEpg.next?.let { next ->
                                Text(
                                    text = "${stringResource(R.string.iptv_osd_next_label)}: ${next.title}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NuvioTheme.colors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerCategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Color.White
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
        else -> Color(0xFF1F2937)
    }
    val fg = when {
        focused -> Color.Black
        else -> Color.White
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun DrawerChannelRow(
    channel: XtreamLiveChannel,
    isCurrent: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Color.White
        isCurrent -> MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
        else -> Color(0x99181C24)
    }
    val fg = if (focused) Color.Black else Color.White
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(
                width = if (focused || isCurrent) 1.5.dp else 0.5.dp,
                color = if (focused) Color.White else if (isCurrent) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f),
                shape = RoundedCornerShape(10.dp),
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!channel.streamIcon.isNullOrBlank()) {
            AsyncImage(
                model = channel.streamIcon,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.25f)),
            )
        } else {
            Icon(
                imageVector = Icons.Default.LiveTv,
                contentDescription = null,
                tint = fg.copy(alpha = 0.75f),
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            text = channel.name,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (isCurrent || focused) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
