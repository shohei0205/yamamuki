// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望で見ている所。`headingDeg` は画面の中央の方位、`fovDeg` は画面の幅に入る方位の幅、
/// `tiltDeg` はふだんの高さから景色を上下にずらした角度(°)。見上げる向き(景色が下がる向き)が正。
public struct PanoramaAim: Equatable, Sendable {
    public var headingDeg: Double
    public var fovDeg: Double
    public var tiltDeg: Double

    public init(headingDeg: Double, fovDeg: Double, tiltDeg: Double = 0) {
        self.headingDeg = headingDeg
        self.fovDeg = fovDeg
        self.tiltDeg = tiltDeg
    }
}

/// 眺望を出す画面の大きさと、眺望の上下の範囲。スワイプとピンチで見る所(`PanoramaAim`)を決める。
/// `bottomInsetPx` は、ふだん画像の下端を置く、画面の下端からの高さ。`skylineDeg` は稜線の目安、`highestDeg` は最も高い稜線、
/// `bottomDeg` は画像の下端の角度(°)。眺望が無ければ NaN にする(上下には動かさない)。
/// `initialFovDeg` は、ピンチするまでの方位の幅(`PanoramaScreen.initialFov`)。これより狭いときを拡大中とする。
/// Android の PanoramaFrame と同じ。
public struct PanoramaFrame: Equatable, Sendable {
    /// 上下にずらせる範囲を、いっぱいまで広げる倍率。
    public static let fullRangeZoom = 1.5

    public let widthPx: Double
    public let heightPx: Double
    public let bottomInsetPx: Double
    public let skylineDeg: Double
    public let highestDeg: Double
    public let bottomDeg: Double
    public let initialFovDeg: Double
    public let skylineRatio: Double
    public let verticalScale: Double
    public let perspective: Bool

    public init(
        widthPx: Double, heightPx: Double, bottomInsetPx: Double, skylineDeg: Double, highestDeg: Double, bottomDeg: Double,
        initialFovDeg: Double, skylineRatio: Double = PanoramaScreen.skylineRatio, verticalScale: Double = 1, perspective: Bool = true
    ) {
        self.widthPx = widthPx
        self.heightPx = heightPx
        self.bottomInsetPx = bottomInsetPx
        self.skylineDeg = skylineDeg
        self.highestDeg = highestDeg
        self.bottomDeg = bottomDeg
        self.initialFovDeg = initialFovDeg
        self.skylineRatio = skylineRatio
        self.verticalScale = verticalScale
        self.perspective = perspective
    }

    /// ピンチするまでと比べた倍率。1 より大きければ拡大中。
    public func zoom(fovDeg: Double) -> Double { initialFovDeg / fovDeg }

    private func verticalPxPerDeg(_ fovDeg: Double) -> Double { PanoramaScreen.pxPerDeg(widthPx: widthPx, fovDeg: fovDeg) * verticalScale }

    private func baseHorizonY(_ fovDeg: Double) -> Double {
        PanoramaScreen.horizonY(heightPx: heightPx, verticalPxPerDeg: verticalPxPerDeg(fovDeg), skylineDeg: skylineDeg, skylineRatio: skylineRatio)
    }

    /// 上下移動の基準は、画像の下端と最も高い稜線がそれぞれふだんの高さに来る位置。
    /// 透視投影では左右の端ほど山が大きく映るため、上下ともにさらに画面の高さの 20 % まで動かせる。
    /// この 20 % は縮小しても残し、地形に応じた分だけを 1 倍から `fullRangeZoom` 倍まで徐々に広げる。
    public func tiltRange(fovDeg: Double) -> ClosedRange<Double> {
        let zoom = zoom(fovDeg: fovDeg)
        if widthPx <= 0 || heightPx <= 0 || !zoom.isFinite || zoom <= 0 || skylineDeg.isNaN || highestDeg.isNaN || bottomDeg.isNaN { return 0...0 }
        let vertical = verticalPxPerDeg(fovDeg)
        if zoom <= 1 && !perspective { return 0...0 }
        let extra = perspective ? heightPx * 0.20 / vertical : 0
        if zoom <= 1 { return (-extra)...extra }
        let base = baseHorizonY(fovDeg)
        let opened = min(1, log(zoom) / log(Self.fullRangeZoom))
        let focal = PanoramaPerspective.focalLength(widthPx, fovDeg) * verticalScale
        func rise(_ angle: Double) -> Double { perspective ? focal * tan(min(89, angle) * .pi / 180) : angle * vertical }
        let down = min(0, (heightPx - bottomInsetPx - base + rise(bottomDeg)) / vertical)
        let up = max(0, (heightPx * skylineRatio - base + rise(highestDeg)) / vertical)
        return (down * opened - extra)...(up * opened + extra)
    }

    /// `aim` のずれを、ずらせる範囲に収めたもの。
    public func fit(_ aim: PanoramaAim) -> PanoramaAim {
        let range = tiltRange(fovDeg: aim.fovDeg)
        var out = aim
        out.tiltDeg = min(max(aim.tiltDeg, range.lowerBound), range.upperBound)
        return out
    }

    /// `aim` を画面に出すときの位置。
    public func screen(_ aim: PanoramaAim) -> PanoramaScreen {
        let shown = fit(aim)
        return PanoramaScreen(
            widthPx: widthPx, headingDeg: shown.headingDeg, pxPerDeg: PanoramaScreen.pxPerDeg(widthPx: widthPx, fovDeg: shown.fovDeg),
            horizonY: baseHorizonY(shown.fovDeg) + shown.tiltDeg * verticalPxPerDeg(shown.fovDeg), verticalScale: verticalScale)
    }

    /// 今の位置から上下に動かせる距離。境界を越えた分は描画のときだけ加える。
    public func travel(_ aim: PanoramaAim) -> ClosedRange<Double> {
        let range = tiltRange(fovDeg: aim.fovDeg)
        guard range.lowerBound < range.upperBound else { return 0...0 }
        let y = fit(aim).tiltDeg
        let scale = verticalPxPerDeg(aim.fovDeg)
        return ((range.lowerBound - y) * scale)...((range.upperBound - y) * scale)
    }

    public func displayTilt(_ aim: PanoramaAim, pull: EdgePull) -> Double {
        guard pull.distance != 0, widthPx > 0 else { return aim.tiltDeg }
        return aim.tiltDeg + pull.offset(limit: heightPx * 0.16) / verticalPxPerDeg(aim.fovDeg)
    }

    /// 一本指で (`dxPx`, `dyPx`) 画素動かしたあとに見る所。向きは `turns`(手動モード)のときだけ変える。
    public func swiped(_ aim: PanoramaAim, dxPx: Double, dyPx: Double, turns: Bool) -> PanoramaAim {
        guard widthPx > 0, dxPx.isFinite, dyPx.isFinite else { return aim }
        var out = fit(aim)
        if turns { out.headingDeg = PanoramaScreen.swipedHeading(aim.headingDeg, dxPx: dxPx, widthPx: widthPx, fovDeg: aim.fovDeg) }
        out.tiltDeg += dyPx / verticalPxPerDeg(aim.fovDeg)
        return fit(out)
    }

    /// 二本指で `zoom` 倍し、指の中点が (`fromX`, `fromY`) から (`toX`, `toY`) へ動いたあとに見る所。中点にあった景色が中点に
    /// 残るようにする。上下はずらせる範囲で合わせ、左右は `turns`(手動モード)のときだけ合わせる(方位モードの向きは端末で決まる)。
    public func pinched(_ aim: PanoramaAim, zoom: Double, fromX: Double, fromY: Double, toX: Double, toY: Double, turns: Bool) -> PanoramaAim {
        guard widthPx > 0, fromX.isFinite, fromY.isFinite, toX.isFinite, toY.isFinite else { return aim }
        let before = PanoramaPerspective(screen(aim), height: heightPx, enabled: perspective)
        let fov = PanoramaScreen.zoomedFov(aim.fovDeg, zoom: zoom)
        let next = PanoramaAim(headingDeg: aim.headingDeg, fovDeg: fov, tiltDeg: 0)
        let after = PanoramaPerspective(screen(next), height: heightPx, enabled: perspective)
        let delta = turns ? after.offset(toX) : before.offset(fromX)
        let heading = turns ? Heading.normalize(aim.headingDeg + before.offset(fromX) - delta) : aim.headingDeg
        let y = after.y(delta, before.elevation(fromX, fromY))
        return fit(PanoramaAim(headingDeg: heading, fovDeg: fov, tiltDeg: (toY - y) / verticalPxPerDeg(fov)))
    }
}

/// 眺望を拡大しているとき、画面の中央に近い山の名前を先に出すための並べ方。Android の PanoramaFocus と同じ。
public enum PanoramaFocus {
    /// 中央から画面の幅の半分だけ離れた山の順を、倍率が 2 倍になるごとに下げる量(°。`PanoramaPeak.priority` と同じ尺度)。
    public static let centerWeightDeg = 4.0

    /// もう出ている山の順を、倍率が 2 倍になるごとに上げる量(°)。中央からの距離が同じくらいの山が、向きの揺れで入れ替わり続けるのを防ぐ。
    public static let keepBonusDeg = 0.5

    /// 山 1 つ。`priority` はふだんの順、`distance` は中央から山頂までの距離(画面の幅の半分を 1 とする)、`shown` は山名が出ているか。
    public struct Peak: Equatable, Sendable {
        public let priority: Double
        public let distance: Double
        public let shown: Bool

        public init(priority: Double, distance: Double, shown: Bool) {
            self.priority = priority
            self.distance = distance
            self.shown = shown
        }
    }

    /// `peaks`(ふだんの順)を、山名を出す順に並べた番号。`zoom`(`PanoramaFrame.zoom`)が大きいほど中央に近い山を先にし、
    /// 拡大していなければ(`zoom` が 1 以下)、ふだんの順のまま返す。
    public static func order(_ peaks: [Peak], zoom: Double) -> [Int] {
        guard zoom > 1 else { return Array(peaks.indices) }
        let strength = log2(zoom)
        let scores = peaks.map { $0.priority + strength * (($0.shown ? keepBonusDeg : 0) - centerWeightDeg * $0.distance) }
        // 同じ点なら、ふだんの順にする。
        return peaks.indices.sorted { scores[$0] != scores[$1] ? scores[$0] > scores[$1] : $0 < $1 }
    }
}
