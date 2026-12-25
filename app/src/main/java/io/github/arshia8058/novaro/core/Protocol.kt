package io.github.arshia8058.novaro.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Novaro wire protocol v1. See docs/ARCHITECTURE.md for the full spec.
 *
 * Handshake (plaintext, length-prefixed):
 *   server -> client: magic, server EC public key, salt, server DeviceInfo
 *   client -> server: magic, client EC public key, client DeviceInfo,
 *                     HMAC(pairing code, "client" || serverPub || clientPub || salt)
 *   server -> client: 1 status byte + HMAC(pairing code, "server" || ...)
 * Both sides then derive the AES-256-GCM session key via ECDH + HKDF.
 *
 * After the handshake every message is one encrypted frame:
 *   4-byte big-endian ciphertext length || AES-GCM ciphertext
 * Plaintext: 1 type byte || payload (DataOutput encoding).
 *
 * The first connection is the control connection (manifest, decisions,
 * results for already-complete files, pause/resume/cancel, summary).
 * File data flows over up to N parallel worker connections, each doing its
 * own authenticated handshake with the same pairing code.
 */
object Protocol {
    const val MAGIC = "NOVARO/1"
    const val CHUNK_SIZE = 64 * 1024
    const val MAX_FRAME_BYTES = 1024 * 1024
    const val MAX_FILES = 10_000
    const val MAX_FILE_SIZE = 512L * 1024 * 1024 * 1024 // sanity cap, 512 GiB

    const val MSG_MANIFEST = 1
    const val MSG_DECISIONS = 2
    const val MSG_FILE_HELLO = 3
    const val MSG_DATA = 4
    const val MSG_FILE_END = 5
    const val MSG_FILE_RESULT = 6
    const val MSG_CONTROL = 7
    const val MSG_SUMMARY = 8
    const val MSG_ERROR = 9

    const val CONTROL_PAUSE = 1
    const val CONTROL_RESUME = 2
    const val CONTROL_CANCEL = 3
    const val CONTROL_END = 4
}

// ---------------------------------------------------------------------------
// Low-level encoding helpers
// ---------------------------------------------------------------------------

internal class MessageWriter(private val type: Int) {
    private val bytes = ByteArrayOutputStream()
    val out = DataOutputStream(bytes)
    init { out.writeByte(type) }
    fun build(): ByteArray { out.flush(); return bytes.toByteArray() }
}

internal fun writeDeviceInfo(out: DataOutputStream, info: DeviceInfo) {
    out.writeUTF(info.name.take(80))
    out.writeInt(info.sdk)
    out.writeUTF(info.abis.joinToString(",").take(200))
    out.writeUTF(info.appVersion.take(40))
}

internal fun readDeviceInfo(input: DataInputStream): DeviceInfo {
    val name = input.readUTF()
    val sdk = input.readInt()
    val abis = input.readUTF().split(",").filter { it.isNotBlank() }
    val version = input.readUTF()
    return DeviceInfo(name, sdk, abis, version)
}

internal fun writeBytes(out: DataOutputStream, data: ByteArray) {
    out.writeInt(data.size)
    out.write(data)
}

internal fun readBytes(input: DataInputStream, max: Int): ByteArray {
    val size = input.readInt()
    if (size < 0 || size > max) throw TransferException("Invalid length prefix: $size")
    val data = ByteArray(size)
    input.readFully(data)
    return data
}

internal fun writeManifestFile(out: DataOutputStream, file: ManifestFile) {
    out.writeInt(file.id)
    out.writeUTF(file.name)
    out.writeUTF(file.relativePath)
    out.writeLong(file.size)
    out.writeUTF(file.mimeType)
    out.writeUTF(file.sha256)
    out.writeByte(file.kind.ordinal)
    val meta = file.appMeta
    out.writeBoolean(meta != null)
    if (meta != null) {
        out.writeUTF(meta.packageName)
        out.writeUTF(meta.versionName)
        out.writeLong(meta.versionCode)
        out.writeInt(meta.minSdk)
        out.writeInt(meta.targetSdk)
        out.writeUTF(meta.abis.joinToString(","))
        out.writeUTF(meta.splitNames.joinToString(","))
    }
}

internal fun readManifestFile(input: DataInputStream): ManifestFile {
    val id = input.readInt()
    val name = PathSanitizer.sanitizeFileName(input.readUTF())
    val relativePath = PathSanitizer.sanitizeRelativeDir(input.readUTF())
    val size = input.readLong()
    if (size < 0 || size > Protocol.MAX_FILE_SIZE) throw TransferException("Invalid file size: $size")
    val mime = input.readUTF().take(120)
    val sha = input.readUTF().lowercase()
    if (!sha.matches(Regex("[0-9a-f]{64}"))) throw TransferException("Invalid SHA-256 in manifest")
    val kindOrdinal = input.readByte().toInt()
    val kind = FileKind.values().getOrElse(kindOrdinal) { FileKind.FILE }
    val meta = if (input.readBoolean()) {
        AppMeta(
            packageName = input.readUTF().take(200),
            versionName = input.readUTF().take(80),
            versionCode = input.readLong(),
            minSdk = input.readInt(),
            targetSdk = input.readInt(),
            abis = input.readUTF().split(",").filter { it.isNotBlank() },
            splitNames = input.readUTF().split(",").filter { it.isNotBlank() },
        )
    } else null
    return ManifestFile(id, name, relativePath, size, mime, sha, kind, meta)
}

// ---------------------------------------------------------------------------
// Secure channel + handshake
// ---------------------------------------------------------------------------

/** One encrypted connection. Sends and receives whole protocol messages. */
class SecureChannel(private val connection: Connection, sessionKey: ByteArray, isClient: Boolean) {
    private val cipher = FrameCipher(sessionKey, sendDirection = if (isClient) 0 else 1)
    private val input = DataInputStream(connection.input.buffered(64 * 1024))
    private val output = DataOutputStream(connection.output.buffered(64 * 1024))
    private val sendLock = Any()

    fun send(type: Int, write: (DataOutputStream) -> Unit = {}) {
        val writer = MessageWriter(type)
        write(writer.out)
        sendRaw(writer.build())
    }

    fun sendRaw(plaintext: ByteArray) {
        val ciphertext = cipher.encrypt(plaintext)
        synchronized(sendLock) {
            output.writeInt(ciphertext.size)
            output.write(ciphertext)
            output.flush()
        }
    }

    /** Returns (type, payload reader). Throws on EOF, tampering or oversize frames. */
    fun receive(): Pair<Int, DataInputStream> {
        val length = input.readInt()
        if (length <= 0 || length > Protocol.MAX_FRAME_BYTES) {
            throw TransferException("Invalid frame length: $length")
        }
        val ciphertext = ByteArray(length)
        input.readFully(ciphertext)
        val plaintext = try {
            cipher.decrypt(ciphertext)
        } catch (e: Exception) {
            throw TransferException("Frame decryption failed (tampered or wrong key)", e)
        }
        if (plaintext.isEmpty()) throw TransferException("Empty frame")
        val type = plaintext[0].toInt()
        val payload = DataInputStream(ByteArrayInputStream(plaintext, 1, plaintext.size - 1))
        return type to payload
    }

    fun close() {
        runCatching { connection.close() }
    }
}

data class HandshakeResult(val channel: SecureChannel, val peer: DeviceInfo)

object Handshake {
    private const val HANDSHAKE_TIMEOUT_MS = 20_000

    /** Client side. [code] is the pairing code from QR or manual entry. */
    fun asClient(connection: Connection, code: String, local: DeviceInfo): HandshakeResult {
        connection.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
        val input = DataInputStream(connection.input)
        val output = DataOutputStream(connection.output)

        val magic = input.readUTF()
        if (magic != Protocol.MAGIC) throw TransferException("Peer is not a Novaro device")
        val serverPublic = readBytes(input, 4096)
        val salt = readBytes(input, 64)
        val peer = readDeviceInfo(input)

        val keyPair = Crypto.generateKeyPair()
        val clientPublic = keyPair.public.encoded
        output.writeUTF(Protocol.MAGIC)
        writeBytes(output, clientPublic)
        writeDeviceInfo(output, local)
        writeBytes(output, Crypto.handshakeMac(code, "client", serverPublic, clientPublic, salt))
        output.flush()

        val status = input.readByte().toInt()
        if (status != 1) throw TransferException("Pairing code rejected by receiver")
        val serverMac = readBytes(input, 64)
        val expected = Crypto.handshakeMac(code, "server", serverPublic, clientPublic, salt)
        if (!Crypto.macEquals(serverMac, expected)) {
            throw TransferException("Receiver authentication failed (possible man-in-the-middle)")
        }
        val secret = Crypto.sharedSecret(keyPair, Crypto.decodePublicKey(serverPublic))
        val sessionKey = Crypto.sessionKey(secret, salt)
        connection.setReadTimeout(0)
        return HandshakeResult(SecureChannel(connection, sessionKey, isClient = true), peer)
    }

    /** Server side. Rejects clients that do not prove knowledge of [code]. */
    fun asServer(connection: Connection, code: String, local: DeviceInfo): HandshakeResult {
        connection.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
        val input = DataInputStream(connection.input)
        val output = DataOutputStream(connection.output)

        val keyPair = Crypto.generateKeyPair()
        val serverPublic = keyPair.public.encoded
        val salt = Crypto.randomBytes(16)
        output.writeUTF(Protocol.MAGIC)
        writeBytes(output, serverPublic)
        writeBytes(output, salt)
        writeDeviceInfo(output, local)
        output.flush()

        val magic = input.readUTF()
        if (magic != Protocol.MAGIC) throw TransferException("Peer is not a Novaro device")
        val clientPublic = readBytes(input, 4096)
        val peer = readDeviceInfo(input)
        val clientMac = readBytes(input, 64)
        val expected = Crypto.handshakeMac(code, "client", serverPublic, clientPublic, salt)
        if (!Crypto.macEquals(clientMac, expected)) {
            runCatching {
                output.writeByte(0)
                output.flush()
            }
            throw TransferException("Wrong pairing code")
        }
        output.writeByte(1)
        writeBytes(output, Crypto.handshakeMac(code, "server", serverPublic, clientPublic, salt))
        output.flush()

        val secret = Crypto.sharedSecret(keyPair, Crypto.decodePublicKey(clientPublic))
        val sessionKey = Crypto.sessionKey(secret, salt)
        connection.setReadTimeout(0)
        return HandshakeResult(SecureChannel(connection, sessionKey, isClient = false), peer)
    }
}

// ---------------------------------------------------------------------------
// Progress accounting shared by both engines
// ---------------------------------------------------------------------------

internal class ProgressTracker(
    private val totalBytes: Long,
    private val callback: TransferCallback,
) {
    private val perFile = ConcurrentHashMap<Int, Long>()
    private val completed = AtomicLong(0)
    private var lastEmitAt = 0L
    private var lastEmitBytes = 0L
    private var speed = 0.0

    fun setFileCompleted(fileId: Int, bytes: Long) {
        val previous = perFile.put(fileId, bytes) ?: 0L
        if (bytes > previous) completed.addAndGet(bytes - previous)
        maybeEmit()
    }

    fun addFileBytes(fileId: Int, delta: Long) {
        val updated = perFile.merge(fileId, delta) { a, b -> a + b } ?: delta
        completed.addAndGet(delta)
        maybeEmit()
        @Suppress("UNUSED_EXPRESSION") updated
    }

    @Synchronized
    private fun maybeEmit(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastEmitAt < 200) return
        if (lastEmitAt > 0 && now > lastEmitAt) {
            val instant = (completed.get() - lastEmitBytes) * 1000.0 / (now - lastEmitAt)
            speed = if (speed == 0.0) instant else speed * 0.7 + instant * 0.3
        }
        lastEmitAt = now
        lastEmitBytes = completed.get()
        callback.onProgress(
            TransferProgress(
                completedBytes = completed.get().coerceAtMost(totalBytes),
                totalBytes = totalBytes,
                speedBytesPerSecond = speed.toLong(),
                perFileCompleted = HashMap(perFile),
            )
        )
    }

    fun emitFinal() = maybeEmit(force = true)
}

// ---------------------------------------------------------------------------
// Sender
// ---------------------------------------------------------------------------

class SenderEngine(
    private val connect: () -> Connection,
    private val pairingCode: String,
    private val localDevice: DeviceInfo,
    private val parallelStreams: Int = 3,
    private val control: TransferControl = TransferControl(),
    private val callback: TransferCallback = object : TransferCallback {},
) {
    private val activeConnections = ConcurrentHashMap.newKeySet<Connection>()

    private fun openConnection(): Connection {
        val connection = connect()
        activeConnections.add(connection)
        control.onCancel { runCatching { connection.close() } }
        return connection
    }

    /**
     * Sends [files]. Blocking; call from a background thread.
     * Hashing happens first (streaming), then the manifest, then data.
     */
    fun send(files: List<OutgoingFile>): SessionResult {
        if (files.isEmpty()) return SessionResult(null, emptyList(), cancelled = false)
        if (files.size > Protocol.MAX_FILES) {
            return SessionResult(null, emptyList(), false, "Too many files (max ${Protocol.MAX_FILES})")
        }
        var peer: DeviceInfo? = null
        try {
            callback.onPhase("hashing")
            val manifest = files.mapIndexed { index, file ->
                control.checkCancelled()
                var countedSize = 0L
                val sha = file.openStream().use { stream ->
                    Hashing.sha256Hex(stream) { total -> countedSize = total }
                }
                ManifestFile(
                    id = index,
                    name = PathSanitizer.sanitizeFileName(file.name),
                    relativePath = PathSanitizer.sanitizeRelativeDir(file.relativePath),
                    // Trust the counted bytes, not the declared size: some
                    // content providers report inaccurate sizes.
                    size = countedSize,
                    mimeType = file.mimeType,
                    sha256 = sha,
                    kind = file.kind,
                    appMeta = file.appMeta,
                )
            }
            val byId = manifest.associateBy { it.id }
            val outgoingById = files.mapIndexed { index, f -> index to f }.toMap()
            val sessionId = UUID.randomUUID().toString()

            callback.onPhase("connecting")
            val controlConnection = openConnection()
            val handshake = Handshake.asClient(controlConnection, pairingCode, localDevice)
            peer = handshake.peer
            val channel = handshake.channel

            channel.send(Protocol.MSG_MANIFEST) { out ->
                out.writeUTF(sessionId)
                out.writeInt(manifest.size)
                manifest.forEach { writeManifestFile(out, it) }
            }
            callback.onPhase("waiting-accept")

            val (decisionType, decisionPayload) = channel.receive()
            if (decisionType == Protocol.MSG_ERROR) {
                val message = runCatching { decisionPayload.readUTF() }.getOrDefault("Rejected by receiver")
                return SessionResult(peer, emptyList(), cancelled = false, error = message)
            }
            if (decisionType != Protocol.MSG_DECISIONS) {
                throw TransferException("Unexpected reply from receiver (type $decisionType)")
            }
            val decisions = mutableMapOf<Int, Pair<Boolean, Long>>()
            val decisionCount = decisionPayload.readInt()
            repeat(decisionCount) {
                val id = decisionPayload.readInt()
                val accepted = decisionPayload.readBoolean()
                val offset = decisionPayload.readLong()
                decisions[id] = accepted to offset
            }

            val totalBytes = manifest.filter { decisions[it.id]?.first == true }.sumOf { it.size }
            val tracker = ProgressTracker(totalBytes, callback)
            val results = ConcurrentHashMap<Int, FileResult>()
            val acceptedIds = manifest.filter { decisions[it.id]?.first == true }.map { it.id }
            val skippedIds = manifest.filter { decisions[it.id]?.first != true }.map { it.id }
            skippedIds.forEach { id ->
                val result = FileResult(id, ok = false, message = "Skipped by receiver")
                results[id] = result
                callback.onFileResult(byId.getValue(id), result)
            }
            val pendingLatch = CountDownLatch(acceptedIds.size)

            // Control reader: results for already-complete files, pause/resume/cancel, summary.
            val summaryLatch = CountDownLatch(1)
            val controlThread = Thread {
                try {
                    while (true) {
                        val (type, payload) = channel.receive()
                        when (type) {
                            Protocol.MSG_FILE_RESULT -> {
                                val id = payload.readInt()
                                val ok = payload.readBoolean()
                                val message = payload.readUTF()
                                if (results.putIfAbsent(id, FileResult(id, ok, message)) == null) {
                                    byId[id]?.let {
                                        tracker.setFileCompleted(id, if (ok) it.size else 0)
                                        callback.onFileResult(it, FileResult(id, ok, message))
                                    }
                                    pendingLatch.countDown()
                                }
                            }
                            Protocol.MSG_CONTROL -> {
                                when (payload.readByte().toInt()) {
                                    Protocol.CONTROL_PAUSE -> control.pause()
                                    Protocol.CONTROL_RESUME -> control.resume()
                                    Protocol.CONTROL_CANCEL -> control.cancel()
                                }
                            }
                            Protocol.MSG_SUMMARY -> {
                                summaryLatch.countDown()
                                break
                            }
                            Protocol.MSG_ERROR -> {
                                summaryLatch.countDown()
                                break
                            }
                        }
                    }
                } catch (_: Exception) {
                    summaryLatch.countDown()
                }
            }.apply { isDaemon = true; name = "novaro-sender-control"; start() }

            callback.onPhase("transferring")
            val toSend = acceptedIds.filter { id ->
                val offset = decisions[id]?.second ?: 0L
                tracker.setFileCompleted(id, offset.coerceAtMost(byId.getValue(id).size))
                offset < byId.getValue(id).size
            }

            val pool = Executors.newFixedThreadPool(parallelStreams.coerceIn(1, 8))
            try {
                val futures = toSend.map { id ->
                    pool.submit {
                        val file = byId.getValue(id)
                        val offset = decisions[id]?.second ?: 0L
                        val result = try {
                            sendOneFile(sessionId, file, outgoingById.getValue(id), offset, tracker)
                        } catch (e: TransferCancelledException) {
                            FileResult(id, false, "Cancelled")
                        } catch (e: Exception) {
                            FileResult(id, false, e.message ?: "Transfer error")
                        }
                        if (results.putIfAbsent(id, result) == null) {
                            callback.onFileResult(file, result)
                            pendingLatch.countDown()
                        }
                    }
                }
                futures.forEach { runCatching { it.get() } }
            } finally {
                pool.shutdownNow()
            }

            // Wait for pre-completed file results arriving on the control channel.
            pendingLatch.await(120, TimeUnit.SECONDS)
            runCatching {
                channel.send(Protocol.MSG_CONTROL) { it.writeByte(Protocol.CONTROL_END) }
            }
            summaryLatch.await(15, TimeUnit.SECONDS)
            tracker.emitFinal()
            runCatching { channel.close() }
            controlThread.interrupt()

            val ordered = manifest.map { file ->
                results[file.id] ?: FileResult(file.id, false, "No result from receiver")
            }
            return SessionResult(peer, ordered, cancelled = control.cancelled)
        } catch (e: TransferCancelledException) {
            return SessionResult(peer, emptyList(), cancelled = true)
        } catch (e: Exception) {
            if (control.cancelled) return SessionResult(peer, emptyList(), cancelled = true)
            return SessionResult(peer, emptyList(), cancelled = false, error = e.message ?: e.javaClass.simpleName)
        } finally {
            activeConnections.forEach { runCatching { it.close() } }
        }
    }

    private fun sendOneFile(
        sessionId: String,
        file: ManifestFile,
        outgoing: OutgoingFile,
        offset: Long,
        tracker: ProgressTracker,
    ): FileResult {
        val connection = openConnection()
        try {
            val handshake = Handshake.asClient(connection, pairingCode, localDevice)
            val channel = handshake.channel
            channel.send(Protocol.MSG_FILE_HELLO) { out ->
                out.writeUTF(sessionId)
                out.writeInt(file.id)
                out.writeLong(offset)
            }
            outgoing.openStream().use { stream ->
                skipFully(stream, offset)
                val buffer = ByteArray(Protocol.CHUNK_SIZE)
                var position = offset
                while (position < file.size) {
                    control.awaitIfPaused()
                    val wanted = minOf(buffer.size.toLong(), file.size - position).toInt()
                    val read = readFully(stream, buffer, wanted)
                    if (read <= 0) throw TransferException("Source file ended early: ${file.name}")
                    val writer = MessageWriter(Protocol.MSG_DATA)
                    writer.out.writeInt(file.id)
                    writer.out.writeLong(position)
                    writer.out.write(buffer, 0, read)
                    channel.sendRaw(writer.build())
                    position += read
                    tracker.addFileBytes(file.id, read.toLong())
                }
            }
            channel.send(Protocol.MSG_FILE_END) { it.writeInt(file.id) }
            connection.setReadTimeout(180_000)
            val (type, payload) = channel.receive()
            if (type != Protocol.MSG_FILE_RESULT) throw TransferException("Unexpected worker reply (type $type)")
            val id = payload.readInt()
            val ok = payload.readBoolean()
            val message = payload.readUTF()
            return FileResult(id, ok, message)
        } finally {
            activeConnections.remove(connection)
            runCatching { connection.close() }
        }
    }

    private fun skipFully(stream: InputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val skipped = stream.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) throw TransferException("Source file shorter than resume offset")
                remaining -= read
            }
        }
    }

    private fun readFully(stream: InputStream, buffer: ByteArray, wanted: Int): Int {
        var total = 0
        while (total < wanted) {
            val read = stream.read(buffer, total, wanted - total)
            if (read < 0) break
            total += read
        }
        return total
    }
}

// ---------------------------------------------------------------------------
// Receiver
// ---------------------------------------------------------------------------

class ReceiverEngine(
    private val server: ServerConnection,
    private val pairingCode: String,
    private val localDevice: DeviceInfo,
    private val sink: IncomingSink,
    private val decider: SessionDecider,
    private val control: TransferControl = TransferControl(),
    private val callback: TransferCallback = object : TransferCallback {},
) {
    constructor(
        serverSocket: ServerSocket,
        pairingCode: String,
        localDevice: DeviceInfo,
        sink: IncomingSink,
        decider: SessionDecider,
        control: TransferControl = TransferControl(),
        callback: TransferCallback = object : TransferCallback {},
    ) : this(
        server = SocketServerConnection(serverSocket),
        pairingCode = pairingCode,
        localDevice = localDevice,
        sink = sink,
        decider = decider,
        control = control,
        callback = callback,
    )

    private val activeConnections = ConcurrentHashMap.newKeySet<Connection>()
    @Volatile private var lastActivityAt = System.currentTimeMillis()

    /**
     * Serves exactly one incoming session, then returns. Blocking.
     * The caller owns [serverSocket] and may call again for the next session.
     */
    fun serveOnce(): SessionResult {
        var peer: DeviceInfo? = null
        try {
            var controlConnection: Connection? = null
            while (controlConnection == null) {
                control.checkCancelled()
                try {
                    controlConnection = server.accept()
                } catch (_: java.net.SocketTimeoutException) {
                    // loop to re-check cancellation
                }
            }
            activeConnections.add(controlConnection)
            control.onCancel { runCatching { controlConnection.close() } }
            val handshake = Handshake.asServer(controlConnection, pairingCode, localDevice)
            peer = handshake.peer
            val channel = handshake.channel

            val (type, payload) = channel.receive()
            if (type != Protocol.MSG_MANIFEST) throw TransferException("Expected manifest, got type $type")
            val sessionId = payload.readUTF()
            val count = payload.readInt()
            if (count < 0 || count > Protocol.MAX_FILES) throw TransferException("Invalid file count: $count")
            val files = (0 until count).map { readManifestFile(payload) }
            val byId = files.associateBy { it.id }
            if (byId.size != files.size) throw TransferException("Duplicate file ids in manifest")

            callback.onPhase("waiting-accept")
            val accepted = decider.decide(SessionRequest(peer, files))
            if (accepted == null) {
                runCatching {
                    channel.send(Protocol.MSG_ERROR) { it.writeUTF("Rejected by receiver") }
                }
                return SessionResult(peer, files.map { FileResult(it.id, false, "Rejected by receiver") }, cancelled = false)
            }

            // Decide resume offsets. A partial larger than the file is discarded.
            // A partial equal to the file size is hash-verified immediately.
            val offsets = mutableMapOf<Int, Long>()
            val results = ConcurrentHashMap<Int, FileResult>()
            val preCompleted = mutableListOf<ManifestFile>()
            for (file in files) {
                if (file.id !in accepted) {
                    offsets[file.id] = 0
                    continue
                }
                var partSize = runCatching { sink.existingPartSize(file) }.getOrDefault(0L)
                if (partSize < 0 || partSize > file.size) {
                    runCatching { sink.discardPart(file) }
                    partSize = 0
                }
                if (partSize == file.size && file.size > 0) {
                    if (verifyPartHash(file)) {
                        preCompleted.add(file)
                        offsets[file.id] = file.size
                    } else {
                        runCatching { sink.discardPart(file) }
                        offsets[file.id] = 0
                    }
                } else if (file.size == 0L) {
                    preCompleted.add(file)
                    offsets[file.id] = 0
                } else {
                    offsets[file.id] = partSize
                }
            }

            channel.send(Protocol.MSG_DECISIONS) { out ->
                out.writeInt(files.size)
                for (file in files) {
                    out.writeInt(file.id)
                    out.writeBoolean(file.id in accepted)
                    out.writeLong(offsets[file.id] ?: 0L)
                }
            }

            val totalBytes = files.filter { it.id in accepted }.sumOf { it.size }
            val tracker = ProgressTracker(totalBytes, callback)
            for (file in files) {
                if (file.id in accepted) tracker.setFileCompleted(file.id, offsets[file.id] ?: 0L)
                else {
                    val result = FileResult(file.id, false, "Skipped by receiver")
                    results[file.id] = result
                    callback.onFileResult(file, result)
                }
            }

            for (file in preCompleted) {
                val result = try {
                    if (file.size == 0L) {
                        // Materialize an empty part so commit has something to move.
                        sink.openPartAppend(file, 0).use { }
                    }
                    val destination = sink.commit(file)
                    FileResult(file.id, true, destination)
                } catch (e: Exception) {
                    FileResult(file.id, false, e.message ?: "Could not save file")
                }
                results[file.id] = result
                tracker.setFileCompleted(file.id, if (result.ok) file.size else 0)
                callback.onFileResult(file, result)
                runCatching {
                    channel.send(Protocol.MSG_FILE_RESULT) { out ->
                        out.writeInt(file.id)
                        out.writeBoolean(result.ok)
                        out.writeUTF(result.message.take(500))
                    }
                }
            }

            val pending = files.filter { it.id in accepted && !results.containsKey(it.id) }
                .map { it.id }.toMutableSet()
            callback.onPhase("transferring")
            lastActivityAt = System.currentTimeMillis()

            // Control reader: pause/resume/cancel/end from the sender.
            val controlClosed = CountDownLatch(1)
            val controlThread = Thread {
                try {
                    while (true) {
                        val (msgType, msgPayload) = channel.receive()
                        if (msgType == Protocol.MSG_CONTROL) {
                            when (msgPayload.readByte().toInt()) {
                                Protocol.CONTROL_PAUSE -> control.pause()
                                Protocol.CONTROL_RESUME -> control.resume()
                                Protocol.CONTROL_CANCEL -> control.cancel()
                                Protocol.CONTROL_END -> break
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Sender went away; workers will fail on their own sockets.
                } finally {
                    controlClosed.countDown()
                }
            }.apply { isDaemon = true; name = "novaro-receiver-control"; start() }

            val workerPool = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "novaro-receiver-worker").apply { isDaemon = true }
            }
            try {
                while (synchronized(pending) { pending.isNotEmpty() }) {
                    control.checkCancelled()
                    if (System.currentTimeMillis() - lastActivityAt > INACTIVITY_TIMEOUT_MS) {
                        throw TransferException("Transfer timed out (no data received)")
                    }
                    val workerConnection = try {
                        server.accept()
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    }
                    activeConnections.add(workerConnection)
                    control.onCancel { runCatching { workerConnection.close() } }
                    workerPool.execute {
                        handleWorker(workerConnection, sessionId, byId, offsets, pending, results, tracker)
                    }
                }
            } finally {
                workerPool.shutdown()
                workerPool.awaitTermination(10, TimeUnit.SECONDS)
            }

            tracker.emitFinal()
            runCatching {
                channel.send(Protocol.MSG_SUMMARY) { out ->
                    out.writeInt(results.values.count { it.ok })
                    out.writeInt(results.values.count { !it.ok })
                }
            }
            // Give the sender a moment to read the summary before closing.
            controlClosed.await(3, TimeUnit.SECONDS)
            runCatching { channel.close() }
            controlThread.interrupt()

            val ordered = files.map { file ->
                results[file.id] ?: FileResult(file.id, false, "Transfer did not complete")
            }
            return SessionResult(peer, ordered, cancelled = control.cancelled)
        } catch (e: TransferCancelledException) {
            return SessionResult(peer, emptyList(), cancelled = true)
        } catch (e: Exception) {
            if (control.cancelled) return SessionResult(peer, emptyList(), cancelled = true)
            return SessionResult(peer, emptyList(), cancelled = false, error = e.message ?: e.javaClass.simpleName)
        } finally {
            activeConnections.forEach { runCatching { it.close() } }
            activeConnections.clear()
        }
    }

    private fun verifyPartHash(file: ManifestFile): Boolean {
        val stream = runCatching { sink.openPartRead(file) }.getOrNull() ?: return false
        return stream.use { Hashing.sha256Hex(it) == file.sha256 }
    }

    private fun handleWorker(
        connection: Connection,
        sessionId: String,
        byId: Map<Int, ManifestFile>,
        offsets: Map<Int, Long>,
        pending: MutableSet<Int>,
        results: ConcurrentHashMap<Int, FileResult>,
        tracker: ProgressTracker,
    ) {
        var file: ManifestFile? = null
        try {
            val handshake = Handshake.asServer(connection, pairingCode, localDevice)
            val channel = handshake.channel
            val (helloType, hello) = channel.receive()
            if (helloType != Protocol.MSG_FILE_HELLO) throw TransferException("Expected file hello")
            val workerSession = hello.readUTF()
            val fileId = hello.readInt()
            val offset = hello.readLong()
            if (workerSession != sessionId) throw TransferException("Worker session mismatch")
            val manifestFile = byId[fileId] ?: throw TransferException("Unknown file id $fileId")
            file = manifestFile
            val expectedOffset = offsets[fileId] ?: 0L
            if (offset != expectedOffset) throw TransferException("Resume offset mismatch")
            val isPending = synchronized(pending) { fileId in pending }
            if (!isPending) throw TransferException("File $fileId is not pending")

            // Hash the existing prefix so the final digest covers the whole file.
            val digest = Hashing.newDigest()
            if (offset > 0) {
                val prefix = sink.openPartRead(manifestFile)
                    ?: throw TransferException("Partial file disappeared")
                prefix.use { stream ->
                    val buffer = ByteArray(128 * 1024)
                    var remaining = offset
                    while (remaining > 0) {
                        val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read < 0) throw TransferException("Partial file shorter than resume offset")
                        digest.update(buffer, 0, read)
                        remaining -= read
                    }
                }
            }

            var position = offset
            sink.openPartAppend(manifestFile, offset).use { output ->
                while (true) {
                    control.awaitIfPaused()
                    val (msgType, payload) = channel.receive()
                    lastActivityAt = System.currentTimeMillis()
                    when (msgType) {
                        Protocol.MSG_DATA -> {
                            val dataFileId = payload.readInt()
                            val dataOffset = payload.readLong()
                            if (dataFileId != fileId) throw TransferException("Data for wrong file")
                            if (dataOffset != position) {
                                throw TransferException("Out-of-order data (expected $position, got $dataOffset)")
                            }
                            val chunk = payload.readRemainingBytes()
                            if (position + chunk.size > manifestFile.size) {
                                throw TransferException("Received more data than announced")
                            }
                            output.write(chunk)
                            digest.update(chunk)
                            position += chunk.size
                            tracker.addFileBytes(fileId, chunk.size.toLong())
                        }
                        Protocol.MSG_FILE_END -> {
                            val endId = payload.readInt()
                            if (endId != fileId) throw TransferException("End for wrong file")
                            break
                        }
                        else -> throw TransferException("Unexpected message type $msgType")
                    }
                }
                output.flush()
            }

            if (position != manifestFile.size) {
                throw TransferException("Incomplete file: $position of ${manifestFile.size} bytes")
            }
            val actualHash = with(Hashing) { digest.digest().toHex() }
            val result = if (actualHash == manifestFile.sha256) {
                try {
                    val destination = sink.commit(manifestFile)
                    FileResult(fileId, true, destination)
                } catch (e: Exception) {
                    FileResult(fileId, false, e.message ?: "Could not save file")
                }
            } else {
                // Keep the .part for inspection/resume; never present corrupt data as success.
                FileResult(fileId, false, "SHA-256 mismatch: file is corrupt and was not saved")
            }
            results[fileId] = result
            synchronized(pending) { pending.remove(fileId) }
            callback.onFileResult(manifestFile, result)
            runCatching {
                channel.send(Protocol.MSG_FILE_RESULT) { out ->
                    out.writeInt(fileId)
                    out.writeBoolean(result.ok)
                    out.writeUTF(result.message.take(500))
                }
            }
        } catch (e: Exception) {
            val manifestFile = file
            if (manifestFile != null) {
                val message = when {
                    control.cancelled -> "Cancelled"
                    e is TransferCancelledException -> "Cancelled"
                    else -> e.message ?: "Receive error"
                }
                if (results.putIfAbsent(manifestFile.id, FileResult(manifestFile.id, false, message)) == null) {
                    callback.onFileResult(manifestFile, FileResult(manifestFile.id, false, message))
                }
                synchronized(pending) { pending.remove(manifestFile.id) }
            }
        } finally {
            activeConnections.remove(connection)
            runCatching { connection.close() }
        }
    }

    companion object {
        private const val INACTIVITY_TIMEOUT_MS = 10 * 60 * 1000L
    }
}

internal fun DataInputStream.readRemainingBytes(): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}


