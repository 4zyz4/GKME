package com.zyz4.gkme.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoHoldControllerTest {

    @Test
    fun releaseOutputs_clearsLatchWithSameToken() {
        val controller = AutoHoldController()
        var released = 0
        controller.hold("auto", listOf(AutoHoldTokens.bit(1))) { released++ }

        controller.releaseOutputs(listOf(AutoHoldTokens.bit(1)))

        assertFalse(controller.isHeld("auto"))
        assertEquals(1, released)
    }

    @Test
    fun releaseOutputs_ignoresOtherOutputs() {
        val controller = AutoHoldController()
        var released = 0
        controller.hold("auto", listOf(AutoHoldTokens.bit(1))) { released++ }

        controller.releaseOutputs(listOf(AutoHoldTokens.bit(2)))

        assertTrue(controller.isHeld("auto"))
        assertEquals(0, released)
    }

    @Test
    fun releaseOutputs_clearsEveryLatchSharingTheOutput() {
        val controller = AutoHoldController()
        val released = mutableListOf<String>()
        controller.hold("a", listOf(AutoHoldTokens.key(0x04))) { released += "a" }
        controller.hold("b", listOf(AutoHoldTokens.key(0x04))) { released += "b" }

        controller.releaseOutputs(listOf(AutoHoldTokens.key(0x04)))

        assertEquals(listOf("a", "b"), released)
    }

    @Test
    fun explicitRelease_doesNotRunForceRelease() {
        val controller = AutoHoldController()
        var released = 0
        controller.hold("auto", listOf(AutoHoldTokens.bit(1))) { released++ }

        controller.release("auto")

        assertFalse(controller.isHeld("auto"))
        assertEquals(0, released)
    }

    @Test
    fun customTokens_separateKeyboardAndGamepadNamespaces() {
        assertEquals(
            listOf("bit:4", "key:225"),
            AutoHoldTokens.custom(listOf(4, -0xE1, 0)),
        )
    }
}
