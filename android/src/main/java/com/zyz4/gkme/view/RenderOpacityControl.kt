package com.zyz4.gkme.view

/**
 * 控件自绘不透明度，供会在自身 bounds 之外绘制的控件使用（例如矩形区域跟随）。
 *
 * 直接设置 `View.alpha < 1` 时，系统会把控件绘制到与 view bounds 等大的离屏图层中，
 * 超出 bounds 的图形（跟随手指移动后的摇杆/方向键）会被裁切。这类控件应保持
 * `View.alpha = 1`，改为在 `onDraw` 中按 [renderOpacity] 手动建立图层。
 */
interface RenderOpacityControl {
    /** 不透明度 0f..1f。 */
    var renderOpacity: Float
}
