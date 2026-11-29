package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.TransferHistoryEntity
import com.example.data.model.FileEntry
import com.example.data.model.InstalledAppInfo
import com.example.data.model.TransferItem
import com.example.ui.theme.AmberAccent
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainerDark
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary
import com.example.util.FileOpenUtils
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HistoryTabContent(
    received: List<TransferHistoryEntity>,
    sent: List<TransferHistoryEntity>,
    searchQuery: String,
    onDeleteRecord: (Long) -> Unit,
    onClearDirection: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedSegment by remember { mutableIntStateOf(0) } // 0 = Received, 1 = Sent
    var pendingInstallPath by remember { mutableStateOf<String?>(null) }

    val rawList = if (selectedSegment == 0) received else sent
    val filtered = remember(rawList, searchQuery) {
        if (searchQuery.isBlank()) rawList
        else rawList.filter { it.fileName.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(modifier = Modifier.padding(4.dp)) {
                    SegmentButton(
                        title = "${stringResource(R.string.received)} (${received.size})",
                        selected = selectedSegment == 0,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("history_received_tab"),
                        onClick = { selectedSegment = 0 }
                    )
                    SegmentButton(
                        title = "${stringResource(R.string.sent)} (${sent.size})",
                        selected = selectedSegment == 1,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("history_sent_tab"),
                        onClick = { selectedSegment = 1 }
                    )
                }
            }
            if (filtered.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = { onClearDirection(if (selectedSegment == 0) "RECEIVED" else "SENT") }
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        if (filtered.isEmpty()) {
            EmptyTabPlaceholder(
                icon = Icons.Default.History,
                title = if (selectedSegment == 0) "No received files yet" else "No sent files yet",
                subtitle = "Tap SEND or RECEIVE below to transfer files offline at full Wi-Fi speed."
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 150.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = filtered,
                    key = { it.id },
                    contentType = { "history_row" }
                ) { entry ->
                    HistoryEntryRow(
                        entry = entry,
                        onOpenOrInstall = { isApk ->
                            if (isApk && !FileOpenUtils.canInstallPackages(context)) {
                                pendingInstallPath = entry.filePath
                            } else {
                                FileOpenUtils.openOrInstallFile(context, entry.filePath)
                            }
                        },
                        onDelete = { onDeleteRecord(entry.id) }
                    )
                }
            }
        }
    }

    if (pendingInstallPath != null) {
        UnknownAppSourcesDialog(
            onDismiss = { pendingInstallPath = null },
            onOpenSettings = {
                pendingInstallPath = null
                FileOpenUtils.openUnknownAppSourcesSettings(context)
            }
        )
    }
}

@Composable
private fun HistoryEntryRow(
    entry: TransferHistoryEntity,
    onOpenOrInstall: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val isApk = remember(entry.fileName) { entry.fileName.endsWith(".apk", ignoreCase = true) }
    val apkIcon by produceState<ImageBitmap?>(initialValue = null, key1 = entry.filePath, key2 = isApk) {
        if (isApk) {
            value = withContext(Dispatchers.IO) {
                FileOpenUtils.loadApkIconBitmap(context, entry.filePath)?.asImageBitmap()
            }
        }
    }
    val metaLine = remember(entry.fileSizeBytes, entry.speedBytesPerSec, entry.peerName) {
        "${FormatUtils.formatSize(entry.fileSizeBytes)} • ${FormatUtils.formatSpeed(entry.speedBytesPerSec)} • ${entry.peerName}"
    }
    val timestampText = remember(entry.timestampMs) { FormatUtils.formatTimestamp(entry.timestampMs) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(EmeraldContainerDark),
                contentAlignment = Alignment.Center
            ) {
                if (apkIcon != null) {
                    Image(
                        bitmap = apkIcon!!,
                        contentDescription = entry.fileName,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Icon(
                        imageVector = if (isApk) Icons.Default.Android else Icons.Default.InsertDriveFile,
                        contentDescription = null,
                        tint = EmeraldGlow
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = EmeraldBright
                )
                Text(
                    text = timestampText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalButton(
                onClick = { onOpenOrInstall(isApk) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(if (isApk) "Install" else "Open", style = MaterialTheme.typography.labelLarge)
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove history item",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SegmentButton(
    title: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) EmeraldPrimary else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun DownloadTabContent(
    downloads: List<FileEntry>,
    selectedIds: Set<String>,
    searchQuery: String,
    onToggleSelect: (TransferItem) -> Unit
) {
    val context = LocalContext.current
    var pendingInstallPath by remember { mutableStateOf<String?>(null) }
    val filtered = remember(downloads, searchQuery) {
        if (searchQuery.isBlank()) downloads
        else downloads.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    if (filtered.isEmpty()) {
        EmptyTabPlaceholder(
            icon = Icons.Default.Download,
            title = "Downloads folder is empty",
            subtitle = "Files received over FlashShare or PC/KaiOS Web Portal appear here instantly."
        )
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 150.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = filtered,
            key = { it.path },
            contentType = { "download_row" }
        ) { entry ->
            val isSelected = entry.selectionId in selectedIds
            val isApk = remember(entry.name) { entry.name.endsWith(".apk", ignoreCase = true) }
            val onRowToggle = remember(entry.path, onToggleSelect) {
                { onToggleSelect(entry.toTransferItem()) }
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isSelected) EmeraldContainerDark else MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onRowToggle)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onRowToggle() },
                        colors = CheckboxDefaults.colors(checkedColor = EmeraldBright)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${entry.category.label} • ${entry.formattedSize}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = {
                            if (isApk && !FileOpenUtils.canInstallPackages(context)) {
                                pendingInstallPath = entry.path
                            } else {
                                FileOpenUtils.openOrInstallFile(context, entry.path)
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.OpenInNew,
                            contentDescription = "Open file",
                            tint = EmeraldBright
                        )
                    }
                }
            }
        }
    }

    if (pendingInstallPath != null) {
        UnknownAppSourcesDialog(
            onDismiss = { pendingInstallPath = null },
            onOpenSettings = {
                pendingInstallPath = null
                FileOpenUtils.openUnknownAppSourcesSettings(context)
            }
        )
    }
}

@Composable
fun AppTabContent(
    localApps: List<InstalledAppInfo>,
    systemApps: List<InstalledAppInfo>,
    isLoading: Boolean,
    selectedIds: Set<String>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (String) -> ImageBitmap?,
    onToggleSelect: (TransferItem) -> Unit,
    onToggleSelectAll: (List<TransferItem>) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var localExpanded by remember { mutableStateOf(true) }
    var systemExpanded by remember { mutableStateOf(false) }

    val filteredLocal = remember(localApps, searchQuery) {
        if (searchQuery.isBlank()) localApps
        else localApps.filter {
            it.appName.contains(searchQuery, ignoreCase = true) ||
                it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }
    val filteredSystem = remember(systemApps, searchQuery) {
        if (searchQuery.isBlank()) systemApps
        else systemApps.filter {
            it.appName.contains(searchQuery, ignoreCase = true) ||
                it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }

    if (isLoading && localApps.isEmpty() && systemApps.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = EmeraldBright)
        }
        return
    }

    val allLocalSelected = remember(filteredLocal, selectedIds) {
        filteredLocal.isNotEmpty() && filteredLocal.all { it.selectionId in selectedIds }
    }
    val allSystemSelected = remember(filteredSystem, selectedIds) {
        filteredSystem.isNotEmpty() && filteredSystem.all { it.selectionId in selectedIds }
    }

    // Single flat LazyVerticalGrid for buttery 60fps scrolling with zero nested grids
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 156.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // Mounted Search Local files bar with Cancel button
        item(
            key = "app_search_bar",
            span = { GridItemSpan(maxLineSpan) },
            contentType = "search_bar"
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = {
                        Text(
                            text = "Search Local files",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldBright,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("app_tab_search_input")
                )
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = {
                        onSearchQueryChange("")
                        focusManager.clearFocus()
                    },
                    modifier = Modifier.testTag("app_tab_search_cancel")
                ) {
                    Text(
                        text = stringResource(R.string.cancel),
                        color = EmeraldBright,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Local Apps Section Header (Expanded by default with Select-All circle)
        item(
            key = "header_local",
            span = { GridItemSpan(maxLineSpan) },
            contentType = "section_header"
        ) {
            AppSectionHeader(
                title = "${stringResource(R.string.local_apps)} (${filteredLocal.size})",
                expanded = localExpanded,
                allSelected = allLocalSelected,
                onToggleExpand = { localExpanded = !localExpanded },
                onToggleSelectAll = { onToggleSelectAll(filteredLocal.map { it.toTransferItem() }) },
                testTagPrefix = "local_apps"
            )
        }

        if (localExpanded) {
            items(
                items = filteredLocal,
                key = { "local_${it.packageName}" },
                contentType = { "app_tile" }
            ) { app ->
                AppGridTile(
                    app = app,
                    selected = app.selectionId in selectedIds,
                    getCachedIcon = getCachedIcon,
                    loadIcon = loadIcon,
                    onToggleSelect = onToggleSelect
                )
            }
        }

        // System Apps Section Header (Collapsed with 'v' arrow by default; expands to Select-All circle)
        item(
            key = "header_system",
            span = { GridItemSpan(maxLineSpan) },
            contentType = "section_header"
        ) {
            Column {
                Spacer(Modifier.height(4.dp))
                AppSectionHeader(
                    title = "${stringResource(R.string.system_apps)} (${filteredSystem.size})",
                    expanded = systemExpanded,
                    allSelected = allSystemSelected,
                    onToggleExpand = { systemExpanded = !systemExpanded },
                    onToggleSelectAll = { onToggleSelectAll(filteredSystem.map { it.toTransferItem() }) },
                    testTagPrefix = "system_apps"
                )
            }
        }

        if (systemExpanded) {
            items(
                items = filteredSystem,
                key = { "sys_${it.packageName}" },
                contentType = { "app_tile" }
            ) { app ->
                AppGridTile(
                    app = app,
                    selected = app.selectionId in selectedIds,
                    getCachedIcon = getCachedIcon,
                    loadIcon = loadIcon,
                    onToggleSelect = onToggleSelect
                )
            }
        }
    }
}

@Composable
private fun AppSectionHeader(
    title: String,
    expanded: Boolean,
    allSelected: Boolean,
    onToggleExpand: () -> Unit,
    onToggleSelectAll: () -> Unit,
    testTagPrefix: String
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .testTag("${testTagPrefix}_header")
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (expanded) {
                IconButton(
                    onClick = onToggleSelectAll,
                    modifier = Modifier.testTag("${testTagPrefix}_select_all")
                ) {
                    Icon(
                        imageVector = if (allSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = if (allSelected) "Deselect all" else "Select all",
                        tint = if (allSelected) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier.testTag("${testTagPrefix}_expand")
                ) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = "Expand section",
                        tint = EmeraldBright
                    )
                }
            }
        }
    }
}

@Composable
private fun AppGridTile(
    app: InstalledAppInfo,
    selected: Boolean,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (String) -> ImageBitmap?,
    onToggleSelect: (TransferItem) -> Unit
) {
    val cachedIcon = remember(app.packageName) { getCachedIcon(app.packageName) }
    val iconBitmap by produceState<ImageBitmap?>(initialValue = cachedIcon, key1 = app.packageName) {
        if (value == null) {
            value = loadIcon(app.packageName)
        }
    }
    val onClickTile = remember(app.packageName, onToggleSelect) {
        { onToggleSelect(app.toTransferItem()) }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(
                width = if (selected) 2.dp else 0.dp,
                color = if (selected) EmeraldBright else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClickTile),
        color = if (selected) EmeraldContainerDark else MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(modifier = Modifier.size(50.dp), contentAlignment = Alignment.Center) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap!!,
                        contentDescription = app.appName,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                } else {
                    // Lightweight placeholder box while icon decodes asynchronously on Dispatchers.IO
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Android,
                            contentDescription = app.appName,
                            tint = EmeraldBright.copy(alpha = 0.55f),
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Selected",
                        tint = EmeraldBright,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(20.dp)
                            .background(Color.Black.copy(alpha = 0.7f), CircleShape)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = app.appName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (app.isSplitApk) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(AmberAccent)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = app.formattedSize,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun EmptyTabPlaceholder(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(EmeraldContainerDark),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = EmeraldBright, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
