package io.github.arshia8058.novaro.core

import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * Transport abstraction. Production uses TCP sockets; tests can substitute
 * in-memory pipes to exercise the exact same protocol code where loopback
 * sockets are unavailable. CI also runs real loopback socket tests.
 */
interface Connection {
    val input: InputStream
    val output: OutputStream
    fun setReadTimeout(millis: Int)
    fun close()
}

interface ServerConnection {
    /** Accepts one connection; may throw SocketTimeoutException to allow polling. */
    fun accept(): Connection
    fun close()
}

class SocketConnection(private val socket: Socket) : Connection {
    override val input: InputStream get() = socket.getInputStream()
    override val output: OutputStream get() = socket.getOutputStream()

    init {
        runCatching { socket.tcpNoDelay = true }
        runCatching { socket.receiveBufferSize = 512 * 1024 }
        runCatching { socket.sendBufferSize = 512 * 1024 }
    }

    override fun setReadTimeout(millis: Int) {
        runCatching { socket.soTimeout = millis }
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

class SocketServerConnection(private val serverSocket: ServerSocket) : ServerConnection {
    override fun accept(): Connection {
        serverSocket.soTimeout = 1000
        return SocketConnection(serverSocket.accept())
    }

    override fun close() {
        runCatching { serverSocket.close() }
    }
}
