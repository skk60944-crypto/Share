package com.example.transfer

import com.example.data.model.ItemCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32

internal data class ParallelWorkerConnection(
    val workerId: Int,
    val socket: Socket,
    val input: DataInputStream,
    val output: DataOutputStream,
    val writeMutex: Mutex = Mutex()
) {
    fun closeQuietly() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * Thread-safe positional incoming file backed by FileChannel.write(ByteBuffer, offset) (pwrite),
 * allowing 4+ parallel TCP worker sockets to stream striped 1 MB blocks directly to disk
 * with zero locking, zero temp chunk files, and zero post-transfer file merging.
 */
internal class ParallelIncomingFile(
    val itemId: String,
    val fileName: String,
    val category: ItemCategory,
    val totalBytes: Long,
    val packageName: String?,
    val partFile: File,
    val finalFile: File,
    val raf: RandomAccessFile,
    val channel: FileChannel,
    val startMs: Long = System.currentTimeMillis()
) {
    val receivedBytes = AtomicLong(0L)
    val hasError = AtomicBoolean(false)
    val completedDeferred = CompletableDeferred<Boolean>()
    var reporterJob: Job? = null

    private val threadLocalCrc = object : ThreadLocal<CRC32>() {
        override fun initialValue(): CRC32 = CRC32()
    }

    fun writeVerifiedBlock(offset: Long, data: ByteArray, length: Int, expectedCrc: Long): Boolean {
        if (hasError.get()) return false
        val crc = threadLocalCrc.get() ?: CRC32()
        crc.reset()
        crc.update(data, 0, length)
        if (crc.value != expectedCrc) {
            markFailed()
            return false
        }

        return try {
            val buf = ByteBuffer.wrap(data, 0, length)
            var pos = offset
            while (buf.hasRemaining()) {
                val written = channel.write(buf, pos)
                if (written <= 0) {
                    markFailed()
                    return false
                }
                pos += written
            }
            val nowTotal = receivedBytes.addAndGet(length.toLong())
            if (nowTotal >= totalBytes && !hasError.get()) {
                completedDeferred.complete(true)
            }
            true
        } catch (_: Exception) {
            markFailed()
            false
        }
    }

    fun markFailed() {
        hasError.set(true)
        completedDeferred.complete(false)
    }

    fun closeQuietly() {
        reporterJob?.cancel()
        reporterJob = null
        try {
            channel.force(false)
        } catch (_: Exception) {
        }
        try {
            channel.close()
        } catch (_: Exception) {
        }
        try {
            raf.close()
        } catch (_: Exception) {
        }
    }
}

internal object ParallelStreamTransfer {
    const val WORKER_MAGIC = "FSHD"
    const val PARALLEL_STREAM_COUNT = 4
    const val PARALLEL_BLOCK_SIZE = 1024 * 1024            // 1 MB striped blocks
    const val PARALLEL_MIN_FILE_BYTES = 2 * 1024 * 1024L   // Use 4x parallel TCP for files >= 2 MB
    const val STREAM_BUFFER_SIZE = 2 * 1024 * 1024         // 2 MB (strictly > 1 MB block to avoid double-copy)
    const val SOCKET_BUFFER_SIZE = 8 * 1024 * 1024         // 8 MB SO_RCVBUF / SO_SNDBUF for TCP window scaling
    const val IPTOS_THROUGHPUT = 0x08

    const val MSG_PARALLEL_BLOCK: Int = 1
    const val MSG_PARALLEL_CLOSE: Int = 9

    fun tuneSocket(socket: Socket) {
        try {
            socket.tcpNoDelay = true
        } catch (_: Exception) {
        }
        try {
            socket.receiveBufferSize = SOCKET_BUFFER_SIZE
        } catch (_: Exception) {
        }
        try {
            socket.sendBufferSize = SOCKET_BUFFER_SIZE
        } catch (_: Exception) {
        }
        try {
            socket.trafficClass = IPTOS_THROUGHPUT
        } catch (_: Exception) {
        }
    }

    private fun readFullyAt(channel: FileChannel, offset: Long, dst: ByteArray, length: Int): Int {
        val buf = ByteBuffer.wrap(dst, 0, length)
        var pos = offset
        var totalRead = 0
        while (totalRead < length) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
            totalRead += n
        }
        return totalRead
    }

    /**
     * Streams a direct local file simultaneously across all active parallel TCP worker sockets
     * using dynamic 1 MB work-stealing blocks and thread-safe FileChannel positional reads (pread).
     */
    suspend fun streamFileAcrossWorkers(
        scope: CoroutineScope,
        workers: List<ParallelWorkerConnection>,
        itemId: String,
        sourceFile: File,
        totalBytes: Long,
        isPaused: () -> Boolean,
        initialSmoothedSpeedBps: Long,
        onProgress: (sentBytes: Long, speedBps: Long, forceNotify: Boolean) -> Unit
    ): Pair<Boolean, Long> {
        val raf = try {
            RandomAccessFile(sourceFile, "r")
        } catch (_: Exception) {
            return false to 0L
        }
        val channel = raf.channel
        val nextOffset = AtomicLong(0L)
        val totalSent = AtomicLong(0L)
        val anyError = AtomicBoolean(false)

        val reporterJob = scope.launch(Dispatchers.IO) {
            var lastBytes = 0L
            var lastMs = System.currentTimeMillis()
            var lastNotifyMs = 0L
            var smoothed = initialSmoothedSpeedBps
            while (isActive) {
                delay(200L)
                val now = System.currentTimeMillis()
                val curBytes = totalSent.get()
                val deltaMs = (now - lastMs).coerceAtLeast(1L)
                val deltaBytes = (curBytes - lastBytes).coerceAtLeast(0L)
                val instant = (deltaBytes * 1000L) / deltaMs
                smoothed = if (smoothed <= 0L) instant else ((instant * 7L) + (smoothed * 3L)) / 10L
                lastMs = now
                lastBytes = curBytes
                val shouldNotify = (now - lastNotifyMs) >= 500L
                if (shouldNotify) lastNotifyMs = now
                onProgress(curBytes, smoothed, shouldNotify)
            }
        }

        try {
            val workerJobs = workers.map { worker ->
                scope.launch(Dispatchers.IO) {
                    val buffer = ByteArray(PARALLEL_BLOCK_SIZE)
                    val crc = CRC32()
                    try {
                        while (isActive && !anyError.get()) {
                            if (isPaused()) {
                                worker.writeMutex.lock()
                                try {
                                    worker.output.flush()
                                } finally {
                                    worker.writeMutex.unlock()
                                }
                                while (isPaused() && isActive && !anyError.get()) {
                                    delay(100L)
                                }
                            }
                            val offset = nextOffset.getAndAdd(PARALLEL_BLOCK_SIZE.toLong())
                            if (offset >= totalBytes) break
                            val targetLen = minOf(PARALLEL_BLOCK_SIZE.toLong(), totalBytes - offset).toInt()
                            val read = readFullyAt(channel, offset, buffer, targetLen)
                            if (read <= 0) break

                            crc.reset()
                            crc.update(buffer, 0, read)
                            val blockCrc = crc.value

                            worker.writeMutex.lock()
                            try {
                                worker.output.writeByte(MSG_PARALLEL_BLOCK)
                                worker.output.writeUTF(itemId)
                                worker.output.writeLong(offset)
                                worker.output.writeInt(read)
                                worker.output.writeLong(blockCrc)
                                worker.output.write(buffer, 0, read)
                            } finally {
                                worker.writeMutex.unlock()
                            }
                            totalSent.addAndGet(read.toLong())
                        }
                        worker.writeMutex.lock()
                        try {
                            worker.output.flush()
                        } finally {
                            worker.writeMutex.unlock()
                        }
                    } catch (_: Exception) {
                        anyError.set(true)
                    }
                }
            }
            workerJobs.joinAll()
        } finally {
            reporterJob.cancel()
            try {
                channel.close()
            } catch (_: Exception) {
            }
            try {
                raf.close()
            } catch (_: Exception) {
            }
        }

        val sent = totalSent.get()
        return (!anyError.get() && sent >= totalBytes) to sent
    }
}
