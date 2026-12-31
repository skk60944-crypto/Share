package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.KeyboardDoubleArrowDown
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.FileTransferProgress
import com.example.data.model.FileTransferStatus
import com.example.data.model.TransferDirection
import com.example.data.model.TransferSessionState
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainerDark
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.util.FileOpenUtils
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SpeedBannerOrange = Color(0xFFEF6C00)
private val SpeedBannerOrangeFill = Color(0xFFFF9800)
private val BadgeRed = Color(0xFFE53935)

@Composable
fun TransferringSheet(
    sessionState: TransferSessionState,
    initialTab: Int = 0,
    onMinimize: () -> Unit,
    onTogglePause: (String) -> Unit,
    onMarkReceivedSeen: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) } // 0 = RECEIVED, 1 = SENT
    var showHelpDialog by remember { mutableStateOf(false) }
    var pendingInstallPath by remember { mutableStateOf<String?>(null) }

    BackHandler { onMinimize() }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 0) {
            onMarkReceivedSeen()
        }
    }

    val displayedFiles = if (selectedTab == 0) sessionState.receivedFiles else sessionState.sentFiles
    val animatedOverall by animateFloatAsState(
        targetValue = sessionState.overallProgress,
        label = "overallBannerFill"
    )

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("transferring_modal_sheet")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar: Double Down-Arrow (︾), "Transferring", "?" Help icon
            Surface(color = EmeraldPrimary, shadowElevation = 4.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(56.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onMinimize,
                        modifier = Modifier.testTag("transferring_minimize_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardDoubleArrowDown,
                            contentDescription = "Minimize Transferring sheet",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.transferring_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { showHelpDialog = true },
                        modifier = Modifier.testTag("transferring_help_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = "Transfer help",
                            tint = Color.White
                        )
                    }
                }
            }

            // Master Speed Header: Full-width Amber/Orange Progress Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .background(SpeedBannerOrange)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedOverall.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(SpeedBannerOrangeFill)
                )
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (sessionState.speedBytesPerSec > 0L) {
                            "${FormatUtils.formatSpeed(sessionState.speedBytesPerSec)}  •  ${FormatUtils.formatMbps(sessionState.speedBytesPerSec)}"
                        } else {
                            FormatUtils.formatSpeed(sessionState.speedBytesPerSec)
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${FormatUtils.formatSize(sessionState.transferredBytes)} / ${FormatUtils.formatSize(sessionState.totalBytes)}",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Real OS hardware link diagnostics (band + PHY link rate + parallel TCP streams)
            if (sessionState.linkInfo.isNotBlank() || sessionState.parallelStreams > 1) {
                val streamsLabel = if (sessionState.parallelStreams > 1) {
                    " • ${sessionState.parallelStreams}× TCP"
                } else {
                    ""
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                        .padding(horizontal = 18.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "${sessionState.linkInfo.ifBlank { "Wi-Fi Direct" }}$streamsLabel",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Tabs: RECEIVED (with red count badge) & SENT
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = EmeraldBright,
                indicator = { tabPositions ->
                    if (selectedTab < tabPositions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                            height = 3.dp,
                            color = EmeraldBright
                        )
                    }
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.testTag("transferring_tab_received"),
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "RECEIVED",
                                fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium
                            )
                            val badgeCount = sessionState.unreadReceivedCount.takeIf { it > 0 }
                                ?: sessionState.receivedFiles.size.takeIf { it > 0 }
                            if (badgeCount != null) {
                                Spacer(Modifier.width(6.dp))
                                Badge(containerColor = BadgeRed, contentColor = Color.White) {
                                    Text("$badgeCount")
                                }
                            }
                        }
                    }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.testTag("transferring_tab_sent"),
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "SENT",
                                fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium
                            )
                            if (sessionState.sentFiles.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "(${sessionState.sentFiles.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = EmeraldBright
                                )
                            }
                        }
                    }
                )
            }

            // Transfer Items List
            if (displayedFiles.isEmpty()) {
                EmptyTabPlaceholder(
                    icon = Icons.Default.SwapHoriz,
                    title = if (selectedTab == 0) "No received files yet" else "No sent files yet",
                    subtitle = "Minimize with ︾ to select files from your dashboard and send them instantly."
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(
                        items = displayedFiles,
                        key = { it.itemId },
                        contentType = { "transfer_row" }
                    ) { item ->
                        TransferringFileRow(
                            item = item,
                            onTogglePause = { onTogglePause(item.itemId) },
                            onInstallOrOpen = { path ->
                                if (item.isApk) {
                                    if (FileOpenUtils.canInstallPackages(context)) {
                                        FileOpenUtils.openOrInstallFile(context, path)
                                    } else {
                                        pendingInstallPath = path
                                    }
                                } else {
                                    FileOpenUtils.openOrInstallFile(context, path)
                                }
                            }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    }
                }
            }
        }
    }

    // Just-in-Time Unknown App Sources Explanation Dialog
    if (pendingInstallPath != null) {
        UnknownAppSourcesDialog(
            onDismiss = { pendingInstallPath = null },
            onOpenSettings = {
                pendingInstallPath = null
                FileOpenUtils.openUnknownAppSourcesSettings(context)
            }
        )
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("Live Offline Transfer") },
            text = {
                Text(
                    "• Tap ︾ in the top-left to browse and send more files without interrupting active transfers.\n" +
                        "• Both devices can send and receive simultaneously while connected.\n" +
                        "• Completed APKs can be installed in one tap directly from this list."
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("GOT IT", color = EmeraldBright, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun TransferringFileRow(
    item: FileTransferProgress,
    onTogglePause: () -> Unit,
    onInstallOrOpen: (String) -> Unit
) {
    val context = LocalContext.current
    val animatedProgress by animateFloatAsState(
        targetValue = item.progress,
        label = "rowProgress_${item.itemId}"
    )

    val apkIcon by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = item.savedPath,
        key2 = item.status
    ) {
        val path = item.savedPath
        value = if (item.isApk && item.status == FileTransferStatus.COMPLETED && !path.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                FileOpenUtils.loadApkIconBitmap(context, path)?.asImageBitmap()
            }
        } else null
    }

    val isActiveRow = item.status == FileTransferStatus.TRANSFERRING || item.status == FileTransferStatus.PAUSED
    val fillTint = when (item.status) {
        FileTransferStatus.PAUSED -> Color(0xFFFF9800).copy(alpha = 0.16f)
        FileTransferStatus.TRANSFERRING -> EmeraldBright.copy(alpha = 0.16f)
        else -> Color.Transparent
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
            .background(MaterialTheme.colorScheme.surface)
    ) {
        // Full-row left-to-right background progress fill
        if (isActiveRow) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(fillTint)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // File / Real APK Icon
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(EmeraldContainerDark),
                contentAlignment = Alignment.Center
            ) {
                if (apkIcon != null) {
                    Image(
                        bitmap = apkIcon!!,
                        contentDescription = item.fileName,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                } else {
                    Icon(
                        imageVector = if (item.isApk) Icons.Default.Android else Icons.Default.InsertDriveFile,
                        contentDescription = null,
                        tint = EmeraldGlow,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val statusText = when (item.status) {
                    FileTransferStatus.QUEUED -> "Waiting..."
                    FileTransferStatus.PAUSED -> "Paused • ${FormatUtils.formatSize(item.transferredBytes)} / ${FormatUtils.formatSize(item.totalBytes)}"
                    FileTransferStatus.TRANSFERRING -> "${FormatUtils.formatSize(item.transferredBytes)} / ${FormatUtils.formatSize(item.totalBytes)} (${(item.progress * 100).toInt()}%)"
                    FileTransferStatus.COMPLETED -> FormatUtils.formatSize(item.totalBytes)
                    FileTransferStatus.FAILED -> "Failed"
                    FileTransferStatus.CANCELLED -> "Cancelled"
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.status == FileTransferStatus.PAUSED) Color(0xFFFFB020)
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.width(10.dp))

            // Right Action Slot
            when {
                item.direction == TransferDirection.RECEIVED &&
                    (item.status == FileTransferStatus.TRANSFERRING || item.status == FileTransferStatus.PAUSED) -> {
                    Button(
                        onClick = onTogglePause,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldBright),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.testTag("pause_transfer_button_${item.itemId}")
                    ) {
                        Text(
                            text = if (item.status == FileTransferStatus.PAUSED) "Resume" else "Pause",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }

                item.direction == TransferDirection.RECEIVED &&
                    item.status == FileTransferStatus.COMPLETED &&
                    !item.savedPath.isNullOrBlank() -> {
                    OutlinedButton(
                        onClick = { onInstallOrOpen(item.savedPath) },
                        border = BorderStroke(1.5.dp, EmeraldBright),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.testTag("install_received_button_${item.itemId}")
                    ) {
                        Text(
                            text = if (item.isApk) "Install" else "Open",
                            style = MaterialTheme.typography.labelLarge,
                            color = EmeraldBright,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                item.status == FileTransferStatus.COMPLETED -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Transfer completed",
                        tint = EmeraldBright,
                        modifier = Modifier.size(26.dp)
                    )
                }

                item.status == FileTransferStatus.FAILED -> {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = "Transfer failed",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp)
                    )
                }

                else -> {
                    Text(
                        text = "${(item.progress * 100).toInt()}%",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = EmeraldBright,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun UnknownAppSourcesDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        titleContentColor = Color.White,
        textContentColor = Color(0xFFD0D5D2),
        icon = {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = null,
                tint = EmeraldGlow,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = stringResource(R.string.install_unknown_title),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(stringResource(R.string.install_unknown_message))
        },
        confirmButton = {
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("unknown_sources_settings_button")
            ) {
                Text(
                    text = stringResource(R.string.settings_action),
                    color = EmeraldGlow,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("unknown_sources_cancel_button")
            ) {
                Text(
                    text = stringResource(R.string.cancel).uppercase(),
                    color = Color(0xFFA0A8A3)
                )
            }
        }
    )
}
