// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import java.time.Instant
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanoramaToneTest {
    private fun brightness(color: Int) = (color shr 16 and 0xFF) + (color shr 8 and 0xFF) + (color and 0xFF)

    /** 季節ごとに、朝・昼・夕・夜が始まる時刻と、その 1 分前を日本時間で確かめる。 */
    @Test
    fun seasonChoosesTimeOfDay() {
        val expected = listOf(
            listOf("03-01", "05-31") to listOf("05:00", "08:00", "17:00", "19:00"),
            listOf("06-01", "08-31") to listOf("04:30", "07:00", "17:30", "19:30"),
            listOf("09-01", "09-30") to listOf("05:30", "08:00", "16:00", "18:30"),
            listOf("10-01", "11-30") to listOf("05:30", "08:00", "16:00", "18:00"),
            listOf("12-01", "01-31") to listOf("06:30", "09:00", "15:30", "17:30"),
            listOf("02-01", "02-28") to listOf("06:30", "09:00", "15:30", "18:00"),
        )
        val order = listOf(TimeOfDay.NIGHT, TimeOfDay.MORNING, TimeOfDay.DAY, TimeOfDay.EVENING, TimeOfDay.NIGHT)
        for ((dates, starts) in expected) for (date in dates) {
            fun japan(time: String) = Instant.parse("2026-${date}T$time:00+09:00")
            starts.forEachIndexed { i, start ->
                assertEquals(order[i], TimeOfDay.at(japan(start).minusSeconds(60)), "$date $start の 1 分前")
                assertEquals(order[i + 1], TimeOfDay.at(japan(start)), "$date $start")
            }
            assertEquals(TimeOfDay.NIGHT, TimeOfDay.at(japan("00:00")), "$date 0 時")
            assertEquals(TimeOfDay.NIGHT, TimeOfDay.at(japan("23:59")), "$date 23 時 59 分")
        }
    }

    /** 端末のタイムゾーンが日本でなくても、月と時刻は日本時間で見る。 */
    @Test
    fun timeOfDayUsesJapanTime() {
        val saved = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            // 日本では 6 月 1 日 4 時 45 分(夏の朝)。UTC ではまだ 5 月 31 日。
            assertEquals(TimeOfDay.MORNING, TimeOfDay.at(Instant.parse("2026-05-31T19:45:00Z")))
        } finally {
            TimeZone.setDefault(saved)
        }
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
