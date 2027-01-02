// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class DroneLabelsTests: XCTestCase {
    private func cone() -> DroneTerrain {
        // 中心に高さ 2,000 m の円すいの山。
        let ring = PanoramaRing(halfKm: 10, samples: 201)
        let heights = (0..<201 * 201).map { i -> Float in
            let x = Double(i % 201 - 100) * 100, y = Double(100 - i / 201) * 100
            return Float(max(500, 2000 - hypot(x, y)))
        }
        return DroneTerrain(rings: [ring], heights: [heights])
    }

    func test隠れた山には札を出さず近い候補だけを調べる() {
        let terrain = cone()
        func mountain(_ id: String, north: Double) -> Mountain {
            let at = GeoMath.destination(36, 138, distanceKm: abs(north) / 1000, bearingDeg: north < 0 ? 180 : 0)
            return Mountain(id: id, name: id, latitude: at.lat, longitude: at.lon, elevationM: 1000)
        }
        let peaks = DronePeaks([mountain("中心", north: 0), mountain("裏", north: 6000), mountain("範囲の外", north: 30000)], terrain: terrain,
                               latitude: 36, longitude: 138)
        XCTAssertEqual(Set(peaks.peaks.map(\.mountain.id)), ["中心", "裏"])
        func seen(_ altitude: Double) -> [String: Bool] {
            let camera = DroneCamera(east: 0, north: -6000, altitudeM: altitude, headingDeg: 0, pitchDeg: 0, fovDeg: 60)
            let spots = peaks.spots(camera, width: 400, height: 800, time: altitude, labels: DroneLabels(.live))
            return Dictionary(uniqueKeysWithValues: spots.map { (peaks.peaks[$0.peak].mountain.id, $0.visible) })
        }
        XCTAssertEqual(seen(1700), ["中心": true, "裏": false])
        XCTAssertEqual(seen(5000), ["中心": true, "裏": true])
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
