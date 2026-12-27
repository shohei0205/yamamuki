// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.roundToInt

/** 眺望の見た目を変える時間帯。設定画面ではこの順に並べる。 */
enum class TimeOfDay {
    MORNING, DAY, EVENING, NIGHT;

    companion object {
        /** 端末の時計の [hour] 時(0〜23)の時間帯。朝は 5〜8 時台、昼は 9〜15 時台、夕は 16〜18 時台、夜は 19〜4 時台。季節では変えない。 */
        fun at(hour: Int): TimeOfDay = when (hour) {
            in 5..8 -> MORNING
            in 9..15 -> DAY
            in 16..18 -> EVENING
            else -> NIGHT
        }
    }
}

/**
 * 時間帯ごとの眺望の見た目。空は仰角(°)と 0xRRGGBB の組 [skyStops](低い順)のあいだをなだらかにつなぎ、
 * 地面は、昼の色で描いた画像に [groundTint] を [groundTintAlpha] の濃さで重ねる。眺望の画像は作り直さない。
 * 縦画面の最上部の帯(ステータスバーの裏を含む)は [bandTop] から空の色へつなぐ。
 * [dark] なら空が暗いので、星([PanoramaStars])を描き、文字を明るくする。
 */
class PanoramaTone private constructor(
    val skyStops: List<Pair<Double, Int>>,
    val bandTop: Int,
    val groundTint: Int,
    val groundTintAlpha: Double,
    val dark: Boolean,
) {
    /** 仰角 [elevationDeg] の空の色(0xAARRGGBB)。 */
    fun sky(elevationDeg: Double): Int {
        val next = skyStops.indexOfFirst { elevationDeg < it.first }
        if (next == 0) return OPAQUE or skyStops.first().second
        if (next < 0) return OPAQUE or skyStops.last().second
        val (d0, c0) = skyStops[next - 1]
        val (d1, c1) = skyStops[next]
        return blend(c0, c1, (elevationDeg - d0) / (d1 - d0))
    }

    /** 昼の色 [color] の地面を、この時間帯の色にしたもの(0xAARRGGBB)。 */
    fun ground(color: Int): Int = blend(color, groundTint, groundTintAlpha)

    private fun blend(a: Int, b: Int, t: Double): Int {
        fun c(shift: Int) = ((a shr shift and 0xFF) * (1 - t) + (b shr shift and 0xFF) * t).roundToInt().coerceIn(0, 255)
        return OPAQUE or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }

    companion object {
        private const val OPAQUE = 0xFF shl 24

        private val MORNING = PanoramaTone(
            listOf(0.0 to 0xFFE0C2, 6.0 to 0xF6D9D6, 15.0 to 0xBFD3EA, 30.0 to 0x86AEDD),
            bandTop = 0x4E9BD6,
            groundTint = 0xFFC9A0, groundTintAlpha = 0.16, dark = false,
        )

        /** 地面の色を変えない、もとの見た目。 */
        private val DAY = PanoramaTone(
            listOf(0.0 to 0xD8E6F2, 25.0 to 0x8DB6E2),
            bandTop = 0x4E9BD6,
            groundTint = 0x000000, groundTintAlpha = 0.0, dark = false,
        )
        private val EVENING = PanoramaTone(
            listOf(0.0 to 0xFFC27A, 5.0 to 0xF79A6B, 14.0 to 0xC98A9E, 30.0 to 0x6C74A8),
            bandTop = 0x7C86B8,
            groundTint = 0x7A3B2E, groundTintAlpha = 0.36, dark = false,
        )
        private val NIGHT = PanoramaTone(
            listOf(0.0 to 0x2B3E63, 10.0 to 0x16244A, 30.0 to 0x0A1230),
            // iOS のステータスバーの文字は黒いままのことがあるので、黒でも白でも読める明るさにする。
            bandTop = 0x4F6FA3,
            groundTint = 0x0B1533, groundTintAlpha = 0.45, dark = true,
        )

        fun of(time: TimeOfDay): PanoramaTone = when (time) {
            TimeOfDay.MORNING -> MORNING
            TimeOfDay.DAY -> DAY
            TimeOfDay.EVENING -> EVENING
            TimeOfDay.NIGHT -> NIGHT
        }
    }
}

/** 夜の空に描く星 1 つ。[bearingDeg] は方位(0〜360°)、[elevationDeg] は仰角、[radius] は画面での半径(dp)、[alpha] は濃さ。 */
data class PanoramaStar(val bearingDeg: Double, val elevationDeg: Double, val radius: Double, val alpha: Double)

/** 夜空らしく見せるための飾りの星。実際の星の位置ではなく、決まった種の乱数で散らす。両 OS で同じ並びになる。 */
object PanoramaStars {
    private const val COUNT = 3000

    val ALL: List<PanoramaStar> by lazy {
        var state = 20_260_101u
        // 32 ビットの xorshift。両 OS で同じ値になるよう、標準の乱数は使わない。
        fun next(): Double {
            state = state xor (state shl 13)
            state = state xor (state shr 17)
            state = state xor (state shl 5)
            return (state shr 8).toInt() / 16_777_216.0
        }
        List(COUNT) {
            val bearing = next() * 360
            // 空の広さあたりの数をそろえる。
            val elevation = asin(next()) * 180 / PI
            // 明るい星ほど少なくする。
            val u = next()
            val brightness = u * u * u * u
            PanoramaStar(bearing, elevation, radius = 0.5 + 0.9 * brightness, alpha = 0.35 + 0.6 * brightness)
        }
    }
}
