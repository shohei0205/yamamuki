// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 視点が動く 3D の画面に山名を出すときの、山の選び方。全部の山を毎コマ調べると重いので、候補は少し間をあけて選び直し、
 * 手前の地形に隠れるかは 1 コマに数座ずつ調べる。[latitude]・[longitude] は地形の中心。iOS の DronePeaks と同じ。
 */
class DronePeaks(mountains: List<Mountain>, private val terrain: DroneTerrain, latitude: Double, longitude: Double) {
    /** [summit] は山頂の位置。 */
    class Peak(val mountain: Mountain, val summit: DroneTerrain.Spot, internal val reliefM: Double)

    /** 画面に入る山。[peak] は [peaks] の番号、[x]・[y] は山頂の画面での位置。 */
    class Spot(val peak: Int, val x: Double, val y: Double, val priority: Double, val visible: Boolean)

    val peaks: List<Peak>
    private var listed = emptyList<Int>()
    private var listedAt: Double? = null
    private val visible = HashMap<Int, Boolean>()
    private var cursor = 0

    init {
        val reach = terrain.grid.limitKm * 1000
        peaks = mountains.mapNotNull { m ->
            val (east, north) = GeoMath.localM(m.latitude, m.longitude, latitude, longitude)
            if (max(abs(east), abs(north)) >= reach) return@mapNotNull null
            val summit = terrain.summit(east, north)
            val peak = Peak(m, summit, terrain.reliefM(summit))
            peak to priority(peak, max(1000.0, hypot(east, north) - ROAM_M))
        }.sortedByDescending { it.second }.take(MAX_PEAKS).map { it.first }
    }

    /** 眺望([PanoramaPeak.priority])と同じく、山として見えている大きさが大きいほど、タグが多いほど先に出す。 */
    private fun priority(peak: Peak, distanceM: Double): Double =
        Math.toDegrees(atan2(peak.reliefM, distanceM)) + TerrainPanorama.TAG_BONUS_DEG * peak.mountain.tagCount

    /** 時刻 [time](秒)に、画面の近くに写る山。[labels] は、この結果で出し入れする札。 */
    fun spots(camera: DroneCamera, width: Double, height: Double, time: Double, labels: DroneLabels): List<Spot> {
        fun place(i: Int, marginX: Double, marginY: Double): Pair<Double, Double>? {
            val s = peaks[i].summit
            val at = camera.project(s.east, s.north, s.altitudeM, width, height) ?: return null
            return at.takeIf { it.first > -marginX && it.first < width + marginX && it.second > -marginY && it.second < height + marginY }
        }
        fun rank(i: Int): Double {
            val s = peaks[i].summit
            val dx = s.east - camera.east
            val dy = s.north - camera.north
            val dz = s.altitudeM - camera.altitudeM
            return priority(peaks[i], sqrt(dx * dx + dy * dy + dz * dz))
        }
        if (listedAt.let { it == null || time - it >= LIST_SECONDS }) {
            listedAt = time
            val near = peaks.indices.filter { place(it, width / 2, height / 4) != null }.map { it to rank(it) }.sortedByDescending { it.second }
            // 描いている札は、急に消えないよう必ず残す。
            listed = near.filterIndexed { k, (i, _) -> k < MAX_LISTED || labels.isDrawn(peaks[i].mountain.id) }.map { it.first }
            visible.keys.retainAll(listed.toSet())
        }
        val shown = listed.mapNotNull { i -> place(i, 80.0, 40.0)?.let { i to it } }
        for (k in 0 until min(CHECKS_PER_FRAME, shown.size)) {
            val i = shown[(cursor + k) % shown.size].first
            // 稜線すれすれの遠くの山で点滅しないよう、出している札は、少し深く隠れるまで残す。
            visible[i] = terrain.isVisible(peaks[i].summit, camera, slack = if (labels.isShown(peaks[i].mountain.id)) 0.005 else 0.0015)
        }
        cursor = if (shown.isEmpty()) 0 else (cursor + CHECKS_PER_FRAME) % shown.size
        return shown.map { (i, at) -> Spot(i, at.first, at.second, rank(i), visible[i] ?: false) }
    }

    private companion object {
        /** 前もって残しておく山の数と、画面の候補の数。 */
        const val MAX_PEAKS = 1500
        const val MAX_LISTED = 100

        /** 候補を選び直す間隔(秒)と、1 コマに見通しを調べる山の数。 */
        const val LIST_SECONDS = 0.2
        const val CHECKS_PER_FRAME = 10

        /** 視点が地点から離れる距離(m)。前もって山を選ぶときに、この分だけ近づくとみなす。 */
        const val ROAM_M = BenchmarkFlight.FAR_M
    }
}
