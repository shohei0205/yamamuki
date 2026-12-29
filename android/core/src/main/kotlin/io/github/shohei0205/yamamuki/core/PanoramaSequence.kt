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
    // 正の値から 1 を引いた上位 7 ビットに、空との境かどうかと先頭行の端数を持つ。
    internal class Strip(val top: Double, val step: Double, val values: IntArray,
                         val levels: IntArray = IntArray(0)) {
        // 線がある行だけに濃さを持つ。下位 6 ビットは通常の地表での不透明度（%）。
        fun level(row: Int) = levels.firstOrNull { it shr 6 == row }?.and(63) ?: 45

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
            for (i in 0 until size) {
                val p = positions[i]
                out[p] = (out[p] and -0x1000000) or (pixels[offset + i] and 0xffffff)
            }
        }
    }

    /** 地形画像とは別に保持する線の位置。1/64 行を単位とし、画像の差分と同じ範囲を写す。 */
    class Lines(val width: Int, val height: Int) {
        private val columns = Array(width) { IntArray(0) }
        fun rows(x: Int) = IntArray(columns[x].size) { columns[x][it] shr 6 }
        fun joinedRows() = joinedRidges().map { col -> IntArray(col.size) { col[it] shr 6 } }.toTypedArray()

        // 位置と濃さを一緒に移動する。上位は 1/64 行単位の位置、下位 6 ビットは濃さ。
        private fun position(item: Int) = item shr 6

        // 両端で線の向きが続く短い切れ目だけを補う。差分更新用の元の列は変えない。
        fun joinedRidges(): Array<IntArray> {
            val result = columns.copyOf()
            fun nearest(x: Int, y: Int): Int? = columns[x].minByOrNull { abs(position(it) - y) }
            for (x in 1 until width - 3) for (item in columns[x]) {
                val y = position(item)
                if (result[x + 1].any { abs(position(it) - y) <= 64 }) continue
                val before = nearest(x - 1, y) ?: continue
                val slope = y - position(before)
                if (abs(slope) > 64) continue
                for (step in 2..minOf(4, width - 2 - x)) {
                    val end = nearest(x + step, y + slope * step) ?: continue
                    val delta = position(end) - y
                    if (abs(delta - slope * step) > 64 || abs(delta) > 64 * step) continue
                    val after = nearest(x + step + 1, position(end)) ?: break
                    if (abs(position(after) - position(end)) > 64 || abs((position(after) - position(end)) * step - delta) > 64) break
                    fun row(i: Int) = y + delta * i / step
                    if ((1 until step).any { i -> result[x + i].any { abs(position(it) - row(i)) <= 64 } }) break
                    for (i in 1 until step) {
                        val level = ((item and 63) * (step - i) + (end and 63) * i) / step
                        result[x + i] = result[x + i] + (row(i) * 64 + level)
                    }
                    break
                }
            }
            return result
        }

        fun copy(source: Lines, sx: Int, sy: Int, dx: Int, dy: Int, w: Int, h: Int) {
            for (i in 0 until w) {
                val input = source.columns[sx + i]
                val old = columns[dx + i]
                if (sy == 0 && dy == 0 && h == height && h == source.height) {
                    columns[dx + i] = input
                    continue
                }
                val first = input.indexOfFirst { it >= sy * 4096 }
                if (first < 0) continue
                var end = first
                while (end < input.size && input[end] < (sy + h) * 4096) end++
                val result = old.copyOf(old.size + end - first)
                for (j in first until end) result[old.size + j - first] = input[j] + (dy - sy) * 4096
                if (old.isNotEmpty()) result.sort()
                columns[dx + i] = result
            }
        }

        /** 列の担当範囲は重ならない。地表色には空との境の透明度だけを反映する。 */
        fun terrain(frame: Colors, pixels: IntArray, from: Int, until: Int, offset: Int = 0, firstX: Int = 0) {
            val stride = pixels.size / height
            for (x in from until until) {
                val slice = frame.slices[x]
                var rows = IntArray(8)
                var count = 0
                var p = firstX + x
                for (y in 0 until height) {
                    val code = slice.strip.values[slice.first + y]
                    if (code <= 0) pixels[p] = code else {
                        val edge = (code - 1) ushr 24
                        val q = if (edge >= 64) edge - 63 else edge
                        val color = -(((code - 1) and 0xffffff) + 1)
                        // 山同士の境でも、線と同じ行の端数だけ奥の斜面の色を残す。
                        val above = if (y > 0) slice.strip.values[slice.first + y - 1] else 0
                        pixels[p] = when {
                            y == 0 || q == 0 -> color
                            edge >= 64 -> TerrainPanorama.skyEdge(color, q)
                            above == 0 -> color
                            else -> {
                                val far = if (above < 0) above else -(((above - 1) and 0xffffff) + 1)
                                PanoramaPalette.VIEW.blend(color, far, q / 64.0)
                            }
                        }
                        if (y > 0 && y < height - 2) {
                            if (count == rows.size) rows = rows.copyOf(count * 2)
                            rows[count++] = (y * 64 + q) * 64 + slice.strip.level(slice.first + y)
                        }
                    }
                    p += stride
                }
                columns[offset + x] = rows.copyOf(count)
            }
        }
    }

    class Colors internal constructor(internal val slices: Array<Slice>, val height: Int, private val shade: Double) {
        /** 各担当列の地表色を直接書き、稜線だけを転送順に集める。 */
        fun collectRidges(out: IntArray, from: Int = 0, until: Int = slices.size): Ridges {
            val width = slices.size
            require(out.size == width * height)
            val ridges = Ridges(max(16, (until - from) * 4))
            write(out, from, until, 0, ridges)
            return ridges
        }

        internal fun pack(): DoubleArray {
            val data = DoubleArray(slices.size * height)
            for ((x, slice) in slices.withIndex()) {
                for (y in 0 until height) data[y * slices.size + x] = slice.strip.values[slice.first + y].toDouble()
            }
            return data
        }

        fun draw(out: IntArray, from: Int = 0, until: Int = slices.size, firstX: Int = 0) {
            write(out, from, until, firstX, null)
        }

        private fun write(out: IntArray, from: Int, until: Int, firstX: Int, ridges: Ridges?) {
            val width = out.size / height
            require(firstX >= 0 && firstX + until <= width)
            for (x in from until until) {
                val slice = slices[x]
                val data = slice.strip.values
                var previousShade = shade
                var tailShade = shade
                var previous = -1
                var tail = 0
                var p = firstX + x
                for (y in 0 until height) {
                    val code = data[slice.first + y]
                    if (code <= 0 && previous < 0 && tail == 0) {
                        out[p] = code
                        p += width
                        continue
                    }
                    val edge = if (code > 0 && y > 0) (code - 1) ushr 24 else -1
                    val q = if (edge >= 64) edge - 63 else max(0, edge)
                    var value = if (code > 0) -(((code - 1) and 0xffffff) + 1) else code
                    if (edge >= 64) value = TerrainPanorama.skyEdge(value, q)
                    val currentShade = if (edge < 0) shade else TerrainPanorama.fadedShade(shade, slice.strip.level(slice.first + y))
                    if (y < height - 2) {
                        // 端数のある行は CPU で調整し、全幅が線に入る部分だけ GPU に渡す。
                        val full = edge >= 0 && (edge >= 64 || q == 0)
                        if (edge >= 0 && !full) value = TerrainPanorama.darken(value, currentShade + (1 - currentShade) * q / 64)
                        if (ridges != null && currentShade == shade && previousShade == shade && tail == 0 && (full || previous >= 0)) {
                            val rgb = value or -0x1000000
                            ridges.add(p, if (full && previous >= 0) rgb else -rgb)
                        } else {
                            if (full) value = TerrainPanorama.darken(value, currentShade)
                            if (previous >= 0) value = TerrainPanorama.darken(value, previousShade)
                            if (tail > 0) value = TerrainPanorama.darken(value, 1 - (1 - tailShade) * tail / 64)
                        }
                    }
                    out[p] = value
                    tail = if (previous >= 64) previous - 63 else max(0, previous)
                    tailShade = previousShade
                    previousShade = currentShade
                    previous = edge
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
            val levels = ArrayList<Int>()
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
                    sequence = one, markRidges = true) { row, level ->
                    if (start + row >= first) levels.add((start + row) * 64 + level)
                }
                if (buffer !== values) buffer.copyInto(values, first, first - start)
            }
            if (offset == null) fill(0, view.height)
            else {
                // 以前の先頭行には、直上の斜面との境界の情報がない。
                val first = max(0, 1 - offset)
                val end = min(view.height, old.values.size - offset)
                if (first < end) old.values.copyInto(values, first, first + offset, end + offset)
                for (item in old.levels) {
                    val row = (item shr 6) - offset
                    if (row in first until end) levels.add(item - offset * 64)
                }
                fill(0, first)
                fill(end, view.height)
            }
            val strip = Strip(view.topDeg, view.degPerPx, values, levels.toIntArray())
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
        val storage get() = 208 + count * 18 + (strip?.let { it.values.size + it.levels.size } ?: 0) * 4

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
