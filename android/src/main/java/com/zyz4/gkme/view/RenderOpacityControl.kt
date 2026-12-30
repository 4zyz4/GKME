package com.zyz4.gkme.view

/**
 * 控件独立不透明度，供会在自身 bounds 之外绘制的控件使用（例如矩形区域跟随）。
 *
 * 直接设置 `View.alpha < 1` 时，系统会把控件绘制到与 view bounds 等大的离屏图层中，
 * 超出 bounds 的图形（跟随手指移动后的摇杆/方向键）会被裁切。这类控件保持
 * `View.alpha = 1`，由父布局在 [GamepadLayout.drawChild] 中按 [renderOpacity]
 * 用父级图层统一合成，图层范围是父布局而不是控件 bounds，因此不会裁切越界图形。
 */
interface RenderOpacityControl {
    /** 不透明度 0f..1f。 */
    var renderOpacity: Float
}
