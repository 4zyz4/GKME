package com.zyz4.gkme.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.zyz4.gkme.proto.ClientToServer
import com.zyz4.gkme.proto.GamepadInput
import com.zyz4.gkme.proto.ServerToClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * USB (AOA) transport: the PC is the USB host and switches the phone into
 * Android Open Accessory mode. Android then hands this app a file descriptor
 * for the accessory's bulk IN/OUT pair.
 *
 * This is the no-debugging path that runs in parallel with [UsbService]: both
 * are started together in USB mode, and whichever link the PC opens first
 * becomes the active protocol. Framing is shared through
 * [FramedStreamConnection].
 *
 * The accessory is opened in three cases:
 *  - an accessory is already attached when the service starts (app restart),
 *  - the system broadcasts `USB_ACCESSORY_ATTACHED` after the PC's AOA START,
 *  - the activity forwards the attach intent (cold start / onNewIntent).
 */
class AoaService(private val context: Context) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.zyz4.gkme.AOA_USB_PERMISSION"
        private const val TAG = "GkmeAoa"
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val lock = Any()

    private var pfd: ParcelFileDescriptor? = null
    private var receiverRegistered = false
    private var requestInFlight = false
    private var onMessage: ((ServerToClient) -> Unit)? = null
    private var onPeerClosed: (() -> Unit)? = null
    private var onPeerOpened: (() -> Unit)? = null

    private val framed = FramedStreamConnection(
        tag = "AoaService",
        onMessage = { msg -> onMessage?.invoke(msg) },
        onPeerClosed = {
            // The accessory endpoint went away on its own (cable unplugged,
            // phone rebooted, PC stopped streaming). Drop the descriptor so a
            // later attach can open a fresh one.
            closeDescriptor()
            onPeerClosed?.invoke()
        },
    )

    val lastReceiveTime: Long get() = framed.lastReceiveTime
    val peerConnected: Boolean get() = framed.peerConnected
    val isActive: Boolean get() = synchronized(lock) { receiverRegistered }

    /** Starts listening for accessory attach/permission events. Returns true
     *  when the receiver is registered (AOA is then available in parallel with
     *  the ADB listener). */
    fun start(
        onMessage: (ServerToClient) -> Unit,
        onPeerClosed: () -> Unit = {},
        onPeerOpened: () -> Unit = {},
    ): Boolean {
        stop()
        this.onMessage = onMessage
        this.onPeerClosed = onPeerClosed
        this.onPeerOpened = onPeerOpened

        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        return try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            synchronized(lock) { receiverRegistered = true }
            // The accessory may already be attached (e.g. the app process was
            // recreated while the PC kept the AOA link open).
            usbManager.accessoryList?.firstOrNull()?.let { openOrRequest(it) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stop() {
        synchronized(lock) {
            if (receiverRegistered) {
                try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
                receiverRegistered = false
            }
            requestInFlight = false
        }
        framed.detach()
        closeDescriptor()
        onMessage = null
        onPeerClosed = null
        onPeerOpened = null
    }

    /** Entry point for an attach intent the Activity received (cold start or
     *  onNewIntent). The runtime receiver sees the same broadcast, but the
     *  Activity copy may arrive while this service is still starting. */
    fun attachAccessory(accessory: UsbAccessory) {
        openOrRequest(accessory)
    }

    private fun openOrRequest(accessory: UsbAccessory) {
        if (hasPermission(accessory)) {
            open(accessory)
            return
        }
        synchronized(lock) {
            if (requestInFlight) return
            requestInFlight = true
        }
        val permissionIntent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 0, permissionIntent, flags)
        try {
            usbManager.requestPermission(accessory, pendingIntent)
        } catch (_: Exception) {
            synchronized(lock) { requestInFlight = false }
        }
    }

    private fun hasPermission(accessory: UsbAccessory): Boolean = try {
        usbManager.hasPermission(accessory)
    } catch (_: Exception) {
        false
    }

    private fun open(accessory: UsbAccessory) {
        var opened = false
        synchronized(lock) {
            requestInFlight = false
            if (pfd != null) return
            val descriptor = try {
                usbManager.openAccessory(accessory)
            } catch (_: Exception) {
                null
            } ?: return
            pfd = descriptor
            try {
                val fd = descriptor.fileDescriptor
                framed.attach(FileInputStream(fd), FileOutputStream(fd))
                opened = true
            } catch (_: Exception) {
                try { descriptor.close() } catch (_: Exception) {}
                pfd = null
            }
        }
        if (opened) {
            try { onPeerOpened?.invoke() } catch (_: Exception) {}
        }
    }

    private fun closeDescriptor() {
        synchronized(lock) {
            try { pfd?.close() } catch (_: Exception) {}
            pfd = null
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                    val accessory = IntentCompat.getParcelableExtra(
                        intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java,
                    ) ?: usbManager.accessoryList?.firstOrNull()
                    accessory?.let { openOrRequest(it) }
                }
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    framed.detach()
                    closeDescriptor()
                    try { onPeerClosed?.invoke() } catch (_: Exception) {}
                }
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val accessory = IntentCompat.getParcelableExtra(
                        intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java,
                    )
                    if (granted && accessory != null) {
                        open(accessory)
                    } else {
                        synchronized(lock) { requestInFlight = false }
                    }
                }
            }
        }
    }

    suspend fun sendGamepadInput(input: GamepadInput) {
        withContext(Dispatchers.IO) { framed.send(UsbService.TYPE_GAMEPAD_INPUT, input.toByteArray()) }
    }

    suspend fun sendClientToServer(msg: ClientToServer) {
        withContext(Dispatchers.IO) { framed.send(UsbService.TYPE_CLIENT_TO_SERVER, msg.toByteArray()) }
    }
}
