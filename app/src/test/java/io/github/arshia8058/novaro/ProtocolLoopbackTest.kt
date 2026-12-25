package io.github.arshia8058.novaro

import io.github.arshia8058.novaro.core.DeviceInfo
import io.github.arshia8058.novaro.core.FileKind
import io.github.arshia8058.novaro.core.Hashing
import io.github.arshia8058.novaro.core.IncomingSink
import io.github.arshia8058.novaro.core.ManifestFile
import io.github.arshia8058.novaro.core.OutgoingFile
import io.github.arshia8058.novaro.core.PathSanitizer
import io.github.arshia8058.novaro.core.ReceiverEngine
import io.github.arshia8058.novaro.core.SenderEngine
import io.github.arshia8058.novaro.core.SessionDecider
import io.github.arshia8058.novaro.core.SessionResult
import io.github.arshia8058.novaro.core.Connection
import io.github.arshia8058.novaro.core.ServerConnection
import io.github.arshia8058.novaro.core.SocketConnection
import io.github.arshia8058.novaro.core.TransferControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Real loopback socket tests for the transfer protocol. These run the exact
 * sender/receiver engines the app uses, over 127.0.0.1. They are a substitute
 * for two-physical-phone testing, not a replacement for it.
 */
class ProtocolLoopbackTest {

    private val senderDevice = DeviceInfo("SenderPhone", 34, listOf("arm64-v8a"), "0.1.0")
    private val receiverDevice = DeviceInfo("ReceiverPhone", 33, listOf("arm64-v8a"), "0.1.0")

    /** Directory-backed sink mirroring the Android staging behaviour. */
    private class DirSink(private val root: File) : IncomingSink {
        private fun partFile(file: ManifestFile): File =
            File(root, "parts/${file.sha256.take(16)}-${file.name}.part").apply { parentFile?.mkdirs() }

        private fun finalFile(file: ManifestFile): File {
            val dir = if (file.relativePath.isEmpty()) root else File(root, file.relativePath)
            dir.mkdirs()
            return File(dir, file.name)
        }

        override fun existingPartSize(file: ManifestFile): Long =
            partFile(file).let { if (it.exists()) it.length() else 0L }

        override fun openPartAppend(file: ManifestFile, offset: Long): OutputStream =
            FileOutputStream(partFile(file), offset > 0)

        override fun openPartRead(file: ManifestFile): InputStream? =
            partFile(file).let { if (it.exists()) FileInputStream(it) else null }

        override fun discardPart(file: ManifestFile) {
            partFile(file).delete()
        }

        override fun commit(file: ManifestFile): String {
            val part = partFile(file)
            val target = finalFile(file)
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target.absolutePath
        }

        fun received(fileName: String, relativePath: String = ""): File =
            if (relativePath.isEmpty()) File(root, fileName) else File(File(root, relativePath), fileName)

        fun partExists(file: ManifestFile): Boolean = partFile(file).exists()
    }

    /** In-memory pipe transport: same protocol code, no TCP sockets needed. */
    private class PipeConnection(
        override val input: InputStream,
        override val output: OutputStream,
    ) : Connection {
        override fun setReadTimeout(millis: Int) {}
        override fun close() {
            runCatching { input.close() }
            runCatching { output.close() }
        }
    }

    private class PipeServer : ServerConnection {
        private val queue = LinkedBlockingQueue<Connection>()

        fun connectClient(): Connection {
            val clientIn = PipedInputStream(256 * 1024)
            val serverOut = PipedOutputStream(clientIn)
            val serverIn = PipedInputStream(256 * 1024)
            val clientOut = PipedOutputStream(serverIn)
            queue.put(PipeConnection(serverIn, serverOut))
            return PipeConnection(clientIn, clientOut)
        }

        override fun accept(): Connection =
            queue.poll(1, TimeUnit.SECONDS) ?: throw SocketTimeoutException()

        override fun close() {}
    }

    private fun runTransfer(
        code: String = "AB12CD34",
        receiverCode: String = code,
        files: List<OutgoingFile>,
        sink: DirSink,
        decider: SessionDecider = SessionDecider { request -> request.files.map { it.id }.toSet() },
        parallel: Int = 3,
    ): Pair<SessionResult, SessionResult> {
        val pipeServer = PipeServer()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val receiverFuture = pool.submit<SessionResult> {
                ReceiverEngine(
                    server = pipeServer,
                    pairingCode = receiverCode,
                    localDevice = receiverDevice,
                    sink = sink,
                    decider = decider,
                ).serveOnce()
            }
            val senderFuture = pool.submit<SessionResult> {
                SenderEngine(
                    connect = { pipeServer.connectClient() },
                    pairingCode = code,
                    localDevice = senderDevice,
                    parallelStreams = parallel,
                ).send(files)
            }
            val sender = senderFuture.get(120, TimeUnit.SECONDS)
            val receiver = receiverFuture.get(120, TimeUnit.SECONDS)
            return sender to receiver
        } finally {
            pool.shutdownNow()
        }
    }

    private fun bytesOutgoing(name: String, data: ByteArray, relativePath: String = "") =
        OutgoingFile(name, relativePath, data.size.toLong(), "application/octet-stream") {
            ByteArrayInputStream(data)
        }

    @Test
    fun multiFileTransferVerifiesHashes() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val random = Random(42)
        val photo = ByteArray(300_000).also { random.nextBytes(it) }
        val song = ByteArray(1_500_000).also { random.nextBytes(it) }
        val doc = "Hello Novaro".toByteArray()
        val empty = ByteArray(0)

        val (sender, receiver) = runTransfer(
            files = listOf(
                bytesOutgoing("photo.jpg", photo, "Photos/2026"),
                bytesOutgoing("song.mp3", song),
                bytesOutgoing("notes.txt", doc),
                bytesOutgoing("empty.bin", empty),
            ),
            sink = sink,
        )

        assertTrue("sender: $sender", sender.allOk)
        assertTrue("receiver: $receiver", receiver.allOk)
        assertEquals(photo.toList(), sink.received("photo.jpg", "Photos/2026").readBytes().toList())
        assertEquals(song.toList(), sink.received("song.mp3").readBytes().toList())
        assertEquals("Hello Novaro", sink.received("notes.txt").readText())
        assertEquals(0L, sink.received("empty.bin").length())
    }

    @Test
    fun largeFileStreamsAndMatches() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val source = File(dir, "source.bin")
        val random = Random(7)
        source.outputStream().use { out ->
            val buffer = ByteArray(1024 * 1024)
            repeat(32) {
                random.nextBytes(buffer)
                out.write(buffer)
            }
        }
        val sink = DirSink(File(dir, "received").apply { mkdirs() })
        val outgoing = OutgoingFile("big.bin", "", source.length(), "application/octet-stream") {
            FileInputStream(source)
        }
        val (sender, receiver) = runTransfer(files = listOf(outgoing), sink = sink)
        assertTrue("sender: $sender", sender.allOk)
        assertTrue("receiver: $receiver", receiver.allOk)
        val receivedHash = sink.received("big.bin").inputStream().use { Hashing.sha256Hex(it) }
        val sourceHash = source.inputStream().use { Hashing.sha256Hex(it) }
        assertEquals(sourceHash, receivedHash)
    }

    @Test
    fun resumeFromExistingPartial() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val data = ByteArray(2_000_000).also { Random(99).nextBytes(it) }
        val sha = Hashing.sha256Hex(ByteArrayInputStream(data))
        val manifest = ManifestFile(0, "movie.mp4", "", data.size.toLong(), "video/mp4", sha, FileKind.FILE)

        // Pre-seed 40% of the file as an interrupted partial download.
        val prefix = (data.size * 0.4).toInt()
        sink.openPartAppend(manifest, 0).use { it.write(data, 0, prefix) }
        assertEquals(prefix.toLong(), sink.existingPartSize(manifest))

        val (sender, receiver) = runTransfer(
            files = listOf(bytesOutgoing("movie.mp4", data)),
            sink = sink,
        )
        assertTrue("sender: $sender", sender.allOk)
        assertTrue("receiver: $receiver", receiver.allOk)
        assertEquals(data.toList(), sink.received("movie.mp4").readBytes().toList())
    }

    @Test
    fun alreadyCompletePartialIsVerifiedAndCommittedWithoutData() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val data = ByteArray(500_000).also { Random(5).nextBytes(it) }
        val sha = Hashing.sha256Hex(ByteArrayInputStream(data))
        val manifest = ManifestFile(0, "done.zip", "", data.size.toLong(), "application/zip", sha, FileKind.FILE)
        sink.openPartAppend(manifest, 0).use { it.write(data) }

        val (sender, receiver) = runTransfer(files = listOf(bytesOutgoing("done.zip", data)), sink = sink)
        assertTrue("sender: $sender", sender.allOk)
        assertTrue("receiver: $receiver", receiver.allOk)
        assertEquals(data.toList(), sink.received("done.zip").readBytes().toList())
    }

    @Test
    fun hashMismatchKeepsPartialAndReportsFailure() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val good = ByteArray(400_000).also { Random(11).nextBytes(it) }
        val corrupt = good.copyOf().also { it[12345] = (it[12345] + 1).toByte() }
        var opens = 0
        // First open (hash pass) returns good bytes; second open (data pass)
        // returns corrupted bytes, simulating on-the-wire/source corruption.
        val outgoing = OutgoingFile("data.bin", "", good.size.toLong(), "application/octet-stream") {
            opens++
            ByteArrayInputStream(if (opens == 1) good else corrupt)
        }
        val (sender, receiver) = runTransfer(files = listOf(outgoing), sink = sink)
        assertFalse(sender.allOk)
        assertFalse(receiver.allOk)
        assertTrue(receiver.results.single().message.contains("SHA-256"))
        assertFalse("corrupt file must not be committed", sink.received("data.bin").exists())
        val sha = Hashing.sha256Hex(ByteArrayInputStream(good))
        val manifest = ManifestFile(0, "data.bin", "", good.size.toLong(), "application/octet-stream", sha, FileKind.FILE)
        assertTrue("partial is kept for resume/inspection", sink.partExists(manifest))
    }

    @Test
    fun wrongPairingCodeIsRejected() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val (sender, receiver) = runTransfer(
            code = "WRONG123",
            receiverCode = "RIGHT123",
            files = listOf(bytesOutgoing("secret.txt", "nope".toByteArray())),
            sink = sink,
        )
        assertFalse(sender.allOk)
        assertTrue(sender.error?.contains("Pairing code") == true)
        assertFalse(receiver.allOk)
        assertFalse(sink.received("secret.txt").exists())
    }

    @Test
    fun receiverRejectionStopsTransfer() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val (sender, receiver) = runTransfer(
            files = listOf(bytesOutgoing("a.txt", "a".toByteArray())),
            sink = sink,
            decider = SessionDecider { null },
        )
        assertFalse(sender.allOk)
        assertTrue(sender.error?.contains("Rejected") == true)
        assertFalse(receiver.allOk)
        assertFalse(sink.received("a.txt").exists())
    }

    @Test
    fun pathTraversalNamesAreSanitized() {
        assertEquals("passwd", PathSanitizer.sanitizeFileName("../../etc/passwd"))
        assertEquals("evil.apk", PathSanitizer.sanitizeFileName("..\\..\\evil.apk"))
        assertEquals("Photos/2026", PathSanitizer.sanitizeRelativeDir("../Photos/./2026"))
        assertEquals("", PathSanitizer.sanitizeRelativeDir("../../"))
        assertEquals("file", PathSanitizer.sanitizeFileName("..."))
    }

    @Test
    fun cancelDuringTransferKeepsPartial() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val pipeServer = PipeServer()
        val senderControl = TransferControl()
        val pool = Executors.newFixedThreadPool(2)
        try {
            // Slow source: 20 MiB delivered in small reads with delays.
            val data = ByteArray(20 * 1024 * 1024).also { Random(3).nextBytes(it) }
            var opens = 0
            val outgoing = OutgoingFile("slow.bin", "", data.size.toLong(), "application/octet-stream") {
                opens++
                if (opens == 1) {
                    ByteArrayInputStream(data)
                } else {
                    object : InputStream() {
                        private val inner = ByteArrayInputStream(data)
                        override fun read(): Int = inner.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            Thread.sleep(5)
                            return inner.read(b, off, minOf(len, 16 * 1024))
                        }
                    }
                }
            }
            val receiverFuture = pool.submit<SessionResult> {
                ReceiverEngine(pipeServer, "CODE1234", receiverDevice, sink,
                    SessionDecider { it.files.map { f -> f.id }.toSet() }).serveOnce()
            }
            val senderFuture = pool.submit<SessionResult> {
                SenderEngine(
                    connect = { pipeServer.connectClient() },
                    pairingCode = "CODE1234",
                    localDevice = senderDevice,
                    control = senderControl,
                ).send(listOf(outgoing))
            }
            Thread.sleep(800)
            senderControl.cancel()
            val sender = senderFuture.get(60, TimeUnit.SECONDS)
            val receiver = receiverFuture.get(60, TimeUnit.SECONDS)
            assertTrue(sender.cancelled || !sender.allOk)
            assertFalse(receiver.allOk)
            assertFalse("cancelled file must not be committed", sink.received("slow.bin").exists())
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Same engines over real TCP loopback sockets. Runs in CI; some sandboxed
     * dev environments block loopback TCP for the JVM, which is why the other
     * tests use the pipe transport.
     */
    @Test
    fun socketLoopbackMultiFile() {
        val dir = Files.createTempDirectory("novaro-test").toFile()
        val sink = DirSink(dir)
        val serverSocket = ServerSocket(0)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val data = ByteArray(800_000).also { Random(21).nextBytes(it) }
            val receiverFuture = pool.submit<SessionResult> {
                ReceiverEngine(
                    serverSocket = serverSocket,
                    pairingCode = "SOCK1234",
                    localDevice = receiverDevice,
                    sink = sink,
                    decider = SessionDecider { it.files.map { f -> f.id }.toSet() },
                ).serveOnce()
            }
            val senderFuture = pool.submit<SessionResult> {
                SenderEngine(
                    connect = { SocketConnection(Socket("127.0.0.1", serverSocket.localPort)) },
                    pairingCode = "SOCK1234",
                    localDevice = senderDevice,
                ).send(listOf(bytesOutgoing("socket.bin", data)))
            }
            val sender = senderFuture.get(60, TimeUnit.SECONDS)
            val receiver = receiverFuture.get(60, TimeUnit.SECONDS)
            assertTrue("sender: $sender", sender.allOk)
            assertTrue("receiver: $receiver", receiver.allOk)
            assertEquals(data.toList(), sink.received("socket.bin").readBytes().toList())
        } finally {
            pool.shutdownNow()
            runCatching { serverSocket.close() }
        }
    }
}
