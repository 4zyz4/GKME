package com.zyz4.gkme.input

/** An immutable snapshot shared by the UI thread and the network send loop. */
internal data class KeyboardReport(val modifier: Int = 0, val keys: List<Int> = emptyList())

internal enum class KeyboardSource { VIRTUAL, GAMEPAD, MACRO }

/**
 * Tracks ownership, rather than putting duplicate usages in the six HID slots.
 * Keys beyond the report capacity remain held and enter the report when a slot opens.
 * Transitions are queued so a down/up between two polling ticks is still transmitted.
 */
internal class KeyboardState {
    private val owners = linkedMapOf<Int, MutableSet<Any>>()
    /** 被临时屏蔽的键值：保留所有权，但暂不写入 HID 报告，解除后自动恢复。 */
    private var blocked: Set<Int> = emptySet()
    private var report = KeyboardReport()
    private val pending = ArrayDeque<KeyboardReport>()

    fun keyDown(code: Int, source: Any): Boolean =
        applyChanges(down = listOf(code), up = emptyList(), source = source)

    fun keyUp(code: Int, source: Any): Boolean =
        applyChanges(down = emptyList(), up = listOf(code), source = source)

    @Synchronized
    fun isHeld(code: Int): Boolean = normalize(code) in owners

    /**
     * 临时屏蔽 [codes]（HID 键值）但不改变所有权。返回报告是否发生变化，调用方据此决定
     * 是否立即发送一帧；解除屏蔽时仍被持有的键会重新出现在报告中。
     */
    @Synchronized
    fun setBlockedCodes(codes: Collection<Int>): Boolean {
        val normalized = codes.map { normalize(it) }.toSet()
        if (normalized == blocked) return false
        blocked = normalized
        return publish()
    }

    /**
     * 丢弃 [source] 对 [codes] 的所有权，用于关闭「松开后恢复」时让被屏蔽的键保持抬起。
     * 仍在 [blocked] 中的键不会立即写入报告，等解除屏蔽后也不会复活；其他来源的持有保持不变。
     */
    @Synchronized
    fun releaseCodes(codes: Collection<Int>, source: Any): Boolean {
        var changed = false
        for (code in codes) {
            val usage = normalize(code)
            val heldBy = owners[usage] ?: continue
            if (heldBy.remove(source)) changed = true
            if (heldBy.isEmpty()) owners.remove(usage)
        }
        if (changed) publish()
        return changed
    }

    @Synchronized
    fun applyChanges(down: Collection<Int>, up: Collection<Int>, source: Any): Boolean {
        for (code in up) {
            val usage = normalize(code)
            val heldBy = owners[usage] ?: continue
            heldBy.remove(source)
            if (heldBy.isEmpty()) owners.remove(usage)
        }
        for (code in down) {
            val usage = normalize(code)
            if (usage in 0x04..0xE7) owners.getOrPut(usage) { mutableSetOf() }.add(source)
        }
        return publish()
    }

    @Synchronized
    fun clear() {
        owners.clear()
        blocked = emptySet()
        publish()
    }

    @Synchronized
    fun snapshot(): KeyboardReport = report

    /** Every held usage (modifiers included) minus temporarily blocked keys, for UI highlight. */
    @Synchronized
    fun heldKeys(): Set<Int> = owners.keys.filter { it !in blocked }.toSet()

    @Synchronized
    fun discardPendingReports() = pending.clear()

    @Synchronized
    fun drainReports(): List<KeyboardReport> {
        if (pending.isEmpty()) return listOf(report)
        return pending.toList().also { pending.clear() }
    }

    private fun publish(): Boolean {
        var modifier = 0
        for (usage in owners.keys) {
            if (usage in blocked) continue
            if (usage in 0xE0..0xE7) modifier = modifier or (1 shl (usage - 0xE0))
        }
        val updated = KeyboardReport(
            modifier,
            owners.keys.filter { it < 0xE0 && it !in blocked }.take(6),
        )
        if (updated == report) return false
        report = updated
        if (pending.size >= MAX_PENDING_REPORTS) pending.removeFirst()
        pending.addLast(updated)
        return true
    }

    // Preserve the right-modifier aliases accepted by the existing ViewModel API.
    private fun normalize(code: Int): Int = if (code in 0xE8..0xEB) code - 4 else code

    private companion object {
        const val MAX_PENDING_REPORTS = 256
    }
}
