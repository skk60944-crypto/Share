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
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32

class SocketTransferEngine(
    private val context: Context,
    private val appRepository: AppRepository,
    private val historyRepository: HistoryRepository
) {
    companion object {
        const val DEFAULT_PORT = 8988
        private const val PROTOCOL_MAGIC = "FSH2"
        private const val CHUNK_SIZE = 128 * 1024

        private const val MSG_FILE_START: Int = 1
        private const val MSG_FILE_RESUME_OFFSET: Int = 2
        private const val MSG_FILE_CHUNK: Int = 3
        private const val MSG_FILE_END: Int = 4
        private const val MSG_FILE_ACK: Int = 5
        private const val MSG_PAUSE_TOGGLE: Int = 6
        private const val MSG_DISCONNECT: Int = 9
    }

    private data class IncomingFileContext(
        val itemId: String,
        val fileName: String,
        val category: ItemCategory,
        val totalBytes: Long,
        val packageName: String?,
        val partFile: File,
        val finalFile: File,
        val raf: RandomAccessFile,
        val crc: CRC32,
        var receivedBytes: Long,
        val resumeOffset: Long,
        val startMs: Long,
        var lastReportMs: Long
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
                    bind(InetSocketAddress(port))
                    soTimeout = 0
                }
                localServerSocket = ss
                if (sessionGeneration.get() != generation) {
                    try { ss.close() } catch (_: Exception) {}
                    return@launch
                }
                serverSocket = ss
                val socket = ss.accept()
                localClientSocket = socket
                if (sessionGeneration.get() != generation) {
                    try { socket.close() } catch (_: Exception) {}
                    return@launch
                }
                clientSocket = socket
                runFullDuplexSession(
                    socket = socket,
                    localDeviceName = deviceName,
                    isHost = true,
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
    fun publishSenderQrPayload(qrPayload: QrConnectionPayload) {
        _sessionState.update { state ->
            if (state.phase == ConnectionPhase.IDLE) return@update state
            val nextPhase = if (state.isConnected) state.phase else ConnectionPhase.WAITING_FOR_RECEIVER
            state.copy(
                phase = nextPhase,
                qrPayload = qrPayload,
                statusMessage = "Waiting for Receiver ${qrPayload.ssid}"
            )
        }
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
                socket.receiveBufferSize = 256 * 1024
                socket.sendBufferSize = 256 * 1024
                socket.connect(InetSocketAddress(payload.hostIp, payload.port), 15_000)

                runFullDuplexSession(
                    socket = socket,
                    localDeviceName = deviceName,
                    isHost = false,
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
        outputDir: File,
        onProgressNotification: (title: String, detail: String, progressPct: Int) -> Unit
    ) {
        socket.tcpNoDelay = true
        socket.receiveBufferSize = 256 * 1024
        socket.sendBufferSize = 256 * 1024

        val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 256 * 1024))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 256 * 1024))
        activeOutput = output

        val peerName = if (isHost) {
            output.writeUTF(PROTOCOL_MAGIC)
            output.writeUTF(localDeviceName)
            output.flush()
            val peerMagic = input.readUTF()
            if (peerMagic != PROTOCOL_MAGIC) throw IllegalStateException("Incompatible peer protocol")
            input.readUTF()
        } else {
            val senderMagic = input.readUTF()
            if (senderMagic != PROTOCOL_MAGIC) throw IllegalStateException("Invalid FlashShare host")
            val hostName = input.readUTF()
            output.writeUTF(PROTOCOL_MAGIC)
            output.writeUTF(localDeviceName)
            output.flush()
            hostName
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
                statusMessage = "Connected to $peerName"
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

        // Reader loop on current coroutine
        val incomingContexts = HashMap<String, IncomingFileContext>()
        var sessionBytesReceived = 0L
        var sessionReceiveStartMs = System.currentTimeMillis()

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

                        if (sessionBytesReceived == 0L) sessionReceiveStartMs = System.currentTimeMillis()
                        val raf = RandomAccessFile(partFile, "rw")
                        raf.seek(resumeOffset)

                        val ctx = IncomingFileContext(
                            itemId = itemId,
                            fileName = fileName,
                            category = category,
                            totalBytes = totalBytes,
                            packageName = pkgName,
                            partFile = partFile,
                            finalFile = finalFile,
                            raf = raf,
                            crc = CRC32(),
                            receivedBytes = resumeOffset,
                            resumeOffset = resumeOffset,
                            startMs = System.currentTimeMillis(),
                            lastReportMs = System.currentTimeMillis()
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
                        val buf = ByteArray(len)
                        input.readFully(buf)

                        val ctx = incomingContexts[itemId]
                        if (ctx != null) {
                            ctx.raf.write(buf, 0, len)
                            ctx.crc.update(buf, 0, len)
                            ctx.receivedBytes += len
                            sessionBytesReceived += len

                            val now = System.currentTimeMillis()
                            if (now - ctx.lastReportMs >= 180L || ctx.receivedBytes >= ctx.totalBytes) {
                                ctx.lastReportMs = now
                                val elapsedSec = ((now - sessionReceiveStartMs).coerceAtLeast(1L)) / 1000.0
                                val speed = (sessionBytesReceived / elapsedSec).toLong()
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
                                val pct = if (ctx.totalBytes > 0L) {
                                    ((ctx.receivedBytes * 100L) / ctx.totalBytes).toInt()
                                } else 100
                                onProgressNotification("Receiving from $peerName", "${ctx.fileName} ($pct%)", pct)
                            }
                        }
                    }

                    MSG_FILE_END -> {
                        val itemId = input.readUTF()
                        val senderCrc = input.readLong()
                        val ctx = incomingContexts.remove(itemId)
                        if (ctx != null) {
                            try {
                                ctx.raf.close()
                            } catch (_: Exception) {
                            }
                            val integrityOk = (senderCrc == ctx.crc.value) && ctx.receivedBytes == ctx.totalBytes
                            if (integrityOk) {
                                if (ctx.finalFile.exists()) ctx.finalFile.delete()
                                ctx.partFile.renameTo(ctx.finalFile)
                                MediaScannerConnection.scanFile(
                                    context,
                                    arrayOf(ctx.finalFile.absolutePath),
                                    null,
                                    null
                                )
                            }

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

                            historyRepository.recordTransfer(
                                TransferHistoryEntity(
                                    fileName = ctx.finalFile.name,
                                    filePath = ctx.finalFile.absolutePath,
                                    fileSizeBytes = ctx.totalBytes,
                                    category = ctx.category.name,
                                    direction = "RECEIVED",
                                    speedBytesPerSec = fileSpeed,
                                    peerName = peerName,
                                    status = if (integrityOk) "COMPLETED" else "FAILED"
                                )
                            )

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
                    it.raf.close()
                } catch (_: Exception) {
                }
            }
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

        if (sourceFile != null && sourceFile.exists()) {
            RandomAccessFile(sourceFile, "r").use { raf ->
                raf.seek(resumeOffset)
                val buffer = ByteArray(CHUNK_SIZE)
                while (scope.isActive && fileSent < actualSize) {
                    while (pausedItems.contains(item.id) && scope.isActive) {
                        delay(150L)
                    }
                    val toRead = minOf(buffer.size.toLong(), actualSize - fileSent).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read <= 0) break

                    writerMutex.withLock {
                        output.writeByte(MSG_FILE_CHUNK)
                        output.writeUTF(item.id)
                        output.writeInt(read)
                        output.write(buffer, 0, read)
                        output.flush()
                    }
                    crc.update(buffer, 0, read)
                    fileSent += read
                    sentInThisFile += read

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 180L || fileSent >= actualSize) {
                        lastReportMs = now
                        val elapsedSec = ((now - sessionStartMs).coerceAtLeast(1L)) / 1000.0
                        val speed = ((priorSessionBytes + sentInThisFile) / elapsedSec).toLong()
                        updateFileProgress(
                            itemId = item.id,
                            transferred = fileSent,
                            total = actualSize,
                            status = FileTransferStatus.TRANSFERRING,
                            resumedFrom = resumeOffset,
                            speedBps = speed
                        )
                        val pct = (_sessionState.value.overallProgress * 100).toInt()
                        onProgressNotification("Sending to $peerName", "$fileName ($pct%)", pct)
                    }
                }
            }
        } else if (item.uri != null) {
            context.contentResolver.openInputStream(item.uri)?.use { stream ->
                if (resumeOffset > 0L) stream.skip(resumeOffset)
                val buffer = ByteArray(CHUNK_SIZE)
                while (scope.isActive && fileSent < actualSize) {
                    while (pausedItems.contains(item.id) && scope.isActive) {
                        delay(150L)
                    }
                    val toRead = minOf(buffer.size.toLong(), actualSize - fileSent).toInt()
                    val read = stream.read(buffer, 0, toRead)
                    if (read <= 0) break

                    writerMutex.withLock {
                        output.writeByte(MSG_FILE_CHUNK)
                        output.writeUTF(item.id)
                        output.writeInt(read)
                        output.write(buffer, 0, read)
                        output.flush()
                    }
                    crc.update(buffer, 0, read)
                    fileSent += read
                    sentInThisFile += read

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 180L || fileSent >= actualSize) {
                        lastReportMs = now
                        val elapsedSec = ((now - sessionStartMs).coerceAtLeast(1L)) / 1000.0
                        val speed = ((priorSessionBytes + sentInThisFile) / elapsedSec).toLong()
                        updateFileProgress(
                            itemId = item.id,
                            transferred = fileSent,
                            total = actualSize,
                            status = FileTransferStatus.TRANSFERRING,
                            resumedFrom = resumeOffset,
                            speedBps = speed
                        )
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

        historyRepository.recordTransfer(
            TransferHistoryEntity(
                fileName = fileName,
                filePath = sourceFile?.absolutePath ?: item.path,
                fileSizeBytes = actualSize,
                category = item.category.name,
                direction = "SENT",
                speedBytesPerSec = fileSpeed,
                peerName = peerName,
                status = if (completed) "COMPLETED" else "FAILED"
            )
        )
        return sentInThisFile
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

    private fun closeSockets() {
        activeOutput = null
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
