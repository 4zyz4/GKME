package com.zyz4.gkme.view

/**
 * 自动保持（auto hold）控件的共享锁存状态。
 *
 * 多个控件可以映射到同一个输出（同一手柄位 / 同一键盘键值）。自动保持控件锁存后，
 * 若另一个普通控件按下并松开该输出，输出实际上已经松开，但自动保持控件只记录自己的
 * 状态，仍会保持高亮。这里按“输出标识”登记锁存控件，普通控件释放该输出时统一清除
 * 同输出的锁存，保证界面与实际输出一致。
 */
internal class AutoHoldController {
    private class Latch(
        val tokens: Set<String>,
        val onForceRelease: () -> Unit,
    )

    private val latches = LinkedHashMap<String, Latch>()
    private val byToken = mutableMapOf<String, MutableSet<String>>()

    fun isHeld(viewId: String): Boolean = latches.containsKey(viewId)

    /** 登记一个已锁存的自动保持控件；[tokens] 是它产生的全部输出标识。 */
    fun hold(viewId: String, tokens: Collection<String>, onForceRelease: () -> Unit) {
        forget(viewId)
        val latch = Latch(tokens.toSet(), onForceRelease)
        latches[viewId] = latch
        for (token in latch.tokens) {
            byToken.getOrPut(token) { mutableSetOf() }.add(viewId)
        }
    }

    /** 用户再次点击自动保持控件时主动取消锁存，视觉状态由控件自身处理。 */
    fun release(viewId: String) = forget(viewId)

    /** 丢弃某控件的锁存记录（控件被移除或重建时使用）。 */
    fun forget(viewId: String) {
        val latch = latches.remove(viewId) ?: return
        for (token in latch.tokens) {
            val ids = byToken[token] ?: continue
            ids.remove(viewId)
            if (ids.isEmpty()) byToken.remove(token)
        }
    }

    /**
     * [tokens] 对应的输出已被普通控件松开：清除同一输出上的所有自动保持锁存。
     * 被清除的控件只同步视觉与内部状态，不重复上报输出抬起（输出已经松开）。
     */
    fun releaseOutputs(tokens: Collection<String>) {
        if (tokens.isEmpty()) return
        val ids = linkedSetOf<String>()
        for (token in tokens) byToken[token]?.let { ids.addAll(it) }
        for (id in ids) {
            val latch = latches[id] ?: continue
            forget(id)
            latch.onForceRelease()
        }
    }

    fun clear() {
        latches.clear()
        byToken.clear()
    }
}

/** 输出标识：手柄/鼠标位与键盘 HID 键值分属不同命名空间，避免数值重叠。 */
internal object AutoHoldTokens {
    fun bit(bit: Int): String = "bit:$bit"

    fun key(code: Int): String = "key:$code"

    fun custom(values: Collection<Int>): List<String> = values.mapNotNull {
        when {
            it > 0 -> bit(it)
            it < 0 -> key(-it)
            else -> null
        }
    }
}
