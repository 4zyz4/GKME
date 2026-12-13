package com.zyz4.gkme.service

import com.zyz4.gkme.proto.ServerToClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Byte stream framing shared by both USB transports:
 *
 * `[4-byte big-endian length][1-byte type][protobuf payload]`
 *
 * The length counts the type byte plus the payload. ADB reaches this class
 * through a loopback TCP socket (`adb forward`), AOA through the accessory
 * file descriptor; everything above the socket/descriptor is identical.
 *
 * A link can be replaced (the ADB client reconnects, the accessory is
 * re-opened) without tearing the owner down. `onPeerClosed` fires only when
 * the *current* link ends on its own, never when [attach] or [detach] closes
 * it deliberately.
 */
internal class FramedStreamConnection(
    private val tag: String,
    private val onMessage: (ServerToClient) -> Unit,
    private val onPeerClosed: () -> Unit,
) {
    companion object {
        const val TYPE_SERVER_TO_CLIENT: Byte = 0x01
        private const val MAX_FRAME = 16 * 1024 * 1024
    }

    private class Link(
        val epoch: Int,
        val input: DataInputStream,
        val output: DataOutputStream,
    )

    private val lock = Any()
    private var link: Link? = null
    private var epoch = 0
    private var scope: CoroutineScope? = null
    private var readJob: Job? = null

    @Volatile
    var lastReceiveTime: Long = 0
        private set

    @Volatile
    var peerConnected: Boolean = false
        private set

    /** Installs a new stream, replacing (and closing) any previous one. */
    fun attach(inputStream: InputStream, outputStream: OutputStream) {
        val newLink: Link
        val oldScope: CoroutineScope?
        synchronized(lock) {
            epoch += 1
            newLink = Link(
                epoch = epoch,
                input = DataInputStream(BufferedInputStream(inputStream)),
                output = DataOutputStream(BufferedOutputStream(outputStream)),
            )
            val old = link
            link = newLink
            peerConnected = true
            lastReceiveTime = System.currentTimeMillis()

            // Deliberate replacement: the old read loop must not report a
            // peer-close for a link we are swapping out ourselves.
            if (old != null) {
                try { old.input.close() } catch (_: Exception) {}
                try { old.output.close() } catch (_: Exception) {}
            }

            oldScope = scope
            val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            scope = newScope
            readJob = newScope.launch { readLoop(newLink) }
        }
        // Cancel after the new link is live, so the old loop's finally block
        // observes link !== old and stays silent.
        oldScope?.cancel()
    }

    /** True while this connection owns an open stream. */
    val isAttached: Boolean get() = synchronized(lock) { link != null }

    fun send(type: Byte, payload: ByteArray) {
        if (payload.size + 1 > MAX_FRAME) return
        synchronized(lock) {
            val current = link ?: return
            if (!peerConnected) return
            try {
                current.output.writeInt(1 + payload.size)
                current.output.writeByte(type.toInt())
                current.output.write(payload)
                current.output.flush()
            } catch (_: Exception) {
                peerConnected = false
            }
        }
    }

    private fun readLoop(current: Link) {
        try {
            while (true) {
                val len = current.input.readInt()
                if (len <= 0 || len > MAX_FRAME) break
                val data = ByteArray(len)
                current.input.readFully(data)
                lastReceiveTime = System.currentTimeMillis()
                if (len < 1) continue
                if (data[0] == TYPE_SERVER_TO_CLIENT) {
                    try {
                        val msg = ServerToClient.parseFrom(data.copyOfRange(1, len))
                        onMessage(msg)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            val notify = synchronized(lock) {
                if (link !== current) {
                    false
                } else {
                    link = null
                    peerConnected = false
                    true
                }
            }
            if (notify) {
                try { onPeerClosed() } catch (_: Exception) {}
            }
        }
    }

    /** Releases the current stream without notifying the owner. */
    fun detach() {
        val scopeToCancel: CoroutineScope?
        synchronized(lock) {
            epoch += 1
            val old = link
            link = null
            peerConnected = false
            lastReceiveTime = 0
            if (old != null) {
                try { old.input.close() } catch (_: Exception) {}
                try { old.output.close() } catch (_: Exception) {}
            }
            readJob?.cancel()
            readJob = null
            scopeToCancel = scope
            scope = null
        }
        scopeToCancel?.cancel()
    }
}
