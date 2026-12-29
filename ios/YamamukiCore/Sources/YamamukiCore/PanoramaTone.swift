// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望の見た目を変える時間帯。設定画面ではこの順に並べる。
public enum TimeOfDay: CaseIterable, Sendable {
    case morning, day, evening, night

    /// 日本時間の暦。夏時間は無い。端末の暦(和暦など)や地域には合わせない。
    private static let japan: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 9 * 3600)!
        return calendar
    }()

    /// 日時 `date` の時間帯。端末の地域や眺望の地点によらず、日本時間の月と時刻で選ぶ。
    /// 季節ごとの区切りは、東経 135 度の日の出・日の入りに合わせたおおよその時刻(`DaypartStarts`)。
    public static func at(_ date: Date) -> TimeOfDay {
        let parts = japan.dateComponents([.month, .hour, .minute], from: date)
        let starts = DaypartStarts.of(month: parts.month ?? 1)
        let minute = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
        if minute < starts.morning { return .night }
        if minute < starts.day { return .morning }
        if minute < starts.evening { return .day }
        if minute < starts.night { return .evening }
        return .night
    }
}

/// 季節ごとの、朝・昼・夕・夜の始まり(0 時からの分)。日没前に夜にならないよう、9 月と 2 月は季節のほかの月より夜を遅くする。
private struct DaypartStarts {
    let morning: Int
    let day: Int
    let evening: Int
    let night: Int

    static let spring = DaypartStarts(morning: 5 * 60, day: 8 * 60, evening: 17 * 60, night: 19 * 60)
    static let summer = DaypartStarts(morning: 4 * 60 + 30, day: 7 * 60, evening: 17 * 60 + 30, night: 19 * 60 + 30)
    static let september = DaypartStarts(morning: 5 * 60 + 30, day: 8 * 60, evening: 16 * 60, night: 18 * 60 + 30)
    static let autumn = DaypartStarts(morning: 5 * 60 + 30, day: 8 * 60, evening: 16 * 60, night: 18 * 60)
    static let winter = DaypartStarts(morning: 6 * 60 + 30, day: 9 * 60, evening: 15 * 60 + 30, night: 17 * 60 + 30)
    static let february = DaypartStarts(morning: 6 * 60 + 30, day: 9 * 60, evening: 15 * 60 + 30, night: 18 * 60)

    /// `month` 月(1〜12)の季節の区切り。
    static func of(month: Int) -> DaypartStarts {
        switch month {
        case 3...5: return spring
        case 6...8: return summer
        case 9: return september
        case 10...11: return autumn
        case 2: return february
        default: return winter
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
