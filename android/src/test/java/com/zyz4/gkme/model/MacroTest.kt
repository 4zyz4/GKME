package com.zyz4.gkme.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroTest {

    @Test
    fun jsonRoundTripKeepsEvents() {
        val macro = Macro(
            id = "macro-1",
            name = "Combo",
            durationMs = 1200,
            createdAt = 42L,
            events = listOf(
                MacroEvent(0, MacroEventType.BUTTON, code = GamepadState.A, pressed = true),
                MacroEvent(10, MacroEventType.STICK, code = MacroEvent.STICK_LEFT, x = 100, y = -200),
                MacroEvent(20, MacroEventType.TRIGGER, code = MacroEvent.TRIGGER_RIGHT, value = 200),
                MacroEvent(30, MacroEventType.KEY, code = 0x04, pressed = true),
                MacroEvent(40, MacroEventType.MOUSE_BUTTON, code = 1, pressed = true),
                MacroEvent(50, MacroEventType.MOUSE_MOVE, dx = 4, dy = -3, wheel = 1),
                MacroEvent(
                    60,
                    MacroEventType.TOUCHPAD,
                    x = 100,
                    y = 200,
                    touch = true,
                    precision = true,
                    precisionButtons = 1,
                    contacts = listOf(MacroContact(0, 101, 202)),
                ),
            ),
        )

        val restored = Macro.fromJson(macro.toJson())

        assertEquals(macro.id, restored.id)
        assertEquals(macro.name, restored.name)
        assertEquals(macro.durationMs, restored.durationMs)
        assertEquals(macro.events, restored.events)
    }

    @Test
    fun missingOptionalFieldsGetSafeDefaults() {
        val restored = Macro.fromJson(
            """{"name":"x","durationMs":100,"events":[{"time":10,"type":"BUTTON","code":1}]}"""
        )

        assertEquals(1, restored.events.size)
        assertEquals(false, restored.events[0].pressed)
        assertEquals(0, restored.events[0].x)
        assertEquals(emptyList<MacroContact>(), restored.events[0].contacts)
    }

    @Test
    fun trimmingKeepsRangeAndShiftsTimes() {
        val macro = Macro(
            durationMs = 1000,
            events = listOf(
                MacroEvent(0, MacroEventType.BUTTON, code = GamepadState.A, pressed = true),
                MacroEvent(100, MacroEventType.BUTTON, code = GamepadState.A, pressed = false),
                MacroEvent(200, MacroEventType.STICK, code = MacroEvent.STICK_LEFT, x = 1000),
                MacroEvent(500, MacroEventType.BUTTON, code = GamepadState.B, pressed = true),
                MacroEvent(900, MacroEventType.BUTTON, code = GamepadState.B, pressed = false),
                MacroEvent(1000, MacroEventType.STICK, code = MacroEvent.STICK_LEFT, x = 0),
            ),
        )

        val trimmed = macro.trimmed(200, 900)

        assertEquals(700, trimmed.durationMs)
        assertTrue(trimmed.events.any {
            it.timeMs == 0 && it.type == MacroEventType.STICK && it.x == 1000
        })
        assertTrue(trimmed.events.any {
            it.timeMs == 300 && it.type == MacroEventType.BUTTON &&
                it.code == GamepadState.B && it.pressed
        })
        assertTrue(trimmed.events.any {
            it.timeMs == 700 && it.type == MacroEventType.BUTTON &&
                it.code == GamepadState.B && !it.pressed
        })
        assertFalse(trimmed.events.any { it.timeMs > 700 })
    }

    @Test
    fun trimmingSeedsHeldInputsAtStart() {
        val macro = Macro(
            durationMs = 1000,
            events = listOf(
                MacroEvent(0, MacroEventType.BUTTON, code = GamepadState.A, pressed = true),
                MacroEvent(100, MacroEventType.STICK, code = MacroEvent.STICK_LEFT, x = 5000, y = -5000),
                MacroEvent(400, MacroEventType.TRIGGER, code = MacroEvent.TRIGGER_RIGHT, value = 200),
                MacroEvent(800, MacroEventType.BUTTON, code = GamepadState.A, pressed = false),
                MacroEvent(900, MacroEventType.TRIGGER, code = MacroEvent.TRIGGER_RIGHT, value = 0),
            ),
        )

        val trimmed = macro.trimmed(500, 900)

        assertEquals(400, trimmed.durationMs)
        assertEquals(1, trimmed.events.count {
            it.timeMs == 0 && it.type == MacroEventType.BUTTON &&
                it.code == GamepadState.A && it.pressed
        })
        assertEquals(1, trimmed.events.count {
            it.timeMs == 0 && it.type == MacroEventType.STICK && it.x == 5000
        })
        assertEquals(1, trimmed.events.count {
            it.timeMs == 0 && it.type == MacroEventType.TRIGGER && it.value == 200
        })
    }

    @Test
    fun layoutPresetRoundTripKeepsMacroButtonFields() {
        val preset = LayoutPreset(
            buttons = listOf(
                ButtonPosition(
                    id = "btnMacroCircle_0",
                    isCustom = true,
                    isMacro = true,
                    macroId = "macro-id",
                    macroLongPress = true,
                    macroLoop = true,
                    macroExclusive = true,
                    customText = "Combo",
                )
            )
        )

        val restored = LayoutPreset.fromJson(preset.toJson())
        val button = restored.buttons.single()

        assertEquals(true, button.isMacro)
        assertEquals("macro-id", button.macroId)
        assertEquals(true, button.macroLongPress)
        assertEquals(true, button.macroLoop)
        assertEquals(true, button.macroExclusive)
        assertEquals(true, button.isCustom)
    }

    @Test
    fun referencedMacroIdsOnlyIncludesMacroButtons() {
        val preset = LayoutPreset(
            buttons = listOf(
                ButtonPosition(id = "btnMacroCircle_0", isMacro = true, macroId = "a"),
                ButtonPosition(id = "btnMacroCircle_1", isMacro = true, macroId = "b"),
                ButtonPosition(id = "btnMacroCircle_2", isMacro = true, macroId = "a"),
                ButtonPosition(id = "btnMacroCircle_3", isMacro = true, macroId = null),
                ButtonPosition(id = "btnA", macroId = "ignored"),
            )
        )

        assertEquals(listOf("a", "b"), preset.referencedMacroIds().toList())
    }

    @Test
    fun layoutExportBundlesReferencedMacrosAndStillParsesLayout() {
        val macro = Macro(
            id = "macro-a",
            name = "Combo",
            durationMs = 100,
            events = listOf(MacroEvent(0, MacroEventType.BUTTON, code = GamepadState.A, pressed = true)),
        )
        val preset = LayoutPreset(
            buttons = listOf(ButtonPosition(id = "btnMacroCircle_0", isMacro = true, macroId = macro.id))
        )

        val json = LayoutPreset.toJsonWithMacros(preset, listOf(macro))

        val parsedMacros = LayoutPreset.macrosFromJson(json)
        assertEquals(1, parsedMacros.size)
        assertEquals("macro-a", parsedMacros.single().id)
        assertEquals("Combo", parsedMacros.single().name)
        assertEquals(1, parsedMacros.single().events.size)

        // 内嵌宏不参与布局解析，宏按键引用保持不变。
        assertEquals("macro-a", LayoutPreset.fromJson(json).buttons.single().macroId)
    }

    @Test
    fun layoutJsonWithoutMacrosParsesAsEmptyList() {
        val legacy = LayoutPreset(
            buttons = listOf(ButtonPosition(id = "btnMacroCircle_0", isMacro = true, macroId = "macro-a"))
        ).toJson()

        assertTrue(LayoutPreset.macrosFromJson(legacy).isEmpty())
    }
}
