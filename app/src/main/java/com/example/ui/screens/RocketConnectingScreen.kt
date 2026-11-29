package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.model.RocketConnectionStep
import com.example.data.model.TransferSessionState
import com.example.ui.theme.EmeraldBright
import com.example.ui.theme.EmeraldGlow
import com.example.ui.theme.EmeraldPrimary
import kotlinx.coroutines.delay

@Composable
fun RocketConnectingScreen(
    sessionState: TransferSessionState,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onConnectionSuccess: () -> Unit
) {
    BackHandler { onCancel() }

    // Auto-transition into Connected Mode Dashboard after displaying "Connection successful" pill toast
    LaunchedEffect(sessionState.rocketStep, sessionState.isConnected) {
        if (sessionState.rocketStep == RocketConnectionStep.SUCCESS || sessionState.isConnected) {
            delay(950L)
            onConnectionSuccess()
        }
    }

    val infinite = rememberInfiniteTransition(label = "rocketSpace")
    val rocketBob by infinite.animateFloat(
        initialValue = -14f,
        targetValue = 14f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bob"
    )
    val flameScale by infinite.animateFloat(
        initialValue = 0.72f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(260, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "flame"
    )
    val starScroll by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "stars"
    )
    val orbitPulse by infinite.animateFloat(
        initialValue = 0.65f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbit"
    )

    val ssidLabel = sessionState.qrPayload?.ssid?.ifBlank { sessionState.qrPayload.hostIp }
        ?: sessionState.peerName.ifBlank { "FlashShare" }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0A2E23),
                        Color(0xFF0F4C38),
                        Color(0xFF1D7A5B),
                        Color(0xFF3CC492)
                    )
                )
            )
    ) {
        // Space-themed Starfield & Mint Rocket Canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height * 0.42f + rocketBob

            // Moving stars streaming downward to convey rocket ascent
            val starCoords = listOf(
                0.12f to 0.08f, 0.24f to 0.34f, 0.36f to 0.16f, 0.78f to 0.12f,
                0.86f to 0.28f, 0.18f to 0.64f, 0.72f to 0.56f, 0.90f to 0.72f,
                0.45f to 0.06f, 0.62f to 0.22f, 0.08f to 0.48f, 0.82f to 0.44f,
                0.28f to 0.78f, 0.66f to 0.82f
            )
            starCoords.forEachIndexed { idx, (sx, sy) ->
                val yNorm = (sy + starScroll) % 1f
                val radius = if (idx % 3 == 0) 4.dp.toPx() else 2.4.dp.toPx()
                drawCircle(
                    color = Color(0xFFBDFCE0).copy(alpha = 0.65f),
                    radius = radius,
                    center = Offset(size.width * sx, size.height * yNorm)
                )
            }

            // Soft Mint Halo Rings behind rocket
            drawCircle(
                color = Color(0xFF9BF6CE).copy(alpha = 0.14f),
                radius = 128.dp.toPx() * orbitPulse,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = Color(0xFF9BF6CE).copy(alpha = 0.24f),
                radius = 92.dp.toPx(),
                center = Offset(cx, cy),
                style = Stroke(width = 2.dp.toPx())
            )

            // Exhaust Flame (amber/gold + bright white inner core)
            val rocketW = 46.dp.toPx()
            val rocketH = 112.dp.toPx()
            val nozzleY = cy + rocketH * 0.42f

            val outerFlame = Path().apply {
                moveTo(cx - rocketW * 0.34f, nozzleY)
                lineTo(cx, nozzleY + 62.dp.toPx() * flameScale)
                lineTo(cx + rocketW * 0.34f, nozzleY)
                close()
            }
            drawPath(outerFlame, color = Color(0xFFFFB020))

            val innerFlame = Path().apply {
                moveTo(cx - rocketW * 0.18f, nozzleY)
                lineTo(cx, nozzleY + 38.dp.toPx() * flameScale)
                lineTo(cx + rocketW * 0.18f, nozzleY)
                close()
            }
            drawPath(innerFlame, color = Color(0xFFFFF4C2))

            // Left & Right Fins
            val leftFin = Path().apply {
                moveTo(cx - rocketW * 0.5f, cy + rocketH * 0.1f)
                lineTo(cx - rocketW * 0.96f, cy + rocketH * 0.48f)
                lineTo(cx - rocketW * 0.38f, cy + rocketH * 0.38f)
                close()
            }
            val rightFin = Path().apply {
                moveTo(cx + rocketW * 0.5f, cy + rocketH * 0.1f)
                lineTo(cx + rocketW * 0.96f, cy + rocketH * 0.48f)
                lineTo(cx + rocketW * 0.38f, cy + rocketH * 0.38f)
                close()
            }
            drawPath(leftFin, color = Color(0xFF00894D))
            drawPath(rightFin, color = Color(0xFF00894D))

            // Rocket Body
            val bodyPath = Path().apply {
                moveTo(cx, cy - rocketH * 0.6f)
                cubicTo(
                    cx + rocketW * 0.72f, cy - rocketH * 0.25f,
                    cx + rocketW * 0.62f, cy + rocketH * 0.24f,
                    cx + rocketW * 0.36f, nozzleY
                )
                lineTo(cx - rocketW * 0.36f, nozzleY)
                cubicTo(
                    cx - rocketW * 0.62f, cy + rocketH * 0.24f,
                    cx - rocketW * 0.72f, cy - rocketH * 0.25f,
                    cx, cy - rocketH * 0.6f
                )
                close()
            }
            drawPath(bodyPath, color = Color(0xFFF3FFF9))

            // Nose Cone Accent
            val nosePath = Path().apply {
                moveTo(cx, cy - rocketH * 0.6f)
                lineTo(cx + rocketW * 0.32f, cy - rocketH * 0.28f)
                lineTo(cx - rocketW * 0.32f, cy - rocketH * 0.28f)
                close()
            }
            drawPath(nosePath, color = Color(0xFF00A859))

            // Porthole Window
            drawCircle(
                color = Color(0xFF0E4431),
                radius = 13.dp.toPx(),
                center = Offset(cx, cy - rocketH * 0.05f)
            )
            drawCircle(
                color = Color(0xFF69F0AE),
                radius = 9.dp.toPx(),
                center = Offset(cx, cy - rocketH * 0.05f)
            )
        }

        // Top Back Button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onCancel,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.28f))
                    .testTag("rocket_cancel_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel connecting", tint = Color.White)
            }
        }

        // Step-by-Step Live Handshake Status Area
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            when (sessionState.rocketStep) {
                RocketConnectionStep.OPENING_WIFI -> {
                    Text(
                        text = "Opening Wi-Fi...",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("rocket_status_text")
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Preparing direct local channel",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                }

                RocketConnectionStep.CONNECTING_SSID -> {
                    Text(
                        text = "Connecting to $ssidLabel...",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("rocket_status_text")
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Joining offline high-speed hotspot",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                }

                RocketConnectionStep.CONNECTING_DEVICE -> {
                    // Step 3: Dark modal indicator "Connecting to device..."
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Color(0xE6141816),
                        shadowElevation = 12.dp,
                        modifier = Modifier.testTag("rocket_connecting_device_modal")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = EmeraldGlow,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(14.dp))
                            Text(
                                text = "Connecting to device...",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                RocketConnectionStep.SUCCESS -> {
                    // Step 4: "Connection successful" pill toast
                    AnimatedVisibility(
                        visible = true,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xEB121614),
                            shadowElevation = 10.dp,
                            modifier = Modifier.testTag("rocket_connection_success_toast")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = EmeraldGlow,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "Connection successful",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                RocketConnectionStep.FAILED -> {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0xEB1B1B1B),
                        shadowElevation = 12.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = Color(0xFFFF7043),
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Connection Failed",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = sessionState.errorMessage ?: "Could not reach sender over local Wi-Fi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.78f),
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(onClick = onCancel) {
                                    Text("Back", color = Color.White)
                                }
                                Button(
                                    onClick = onRetry,
                                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldBright)
                                ) {
                                    Text("Retry", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
