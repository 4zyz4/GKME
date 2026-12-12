// 被控端虚拟手柄的用户服务接口。
// 该接口的 Stub 由 Shizuku 在 shell/root 进程中实例化，App 进程通过 Binder 调用。
//
// 一个用户服务进程同时持有多个虚拟手柄句柄（被控端每一路控制端一个）与唯一一套
// 共享的虚拟键盘/鼠标/精确触摸板。原生层按 fd 维护设备表，因此多个句柄互不干扰。
package com.zyz4.gkme.controlled;

import com.zyz4.gkme.controlled.IEvdevListener;

interface IGamepadService {
    /**
     * 创建虚拟手柄，返回 >= 0 的句柄，负数表示 -errno。
     *
     * backend：0 = uinput（伪装 Xbox One S），1 = uhid（真实 HID 身份）。
     * profile：backend=uhid 时选择身份，1 = DualShock 4，2 = DualSense，3 = Switch Pro。
     * rumbleEnabled：是否允许 pumpRumbleGamepad 读回该手柄的震动数据。FF 能力始终暴露；
     *   本机模式/被控端均为 true，是否真正驱动振动器由 App 侧决定。
     */
    int createGamepad(int backend, int profile, boolean rumbleEnabled) = 1;

    /**
     * 写入一次手柄状态；buttons 使用 XInput wButtons 掩码（bit17 = 触摸板点击）。
     * gyro/accel 为运动传感器数据（rad/s、m/s²），仅 uhid 手柄使用；uinput 忽略。
     * touches 为触摸板数据：最多 2 个触点，每点 4 个 int [id, x, y, active]，
     * x/y 为 0..1919/0..942；仅 DS4/DualSense 使用，可传 null/空数组。
     */
    void updateGamepad(int handle, int buttons, int leftTrigger, int rightTrigger,
                       int leftX, int leftY, int rightX, int rightY,
                       float gyroX, float gyroY, float gyroZ,
                       float accelX, float accelY, float accelZ,
                       in int[] touches) = 2;

    /** 读取指定手柄待回传的震动，高 16 位为左马达、低 16 位为右马达（0..65535）。 */
    long pumpRumbleGamepad(int handle) = 3;

    /** 销毁指定虚拟手柄；句柄无效时静默忽略。 */
    void releaseGamepad(int handle) = 4;

    /** 销毁全部虚拟手柄（共享键鼠与精确触摸板保持不变）。 */
    void releaseAllGamepads() = 20;

    /**
     * 创建共享虚拟键盘，返回 0 表示成功，负数表示 -errno。
     * uhid 为 true 时走 /dev/uhid 的真实 HID 键盘，否则走 uinput。
     */
    int createKeyboard(boolean uhid) = 5;

    /**
     * 写入一次全量键盘状态。
     * modifiers 为 HID 修饰键位掩码（bit0=LCtrl … bit7=RGui）；
     * usages 为 HID Keyboard/Keypad 键位用法（0x04..0xFF，修饰键 0xE0..0xE7 除外）。
     */
    void updateKeyboard(int modifiers, in int[] usages) = 6;

    /**
     * 创建共享虚拟鼠标，返回 0 表示成功，负数表示 -errno。
     * uhid 为 true 时走 /dev/uhid 的真实 HID 鼠标，否则走 uinput。
     */
    int createMouse(boolean uhid) = 7;

    /**
     * 写入一次鼠标帧。buttons 为按键掩码（bit0 左键、bit1 右键、bit2 中键、
     * bit3 后退、bit4 前进）；dx/dy 为相对位移；wheel/pan 为垂直/横向滚轮。
     */
    void updateMouse(int dx, int dy, int wheel, int pan, int buttons) = 8;

    /** 销毁虚拟键盘与鼠标。 */
    void releaseKeyboardMouse() = 9;

    /**
     * 以 shell 身份读取 Settings.System 中的设置项（用于 vibrate_input_devices）。
     * 返回 null 表示该设置不存在或读取失败。
     */
    String readSystemSetting(String key) = 10;

    /**
     * 枚举 /dev/input/event*（需要 shell 的 input 组权限）。
     *
     * 每个设备返回一行，字段以 '|' 分隔：
     *   path|name|phys|uniq|bus|vendor|product|flags|abs
     *
     * flags：bit0 = 手柄，bit1 = 触摸板，bit2 = 体感。
     * abs：逗号分隔的 "code:min:max"，仅包含手柄/触摸板常用轴。
     */
    String[] listEvdevDevices() = 11;

    /**
     * 开始读取指定 evdev 节点，事件通过 listener 回传。
     *
     * 每个节点一个独立读取线程；重复调用会先停止上一轮读取。
     *
     * @return 0 表示至少启动了一个节点；负数表示 -errno。
     */
    int startEvdevCapture(in IEvdevListener listener, in String[] paths) = 12;

    /** 停止全部 evdev 读取线程（幂等）。 */
    void stopEvdevCapture() = 13;

    /**
     * 创建精确触摸板（Windows Precision Touchpad，uhid 身份 045E:0B0D）。
     * 与虚拟手柄后端无关，始终走 uhid。
     *
     * @return 0 表示成功，负数表示 -errno
     */
    int createPrecisionTouchpad() = 14;

    /**
     * 写入一帧精确触摸板状态。
     *
     * @param buttons  bit0 = 左键（描述符只有 Button 1）
     * @param contacts 触点三元组 [id, x, y]，x/y 为 0..4095；只包含当前按下的
     *                 触点（最多 5 个），空数组表示全部抬起
     */
    void updatePrecisionTouchpad(int buttons, in int[] contacts) = 15;

    /** 销毁精确触摸板。 */
    void releasePrecisionTouchpad() = 16;

    /** 销毁全部设备：全部虚拟手柄、共享键鼠与精确触摸板。 */
    void releaseAll() = 17;

    /**
     * 以 shell 身份把指定包名加入「显示在其他应用上层」白名单
     * （`cmd appops set <pkg> SYSTEM_ALERT_WINDOW allow`），用于免手动授权保活悬浮窗。
     *
     * @return 0 表示命令执行成功；负数表示失败/参数非法
     */
    int grantOverlayPermission(String packageName) = 21;

    /**
     * 以 shell 身份把指定包名加入电池优化白名单
     * （`cmd deviceidle whitelist +<pkg>`），用于免手动加入白名单。
     *
     * @return 0 表示命令执行成功；负数表示失败/参数非法
     */
    int whitelistBatteryOptimization(String packageName) = 22;

    /**
     * 用户服务退出（Shizuku 约定的事务号，见 Shizuku-API 文档：
     * "The transaction code for that method is 16777115 (use 16777114 in aidl)"）。
     */
    void exitService() = 16777114;
}
