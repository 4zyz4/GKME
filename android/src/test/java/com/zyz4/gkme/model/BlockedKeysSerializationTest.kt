package com.zyz4.gkme.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the custom button's "block keys while held" list. */
class BlockedKeysSerializationTest {

    @Test
    fun blockedBits_roundTrip() {
        val preset = LayoutPreset(
            buttons = listOf(
                ButtonPosition(
                    id = "btnCustomCircle",
                    isCustom = true,
                    customBits = listOf(GamepadState.A),
                    blockKeysEnabled = true,
                    blockedBits = listOf(GamepadState.B, GamepadState.MOUSE_LMB, -0x04),
                )
            )
        )

        val restored = LayoutPreset.fromJson(preset.toJson()).buttons.single()

        assertTrue(restored.blockKeysEnabled)
        assertEquals(
            listOf(GamepadState.B, GamepadState.MOUSE_LMB, -0x04),
            restored.blockedBits,
        )
    }

    @Test
    fun disabledBlock_stillKeepsList() {
        val preset = LayoutPreset(
            buttons = listOf(
                ButtonPosition(
                    id = "btnCustomCircle",
                    isCustom = true,
                    blockKeysEnabled = false,
                    blockedBits = listOf(GamepadState.X),
                )
            )
        )

        val restored = LayoutPreset.fromJson(preset.toJson()).buttons.single()

        assertFalse(restored.blockKeysEnabled)
        assertEquals(listOf(GamepadState.X), restored.blockedBits)
    }

    @Test
    fun blockRestoreOnRelease_defaultsToEnabled() {
        val preset = LayoutPreset(
            buttons = listOf(
                ButtonPosition(
                    id = "btnCustomCircle",
                    isCustom = true,
                    blockKeysEnabled = true,
                    blockedBits = listOf(GamepadState.B),
                )
            )
        )

        val restored = LayoutPreset.fromJson(preset.toJson()).buttons.single()

        assertTrue(restored.blockRestoreOnRelease)
    }

    @Test
    fun blockRestoreOnRelease_disabledRoundTrip() {
        val preset = LayoutPreset(
            buttons = listOf(
                ButtonPosition(
                    id = "btnCustomCircle",
                    isCustom = true,
                    blockKeysEnabled = true,
                    blockedBits = listOf(GamepadState.B),
                    blockRestoreOnRelease = false,
                )
            )
        )

        val restored = LayoutPreset.fromJson(preset.toJson()).buttons.single()

        assertFalse(restored.blockRestoreOnRelease)
        assertEquals(listOf(GamepadState.B), restored.blockedBits)
    }

    @Test
    fun legacyJson_defaultsToDisabledWithoutBlockedBits() {
        val json = """
            {
              "version": 1,
              "buttons": [{"id": "btnCustomCircle", "isCustom": true, "x": 0, "y": 0, "width": 10, "height": 10}]
            }
        """.trimIndent()

        val restored = LayoutPreset.fromJson(json).buttons.single()

        assertFalse(restored.blockKeysEnabled)
        assertTrue(restored.blockRestoreOnRelease)
        assertEquals(emptyList<Int>(), restored.blockedBits)
    }
}
