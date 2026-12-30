// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if PROMO_EXPORT
import Foundation

/// 空撮の動画(`DroneExport`)の撮り方。JSON で書いたものを読む。書き方は docs/drone-video.md を参照。
/// 動画の素材を作るときだけ使うので、ビルド条件 `PROMO_EXPORT` を付けたときだけコンパイルする。Android には無い。
public struct DronePlan: Equatable, Sendable {
    /// 場所。山名か、緯度経度(と、分かれば標高(m))。
    public enum Place: Hashable, Sendable {
        case named(String)
        case point(latitude: Double, longitude: Double, altitudeM: Double?)
    }

    /// カメラの高さ(m)。
    public enum Height: Equatable, Sendable {
        /// 標高。
        case altitude(Double)
        /// その場所(回り込むときは中心)の地面からの高さ。
        case above(Double)
    }

    /// カメラの向き。
    public enum Aim: Equatable, Sendable {
        /// 場所を画面の中央に入れ続ける。`tilt`(°)だけ上へ向け、場所を画面の下寄りに写す。
        case place(Place, tilt: Double)
        /// 真北から時計回りの方位(°)と、水平から上向きの角度(°)。
        case heading(Double, pitch: Double)
        /// 進む方向。
        case travel(pitch: Double)
    }

    /// 通過する地点。
    public struct Stop: Equatable, Sendable {
        public let place: Place
        public let height: Height
        public let aim: Aim
        public let fovDeg: Double
    }

    /// `center` のまわりを、方位 `fromDeg` の側から `turnDeg`(上から見て時計回りが正)回り込む。
    public struct Orbit: Equatable, Sendable {
        public let center: Place
        public let fromDeg: Double
        public let turnDeg: Double
        public let seconds: Double
        public let radiusM: ClosedPair<Double>
        public let height: ClosedPair<Height>
        public let fovDeg: ClosedPair<Double>
        public let aim: Aim
    }

    /// 始めと終わりの値。
    public struct ClosedPair<Value: Equatable & Sendable>: Equatable, Sendable {
        public let start: Value
        public let end: Value
    }

    public enum Move: Equatable, Sendable {
        case stop(Stop)
        case orbit(Orbit)
    }

    /// `travelSeconds` は、前の動きの終わりから、この動きの始めまでにかける秒数。最初の動きでは 0。
    public struct Step: Equatable, Sendable {
        public let move: Move
        public let travelSeconds: Double
    }

    /// 動画の時間帯の色。
    public let time: TimeOfDay
    /// 始めと終わりに、ゆっくり動き出し、ゆっくり止まるのにかける秒数。
    public let easeSeconds: Double
    /// 一度に出す山名の数の上限。nil ならアプリの設定に従う。
    public let maxPeaks: Int?
    public let steps: [Step]

    public static let defaultFovDeg = 55.0
    public static let defaultPitchDeg = -10.0

    public struct Failure: Error, Equatable, CustomStringConvertible {
        public let description: String
        public init(_ description: String) { self.description = description }
    }

    public init(json: Data) throws {
        let value: Any
        do {
            value = try JSONSerialization.jsonObject(with: json)
        } catch {
            throw Failure("JSON として読めません: \((error as NSError).userInfo[NSDebugDescriptionErrorKey] ?? error.localizedDescription)")
        }
        let plan = try Fields(value, at: "プラン", allowed: ["time", "ease", "labels", "path", "note"])
        switch try plan.text("time") ?? "day" {
        case "morning": time = .morning
        case "day": time = .day
        case "evening": time = .evening
        case "night": time = .night
        case let other: throw Failure("プランの time は morning・day・evening・night のどれかにしてください: \(other)")
        }
        easeSeconds = try plan.number("ease", in: 0...60) ?? 0
        maxPeaks = try plan.number("labels", in: 0...100).map { Int($0) }
        guard let path = plan.values["path"] as? [Any], !path.isEmpty else { throw Failure("プランに path(動きの並び)がありません") }
        steps = try path.enumerated().map { try Self.step($1, at: "path の \($0 + 1) 番目", first: $0 == 0) }
        guard steps.count > 1 || { if case .orbit = steps[0].move { return true } else { return false } }() else {
            throw Failure("地点が 1 つだけでは動画になりません。path に地点を足すか、orbit を使ってください")
        }
    }

    private static func step(_ value: Any, at name: String, first: Bool) throws -> Step {
        let isOrbit = (value as? [String: Any])?["orbit"] != nil
        let common: Set = ["altitude", "above", "lookAt", "tilt", "heading", "pitch", "fov", "travel", "note"]
        let f = try Fields(value, at: name, allowed: common.union(
            isOrbit ? ["orbit", "radius", "radiusTo", "from", "turn", "seconds", "altitudeTo", "aboveTo", "fovTo"] : ["at"]))
        let travel = try f.number("travel", in: 0.1...3600)
        if first, travel != nil { throw Failure("\(name): 最初の動きには travel を書けません") }
        if !first, travel == nil { throw Failure("\(name): 前の動きからかける秒数 travel を書いてください") }
        guard let place = try f.place(isOrbit ? "orbit" : "at") else { throw Failure("\(name): 場所 at か、回り込む中心 orbit を書いてください") }
        guard let height = try f.height("altitude", "above") else { throw Failure("\(name): 高さ altitude か above を書いてください") }
        let fov = try f.number("fov", in: 10...110) ?? defaultFovDeg
        let aim = try f.aim(center: isOrbit ? place : nil)
        guard isOrbit else {
            return Step(move: .stop(Stop(place: place, height: height, aim: aim, fovDeg: fov)), travelSeconds: travel ?? 0)
        }
        let radius = try f.required("radius", in: 10...200_000)
        let orbit = Orbit(
            center: place, fromDeg: try f.required("from", in: -360...360), turnDeg: try f.required("turn", in: -3600...3600),
            seconds: try f.required("seconds", in: 0.1...3600),
            radiusM: ClosedPair(start: radius, end: try f.number("radiusTo", in: 10...200_000) ?? radius),
            height: ClosedPair(start: height, end: try f.height("altitudeTo", "aboveTo") ?? height),
            fovDeg: ClosedPair(start: fov, end: try f.number("fovTo", in: 10...110) ?? fov), aim: aim)
        return Step(move: .orbit(orbit), travelSeconds: travel ?? 0)
    }

    /// JSON のオブジェクト 1 つ。書き間違いに気づけるよう、知らない項目はエラーにする。
    private struct Fields {
        let values: [String: Any]
        let name: String

        init(_ value: Any, at name: String, allowed: Set<String>) throws {
            guard let values = value as? [String: Any] else { throw Failure("\(name)は { } で書いてください") }
            if let unknown = values.keys.filter({ !allowed.contains($0) }).min() { throw Failure("\(name): 知らない項目です: \(unknown)") }
            self.values = values
            self.name = name
        }

        func text(_ key: String) throws -> String? {
            guard let value = values[key] else { return nil }
            guard let text = value as? String else { throw Failure("\(name): \(key) は文字列で書いてください") }
            return text
        }

        func number(_ key: String, in range: ClosedRange<Double>) throws -> Double? {
            guard let value = values[key] else { return nil }
            guard let number = Self.number(value) else { throw Failure("\(name): \(key) は数値で書いてください") }
            guard range.contains(number) else { throw Failure("\(name): \(key) は \(range.lowerBound)〜\(range.upperBound) にしてください: \(number)") }
            return number
        }

        func required(_ key: String, in range: ClosedRange<Double>) throws -> Double {
            guard let number = try number(key, in: range) else { throw Failure("\(name): \(key) を書いてください") }
            return number
        }

        /// 真偽値も NSNumber なので除く。
        private static func number(_ value: Any) -> Double? {
            guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
            return number.doubleValue
        }

        /// 山名か、[緯度, 経度]・[緯度, 経度, 標高]。
        func place(_ key: String) throws -> Place? {
            guard let value = values[key] else { return nil }
            if let name = value as? String, !name.isEmpty { return .named(name) }
            let numbers = (value as? [Any])?.compactMap(Self.number) ?? []
            guard numbers.count == (value as? [Any])?.count, (2...3).contains(numbers.count),
                  (-85...85).contains(numbers[0]), (-180...180).contains(numbers[1]) else {
                throw Failure("\(name): \(key) は山名か、[緯度, 経度]、[緯度, 経度, 標高] で書いてください")
            }
            return .point(latitude: numbers[0], longitude: numbers[1], altitudeM: numbers.count == 3 ? numbers[2] : nil)
        }

        func height(_ altitude: String, _ above: String) throws -> Height? {
            let a = try number(altitude, in: -100...100_000), b = try number(above, in: 1...100_000)
            if a != nil, b != nil { throw Failure("\(name): \(altitude) と \(above) は、どちらか一方だけを書いてください") }
            return a.map { .altitude($0) } ?? b.map { .above($0) }
        }

        /// 書いていなければ、回り込む中心 `center`、それも無ければ進む方向。
        func aim(center: Place?) throws -> Aim {
            let place = try place("lookAt")
            let tilt = try number("tilt", in: -60...60)
            let heading = try number("heading", in: -360...360)
            let pitch = try number("pitch", in: -89...89)
            if let place {
                if heading != nil || pitch != nil { throw Failure("\(name): lookAt と、heading・pitch は一緒に書けません") }
                return .place(place, tilt: tilt ?? 0)
            }
            if tilt != nil, center == nil || heading != nil || pitch != nil { throw Failure("\(name): tilt は、lookAt か orbit の中心を見るときだけ書けます") }
            if let heading { return .heading(heading, pitch: pitch ?? DronePlan.defaultPitchDeg) }
            if let pitch { return .travel(pitch: pitch) }
            return center.map { .place($0, tilt: tilt ?? 0) } ?? .travel(pitch: DronePlan.defaultPitchDeg)
        }
    }

    /// 地形を読む前に、場所を緯度経度にするときに要る場所のすべて。
    public var places: Set<Place> {
        var all = Set<Place>()
        func add(_ aim: Aim) { if case .place(let place, _) = aim { all.insert(place) } }
        for step in steps {
            switch step.move {
            case .stop(let stop):
                all.insert(stop.place)
                add(stop.aim)
            case .orbit(let orbit):
                all.insert(orbit.center)
                add(orbit.aim)
            }
        }
        return all
    }
}
#endif
