// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** 正距円筒の画像を水平なカメラで見る。上下移動は地平線の位置で表す。 */
class PanoramaPerspective(private val screen: PanoramaScreen, height: Double, val enabled: Boolean = true) {
    companion object {
        fun focalLength(width: Double, fov: Double) = width / 2 / tan(Math.toRadians(fov / 2))
    }

    private val center = screen.widthPx / 2
    val focal = focalLength(screen.widthPx, screen.fovDeg)

    fun offset(x: Double) = if (enabled) Math.toDegrees(atan((x - center) / focal)) else (x - center) / screen.pxPerDeg

    fun elevation(x: Double, y: Double) =
        if (enabled) Math.toDegrees(atan((screen.horizonY - y) / (hypot(focal, x - center) * screen.verticalScale)))
        else (screen.horizonY - y) / (screen.pxPerDeg * screen.verticalScale)

    fun x(delta: Double) = center + if (enabled) focal * tan(Math.toRadians(delta)) else delta * screen.pxPerDeg

    fun y(delta: Double, angle: Double) =
        if (enabled) screen.horizonY - focal * screen.verticalScale * tan(Math.toRadians(angle)) / cos(Math.toRadians(delta))
        else screen.y(angle)

    // 地平線が画面外に出ると上下端の仰角の極値は左右の端に来る。
    private val top = max(elevation(center, 0.0), elevation(0.0, 0.0))
    private val bottom = min(elevation(center, height), elevation(0.0, height))
    private val vertical = screen.pxPerDeg * screen.verticalScale
    val source = if (enabled) screen.copy(horizonY = top * vertical) else screen
    val sourceHeight = if (enabled) (top - bottom) * vertical else height
}
