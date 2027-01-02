// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.nextUp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 方位盤の背景に貼る地表の画像 1 枚の範囲。中心から東西南北へ [radiusKm] の正方形で、北が上。
 * 画像の中の位置は、山と同じく中心からの距離と方位で決める(方位盤の上で山とずれないように)。
 */
data class SurfaceFrame(
    val centerLat: Double, val centerLon: Double, val radiusKm: Double,
    val onlineLevel: SurfaceLevel? = null,
    val onlineView: SurfaceRaster.Viewport? = null,
    // 取得範囲が移っても、タイルは山と同じ観測点から投影する。
    val onlineOrigin: MapCenter? = null,
) {
    val projectionCenter: MapCenter get() = onlineOrigin ?: MapCenter(centerLat, centerLon)
}

/**
 * 地表のタイルを、方位盤に貼る 1 枚の画像に並べ直す。
 *
 * タイルは Web メルカトルで、方位盤は現在地からの距離と方位の平面図なので、タイルをそのまま貼ると継ぎ目がずれる。
 * そこで、表示している場所を中心に北が上の広域画像と詳細画像を作り、方位盤では一緒に回して貼る。オンライン地図では実画面の縮尺で選んだタイルを直接描く。
 * 画像は、表示する場所や表示範囲が大きく変わったときだけ作り直す([needsRender])。
 */
object SurfaceRaster {
    /** 画像の一辺の画素数。 */
    const val SIZE = 1280

    /** 画面のいちばん遠い端までの距離の、表示範囲(現在地から画面上端まで)に対する比。画面の角と、上端より上の余白の分。 */
    const val REACH = 1.2

    /** 作る画像の半径を、画面に要る半径よりどれだけ広くするか。少し動かしたくらいでは作り直さないための余裕。 */
    private const val MARGIN = 1.5

    /** 画像の半径の刻み。拡縮のたびに作り直さないよう、段階にする。 */
    private const val MIN_RADIUS_KM = 2.0
    private val RADIUS_STEP = sqrt(2.0)

    /** 画像が、今の表示範囲に合う半径のこの倍より広くなったら、粗すぎるので作り直す。 */
    private const val TOO_WIDE = 2.0

    /** 緯度経度を正確に求める格子の間隔(画素)。間の画素は、格子の値から直線で求める。 */
    private const val GRID = 32

    /** 表示範囲 [rangeKm] のときに作る画像の半径。 */
    fun radiusKm(rangeKm: Double): Double {
        val needed = rangeKm * REACH * MARGIN
        var radius = MIN_RADIUS_KM
        while (radius < needed) radius *= RADIUS_STEP
        return radius
    }

    // 作成する画像の中心だけを緯度・経度 0.00025 度刻みにする。表示位置は丸めない。
    // 移動の履歴にかかわらず同じ画像を選び、格子内の GPS の揺れでは作り直さない。
    fun detailFrame(lat: Double, lon: Double, rangeKm: Double): SurfaceFrame {
        fun snap(value: Double) = floor(value * 4000.0 + 0.5) / 4000.0
        return SurfaceFrame(snap(lat), snap(lon), radiusKm(rangeKm))
    }

    /**
     * 画像を作り直すか。まだ無いとき、画面が画像からはみ出すとき、画像が粗すぎるときに作り直す。
     * [centerLat]・[centerLon] は画面の基準の位置(ヘディングアップでは現在地、手動位置モードでは動かした先)。
     */
    fun needsRender(frame: SurfaceFrame?, centerLat: Double, centerLon: Double, rangeKm: Double, prefetch: Boolean = false): Boolean {
        if (frame == null) return true
        val drift = GeoMath.distanceKm(frame.centerLat, frame.centerLon, centerLat, centerLon)
        // 先読みでは余白を使い切る前に次の範囲の準備を始める。
        val reach = rangeKm * REACH * (if (prefetch) 1.25 else 1.0)
        if (drift + reach > frame.radiusKm) return true
        // 拡大中は次の解像度の準備を、通常の作り直しより 1 段早める。
        val limit = if (prefetch) 1.5 else TOO_WIDE
        return frame.radiusKm > radiusKm(rangeKm) * limit
    }

    // 拡大前の画像は、今の下絵が画面を覆えず、元の画像なら端まで届く間だけ使う。
    // 粗さは問わず、描画原点から最も遠い角までの距離で判定する。
    fun useWiderPreview(current: SurfaceFrame?, wider: SurfaceFrame, lat: Double, lon: Double, reachKm: Double): Boolean {
        fun covers(frame: SurfaceFrame) = frame.radiusKm >= reachKm &&
            GeoMath.distanceKm(frame.centerLat, frame.centerLon, lat, lon) <= frame.radiusKm - reachKm
        return (current == null || (current.radiusKm < wider.radiusKm && !covers(current))) && covers(wider)
    }

    // CPU でも余白がなくなる前に次の詳細画像を準備し、同じ範囲は二度描かない。
    fun cpuDetailFrame(current: SurfaceFrame?, lat: Double, lon: Double, rangeKm: Double): SurfaceFrame? {
        if (!needsRender(current, lat, lon, rangeKm, prefetch = true)) return null
        return detailFrame(lat, lon, rangeKm).takeUnless { it == current }
    }

    fun useMapPreview(
        detail: SurfaceFrame?, complete: Boolean, preview: SurfaceFrame, lat: Double, lon: Double, rangeKm: Double,
    ): Boolean {
        if (detail == null) return true
        if (complete && !needsRender(detail, lat, lon, rangeKm)) return false
        if (!needsRender(preview, lat, lon, rangeKm)) return true
        // 次の画像が届くまで、同じ縮尺なら画面中心に近い方のタイルを残す。
        if (preview.radiusKm != detail.radiusKm) return false
        return GeoMath.distanceKm(preview.centerLat, preview.centerLon, lat, lon) <
            GeoMath.distanceKm(detail.centerLat, detail.centerLon, lat, lon)
    }

    const val PREVIEW_SIZE = SIZE / 2

    // 前の広域画像の外まで一気に動いたら、画素数を 1/4 にして表示を急ぐ。
    fun previewSizeForMove(previous: SurfaceFrame?, next: SurfaceFrame, online: Boolean = false): Int {
        if (online || previous == null) return PREVIEW_SIZE
        val drift = GeoMath.distanceKm(previous.centerLat, previous.centerLon, next.centerLat, next.centerLon)
        return if (drift >= previous.radiusKm) PREVIEW_SIZE / 2 else PREVIEW_SIZE
    }

    // 初回と同じズームでの移動は届いた分から表示する。別のズームは全区画の取得が終わるまで待つ。
    fun canShowTiles(current: Int?, next: Int, complete: Boolean): Boolean =
        current == null || current == next || complete

    // 同じズームの隣接タイルから、補間に使う四辺と四隅を 1 画素ずつ取る。
    // 座標は元画像の左上から数える。隣が未取得なら自分の端を延ばす。
    class TileBorder(private val dx: Int, private val dy: Int) {
        private val side = OnlineSurface.TILE_PIXELS
        fun neighbor(tile: SurfaceTile) = SurfaceTile(tile.z, tile.x + dx, tile.y + dy)
        val x = if (dx < 0) 0 else if (dx > 0) side + 1 else 1
        val y = if (dy < 0) 0 else if (dy > 0) side + 1 else 1
        val width = if (dx == 0) side else 1
        val height = if (dy == 0) side else 1
        private fun source(offset: Int) = if (offset > 0) side - 1 else 0
        fun sourceX(adjacent: Boolean) = source(if (adjacent) -dx else dx)
        fun sourceY(adjacent: Boolean) = source(if (adjacent) -dy else dy)
    }

    val tileBorders = (-1..1).flatMap { y ->
        (-1..1).filterNot { x -> x == 0 && y == 0 }.map { x -> TileBorder(x, y) }
    }

    /** 隣り合う区画の辺は同じ世界座標から計算する。頂点は中心から東・南への距離（km）。 */
    class TileMesh(frame: SurfaceFrame, val tile: SurfaceTile) {
        val divisions = 1 shl (13 - tile.z).coerceIn(0, 3)
        val vertices = FloatArray((divisions + 1) * (divisions + 1) * 2)
        init {
            val count = SurfaceTiles.tileCount(tile.z) * divisions
            val origin = frame.projectionCenter
            var i = 0
            for (y in 0..divisions) {
                val lat = SurfaceTiles.latitude((tile.y * divisions + y) / count)
                for (x in 0..divisions) {
                    val lon = SurfaceTiles.longitude((tile.x * divisions + x) / count)
                    val p = DialGeometry.project(
                        GeoMath.distanceKm(origin.latitude, origin.longitude, lat, lon),
                        GeoMath.bearingDeg(origin.latitude, origin.longitude, lat, lon), 0.0,
                    )
                    vertices[i++] = p.x.toFloat()
                    vertices[i++] = -p.y.toFloat()
                }
            }
        }

        // 格子を半分にすると、消える頂点は水平・垂直・右上から左下への辺の中点になる。
        // 各段の最大のずれを足し、元の格子からのずれの上限を求める。
        private val errorsKm by lazy {
            DoubleArray(divisions.countTrailingZeroBits()).also { errors ->
                for (level in errors.indices) {
                    val h = 1 shl level
                    var worst = 0.0
                    for (y in 0..divisions step h) for (x in 0..divisions step h) {
                        val dx = x and h
                        val dy = y and h
                        if (dx == 0 && dy == 0) continue
                        val i = 2 * (y * (divisions + 1) + x)
                        val offset = 2 * (dy * (divisions + 1) - dx)
                        fun delta(j: Int) = vertices[j] - (vertices[j - offset].toDouble() + vertices[j + offset]) / 2
                        worst = maxOf(worst, kotlin.math.hypot(delta(i), delta(i + 1)))
                    }
                    errors[level] = errors.getOrElse(level - 1) { 0.0 } + worst
                }
            }
        }

        fun drawingStep(pixelsPerKm: Double): Int {
            var step = 1
            for (error in errorsKm) {
                if (error * pixelsPerKm > 0.5) break
                step *= 2
            }
            return step
        }
    }

    // 広い範囲では一度のフリックで数百 km 動くので、広域画像の更新を早める。
    fun fastPreview(rangeKm: Double) = rangeKm >= 160.0

    // 広域画像の中心を進行方向にずらした直後は、同じ場所で作り直さないだけの余裕を残す。
    fun previewFrame(previous: SurfaceFrame?, lat: Double, lon: Double, rangeKm: Double, online: Boolean = false): SurfaceFrame? {
        val radius = radiusKm(rangeKm)
        // オンライン地図は拡大したら新しい縮尺のキャッシュを探す。
        val maxRadius = if (online) 2 * radius else 4 * radius
        val reserve = if (!online && fastPreview(rangeKm)) 1.25 * radius else radius
        if (previous != null && previous.radiusKm <= maxRadius &&
            GeoMath.distanceKm(previous.centerLat, previous.centerLon, lat, lon) + reserve <= previous.radiusKm
        ) return null
        // 同じ縮尺で移動したら、後方の詳細範囲を残しつつ進行方向を先読みする。
        if (previous != null && previous.radiusKm == 2 * radius) {
            val bearing = GeoMath.bearingDeg(lat, lon, previous.centerLat, previous.centerLon) + 180
            val (aheadLat, aheadLon) = GeoMath.destination(lat, lon, radius / 2, bearing)
            return SurfaceFrame(aheadLat, aheadLon, 2 * radius)
        }
        return SurfaceFrame(lat, lon, 2 * radius)
    }

    /** [frame] の画像の 1 画素の長さ(m)。 */
    fun metersPerPixel(frame: SurfaceFrame, size: Int = SIZE): Double = frame.radiusKm * 2000.0 / size

    /**
     * 出力の 2 画素分の距離に収まる最も粗い段を選ぶ。該当しなければ最も細かい段、段が無ければ null。
     */
    fun chooseLevel(
        levels: List<SurfaceLevel>, frame: SurfaceFrame, size: Int = SIZE, view: Viewport? = null,
    ): SurfaceLevel? {
        // 操作停止後は、画面用画像の画素数の上限を反映した倍率を使う。
        val target = if (view != null) 1000.0 / view.pixelsPerKm else metersPerPixel(frame, size)
        return chooseLevel(levels, frame, 2 * target)
    }

    // 移動中と停止後で地名や道路が切り替わらないよう、実画面の縮尺で一度だけ選ぶ。
    fun onlineFrame(surface: OnlineSurface, lat: Double, lon: Double, rangeKm: Double, chartPixels: Double): SurfaceFrame {
        val frame = SurfaceFrame(lat, lon, radiusKm(rangeKm))
        val level = chooseLevel(surface.levels, frame, target = 4000.0 * rangeKm / chartPixels)
        return frame.copy(onlineLevel = level)
    }

    private fun chooseLevel(levels: List<SurfaceLevel>, frame: SurfaceFrame, target: Double): SurfaceLevel? {
        val coarseFirst = levels.sortedByDescending { SurfaceTiles.metersPerPixel(it, frame.centerLat) }
        // 単位換算で境界値が丸められても、同じ解像度なら粗い段を選ぶ。
        val limit = target.nextUp()
        return coarseFirst.firstOrNull { SurfaceTiles.metersPerPixel(it, frame.centerLat) <= limit } ?: coarseFirst.lastOrNull()
    }

    /** 補間の重みを整数で持つときの 1.0。 */
    private const val WEIGHT_ONE = 256

    /** 濃さ 255 を、補間の重みを掛けた値で持つときの値(重みの合計は [WEIGHT_ONE] の 2 乗)。 */
    private const val FULL = 255 * WEIGHT_ONE * WEIGHT_ONE

    private const val MAX_SHARPNESS = 8.0

    /** 傾きを整数で持つときの 1.0。 */
    private const val GAIN_ONE = 256

    /** 1 枚のタイルの、森林・陰影・水域の濃さ(1 画素 1 バイト、0〜255)。無いレイヤーは null。 */
    class TileLayers(val forest: ByteArray?, val hillshade: ByteArray?, val water: ByteArray?)

    // 水面の濃い場所では中州が埋まらないよう、周囲 3×3 の最高濃度の 55% を境にする。
    // 細い川では 34/255 まで下げる。境界を 128 にそろえてから画素間を補間する。
    internal fun waterMask(
        tile: SurfaceTile, side: Int, raw: ByteArray, gain: Int,
        columns: IntRange = 0 until side, rows: IntRange = 0 until side,
        load: (SurfaceTile) -> TileLayers?,
    ): ByteArray {
        if (gain <= GAIN_ONE) return raw
        val result = raw.copyOf()
        val blend = minOf(gain - GAIN_ONE, GAIN_ONE)
        val count = SurfaceTiles.tileCount(tile.z).toInt()
        val neighbors = mutableMapOf<SurfaceTile, ByteArray?>()
        fun sample(x: Int, y: Int): Int {
            if (x in 0 until side && y in 0 until side) return raw[y * side + x].toInt() and 255
            val dx = if (x < 0) -1 else if (x >= side) 1 else 0
            val dy = if (y < 0) -1 else if (y >= side) 1 else 0
            val key = SurfaceTile(tile.z, tile.x + dx, tile.y + dy)
            if (key.x !in 0 until count || key.y !in 0 until count) return 0
            if (!neighbors.containsKey(key)) neighbors[key] = load(key)?.water?.takeIf { it.size == raw.size }
            val data = neighbors[key] ?: return 0
            return data[(y - dy * side) * side + x - dx * side].toInt() and 255
        }
        for (y in rows) {
            for (x in columns) {
                val i = y * side + x
                val v = raw[i].toInt() and 255
                if (v <= 12 || v == 255) continue
                val left = sample(x - 1, y)
                val right = sample(x + 1, y)
                val up = sample(x, y - 1)
                val down = sample(x, y + 1)
                val nw = sample(x - 1, y - 1)
                val ne = sample(x + 1, y - 1)
                val sw = sample(x - 1, y + 1)
                val se = sample(x + 1, y + 1)
                val peak = maxOf(v, maxOf(maxOf(left, right), maxOf(up, down)), maxOf(maxOf(nw, ne), maxOf(sw, se)))
                // 両側に濃い水面があるときだけ、間の薄い画素を中州として残す。
                val banks = maxOf(maxOf(minOf(left, right), minOf(up, down)), maxOf(minOf(nw, se), minOf(ne, sw)))
                // 水面の濃さと中州との濃度差の両方に応じて補正を徐々に強める。
                val strength = (peak - 145).coerceIn(0, 70)
                val valley = (strength * (banks - v).coerceIn(0, 46) + 23) / 46
                val edge = maxOf(34, (peak * 55 + 50) / 100)
                val normalized = ((128 * v + edge / 2) / edge - valley).coerceIn(0, 255)
                result[i] = (v + (((normalized - v) * blend + 128) shr 8)).toByte()
            }
        }
        return result
    }

    // 2 次 B スプライン。中心の切り替わりで両側の重みと傾きが一致する。
    internal fun forestSpline(s: IntArray, x: Double, y: Double): Double {
        val a = 0.5 * (1 - x) * (1 - x)
        val c = 0.5 * x * x
        val b = 1 - a - c
        fun row(i: Int) = a * s[i] + b * s[i + 1] + c * s[i + 2]
        val u = 0.5 * (1 - y) * (1 - y)
        val w = 0.5 * y * y
        return u * row(0) + (1 - u - w) * row(3) + w * row(6)
    }

    // 3×3 の中の 4 区画で対角方向の勾配を二乗し、描画位置に応じて重み付けする。
    // 構造テンソルの -2Jxy / (Jxx + Jyy) に相当。明暗差の小さい場所では通常補間に近づける。
    internal fun shadeDirection(s: IntArray, x: Double, y: Double): Double {
        fun square(v: Int) = v * v
        fun energy(a: Int, b: Int, c: Int, d: Int) =
            (square(a) * (1 - x) + square(b) * x) * (1 - y) + (square(c) * (1 - x) + square(d) * x) * y
        val down = energy(s[0] - s[4], s[1] - s[5], s[3] - s[7], s[4] - s[8])
        val up = energy(s[1] - s[3], s[2] - s[4], s[4] - s[6], s[5] - s[7])
        return (up - down) / (up + down + 64.0)
    }

    /** 区画全体が欠けたときだけ、最も近い親の該当部分を元の画素数に拡大する。 */
    fun tileWithParents(
        tile: SurfaceTile, level: SurfaceLevel, levels: List<SurfaceLevel>,
        read: (SurfaceTile, SurfaceLevel) -> TileLayers?,
    ): TileLayers? {
        read(tile, level)?.let { return it }
        for (parent in levels.filter { it.z < tile.z }.sortedByDescending { it.z }) {
            val shift = tile.z - parent.z
            val key = SurfaceTile(parent.z, tile.x shr shift, tile.y shr shift)
            val layers = read(key, parent) ?: continue
            val parts = 1 shl shift
            val side = level.tilePixels
            val width = parent.tilePixels
            // 親子でタイルの一辺が異なる場合も、画素の中心を親の座標に合わせる。
            fun axis(index: Int) = DoubleArray(side) { i ->
                ((index % parts + (i + 0.5) / side) * width / parts - 0.5).coerceIn(0.0, width - 1.0)
            }
            val xs = axis(tile.x)
            val ys = axis(tile.y)
            fun expand(mask: ByteArray?): ByteArray? {
                if (mask == null) return null
                val out = ByteArray(side * side)
                for (y in ys.indices) {
                    val top = ys[y].toInt()
                    val bottom = minOf(top + 1, width - 1)
                    val fy = ys[y] - top
                    fun column(x: Int) = (mask[top * width + x].toInt() and 255) * (1 - fy) +
                        (mask[bottom * width + x].toInt() and 255) * fy
                    for (x in xs.indices) {
                        val left = xs[x].toInt()
                        val fx = xs[x] - left
                        val value = column(left) * (1 - fx) + column(minOf(left + 1, width - 1)) * fx
                        out[y * side + x] = value.roundToInt().toByte()
                    }
                }
                return out
            }
            return TileLayers(expand(layers.forest), expand(layers.hillshade), expand(layers.water))
        }
        return null
    }

    /**
     * 元の画素が画像の何画素に拡大されるか(1 以上)。1 画素より細かい段が無くて拡大するときだけ、1 より大きくなる。
     * 輪郭を鋭くする傾きに使う。
     */
    fun magnification(frame: SurfaceFrame, level: SurfaceLevel, size: Int = SIZE): Double {
        val scale = SurfaceTiles.metersPerPixel(level, frame.centerLat) / metersPerPixel(frame, size)
        return scale.coerceIn(1.0, MAX_SHARPNESS)
    }

    // 森林と水域で共通の境目を画像ごとに一度だけ求め、濃さが飽和する画素は除算を省く。
    private class Contrast(gain: Int) {
        private val half = 0.5 * GAIN_ONE / gain
        private val low = (FULL * (0.5 - half)).toInt()
        private val high = (FULL * (0.5 + half)).toInt()

        fun apply(value: Int): Int {
            if (value <= low) return 0
            if (value >= high) return 255
            val scaled = if (low == 0) value else ((value - low).toLong() * FULL / (high - low)).toInt()
            return (scaled + WEIGHT_ONE * WEIGHT_ONE / 2) / (WEIGHT_ONE * WEIGHT_ONE)
        }
    }

    /** [frame] の画像を作るのに要る、ズーム [z] のタイル。 */
    fun tiles(frame: SurfaceFrame, z: Int): List<SurfaceTile> {
        // 画像の角は、中心から半径の √2 倍の距離にある。
        val box = BoundingBox.around(frame.centerLat, frame.centerLon, frame.radiusKm * sqrt(2.0))
        return SurfaceTiles.covering(box, z)
    }

    /**
     * [frame] の画像を作る。左上から行ごとに並べた一辺 [size] の画像で、1 画素(0xAARRGGBB)は周りの 4 画素の濃さから求める。
     *
     * 色にする前の濃さを補間し、森林と水域は境目の濃さで切って輪郭を鋭くする。色を補間すると、元の画素より細かく作ったときに
     * 輪郭がぼけるため。切る急さは拡大の倍率([magnification])で決め、拡大しないときは補間のままにする。
     * 森林が無い場所(データの端)は地面を塗らず、色は混ぜずに透明度だけが変わる。拡大時の陰影は3×3 画素の勾配から方向を推定して補間する。
     *
     * @param tile [level] のタイルの濃さ。データの無いタイルは null を返す。その場所は透明(0)になる。1 枚のタイルにつき 1 回だけ呼ぶ。
     * @param sharpen false なら森林・水域・陰影に通常のバイリニア補間を使う。
     */
    fun render(
        frame: SurfaceFrame,
        level: SurfaceLevel,
        palette: SurfacePalette,
        shade: SurfaceShade?,
        size: Int = SIZE,
        sharpen: Boolean = true,
        checkCancellation: () -> Unit = {},
        tile: (SurfaceTile) -> TileLayers?,
    ): IntArray {
        val plan = RenderPlan(frame, level, palette, shade, size, sharpen, tile)
        plan.draw(0 until size, checkCancellation)
        return plan.out
    }

    // 復号を先に済ませてから、空いたワーカーが次の帯を描く。SQLite は並行して呼ばない。
    suspend fun renderDetail(
        frame: SurfaceFrame,
        level: SurfaceLevel,
        palette: SurfacePalette,
        shade: SurfaceShade?,
        size: Int = SIZE,
        tile: (SurfaceTile) -> TileLayers?,
    ): IntArray {
        return drawDetail(RenderPlan(frame, level, palette, shade, size, true, tile))
    }

    // 水域・森林・陰影は画面上の拡大率で補間する。
    suspend fun renderViewport(
        frame: SurfaceFrame, level: SurfaceLevel, palette: SurfacePalette, shade: SurfaceShade?,
        view: Viewport, tile: (SurfaceTile) -> TileLayers?,
    ): IntArray = drawDetail(RenderPlan(frame, level, palette, shade, SIZE, true, tile, view))

    private suspend fun drawDetail(plan: RenderPlan): IntArray {
        val context = currentCoroutineContext()
        val workers = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
        if (workers == 1 || !plan.prepare { context.ensureActive() }) {
            plan.draw(0 until plan.height) { context.ensureActive() }
            return plan.out
        }
        val next = AtomicInteger()
        coroutineScope {
            repeat(workers) {
                launch(Dispatchers.Default) {
                    while (true) {
                        val start = next.getAndAdd(GRID)
                        if (start >= plan.height) break
                        plan.draw(start until minOf(plan.height, start + GRID)) { ensureActive() }
                    }
                }
            }
        }
        return plan.out
    }

    private class RenderPlan(
        frame: SurfaceFrame,
        val level: SurfaceLevel,
        palette: SurfacePalette,
        shade: SurfaceShade?,
        size: Int,
        sharpen: Boolean,
        private val tile: (SurfaceTile) -> TileLayers?,
        view: Viewport? = null,
    ) {
        init { require(size > 0) { "画像の一辺 $size が正の数ではありません" } }

        val width = view?.width ?: size
        val height = view?.height ?: size
        val out = IntArray(width * height)
        val last = SurfaceTiles.tileCount(level.z).toInt() - 1
        val tilePixels = level.tilePixels
        val painter = SurfaceCompositor.Painter(palette, shade)
        private val gain = when {
            !sharpen -> GAIN_ONE
            view == null -> (magnification(frame, level, size) * GAIN_ONE).roundToInt()
            else -> ((SurfaceTiles.metersPerPixel(level, frame.centerLat) * view.pixelsPerKm / 1000)
                .coerceIn(1.0, MAX_SHARPNESS) * GAIN_ONE).roundToInt()
        }
        val blend = minOf(1.0, gain.toDouble() / GAIN_ONE - 1.0)
        val contrast = Contrast(gain)
        val shadeBlend = if (shade == null) 0.0 else blend
        val grid = WorldGrid(frame, size, view)

        // 水域の補正には隣のタイルの補正前の値が必要。欠損も含め、同じタイルは一度だけ復号する。
        private val originals = HashMap<SurfaceTile, TileLayers?>()
        private val loaded = HashMap<Long, TileLayers?>()

        private fun original(key: SurfaceTile): TileLayers? {
            if (!originals.containsKey(key)) originals[key] = tile(key)
            return originals[key]
        }

        // 格子内は 4 隅の加重平均。丸めと 3×3 補間の分を含めて外側に 2 画素足す。
        private val world = (last + 1L) * tilePixels
        private fun bounds(values: DoubleArray): LongRange {
            val lo = floor(values.min() * world).toLong() - 2
            val hi = floor(values.max() * world).toLong() + 2
            return maxOf(0L, lo)..minOf(world - 1, hi)
        }
        private val xs = bounds(grid.us)
        private val ys = bounds(grid.vs)
        private var prepared = false

        // 日付変更線をまたぐなど範囲が極端に広いときは、従来どおり必要になったタイルだけを読む。
        fun prepare(checkCancellation: () -> Unit): Boolean {
            val columns = xs.first / tilePixels..xs.last / tilePixels
            val rows = ys.first / tilePixels..ys.last / tilePixels
            // 一括で準備するのは最大 8×8 枚、合計 1,600 万画素まで。
            val width = columns.last - columns.first + 1
            val height = rows.last - rows.first + 1
            if (width !in 1L..8L || height !in 1L..8L ||
                width * height * tilePixels * tilePixels > 16_000_000L) return false
            // 回転した画面を囲む長方形の四隅は読まない。補間に使う外側 2 画素は含める。
            val stride = grid.nodes
            fun index(v: Double, offset: Int) =
                ((floor(v * world).toLong() + offset) / tilePixels).toInt().coerceIn(0, last)
            for (i in stride + 1 until grid.us.size) {
                if (i % stride == 0) continue
                val j = i - stride
                fun span(a: DoubleArray): IntRange {
                    val lo = minOf(a[i], a[i - 1], a[j], a[j - 1])
                    val hi = maxOf(a[i], a[i - 1], a[j], a[j - 1])
                    return index(lo, -2)..index(hi, 2)
                }
                val xs = span(grid.us)
                for (y in span(grid.vs)) for (x in xs) {
                    val key = y * (last + 1L) + x
                    if (key !in loaded) {
                        checkCancellation()
                        load(key, x, y)
                    }
                }
            }
            originals.clear()
            prepared = true
            return true
        }

        private fun local(range: LongRange, index: Int): IntRange {
            val start = index.toLong() * tilePixels
            return maxOf(0L, range.first - start).toInt()..minOf(tilePixels - 1L, range.last - start).toInt()
        }

        fun load(key: Long, tx: Int, ty: Int): TileLayers? {
            if (prepared || loaded.containsKey(key)) return loaded[key]
            val keyTile = SurfaceTile(level.z, tx, ty)
            var layers = original(keyTile)
            if (layers != null) {
                for ((name, layer) in listOf("forest" to layers.forest, "hillshade" to layers.hillshade, "water" to layers.water)) {
                    require(layer == null || layer.size == tilePixels * tilePixels) {
                        "タイルの $name の画素数 ${layer?.size} が ${tilePixels * tilePixels} ではありません"
                    }
                }
            }
            val waterLayer = layers?.water
            if (layers != null && waterLayer != null && gain > GAIN_ONE) {
                // 描かない区画の水際を補正するためだけに、隣のタイルを復号しない。
                val water = waterMask(keyTile, tilePixels, waterLayer, gain, local(xs, tx), local(ys, ty), ::original)
                layers = TileLayers(layers.forest, layers.hillshade, water)
            }
            loaded[key] = layers
            return layers
        }
    }

    private fun RenderPlan.draw(rows: IntRange, checkCancellation: () -> Unit) {
        val nodes = grid.nodes
        val us = grid.us
        val vs = grid.vs
        val tilePixels = level.tilePixels
        val painter = this.painter
        val contrast = this.contrast
        val blend = this.blend
        val shadeBlend = this.shadeBlend
        val size = this.width
        val out = this.out
        var currentKey = -1L
        var current: TileLayers? = null
        val worldPixels = (last + 1L) * tilePixels
        // 4 画素ぶんの、地面を塗る範囲・森林・陰影・水域の濃さ。
        val ground = IntArray(4)
        val forest = IntArray(4)
        val hillshade = IntArray(4)
        val water = IntArray(4)
        var left = 0L
        var top = 0L
        fun store(k: Int, layers: TileLayers?, index: Int) {
            ground[k] = 0
            forest[k] = 0
            hillshade[k] = painter.neutral
            water[k] = 0
            if (layers == null) return
            if (layers.forest != null) {
                ground[k] = 255
                forest[k] = layers.forest[index].toInt() and 0xFF
            }
            layers.hillshade?.let { hillshade[k] = it[index].toInt() and 0xFF }
            layers.water?.let { water[k] = it[index].toInt() and 0xFF }
        }
        fun selectTile(gx: Long, gy: Long) {
            val tx = (gx / tilePixels).toInt()
            val ty = (gy / tilePixels).toInt()
            val key = ty.toLong() * (last + 1L) + tx
            if (key != currentKey) {
                currentKey = key
                left = tx.toLong() * tilePixels
                top = ty.toLong() * tilePixels
                current = load(key, tx, ty)
            }
        }
        fun read(k: Int, gx: Long, gy: Long) {
            if (gx < 0 || gy < 0 || gx >= worldPixels || gy >= worldPixels) { store(k, null, 0); return }
            selectTile(gx, gy)
            val index = (gy - top).toInt() * tilePixels + (gx - left).toInt()
            store(k, current, index)
        }

        // 拡大時は同じ 9 画素を何度も使うので、中心が変わったときだけ読み直す。
        val forestSamples = IntArray(9)
        val samples = IntArray(9)
        var sampleX = -2L
        var sampleY = -2L
        fun neighborhood(cx: Long, cy: Long): Boolean {
            if (cx == sampleX && cy == sampleY) return true
            sampleX = -2L
            if (cx < 1 || cy < 1 || cx + 1 >= worldPixels || cy + 1 >= worldPixels) return false
            // 9 画素が同じタイルなら行ごとに続けて読み、タイル境界の判定を一度で済ませる。
            val x = cx - left
            val y = cy - top
            val mask = current?.forest
            if (mask != null && x >= 1 && y >= 1 && x < tilePixels - 1 && y < tilePixels - 1) {
                val relief = current?.hillshade
                var index = (y.toInt() - 1) * tilePixels + x.toInt() - 1
                for (row in 0..2) {
                    val k = row * 3
                    forestSamples[k] = mask[index].toInt() and 255
                    forestSamples[k + 1] = mask[index + 1].toInt() and 255
                    forestSamples[k + 2] = mask[index + 2].toInt() and 255
                    if (relief != null) {
                        samples[k] = relief[index].toInt() and 255
                        samples[k + 1] = relief[index + 1].toInt() and 255
                        samples[k + 2] = relief[index + 2].toInt() and 255
                    }
                    index += tilePixels
                }
                sampleX = cx
                sampleY = cy
                return true
            }
            for (k in 0..8) {
                val sx = cx + k % 3 - 1
                val sy = cy + k / 3 - 1
                if (sx < left || sx >= left + tilePixels || sy < top || sy >= top + tilePixels) selectTile(sx, sy)
                val layers = current ?: return false
                if (layers.forest == null) return false
                val index = (sy - top).toInt() * tilePixels + (sx - left).toInt()
                forestSamples[k] = layers.forest[index].toInt() and 255
                samples[k] = layers.hillshade?.get(index)?.toInt()?.and(255) ?: painter.neutral
            }
            sampleX = cx
            sampleY = cy
            return true
        }

        var previousX = Long.MIN_VALUE
        var previousY = Long.MIN_VALUE
        for (j in rows) {
            checkCancellation()
            val b = j / GRID
            val fy = (j + 0.5 - b * GRID) / GRID
            for (i in 0 until size) {
                val a = i / GRID
                val fx = (i + 0.5 - a * GRID) / GRID
                val n = b * nodes + a
                val u = (us[n] * (1 - fx) + us[n + 1] * fx) * (1 - fy) + (us[n + nodes] * (1 - fx) + us[n + nodes + 1] * fx) * fy
                val v = (vs[n] * (1 - fx) + vs[n + 1] * fx) * (1 - fy) + (vs[n + nodes] * (1 - fx) + vs[n + nodes + 1] * fx) * fy
                // 画素の中心を基準に、周りの 4 画素から求める。
                val gx = u * worldPixels - 0.5
                val gy = v * worldPixels - 0.5
                val x0 = floor(gx).toLong()
                val y0 = floor(gy).toLong()
                val wx = ((gx - x0) * WEIGHT_ONE).toInt()
                val wy = ((gy - y0) * WEIGHT_ONE).toInt()
                // 拡大時に同じ 4 画素を使う間は、重みだけを更新する。
                if (x0 != previousX || y0 != previousY) {
                    previousX = x0
                    previousY = y0
                    // 4 画素が先ほどのタイルに収まれば、タイルの位置を求め直さずに読む。
                    val dx = x0 - left
                    val dy = y0 - top
                    val layers = current
                    if (layers != null && dx >= 0 && dy >= 0 && dx < tilePixels - 1 && dy < tilePixels - 1) {
                        val index = dy.toInt() * tilePixels + dx.toInt()
                        store(0, layers, index)
                        store(1, layers, index + 1)
                        store(2, layers, index + tilePixels)
                        store(3, layers, index + tilePixels + 1)
                    } else {
                        read(0, x0, y0)
                        read(1, x0 + 1, y0)
                        read(2, x0, y0 + 1)
                        read(3, x0 + 1, y0 + 1)
                    }
                }
                val w00 = (WEIGHT_ONE - wx) * (WEIGHT_ONE - wy)
                val w10 = wx * (WEIGHT_ONE - wy)
                val w01 = (WEIGHT_ONE - wx) * wy
                val w11 = wx * wy
                val groundValue = ground[0] * w00 + ground[1] * w10 + ground[2] * w01 + ground[3] * w11
                var forestValue = forest[0] * w00 + forest[1] * w10 + forest[2] * w01 + forest[3] * w11
                val waterValue = water[0] * w00 + water[1] * w10 + water[2] * w01 + water[3] * w11
                if (groundValue == 0 && waterValue == 0) {
                    out[j * size + i] = 0
                    continue
                }
                var shadeValue = painter.neutral
                if (groundValue > 0) {
                    // 地面を塗らない場所(データの端)の分は、色に混ぜない。
                    val h = hillshade[0] * w00 + hillshade[1] * w10 + hillshade[2] * w01 + hillshade[3] * w11
                    if (groundValue < FULL) {
                        forestValue = (forestValue.toLong() * FULL / groundValue).toInt()
                        shadeValue = ((h.toLong() - painter.neutral.toLong() * (FULL - groundValue) / 255) * 255 / groundValue).toInt()
                            .coerceIn(0, 255)
                    } else {
                        var correction = 0
                        val cross = hillshade[0] + hillshade[3] - hillshade[1] - hillshade[2]
                        if (blend > 0) {
                            val ox = if (wx >= WEIGHT_ONE / 2) 1 else 0
                            val oy = if (wy >= WEIGHT_ONE / 2) 1 else 0
                            if (neighborhood(x0 + ox, y0 + oy)) {
                                val x = gx - x0 - ox + 0.5
                                val y = gy - y0 - oy + 0.5
                                val smooth = forestSpline(forestSamples, x, y) * WEIGHT_ONE * WEIGHT_ONE
                                forestValue += ((smooth - forestValue) * blend).roundToInt()
                                val dir = if (shadeBlend > 0 && cross != 0) shadeDirection(samples, x, y) else 0.0
                                val weight = if (dir > 0) minOf(w10, w01) else minOf(w00, w11)
                                correction = (cross * weight * dir * shadeBlend).roundToInt()
                            }
                        }
                        shadeValue = (h + correction + WEIGHT_ONE * WEIGHT_ONE / 2) / (WEIGHT_ONE * WEIGHT_ONE)
                    }
                }
                out[j * size + i] = painter.paint(
                    ground = (groundValue + WEIGHT_ONE * WEIGHT_ONE / 2) / (WEIGHT_ONE * WEIGHT_ONE),
                    forest = contrast.apply(forestValue),
                    hillshade = shadeValue,
                    water = contrast.apply(waterValue),
                )
            }
        }
    }

    /** 透明度を掛けた 4 画素の色 [c] を重みで補間し、透明度の合計 [alphaSum] で割って、透明度を掛けない色(0〜255)に戻す。 */
    private fun unpremultiply(c: IntArray, w00: Int, w10: Int, w01: Int, w11: Int, alphaSum: Int): Int {
        val sum = c[0].toLong() * w00 + c[1].toLong() * w10 + c[2].toLong() * w01 + c[3].toLong() * w11
        return ((sum + alphaSum / 2) / alphaSum).toInt().coerceIn(0, 255)
    }

    /**
     * 画像の格子の点ごとの、世界全体を 0〜1 とした位置。格子の間隔は [GRID] 画素で、間の画素は格子の値から直線で求める。
     */
    /** 画面の実画素で指定する描画範囲。原点は方位盤の中心で、上方向が [heading] 度。 */
    data class Viewport(
        val width: Int, val height: Int, val originX: Double, val originY: Double,
        val pixelsPerKm: Double, val heading: Double, val margin: Int = 0,
    ) {
        // 余白を取り除いても縮尺と格子の基準は変えない。
        fun visible(): Viewport = if (margin == 0) this else copy(
            width = width - 2 * margin, height = height - 2 * margin,
            originX = originX - margin, originY = originY - margin, margin = 0,
        )

        // 向きの変化で四隅が動く距離も見込み、余白が短辺の 1/8 を切る前に再確認する。
        fun coversOnline(view: Viewport): Boolean {
            if (pixelsPerKm != view.pixelsPerKm) return false
            val radius = hypot(maxOf(view.originX, view.width - view.originX), maxOf(view.originY, view.height - view.originY))
            val pad = minOf(view.width, view.height) / 8.0 + radius * Math.toRadians(kotlin.math.abs(heading - view.heading))
            return originX - view.originX >= pad && width - originX - (view.width - view.originX) >= pad &&
                originY - view.originY >= pad && height - originY - (view.height - view.originY) >= pad
        }

        // 移動方向にだけ先読みを延ばす。画面内の取得範囲や地図のズームは変えない。
        fun onlineAhead(previous: Viewport?): Viewport {
            val area = onlineMargin()
            if (previous == null || previous.pixelsPerKm != pixelsPerKm ||
                previous.width != width || previous.height != height ||
                kotlin.math.abs(previous.heading - heading) > 1.0) return area
            val limit = minOf(width, height) / 2
            val dx = ((originX - previous.originX) * 16).toInt().coerceIn(-limit, limit)
            val dy = ((originY - previous.originY) * 16).toInt().coerceIn(-limit, limit)
            return area.copy(width = area.width + kotlin.math.abs(dx), height = area.height + kotlin.math.abs(dy),
                originX = area.originX + maxOf(dx, 0), originY = area.originY + maxOf(dy, 0), margin = 0)
        }

        // オンライン地図は画面内を表示した後だけ、同じズームのまま短辺の 1/4 まで備える。
        fun onlineMargin(): Viewport {
            val extra = (minOf(width, height) - 2 * margin) / 4 - margin
            return if (extra <= 0) this else copy(width = width + 2 * extra, height = height + 2 * extra,
                originX = originX + extra, originY = originY + extra, margin = margin + extra)
        }

        init {
            require(width > 0 && height > 0 && width <= Int.MAX_VALUE / height)
            require(pixelsPerKm.isFinite() && pixelsPerKm > 0 && heading.isFinite())
            require(originX.isFinite() && originY.isFinite())
        }
    }

    // 北を上にした広域画像を、画面用画像と同じ座標変換で背面に貼る。
    fun backdropViewport(frame: SurfaceFrame, size: Int): Viewport =
        Viewport(size, size, size / 2.0, size / 2.0, size / (2 * frame.radiusKm), 0.0)

    // 画面に合わせて取得した下地は、位置や向きが変わったら画面端のタイルを確認する。
    fun coversViewport(frame: SurfaceFrame, view: Viewport): Boolean {
        frame.onlineView?.let { return it == view }
        val x = maxOf(view.originX, view.width - view.originX)
        val y = maxOf(view.originY, view.height - view.originY)
        return hypot(x, y) <= frame.radiusKm * view.pixelsPerKm
    }

    /** 描画に使った原点と向きを残し、下地が切り替わっても同じ場所に貼る。 */
    class ScreenImage<T>(val frame: SurfaceFrame, val view: Viewport, val image: T) {
        val origin = MapCenter(frame.centerLat, frame.centerLon)
        private val middle: MapCenter

        init {
            val x = view.width / 2.0 - view.originX
            val y = view.originY - view.height / 2.0
            val (lat, lon) = GeoMath.destination(origin.latitude, origin.longitude,
                hypot(x, y) / view.pixelsPerKm, view.heading + Math.toDegrees(atan2(x, y)))
            middle = MapCenter(lat, lon)
        }

        // 拡大で下地が切り替わっても、直前の画面用画像の方が細かいうちは残す。
        fun canDrawOver(detail: SurfaceFrame): Boolean =
            frame.radiusKm == detail.radiusKm ||
                (frame.radiusKm > detail.radiusKm && 1000.0 / view.pixelsPerKm <= metersPerPixel(detail))

        // 現在の表示原点が、保存した画像の左上から何画素目にあるか。
        fun pixelAt(center: MapCenter): PlanOffset {
            val offset = PanGeometry.observerOffset(origin, center, view.heading)
            return PlanOffset(view.originX - offset.x * view.pixelsPerKm, view.originY + offset.y * view.pixelsPerKm)
        }

        // 小刻みに動いても、移動前の端を覆う画像を 1 枚残す。同じ位置の余白付き画像は入れ替える。
        fun addingTo(previous: List<ScreenImage<T>>): List<ScreenImage<T>> {
            val near = minOf(view.width, view.height) * 0.25
            val kept = mutableListOf<ScreenImage<T>>()
            var anchor: ScreenImage<T>? = null
            for (old in previous) {
                val shift = GeoMath.distanceKm(middle.latitude, middle.longitude,
                    old.middle.latitude, old.middle.longitude) * view.pixelsPerKm
                if (frame.radiusKm != old.frame.radiusKm || shift >= near) {
                    kept.add(old)
                } else if (shift >= 0.5 || view.heading != old.view.heading || view.pixelsPerKm != old.view.pixelsPerKm) {
                    anchor = old
                }
            }
            if (anchor != null) kept.add(0, anchor)
            // 拡大してから縮小したときのために、最大の表示範囲を 1 枚残す。
            val widest = kept.maxByOrNull { it.frame.radiusKm }
            if (widest != null && widest.frame.radiusKm > frame.radiusKm && widest !in kept.take(2)) {
                return listOf(this, kept.first(), widest)
            }
            return listOf(this) + kept.take(2)
        }
    }

    /** 広域画像と同じ投影で、画面と短辺の 8% の余白だけを描く。大画面では約 400 万画素に抑える。 */
    fun screenViewport(
        frame: SurfaceFrame, observer: MapCenter, center: MapCenter, heading: Double,
        width: Double, height: Double, originY: Double, pixelsPerKm: Double,
    ): Viewport? {
        if (!(width > 0 && height > 0 && pixelsPerKm > 0)) return null
        val margin = kotlin.math.ceil(minOf(width, height) * 0.08)
        val w = width + 2 * margin
        val h = height + 2 * margin
        val scale = minOf(1.0, kotlin.math.sqrt(4_000_000.0 / (w * h)), 4096.0 / maxOf(w, h))
        val origin = frame.projectionCenter
        val angle = PanGeometry.imageHeading(observer, center, origin, heading)
        val offset = DialGeometry.project(
            GeoMath.distanceKm(origin.latitude, origin.longitude, center.latitude, center.longitude),
            GeoMath.bearingDeg(origin.latitude, origin.longitude, center.latitude, center.longitude), angle,
        )
        return Viewport(
            kotlin.math.ceil(w * scale).toInt(), kotlin.math.ceil(h * scale).toInt(),
            (w / 2 - offset.x * pixelsPerKm) * scale, (originY + margin + offset.y * pixelsPerKm) * scale,
            pixelsPerKm * scale, angle, floor(margin * scale).toInt(),
        )
    }

    private class WorldGrid(frame: SurfaceFrame, size: Int, view: Viewport? = null) {
        val nodes = ((view?.width ?: size) + GRID - 1) / GRID + 1
        private val rows = ((view?.height ?: size) + GRID - 1) / GRID + 1
        val us = DoubleArray(nodes * rows)
        val vs = DoubleArray(nodes * rows)

        init {
            val origin = frame.projectionCenter
            val kmPerPixel = if (view == null) frame.radiusKm * 2.0 / size else 1.0 / view.pixelsPerKm
            val angle = Math.toRadians(view?.heading ?: 0.0)
            val c = kotlin.math.cos(angle)
            val s = kotlin.math.sin(angle)
            val x0 = view?.originX?.times(kmPerPixel) ?: frame.radiusKm
            val y0 = view?.originY?.times(kmPerPixel) ?: frame.radiusKm
            for (b in 0 until rows) {
                for (a in 0 until nodes) {
                    val right = a * GRID * kmPerPixel - x0
                    val up = y0 - b * GRID * kmPerPixel
                    val east = right * c + up * s
                    val north = up * c - right * s
                    val (lat, lon) = GeoMath.destination(
                        origin.latitude, origin.longitude, hypot(east, north), Math.toDegrees(atan2(east, north)),
                    )
                    us[b * nodes + a] = SurfaceTiles.worldU(lon)
                    vs[b * nodes + a] = SurfaceTiles.worldV(lat)
                }
            }
        }
    }

    /**
     * [frame] の画像を地図の画像のタイル([OnlineSurface])から作るのに読む、[level] のタイル。画像の範囲にかかるものだけ
     * (補間で読む隣の画素の分を含む)を、北西から行ごとに並べる。
     */
    fun imageTiles(frame: SurfaceFrame, level: SurfaceLevel, size: Int = SIZE, view: Viewport? = null): List<SurfaceTile> {
        val bounds = tileBounds(WorldGrid(frame, size, view), level)
        return bounds.y.flatMap { y -> bounds.x.map { x -> SurfaceTile(level.z, x, y) } }
    }

    /** 2D 地図は、中央に近いタイルから取る。 */
    fun detailTiles(frame: SurfaceFrame, level: SurfaceLevel): List<SurfaceTile> {
        frame.onlineView?.let { return screenTiles(frame, it.visible()) }
        val center = SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, level.z)
        return imageTiles(frame, level).sortedBy {
            kotlin.math.abs(it.x - center.x) + kotlin.math.abs(it.y - center.y)
        }
    }

    // 画面から出た順に新しいものを残す。読み込みや完成判定の対象には加えない。
    fun offscreenTiles(previous: List<SurfaceTile>, requested: List<SurfaceTile>): List<SurfaceTile> {
        val zoom = requested.firstOrNull()?.z ?: return emptyList()
        val current = requested.toHashSet()
        return previous.asSequence().filter { it.z == zoom && it !in current }.take(24).toList()
    }

    // 画面と余白を覆う区画だけを中央から取る。回転した画面を囲む長方形の四隅は含めない。
    fun screenTiles(frame: SurfaceFrame, view: Viewport): List<SurfaceTile> {
        val z = frame.onlineLevel?.z ?: return emptyList()
        val grid = WorldGrid(frame, SIZE, view)
        val stride = grid.nodes
        val center = (grid.us.size / stride / 2) * stride + stride / 2
        val n = SurfaceTiles.tileCount(z).toInt()
        fun index(v: Double) = (v * n).toInt().coerceIn(0, n - 1)
        val xs = IntArray(grid.us.size) { index(grid.us[it]) }
        val ys = IntArray(grid.vs.size) { index(grid.vs[it]) }
        val tiles = linkedSetOf<SurfaceTile>()
        for (i in stride + 1 until xs.size) {
            if (i % stride == 0) continue
            val j = i - stride
            val left = minOf(xs[i], xs[i - 1], xs[j], xs[j - 1])
            val right = maxOf(xs[i], xs[i - 1], xs[j], xs[j - 1])
            val top = minOf(ys[i], ys[i - 1], ys[j], ys[j - 1])
            val bottom = maxOf(ys[i], ys[i - 1], ys[j], ys[j - 1])
            for (y in top..bottom) for (x in left..right) {
                tiles.add(SurfaceTile(z, x, y))
                if (tiles.size > 256) return emptyList()
            }
        }
        return tiles.sortedBy { kotlin.math.abs(it.x - xs[center]) + kotlin.math.abs(it.y - ys[center]) }
    }

    private class TileBounds(val x: IntRange, val y: IntRange)

    private fun tileBounds(grid: WorldGrid, level: SurfaceLevel): TileBounds {
        val worldPixels = SurfaceTiles.tileCount(level.z) * level.tilePixels
        val last = SurfaceTiles.tileCount(level.z).toInt() - 1
        // 画像の縁は格子の点の外周にある。格子の点のあいだは直線で求めるので、外周の点の最小と最大で足りる。
        var minU = Double.MAX_VALUE
        var maxU = -Double.MAX_VALUE
        var minV = Double.MAX_VALUE
        var maxV = -Double.MAX_VALUE
        for (n in grid.us.indices) {
            minU = minOf(minU, grid.us[n])
            maxU = maxOf(maxU, grid.us[n])
            minV = minOf(minV, grid.vs[n])
            maxV = maxOf(maxV, grid.vs[n])
        }
        fun tileIndex(world: Double, offset: Double) =
            (floor((world * worldPixels + offset) / level.tilePixels).toInt()).coerceIn(0, last)
        val x0 = tileIndex(minU, -1.0)
        val x1 = tileIndex(maxU, 1.0)
        val y0 = tileIndex(minV, -1.0)
        val y1 = tileIndex(maxV, 1.0)
        return TileBounds(x0..x1, y0..y1)
    }

    /**
     * [frame] の画像を、地図の画像のタイル([OnlineSurface])から作る。左上から行ごとに並べた一辺 [size] の画像で、
     * 1 画素(0xAARRGGBB、透明度を掛けていない色)は周りの 4 画素から求める。透明な画素の色が混ざって縁が暗くならないよう、
     * 透明度を掛けた色で補間する。
     *
     * @param tile [level] のタイルの画素(0xAARRGGBB、透明度を掛けていない色、一辺は tilePixels)。無いタイルは null を返し、
     *   その場所は透明(0)になる。1 枚のタイルにつき 1 回だけ呼ぶ。
     */
    fun renderImage(
        frame: SurfaceFrame,
        level: SurfaceLevel,
        size: Int = SIZE,
        checkCancellation: () -> Unit = {},
        tile: (SurfaceTile) -> IntArray?,
    ): IntArray {
        require(size > 0) { "画像の一辺 $size が正の数ではありません" }
        val out = IntArray(size * size)
        drawImageRows(WorldGrid(frame, size), level, size, out, 0, size, checkCancellation, tile)
        return out
    }

    /** 方位盤の地図を横長の帯に分けて描く。異なるタイルの [tile] は同時に呼ぶことがある。 */
    suspend fun renderImageDetail(
        frame: SurfaceFrame,
        level: SurfaceLevel,
        size: Int = SIZE,
        view: Viewport? = null,
        tile: (SurfaceTile) -> IntArray?,
    ): IntArray {
        require(size > 0) { "画像の一辺 $size が正の数ではありません" }
        val width = view?.width ?: size
        val height = view?.height ?: size
        val workers = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, minOf(height, 4))
        val grid = WorldGrid(frame, size, view)
        val out = IntArray(width * height)
        // 同じタイルを使う帯だけが復号を待つ。欠けたタイルも含め、復号は 1 枚につき 1 回。
        val shared = HashMap<SurfaceTile, Lazy<IntArray?>>()
        fun decode(key: SurfaceTile): IntArray? {
            val entry = synchronized(shared) { shared.getOrPut(key) { lazy { tile(key) } } }
            return entry.value
        }
        coroutineScope {
            repeat(workers) { i ->
                launch(Dispatchers.Default) {
                    drawImageRows(
                        grid, level, width, out, height * i / workers, height * (i + 1) / workers,
                        { coroutineContext.ensureActive() }, ::decode,
                    )
                }
            }
        }
        return out
    }

    private fun drawImageRows(
        grid: WorldGrid, level: SurfaceLevel, size: Int, out: IntArray, start: Int, end: Int,
        checkCancellation: () -> Unit, tile: (SurfaceTile) -> IntArray?,
    ) {
        val tilePixels = level.tilePixels
        val tilesPerSide = SurfaceTiles.tileCount(level.z).toLong()
        val worldPixels = tilesPerSide * tilePixels
        val nodes = grid.nodes
        val us = grid.us
        val vs = grid.vs

        val loaded = HashMap<Long, IntArray?>()
        var currentKey = -1L
        var current: IntArray? = null
        // 4 画素ぶんの、透明度と、透明度を掛けた赤・緑・青。
        val alpha = IntArray(4)
        val red = IntArray(4)
        val green = IntArray(4)
        val blue = IntArray(4)
        var left = 0L
        var top = 0L
        fun store(k: Int, p: Int) {
            val a = p ushr 24
            alpha[k] = a
            red[k] = (p shr 16 and 0xFF) * a
            green[k] = (p shr 8 and 0xFF) * a
            blue[k] = (p and 0xFF) * a
        }
        fun read(k: Int, gx: Long, gy: Long) {
            if (gx < 0 || gy < 0 || gx >= worldPixels || gy >= worldPixels) { store(k, 0); return }
            val tx = (gx / tilePixels).toInt()
            val ty = (gy / tilePixels).toInt()
            val key = ty.toLong() * tilesPerSide + tx
            if (key != currentKey) {
                currentKey = key
                left = tx.toLong() * tilePixels
                top = ty.toLong() * tilePixels
                current = if (loaded.containsKey(key)) {
                    loaded[key]
                } else {
                    val pixels = tile(SurfaceTile(level.z, tx, ty))
                    require(pixels == null || pixels.size == tilePixels * tilePixels) {
                        "タイルの画素数 ${pixels?.size} が ${tilePixels * tilePixels} ではありません"
                    }
                    loaded[key] = pixels
                    pixels
                }
            }
            val pixels = current ?: return store(k, 0)
            val index = (gy - top).toInt() * tilePixels + (gx - left).toInt()
            store(k, pixels[index])
        }

        for (j in start until end) {
            checkCancellation()
            val b = j / GRID
            val fy = (j + 0.5 - b * GRID) / GRID
            for (i in 0 until size) {
                val a = i / GRID
                val fx = (i + 0.5 - a * GRID) / GRID
                val n = b * nodes + a
                val u = (us[n] * (1 - fx) + us[n + 1] * fx) * (1 - fy) + (us[n + nodes] * (1 - fx) + us[n + nodes + 1] * fx) * fy
                val v = (vs[n] * (1 - fx) + vs[n + 1] * fx) * (1 - fy) + (vs[n + nodes] * (1 - fx) + vs[n + nodes + 1] * fx) * fy
                val gx = u * worldPixels - 0.5
                val gy = v * worldPixels - 0.5
                val x0 = floor(gx).toLong()
                val y0 = floor(gy).toLong()
                val wx = ((gx - x0) * WEIGHT_ONE).toInt()
                val wy = ((gy - y0) * WEIGHT_ONE).toInt()
                // 4 画素が先ほどのタイルに収まれば、タイルの位置を求め直さずに読む。
                val dx = x0 - left
                val dy = y0 - top
                val pixels = current
                if (pixels != null && dx >= 0 && dy >= 0 && dx < tilePixels - 1 && dy < tilePixels - 1) {
                    val index = dy.toInt() * tilePixels + dx.toInt()
                    store(0, pixels[index])
                    store(1, pixels[index + 1])
                    store(2, pixels[index + tilePixels])
                    store(3, pixels[index + tilePixels + 1])
                } else {
                    read(0, x0, y0)
                    read(1, x0 + 1, y0)
                    read(2, x0, y0 + 1)
                    read(3, x0 + 1, y0 + 1)
                }
                val w00 = (WEIGHT_ONE - wx) * (WEIGHT_ONE - wy)
                val w10 = wx * (WEIGHT_ONE - wy)
                val w01 = (WEIGHT_ONE - wx) * wy
                val w11 = wx * wy
                // 透明度は 0〜255 に重み(合計 WEIGHT_ONE の 2 乗)を掛けた値、色はさらに透明度を掛けた値。
                val aSum = alpha[0] * w00 + alpha[1] * w10 + alpha[2] * w01 + alpha[3] * w11
                if (aSum == 0) {
                    out[j * size + i] = 0
                    continue
                }
                val outAlpha = (aSum + WEIGHT_ONE * WEIGHT_ONE / 2) / (WEIGHT_ONE * WEIGHT_ONE)
                out[j * size + i] = (outAlpha shl 24) or
                    (unpremultiply(red, w00, w10, w01, w11, aSum) shl 16) or
                    (unpremultiply(green, w00, w10, w01, w11, aSum) shl 8) or
                    unpremultiply(blue, w00, w10, w01, w11, aSum)
            }
        }
    }
}
