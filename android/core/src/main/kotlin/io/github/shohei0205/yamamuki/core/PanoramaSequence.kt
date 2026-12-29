// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * 視点から見える斜面を方位ごとに記録する。画素の高さやテクスチャには依存しない。
 * 格子・目の高さ・地表・地図が変われば作り直す。色は仰角の刻みが合う範囲だけ使い回す。
 */
class PanoramaSequence(val grid: PanoramaGrid, val eyeM: Double, val cover: PanoramaCover? = null, val texture: PanoramaTexture? = null) {
    private var materials: PanoramaMaterials? = null

    companion object {
        /** 本番と拡大・先読みで同じ陰影と地表色を使う。全段の計算が終わってから公開する。 */
        suspend fun prepared(grid: PanoramaGrid, eyeM: Double, cover: PanoramaCover?, texture: PanoramaTexture?): PanoramaSequence {
            val sequence = PanoramaSequence(grid, eyeM, cover, texture)
            sequence.materials = PanoramaMaterials.build(grid, cover, prepareLand = texture == null)
            return sequence
        }
    }

    private val cache = LinkedHashMap<Long, Column>(128, 0.75f, true)
    private var bytes = 0

    /** 画面の左右に並ぶ列。各列の中には距離と角度だけを持ち、行番号は描くときに求める。 */
    class Frame internal constructor(internal val columns: Array<Column>, internal val neighbors: Neighbors? = null,
                                     internal val materials: PanoramaMaterials? = null)

    internal class Neighbors(val left: Slice, val right: Slice, val first: Int) {
        /** 空と尾根の境界や、色が大きく変わる地図の線では元の地表位置を調べる。 */
        fun color(row: Int): Int {
            val a = left.strip.values[left.first + first + row]
            val b = right.strip.values[right.first + first + row]
            if (a >= 0 || b >= 0) return 0
            if (a == b) return a
            if (abs((a and 255) - (b and 255)) > 12 ||
                abs((a shr 8 and 255) - (b shr 8 and 255)) > 12 ||
                abs((a shr 16 and 255) - (b shr 16 and 255)) > 12) return 0
            return (a and b) + (((a xor b) and 0xfefefe) ushr 1)
        }
    }

    // 通常の不透明色は負の Int、稜線の先頭は符号を反転した正の値、空は 0。
    // RGB を含む絶対値は 2 の 24 乗以下なので、GPU に Float で渡しても欠けない。
    internal class Strip(val top: Double, val step: Double, val values: IntArray) {
        fun offset(view: PanoramaView): Int? {
            if (step != view.degPerPx) return null
            val shift = (top - view.topDeg) / step
            val row = shift.roundToInt()
            return row.takeIf { abs(shift - it) < 1e-7 && it < values.size && it > -view.height }
        }
    }

    internal class Slice(val strip: Strip, val first: Int)

    /** GPU には稜線で暗くする画素だけを渡す。負なら直上にも稜線があり、同じ色を 2 回暗くする。 */
    class Ridges internal constructor(capacity: Int) {
        private var positions = IntArray(capacity)
        var codes = FloatArray(capacity)
            private set
        var size = 0
            private set

        internal fun add(position: Int, code: Int) {
            if (size == positions.size) {
                positions = positions.copyOf(size * 2)
                codes = codes.copyOf(size * 2)
            }
            positions[size] = position
            codes[size++] = code.toFloat()
        }

        fun applyTo(out: IntArray, pixels: IntArray, offset: Int) {
            for (i in 0 until size) out[positions[i]] = pixels[offset + i]
        }
    }

    class Colors internal constructor(internal val slices: Array<Slice>, val height: Int, private val shade: Double) {
        /** 各担当列の地表色を直接書き、稜線だけを転送順に集める。 */
        fun collectRidges(out: IntArray, from: Int = 0, until: Int = slices.size): Ridges {
            val width = slices.size
            require(out.size == width * height)
            val ridges = Ridges(max(16, (until - from) * 4))
            for (x in from until until) {
                val slice = slices[x]
                val data = slice.strip.values
                var previous = false
                var p = x
                for (y in 0 until height) {
                    val code = data[slice.first + y]
                    val ridge = code > 0 && y > 0
                    val value = -abs(code)
                    out[p] = value
                    if ((ridge || previous) && y < height - 2) {
                        ridges.add(p, if (ridge && previous) value else -value)
                    }
                    previous = ridge
                    p += width
                }
            }
            return ridges
        }

        internal fun pack(): FloatArray {
            val data = FloatArray(slices.size * height)
            for ((x, slice) in slices.withIndex()) {
                for (y in 0 until height) data[y * slices.size + x] = slice.strip.values[slice.first + y].toFloat()
            }
            return data
        }

        fun draw(out: IntArray, from: Int = 0, until: Int = slices.size, firstX: Int = 0) {
            val width = out.size / height
            require(firstX >= 0 && firstX + until <= width)
            for (x in from until until) {
                val slice = slices[x]
                val data = slice.strip.values
                var previous = false
                var p = firstX + x
                for (y in 0 until height) {
                    val code = data[slice.first + y]
                    val ridge = code > 0 && y > 0
                    var value = -abs(code)
                    if (y < height - 2) {
                        if (ridge) value = TerrainPanorama.darken(value, shade)
                        if (previous) value = TerrainPanorama.darken(value, shade)
                    }
                    out[p] = value
                    previous = ridge
                    p += width
                }
            }
        }
    }

    /** 色は仰角の間隔が揃うときだけ再利用する。上下に動かしたら欠けた部分だけ生成する。 */
    fun colors(view: PanoramaView, from: Int = 0, until: Int = view.width): Colors {
        // 北を基準に 1 列おきに色を計算する。分割位置やスクロールによって基準の列がずれないようにする。
        val interpolate = view.degPerPx <= 0.03 && until > from
        val origin = (view.leftDeg / view.degPerPx).roundToLong()
        fun middle(x: Int) = interpolate && (origin + x) % 2L != 0L
        val begin = if (middle(from)) from - 1 else from
        val end = if (middle(until - 1)) until + 1 else until
        val columns = prepare(view, begin, end).columns
        fun slice(x: Int, left: Slice? = null, right: Slice? = null): Slice {
            val column = columns[x - begin]
            val old = column.strip
            val offset = old?.offset(view)
            if (offset != null && offset >= 0 && offset + view.height <= old.values.size) {
                return Slice(old, offset)
            }
            val values = IntArray(view.height)
            fun fill(first: Int, end: Int) {
                if (first >= end) return
                // 稜線の開始を判定するため、上に 1 行余分に含める。
                val start = max(0, first - 1)
                val neighbors = if (left != null && right != null) Neighbors(left, right, start) else null
                val one = Frame(arrayOf(column), neighbors, materials)
                val v = view.copy(leftDeg = view.leftDeg + x * view.degPerPx, spanDeg = view.degPerPx,
                    topDeg = view.topDeg - start * view.degPerPx, bottomDeg = view.topDeg - end * view.degPerPx)
                val buffer = if (start == 0 && end == view.height) values else IntArray(end - start)
                TerrainPanorama.render(grid, eyeM, v, PanoramaPalette.VIEW, buffer, cover = cover, texture = texture,
                    sequence = one, markRidges = true)
                if (buffer !== values) buffer.copyInto(values, first, first - start)
            }
            if (offset == null) fill(0, view.height)
            else {
                // 以前の先頭行には、直上の斜面との境界の情報がない。
                val first = max(0, 1 - offset)
                val end = min(view.height, old.values.size - offset)
                if (first < end) old.values.copyInto(values, first, first + offset, end + offset)
                fill(0, first)
                fill(end, view.height)
            }
            val strip = Strip(view.topDeg, view.degPerPx, values)
            synchronized(cache) {
                if (cache[column.key] === column) {
                    bytes -= column.storage
                    column.strip = strip
                    bytes += column.storage
                    trim()
                }
            }
            return Slice(strip, 0)
        }
        var anchor = if (begin < from) slice(begin) else null
        val slices = Array(until - from) { i ->
            val x = from + i
            if (middle(x)) {
                val left = checkNotNull(anchor)
                val right = slice(x + 1)
                anchor = right
                slice(x, left, right)
            } else if (interpolate && x > from) {
                checkNotNull(anchor)
            } else {
                slice(x).also { anchor = it }
            }
        }
        return Colors(slices, view.height, texture?.ridgeShade ?: PanoramaPalette.VIEW.ridgeShade)
    }

    fun combine(parts: List<Colors>) = Colors(parts.flatMap { it.slices.asList() }.toTypedArray(),
        parts.first().height, texture?.ridgeShade ?: PanoramaPalette.VIEW.ridgeShade)

    private fun trim() {
        while (bytes > 24 * 1024 * 1024) {
            val it = cache.values.iterator()
            bytes -= it.next().storage
            it.remove()
        }
    }

    /** 直前の点が尾根に隠れていても、その仰角を残す。別の斜面をつないで地図を引き伸ばさないため。 */
    internal class Column(val key: Long, val angles: DoubleArray, val samples: ShortArray) {
        val count get() = samples.size
        fun sample(i: Int) = abs(samples[i].toInt()) - 1
        fun ridge(i: Int) = samples[i] < 0
        fun angle(i: Int) = angles[2 * i]
        fun before(i: Int) = angles[2 * i + 1]
        @Volatile var strip: Strip? = null
        val storage get() = 208 + count * 18 + (strip?.values?.size ?: 0) * 4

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
                val col = Column(key, angles.copyOf(2 * n), samples.copyOf(n))
                synchronized(cache) {
                    bytes += col.storage - (cache.put(key, col)?.storage ?: 0)
                    trim()
                }
                col
            }
        }
        return Frame(columns)
    }

    fun join(parts: List<Frame>): Frame = Frame(parts.flatMap { it.columns.asList() }.toTypedArray())
}
