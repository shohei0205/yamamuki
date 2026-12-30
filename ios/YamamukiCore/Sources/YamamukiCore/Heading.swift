// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 端末の向き(方位角)の計算。
public enum Heading {
    /// 角度を 0〜360° に正規化する。
    public static func normalize(_ deg: Double) -> Double {
        let r = deg.truncatingRemainder(dividingBy: 360)
        return r < 0 ? r + 360 : r
    }

    /// a から b への最短の回転角(-180 以上 180 未満、時計回りが正)。
    public static func delta(_ fromDeg: Double, _ toDeg: Double) -> Double {
        let d = normalize(toDeg - fromDeg)
        return d >= 180 ? d - 360 : d
    }

    /// 写真の情報(EXIF)に書く撮影方向。0.01° 単位に丸め、0 以上 360 未満にする(359.996° は 0° にする)。
    public static func photoDirection(_ deg: Double) -> Double {
        (normalize(deg) * 100).rounded().truncatingRemainder(dividingBy: 36_000) / 100
    }

    /// 16 方位の番号。0 が北で、時計回りに 1 が北北東、4 が東、…、15 が北北西。
    /// 方位の名前はアプリの文字列リソースにあり、この番号で引く。
    public static func directionIndex(_ deg: Double) -> Int {
        Int((normalize(deg) + 11.25) / 22.5) % 16
    }

    /// 回転行列(端末座標→世界座標 [東, 北, 上]、行優先 3×3)から、端末を向けている方位角を求める。
    /// 端末座標は、画面の右が +X、上端が +Y、画面の手前が +Z。
    ///
    /// 端末を立てて構えたときは背面(-Z)の向き、水平に持ったときは上端(+Y)の向きを使う。
    /// 端末を左右に傾けると上端と背面の方位がずれる。画面を起こすにつれて背面の比重を増やし、
    /// 垂直に立てたときは上端の傾きが方位に影響しないようにする。水平成分が打ち消し合う場合は nil。
    ///
    /// 画面を回して横向きに表示しているときは、画面の上に当たる端末の辺が変わる。`screenRotationDeg` は
    /// Android の `Display.getRotation` と同じ角度(0・90・180・270)で、90 は端末を反時計回りに倒し、
    /// 右の辺(+X)が上に来た状態。
    public static func azimuthFromRotationMatrix(_ r: [Double], screenRotationDeg: Int = 0) -> Double? {
        precondition(r.count >= 9)
        // 画面の上に当たる軸の列と符号
        let (column, screenSign): (Int, Double)
        switch screenRotationDeg {
        case 90: (column, screenSign) = (0, 1)
        case 180: (column, screenSign) = (1, -1)
        case 270: (column, screenSign) = (0, -1)
        default: (column, screenSign) = (1, 1)
        }
        // 背面を水平より上へ向けると、上端は手前に倒れて背面と逆の方位を指す。符号を反転し、見上げても方位が裏返らないようにする。
        let sign = r[8] < 0 ? -screenSign : screenSign
        // 縦画面のまま端末を横にすると画面の上端は横を向く。画面の左右軸が水平から
        // 45° 以上起きたら背面だけを使い、そこまでは両端で変化が緩やかな曲線で切り替える。
        let sideUp = r[6 + (1 - column)]
        let t = min(2 * sideUp * sideUp, 1)
        let sideways = t * t * (3 - 2 * t)
        // 通常は水平からの傾き θ に対する cos²θ を上端の重みにし、横に倒した分を背面に移す。
        let topWeight = r[8] * r[8] * (1 - sideways)
        let backWeight = 1 - topWeight
        let east = topWeight * sign * r[column] - backWeight * r[2]
        let north = topWeight * sign * r[3 + column] - backWeight * r[5]
        if hypot(east, north) < 1e-3 { return nil }
        return normalize(atan2(east, north) * 180 / .pi)
    }
}

/// 画面上の矩形(pt)。
public struct ScreenBox: Hashable, Sendable {
    public let left: Double
    public let top: Double
    public let right: Double
    public let bottom: Double

    public init(left: Double, top: Double, right: Double, bottom: Double) {
        self.left = left
        self.top = top
        self.right = right
        self.bottom = bottom
    }

    public func intersects(_ other: ScreenBox) -> Bool {
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }
}
