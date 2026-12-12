package com.zyz4.gkme

import com.zyz4.gkme.R
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.zyz4.gkme.i18n.AppStrings
import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import com.zyz4.gkme.input.PointerAcceleration
import com.zyz4.gkme.model.ButtonPosition
import com.zyz4.gkme.model.CenterShape
import com.zyz4.gkme.model.ComboTiming
import com.zyz4.gkme.model.ConnectionMode
import com.zyz4.gkme.model.DisplayMode
import com.zyz4.gkme.model.GamepadState
import com.zyz4.gkme.model.MouseGestureAction
import com.zyz4.gkme.model.PrecisionTouchpadContact
import com.zyz4.gkme.model.TouchPoint
import com.zyz4.gkme.view.CustomKeypadView
import com.zyz4.gkme.view.DpadPadView
import com.zyz4.gkme.view.EmaVelocityTracker
import com.zyz4.gkme.view.GamepadLayout
import com.zyz4.gkme.view.PrecisionTouchpad
import com.zyz4.gkme.view.ButtonEventHandler
import com.zyz4.gkme.view.ButtonTracker
import com.zyz4.gkme.view.AutoHoldTokens
import com.zyz4.gkme.view.setControlPressed

private val _mainHandler = Handler(Looper.getMainLooper())

// 鼠标板速度估计的日志标签（触控采样率识别）。
private const val MOUSEPAD_TAG = "Mousepad"

// ── HID keyboard scan codes ──
internal object Kb {
    // Modifiers (mapped to modifier bits 0-7 in report byte 0)
    const val LCtrl = 0xE0
    const val LShift = 0xE1
    const val LAlt = 0xE2
    const val LGui = 0xE3
    const val RCtrl = 0xE4
    const val RShift = 0xE5
    const val RAlt = 0xE6
    const val RGui = 0xE7
    // Function keys
    const val F1 = 0x3A
    const val F2 = 0x3B
    const val F3 = 0x3C
    const val F4 = 0x3D
    const val F5 = 0x3E
    const val F6 = 0x3F
    const val F7 = 0x40
    const val F8 = 0x41
    const val F9 = 0x42
    const val F10 = 0x43
    const val F11 = 0x44
    const val F12 = 0x45
    // Letters (a-z) in alphabetical order
    const val KeyA = 0x04
    const val KeyB = 0x05
    const val KeyC = 0x06
    const val KeyD = 0x07
    const val KeyE = 0x08
    const val KeyF = 0x09
    const val KeyG = 0x0A
    const val KeyH = 0x0B
    const val KeyI = 0x0C
    const val KeyJ = 0x0D
    const val KeyK = 0x0E
    const val KeyL = 0x0F
    const val KeyM = 0x10
    const val KeyN = 0x11
    const val KeyO = 0x12
    const val KeyP = 0x13
    const val KeyQ = 0x14
    const val KeyR = 0x15
    const val KeyS = 0x16
    const val KeyT = 0x17
    const val KeyU = 0x18
    const val KeyV = 0x19
    const val KeyW = 0x1A
    const val KeyX = 0x1B
    const val KeyY = 0x1C
    const val KeyZ = 0x1D
    // Numbers (1-0)
    const val Key1 = 0x1E
    const val Key2 = 0x1F
    const val Key3 = 0x20
    const val Key4 = 0x21
    const val Key5 = 0x22
    const val Key6 = 0x23
    const val Key7 = 0x24
    const val Key8 = 0x25
    const val Key9 = 0x26
    const val Key0 = 0x27
    // Row below numbers
    const val Enter = 0x28
    const val Esc = 0x29
    const val Backspace = 0x2A
    const val Tab = 0x2B
    const val Space = 0x2C
    const val Minus = 0x2D
    const val Equal = 0x2E
    const val LBracket = 0x2F
    const val RBracket = 0x30
    const val Backslash = 0x31
    const val Semicolon = 0x33
    const val Apostrophe = 0x34
    const val Grave = 0x35
    const val Comma = 0x36
    const val Dot = 0x37
    const val Slash = 0x38
    const val CapsLock = 0x39
    // Navigation
    const val Delete = 0x4C
    const val Insert = 0x49
    const val Home = 0x4A
    const val End = 0x4D
    const val PageUp = 0x4B
    const val PageDown = 0x4E
    // Arrows
    const val ArrowRight = 0x4F
    const val ArrowLeft = 0x50
    const val ArrowDown = 0x51
    const val ArrowUp = 0x52
    // Menu
    const val Menu = 0x65
    const val PrintScreen = 0x46
    const val ScrollLock = 0x47
    const val Pause = 0x48
    const val NumLock = 0x53
    const val NumpadDivide = 0x54
    const val NumpadMultiply = 0x55
    const val NumpadSubtract = 0x56
    const val NumpadAdd = 0x57
    const val NumpadEnter = 0x58
    const val Numpad1 = 0x59
    const val Numpad0 = 0x62
    const val NumpadDot = 0x63
    const val NumpadEqual = 0x67
}

internal object BitNameMapper {
    fun getBitName(bit: Int): String {
        if (bit < 0) {
            val kbCode = -bit
            return when (kbCode) {
                Kb.LCtrl -> AppStrings.get(R.string.i18n_keyboard_left_ctrl)
                Kb.LShift -> AppStrings.get(R.string.i18n_keyboard_left_shift)
                Kb.LAlt -> AppStrings.get(R.string.i18n_keyboard_left_alt)
                Kb.LGui -> AppStrings.get(R.string.i18n_keyboard_win)
                Kb.RCtrl -> AppStrings.get(R.string.i18n_keyboard_right_ctrl)
                Kb.RShift -> AppStrings.get(R.string.i18n_keyboard_right_shift)
                Kb.RAlt -> AppStrings.get(R.string.i18n_keyboard_altgr)
                Kb.RGui -> AppStrings.get(R.string.i18n_keyboard_right_win)
                Kb.KeyQ -> AppStrings.get(R.string.i18n_keyboard_q)
                Kb.KeyW -> AppStrings.get(R.string.i18n_keyboard_w)
                Kb.KeyE -> AppStrings.get(R.string.i18n_keyboard_e)
                Kb.KeyR -> AppStrings.get(R.string.i18n_keyboard_r)
                Kb.KeyT -> AppStrings.get(R.string.i18n_keyboard_t)
                Kb.KeyY -> AppStrings.get(R.string.i18n_keyboard_y)
                Kb.KeyU -> AppStrings.get(R.string.i18n_keyboard_u)
                Kb.KeyI -> AppStrings.get(R.string.i18n_keyboard_i)
                Kb.KeyO -> AppStrings.get(R.string.i18n_keyboard_o)
                Kb.KeyP -> AppStrings.get(R.string.i18n_keyboard_p)
                Kb.KeyA -> AppStrings.get(R.string.i18n_keyboard_a)
                Kb.KeyS -> AppStrings.get(R.string.i18n_keyboard_s)
                Kb.KeyD -> AppStrings.get(R.string.i18n_keyboard_d)
                Kb.KeyF -> AppStrings.get(R.string.i18n_keyboard_f)
                Kb.KeyG -> AppStrings.get(R.string.i18n_keyboard_g)
                Kb.KeyH -> AppStrings.get(R.string.i18n_keyboard_h)
                Kb.KeyJ -> AppStrings.get(R.string.i18n_keyboard_j)
                Kb.KeyK -> AppStrings.get(R.string.i18n_keyboard_k)
                Kb.KeyL -> AppStrings.get(R.string.i18n_keyboard_l)
                Kb.KeyZ -> AppStrings.get(R.string.i18n_keyboard_z)
                Kb.KeyX -> AppStrings.get(R.string.i18n_keyboard_x)
                Kb.KeyC -> AppStrings.get(R.string.i18n_keyboard_c)
                Kb.KeyV -> AppStrings.get(R.string.i18n_keyboard_v)
                Kb.KeyB -> AppStrings.get(R.string.i18n_keyboard_b)
                Kb.KeyN -> AppStrings.get(R.string.i18n_keyboard_n)
                Kb.KeyM -> AppStrings.get(R.string.i18n_keyboard_m)
                Kb.Key1 -> AppStrings.get(R.string.i18n_keyboard_1)
                Kb.Key2 -> AppStrings.get(R.string.i18n_keyboard_2)
                Kb.Key3 -> AppStrings.get(R.string.i18n_keyboard_3)
                Kb.Key4 -> AppStrings.get(R.string.i18n_keyboard_4)
                Kb.Key5 -> AppStrings.get(R.string.i18n_keyboard_5)
                Kb.Key6 -> AppStrings.get(R.string.i18n_keyboard_6)
                Kb.Key7 -> AppStrings.get(R.string.i18n_keyboard_7)
                Kb.Key8 -> AppStrings.get(R.string.i18n_keyboard_8)
                Kb.Key9 -> AppStrings.get(R.string.i18n_keyboard_9)
                Kb.Key0 -> AppStrings.get(R.string.i18n_keyboard_0)
                Kb.Space -> AppStrings.get(R.string.i18n_keyboard_space)
                Kb.Enter -> AppStrings.get(R.string.i18n_keyboard_enter)
                Kb.Backspace -> AppStrings.get(R.string.i18n_keyboard_backspace)
                Kb.Tab -> AppStrings.get(R.string.i18n_keyboard_tab)
                Kb.CapsLock -> AppStrings.get(R.string.i18n_keyboard_caps_lock)
                Kb.Esc -> AppStrings.get(R.string.i18n_keyboard_esc)
                Kb.Delete -> AppStrings.get(R.string.i18n_keyboard_delete)
                Kb.Menu -> AppStrings.get(R.string.i18n_keyboard_menu)
                Kb.Minus -> AppStrings.get(R.string.i18n_keyboard_743bab)
                Kb.Equal -> AppStrings.get(R.string.i18n_keyboard_ea7f6d)
                Kb.LBracket -> AppStrings.get(R.string.i18n_keyboard_47e933)
                Kb.RBracket -> AppStrings.get(R.string.i18n_keyboard_75eb76)
                Kb.Backslash -> AppStrings.get(R.string.i18n_keyboard_0046e9)
                Kb.Semicolon -> AppStrings.get(R.string.i18n_keyboard_a77d53)
                Kb.Apostrophe -> AppStrings.get(R.string.i18n_keyboard_c15dcd)
                Kb.Comma -> AppStrings.get(R.string.i18n_keyboard_6adcde)
                Kb.Dot -> AppStrings.get(R.string.i18n_keyboard_41fe99)
                Kb.Slash -> AppStrings.get(R.string.i18n_keyboard_072e9b)
                Kb.Grave -> AppStrings.get(R.string.i18n_keyboard_06d5f0)
                Kb.F1 -> AppStrings.get(R.string.i18n_keyboard_f1)
                Kb.F2 -> AppStrings.get(R.string.i18n_keyboard_f2)
                Kb.F3 -> AppStrings.get(R.string.i18n_keyboard_f3)
                Kb.F4 -> AppStrings.get(R.string.i18n_keyboard_f4)
                Kb.F5 -> AppStrings.get(R.string.i18n_keyboard_f5)
                Kb.F6 -> AppStrings.get(R.string.i18n_keyboard_f6)
                Kb.F7 -> AppStrings.get(R.string.i18n_keyboard_f7)
                Kb.F8 -> AppStrings.get(R.string.i18n_keyboard_f8)
                Kb.F9 -> AppStrings.get(R.string.i18n_keyboard_f9)
                Kb.F10 -> AppStrings.get(R.string.i18n_keyboard_f10)
                Kb.F11 -> AppStrings.get(R.string.i18n_keyboard_f11)
                Kb.F12 -> AppStrings.get(R.string.i18n_keyboard_f12)
                Kb.ArrowUp -> AppStrings.get(R.string.i18n_keyboard_07bb03)
                Kb.ArrowDown -> AppStrings.get(R.string.i18n_keyboard_7484ad)
                Kb.ArrowLeft -> AppStrings.get(R.string.i18n_keyboard_d4a2fd)
                Kb.ArrowRight -> AppStrings.get(R.string.i18n_keyboard_e013ce)
                else -> AppStrings.get(R.string.i18n_keyboard_key_0, kbCode)
            }
        }
        return when (bit) {
            GamepadState.A -> AppStrings.get(R.string.i18n_gamepad_a)
            GamepadState.B -> AppStrings.get(R.string.i18n_gamepad_b)
            GamepadState.X -> AppStrings.get(R.string.i18n_gamepad_x)
            GamepadState.Y -> AppStrings.get(R.string.i18n_gamepad_y)
            GamepadState.LB -> AppStrings.get(R.string.i18n_gamepad_lb)
            GamepadState.RB -> AppStrings.get(R.string.i18n_gamepad_rb)
            GamepadState.LT -> AppStrings.get(R.string.i18n_gamepad_lt)
            GamepadState.RT -> AppStrings.get(R.string.i18n_gamepad_rt)
            GamepadState.SELECT -> AppStrings.get(R.string.i18n_gamepad_select)
            GamepadState.START -> AppStrings.get(R.string.i18n_gamepad_menu)
            GamepadState.L3 -> AppStrings.get(R.string.i18n_gamepad_left_stick_click)
            GamepadState.R3 -> AppStrings.get(R.string.i18n_gamepad_right_stick_click)
            GamepadState.HOME -> AppStrings.get(R.string.i18n_gamepad_home)
            GamepadState.TOUCHPAD_CLICK -> AppStrings.get(R.string.i18n_gamepad_share)
            GamepadState.DPAD_BIT_UP -> AppStrings.get(R.string.i18n_up_3f99c7)
            GamepadState.DPAD_BIT_DOWN -> AppStrings.get(R.string.i18n_down_c761f5)
            GamepadState.DPAD_BIT_LEFT -> AppStrings.get(R.string.i18n_left_3e0a82)
            GamepadState.DPAD_BIT_RIGHT -> AppStrings.get(R.string.i18n_right_b45922)
            GamepadState.MIC_MUTE -> AppStrings.get(R.string.i18n_mic_mute)
            GamepadState.MOUSE_LMB -> AppStrings.get(R.string.i18n_mouse_lmb)
            GamepadState.MOUSE_RMB -> AppStrings.get(R.string.i18n_mouse_rmb)
            GamepadState.MOUSE_MMB -> AppStrings.get(R.string.i18n_mouse_mmb)
            GamepadState.MOUSE_BACK -> AppStrings.get(R.string.i18n_mouse_back)
            GamepadState.MOUSE_FORWARD -> AppStrings.get(R.string.i18n_mouse_forward)
            else -> AppStrings.get(R.string.i18n_bit_0, bit)
        }
    }

    fun getKeyboardPreviewText(kbKeyCode: Int, shift: Boolean = false): String {
        if (shift) {
            when (kbKeyCode) {
                Kb.Key1 -> return "!"
                Kb.Key2 -> return "@"
                Kb.Key3 -> return "#"
                Kb.Key4 -> return "$"
                Kb.Key5 -> return "%"
                Kb.Key6 -> return "^"
                Kb.Key7 -> return "&"
                Kb.Key8 -> return "*"
                Kb.Key9 -> return "("
                Kb.Key0 -> return ")"
                Kb.Minus -> return "_"
                Kb.Equal -> return "+"
                Kb.LBracket -> return "{"
                Kb.RBracket -> return "}"
                Kb.Backslash -> return "|"
                Kb.Semicolon -> return ":"
                Kb.Apostrophe -> return "\""
                Kb.Comma -> return "<"
                Kb.Dot -> return ">"
                Kb.Slash -> return "?"
                Kb.Grave -> return "~"
            }
        }
        return when (kbKeyCode) {
            Kb.LCtrl -> "LCtrl"; Kb.LShift -> "LShift"; Kb.LAlt -> "LAlt"; Kb.LGui -> "Win"
            Kb.RCtrl -> "RCtrl"; Kb.RShift -> "RShift"; Kb.RAlt -> "AltGr"; Kb.RGui -> "RWin"
            Kb.KeyQ -> "Q"; Kb.KeyW -> "W"; Kb.KeyE -> "E"; Kb.KeyR -> "R"; Kb.KeyT -> "T"
            Kb.KeyY -> "Y"; Kb.KeyU -> "U"; Kb.KeyI -> "I"; Kb.KeyO -> "O"; Kb.KeyP -> "P"
            Kb.KeyA -> "A"; Kb.KeyS -> "S"; Kb.KeyD -> "D"; Kb.KeyF -> "F"; Kb.KeyG -> "G"
            Kb.KeyH -> "H"; Kb.KeyJ -> "J"; Kb.KeyK -> "K"; Kb.KeyL -> "L"
            Kb.KeyZ -> "Z"; Kb.KeyX -> "X"; Kb.KeyC -> "C"; Kb.KeyV -> "V"; Kb.KeyB -> "B"
            Kb.KeyN -> "N"; Kb.KeyM -> "M"
            Kb.Key1 -> "1"; Kb.Key2 -> "2"; Kb.Key3 -> "3"; Kb.Key4 -> "4"; Kb.Key5 -> "5"
            Kb.Key6 -> "6"; Kb.Key7 -> "7"; Kb.Key8 -> "8"; Kb.Key9 -> "9"; Kb.Key0 -> "0"
            Kb.Space -> "Space"; Kb.Enter -> "Enter"; Kb.Backspace -> "Bksp"; Kb.Tab -> "Tab"
            Kb.CapsLock -> "Caps"; Kb.Esc -> "Esc"; Kb.Delete -> "Del"; Kb.Menu -> "Menu"
            Kb.Minus -> "-"; Kb.Equal -> "="; Kb.LBracket -> "["; Kb.RBracket -> "]"
            Kb.Backslash -> "\\"; Kb.Semicolon -> ";"; Kb.Apostrophe -> "'"; Kb.Comma -> ","
            Kb.Dot -> "."; Kb.Slash -> "/"; Kb.Grave -> "`"
            Kb.F1 -> "F1"; Kb.F2 -> "F2"; Kb.F3 -> "F3"; Kb.F4 -> "F4"; Kb.F5 -> "F5"
            Kb.F6 -> "F6"; Kb.F7 -> "F7"; Kb.F8 -> "F8"; Kb.F9 -> "F9"; Kb.F10 -> "F10"
            Kb.F11 -> "F11"; Kb.F12 -> "F12"
            Kb.ArrowUp -> "↑"; Kb.ArrowDown -> "↓"; Kb.ArrowLeft -> "←"; Kb.ArrowRight -> "→"
            else -> "Key"
        }
    }
}

internal data class CtrlEntry(
    val baseId: String, @StringRes val nameRes: Int, val icon: Int,
    val bgRes: Int = R.drawable.button_circle,
    val isJoystick: Boolean = false,
    val isTouchpad: Boolean = false,
    val isMousepad: Boolean = false,
    val isDpad: Boolean = false,
    val isTrigger: Boolean = false,
    val isDpadPad: Boolean = false,
    val isKeypad: Boolean = false,
    val isKeyboard: Boolean = false,
    val keyboardKeyCode: Int = 0,
    val useImageButton: Boolean = false,
    val isCustom: Boolean = false,
    val isMacro: Boolean = false,
    val bit: Int = 0,
    val w: Int = 10, val h: Int = 10,
    val lockAspect: Boolean = false,
)

internal val ctrlEntryBitMap: Map<String, Int> = listOf(
    "btnA" to GamepadState.A, "btnB" to GamepadState.B,
    "btnX" to GamepadState.X, "btnY" to GamepadState.Y,
    "btnLB" to GamepadState.LB, "btnRB" to GamepadState.RB,
    "btnLT" to GamepadState.LT, "btnRT" to GamepadState.RT,
    "btnLS" to GamepadState.L3, "btnRS" to GamepadState.R3,
    "btnSelect" to GamepadState.SELECT, "btnHome" to GamepadState.HOME,
    "btnMenu" to GamepadState.START, "btnShare" to GamepadState.TOUCHPAD_CLICK,
    "btnMic" to GamepadState.MIC_MUTE,
    "btnMouseLMB" to GamepadState.MOUSE_LMB,
    "btnMouseRMB" to GamepadState.MOUSE_RMB,
    "btnMouseMMB" to GamepadState.MOUSE_MMB,
    "btnMouseBack" to GamepadState.MOUSE_BACK,
    "btnMouseForward" to GamepadState.MOUSE_FORWARD,
    "btnDpadUp" to GamepadState.DPAD_BIT_UP, "btnDpadDown" to GamepadState.DPAD_BIT_DOWN,
    "btnDpadLeft" to GamepadState.DPAD_BIT_LEFT, "btnDpadRight" to GamepadState.DPAD_BIT_RIGHT,
).toMap()

internal val allControls = listOf(
    CtrlEntry("btnDpadUp", R.string.i18n_up_3f99c7, R.drawable.ic_arrow_up, isDpad = true, useImageButton = true, bit = GamepadState.DPAD_UP, lockAspect = true),
    CtrlEntry("btnDpadDown", R.string.i18n_down_c761f5, R.drawable.ic_arrow_down, isDpad = true, useImageButton = true, bit = GamepadState.DPAD_DOWN, lockAspect = true),
    CtrlEntry("btnDpadLeft", R.string.i18n_left_3e0a82, R.drawable.ic_arrow_left, isDpad = true, useImageButton = true, bit = GamepadState.DPAD_LEFT, lockAspect = true),
    CtrlEntry("btnDpadRight", R.string.i18n_right_b45922, R.drawable.ic_arrow_right, isDpad = true, useImageButton = true, bit = GamepadState.DPAD_RIGHT, lockAspect = true),
    CtrlEntry("dpadPad", R.string.i18n_integrated_d_pad, R.drawable.ic_dpad_pad, isDpadPad = true, w = 17, h = 17, lockAspect = true),
    CtrlEntry("btnA", R.string.i18n_gamepad_a, R.drawable.btn_ps_cross, bit = GamepadState.A, lockAspect = true),
    CtrlEntry("btnB", R.string.i18n_gamepad_b, R.drawable.btn_ps_circle, bit = GamepadState.B, lockAspect = true),
    CtrlEntry("btnX", R.string.i18n_gamepad_x, R.drawable.btn_ps_square, bit = GamepadState.X, lockAspect = true),
    CtrlEntry("btnY", R.string.i18n_gamepad_y, R.drawable.btn_ps_triangle, bit = GamepadState.Y, lockAspect = true),
    CtrlEntry("btnLB", R.string.i18n_gamepad_lb, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.LB, w = 14, h = 8, lockAspect = false),
    CtrlEntry("btnRB", R.string.i18n_gamepad_rb, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.RB, w = 14, h = 8, lockAspect = false),
    CtrlEntry("btnLT", R.string.i18n_gamepad_lt, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, isTrigger = true, bit = GamepadState.LT, w = 14, h = 8, lockAspect = false),
    CtrlEntry("btnRT", R.string.i18n_gamepad_rt, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, isTrigger = true, bit = GamepadState.RT, w = 14, h = 8, lockAspect = false),
    CtrlEntry("leftJoystick", R.string.i18n_gamepad_left_stick, R.drawable.joystick_outer, isJoystick = true, w = 17, h = 17, lockAspect = true),
    CtrlEntry("rightJoystick", R.string.i18n_gamepad_right_stick, R.drawable.joystick_outer, isJoystick = true, w = 17, h = 17, lockAspect = true),
    CtrlEntry("touchpad", R.string.i18n_touchpad_gamepad, R.drawable.center_rect, isTouchpad = true, w = 34, h = 22, lockAspect = false),
    CtrlEntry("mousepad", R.string.i18n_touchpad_mouse, R.drawable.center_rect, isMousepad = true, w = 34, h = 22, lockAspect = false),
    CtrlEntry("btnShare", R.string.i18n_gamepad_share, R.drawable.btn_touchpad, R.drawable.btn_touchpad, bit = GamepadState.TOUCHPAD_CLICK, w = 9, h = 9, lockAspect = true),
    CtrlEntry("btnLS", R.string.i18n_gamepad_left_stick_click, R.drawable.btn_ls, R.drawable.btn_ls, bit = GamepadState.L3, w = 9, h = 9, lockAspect = true),
    CtrlEntry("btnRS", R.string.i18n_gamepad_right_stick_click, R.drawable.btn_rs, R.drawable.btn_rs, bit = GamepadState.R3, w = 9, h = 9, lockAspect = true),
    CtrlEntry("btnSelect", R.string.i18n_gamepad_select, R.drawable.btn_select_xbox, bit = GamepadState.SELECT, w = 9, h = 9, lockAspect = true),
    CtrlEntry("btnHome", R.string.i18n_gamepad_home, R.drawable.ic_home, useImageButton = true, bit = GamepadState.HOME, w = 9, h = 9, lockAspect = true),
    CtrlEntry("btnMenu", R.string.i18n_gamepad_menu, R.drawable.btn_menu_xbox, bit = GamepadState.START, w = 9, h = 9, lockAspect = true),
    CtrlEntry("btnCustomCircle", R.string.i18n_custom_circle, R.drawable.button_circle, isCustom = true, lockAspect = true),
    CtrlEntry("btnCustomRect", R.string.i18n_custom_rectangle, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, w = 14, h = 8, lockAspect = false, isCustom = true),
    CtrlEntry("btnMacroCircle", R.string.i18n_macro_button_circle, R.drawable.button_circle, isCustom = true, isMacro = true, lockAspect = true),
    CtrlEntry("btnMacroRect", R.string.i18n_macro_button_rect, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, w = 14, h = 8, lockAspect = false, isCustom = true, isMacro = true),
    CtrlEntry("customKeypad", R.string.i18n_custom_keypad, R.drawable.ic_custom_keypad, isKeypad = true, w = 17, h = 17, lockAspect = true),
    CtrlEntry("btnMic", R.string.i18n_mic_mute, R.drawable.ic_mic, useImageButton = true, bit = GamepadState.MIC_MUTE, w = 9, h = 9, lockAspect = true),

    // ── Mouse keys ──
    CtrlEntry("btnMouseLMB", R.string.i18n_mouse_lmb, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.MOUSE_LMB, w = 9, h = 9, lockAspect = false),
    CtrlEntry("btnMouseRMB", R.string.i18n_mouse_rmb, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.MOUSE_RMB, w = 9, h = 9, lockAspect = false),
    CtrlEntry("btnMouseMMB", R.string.i18n_mouse_mmb, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.MOUSE_MMB, w = 9, h = 9, lockAspect = false),
    CtrlEntry("btnMouseBack", R.string.i18n_mouse_back, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.MOUSE_BACK, w = 9, h = 9, lockAspect = false),
    CtrlEntry("btnMouseForward", R.string.i18n_mouse_forward, R.drawable.button_rounded_rect, R.drawable.button_rounded_rect, bit = GamepadState.MOUSE_FORWARD, w = 9, h = 9, lockAspect = false),
    
    // ── Keyboard keys ──
    // Modifiers
    CtrlEntry("kbLCtrl", R.string.i18n_keyboard_left_ctrl, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.LCtrl),
    CtrlEntry("kbLShift", R.string.i18n_keyboard_left_shift, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.LShift),
    CtrlEntry("kbLAlt", R.string.i18n_keyboard_left_alt, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.LAlt),
    CtrlEntry("kbLWin", R.string.i18n_keyboard_win, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.LGui),
    CtrlEntry("kbRCtrl", R.string.i18n_keyboard_right_ctrl, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.RCtrl),
    CtrlEntry("kbRShift", R.string.i18n_keyboard_right_shift, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.RShift),
    CtrlEntry("kbRAlt", R.string.i18n_keyboard_altgr, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.RAlt),
    CtrlEntry("kbRGui", R.string.i18n_keyboard_right_win, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.RGui),
    // Letters row 1
    CtrlEntry("kbQ", R.string.i18n_keyboard_q, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyQ),
    CtrlEntry("kbW", R.string.i18n_keyboard_w, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyW),
    CtrlEntry("kbE", R.string.i18n_keyboard_e, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyE),
    CtrlEntry("kbR", R.string.i18n_keyboard_r, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyR),
    CtrlEntry("kbT", R.string.i18n_keyboard_t, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyT),
    CtrlEntry("kbY", R.string.i18n_keyboard_y, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyY),
    CtrlEntry("kbU", R.string.i18n_keyboard_u, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyU),
    CtrlEntry("kbI", R.string.i18n_keyboard_i, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyI),
    CtrlEntry("kbO", R.string.i18n_keyboard_o, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyO),
    CtrlEntry("kbP", R.string.i18n_keyboard_p, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyP),
    // Letters row 2
    CtrlEntry("kbA", R.string.i18n_keyboard_a, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyA),
    CtrlEntry("kbS", R.string.i18n_keyboard_s, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyS),
    CtrlEntry("kbD", R.string.i18n_keyboard_d, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyD),
    CtrlEntry("kbF", R.string.i18n_keyboard_f, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyF),
    CtrlEntry("kbG", R.string.i18n_keyboard_g, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyG),
    CtrlEntry("kbH", R.string.i18n_keyboard_h, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyH),
    CtrlEntry("kbJ", R.string.i18n_keyboard_j, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyJ),
    CtrlEntry("kbK", R.string.i18n_keyboard_k, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyK),
    CtrlEntry("kbL", R.string.i18n_keyboard_l, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyL),
    // Letters row 3
    CtrlEntry("kbZ", R.string.i18n_keyboard_z, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyZ),
    CtrlEntry("kbX", R.string.i18n_keyboard_x, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyX),
    CtrlEntry("kbC", R.string.i18n_keyboard_c, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyC),
    CtrlEntry("kbV", R.string.i18n_keyboard_v, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyV),
    CtrlEntry("kbB", R.string.i18n_keyboard_b, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyB),
    CtrlEntry("kbN", R.string.i18n_keyboard_n, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyN),
    CtrlEntry("kbM", R.string.i18n_keyboard_m, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.KeyM),
    // Numbers
    CtrlEntry("kb1", R.string.i18n_keyboard_1, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key1),
    CtrlEntry("kb2", R.string.i18n_keyboard_2, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key2),
    CtrlEntry("kb3", R.string.i18n_keyboard_3, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key3),
    CtrlEntry("kb4", R.string.i18n_keyboard_4, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key4),
    CtrlEntry("kb5", R.string.i18n_keyboard_5, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key5),
    CtrlEntry("kb6", R.string.i18n_keyboard_6, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key6),
    CtrlEntry("kb7", R.string.i18n_keyboard_7, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key7),
    CtrlEntry("kb8", R.string.i18n_keyboard_8, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key8),
    CtrlEntry("kb9", R.string.i18n_keyboard_9, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key9),
    CtrlEntry("kb0", R.string.i18n_keyboard_0, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Key0),
    // Navigation
    CtrlEntry("kbSpace", R.string.i18n_keyboard_space, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Space, w = 14, h = 8),
    CtrlEntry("kbEnter", R.string.i18n_keyboard_enter, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Enter, w = 9, h = 8),
    CtrlEntry("kbBackspace", R.string.i18n_keyboard_backspace, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Backspace, w = 9, h = 8),
    CtrlEntry("kbTab", R.string.i18n_keyboard_tab, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Tab, w = 8, h = 8),
    CtrlEntry("kbCaps", R.string.i18n_keyboard_caps_lock, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.CapsLock, w = 9, h = 8),
    CtrlEntry("kbEsc", R.string.i18n_keyboard_esc, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Esc),
    CtrlEntry("kbDelete", R.string.i18n_keyboard_delete, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Delete),
    CtrlEntry("kbMenu", R.string.i18n_keyboard_menu, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Menu),
    // Symbols
    CtrlEntry("kbMinus", R.string.i18n_keyboard_743bab, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Minus),
    CtrlEntry("kbEqual", R.string.i18n_keyboard_ea7f6d, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Equal),
    CtrlEntry("kbLBracket", R.string.i18n_keyboard_47e933, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.LBracket),
    CtrlEntry("kbRBracket", R.string.i18n_keyboard_75eb76, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.RBracket),
    CtrlEntry("kbBackslash", R.string.i18n_keyboard_0046e9, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Backslash),
    CtrlEntry("kbSemicolon", R.string.i18n_keyboard_a77d53, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Semicolon),
    CtrlEntry("kbApostrophe", R.string.i18n_keyboard_c15dcd, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Apostrophe),
    CtrlEntry("kbComma", R.string.i18n_keyboard_6adcde, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Comma),
    CtrlEntry("kbDot", R.string.i18n_keyboard_41fe99, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Dot),
    CtrlEntry("kbSlash", R.string.i18n_keyboard_072e9b, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Slash),
    CtrlEntry("kbGrave", R.string.i18n_keyboard_06d5f0, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.Grave),
    // Function keys
    CtrlEntry("kbF1", R.string.i18n_keyboard_f1, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F1),
    CtrlEntry("kbF2", R.string.i18n_keyboard_f2, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F2),
    CtrlEntry("kbF3", R.string.i18n_keyboard_f3, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F3),
    CtrlEntry("kbF4", R.string.i18n_keyboard_f4, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F4),
    CtrlEntry("kbF5", R.string.i18n_keyboard_f5, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F5),
    CtrlEntry("kbF6", R.string.i18n_keyboard_f6, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F6),
    CtrlEntry("kbF7", R.string.i18n_keyboard_f7, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F7),
    CtrlEntry("kbF8", R.string.i18n_keyboard_f8, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F8),
    CtrlEntry("kbF9", R.string.i18n_keyboard_f9, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F9),
    CtrlEntry("kbF10", R.string.i18n_keyboard_f10, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F10),
    CtrlEntry("kbF11", R.string.i18n_keyboard_f11, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F11),
    CtrlEntry("kbF12", R.string.i18n_keyboard_f12, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.F12),
    // Arrow keys
    CtrlEntry("kbArrowUp", R.string.i18n_keyboard_07bb03, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.ArrowUp),
    CtrlEntry("kbArrowDown", R.string.i18n_keyboard_7484ad, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.ArrowDown),
    CtrlEntry("kbArrowLeft", R.string.i18n_keyboard_d4a2fd, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.ArrowLeft),
    CtrlEntry("kbArrowRight", R.string.i18n_keyboard_e013ce, R.drawable.button_rounded_rect, isKeyboard = true, keyboardKeyCode = Kb.ArrowRight),
)

// Keep custom button text vertically centered even when the button is shrunk:
// drop the default Button theme padding/font padding and let the text auto-shrink to fit.
internal fun TextView.enableAutoFitButtonText(maxSizeSp: Float, minSizeSp: Float = maxSizeSp * 0.25f) {
    includeFontPadding = false
    setPadding(0, 0, 0, 0)
    minWidth = 0
    minHeight = 0
    maxLines = 1
    val scaled = resources.displayMetrics.density
    val maxPx = (maxSizeSp * scaled).toInt().coerceAtLeast(2)
    val minPx = (minSizeSp * scaled).toInt().coerceAtLeast(1)
    setAutoSizeTextTypeUniformWithConfiguration(minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX)
}

// Re-cap the auto-fit text to at most maxSizePx (does not touch padding, which is
// managed separately so layout can re-apply it on size changes).
internal fun TextView.applyContentSizeCap(maxSizePx: Int, minSizeSp: Float = 4f) {
    includeFontPadding = false
    minWidth = 0
    minHeight = 0
    maxLines = 1
    val scaled = resources.displayMetrics.density
    val maxPx = maxSizePx.coerceAtLeast(3)
    val minPx = (minSizeSp * scaled).toInt().coerceIn(1, maxPx - 1)
    setAutoSizeTextTypeUniformWithConfiguration(minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX)
}

// ── Gamepad Layout Listener ────────────────────────────────

internal fun MainActivity.setupGamepadLayoutListener() {
    val a = this
    gamepadLayout.listener = object : GamepadLayout.GamepadLayoutListener {
        override fun onButtonSelected(buttonId: String?) {
            a.viewModel.setSelectedButtonId(buttonId)
            val selectedIds = a.gamepadLayout.selectedButtonIds
            if (a.floatingEditor.showingGlobalSettings) {
                a.floatingEditor.clearParameters()
            } else if (selectedIds.size > 1) {
                a.floatingEditor.showMultiSelection(selectedIds.size)
            } else if (buttonId != null) {
                val pos = a.gamepadLayout.currentButtons.find { it.id == buttonId }
                if (pos != null) {
                    a.floatingEditor.showParametersAnimated(buttonId, pos)
                }
            } else {
                a.floatingEditor.clearParametersAnimated()
            }
        }

        override fun onOverlapSelectionRequest(candidateIds: List<String>, x: Float, y: Float) {
            a.showOverlapSelectionPicker(candidateIds, x, y)
        }

        override fun onEditModeChanged(isEditMode: Boolean) {
            if (!isEditMode) a.dismissOverlapSelectionPicker()
            if (isEditMode) {
                a.viewModel.externalKeyboard.releaseAll()
                a.viewModel.clearAllKeyBlocks()
            }
            a.externalMouseController.updateCapture()
            if (isEditMode) {
                a.floatingEditor.showAnimated()
                a.floatingEditor.restoreFromSettings(a.viewModel.settings.value)
            } else {
                a.floatingEditor.hideAnimated()
            }
        }

        override fun onTouchpadEvent(
            x: Float, y: Float,
            touches: List<FloatArray>,
            touchpadTouch: Boolean, touchpadClick: Boolean
        ) {
            val touchPoints = touches.map { arr ->
                com.zyz4.gkme.model.TouchPoint(id = arr[0].toInt(),
                    x = (arr[1] * 1919).toInt().coerceIn(0, 1919),
                    y = (arr[2] * 942).toInt().coerceIn(0, 942),
                    active = arr.size > 3 && arr[3] > 0.5f)
            }
            a.physicalControllerHandler.setCapturedTouchpadState(x, y, touchPoints, touchpadTouch, touchpadClick)
            a.syncPhysicalControllerState()
        }
    }

    a.physicalControllerHandler.onPointerCaptureNeeded = { enabled ->
        val needCapture = enabled
        a.pointerCaptureNeeded = needCapture
        a.physicalControllerHandler.isPointerCaptureActive = enabled
        a.externalMouseController.updateCapture()
    }

    // Set up mouse mode: when mousepad control exists in the layout, route captured pointer events
    // through MouseInputDispatcher and send reports via Bluetooth HID Report ID 2.
    a.gamepadLayout.onCapturedMouseReport = { dx, dy, wheelV, wheelH, buttonDown, buttonUp, _, _ ->
        val s = a.viewModel.settings.value
        if (s.connectionMode != com.zyz4.gkme.model.ConnectionMode.BLUETOOTH) {
            ByteArray(0)
        } else {
            val mp = a.gamepadLayout.currentButtons.find { it.id.startsWith("mousepad") }
            val v = if (mp?.invertScrollV == true) (-wheelV).toShort() else wheelV
            val h = if (mp?.invertScrollH == true) wheelH else (-wheelH).toShort()
            val btn = (buttonDown.toInt() and 0x03) or (buttonUp.toInt() and 0xFC)
            a.viewModel.connectionManager.sendMouseReport(
                button = btn.toByte(),
                dx = dx,
                dy = dy,
                wheel = v,
                hWheel = h,
            )
            ByteArray(4)
        }
    }
}

// ── Gamepad ──────────────────────────────────────────────

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.createSettingsButtonView(): View {
    val a = this
    val view = ImageButton(a).apply {
        id = View.generateViewId()
        tag = GamepadLayout.SETTINGS_BUTTON_ID
        setBackgroundResource(R.drawable.bg_small_btn)
        setImageResource(R.drawable.ic_settings)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(
            (8f * a.resources.displayMetrics.density).toInt(),
            (8f * a.resources.displayMetrics.density).toInt(),
            (8f * a.resources.displayMetrics.density).toInt(),
            (8f * a.resources.displayMetrics.density).toInt()
        )
        contentDescription = "Settings"
        setOnClickListener { a.showSettings() }
    }
    a.attachSettingsButtonWheel(view)
    a.gamepadLayout.addView(view)
    return view
}



@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupTouchHandler(
    view: View,
    bit: Int,
    isDpad: Boolean,
    isTrigger: Boolean,
    isJoystick: Boolean,
) {
    val a = this
    if (view is com.zyz4.gkme.view.LinearTriggerView) return

    when {
        isDpad -> view.setOnTouchListener { v, e ->
            when (e.action) {
                // onDpad 内部已经触发按下/松开振动，这里不能再调用一次，否则会重复振动。
                MotionEvent.ACTION_DOWN -> { v.setControlPressed(true); v.performClick(); a.viewModel.onDpad(bit, true); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.setControlPressed(false)
                    a.viewModel.onDpad(bit, false)
                    a.autoHoldController.releaseOutputs(listOf(AutoHoldTokens.bit(bit)))
                    true
                }
                else -> true
            }
        }
        isTrigger -> {
            val analogFn: (Int) -> Unit = if (bit == GamepadState.LT) a.viewModel::onLeftTrigger else a.viewModel::onRightTrigger
            val tokens = listOf(AutoHoldTokens.bit(bit))
            var latched = false
            var releasedOnDown = false
            view.setOnTouchListener { v, e ->
                val viewId = v.tag as? String ?: ""
                val holdEnabled = a.gamepadLayout.currentButtons.find { it.id == viewId }?.autoHold == true
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.performClick()
                        if (latched) {
                            latched = false
                            a.autoHoldController.release(viewId)
                            releasedOnDown = true
                            v.setControlPressed(false)
                            a.viewModel.onButtonUp(bit)
                            a.viewModel.triggerHapticRelease()
                            analogFn(0)
                            a.autoHoldController.releaseOutputs(tokens)
                        } else {
                            releasedOnDown = false
                            latched = holdEnabled
                            v.setControlPressed(true)
                            if (latched) {
                                a.autoHoldController.hold(viewId, tokens) {
                                    // 同键值的普通控件已松开该输出：只同步锁存/行程，不重复上报。
                                    latched = false
                                    v.setControlPressed(false)
                                    analogFn(0)
                                }
                            }
                            a.viewModel.onButtonDown(bit)
                            a.viewModel.triggerHapticPress()
                            analogFn(255)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (releasedOnDown) {
                            releasedOnDown = false
                        } else if (!latched) {
                            v.setControlPressed(false)
                            a.viewModel.onButtonUp(bit)
                            a.viewModel.triggerHapticRelease()
                            analogFn(0)
                            a.autoHoldController.releaseOutputs(tokens)
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        !isJoystick -> {
            val id = view.tag as? String
            val curPos = id?.let { a.gamepadLayout.currentButtons.find { it.id == id } }
            val holdEnabled = curPos?.autoHold == true
            val gyroActivate = curPos?.gyroActivate == true
            val tracker = ButtonTracker(a.autoHoldController) {
                if (bit != 0) listOf(AutoHoldTokens.bit(bit)) else emptyList()
            }
            val handler = object : ButtonEventHandler {
                override fun onPress(viewId: String, bit: Int) {
                    a.viewModel.triggerHapticPress()
                    if (bit != 0) a.viewModel.onButtonDown(bit)
                }
                override fun onRelease(viewId: String, bit: Int) {
                    a.viewModel.triggerHapticRelease()
                    if (bit != 0) a.viewModel.onButtonUp(bit)
                }
                override fun onGyroActivateDown(viewId: String) {
                    if (gyroActivate) a.viewModel.onGyroActivateButtonDown()
                }
                override fun onGyroActivateUp(viewId: String) {
                    if (gyroActivate) a.viewModel.onGyroActivateButtonUp()
                }
            }
            view.setOnTouchListener { v, e ->
                val viewId = v.tag as? String ?: ""
                tracker.feed(e, v, viewId, bit, holdEnabled, gyroActivate, handler)
            }
        }
    }
}


@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.createDpadPadView(id: String): DpadPadView {
    val a = this
    return DpadPadView(a).apply {
        this.id = View.generateViewId(); tag = id
        a.setupDpadPadTouch(this)
    }
}

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupDpadPadTouch(view: DpadPadView) {
    val a = this
    val id = view.tag as String
    val pos = a.gamepadLayout.currentButtons.find { it.id == id }
    view.centerShape = pos?.centerShape ?: CenterShape.SQUARE
    view.centerSizePercent = pos?.let { ButtonPosition.centerSizeOf(it) }
        ?: ButtonPosition.DPAD_PAD_CENTER_SIZE_DEFAULT
    view.onDpadChange = { released, pressed ->
        a.viewModel.updateDpad(pressed, released)
    }
    view.onLift = {
        a.viewModel.updateDpadRelease()
    }
    view.onGyroActivateDown = {
        val curPos = a.gamepadLayout.currentButtons.find { it.id == id }
        if (curPos?.gyroActivate == true) {
            a.viewModel.onGyroActivateButtonDown()
        }
    }
    view.onGyroActivateUp = {
        val curPos = a.gamepadLayout.currentButtons.find { it.id == id }
        if (curPos?.gyroActivate == true) {
            a.viewModel.onGyroActivateButtonUp()
        }
    }
}
@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.createCustomKeypadView(id: String): CustomKeypadView {
    val a = this
    val pos = a.gamepadLayout.currentButtons.find { it.id == id }
    return CustomKeypadView(a).apply {
        this.id = View.generateViewId(); tag = id
        a.setupCustomKeypadTouch(this, pos)
    }
}

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupCustomKeypadTouch(view: CustomKeypadView, initialPos: ButtonPosition?) {
    val a = this
    fun findKeypadPos(): ButtonPosition? = a.gamepadLayout.currentButtons.find { it.id == view.tag }
    view.onRegionPress = { region ->
        val pos = findKeypadPos()
        if (pos != null) {
            val bits = ButtonPosition.keypadBitsOf(pos).getOrNull(region).orEmpty()
            a.viewModel.onCustomButtonDown(
                "keypad:${pos.id}#$region",
                bits,
                ButtonPosition.keypadComboTimingOf(pos, region),
                ButtonPosition.keypadComboIntervalOf(pos, region),
            )
        }
    }
    view.onRegionRelease = { region ->
        val pos = findKeypadPos()
        if (pos != null) {
            val bits = ButtonPosition.keypadBitsOf(pos).getOrNull(region).orEmpty()
            a.viewModel.onCustomButtonUp(
                "keypad:${pos.id}#$region",
                bits,
                ButtonPosition.keypadComboTimingOf(pos, region),
                ButtonPosition.keypadComboIntervalOf(pos, region),
            )
        }
    }
    val posForView = findKeypadPos() ?: initialPos
    view.eightWay = posForView?.keypadEightWay == true
    view.centerShape = posForView?.centerShape ?: CenterShape.SQUARE
    view.centerSizePercent = posForView?.let { ButtonPosition.centerSizeOf(it) }
        ?: ButtonPosition.KEYPAD_CENTER_SIZE_DEFAULT_FOUR
    val kpBits = posForView?.let { ButtonPosition.keypadBitsOf(it) } ?: listOf()
    view.validDirs = ButtonPosition.keypadDirectionIndices(view.eightWay)
        .filter { kpBits.getOrNull(it)?.isNotEmpty() == true }
        .toSet()
}

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupTouchpadView(tp: FrameLayout) {
    val a = this
    val handler = Handler(Looper.getMainLooper())
    var firstTapTime = 0L; var firstTapX = 0f; var firstTapY = 0f
    var isDoubleClick = false
    var wasDoubleClickUp = false
    val density = resources.displayMetrics.density
    val doubleTapTimeout = Runnable { firstTapTime = 0 }
    val slots = arrayOfNulls<TouchPoint>(10)

    fun mapPoint(px: Float, py: Float): Pair<Int, Int> {
        val btnId = tp.tag as? String ?: return 0 to 0
        val pos = a.gamepadLayout.currentButtons.find { it.id == btnId } ?: return 0 to 0
        val w = tp.measuredWidth.coerceAtLeast(1)
        val h = tp.measuredHeight.coerceAtLeast(1)
        val rotation = pos.rotation
        val nx = px / w
        val ny = py / h
        val (vx, vy) = when (rotation % 360) {
            90 -> Pair(ny, 1f - nx)
            180 -> Pair(1f - nx, 1f - ny)
            270 -> Pair(1f - ny, nx)
            else -> Pair(nx, ny)
        }
        if (pos.followAreaEnabled && pos.followAreaW > 0 && pos.followAreaH > 0) {
            // Extended touch range: the sent coordinate is normalized over the
            // rectangle area instead of the touchpad control itself.
            val cell = a.gamepadLayout.getCellSize()
            if (cell > 0f) {
                val areaL = pos.followAreaX * cell
                val areaT = pos.followAreaY * cell
                val areaW = pos.followAreaW * cell
                val areaH = pos.followAreaH * cell
                val absX = tp.left + vx * w
                val absY = tp.top + vy * h
                val nax = ((absX - areaL) / areaW).coerceIn(0f, 1f)
                val nay = ((absY - areaT) / areaH).coerceIn(0f, 1f)
                return (nax * 1919).toInt().coerceIn(0, 1919) to (nay * 942).toInt().coerceIn(0, 942)
            }
        }
        return (vx * 1919).toInt().coerceIn(0, 1919) to (vy * 942).toInt().coerceIn(0, 942)
    }

    fun emptySlot(): Int {
        for (i in slots.indices) if (slots[i] == null) return i
        return -1
    }

    fun nearestSlot(x: Int, y: Int): Int {
        var best = -1; var bestD = Float.MAX_VALUE
        for (i in slots.indices) {
            val s = slots[i] ?: continue
            val dx = s.x - x; val dy = s.y - y
            val d = (dx * dx + dy * dy).toFloat()
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    fun send() {
        if (isDoubleClick && slots.all { it == null }) {
            tp.isPressed = false; a.viewModel.onButtonUp(GamepadState.TOUCHPAD_CLICK)
            isDoubleClick = false
        }
        a.viewModel.onTouchpadTouches(
            slots.take(2).mapIndexed { i, tp -> tp ?: TouchPoint(id = i, active = false) }
        )
    }

    fun touchpadAlpha(active: Boolean) {
        val id = tp.tag as? String ?: return
        val pos = a.gamepadLayout.currentButtons.find { it.id == id } ?: return
        tp.alpha = (if (active) pos.activeOpacity else pos.idleOpacity).coerceIn(0, 100) / 100f
    }

    var touchpadGyroHeld = false
    val touchpadListener = View.OnTouchListener touchpadListenerLabel@ { v, event ->
        val btnId = v.tag as? String
        val doubleClickEnable = btnId?.let { a.gamepadLayout.currentButtons.find { p -> p.id == it }?.doubleClickEnable } ?: true
        val curPos = btnId?.let { a.gamepadLayout.currentButtons.find { p -> p.id == it } }
        val touchpadGyroActivate = curPos?.gyroActivate == true
        val masked = event.action and MotionEvent.ACTION_MASK

        if (masked == MotionEvent.ACTION_UP) {
            val (sx, sy) = mapPoint(event.getX(0), event.getY(0))
            val slot = nearestSlot(sx, sy)
            if (slot >= 0) slots[slot] = null
            if (touchpadGyroActivate && touchpadGyroHeld) {
                touchpadGyroHeld = false
                a.viewModel.onGyroActivateButtonUp()
            }
            if (slots.all { it == null }) {
                if (isDoubleClick) {
                    v.isPressed = false
                    wasDoubleClickUp = true
                    a.viewModel.onButtonUp(GamepadState.TOUCHPAD_CLICK)
                    a.viewModel.triggerHapticRelease()
                }
                isDoubleClick = false
                touchpadAlpha(false)
            }
            send()
            return@touchpadListenerLabel true
        }

        if (masked == MotionEvent.ACTION_CANCEL) {
            slots.fill(null)
            if (touchpadGyroActivate && touchpadGyroHeld) {
                touchpadGyroHeld = false
                a.viewModel.onGyroActivateButtonUp()
            }
            if (isDoubleClick) {
                v.isPressed = false
                wasDoubleClickUp = true
                a.viewModel.onButtonUp(GamepadState.TOUCHPAD_CLICK)
                a.viewModel.triggerHapticRelease()
            }
            isDoubleClick = false
            touchpadAlpha(false)
            send()
            return@touchpadListenerLabel true
        }

        if (masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_POINTER_DOWN) {
            val idx = if (masked == MotionEvent.ACTION_DOWN) 0 else event.actionIndex
            val (sx, sy) = mapPoint(event.getX(idx), event.getY(idx))
            var slot = emptySlot()
            if (slot < 0) slot = nearestSlot(sx, sy)
            if (slot < 0) slot = if (masked == MotionEvent.ACTION_DOWN) 0 else 1
            if (touchpadGyroActivate && !touchpadGyroHeld) {
                touchpadGyroHeld = true
                a.viewModel.onGyroActivateButtonDown()
            }
            slots[slot] = TouchPoint(id = slot, x = sx, y = sy, active = true)
            touchpadAlpha(true)
            if (masked == MotionEvent.ACTION_DOWN) {
                v.performClick()
                if (wasDoubleClickUp) {
                    wasDoubleClickUp = false
                }
                if (isDoubleClick) {
                } else if (doubleClickEnable) {
                    val now = System.currentTimeMillis()
                    if (now - firstTapTime < 300 && firstTapTime > 0) {
                        val dx = (event.getX(0) - firstTapX) / density
                        val dy = (event.getY(0) - firstTapY) / density
                        val distDp = Math.sqrt((dx * dx + dy * dy).toDouble())
                        if (distDp < 32.0 && slots.count { it != null } < 2) {
                            handler.removeCallbacks(doubleTapTimeout)
                            v.isPressed = true; isDoubleClick = true; firstTapTime = 0
                            a.viewModel.onButtonDown(GamepadState.TOUCHPAD_CLICK)
                            a.viewModel.triggerHapticPress()
                        } else {
                            firstTapTime = now; firstTapX = event.getX(0); firstTapY = event.getY(0); isDoubleClick = false
                            handler.postDelayed(doubleTapTimeout, 300)
                        }
                    } else {
                        firstTapTime = now; firstTapX = event.getX(0); firstTapY = event.getY(0); isDoubleClick = false
                        handler.postDelayed(doubleTapTimeout, 300)
                    }
                }
            }
            send()
            return@touchpadListenerLabel true
        }

        if (masked == MotionEvent.ACTION_POINTER_UP) {
            val idx = event.actionIndex
            val (sx, sy) = mapPoint(event.getX(idx), event.getY(idx))
            val slot = nearestSlot(sx, sy)
            if (slot >= 0) slots[slot] = null
            if (slots.all { it == null }) touchpadAlpha(false)
            send()
            return@touchpadListenerLabel true
        }

        if (masked == MotionEvent.ACTION_MOVE) {
            for (i in 0 until event.pointerCount) {
                val (sx, sy) = mapPoint(event.getX(i), event.getY(i))
                val slot = nearestSlot(sx, sy)
                if (slot >= 0) slots[slot] = slots[slot]!!.copy(x = sx, y = sy)
                else { val e = emptySlot(); if (e >= 0) slots[e] = TouchPoint(id = e, x = sx, y = sy, active = true) }
            }
            send()
            return@touchpadListenerLabel true
        }

        true
    }
    // When connected over Bluetooth, a regular touchpad control simulates a mouse
    // (single-finger move, two-finger scroll, tap = click, etc.) using default
    // sensitivity / scroll-direction settings.
    val mouseListener = a.attachMousepadGestures(tp, useConfig = false)
    tp.setOnTouchListener { v, event ->
        if (a.viewModel.settings.value.connectionMode == com.zyz4.gkme.model.ConnectionMode.BLUETOOTH) {
            mouseListener.onTouch(v, event)
        } else {
            touchpadListener.onTouch(v, event)
        }
    }
}

/**
 * Set up a mousepad control.
 *
 * Uses GestureDetectorCompat on the mousepad View itself
 * (exactly like Mousedroid's GestureHandler on the touchpadSensor View).
 * Works regardless of pointer capture / connection mode.
 *
 * 手势动作由布局中的“触摸板（鼠标）”控件配置（[ButtonPosition] 的
 * singleTapAction / twoFingerTapAction / threeFingerTapAction /
 * doubleTapDragAction / oneFingerSwipeAction / twoFingerSwipeAction /
 * threeFingerSwipeAction），默认值为：
 *   单击             → 左键点击
 *   双指点击         → 右键点击
 *   三指点击         → 中键点击
 *   双击后滑动       → 左键拖拽
 *   单指滑动         → 移动光标
 *   双指滑动         → 滚动
 *   三指滑动         → 滚动
 */
@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupMousepadView(mp: FrameLayout) {
    val gestureListener = attachMousepadGestures(mp, useConfig = true)
    val precisionListener = attachPrecisionTouchpad(mp)
    var precisionWasActive = false
    mp.setOnTouchListener { v, event ->
        val id = mp.tag as? String
        val pos = id?.let { current -> gamepadLayout.currentButtons.find { it.id == current } }
        val usePrecision = pos?.precisionTouchpad == true &&
            viewModel.settings.value.connectionMode != ConnectionMode.BLUETOOTH
        if (usePrecision) {
            precisionWasActive = true
            precisionListener.onTouch(v, event)
        } else {
            // 从精确模式切回手势模式时释放对端仍在按住的触点。
            if (precisionWasActive) {
                precisionWasActive = false
                viewModel.clearPrecisionTouchpad()
            }
            gestureListener.onTouch(v, event)
        }
    }
}

/**
 * Precision-touchpad listener: forwards every finger's absolute position in the
 * Windows Precision Touchpad logical range instead of relative mouse deltas.
 * The host (GKMD's `precision-touchpad` persona) performs cursor motion, taps,
 * scrolling and multi-finger gestures itself.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.attachPrecisionTouchpad(mp: FrameLayout): View.OnTouchListener {
    val a = this

    fun send(event: MotionEvent, include: (Int) -> Boolean) {
        val w = mp.width
        val h = mp.height
        if (w <= 0 || h <= 0) return
        val id = mp.tag as? String
        val rotation = id?.let { current ->
            a.gamepadLayout.currentButtons.find { it.id == current }?.rotation
        } ?: 0
        val contacts = ArrayList<PrecisionTouchpadContact>(event.pointerCount)
        for (i in 0 until event.pointerCount) {
            if (!include(i)) continue
            contacts.add(
                PrecisionTouchpad.contact(
                    id = event.getPointerId(i),
                    nx = event.getX(i) / w,
                    ny = event.getY(i) / h,
                    rotation = rotation,
                )
            )
        }
        a.viewModel.onPrecisionTouchpad(contacts)
    }

    fun endGesture() {
        a.viewModel.onPrecisionTouchpad(emptyList())
        // Precision mode is transparent: the host performs the gestures, so the
        // phone shows no press highlight and gives no haptic feedback.
    }

    return View.OnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> send(event) { true }
            MotionEvent.ACTION_POINTER_DOWN -> send(event) { true }
            MotionEvent.ACTION_MOVE -> send(event) { true }
            // The pointer going up is no longer a contact; report the rest.
            MotionEvent.ACTION_POINTER_UP -> send(event) { it != event.actionIndex }
            MotionEvent.ACTION_UP -> endGesture()
            MotionEvent.ACTION_CANCEL -> endGesture()
        }
        true
    }
}

/**
 * Attach mouse-pad gesture handling to a [FrameLayout] and return the
 * [View.OnTouchListener] to install on it.
 *
 * @param useConfig when true, sensitivity / scroll direction are read from the
 *   layout [ButtonPosition] (dedicated "mousepad" control). When false, default
 *   settings are used — this is how a regular "touchpad" control simulates a
 *   mouse over a Bluetooth connection.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.attachMousepadGestures(mp: FrameLayout, useConfig: Boolean): View.OnTouchListener {
    val a = this
    var activeDragBit = 0           // 鼠标板自身拖拽动作按下的键位（0=无）
    var gestureMaxPointers = 0      // 本次手势中同时按下的最大手指数
    var gestureMoved = false        // 本次手势是否明显移动（区分点击与滑动）
    var lastSingleTapUpTime = 0L    // 上一次单指轻点抬起时刻（双击判定）
    var doubleTapArmed = false      // 第二击已按下，滑动时执行“双击后滑动”动作
    var pendingClickRelease: Runnable? = null  // 单击后延迟释放（可被第二击取消以衔接拖拽）
    var pendingClickBit = 0         // 待释放的单击键位（0=无）
    val HOLD_FOR_DOUBLE_MS = 200L   // 可衔接拖拽时单击的按住时长
    val SCROLL_SENSITIVITY = 0.3f  // 滚动灵敏度默认值（像素 -> 滚轮单位，越小越慢）
    var wheelAccumX = 0f           // 双指滚动的水平/垂直累积量（传统滚动，降灵敏度用）
    var wheelAccumY = 0f
    var cursorAccumX = 0f          // 移动光标的累积量（鼠标灵敏度 <1 时保留小数位移）
    var cursorAccumY = 0f
    var mouseSens = 1f             // 鼠标灵敏度（来自布局配置）
    var mouseAccel = 0f            // 鼠标加速度（来自布局配置，0=无加速度）
    var moveSlop = 4f              // 滑动判定距离（来自布局配置，累计位移超过它才判定为滑动）
    var gestureTravel = 0f         // 本次手势累计位移
    var scrollSens = SCROLL_SENSITIVITY // 滚动灵敏度（来自布局配置）
    var invertScrollV = false      // 反转纵向滚动方向（来自布局配置）
    var invertScrollH = false      // 反转横向滚动方向（来自布局配置）
    // ── 手势动作（来自布局配置，默认值见 MouseGestureAction）──
    var singleTapAction = MouseGestureAction.LEFT_CLICK
    var twoFingerTapAction = MouseGestureAction.RIGHT_CLICK
    var threeFingerTapAction = MouseGestureAction.MIDDLE_CLICK
    var doubleTapDragAction = MouseGestureAction.LEFT_DRAG
    var oneFingerSwipeAction = MouseGestureAction.MOVE_CURSOR
    var twoFingerSwipeAction = MouseGestureAction.SCROLL
    var threeFingerSwipeAction = MouseGestureAction.SCROLL
    val tapThreshold = 200L        // 单击判定阈值：手指按住小于此值算单击
    val clickHoldTime = 40L        // 模拟点击的按住时长（按下→释放的间隔）

    // per-pointer down times for right-click detection
    val pointerDownTimes = mutableMapOf<Int, Long>()
    // per-pointer 速度估计：批处理历史样本 + EMA 速度，位移按平滑速度积分。
    val cursorTrackers = mutableMapOf<Int, EmaVelocityTracker>()

    val DOUBLE_TAP_WINDOW = 200L   // 第一击按下后一定时间的再次轻点 -> 潜在双击/按住拖动

    fun readConfig() {
        if (!useConfig) return
        val id = mp.tag as? String ?: return
        val pos = a.gamepadLayout.currentButtons.find { it.id == id } ?: return
        mouseSens = pos.mouseSensitivity
        mouseAccel = pos.mouseAcceleration?.let {
            if (it.isEmpty() || it.size < 2) 0f else it[1]
        } ?: 0f
        moveSlop = pos.mouseMoveSlop.toFloat()
        scrollSens = pos.scrollSensitivity
        invertScrollV = pos.invertScrollV
        invertScrollH = pos.invertScrollH
        singleTapAction = pos.singleTapAction
        twoFingerTapAction = pos.twoFingerTapAction
        threeFingerTapAction = pos.threeFingerTapAction
        doubleTapDragAction = pos.doubleTapDragAction
        oneFingerSwipeAction = pos.oneFingerSwipeAction
        twoFingerSwipeAction = pos.twoFingerSwipeAction
        threeFingerSwipeAction = pos.threeFingerSwipeAction
    }

    /** 每根手指独立估计速度：批处理历史样本 + EMA，位移按平滑速度积分。 */
    fun trackPointer(pid: Int, x: Float, y: Float, time: Long) {
        cursorTrackers[pid] = EmaVelocityTracker(MOUSEPAD_TAG).also { it.start(x, y, time) }
    }

    // 鼠标板手势只写 ViewModel 的“手势键位”，与屏幕 LMB/RMB/MMB 按钮分开保存，
    // 上报时并集；这样按住屏幕按钮再点/滑鼠标板不会把它松开。
    fun press(bit: Int) {
        a.viewModel.onMouseGestureButton(bit, true)
    }
    fun release(bit: Int) {
        a.viewModel.onMouseGestureButton(bit, false)
    }
    fun releaseAll() {
        if (activeDragBit != 0) {
            release(activeDragBit)
            activeDragBit = 0
        }
    }
    /**
     * 发送一次点击（按下后延迟释放）。[trackForDouble] 为 true 时记录待释放
     * 状态，第二击按下时可取消释放，使按键保持以无缝衔接“双击后滑动”。
     */
    fun click(bit: Int, holdMs: Long = clickHoldTime, trackForDouble: Boolean = false) {
        press(bit)
        val r = object : Runnable {
            override fun run() {
                release(bit)
                if (pendingClickRelease === this) {
                    pendingClickRelease = null
                    pendingClickBit = 0
                }
            }
        }
        if (trackForDouble) {
            pendingClickRelease = r
            pendingClickBit = bit
        }
        _mainHandler.postDelayed(r, holdMs)
    }
    /**
     * 应用鼠标灵敏度与指针加速度后上报位移。
     *
     * [speedPxPerMs] 是手指的 EMA 速度（px/ms），来自 [EmaVelocityTracker]。
     * 加速度倍率只由速度决定，与本次位移块多大、网络多久发一帧无关。
     */
    fun moveRaw(rawDx: Float, rawDy: Float, speedPxPerMs: Float) {
        var dx = rawDx
        var dy = rawDy
        if (useConfig) {
            val id = mp.tag as? String ?: return
            val pos = a.gamepadLayout.currentButtons.find { it.id == id }
            if (pos != null) {
                val rot = pos.rotation % 360
                if (rot == 90) {
                    val tmp = dy
                    dy = (-dx).toFloat()
                    dx = tmp.toFloat()
                } else if (rot == 180) {
                    dx = (-dx).toFloat()
                    dy = (-dy).toFloat()
                } else if (rot == 270) {
                    val tmp = dy
                    dy = dx.toFloat()
                    dx = (-tmp).toFloat()
                }
            }
        }
        val finalSpeedMultiplier = PointerAcceleration.multiplier(mouseAccel, speedPxPerMs)
        dx *= finalSpeedMultiplier
        dy *= finalSpeedMultiplier
        cursorAccumX += dx * mouseSens
        cursorAccumY += dy * mouseSens
        var ix = cursorAccumX.toInt()
        var iy = cursorAccumY.toInt()
        cursorAccumX -= ix
        cursorAccumY -= iy
        // 鼠标报文已改为 16 位有符号字段，无需再按 ±127 拆帧。
        val btnNow = a.viewModel.effectiveMouseButtons()
        if (ix != 0 || iy != 0) {
            a.sendMouseReportDirect(
                buttonDown = btnNow, buttonUp = 0,
                dx = ix.coerceIn(-32767, 32767).toShort(),
                dy = iy.coerceIn(-32767, 32767).toShort(),
            )
        }
    }
    /** 双指/三指滑动的滚动处理（含布局旋转、反转与 WiFi 缩放）。 */
    fun doScroll(rawDx: Float, rawDy: Float) {
        var scrollDx = rawDx
        var scrollDy = rawDy
        if (useConfig) {
            val id = mp.tag as? String
            val pos = if (id != null) a.gamepadLayout.currentButtons.find { it.id == id } else null
            if (pos != null) {
                val rot = pos.rotation % 360
                if (rot == 90) {
                    val tmp = scrollDy
                    scrollDy = -scrollDx
                    scrollDx = tmp
                } else if (rot == 180) {
                    scrollDx = -scrollDx
                    scrollDy = -scrollDy
                } else if (rot == 270) {
                    val tmp = scrollDy
                    scrollDy = scrollDx
                    scrollDx = -tmp
                }
            }
        }
        val sDy = if (invertScrollV) -scrollDy else scrollDy
        val sDx = if (invertScrollH) scrollDx else -scrollDx
        val connMode = a.viewModel.settings.value.connectionMode
        // 蓝牙目标在 Windows 上不会做 Resolution Multiplier 初始化（实测主机只走中断通道，
        // 从不发 Feature 报表），因此蓝牙仍按传统“每单位 = 1 格”下发；WiFi/USB 经 GKMD
        // 走 120 计数的高精度单位。
        val scrollFactor = if (connMode == ConnectionMode.WIFI || connMode == ConnectionMode.USB) 33f else 1f
        wheelAccumY += sDy * scrollSens * scrollFactor
        wheelAccumX += sDx * scrollSens * scrollFactor
        val wY = wheelAccumY.toInt().coerceIn(-32767, 32767)
        val wX = wheelAccumX.toInt().coerceIn(-32767, 32767)
        wheelAccumY -= wY
        wheelAccumX -= wX
        if (wX != 0 || wY != 0) {
            a.sendMouseReportDirect(
                buttonDown = a.viewModel.effectiveMouseButtons(), buttonUp = 0, dx = 0, dy = 0,
                wheel = wY.toShort(), hWheel = wX.toShort()
            )
        }
    }

    /** 连续滑动手势：移动光标 / 拖拽 / 滚动。[speedPxPerMs] 为手指 EMA 速度。 */
    fun applySwipe(action: MouseGestureAction, dx: Float, dy: Float, speedPxPerMs: Float) {
        when (action) {
            MouseGestureAction.MOVE_CURSOR -> moveRaw(dx, dy, speedPxPerMs)
            MouseGestureAction.SCROLL -> doScroll(dx, dy)
            MouseGestureAction.LEFT_DRAG -> {
                if (activeDragBit == 0) { activeDragBit = 1; press(1) }
                moveRaw(dx, dy, speedPxPerMs)
            }
            MouseGestureAction.RIGHT_DRAG -> {
                if (activeDragBit == 0) { activeDragBit = 2; press(2) }
                moveRaw(dx, dy, speedPxPerMs)
            }
            MouseGestureAction.MIDDLE_DRAG -> {
                if (activeDragBit == 0) { activeDragBit = 4; press(4) }
                moveRaw(dx, dy, speedPxPerMs)
            }
            else -> {}
        }
    }

    /** 点击手势：左键 / 右键 / 中键。 */
    fun applyTap(action: MouseGestureAction, holdMs: Long = clickHoldTime, trackForDouble: Boolean = false) {
        when (action) {
            MouseGestureAction.LEFT_CLICK -> click(1, holdMs, trackForDouble)
            MouseGestureAction.RIGHT_CLICK -> click(2, holdMs, trackForDouble)
            MouseGestureAction.MIDDLE_CLICK -> click(4, holdMs, trackForDouble)
            else -> {}
        }
    }

    fun swipeActionFor(count: Int): MouseGestureAction = when (count) {
        1 -> if (doubleTapArmed) doubleTapDragAction else oneFingerSwipeAction
        2 -> twoFingerSwipeAction
        3 -> threeFingerSwipeAction
        else -> MouseGestureAction.NONE
    }

    fun tapActionFor(count: Int): MouseGestureAction = when (count) {
        1 -> singleTapAction
        2 -> twoFingerTapAction
        3 -> threeFingerTapAction
        else -> MouseGestureAction.NONE
    }

    return View.OnTouchListener { _, event ->
        val masked = event.action and MotionEvent.ACTION_MASK
        val pointerCount = event.pointerCount

        when (masked) {
            MotionEvent.ACTION_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                pointerDownTimes[pid] = event.eventTime
                trackPointer(pid, event.getX(idx), event.getY(idx), event.eventTime)
                gestureMoved = false
                gestureMaxPointers = 1
                gestureTravel = 0f
                wheelAccumX = 0f
                wheelAccumY = 0f
                cursorAccumX = 0f
                cursorAccumY = 0f
                readConfig()

                // 距上一次单指轻点足够近 -> 本次视为双击的第二击
                doubleTapArmed = doubleTapDragAction != MouseGestureAction.NONE &&
                        lastSingleTapUpTime > 0 &&
                        (event.eventTime - lastSingleTapUpTime) < DOUBLE_TAP_WINDOW
                lastSingleTapUpTime = 0L

                if (doubleTapArmed) {
                    // 取消上一击的延迟释放，使按键保持，无缝衔接“双击后滑动”
                    pendingClickRelease?.let { _mainHandler.removeCallbacks(it) }
                    pendingClickRelease = null
                    val dragBit = when (doubleTapDragAction) {
                        MouseGestureAction.LEFT_DRAG -> 1
                        MouseGestureAction.RIGHT_DRAG -> 2
                        MouseGestureAction.MIDDLE_DRAG -> 4
                        else -> 0
                    }
                    // 上一击按住的键位与拖拽键位不同则先释放
                    if (pendingClickBit != 0 && pendingClickBit != dragBit) {
                        release(pendingClickBit)
                    }
                    pendingClickBit = 0
                    if (dragBit != 0) {
                        activeDragBit = dragBit
                        press(dragBit)
                    }
                    mp.isPressed = true
                    mousepadHighlight(mp, true, a)
                    a.performHaptic(isPress = true)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                pointerDownTimes[pid] = event.eventTime
                trackPointer(pid, event.getX(idx), event.getY(idx), event.eventTime)
                if (pointerCount > gestureMaxPointers) gestureMaxPointers = pointerCount
                wheelAccumX = 0f
                wheelAccumY = 0f
                // 第二指落下：取消“双击后滑动”保持，避免按键卡住
                if (doubleTapArmed) {
                    if (activeDragBit != 0) { release(activeDragBit); activeDragBit = 0 }
                    doubleTapArmed = false
                    mp.isPressed = false
                    mousepadHighlight(mp, false, a)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val liftedPid = event.getPointerId(idx)
                pointerDownTimes.remove(liftedPid)
                cursorTrackers.remove(liftedPid)
            }
            MotionEvent.ACTION_MOVE -> {
                var totalDx = 0f
                var totalDy = 0f
                var totalVx = 0f
                var totalVy = 0f
                val count = pointerCount
                for (i in 0 until count) {
                    val pid = event.getPointerId(i)
                    val tracker = cursorTrackers[pid]
                        ?: EmaVelocityTracker(MOUSEPAD_TAG).also {
                            it.start(event.getX(i), event.getY(i), event.eventTime)
                            cursorTrackers[pid] = it
                        }
                    // 历史样本 + EMA 速度：一个事件内的所有原始样本都参与，位移按平滑速度积分。
                    tracker.add(event, i)
                    tracker.consumeDelta()
                    totalDx += tracker.deltaX
                    totalDy += tracker.deltaY
                    totalVx += tracker.vx
                    totalVy += tracker.vy
                }
                if (count > 0) {
                    totalDx /= count
                    totalDy /= count
                    totalVx /= count
                    totalVy /= count
                }
                if (count > gestureMaxPointers) gestureMaxPointers = count

                // 累计位移超过阈值即判定为滑动，之后即使单次位移减小也保持滑动
                gestureTravel += Math.abs(totalDx) + Math.abs(totalDy)
                if (!gestureMoved && gestureTravel > moveSlop) {
                    gestureMoved = true
                }
                if (gestureMoved) {
                    // 速度用时间维度的 EMA 估计（px/ms），不用本帧位移：同一手势无论
                    // 触控采样率或网络发送间隔如何变化，加速度倍率都保持一致。
                    val speedPxPerMs = Math.sqrt((totalVx * totalVx + totalVy * totalVy).toDouble()).toFloat()
                    applySwipe(swipeActionFor(count), totalDx, totalDy, speedPxPerMs)
                }
            }
            MotionEvent.ACTION_UP -> {
                val pid = event.getPointerId(event.actionIndex)
                val downTime = pointerDownTimes[pid] ?: event.downTime
                val dur = event.eventTime - downTime
                pointerDownTimes.remove(pid)
                cursorTrackers.remove(pid)

                val wasTap = !gestureMoved && dur < tapThreshold

                // 先结束拖拽保持（点击会重新按下）
                if (activeDragBit != 0) {
                    release(activeDragBit)
                    activeDragBit = 0
                }
                if (doubleTapArmed) {
                    mp.isPressed = false
                    mousepadHighlight(mp, false, a)
                    a.performHaptic(isPress = false)
                }
                if (wasTap) {
                    if (gestureMaxPointers == 1) {
                        if (doubleTapArmed) {
                            // 第二击轻点：立即点击形成双击，不再衔接拖拽
                            applyTap(singleTapAction)
                        } else {
                            lastSingleTapUpTime = event.eventTime
                            // “双击后滑动”非“无”时，单击按住 200ms 并准备衔接拖拽
                            val track = doubleTapDragAction != MouseGestureAction.NONE
                            applyTap(
                                singleTapAction,
                                if (track) HOLD_FOR_DOUBLE_MS else clickHoldTime,
                                track,
                            )
                        }
                    } else {
                        applyTap(tapActionFor(gestureMaxPointers))
                    }
                } else {
                    // 结束本次手势可能遗留的拖拽键位
                    releaseAll()
                }
                doubleTapArmed = false
                gestureMoved = false
                gestureMaxPointers = 0
                gestureTravel = 0f
                wheelAccumX = 0f
                wheelAccumY = 0f
                cursorAccumX = 0f
                cursorAccumY = 0f
                cursorTrackers.clear()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (doubleTapArmed) {
                    mp.isPressed = false
                    mousepadHighlight(mp, false, a)
                    a.performHaptic(isPress = false)
                }
                pendingClickRelease?.let { _mainHandler.removeCallbacks(it) }
                pendingClickRelease = null
                pendingClickBit = 0
                releaseAll()
                doubleTapArmed = false
                gestureMoved = false
                gestureMaxPointers = 0
                pointerDownTimes.clear()
                cursorTrackers.clear()
                wheelAccumX = 0f
                wheelAccumY = 0f
                cursorAccumX = 0f
                cursorAccumY = 0f
            }
        }
        true
    }
}

/** Mousepad visual highlight (alpha) matching touchpad behavior. */
private fun mousepadHighlight(mp: FrameLayout, active: Boolean, a: MainActivity) {
    val id = mp.tag as? String ?: return
    val pos = a.gamepadLayout.currentButtons.find { it.id == id } ?: return
    mp.alpha = (if (active) pos.activeOpacity else pos.idleOpacity).coerceIn(0, 100) / 100f
}

/**
 * Send a mouse report with button state changes and delta movement.
 * Routes through [ConnectionManager.sendMouseReport] which handles both
 * WiFi (one-shot protobuf) and Bluetooth (HID Report 18). The report is
 * fire-and-forget so it is never re-sent by the periodic gamepad loop,
 * which previously caused cursor drift after lifting the finger.
 */
private fun MainActivity.sendMouseReportDirect(
    buttonDown: Int, buttonUp: Int,
    dx: Short, dy: Short, wheel: Short = 0, hWheel: Short = 0
) {
    if (this.viewModel.isMacroExclusive()) return
    val button = (buttonDown or buttonUp).toByte()
    this.viewModel.connectionManager.sendMouseReport(
        button = button,
        dx = dx,
        dy = dy,
        wheel = wheel,
        hWheel = hWheel
)
}

@SuppressLint("ClickableViewAccessibility")
internal fun MainActivity.setupCustomTouchHandler(view: View) {
    val a = this
    val id = view.tag as String
    val curPos = id.let { a.gamepadLayout.currentButtons.find { it.id == id } }
    val holdEnabled = curPos?.autoHold == true
    val gyroActivate = curPos?.gyroActivate == true
    val tracker = ButtonTracker(a.autoHoldController) {
        AutoHoldTokens.custom(
            a.gamepadLayout.currentButtons.find { it.id == id }?.customBits.orEmpty(),
        )
    }
    val handler = object : ButtonEventHandler {
        override fun onPress(viewId: String, bit: Int) {
            val pos = a.gamepadLayout.currentButtons.find { it.id == viewId }
            if (pos?.blockKeysEnabled == true) {
                a.viewModel.setKeyBlock(
                    "custom:$viewId",
                    pos.blockedBits.orEmpty(),
                    true,
                    pos.blockRestoreOnRelease,
                )
            }
            a.viewModel.onCustomButtonDown(
                "custom:$viewId",
                pos?.customBits.orEmpty(),
                pos?.comboTiming ?: ComboTiming.SIMULTANEOUS,
                pos?.comboIntervalMs ?: ComboTiming.DEFAULT_INTERVAL_MS,
            )
        }
        override fun onRelease(viewId: String, bit: Int) {
            val pos = a.gamepadLayout.currentButtons.find { it.id == viewId }
            a.viewModel.onCustomButtonUp(
                "custom:$viewId",
                pos?.customBits.orEmpty(),
                pos?.comboTiming ?: ComboTiming.SIMULTANEOUS,
                pos?.comboIntervalMs ?: ComboTiming.DEFAULT_INTERVAL_MS,
            )
            a.viewModel.setKeyBlock("custom:$viewId", emptyList(), false)
        }
        override fun onAutoHoldCancel(viewId: String) {
            // 输出已被同键值的普通控件松开；这里只清掉组合键来源，避免下次点击状态错乱。
            val pos = a.gamepadLayout.currentButtons.find { it.id == viewId }
            a.viewModel.onCustomButtonUp(
                "custom:$viewId",
                pos?.customBits.orEmpty(),
                pos?.comboTiming ?: ComboTiming.SIMULTANEOUS,
                pos?.comboIntervalMs ?: ComboTiming.DEFAULT_INTERVAL_MS,
            )
            a.viewModel.setKeyBlock("custom:$viewId", emptyList(), false)
        }
        override fun onGyroActivateDown(viewId: String) {
            if (gyroActivate) a.viewModel.onGyroActivateButtonDown()
        }
        override fun onGyroActivateUp(viewId: String) {
            if (gyroActivate) a.viewModel.onGyroActivateButtonUp()
        }
    }
    view.setOnTouchListener { v, e ->
        val viewId = v.tag as? String ?: ""
        tracker.feed(e, v, viewId, 0, holdEnabled, gyroActivate, handler)
    }
}

@SuppressLint("SetTextI18n")
internal fun MainActivity.updateButtonLabels(mode: DisplayMode) {
    val a = this
    val abxyList = listOf("btnA", "btnB", "btnX", "btnY")
    val bumperList = listOf("btnLB", "btnRB", "btnLT", "btnRT")

    for (i in 0 until a.gamepadLayout.childCount) {
        val child = a.gamepadLayout.getChildAt(i)
        val tag = child.tag as? String ?: continue
        val baseId = tag.substringBefore("_") ?: continue

        if (baseId.startsWith("btnCustom") || baseId.startsWith("btnMacro")) {
            val pos = a.gamepadLayout.currentButtons.find { it.id == tag }
            (child as? TextView)?.apply {
                text = (pos?.customText ?: ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT).ifEmpty { ButtonPosition.CUSTOM_BUTTON_DEFAULT_TEXT }
                setAllCaps(false)
                textSize = 20f
            }
            continue
        }

        when {
            baseId in abxyList -> {
                val idx = abxyList.indexOf(baseId)
                (child as? Button)?.apply {
                    when (mode) {
                        DisplayMode.XBOX -> {
                            text = listOf("A", "B", "X", "Y")[idx]; textSize = 20f
                            setBackgroundResource(R.drawable.button_circle)
                            foreground = null
                        }
                        DisplayMode.PLAYSTATION -> {
                            text = ""; textSize = 12f
                            setBackgroundResource(R.drawable.button_circle)
                            foreground = ContextCompat.getDrawable(context, intArrayOf(
                                R.drawable.ic_ps_cross, R.drawable.ic_ps_circle,
                                R.drawable.ic_ps_square, R.drawable.ic_ps_triangle
                            )[idx])?.mutate()
                            foregroundGravity = android.view.Gravity.CENTER
                        }
                        DisplayMode.SWITCH -> {
                            text = listOf("B", "A", "Y", "X")[idx]; textSize = 20f
                            setBackgroundResource(R.drawable.button_circle)
                            foreground = null
                        }
                    }
                }
            }
            baseId in bumperList -> {
                val idx = bumperList.indexOf(baseId)
                when (mode) {
                    DisplayMode.XBOX -> {
                        val labels = listOf("LB", "RB", "LT", "RT")
                        for (i in 0 until a.gamepadLayout.childCount) {
                            val child = a.gamepadLayout.getChildAt(i)
                            if (child.tag.toString().startsWith(baseId)) {
                                if (child is Button) child.text = labels[idx]
                                break
                            }
                        }
                    }
                    DisplayMode.PLAYSTATION -> {
                        val labels = listOf("L1", "R1", "L2", "R2")
                        for (i in 0 until a.gamepadLayout.childCount) {
                            val child = a.gamepadLayout.getChildAt(i)
                            if (child.tag.toString().startsWith(baseId)) {
                                if (child is Button) child.text = labels[idx]
                                break
                            }
                        }
                    }
                    DisplayMode.SWITCH -> {
                        val labels = listOf("L", "R", "ZL", "ZR")
                        for (i in 0 until a.gamepadLayout.childCount) {
                            val child = a.gamepadLayout.getChildAt(i)
                            if (child.tag.toString().startsWith(baseId)) {
                                if (child is Button) child.text = labels[idx]
                                break
                            }
                        }
                    }
                }
            }
            baseId == "btnSelect" -> {
                (child as? Button)?.apply {
                    // XBOX/SWITCH: the icon is drawn as foreground content (adaptive), so the
                    // background is the neutral circle. PS: text.
                    when (mode) {
                        DisplayMode.XBOX -> { text = ""; setBackgroundResource(R.drawable.button_circle) }
                        DisplayMode.PLAYSTATION -> {
                            text = "SHARE"
                            setBackgroundResource(R.drawable.button_circle)
                            foreground = null
                        }
                        DisplayMode.SWITCH -> { text = ""; setBackgroundResource(R.drawable.button_circle) }
                    }
                }
            }
            baseId == "btnHome" -> {
                (child as? ImageButton)?.apply {
                    setBackgroundResource(R.drawable.button_circle)
                    // The adaptive cap is applied via the foreground (see AppearanceApplier), so
                    // clear it here: the freshly set image is then taken as the new icon.
                    foreground = null
                    when (mode) {
                        DisplayMode.XBOX -> setImageResource(R.drawable.ic_home_xbox)
                        DisplayMode.PLAYSTATION -> setImageResource(R.drawable.ic_home_playstation)
                        DisplayMode.SWITCH -> setImageResource(R.drawable.ic_home)
                    }
                }
            }
            baseId == "btnMenu" -> {
                (child as? Button)?.apply {
                    when (mode) {
                        DisplayMode.XBOX -> { text = ""; setBackgroundResource(R.drawable.button_circle) }
                        DisplayMode.PLAYSTATION -> {
                            text = "OPTION"
                            setBackgroundResource(R.drawable.button_circle)
                            foreground = null
                        }
                        DisplayMode.SWITCH -> { text = ""; setBackgroundResource(R.drawable.button_circle) }
                    }
                }
            }
            baseId == "btnShare" -> {
                (child as? Button)?.apply {
                    text = ""
                    setBackgroundResource(R.drawable.btn_touchpad)
                    foreground = null
                }
            }
            baseId == "btnLS" -> {
                (child as? Button)?.apply {
                    // Triangle + letter are integrated into a single foreground drawable
                    // (see AppearanceApplier.letterIconDrawable), so no text is needed here.
                    text = ""
                    setBackgroundResource(R.drawable.button_circle)
                    foreground = null
                }
            }
            baseId == "btnRS" -> {
                (child as? Button)?.apply {
                    text = ""
                    setBackgroundResource(R.drawable.button_circle)
                    foreground = null
                }
            }
            baseId in listOf("btnMouseLMB", "btnMouseRMB", "btnMouseMMB", "btnMouseBack", "btnMouseForward") -> {
                (child as? Button)?.apply {
                    text = when (baseId) {
                        "btnMouseLMB" -> "LMB"
                        "btnMouseRMB" -> "RMB"
                        "btnMouseMMB" -> "MMB"
                        "btnMouseBack" -> "BACK"
                        "btnMouseForward" -> "FWD"
                        else -> "MOUSE"
                    }
                    textSize = 12f
                }
            }
        }
    }

    // Re-apply custom appearance after label updates
    a.gamepadLayout.applyAppearance(a.viewModel.settings.value)
    if (a.inSettings && a.currentSettingsCategory == 3) {
        a.findViewById<View>(R.id.previewContainer)?.post {
            a.updateAppearancePreview()
        }
    }
}

// Shift 按下时，把数字/符号键的标签切换为上档字符
internal fun MainActivity.updateKeyboardLabels(shiftActive: Boolean) {
    val a = this
    for (i in 0 until a.gamepadLayout.childCount) {
        val child = a.gamepadLayout.getChildAt(i)
        val tag = child.tag as? String ?: continue
        val entry = allControls.find { it.baseId == tag.substringBefore("_") } ?: continue
        if (!entry.isKeyboard) continue
        (child as? TextView)?.text =
            BitNameMapper.getKeyboardPreviewText(entry.keyboardKeyCode, shiftActive)
    }
}
