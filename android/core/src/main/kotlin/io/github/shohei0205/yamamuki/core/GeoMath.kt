// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

object GeoMath {
    const val EARTH_RADIUS_KM = 6371.0088

    /** 2点間の大円距離(km)。 */
    fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_KM * asin(min(1.0, sqrt(a)))
    }

    /** 地点1から地点2への初期方位角(真北 0°、時計回り、0〜360°)。 */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /**
     * 地点1から地点2へ大円に沿って進む間に、方位角が増える量(°)。経度が違うと真北の向きがずれるために生じ、
     * 北半球では東へ進むと正になる。同じ地点なら 0。
     */
    fun convergenceDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        Math.toDegrees(2 * atan(tan(Math.toRadians(lon2 - lon1) / 2) *
            sin(Math.toRadians(lat1 + lat2) / 2) / cos(Math.toRadians(lat2 - lat1) / 2)))

    /**
     * 地点から方位角 [bearingDeg](真北 0°、時計回り)へ大円に沿って [distanceKm] 進んだ地点の緯度と経度。
     * [distanceKm] と [bearingDeg] の逆の計算で、経度は -180〜180° に収める。
     */
    fun destination(lat: Double, lon: Double, distanceKm: Double, bearingDeg: Double): Pair<Double, Double> {
        val phi1 = Math.toRadians(lat)
        val delta = distanceKm / EARTH_RADIUS_KM
        val theta = Math.toRadians(bearingDeg)
        val sinPhi2 = (sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta)).coerceIn(-1.0, 1.0)
        val phi2 = asin(sinPhi2)
        val lambda = Math.toRadians(lon) + atan2(sin(theta) * sin(delta) * cos(phi1), cos(delta) - sin(phi1) * sinPhi2)
        return Math.toDegrees(phi2) to (Math.toDegrees(lambda) + 540.0) % 360.0 - 180.0
    }

    /** 大気の屈折の標準的な係数。光が地面に沿って少し曲がり、遠くの山が実際より少し高く見える。 */
    const val REFRACTION_COEFFICIENT = 0.13

    /**
     * 標高 [observerAltitudeM] の地点から、[distanceKm] 先の標高 [targetElevationM] の地点を見上げる角度(仰角、°)。
     * 地球の丸みで遠くほど低く沈んで見える分と、大気の屈折で浮き上がる分を考える。下に見えるときは負。
     */
    fun elevationAngleDeg(observerAltitudeM: Double, targetElevationM: Double, distanceKm: Double): Double {
        val distanceM = distanceKm * 1000.0
        return Math.toDegrees(atan2(targetElevationM - observerAltitudeM - dropM(distanceM), distanceM))
    }

    /** 地点 ([fromLat], [fromLon]) から見た、東・北への距離(m)。[TerrainPanorama.ringPoints] の逆の計算。 */
    fun localM(lat: Double, lon: Double, fromLat: Double, fromLon: Double): Pair<Double, Double> {
        val d = distanceKm(fromLat, fromLon, lat, lon) * 1000
        val b = Math.toRadians(bearingDeg(fromLat, fromLon, lat, lon))
        return d * sin(b) to d * cos(b)
    }

    /** 地球の丸みと光の屈折による見かけの標高の下がり幅(m)。 */
    internal fun dropM(distanceM: Double): Double =
        distanceM * distanceM / (2 * EARTH_RADIUS_KM * 1000.0) * (1 - REFRACTION_COEFFICIENT)
}

/** 緯度経度の矩形。日付変更線をまたぐ範囲は扱わない。 */
data class BoundingBox(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
) {
    fun contains(lat: Double, lon: Double): Boolean =
        lat in south..north && lon in west..east

    companion object {
        /** 中心から半径 radiusKm の円を含む矩形。 */
        fun around(lat: Double, lon: Double, radiusKm: Double): BoundingBox {
            val dLat = Math.toDegrees(radiusKm / GeoMath.EARTH_RADIUS_KM)
            val cosLat = max(cos(Math.toRadians(lat)), 0.01)
            val dLon = min(Math.toDegrees(radiusKm / (GeoMath.EARTH_RADIUS_KM * cosLat)), 180.0)
            return BoundingBox(
                south = max(lat - dLat, -90.0),
                west = max(lon - dLon, -180.0),
                north = min(lat + dLat, 90.0),
                east = min(lon + dLon, 180.0),
            )
        }
    }
}
