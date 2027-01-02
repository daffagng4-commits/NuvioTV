@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.iptv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.core.iptv.XtreamLiveChannel
import com.nuvio.tv.ui.screens.settings.XtreamConfigDialog
import com.nuvio.tv.ui.screens.settings.XtreamConfigViewModel
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

@Composable
fun IptvLiveScreen(
    showBuiltInHeader: Boolean = true,
    onPlayChannel: (
        channels: List<XtreamLiveChannel>,
        index: Int,
        playbackUrl: String,
        categoryId: String?,
        categoryName: String?,
    ) -> Unit,
    viewModel: IptvLiveViewModel = hiltViewModel(),
    configViewModel: XtreamConfigViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val configUiState by configViewModel.uiState.collectAsState()
    val channelListState = rememberLazyListState(
        initialFirstVisibleItemIndex = uiState.savedChannelScrollIndex,
    )
    val channelFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }

    LaunchedEffect(uiState.filteredChannels) {
        val validIds = uiState.filteredChannels.mapTo(HashSet()) { it.streamId }
        channelFocusRequesters.keys.retainAll(validIds)
    }

    LaunchedEffect(Unit) {
        viewModel.onScreenResumedFromPlayer()
    }

    DisposableEffect(channelListState) {
        onDispose {
            viewModel.updateChannelScrollIndex(channelListState.firstVisibleItemIndex)
        }
    }

    LaunchedEffect(uiState.pendingFocusStreamId, uiState.filteredChannels, uiState.isLoadingChannels) {
        val targetId = uiState.pendingFocusStreamId ?: return@LaunchedEffect
        if (uiState.isLoadingChannels) return@LaunchedEffect
        val targetIndex = uiState.filteredChannels.indexOfFirst { it.streamId == targetId }
        if (targetIndex < 0) {
            if (uiState.filteredChannels.isNotEmpty()) {
                viewModel.clearPendingFocusRestore()
            }
            return@LaunchedEffect
        }
        runCatching { channelListState.scrollToItem(targetIndex) }
        repeat(2) { withFrameNanos { } }
        var focused = false
        repeat(8) {
            val requester = channelFocusRequesters[targetId]
            if (requester != null && runCatching { requester.requestFocus() }.getOrDefault(false)) {
                focused = true
                return@repeat
            }
            delay(25)
            withFrameNanos { }
        }
        if (focused || uiState.filteredChannels.isNotEmpty()) {
            viewModel.clearPendingFocusRestore()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showBuiltInHeader) {
                    Text(
                        text = stringResource(R.string.nav_live_tv),
                        style = MaterialTheme.typography.headlineMedium,
                        color = NuvioTheme.colors.TextPrimary,
                    )
                }
                uiState.resumeChannel?.let { resume ->
                    Button(
                        onClick = {
                            val url = viewModel.buildPlaybackUrl(resume) ?: return@Button
                            val list = when {
                                uiState.recentChannels.any { it.streamId == resume.streamId } -> uiState.recentChannels
                                uiState.filteredChannels.any { it.streamId == resume.streamId } -> uiState.filteredChannels
                                else -> listOf(resume)
                            }
                            val idx = list.indexOfFirst { it.streamId == resume.streamId }.coerceAtLeast(0)
                            viewModel.recordChannelPlayed(resume)
                            onPlayChannel(list, idx, url, resume.categoryId, null)
                        },
                        colors = ButtonDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                            focusedContainerColor = Color.White,
                            contentColor = Color.White,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.iptv_live_resume_channel, resume.name),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { viewModel.refreshAll() },
                    colors = ButtonDefaults.colors(
                        containerColor = NuvioTheme.colors.BackgroundCard,
                        focusedContainerColor = Color.White,
                        contentColor = NuvioTheme.colors.TextPrimary,
                        focusedContentColor = Color.Black,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.iptv_live_refresh),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.iptv_live_refresh))
                }
                Button(
                    onClick = { configViewModel.openDialog() },
                    colors = ButtonDefaults.colors(
                        containerColor = NuvioTheme.colors.BackgroundCard,
                        focusedContainerColor = Color.White,
                        contentColor = NuvioTheme.colors.TextPrimary,
                        focusedContentColor = Color.Black,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCode2,
                        contentDescription = stringResource(R.string.iptv_live_account_qr),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.iptv_live_account_qr))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Left Pane: Pinned Favorites + Recent + Manage Hidden + Lazy-Loaded Categories
            LazyColumn(
                modifier = Modifier
                    .width(270.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(NuvioTheme.colors.BackgroundCard.copy(alpha = 0.65f))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = IptvLiveViewModel.FAVORITES_CATEGORY_ID) {
                    CategoryRow(
                        label = stringResource(R.string.iptv_live_favorites_category, uiState.favoriteIds.size),
                        selected = uiState.selectedCategoryId == IptvLiveViewModel.FAVORITES_CATEGORY_ID,
                        leadingIcon = Icons.Default.Star,
                        isHidden = false,
                        showManageBadge = false,
                        onClick = { viewModel.selectCategory(IptvLiveViewModel.FAVORITES_CATEGORY_ID) },
                        onLongClick = null,
                    )
                }

                item(key = IptvLiveViewModel.RECENT_CATEGORY_ID) {
                    CategoryRow(
                        label = stringResource(R.string.iptv_live_recent_category, uiState.recentChannels.size),
                        selected = uiState.selectedCategoryId == IptvLiveViewModel.RECENT_CATEGORY_ID,
                        leadingIcon = Icons.Default.History,
                        isHidden = false,
                        showManageBadge = false,
                        onClick = { viewModel.selectCategory(IptvLiveViewModel.RECENT_CATEGORY_ID) },
                        onLongClick = null,
                    )
                }

                if (uiState.allCategories.isNotEmpty()) {
                    item(key = "__manage_hidden__") {
                        CategoryRow(
                            label = if (uiState.showManageHiddenCategories) {
                                stringResource(R.string.iptv_live_done_hidden_categories)
                            } else {
                                stringResource(R.string.iptv_live_manage_hidden_categories, uiState.hiddenCategoryIds.size)
                            },
                            selected = uiState.showManageHiddenCategories,
                            leadingIcon = if (uiState.showManageHiddenCategories) {
                                Icons.Default.Visibility
                            } else {
                                Icons.Default.VisibilityOff
                            },
                            isHidden = false,
                            showManageBadge = false,
                            onClick = { viewModel.toggleManageHiddenCategories() },
                            onLongClick = null,
                        )
                    }
                }

                if (uiState.isLoadingCategories && uiState.categories.isEmpty()) {
                    item(key = "cat_loading") {
                        Text(
                            text = stringResource(R.string.iptv_live_loading_categories),
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextSecondary,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    items(
                        items = uiState.categories,
                        key = { "cat_${it.categoryId}" },
                    ) { category ->
                        val isHidden = category.categoryId in uiState.hiddenCategoryIds
                        CategoryRow(
                            label = category.categoryName,
                            selected = !uiState.showManageHiddenCategories &&
                                uiState.selectedCategoryId == category.categoryId,
                            leadingIcon = null,
                            isHidden = isHidden,
                            showManageBadge = uiState.showManageHiddenCategories,
                            onClick = {
                                if (uiState.showManageHiddenCategories) {
                                    viewModel.toggleHideCategory(category.categoryId)
                                } else {
                                    viewModel.selectCategory(category.categoryId)
                                }
                            },
                            onLongClick = { viewModel.toggleHideCategory(category.categoryId) },
                        )
                    }
                }
            }

            // Right Pane: In-Category Search + Fast Channel List
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(NuvioTheme.colors.BackgroundCard)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (uiState.searchQuery.isEmpty()) {
                            Text(
                                text = stringResource(R.string.iptv_live_search_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.colors.TextSecondary,
                            )
                        }
                        BasicTextField(
                            value = uiState.searchQuery,
                            onValueChange = { viewModel.onSearchQueryChanged(it) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = NuvioTheme.colors.TextPrimary,
                            ),
                            cursorBrush = SolidColor(Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onSearchQueryChanged("") }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.iptv_live_search_clear),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                when {
                    uiState.isLoadingChannels -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.iptv_live_loading_channels),
                                style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.colors.TextSecondary,
                            )
                        }
                    }
                    uiState.errorMessage != null -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = uiState.errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFFFECACA),
                            )
                        }
                    }
                    uiState.filteredChannels.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.iptv_live_empty_channels),
                                style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.colors.TextSecondary,
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            state = channelListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = uiState.filteredChannels,
                                key = { _, ch -> "ch_${ch.streamId}" },
                            ) { index, channel ->
                                val isFav = channel.streamId in uiState.favoriteIds
                                val rowFocusRequester = remember(channel.streamId) {
                                    FocusRequester().also { channelFocusRequesters[channel.streamId] = it }
                                }
                                ChannelRow(
                                    channel = channel,
                                    isFavorite = isFav,
                                    focusRequester = rowFocusRequester,
                                    onPlay = {
                                        val url = viewModel.buildPlaybackUrl(channel) ?: return@ChannelRow
                                        viewModel.recordChannelPlayed(channel)
                                        viewModel.updateChannelScrollIndex(index)
                                        onPlayChannel(
                                            uiState.filteredChannels,
                                            index,
                                            url,
                                            uiState.selectedCategoryId,
                                            viewModel.activeCategoryDisplayName(),
                                        )
                                    },
                                    onToggleFavorite = { viewModel.toggleFavorite(channel) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (configUiState.isDialogOpen) {
        XtreamConfigDialog(
            uiState = configUiState,
            onSelectFormat = { configViewModel.setPreferredFormat(it) },
            onDisconnect = { configViewModel.disconnectAccount() },
            onDismiss = { configViewModel.closeDialog() },
            onSaveManualCredentials = { url, user, pass, fmt ->
                configViewModel.saveManualCredentials(url, user, pass, fmt)
            },
        )
    }
}

@Composable
private fun CategoryRow(
    label: String,
    selected: Boolean,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector?,
    isHidden: Boolean,
    showManageBadge: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    var focused by remember { mutableStateOf(false) }
    val bgColor = when {
        focused -> Color.White
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
        else -> Color.Transparent
    }
    val fgColor = when {
        focused -> Color.Black
        selected -> Color.White
        else -> NuvioTheme.colors.TextSecondary
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isHidden && !focused) 0.55f else 1f)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (leadingIcon != null) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = fgColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = fgColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showManageBadge) {
                Icon(
                    imageVector = if (isHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = null,
                    tint = if (focused) Color.Black else if (isHidden) Color(0xFFFCA5A5) else Color(0xFF86EFAC),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ChannelRow(
    channel: XtreamLiveChannel,
    isFavorite: Boolean,
    focusRequester: FocusRequester,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    var rowFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .clip(RoundedCornerShape(12.dp))
                .background(if (rowFocused) Color.White else NuvioTheme.colors.BackgroundCard)
                .border(
                    width = if (rowFocused) 2.dp else 1.dp,
                    color = if (rowFocused) Color.White else Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(12.dp),
                )
                .onFocusChanged { rowFocused = it.isFocused }
                .combinedClickable(
                    onClick = onPlay,
                    onLongClick = onToggleFavorite,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!channel.streamIcon.isNullOrBlank()) {
                    AsyncImage(
                        model = channel.streamIcon,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.2f)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.LiveTv,
                            contentDescription = null,
                            tint = if (rowFocused) Color.Black else NuvioTheme.colors.TextSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (rowFocused) Color.Black else NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        IconButton(onClick = onToggleFavorite) {
            Icon(
                imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = stringResource(R.string.iptv_live_toggle_favorite),
                tint = if (isFavorite) Color(0xFFFACC15) else NuvioTheme.colors.TextSecondary,
            )
        }
    }
}
