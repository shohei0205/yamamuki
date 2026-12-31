// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class MapPullTests: XCTestCase {
    func testStopsAtOuterEdgesAndSlidesAlongExcludedTiles() {
        let from = MapCenter(35, 140)
        XCTAssertEqual(MapCenter(20, 154), sampleCoverage.bounded(from, MapCenter(19, 156)))
        XCTAssertEqual(MapCenter(46, 141), sampleCoverage.bounded(from, MapCenter(48, 141)))
        XCTAssertEqual(MapCenter(25, 122), sampleCoverage.bounded(MapCenter(25, 124), MapCenter(25, 121)))
        XCTAssertEqual(MapCenter(36, 131), sampleCoverage.bounded(MapCenter(37.5, 132), MapCenter(36, 130)))
        let north = sampleCoverage.bounded(from, MapCenter(46, 143))
        XCTAssertEqual(45.4, north.latitude)
        XCTAssertTrue(sampleCoverage.contains(north))
        XCTAssertEqual(from, sampleCoverage.bounded(MapCenter(50, 140), from))
    }

    func testDiagonalPullUsesOneFifthOfShortSideInEitherOrientation() {
        let origin = PlanOffset(x: 0, y: 0)
        let pull = MapPull(3e9, 4e9)
        let portrait = pull.shift(origin, width: 900, height: 1400)
        XCTAssertEqual(portrait, pull.shift(origin, width: 1400, height: 900))
        XCTAssertEqual(108, portrait.x, accuracy: 0.001)
        XCTAssertEqual(144, portrait.y, accuracy: 0.001)
        XCTAssertEqual(origin, pull.shift(origin, width: 0, height: 900))
    }

    func testRotatedPullResistsAndReverses() {
        let edge = sampleCoverage.bounded(MapCenter(35, 141), MapCenter(49, 141), scroll: true)
        XCTAssertGreaterThan(edge.latitude, 46)
        let target = PanGeometry.pan(edge, viewport: edge, dx: 100, dy: 0, scale: 2, heading: 90)
        let (center, pull) = MapPull().constrain(edge, from: edge, target: target, scale: 2, heading: 90, coverage: sampleCoverage)
        XCTAssertEqual(edge.latitude, center.latitude, accuracy: 1e-8)
        XCTAssertEqual(100, pull.x, accuracy: 1e-6)
        let shift = pull.shift(PlanOffset(x: 0, y: 0), width: 400, height: 800)
        XCTAssertTrue(shift.x > 0 && shift.x < 80)
        XCTAssertTrue((0..<pull.x).contains(pull.returning(0.1).x))
        XCTAssertEqual(MapPull(), pull.returning(EdgePull.returnS))
        let back = PanGeometry.pan(edge, viewport: center, dx: -120, dy: 0, scale: 2, heading: 90)
        let (inside, released) = pull.constrain(edge, from: center, target: back, scale: 2, heading: 90, coverage: sampleCoverage)
        XCTAssertLessThan(inside.latitude, edge.latitude)
        XCTAssertEqual(MapPull(), released)
    }
}
