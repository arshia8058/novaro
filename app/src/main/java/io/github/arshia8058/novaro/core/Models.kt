package io.github.arshia8058.novaro.core

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Kind of payload. APP_BUNDLE is a .apks zip: base APK + splits + manifest.json. */
enum class FileKind { FILE, APP_BUNDLE }

/** Metadata for an app bundle, used for compatibility warnings before install. */
data class AppMeta(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val abis: List<String>,
    val splitNames: List<String>,
)

/** One file as announced in the manifest. [sha256] is lowercase hex of the full content. */
data class ManifestFile(
    val id: Int,
    val name: String,
    val relativePath: String,
    val size: Long,
    val mimeType: String,
    val sha256: String,
    val kind: FileKind,
    val appMeta: AppMeta? = null,
)

/** Device description exchanged during the handshake. */
data class DeviceInfo(
    val name: String,
    val sdk: Int,
    val abis: List<String>,
    val appVersion: String,
)

/**
 * A file the sender wants to send. Content is only ever accessed as a stream;
 * [openStream] may be called twice (hash pass, then data pass, possibly after
 * skipping a resume offset). It must return a fresh stream positioned at 0.
 */
class OutgoingFile(
    val name: String,
    val relativePath: String,
    val size: Long,
    val mimeType: String,
    val kind: FileKind = FileKind.FILE,
    val appMeta: AppMeta? = null,
    val openStream: () -> InputStream,
)

/** An incoming session the receiver must explicitly accept or reject. */
data class SessionRequest(
    val peer: DeviceInfo,
    val files: List<ManifestFile>,
) {
    val totalSize: Long get() = files.sumOf { it.size }
}

data class TransferProgress(
    /** Bytes of file content confirmed complete, including resumed prefixes. */
    val completedBytes: Long,
    val totalBytes: Long,
    /** Smoothed transfer speed in bytes/second (0 before data flows). */
    val speedBytesPerSecond: Long,
    /** Per-file completed bytes, keyed by manifest file id. */
    val perFileCompleted: Map<Int, Long>,
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 1f else (completedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
    val etaSeconds: Long
        get() = if (speedBytesPerSecond <= 0L || completedBytes >= totalBytes) -1L
        else (totalBytes - completedBytes) / speedBytesPerSecond
}

data class FileResult(val fileId: Int, val ok: Boolean, val message: String)

data class SessionResult(
    val peer: DeviceInfo?,
    val results: List<FileResult>,
    val cancelled: Boolean,
    val error: String? = null,
) {
    val allOk: Boolean get() = error == null && !cancelled && results.all { it.ok }
}

/**
 * Where received bytes go. Implementations stage data in a `.part` file and
 * only expose the final file from [commit], after the engine verified SHA-256.
 */
interface IncomingSink {
    /** Size of an existing partial download for this exact file, or 0. */
    fun existingPartSize(file: ManifestFile): Long

    /** Stream appending to the partial file at [offset] (offset == current part size). */
    fun openPartAppend(file: ManifestFile, offset: Long): OutputStream

    /** Stream reading the current partial file from 0, or null if none exists. */
    fun openPartRead(file: ManifestFile): InputStream?

    /** Delete the partial file (e.g. it is larger than the announced size). */
    fun discardPart(file: ManifestFile)

    /**
     * Move the verified partial file to its final destination.
     * Returns a human-readable destination (path or URI string).
     * Called only after hash verification succeeded.
     */
    fun commit(file: ManifestFile): String
}

/** Callbacks from the engines. Invoked on engine threads, never the UI thread. */
interface TransferCallback {
    fun onProgress(progress: TransferProgress) {}
    fun onFileResult(file: ManifestFile, result: FileResult) {}
    fun onPhase(phase: String) {}
}

/** Receiver-side decision hook: return accepted file ids, or null to reject the session. */
fun interface SessionDecider {
    fun decide(request: SessionRequest): Set<Int>?
}

/** Pause / cancel control shared by UI, service and engine threads. */
class TransferControl {
    @Volatile var paused: Boolean = false
        private set
    @Volatile var cancelled: Boolean = false
        private set

    private val cancelListeners = mutableListOf<() -> Unit>()

    fun pause() { paused = true }
    fun resume() { paused = false }

    fun cancel() {
        if (cancelled) return
        cancelled = true
        paused = false
        val listeners = synchronized(cancelListeners) { cancelListeners.toList() }
        listeners.forEach { runCatching { it() } }
    }

    fun onCancel(listener: () -> Unit) {
        synchronized(cancelListeners) {
            if (cancelled) {
                runCatching { listener() }
                return
            }
            cancelListeners.add(listener)
        }
    }

    /** Blocks while paused. Throws [TransferCancelledException] if cancelled. */
    fun awaitIfPaused() {
        while (paused && !cancelled) {
            try {
                Thread.sleep(120)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw TransferCancelledException()
            }
        }
        if (cancelled) throw TransferCancelledException()
    }

    fun checkCancelled() {
        if (cancelled) throw TransferCancelledException()
    }
}

class TransferCancelledException : Exception("Transfer cancelled")
class TransferException(message: String, cause: Throwable? = null) : Exception(message, cause)

object Hashing {
    const val BUFFER_SIZE = 128 * 1024

    fun sha256Hex(stream: InputStream, onBytes: ((Long) -> Unit)? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read > 0) {
                digest.update(buffer, 0, read)
                total += read
                onBytes?.invoke(total)
            }
        }
        return digest.digest().toHex()
    }

    fun newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/** Sanitizes names/paths received from a peer so they can never escape the save folder. */
object PathSanitizer {
    private const val MAX_NAME_LENGTH = 200
    private const val MAX_DEPTH = 10

    fun sanitizeFileName(raw: String): String {
        var name = raw.replace('\\', '/').substringAfterLast('/')
        name = name.filter { it.code >= 32 && it.code != 127 }
            .replace(Regex("[<>:\"|?*]"), "_")
            .trim()
            .trim('.')
            .trim()
        if (name.isEmpty() || name == "." || name == "..") name = "file"
        if (name.length > MAX_NAME_LENGTH) {
            val dot = name.lastIndexOf('.')
            name = if (dot in 1..MAX_NAME_LENGTH - 2 && name.length - dot <= 16) {
                name.substring(0, MAX_NAME_LENGTH - (name.length - dot)) + name.substring(dot)
            } else {
                name.substring(0, MAX_NAME_LENGTH)
            }
        }
        return name
    }

    /** Returns a safe relative directory path like "Photos/2026" or "" for none. */
    fun sanitizeRelativeDir(raw: String): String {
        if (raw.isBlank()) return ""
        val cleaned = raw.replace('\\', '/').split('/')
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .map { sanitizeFileName(it) }
            .take(MAX_DEPTH)
        return cleaned.joinToString("/")
    }
}
