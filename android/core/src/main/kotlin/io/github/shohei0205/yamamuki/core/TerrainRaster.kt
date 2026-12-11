// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 地形データ(gsi-terrain)の標高から、方位盤の背景に貼る画像を作る(試作)。範囲と向きは地表データの画像
 * ([SurfaceRaster])と同じで、表示している場所を中心にした北が上の正方形。
 *
 * 標高を画素ごとに補間すると重いので、画像に格子の点を置いて、その点だけ標高を求める([samplePoints])。
 * 格子の細かさは、使える最も細かい段の制御点の間隔に合わせ、[SAMPLES]〜[MAX_SAMPLES] 点にする([plan])。画素の標高と陰影は、周りの 4 点から直線で求める。色は標高の段彩(低いほど緑、高いほど茶)で、
 * 北西から光を当てた陰影で明るさを変える。標高が 0 m 以下か、求められない場所(海・データの外)は透明にする。
 */
object TerrainRaster {
    /** 標高を求める格子の、一辺の点の数の最小。 */
    const val SAMPLES = 129

    /** 標高を求める格子の、一辺の点の数の最大。計算の時間は点の数(この 2 乗)に比例する。 */
    const val MAX_SAMPLES = 513

    /** 1 枚のタイルの幅を、制御点のおおよその間隔で割った値。ズームを選ぶときの目安。 */
    private const val POINTS_PER_TILE_SIDE = 64.0

    private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686

    /** 陰影の、光の向き(北から時計回り、度)と高さ(度)。 */
    private const val LIGHT_AZIMUTH = 315.0
    private const val LIGHT_ALTITUDE = 45.0

    /** 陰影を付けるときの高さの強調。格子の間隔が広く、そのままでは斜面がなだらかに見えるため。 */
    private const val EXAGGERATION = 2.0

    /** 陰影で明るさを変える強さと、明るさの範囲。 */
    private const val SHADE_STRENGTH = 0.6
    private const val MIN_BRIGHTNESS = 0.55
    private const val MAX_BRIGHTNESS = 1.2

    /** [frame] の格子の点の間隔(m)。 */
    fun metersPerSample(frame: SurfaceFrame, samples: Int = SAMPLES): Double = frame.radiusKm * 2000.0 / (samples - 1)

    /**
     * [frame] の画像を作るのに使うレベル。制御点の間隔が格子の間隔より細かい段のうち、最も粗い段を選ぶ(読むタイルを
     * 増やさずに、格子より粗くしない)。どの段も粗いときは最も細かい段。段が無ければ null。
     */
    fun chooseLevel(levels: List<TerrainLevel>, frame: SurfaceFrame, samples: Int = SAMPLES): TerrainLevel? {
        val target = metersPerSample(frame, samples)
        val coarseFirst = levels.sortedBy { it.z }
        return coarseFirst.firstOrNull { pointSpacing(it.z, frame.centerLat) <= target } ?: coarseFirst.lastOrNull()
    }

    /**
     * [frame] の画像を作る格子の一辺の点の数と、使うレベル。格子の間隔を、[levels] のうち最も細かい段の制御点の間隔
     * 以上でなるべく近くし([SAMPLES]〜[MAX_SAMPLES] 点)、その格子に合う段を [chooseLevel] で選ぶ。段が無ければ null。
     * 粗い段しか無いデータで点を増やしても細かくならないので、そのときは [SAMPLES] 点のまま。
     */
    fun plan(levels: List<TerrainLevel>, frame: SurfaceFrame): TerrainRasterPlan? {
        val finest = levels.maxByOrNull { it.z } ?: return null
        val intervals = floor(frame.radiusKm * 2000.0 / pointSpacing(finest.z, frame.centerLat))
        val samples = if (intervals.isFinite()) (intervals + 1).coerceIn(SAMPLES.toDouble(), MAX_SAMPLES.toDouble()).toInt() else SAMPLES
        val level = chooseLevel(levels, frame, samples) ?: return null
        return TerrainRasterPlan(level, samples)
    }

    /** ズーム [z] のタイルの、緯度 [lat] でのおおよその制御点の間隔(m)。 */
    internal fun pointSpacing(z: Int, lat: Double): Double =
        EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(lat)) / 2.0.pow(z) / POINTS_PER_TILE_SIDE

    /**
     * 標高を求める格子の点の緯度経度。北西の角から行ごとに並べ、点ごとに緯度・経度の順に入れる(長さは [samples] の 2 乗の 2 倍)。
     * 点の位置は、山と同じく中心からの距離と方位で決める。
     */
    fun samplePoints(frame: SurfaceFrame, samples: Int = SAMPLES): DoubleArray {
        require(samples >= 2) { "格子の点の数 $samples が 2 より少ない" }
        val out = DoubleArray(samples * samples * 2)
        val step = frame.radiusKm * 2.0 / (samples - 1)
        for (b in 0 until samples) {
            for (a in 0 until samples) {
                val east = a * step - frame.radiusKm
                val north = frame.radiusKm - b * step
                val (lat, lon) = GeoMath.destination(frame.centerLat, frame.centerLon, hypot(east, north), Math.toDegrees(atan2(east, north)))
                val n = (b * samples + a) * 2
                out[n] = lat
                out[n + 1] = lon
            }
        }
        return out
    }

    /**
     * 格子の点の標高 [elevations](m、[samplePoints] と同じ並び。求められない点は NaN)から、一辺 [size] の画像を作る。
     * 左上から行ごとに並べた 0xAARRGGBB の画素。[hillshade] が false なら陰影を付けず、段彩だけにする。
     */
    fun render(
        frame: SurfaceFrame,
        elevations: DoubleArray,
        palette: TerrainPalette,
        hillshade: Boolean,
        samples: Int = SAMPLES,
        size: Int = SurfaceRaster.SIZE,
    ): IntArray {
        require(size > 0) { "画像の一辺 $size が正の数ではありません" }
        require(elevations.size == samples * samples) { "標高の数 ${elevations.size} が ${samples * samples} ではありません" }
        val brightness = if (hillshade) brightness(elevations, samples, metersPerSample(frame, samples)) else null
        val out = IntArray(size * size)
        val scale = (samples - 1).toDouble() / size
        for (j in 0 until size) {
            val gy = ((j + 0.5) * scale).coerceAtMost(samples - 1.0)
            val b = floor(gy).toInt().coerceAtMost(samples - 2)
            val fy = gy - b
            for (i in 0 until size) {
                val gx = ((i + 0.5) * scale).coerceAtMost(samples - 1.0)
                val a = floor(gx).toInt().coerceAtMost(samples - 2)
                val fx = gx - a
                val n = b * samples + a
                // 求められない点は除いて、残りの点の重みで補間する。
                var weightSum = 0.0
                var elevation = 0.0
                var light = 0.0
                for (corner in 0 until 4) {
                    val k = n + (corner and 1) + (corner shr 1) * samples
                    val w = (if (corner and 1 == 0) 1 - fx else fx) * (if (corner shr 1 == 0) 1 - fy else fy)
                    val e = elevations[k]
                    if (e.isNaN() || w <= 0.0) continue
                    weightSum += w
                    elevation += e * w
                    light += (brightness?.get(k) ?: 1.0) * w
                }
                if (weightSum < 0.5) continue
                elevation /= weightSum
                if (elevation <= 0.0) continue
                out[j * size + i] = palette.paint(elevation, light / weightSum)
            }
        }
        return out
    }

    /**
     * 格子の点ごとの、陰影による明るさの倍率(平らな場所は 1)。斜面の向きは隣の点との差から求め、隣が無い・
     * 求められない側は片側の差にする。
     */
    private fun brightness(elevations: DoubleArray, samples: Int, spacing: Double): DoubleArray {
        val azimuth = Math.toRadians(LIGHT_AZIMUTH)
        val altitude = Math.toRadians(LIGHT_ALTITUDE)
        val lightEast = cos(altitude) * sin(azimuth)
        val lightNorth = cos(altitude) * cos(azimuth)
        val lightUp = sin(altitude)
        fun at(a: Int, b: Int): Double =
            if (a < 0 || b < 0 || a >= samples || b >= samples) Double.NaN else elevations[b * samples + a]
        fun slope(center: Double, before: Double, after: Double): Double = when {
            !before.isNaN() && !after.isNaN() -> (after - before) / (2 * spacing)
            !after.isNaN() -> (after - center) / spacing
            !before.isNaN() -> (center - before) / spacing
            else -> 0.0
        }
        return DoubleArray(samples * samples) { n ->
            val a = n % samples
            val b = n / samples
            val e = elevations[n]
            if (e.isNaN()) return@DoubleArray 1.0
            val east = slope(e, at(a - 1, b), at(a + 1, b)) * EXAGGERATION
            // 行は南へ進むので、北向きの傾きは前の行との差。
            val north = slope(e, at(a, b + 1), at(a, b - 1)) * EXAGGERATION
            val shade = ((-east * lightEast - north * lightNorth + lightUp) / sqrt(east * east + north * north + 1)).coerceAtLeast(0.0)
            (1 + SHADE_STRENGTH * (shade - lightUp) / lightUp).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        }
    }
}

/**
 * 地形の段彩の色。[stops] は標高(m)の低い順に並べた、標高と色(0xRRGGBB)の組。間の標高は色を直線で混ぜる。
 */
class TerrainPalette(private val stops: List<Pair<Double, Int>>) {
    init {
        require(stops.isNotEmpty()) { "段彩の色がありません" }
        require(stops.zipWithNext().all { (a, b) -> a.first < b.first }) { "段彩の標高が低い順ではありません" }
    }

    /** 標高 [elevation] の色に、明るさ [brightness] を掛けた不透明な画素(0xAARRGGBB)。 */
    fun paint(elevation: Double, brightness: Double): Int {
        val upper = stops.indexOfFirst { it.first >= elevation }
        val rgb = when (upper) {
            -1 -> stops.last().second
            0 -> stops.first().second
            else -> {
                val (e0, c0) = stops[upper - 1]
                val (e1, c1) = stops[upper]
                mix(c0, c1, (elevation - e0) / (e1 - e0))
            }
        }
        fun channel(shift: Int) = ((rgb shr shift and 0xFF) * brightness).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun mix(c0: Int, c1: Int, t: Double): Int {
        fun channel(shift: Int) = ((c0 shr shift and 0xFF) * (1 - t) + (c1 shr shift and 0xFF) * t).roundToInt()
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    companion object {
        /** 方位盤用の淡い段彩。低地は淡い緑、山地は淡い茶、3,000 m を超えると白に近づける。 */
        val DIAL = TerrainPalette(
            listOf(
                0.0 to 0xDCE9C9.toInt(),
                200.0 to 0xE5ECC4.toInt(),
                500.0 to 0xEEE8BE.toInt(),
                1000.0 to 0xEDD9AE.toInt(),
                1500.0 to 0xE2C3A0.toInt(),
                2000.0 to 0xD4B39A.toInt(),
                2500.0 to 0xCDB4A8.toInt(),
                3000.0 to 0xDDD6D2.toInt(),
                3800.0 to 0xF4F2F0.toInt(),
            ),
        )
    }
}

/** 地形の画像の作り方([TerrainRaster.plan])。[samples] は格子の一辺の点の数、[level] は標高を求めるレベル。 */
data class TerrainRasterPlan(val level: TerrainLevel, val samples: Int)
