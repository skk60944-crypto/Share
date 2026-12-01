package com.example.ui.screens

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.UserPreferences
import com.example.data.model.ConnectionPhase
import com.example.data.model.TransferItem
import com.example.data.model.TransferSessionState
import com.example.data.model.WebPortalMode
import com.example.transfer.AudioPlayerState
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainerDark
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary
import com.example.util.FormatUtils
import com.example.util.ShareAppHelper
import com.example.util.ShareLaunchResult
import com.example.viewmodel.DashboardUiState
import com.example.viewmodel.DashboardViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ProgressRingOrange = Color(0xFFFF9800)
private val BadgeRed = Color(0xFFE53935)

@Composable
fun MainDashboardScreen(
    dashboardState: DashboardUiState,
    prefs: UserPreferences,
    receivedHistory: List<TransferHistoryEntity>,
    sentHistory: List<TransferHistoryEntity>,
    audioPlayerState: AudioPlayerState,
    transferSession: TransferSessionState,
    dashboardViewModel: DashboardViewModel,
    onSendClicked: (List<TransferItem>) -> Unit,
    onReceiveClicked: () -> Unit,
    onOpenWebPortal: (WebPortalMode) -> Unit,
    onShareThisApp: () -> Unit,
    onOpenPhoneCopy: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSettings: () -> Unit,
    onRestoreSenderQr: () -> Unit,
    onStopWaitingSender: () -> Unit,
    onSendInConnectedSession: (List<TransferItem>) -> Unit,
    onTogglePauseItem: (String) -> Unit,
    onMarkReceivedSeen: () -> Unit,
    onDisconnectToSummary: () -> Unit
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showOverflowMenu by remember { mutableStateOf(false) }
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(2) } // Default to APP tab
    var userPinnedPills by rememberSaveable { mutableStateOf(true) }

    // Scroll-aware header collapse & floating SEND/RECEIVE auto-hide (State A)
    var isTopBrandBarVisible by remember { mutableStateOf(true) }
    var isAutoHiddenByScroll by remember { mutableStateOf(false) }
    var revealPillsJob by remember { mutableStateOf<Job?>(null) }

    // Dialogs & Transferring Sheet state
    var showStopWaitingDialog by remember { mutableStateOf(false) }
    var showDisconnectDialog by remember { mutableStateOf(false) }
    var showTransferringSheet by remember { mutableStateOf(false) }
    var transferringSheetInitialTab by remember { mutableIntStateOf(0) }
    var askedNotificationPermissionOnce by rememberSaveable { mutableStateOf(false) }

    // Just-in-Time POST_NOTIFICATIONS launcher (asked ONLY when a file transfer actually starts)
    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        // Whether granted or denied, transfers continue smoothly without crashing
    }

    fun requestNotificationPermissionIfNeeded() {
        if (askedNotificationPermissionOnce) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                askedNotificationPermissionOnce = true
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Automatically request POST_NOTIFICATIONS Just-in-Time when an active transfer starts
    LaunchedEffect(transferSession.hasActiveTransfer) {
        if (transferSession.hasActiveTransfer) {
            requestNotificationPermissionIfNeeded()
        }
    }

    // Derive Dashboard visual mode: State C (Connected), State B (Minimized Waiting Sender), State A (Disconnected)
    val isConnectedMode = transferSession.isConnected
    val isWaitingMinimizedBar = !isConnectedMode &&
        transferSession.isMinimized &&
        (transferSession.phase == ConnectionPhase.WAITING_FOR_RECEIVER ||
            transferSession.phase == ConnectionPhase.PREPARING_HOTSPOT)

    val nestedScrollConnection = remember(isConnectedMode) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!isConnectedMode) {
                    if (available.y < -10f) {
                        // Scrolling down: hide Top Brand Bar & auto-hide floating pills
                        isTopBrandBarVisible = false
                        isAutoHiddenByScroll = true
                        revealPillsJob?.cancel()
                        revealPillsJob = scope.launch {
                            delay(650L)
                            isAutoHiddenByScroll = false
                        }
                    } else if (available.y > 10f) {
                        // Scrolling up: reveal Top Brand Bar & floating pills
                        isTopBrandBarVisible = true
                        isAutoHiddenByScroll = false
                        revealPillsJob?.cancel()
                    }
                }
                return Offset.Zero
            }
        }
    }

    val tabTitles = listOf(
        stringResource(R.string.tab_history),
        stringResource(R.string.tab_download),
        stringResource(R.string.tab_app),
        stringResource(R.string.tab_photo),
        stringResource(R.string.tab_music),
        stringResource(R.string.tab_video),
        stringResource(R.string.tab_file)
    )
    val tabIcons = listOf(
        Icons.Default.History,
        Icons.Default.Download,
        Icons.Default.Apps,
        Icons.Default.PhotoLibrary,
        Icons.Default.MusicNote,
        Icons.Default.VideoLibrary,
        Icons.Default.Folder
    )

    val selectedIds = remember(dashboardState.selectedItems) { dashboardState.selectedItems.keys }
    val selectedList = remember(dashboardState.selectedItems) { dashboardState.selectedItems.values.toList() }
    val selectedTotalBytes = remember(selectedList) { selectedList.sumOf { it.sizeBytes } }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !isConnectedMode && !showTransferringSheet,
        drawerContent = {
            FlashShareDrawerSheet(
                prefs = prefs,
                onSelectLanguage = dashboardViewModel::setLanguage,
                onToggleHighSpeed = dashboardViewModel::setPrefer5Ghz,
                onUpdateDownloadPath = dashboardViewModel::setDownloadPath,
                onToggleNightMode = dashboardViewModel::setDarkTheme,
                onShareThisApp = onShareThisApp,
                onCloseDrawer = { scope.launch { drawerState.close() } }
            )
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .nestedScroll(nestedScrollConnection)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // TOP BAR AREA: State C (7-icon Compact Emerald Tab Bar) vs State A/B (Collapsible Brand Bar + Sticky Text Tabs)
                Surface(
                    color = EmeraldPrimary,
                    shadowElevation = 4.dp
                ) {
                    Column(modifier = Modifier.statusBarsPadding()) {
                        if (isConnectedMode) {
                            // STATE C: Compact 7-Icon Emerald Green Tab Bar (Top Brand Bar hidden)
                            TabRow(
                                selectedTabIndex = selectedTabIndex,
                                containerColor = EmeraldPrimary,
                                contentColor = Color.White,
                                indicator = { tabPositions ->
                                    if (selectedTabIndex < tabPositions.size) {
                                        TabRowDefaults.SecondaryIndicator(
                                            modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                                            height = 3.dp,
                                            color = Color.White
                                        )
                                    }
                                },
                                divider = {},
                                modifier = Modifier
                                    .height(54.dp)
                                    .testTag("connected_icon_tab_bar")
                            ) {
                                tabIcons.forEachIndexed { index, icon ->
                                    Tab(
                                        selected = selectedTabIndex == index,
                                        onClick = { selectedTabIndex = index },
                                        modifier = Modifier.testTag("connected_icon_tab_$index"),
                                        icon = {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = tabTitles[index],
                                                tint = if (selectedTabIndex == index) Color.White else Color.White.copy(alpha = 0.62f),
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                    )
                                }
                            }
                        } else {
                            // STATE A / B: Collapsible Top Brand Bar
                            AnimatedVisibility(
                                visible = isTopBrandBarVisible || dashboardState.isSearchActive,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(56.dp)
                                            .padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable { scope.launch { drawerState.open() } }
                                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                                .testTag("drawer_logo_button"),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.White.copy(alpha = 0.22f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Bolt,
                                                    contentDescription = "Open navigation drawer",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.app_name),
                                                style = MaterialTheme.typography.titleLarge,
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }

                                        Spacer(Modifier.weight(1f))

                                        IconButton(
                                            onClick = { dashboardViewModel.setSearchActive(!dashboardState.isSearchActive) },
                                            modifier = Modifier.testTag("search_toggle_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Search,
                                                contentDescription = "Search Local Files",
                                                tint = Color.White
                                            )
                                        }

                                        IconButton(
                                            onClick = onReceiveClicked,
                                            modifier = Modifier.testTag("quick_connect_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.QrCodeScanner,
                                                contentDescription = "Quick Connect QR Scanner",
                                                tint = Color.White
                                            )
                                        }

                                        Box {
                                            IconButton(
                                                onClick = { showOverflowMenu = true },
                                                modifier = Modifier.testTag("top_right_menu_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Menu,
                                                    contentDescription = "Connection modes menu",
                                                    tint = Color.White
                                                )
                                            }
                                            TopRightOverflowMenu(
                                                expanded = showOverflowMenu,
                                                onDismiss = { showOverflowMenu = false },
                                                onConnectToPc = { onOpenWebPortal(WebPortalMode.PC_DASHBOARD) },
                                                onConnectToKaiOs = { onOpenWebPortal(WebPortalMode.KAIOS_BROWSER) },
                                                onConnectToAndroid = { onSendClicked(selectedList) },
                                                onShareThisApp = onShareThisApp,
                                                onPhoneCopy = onOpenPhoneCopy
                                            )
                                        }
                                    }

                                    // Optional Top Search Bar (for non-APP tabs)
                                    AnimatedVisibility(visible = dashboardState.isSearchActive && selectedTabIndex != 2) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, end = 8.dp, bottom = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            OutlinedTextField(
                                                value = dashboardState.searchQuery,
                                                onValueChange = dashboardViewModel::setSearchQuery,
                                                placeholder = {
                                                    Text(
                                                        stringResource(R.string.search_local_files),
                                                        color = Color.White.copy(alpha = 0.72f)
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(Icons.Default.Search, contentDescription = null, tint = Color.White)
                                                },
                                                singleLine = true,
                                                shape = RoundedCornerShape(24.dp),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedTextColor = Color.White,
                                                    unfocusedTextColor = Color.White,
                                                    focusedBorderColor = Color.White,
                                                    unfocusedBorderColor = Color.White.copy(alpha = 0.45f),
                                                    focusedContainerColor = Color.Black.copy(alpha = 0.16f),
                                                    unfocusedContainerColor = Color.Black.copy(alpha = 0.12f)
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("search_local_files_input")
                                            )
                                            TextButton(
                                                onClick = { dashboardViewModel.setSearchActive(false) },
                                                modifier = Modifier.testTag("search_cancel_button")
                                            ) {
                                                Text(stringResource(R.string.cancel), color = Color.White)
                                            }
                                        }
                                    }
                                }
                            }

                            // Sticky Text Category Tabs (HISTORY, DOWNLOAD, APP, PHOTO, MUSIC, VIDEO, FILE)
                            ScrollableTabRow(
                                selectedTabIndex = selectedTabIndex,
                                containerColor = EmeraldPrimary,
                                contentColor = Color.White,
                                edgePadding = 8.dp,
                                indicator = { tabPositions ->
                                    if (selectedTabIndex < tabPositions.size) {
                                        TabRowDefaults.SecondaryIndicator(
                                            modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                                            height = 3.dp,
                                            color = Color.White
                                        )
                                    }
                                },
                                divider = {}
                            ) {
                                tabTitles.forEachIndexed { index, title ->
                                    Tab(
                                        selected = selectedTabIndex == index,
                                        onClick = { selectedTabIndex = index },
                                        modifier = Modifier.testTag("category_tab_$index"),
                                        text = {
                                            Text(
                                                text = title,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (selectedTabIndex == index) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selectedTabIndex == index) Color.White else Color.White.copy(alpha = 0.72f)
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // Disconnected Mode Selection Ribbon (Bluetooth share + Clear)
                AnimatedVisibility(visible = !isConnectedMode && selectedList.isNotEmpty()) {
                    Surface(
                        color = EmeraldContainerDark,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${selectedList.size} selected • ${FormatUtils.formatSize(selectedTotalBytes)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = EmeraldGlow,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        val files = selectedList.mapNotNull { item ->
                                            ShareAppHelper.prepareShareableFile(context, item)
                                        }
                                        if (files.isEmpty()) {
                                            Toast.makeText(context, "Unable to prepare selected file(s)", Toast.LENGTH_SHORT).show()
                                        } else {
                                            val res = ShareAppHelper.shareMultipleFilesViaBluetooth(context, files)
                                            if (res == ShareLaunchResult.NEEDS_BLUETOOTH_ENABLE) {
                                                try {
                                                    context.startActivity(
                                                        Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).apply {
                                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        }
                                                    )
                                                } catch (_: Exception) {
                                                    Toast.makeText(context, "Please turn on Bluetooth first", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("selection_bluetooth_share_button")
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = "Share via Bluetooth", tint = EmeraldGlow, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Bluetooth", color = EmeraldGlow)
                            }
                            TextButton(onClick = dashboardViewModel::clearSelection) {
                                Icon(Icons.Default.Close, contentDescription = "Clear selection", tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear", color = Color.White)
                            }
                        }
                    }
                }

                // Tab Content Body
                Box(modifier = Modifier.weight(1f)) {
                    when (selectedTabIndex) {
                        0 -> HistoryTabContent(
                            received = receivedHistory,
                            sent = sentHistory,
                            searchQuery = dashboardState.searchQuery,
                            onDeleteRecord = dashboardViewModel::deleteHistoryItem,
                            onClearDirection = dashboardViewModel::clearHistory
                        )
                        1 -> DownloadTabContent(
                            downloads = dashboardState.downloads,
                            selectedIds = selectedIds,
                            searchQuery = dashboardState.searchQuery,
                            onToggleSelect = dashboardViewModel::toggleSelect
                        )
                        2 -> AppTabContent(
                            localApps = dashboardState.localApps,
                            systemApps = dashboardState.systemApps,
                            isLoading = dashboardState.isLoadingApps,
                            selectedIds = selectedIds,
                            searchQuery = dashboardState.searchQuery,
                            onSearchQueryChange = dashboardViewModel::setSearchQuery,
                            getCachedIcon = dashboardViewModel::getCachedAppIcon,
                            loadIcon = dashboardViewModel::loadAppIcon,
                            onToggleSelect = dashboardViewModel::toggleSelect,
                            onToggleSelectAll = dashboardViewModel::toggleSelectAll
                        )
                        3 -> PhotoTabContent(
                            photos = dashboardState.photos,
                            selectedFolder = dashboardState.selectedPhotoFolder,
                            selectedIds = selectedIds,
                            searchQuery = dashboardState.searchQuery,
                            onSelectFolder = dashboardViewModel::setPhotoFolder,
                            onToggleSelect = dashboardViewModel::toggleSelect,
                            onToggleSelectAll = dashboardViewModel::toggleSelectAll
                        )
                        4 -> MusicTabContent(
                            music = dashboardState.music,
                            selectedIds = selectedIds,
                            searchQuery = dashboardState.searchQuery,
                            playerState = audioPlayerState,
                            onPlayOrToggle = dashboardViewModel::playOrToggleAudio,
                            onTogglePause = dashboardViewModel::toggleAudioPause,
                            onSeek = dashboardViewModel::seekAudio,
                            onStopPlayer = dashboardViewModel::stopAudio,
                            onToggleSelect = dashboardViewModel::toggleSelect
                        )
                        5 -> VideoTabContent(
                            videos = dashboardState.videos,
                            selectedIds = selectedIds,
                            searchQuery = dashboardState.searchQuery,
                            extractionState = dashboardState.extractionState,
                            getCachedVideoThumbnail = dashboardViewModel::getCachedVideoThumbnail,
                            loadVideoThumbnail = dashboardViewModel::loadVideoThumbnail,
                            onExtractAudio = dashboardViewModel::extractAudioFromVideo,
                            onToggleSelect = dashboardViewModel::toggleSelect
                        )
                        6 -> FileTabContent(
                            storageInfo = dashboardState.storageInfo,
                            smartBuckets = dashboardState.smartBuckets,
                            activeBucket = dashboardState.activeBucket,
                            explorerPath = dashboardState.explorerPath,
                            explorerEntries = dashboardState.explorerEntries,
                            selectedIds = selectedIds,
                            searchQuery = dashboardState.searchQuery,
                            onOpenStorageExplorer = { dashboardViewModel.openStorageExplorer() },
                            onEnterDirectory = dashboardViewModel::openStorageExplorer,
                            onNavigateUpExplorer = { dashboardViewModel.navigateUpExplorer() },
                            onSelectBucket = dashboardViewModel::openSmartBucket,
                            onToggleSelect = dashboardViewModel::toggleSelect
                        )
                    }
                }
            }

            // STATE C: Bottom-Left Floating Transfer FAB (⇄) with Orange Progress Ring & Red Badge
            if (isConnectedMode) {
                ConnectedTransferFab(
                    hasActiveTransfer = transferSession.hasActiveTransfer,
                    progress = transferSession.overallProgress,
                    badgeCount = transferSession.unreadReceivedCount.takeIf { it > 0 }
                        ?: transferSession.activeTransferCount,
                    onClick = {
                        transferringSheetInitialTab = if (transferSession.unreadReceivedCount > 0) 0 else 1
                        showTransferringSheet = true
                    },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .padding(start = 18.dp, bottom = 78.dp)
                )
            }

            // BOTTOM OVERLAY AREA: State C vs State B vs State A
            Column(
                modifier = Modifier.align(Alignment.BottomCenter),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when {
                    // STATE C: Connected Mode Bottom Bar (Dynamic SEND(N) bar OR Connected Device Bar)
                    isConnectedMode -> {
                        if (selectedList.isNotEmpty()) {
                            // Dynamic Full-Width Green SEND (N) Selection Action Bar
                            Surface(
                                color = EmeraldBright,
                                shadowElevation = 12.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("connected_selection_send_bar")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .height(60.dp)
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = dashboardViewModel::clearSelection,
                                        modifier = Modifier.testTag("connected_clear_selection_button")
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear selection", tint = Color.White)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(22.dp))
                                            .clickable {
                                                requestNotificationPermissionIfNeeded()
                                                onSendInConnectedSession(selectedList)
                                                dashboardViewModel.clearSelection()
                                                transferringSheetInitialTab = 1
                                                showTransferringSheet = true
                                            }
                                            .testTag("connected_send_count_button"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.Send,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "SEND (${selectedList.size})",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(44.dp))
                                }
                            }
                        } else {
                            // Fixed Connected Device Bottom Bar (Peer Avatar + Device Pill + Disconnect ✕)
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shadowElevation = 12.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("connected_device_bottom_bar")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .height(62.dp)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(EmeraldContainerDark)
                                            .border(1.5.dp, EmeraldBright, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Person,
                                            contentDescription = "Connected peer avatar",
                                            tint = EmeraldGlow,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = EmeraldContainerDark,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, EmeraldBright.copy(alpha = 0.45f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(EmeraldGlow)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = transferSession.peerName.ifBlank { "Connected Peer" },
                                                style = MaterialTheme.typography.labelLarge,
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Spacer(Modifier.weight(1f))
                                    IconButton(
                                        onClick = { showDisconnectDialog = true },
                                        modifier = Modifier.testTag("connected_disconnect_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Disconnect peer",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // STATE B: Waiting / Minimized Sender Mini Status Bar (hides Bottom Nav Bar & floating pills)
                    isWaitingMinimizedBar -> {
                        val qrPayload = transferSession.qrPayload
                        val barTitle = when {
                            qrPayload != null && qrPayload.ssid.isNotBlank() -> "Waiting for Receiver ${qrPayload.ssid}"
                            qrPayload != null && qrPayload.hostIp.isNotBlank() -> "Waiting on ${qrPayload.hostIp}"
                            else -> "Starting FlashShare hotspot..."
                        }
                        val barSubtitle = when {
                            qrPayload == null -> "Preparing direct Wi-Fi channel • Tap to view QR"
                            qrPayload.mode == "LAN" -> "Local Wi-Fi (${qrPayload.hostIp}) • Tap to reopen QR"
                            else -> "Tap to reopen QR code"
                        }
                        WaitingMinimizedSenderBar(
                            title = barTitle,
                            subtitle = barSubtitle,
                            onRestore = onRestoreSenderQr,
                            onRequestStop = { showStopWaitingDialog = true }
                        )
                    }

                    // STATE A: Disconnected Mode — Auto-hiding Floating SEND/RECEIVE Pills + Bottom Nav Bar
                    else -> {
                        val showPills = userPinnedPills && !isAutoHiddenByScroll
                        AnimatedVisibility(
                            visible = showPills,
                            enter = fadeIn() + scaleIn(spring(stiffness = Spring.StiffnessMediumLow)) + slideInVertically { it / 2 },
                            exit = fadeOut() + scaleOut() + slideOutVertically { it / 2 }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // SEND Pill
                                BadgedBox(
                                    badge = {
                                        if (selectedList.isNotEmpty()) {
                                            Badge(containerColor = Color(0xFFFFB020), contentColor = Color.Black) {
                                                Text("${selectedList.size}", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(28.dp),
                                        color = EmeraldBright,
                                        shadowElevation = 8.dp,
                                        modifier = Modifier
                                            .height(48.dp)
                                            .clickable { onSendClicked(selectedList) }
                                            .testTag("floating_send_button")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 24.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.Send,
                                                contentDescription = "Send files",
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.action_send),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }

                                // RECEIVE Pill
                                Surface(
                                    shape = RoundedCornerShape(28.dp),
                                    color = EmeraldPrimary,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .height(48.dp)
                                        .clickable(onClick = onReceiveClicked)
                                        .testTag("floating_receive_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 22.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = "Receive files",
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(R.string.action_receive),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        // Compact Bottom Navigation Bar
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shadowElevation = 12.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .height(64.dp)
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceAround
                            ) {
                                BottomNavSlot(
                                    icon = Icons.Default.History,
                                    label = stringResource(R.string.nav_history),
                                    selected = selectedTabIndex == 0,
                                    testTag = "bottom_nav_history",
                                    onClick = { selectedTabIndex = 0 }
                                )
                                BottomNavSlot(
                                    icon = Icons.Default.AudioFile,
                                    label = stringResource(R.string.nav_tools),
                                    selected = false,
                                    testTag = "bottom_nav_tools",
                                    onClick = onOpenTools
                                )

                                // Center Circular Transfer (⇄) Toggle Button
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .shadow(6.dp, CircleShape)
                                        .clip(CircleShape)
                                        .background(if (userPinnedPills) EmeraldBright else EmeraldPrimary)
                                        .border(2.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                                        .clickable {
                                            userPinnedPills = !userPinnedPills
                                            isAutoHiddenByScroll = false
                                        }
                                        .testTag("center_transfer_toggle_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SwapHoriz,
                                        contentDescription = "Toggle Send and Receive pills",
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }

                                BottomNavSlot(
                                    icon = Icons.Default.SyncAlt,
                                    label = stringResource(R.string.nav_phone_copy),
                                    selected = false,
                                    testTag = "bottom_nav_phone_copy",
                                    onClick = onOpenPhoneCopy
                                )
                                BottomNavSlot(
                                    icon = Icons.Default.Person,
                                    label = stringResource(R.string.nav_settings),
                                    selected = false,
                                    testTag = "bottom_nav_settings",
                                    onClick = onOpenSettings
                                )
                            }
                        }
                    }
                }
            }

            // Live Transferring Modal Sheet Overlay (Slides up smoothly over Connected Mode)
            AnimatedVisibility(
                visible = isConnectedMode && showTransferringSheet,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
            ) {
                TransferringSheet(
                    sessionState = transferSession,
                    initialTab = transferringSheetInitialTab,
                    onMinimize = { showTransferringSheet = false },
                    onTogglePause = onTogglePauseItem,
                    onMarkReceivedSeen = onMarkReceivedSeen
                )
            }
        }
    }

    // State B: "Stop sending?" Confirmation Dialog (CANCEL / STOP)
    if (showStopWaitingDialog) {
        AlertDialog(
            onDismissRequest = { showStopWaitingDialog = false },
            title = { Text(stringResource(R.string.stop_sending_title)) },
            text = { Text(stringResource(R.string.stop_sending_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStopWaitingDialog = false
                        onStopWaitingSender()
                    },
                    modifier = Modifier.testTag("confirm_stop_waiting_button")
                ) {
                    Text("STOP", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showStopWaitingDialog = false }) {
                    Text("CANCEL")
                }
            }
        )
    }

    // State C: "Disconnect?" Confirmation Dialog (CANCEL / DISCONNECT) -> Routes to Summary Screen
    if (showDisconnectDialog) {
        AlertDialog(
            onDismissRequest = { showDisconnectDialog = false },
            title = { Text(stringResource(R.string.disconnect_title)) },
            text = { Text(stringResource(R.string.disconnect_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDisconnectDialog = false
                        showTransferringSheet = false
                        onDisconnectToSummary()
                    },
                    modifier = Modifier.testTag("confirm_disconnect_button")
                ) {
                    Text(
                        stringResource(R.string.disconnect_action),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnectDialog = false }) {
                    Text("CANCEL")
                }
            }
        )
    }
}

@Composable
private fun WaitingMinimizedSenderBar(
    title: String,
    subtitle: String,
    onRestore: () -> Unit,
    onRequestStop: () -> Unit
) {
    val pulse = rememberInfiniteTransition(label = "miniRadarDot")
    val ringScale by pulse.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
        label = "dotScale"
    )

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 12.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRestore)
            .testTag("waiting_minimized_sender_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(62.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val maxR = size.minDimension / 2f
                    drawCircle(
                        color = EmeraldBright.copy(alpha = (1f - ringScale).coerceIn(0f, 0.7f)),
                        radius = maxR * ringScale,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = EmeraldGlow,
                        radius = 5.dp.toPx()
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = EmeraldBright,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onRequestStop,
                modifier = Modifier.testTag("waiting_bar_stop_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Stop sending",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ConnectedTransferFab(
    hasActiveTransfer: Boolean,
    progress: Float,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spin = rememberInfiniteTransition(label = "fabRingSpin")
    val startAngle by spin.animateFloat(
        initialValue = -90f,
        targetValue = 270f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "ringAngle"
    )

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clickable(onClick = onClick)
                .testTag("connected_transfer_fab"),
            contentAlignment = Alignment.Center
        ) {
            // Core Emerald Circular FAB
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(EmeraldBright),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.SwapHoriz,
                    contentDescription = "Open live Transferring sheet",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }

            // Animated Orange Progress Ring around FAB border during active transfers
            if (hasActiveTransfer) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = 3.5.dp.toPx()
                    drawCircle(
                        color = ProgressRingOrange.copy(alpha = 0.25f),
                        style = Stroke(width = strokeW)
                    )
                    val sweep = (progress * 360f).coerceIn(65f, 355f)
                    drawArc(
                        color = ProgressRingOrange,
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                }
            }
        }

        // Red Unread / Active Count Badge
        if (badgeCount > 0) {
            Surface(
                shape = CircleShape,
                color = BadgeRed,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (badgeCount > 99) "99+" else "$badgeCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomNavSlot(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val tint = if (selected) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1
        )
    }
}
