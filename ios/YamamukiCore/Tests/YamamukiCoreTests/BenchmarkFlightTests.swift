// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class BenchmarkFlightTests: XCTestCase {
    private let portrait = 0.46

    func test始まりは見ていた方位を向き終わりが始まりにつながる() {
        let f = BenchmarkFlight(headingDeg: 30) { _, _ in 1000 }
        let start = f.camera(at: 0, aspect: portrait), end = f.camera(at: BenchmarkFlight.seconds - 1e-6, aspect: portrait)
        XCTAssertEqual(start.headingDeg, 30, accuracy: 0.01)
        XCTAssertEqual(hypot(start.east, start.north), BenchmarkFlight.farM, accuracy: 0.01)
        XCTAssertEqual(start.altitudeM, 1000 + BenchmarkFlight.farAboveM, accuracy: 0.01)
        XCTAssertEqual(end.east, start.east, accuracy: 0.1)
        XCTAssertEqual(end.north, start.north, accuracy: 0.1)
        XCTAssertEqual(Heading.delta(end.headingDeg, start.headingDeg), 0, accuracy: 0.01)
        XCTAssertEqual(f.camera(at: 75, aspect: portrait).east, f.camera(at: 15, aspect: portrait).east, accuracy: 0.01)
        let near = f.camera(at: BenchmarkFlight.seconds / 2, aspect: portrait)
        XCTAssertEqual(hypot(near.east, near.north), BenchmarkFlight.nearM, accuracy: 0.01)
    }

    func test縦長でも横長でも中心と地平線を写す() {
        let f = BenchmarkFlight(headingDeg: 0) { _, _ in 500 }
        for (width, height) in [(400.0, 870.0), (870, 400)] {
            for t in stride(from: 0.0, to: BenchmarkFlight.seconds, by: 0.5) {
                let c = f.camera(at: t, aspect: width / height)
                let p = c.project(east: 0, north: 0, altitudeM: 500, width: width, height: height)!
                XCTAssertEqual(p.x, width / 2, accuracy: 0.5)
                XCTAssertGreaterThan(p.y, height / 2, "\(t) 秒")
                XCTAssertLessThan(p.y, height, "\(t) 秒")
                let halfHeight = degrees(atan(tan(radians(c.fovDeg / 2)) * height / width))
                XCTAssertLessThan(-c.pitchDeg, halfHeight, "\(t) 秒")
            }
        }
    }

    func testまわりの山より高く飛び中心が隠れない() {
        // 谷底の地点を、2 km 先から高さ 2,000 m の壁が囲む。
        func ground(_ e: Double, _ n: Double) -> Double { hypot(e, n) < 2000 ? 1500 : 3500 }
        let f = BenchmarkFlight(headingDeg: 0, groundM: ground)
        XCTAssertGreaterThan(f.liftM, 0)
        for i in 0..<360 {
            let c = f.camera(at: Double(i) / 6, aspect: portrait)
            XCTAssertGreaterThanOrEqual(c.altitudeM - ground(c.east, c.north), BenchmarkFlight.clearanceM - 1)
            for k in 4...10 {
                let s = Double(k) / 10
                XCTAssertGreaterThan(1500 + (c.altitudeM - 1500) * s, ground(c.east * s, c.north * s))
            }
        }
        XCTAssertEqual(BenchmarkFlight(headingDeg: 0) { _, _ in 0 }.liftM, 0)
    }

    func testどの向きへ回しても距離と高さを保ち山にぶつからない() {
        // 北東だけに高い山がある。
        func ground(_ e: Double, _ n: Double) -> Double { e > 1000 && n > 1000 ? 4000 : 1000 }
        let f = BenchmarkFlight(headingDeg: 0, groundM: ground)
        for time in [0.0, 12, 30] {
            let base = f.camera(at: time, aspect: portrait)
            for turn in stride(from: 0.0, to: 360, by: 5) {
                let c = f.camera(at: time, aspect: portrait, turnDeg: turn)
                XCTAssertEqual(hypot(c.east, c.north), hypot(base.east, base.north), accuracy: 0.01)
                XCTAssertEqual(c.altitudeM, base.altitudeM, accuracy: 0.01)
                XCTAssertEqual(Heading.delta(Heading.normalize(base.headingDeg + turn), c.headingDeg), 0, accuracy: 0.01)
                XCTAssertGreaterThanOrEqual(c.altitudeM - ground(c.east, c.north), BenchmarkFlight.clearanceM - 1)
            }
        }
    }

    func testスワイプで飛行を止めて回り離すと滑って止まりタップで続ける() {
        var p = BenchmarkPilot()
        let fov = BenchmarkFlight.fovDeg(aspect: portrait)
        p.advance(2)
        XCTAssertEqual(p.time, 2)
        // 右へ幅の半分動かすと、画面に入る角度の半分だけ左を向く。
        p.drag(fraction: 0.5, aspect: portrait)
        XCTAssertEqual(p.turnDeg, -fov / 2, accuracy: 1e-9)
        let released = p.turnDeg
        p.release(fractionPerSecond: -1, aspect: portrait)
        for _ in 0..<600 { p.advance(1 / 120) }
        XCTAssertEqual(p.time, 2)
        XCTAssertEqual(p.turnDeg, released + fov * BenchmarkPilot.glideSeconds, accuracy: 0.2)
        let stopped = p.turnDeg
        p.advance(1)
        XCTAssertEqual(p.turnDeg, stopped)
        p.toggle()
        p.advance(1)
        XCTAssertEqual(p.time, 3)
        XCTAssertEqual(p.turnDeg, stopped)
        p.toggle()
        p.advance(1)
        XCTAssertEqual(p.time, 3)
    }

    private func rings() -> [PanoramaRing] { [PanoramaRing(halfKm: 1, samples: 21), PanoramaRing(halfKm: 3, samples: 21)] }

    func test段の境目が外側の点に載らなくてもすき間なく覆う() {
        let rings = rings()
        let t = DroneTerrain(rings: rings, heights: rings.map { [Float](repeating: 100, count: $0.samples * $0.samples) })
        // 内側の段の外で、外側の段の三角形が覆う面積。
        let ids = t.triangles(1)
        XCTAssertEqual(ids.count % 3, 0)
        XCTAssertEqual(t.triangles(0).count, 20 * 20 * 6)
        // 300 m おきの四角形のうち、半径 1 km に全体が入る 6 × 6 だけを除く。
        XCTAssertEqual(ids.count, (20 * 20 - 6 * 6) * 6)
    }

    func test段の端の高さを外側の段にそろえ標高の無い所は0mにする() {
        let rings = [PanoramaRing(halfKm: 2, samples: 41), PanoramaRing(halfKm: 4, samples: 41)]
        var inner = [Float](repeating: 500, count: 41 * 41)
        inner[20 * 41 + 20] = .nan
        let t = DroneTerrain(rings: rings, heights: [inner, [Float](repeating: 100, count: 41 * 41)])
        XCTAssertEqual(t.heights(0)[0], 100)
        XCTAssertEqual(t.heights(0)[20 * 41], 100)
        XCTAssertEqual(t.heights(0)[20 * 41 + 8], 300, accuracy: 0.01)
        XCTAssertEqual(t.heights(0)[20 * 41 + 17], 500)
        XCTAssertEqual(t.heights(0)[20 * 41 + 20], 0)
    }

    func test計測の平均と下位1パーセントを出し始めの1秒と中断は数えない() throws {
        var m = FrameMeter()
        XCTAssertNil(m.take())
        for _ in 0..<10 { m.add(interval: 0.1, cpuMs: 4) }
        m.addGpu(ms: 20)
        var s = try XCTUnwrap(m.take())
        XCTAssertEqual(s.fps, 10, accuracy: 0.01)
        XCTAssertEqual(s.cpuMs, 4, accuracy: 0.01)
        XCTAssertEqual(try XCTUnwrap(s.gpuPercent), 20, accuracy: 0.01)
        m.add(interval: 30, cpuMs: 1)
        for i in 0..<200 { m.add(interval: i % 50 == 0 ? 0.05 : 0.01, cpuMs: 2) }
        s = try XCTUnwrap(m.take())
        XCTAssertEqual(s.averageFps, 200 / (196 * 0.01 + 4 * 0.05), accuracy: 0.5)
        XCTAssertEqual(s.lowFps, 20, accuracy: 0.1)
        XCTAssertEqual(s.worstMs, 50, accuracy: 0.01)
        XCTAssertNil(s.gpuMs)
        XCTAssertNil(s.gpuPercent)
        XCTAssertNil(m.take())
    }
}
