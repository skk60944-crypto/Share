package com.example.transfer

import android.content.Context
import android.media.MediaScannerConnection
import com.example.data.local.HistoryRepository
import com.example.data.local.TransferHistoryEntity
import com.example.data.model.ConnectionPhase
import com.example.data.model.FileTransferProgress
import com.example.data.model.FileTransferStatus
import com.example.data.model.ItemCategory
import com.example.data.model.QrConnectionPayload
import com.example.data.model.RocketConnectionStep
import com.example.data.model.TransferDirection
import com.example.data.model.TransferItem
import com.example.data.model.TransferSessionState
import com.example.data.repository.AppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32

class SocketTransferEngine(
    private val context: Context,
    private val appRepository: AppRepository,
    private val historyRepository: HistoryRepository
) {
    companion object {
        const val DEFAULT_PORT = 8988
        private const val PROTOCOL_MAGIC_V3 = "FSH3"
        private const val PROTOCOL_MAGIC_V2 = "FSH2"
        private const val CHUNK_SIZE = 1024 * 1024             // 1 MB chunks
        private const val STREAM_BUFFER_SIZE = 2 * 1024 * 1024 // 2 MB (strictly > 1 MB chunk to avoid double-copy)
        private const val FILE_BUFFER_SIZE = 4 * 1024 * 1024   // 4 MB disk write buffer
        private const val SOCKET_BUFFER_SIZE = 8 * 1024 * 1024 // 8 MB SO_RCVBUF / SO_SNDBUF for TCP window scaling
        private const val IPTOS_THROUGHPUT = 0x08
        private const val PROGRESS_UPDATE_INTERVAL_MS = 200L
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 500L

        private const val MSG_FILE_START: Int = 1
        private const val MSG_FILE_RESUME_OFFSET: Int = 2
        private const val MSG_FILE_CHUNK: Int = 3
        private const val MSG_FILE_END: Int = 4
        private const val MSG_FILE_ACK: Int = 5
        private const val MSG_PAUSE_TOGGLE: Int = 6
        private const val MSG_DISCONNECT: Int = 9
        private const val MSG_FILE_START_PARALLEL: Int = 10
        private const val MSG_FILE_END_PARALLEL: Int = 11
    }

    private data class IncomingFileContext(
        val itemId: String,
        val fileName: String,
        val category: ItemCategory,
        val totalBytes: Long,
        val packageName: String?,
        val partFile: File,
        val finalFile: File,
        val out: BufferedOutputStream,
        val crc: CRC32,
        var receivedBytes: Long,
        val resumeOffset: Long,
        val startMs: Long,
        var lastReportMs: Long,
        var lastNotificationMs: Long,
        var lastWindowBytes: Long,
        var lastWindowMs: Long,
        var smoothedSpeedBps: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null
    private var activeOutput: DataOutputStream? = null
    private val writerMutex = Mutex()

    private var outgoingChannel: Channel<TransferItem> = Channel(Channel.UNLIMITED)
    private val pausedItems = ConcurrentHashMap.newKeySet<String>()
    private val pendingResumeOffsets = ConcurrentHashMap<String, CompletableDeferred<Long>>()
    private val pendingAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val parallelWorkers = CopyOnWriteArrayList<ParallelWorkerConnection>()
    private val parallelIncomingFiles = ConcurrentHashMap<String, ParallelIncomingFile>()
    private val parallelWorkerJobs = CopyOnWriteArrayList<Job>()
    @Volatile
    private var activeSessionToken: String = ""
    @Volatile
    private var currentPeerName: String = ""
    private val outgoingSeq = AtomicInteger(0)
    private val sessionGeneration = AtomicInteger(0)

    private val _sessionState = MutableStateFlow(TransferSessionState())
    val sessionState: StateFlow<TransferSessionState> = _sessionState.asStateFlow()

    fun prepareReceiverRocketSession(payload: QrConnectionPayload) {
        cancelTransfer()
        _sessionState.value = TransferSessionState(
            phase = ConnectionPhase.CONNECTING_TO_SENDER,
            direction = TransferDirection.RECEIVED,
            qrPayload = payload,
            peerName = payload.deviceName.ifBlank { payload.ssid },
            statusMessage = "Opening Wi-Fi...",
            rocketStep = RocketConnectionStep.OPENING_WIFI,
            isConnected = false
        )
    }

    fun updateRocketStep(step: RocketConnectionStep, message: String? = null) {
        _sessionState.update { state ->
            state.copy(
                rocketStep = step,
                statusMessage = message ?: state.statusMessage,
                phase = if (step == RocketConnectionStep.FAILED) ConnectionPhase.ERROR else state.phase,
                errorMessage = if (step == RocketConnectionStep.FAILED) message else state.errorMessage
            )
        }
    }

    fun addMoreFilesToQueue(items: List<TransferItem>) {
        if (items.isEmpty()) return
        val existingIds = _sessionState.value.files.map { it.itemId }.toSet()
        val taggedItems = items.map { item ->
            val uniqueId = if (item.id in existingIds) {
                "${item.id}_${outgoingSeq.incrementAndGet()}"
            } else {
                item.id
            }
            item.copy(id = uniqueId)
        }

        _sessionState.update { state ->
            val extraProgress = taggedItems.map { item ->
                FileTransferProgress(
                    itemId = item.id,
                    fileName = item.effectiveTransferName,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    status = FileTransferStatus.QUEUED,
                    direction = TransferDirection.SENT,
                    category = item.category,
                    packageName = item.packageName
                )
            }
            state.copy(
                files = state.files + extraProgress,
                phase = if (state.isConnected) ConnectionPhase.TRANSFERRING else state.phase
            )
        }

        taggedItems.forEach { outgoingChannel.trySend(it) }
    }

    fun togglePauseItem(itemId: String) {
        val nowPaused = if (pausedItems.contains(itemId)) {
            pausedItems.remove(itemId)
            false
        } else {
            pausedItems.add(itemId)
            true
        }

        _sessionState.update { state ->
            val updated = state.files.map { f ->
                if (f.itemId == itemId &&
                    (f.status == FileTransferStatus.TRANSFERRING || f.status == FileTransferStatus.PAUSED)
                ) {
                    f.copy(status = if (nowPaused) FileTransferStatus.PAUSED else FileTransferStatus.TRANSFERRING)
                } else {
                    f
                }
            }
            state.copy(files = updated)
        }

        val out = activeOutput ?: return
        scope.launch {
            try {
                writerMutex.withLock {
                    out.writeByte(MSG_PAUSE_TOGGLE)
                    out.writeUTF(itemId)
                    out.writeByte(if (nowPaused) 1 else 0)
                    out.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun markReceivedSeen() {
        _sessionState.update { it.copy(unreadReceivedCount = 0) }
    }

    fun snapshotReceivedFiles(): List<FileTransferProgress> {
        return _sessionState.value.receivedFiles.filter {
            it.status == FileTransferStatus.COMPLETED || it.savedPath != null
        }
    }

    /**
     * Immediately binds the TCP ServerSocket on Dispatchers.IO so the port is open and ready
     * to accept peer connections BEFORE Wi-Fi Direct / Hotspot negotiation completes.
     */
    fun startSenderSocketListener(
        items: List<TransferItem>,
        deviceName: String,
        port: Int,
        outputDir: File,
        onProgressNotification: (title: String, detail: String, progressPct: Int) -> Unit,
        onFinished: () -> Unit
    ) {
        val preserveMinimized = _sessionState.value.isMinimized &&
            (_sessionState.value.phase == ConnectionPhase.PREPARING_HOTSPOT ||
                _sessionState.value.phase == ConnectionPhase.WAITING_FOR_RECEIVER)
        val generation = tearDownPreviousSession()
        outgoingChannel = Channel(Channel.UNLIMITED)
        pausedItems.clear()

        val initialFiles = items.map { item ->
            FileTransferProgress(
                itemId = item.id,
                fileName = item.effectiveTransferName,
                totalBytes = item.sizeBytes,
                transferredBytes = 0L,
                status = FileTransferStatus.QUEUED,
                direction = TransferDirection.SENT,
                category = item.category,
                packageName = item.packageName
            )
        }
        items.forEach { outgoingChannel.trySend(it) }

        _sessionState.value = TransferSessionState(
            phase = ConnectionPhase.PREPARING_HOTSPOT,
            direction = TransferDirection.SENT,
            qrPayload = null,
            files = initialFiles,
            isMinimized = preserveMinimized,
            isConnected = false,
            statusMessage = "Starting local Wi-Fi channel..."
        )

        activeJob = scope.launch {
            var localServerSocket: ServerSocket? = null
            var localClientSocket: Socket? = null
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    // Set large receive buffer BEFORE bind/accept so TCP Window Scaling advertises it in SYN
                    receiveBufferSize = SOCKET_BUFFER_SIZE
                    bind(InetSocketAddress(port), 16)
                    soTimeout = 0
                }
                localServerSocket = ss
                if (sessionGeneration.get() != generation) {
                    try { ss.close() } catch (_: Exception) {}
                    return@launch
                }
                serverSocket = ss

                val token = UUID.randomUUID().toString()
                activeSessionToken = token
                var controlStarted = false
                var controlJob: Job? = null

                // Accept control socket first, then concurrently accept up to 4 FSHD parallel worker sockets
                while (scope.isActive && sessionGeneration.get() == generation && !ss.isClosed) {
                    val accepted = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    if (sessionGeneration.get() != generation) {
                        try { accepted.close() } catch (_: Exception) {}
                        break
                    }
                    ParallelStreamTransfer.tuneSocket(accepted)

                    if (!controlStarted) {
                        controlStarted = true
                        localClientSocket = accepted
                        clientSocket = accepted
                        controlJob = scope.launch {
                            try {
                                runFullDuplexSession(
                                    socket = accepted,
                                    localDeviceName = deviceName,
                                    isHost = true,
                                    hostSessionToken = token,
                                    remoteHostIp = null,
                                    remotePort = port,
                                    outputDir = outputDir,
                                    onProgressNotification = onProgressNotification
                                )
                            } catch (_: CancellationException) {
                                if (sessionGeneration.get() == generation) {
                                    _sessionState.update {
                                        it.copy(phase = ConnectionPhase.IDLE, isConnected = false, statusMessage = "Session closed")
                                    }
                                }
                            } catch (e: Exception) {
                                if (sessionGeneration.get() == generation) {
                                    _sessionState.update {
                                        it.copy(
                                            phase = ConnectionPhase.ERROR,
                                            isConnected = false,
                                            errorMessage = e.localizedMessage ?: "Socket host error"
                                        )
                                    }
                                }
                            } finally {
                                try { ss.close() } catch (_: Exception) {}
                            }
                        }
                    } else {
                        // Incoming parallel worker socket ("FSHD" + token + workerId)
                        scope.launch {
                            try {
                                val workerIn = DataInputStream(
                                    BufferedInputStream(accepted.getInputStream(), STREAM_BUFFER_SIZE)
                                )
                                val workerOut = DataOutputStream(
                                    BufferedOutputStream(accepted.getOutputStream(), STREAM_BUFFER_SIZE)
                                )
                                val magic = workerIn.readUTF()
                                val peerToken = workerIn.readUTF()
                                val workerId = workerIn.readInt()
                                if (magic != ParallelStreamTransfer.WORKER_MAGIC ||
                                    peerToken != token ||
                                    parallelWorkers.size >= ParallelStreamTransfer.PARALLEL_STREAM_COUNT
                                ) {
                                    accepted.close()
                                    return@launch
                                }
                                val conn = ParallelWorkerConnection(workerId, accepted, workerIn, workerOut)
                                registerParallelWorker(conn, generation)
                            } catch (_: Exception) {
                                try { accepted.close() } catch (_: Exception) {}
                            }
                        }
                    }
                }
                controlJob?.join()
            } catch (_: CancellationException) {
                if (sessionGeneration.get() == generation) {
                    _sessionState.update {
                        it.copy(phase = ConnectionPhase.IDLE, isConnected = false, statusMessage = "Session closed")
                    }
                }
            } catch (e: Exception) {
                if (sessionGeneration.get() == generation) {
                    _sessionState.update {
                        it.copy(
                            phase = ConnectionPhase.ERROR,
                            isConnected = false,
                            errorMessage = e.localizedMessage ?: "Socket host error"
                        )
                    }
                }
            } finally {
                try { localClientSocket?.close() } catch (_: Exception) {}
                try { localServerSocket?.close() } catch (_: Exception) {}
                if (sessionGeneration.get() == generation) {
                    closeSockets()
                    onFinished()
                }
            }
        }
    }

    /**
     * Publishes the resolved QR payload (from P2P, Hotspot, or LAN fallback) without restarting
     * the already-listening TCP socket or losing the user's minimized state.
     */
    fun publishSenderQrPayload(qrPayload: QrConnectionPayload, linkInfo: String = "") {
        _sessionState.update { state ->
            if (state.phase == ConnectionPhase.IDLE) return@update state
            val nextPhase = if (state.isConnected) state.phase else ConnectionPhase.WAITING_FOR_RECEIVER
            state.copy(
                phase = nextPhase,
                qrPayload = qrPayload,
                linkInfo = linkInfo.ifBlank { state.linkInfo },
                statusMessage = "Waiting for Receiver ${qrPayload.ssid}"
            )
        }
    }

    fun updateLinkInfo(linkInfo: String) {
        if (linkInfo.isBlank()) return
        _sessionState.update { it.copy(linkInfo = linkInfo) }
    }

    fun startSenderServer(
        items: List<TransferItem>,
        deviceName: String,
        qrPayload: QrConnectionPayload,
        outputDir: File,
        onProgressNotification: (title: String, detail: String, progressPct: Int) -> Unit,
        onFinished: () -> Unit
    ) {
        startSenderSocketListener(
            items = items,
            deviceName = deviceName,
            port = qrPayload.port,
            outputDir = outputDir,
            onProgressNotification = onProgressNotification,
            onFinished = onFinished
        )
        publishSenderQrPayload(qrPayload)
    }

    fun startReceiverClient(
        payload: QrConnectionPayload,
        deviceName: String,
        outputDir: File,
        onProgressNotification: (title: String, detail: String, progressPct: Int) -> Unit,
        onFinished: () -> Unit
    ) {
        val generation = tearDownPreviousSession()
        outgoingChannel = Channel(Channel.UNLIMITED)
        pausedItems.clear()

        _sessionState.update { state ->
            state.copy(
                phase = ConnectionPhase.CONNECTING_TO_SENDER,
                direction = TransferDirection.RECEIVED,
                qrPayload = payload,
                peerName = payload.deviceName.ifBlank { payload.ssid },
                rocketStep = RocketConnectionStep.CONNECTING_DEVICE,
                statusMessage = "Connecting to device..."
            )
        }

        activeJob = scope.launch {
            var localSocket: Socket? = null
            try {
                outputDir.mkdirs()
                val socket = Socket()
                localSocket = socket
                if (sessionGeneration.get() != generation) return@launch
                clientSocket = socket
                socket.tcpNoDelay = true
                socket.receiveBufferSize = SOCKET_BUFFER_SIZE
                socket.sendBufferSize = SOCKET_BUFFER_SIZE
                try {
                    socket.trafficClass = IPTOS_THROUGHPUT
                } catch (_: Exception) {
                }
                socket.connect(InetSocketAddress(payload.hostIp, payload.port), 15_000)

                runFullDuplexSession(
                    socket = socket,
                    localDeviceName = deviceName,
                    isHost = false,
                    hostSessionToken = "",
                    remoteHostIp = payload.hostIp,
                    remotePort = payload.port,
                    outputDir = outputDir,
                    onProgressNotification = onProgressNotification
                )
            } catch (_: CancellationException) {
                if (sessionGeneration.get() == generation) {
                    _sessionState.update {
                        it.copy(phase = ConnectionPhase.IDLE, isConnected = false, statusMessage = "Disconnected")
                    }
                }
            } catch (e: Exception) {
                if (sessionGeneration.get() == generation) {
                    _sessionState.update {
                        it.copy(
                            phase = ConnectionPhase.ERROR,
                            isConnected = false,
                            rocketStep = RocketConnectionStep.FAILED,
                            errorMessage = e.localizedMessage ?: "Unable to connect to sender"
                        )
                    }
                }
            } finally {
                try { localSocket?.close() } catch (_: Exception) {}
                if (sessionGeneration.get() == generation) {
                    closeSockets()
                    onFinished()
                }
            }
        }
    }

    private suspend fun runFullDuplexSession(
        socket: Socket,
        localDeviceName: String,
        isHost: Boolean,
        hostSessionToken: String,
        remoteHostIp: String?,
        remotePort: Int,
        outputDir: File,
        onProgressNotification: (title: String, detail: String, progressPct: Int) -> Unit
    ) {
        val generation = sessionGeneration.get()
        ParallelStreamTransfer.tuneSocket(socket)

        val input = DataInputStream(BufferedInputStream(socket.getInputStream(), STREAM_BUFFER_SIZE))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER_SIZE))
        activeOutput = output

        var peerSupportsParallel = false
        var negotiatedToken = hostSessionToken

        val peerName = if (isHost) {
            output.writeUTF(PROTOCOL_MAGIC_V3)
            output.writeUTF(localDeviceName)
            output.writeUTF(hostSessionToken)
            output.flush()
            val peerMagic = input.readUTF()
            if (peerMagic != PROTOCOL_MAGIC_V3 && peerMagic != PROTOCOL_MAGIC_V2) {
                throw IllegalStateException("Incompatible peer protocol")
            }
            peerSupportsParallel = (peerMagic == PROTOCOL_MAGIC_V3)
            input.readUTF()
        } else {
            val senderMagic = input.readUTF()
            if (senderMagic != PROTOCOL_MAGIC_V3 && senderMagic != PROTOCOL_MAGIC_V2) {
                throw IllegalStateException("Invalid FlashShare host")
            }
            val hostName = input.readUTF()
            if (senderMagic == PROTOCOL_MAGIC_V3) {
                peerSupportsParallel = true
                negotiatedToken = input.readUTF()
                activeSessionToken = negotiatedToken
                output.writeUTF(PROTOCOL_MAGIC_V3)
            } else {
                output.writeUTF(PROTOCOL_MAGIC_V2)
            }
            output.writeUTF(localDeviceName)
            output.flush()
            hostName
        }

        currentPeerName = peerName

        // Client proactively opens 4 parallel FSHD worker TCP streams to the exact same host port
        if (!isHost && peerSupportsParallel && !remoteHostIp.isNullOrBlank() && negotiatedToken.isNotBlank()) {
            repeat(ParallelStreamTransfer.PARALLEL_STREAM_COUNT) { workerId ->
                scope.launch(Dispatchers.IO) {
                    try {
                        val workerSocket = Socket()
                        ParallelStreamTransfer.tuneSocket(workerSocket)
                        workerSocket.connect(InetSocketAddress(remoteHostIp, remotePort), 8_000)
                        if (sessionGeneration.get() != generation) {
                            workerSocket.close()
                            return@launch
                        }
                        val workerIn = DataInputStream(
                            BufferedInputStream(workerSocket.getInputStream(), STREAM_BUFFER_SIZE)
                        )
                        val workerOut = DataOutputStream(
                            BufferedOutputStream(workerSocket.getOutputStream(), STREAM_BUFFER_SIZE)
                        )
                        workerOut.writeUTF(ParallelStreamTransfer.WORKER_MAGIC)
                        workerOut.writeUTF(negotiatedToken)
                        workerOut.writeInt(workerId)
                        workerOut.flush()

                        val conn = ParallelWorkerConnection(workerId, workerSocket, workerIn, workerOut)
                        registerParallelWorker(conn, generation)
                    } catch (_: Exception) {
                        // Graceful fallback to main TCP stream if extra worker socket fails
                    }
                }
            }
        }

        _sessionState.update { state ->
            state.copy(
                phase = if (state.files.any { it.status == FileTransferStatus.QUEUED }) {
                    ConnectionPhase.TRANSFERRING
                } else {
                    ConnectionPhase.CONNECTED
                },
                peerName = peerName,
                isConnected = true,
                isMinimized = false,
                rocketStep = RocketConnectionStep.SUCCESS,
                statusMessage = "Connected to $peerName",
                parallelStreams = parallelWorkers.size.coerceAtLeast(1)
            )
        }

        // Launch writer coroutine for outgoing files (bidirectional!)
        val writerJob = scope.launch {
            var sessionBytesSent = 0L
            var sessionStartMs = System.currentTimeMillis()
            for (item in outgoingChannel) {
                if (!isActive) break
                if (sessionBytesSent == 0L) sessionStartMs = System.currentTimeMillis()
                try {
                    val sentDelta = sendSingleFileFramed(
                        item = item,
                        output = output,
                        peerName = peerName,
                        sessionStartMs = sessionStartMs,
                        priorSessionBytes = sessionBytesSent,
                        onProgressNotification = onProgressNotification
                    )
                    sessionBytesSent += sentDelta
                } catch (_: CancellationException) {
                    break
                } catch (_: Exception) {
                    updateFileProgress(
                        itemId = item.id,
                        transferred = 0L,
                        total = item.sizeBytes,
                        status = FileTransferStatus.FAILED
                    )
                }

                // If no more active transfers, settle back to CONNECTED (keep session open!)
                _sessionState.update { s ->
                    val stillActive = s.files.any {
                        it.status == FileTransferStatus.QUEUED ||
                            it.status == FileTransferStatus.TRANSFERRING ||
                            it.status == FileTransferStatus.PAUSED
                    }
                    if (!stillActive && s.isConnected) {
                        s.copy(phase = ConnectionPhase.CONNECTED, speedBytesPerSec = 0L, etaSeconds = 0L)
                    } else {
                        s
                    }
                }
            }
        }

        // Reader loop on current coroutine with a single reused buffer (zero GC thrashing)
        val incomingContexts = HashMap<String, IncomingFileContext>()
        var chunkReadBuffer = ByteArray(CHUNK_SIZE)
        var sessionBytesReceived = 0L

        try {
            while (scope.isActive && !socket.isClosed) {
                val msgType = try {
                    input.readByte().toInt()
                } catch (_: EOFException) {
                    break
                }

                when (msgType) {
                    MSG_DISCONNECT -> break

                    MSG_FILE_START -> {
                        val itemId = input.readUTF()
                        val fileName = sanitizeFileName(input.readUTF())
                        val categoryName = input.readUTF()
                        val totalBytes = input.readLong()
                        val pkgName = input.readUTF().ifBlank { null }
                        val category = runCatching { ItemCategory.valueOf(categoryName) }.getOrDefault(ItemCategory.OTHER)

                        outputDir.mkdirs()
                        val partFile = File(outputDir, "$fileName.fspart")
                        val finalFile = uniqueDestinationFile(outputDir, fileName)
                        val resumeOffset = if (partFile.exists() && partFile.length() in 1L until totalBytes) {
                            partFile.length()
                        } else {
                            0L
                        }

                        val nowMs = System.currentTimeMillis()
                        val bufferedOut = BufferedOutputStream(
                            FileOutputStream(partFile, resumeOffset > 0L),
                            FILE_BUFFER_SIZE
                        )

                        val ctx = IncomingFileContext(
                            itemId = itemId,
                            fileName = fileName,
                            category = category,
                            totalBytes = totalBytes,
                            packageName = pkgName,
                            partFile = partFile,
                            finalFile = finalFile,
                            out = bufferedOut,
                            crc = CRC32(),
                            receivedBytes = resumeOffset,
                            resumeOffset = resumeOffset,
                            startMs = nowMs,
                            lastReportMs = nowMs,
                            lastNotificationMs = 0L,
                            lastWindowBytes = resumeOffset,
                            lastWindowMs = nowMs,
                            smoothedSpeedBps = _sessionState.value.speedBytesPerSec
                        )
                        incomingContexts[itemId] = ctx

                        _sessionState.update { state ->
                            state.copy(
                                phase = ConnectionPhase.TRANSFERRING,
                                unreadReceivedCount = state.unreadReceivedCount + 1,
                                files = state.files + FileTransferProgress(
                                    itemId = itemId,
                                    fileName = fileName,
                                    totalBytes = totalBytes,
                                    transferredBytes = resumeOffset,
                                    status = FileTransferStatus.TRANSFERRING,
                                    direction = TransferDirection.RECEIVED,
                                    category = category,
                                    resumedFromBytes = resumeOffset,
                                    packageName = pkgName
                                )
                            )
                        }

                        writerMutex.withLock {
                            output.writeByte(MSG_FILE_RESUME_OFFSET)
                            output.writeUTF(itemId)
                            output.writeLong(resumeOffset)
                            output.flush()
                        }
                    }

                    MSG_FILE_RESUME_OFFSET -> {
                        val itemId = input.readUTF()
                        val offset = input.readLong()
                        pendingResumeOffsets.remove(itemId)?.complete(offset)
                    }

                    MSG_FILE_CHUNK -> {
                        val itemId = input.readUTF()
                        val len = input.readInt()
                        if (len > chunkReadBuffer.size) {
                            chunkReadBuffer = ByteArray(len)
                        }
                        input.readFully(chunkReadBuffer, 0, len)

                        val ctx = incomingContexts[itemId]
                        if (ctx != null) {
                            ctx.out.write(chunkReadBuffer, 0, len)
                            ctx.crc.update(chunkReadBuffer, 0, len)
                            ctx.receivedBytes += len
                            sessionBytesReceived += len

                            val now = System.currentTimeMillis()
                            if (now - ctx.lastReportMs >= PROGRESS_UPDATE_INTERVAL_MS || ctx.receivedBytes >= ctx.totalBytes) {
                                val deltaMs = (now - ctx.lastWindowMs).coerceAtLeast(1L)
                                val deltaBytes = (ctx.receivedBytes - ctx.lastWindowBytes).coerceAtLeast(0L)
                                val instantSpeed = (deltaBytes * 1000L) / deltaMs
                                val speed = if (ctx.smoothedSpeedBps <= 0L) {
                                    instantSpeed
                                } else {
                                    ((instantSpeed * 7L) + (ctx.smoothedSpeedBps * 3L)) / 10L
                                }
                                ctx.smoothedSpeedBps = speed
                                ctx.lastReportMs = now
                                ctx.lastWindowMs = now
                                ctx.lastWindowBytes = ctx.receivedBytes

                                val status = if (pausedItems.contains(itemId)) {
                                    FileTransferStatus.PAUSED
                                } else {
                                    FileTransferStatus.TRANSFERRING
                                }
                                updateFileProgress(
                                    itemId = itemId,
                                    transferred = ctx.receivedBytes,
                                    total = ctx.totalBytes,
                                    status = status,
                                    resumedFrom = ctx.resumeOffset,
                                    speedBps = speed
                                )
                                if (now - ctx.lastNotificationMs >= NOTIFICATION_UPDATE_INTERVAL_MS || ctx.receivedBytes >= ctx.totalBytes) {
                                    ctx.lastNotificationMs = now
                                    val pct = if (ctx.totalBytes > 0L) {
                                        ((ctx.receivedBytes * 100L) / ctx.totalBytes).toInt()
                                    } else 100
                                    onProgressNotification("Receiving from $peerName", "${ctx.fileName} ($pct%)", pct)
                                }
                            }
                        }
                    }

                    MSG_FILE_END -> {
                        val itemId = input.readUTF()
                        val senderCrc = input.readLong()
                        val ctx = incomingContexts.remove(itemId)
                        if (ctx != null) {
                            try {
                                ctx.out.flush()
                                ctx.out.close()
                            } catch (_: Exception) {
                            }
                            val integrityOk = (senderCrc == ctx.crc.value) && ctx.receivedBytes == ctx.totalBytes
                            if (integrityOk) {
                                if (ctx.finalFile.exists()) ctx.finalFile.delete()
                                ctx.partFile.renameTo(ctx.finalFile)
                            }

                            // Send ACK immediately so the sender does not stall waiting for MediaStore/DB writes
                            writerMutex.withLock {
                                output.writeByte(MSG_FILE_ACK)
                                output.writeUTF(itemId)
                                output.writeByte(if (integrityOk) 1 else 0)
                                output.flush()
                            }

                            val elapsedSec = ((System.currentTimeMillis() - ctx.startMs).coerceAtLeast(1L)) / 1000.0
                            val fileSpeed = ((ctx.receivedBytes - ctx.resumeOffset) / elapsedSec).toLong().coerceAtLeast(0L)

                            pausedItems.remove(itemId)
                            updateFileProgress(
                                itemId = itemId,
                                transferred = ctx.receivedBytes,
                                total = ctx.totalBytes,
                                status = if (integrityOk) FileTransferStatus.COMPLETED else FileTransferStatus.FAILED,
                                resumedFrom = ctx.resumeOffset,
                                savedPath = if (integrityOk) ctx.finalFile.absolutePath else null
                            )

                            val finalFilePath = ctx.finalFile.absolutePath
                            val finalFileName = ctx.finalFile.name
                            val categoryName = ctx.category.name
                            val totalBytes = ctx.totalBytes
                            scope.launch {
                                if (integrityOk) {
                                    MediaScannerConnection.scanFile(
                                        context,
                                        arrayOf(finalFilePath),
                                        null,
                                        null
                                    )
                                }
                                historyRepository.recordTransfer(
                                    TransferHistoryEntity(
                                        fileName = finalFileName,
                                        filePath = finalFilePath,
                                        fileSizeBytes = totalBytes,
                                        category = categoryName,
                                        direction = "RECEIVED",
                                        speedBytesPerSec = fileSpeed,
                                        peerName = peerName,
                                        status = if (integrityOk) "COMPLETED" else "FAILED"
                                    )
                                )
                            }

                            _sessionState.update { s ->
                                val stillActive = s.files.any {
                                    it.status == FileTransferStatus.QUEUED ||
                                        it.status == FileTransferStatus.TRANSFERRING ||
                                        it.status == FileTransferStatus.PAUSED
                                }
                                if (!stillActive && s.isConnected) {
                                    s.copy(phase = ConnectionPhase.CONNECTED, speedBytesPerSec = 0L, etaSeconds = 0L)
                                } else {
                                    s
                                }
                            }
                        }
                    }

                    MSG_FILE_ACK -> {
                        val itemId = input.readUTF()
                        val ok = input.readByte().toInt() == 1
                        pendingAcks.remove(itemId)?.complete(ok)
                    }

                    MSG_FILE_START_PARALLEL -> {
                        val itemId = input.readUTF()
                        val fileName = sanitizeFileName(input.readUTF())
                        val categoryName = input.readUTF()
                        val totalBytes = input.readLong()
                        val pkgName = input.readUTF().ifBlank { null }
                        val category = runCatching { ItemCategory.valueOf(categoryName) }.getOrDefault(ItemCategory.OTHER)

                        outputDir.mkdirs()
                        val partFile = File(outputDir, "$fileName.fspart")
                        val finalFile = uniqueDestinationFile(outputDir, fileName)
                        if (partFile.exists()) partFile.delete()

                        val raf = RandomAccessFile(partFile, "rw")
                        try {
                            raf.setLength(totalBytes)
                        } catch (_: Exception) {
                        }
                        val pCtx = ParallelIncomingFile(
                            itemId = itemId,
                            fileName = fileName,
                            category = category,
                            totalBytes = totalBytes,
                            packageName = pkgName,
                            partFile = partFile,
                            finalFile = finalFile,
                            raf = raf,
                            channel = raf.channel
                        )
                        pCtx.reporterJob = scope.launch(Dispatchers.IO) {
                            var lastBytes = 0L
                            var lastMs = System.currentTimeMillis()
                            var lastNotifyMs = 0L
                            var smoothed = _sessionState.value.speedBytesPerSec
                            while (isActive && !pCtx.completedDeferred.isCompleted) {
                                delay(200L)
                                val now = System.currentTimeMillis()
                                val curBytes = pCtx.receivedBytes.get()
                                val deltaMs = (now - lastMs).coerceAtLeast(1L)
                                val deltaBytes = (curBytes - lastBytes).coerceAtLeast(0L)
                                val instant = (deltaBytes * 1000L) / deltaMs
                                smoothed = if (smoothed <= 0L) instant else ((instant * 7L) + (smoothed * 3L)) / 10L
                                lastMs = now
                                lastBytes = curBytes
                                val status = if (pausedItems.contains(itemId)) {
                                    FileTransferStatus.PAUSED
                                } else {
                                    FileTransferStatus.TRANSFERRING
                                }
                                updateFileProgress(
                                    itemId = itemId,
                                    transferred = curBytes,
                                    total = totalBytes,
                                    status = status,
                                    speedBps = smoothed
                                )
                                if (now - lastNotifyMs >= NOTIFICATION_UPDATE_INTERVAL_MS) {
                                    lastNotifyMs = now
                                    val pct = if (totalBytes > 0L) ((curBytes * 100L) / totalBytes).toInt() else 100
                                    onProgressNotification("Receiving from $peerName", "$fileName ($pct%)", pct)
                                }
                            }
                        }
                        parallelIncomingFiles[itemId] = pCtx

                        _sessionState.update { state ->
                            state.copy(
                                phase = ConnectionPhase.TRANSFERRING,
                                unreadReceivedCount = state.unreadReceivedCount + 1,
                                parallelStreams = parallelWorkers.size.coerceAtLeast(1),
                                files = state.files + FileTransferProgress(
                                    itemId = itemId,
                                    fileName = fileName,
                                    totalBytes = totalBytes,
                                    transferredBytes = 0L,
                                    status = FileTransferStatus.TRANSFERRING,
                                    direction = TransferDirection.RECEIVED,
                                    category = category,
                                    packageName = pkgName
                                )
                            )
                        }

                        writerMutex.withLock {
                            output.writeByte(MSG_FILE_RESUME_OFFSET)
                            output.writeUTF(itemId)
                            output.writeLong(0L)
                            output.flush()
                        }
                    }

                    MSG_FILE_END_PARALLEL -> {
                        val itemId = input.readUTF()
                        val expectedTotal = input.readLong()
                        val pCtx = parallelIncomingFiles.remove(itemId)
                        if (pCtx != null) {
                            val okWait = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                                pCtx.completedDeferred.await()
                            } ?: false
                            pCtx.closeQuietly()

                            val finalBytes = pCtx.receivedBytes.get()
                            val integrityOk = okWait && !pCtx.hasError.get() && finalBytes == expectedTotal
                            if (integrityOk) {
                                if (pCtx.finalFile.exists()) pCtx.finalFile.delete()
                                pCtx.partFile.renameTo(pCtx.finalFile)
                            } else {
                                try { pCtx.partFile.delete() } catch (_: Exception) {}
                            }

                            writerMutex.withLock {
                                output.writeByte(MSG_FILE_ACK)
                                output.writeUTF(itemId)
                                output.writeByte(if (integrityOk) 1 else 0)
                                output.flush()
                            }

                            val elapsedSec = ((System.currentTimeMillis() - pCtx.startMs).coerceAtLeast(1L)) / 1000.0
                            val fileSpeed = (finalBytes / elapsedSec).toLong().coerceAtLeast(0L)

                            pausedItems.remove(itemId)
                            updateFileProgress(
                                itemId = itemId,
                                transferred = finalBytes,
                                total = pCtx.totalBytes,
                                status = if (integrityOk) FileTransferStatus.COMPLETED else FileTransferStatus.FAILED,
                                savedPath = if (integrityOk) pCtx.finalFile.absolutePath else null
                            )

                            val finalPath = pCtx.finalFile.absolutePath
                            val finalName = pCtx.finalFile.name
                            val categoryName = pCtx.category.name
                            scope.launch {
                                if (integrityOk) {
                                    MediaScannerConnection.scanFile(context, arrayOf(finalPath), null, null)
                                }
                                historyRepository.recordTransfer(
                                    TransferHistoryEntity(
                                        fileName = finalName,
                                        filePath = finalPath,
                                        fileSizeBytes = pCtx.totalBytes,
                                        category = categoryName,
                                        direction = "RECEIVED",
                                        speedBytesPerSec = fileSpeed,
                                        peerName = peerName,
                                        status = if (integrityOk) "COMPLETED" else "FAILED"
                                    )
                                )
                            }

                            _sessionState.update { s ->
                                val stillActive = s.files.any {
                                    it.status == FileTransferStatus.QUEUED ||
                                        it.status == FileTransferStatus.TRANSFERRING ||
                                        it.status == FileTransferStatus.PAUSED
                                }
                                if (!stillActive && s.isConnected) {
                                    s.copy(phase = ConnectionPhase.CONNECTED, speedBytesPerSec = 0L, etaSeconds = 0L)
                                } else {
                                    s
                                }
                            }
                        }
                    }

                    MSG_PAUSE_TOGGLE -> {
                        val itemId = input.readUTF()
                        val paused = input.readByte().toInt() == 1
                        if (paused) pausedItems.add(itemId) else pausedItems.remove(itemId)
                        _sessionState.update { state ->
                            state.copy(
                                files = state.files.map { f ->
                                    if (f.itemId == itemId &&
                                        (f.status == FileTransferStatus.TRANSFERRING || f.status == FileTransferStatus.PAUSED)
                                    ) {
                                        f.copy(status = if (paused) FileTransferStatus.PAUSED else FileTransferStatus.TRANSFERRING)
                                    } else {
                                        f
                                    }
                                }
                            )
                        }
                    }
                }
            }
        } finally {
            writerJob.cancel()
            incomingContexts.values.forEach {
                try {
                    it.out.flush()
                    it.out.close()
                } catch (_: Exception) {
                }
            }
            parallelIncomingFiles.values.forEach {
                it.markFailed()
                it.closeQuietly()
            }
            parallelIncomingFiles.clear()
            closeParallelWorkers()
            pendingResumeOffsets.values.forEach { it.cancel() }
            pendingResumeOffsets.clear()
            pendingAcks.values.forEach { it.cancel() }
            pendingAcks.clear()
            activeOutput = null
        }

        _sessionState.update {
            it.copy(
                phase = ConnectionPhase.IDLE,
                isConnected = false,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                statusMessage = "Disconnected"
            )
        }
    }

    private suspend fun sendSingleFileFramed(
        item: TransferItem,
        output: DataOutputStream,
        peerName: String,
        sessionStartMs: Long,
        priorSessionBytes: Long,
        onProgressNotification: (title: String, detail: String, progressPct: Int) -> Unit
    ): Long {
        val sourceFile = resolveReadableFile(item)
        val actualSize = sourceFile?.length() ?: item.sizeBytes
        val fileName = item.effectiveTransferName

        // Brief wait right at start of first large file so client's 4 parallel worker sockets finish connecting
        if (sourceFile != null && actualSize >= ParallelStreamTransfer.PARALLEL_MIN_FILE_BYTES && parallelWorkers.size < 2) {
            repeat(6) {
                if (parallelWorkers.size >= 2) return@repeat
                delay(50L)
            }
        }

        // Fast Path: 4x parallel TCP striped FileChannel transfer for direct local files >= 2 MB
        val activeWorkersSnapshot = parallelWorkers.toList()
        if (sourceFile != null &&
            sourceFile.exists() &&
            actualSize >= ParallelStreamTransfer.PARALLEL_MIN_FILE_BYTES &&
            activeWorkersSnapshot.size >= 2
        ) {
            val resumeDeferred = CompletableDeferred<Long>()
            val ackDeferred = CompletableDeferred<Boolean>()
            pendingResumeOffsets[item.id] = resumeDeferred
            pendingAcks[item.id] = ackDeferred

            writerMutex.withLock {
                output.writeByte(MSG_FILE_START_PARALLEL)
                output.writeUTF(item.id)
                output.writeUTF(fileName)
                output.writeUTF(item.category.name)
                output.writeLong(actualSize)
                output.writeUTF(item.packageName.orEmpty())
                output.flush()
            }

            resumeDeferred.await()
            val fileStartMs = System.currentTimeMillis()
            _sessionState.update { it.copy(parallelStreams = activeWorkersSnapshot.size) }

            val (streamOk, sentBytes) = ParallelStreamTransfer.streamFileAcrossWorkers(
                scope = scope,
                workers = activeWorkersSnapshot,
                itemId = item.id,
                sourceFile = sourceFile,
                totalBytes = actualSize,
                isPaused = { pausedItems.contains(item.id) },
                initialSmoothedSpeedBps = _sessionState.value.speedBytesPerSec,
                onProgress = { sent, speedBps, forceNotify ->
                    updateFileProgress(
                        itemId = item.id,
                        transferred = sent,
                        total = actualSize,
                        status = if (pausedItems.contains(item.id)) FileTransferStatus.PAUSED else FileTransferStatus.TRANSFERRING,
                        speedBps = speedBps
                    )
                    if (forceNotify || sent >= actualSize) {
                        val pct = (_sessionState.value.overallProgress * 100).toInt()
                        onProgressNotification("Sending to $peerName", "$fileName ($pct%)", pct)
                    }
                }
            )

            writerMutex.withLock {
                output.writeByte(MSG_FILE_END_PARALLEL)
                output.writeUTF(item.id)
                output.writeLong(actualSize)
                output.flush()
            }

            val ackOk = ackDeferred.await()
            val completed = streamOk && ackOk && sentBytes >= actualSize
            val elapsedSec = ((System.currentTimeMillis() - fileStartMs).coerceAtLeast(1L)) / 1000.0
            val fileSpeed = (sentBytes / elapsedSec).toLong().coerceAtLeast(0L)

            pausedItems.remove(item.id)
            updateFileProgress(
                itemId = item.id,
                transferred = sentBytes,
                total = actualSize,
                status = if (completed) FileTransferStatus.COMPLETED else FileTransferStatus.FAILED
            )

            val recordPath = sourceFile.absolutePath
            val categoryName = item.category.name
            scope.launch {
                historyRepository.recordTransfer(
                    TransferHistoryEntity(
                        fileName = fileName,
                        filePath = recordPath,
                        fileSizeBytes = actualSize,
                        category = categoryName,
                        direction = "SENT",
                        speedBytesPerSec = fileSpeed,
                        peerName = peerName,
                        status = if (completed) "COMPLETED" else "FAILED"
                    )
                )
            }
            return sentBytes
        }

        val resumeDeferred = CompletableDeferred<Long>()
        val ackDeferred = CompletableDeferred<Boolean>()
        pendingResumeOffsets[item.id] = resumeDeferred
        pendingAcks[item.id] = ackDeferred

        writerMutex.withLock {
            output.writeByte(MSG_FILE_START)
            output.writeUTF(item.id)
            output.writeUTF(fileName)
            output.writeUTF(item.category.name)
            output.writeLong(actualSize)
            output.writeUTF(item.packageName.orEmpty())
            output.flush()
        }

        val resumeOffset = resumeDeferred.await().coerceIn(0L, actualSize)
        updateFileProgress(
            itemId = item.id,
            transferred = resumeOffset,
            total = actualSize,
            status = FileTransferStatus.TRANSFERRING,
            resumedFrom = resumeOffset
        )

        val crc = CRC32()
        var fileSent = resumeOffset
        var sentInThisFile = 0L
        val fileStartMs = System.currentTimeMillis()
        var lastReportMs = fileStartMs
        var lastNotificationMs = 0L
        var lastWindowBytes = resumeOffset
        var lastWindowMs = fileStartMs
        var smoothedSpeedBps = _sessionState.value.speedBytesPerSec

        val streamSource: InputStream? = when {
            sourceFile != null && sourceFile.exists() -> {
                FileInputStream(sourceFile).also { fis ->
                    if (resumeOffset > 0L) fis.channel.position(resumeOffset)
                }
            }
            item.uri != null -> {
                context.contentResolver.openInputStream(item.uri)?.also { s ->
                    if (resumeOffset > 0L) skipFully(s, resumeOffset)
                }
            }
            else -> null
        }

        streamSource?.use { rawStream ->
            val bufferedIn = BufferedInputStream(rawStream, STREAM_BUFFER_SIZE)
            val buffer = ByteArray(CHUNK_SIZE)
            while (scope.isActive && fileSent < actualSize) {
                if (pausedItems.contains(item.id)) {
                    writerMutex.withLock { output.flush() }
                    while (pausedItems.contains(item.id) && scope.isActive) {
                        delay(150L)
                    }
                    lastWindowMs = System.currentTimeMillis()
                    lastWindowBytes = fileSent
                }

                // Fill up to CHUNK_SIZE (1 MB) in case ContentResolver returns smaller slices
                val targetBytes = minOf(buffer.size.toLong(), actualSize - fileSent).toInt()
                var filled = 0
                while (filled < targetBytes) {
                    val read = bufferedIn.read(buffer, filled, targetBytes - filled)
                    if (read <= 0) break
                    filled += read
                }
                if (filled <= 0) break

                // Stream continuously through the 1 MB BufferedOutputStream WITHOUT flushing every chunk
                writerMutex.withLock {
                    output.writeByte(MSG_FILE_CHUNK)
                    output.writeUTF(item.id)
                    output.writeInt(filled)
                    output.write(buffer, 0, filled)
                }
                crc.update(buffer, 0, filled)
                fileSent += filled
                sentInThisFile += filled

                val now = System.currentTimeMillis()
                if (now - lastReportMs >= PROGRESS_UPDATE_INTERVAL_MS || fileSent >= actualSize) {
                    val deltaMs = (now - lastWindowMs).coerceAtLeast(1L)
                    val deltaBytes = (fileSent - lastWindowBytes).coerceAtLeast(0L)
                    val instantSpeed = (deltaBytes * 1000L) / deltaMs
                    smoothedSpeedBps = if (smoothedSpeedBps <= 0L) {
                        instantSpeed
                    } else {
                        ((instantSpeed * 7L) + (smoothedSpeedBps * 3L)) / 10L
                    }
                    lastReportMs = now
                    lastWindowMs = now
                    lastWindowBytes = fileSent

                    updateFileProgress(
                        itemId = item.id,
                        transferred = fileSent,
                        total = actualSize,
                        status = FileTransferStatus.TRANSFERRING,
                        resumedFrom = resumeOffset,
                        speedBps = smoothedSpeedBps
                    )
                    if (now - lastNotificationMs >= NOTIFICATION_UPDATE_INTERVAL_MS || fileSent >= actualSize) {
                        lastNotificationMs = now
                        val pct = (_sessionState.value.overallProgress * 100).toInt()
                        onProgressNotification("Sending to $peerName", "$fileName ($pct%)", pct)
                    }
                }
            }
        }

        writerMutex.withLock {
            output.writeByte(MSG_FILE_END)
            output.writeUTF(item.id)
            output.writeLong(crc.value)
            output.flush()
        }

        val ackOk = ackDeferred.await()
        val completed = ackOk && fileSent >= actualSize
        val fileElapsedSec = ((System.currentTimeMillis() - fileStartMs).coerceAtLeast(1L)) / 1000.0
        val fileSpeed = (sentInThisFile / fileElapsedSec).toLong().coerceAtLeast(0L)

        pausedItems.remove(item.id)
        updateFileProgress(
            itemId = item.id,
            transferred = fileSent,
            total = actualSize,
            status = if (completed) FileTransferStatus.COMPLETED else FileTransferStatus.FAILED,
            resumedFrom = resumeOffset
        )

        val recordPath = sourceFile?.absolutePath ?: item.path
        val categoryName = item.category.name
        scope.launch {
            historyRepository.recordTransfer(
                TransferHistoryEntity(
                    fileName = fileName,
                    filePath = recordPath,
                    fileSizeBytes = actualSize,
                    category = categoryName,
                    direction = "SENT",
                    speedBytesPerSec = fileSpeed,
                    peerName = peerName,
                    status = if (completed) "COMPLETED" else "FAILED"
                )
            )
        }
        return sentInThisFile
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }

    fun setMinimized(minimized: Boolean) {
        _sessionState.update { it.copy(isMinimized = minimized) }
    }

    private fun tearDownPreviousSession(): Int {
        val nextGen = sessionGeneration.incrementAndGet()
        val out = activeOutput
        if (out != null) {
            scope.launch {
                try {
                    writerMutex.withLock {
                        out.writeByte(MSG_DISCONNECT)
                        out.flush()
                    }
                } catch (_: Exception) {
                }
            }
        }
        activeJob?.cancel()
        activeJob = null
        outgoingChannel.close()
        pausedItems.clear()
        closeSockets()
        return nextGen
    }

    fun cancelTransfer() {
        tearDownPreviousSession()
        _sessionState.value = TransferSessionState(phase = ConnectionPhase.IDLE)
    }

    private suspend fun resolveReadableFile(item: TransferItem): File? {
        if (item.isSplitApk) {
            return appRepository.prepareApkFileForTransfer(item)
        }
        val direct = File(item.path)
        if (direct.exists() && direct.canRead()) return direct
        return null
    }

    private fun updateFileProgress(
        itemId: String,
        transferred: Long,
        total: Long,
        status: FileTransferStatus,
        resumedFrom: Long = 0L,
        speedBps: Long? = null,
        savedPath: String? = null
    ) {
        _sessionState.update { state ->
            val updatedFiles = state.files.map { f ->
                if (f.itemId == itemId) {
                    f.copy(
                        totalBytes = total,
                        transferredBytes = transferred,
                        status = status,
                        resumedFromBytes = resumedFrom,
                        savedPath = savedPath ?: f.savedPath
                    )
                } else {
                    f
                }
            }
            val effectiveSpeed = speedBps ?: state.speedBytesPerSec
            val remainingBytes = updatedFiles.sumOf { (it.totalBytes - it.transferredBytes).coerceAtLeast(0L) }
            val eta = if (effectiveSpeed > 0L) remainingBytes / effectiveSpeed else 0L
            state.copy(
                files = updatedFiles,
                speedBytesPerSec = effectiveSpeed,
                etaSeconds = eta
            )
        }
    }

    private fun registerParallelWorker(
        conn: ParallelWorkerConnection,
        generation: Int
    ) {
        if (sessionGeneration.get() != generation) {
            conn.closeQuietly()
            return
        }
        parallelWorkers.add(conn)
        _sessionState.update { it.copy(parallelStreams = parallelWorkers.size.coerceAtLeast(1)) }

        val job = scope.launch(Dispatchers.IO) {
            var blockBuffer = ByteArray(ParallelStreamTransfer.PARALLEL_BLOCK_SIZE)
            try {
                while (isActive && sessionGeneration.get() == generation && !conn.socket.isClosed) {
                    val msgType = try {
                        conn.input.readByte().toInt()
                    } catch (_: EOFException) {
                        break
                    }
                    when (msgType) {
                        ParallelStreamTransfer.MSG_PARALLEL_CLOSE -> break
                        ParallelStreamTransfer.MSG_PARALLEL_BLOCK -> {
                            val itemId = conn.input.readUTF()
                            val offset = conn.input.readLong()
                            val len = conn.input.readInt()
                            val expectedCrc = conn.input.readLong()
                            if (len > blockBuffer.size) {
                                blockBuffer = ByteArray(len)
                            }
                            conn.input.readFully(blockBuffer, 0, len)
                            val pCtx = parallelIncomingFiles[itemId]
                            pCtx?.writeVerifiedBlock(offset, blockBuffer, len, expectedCrc)
                        }
                    }
                }
            } catch (_: Exception) {
                // Worker disconnected
            } finally {
                parallelWorkers.remove(conn)
                conn.closeQuietly()
                _sessionState.update { it.copy(parallelStreams = parallelWorkers.size.coerceAtLeast(1)) }
            }
        }
        parallelWorkerJobs.add(job)
    }

    private fun closeParallelWorkers() {
        parallelWorkerJobs.forEach { it.cancel() }
        parallelWorkerJobs.clear()
        parallelWorkers.forEach {
            try {
                it.output.writeByte(ParallelStreamTransfer.MSG_PARALLEL_CLOSE)
                it.output.flush()
            } catch (_: Exception) {
            }
            it.closeQuietly()
        }
        parallelWorkers.clear()
        activeSessionToken = ""
        _sessionState.update { it.copy(parallelStreams = 1) }
    }

    private fun closeSockets() {
        activeOutput = null
        closeParallelWorkers()
        try {
            clientSocket?.close()
        } catch (_: Exception) {
        }
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        clientSocket = null
        serverSocket = null
    }

    private fun sanitizeFileName(raw: String): String {
        return raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[<>:\"|?*]"), "_")
            .ifBlank { "file_${System.currentTimeMillis()}" }
    }

    private fun uniqueDestinationFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_($counter)$ext")
            counter++
        }
        return candidate
    }
}
