// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 同じ地形・地表データで作った下書きを再利用できる条件。 */
data class PanoramaPreviewKey(
    val lat: Double, val lon: Double, val groundM: Double?, val distanceKm: Int,
    val gps: GpsAltitude? = null,
)

/**
 * 眺望の標高の格子の 1 段。視点を中心にした一辺 2×[halfKm] の正方形に、[samples] × [samples] の点を置く。
 * 点の位置は、視点からの距離と方位で決める(東へ e km・北へ n km の点は、方位 atan2(e, n) へ hypot(e, n) km 進んだ地点)。
 */
data class PanoramaRing(val halfKm: Double, val samples: Int) {
    init {
        require(halfKm > 0 && samples >= 2) { "格子の段の大きさ $halfKm km・$samples 点が正しくない" }
    }

    /** 点の間隔(km)。 */
    val stepKm: Double = halfKm * 2 / (samples - 1)
}

/**
 * 眺望の画像の範囲。方位は北(x = 0)から時計回りに 360° を、仰角は [topDeg](y = 0)から [bottomDeg] までを、
 * どちらも 1 画素 [degPerPx] 度で並べる。一部の方位だけの画像([PanoramaDetail])では、方位 [leftDeg](x = 0)から時計回りに
 * [spanDeg] 度だけを並べる。
 */
data class PanoramaView(
    val degPerPx: Double = 0.06,
    val topDeg: Double = 20.0,
    val bottomDeg: Double = -15.0,
    val leftDeg: Double = 0.0,
    val spanDeg: Double = 360.0,
    val compactDraft: Boolean = false,
) {
    init {
        require(degPerPx > 0 && topDeg > bottomDeg && spanDeg > 0 && spanDeg <= 360) { "眺望の範囲が正しくない" }
    }

    val width: Int get() = if (compactDraft) 1560 else (spanDeg / degPerPx).roundToInt()
    val height: Int get() = ((topDeg - bottomDeg) / degPerPx).roundToInt()

    /** 下書きは正面から背面に向けて方位の間隔を広げる。左右の端は同じ正面。 */
    fun columnAngle(x: Double): Double {
        if (!compactDraft) return x * degPerPx
        val half = width * 0.5
        val d = min(x, width - x)
        val t = d / half
        val cube = t * t * t
        val angle = d * degPerPx + (180 - half * degPerPx) * cube * cube
        return if (x <= half) angle else 360 - angle
    }

    /** 方位 [bearingDeg] の画素の列(小数)。 */
    fun x(bearingDeg: Double): Double {
        val angle = Heading.normalize(bearingDeg - leftDeg)
        if (!compactDraft) return angle / degPerPx
        var lo = 0.0
        var hi = width.toDouble()
        repeat(36) {
            val mid = (lo + hi) / 2
            if (columnAngle(mid) < angle) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    /** 仰角 [elevationDeg] の画素の行(小数)。 */
    fun y(elevationDeg: Double): Double = (topDeg - elevationDeg) / degPerPx
}

/**
 * 視点のまわりの標高(m)。近いほど細かい段([rings]、細かい順)を重ね、各段の点の標高を [heights] に持つ
 * ([TerrainPanorama.ringPoints] と同じ並び。求められない点は NaN)。足もとを下げた格子([PanoramaFoot.lowered])なら、下げ方を [foot] に、
 * 下げる前の格子を [original] に持つ。格子の端より手前でも、[limitKm] km より遠くは描かない(「眺望の距離」)。
 */
class PanoramaGrid(
    val rings: List<PanoramaRing>,
    internal val heights: List<FloatArray>,
    val foot: PanoramaFoot? = null,
    private val original: PanoramaGrid? = null,
    val limitKm: Double = TerrainPanorama.MAX_DISTANCE_KM,
) {
    // 拡大時だけ、32 点ごとの最高仰角・最後に見えた距離・直前の仰角を保存する。
    // 1 方位は最大 35 組。4,096 方位で配列は約 3.3 MiB。
    private val rays = object : LinkedHashMap<Double, DoubleArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Double, DoubleArray>?) = size > 4096
    }
    private var rayEye = Double.NaN

    internal fun ray(bearing: Double, eye: Double): DoubleArray? = synchronized(rays) {
        if (rayEye != eye) {
            rays.clear()
            rayEye = eye
        }
        rays[bearing]
    }

    internal fun rememberRay(bearing: Double, eye: Double, ray: DoubleArray) = synchronized(rays) {
        if (rayEye == eye) rays[bearing] = ray
    }

    // 標高を繰り返し引くので段と標高の参照を配列にまとめる。標高の中身は共有する。
    private val ringArray = rings.toTypedArray()
    private val heightArray = heights.toTypedArray()

    init {
        require(rings.isNotEmpty() && rings.size == heights.size) { "格子の段と標高の数が合わない" }
        for (k in rings.indices) {
            require(heights[k].size == rings[k].samples * rings[k].samples) { "${k} 段目の標高の数が合わない" }
            if (k > 0) require(rings[k].halfKm > rings[k - 1].halfKm) { "格子の段は細かい(狭い)順に並べる" }
        }
    }

    /** 格子の外側の端(km)。 */
    val reachKm: Double get() = rings.last().halfKm

    /** 地形を描き、山名を出す最も遠い距離(km)。 */
    val viewKm: Double = min(limitKm, rings.last().halfKm)

    /**
     * 視点から東へ [eastKm]・北へ [northKm] の地点の標高(m)。その地点を含む最も細かい段の、周りの 4 点から直線で求める。
     * 重みが 0 の点(格子点の上ならその点以外)は使わない。周りに求められない点があれば粗い段で求め直し、最も粗い段でも
     * 求められなければ、求められた点だけで重みを割り直す。格子の外か、周りのどの点も求められなければ NaN。
     */
    fun heightAt(eastKm: Double, northKm: Double): Double {
        val r = max(abs(eastKm), abs(northKm))
        for (k in ringArray.indices) {
            val ring = ringArray[k]
            if (r > ring.halfKm) continue
            val n = ring.samples
            val gx = (eastKm + ring.halfKm) / ring.stepKm
            val gy = (ring.halfKm - northKm) / ring.stepKm
            // 段の内側では格子座標が負にならないので、整数への変換で切り捨てられる。
            val a = min(gx.toInt(), n - 2)
            val b = min(gy.toInt(), n - 2)
            val fx = gx - a
            val fy = gy - b
            val h = heightArray[k]
            val i = b * n + a
            // 格子の内側で 4 点とも標高があれば、点ごとの欠損判定と重みの判定を省く。
            // 端や欠損のある場所では、下で重みが正の点だけを使って計算し直す。
            if (fx > 0 && fx < 1 && fy > 0 && fy < 1) {
                val value = interpolate(h, i, n, fx, fy)
                if (!value.isNaN()) return value
            }
            var sum = 0.0
            var weight = 0.0
            var missing = false
            fun add(index: Int, w: Double) {
                // 重みが 0 の点は、求められなくても結果に関わらない(NaN に 0 を掛けても NaN になるので外す)。
                if (w <= 0) return
                val v = h[index]
                if (v.isNaN()) {
                    missing = true
                } else {
                    sum += v * w
                    weight += w
                }
            }
            add(i, (1 - fx) * (1 - fy))
            add(i + 1, fx * (1 - fy))
            add(i + n, (1 - fx) * fy)
            add(i + n + 1, fx * fy)
            // 細かい段の端で求められない点があれば、粗い段で求め直す。
            if (!missing) return sum / weight
            if (k == rings.size - 1) return if (weight > 0) sum / weight else Double.NaN
        }
        return Double.NaN
    }

    /**
     * 視点から [distanceKm] km・方位 [bearingDeg] にある標高 [summitM] m の山頂を、足もとの地面に合わせて下げた標高。
     * 地形データの山頂は公表の標高より低めなので、標高だけから下げる量を決めると、地面だけが大きく下がって札が浮くことがある。
     * その地点の地面が下がった分は、必ず下げる。
     */
    fun loweredSummitM(summitM: Double, distanceKm: Double, bearingDeg: Double): Double {
        if (foot == null || original == null) return summitM
        val east = distanceKm * sin(Math.toRadians(bearingDeg))
        val north = distanceKm * cos(Math.toRadians(bearingDeg))
        val drop = original.heightAt(east, north) - heightAt(east, north)
        val lowered = foot.lower(summitM, distanceKm)
        // 地面の標高が分からなければ(NaN)、山頂の標高だけで決める。
        return if (drop > 0) min(lowered, summitM - drop) else lowered
    }

    /** [ring] 段目の点のうち、標高が求められた点の割合(0〜1)。 */
    fun knownFraction(ring: Int): Double {
        val h = heights[ring]
        return h.count { !it.isNaN() }.toDouble() / h.size
    }

    /** [eastKm]・[northKm] を含む最も細かい段の点の間隔(km)。格子の外なら最も粗い段の間隔。 */
    fun stepAt(eastKm: Double, northKm: Double): Double {
        val r = max(abs(eastKm), abs(northKm))
        return (rings.firstOrNull { r <= it.halfKm } ?: rings.last()).stepKm
    }

    /** 近くから順に標高を求める。方位が同じなら、いったん外れた格子には戻らない。 */
    internal fun rayHeights(east: Double, north: Double, distances: DoubleArray, out: DoubleArray): Int {
        val extent = max(abs(east), abs(north))
        val reach = viewKm
        var k = 0
        for (level in ringArray.indices) {
            val ring = ringArray[level]
            val h = heightArray[level]
            val n = ring.samples
            val half = ring.halfKm
            val step = ring.stepKm
            while (k < distances.size) {
                val d = distances[k]
                if (d > reach) return k
                if (d * extent > half) break
                val x = d * east
                val y = d * north
                val gx = (x + half) / step
                val gy = (half - y) / step
                val a = min(gx.toInt(), n - 2)
                val b = min(gy.toInt(), n - 2)
                val fx = gx - a
                val fy = gy - b
                val value = if (fx > 0 && fx < 1 && fy > 0 && fy < 1) {
                    interpolate(h, b * n + a, n, fx, fy)
                } else Double.NaN
                // 格子の端と欠損は、重みが正の点と粗い段を調べる通常の処理に任せる。
                out[k++] = if (value.isNaN()) heightAt(x, y) else value
            }
        }
        return k
    }

    private fun interpolate(h: FloatArray, i: Int, n: Int, fx: Double, fy: Double): Double {
        val w00 = (1 - fx) * (1 - fy)
        val w10 = fx * (1 - fy)
        val w01 = (1 - fx) * fy
        val w11 = fx * fy
        val value = h[i] * w00 + h[i + 1] * w10 + h[i + n] * w01 + h[i + n + 1] * w11
        return value / (w00 + w10 + w01 + w11)
    }

    /** 東西南北の 4 点が同じ段に収まれば、段と格子の探索を 1 回で済ませる。 */
    internal fun shade(east: Double, north: Double, light: DoubleArray): Double {
        val r = max(abs(east), abs(north))
        val k = rings.indexOfFirst { r <= it.halfKm }.let { if (it < 0) rings.lastIndex else it }
        val ring = rings[k]
        val half = ring.halfKm
        val s = ring.stepKm
        val scale = 2 * s * 1000
        if (r + s < half && (k == 0 || r - s > rings[k - 1].halfKm)) {
            val n = ring.samples
            val gx = (east + half) / s
            val gy = (half - north) / s
            val a = gx.toInt()
            val b = gy.toInt()
            val i = b * n + a
            val fx = gx - a
            val fy = gy - b
            val h = heights[k]
            // 丸めで隣の区画に入る格子線の近くでは、従来どおり各点の位置から求める。
            if (fx > 1e-9 && fx < 1 - 1e-9 && fy > 1e-9 && fy < 1 - 1e-9 && a in 1 until n - 2 && b in 1 until n - 2) {
                val dx = interpolate(h, i + 1, n, (east + s + half) / s - (a + 1), fy) -
                    interpolate(h, i - 1, n, (east - s + half) / s - (a - 1), fy)
                val dy = interpolate(h, i - n, n, fx, (half - (north + s)) / s - (b - 1)) -
                    interpolate(h, i + n, n, fx, (half - (north - s)) / s - (b + 1))
                if (!dx.isNaN() && !dy.isNaN()) return lighting(dx / scale, dy / scale, light)
            }
        }
        val dx = (heightAt(east + s, north) - heightAt(east - s, north)) / scale
        val dy = (heightAt(east, north + s) - heightAt(east, north - s)) / scale
        return lighting(dx, dy, light)
    }

    internal fun lighting(dx: Double, dy: Double, light: DoubleArray): Double {
        if (dx.isNaN() || dy.isNaN()) return 1.0
        val lambert = (-dx * light[0] - dy * light[1] + light[2]) / sqrt(dx * dx + dy * dy + 1)
        return (lambert / light[2]).coerceIn(0.0, 1.6)
    }
}

/** GPS で測った標高(海抜, m)[altitudeM] と、その誤差の目安(m、約 68% の確からしさ)[accuracyM]。誤差が分からなければ null。 */
data class GpsAltitude(val altitudeM: Double, val accuracyM: Double?)

/**
 * 地形データの標高から、視点から見た 360° の眺望の画像を作る(試作)。
 *
 * 1. 視点のまわりの標高を、近いほど細かい格子([RINGS])で求めておく([ringPoints] の地点の標高を [PanoramaGrid] にする)。
 * 2. 方位 1 列ごとに、視点から遠くへ向かって格子の標高をたどり、見上げる角度(地球の丸みと大気の屈折を考える)が
 *    今までより高くなった所だけを塗る。手前の山に隠れる所は描かれない。
 * 3. 色は標高の段彩(地表データがあれば森林・水域で塗り分ける)と、北西から光を当てた陰影。遠いほど空の色にかすませる。手前の尾根の上端と稜線には線を引く。
 *
 * 端末の向きを変えても描き直さず、画像を送って見せる前提。見えている山は [visiblePeaks] で求める。
 */
object TerrainPanorama {
    /** 標高を求める格子の段。半径 4 km を約 25 m、16 km を 100 m、48 km を 300 m、144 km を 1 km おき。 */
    val RINGS = listOf(PanoramaRing(4.0, 321), PanoramaRing(16.0, 321), PanoramaRing(48.0, 321), PanoramaRing(144.0, 289))

    /** 下書きの画素の間隔だけに使う。標高の格子は本番と共通。 */
    const val PREVIEW_COARSENESS = 4

    /** 地形の準備で 80 %、下書きの描画で 99 % まで進め、表示時に 100 % にする。 */
    fun previewDrawProgress(fraction: Float): Float = 0.8f + 0.19f * fraction.coerceIn(0f, 1f)

    /** 下書きと同じ上下の範囲で、北から全周を本番の解像度で描く。 */
    fun fullView(draft: PanoramaView) = PanoramaView(topDeg = draft.topDeg, bottomDeg = draft.bottomDeg)

    /** 設定で選べる、眺望を描く最も遠い距離(km)。短くすると早く作れる(PC で 30 km は 140 km の 5〜6 割の時間)。 */
    val DISTANCE_CHOICES_KM = listOf(30, 50, 140, 200)

    /** 眺望を描く最も遠い距離の既定(km)。[RINGS] の広さ。 */
    const val DEFAULT_DISTANCE_KM = 140

    /** 200 km を選んだときの格子の段。[RINGS] の外側の段を、同じ 1 km おきのまま 204 km まで広げる。 */
    private val FAR_RINGS = RINGS.dropLast(1) + PanoramaRing(204.0, 409)

    /**
     * 最も遠い距離 [distanceKm] km までの眺望を作る格子の段。既定([DEFAULT_DISTANCE_KM])なら [RINGS]、それより長ければ [FAR_RINGS]。短ければ、
     * [RINGS] の内側の 2 段(16 km まで)の外に、[distanceKm] km までの 1 段を置く(外側の 2 段の代わり)。
     */
    fun rings(distanceKm: Int): List<PanoramaRing> {
        if (distanceKm > DEFAULT_DISTANCE_KM) return FAR_RINGS
        if (distanceKm == DEFAULT_DISTANCE_KM) return RINGS
        val inner = RINGS.take(2)
        return inner + PanoramaRing(max(distanceKm.toDouble(), inner.last().halfKm + 4), OUTER_RING_SAMPLES)
    }

    /** [rings] で、距離を短くしたときの外側の段の点の数(50 km で約 300 m おき)。 */
    private const val OUTER_RING_SAMPLES = 321

    /** 下書きの画像の範囲のもと。1 画素の角度を [PREVIEW_COARSENESS] 倍にする。 */
    val PREVIEW_VIEW = PanoramaView(degPerPx = PanoramaView().degPerPx * PREVIEW_COARSENESS)

    /** 正面の画素密度を通常の下書きの縦横 2 倍にする。 */
    fun previewView(headingDeg: Double) =
        PREVIEW_VIEW.copy(leftDeg = headingDeg, degPerPx = PREVIEW_VIEW.degPerPx / 3)

    /** 設定で選べる最も遠い距離(km)。 */
    const val MAX_DISTANCE_KM = 200.0

    /** 地面に立つ人の目の高さ(m)。 */
    const val EYE_HEIGHT_M = 1.6

    /**
     * 視点を目の高さより上げる高さ(m)。地形データは平滑化と補間で山頂や尾根が実際より低くなりやすく、目の高さちょうどだと
     * 足もとの地面が手前の景色を隠しすぎるので、少し高い所から見たように描く。
     */
    const val EYE_LIFT_M = 2.0

    /** 視点の、地面からの高さ(m)。目の高さに [EYE_LIFT_M] を足したもの。 */
    const val EYE_ABOVE_GROUND_M = EYE_HEIGHT_M + EYE_LIFT_M

    /** GPS の標高が地形データよりこれだけ(m)以上高ければ、視点に GPS の標高を使う([observerGroundM])。 */
    const val GPS_RISE_M = 30.0

    /** GPS の標高を視点に使うのに要る、地形データとの差の、誤差([GpsAltitude.accuracyM])に対する倍率。約 95% の確からしさにあたる。 */
    const val GPS_ACCURACY_RATIO = 2.0

    /** たどり始める距離(km)と、距離に対する 1 歩の割合。 */
    internal const val START_KM = 0.03

    /** 地図を貼った眺望の下端をなじませる行の数を、画像の高さのこの数分の 1 にする([fadeFoot])。 */
    private const val FOOT_FADE_ROWS = 16
    internal const val STEP_RATIO = 0.005
    internal const val MIN_STEP_KM = 0.01

    /**
     * 画像を描くときにたどり始める距離(km)と、近くでの距離に対する 1 歩の割合。[START_KM] から描くと、それより手前の地面が
     * どれも同じ地点の色になり、足もとに縦縞の帯が出るので、もっと近くから細かく描く。
     */
    internal const val DRAW_START_KM = 0.005
    internal const val NEAR_STEP_RATIO = 0.2

    // すべての方位で同じ距離をたどる。足し算の順を変えず、曲率と屈折の補正も先に求める。
    internal val distances = generateSequence(DRAW_START_KM) { d ->
        d + max(min(MIN_STEP_KM, d * NEAR_STEP_RATIO), d * STEP_RATIO)
    }.takeWhile { it <= MAX_DISTANCE_KM }.toList().toDoubleArray()
    internal val drops = DoubleArray(distances.size) { GeoMath.dropM(distances[it] * 1000) }


    /** 山頂の手前で、山頂より高い地形だけを隠すものとみなす範囲(距離に対する割合と最小、km)。 */
    private const val SELF_SLOPE_RATIO = 0.03
    private const val SELF_SLOPE_MIN_KM = 0.3

    /** 山頂のすぐ手前で見ない範囲(格子の点の間隔に対する倍率と最小、km)。補間した山頂付近の斜面を除くため。 */
    private const val SUMMIT_STEPS = 1.5
    private const val SUMMIT_MIN_KM = 0.05

    /** 山頂が隠れているとみなす、手前の地形の見上げる角度の差(°)。 */
    private const val VISIBLE_TOLERANCE_DEG = 0.1

    /** 山頂から視点の方へ下っていき、最も低い所からこれだけ(m)上り返したら、そこまでの最も低い地点を麓とみなす([inspectPeak])。 */
    private const val FOOT_RISE_M = 100.0

    /** 眺望で山名の札を出す順の、タグ 1 つあたりの上乗せ(°)。[PanoramaPeak.priority]。 */
    const val TAG_BONUS_DEG = 1.0

    /** 山頂の手前の、山頂より高いとみなす標高の差(m)。補間の誤差の分。 */
    private const val HIGHER_THAN_SUMMIT_M = 10.0

    /** 画像の上端の仰角の上限(度)。急な斜面の山頂も入るように広げるが、画像が大きくなりすぎないようにする。 */
    const val MAX_TOP_DEG = 45.0

    /** 画像の下端の仰角の下限(度)。山頂から見下ろす斜面も入るように広げるが、画像が大きくなりすぎないようにする。 */
    const val MIN_BOTTOM_DEG = -60.0

    /** 陰影の、光の向き(北から時計回り、度)と高さ(度)。 */
    internal const val LIGHT_AZIMUTH = 315.0
    internal const val LIGHT_ALTITUDE = 45.0

    /** 遠くがかすむ距離の目安(km)。この距離で約 63% 空の色に近づく。 */
    internal const val HAZE_KM = 45.0

    /** 眺望の画像の、空の画素(透明)。空は時間帯で色が変わるので、画面に出すときに画像の後ろへ描く([PanoramaTone])。 */
    const val SKY = 0

    /** 水面に映る空の割合の最大と、その割合が約 37% に減る見下ろす角度(°)。 */
    internal const val MAX_REFLECTION = 0.5
    internal const val REFLECTION_DEG = 2.0

    /** 稜線とみなす、手前の尾根と奥の地面の距離の差(km、距離に対する割合と最小)。 */
    internal const val RIDGE_RATIO = 0.03
    internal const val RIDGE_MIN_KM = 0.15

    /**
     * 段 [ring] の標高を求めるのに使うレベル。制御点の間隔が段の点の間隔より細かい段のうち最も粗い段
     * (どの段も粗いときは最も細かい段)。段が無ければ null。
     */
    fun ringLevel(levels: List<TerrainLevel>, ring: PanoramaRing, lat: Double): TerrainLevel? {
        val coarseFirst = levels.sortedBy { it.z }
        return coarseFirst.firstOrNull { pointSpacing(it.z, lat) <= ring.stepKm * 1000 } ?: coarseFirst.lastOrNull()
    }

    /** ズーム [z] のタイルの、緯度 [lat] でのおおよその制御点の間隔(m)。 */
    private fun pointSpacing(z: Int, lat: Double): Double =
        TerrainData.WORLD_WIDTH_METRES * cos(Math.toRadians(lat)) / 2.0.pow(z) / POINTS_PER_TILE_SIDE

    /** 1 枚のタイルの幅を、制御点のおおよその間隔で割った値。ズームを選ぶときの目安。 */
    private const val POINTS_PER_TILE_SIDE = 64.0

    /**
     * 段 [ring] の点の緯度経度。北西の角から行ごとに並べ、点ごとに緯度・経度の順に入れる(長さは点の数の 2 乗の 2 倍)。
     * [out] を渡すと、その [fromRow] 行目から [untilRow] 行目(含まない)だけを書く(行ごとに分けて並行に計算できる)。
     */
    fun ringPoints(
        lat: Double,
        lon: Double,
        ring: PanoramaRing,
        out: DoubleArray = DoubleArray(ring.samples * ring.samples * 2),
        fromRow: Int = 0,
        untilRow: Int = ring.samples,
    ): DoubleArray {
        val n = ring.samples
        require(out.size == n * n * 2 && fromRow in 0..untilRow && untilRow <= n) { "点の配列の大きさか行の範囲が正しくない" }
        // 球面上の移動先を東西・南北の成分から直接求める。左右の点は緯度が同じで、経度の差は逆符号。
        val phi = Math.toRadians(lat)
        val lambda = Math.toRadians(lon)
        val s = sin(phi)
        val c = cos(phi)
        for (b in fromRow until untilRow) {
            val north = ring.halfKm - b * ring.stepKm
            for (a in 0 until (n + 1) / 2) {
                val east = a * ring.stepKm - ring.halfKm
                val d = sqrt(east * east + north * north)
                val angle = d / GeoMath.EARTH_RADIUS_KM
                val scale = if (d == 0.0) 0.0 else sin(angle) / d
                val cosAngle = cos(angle)
                val sinLat = (s * cosAngle + c * scale * north).coerceIn(-1.0, 1.0)
                val delta = atan2(east * scale * c, cosAngle - s * sinLat)
                val i = (b * n + a) * 2
                val j = (b * n + n - 1 - a) * 2
                out[i] = Math.toDegrees(asin(sinLat))
                out[j] = out[i]
                out[i + 1] = (Math.toDegrees(lambda + delta) + 540.0) % 360.0 - 180.0
                out[j + 1] = (Math.toDegrees(lambda - delta) + 540.0) % 360.0 - 180.0
            }
        }
        return out
    }

    /**
     * 格子の標高 [rawM] を、眺望の地面の高さ(m)にする。負の標高とデータの外(NaN)は 0 m とみなす。描画・山の見え方・
     * 稜線の目安で同じ高さを使う。
     */
    fun surfaceM(rawM: Double): Double = if (rawM.isNaN() || rawM < 0) 0.0 else rawM

    /**
     * [grid] で眺望を作れるか。どれかの段に、標高の分かる点(陸)が 1 つでもあれば作れる。標高の分からない所は 0 m の平らな面とみなすので
     * (色は地表データの水域で決める)、船の上や海の上空のように、視点のまわりが海だけでもよい。眺望の届く範囲に陸がまったく無い所(遠い沖、海外)では、
     * 平らな面だけになるので作らない。
     */
    fun hasTerrain(grid: PanoramaGrid): Boolean = grid.rings.indices.any { grid.knownFraction(it) > 0 }

    /** 登録標高がないときだけ、最初に取得した地形の標高を使う。 */
    fun eyeAltitude(groundM: Double?, terrainM: Double): Double {
        if (groundM == null || !groundM.isFinite()) return eyeAltitude(surfaceM(terrainM))
        return eyeAltitude(groundM)
    }

    /** 地面の高さ [groundM] に立つ人の視点の高さ(m、[EYE_ABOVE_GROUND_M] を足す)。地面が分からなければ 0 m に立つとみなす。 */
    fun eyeAltitude(groundM: Double?): Double = (groundM?.takeIf { it.isFinite() } ?: 0.0) + EYE_ABOVE_GROUND_M

    /**
     * 現在地から見るときの、視点の地面の高さ(m)。ふだんは地形データの標高 [terrainM] を使う。GPS の標高 [gps] がそれより
     * [GPS_RISE_M] m 以上、かつ誤差の [GPS_ACCURACY_RATIO] 倍以上高いときは、[gps] を使う。粗い地形データでは小さな山が消えていて、視点が実際より大きく下がり、
     * 手前の丘が遠くの山並みを隠すことがあるため。GPS の標高には誤差があるので、差が小さいとき、GPS の方が低いとき、
     * 誤差が分からないときは使わない。
     */
    fun observerGroundM(terrainM: Double, gps: GpsAltitude?): Double {
        val accuracyM = gps?.accuracyM ?: return terrainM
        if (!gps.altitudeM.isFinite() || !accuracyM.isFinite() || accuracyM < 0) return terrainM
        val needed = max(GPS_RISE_M, accuracyM * GPS_ACCURACY_RATIO)
        return if (gps.altitudeM - surfaceM(terrainM) >= needed) gps.altitudeM else terrainM
    }

    /**
     * 眺望の画像のうち、列 [fromX]〜[untilX](含まない)を [out](一辺 [PanoramaView.width] × [PanoramaView.height]、
     * 0xAARRGGBB)に描く。視点の目の高さは [eyeM](m)。列ごとに分けて並行に描ける。
     * [cover] があれば、地面を森林・水域で塗り分ける(無ければ標高だけで塗る)。[texture] があれば、その上に地図を貼る
     * (地図の無い所は、下の地面の色が見える)。
     */
    fun render(
        grid: PanoramaGrid,
        eyeM: Double,
        view: PanoramaView,
        palette: PanoramaPalette,
        out: IntArray,
        fromX: Int = 0,
        untilX: Int = view.width,
        cover: PanoramaCover? = null,
        texture: PanoramaTexture? = null,
        rememberRays: Boolean = false,
        sequence: PanoramaSequence.Frame? = null,
        markRidges: Boolean = false,
        recordRidge: ((Int, Int) -> Unit)? = null,
    ) {
        val width = view.width
        val height = view.height
        require(out.size == width * height) { "画像の大きさが合わない" }
        val maxKm = grid.viewKm
        val light = lightVector()
        val ridgeShade = texture?.ridgeShade ?: palette.ridgeShade
        for (x in fromX until untilX) {
            for (y in 0 until height) out[y * width + x] = SKY
            val bearing = Math.toRadians(view.leftDeg + view.columnAngle(x + 0.5))
            val se = sin(bearing)
            val ce = cos(bearing)
            // 方位ごとに正方形の段の境界までの距離を追う。手前から奥へ進むので段は戻らない。
            val axis = max(abs(se), abs(ce))
            var firstRing = 0
            var firstLayer = 0
            // 描いた中で最も上の行。これより上はまだ空。
            var top = height
            // 今までに見上げた最も高い角度と、それを更新した(地形が手前の尾根に隠れていなかった)最後の距離。
            // 稜線の判定は、画素の行に丸める前の角度で行う(同じ行に留まるあいだも距離を進める)。
            var maxAngle = Double.NEGATIVE_INFINITY
            var lastVisibleKm = 0.0
            var pendingY = -1.0
            var pendingKm = 0.0
            // 1 つ手前の点の距離と、見上げる角度(手前の尾根に隠れていてもよい)。
            var previousKm = 0.0
            var previousAngle = Double.NEGATIVE_INFINITY
            val column = sequence?.columns?.get(x)
            val cached = if (column == null && rememberRays) grid.ray(bearing, eyeM) else null
            val recording = if (column == null && rememberRays && cached == null) DoubleArray(distances.size / 32 * 3) else null
            var sample = 0
            if (cached != null) {
                // ここまで見える斜面がすべて画面より下なら、その先から描き始められる。
                var i = 0
                while (i < cached.size && view.y(cached[i]) >= height) i += 3
                if (i > 0) {
                    sample = i / 3 * 32
                    maxAngle = cached[i - 3]
                    lastVisibleKm = cached[i - 2]
                    previousAngle = cached[i - 1]
                    previousKm = distances[sample - 1]
                }
            }
            if (column != null) sample = column.first(view, height)
            val end = column?.count ?: distances.size
            while (sample < end) {
                val k = column?.sample(sample) ?: sample
                val d = distances[k]
                if (d > maxKm) break
                val angle = if (column == null) {
                    val raw = grid.heightAt(d * se, d * ce)
                    Math.toDegrees(atan2(surfaceM(raw) - eyeM - drops[k], d * 1000))
                } else {
                    previousKm = if (k == 0) 0.0 else distances[k - 1]
                    previousAngle = column.before(sample)
                    column.angle(sample)
                }
                if (angle >= maxAngle) {
                    val row = floor(view.y(angle)).toInt()
                    // 奥の斜面が同じ行から見え始めたら、次の行に進むまで手前の尾根の高さを保つ。
                    if (top < height && pendingY < 0) {
                        val ridge = column?.ridge(sample) ?: (d - lastVisibleKm > max(RIDGE_MIN_KM, lastVisibleKm * RIDGE_RATIO))
                        if (ridge) {
                            pendingY = view.y(maxAngle)
                            pendingKm = lastVisibleKm
                        }
                    }
                    if (row < top) {
                        val start = max(row, 0)
                        // 手前の尾根の上端に線を引く(尾根に隠れていた区間が長く、奥の地面との距離が大きく離れているとき)。
                        // いちばん下の行は画面で下へ引き伸ばして足もとを塗り、そのとき 1 つ上の行の色も混ざることがあるので、下の 2 行には線を引かない(線のある列だけが縦の筋になるため)。
                        if (pendingY >= 0) {
                            val level = ridgeOpacity(pendingKm)
                            recordRidge?.invoke(top, level)
                            ridgeLine(out, x, width, height, top, pendingY, false, fadedShade(ridgeShade, level), markRidges)
                            pendingY = -1.0
                        }
                        val near = previousKm * axis
                        while (firstRing + 1 < grid.rings.size && near > grid.rings[firstRing].halfKm) firstRing++
                        if (texture != null) {
                            while (firstLayer + 1 < texture.layers.size && near > texture.layers[firstLayer].halfKm) firstLayer++
                        }
                        val neighbors = sequence?.neighbors
                        // 両端の画素は斜面の外にはみ出し得る。内側だけ一定の増分で進める。
                        val advance = sequence?.materials != null && neighbors == null && top - start >= 4 &&
                            previousAngle.isFinite() && angle > previousAngle
                        val step = if (advance) (previousKm - d) * view.degPerPx / (angle - previousAngle) else 0.0
                        val stepEast = step * se
                        val stepNorth = step * ce
                        var rowKm = d
                        var east = d * se
                        var north = d * ce
                        for (r in start until top) {
                            if (neighbors != null) {
                                val shared = neighbors.color(r)
                                if (shared != 0) {
                                    out[r * width + x] = shared
                                    continue
                                }
                            }
                            // 1 歩が何行にもなる斜面で同じ色が縦に続いて粗く見えないよう、行ごとの距離を、1 つ手前の点との間で
                            // 求め、その地点の色で塗る。
                            var rowDeg = angle
                            if (advance && r > start + 1 && r < top - 1) {
                                rowDeg = view.topDeg - (r + 0.5) * view.degPerPx
                                rowKm += step
                                east += stepEast
                                north += stepNorth
                            } else if (previousAngle.isFinite() && angle > previousAngle) {
                                rowDeg = (view.topDeg - (r + 0.5) * view.degPerPx).coerceIn(previousAngle, angle)
                                rowKm = previousKm + (d - previousKm) * (rowDeg - previousAngle) / (angle - previousAngle)
                                east = rowKm * se
                                north = rowKm * ce
                            }
                            val map = texture?.colorAt(east, north, firstLayer) ?: 0
                            val prepared = sequence?.materials?.color(east, north, rowDeg, map, texture, firstRing) ?: 0
                            if (prepared != 0) {
                                out[r * width + x] = palette.hazed(prepared, haze(rowKm))
                                continue
                            }
                            val rowRaw = grid.heightAt(east, north)
                            val ground = surfaceM(rowRaw)
                            // 水面は地表データだけで判定する。標高が負の平野もある。
                            // 地図で完全に覆われる画素では、その下の地表の色を求めない。
                            val shade = if (rowRaw.isNaN()) 1.0 else grid.shade(east, north, light)
                            val color = if (texture != null && map ushr 24 == 255) {
                                palette.draped(0, map, false, shade, texture.shadeStrength)
                            } else {
                                val base = if (cover == null) {
                                    palette.surface(ground, false, shade, Double.NaN, 0.0, 0.0)
                                } else {
                                    cover.withCover(east, north) { forest, water, gap ->
                                        palette.surface(ground, false, shade, forest, water, if (water > 0) reflection(rowDeg) else 0.0, gap)
                                    }
                                }
                                if (texture == null) base else palette.draped(base, map, false, shade, texture.shadeStrength)
                            }
                            out[r * width + x] = palette.hazed(color, haze(rowKm))
                        }
                        top = start
                    }
                    maxAngle = angle
                    lastVisibleKm = d
                    if (top == 0) break
                }
                previousKm = d
                previousAngle = angle
                sample++
                if (recording != null && sample % 32 == 0) {
                    val i = sample / 32 * 3
                    recording[i - 3] = maxAngle
                    recording[i - 2] = lastVisibleKm
                    recording[i - 1] = previousAngle
                }
            }
            if (recording != null) grid.rememberRay(bearing, eyeM, recording.copyOf(sample / 32 * 3))
            // 空との境(稜線)にも線を引く。
            if (top in 1 until height) {
                val level = ridgeOpacity(lastVisibleKm)
                recordRidge?.invoke(top, level)
                ridgeLine(out, x, width, height, top, view.y(maxAngle), true, fadedShade(ridgeShade, level), markRidges)
            }
        }
    }

    /**
     * 視点(目の高さ [eyeM] m)から [distanceKm] 先・方位 [bearingDeg] の標高 [targetM] m の地点(山頂など)が、手前の地形に
     * 隠れずに見えるか。1 つの地点だけを確かめるときに使う(アプリは山をまとめて [visiblePeaks] で調べる)。
     */
    internal fun isVisible(grid: PanoramaGrid, eyeM: Double, distanceKm: Double, bearingDeg: Double, targetM: Double): Boolean =
        !inspectPeak(grid, eyeM, distanceKm, bearingDeg, targetM, PeakRay()).isNaN()

    /** 1 つの山を調べるときの、道のりの地点ごとの標高と、そこまでの見上げる角度の最大。山ごとに作り直さずに使い回す。 */
    private class PeakRay {
        var heights = DoubleArray(1024)
        var nearest = DoubleArray(1024)
        var size = 0

        fun add(heightM: Double, nearestDeg: Double) {
            if (size == heights.size) {
                heights = heights.copyOf(size * 2)
                nearest = nearest.copyOf(size * 2)
            }
            heights[size] = heightM
            nearest[size] = nearestDeg
            size++
        }
    }

    /**
     * 視点(目の高さ [eyeM] m)から [distanceKm] 先・方位 [bearingDeg] の標高 [targetM] m の山を 1 度たどるだけで、手前の地形に
     * 隠れずに見えているかと、山として見えている高さ(°)を求める。隠れていれば(または格子の外なら)NaN。道のりの記録には [ray] を使い回す。
     *
     * 山頂までの地形の見上げる角度の最大が、山頂の角度を [VISIBLE_TOLERANCE_DEG] より超えたら隠れているとみなす(標高の補間の
     * 誤差の分)。山のすぐ手前([distanceKm] の 3% か 0.3 km の大きい方)は、その山自体の斜面のことが多いので、山頂より高い地形
     * (手前の別の尾根)だけを数える。山頂の格子の点の間隔の 1.5 倍(最小 0.05 km)までは見ない。
     *
     * 見えている高さは、山頂の見上げる角度から、山の麓までの手前の地形(尾根や麓そのもの)を見る角度の最大を引いたもの。
     * 麓は、山頂から視点の方へ下っていき、最も低い所から [FOOT_RISE_M] m 上り返す手前の、最も低い地点とする。
     * 目の前にそびえる山は大きく、遠くで頭だけ出ている山は小さくなる。山名の札を出す順([PanoramaPeak.priority])に使う。
     * 麓より低く見える山は 0。
     */
    private fun inspectPeak(
        grid: PanoramaGrid,
        eyeM: Double,
        distanceKm: Double,
        bearingDeg: Double,
        targetM: Double,
        ray: PeakRay,
    ): Double {
        if (distanceKm > grid.viewKm) return Double.NaN
        val target = GeoMath.elevationAngleDeg(eyeM, targetM, distanceKm)
        val bearing = Math.toRadians(bearingDeg)
        val se = sin(bearing)
        val ce = cos(bearing)
        val selfSlope = distanceKm - max(SELF_SLOPE_MIN_KM, distanceKm * SELF_SLOPE_RATIO)
        val until = distanceKm - max(SUMMIT_MIN_KM, grid.stepAt(distanceKm * se, distanceKm * ce) * SUMMIT_STEPS)
        ray.size = 0
        var highest = Double.NEGATIVE_INFINITY
        var d = START_KM
        while (d < until) {
            val raw = grid.heightAt(d * se, d * ce)
            val h = surfaceM(raw)
            val angle = GeoMath.elevationAngleDeg(eyeM, h, d)
            if (angle > target + VISIBLE_TOLERANCE_DEG && (d < selfSlope || h > targetM + HIGHER_THAN_SUMMIT_M)) {
                return Double.NaN
            }
            // 見えている高さには、データのある地点だけを使う。
            if (!raw.isNaN()) {
                highest = max(highest, angle)
                ray.add(h, highest)
            }
            d += max(MIN_STEP_KM, d * STEP_RATIO)
        }
        // 地形が無い(すぐそばの山・データの外)ときは、山頂の角度を大きさとみなす。
        if (ray.size == 0) return max(0.0, target)
        val heights = ray.heights
        var foot = ray.size - 1
        for (i in ray.size - 1 downTo 0) {
            if (heights[i] < heights[foot]) foot = i
            if (heights[i] > heights[foot] + FOOT_RISE_M) break
        }
        return max(0.0, target - ray.nearest[foot])
    }

    /**
     * [peaks] のうち、視点(目の高さ [eyeM] m)から手前の地形に隠れずに見える山と、その見上げる角度。標高の分からない山、
     * 眺望の外の山、視点のすぐそば(0.05 km 以内)の山は除く。山名を出す順([PanoramaPeak.priority] の高い順)に並べる。
     * 山ごとに [isCancelled] を確かめ、取り消されたら残りの山を調べずに空の一覧を返す(山が多いと時間がかかるため)。
     * [view] を渡すと、見上げる角度が眺望の画像の範囲の外になる山(足もとのすぐ近くの山など)も除く。
     */
    fun visiblePeaks(
        grid: PanoramaGrid,
        eyeM: Double,
        peaks: List<NearbyMountain>,
        view: PanoramaView? = null,
        isCancelled: () -> Boolean = { false },
    ): List<PanoramaPeak> {
        val out = ArrayList<PanoramaPeak>()
        val ray = PeakRay()
        for (p in peaks) {
            if (isCancelled()) return emptyList()
            val summit = p.mountain.elevationM ?: continue
            if (p.distanceKm < 0.05) continue
            // 足もとを下げた範囲の山は、札が地面から浮かないよう、山頂も下げる。
            val elevation = grid.loweredSummitM(summit, p.distanceKm, p.bearingDeg)
            // 画像の範囲の外の山は、地形をたどる前に除く。
            val angle = GeoMath.elevationAngleDeg(eyeM, elevation, p.distanceKm)
            if (view != null && angle !in view.bottomDeg..view.topDeg) continue
            // 見えているかと見えている高さを、1 度たどるだけで求める(山ごとに 2 度たどると、見える山が多い山頂で時間がかかるため)。
            val apparent = inspectPeak(grid, eyeM, p.distanceKm, p.bearingDeg, elevation, ray)
            if (apparent.isNaN()) continue
            out += PanoramaPeak(p, angle, apparent)
        }
        return out.sortedByDescending { it.priority }
    }

    /**
     * 視点(目の高さ [eyeM] m)から見た、空との境(稜線)の見上げる角度の目安(°)。方位 [stepDeg] 度ごとに、遠くへ向かって
     * 地形を見上げる角度の最大を求め、低い方から [fraction] の位置の値を返す(一部の方位の近い斜面に引っ張られないため)。
     * 画面の地平線の高さを決めるのに使う([PanoramaScreen.horizonY])。どの方位も地形が無ければ NaN。
     */
    fun skylineDeg(grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1.0, fraction: Double = 0.9): Double =
        skylineDeg(skylineAngles(grid, eyeM, stepDeg), fraction)

    /** [angles]([skylineAngles])の、低い方から [fraction] の位置の値。空なら NaN。 */
    fun skylineDeg(angles: List<Double>, fraction: Double = 0.9): Double {
        if (angles.isEmpty()) return Double.NaN
        val sorted = angles.sorted()
        return sorted[((sorted.size - 1) * fraction.coerceIn(0.0, 1.0)).roundToInt()]
    }

    /**
     * 眺望の画像の範囲。[base] の上端より高い稜線([angles] の最大)があれば、その山頂が切れないように上端を広げる
     * ([MAX_TOP_DEG] まで)。足もとの地面を見下ろす角度 [lowestDeg]([footBottomDeg])が [base] の下端より深ければ、
     * 山頂から見下ろす斜面が切れないように下端を広げる([MIN_BOTTOM_DEG] まで)。
     */
    fun fitView(angles: List<Double>, base: PanoramaView = PanoramaView(), lowestDeg: Double = Double.NaN): PanoramaView {
        val highest = angles.maxOrNull()
        val top = if (highest == null) base.topDeg else kotlin.math.ceil(highest + 1).coerceIn(base.topDeg, max(base.topDeg, MAX_TOP_DEG))
        val bottom = if (lowestDeg.isNaN()) base.bottomDeg else floor(lowestDeg - 1).coerceIn(min(base.bottomDeg, MIN_BOTTOM_DEG), base.bottomDeg)
        return if (top == base.topDeg && bottom == base.bottomDeg) base else base.copy(topDeg = top, bottomDeg = bottom)
    }

    /**
     * 視点(目の高さ [eyeM] m)から方位 [stepDeg] 度ごとに、いちばん近い地面(たどり始める距離)を見る角度のうち、最も深い角度(°)。
     * 画像の下端をここまで広げれば、足もとの斜面が切れない([footBottomDeg])。足もとを下げる前の格子([PanoramaFoot])で求める。
     * 地形データがまったく無ければ NaN。
     */
    fun lowestGroundDeg(grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1.0): Double {
        var lowest = Double.NaN
        var bearingDeg = 0.0
        while (bearingDeg < 360.0) {
            val bearing = Math.toRadians(bearingDeg)
            val raw = grid.heightAt(START_KM * sin(bearing), START_KM * cos(bearing))
            if (!raw.isNaN()) {
                val angle = GeoMath.elevationAngleDeg(eyeM, surfaceM(raw), START_KM)
                if (lowest.isNaN() || angle < lowest) lowest = angle
            }
            bearingDeg += stepDeg
        }
        return lowest
    }

    /**
     * 視点(目の高さ [eyeM] m)から方位 [stepDeg] 度ごとに、足もとの地面(地面を下げる範囲の [PanoramaFoot.REACH_KM] km まで)を見上げる
     * 角度の最大(足もとの地面の縁)を求め、そのうち最も低い角度(°)。画像の下端がこれより上だと、下端の行に、足もとの地面が写る方位と、
     * その奥の谷や斜面が写る方位が混ざり、画面で下へ引き伸ばしたときに色の違う長方形に見える。描画と同じ、足もとを下げた格子
     * ([PanoramaFoot.lowered])で、描画と同じ地点をたどって求める。地形データがまったく無ければ NaN。
     */
    internal fun footEdgeDeg(grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1.0): Double {
        var lowest = Double.NaN
        var bearingDeg = 0.0
        while (bearingDeg < 360.0) {
            val bearing = Math.toRadians(bearingDeg)
            val se = sin(bearing)
            val ce = cos(bearing)
            var edge = Double.NEGATIVE_INFINITY
            var found = false
            var d = DRAW_START_KM
            while (d <= PanoramaFoot.REACH_KM) {
                val raw = grid.heightAt(d * se, d * ce)
                if (!raw.isNaN()) found = true
                edge = max(edge, GeoMath.elevationAngleDeg(eyeM, surfaceM(raw), d))
                d += max(min(MIN_STEP_KM, d * NEAR_STEP_RATIO), d * STEP_RATIO)
            }
            if (found && (lowest.isNaN() || edge < lowest)) lowest = edge
            bearingDeg += stepDeg
        }
        return lowest
    }

    /**
     * 画像の下端に入れる、足もとの地面を見下ろす角度(°)。いちばん近い地面を見る角度([lowestGroundDeg]、足もとを下げる前の格子
     * [measured])と、足もとの地面の縁([footEdgeDeg]、下げた格子 [lowered])の、低い方。地形データがまったく無ければ NaN。
     */
    fun footBottomDeg(measured: PanoramaGrid, lowered: PanoramaGrid, eyeM: Double): Double =
        listOf(lowestGroundDeg(measured, eyeM), footEdgeDeg(lowered, eyeM)).filter { !it.isNaN() }.minOrNull() ?: Double.NaN

    /**
     * 視点(目の高さ [eyeM] m)から方位 [stepDeg] 度ごとに、遠くへ向かって地形を見上げる角度の最大(稜線の見上げる角度)。
     * 地形データがまったく無い方位は除く。
     */
    fun skylineAngles(
        grid: PanoramaGrid, eyeM: Double, stepDeg: Double = 1.0, fromDeg: Int = 0, untilDeg: Int = 360,
    ): List<Double> {
        val maxKm = grid.viewKm
        val angles = ArrayList<Double>()
        var bearingDeg = fromDeg.toDouble()
        while (bearingDeg < untilDeg) {
            val bearing = Math.toRadians(bearingDeg)
            val se = sin(bearing)
            val ce = cos(bearing)
            // 距離が正なら傾きと仰角の大小は同じ。角度への変換は方位ごとに 1 回で済む。
            var bestSlope = Double.NEGATIVE_INFINITY
            var bestKm = START_KM
            var bestHeight = 0.0
            var d = START_KM
            var found = false
            while (d <= maxKm) {
                val raw = grid.heightAt(d * se, d * ce)
                if (!raw.isNaN()) found = true
                val height = surfaceM(raw)
                val meters = d * 1000.0
                val slope = (height - eyeM - GeoMath.dropM(meters)) / meters
                if (slope > bestSlope) {
                    bestSlope = slope
                    bestKm = d
                    bestHeight = height
                }
                d += max(MIN_STEP_KM, d * STEP_RATIO)
            }
            // 地形データがまったく無い方位は数えない(海やデータの外は 0 m とみなすが、どこにも無ければ目安にならない)。
            if (found) angles += GeoMath.elevationAngleDeg(eyeM, bestHeight, bestKm)
            bearingDeg += stepDeg
        }
        return angles
    }

    /**
     * 眺望の画像 [pixels](一辺 [PanoramaView.width] × [PanoramaView.height]、0xAARRGGBB)の、いちばん下の行の平均の色。
     * 画面の下が画像の下端より下まであるとき、その部分を足もとの地面として一様に塗るのに使う(1 行を縦に引き伸ばすと、
     * 列ごとの色の違いが縦縞になるため)。
     */
    fun footColor(pixels: IntArray, view: PanoramaView): Int {
        val width = view.width
        val row = (view.height - 1) * width
        var r = 0L
        var g = 0L
        var b = 0L
        for (x in 0 until width) {
            val c = pixels[row + x]
            r += c shr 16 and 0xFF
            g += c shr 8 and 0xFF
            b += c and 0xFF
        }
        fun avg(sum: Long) = ((sum + width / 2) / width).toInt()
        return (0xFF shl 24) or (avg(r) shl 16) or (avg(g) shl 8) or avg(b)
    }

    /**
     * 眺望の画像 [pixels] の下端を、いちばん下の行の平均の色([footColor])へなじませる。地図を貼った眺望に使う。
     * 画面には画像の下端より下もいちばん下の行を引き伸ばして描くので、地図の線や文字の色があると、はっきりした縦縞になるため。
     */
    fun fadeFoot(pixels: IntArray, view: PanoramaView) = fadeFoot(pixels, view, view, footColor(pixels, view))

    /** [base] の眺望の一部を細かく描いた画像 [pixels](範囲は [view])を、[base] の画像と同じ高さで、足もとの色 [foot] へなじませる。 */
    fun fadeFoot(pixels: IntArray, view: PanoramaView, base: PanoramaView, foot: Int) {
        val bottomDeg = base.topDeg - base.height * base.degPerPx
        val fadeDeg = max(1, base.height / FOOT_FADE_ROWS) * base.degPerPx
        for (y in 0 until view.height) {
            val t = min(1 - (view.topDeg - (y + 1) * view.degPerPx - bottomDeg) / fadeDeg, 1.0)
            // 端数の誤差で、なじませる範囲のすぐ上の行を塗り直さない。
            if (t <= 1e-9) continue
            for (p in y * view.width until (y + 1) * view.width) pixels[p] = PanoramaPalette.VIEW.blend(pixels[p], foot, t * t * (3 - 2 * t))
        }
    }

    internal fun lightVector(): DoubleArray {
        val azimuth = Math.toRadians(LIGHT_AZIMUTH)
        val altitude = Math.toRadians(LIGHT_ALTITUDE)
        return doubleArrayOf(sin(azimuth) * cos(altitude), cos(azimuth) * cos(altitude), sin(altitude))
    }

    // 10 m ごとの霞を補間し、画素ごとの指数関数を省く。最大距離の次の点まで用意する。
    private val hazeTable = DoubleArray((MAX_DISTANCE_KM * 100).toInt() + 2) { 1 - exp(-it / (100 * HAZE_KM)) }

    internal fun haze(distanceKm: Double): Double {
        val x = distanceKm * 100
        val i = x.toInt()
        return hazeTable[i] + (hazeTable[i + 1] - hazeTable[i]) * (x - i)
    }

    /**
     * 水面に映る空の割合(0〜[MAX_REFLECTION])。見下ろす角度が浅い(遠い)水面ほど空を映して明るく、足もとの水面は暗い。
     * [angleDeg] は水面を見る角度(見下ろすと負)。
     */
    internal fun reflection(angleDeg: Double): Double = MAX_REFLECTION * exp(-max(0.0, -angleDeg) / REFLECTION_DEG)

    // 通常の地表での黒の不透明度（%）。遠景でも線を残す。
    internal fun ridgeOpacity(km: Double): Int = when {
        km <= 1 -> 45.0
        km <= 10 -> 45 - (km - 1) * 5 / 9
        km <= 30 -> 40 - (km - 10) / 2
        km <= 50 -> 30 - (km - 30) * 0.4
        km <= 100 -> 22 - (km - 50) * 0.2
        km <= 140 -> 12 - (km - 100) * 0.1
        else -> 8.0
    }.roundToInt()

    internal fun fadedShade(shade: Double, level: Int) =
        if (level == 45) shade else 1 - (1 - shade) * level / 45

    // 先頭行の端数を 1/64 画素刻みで記録する。空との境では透明度が地面の被覆率を兼ねる。
    internal fun ridgeLine(out: IntArray, x: Int, width: Int, height: Int, top: Int, y: Double,
                           sky: Boolean, shade: Double, mark: Boolean) {
        val q = ((y - top) * 64).roundToInt().coerceIn(0, 63)
        val p = top * width + x
        if (mark) {
            out[p] = -out[p] + ((q + if (sky && q > 0) 63 else 0) shl 24)
            return
        }
        if (sky) out[p] = skyEdge(out[p], q)
        if (top < height - 2) out[p] = darken(out[p], if (sky) shade else shade + (1 - shade) * q / 64)
        if (top + 1 < height - 2) out[p + width] = darken(out[p + width], shade)
        if (q != 0 && top + 2 < height - 2) out[p + width * 2] = darken(out[p + width * 2], 1 - (1 - shade) * q / 64)
    }

    internal fun skyEdge(color: Int, q: Int): Int =
        (color and 0xffffff) or (((255 * (64 - q) + 32) / 64) shl 24)

    internal fun darken(color: Int, factor: Double): Int {
        fun c(shift: Int) = ((color shr shift and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        return (color and 0xFF000000.toInt()) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }
}

/**
 * 眺望の色。地面は標高の段彩([stops]、標高(m)と 0xRRGGBB の組を低い順)に陰影を掛け、遠いほど [haze] に近づける。
 * 地表データがあるときは、森林でない地面を [openStops]、森林を [forestStops] の段彩で塗り、森林の割合で混ぜる。
 * 海と水域は [sea] に、映り込む空の色 [skyHorizon] を混ぜる。空そのものは塗らない([PanoramaTone])。
 */
class PanoramaPalette(
    internal val stops: List<Pair<Double, Int>>,
    internal val sea: Int,
    internal val haze: Int,
    internal val skyHorizon: Int,
    /** 陰影の強さ(0 で陰影なし)。 */
    internal val shadeStrength: Double = 0.55,
    /** 稜線の線の濃さ(色に掛ける倍率)。地図を貼ったときは [PanoramaTexture.ridgeShade] を使う。 */
    val ridgeShade: Double = 0.55,
    internal val openStops: List<Pair<Double, Int>> = stops,
    internal val forestStops: List<Pair<Double, Int>> = stops,
) {
    init {
        for (s in listOf(stops, openStops, forestStops)) {
            require(s.isNotEmpty() && s.zipWithNext().all { (a, b) -> a.first < b.first }) { "段彩の標高は低い順に並べる" }
        }
    }

    /**
     * 標高 [elevationM] の地面の色。[sea] なら海の色。[shade] は明るさ(平らで 1)、[haze] はかすみの割合(0〜1)。
     * [forest] は森林の割合(0〜1、地表データが無ければ NaN で標高だけで塗る)、[water] は水面として塗る割合(0〜1)。
     * 水面(海を含む)には陰影を掛けず、[reflection](0〜1)の割合で地平線の空の色を映す。
     */
    fun ground(
        elevationM: Double,
        sea: Boolean,
        shade: Double,
        haze: Double,
        forest: Double = Double.NaN,
        water: Double = 0.0,
        reflection: Double = 0.0,
    ): Int = hazed(surface(elevationM, sea, shade, forest, water, reflection), haze)

    /** [color] を、かすみの割合 [haze](0〜1)だけかすませる。 */
    internal fun hazed(color: Int, haze: Double): Int = blend(color, this.haze, haze)

    /**
     * 地面の色 [base] に、地図の色 [map](0xAARRGGBB)を透明度に合わせて重ねる。海でなければ、地図に強さ [strength] の
     * 陰影([shade])を掛ける。
     */
    internal fun draped(base: Int, map: Int, sea: Boolean, shade: Double, strength: Double): Int {
        val alpha = map ushr 24
        if (alpha == 0) return base
        val color = if (sea) map else scale(map, 1 + (shade - 1) * strength)
        return if (alpha == 255) color else blend(base, color, alpha / 255.0)
    }

    /** かすませる前の地面の色。引数は [ground] と同じ。 */
    internal fun surface(elevationM: Double, sea: Boolean, shade: Double, forest: Double, water: Double, reflection: Double, gap: Double = 0.0): Int {
        // 水がない地面では反射色、森林率が両端のときは使わない側の段彩を省く。
        val waterColor = if (sea || water > 0) blend(this.sea, skyHorizon, reflection.coerceIn(0.0, 1.0)) else 0
        if (sea || (water >= 1 && gap <= 0)) return waterColor
        val base = when {
            forest.isNaN() -> elevationColor(stops, elevationM)
            forest <= 0 -> elevationColor(openStops, elevationM)
            forest >= 1 -> elevationColor(forestStops, elevationM)
            else -> blend(elevationColor(openStops, elevationM), elevationColor(forestStops, elevationM), forest)
        }
        val lit = when (shade) {
            1.0 -> base or (0xFF shl 24)
            0.0 -> shaded(base, darkest)
            1.6 -> shaded(base, brightest)
            else -> scale(base, 1 + (shade - 1) * shadeStrength)
        }
        val color = if (water > 0) blend(lit, waterColor, water) else lit
        return if (gap > 0) blend(color, scale(PanoramaCover.DIAL_GROUND_RGB, 1 + (shade - 1) * shadeStrength), gap) else color
    }

    // 陰影が上下限に達したときの各色の明るさを先に求める。
    private val darkest = IntArray(256) { scale(it, 1 - shadeStrength) and 255 }
    private val brightest = IntArray(256) { scale(it, 1 + (1.6 - 1) * shadeStrength) and 255 }

    private fun shaded(rgb: Int, table: IntArray): Int = (0xFF shl 24) or
        (table[rgb shr 16 and 255] shl 16) or (table[rgb shr 8 and 255] shl 8) or table[rgb and 255]

    // 段彩の節が整数なら、1 m 区間の両端が同色のところは途中も同じ色になる。
    private fun colors(s: List<Pair<Double, Int>>): IntArray =
        if (s.all { it.first == floor(it.first) }) IntArray(4097) { exactColor(s, it.toDouble()) } else IntArray(0)

    private val plain = colors(stops)
    private val open = if (openStops === stops) plain else colors(openStops)
    private val forested = if (forestStops === stops) plain else colors(forestStops)

    private fun elevationColor(stops: List<Pair<Double, Int>>, elevationM: Double): Int {
        val table = if (stops === openStops) open else if (stops === forestStops) forested else plain
        val i = elevationM.toInt()
        if (elevationM >= 0 && i < table.lastIndex && table[i] == table[i + 1]) return table[i]
        return exactColor(stops, elevationM)
    }

    private fun exactColor(stops: List<Pair<Double, Int>>, elevationM: Double): Int {
        if (elevationM <= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) {
            val (h1, c1) = stops[i]
            if (elevationM <= h1) {
                val (h0, c0) = stops[i - 1]
                return blend(c0, c1, (elevationM - h0) / (h1 - h0))
            }
        }
        return stops.last().second
    }

    private fun scale(rgb: Int, factor: Double): Int {
        fun c(shift: Int) = ((rgb shr shift and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }

    internal fun blend(a: Int, b: Int, t: Double): Int {
        fun c(shift: Int) = ((a shr shift and 0xFF) * (1 - t) + (b shr shift and 0xFF) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }

    companion object {
        /** 方位盤の眺望の色。低い山は緑、2,000 m を超えると岩の茶、3,000 m を超えると雪の白に近づく。 */
        val VIEW = PanoramaPalette(
            stops = listOf(
                0.0 to 0x7A9A6A,
                800.0 to 0x6E8F60,
                1600.0 to 0x7D8A64,
                2300.0 to 0x8C7F6E,
                2800.0 to 0xA59C96,
                3300.0 to 0xEDEDF0,
            ),
            sea = 0x7FA3BE,
            haze = 0xB4C6DA,
            skyHorizon = 0xD8E6F2,
            // 森林でない地面: 低い所は畑や草地の黄緑、森林限界(2,500 m 付近)より上は岩の灰褐色から明るい灰色。
            // 雪は季節で変わるので塗らない。
            openStops = listOf(
                0.0 to 0xA7AE7C,
                1000.0 to 0x9CA673,
                1900.0 to 0x97986F,
                2500.0 to 0x938A7B,
                3000.0 to 0xA19C95,
                3700.0 to 0xC4C1BC,
            ),
            // 森林: 低い所は広葉樹の緑、高い所は針葉樹の濃い緑、森林限界の近くはハイマツの暗い緑。
            forestStops = listOf(
                0.0 to 0x62844C,
                1000.0 to 0x587C46,
                1800.0 to 0x4A6C40,
                2500.0 to 0x566A47,
            ),
        )
    }
}

/** 眺望で見えている山と、視点から見上げる角度([angleDeg]、°)、山として見えている高さ([apparentDeg]、°)。 */
data class PanoramaPeak(val peak: NearbyMountain, val angleDeg: Double, val apparentDeg: Double) {
    /**
     * 山名を出す順。山として見えている高さ([apparentDeg])が大きいほど、タグ(「日本百名山」など)が
     * 多いほど先にする。見上げる角度で決めると、山頂から見下ろす近くの山が、遠くで地平線に頭を出す山より後になるため。
     * タグの上乗せは方位盤([PeakLayout.TAG_BONUS_DEG])より小さくし、遠くの有名な山が目の前の山より先にならないようにする。
     */
    val priority: Double get() = apparentDeg + TerrainPanorama.TAG_BONUS_DEG * peak.mountain.tagCount
}

/**
 * 眺望を画面に出すときの位置。画面の中央が方位 [headingDeg]、地平線(仰角 0°)が上から [horizonY] 画素で、
 * 横は 1° を [pxPerDeg] 画素、縦はその [verticalScale] 倍で描く。
 */
data class PanoramaScreen(
    val widthPx: Double,
    val headingDeg: Double,
    val pxPerDeg: Double,
    val horizonY: Double,
    val verticalScale: Double = 1.0,
) {
    /** 方位 [bearingDeg] の横の位置(画素)。正面から ±180° の範囲で、画面の外にもなる。 */
    fun x(bearingDeg: Double): Double = widthPx / 2 + Heading.delta(headingDeg, bearingDeg) * pxPerDeg

    /** 仰角 [elevationDeg] の縦の位置(画素)。 */
    fun y(elevationDeg: Double): Double = horizonY - elevationDeg * pxPerDeg * verticalScale

    /** 画面の幅に入る方位の幅(°)。 */
    val fovDeg: Double get() = widthPx / pxPerDeg

    companion object {
        /** 画面の幅に入れる方位の幅(°)の既定と範囲。既定は方位盤の目盛りと同じ 60°。 */
        const val DEFAULT_FOV_DEG = 60.0
        const val MIN_FOV_DEG = 15.0
        const val MAX_FOV_DEG = 120.0

        /** 縦画面で最初に出すときの、方位の幅(°)の下限([initialFov])。狭すぎると見える山が減るため。 */
        const val MIN_INITIAL_FOV_DEG = 30.0

        /** 稜線が分からないときに地平線を置く高さ(画面の上からの割合)。 */
        const val HORIZON_RATIO = 0.6

        /**
         * 縦の強調の倍率。1 倍(強調しない)に固定している。遠くの山は見上げる角度が 1° 前後しかなく細い帯になるので、
         * 以前は縦だけ伸ばしてタップで切り替えていたが、誤作動しやすいのでやめた。
         */
        const val VERTICAL_EXAGGERATION = 1.0

        /** 稜線の目安([TerrainPanorama.skylineDeg])を置く高さ(画面の上からの割合)。上に山名の札を並べる余白を残す。 */
        const val SKYLINE_RATIO = 0.45

        /**
         * 横画面プレビューで、稜線の目安を置く高さ。画面が低く、上部の方位目盛りの分だけ余白が狭いので、周りより高い山の山名の札が
         * 上端を越えて消えないよう、縦画面より下げる。
         */
        const val LANDSCAPE_SKYLINE_RATIO = 0.5

        /** 地平線を置ける高さの範囲(画面の上からの割合)。 */
        const val MIN_HORIZON_RATIO = 0.35
        const val MAX_HORIZON_RATIO = 0.8

        /**
         * 高さ [heightPx] の画面で、稜線の目安 [skylineDeg](°)が [skylineRatio] の高さ(画面の上からの割合)に来るような地平線の位置(画素)。
         * 縦は 1° を [verticalPxPerDeg] 画素で描く。[MIN_HORIZON_RATIO]〜[MAX_HORIZON_RATIO] に収め、
         * [skylineDeg] が NaN なら [HORIZON_RATIO] にする。
         */
        fun horizonY(heightPx: Double, verticalPxPerDeg: Double, skylineDeg: Double, skylineRatio: Double = SKYLINE_RATIO): Double {
            if (skylineDeg.isNaN()) return heightPx * HORIZON_RATIO
            return (heightPx * skylineRatio + skylineDeg * verticalPxPerDeg)
                .coerceIn(heightPx * MIN_HORIZON_RATIO, heightPx * MAX_HORIZON_RATIO)
        }

        /**
         * 眺望を最初に出すときの方位の幅(°)。画像の下端(仰角 [bottomDeg])が、画面の下端から [bottomInsetPx] の高さに来る幅を
         * [minDeg]〜[maxDeg] に収める。平地では、山が細い帯になって足もとの一様な地面ばかりが見えるのを防ぐ。
         * 地平線の高さは [horizonY] と同じ決め方で、拡大すると動く分も入れる。
         */
        fun initialFov(
            widthPx: Double,
            heightPx: Double,
            bottomInsetPx: Double,
            skylineDeg: Double,
            bottomDeg: Double,
            verticalScale: Double = 1.0,
            minDeg: Double = MIN_INITIAL_FOV_DEG,
            maxDeg: Double = DEFAULT_FOV_DEG,
            skylineRatio: Double = SKYLINE_RATIO,
            perspective: Boolean = true,
        ): Double {
            val target = heightPx - bottomInsetPx
            // 方位の幅が狭いほど画像の下端は下がるので、下端が target を越えない最も狭い幅を二分探索で求める。
            fun fits(fov: Double): Boolean {
                val vertical = widthPx / fov * verticalScale
                val focal = PanoramaPerspective.focalLength(widthPx, fov)
                val rise = if (perspective) focal * kotlin.math.tan(Math.toRadians(bottomDeg)) * verticalScale else bottomDeg * vertical
                return horizonY(heightPx, vertical, skylineDeg, skylineRatio) - rise <= target
            }
            if (widthPx <= 0 || heightPx <= 0 || !fits(maxDeg)) return maxDeg
            if (fits(minDeg)) return minDeg
            var narrow = minDeg
            var wide = maxDeg
            repeat(30) {
                val mid = (narrow + wide) / 2
                if (fits(mid)) wide = mid else narrow = mid
            }
            return wide
        }

        /** 画面の幅 [widthPx] に方位 [fovDeg] 度を入れるときの 1° あたりの画素。 */
        fun pxPerDeg(widthPx: Double, fovDeg: Double): Double = widthPx / fovDeg.coerceIn(MIN_FOV_DEG, MAX_FOV_DEG)

        /**
         * 手動モードで、横に [dxPx] 画素スワイプしたあとの向き。画面の幅 [widthPx] が方位の幅 [fovDeg] に当たる。
         * 指を右へ動かすと景色も右へ動き、左(反時計回り)の方角を向く。
         */
        fun swipedHeading(headingDeg: Double, dxPx: Double, widthPx: Double, fovDeg: Double): Double {
            if (widthPx <= 0 || !dxPx.isFinite()) return Heading.normalize(headingDeg)
            return Heading.normalize(headingDeg - dxPx / pxPerDeg(widthPx, fovDeg))
        }

        /** ピンチの倍率 [zoom] を反映した方位の幅。指を広げる(zoom > 1)と狭くなる(拡大する)。 */
        fun zoomedFov(fovDeg: Double, zoom: Float): Double {
            if (zoom <= 0f || zoom.isNaN()) return fovDeg
            return (fovDeg / zoom).coerceIn(MIN_FOV_DEG, MAX_FOV_DEG)
        }
    }
}

/** 現在地から作った眺望の地点から離れたか。離れたら、その地点を「現在地」とは呼ばない。 */
object PanoramaOriginRule {
    /** これ以上離れたら、離れたとみなす(km)。 */
    const val LEAVE_KM = 0.03

    /** 離れたあと、これ以内に戻ったら、戻ったとみなす(km)。境目で位置の誤差により行き来しないよう、[LEAVE_KM] より近くする。 */
    const val RETURN_KM = 0.02

    /** 直前の判定 [wasLeft] と、今の現在地までの距離 [distanceKm] から決める。距離が分からないあいだは変えない。 */
    fun left(wasLeft: Boolean, distanceKm: Double?): Boolean = when {
        distanceKm == null -> wasLeft
        wasLeft -> distanceKm > RETURN_KM
        else -> distanceKm >= LEAVE_KM
    }
}

/**
 * 眺望の山名の札を、重ならないように選んで並べる。札は山頂の真上に置き、重なるときは 1 段ずつ上へずらす([levels] 段まで)。
 * 上の余白が足りないときは、山頂が画面に見えていれば、段にこだわらず空いている所まで上下にずらす(山頂より下になることもある)。
 * どこにも置けない札は出さない。
 */
object PanoramaLabels {
    /**
     * 札の大きさ。[x] は山頂の横の位置、[bottom] は 0 段目の札の下端、[width]・[height] は札の大きさ、[peakY] は山頂の縦の位置(画素)。
     */
    data class Candidate(val x: Double, val bottom: Double, val width: Double, val height: Double, val peakY: Double = bottom)

    /**
     * 出す札。[index] は候補の番号、[bottom] は札の下端(画素)。[pointer] は、札から山頂へ線を引いて山頂に点を描くか。
     * ほかの札が無くても山頂の上に札が収まらないほど拡大していて、札が山頂のすぐ下にあるときは、目の前のピークがその山だと
     * 分かるので描かない。ほかの札に押されて山頂から離れたときは描く。
     */
    data class Placed(val index: Int, val bottom: Double, val pointer: Boolean = true)

    /** 札を重ねない範囲(画素)。上に重ねて置くボタンなど。 */
    data class Area(val left: Double, val top: Double, val right: Double, val bottom: Double)

    /** 札で隠したくない山頂の位置(画素)。 */
    data class Summit(val x: Double, val y: Double)

    /**
     * 札 [box] が山頂 [summit] を隠すか。山頂のすぐ横やすぐ下(札の高さの [SUMMIT_CLEAR_RATIO] 倍まで)に札があるときも、
     * 山頂の周りの稜線が隠れるので、隠すとみなす。札が山頂より上にあれば、近くても隠さない。
     */
    internal fun covers(box: Area, summit: Summit): Boolean {
        val reach = (box.bottom - box.top) * SUMMIT_CLEAR_RATIO
        return summit.x > box.left - reach && summit.x < box.right + reach && summit.y > box.top - reach && summit.y < box.bottom
    }

    /** 札 [candidate] で隠したくない山頂。[summits] から、その札の山の山頂を除く。 */
    internal fun others(summits: List<Summit>, candidate: Candidate): List<Summit> =
        summits.filter { it.x != candidate.x || it.y != candidate.peakY }

    /** ([x], [y]) から [reach] 画素以内にある [boxes] のうち、最も近いものの番号。無ければ null。同じ近さなら先のものを選ぶ。 */
    fun nearest(boxes: List<Area>, x: Double, y: Double, reach: Double): Int? {
        // 隣り合う札では、まわりの受ける範囲が重なる。先に見つけた札ではなく、近い方を選ぶ。
        fun distance(box: Area) = hypot(maxOf(box.left - x, 0.0, x - box.right), maxOf(box.top - y, 0.0, y - box.bottom))
        return boxes.indices.minByOrNull { distance(boxes[it]) }?.takeIf { distance(boxes[it]) <= reach }
    }

    /** 計算の誤差で、ちょうど [place] の gap だけ離れた札を重なっているとみなさないための余裕(画素)。 */
    private const val SLACK = 1e-6

    /** ほかの山の山頂から札を離す距離の、札の高さに対する割合。山頂の点と、その周りの稜線の形が見えるようにする。 */
    private const val SUMMIT_CLEAR_RATIO = 0.25

    /** 山頂のすぐ下から、札とすきまの何段分までのずれなら、線が無くてもどの山の札か分かるとみなすか。 */
    private const val NEAR_STEPS = 1.5

    /**
     * [candidates](出す順)から、互いに [gap] 画素以上離れるように最大 [maxCount] 枚を選ぶ。画面の横幅 [widthPx] の外に
     * はみ出す札は出さない。縦は [minTop](上の方位の目盛りの下端)から [maxBottom](下のボタンの上端)までに収める。
     * [avoid] の範囲からも [gap] 画素以上離す。山頂が [visibleTop] より上にある山は、画面に見えていないので上下にずらさない。
     * [summits] の山頂は、ほかの山の札でなるべく隠さない。隠さずに置ける所が無ければ、隠れても札を出す。
     */
    fun place(
        candidates: List<Candidate>,
        widthPx: Double,
        maxCount: Int,
        levels: Int = 3,
        gap: Double = 4.0,
        minTop: Double = Double.NEGATIVE_INFINITY,
        maxBottom: Double = Double.POSITIVE_INFINITY,
        avoid: List<Area> = emptyList(),
        visibleTop: Double = Double.NEGATIVE_INFINITY,
        summits: List<Summit> = emptyList(),
    ): List<Placed> {
        val boxes = avoid.toMutableList()
        val out = ArrayList<Placed>()
        for ((index, c) in candidates.withIndex()) {
            if (out.size >= maxCount) break
            val left = c.x - c.width / 2
            val right = c.x + c.width / 2
            if (left < 0 || right > widthPx) continue
            // 横に重なる札とボタンだけを、縦の位置を決めるときに見る。
            val near = boxes.filter { it.left < right + gap && left - gap < it.right }
            val otherSummits = others(summits, c)
            val step = c.height + gap
            // 上端に付けたときと、山頂の下に(上に置くときと同じだけ離して)置いたときの、札の下端。
            val topmost = minTop + c.height
            val below = maxOf(minTop, c.peakY + (c.peakY - c.bottom)) + c.height
            val blockedByTop = c.bottom - (levels - 1) * step - c.height < minTop
            // 札の下端の位置を探す。[clear] なら、ほかの山の山頂を隠す所を除く。
            fun find(clear: Boolean): Double? {
                fun fits(bottom: Double): Boolean {
                    val top = bottom - c.height
                    if (top < minTop - SLACK || bottom > maxBottom + SLACK) return false
                    if (clear && otherSummits.any { covers(Area(left, top, right, bottom), it) }) return false
                    return near.none { it.top < bottom + gap - SLACK && top - gap + SLACK < it.bottom }
                }
                (0 until levels).map { c.bottom - it * step }.firstOrNull { fits(it) }?.let { return it }
                if (!blockedByTop || c.peakY < visibleTop || c.peakY > maxBottom) return null
                // 上端に付けても山頂にかかる(または山頂がそれより上にある)ときは、山頂の下に置く。
                val anchor = if (c.bottom >= topmost) c.bottom else if (topmost <= c.peakY) topmost else below
                // ほかの札のすぐ上・すぐ下も候補にし、山頂の上、山頂の下、山頂にかかる所の順に、本来の位置に最も近い所へ置く。
                fun rank(spot: Double) = if (spot <= c.peakY) 0 else if (spot - c.height >= c.peakY) 1 else 2
                return (listOf(anchor, below) + near.flatMap { listOf(it.top - gap, it.bottom + gap + c.height) })
                    .filter { abs(it - anchor) <= levels * step + SLACK && fits(it) }
                    .minWithOrNull(compareBy({ rank(it) }, { abs(it - anchor) }))
            }
            val bottom = (if (otherSummits.isEmpty()) null else find(clear = true)) ?: find(clear = false)
            if (bottom != null) {
                boxes += Area(left, bottom - c.height, right, bottom)
                out += Placed(index, bottom, pointer = topmost <= c.peakY + SLACK || abs(bottom - below) > NEAR_STEPS * step)
            }
        }
        return out
    }
}
