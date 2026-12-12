package com.zyz4.gkme.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LedAppearanceTest {

    @Test
    fun applyColor_onlyTouchesRequestedFields() {
        val base = AppSettings(
            btnColor = 0xFF112233.toInt(),
            tpColor = 0xFF445566.toInt(),
        )
        val updated = LedAppearance.applyColor(base, setOf("btnColor"), 0xFFAABBCC.toInt())

        assertEquals(0xFFAABBCC.toInt(), updated.btnColor)
        assertEquals(0xFF445566.toInt(), updated.tpColor)
    }

    @Test
    fun colorOf_matchesAppSettingsFields() {
        val settings = AppSettings(
            bgColor = 0xFF010203.toInt(),
            tpOutlineColor = 0xFF040506.toInt(),
            dpadPadIconColor = 0xFF070809.toInt(),
        )

        assertEquals(0xFF010203.toInt(), LedAppearance.colorOf(settings, "bgColor"))
        assertEquals(0xFF040506.toInt(), LedAppearance.colorOf(settings, "tpOutlineColor"))
        assertEquals(0xFF070809.toInt(), LedAppearance.colorOf(settings, "dpadPadIconColor"))
    }
}
