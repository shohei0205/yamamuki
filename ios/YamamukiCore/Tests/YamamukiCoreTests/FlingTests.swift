// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の FlingTest と同じ確認。
final class FlingTests: XCTestCase {
    func testVelocityUsesOnlyTheLastMoments() {
        var v = SwipeVelocity()
        // 初めの 0.2 秒はゆっくり、最後の 0.1 秒は 1 秒あたり横 1,000・縦 -500 で動かす。
        for i in 0...20 { v.add(timeS: Double(i) * 0.01, x: Double(i) * 0.1, y: 0) }
        for i in 1...11 { v.add(timeS: 0.2 + Double(i) * 0.01, x: 2 + Double(i) * 10, y: Double(i) * -5) }
        let at = v.at(timeS: 0.315)
        XCTAssertEqual(at.x, 1000, accuracy: 1)
        XCTAssertEqual(at.y, -500, accuracy: 1)
    }

    func testStoppingBeforeReleaseLeavesNoVelocity() {
        var v = SwipeVelocity()
        XCTAssertEqual(v.at(timeS: 0).x, 0)
        v.add(timeS: 0, x: 0, y: 0)
        XCTAssertEqual(v.at(timeS: 0).x, 0)
        v.add(timeS: 0.02, x: 20, y: 0)
        XCTAssertEqual(v.at(timeS: 0.2).x, 0)
    }

    func testSlowReleaseDoesNotFling() {
        XCTAssertNil(Fling(velocity: PlanOffset(x: 0, y: 0)))
        XCTAssertNil(Fling(velocity: PlanOffset(x: Fling.minSpeed - 1, y: 0)))
        XCTAssertNil(Fling(velocity: PlanOffset(x: .nan, y: 0)))
        XCTAssertNotNil(Fling(velocity: PlanOffset(x: 0, y: -Fling.minSpeed)))
    }

    func testFlingSlowsDownAndStops() throws {
        let fling = try XCTUnwrap(Fling(velocity: PlanOffset(x: 600, y: -800)))
        XCTAssertEqual(fling.offset(at: 0).x, 0)
        let moved = (0...4).map { fling.offset(at: Double($0) * 0.1).x }
        let steps = zip(moved, moved.dropFirst()).map { $1 - $0 }
        XCTAssertTrue(steps.allSatisfy { $0 > 0 } && zip(steps, steps.dropFirst()).allSatisfy { $1 < $0 }, "steps=\(steps)")
        // 動く量は (速さ - 止まる速さ) × 減る時間。止まったあとは動かない。
        let end = fling.offset(at: fling.durationS)
        XCTAssertEqual(end.x, 600 * Fling.decayS * (1 - Fling.stopSpeed / 1000), accuracy: 1e-6)
        XCTAssertEqual(end.y, -800 * Fling.decayS * (1 - Fling.stopSpeed / 1000), accuracy: 1e-6)
        XCTAssertEqual(fling.offset(at: 100).x, end.x)
    }

    func testStrongFlickIsLimited() throws {
        let limited = try XCTUnwrap(Fling(velocity: PlanOffset(x: Fling.maxSpeed * 5, y: 0)))
        let fastest = try XCTUnwrap(Fling(velocity: PlanOffset(x: Fling.maxSpeed, y: 0)))
        XCTAssertEqual(limited.offset(at: 10).x, fastest.offset(at: 10).x, accuracy: 1e-6)
    }
}
