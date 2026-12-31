// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.*

data class MapCenter(val latitude: Double, val longitude: Double)

object PanGeometry {
    /** 眺望の視点を山と同じ平面に投影する。地図の描画原点からの距離で、下が正。 */
    fun fanOffset(observer: MapCenter, viewport: MapCenter, origin: MapCenter, heading: Double, scale: Double): PlanOffset {
        val here = observerOffset(observer, viewport, heading)
        val fromOrigin = observerOffset(observer, origin, heading)
        return PlanOffset((here.x - fromOrigin.x) * scale, (fromOrigin.y - here.y) * scale)
    }

    /** 地形に隠れていない山のうち、山頂が最後の画面に入る最遠の山までの距離。 */
    fun farthestPeakKm(screen: PanoramaScreen, height: Double, visible: List<PanoramaPeak>): Double? {
        var farthest = 0.0
        for (p in visible) {
            val distance = p.peak.distanceKm
            if (distance > farthest && distance.isFinite() && screen.x(p.peak.bearingDeg) in 0.0..screen.widthPx &&
                screen.y(p.angleDeg) in 0.0..height) farthest = distance
        }
        return farthest.takeIf { it > 0.0 }
    }

    /** 眺望の距離を、地図の縮尺に合わせて扇形の半径に換算する。 */
    fun fanRadius(distanceKm: Double, pxPerKm: Double): Double = distanceKm * pxPerKm

    /** 地図上で眺望の左端を描く角度。画面の右が 0°、時計回りが正。 */
    fun fanStartDeg(aim: PanoramaAim, mapHeading: Double = 0.0): Double =
        aim.headingDeg - mapHeading - 90.0 - aim.fovDeg / 2

    // 地図の操作にかかわらず、2D に戻った時点から数える。
    const val FAN_HOLD_MS = 1000
    const val FAN_FADE_MS = 2000

    /** 眺望の視点から画面上の正面方向へ引いた線が地図の端に届くまでの移動量。下が正。 */
    fun bearingTip(heading: Double, halfWidth: Double, halfHeight: Double,
        fromCenter: PlanOffset = PlanOffset(0.0, 0.0)): PlanOffset {
        val angle = Math.toRadians(heading)
        val x = sin(angle)
        val y = -cos(angle)
        val width = halfWidth - sign(x) * fromCenter.x
        val height = halfHeight - sign(y) * fromCenter.y
        val scale = max(abs(x) / width.coerceAtLeast(1.0), abs(y) / height.coerceAtLeast(1.0))
        return PlanOffset(x / scale, y / scale)
    }

    /** 北が上とみなす角度の幅。 */
    const val NORTH_UP_TOLERANCE_DEG = 0.5

    /**
     * 手動位置モードでコンパスをタップしたとき、地図を端末の向きに合わせるか。
     * 北が上のときは端末の向きに合わせ、それ以外のときは北を上にする。合わせたあとは端末の向きに付いていかない。
     */
    fun compassTapFacesDevice(headingDeg: Double): Boolean =
        abs(Heading.delta(headingDeg, 0.0)) < NORTH_UP_TOLERANCE_DEG

    /** 方角が変わっても双眼鏡を画面上の直線に沿って描画原点へ戻す。offsetはkm、yは上向き。 */
    fun returnViewport(observer: MapCenter, initialOffset: PlanOffset, heading: Double, fraction: Double): MapCenter {
        val remaining = 1.0 - fraction.coerceIn(0.0, 1.0)
        return drag(observer, initialOffset.x * remaining, -initialOffset.y * remaining, 1.0, heading)
    }

    /**
     * 双眼鏡を画面の中央に置く表示範囲の原点。検索した山頂を中央に出すときに使う。高さはdp。
     * 画面の大きさが分からないときは [observer] をそのまま返す(双眼鏡は下端の原点に出る)。
     */
    fun centeredViewport(observer: MapCenter, heading: Double, rangeKm: Double, canvasHeight: Double,
        originBottom: Double = DialGeometry.ORIGIN_BOTTOM_DP): MapCenter {
        val inset = DialGeometry.chartInsetFor(originBottom)
        if (!canvasHeight.isFinite() || canvasHeight <= inset || !rangeKm.isFinite() || rangeKm <= 0) return observer
        val scale = (canvasHeight - inset) / rangeKm
        return drag(observer, 0.0, -(canvasHeight / 2 - originBottom), scale, heading)
    }

    /** 描画される双眼鏡の中心が画面内にあるか。寸法はdp。 */
    fun isObserverVisible(observer: MapCenter, viewport: MapCenter, heading: Double,
        rangeKm: Double, canvasWidth: Double, canvasHeight: Double, originBottom: Double = DialGeometry.ORIGIN_BOTTOM_DP): Boolean {
        val inset = DialGeometry.chartInsetFor(originBottom)
        if (canvasWidth <= 0 || canvasHeight <= inset || rangeKm <= 0) return false
        val scale = (canvasHeight - inset) / rangeKm
        val offset = observerOffset(observer, viewport, heading)
        val x = canvasWidth / 2 + offset.x * scale
        val y = canvasHeight - originBottom - offset.y * scale
        return x in 0.0..canvasWidth && y in DialGeometry.CHART_TOP_DP..canvasHeight
    }

    /** 双眼鏡または画面中央を固定して方角を変える。 */
    fun rotateViewport(observer: MapCenter, viewport: MapCenter, heading: Double, nextHeading: Double,
        rangeKm: Double, canvasHeight: Double, aroundCenter: Boolean,
        originBottom: Double = DialGeometry.ORIGIN_BOTTOM_DP): MapCenter {
        val inset = DialGeometry.chartInsetFor(originBottom)
        if (!canvasHeight.isFinite() || canvasHeight <= inset || !rangeKm.isFinite() || rangeKm <= 0 || heading == nextHeading || (!aroundCenter && observer == viewport)) return viewport
        val scale = (canvasHeight - inset) / rangeKm
        val offset = observerOffset(observer, viewport, heading)
        val pivot = if (aroundCenter) PlanOffset(0.0, originBottom - canvasHeight / 2)
            else PlanOffset(offset.x * scale, -offset.y * scale)
        return transformViewport(observer, viewport, pivot, pivot, scale, scale, heading, nextHeading)
    }

    /** Preserve the point under the fingers in the observer's terrain projection.
     * Midpoints are pixels relative to the canvas origin, with y pointing down.
     */
    fun transformViewport(observer: MapCenter, viewport: MapCenter,
        previousMidpoint: PlanOffset, midpoint: PlanOffset,
        oldScale: Double, newScale: Double, oldHeading: Double, newHeading: Double): MapCenter {
        if (oldScale <= 0 || newScale <= 0 ||
            !listOf(oldScale, newScale, oldHeading, newHeading, previousMidpoint.x,
                previousMidpoint.y, midpoint.x, midpoint.y).all { it.isFinite() }) return viewport
        fun world(p: PlanOffset, scale: Double, heading: Double): PlanOffset {
            val a = Math.toRadians(heading)
            return PlanOffset((p.x * cos(a) - p.y * sin(a)) / scale,
                (-p.x * sin(a) - p.y * cos(a)) / scale)
        }
        val center = DialGeometry.project(
            GeoMath.distanceKm(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude),
            GeoMath.bearingDeg(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude), 0.0)
        val before = world(previousMidpoint, oldScale, oldHeading)
        val after = world(midpoint, newScale, newHeading)
        return drag(observer, -(center.x + before.x - after.x), center.y + before.y - after.y, 1.0, 0.0)
    }

    /**
     * 一本指のドラッグ。山と同じく現在地([observer])を中心にした平面の上で動かし、遠くへ動かしても地図が指の動く向きに付いていくようにする。
     * 移動量は px で、y は下向き。
     */
    fun pan(observer: MapCenter, viewport: MapCenter, dxPx: Double, dyPx: Double, pxPerKm: Double, headingDeg: Double): MapCenter {
        if (dxPx == 0.0 && dyPx == 0.0) return viewport
        return transformViewport(observer, viewport, PlanOffset(0.0, 0.0), PlanOffset(dxPx, dyPx), pxPerKm, pxPerKm, headingDeg, headingDeg)
    }

    /**
     * [imageCenter] を中心にした北が上の画像を、画面の基準の位置([viewport])に合わせて貼るときの、地図の上の方位。
     * 経度が違うと真北の向きもずれるので、[headingDeg] のまま貼ると、画像を作り直して中心が変わった瞬間に地図が回って見える。
     * 山は現在地([observer])を中心に置くので、画面の基準の位置での画像の向きを、いつもその平面に合わせる。
     */
    fun imageHeading(observer: MapCenter, viewport: MapCenter, imageCenter: MapCenter, headingDeg: Double): Double =
        Heading.normalize(headingDeg +
            GeoMath.convergenceDeg(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude) -
            GeoMath.convergenceDeg(imageCenter.latitude, imageCenter.longitude, viewport.latitude, viewport.longitude))

    /** Offset of the fixed observer from the viewport origin, in screen-oriented km (y up). */
    fun observerOffset(observer: MapCenter, viewport: MapCenter, headingDeg: Double): PlanOffset {
        val p = DialGeometry.project(
            GeoMath.distanceKm(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude),
            GeoMath.bearingDeg(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude), headingDeg)
        return PlanOffset(-p.x, -p.y)
    }

    /** Drag the map with the fingers; the viewing origin moves in the opposite direction. */
    fun drag(center: MapCenter, dxPx: Double, dyPx: Double, pxPerKm: Double, headingDeg: Double): MapCenter {
        if (!pxPerKm.isFinite() || pxPerKm <= 0 || !dxPx.isFinite() || !dyPx.isFinite()) return center
        val x = -dxPx / pxPerKm
        val y = dyPx / pxPerKm
        val distance = hypot(x, y)
        if (distance == 0.0) return center
        val bearing = Math.toRadians(headingDeg) + atan2(x, y)
        val angular = distance / GeoMath.EARTH_RADIUS_KM
        val lat = Math.toRadians(center.latitude)
        val lon = Math.toRadians(center.longitude)
        val nextLat = asin((sin(lat) * cos(angular) + cos(lat) * sin(angular) * cos(bearing)).coerceIn(-1.0, 1.0))
        val nextLon = lon + atan2(sin(bearing) * sin(angular) * cos(lat), cos(angular) - sin(lat) * sin(nextLat))
        // Terrain uses Web Mercator, so stop at its practical latitude limits.
        return MapCenter(Math.toDegrees(nextLat).coerceIn(-85.0, 85.0), (Math.toDegrees(nextLon) + 540) % 360 - 180)
    }
}

/**
 * 地図の向きを [start] から、動いていく行き先(端末の向きなど)へ回す。
 * 回す量はタップした時点の最短の回転から始め、その後は行き先が動いた分だけ足していく。
 * 行き先が真後ろ(180° 先)をまたいでも、途中で逆回りして地図が半回転して見えることはない。
 * 最初の行き先が読めない(NaN など)ときは回さずに始め、読めた行き先へあとから回す。
 */
class HeadingTurn(private val start: Double, target: Double) {
    private var target = Heading.normalize(if (target.isFinite()) target else start)
    private var sweep = Heading.delta(start, this.target)

    /** 行き先を [target] に更新し、進み具合 [progress](0〜1)での向きを返す。終わり(1)では行き先そのものを返す。 */
    fun headingAt(target: Double, progress: Double): Double {
        if (target.isFinite()) {
            sweep += Heading.delta(this.target, target)
            this.target = Heading.normalize(target)
        }
        val t = progress.coerceIn(0.0, 1.0)
        return if (t == 1.0) this.target else Heading.normalize(start + sweep * t * t * (3 - 2 * t))
    }
}
