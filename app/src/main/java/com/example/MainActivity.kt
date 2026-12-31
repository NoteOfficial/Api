package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.FluxFetchViewModel
import com.example.ui.FluxTab
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.QueueScreen
import com.example.ui.screens.VaultSettingsScreen
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.FluxFetchTheme
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.TextSecondary

class MainActivity : ComponentActivity() {

    private val viewModel: FluxFetchViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        handleShareIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            FluxFetchTheme(signatureRgbGlass = settings.signatureRgbGlass) {
                FluxFetchRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            viewModel.handleIncomingShareUrl(sharedText)
        }
    }
}

@Composable
private fun FluxFetchRoot(viewModel: FluxFetchViewModel) {
    val context = LocalContext.current
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val inspectionState by viewModel.inspectionState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val queueTasks by viewModel.queueTasks.collectAsStateWithLifecycle()
    val libraryTasks by viewModel.libraryTasks.collectAsStateWithLifecycle()
    val libraryFilter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val guardStatus by viewModel.guardStatus.collectAsStateWithLifecycle()
    val vaultSummary by viewModel.vaultSummary.collectAsStateWithLifecycle()
    val vaultHealth by viewModel.vaultHealth.collectAsStateWithLifecycle()
    val tempUsageBytes by viewModel.tempUsageBytes.collectAsStateWithLifecycle()
    val compatibilityStatus by viewModel.compatibilityStatus.collectAsStateWithLifecycle()
    val isCheckingManifest by viewModel.isCheckingManifest.collectAsStateWithLifecycle()
    val logs by viewModel.diagnosticLogs.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val activeQueueCount = remember(queueTasks) {
        queueTasks.count { it.statusEnum.isActive || it.status == "QUEUED" }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.enqueueSelected()
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    // Back from secondary tabs returns cleanly to Home
    BackHandler(enabled = selectedTab != FluxTab.HOME) {
        viewModel.selectTab(FluxTab.HOME)
    }

    val requestDownloadWithNotificationCheck: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.enqueueSelected()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid)
    ) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = ObsidianVoid,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    FluxBottomBar(
                        selectedTab = selectedTab,
                        activeQueueCount = activeQueueCount,
                        onSelectTab = viewModel::selectTab
                    )
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    FluxNavRail(
                        selectedTab = selectedTab,
                        activeQueueCount = activeQueueCount,
                        onSelectTab = viewModel::selectTab
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier.widthIn(max = 720.dp)
                    Crossfade(
                        targetState = selectedTab,
                        animationSpec = tween(durationMillis = 190),
                        label = "tab_crossfade"
                    ) { tab ->
                        when (tab) {
                            FluxTab.HOME -> HomeScreen(
                                urlInput = urlInput,
                                inspectionState = inspectionState,
                                settings = settings,
                                engineName = viewModel.engineName,
                                isChaquopyBundled = viewModel.isChaquopyBundled,
                                onUrlChanged = viewModel::updateUrlInput,
                                onInspect = viewModel::inspectCurrentUrl,
                                onSelectFormat = viewModel::selectFormat,
                                onToggleGalleryItem = viewModel::toggleGalleryItem,
                                onSelectAllGallery = viewModel::selectAllGallery,
                                onClearGallerySelection = viewModel::clearGallerySelection,
                                onDownloadSelectedGallery = viewModel::downloadSelectedGallery,
                                onDownloadAllGallery = viewModel::downloadAllGallery,
                                onDownloadSingleGalleryItem = viewModel::downloadSingleGalleryItem,
                                onBatchInspectLinks = viewModel::batchInspectAndQueue,
                                onDownloadClick = requestDownloadWithNotificationCheck,
                                onNotify = viewModel::postMessage,
                                modifier = contentModifier
                            )
                            FluxTab.QUEUE -> QueueScreen(
                                tasks = queueTasks,
                                settings = settings,
                                guardStatus = guardStatus,
                                onWifiOnlyChange = viewModel::setWifiOnly,
                                onPause = viewModel::pauseTask,
                                onResume = viewModel::resumeTask,
                                onCancel = viewModel::cancelTask,
                                onPauseAll = viewModel::pauseAll,
                                onResumeAll = viewModel::resumeAll,
                                onRetryFailed = viewModel::retryAllFailed,
                                modifier = contentModifier
                            )
                            FluxTab.LIBRARY -> LibraryScreen(
                                items = libraryTasks,
                                activeFilter = libraryFilter,
                                onSelectFilter = viewModel::setLibraryFilter,
                                onDelete = viewModel::deleteTask,
                                onNotify = viewModel::postMessage,
                                modifier = contentModifier
                            )
                            FluxTab.VAULT -> VaultSettingsScreen(
                                settings = settings,
                                vaultSummary = vaultSummary,
                                vaultHealth = vaultHealth,
                                tempUsageBytes = tempUsageBytes,
                                compatibilityStatus = compatibilityStatus,
                                isCheckingManifest = isCheckingManifest,
                                logs = logs,
                                onToggleCookieVault = viewModel::setCookieVaultEnabled,
                                onSaveCookies = viewModel::saveCookies,
                                onMergeCapturedCookies = viewModel::mergeCapturedPlatformCookies,
                                onVerifyVault = viewModel::verifyVaultHealth,
                                onUpdateProfileName = viewModel::setVaultProfileName,
                                onClearCookies = viewModel::clearCookies,
                                onConcurrencyChange = viewModel::setMaxConcurrency,
                                onSpeedCapChange = viewModel::setSpeedCapKbps,
                                onSignatureRgbChange = viewModel::setSignatureRgbGlass,
                                onAutoClipboardChange = viewModel::setAutoClipboardCheck,
                                onWifiOnlyChange = viewModel::setWifiOnly,
                                onDefaultQualityChange = viewModel::setDefaultQuality,
                                onManifestUrlChange = viewModel::setManifestUrl,
                                onCheckManifest = viewModel::checkCompatibilityManifest,
                                onCleanTemp = viewModel::cleanTempFiles,
                                onBuildLogIntent = viewModel::buildSanitizedLogShareIntent,
                                onNotify = viewModel::postMessage,
                                modifier = contentModifier
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FluxBottomBar(
    selectedTab: FluxTab,
    activeQueueCount: Int,
    onSelectTab: (FluxTab) -> Unit
) {
    NavigationBar(
        containerColor = ObsidianDeep,
        contentColor = TextSecondary
    ) {
        FluxTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = { TabIcon(tab = tab, selected = selected, activeQueueCount = activeQueueCount) },
                label = {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelLarge
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = ElectricCyan,
                    selectedTextColor = ElectricCyan,
                    indicatorColor = ElectricCyanDim,
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextSecondary
                ),
                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
            )
        }
    }
}

@Composable
private fun FluxNavRail(
    selectedTab: FluxTab,
    activeQueueCount: Int,
    onSelectTab: (FluxTab) -> Unit
) {
    NavigationRail(
        containerColor = ObsidianDeep,
        contentColor = TextSecondary
    ) {
        FluxTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = { TabIcon(tab = tab, selected = selected, activeQueueCount = activeQueueCount) },
                label = { Text(tab.label) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = ElectricCyan,
                    selectedTextColor = ElectricCyan,
                    indicatorColor = ElectricCyanDim,
                    unselectedIconColor = TextSecondary,
                    unselectedTextColor = TextSecondary
                ),
                modifier = Modifier.testTag("rail_tab_${tab.name.lowercase()}")
            )
        }
    }
}

@Composable
private fun TabIcon(
    tab: FluxTab,
    selected: Boolean,
    activeQueueCount: Int
) {
    val icon = when (tab) {
        FluxTab.HOME -> if (selected) Icons.Rounded.Home else Icons.Outlined.Home
        FluxTab.QUEUE -> if (selected) Icons.Rounded.Download else Icons.Outlined.Download
        FluxTab.LIBRARY -> if (selected) Icons.Rounded.VideoLibrary else Icons.Outlined.VideoLibrary
        FluxTab.VAULT -> if (selected) Icons.Rounded.Shield else Icons.Outlined.Shield
    }
    if (tab == FluxTab.QUEUE && activeQueueCount > 0) {
        BadgedBox(
            badge = {
                Badge(containerColor = ElectricCyan, contentColor = ObsidianDeep) {
                    Text(activeQueueCount.toString())
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = tab.label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = tab.label)
    }
}
