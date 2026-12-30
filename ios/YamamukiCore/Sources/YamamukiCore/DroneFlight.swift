// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if PROMO_EXPORT
import Foundation

/// 空撮のカメラ。位置は、飛ぶ範囲の中心(`DroneFlight.latitude`・`longitude`)から東・北へ何 m かと標高(m)。
public struct DroneCamera: Equatable, Sendable {
    public var east, north, altitudeM: Double
    /// 真北から時計回りの方位(°)と、水平から上向きの角度(°)。
    public var headingDeg, pitchDeg: Double
    /// 画面の幅に入る角度(°)。
    public var fovDeg: Double

    public init(east: Double, north: Double, altitudeM: Double, headingDeg: Double, pitchDeg: Double, fovDeg: Double) {
        self.east = east
        self.north = north
        self.altitudeM = altitudeM
        self.headingDeg = headingDeg
        self.pitchDeg = pitchDeg
        self.fovDeg = fovDeg
    }

    /// 距離(m)の 2 乗に掛けると、地球の丸みと光の屈折で下がって見える高さ(m)になる。眺望と同じ(`GeoMath.dropM`)。
    public static let dropPerM2 = GeoMath.dropM(1)

    /// カメラの前・右・上の向き(東、北、上)。
    public var axes: (forward: SIMD3<Double>, right: SIMD3<Double>, up: SIMD3<Double>) {
        let h = radians(headingDeg), p = radians(pitchDeg)
        return (SIMD3(sin(h) * cos(p), cos(h) * cos(p), sin(p)), SIMD3(cos(h), -sin(h), 0), SIMD3(-sin(h) * sin(p), -cos(h) * sin(p), cos(p)))
    }

    /// カメラから見た地点の位置(東、北、上。m)。
    public func relative(east e: Double, north n: Double, altitudeM z: Double) -> SIMD3<Double> {
        let x = e - east, y = n - north
        return SIMD3(x, y, z - altitudeM - (x * x + y * y) * Self.dropPerM2)
    }

    /// 地点が写る画面の位置(左上が原点。単位は `width`・`height` と同じ)。カメラの後ろなら nil。
    public func project(east e: Double, north n: Double, altitudeM z: Double, width: Double, height: Double) -> (x: Double, y: Double)? {
        let v = relative(east: e, north: n, altitudeM: z)
        let a = axes
        let depth = (v * a.forward).sum()
        guard depth > 1 else { return nil }
        let scale = width / 2 / tan(radians(fovDeg / 2)) / depth
        return (width / 2 + (v * a.right).sum() * scale, height / 2 - (v * a.up).sum() * scale)
    }
}

/// `DronePlan` の動きを、なめらかにつないだもの。時刻からカメラの位置と向きを求める。
public struct DroneFlight: Sendable {
    /// 場所の緯度経度と、地面の標高(m)。
    public struct Spot: Equatable, Sendable {
        public let latitude, longitude, groundM: Double
        public init(latitude: Double, longitude: Double, groundM: Double) {
            self.latitude = latitude
            self.longitude = longitude
            self.groundM = groundM
        }
    }

    private enum Aim {
        case target(SIMD3<Double>, Double)
        case heading(Double, Double)
        case travel(Double)
    }

    /// 通る点。
    private struct Key {
        var time: Double
        var position: SIMD3<Double>
        var aim: Aim
        var fov: Double
        var velocity = SIMD3<Double>()
    }

    /// 飛ぶ範囲の中心。
    public let latitude, longitude: Double
    /// 動画の長さ(秒)。
    public let seconds: Double
    /// 中心から、飛ぶ範囲の東西南北の端まで(km)。
    public let halfKm: Double
    private let keys: [Key]
    private let ease: Double

    /// 回り込む動きを区切る角度(°)。
    private static let orbitStepDeg = 5.0
    /// 向きとズームの変わり目をならす幅(秒)。
    private static let smoothSeconds = 1.5

    /// `spots` には `plan.places` のすべての場所を渡す。
    public init(_ plan: DronePlan, spots: [DronePlan.Place: Spot]) throws {
        func spot(_ place: DronePlan.Place) throws -> Spot {
            guard let spot = spots[place] else { throw DronePlan.Failure("場所が分かりません: \(place)") }
            return spot
        }
        func altitude(_ height: DronePlan.Height, _ groundM: Double) -> Double {
            switch height {
            case .altitude(let m): return m
            case .above(let m): return groundM + m
            }
        }
        typealias Raw = (time: Double, latitude: Double, longitude: Double, altitude: Double, aim: DronePlan.Aim, fov: Double)
        var raw: [Raw] = []
        var time = 0.0
        for step in plan.steps {
            time += step.travelSeconds
            switch step.move {
            case .stop(let stop):
                let at = try spot(stop.place)
                raw.append((time, at.latitude, at.longitude, altitude(stop.height, at.groundM), stop.aim, stop.fovDeg))
            case .orbit(let orbit):
                let center = try spot(orbit.center)
                let count = max(4, Int((abs(orbit.turnDeg) / Self.orbitStepDeg).rounded(.up)))
                let z0 = altitude(orbit.height.start, center.groundM), z1 = altitude(orbit.height.end, center.groundM)
                for i in 0...count {
                    let t = Double(i) / Double(count)
                    func mix(_ a: Double, _ b: Double) -> Double { a + (b - a) * t }
                    let at = GeoMath.destination(center.latitude, center.longitude,
                                                 distanceKm: mix(orbit.radiusM.start, orbit.radiusM.end) / 1000,
                                                 bearingDeg: orbit.fromDeg + orbit.turnDeg * t)
                    raw.append((time + orbit.seconds * t, at.lat, at.lon, mix(z0, z1), orbit.aim,
                                orbit.fovDeg.start * pow(orbit.fovDeg.end / orbit.fovDeg.start, t)))
                }
                time += orbit.seconds
            }
        }
        // 飛ぶ範囲の中心を、最初の地点から見た東西南北の範囲から決める。
        let first = raw[0]
        let around = raw.map { Self.local($0.latitude, $0.longitude, from: (first.latitude, first.longitude)) }
        func middle(_ v: [Double]) -> (center: Double, half: Double) { ((v.min()! + v.max()!) / 2, (v.max()! - v.min()!) / 2) }
        let e = middle(around.map(\.x)), n = middle(around.map(\.y))
        let origin = GeoMath.destination(first.latitude, first.longitude, distanceKm: hypot(e.center, n.center) / 1000,
                                         bearingDeg: degrees(atan2(e.center, n.center)))
        latitude = origin.lat
        longitude = origin.lon
        halfKm = max(e.half, n.half) / 1000
        seconds = time
        ease = min(plan.easeSeconds, time / 2)
        var keys = try raw.map { r -> Key in
            let p = Self.local(r.latitude, r.longitude, from: origin)
            let aim: Aim
            switch r.aim {
            case .place(let place, let tilt):
                let target = try spot(place)
                let q = Self.local(target.latitude, target.longitude, from: origin)
                var z = target.groundM
                if case .point(_, _, let given?) = place { z = given }
                aim = .target(SIMD3(q.x, q.y, z), tilt)
            case .heading(let heading, let pitch): aim = .heading(heading, pitch)
            case .travel(let pitch): aim = .travel(pitch)
            }
            return Key(time: r.time, position: SIMD3(p.x, p.y, r.altitude), aim: aim, fov: r.fov)
        }
        // 前後の点から、点を通るときの速さを決める(時刻の間隔がそろわない Catmull-Rom)。
        let slopes = zip(keys, keys.dropFirst()).map { ($1.position - $0.position) / ($1.time - $0.time) }
        for i in keys.indices.dropFirst().dropLast() {
            let h0 = keys[i].time - keys[i - 1].time, h1 = keys[i + 1].time - keys[i].time
            var v = (slopes[i - 1] * h1 + slopes[i] * h0) / (h0 + h1)
            // 前後のどちらかで動かない(その場で待つ・真上に上がる)なら、行き過ぎや後戻りをしないよう、いったん止まる。高さも同じ。
            if !Self.moves(keys[i - 1], keys[i]) || !Self.moves(keys[i], keys[i + 1]) {
                v.x = 0
                v.y = 0
            }
            if min(abs(slopes[i - 1].z), abs(slopes[i].z)) < 1e-6 { v.z = 0 }
            keys[i].velocity = v
        }
        let last = keys.count - 1
        keys[0].velocity = last == 1 ? slopes[0] : slopes[0] * 1.5 - keys[1].velocity * 0.5
        keys[last].velocity = last == 1 ? slopes[0] : slopes[last - 1] * 1.5 - keys[last - 1].velocity * 0.5
        self.keys = keys
    }

    /// 2 つの地点のあいだで、横へ動くか。緯度経度からの計算の誤差は、動いたとみなさない。
    private static func moves(_ a: Key, _ b: Key) -> Bool {
        hypot(b.position.x - a.position.x, b.position.y - a.position.y) > 0.01
    }

    /// 地点 `from` から見た、東・北への距離(m)。`TerrainPanorama.ringPoints` の逆の計算。
    public static func local(_ latitude: Double, _ longitude: Double, from: (lat: Double, lon: Double)) -> SIMD2<Double> {
        let d = GeoMath.distanceKm(from.lat, from.lon, latitude, longitude) * 1000
        let b = radians(GeoMath.bearingDeg(from.lat, from.lon, latitude, longitude))
        return SIMD2(d * sin(b), d * cos(b))
    }

    /// `time` 秒のカメラ。範囲の外の時刻では、始めと終わりのカメラを返す。
    public func camera(at time: Double) -> DroneCamera {
        let t = eased(min(max(time, 0), seconds))
        let here = place(t)
        // 向きとズームの変わり目の角を、前後の平均でならす。始めと終わりでは、前後の幅がそろうように狭める。
        let width = min(Self.smoothSeconds, t, seconds - t)
        let base = look(here, t)
        var heading = 0.0, pitch = 0.0, zoom = 0.0, total = 0.0
        for i in -8...8 {
            let x = Double(i) / 9
            let weight = (1 - x * x) * (1 - x * x)
            let near = t + x * width
            let seen = i == 0 ? base : look(place(near), near)
            heading += Heading.delta(base.heading, seen.heading) * weight
            pitch += seen.pitch * weight
            zoom += log(seen.fov) * weight
            total += weight
        }
        return DroneCamera(east: here.position.x, north: here.position.y, altitudeM: here.position.z,
                           headingDeg: Heading.normalize(base.heading + heading / total), pitchDeg: pitch / total, fovDeg: exp(zoom / total))
    }

    /// 始めと終わりをゆっくりにした時刻。全体の長さは変えず、そのぶん途中を速くする。
    private func eased(_ t: Double) -> Double {
        guard ease > 0 else { return t }
        let speed = seconds / (seconds - ease)
        if t < ease { return speed * t * t / (2 * ease) }
        if t > seconds - ease { return seconds - speed * (seconds - t) * (seconds - t) / (2 * ease) }
        return speed * (t - ease / 2)
    }

    private func place(_ t: Double) -> (position: SIMD3<Double>, velocity: SIMD3<Double>, index: Int, ratio: Double) {
        let i = min(max((keys.firstIndex { $0.time > t } ?? keys.count) - 1, 0), keys.count - 2)
        return place(i, (t - keys[i].time) / (keys[i + 1].time - keys[i].time))
    }

    /// `i` 番目の地点から次の地点までの、割合 `u` の所。
    private func place(_ i: Int, _ u: Double) -> (position: SIMD3<Double>, velocity: SIMD3<Double>, index: Int, ratio: Double) {
        let a = keys[i], b = keys[i + 1]
        let h = b.time - a.time
        let u2 = u * u, u3 = u2 * u
        // 3 次のエルミート補間と、その時刻での速さ。
        let far = 3 * u2 - 2 * u3, leave = u3 - 2 * u2 + u, arrive = u3 - u2
        var p = a.position + (b.position - a.position) * far
        p += a.velocity * (leave * h)
        p += b.velocity * (arrive * h)
        let leaveSpeed = 3 * u2 - 4 * u + 1, arriveSpeed = 3 * u2 - 2 * u
        var v = (b.position - a.position) * ((6 * u - 6 * u2) / h)
        v += a.velocity * leaveSpeed
        v += b.velocity * arriveSpeed
        return (p, v, i, u)
    }

    /// 進む方位。横へ動いていないあいだは、前に進んでいた方位から次に進む方位へ、ゆっくり回る。
    private func travelHeading(_ at: (position: SIMD3<Double>, velocity: SIMD3<Double>, index: Int, ratio: Double), _ t: Double) -> Double {
        func heading(_ v: SIMD3<Double>) -> Double { degrees(atan2(v.x, v.y)) }
        if hypot(at.velocity.x, at.velocity.y) > 0.01 { return heading(at.velocity) }
        // 動き出す直前と止まる直前は、速さがほぼ 0 で方位が決まらないので、少し内側の方位を使う。
        func leaving(_ i: Int) -> Double { heading(place(i, 0.001).velocity) }
        func arriving(_ i: Int) -> Double { heading(place(i, 0.999).velocity) }
        func moves(_ i: Int) -> Bool { Self.moves(keys[i], keys[i + 1]) }
        if moves(at.index) { return at.ratio < 0.5 ? leaving(at.index) : arriving(at.index) }
        let before = (0..<at.index).last(where: moves), after = (at.index..<keys.count - 1).first(where: moves)
        guard let before else { return after.map(leaving) ?? 0 }
        guard let after else { return arriving(before) }
        let start = keys[before + 1].time, u = (t - start) / (keys[after].time - start)
        return arriving(before) + Heading.delta(arriving(before), leaving(after)) * u * u * (3 - 2 * u)
    }

    private func look(_ at: (position: SIMD3<Double>, velocity: SIMD3<Double>, index: Int, ratio: Double), _ t: Double)
        -> (heading: Double, pitch: Double, fov: Double) {
        func direction(_ aim: Aim) -> (heading: Double, pitch: Double) {
            switch aim {
            case .heading(let heading, let pitch): return (heading, pitch)
            case .travel(let pitch): return (travelHeading(at, t), pitch)
            case .target(let target, let tilt):
                let d = target - at.position
                let flat = hypot(d.x, d.y)
                return (degrees(atan2(d.x, d.y)), degrees(atan2(d.z - GeoMath.dropM(flat), flat)) + tilt)
            }
        }
        let a = keys[at.index], b = keys[at.index + 1]
        let from = direction(a.aim), to = direction(b.aim)
        return (from.heading + Heading.delta(from.heading, to.heading) * at.ratio, from.pitch + (to.pitch - from.pitch) * at.ratio,
                a.fov * pow(b.fov / a.fov, at.ratio))
    }
}
#endif
