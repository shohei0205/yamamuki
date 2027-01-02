// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 地点と日時から求めた、実際の恒星の見える位置。動画の素材の書き出しだけで使う(アプリの夜空は飾りの `PanoramaStars`)。
/// 星表はアプリに入れず、`ios/scripts/stars/stars.csv` を書き出しのときに読む。Android には無い。
/// 恒星だけを扱い、月と惑星は求めない。
public struct StarSky: Sendable {
    /// 星表の 1 行。赤経と赤緯は J2000.0(°)、`magnitude` は見かけの等級、`colorIndex` は色指数 B-V。
    public struct Record: Equatable, Sendable {
        public let rightAscensionDeg: Double
        public let declinationDeg: Double
        public let magnitude: Double
        public let colorIndex: Double

        public init(rightAscensionDeg: Double, declinationDeg: Double, magnitude: Double, colorIndex: Double) {
            self.rightAscensionDeg = rightAscensionDeg
            self.declinationDeg = declinationDeg
            self.magnitude = magnitude
            self.colorIndex = colorIndex
        }
    }

    /// 空に描く星 1 つ。`radius` は画面での半径(pt)、`alpha` は濃さ、`rgb` は色(0xRRGGBB)。
    public struct Star: Equatable, Sendable {
        public let bearingDeg: Double
        public let elevationDeg: Double
        public let radius: Double
        public let alpha: Double
        public let rgb: UInt32
    }

    /// 描く星の暗さの限り(等級)。
    static let faintest = 6.5
    /// 大気差を入れる前の仰角がこれより低い星は描かない。高い山からは水平より少し下まで空が見えるので、0° より下げておく。
    static let lowestDeg = -2.0

    public let records: [Record]

    /// 星表の文字列を読む。1 行に `赤経,赤緯,等級,色指数` を書く。`#` で始まる行と空の行は読まない。読めない行があれば nil。
    public init?(csv: String) {
        var out: [Record] = []
        for line in csv.split(whereSeparator: \.isNewline) where !line.hasPrefix("#") {
            let f = line.split(separator: ",", omittingEmptySubsequences: false).map { Double($0) }
            guard f.count == 4, let ra = f[0], let dec = f[1], let magnitude = f[2], let color = f[3] else { return nil }
            out.append(Record(rightAscensionDeg: ra, declinationDeg: dec, magnitude: magnitude, colorIndex: color))
        }
        guard !out.isEmpty else { return nil }
        records = out
    }

    /// 地点(°)から日時 `date` に見える星。
    public func stars(at date: Date, latitude: Double, longitude: Double) -> [Star] {
        let frame = Frame(date: date, latitude: latitude, longitude: longitude)
        return records.compactMap { record in
            guard let place = frame.place(record) else { return nil }
            // 低い空の星は、厚い大気を通るので暗くする。
            let airmass = 1 / sin((max(place.elevationDeg, 0) + 3) * .pi / 180)
            let magnitude = record.magnitude + 0.2 * (airmass - 1)
            guard magnitude < Self.faintest else { return nil }
            let brightness = min((Self.faintest - magnitude) / Self.faintest, 1.2)
            // 時間を進める動画で、暗い星が急に現れたり消えたりしないよう、限りの近くでは薄くする。
            let fade = min((Self.faintest - magnitude) / 0.5, 1)
            return Star(
                bearingDeg: place.bearingDeg, elevationDeg: place.elevationDeg,
                radius: 0.45 + 1.7 * brightness * brightness, alpha: min(0.35 + 1.1 * brightness, 1) * fade,
                rgb: Self.color(record.colorIndex))
        }
    }

    /// J2000.0 の赤経と赤緯を、ある日時と地点での方位と仰角に直す。固有運動・章動・年周光行差は小さいので入れない
    /// (Skyfield と比べたずれは 2026〜2035 年で 0.01° 未満)。
    struct Frame {
        private let zeta: Double
        private let z: Double
        private let theta: Double
        private let siderealTime: Double
        private let latitude: Double

        init(date: Date, latitude: Double, longitude: Double) {
            let days = date.timeIntervalSince1970 / 86_400 + 2_440_587.5 - 2_451_545
            let t = days / 36_525
            let arcsecond = Double.pi / 180 / 3600
            // 歳差(IAU 1976)。
            zeta = (2306.2181 * t + 0.30188 * t * t + 0.017998 * t * t * t) * arcsecond
            z = (2306.2181 * t + 1.09468 * t * t + 0.018203 * t * t * t) * arcsecond
            theta = (2004.3109 * t - 0.42665 * t * t - 0.041833 * t * t * t) * arcsecond
            // 平均恒星時。UTC と UT1 の差(1 秒未満)は無視する。
            siderealTime = (280.46061837 + 360.98564736629 * days + 0.000387933 * t * t + longitude) * .pi / 180
            self.latitude = latitude * .pi / 180
        }

        /// 方位と、大気差で浮き上がった分を足した仰角。低すぎて見えない星は nil。
        func place(_ record: Record) -> (bearingDeg: Double, elevationDeg: Double)? {
            let ra0 = record.rightAscensionDeg * .pi / 180 + zeta
            let dec0 = record.declinationDeg * .pi / 180
            let a = cos(dec0) * sin(ra0)
            let b = cos(theta) * cos(dec0) * cos(ra0) - sin(theta) * sin(dec0)
            let c = sin(theta) * cos(dec0) * cos(ra0) + cos(theta) * sin(dec0)
            let dec = asin(min(max(c, -1), 1))
            let hourAngle = siderealTime - (atan2(a, b) + z)
            let sine = sin(latitude) * sin(dec) + cos(latitude) * cos(dec) * cos(hourAngle)
            let altitude = asin(min(max(sine, -1), 1)) * 180 / .pi
            guard altitude > StarSky.lowestDeg else { return nil }
            let bearing = atan2(-cos(dec) * sin(hourAngle), sin(dec) * cos(latitude) - cos(dec) * cos(hourAngle) * sin(latitude))
            // 大気差(Saemundsson の式)。
            let refraction = 1.02 / 60 / tan((altitude + 10.3 / (altitude + 5.11)) * .pi / 180)
            return (Heading.normalize(bearing * 180 / .pi), altitude + refraction)
        }
    }

    /// 色指数ごとの星の色。青白い星から赤い星までを、あいだはなだらかにつなぐ。
    private static let colors: [(index: Double, r: Double, g: Double, b: Double)] = [
        (-0.3, 170, 195, 255), (0, 215, 225, 255), (0.4, 250, 248, 255), (0.7, 255, 240, 215), (1.1, 255, 218, 170), (1.8, 255, 190, 130),
    ]

    static func color(_ index: Double) -> UInt32 {
        let x = min(max(index, colors[0].index), colors[colors.count - 1].index)
        let next = max(1, colors.firstIndex { x <= $0.index } ?? colors.count - 1)
        let a = colors[next - 1]
        let b = colors[next]
        let t = (x - a.index) / (b.index - a.index)
        func mix(_ p: Double, _ q: Double) -> UInt32 { UInt32((p + (q - p) * t).rounded()) }
        return mix(a.r, b.r) << 16 | mix(a.g, b.g) << 8 | mix(a.b, b.b)
    }
}
