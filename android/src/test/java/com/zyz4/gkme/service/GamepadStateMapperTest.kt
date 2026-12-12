package com.zyz4.gkme.service

import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.TargetPlatform
import com.zyz4.gkme.proto.GamepadInput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for the Bluetooth HID report layouts.
 *
 * The Android layout is the one exercised on a real device through `/dev/uhid`
 * with the registered descriptor: HID button 1..15 map to BTN_A/B/C/X/Y,
 * BTN_TL/TR/TL2/TR2, BTN_SELECT/START/MODE/THUMBL/THUMBR, bytes 2..6 to
 * X/Y/HAT/Z/RZ and bytes 7..8 to ABS_GAS/ABS_BRAKE (Android AXIS_RTRIGGER /
 * AXIS_LTRIGGER). Keep the bit/byte layout in sync with
 * `ClassicHidTransport.COMBO_ANDROID_HID_DESCRIPTOR` and
 * `ANDROID_GAMEPAD_ONLY_HID_DESCRIPTOR`.
 */
class GamepadStateMapperTest {

    private fun input(buttons: Int = 0, dpad: Int = 0): GamepadInput =
        GamepadInput.newBuilder()
            .setButtons(buttons)
            .setDpad(dpad)
            .build()

    @Test
    fun androidButtonsUseHidUsageOrder() {
        // raw bit -> first two HID report bytes (button usages 1..15).
        val expected = mapOf(
            GamepadState.A to byteArrayOf(0x01, 0x00),
            GamepadState.B to byteArrayOf(0x02, 0x00),
            GamepadState.TOUCHPAD_CLICK to byteArrayOf(0x04, 0x00),
            GamepadState.X to byteArrayOf(0x08, 0x00),
            GamepadState.Y to byteArrayOf(0x10, 0x00),
            GamepadState.LB to byteArrayOf(0x40, 0x00),
            GamepadState.RB to byteArrayOf(0x80.toByte(), 0x00),
            GamepadState.LT to byteArrayOf(0x00, 0x01),
            GamepadState.RT to byteArrayOf(0x00, 0x02),
            GamepadState.SELECT to byteArrayOf(0x00, 0x04),
            GamepadState.START to byteArrayOf(0x00, 0x08),
            GamepadState.HOME to byteArrayOf(0x00, 0x10),
            GamepadState.L3 to byteArrayOf(0x00, 0x20),
            GamepadState.R3 to byteArrayOf(0x00, 0x40),
        )
        for ((raw, bytes) in expected) {
            val report = GamepadStateMapper.map(input(buttons = raw), TargetPlatform.ANDROID)
            assertEquals("raw button 0x${raw.toString(16)}", 9, report.size)
            assertArrayEquals(bytes, report.copyOfRange(0, 2))
        }
    }

    @Test
    fun androidAxesAndTriggersFillTheDescriptorBytes() {
        val report = GamepadStateMapper.map(
            GamepadInput.newBuilder()
                .setButtons(GamepadState.A or GamepadState.B or GamepadState.TOUCHPAD_CLICK or
                    GamepadState.X or GamepadState.Y or GamepadState.LB or GamepadState.RB or
                    GamepadState.LT or GamepadState.RT or GamepadState.SELECT or
                    GamepadState.START or GamepadState.HOME or GamepadState.L3 or GamepadState.R3)
                .setLeftStickX(32767)
                .setLeftStickY(-32768)
                .setRightStickX(-16384)
                .setRightStickY(16384)
                .setLeftTrigger(100)
                .setRightTrigger(200)
                .setDpad(GamepadState.DPAD_UP_LEFT)
                .build(),
            TargetPlatform.ANDROID,
        )
        // 2 buttons | LX LY | hat | RX RY | RT LT
        assertArrayEquals(
            byteArrayOf(
                0xDF.toByte(), 0x7F, // all mapped buttons (HID usage 6 unused)
                0x7F, 0x81.toByte(), // LX, LY
                0x08, // hat: UP_LEFT => 8
                0xC1.toByte(), 0x3F, // RX, RY
                0xC8.toByte(), // right trigger => usage Accelerator / Android AXIS_RTRIGGER
                0x64, // left trigger => usage Brake / Android AXIS_LTRIGGER
            ),
            report,
        )
    }

    @Test
    fun androidGamepadOnlyUsesTheSameReportBytes() {
        val state = input(buttons = GamepadState.A, dpad = GamepadState.DPAD_DOWN)
        assertArrayEquals(
            GamepadStateMapper.map(state, TargetPlatform.ANDROID),
            GamepadStateMapper.map(state, TargetPlatform.ANDROID_GAMEPAD_ONLY),
        )
    }

    @Test
    fun linuxSwapsFaceButtonsAndKeepsTriggersInRtLtBytes() {
        // Linux descriptor: X(bit2) -> usage 5 (0x10), Y(bit3) -> usage 4 (0x08).
        assertArrayEquals(
            byteArrayOf(0x10, 0x00),
            GamepadStateMapper.map(input(buttons = GamepadState.X), TargetPlatform.LINUX)
                .copyOfRange(0, 2),
        )
        assertArrayEquals(
            byteArrayOf(0x08, 0x00),
            GamepadStateMapper.map(input(buttons = GamepadState.Y), TargetPlatform.LINUX)
                .copyOfRange(0, 2),
        )
        val triggers = GamepadStateMapper.map(
            GamepadInput.newBuilder().setLeftTrigger(11).setRightTrigger(22).build(),
            TargetPlatform.LINUX,
        )
        assertEquals(22, triggers[7].toInt() and 0xFF)
        assertEquals(11, triggers[8].toInt() and 0xFF)
    }

    @Test
    fun windowsLayoutPacksButtonsAnd16BitAxes() {
        val report = GamepadStateMapper.map(
            GamepadInput.newBuilder()
                .setButtons(GamepadState.A)
                .setDpad(GamepadState.DPAD_UP)
                .setLeftStickX(32767)
                .setLeftStickY(-32768)
                .setRightStickX(1234)
                .setRightStickY(-2)
                .build(),
            TargetPlatform.WINDOWS,
        )
        assertArrayEquals(
            byteArrayOf(
                0x01, 0x10, 0x00, // A + dpad-up bit 12
                0xFF.toByte(), 0x7F, // LX = 32767
                0x00, 0x80.toByte(), // LY = -32768
                0xD2.toByte(), 0x04, // RX = 1234
                0xFE.toByte(), 0xFF.toByte(), // RY = -2
            ),
            report,
        )
    }
}
