// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 正距円筒の画像を水平なカメラで見る。上下移動は地平線の位置で表す。
public struct PanoramaPerspective {
    static func focalLength(_ width: Double, _ fov: Double) -> Double {
        width / 2 / tan(fov * .pi / 360)
    }

    private let enabled: Bool
    private let screen: PanoramaScreen
    private var center: Double { screen.widthPx / 2 }
    public let focal: Double
    public let source: PanoramaScreen
    public let sourceHeight: Double

    public init(_ screen: PanoramaScreen, height: Double, enabled: Bool = true) {
        self.enabled = enabled
        self.screen = screen
        let half = screen.widthPx / 2
        let f = Self.focalLength(screen.widthPx, screen.fovDeg)
        focal = f
        if !enabled {
            source = screen
            sourceHeight = height
            return
        }
        // 地平線が画面外に出ると上下端の仰角の極値は左右の端に来る。
        func angle(_ y: Double, _ dx: Double) -> Double {
            atan((screen.horizonY - y) / (hypot(f, dx) * screen.verticalScale)) * 180 / .pi
        }
        let top = max(angle(0, 0), angle(0, half))
        let bottom = min(angle(height, 0), angle(height, half))
        let vertical = screen.pxPerDeg * screen.verticalScale
        source = PanoramaScreen(widthPx: screen.widthPx, headingDeg: screen.headingDeg, pxPerDeg: screen.pxPerDeg,
                                horizonY: top * vertical, verticalScale: screen.verticalScale)
        sourceHeight = (top - bottom) * vertical
    }

    public func offset(_ x: Double) -> Double { enabled ? atan((x - center) / focal) * 180 / .pi : (x - center) / screen.pxPerDeg }

    public func elevation(_ x: Double, _ y: Double) -> Double {
        if !enabled { return (screen.horizonY - y) / (screen.pxPerDeg * screen.verticalScale) }
        return atan((screen.horizonY - y) / (hypot(focal, x - center) * screen.verticalScale)) * 180 / .pi
    }

    public func x(_ delta: Double) -> Double { center + (enabled ? focal * tan(delta * .pi / 180) : delta * screen.pxPerDeg) }

    public func y(_ delta: Double, _ angle: Double) -> Double {
        if !enabled { return screen.y(angle) }
        return screen.horizonY - focal * screen.verticalScale * tan(angle * .pi / 180) / cos(delta * .pi / 180)
    }
}
