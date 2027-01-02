@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.theme.NuvioTheme

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.storage.AppCacheCleaner
import com.nuvio.tv.ui.components.MemberBrandWordmark
import com.nuvio.tv.ui.components.NuvioDialog
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AboutScreen(
    onNavigateToSupportersContributors: () -> Unit = {},
    onNavigateToLicensesAttributions: () -> Unit = {},
    onBackPress: () -> Unit = {}
) {
    BackHandler { onBackPress() }

    SettingsStandaloneScaffold(
        title = stringResource(R.string.about_title),
        subtitle = stringResource(R.string.about_subtitle)
    ) {
        AboutSettingsContent(
            onNavigateToSupportersContributors = onNavigateToSupportersContributors,
            onNavigateToLicensesAttributions = onNavigateToLicensesAttributions
        )
    }
}

@Composable
fun AboutSettingsContent(
    onNavigateToSupportersContributors: () -> Unit = {},
    onNavigateToLicensesAttributions: () -> Unit = {},
    initialFocusRequester: FocusRequester? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localBackupViewModel: LocalBackupViewModel = hiltViewModel()
    val localBackupUiState by localBackupViewModel.uiState.collectAsState()
    val companionHubViewModel: CompanionHubViewModel = hiltViewModel()
    val companionHubUiState by companionHubViewModel.uiState.collectAsState()
    val xtreamConfigViewModel: XtreamConfigViewModel = hiltViewModel()
    val xtreamUiState by xtreamConfigViewModel.uiState.collectAsState()
    var cacheSizeLabel by remember { mutableStateOf("...") }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var isClearingCache by remember { mutableStateOf(false) }

    LaunchedEffect(context) {
        cacheSizeLabel = withContext(Dispatchers.IO) {
            AppCacheCleaner.measureCache(context.cacheDir).formattedSize
        }
    }
    val aboutScrollState = rememberScrollState()
    var firstRowFocused by remember { mutableStateOf(false) }
    val firstRowModifier = Modifier.onFocusChanged { firstRowFocused = it.isFocused }
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val aboutBringIntoViewSpec = remember(aboutScrollState, defaultBringIntoViewSpec) {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec = defaultBringIntoViewSpec.scrollAnimationSpec

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                return if (firstRowFocused && offset + aboutScrollState.value + size <= containerSize) {
                    -aboutScrollState.value.toFloat()
                } else {
                    defaultBringIntoViewSpec.calculateScrollDistance(offset, size, containerSize)
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.about_title),
            subtitle = stringResource(R.string.about_subtitle)
        )

        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            title = null
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides aboutBringIntoViewSpec) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(aboutScrollState),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultBringIntoViewSpec) {
                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))

                            MemberBrandWordmark(
                                height = 40.dp,
                                contentDescription = stringResource(R.string.cd_nuvio_logo)
                            )

                            Text(
                                text = stringResource(R.string.about_made_with_love),
                                style = MaterialTheme.typography.labelSmall,
                                color = NuvioTheme.colors.TextSecondary,
                                textAlign = TextAlign.Center
                            )

                            Text(
                                text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                                style = MaterialTheme.typography.labelSmall,
                                color = NuvioTheme.colors.TextSecondary,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))

                            if (AppFeaturePolicy.inAppUpdatesEnabled) {
                                UpdateChannelSettings(initialFocusRequester, modifier = firstRowModifier)
                            }

                            SettingsActionRow(
                                title = stringResource(R.string.local_backup_title),
                                subtitle = stringResource(R.string.local_backup_row_subtitle),
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = { localBackupViewModel.openBackupDialog() }
                            )

                            SettingsActionRow(
                                title = stringResource(R.string.companion_hub_title),
                                subtitle = stringResource(R.string.companion_hub_row_subtitle),
                                value = if (companionHubUiState.runtime.isRunning) {
                                    ":${companionHubUiState.runtime.port} · ${companionHubUiState.runtime.pairedDeviceCount} HP"
                                } else {
                                    stringResource(R.string.companion_hub_status_off)
                                },
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = { companionHubViewModel.openDialog() }
                            )

                            SettingsActionRow(
                                title = stringResource(R.string.iptv_lite_title),
                                subtitle = stringResource(R.string.iptv_lite_row_subtitle),
                                value = if (xtreamUiState.isConfigured && !xtreamUiState.connectedHost.isNullOrBlank()) {
                                    xtreamUiState.connectedHost.orEmpty()
                                } else {
                                    stringResource(R.string.iptv_lite_not_configured)
                                },
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = { xtreamConfigViewModel.openDialog() }
                            )

                            SettingsActionRow(
                                title = stringResource(R.string.cache_cleaner_title),
                                subtitle = stringResource(R.string.cache_cleaner_row_subtitle),
                                value = stringResource(R.string.cache_cleaner_value, cacheSizeLabel),
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = { showClearCacheDialog = true }
                            )

                            SettingsActionRow(
                                title = stringResource(R.string.about_privacy_policy),
                                subtitle = stringResource(R.string.about_privacy_policy_subtitle),
                                trailingIcon = Icons.AutoMirrored.Filled.OpenInNew,
                                modifier = if (!AppFeaturePolicy.inAppUpdatesEnabled) {
                                    firstRowModifier.then(
                                        if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester)
                                        else Modifier
                                    )
                                } else {
                                    Modifier
                                },
                                onClick = {
                                    val intent = Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://nuvio.tv/privacy-policy")
                                    )
                                    context.startActivity(intent)
                                }
                            )

                            if (AppFeaturePolicy.supportNuvioEnabled) {
                                SettingsActionRow(
                                    title = stringResource(R.string.support_nuvio_name),
                                    subtitle = stringResource(R.string.about_supporters_contributors_subtitle),
                                    trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    onClick = onNavigateToSupportersContributors
                                )
                            }

                            SettingsActionRow(
                                title = stringResource(R.string.about_licenses_attributions),
                                subtitle = stringResource(R.string.about_licenses_attributions_subtitle),
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = onNavigateToLicensesAttributions
                            )
                        }
                    }
                }
                SettingsVerticalScrollIndicators(state = aboutScrollState)
            }
        }
    }

    if (localBackupUiState.isDialogOpen) {
        LocalBackupDialog(
            uiState = localBackupUiState,
            onConfirmRestore = { localBackupViewModel.confirmPendingRestore() },
            onRejectRestore = { localBackupViewModel.rejectPendingRestore() },
            onDismiss = { localBackupViewModel.closeDialog() }
        )
    }

    if (companionHubUiState.isDialogOpen) {
        CompanionHubDialog(
            uiState = companionHubUiState,
            onToggleEnabled = { companionHubViewModel.toggleHubEnabled() },
            onRegeneratePin = { companionHubViewModel.regeneratePin() },
            onRevokeAll = { companionHubViewModel.revokeAllDevices() },
            onDismiss = { companionHubViewModel.closeDialog() }
        )
    }

    if (xtreamUiState.isDialogOpen) {
        XtreamConfigDialog(
            uiState = xtreamUiState,
            onSelectFormat = { xtreamConfigViewModel.setPreferredFormat(it) },
            onDisconnect = { xtreamConfigViewModel.disconnectAccount() },
            onDismiss = { xtreamConfigViewModel.closeDialog() },
            onSaveManualCredentials = { url, user, pass, fmt ->
                xtreamConfigViewModel.saveManualCredentials(url, user, pass, fmt)
            },
        )
    }

    if (showClearCacheDialog) {
        NuvioDialog(
            onDismiss = { if (!isClearingCache) showClearCacheDialog = false },
            title = stringResource(R.string.cache_cleaner_dialog_title),
            subtitle = stringResource(R.string.cache_cleaner_dialog_subtitle, cacheSizeLabel),
            suppressFirstKeyUp = false
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
                Text(
                    text = stringResource(R.string.cache_cleaner_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                    Button(
                        enabled = !isClearingCache,
                        onClick = {
                            isClearingCache = true
                            scope.launch {
                                val updatedSize = withContext(Dispatchers.IO) {
                                    AppCacheCleaner.clearSafeCaches(context)
                                    AppCacheCleaner.measureCache(context.cacheDir).formattedSize
                                }
                                cacheSizeLabel = updatedSize
                                isClearingCache = false
                                showClearCacheDialog = false
                            }
                        }
                    ) {
                        Text(stringResource(R.string.cache_cleaner_btn_confirm))
                    }
                    Button(
                        enabled = !isClearingCache,
                        onClick = { showClearCacheDialog = false }
                    ) {
                        Text(stringResource(R.string.local_backup_btn_cancel))
                    }
                }
            }
        }
    }
}
