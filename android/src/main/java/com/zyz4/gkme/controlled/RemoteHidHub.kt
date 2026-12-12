package com.zyz4.gkme.controlled

import com.zyz4.gkme.proto.PrecisionTouchpad

/**
 * 被控端共享的虚拟键盘/鼠标与精确触摸板，以及多路控制端的输入合并。
 *
 * 与 GKME-Windows 的 `Core/VirtualHidHub.cs` 一一对应：
 *  - **虚拟手柄**按会话独立创建（见 [GamepadInjector.createRemoteGamepad]）；
 *  - **键盘/鼠标/精确触摸板**全机只有一套，每路会话注册一个 [Source]，
 *    把自己的最新状态写进来，由本对象折叠成一份 HID 报告；
 *  - 合并规则：键盘修饰键按位或、按键取并集；鼠标按键按位或、相对位移逐源透传；
 *    触摸板按来源分配独立的 Contact ID 区段，避免两台手机的触点 id 冲突；
 *  - 设备按来源引用计数：第一个来源创建，最后一个来源销毁（若本机模式未占用）。
 */
object RemoteHidHub {
    /** 每个来源独占 16 个 Contact ID；描述符声明 8 位 id（0..255）。 */
    private const val CONTACT_ID_STRIDE = 16
    private const val MAX_CONTACT_ID = 255
    private const val MAX_SOURCES = (MAX_CONTACT_ID + 1) / CONTACT_ID_STRIDE

    /** 精确触摸板描述符只声明 5 个触点，合并后按注册顺序截断。 */
    private const val MAX_CONTACTS = 5

    private val lock = Any()

    /** 按注册顺序保存，保证合并后的触摸板帧稳定。 */
    private val sources = ArrayList<Source>()
    private val contactSlots = BooleanArray(MAX_SOURCES)

    /** 合并热路径复用，避免每帧分配。 */
    private val mergeKeys = HashSet<Int>()
    private val mergeContacts = ArrayList<Int>()

    /**
     * 是否仍有被控端会话注册。**用 volatile 暴露，读取时不加锁**：
     * hub 持锁调用 GamepadInjector，而 GamepadInjector 可能在不持锁时读取本字段，
     * 避免“hub 锁 → GamepadInjector 锁”与反向顺序形成死锁。
     */
    @Volatile
    var hasSources: Boolean = false
        private set

    /** 共享设备选定的后端（由第一个注册的来源决定）。 */
    @Volatile
    private var hidUhid = false

    /**
     * 一路控制端在合并中的注册项。字段只由 [RemoteHidHub] 在自身锁内访问。
     */
    class Source internal constructor() {
        internal var keyboardModifiers = 0
        internal val keys = HashSet<Int>()
        internal var mouseButtons = 0
        internal var touchpad: PrecisionTouchpad? = null

        /** 本来源的 Contact ID 基址；-1 表示没有可用区段（此时不上报它的触点）。 */
        internal var contactIdBase = -1
        internal var released = false

        internal fun clearState() {
            keyboardModifiers = 0
            keys.clear()
            mouseButtons = 0
            touchpad = null
        }
    }

    /**
     * 注册一路控制端。第一个来源决定共享键鼠的后端（`uhid` 对应
     * [com.zyz4.gkme.model.VirtualGamepadType.nativeBackend]）。
     */
    fun registerSource(uhid: Boolean): Source {
        val source = Source()
        synchronized(lock) {
            if (sources.isEmpty()) {
                hidUhid = uhid
                // 上一轮被控端结束后设备已销毁，重新注册时允许再次创建。
                for (i in contactSlots.indices) contactSlots[i] = false
            }
            var slot = -1
            for (i in contactSlots.indices) {
                if (contactSlots[i]) continue
                contactSlots[i] = true
                slot = i
                break
            }
            // 槽位耗尽只会损失触摸板触点命名空间，键鼠仍然合并。
            source.contactIdBase = if (slot >= 0) slot * CONTACT_ID_STRIDE else -1
            sources.add(source)
            hasSources = true
        }
        return source
    }

    /** 会话握手完成后预热共享设备，避免第一帧输入才创建。 */
    fun prewarm() {
        synchronized(lock) {
            if (sources.isEmpty()) return
            ensureDevicesLocked()
            applyKeyboardLocked()
            applyMouseButtonsLocked()
            applyTouchpadLocked()
        }
    }

    /** 提交一路控制端的键盘全量状态。 */
    fun submitKeyboard(source: Source, modifiers: Int, keys: IntArray) {
        synchronized(lock) {
            if (!accept(source)) return
            source.keyboardModifiers = modifiers
            source.keys.clear()
            for (k in keys) source.keys.add(k)
            ensureDevicesLocked()
            applyKeyboardLocked()
        }
    }

    /**
     * 提交一路控制端的鼠标状态。相对位移是“增量”，逐源透传；
     * 按键是“状态”，按位或合并，避免一台手机松开时清掉另一台按住的键。
     */
    fun submitMouse(source: Source, dx: Int, dy: Int, wheel: Int, pan: Int, buttons: Int) {
        synchronized(lock) {
            if (!accept(source)) return
            source.mouseButtons = buttons
            ensureDevicesLocked()
            GamepadInjector.submitMouse(dx, dy, wheel, pan, mergedMouseButtonsLocked())
        }
    }

    /** 提交一路控制端的精确触摸板帧。 */
    fun submitTouchpad(source: Source, frame: PrecisionTouchpad) {
        synchronized(lock) {
            if (!accept(source)) return
            source.touchpad = frame
            ensureDevicesLocked()
            applyTouchpadLocked()
        }
    }

    /**
     * 丢弃某来源贡献的状态但保留注册（链路超时但会话可能恢复）。
     * 其余控制端按住的键、鼠标键与触点保持生效。
     */
    fun releaseSource(source: Source?) {
        if (source == null) return
        synchronized(lock) {
            if (source.released || !sources.contains(source)) return
            source.clearState()
            ensureDevicesLocked()
            applyKeyboardLocked()
            applyMouseButtonsLocked()
            applyTouchpadLocked()
        }
    }

    /** 移除一路控制端；最后一个来源移除后销毁共享设备。 */
    fun unregisterSource(source: Source?) {
        if (source == null) return
        var teardown = false
        synchronized(lock) {
            if (!sources.remove(source)) return
            source.released = true
            source.clearState()
            val slot = if (source.contactIdBase >= 0) source.contactIdBase / CONTACT_ID_STRIDE else -1
            if (slot >= 0 && slot < contactSlots.size) contactSlots[slot] = false
            hasSources = sources.isNotEmpty()
            if (hasSources) {
                ensureDevicesLocked()
                applyKeyboardLocked()
                applyMouseButtonsLocked()
                applyTouchpadLocked()
            } else {
                teardown = true
            }
        }
        // 不在 hub 锁内调用 GamepadInjector 的重建/销毁路径，避免锁顺序反转。
        if (teardown) GamepadInjector.releaseSharedHidIfNoLocal()
    }

    /** 结束被控端：注销全部来源并释放共享设备。 */
    fun reset() {
        synchronized(lock) {
            for (source in sources) {
                source.released = true
                source.clearState()
            }
            sources.clear()
            for (i in contactSlots.indices) contactSlots[i] = false
            hasSources = false
            mergeKeys.clear()
            mergeContacts.clear()
        }
        GamepadInjector.releaseSharedHidIfNoLocal()
    }

    /** 共享设备是否已就绪（供界面/调试判断）。 */
    val devicesReady: Boolean get() = GamepadInjector.sharedKeyboardReady

    // ── 内部实现 ──────────────────────────────────────────────

    private fun accept(source: Source): Boolean = !source.released && sources.contains(source)

    /**
     * 确保共享键盘/鼠标与触摸板已创建。键盘/鼠标后端固定为第一个来源的后端；
     * 触摸板恒走 uhid。创建失败的设备在退避期间由对应 submit 静默跳过。
     */
    private fun ensureDevicesLocked() {
        GamepadInjector.ensureSharedKeyboardMouse(hidUhid, mouse = true)
        GamepadInjector.ensureSharedTouchpad()
    }

    private fun applyKeyboardLocked() {
        var modifiers = 0
        mergeKeys.clear()
        for (source in sources) {
            modifiers = modifiers or source.keyboardModifiers
            mergeKeys.addAll(source.keys)
        }
        GamepadInjector.submitKeyboard(modifiers, mergeKeys.toIntArray())
    }

    private fun mergedMouseButtonsLocked(): Int {
        var buttons = 0
        for (source in sources) buttons = buttons or source.mouseButtons
        return buttons
    }

    private fun applyMouseButtonsLocked() {
        GamepadInjector.submitMouse(0, 0, 0, 0, mergedMouseButtonsLocked())
    }

    private fun applyTouchpadLocked() {
        var buttons = 0
        mergeContacts.clear()
        outer@ for (source in sources) {
            val frame = source.touchpad ?: continue
            buttons = buttons or frame.buttons
            val base = source.contactIdBase
            if (base < 0) continue
            for (contact in frame.contactsList) {
                if (mergeContacts.size >= MAX_CONTACTS * 3) break@outer
                mergeContacts.add(base + (contact.id and (CONTACT_ID_STRIDE - 1)))
                mergeContacts.add(contact.x)
                mergeContacts.add(contact.y)
            }
        }
        GamepadInjector.submitTouchpad(buttons, mergeContacts.toIntArray())
    }
}
