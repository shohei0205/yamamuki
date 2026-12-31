// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

public struct MapCenter: Equatable, Sendable {
    public let latitude: Double
    public let longitude: Double
    public init(_ latitude: Double, _ longitude: Double) {
        self.latitude = latitude
        self.longitude = longitude
    }
}

public enum PanGeometry {
    /// 眺望の視点を山と同じ平面に投影する。地図の描画原点からの距離で、下が正。
    public static func fanOffset(_ observer: MapCenter, viewport: MapCenter, origin: MapCenter,
                                 heading: Double, scale: Double) -> PlanOffset {
        let here = observerOffset(observer, viewport: viewport, heading: heading)
        let fromOrigin = observerOffset(observer, viewport: origin, heading: heading)
        return PlanOffset(x: (here.x - fromOrigin.x) * scale, y: (fromOrigin.y - here.y) * scale)
    }

    /// 地形に隠れていない山のうち、山頂が最後の画面に入る最遠の山までの距離。
    public static func farthestPeakKm(screen: PanoramaScreen, height: Double, visible: [PanoramaPeak]) -> Double? {
        var farthest = 0.0
        for p in visible {
            let distance = p.peak.distanceKm
            if distance > farthest, distance.isFinite, (0...screen.widthPx).contains(screen.x(p.peak.bearingDeg)),
               (0...height).contains(screen.y(p.angleDeg)) {
                farthest = distance
            }
        }
        return farthest > 0 ? farthest : nil
    }

    /// 眺望の距離を、地図の縮尺に合わせて扇形の半径に換算する。
    public static func fanRadius(distanceKm: Double, pxPerKm: Double) -> Double {
        distanceKm * pxPerKm
    }

    /// 地図上で眺望の左端を描く角度。画面の右が 0°、時計回りが正。
    public static func fanStartDeg(_ aim: PanoramaAim, mapHeading: Double = 0) -> Double {
        aim.headingDeg - mapHeading - 90 - aim.fovDeg / 2
    }

    // 地図の操作にかかわらず、2D に戻った時点から数える。
    public static let fanHoldMs = 1000
    public static let fanFadeMs = 2000

    /// 眺望の視点から画面上の正面方向へ引いた線が地図の端に届くまでの移動量。下が正。
    public static func bearingTip(_ heading: Double, halfWidth: Double, halfHeight: Double,
                                  fromCenter: PlanOffset = PlanOffset(x: 0, y: 0)) -> PlanOffset {
        let angle = heading * .pi / 180
        let x = sin(angle)
        let y = -cos(angle)
        let width = halfWidth - (x < 0 ? -fromCenter.x : fromCenter.x)
        let height = halfHeight - (y < 0 ? -fromCenter.y : fromCenter.y)
        let scale = max(abs(x) / max(1, width), abs(y) / max(1, height))
        return PlanOffset(x: x / scale, y: y / scale)
    }

    /// 北が上とみなす角度の幅。
    public static let northUpToleranceDeg = 0.5

    /// 手動位置モードでコンパスをタップしたとき、地図を端末の向きに合わせるか。
    /// 北が上のときは端末の向きに合わせ、それ以外のときは北を上にする。合わせたあとは端末の向きに付いていかない。
    public static func compassTapFacesDevice(heading: Double) -> Bool {
        abs(Heading.delta(heading, 0)) < northUpToleranceDeg
    }

    /// 方角が変わっても双眼鏡を画面上の直線に沿って描画原点へ戻す。offsetはkm、yは上向き。
    public static func returnViewport(_ observer: MapCenter, initialOffset: PlanOffset, heading: Double, fraction: Double) -> MapCenter {
        let remaining = 1 - min(1, max(0, fraction))
        return drag(observer, dx: initialOffset.x * remaining, dy: -initialOffset.y * remaining, scale: 1, heading: heading)
    }

    /// 双眼鏡を画面の中央に置く表示範囲の原点。検索した山頂を中央に出すときに使う。高さはpt。
    /// 画面の大きさが分からないときは observer をそのまま返す(双眼鏡は下端の原点に出る)。
    public static func centeredViewport(_ observer: MapCenter, heading: Double, rangeKm: Double, canvasHeight: Double,
        originBottom: Double = DialGeometry.originBottom) -> MapCenter {
        let inset = DialGeometry.chartInsetFor(originBottom: originBottom)
        guard canvasHeight.isFinite, canvasHeight > inset, rangeKm.isFinite, rangeKm > 0 else { return observer }
        let scale = (canvasHeight - inset) / rangeKm
        return drag(observer, dx: 0, dy: -(canvasHeight / 2 - originBottom), scale: scale, heading: heading)
    }

    /// 描画される双眼鏡の中心が画面内にあるか。寸法はpt。
    public static func isObserverVisible(_ observer: MapCenter, viewport: MapCenter, heading: Double,
        rangeKm: Double, canvasWidth: Double, canvasHeight: Double, originBottom: Double = DialGeometry.originBottom) -> Bool {
        let inset = DialGeometry.chartInsetFor(originBottom: originBottom)
        guard canvasWidth > 0, canvasHeight > inset, rangeKm > 0 else { return false }
        let scale = (canvasHeight - inset) / rangeKm
        let offset = observerOffset(observer, viewport: viewport, heading: heading)
        let x = canvasWidth / 2 + offset.x * scale
        let y = canvasHeight - originBottom - offset.y * scale
        return x >= 0 && x <= canvasWidth && y >= DialGeometry.chartTop && y <= canvasHeight
    }

    /// 双眼鏡または画面中央を固定して方角を変える。
    public static func rotateViewport(_ observer: MapCenter, viewport: MapCenter, heading: Double, nextHeading: Double,
        rangeKm: Double, canvasHeight: Double, aroundCenter: Bool,
        originBottom: Double = DialGeometry.originBottom) -> MapCenter {
        let inset = DialGeometry.chartInsetFor(originBottom: originBottom)
        guard canvasHeight.isFinite, canvasHeight > inset, rangeKm.isFinite, rangeKm > 0,
              heading != nextHeading, aroundCenter || observer != viewport else { return viewport }
        let scale = (canvasHeight - inset) / rangeKm
        let offset = observerOffset(observer, viewport: viewport, heading: heading)
        let pivot = aroundCenter ? PlanOffset(x: 0, y: originBottom - canvasHeight / 2)
            : PlanOffset(x: offset.x * scale, y: -offset.y * scale)
        return transformViewport(observer, viewport: viewport, previous: pivot, midpoint: pivot,
            oldScale: scale, newScale: scale, oldHeading: heading, newHeading: nextHeading)
    }

    public static func drag(_ center: MapCenter, dx: Double, dy: Double, scale: Double, heading: Double) -> MapCenter {
        guard scale.isFinite, scale > 0, dx.isFinite, dy.isFinite, heading.isFinite else { return center }
        let x = -dx / scale, y = dy / scale
        let distance = hypot(x, y)
        guard distance > 0 else { return center }
        let bearing = radians(heading) + atan2(x, y)
        let angular = distance / GeoMath.earthRadiusKm
        let lat = radians(center.latitude), lon = radians(center.longitude)
        let nextLat = asin(min(1, max(-1, sin(lat) * cos(angular) + cos(lat) * sin(angular) * cos(bearing))))
        let nextLon = lon + atan2(sin(bearing) * sin(angular) * cos(lat), cos(angular) - sin(lat) * sin(nextLat))
        return MapCenter(min(85, max(-85, degrees(nextLat))), Heading.normalize(degrees(nextLon) + 180) - 180)
    }

    public static func observerOffset(_ observer: MapCenter, viewport: MapCenter, heading: Double) -> PlanOffset {
        let p = DialGeometry.project(
            distanceKm: GeoMath.distanceKm(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude),
            bearingDeg: GeoMath.bearingDeg(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude),
            headingDeg: heading)
        return PlanOffset(x: -p.x, y: -p.y)
    }

    /// 一本指のドラッグ。山と同じく現在地(observer)を中心にした平面の上で動かし、遠くへ動かしても地図が指の動く向きに付いていくようにする。
    /// 移動量は pt で、y は下向き。
    public static func pan(_ observer: MapCenter, viewport: MapCenter, dx: Double, dy: Double, scale: Double, heading: Double) -> MapCenter {
        if dx == 0 && dy == 0 { return viewport }
        return transformViewport(observer, viewport: viewport, previous: PlanOffset(x: 0, y: 0), midpoint: PlanOffset(x: dx, y: dy),
            oldScale: scale, newScale: scale, oldHeading: heading, newHeading: heading)
    }

    /// imageCenter を中心にした北が上の画像を、画面の基準の位置(viewport)に合わせて貼るときの、地図の上の方位。
    /// 経度が違うと真北の向きもずれるので、heading のまま貼ると、画像を作り直して中心が変わった瞬間に地図が回って見える。
    /// 山は現在地(observer)を中心に置くので、画面の基準の位置での画像の向きを、いつもその平面に合わせる。
    public static func imageHeading(_ observer: MapCenter, viewport: MapCenter, imageCenter: MapCenter, heading: Double) -> Double {
        Heading.normalize(heading
            + GeoMath.convergenceDeg(observer.latitude, observer.longitude, viewport.latitude, viewport.longitude)
            - GeoMath.convergenceDeg(imageCenter.latitude, imageCenter.longitude, viewport.latitude, viewport.longitude))
    }

    /// 中間点は描画原点からのpt。yは下向き。指の下の地点を回転・拡縮後も維持する。
    public static func transformViewport(_ observer: MapCenter, viewport: MapCenter,
        previous: PlanOffset, midpoint: PlanOffset, oldScale: Double, newScale: Double,
        oldHeading: Double, newHeading: Double) -> MapCenter {
        guard oldScale > 0, newScale > 0,
              [oldScale, newScale, oldHeading, newHeading, previous.x, previous.y, midpoint.x, midpoint.y].allSatisfy({ $0.isFinite })
        else { return viewport }
        func world(_ p: PlanOffset, _ scale: Double, _ heading: Double) -> PlanOffset {
            let a = radians(heading)
            return PlanOffset(x: (p.x * cos(a) - p.y * sin(a)) / scale,
                y: (-p.x * sin(a) - p.y * cos(a)) / scale)
        }
        let offset = observerOffset(observer, viewport: viewport, heading: 0)
        let before = world(previous, oldScale, oldHeading)
        let after = world(midpoint, newScale, newHeading)
        return drag(observer, dx: offset.x - before.x + after.x,
            dy: -offset.y + before.y - after.y, scale: 1, heading: 0)
    }
}

/// 地図の向きを start から、動いていく行き先(端末の向きなど)へ回す。
/// 回す量はタップした時点の最短の回転から始め、その後は行き先が動いた分だけ足していく。
/// 行き先が真後ろ(180° 先)をまたいでも、途中で逆回りして地図が半回転して見えることはない。
/// 最初の行き先が読めない(NaN など)ときは回さずに始め、読めた行き先へあとから回す。
public struct HeadingTurn {
    private let start: Double
    private var target: Double
    private var sweep: Double

    public init(start: Double, target: Double) {
        self.start = start
        self.target = Heading.normalize(target.isFinite ? target : start)
        sweep = Heading.delta(start, self.target)
    }

    /// 行き先を target に更新し、進み具合 progress(0〜1)での向きを返す。終わり(1)では行き先そのものを返す。
    public mutating func heading(target newTarget: Double, progress: Double) -> Double {
        if newTarget.isFinite {
            sweep += Heading.delta(target, newTarget)
            target = Heading.normalize(newTarget)
        }
        let t = min(1, max(0, progress))
        return t == 1 ? target : Heading.normalize(start + sweep * t * t * (3 - 2 * t))
    }
}
