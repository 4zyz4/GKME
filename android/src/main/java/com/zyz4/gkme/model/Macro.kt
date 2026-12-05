package com.zyz4.gkme.model

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID

/**
 * 全局宏库中的一条宏。
 *
 * 事件记录的是「映射后的最终输出」：例如一个自定义按钮同时映射 A+B，录制时得到的是
 * A、B 两个独立输出位的按下/松开；实体手柄经过重映射、音量键组合键、屏幕键鼠输入也
 * 都落到同一层输出上。这样回放不依赖录制时的布局或映射配置。
 *
 * 时间轴 [events] 按 [MacroEvent.timeMs] 升序排列，单位毫秒。
 */
data class Macro(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val durationMs: Int = 0,
    val events: List<MacroEvent> = emptyList(),
    val createdAt: Long = 0L,
) {
    /** 事件数（用于列表展示）。 */
    val eventCount: Int get() = events.size

    /** 规范化：限制时间范围、排序，并清理明显无效的事件。 */
    fun normalized(): Macro {
        val safeDuration = durationMs.coerceAtLeast(
            events.maxOfOrNull { it.timeMs } ?: 0
        ).coerceAtLeast(0)
        val safeEvents = events
            .filter { it.timeMs >= 0 }
            .map { it.copy(timeMs = it.timeMs.coerceIn(0, safeDuration)) }
            .sortedBy { it.timeMs }
        return copy(durationMs = safeDuration, events = safeEvents, name = name.trim())
    }

    fun toJson(): String = toJsonObject().toString()

    /** 单宏 JSON 对象；布局导出时也用它把宏嵌进布局 JSON 的 `macros` 数组。 */
    fun toJsonObject(): JsonObject {
        val root = JsonObject()
        root.addProperty("version", 1)
        root.addProperty("id", id)
        root.addProperty("name", name)
        root.addProperty("durationMs", durationMs)
        root.addProperty("createdAt", createdAt)
        root.add("events", JsonArray().apply {
            events.forEach { add(it.toJson()) }
        })
        return root
    }

    /**
     * 裁切：只保留 [startMs]..[endMs] 区间，并把时间平移到从 0 开始。
     *
     * 如果某个按键/摇杆/扳机在裁切起点之前已经处于激活状态，会在 0ms 补一帧，
     * 避免裁切后丢失“按住进入”的初始状态；数字量松开事件不补。
     */
    fun trimmed(startMs: Int, endMs: Int): Macro {
        val safeDuration = durationMs.coerceAtLeast(
            events.maxOfOrNull { it.timeMs } ?: 0
        ).coerceAtLeast(0)
        val start = startMs.coerceIn(0, safeDuration)
        val end = endMs.coerceIn(start, safeDuration)
        if (start == 0 && end == safeDuration) return normalized()
        val newDuration = end - start
        val ordered = events.sortedBy { it.timeMs }

        val analogSeeds = LinkedHashMap<Pair<MacroEventType, Int>, MacroEvent>()
        val buttonSeeds = LinkedHashMap<Pair<MacroEventType, Int>, MacroEvent>()
        var touchpadSeed: MacroEvent? = null
        for (event in ordered) {
            if (event.timeMs >= start) break
            when (event.type) {
                MacroEventType.STICK, MacroEventType.TRIGGER ->
                    analogSeeds[event.type to event.code] = event
                MacroEventType.BUTTON, MacroEventType.KEY, MacroEventType.MOUSE_BUTTON ->
                    buttonSeeds[event.type to event.code] = event
                MacroEventType.TOUCHPAD -> touchpadSeed = event
                MacroEventType.MOUSE_MOVE -> Unit
            }
        }

        val seeds = buildList {
            analogSeeds.values.forEach { add(it.copy(timeMs = 0)) }
            buttonSeeds.values.filter { it.pressed }.forEach { add(it.copy(timeMs = 0)) }
            touchpadSeed?.let { event ->
                if (event.touch || event.click ||
                    event.precisionButtons != 0 || event.contacts.isNotEmpty()
                ) {
                    add(event.copy(timeMs = 0))
                }
            }
        }
        val kept = ordered
            .filter { it.timeMs in start..end }
            .map { it.copy(timeMs = it.timeMs - start) }
        return copy(durationMs = newDuration, events = seeds + kept).normalized()
    }

    companion object {
        const val JSON_VERSION = 1

        fun fromJson(json: String): Macro {
            val root = JsonParser.parseString(json).asJsonObject
            val name = root.get("name")?.asString?.trim().orEmpty()
            val duration = root.get("durationMs")?.asInt ?: 0
            val createdAt = root.get("createdAt")?.asLong ?: 0L
            val id = root.get("id")?.asString?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()
            val events = mutableListOf<MacroEvent>()
            root.getAsJsonArray("events")?.forEach { element ->
                if (element.isJsonObject) {
                    MacroEvent.fromJson(element.asJsonObject)?.let { events.add(it) }
                }
            }
            return Macro(
                id = id,
                name = name,
                durationMs = duration,
                createdAt = createdAt,
                events = events,
            ).normalized()
        }
    }
}

enum class MacroEventType {
    /** 手柄输出位（含方向键位、鼠标键位）的按下/松开；[MacroEvent.code] 为位掩码。 */
    BUTTON,

    /** 键盘 HID scan code 的按下/松开；[MacroEvent.code] 为 scan code。 */
    KEY,

    /** 摇杆绝对位置；[MacroEvent.code] 0=左摇杆，1=右摇杆。 */
    STICK,

    /** 扳机力度 0..255；[MacroEvent.code] 0=LT，1=RT。 */
    TRIGGER,

    /** 鼠标键位；[MacroEvent.code] 为 1=LMB / 2=RMB / 4=MMB / 8=Back / 16=Forward。 */
    MOUSE_BUTTON,

    /** 鼠标相对移动/滚轮；使用 dx/dy/wheel/pan。 */
    MOUSE_MOVE,

    /** 触摸板绝对状态；precision=true 时使用 contacts/precisionButtons。 */
    TOUCHPAD,
}

data class MacroContact(
    val id: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
)

/**
 * 一条可独立微调时间的宏事件。
 *
 * 同一个类承载所有事件类型，便于 JSON 导入导出与编辑器统一排序；未使用的字段保持默认值。
 */
data class MacroEvent(
    val timeMs: Int,
    val type: MacroEventType,
    val code: Int = 0,
    val pressed: Boolean = false,
    val x: Int = 0,
    val y: Int = 0,
    val value: Int = 0,
    val dx: Int = 0,
    val dy: Int = 0,
    val wheel: Int = 0,
    val pan: Int = 0,
    val touch: Boolean = false,
    val click: Boolean = false,
    val contacts: List<MacroContact> = emptyList(),
    val precision: Boolean = false,
    val precisionButtons: Int = 0,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("time", timeMs)
        addProperty("type", type.name)
        when (type) {
            MacroEventType.BUTTON, MacroEventType.MOUSE_BUTTON -> {
                addProperty("code", code)
                addProperty("pressed", pressed)
            }
            MacroEventType.KEY -> {
                addProperty("code", code)
                addProperty("pressed", pressed)
            }
            MacroEventType.STICK -> {
                addProperty("code", code)
                addProperty("x", x)
                addProperty("y", y)
            }
            MacroEventType.TRIGGER -> {
                addProperty("code", code)
                addProperty("value", value)
            }
            MacroEventType.MOUSE_MOVE -> {
                addProperty("dx", dx)
                addProperty("dy", dy)
                addProperty("wheel", wheel)
                addProperty("pan", pan)
            }
            MacroEventType.TOUCHPAD -> {
                addProperty("x", x)
                addProperty("y", y)
                addProperty("touch", touch)
                addProperty("click", click)
                addProperty("precision", precision)
                if (precision) {
                    addProperty("precisionButtons", precisionButtons)
                }
                add("contacts", JsonArray().apply {
                    contacts.forEach { contact ->
                        add(JsonObject().apply {
                            addProperty("id", contact.id)
                            addProperty("x", contact.x)
                            addProperty("y", contact.y)
                        })
                    }
                })
            }
        }
    }

    companion object {
        const val STICK_LEFT = 0
        const val STICK_RIGHT = 1
        const val TRIGGER_LEFT = 0
        const val TRIGGER_RIGHT = 1

        fun fromJson(obj: JsonObject): MacroEvent? {
            val type = obj.get("type")?.asString
                ?.let { name -> MacroEventType.entries.firstOrNull { it.name == name } }
                ?: return null
            val time = (obj.get("time")?.asInt ?: 0).coerceAtLeast(0)
            val contacts = if (type == MacroEventType.TOUCHPAD) {
                val array = obj.getAsJsonArray("contacts") ?: JsonArray()
                buildList {
                    array.forEach { element ->
                        if (element.isJsonObject) {
                            val c = element.asJsonObject
                            add(
                                MacroContact(
                                    id = c.get("id")?.asInt ?: 0,
                                    x = c.get("x")?.asInt ?: 0,
                                    y = c.get("y")?.asInt ?: 0,
                                )
                            )
                        }
                    }
                }
            } else emptyList()
            return MacroEvent(
                timeMs = time,
                type = type,
                code = obj.get("code")?.asInt ?: 0,
                pressed = obj.get("pressed")?.asBoolean ?: false,
                x = obj.get("x")?.asInt ?: 0,
                y = obj.get("y")?.asInt ?: 0,
                value = obj.get("value")?.asInt ?: 0,
                dx = obj.get("dx")?.asInt ?: 0,
                dy = obj.get("dy")?.asInt ?: 0,
                wheel = obj.get("wheel")?.asInt ?: 0,
                pan = obj.get("pan")?.asInt ?: 0,
                touch = obj.get("touch")?.asBoolean ?: false,
                click = obj.get("click")?.asBoolean ?: false,
                contacts = contacts,
                precision = obj.get("precision")?.asBoolean ?: false,
                precisionButtons = obj.get("precisionButtons")?.asInt ?: 0,
            )
        }
    }
}
