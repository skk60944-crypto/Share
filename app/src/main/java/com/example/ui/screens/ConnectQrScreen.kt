package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ConnectionPhase
import com.example.data.model.TransferSessionState
import com.example.transfer.QrCodec
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldContainerDark
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary

@Composable
fun ConnectQrScreen(
    sessionState: TransferSessionState,
    prefer5Ghz: Boolean,
    supports5Ghz: Boolean,
    onToggle5Ghz: (Boolean) -> Unit,
    onStartHost: (Boolean) -> Unit,
    onStopAndExit: () -> Unit,
    onMinimize: () -> Unit,
    onConnectedToDashboard: () -> Unit
) {
    var showStopDialog by remember { mutableStateOf(false) }
    var show5GhzConfirmDialog by remember { mutableStateOf(false) }
    var pending5GhzEnable by remember { mutableStateOf(false) }
    var radarRefreshKey by remember { mutableIntStateOf(0) }

    val active5Ghz = sessionState.qrPayload?.is5Ghz ?: (prefer5Ghz && supports5Ghz)

    // Start hosting hotspot + TCP socket immediately on launch
    LaunchedEffect(Unit) {
        if (sessionState.phase == ConnectionPhase.IDLE || sessionState.phase == ConnectionPhase.ERROR) {
            onStartHost(prefer5Ghz && supports5Ghz)
        }
    }

    // Auto-transition to Connected Mode Dashboard once peer connects
    LaunchedEffect(sessionState.isConnected) {
        if (sessionState.isConnected) {
            onConnectedToDashboard()
        }
    }

    // Pressing Back minimizes immediately WITHOUT stopping hotspot/Wi-Fi Direct (State B)
    BackHandler {
        onMinimize()
    }

    // Black QR code for 2G mode, Emerald Green (#00894D) QR code for 5G High-speed Mode
    val qrForegroundColor = if (active5Ghz) 0xFF00894D.toInt() else android.graphics.Color.BLACK
    val qrContent = remember(sessionState.qrPayload) {
        sessionState.qrPayload?.let { QrCodec.encodePayload(it) }
    }
    val cachedQr = remember(qrContent, qrForegroundColor) {
        qrContent?.let { QrCodec.getCachedQrImageBitmap(it, 560, qrForegroundColor) }
    }
    val qrImageBitmap by produceState<ImageBitmap?>(
        initialValue = cachedQr,
        key1 = qrContent,
        key2 = qrForegroundColor
    ) {
        value = if (qrContent == null) {
            null
        } else {
            QrCodec.getCachedQrImageBitmap(qrContent, 560, qrForegroundColor)
                ?: QrCodec.generateQrImageBitmapAsync(qrContent, 560, qrForegroundColor)
        }
    }

    val payload = sessionState.qrPayload
    val isLanFallback = payload?.mode == "LAN"

    val displayedSsid = remember(payload, active5Ghz) {
        val raw = payload?.ssid.orEmpty()
        val bandTag = if (active5Ghz) "-5G-" else "-2G-"
        when {
            raw.isBlank() -> "FlashShare${bandTag}Starting..."
            raw.contains("-5G-") || raw.contains("-2G-") -> raw
            else -> "${raw.take(18)}$bandTag"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Emerald Green Top Bar
        Surface(color = EmeraldPrimary) {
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
                    modifier = Modifier.testTag("connect_qr_back_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Minimize to dashboard",
                        tint = Color.White
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.connect_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { showStopDialog = true },
                    modifier = Modifier.testTag("connect_qr_stop_button")
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Stop sending",
                        tint = Color.White
                    )
                }
            }
        }

        // Radar Pulse around User Avatar + Overlapping White QR Card
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            key(radarRefreshKey) {
                RadarAvatarBackdrop(is5Ghz = active5Ghz)
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 24.dp)
            ) {
                // Avatar node floating above QR card
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .shadow(8.dp, CircleShape)
                        .clip(CircleShape)
                        .background(if (active5Ghz) EmeraldBright else EmeraldPrimary)
                        .border(3.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = "Your device avatar",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(Modifier.height(12.dp))

                // White Rounded QR Card with Top Overlapping Green ⇄ Badge
                Box(contentAlignment = Alignment.TopCenter) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Color.White,
                        shadowElevation = 14.dp,
                        modifier = Modifier
                            .padding(top = 22.dp)
                            .width(284.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(top = 34.dp, start = 20.dp, end = 20.dp, bottom = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (qrImageBitmap != null) {
                                Image(
                                    bitmap = qrImageBitmap!!,
                                    contentDescription = "Sender Wi-Fi QR Code",
                                    modifier = Modifier
                                        .size(214.dp)
                                        .testTag("sender_qr_image")
                                )
                            } else {
                                Box(
                                    modifier = Modifier.size(214.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(color = EmeraldPrimary)
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            // Band Pill + SSID Label (-2G- / -5G-)
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (active5Ghz) EmeraldPrimary.copy(alpha = 0.12f) else Color(0xFFEEEEEE)
                            ) {
                                Text(
                                    text = displayedSsid,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (active5Ghz) EmeraldPrimary else Color(0xFF1A1A1A),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                            }

                            if (payload != null) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "${payload.hostIp}:${payload.port}" +
                                        if (payload.passphrase.isNotBlank()) " • Key: ${payload.passphrase}" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF4F5D56),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }

                    // Top Overlapping Green ⇄ Badge
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .shadow(8.dp, CircleShape)
                            .clip(CircleShape)
                            .background(EmeraldBright)
                            .border(3.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SwapHoriz,
                            contentDescription = "Transfer badge",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = if (payload == null) "Starting direct Wi-Fi..." else stringResource(R.string.waiting_for_receiver),
                    style = MaterialTheme.typography.titleMedium,
                    color = EmeraldGlow,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))

                if (isLanFallback) {
                    // Stage 3 subtle status note + Retry Hotspot button
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = EmeraldContainerDark.copy(alpha = 0.85f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("lan_fallback_status_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Wifi,
                                contentDescription = null,
                                tint = EmeraldGlow,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Local Wi-Fi Mode — connect both phones to the same Wi-Fi",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    radarRefreshKey++
                                    onStartHost(active5Ghz)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .height(34.dp)
                                    .testTag("retry_hotspot_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = EmeraldGlow,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Retry Hotspot",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldGlow,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Scan this QR code with RECEIVE on the other phone. Press Back to browse files while waiting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Bottom High-speed Mode (5GHz) Toggle Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(EmeraldContainerDark),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Speed, contentDescription = null, tint = EmeraldGlow, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "High-speed Mode",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (active5Ghz) "5GHz Green QR active (-5G-)" else "2.4GHz Standard QR (-2G-)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (active5Ghz) EmeraldBright else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = {
                        pending5GhzEnable = !active5Ghz
                        show5GhzConfirmDialog = true
                    },
                    modifier = Modifier.testTag("connect_5ghz_info_button")
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = "High-speed Mode info",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = active5Ghz,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            pending5GhzEnable = true
                            show5GhzConfirmDialog = true
                        } else {
                            onToggle5Ghz(false)
                            radarRefreshKey++
                            onStartHost(false)
                        }
                    },
                    modifier = Modifier.testTag("connect_5ghz_switch"),
                    colors = SwitchDefaults.colors(checkedTrackColor = EmeraldBright)
                )
            }
        }
    }

    // 5GHz High-speed Mode Info & Confirmation Popup (CANCEL / CONTINUE)
    if (show5GhzConfirmDialog) {
        AlertDialog(
            onDismissRequest = { show5GhzConfirmDialog = false },
            title = { Text("High-speed Mode (5GHz)") },
            text = {
                Text(
                    text = if (supports5Ghz) {
                        "Your device supports 5GHz Wi-Fi Direct/Hotspot. Switching to High-speed Mode refreshes the radar with an Emerald Green 5GHz QR code for faster offline transfers (both devices must support 5GHz)."
                    } else {
                        "Your device hardware reports 2.4GHz-only Wi-Fi support. You can continue with standard 2.4GHz mode for maximum compatibility."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        show5GhzConfirmDialog = false
                        val target = if (supports5Ghz) pending5GhzEnable else false
                        onToggle5Ghz(target)
                        radarRefreshKey++
                        onStartHost(target)
                    },
                    modifier = Modifier.testTag("confirm_5ghz_continue_button")
                ) {
                    Text("CONTINUE", color = EmeraldBright, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { show5GhzConfirmDialog = false },
                    modifier = Modifier.testTag("cancel_5ghz_button")
                ) {
                    Text("CANCEL")
                }
            }
        )
    }

    if (showStopDialog) {
        AlertDialog(
            onDismissRequest = { showStopDialog = false },
            title = { Text(stringResource(R.string.stop_sending_title)) },
            text = { Text(stringResource(R.string.stop_sending_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStopDialog = false
                        onStopAndExit()
                    },
                    modifier = Modifier.testTag("confirm_stop_sending_button")
                ) {
                    Text(
                        stringResource(R.string.stop).uppercase(),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showStopDialog = false }) {
                    Text(stringResource(R.string.cancel).uppercase())
                }
            }
        )
    }
}

@Composable
private fun RadarAvatarBackdrop(is5Ghz: Boolean) {
    val pulseTransition = rememberInfiniteTransition(label = "radarPulse")
    val ring1 by pulseTransition.animateFloat(
        initialValue = 0.18f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "ring1"
    )
    val ring2 by pulseTransition.animateFloat(
        initialValue = 0.18f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            tween(2200, delayMillis = 730, easing = LinearEasing),
            RepeatMode.Restart
        ),
        label = "ring2"
    )
    val ring3 by pulseTransition.animateFloat(
        initialValue = 0.18f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            tween(2200, delayMillis = 1460, easing = LinearEasing),
            RepeatMode.Restart
        ),
        label = "ring3"
    )

    val ringColor = if (is5Ghz) EmeraldGlow else EmeraldBright
    Canvas(modifier = Modifier.fillMaxSize()) {
        val maxRadius = minOf(size.width, size.height) * 0.52f
        listOf(ring1, ring2, ring3).forEach { progress ->
            val alpha = (1f - progress).coerceIn(0f, 0.52f)
            drawCircle(
                color = ringColor.copy(alpha = alpha),
                radius = maxRadius * progress,
                style = Stroke(width = 3.dp.toPx())
            )
        }
    }
}
