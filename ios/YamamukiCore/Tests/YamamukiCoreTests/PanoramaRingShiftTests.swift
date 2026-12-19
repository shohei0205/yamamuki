// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaRingShiftTests: XCTestCase {
    private let ring = PanoramaRing(halfKm: 48, samples: 97) // 1 km おき

    /// 東へ `east`・北へ `north` km の地点の、平らに傾いた地形の標高。
    private func plane(_ east: Double, _ north: Double) -> Double { 1000 + 20 * east - 30 * north }

    /// 視点が東へ `cx`・北へ `cy` km の所にあるときの、段の点の標高。
    private func heights(_ cx: Double, _ cy: Double) -> [Float] {
        (0..<(ring.samples * ring.samples)).map { i in
            let a = Double(i % ring.samples)
            let b = Double(i / ring.samples)
            return Float(plane(cx + a * ring.stepKm - ring.halfKm, cy + ring.halfKm - b * ring.stepKm))
        }
    }

    func testShiftsValuesToTheNewViewpoint() throws {
        // 東へ 1.5 km・南へ 0.5 km 動く。
        let to = GeoMath.destination(35, 138, distanceKm: hypot(1.5, 0.5), bearingDeg: atan2(1.5, -0.5) * 180 / .pi)
        let shift = try XCTUnwrap(PanoramaRingShift.of(ring, fromLat: 35, fromLon: 138, toLat: to.lat, toLon: to.lon))
        let moved = shift.heights(heights(0, 0))
        let expected = heights(1.5, -0.5)
        let missing = Set(shift.missing)
        for i in moved.indices {
            if missing.contains(i) {
                XCTAssertTrue(moved[i].isNaN)
            } else {
                XCTAssertEqual(moved[i], expected[i], accuracy: 1, "点 \(i)")
            }
        }
        // 東の 2 列(1.5 点ずれる)と、南の 1 行(0.5 点ずれる)が前の格子の外になる。
        let n = ring.samples
        XCTAssertEqual(shift.missing.count, 2 * n + n - 2)
        XCTAssertTrue(missing.contains(n - 1) && missing.contains(n - 2) && !missing.contains(n - 3))
        XCTAssertTrue(missing.contains((n - 1) * n) && !missing.contains((n - 2) * n))
    }

    func testShiftsCoverAndKeepsNearestValueNextToMissingData() throws {
        let shift = try XCTUnwrap(PanoramaRingShift.of(ring, fromLat: 35, fromLon: 138, toLat: 35, toLon: 138))
        XCTAssertEqual(shift.missing.count, 0)
        let bytes = (0..<(ring.samples * ring.samples)).map { UInt8($0 % 256) }
        XCTAssertEqual(shift.bytes(bytes), bytes)
        var old = heights(0, 0)
        old[5] = .nan
        let same = shift.heights(old)
        XCTAssertTrue(same[5].isNaN)
        XCTAssertEqual(same[6], old[6])
    }

    func testRecalculatesFineRingsAndLongMoves() {
        // 細かい段(25 m おき)は使い回さない。
        XCTAssertNil(PanoramaRingShift.of(PanoramaRing(halfKm: 4, samples: 321), fromLat: 35, fromLon: 138, toLat: 35, toLon: 138))
        // 半径の 1 割(4.8 km)を超えて動いたら使い回さない。
        let far = GeoMath.destination(35, 138, distanceKm: 5, bearingDeg: 90)
        XCTAssertNil(PanoramaRingShift.of(ring, fromLat: 35, fromLon: 138, toLat: far.lat, toLon: far.lon))
        let near = GeoMath.destination(35, 138, distanceKm: 4, bearingDeg: 90)
        XCTAssertNotNil(PanoramaRingShift.of(ring, fromLat: 35, fromLon: 138, toLat: near.lat, toLon: near.lon))
    }
}
