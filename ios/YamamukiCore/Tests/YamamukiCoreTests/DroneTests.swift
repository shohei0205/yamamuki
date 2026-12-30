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

    func test札は山頂の真上に重ならずに出し点滅させない() {
        func c(_ id: String, _ x: Double, _ y: Double, _ priority: Double) -> DroneLabels.Candidate {
            .init(id: id, x: x, y: y, width: 60, height: 18, priority: priority)
        }
        let labels = DroneLabels()
        func update(_ time: Double, _ candidates: [DroneLabels.Candidate]) -> [String: DroneLabels.Shown] {
            let corner = PanoramaLabels.Area(left: 0, top: 340, right: 200, bottom: 400)
            let shown = labels.update(time: time, candidates: candidates, width: 700, height: 400, maxCount: 3, avoid: [corner])
            return Dictionary(uniqueKeysWithValues: shown.map { (candidates[$0.index].id, $0) })
        }
        // 上端に近い山(d)と、左下の札に隠れる山(e)は出さない。隣の山は 1 段上げる。
        let first = update(0, [c("a", 300, 200, 3), c("b", 330, 200, 2), c("d", 500, 15, 9), c("e", 100, 370, 9)])
        XCTAssertEqual(Set(first.keys), ["a", "b"])
        XCTAssertEqual(first["a"], .init(index: 0, bottom: 190, alpha: 1))
        XCTAssertLessThanOrEqual(first["b"]!.bottom, 200 - 10 - 18 - 5 + 1)
        // 順が少し入れ替わっても、札の位置は変えない。
        let second = update(0.1, [c("a", 300, 200, 3), c("b", 330, 200, 3.5)])
        XCTAssertEqual(second["a"]!.bottom, 190)
        XCTAssertEqual(second["b"]!.bottom, first["b"]!.bottom)
        // 山頂が画面の上端に寄って置けなくなった札は、薄くなって消え、戻ったらすぐに出し直す。
        var third = update(0.2, [c("a", 300, 20, 3)])
        XCTAssertEqual(third["a"]!.alpha, 0.75, accuracy: 0.01)
        for i in 3...8 { third = update(Double(i) / 10, [c("a", 300, 20, 3)]) }
        XCTAssertTrue(third.isEmpty)
        _ = update(1, [c("a", 300, 200, 3)])
        XCTAssertEqual(update(1.1, [c("a", 300, 200, 3)]).count, 1)
    }

    func test出したばかりの札は後から来た山に枠を譲らない() {
        let labels = DroneLabels()
        func shown(_ time: Double, _ ids: [(String, Double)]) -> Set<String> {
            let c = ids.enumerated().map {
                DroneLabels.Candidate(id: $1.0, x: 100 + 100 * Double($0), y: 200, width: 60, height: 18, priority: $1.1)
            }
            return Set(labels.update(time: time, candidates: c, width: 700, height: 400, maxCount: 2, avoid: []).map { c[$0.index].id })
        }
        XCTAssertEqual(shown(0, [("a", 3), ("b", 2)]), ["a", "b"])
        _ = shown(0.5, [("a", 3), ("b", 2), ("c", 9)])
        XCTAssertEqual(shown(3, [("a", 3), ("b", 2), ("c", 9)]), ["a", "b"])
        // 4 秒たったら、優先の低い札から譲る。
        _ = shown(4.1, [("a", 3), ("b", 2), ("c", 9)])
        XCTAssertEqual(shown(4.6, [("a", 3), ("b", 2), ("c", 9)]), ["a", "c"])
        // 譲った札は、枠が空いても、しばらく出し直さない。
        XCTAssertEqual(shown(5, [("a", 3), ("b", 2)]), ["a"])
        XCTAssertEqual(shown(9, [("a", 3), ("b", 2)]), ["a", "b"])
        // ずっと目立つ山には、4 秒たつ前でも場所を空ける。出したばかりの b より、前からある a が先に譲る。
        _ = shown(9.5, [("a", 3), ("b", 2), ("d", 30)])
        _ = shown(10.5, [("a", 3), ("b", 2), ("d", 30)])
        XCTAssertEqual(shown(11, [("a", 3), ("b", 2), ("d", 30)]), ["b", "d"])
    }

    func test場所を譲る札が消えきってから新しい札を出す() {
        let labels = DroneLabels()
        func shown(_ time: Double, _ strong: Bool) -> Set<String> {
            var c = [DroneLabels.Candidate(id: "a", x: 300, y: 40, width: 60, height: 18, priority: 1)]
            if strong { c.append(.init(id: "b", x: 320, y: 40, width: 60, height: 18, priority: 20)) }
            return Set(labels.update(time: time, candidates: c, width: 700, height: 400, maxCount: 3, avoid: []).map { c[$0.index].id })
        }
        XCTAssertEqual(shown(0, false), ["a"])
        for i in 1...30 {
            let now = shown(Double(i) / 10, true)
            XCTAssertLessThanOrEqual(now.count, 1, "\(Double(i) / 10) 秒")
            if i == 12 { XCTAssertFalse(labels.isShown("a")); XCTAssertTrue(labels.isDrawn("a")) }
        }
        XCTAssertEqual(shown(3.1, true), ["b"])
    }

    func testまもなく画面から出る山の札は新しく出さない() {
        let labels = DroneLabels()
        func shown(_ time: Double, _ x: Double) -> Bool {
            let c = DroneLabels.Candidate(id: "a", x: x, y: 200, width: 60, height: 18, priority: 1)
            return !labels.update(time: time, candidates: [c], width: 700, height: 400, maxCount: 3, avoid: []).isEmpty
        }
        _ = labels.update(time: 0, candidates: [], width: 700, height: 400, maxCount: 3, avoid: [])
        // 左へ毎秒 200 で動くと、1 秒ほどで左端にかかる。
        for i in 1...12 { XCTAssertFalse(shown(Double(i) / 10, 440 - 20 * Double(i))) }
        // 止まれば出す。
        XCTAssertTrue(shown(1.3, 200))
    }

    func test見え隠れする山の札は点滅しない() {
        let labels = DroneLabels()
        func shown(_ time: Double, _ visible: Bool) -> Bool {
            let c = DroneLabels.Candidate(id: "a", x: 300, y: 200, width: 60, height: 18, priority: 1, visible: visible)
            return !labels.update(time: time, candidates: [c], width: 700, height: 400, maxCount: 3, avoid: []).isEmpty
        }
        XCTAssertFalse(shown(0, false))
        // 続けて見えるまでは出さない。
        XCTAssertFalse(shown(0.1, true))
        XCTAssertFalse(shown(0.5, false))
        XCTAssertFalse(shown(0.6, true))
        XCTAssertFalse(shown(1.5, true))
        XCTAssertFalse(labels.isShown("a"))
        XCTAssertTrue(shown(1.7, true))
        XCTAssertTrue(labels.isShown("a"))
        // 少し隠れても残し、長く隠れたら消す。
        XCTAssertTrue(shown(3.0, false))
        XCTAssertTrue(shown(3.1, true))
        XCTAssertTrue(shown(4.5, false))
        XCTAssertTrue(labels.isShown("a"))
        for i in 47...56 { _ = shown(Double(i) / 10, false) }
        XCTAssertFalse(labels.isShown("a"))
        XCTAssertFalse(shown(5.7, false))
    }
}
#endif
