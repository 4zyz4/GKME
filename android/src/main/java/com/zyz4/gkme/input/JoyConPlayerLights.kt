package com.zyz4.gkme.input

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.zyz4.gkme.log.GkLog as Log
import com.zyz4.gkme.input.usb.HdRumbleCodec
import com.zyz4.gkme.input.usb.wireless.dualsense.AndroidBluetoothHidHostTransport

/**
 * Applies player lights and HD rumble to each paired Joy-Con through Android's
 * hidden Bluetooth HID Host profile. Accessed on Main (rumble updates may come
 * from the audio thread and are posted to Main).
 */
internal class JoyConPlayerLights(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var transport: AndroidBluetoothHidHostTransport? = null
    private var connected = emptyMap<JoyConSide, Int>()
    private val initialized = mutableMapOf<JoyConSide, Int>()
    private var initAttempts = 0
    private var sequence = 0

    private var leftRumble = JOY_CON_NEUTRAL_RUMBLE.copyOf()
    private var rightRumble = JOY_CON_NEUTRAL_RUMBLE.copyOf()
    private var rumbleDirty = false
    private var rumbleRetries = 0

    private val initTask = Runnable { sendPendingInitialization() }
    private val rumbleTask = Runnable { sendPendingRumble() }

    fun sync(leftId: Int?, rightId: Int?) {
        val next = buildMap {
            if (leftId != null) put(JoyConSide.LEFT, leftId)
            if (rightId != null) put(JoyConSide.RIGHT, rightId)
        }
        synchronized(lock) {
            if (connected == next) return
            connected = next
            initialized.entries.removeAll { (side, id) -> next[side] != id }
            handler.removeCallbacks(initTask)
            if (connected.isEmpty()) {
                closeLocked()
                return
            }
            initAttempts = 0
            handler.post(initTask)
            if (rumbleDirty) handler.post(rumbleTask)
        }
    }

    /** Drives the two linear actuators with native Switch HD rumble bands. */
    fun setHdRumble(
        leftHighFreq: Float, leftHighAmp: Float, leftLowFreq: Float, leftLowAmp: Float,
        rightHighFreq: Float, rightHighAmp: Float, rightLowFreq: Float, rightLowAmp: Float,
    ) {
        updateRumble(
            joyConRumbleSide(leftHighFreq, leftHighAmp, leftLowFreq, leftLowAmp),
            joyConRumbleSide(rightHighFreq, rightHighAmp, rightLowFreq, rightLowAmp),
        )
    }

    /** Maps the amplitude-only game rumble motors to fixed-band HD rumble. */
    fun setMotorRumble(leftIntensity: Int, rightIntensity: Int) {
        val leftAmp = leftIntensity.coerceIn(0, 255) / 255f
        val rightAmp = rightIntensity.coerceIn(0, 255) / 255f
        updateRumble(
            joyConRumbleSide(JOY_CON_LEFT_MOTOR_HZ, leftAmp, 0f, 0f),
            joyConRumbleSide(JOY_CON_RIGHT_MOTOR_HZ, rightAmp, 0f, 0f),
        )
    }

    fun stopRumble() {
        updateRumble(JOY_CON_NEUTRAL_RUMBLE.copyOf(), JOY_CON_NEUTRAL_RUMBLE.copyOf())
    }

    private fun updateRumble(left: ByteArray, right: ByteArray) {
        synchronized(lock) {
            leftRumble = left
            rightRumble = right
            rumbleDirty = true
            rumbleRetries = 0
            handler.removeCallbacks(rumbleTask)
            if (connected.isNotEmpty()) handler.post(rumbleTask)
        }
    }

    private fun sendPendingInitialization() {
        val pending: Map<JoyConSide, Int>
        val left: ByteArray
        val right: ByteArray
        val output: AndroidBluetoothHidHostTransport
        synchronized(lock) {
            if (connected.isEmpty()) return
            pending = connected.filter { (side, id) -> initialized[side] != id }
            if (pending.isEmpty()) return
            left = leftRumble.copyOf()
            right = rightRumble.copyOf()
            output = transport ?: AndroidBluetoothHidHostTransport(
                context, minimumSdk = Build.VERSION_CODES.P,
            ).also { transport = it }
        }
        if (output.start()) {
            for ((side, id) in pending) {
                val name = joyConBluetoothName(side)
                // Enable vibration before the player light so the first HD rumble
                // report is not swallowed by a freshly connected Joy-Con.
                val vibrationOk = output.sendToNamedDevice(
                    name, joyConEnableVibrationReport(nextSequence(), left, right),
                )
                val lightOk = output.sendToNamedDevice(
                    name, joyConPlayerLightReport(nextSequence(), left, right),
                )
                if (vibrationOk && lightOk) {
                    synchronized(lock) {
                        if (connected[side] == id) initialized[side] = id
                    }
                    Log.i(TAG, "$name player light report submitted")
                }
            }
        }
        val stillPending = synchronized(lock) {
            connected.filter { (side, id) -> initialized[side] != id }
        }
        if (stillPending.isNotEmpty()) {
            val attempts = synchronized(lock) { ++initAttempts }
            if (attempts < MAX_INIT_ATTEMPTS) {
                handler.postDelayed(initTask, RETRY_DELAY_MS)
            } else {
                Log.w(TAG, "Player light report unavailable for ${stillPending.keys}")
            }
        }
    }

    private fun sendPendingRumble() {
        val targets: Map<JoyConSide, Int>
        val left: ByteArray
        val right: ByteArray
        synchronized(lock) {
            if (!rumbleDirty || connected.isEmpty()) return
            rumbleDirty = false
            targets = connected
            left = leftRumble
            right = rightRumble
        }
        val output = synchronized(lock) {
            transport ?: AndroidBluetoothHidHostTransport(
                context, minimumSdk = Build.VERSION_CODES.P,
            ).also { transport = it }
        }
        var failed = false
        if (output.start()) {
            for (side in targets.keys) {
                val report = joyConOutputReport(nextSequence(), left, right)
                if (!output.sendToNamedDevice(joyConBluetoothName(side), report)) failed = true
            }
        } else {
            failed = true
        }
        if (failed) {
            val retry = synchronized(lock) {
                // A newer update may already have been queued; let it send the latest values.
                when {
                    rumbleDirty -> false
                    rumbleRetries >= MAX_RUMBLE_RETRIES -> {
                        Log.w(TAG, "HD rumble report unavailable for ${targets.keys}")
                        false
                    }
                    else -> {
                        rumbleRetries++
                        rumbleDirty = true
                        true
                    }
                }
            }
            if (retry) handler.postDelayed(rumbleTask, RUMBLE_RETRY_DELAY_MS)
        } else {
            synchronized(lock) { rumbleRetries = 0 }
        }
    }

    private fun nextSequence(): Int = synchronized(lock) {
        val next = sequence++
        sequence = sequence and 0x0f
        next and 0x0f
    }

    fun close() {
        synchronized(lock) {
            handler.removeCallbacks(initTask)
            handler.removeCallbacks(rumbleTask)
            closeLocked()
        }
    }

    private fun closeLocked() {
        val output = transport
        val names = connected.keys.map(::joyConBluetoothName)
        if (output != null && names.isNotEmpty()) {
            val neutral = joyConNeutralRumbleReport(nextSequence())
            for (name in names) runCatching { output.sendToNamedDevice(name, neutral) }
        }
        runCatching { output?.close() }
        transport = null
        connected = emptyMap()
        initialized.clear()
        initAttempts = 0
        sequence = 0
        leftRumble = JOY_CON_NEUTRAL_RUMBLE.copyOf()
        rightRumble = JOY_CON_NEUTRAL_RUMBLE.copyOf()
        rumbleDirty = false
        rumbleRetries = 0
    }

    private companion object {
        const val TAG = "GkmeJoyConLights"
        const val MAX_INIT_ATTEMPTS = 5
        const val MAX_RUMBLE_RETRIES = 5
        const val RETRY_DELAY_MS = 400L
        const val RUMBLE_RETRY_DELAY_MS = 100L
        const val JOY_CON_LEFT_MOTOR_HZ = 160f
        const val JOY_CON_RIGHT_MOTOR_HZ = 320f
    }
}

internal val JOY_CON_NEUTRAL_RUMBLE = byteArrayOf(0x00, 0x01, 0x40, 0x40)

private fun joyConBluetoothName(side: JoyConSide): String =
    if (side == JoyConSide.LEFT) "Joy-Con (L)" else "Joy-Con (R)"

/**
 * Builds a 49-byte 0x01 output report. The rumble data occupies bytes 2..5
 * (left actuator) and 6..9 (right actuator); an optional subcommand follows
 * at bytes 10.. and is ignored by the controller when omitted.
 */
internal fun joyConOutputReport(
    sequence: Int,
    leftRumble: ByteArray = JOY_CON_NEUTRAL_RUMBLE,
    rightRumble: ByteArray = JOY_CON_NEUTRAL_RUMBLE,
    subcommand: Int? = null,
    subcommandData: ByteArray = ByteArray(0),
): ByteArray {
    require(leftRumble.size == 4 && rightRumble.size == 4) { "rumble side must be 4 bytes" }
    return ByteArray(49).apply {
        this[0] = 0x01
        this[1] = (sequence and 0x0f).toByte()
        leftRumble.copyInto(this, 2)
        rightRumble.copyInto(this, 6)
        if (subcommand != null) {
            this[10] = subcommand.toByte()
            subcommandData.copyInto(
                this,
                destinationOffset = 11,
                endIndex = minOf(subcommandData.size, size - 11),
            )
        }
    }
}

/** 0x01 output report, neutral rumble for both sides, then Set Player Lights with LED 1 steady. */
internal fun joyConPlayerLightReport(
    sequence: Int,
    leftRumble: ByteArray = JOY_CON_NEUTRAL_RUMBLE,
    rightRumble: ByteArray = JOY_CON_NEUTRAL_RUMBLE,
): ByteArray = joyConOutputReport(
    sequence, leftRumble, rightRumble,
    subcommand = 0x30, subcommandData = byteArrayOf(0x01),
)

/** 0x01 output report enabling the Joy-Con's vibration motor (subcommand 0x48). */
internal fun joyConEnableVibrationReport(
    sequence: Int,
    leftRumble: ByteArray = JOY_CON_NEUTRAL_RUMBLE,
    rightRumble: ByteArray = JOY_CON_NEUTRAL_RUMBLE,
): ByteArray = joyConOutputReport(
    sequence, leftRumble, rightRumble,
    subcommand = 0x48, subcommandData = byteArrayOf(0x01),
)

/** 0x01 output report carrying HD rumble data only (no subcommand). */
internal fun joyConHdRumbleReport(
    sequence: Int,
    leftHighFreq: Float, leftHighAmp: Float, leftLowFreq: Float, leftLowAmp: Float,
    rightHighFreq: Float, rightHighAmp: Float, rightLowFreq: Float, rightLowAmp: Float,
): ByteArray = joyConOutputReport(
    sequence,
    joyConRumbleSide(leftHighFreq, leftHighAmp, leftLowFreq, leftLowAmp),
    joyConRumbleSide(rightHighFreq, rightHighAmp, rightLowFreq, rightLowAmp),
)

internal fun joyConNeutralRumbleReport(sequence: Int): ByteArray =
    joyConOutputReport(sequence)

internal fun joyConRumbleSide(
    highFreq: Float, highAmp: Float,
    lowFreq: Float, lowAmp: Float,
): ByteArray {
    if (HdRumbleCodec.encodedAmp(highAmp.toDouble()) == 0 &&
        HdRumbleCodec.encodedAmp(lowAmp.toDouble()) == 0
    ) {
        return JOY_CON_NEUTRAL_RUMBLE.copyOf()
    }
    return ByteArray(4).also {
        HdRumbleCodec.writeClassicSide(
            it, 0,
            highFreq.toDouble(), highAmp.toDouble(),
            lowFreq.toDouble(), lowAmp.toDouble(),
        )
    }
}
