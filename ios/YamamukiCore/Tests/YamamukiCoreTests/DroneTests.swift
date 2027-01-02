// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

// `swift test -Xswiftc -DPROMO_EXPORT` で動かす。
#if PROMO_EXPORT
import XCTest
@testable import YamamukiCore

final class DroneTests: XCTestCase {
    private let summit = DroneFlight.Spot(latitude: 36.342, longitude: 137.6476, groundM: 3100)

    private func plan(_ json: String) throws -> DronePlan { try DronePlan(json: Data(json.utf8)) }

    private func flight(_ json: String) throws -> DroneFlight {
        let plan = try plan(json)
        return try DroneFlight(plan, spots: Dictionary(uniqueKeysWithValues: plan.places.map { place in
            if case .point(let lat, let lon, _) = place { return (place, DroneFlight.Spot(latitude: lat, longitude: lon, groundM: 1000)) }
            return (place, summit)
        }))
    }

    private let orbit = #"{"path": [{"orbit": "槍ヶ岳", "radius": 900, "above": 300, "from": 180, "turn": 90, "seconds": 30}]}"#

    func test回り込むあいだ中心との距離と高さを保ち中心を写す() throws {
        let f = try flight(orbit)
        XCTAssertEqual(f.seconds, 30)
        let center = DroneFlight.local(summit.latitude, summit.longitude, from: (f.latitude, f.longitude))
        for t in stride(from: 0.0, through: 30, by: 0.7) {
            let c = f.camera(at: t)
            XCTAssertEqual(hypot(c.east - center.x, c.north - center.y), 900, accuracy: 3)
            XCTAssertEqual(c.altitudeM, 3400, accuracy: 0.01)
            let p = try XCTUnwrap(c.project(east: center.x, north: center.y, altitudeM: 3100, width: 1600, height: 900))
            XCTAssertEqual(p.x, 800, accuracy: 5, "\(t) 秒")
            XCTAssertEqual(p.y, 450, accuracy: 5, "\(t) 秒")
        }
        // 南側(180°)から時計回りに西側(270°)へ。
        XCTAssertEqual(Heading.delta(0, f.camera(at: 0).headingDeg), 0, accuracy: 0.2)
        XCTAssertEqual(f.camera(at: 30).headingDeg, 90, accuracy: 0.2)
    }

    func test注視点を画面の下寄りに写す() throws {
        let plain = try flight(orbit), tilted = try flight(orbit.replacingOccurrences(of: #""turn""#, with: #""tilt": 6, "turn""#))
        XCTAssertEqual(tilted.camera(at: 15).pitchDeg, plain.camera(at: 15).pitchDeg + 6, accuracy: 0.001)
        XCTAssertEqual(tilted.camera(at: 15).headingDeg, plain.camera(at: 15).headingDeg, accuracy: 0.001)
    }

    func test地点を時刻どおりに通り急に曲がらない() throws {
        let f = try flight("""
        {"path": [
          {"at": [36.30, 137.60], "altitude": 3000, "heading": 350, "pitch": 0, "fov": 60},
          {"at": [36.33, 137.60], "altitude": 3300, "heading": 20, "pitch": -20, "fov": 30, "travel": 10},
          {"at": [36.36, 137.64], "altitude": 3100, "travel": 12, "pitch": -5}
        ]}
        """)
        XCTAssertEqual(f.seconds, 22)
        let p = DroneFlight.local(36.33, 137.60, from: (f.latitude, f.longitude))
        XCTAssertEqual(f.camera(at: 10).east, p.x, accuracy: 0.1)
        XCTAssertEqual(f.camera(at: 10).north, p.y, accuracy: 0.1)
        XCTAssertEqual(f.camera(at: 10).altitudeM, 3300, accuracy: 0.1)
        // 北をまたぐ向きの変化は近い方へ回る。
        XCTAssertEqual(f.camera(at: 5).headingDeg, 5, accuracy: 0.5)
        XCTAssertEqual(f.camera(at: 0).fovDeg, 60, accuracy: 0.01)
        let step = 1.0 / 60
        var last = f.camera(at: 0), turn = 0.0
        for i in 1...Int(22 * 60) {
            let now = f.camera(at: Double(i) * step)
            let delta = Heading.delta(last.headingDeg, now.headingDeg)
            if i > 1 { XCTAssertLessThan(abs(delta - turn), 0.03, "\(Double(i) * step) 秒") }
            turn = delta
            last = now
        }
    }

    func test待ってからや真上に上がってから進むとき後戻りも急な反転もしない() throws {
        for (height, wait) in [(3000.0, 5.0), (3600, 8)] {
            let f = try flight("""
            {"path": [
              {"at": [36.30, 137.60], "altitude": 3000},
              {"at": [36.30, 137.60], "altitude": \(height), "travel": \(wait)},
              {"at": [36.35, 137.60], "altitude": \(height), "travel": 20}
            ]}
            """)
            var last = f.camera(at: 0)
            for i in 1...Int((wait + 20) * 10) {
                let now = f.camera(at: Double(i) / 10)
                XCTAssertGreaterThanOrEqual(now.north, last.north - 0.01)
                XCTAssertGreaterThanOrEqual(now.altitudeM, last.altitudeM - 0.01)
                XCTAssertEqual(Heading.delta(0, now.headingDeg), 0, accuracy: 0.5)
                last = now
            }
        }
    }

    func test途中で待つあいだに次に進む向きへゆっくり回る() throws {
        let f = try flight("""
        {"path": [
          {"at": [36.30, 137.60], "altitude": 3000},
          {"at": [36.33, 137.60], "altitude": 3000, "travel": 10},
          {"at": [36.33, 137.60], "altitude": 3000, "travel": 6},
          {"at": [36.33, 137.64], "altitude": 3000, "travel": 10}
        ]}
        """)
        XCTAssertEqual(Heading.delta(0, f.camera(at: 5).headingDeg), 0, accuracy: 0.5)
        XCTAssertEqual(f.camera(at: 13).headingDeg, 45, accuracy: 1)
        XCTAssertEqual(f.camera(at: 21).headingDeg, 90, accuracy: 0.5)
        var last = f.camera(at: 0)
        for i in 1...260 {
            let now = f.camera(at: Double(i) / 10)
            XCTAssertLessThan(abs(Heading.delta(last.headingDeg, now.headingDeg)), 3)
            last = now
        }
    }

    func testゆっくり動き出しても長さと終わりは同じ() throws {
        let plain = try flight(orbit)
        let eased = try flight(orbit.replacingOccurrences(of: #"{"path""#, with: #"{"ease": 4, "path""#))
        XCTAssertEqual(eased.seconds, 30)
        XCTAssertEqual(eased.camera(at: 30), plain.camera(at: 30))
        func moved(_ f: DroneFlight, _ a: Double, _ b: Double) -> Double {
            hypot(f.camera(at: a).east - f.camera(at: b).east, f.camera(at: a).north - f.camera(at: b).north)
        }
        XCTAssertLessThan(moved(eased, 0, 0.5), moved(plain, 0, 0.5) * 0.15)
        XCTAssertGreaterThan(moved(eased, 15, 15.5), moved(plain, 15, 15.5))
    }

    func test書き間違いを知らせる() {
        for (json, message) in [
            ("[", "JSON"), ("{}", "path"),
            (#"{"path": [{"at": "槍ヶ岳", "altitude": 3000}]}"#, "1 つだけ"),
            (#"{"path": [{"orbit": "槍ヶ岳", "raduis": 900}]}"#, "知らない項目です: raduis"),
            (#"{"path": [{"orbit": "槍ヶ岳", "above": 1, "from": 0, "turn": 90, "seconds": 5}]}"#, "radius を書いて"),
            (#"{"path": [{"at": "槍ヶ岳", "altitude": 1, "above": 1}, {}]}"#, "どちらか一方"),
            (#"{"path": [{"at": "槍ヶ岳", "above": 1}, {"at": "槍ヶ岳", "above": 1}]}"#, "travel を書いて"),
            (#"{"path": [{"at": [360, 1], "above": 1}]}"#, "[緯度, 経度]"),
            (#"{"path": [{"at": "槍ヶ岳", "above": true}]}"#, "数値で"),
            (#"{"path": [{"at": "槍ヶ岳", "above": 1, "tilt": 5}]}"#, "tilt は"),
        ] {
            XCTAssertThrowsError(try plan(json)) { XCTAssertTrue("\($0)".contains(message), "\($0)") }
        }
    }

    /// 中心が 2,000m の円すい形の山。
    private func cone(_ halfKm: Double = 1) -> DroneTerrain {
        let rings = DroneTerrain.rings(halfKm: halfKm)
        return DroneTerrain(rings: rings, heights: rings.map { ring in
            (0..<(ring.samples * ring.samples)).map { i in
                let e = Double(i % ring.samples) * ring.stepKm - ring.halfKm, n = ring.halfKm - Double(i / ring.samples) * ring.stepKm
                return Float(max(0, 2000 - hypot(e, n) * 150))
            }
        })
    }

    func test段の境目がそろい三角形がすき間なく覆う() {
        for half in [0.3, 1, 17, 48, 80] {
            let rings = DroneTerrain.rings(halfKm: half)
            for (a, b) in zip(rings, rings.dropFirst()) {
                XCTAssertGreaterThan(b.halfKm, a.halfKm)
                let cells = (b.halfKm - a.halfKm) / b.stepKm
                XCTAssertEqual(cells, cells.rounded(), accuracy: 1e-6, "\(half)")
            }
            XCTAssertGreaterThanOrEqual(rings[0].halfKm, half + 6)
            XCTAssertLessThan(rings[0].samples, 2200)
        }
        let terrain = cone()
        let rings = terrain.grid.rings
        for k in rings.indices.dropFirst() {
            let n = rings[k].samples - 1, hole = Int((rings[k - 1].halfKm * 2 / rings[k].stepKm).rounded())
            XCTAssertEqual(terrain.triangles(k).count, (n * n - hole * hole) * 6)
        }
        // 内側の段の端は、外側の段の直線の上にある。
        let inner = rings[0], outer = rings[1]
        let ratio = Int((outer.stepKm / inner.stepKm).rounded())
        let h = terrain.heights(0)
        for a in stride(from: 0, to: inner.samples - ratio, by: ratio) {
            XCTAssertEqual(h[a + ratio / 2], (h[a] + h[a + ratio]) / 2, accuracy: 20)
            XCTAssertEqual(h[a + 1], h[a] + (h[a + ratio] - h[a]) / Float(ratio), accuracy: 0.01)
        }
    }

    func test手前の山に隠れた地点は見えない() {
        let terrain = cone()
        let behind = SIMD3(0.0, 8000.0, terrain.groundM(east: 0, north: 8000))
        func camera(_ altitude: Double) -> DroneCamera {
            DroneCamera(east: 0, north: -4000, altitudeM: altitude, headingDeg: 0, pitchDeg: 0, fovDeg: 60)
        }
        XCTAssertFalse(terrain.isVisible(behind, from: camera(1700)))
        XCTAssertTrue(terrain.isVisible(behind, from: camera(6000)))
        XCTAssertTrue(terrain.isVisible(SIMD3(0, 0, 2000), from: camera(1700)))
        XCTAssertEqual(terrain.summit(east: 50, north: -40).z, 2000, accuracy: 5)
        XCTAssertGreaterThan(terrain.reliefM(SIMD3(0, 0, 2000)), 200)
    }
}
#endif
