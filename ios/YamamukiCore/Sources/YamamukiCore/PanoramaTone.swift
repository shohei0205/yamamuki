// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望の見た目を変える時間帯。設定画面ではこの順に並べる。
public enum TimeOfDay: CaseIterable, Sendable {
    case morning, day, evening, night

    /// 端末の時計の `hour` 時(0〜23)の時間帯。朝は 5〜8 時台、昼は 9〜15 時台、夕は 16〜18 時台、夜は 19〜4 時台。季節では変えない。
    public static func at(hour: Int) -> TimeOfDay {
        switch hour {
        case 5...8: return .morning
        case 9...15: return .day
        case 16...18: return .evening
        default: return .night
        }
    }
}

/// 時間帯ごとの眺望の見た目。空は仰角(°)と 0xRRGGBB の組 `skyStops`(低い順)のあいだをなだらかにつなぎ、
/// 地面は、昼の色で描いた画像に `groundTint` を `groundTintAlpha` の濃さで重ねる。眺望の画像は作り直さない。
/// 縦画面の最上部の帯(ステータスバーの裏を含む)は `bandTop` から空の色へつなぐ。
/// `dark` なら空が暗いので、星(`PanoramaStars`)を描き、文字を明るくする。Android の PanoramaTone と同じ。
public struct PanoramaTone: Sendable {
    public let skyStops: [(elevationDeg: Double, rgb: UInt32)]
    public let bandTop: UInt32
    public let groundTint: UInt32
    public let groundTintAlpha: Double
    public let dark: Bool

    /// 仰角 `elevationDeg` の空の色(0xAARRGGBB)。
    public func sky(_ elevationDeg: Double) -> UInt32 {
        guard let next = skyStops.firstIndex(where: { elevationDeg < $0.elevationDeg }) else {
            return 0xFF00_0000 | skyStops[skyStops.count - 1].rgb
        }
        if next == 0 { return 0xFF00_0000 | skyStops[0].rgb }
        let a = skyStops[next - 1]
        let b = skyStops[next]
        return Self.blend(a.rgb, b.rgb, (elevationDeg - a.elevationDeg) / (b.elevationDeg - a.elevationDeg))
    }

    /// 昼の色 `color` の地面を、この時間帯の色にしたもの(0xAARRGGBB)。
    public func ground(_ color: UInt32) -> UInt32 { Self.blend(color, groundTint, groundTintAlpha) }

    private static func blend(_ a: UInt32, _ b: UInt32, _ t: Double) -> UInt32 {
        func c(_ shift: UInt32) -> UInt32 {
            let value = Double((a >> shift) & 0xFF) * (1 - t) + Double((b >> shift) & 0xFF) * t
            return UInt32(min(max(value.rounded(), 0), 255))
        }
        return 0xFF00_0000 | (c(16) << 16) | (c(8) << 8) | c(0)
    }

    private static let morning = PanoramaTone(
        skyStops: [(0, 0xFFE0C2), (6, 0xF6D9D6), (15, 0xBFD3EA), (30, 0x86AEDD)],
        bandTop: 0x4E9BD6,
        groundTint: 0xFFC9A0, groundTintAlpha: 0.16, dark: false)
    /// 地面の色を変えない、もとの見た目。
    private static let day = PanoramaTone(
        skyStops: [(0, 0xD8E6F2), (25, 0x8DB6E2)],
        bandTop: 0x4E9BD6,
        groundTint: 0x000000, groundTintAlpha: 0, dark: false)
    private static let evening = PanoramaTone(
        skyStops: [(0, 0xFFC27A), (5, 0xF79A6B), (14, 0xC98A9E), (30, 0x6C74A8)],
        bandTop: 0x7C86B8,
        groundTint: 0x7A3B2E, groundTintAlpha: 0.36, dark: false)
    private static let night = PanoramaTone(
        skyStops: [(0, 0x2B3E63), (10, 0x16244A), (30, 0x0A1230)],
        // iOS のステータスバーの文字は黒いままのことがあるので、黒でも白でも読める明るさにする。
        bandTop: 0x4F6FA3,
        groundTint: 0x0B1533, groundTintAlpha: 0.45, dark: true)

    public static func of(_ time: TimeOfDay) -> PanoramaTone {
        switch time {
        case .morning: return morning
        case .day: return day
        case .evening: return evening
        case .night: return night
        }
    }
}

/// 夜の空に描く星 1 つ。`bearingDeg` は方位(0〜360°)、`elevationDeg` は仰角、`radius` は画面での半径(pt)、`alpha` は濃さ。
public struct PanoramaStar: Equatable, Sendable {
    public let bearingDeg: Double
    public let elevationDeg: Double
    public let radius: Double
    public let alpha: Double
}

/// 夜空らしく見せるための飾りの星。実際の星の位置ではなく、決まった種の乱数で散らす。両 OS で同じ並びになる。
public enum PanoramaStars {
    private static let count = 3000

    public static let all: [PanoramaStar] = {
        var state: UInt32 = 20_260_101
        // 32 ビットの xorshift。両 OS で同じ値になるよう、標準の乱数は使わない。
        func next() -> Double {
            state ^= state << 13
            state ^= state >> 17
            state ^= state << 5
            return Double(state >> 8) / 16_777_216
        }
        return (0..<count).map { _ in
            let bearing = next() * 360
            // 空の広さあたりの数をそろえる。
            let elevation = asin(next()) * 180 / .pi
            // 明るい星ほど少なくする。
            let u = next()
            let brightness = u * u * u * u
            return PanoramaStar(bearingDeg: bearing, elevationDeg: elevation, radius: 0.5 + 0.9 * brightness, alpha: 0.35 + 0.6 * brightness)
        }
    }()
}
