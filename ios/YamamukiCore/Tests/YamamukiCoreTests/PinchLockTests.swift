// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の PinchLockTest と同じ確認。
final class PinchLockTests: XCTestCase {
    private let none = PinchStep(zoom: 1, rotationDeg: 0)

    func testZoomKeepsTheHeading() {
        var lock = PinchLock()
        // 200 の間隔で 5 % 広げると 10 動く。角度は 1°(約 3.5)だけ。
        XCTAssertEqual(lock.filter(zoom: 1.05, rotationDeg: 1, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 1.1, rotationDeg: 2, span: 210), PinchStep(zoom: 1.1, rotationDeg: 0))
        // 決めたあとは、大きく回しても回転に変わらない。
        XCTAssertEqual(lock.filter(zoom: 1, rotationDeg: -40, span: 210), PinchStep(zoom: 1, rotationDeg: 0))
    }

    func testRotationAlsoZooms() {
        var lock = PinchLock()
        XCTAssertEqual(lock.filter(zoom: 1.01, rotationDeg: -5, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 1.02, rotationDeg: -3, span: 200), PinchStep(zoom: 1.02, rotationDeg: -3))
        XCTAssertEqual(lock.filter(zoom: 0.5, rotationDeg: 0.5, span: 200), PinchStep(zoom: 0.5, rotationDeg: 0.5))
    }

    func testSmallMovesAddUpBeforeDeciding() {
        var lock = PinchLock()
        // 1 回に 1 % (間隔 200 で約 2)ずつ縮める。合わせて 8 を超えるまでは動かさない。
        for _ in 0..<4 { XCTAssertEqual(lock.filter(zoom: 0.99, rotationDeg: 0, span: 200), none) }
        XCTAssertEqual(lock.filter(zoom: 1, rotationDeg: 0, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 0.99, rotationDeg: 0, span: 200), PinchStep(zoom: 0.99, rotationDeg: 0))
    }

    func testDecidesAgainOnlyAfterFingersArePlacedAgain() {
        var lock = PinchLock()
        lock.fingersChanged(from: 1, to: 2)
        _ = lock.filter(zoom: 1.1, rotationDeg: 0, span: 200)
        // 3 本目が触れて離れても、決めた方のまま。
        lock.fingersChanged(from: 2, to: 3)
        lock.fingersChanged(from: 3, to: 2)
        XCTAssertEqual(lock.filter(zoom: 1.1, rotationDeg: 10, span: 200), PinchStep(zoom: 1.1, rotationDeg: 0))
        lock.fingersChanged(from: 2, to: 1)
        lock.fingersChanged(from: 1, to: 2)
        XCTAssertEqual(lock.filter(zoom: 1, rotationDeg: 10, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 1.1, rotationDeg: 10, span: 200), PinchStep(zoom: 1.1, rotationDeg: 10))
    }

    func testRotationNearEitherLimitIgnoresChangesInFingerSpacing() {
        for separate in [false, true] {
            for range in [2.0, 2.01, DialGeometry.maxRangeKm - 0.1, DialGeometry.maxRangeKm] {
                var lock = PinchLock()
                let drift = range < 3 ? 1.01 : 0.99
                XCTAssertEqual(lock.filter(zoom: drift, rotationDeg: 0.5, span: 200, rangeKm: range, separate: separate), none)
                for _ in 0..<8 {
                    XCTAssertEqual(lock.filter(zoom: drift, rotationDeg: 3, span: 200, rangeKm: range, separate: separate),
                                   PinchStep(zoom: 1, rotationDeg: 3))
                }
                let zoom = range < 3 ? 0.9 : 1.1
                XCTAssertEqual(lock.filter(zoom: zoom, rotationDeg: 1, span: 200, rangeKm: range, separate: separate),
                               PinchStep(zoom: zoom, rotationDeg: 1))
            }
        }
    }

    func testDeliberateZoomAndOrdinaryCombinedGesturesStillWork() {
        var lock = PinchLock()
        XCTAssertEqual(lock.filter(zoom: 1.1, rotationDeg: 0, span: 200, rangeKm: 2, separate: false), PinchStep(zoom: 1.1, rotationDeg: 0))
        lock.fingersChanged(from: 1, to: 2)
        XCTAssertEqual(lock.filter(zoom: 1.01, rotationDeg: -1, span: 200, rangeKm: 20, separate: false), PinchStep(zoom: 1.01, rotationDeg: -1))
    }

    func testBrokenMovesAreIgnored() {
        var lock = PinchLock()
        XCTAssertEqual(lock.filter(zoom: 0, rotationDeg: 0, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: .nan, rotationDeg: 0, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 1, rotationDeg: .nan, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 1, rotationDeg: 5, span: 200), none)
        XCTAssertEqual(lock.filter(zoom: 1, rotationDeg: 5, span: 200), PinchStep(zoom: 1, rotationDeg: 5))
    }
}
