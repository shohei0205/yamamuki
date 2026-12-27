// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanoramaToneTest {
    private fun brightness(color: Int) = (color shr 16 and 0xFF) + (color shr 8 and 0xFF) + (color and 0xFF)

    @Test
    fun hourChoosesTimeOfDay() {
        val expected = mapOf(
            0 to TimeOfDay.NIGHT, 4 to TimeOfDay.NIGHT, 5 to TimeOfDay.MORNING, 8 to TimeOfDay.MORNING, 9 to TimeOfDay.DAY,
            15 to TimeOfDay.DAY, 16 to TimeOfDay.EVENING, 18 to TimeOfDay.EVENING, 19 to TimeOfDay.NIGHT, 23 to TimeOfDay.NIGHT,
        )
        for ((hour, time) in expected) assertEquals(time, TimeOfDay.at(hour), "$hour 時")
    }

    @Test
    fun dayKeepsOriginalColors() {
        val day = PanoramaTone.of(TimeOfDay.DAY)
        assertEquals(0xFF7A9A6A.toInt(), day.ground(0xFF7A9A6A.toInt()))
        assertEquals(0xFFD8E6F2.toInt(), day.sky(-3.0))
        assertEquals(0xFFB3CEEA.toInt(), day.sky(12.5))
        assertEquals(0xFF8DB6E2.toInt(), day.sky(40.0))
    }

    @Test
    fun nightIsDarkButKeepsRidges() {
        val night = PanoramaTone.of(TimeOfDay.NIGHT)
        val light = night.ground(0xFFC4C1BC.toInt())
        val dark = night.ground(0xFF4A6C40.toInt())
        assertTrue(brightness(light) < brightness(0xC4C1BC) * 2 / 3)
        assertTrue(brightness(light) - brightness(dark) > 60, "明るい斜面と暗い斜面を見分けられる")
        assertEquals(listOf(TimeOfDay.NIGHT), TimeOfDay.entries.filter { PanoramaTone.of(it).dark })
    }

    @Test
    fun starsAreSpreadOverTheSky() {
        val stars = PanoramaStars.ALL
        assertTrue(stars.all { it.bearingDeg in 0.0..360.0 && it.elevationDeg in 0.0..90.0 && it.alpha in 0.0..1.0 })
        // 8 方位のどこを向いても、低い空に星がある。
        for (k in 0 until 8) {
            val count = stars.count { it.bearingDeg >= k * 45 && it.bearingDeg < (k + 1) * 45 && it.elevationDeg < 30 }
            assertTrue(count in 120..260, "方位 ${k * 45}° から: $count")
        }
        // iOS 版と同じ並びになる。
        assertEquals(STAR_BEARING, stars.first().bearingDeg, 1e-9)
    }

    private companion object {
        const val STAR_BEARING = 32.60291576385498
    }
}
