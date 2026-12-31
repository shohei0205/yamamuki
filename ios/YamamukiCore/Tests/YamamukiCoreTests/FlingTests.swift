// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の FlingTest と同じ確認。
final class FlingTests: XCTestCase {
    func testZoomPullAtBothLimits() {
        for panorama in [false, true] {
            let near = panorama ? 15.0 : 2.0
            let far = panorama ? 120.0 : DialGeometry.maxRangeKm
            for (edge, factor) in [(near, 2.0), (far, 0.5)] {
                let (step, pull) = EdgePull().zoom(factor * factor, span: edge * factor, panorama: panorama)
                XCTAssertEqual(step, factor, accuracy: 1e-9)
                XCTAssertTrue(factor > 1 ? (1.17...1.18).contains(pull.scale) : (0.85...0.86).contains(pull.scale))
                let (reverse, rest) = pull.zoom(1 / (factor * factor), span: edge, panorama: panorama)
                XCTAssertEqual(reverse, 1 / factor, accuracy: 1e-9)
                XCTAssertEqual(rest.scale, 1)
                XCTAssertEqual(pull.returning(seconds: 0.45, speed: 0).scale, 1)
            }
        }
    }

    func testMapKeepsFirstMidpointWhileStretchedAndReturning() {
        let anchor = PlanOffset(x: 80, y: -260)
        for (span, factor) in [(2.0, 1.2), (DialGeometry.maxRangeKm, 0.8)] {
            let (_, first) = EdgePull().zoom(factor, span: span, panorama: false, midpoint: anchor)
            let (step, more) = first.zoom(factor, span: span, panorama: false, midpoint: PlanOffset(x: 90, y: -280))
            XCTAssertEqual(step, 1)
            for pull in [first, more, more.returning(seconds: 0.08, speed: 0)] {
                let shift = pull.mapShift()
                XCTAssertEqual(anchor.x, anchor.x * pull.scale + shift.x, accuracy: 1e-9)
                XCTAssertEqual(anchor.y, anchor.y * pull.scale + shift.y, accuracy: 1e-9)
            }
            XCTAssertEqual(more.returning(seconds: 0.5, speed: 0), EdgePull())
            XCTAssertEqual(more.zoom(1 / (factor * factor * factor), span: span, panorama: false).1, EdgePull())
        }
    }

    func testRotationContinuesThroughZoomLimitAndReturn() {
        for (range, factor) in [(DialGeometry.maxRangeKm * 0.9, 0.8), (2.2, 1.2)] {
            var rotation = MapRotation()
            let center = PlanOffset(x: 20, y: -150)
            for _ in 0..<4 { XCTAssertEqual(rotation.step(1, pull: EdgePull()), 1) }
            let (zoom, pull) = EdgePull().zoom(factor, span: range, panorama: false, midpoint: center)
            XCTAssertEqual(range / zoom, range > 10 ? DialGeometry.maxRangeKm : 2, accuracy: 1e-9)
            XCTAssertEqual(rotation.step(0.5, pull: pull), 0.5)
            let (stopped, more) = pull.zoom(factor, span: range / zoom, panorama: false, midpoint: PlanOffset(x: 32, y: -130))
            XCTAssertEqual(stopped, 1, accuracy: 1e-9)
            XCTAssertEqual(more.anchor, center)
            XCTAssertEqual(rotation.step(-5, pull: more), -5)
            let returning = more.returning(seconds: 0.08, speed: 0)
            XCTAssertEqual(returning.anchor, center)
            XCTAssertEqual(rotation.step(-0.5, pull: returning), -0.5)
        }
    }

    func testIgnoresSmallTwistsUntilRotationStartsAtLimit() {
        var rotation = MapRotation()
        let pull = EdgePull(0.1)
        for _ in 0..<5 {
            XCTAssertEqual(rotation.step(0.5, pull: pull), 0)
            XCTAssertEqual(rotation.step(-0.5, pull: pull), 0)
        }
        XCTAssertEqual(rotation.step(-3, pull: pull), -3)
        XCTAssertEqual(rotation.step(0.25, pull: pull), 0.25)
    }

    func testSpringCarriesMomentumThenSettles() {
        let pull = EdgePull(-3)
        XCTAssertLessThan(pull.returning(seconds: 0.04, speed: -800).distance, -3)
        XCTAssertTrue((-1.0...0.0).contains(pull.returning(seconds: 0.3, speed: -800).distance))
        XCTAssertEqual(pull.returning(seconds: 0.45, speed: -800).distance, 0)
        XCTAssertTrue((-3.0...0.0).contains(pull.returning(seconds: 0.1, speed: 0).distance))
    }

    func testVelocityUsesOnlyTheLastMoments() {
        var v = SwipeVelocity()
        // 初めの 0.2 秒はゆっくり、最後の 0.1 秒は 1 秒あたり横 1,000・縦 -500 で動かす。
        for i in 0...20 { v.add(timeS: Double(i) * 0.01, x: Double(i) * 0.1, y: 0) }
        for i in 1...11 { v.add(timeS: 0.2 + Double(i) * 0.01, x: 2 + Double(i) * 10, y: Double(i) * -5) }
        let at = v.at(timeS: 0.315)
        XCTAssertEqual(at.x, 1000, accuracy: 1)
        XCTAssertEqual(at.y, -500, accuracy: 1)
    }

    func testAcceleratingReleaseKeepsMostOfTheSpeed() {
        var v = SwipeVelocity()
        // 0.1 秒かけて、止まった状態から 1 秒あたり 2,000 まで加速しながら離す。
        for i in 0...10 { v.add(timeS: Double(i) * 0.01, x: 10_000 * pow(Double(i) * 0.01, 2), y: 0) }
        let at = v.at(timeS: 0.105)
        XCTAssertTrue((1400...2000).contains(at.x), "at=\(at)")
    }

    func testSparseMovesStillGiveVelocity() throws {
        // 指の位置が 0.06 秒おきにしか届かなくても、最後の 2 点から速さを求める。
        var v = SwipeVelocity()
        for i in 0...3 { v.add(timeS: Double(i) * 0.06, x: Double(i) * 60, y: Double(i) * -30) }
        let at = v.at(timeS: 0.19)
        XCTAssertEqual(at.x, 1000, accuracy: 1e-6)
        XCTAssertEqual(at.y, -500, accuracy: 1e-6)
        // 止めてから離したら 0 のまま。
        XCTAssertEqual(v.at(timeS: 0.24).x, 0)
        XCTAssertEqual(v.at(timeS: 0.24).y, 0)

        var pinch = PinchVelocity()
        for i in 0...3 { pinch.add(timeS: Double(i) * 0.06, zoom: exp(2 * 0.06), rotationDeg: 100 * 0.06) }
        pinch.fingersChanged(from: 2, to: 1, timeS: 0.19)
        let fling = try XCTUnwrap(pinch.fling(at: 0.2))
        XCTAssertEqual(fling.zoom(at: 10), exp(Fling.decayS * (2 - PinchFling.stopZoomSpeed)), accuracy: 1e-6)
        XCTAssertEqual(fling.rotation(at: 10), PinchFling.rotationDecayS * (100 - PinchFling.stopRotationSpeed), accuracy: 1e-6)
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

    func testFastestFlingsStopSoon() throws {
        let fling = try XCTUnwrap(Fling(velocity: PlanOffset(x: Fling.maxSpeed, y: 0)))
        XCTAssertEqual(fling.durationS, 0.9, accuracy: 0.05)
        XCTAssertEqual(fling.offset(at: 10).x, 900, accuracy: 10)
        let pinch = try XCTUnwrap(PinchFling(zoomSpeed: PinchFling.maxZoomSpeed, rotationSpeed: PinchFling.maxRotationSpeed))
        XCTAssertEqual(pinch.durationS, 0.72, accuracy: 0.05)
        XCTAssertEqual(pinch.zoom(at: 10), 2.44, accuracy: 0.05)
        XCTAssertEqual(pinch.rotation(at: 10), 54, accuracy: 1)
    }

    /// 0.1 秒かけて、1 秒あたりの倍率の自然対数が `zoomSpeed`、角度が `rotationSpeed` になるよう動かす。
    private func pinch(_ zoomSpeed: Double, _ rotationSpeed: Double) -> PinchVelocity {
        var v = PinchVelocity()
        for i in 0...10 { v.add(timeS: Double(i) * 0.01, zoom: exp(zoomSpeed * 0.01), rotationDeg: rotationSpeed * 0.01) }
        return v
    }

    func testPinchUsesTheVelocityAtTheFirstLift() throws {
        var v = pinch(2, -100)
        v.fingersChanged(from: 2, to: 1, timeS: 0.11)
        let fling = try XCTUnwrap(v.fling(at: 0.2))
        XCTAssertEqual(fling.zoom(at: 10), exp(Fling.decayS * (2 - PinchFling.stopZoomSpeed)), accuracy: 1e-6)
        XCTAssertEqual(fling.rotation(at: 10), -PinchFling.rotationDecayS * (100 - PinchFling.stopRotationSpeed), accuracy: 1e-6)
        XCTAssertEqual(fling.zoom(at: 0), 1, accuracy: 1e-9)
        XCTAssertEqual(fling.zoom(at: 10), fling.zoom(at: fling.durationS), accuracy: 1e-9)
    }

    func testPinchDoesNotFlingAfterAPause() {
        // 指が 2 本とも付いたまま。
        XCTAssertNil(pinch(2, 0).fling(at: 0.11))
        // 止めてから離した。
        var paused = pinch(2, 0)
        paused.fingersChanged(from: 2, to: 1, timeS: 0.3)
        XCTAssertNil(paused.fling(at: 0.31))
        // 1 本を残して止めた。
        var held = pinch(2, 0)
        held.fingersChanged(from: 2, to: 1, timeS: 0.11)
        XCTAssertNil(held.fling(at: 0.5))
        // 指を置き直した。
        held.fingersChanged(from: 1, to: 2, timeS: 0.115)
        held.fingersChanged(from: 2, to: 1, timeS: 0.12)
        XCTAssertNil(held.fling(at: 0.13))
        var broken = PinchVelocity()
        broken.add(timeS: 0, zoom: 0, rotationDeg: 0)
        broken.add(timeS: 0.01, zoom: .nan, rotationDeg: 0)
        broken.fingersChanged(from: 2, to: 1, timeS: 0.02)
        XCTAssertNil(broken.fling(at: 0.02))
    }

    func testPinchFlingsOnlyTheFastPart() throws {
        XCTAssertNil(PinchFling(zoomSpeed: PinchFling.minZoomSpeed * 0.9, rotationSpeed: PinchFling.minRotationSpeed * 0.9))
        XCTAssertNil(PinchFling(zoomSpeed: .nan, rotationSpeed: .nan))
        let zoomOnly = try XCTUnwrap(PinchFling(zoomSpeed: -1, rotationSpeed: PinchFling.minRotationSpeed * 0.9))
        XCTAssertLessThan(zoomOnly.zoom(at: 1), 1)
        XCTAssertEqual(zoomOnly.rotation(at: 1), 0, accuracy: 1e-9)
        let rotationOnly = try XCTUnwrap(PinchFling(zoomSpeed: 0, rotationSpeed: 90))
        XCTAssertEqual(rotationOnly.zoom(at: 1), 1, accuracy: 1e-9)
        XCTAssertGreaterThan(rotationOnly.rotation(at: 1), 0)
    }

    func testStrongPinchIsLimited() throws {
        let limited = try XCTUnwrap(PinchFling(zoomSpeed: PinchFling.maxZoomSpeed * 5, rotationSpeed: -PinchFling.maxRotationSpeed * 5))
        let fastest = try XCTUnwrap(PinchFling(zoomSpeed: PinchFling.maxZoomSpeed, rotationSpeed: -PinchFling.maxRotationSpeed))
        XCTAssertEqual(limited.zoom(at: 10), fastest.zoom(at: 10), accuracy: 1e-9)
        XCTAssertEqual(limited.rotation(at: 10), fastest.rotation(at: 10), accuracy: 1e-9)
    }
}
