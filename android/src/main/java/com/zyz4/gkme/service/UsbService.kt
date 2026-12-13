package com.zyz4.gkme.service

import com.zyz4.gkme.proto.ClientToServer
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.proto.ServerToClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * USB (ADB) transport: the phone is the TCP server and the PC connects to it
 * through `adb forward tcp:<local> tcp:<PORT>`.
 *
 * Framing and the stream workers are shared with AOA in
 * [FramedStreamConnection]; this class only owns the loopback listener and the
 * accept loop.
 */
class UsbService {

    companion object {
        const val PORT = 37284
        const val TYPE_CLIENT_TO_SERVER: Byte = 0x00
        const val TYPE_SERVER_TO_CLIENT: Byte = 0x01
        const val TYPE_GAMEPAD_INPUT: Byte = 0x02
        private const val LOOPBACK = "127.0.0.1"
    }

    private var serverSocket: ServerSocket? = null
    @Volatile private var clientSocket: Socket? = null
    private var acceptJob: Job? = null
    private var onMessage: ((ServerToClient) -> Unit)? = null
    private var onPeerClosed: (() -> Unit)? = null

    private val framed = FramedStreamConnection(
        tag = "UsbService",
        onMessage = { msg -> onMessage?.invoke(msg) },
        onPeerClosed = {
            try { clientSocket?.close() } catch (_: Exception) {}
            clientSocket = null
            onPeerClosed?.invoke()
        },
    )

    val lastReceiveTime: Long get() = framed.lastReceiveTime
    val peerConnected: Boolean get() = framed.peerConnected
    val isActive: Boolean get() = serverSocket != null

    /** Binds the loopback TCP server. Returns false when the port cannot be
     * bound. `onPeerClosed` fires whenever the connected PC drops. */
    fun start(
        onMessage: (ServerToClient) -> Unit,
        onPeerClosed: () -> Unit = {},
    ): Boolean {
        stop()
        this.onMessage = onMessage
        this.onPeerClosed = onPeerClosed

        serverSocket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), PORT))
            }
        } catch (_: Exception) {
            // Some devices resolve adbd's "tcp:" remote to the wildcard address;
            // fall back to binding all interfaces.
            try {
                ServerSocket(PORT).apply { reuseAddress = true }
            } catch (_: Exception) {
                null
            }
        }

        if (serverSocket == null) return false
        acceptJob = CoroutineScope(Dispatchers.IO).launch { acceptLoop() }
        return true
    }

    private fun acceptLoop() {
        val ss = serverSocket ?: return
        while (isActive) {
            val socket = try {
                ss.accept()
            } catch (_: Exception) {
                if (serverSocket == null) break
                continue
            }
            try {
                socket.tcpNoDelay = true
            } catch (_: Exception) {}
            try { clientSocket?.close() } catch (_: Exception) {}
            clientSocket = socket
            try {
                framed.attach(socket.getInputStream(), socket.getOutputStream())
            } catch (_: Exception) {
                try { socket.close() } catch (_: Exception) {}
                if (clientSocket === socket) clientSocket = null
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        framed.detach()
        try { clientSocket?.close() } catch (_: Exception) {}
        clientSocket = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    suspend fun sendGamepadInput(input: GamepadInput) {
        withContext(Dispatchers.IO) { framed.send(TYPE_GAMEPAD_INPUT, input.toByteArray()) }
    }

    suspend fun sendClientToServer(msg: ClientToServer) {
        withContext(Dispatchers.IO) { framed.send(TYPE_CLIENT_TO_SERVER, msg.toByteArray()) }
    }
}
