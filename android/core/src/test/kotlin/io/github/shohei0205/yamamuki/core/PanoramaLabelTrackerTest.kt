// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PanoramaLabelTrackerTest {
    private val width = 600.0

    /** 幅 80・高さ 20 の札。山の名前と横の位置を、出す順に渡す。0 段目の下端は、[bottoms] に無ければ 200。 */
    private fun PanoramaLabelTracker.at(
        ms: Long, vararg peaks: Pair<String, Double>, max: Int = 15, key: Any = 0, avoid: List<PanoramaLabels.Area> = emptyList(),
        bottoms: Map<String, Double> = emptyMap(), fovDeg: Double = PanoramaScreen.DEFAULT_FOV_DEG,
    ): Map<String, PanoramaLabelTracker.Shown> = update(
        ms, peaks.map { it.first }, peaks.map { PanoramaLabels.Candidate(it.second, bottoms[it.first] ?: 200.0, 80.0, 20.0) }, width, max, key, edgeMargin = 8.0, avoid = avoid, fovDeg = fovDeg,
    ).associateBy { peaks[it.index].first }

    @Test
    fun firstLabelsAreTappableImmediatelyAfterChangingViewpoint() {
        val tracker = PanoramaLabelTracker(showFirstImmediately = true)
        assertTrue(tracker.at(0).isEmpty())
        val first = tracker.at(50, "a" to 300.0).getValue("a")
        assertEquals(1.0, first.alpha)
        assertTrue(first.tappable)
        assertEquals(0.0, tracker.at(100, "a" to 300.0, "b" to 100.0).getValue("b").alpha)
    }

    @Test
    fun fadesInAndThenStops() {
        val tracker = PanoramaLabelTracker()
        assertEquals(0.0, tracker.at(0, "a" to 300.0).getValue("a").alpha)
        val half = tracker.at(150, "a" to 300.0).getValue("a")
        assertEquals(0.5, half.alpha, 1e-9)
        assertTrue(half.tappable)
        assertTrue(tracker.animating)
        assertEquals(1.0, tracker.at(300, "a" to 300.0).getValue("a").alpha)
        assertFalse(tracker.animating)
        // 長く止まっていたあとに出る札も、薄いところから出す。
        assertEquals(0.0, tracker.at(60_000, "a" to 300.0, "b" to 100.0).getValue("b").alpha)
    }

    @Test
    fun fadesOutAtTheEdgeAndReturnsOnlyFromInside() {
        val tracker = PanoramaLabelTracker()
        tracker.at(0, "a" to 45.0) // 端から 5。まだ出さない。
        assertTrue(tracker.at(10, "a" to 45.0).isEmpty())
        tracker.at(1000, "a" to 50.0)
        assertEquals(1.0, tracker.at(1300, "a" to 41.0).getValue("a").alpha) // 出したあとは、端に触れるまで残す。
        tracker.at(1310, "a" to 39.0)
        val fading = tracker.at(1510, "a" to 39.0).getValue("a")
        assertEquals(1.0 / 3, fading.alpha, 1e-9)
        assertFalse(fading.tappable)
        // 端のすぐ内側へ戻っただけでは出し直さない。
        assertTrue(tracker.at(1650, "a" to 42.0).isEmpty())
        // 消しきる前に十分内側へ戻ったら、途中の濃さから出し直す。
        tracker.at(5000, "a" to 60.0)
        tracker.at(5300, "a" to 39.0)
        tracker.at(5400, "a" to 60.0)
        assertEquals(1.0, tracker.at(5500, "a" to 60.0).getValue("a").alpha, 1e-9)
    }

    @Test
    fun keepsLabelsOverTheLimitForAWhile() {
        val tracker = PanoramaLabelTracker()
        tracker.at(0, "b" to 100.0, "c" to 300.0, max = 2)
        tracker.at(300, "b" to 100.0, "c" to 300.0, max = 2)
        // 先の順の山が入ると上限を超えるが、c はしばらく残す。
        val all = arrayOf("a" to 500.0, "b" to 100.0, "c" to 300.0)
        assertEquals(setOf("a", "b", "c"), tracker.at(1000, *all, max = 2).keys)
        assertEquals(1.0, tracker.at(2990, *all, max = 2).getValue("c").alpha)
        tracker.at(3000, *all, max = 2)
        assertEquals(0.5, tracker.at(3150, *all, max = 2).getValue("c").alpha, 1e-9)
        assertEquals(setOf("a", "b"), tracker.at(3300, *all, max = 2).keys)
        // 消えた直後に枠が空いても、すぐには出し直さない。
        assertEquals(setOf("b"), tracker.at(3400, "b" to 100.0, "c" to 300.0, max = 2).keys)
        assertEquals(setOf("b", "c"), tracker.at(5300, "b" to 100.0, "c" to 300.0, max = 2).keys)
    }

    @Test
    fun returningUnderTheLimitCancelsTheRemoval() {
        val tracker = PanoramaLabelTracker()
        tracker.at(0, "b" to 100.0, max = 1)
        tracker.at(1000, "a" to 500.0, "b" to 100.0, max = 1)
        tracker.at(2500, "b" to 100.0, max = 1)
        tracker.at(2600, "a" to 500.0, "b" to 100.0, max = 1)
        assertEquals(1.0, tracker.at(4500, "a" to 500.0, "b" to 100.0, max = 1).getValue("b").alpha)
    }

    @Test
    fun turningDoesNotMoveLabelsToAnotherLevel() {
        val tracker = PanoramaLabelTracker()
        tracker.at(0, "a" to 500.0, "b" to 550.0)
        assertEquals(176.0, tracker.at(300, "a" to 500.0, "b" to 550.0).getValue("b").bottom)
        // a が左へ出ても b は上の段のまま。先の順の c が入っても、今ある札は動かさず c が避ける。
        for (step in 1..100) {
            val shown = tracker.at(300L + step * 16, "c" to 1040.0 - step * 5, "a" to 500.0 - step * 5, "b" to 550.0 - step * 5)
            shown["b"]?.let { assertEquals(176.0, it.bottom) }
            shown["c"]?.let { assertEquals(200.0, it.bottom) }
        }
    }

    @Test
    fun blockedPeakWaitsAndThenTakesThePlace() {
        val tracker = PanoramaLabelTracker()
        val low = arrayOf("b" to 300.0, "c" to 310.0, "d" to 320.0)
        tracker.at(0, *low)
        tracker.at(300, *low)
        val all = arrayOf("a" to 305.0, *low)
        assertEquals(setOf("b", "c", "d"), tracker.at(1000, *all).keys)
        assertTrue(tracker.animating)
        assertEquals(1.0, tracker.at(2900, *all).getValue("d").alpha)
        tracker.at(3000, *all) // いちばん後の d を消し始める。
        assertFalse("a" in tracker.at(3200, *all))
        val shown = tracker.at(3300, *all)
        assertEquals(setOf("a", "b", "c"), shown.keys)
        assertEquals(152.0, shown.getValue("a").bottom)
        tracker.at(3600, *all)
        assertFalse(tracker.at(6000, *all).isEmpty())
        assertFalse(tracker.animating)
    }

    @Test
    fun twoBlockedPeaksDoNotFightForTheSamePlace() {
        val tracker = PanoramaLabelTracker()
        val low = arrayOf("x" to 300.0, "y" to 310.0, "z" to 320.0)
        tracker.at(0, *low)
        tracker.at(300, *low)
        val all = arrayOf("a" to 305.0, "b" to 315.0, *low)
        for (ms in 1000L..8000L step 16) tracker.at(ms, *all)
        val shown = tracker.at(8016, *all)
        assertEquals(setOf("a", "b", "x"), shown.keys)
        assertEquals(setOf(200.0, 176.0, 152.0), shown.values.map { it.bottom }.toSet())
        assertFalse(tracker.animating)
    }

    @Test
    fun makingRoomKeepsLabelsThatAreNotInTheWay() {
        val tracker = PanoramaLabelTracker()
        // e は横の位置が同じでも、縦に離れていてじゃまをしていない。
        val bottoms = mapOf("e" to 400.0)
        val low = arrayOf("b" to 300.0, "c" to 310.0, "d" to 320.0, "e" to 305.0)
        tracker.at(0, *low, bottoms = bottoms)
        tracker.at(300, *low, bottoms = bottoms)
        val all = arrayOf("a" to 305.0, *low)
        for (ms in 1000L..5000L step 16) {
            val e = tracker.at(ms, *all, bottoms = bottoms).getValue("e")
            assertEquals(1.0, e.alpha)
            assertEquals(400.0, e.bottom)
        }
        assertEquals(setOf("a", "b", "c", "e"), tracker.at(5016, *all, bottoms = bottoms).keys)
    }

    @Test
    fun zoomSlidesLabelsInsteadOfJumping() {
        val tracker = PanoramaLabelTracker()
        tracker.at(0, "a" to 300.0, "b" to 350.0, key = 1)
        assertEquals(176.0, tracker.at(300, "a" to 300.0, "b" to 350.0, key = 1).getValue("b").bottom)
        // 広がって重ならなくなると、下の段へ滑る。
        assertEquals(176.0, tracker.at(316, "a" to 300.0, "b" to 400.0, key = 2).getValue("b").bottom)
        assertTrue(tracker.at(400, "a" to 300.0, "b" to 400.0, key = 2).getValue("b").bottom in 180.0..199.0)
        assertEquals(200.0, tracker.at(900, "a" to 300.0, "b" to 400.0, key = 2).getValue("b").bottom)
    }

    @Test
    fun avoidsButtonsWhileTurning() {
        val tracker = PanoramaLabelTracker()
        val button = listOf(PanoramaLabels.Area(0.0, 170.0, 100.0, 210.0))
        tracker.at(0, "a" to 160.0, avoid = button)
        tracker.at(300, "a" to 160.0, avoid = button)
        tracker.at(316, "a" to 140.0, avoid = button)
        assertEquals(152.0, tracker.at(900, "a" to 140.0, avoid = button).getValue("a").bottom)
    }

    /** 上限を超える山を並べて 1 周し、濃さが急に変わらず、止まっている札どうしが重ならず、消えてすぐ戻る札が無いことを確かめる。 */
    @Test
    fun fullTurnHasNoBlinking() {
        checkFullTurn(withTags = false)
        checkFullTurn(withTags = true)
    }

    private fun checkFullTurn(withTags: Boolean) {
        val fov = 60.0
        val pxPerDeg = 844 / fov
        data class Peak(val id: String, val bearing: Double, val angle: Double, val width: Double, val tagged: Boolean)
        val peaks = mutableListOf<Peak>()
        for (i in 0 until 600) {
            val bearing = (i * 137.508) % 360
            val angle = (i * 53 % 300) / 100.0 - 1.5
            val tagged = withTags && i % 5 == 0
            peaks += Peak("$i", bearing, angle, 40.0 + i * 17 % 60, tagged)
            // 先に画面に入るよう、主峰より 0.5° 手前に幅の狭い前衛の札を置く。
            if (tagged) peaks += Peak("front-$i", bearing - 0.5, angle, 40.0, false)
        }
        for (speed in listOf(3.0, 10.0)) {
            val tracker = PanoramaLabelTracker()
            var before = emptyMap<String, Double>()
            val goneAt = HashMap<String, Long>()
            var offsetsBefore = emptyMap<String, Double>()
            var ms = 0L
            while (ms * speed / 1000 < 380) {
                val screen = PanoramaScreen(844.0, ms * speed / 1000 % 360, pxPerDeg, 195.0, 1.0)
                val near = peaks.filter { abs(Heading.delta(screen.headingDeg, it.bearing)) < fov / 2 + 6 }
                val candidates = near.map { (_, bearing, angle, width, tagged) ->
                    PanoramaLabels.Candidate(screen.x(bearing), screen.y(angle) - 10, width, 23.0, screen.y(angle),
                        tagged = tagged)
                }
                val shown = tracker.update(ms, near.map { it.id }, candidates, 844.0, 15, 0, 8.0, minTop = 100.0, maxBottom = 330.0)
                val now = shown.associate { near[it.index].id to it.alpha }
                for (id in now.keys + before.keys) {
                    assertTrue(abs((now[id] ?: 0.0) - (before[id] ?: 0.0)) <= 16.0 / PanoramaLabelTracker.FADE_MS + 1e-9, "$id at $ms")
                    if (id !in now) goneAt[id] = ms
                    if (id !in before) goneAt[id]?.let { assertTrue(ms - it > PanoramaLabelTracker.HOLD_MS - 100, "$id returned at $ms") }
                }
                // 札どうしが重なるのは、滑っている札がほかの札の前を通るあいだだけ。
                val offsets = shown.associate { near[it.index].id to it.bottom - candidates[it.index].bottom }
                val sliding = offsets.filter { (id, offset) -> abs(offset - (offsetsBefore[id] ?: offset)) > 0.01 }.keys
                offsetsBefore = offsets
                for (a in shown) for (b in shown) {
                    if (a.index >= b.index) continue
                    val across = abs(candidates[a.index].x - candidates[b.index].x) < (candidates[a.index].width + candidates[b.index].width) / 2
                    if (across && abs(a.bottom - b.bottom) < 22.9) {
                        assertTrue(near[a.index].id in sliding || near[b.index].id in sliding, "overlap at $ms")
                    }
                }
                before = now
                ms += 16
            }
        }
    }

    @Test
    fun dropsLoweredLabelWhenPeakGoesOutOfSight() {
        val tracker = PanoramaLabelTracker()
        fun at(ms: Long, peakY: Double) = tracker.update(
            ms, listOf("a"), listOf(PanoramaLabels.Candidate(300.0, peakY - 10, 80.0, 20.0, peakY)), width, 15, 0,
            edgeMargin = 8.0, minTop = 100.0, maxBottom = 400.0, visibleTop = 100.0,
        )
        // 山頂のすぐ上には置けないので、山頂の下へずらして出す。
        at(0, 105.0)
        assertTrue(at(300, 105.0).single().bottom > 105)
        assertTrue(tracker.isShown("a"))
        // 山頂が目盛りの裏に入ったら消す。
        at(310, 98.0)
        assertFalse(tracker.isShown("a"))
        assertTrue(at(700, 98.0).isEmpty())
    }

    @Test
    fun slidesLabelOffSummitOfNewPeak() {
        val tracker = PanoramaLabelTracker()
        val front = PanoramaLabels.Candidate(310.0, 195.0, 80.0, 20.0, 205.0)
        val back = PanoramaLabels.Candidate(300.0, 175.0, 80.0, 20.0, 185.0)
        fun at(ms: Long, vararg peaks: Pair<String, PanoramaLabels.Candidate>) =
            tracker.update(ms, peaks.map { it.first }, peaks.map { it.second }, width, 15, 0, edgeMargin = 8.0)
                .associate { peaks[it.index].first to it.bottom }
        at(0, "front" to front)
        assertEquals(195.0, at(300, "front" to front).getValue("front"))
        // 奥の山が出る前は動かさず、出るときに、その山頂を隠さない段へ滑らせて、あとは止まる。
        var ms = 400L
        while (ms < 6000) {
            at(ms, "front" to front, "back" to back)
            ms += 16
        }
        val settled = at(6000, "front" to front, "back" to back)
        assertEquals(setOf("front", "back"), settled.keys)
        assertTrue(settled.getValue("front") - 20 > 185 || settled.getValue("front") < 185)
        assertFalse(tracker.animating)
        assertEquals(settled, at(9000, "front" to front, "back" to back))
    }

    /** 山が多いときに向きを変えて止めたら、札も止まる。山頂を隠さない所へ動かす処理が、場所を空ける処理などと取り合って、動き続けないこと。 */
    @Test
    fun settlesAfterTurningStops() {
        for ((count, seed) in listOf(20 to 169, 20 to 218, 30 to 96, 30 to 118, 30 to 250, 40 to 31, 40 to 49, 40 to 131)) {
            // 両 OS で同じ並びになるよう、乱数は自前で作る。
            var state = seed * 7919L + count
            fun random(): Double {
                state = (state * 1103515245 + 12345) and 0x7fffffff
                return (state shr 8) / 8388608.0
            }
            val peaks = (0 until count).map { Triple(random() * 900 - 150, 200 + random() * 100, 40 + random() * 60) }
            val speed = (random() - 0.5) * 0.1
            val tracker = PanoramaLabelTracker()
            var ms = 0L
            while (ms < 24_600) {
                val moved = speed * minOf(ms, 9600L)
                tracker.update(
                    ms, peaks.indices.map { "$it" },
                    peaks.map { (x, peakY, w) -> PanoramaLabels.Candidate(x + moved, peakY - 10, w, 23.0, peakY) },
                    844.0, 15, 0, 8.0, minTop = 100.0, maxBottom = 330.0,
                )
                ms += 16
            }
            assertFalse(tracker.animating, "$count peaks, seed $seed")
        }
    }

    @Test
    fun reservesSummitSpaceUntilNearbyLabelFades() {
        val tracker = PanoramaLabelTracker(showFirstImmediately = true)
        fun frame(ms: Long, start: Int): List<String> {
            val ids = listOf("x", "主峰", "前衛", "a", "b").drop(start)
            val labels = listOf(320.0, 300.0, 306.0, 312.0, 318.0).drop(start).map { x ->
                PanoramaLabels.Candidate(x, 200.0, 70.0, 20.0, peakY = 215.0, tagged = x == 300.0)
            }
            return tracker.update(ms, ids, labels, width, 30, 0, edgeMargin = 8.0).map { ids[it.index] }
        }
        assertEquals(listOf("前衛", "a", "b"), frame(0, 2))
        frame(1000, 1)
        // 前衛の札が消えきる前に、主峰より先の順の山が入る。
        frame(1100, 0)
        assertEquals(listOf("主峰", "a", "b"), frame(1300, 0))
    }

    @Test
    fun waitsForDistantOrUntaggedPeaks() {
        for ((tagged, dx) in listOf(true to 11, false to 6)) {
            val tracker = PanoramaLabelTracker(showFirstImmediately = true)
            fun frame(ms: Long): List<Int> {
                val labels = listOf(0, dx, 15, 20).map { offset ->
                    PanoramaLabels.Candidate(300.0 + offset, 200.0, 80.0, 20.0, tagged = tagged && offset == 0)
                }
                val start = if (ms == 0L) 1 else 0
                return tracker.update(ms, listOf("a", "b", "c", "d").drop(start), labels.drop(start),
                    width, 30, 0, edgeMargin = 8.0).map { it.index + start }
            }
            frame(0)
            frame(100)
            assertEquals(listOf(1, 2, 3), frame(2099))
            frame(2100)
            assertTrue(0 in frame(2400))
        }
    }

    @Test
    fun fujiDoesNotWaitBehindHakusandakeWhenTurning() {
        val tracker = PanoramaLabelTracker()
        fun frame(ms: Long, x: Double): List<PanoramaLabelTracker.Shown> {
            // 左端から幅の狭い白山岳と周囲の札が先に入り、3 段とも埋まる。
            val labels = listOf(0, 6, 8, 18).map { dx ->
                PanoramaLabels.Candidate(x + dx, 200.0, if (dx == 0) 90.0 else 70.0, 20.0, peakY = 215.0, tagged = dx == 0 || dx == 8)
            }
            return tracker.update(ms, listOf("富士山", "白山岳", "a", "b"), labels, width, 30, 0, edgeMargin = 8.0)
        }
        frame(0, 42.0)
        assertEquals(listOf(1, 2, 3), frame(300, 42.0).map { it.index })
        frame(1000, 300.0)
        frame(1300, 300.0)
        // 近くてもタグのある a と、離れた b は元の段に残す。
        val shown = frame(1600, 300.0)
        assertTrue(shown.any { it.index == 0 && it.tappable })
        assertEquals(listOf(0, 2, 3), shown.map { it.index })
        assertEquals(listOf(200.0, 176.0, 152.0), shown.map { it.bottom })
    }

    @Test
    fun holdsLabelLevelsWhileZoomBounces() {
        val tracker = PanoramaLabelTracker(showFirstImmediately = true)
        val limit = arrayOf("a" to 260.0, "b" to 338.0)
        assertEquals(176.0, tracker.at(0, *limit).getValue("b").bottom)
        // 引き伸ばして横に空きができても段を変えず、山頂と一緒に 10 画素上がる。
        val pulled = tracker.at(50, "b" to 346.0, "a" to 252.0, "c" to 500.0, key = 1,
            bottoms = mapOf("b" to 190.0), fovDeg = 13.0)
        assertEquals(166.0, pulled.getValue("b").bottom)
        assertFalse("c" in pulled)
        assertFalse(tracker.animating)
        assertEquals(176.0, tracker.at(500, *limit).getValue("b").bottom)
        assertFalse(tracker.animating)
        // 通常の操作に戻れば新しい札も出せる。
        assertTrue("c" in tracker.at(600, *limit, "c" to 500.0))
    }

    @Test
    fun keepsLabelLevelsPastTheZoomOutLimit() {
        val tracker = PanoramaLabelTracker(showFirstImmediately = true)
        val limit = arrayOf("a" to 255.0, "b" to 345.0)
        assertEquals(200.0, tracker.at(0, *limit, fovDeg = 120.0).getValue("b").bottom)
        // 縮んで札が一時的に重なっても段を変えず、端から入った山の札も増やさない。
        for ((ms, fov) in listOf(50L to 140.0, 200L to 130.0)) {
            val pulled = tracker.at(ms, "a" to 260.0, "b" to 340.0, "c" to 520.0, key = fov, fovDeg = fov)
            assertEquals(setOf("a", "b"), pulled.keys)
            assertEquals(200.0, pulled.getValue("b").bottom)
            assertFalse(tracker.animating)
        }
        assertEquals(200.0, tracker.at(500, *limit, fovDeg = 120.0).getValue("b").bottom)
        assertFalse(tracker.animating)
    }

    @Test
    fun fadesContinueBeyondZoomLimits() {
        for (fov in listOf(13.0, 140.0)) {
            val tracker = PanoramaLabelTracker()
            tracker.at(0, "a" to 60.0)
            tracker.at(300, "a" to 20.0, "b" to 400.0)
            val half = tracker.at(450, "a" to 100.0, "b" to 400.0, fovDeg = fov)
            assertEquals(0.5, half.getValue("a").alpha)
            assertTrue(half.getValue("b").tappable)
            assertTrue(tracker.animating)
            val end = tracker.at(600, "a" to 100.0, "b" to 400.0, fovDeg = fov)
            assertFalse("a" in end)
            assertEquals(1.0, end.getValue("b").alpha)
            assertFalse(tracker.animating)
        }
    }
}
