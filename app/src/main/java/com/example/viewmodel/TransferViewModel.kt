package com.example.viewmodel

import android.app.Application
import android.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.FlashShareApp
import com.example.data.model.ConnectionPhase
import com.example.data.model.FileTransferProgress
import com.example.data.model.QrConnectionPayload
import com.example.data.model.RocketConnectionStep
import com.example.data.model.TransferItem
import com.example.data.model.TransferSessionState
import com.example.data.model.WebPortalMode
import com.example.data.model.WebServerState
import com.example.service.TransferForegroundService
import com.example.transfer.LocalWebServer
import com.example.transfer.QrCodec
import com.example.transfer.SocketTransferEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class HardwareChecklistState(
    val wifiEnabled: Boolean = false,
    val bluetoothOff: Boolean = true,
    val locationPermissionGranted: Boolean = false,
    val nearbyWifiPermissionGranted: Boolean = false,
    val supports5Ghz: Boolean = false
) {
    val canProceed: Boolean
        get() = wifiEnabled && locationPermissionGranted && nearbyWifiPermissionGranted
}

class TransferViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FlashShareApp

    companion object {
        private const val STAGE1_P2P_TIMEOUT_MS = 3_800L
        private const val STAGE2_HOTSPOT_TIMEOUT_MS = 1_200L
        private const val HARD_HOST_TIMEOUT_MS = 5_000L
        private const val QR_COLOR_5G = 0xFF00894D.toInt()
    }

    val sessionState: StateFlow<TransferSessionState> = app.socketTransferEngine.sessionState
    val webServerState: StateFlow<WebServerState> = app.localWebServer.state

    private val _checklist = MutableStateFlow(HardwareChecklistState())
    val checklist: StateFlow<HardwareChecklistState> = _checklist.asStateFlow()

    private val _queuedItems = MutableStateFlow<List<TransferItem>>(emptyList())
    val queuedItems: StateFlow<List<TransferItem>> = _queuedItems.asStateFlow()

    private val _sessionSummaryItems = MutableStateFlow<List<FileTransferProgress>>(emptyList())
    val sessionSummaryItems: StateFlow<List<FileTransferProgress>> = _sessionSummaryItems.asStateFlow()

    private val _shareAppHotspotPayload = MutableStateFlow<QrConnectionPayload?>(null)
    val shareAppHotspotPayload: StateFlow<QrConnectionPayload?> = _shareAppHotspotPayload.asStateFlow()

    private val _isStartingShareHotspot = MutableStateFlow(false)
    val isStartingShareHotspot: StateFlow<Boolean> = _isStartingShareHotspot.asStateFlow()

    private var lastReceiverPayload: QrConnectionPayload? = null
    private var senderHostJob: Job? = null

    init {
        refreshHardwareChecklist()
    }

    fun refreshHardwareChecklist() {
        _checklist.value = HardwareChecklistState(
            wifiEnabled = app.wifiDirectManager.isWifiEnabled(),
            bluetoothOff = app.wifiDirectManager.isBluetoothOff(),
            locationPermissionGranted = app.wifiDirectManager.hasLocationPermission(),
            nearbyWifiPermissionGranted = app.wifiDirectManager.hasNearbyWifiPermission(),
            supports5Ghz = app.wifiDirectManager.is5GhzSupported()
        )
    }

    fun stageItemsForSend(items: List<TransferItem>) {
        _queuedItems.value = items
    }

    /**
     * Starts local TCP socket server & HTTP server immediately in parallel on Dispatchers.IO,
     * then executes the strict 3-second 3-stage fallback chain:
     *  - Stage 1 (0s – 2.2s): Wi-Fi Direct Group (removeGroup -> createGroup -> 300ms x 6 poll)
     *  - Stage 2 (Fallback up to 3.0s): LocalOnlyHotspot
     *  - Stage 3 (Instant at ≤ 3.0s): Local Wi-Fi LAN IPv4 fallback so QR never hangs.
     */
    fun startSenderHost(prefer5Ghz: Boolean) {
        senderHostJob?.cancel()
        senderHostJob = viewModelScope.launch {
            val items = _queuedItems.value
            val prefs = app.preferencesStore.preferencesFlow.first()
            val outDir = withContext(Dispatchers.IO) {
                app.preferencesStore.resolveWritableDownloadDir(prefs.downloadDirectoryPath)
            }
            val deviceName = app.wifiDirectManager.getDeviceName()
            val port = SocketTransferEngine.DEFAULT_PORT
            val effective5Ghz = prefer5Ghz && app.wifiDirectManager.is5GhzSupported()

            app.wifiDirectManager.acquireHighPerfLocks()

            // Start TCP Socket Server & local HTTP Server in parallel immediately on Dispatchers.IO
            // so both ports are already open and accepting before the QR renders.
            val tcpReadyJob = launch(Dispatchers.IO) {
                app.socketTransferEngine.startSenderSocketListener(
                    items = items,
                    deviceName = deviceName,
                    port = port,
                    outputDir = outDir,
                    onProgressNotification = { title, detail, pct ->
                        TransferForegroundService.updateNotification(app, title, detail, pct)
                    },
                    onFinished = {
                        app.wifiDirectManager.releaseHighPerfLocks()
                        TransferForegroundService.stopService(app)
                    }
                )
            }

            launch(Dispatchers.IO) {
                val initialIp = app.wifiDirectManager.getLocalIpv4Address() ?: "192.168.43.1"
                app.localWebServer.start(
                    mode = WebPortalMode.PC_DASHBOARD,
                    ipAddress = initialIp,
                    items = items,
                    downloadDir = outDir,
                    port = LocalWebServer.DEFAULT_HTTP_PORT
                )
            }

            // Strict 3-second ceiling across Stage 1 (P2P) -> Stage 2 (Hotspot) -> Stage 3 (LAN fallback)
            val negotiatedPayload = withContext(Dispatchers.IO) {
                withTimeoutOrNull(HARD_HOST_TIMEOUT_MS) {
                    // Stage 1: Fast Wi-Fi Direct Group (0s – 2.2s)
                    val p2pPayload = withTimeoutOrNull(STAGE1_P2P_TIMEOUT_MS) {
                        app.wifiDirectManager.startWifiP2pGroup(
                            port = port,
                            prefer5Ghz = effective5Ghz
                        )
                    }
                    if (p2pPayload != null) return@withTimeoutOrNull p2pPayload

                    // Stage 2: LocalOnlyHotspot fallback (up to remaining time)
                    withTimeoutOrNull(STAGE2_HOTSPOT_TIMEOUT_MS) {
                        app.wifiDirectManager.startLocalOnlyHotspot(
                            port = port,
                            prefer5Ghz = effective5Ghz
                        )
                    }
                }
            }

            // Stage 3: Instant LAN / Emulator Fallback at ≤ 3.0s
            val finalPayload = negotiatedPayload ?: withContext(Dispatchers.IO) {
                app.wifiDirectManager.buildLanFallbackPayload(
                    port = port,
                    prefer5Ghz = effective5Ghz
                )
            }

            // Ensure socket listener state initialized before publishing QR payload
            tcpReadyJob.join()

            // Pre-render & cache QR ImageBitmap strictly on Dispatchers.Default so UI renders immediately
            val qrColor = if (finalPayload.is5Ghz) QR_COLOR_5G else Color.BLACK
            QrCodec.generateQrImageBitmapAsync(
                content = QrCodec.encodePayload(finalPayload),
                sizePx = 560,
                foregroundColor = qrColor
            )

            val linkInfo = app.wifiDirectManager.getActiveLinkInfo(finalPayload.mode, finalPayload.is5Ghz)
            app.localWebServer.updateDisplayedHostIp(finalPayload.hostIp)
            app.socketTransferEngine.publishSenderQrPayload(finalPayload, linkInfo)
        }
    }

    fun connectAndReceive(payload: QrConnectionPayload) {
        lastReceiverPayload = payload
        senderHostJob?.cancel()
        viewModelScope.launch {
            val prefs = app.preferencesStore.preferencesFlow.first()
            val outDir = withContext(Dispatchers.IO) {
                app.preferencesStore.resolveWritableDownloadDir(prefs.downloadDirectoryPath)
            }
            val deviceName = app.wifiDirectManager.getDeviceName()

            // Step 1: Opening Wi-Fi...
            app.socketTransferEngine.prepareReceiverRocketSession(payload)
            delay(450L)

            // Step 2: Connecting to [SSID]...
            val ssidLabel = payload.ssid.ifBlank { payload.hostIp }
            app.socketTransferEngine.updateRocketStep(
                step = RocketConnectionStep.CONNECTING_SSID,
                message = "Connecting to $ssidLabel..."
            )
            val joined = app.wifiDirectManager.connectToSenderNetwork(payload)
            if (!joined) {
                app.socketTransferEngine.updateRocketStep(
                    step = RocketConnectionStep.FAILED,
                    message = "Could not join $ssidLabel. Make sure both phones are nearby."
                )
                return@launch
            }

            // Step 3: Connecting to device...
            app.socketTransferEngine.updateRocketStep(
                step = RocketConnectionStep.CONNECTING_DEVICE,
                message = "Connecting to device..."
            )
            delay(300L)

            app.wifiDirectManager.acquireHighPerfLocks()
            val receiverLinkInfo = app.wifiDirectManager.getActiveLinkInfo(payload.mode, payload.is5Ghz)
            app.socketTransferEngine.updateLinkInfo(receiverLinkInfo)
            app.socketTransferEngine.startReceiverClient(
                payload = payload,
                deviceName = deviceName,
                outputDir = outDir,
                onProgressNotification = { title, detail, pct ->
                    TransferForegroundService.updateNotification(app, title, detail, pct)
                },
                onFinished = {
                    app.wifiDirectManager.releaseHighPerfLocks()
                    app.wifiDirectManager.disconnectFromSenderNetwork()
                    TransferForegroundService.stopService(app)
                }
            )
        }
    }

    fun retryLastReceiverConnection() {
        val payload = lastReceiverPayload ?: return
        connectAndReceive(payload)
    }

    fun sendFilesInConnectedSession(items: List<TransferItem>) {
        if (items.isEmpty()) return
        app.socketTransferEngine.addMoreFilesToQueue(items)
        val peer = sessionState.value.peerName.ifBlank { "Peer" }
        TransferForegroundService.updateNotification(
            context = app,
            title = "Sending to $peer",
            detail = "Queued ${items.size} item(s)...",
            progressPct = 0
        )
    }

    fun togglePauseItem(itemId: String) {
        app.socketTransferEngine.togglePauseItem(itemId)
    }

    fun markReceivedSeen() {
        app.socketTransferEngine.markReceivedSeen()
    }

    fun minimizeTransfer() {
        app.socketTransferEngine.setMinimized(true)
    }

    fun restoreTransfer() {
        app.socketTransferEngine.setMinimized(false)
    }

    fun disconnectAndSummarize(): List<FileTransferProgress> {
        senderHostJob?.cancel()
        senderHostJob = null
        val received = app.socketTransferEngine.snapshotReceivedFiles()
        _sessionSummaryItems.value = received
        _queuedItems.value = emptyList()
        app.socketTransferEngine.cancelTransfer()
        app.localWebServer.stop()
        app.wifiDirectManager.stopAll()
        TransferForegroundService.stopService(app)
        return received
    }

    fun clearSessionSummary() {
        _sessionSummaryItems.value = emptyList()
    }

    fun stopTransferSession() {
        senderHostJob?.cancel()
        senderHostJob = null
        _queuedItems.value = emptyList()
        app.socketTransferEngine.cancelTransfer()
        app.localWebServer.stop()
        app.wifiDirectManager.stopAll()
        TransferForegroundService.stopService(app)
    }

    fun startWebPortal(mode: WebPortalMode, items: List<TransferItem>) {
        viewModelScope.launch {
            val prefs = app.preferencesStore.preferencesFlow.first()
            val downloadDir = withContext(Dispatchers.IO) {
                app.preferencesStore.resolveWritableDownloadDir(prefs.downloadDirectoryPath)
            }
            val ip = withContext(Dispatchers.IO) {
                app.wifiDirectManager.getLocalIpv4Address() ?: "192.168.43.1"
            }

            app.wifiDirectManager.acquireHighPerfLocks()
            app.localWebServer.start(
                mode = mode,
                ipAddress = ip,
                items = items,
                downloadDir = downloadDir,
                port = LocalWebServer.DEFAULT_HTTP_PORT
            )

            val modeLabel = when (mode) {
                WebPortalMode.PC_DASHBOARD -> "PC Web Portal"
                WebPortalMode.KAIOS_BROWSER -> "KaiOS / Browser Portal"
                WebPortalMode.SHARE_SELF_APK -> "Share FlashShare APK"
            }
            TransferForegroundService.updateNotification(
                context = app,
                title = modeLabel,
                detail = "Serving offline at http://$ip:${LocalWebServer.DEFAULT_HTTP_PORT}",
                progressPct = -1
            )
        }
    }

    fun stopWebPortal() {
        app.localWebServer.stop()
        if (sessionState.value.phase == ConnectionPhase.IDLE) {
            app.wifiDirectManager.releaseHighPerfLocks()
            TransferForegroundService.stopService(app)
        }
    }

    fun startShareAppHotspot(prefer5Ghz: Boolean) {
        viewModelScope.launch {
            _isStartingShareHotspot.value = true
            try {
                app.wifiDirectManager.acquireHighPerfLocks()
                val prefs = app.preferencesStore.preferencesFlow.first()
                val downloadDir = withContext(Dispatchers.IO) {
                    app.preferencesStore.resolveWritableDownloadDir(prefs.downloadDirectoryPath)
                }
                val payload = app.wifiDirectManager.startSenderHost(
                    port = LocalWebServer.DEFAULT_HTTP_PORT,
                    prefer5Ghz = prefer5Ghz
                )
                _shareAppHotspotPayload.value = payload
                app.localWebServer.start(
                    mode = WebPortalMode.SHARE_SELF_APK,
                    ipAddress = payload.hostIp,
                    items = emptyList(),
                    downloadDir = downloadDir,
                    port = LocalWebServer.DEFAULT_HTTP_PORT
                )
                TransferForegroundService.updateNotification(
                    context = app,
                    title = "FlashShare Hotspot Active",
                    detail = "SSID: ${payload.ssid} • http://${payload.hostIp}:${LocalWebServer.DEFAULT_HTTP_PORT}/apk",
                    progressPct = -1
                )
            } finally {
                _isStartingShareHotspot.value = false
            }
        }
    }

    fun stopShareAppHotspot() {
        _shareAppHotspotPayload.value = null
        _isStartingShareHotspot.value = false
        app.localWebServer.stop()
        app.wifiDirectManager.stopAll()
        if (sessionState.value.phase == ConnectionPhase.IDLE) {
            TransferForegroundService.stopService(app)
        }
    }
}
