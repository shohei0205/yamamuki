// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 二本指の 1 回分の動き。拡大の倍率 `zoom` と、回した角度 `rotationDeg`。
public struct PinchStep: Equatable {
    public let zoom: Double
    public let rotationDeg: Double

    public init(zoom: Double, rotationDeg: Double) {
        self.zoom = zoom
        self.rotationDeg = rotationDeg
    }
}

/// 二本指で拡大・縮小を始めたら、地図を回さないようにする(設定の「別々」)。回転を始めたときは、拡大・縮小も一緒にできる。
/// 指が `slop` だけ動くまではどちらもせず、そこまでの動きが大きかった方に決める。決めたら、二本指でなくなるまで変えない。
public struct PinchLock {
    /// どちらにするかを決めるまでに指を動かす長さ(pt)。一本指のドラッグの動き始めと同じくらい。
    public static let slop = 8.0

    private static let none = PinchStep(zoom: 1, rotationDeg: 0)

    private enum Mode { case zoom, rotate }

    private var mode: Mode?
    private var logZoom = 0.0
    private var rotationRad = 0.0

    public init() {}

    /// 触れている指の数が `from` から `to` になった。二本指を置き直したら、どちらにするかを決め直す。
    public mutating func fingersChanged(from: Int, to: Int) {
        if from >= 2 || to < 2 { return }
        self = PinchLock()
    }

    /// 直前からの倍率 `zoom` と角度 `rotationDeg` のうち、使うものだけを返す。`span` は二本の指の間隔(pt)。
    public mutating func filter(zoom: Double, rotationDeg: Double, span: Double) -> PinchStep {
        guard zoom.isFinite, zoom > 0, rotationDeg.isFinite, span.isFinite else { return Self.none }
        switch mode {
        case .zoom: return PinchStep(zoom: zoom, rotationDeg: 0)
        case .rotate: return PinchStep(zoom: zoom, rotationDeg: rotationDeg)
        case nil: break
        }
        logZoom += log(zoom)
        rotationRad += rotationDeg * .pi / 180
        // どちらも間隔を掛けると指の動いた長さになるので、そのまま比べられる。
        if max(abs(logZoom), abs(rotationRad)) * span >= Self.slop {
            mode = abs(rotationRad) > abs(logZoom) ? .rotate : .zoom
        }
        // 決めるまでの動きは捨てる。まとめて動かすと、決めた瞬間に地図が飛んで見えるため。
        return Self.none
    }
}
