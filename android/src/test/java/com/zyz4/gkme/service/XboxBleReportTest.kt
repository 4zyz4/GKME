package com.zyz4.gkme.service

import com.zyz4.gkme.model.BluetoothTransport
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.proto.GamepadInput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XboxBleReportTest {
    @Test fun transportPreferencesKeepTheirOrdinals() {
        assertEquals(0, BluetoothTransport.HID.ordinal)
        assertEquals(1, BluetoothTransport.GKME.ordinal)
        assertEquals(2, BluetoothTransport.XBOX_BLE.ordinal)
    }

    @Test fun neutralIsCenteredAndSlidersSpanTheirFullRange() {
        val center = Byte.MIN_VALUE
        assertArrayEquals(
            byteArrayOf(0, center, 0, center, 0, center, 0, center, 0, 0, 0, 0, 0, 0, 0, 0),
            GamepadStateMapper.mapXbox(GamepadInput.getDefaultInstance())
        )
        val input = GamepadInput.newBuilder().setLeftStickX(-32768).setLeftStickY(32767)
            .setRightStickX(-1).setRightStickY(1).setLeftTrigger(128).setRightTrigger(255)
            .setButtons(GamepadState.LT).build()
        assertArrayEquals(
            byteArrayOf(0, 0, -1, -1, -1, 127, 1, center, 1, 2, -1, 3, 0, 0, 0, 0),
            GamepadStateMapper.mapXbox(input)
        )
    }

    @Test fun digitalTriggersDoNotSetButtonBits() {
        val input = GamepadInput.newBuilder().setButtons(GamepadState.LT or GamepadState.RT).build()
        assertArrayEquals(byteArrayOf(-1, 3, -1, 3, 0, 0, 0, 0), GamepadStateMapper.mapXbox(input).copyOfRange(8, 16))
    }

    @Test fun buttonsUseXboxSlotsAndIgnoreTouchpadAndMouse() {
        val slots = listOf(0, 1, 3, 4, 6, 7, -1, -1, 10, 11, 13, 14, -1, -1, -1, -1, 12, -1, -1)
        slots.forEachIndexed { bit, slot ->
            val report = GamepadStateMapper.mapXbox(GamepadInput.newBuilder().setButtons(1 shl bit).build())
            val buttons = (report[13].toInt() and 255) or (report[14].toInt() shl 8)
            assertEquals("GKME bit $bit", if (slot < 0) 0 else 1 shl slot, buttons)
        }
    }

    @Test fun dpadStartsAtNorthAndRunsClockwise() {
        listOf(0, 1, 9, 8, 10, 2, 6, 4, 5).forEachIndexed { hat, dpad ->
            val report = GamepadStateMapper.mapXbox(GamepadInput.newBuilder().setDpad(dpad).build())
            assertEquals(hat, report[12].toInt())
        }
    }

    @Test fun rumbleAcceptsOnlyXboxFrames() {
        val data = byteArrayOf(15, 0, 50, 100, 0, 10, 0, 0)
        assertArrayEquals(data, XboxRumble.payload(data))
        assertArrayEquals(data, XboxRumble.payload(byteArrayOf(3) + data))
        assertNull(XboxRumble.payload(byteArrayOf(1) + data))
        assertNull(XboxRumble.payload(ByteArray(5)))
        assertEquals(0, XboxRumble.amplitude(0))
        assertEquals(127, XboxRumble.amplitude(50))
        assertEquals(255, XboxRumble.amplitude(100))
    }
}
