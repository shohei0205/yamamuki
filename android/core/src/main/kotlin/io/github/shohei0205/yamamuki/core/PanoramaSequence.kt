// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * 視点から見える斜面を方位ごとに記録する。画素の高さやテクスチャには依存しない。
 * 格子や目の高さが変われば作り直し、同じ方位なら拡大率や地図を変えても再利用する。
 */
class PanoramaSequence(val grid: PanoramaGrid, val eyeM: Double) {
    private val cache = LinkedHashMap<Long, Column>(128, 0.75f, true)
    private var bytes = 0

    /** 画面の左右に並ぶ列。各列の中には距離と角度だけを持ち、行番号は描くときに求める。 */
    class Frame internal constructor(internal val columns: Array<Column>) {
        /** GPU には画面の高さに交わる部分だけ送る。列の始まりの後に、各区間を 4 要素ずつ並べる。 */
        fun pack(view: PanoramaView): FloatArray {
            val starts = IntArray(columns.size)
            val ends = IntArray(columns.size)
            var size = columns.size + 1
            for ((x, col) in columns.withIndex()) {
                starts[x] = col.first(view, view.height)
                ends[x] = min(col.count, col.first(view, 0) + 1)
                size += 4 * (ends[x] - starts[x])
            }
            val out = FloatArray(size)
            var p = columns.size + 1
            for ((x, col) in columns.withIndex()) {
                out[x] = ((p - columns.size - 1) / 4).toFloat()
                for (i in starts[x] until ends[x]) {
                    val k = col.sample(i)
                    out[p++] = col.angle(i).toFloat()
                    out[p++] = if (k == 0) -1e30f else col.before(i).toFloat()
                    val d = TerrainPanorama.distances[k].toFloat()
                    out[p++] = if (col.ridge(i)) -d else d
                    out[p++] = if (k == 0) 0f else TerrainPanorama.distances[k - 1].toFloat()
                }
            }
            out[columns.size] = ((p - columns.size - 1) / 4).toFloat()
            return out
        }
    }

    /** 直前の点が尾根に隠れていても、その仰角を残す。別の斜面をつないで地図を引き伸ばさないため。 */
    internal class Column(val angles: DoubleArray, val samples: ShortArray) {
        val count get() = samples.size
        fun sample(i: Int) = abs(samples[i].toInt()) - 1
        fun ridge(i: Int) = samples[i] < 0
        fun angle(i: Int) = angles[2 * i]
        fun before(i: Int) = angles[2 * i + 1]
        val storage get() = 160 + count * 18

        fun first(view: PanoramaView, row: Int): Int {
            var lo = 0
            var hi = count
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (view.y(angle(mid)) >= row) lo = mid + 1 else hi = mid
            }
            return lo
        }
    }

    /** [from] から [until] までの列を先に準備する。離れた範囲は並行に計算できる。 */
    fun prepare(view: PanoramaView, from: Int = 0, until: Int = view.width): Frame {
        val distances = TerrainPanorama.distances
        val angles = DoubleArray(distances.size * 2)
        val samples = ShortArray(distances.size)
        val columns = Array(until - from) { index ->
            val degrees = view.leftDeg + (from + index + 0.5) * view.degPerPx
            // 拡大率を変えたときや北をまたぐときの丸め誤差だけを吸収する。
            val key = (degrees * 1e9).roundToLong().mod(360_000_000_000L)
            synchronized(cache) { cache[key] } ?: run {
                val bearing = Math.toRadians(degrees)
                val se = sin(bearing)
                val ce = cos(bearing)
                var highest = Double.NEGATIVE_INFINITY
                var previousHeight = 0.0
                var slope = highest
                var last = 0.0
                var n = 0
                for (k in distances.indices) {
                    val d = distances[k]
                    if (d > grid.reachKm) break
                    val h = TerrainPanorama.surfaceM(grid.heightAt(d * se, d * ce))
                    val dh = h - eyeM - TerrainPanorama.drops[k]
                    val gradient = dh / (d * 1000)
                    // 手前に隠れる点の逆正接は求めない。ほぼ同じ傾きなら元の角度で比較する。
                    if (gradient >= slope - 1e-12) {
                        val angle = Math.toDegrees(atan2(dh, d * 1000))
                        if (angle < highest) {
                            previousHeight = dh
                            continue
                        }
                        val previous = when {
                            k == 0 -> Double.NEGATIVE_INFINITY
                            last == distances[k - 1] -> highest
                            else -> Math.toDegrees(atan2(previousHeight, distances[k - 1] * 1000))
                        }
                        slope = gradient
                        // 同じ行の途中でも距離を進めて、稜線の判定を画素数に依存させない。
                        val ridge = d - last > max(TerrainPanorama.RIDGE_MIN_KM, last * TerrainPanorama.RIDGE_RATIO)
                        samples[n] = (if (ridge) -(k + 1) else k + 1).toShort()
                        angles[n * 2] = angle
                        angles[n * 2 + 1] = previous
                        n++
                        last = d
                        highest = angle
                    }
                    previousHeight = dh
                }
                val col = Column(angles.copyOf(2 * n), samples.copyOf(n))
                synchronized(cache) {
                    bytes += col.storage - (cache.put(key, col)?.storage ?: 0)
                    while (bytes > 24 * 1024 * 1024) {
                        val it = cache.values.iterator()
                        bytes -= it.next().storage
                        it.remove()
                    }
                }
                col
            }
        }
        return Frame(columns)
    }

    fun join(parts: List<Frame>): Frame = Frame(parts.flatMap { it.columns.asList() }.toTypedArray())
}
