package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PermMedia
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.data.model.FileTransferProgress
import com.example.data.model.ItemCategory
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainerDark
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary
import com.example.util.FileOpenUtils
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SummaryScreen(
    receivedItems: List<FileTransferProgress>,
    onBackToDashboard: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Apps, 1 = Video & Photo, 2 = Audio & Others
    var pendingInstallPath by remember { mutableStateOf<String?>(null) }

    BackHandler { onBackToDashboard() }

    val appsList = remember(receivedItems) {
        receivedItems.filter { it.isApk }
    }
    val mediaList = remember(receivedItems) {
        receivedItems.filter {
            !it.isApk && (it.category == ItemCategory.PHOTO || it.category == ItemCategory.VIDEO)
        }
    }
    val otherList = remember(receivedItems) {
        receivedItems.filter {
            !it.isApk && it.category != ItemCategory.PHOTO && it.category != ItemCategory.VIDEO
        }
    }

    val currentList = when (selectedTab) {
        0 -> appsList
        1 -> mediaList
        else -> otherList
    }

    val totalBytes = remember(receivedItems) { receivedItems.sumOf { it.totalBytes } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Emerald Top App Bar
        Surface(color = EmeraldPrimary, shadowElevation = 4.dp) {
            Column(modifier = Modifier.statusBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBackToDashboard,
                        modifier = Modifier.testTag("summary_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Return to Dashboard",
                            tint = Color.White
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.summary_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${receivedItems.size} received • ${FormatUtils.formatSize(totalBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    }
                }

                // 3 Icon Tabs: Apps, Video & Photo, Audio & Others
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = EmeraldPrimary,
                    contentColor = Color.White,
                    indicator = { tabPositions ->
                        if (selectedTab < tabPositions.size) {
                            TabRowDefaults.SecondaryIndicator(
                                modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                                height = 3.dp,
                                color = Color.White
                            )
                        }
                    }
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        modifier = Modifier.testTag("summary_tab_apps"),
                        icon = { Icon(Icons.Default.Apps, contentDescription = "Apps") },
                        text = { Text("Apps (${appsList.size})", maxLines = 1) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        modifier = Modifier.testTag("summary_tab_media"),
                        icon = { Icon(Icons.Default.PermMedia, contentDescription = "Video and Photo") },
                        text = { Text("Media (${mediaList.size})", maxLines = 1) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        modifier = Modifier.testTag("summary_tab_others"),
                        icon = { Icon(Icons.Default.AudioFile, contentDescription = "Audio and Others") },
                        text = { Text("Others (${otherList.size})", maxLines = 1) }
                    )
                }
            }
        }

        if (currentList.isEmpty()) {
            EmptyTabPlaceholder(
                icon = when (selectedTab) {
                    0 -> Icons.Default.Apps
                    1 -> Icons.Default.PermMedia
                    else -> Icons.Default.AudioFile
                },
                title = "No items received in this category",
                subtitle = "Switch tabs above or press Back to return to FlashShare."
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = currentList,
                    key = { it.itemId },
                    contentType = { "summary_item" }
                ) { item ->
                    val path = item.savedPath
                    val apkIcon by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = item.isApk) {
                        value = if (item.isApk && !path.isNullOrBlank()) {
                            withContext(Dispatchers.IO) {
                                FileOpenUtils.loadApkIconBitmap(context, path)?.asImageBitmap()
                            }
                        } else null
                    }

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
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(EmeraldContainerDark),
                                contentAlignment = Alignment.Center
                            ) {
                                when {
                                    apkIcon != null -> {
                                        Image(
                                            bitmap = apkIcon!!,
                                            contentDescription = item.fileName,
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        )
                                    }
                                    (item.category == ItemCategory.PHOTO || item.category == ItemCategory.VIDEO) &&
                                        !path.isNullOrBlank() -> {
                                        val thumbRequest = remember(path) {
                                            ImageRequest.Builder(context)
                                                .data(File(path))
                                                .size(120)
                                                .precision(Precision.INEXACT)
                                                .crossfade(false)
                                                .build()
                                        }
                                        AsyncImage(
                                            model = thumbRequest,
                                            contentDescription = item.fileName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    else -> {
                                        Icon(
                                            imageVector = if (item.isApk) Icons.Default.Android else Icons.Default.InsertDriveFile,
                                            contentDescription = null,
                                            tint = EmeraldGlow
                                        )
                                    }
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
                                Text(
                                    text = FormatUtils.formatSize(item.totalBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldBright
                                )
                            }

                            if (!path.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        if (item.isApk) {
                                            if (FileOpenUtils.canInstallPackages(context)) {
                                                FileOpenUtils.openOrInstallFile(context, path)
                                            } else {
                                                pendingInstallPath = path
                                            }
                                        } else {
                                            FileOpenUtils.openOrInstallFile(context, path)
                                        }
                                    },
                                    border = BorderStroke(1.5.dp, EmeraldBright),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(18.dp),
                                    modifier = Modifier.testTag("summary_action_${item.itemId}")
                                ) {
                                    Text(
                                        text = if (item.isApk) "Install" else "Open",
                                        color = EmeraldBright,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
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
