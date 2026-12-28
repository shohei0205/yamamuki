// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaFrameTests: XCTestCase {
    /// 足もとを 40° 見下ろせる山頂からの、縦画面の眺望。
    private let summit = PanoramaFrame(widthPx: 400, heightPx: 870, bottomInsetPx: 220, skylineDeg: 0, highestDeg: 2, bottomDeg: -40, initialFovDeg: 60)

    func testKeepsHeightUntilZoomedIn() {
        for fov in [60.0, 90] {
            XCTAssertEqual(summit.tiltRange(fovDeg: fov), 0...0)
            XCTAssertEqual(summit.swiped(PanoramaAim(headingDeg: 10, fovDeg: fov), dxPx: 0, dyPx: -100, turns: false).tiltDeg, 0)
        }
        let nothing = PanoramaFrame(widthPx: 400, heightPx: 870, bottomInsetPx: 220, skylineDeg: .nan, highestDeg: .nan, bottomDeg: .nan, initialFovDeg: 60)
        XCTAssertEqual(nothing.tiltRange(fovDeg: 20), 0...0)
    }

    func testLooksDownUntilImageBottom() {
        let aim = summit.swiped(PanoramaAim(headingDeg: 10, fovDeg: 15), dxPx: 30, dyPx: -5000, turns: false)
        let screen = summit.screen(aim)
        // 画像の下端がふだんの高さに来て、地平線は画面の上に隠れる。
        XCTAssertEqual(screen.y(-40), 650, accuracy: 1e-9)
        XCTAssertLessThan(screen.horizonY, 0)
        // 方位モードでは向きを変えない。
        XCTAssertEqual(aim.headingDeg, 10)
        // 見上げる側は、最も高い稜線がふだんの稜線の高さに来るまで。
        let up = summit.screen(summit.swiped(PanoramaAim(headingDeg: 10, fovDeg: 15), dxPx: 0, dyPx: 5000, turns: false))
        XCTAssertEqual(up.y(2), 870 * PanoramaScreen.skylineRatio, accuracy: 1e-9)
    }

    func testPullMovesOnlyTheDisplayPastEachEdge() {
        let start = PanoramaAim(headingDeg: 10, fovDeg: 15)
        for sign in [-1.0, 1.0] {
            let (dy, pull) = EdgePull().move(sign * 5000, range: summit.travel(start))
            let edge = summit.swiped(start, dxPx: 0, dyPx: dy, turns: false)
            let shift = (summit.displayTilt(edge, pull: pull) - edge.tiltDeg) * summit.screen(edge).pxPerDeg
            XCTAssertTrue(((summit.heightPx * 0.14)...(summit.heightPx * 0.16)).contains(shift * sign))
            let (back, rest) = pull.move(-sign * 5000, range: summit.travel(edge))
            XCTAssertEqual(back, -dy, accuracy: 1e-9)
            XCTAssertEqual(rest.distance, 0)
        }
        let normal = PanoramaAim(headingDeg: 10, fovDeg: 60)
        XCTAssertEqual(EdgePull().move(50, range: summit.travel(normal)).1, EdgePull())
    }

    func testPinchPastInitialZoomKeepsReturningTiltOnScreen() {
        let before = PanoramaAim(headingDeg: 0, fovDeg: 59.9)
        let after = PanoramaAim(headingDeg: 0, fovDeg: 60.1)
        let pull = EdgePull(90)
        func offset(_ aim: PanoramaAim, _ remaining: EdgePull) -> Double {
            summit.displayTilt(aim, pull: remaining) * summit.screen(aim).pxPerDeg
        }
        XCTAssertEqual(offset(before, pull), offset(after, pull), accuracy: 1e-9)
        let middle = offset(after, pull.returning(seconds: 0.1, speed: 0))
        XCTAssertTrue(middle > 0 && middle < offset(after, pull))
        XCTAssertEqual(offset(after, pull.returning(seconds: 0.5, speed: 0)), 0)
    }

    func testSwipeFollowsFinger() {
        let before = PanoramaAim(headingDeg: 100, fovDeg: 20, tiltDeg: -5)
        let after = summit.swiped(before, dxPx: 30, dyPx: -40, turns: true)
        XCTAssertEqual(summit.screen(after).x(95), summit.screen(before).x(95) + 30, accuracy: 1e-9)
        XCTAssertEqual(summit.screen(after).y(-10), summit.screen(before).y(-10) - 40, accuracy: 1e-9)
    }

    func testPinchKeepsSceneBetweenFingers() {
        let before = PanoramaAim(headingDeg: 100, fovDeg: 30, tiltDeg: -8)
        let old = summit.screen(before)
        let x = old.x(106), y = old.y(-12)
        let after = summit.pinched(before, zoom: 1.5, fromX: x, fromY: y, toX: x - 20, toY: y + 15, turns: true)
        XCTAssertEqual(after.fovDeg, 20, accuracy: 1e-5)
        XCTAssertEqual(summit.screen(after).x(106), x - 20, accuracy: 1e-6)
        XCTAssertEqual(summit.screen(after).y(-12), y + 15, accuracy: 1e-6)
        // 方位モードでは、上下だけを合わせる。
        let fixed = summit.pinched(before, zoom: 1.5, fromX: x, fromY: y, toX: x, toY: y, turns: false)
        XCTAssertEqual(fixed.headingDeg, 100)
        XCTAssertEqual(summit.screen(fixed).y(-12), y, accuracy: 1e-6)
    }

    func testReturnsSmoothlyWhenZoomedOut() {
        var aim = PanoramaAim(headingDeg: 100, fovDeg: 15, tiltDeg: -30)
        var last = summit.screen(aim).horizonY
        while aim.fovDeg < 60 {
            aim = summit.pinched(aim, zoom: 0.99, fromX: 200, fromY: 435, toX: 200, toY: 435, turns: false)
            let y = summit.screen(aim).horizonY
            XCTAssertLessThan(abs(y - last), 40)
            last = y
        }
        XCTAssertEqual(aim.tiltDeg, 0)
        XCTAssertEqual(summit.screen(PanoramaAim(headingDeg: 100, fovDeg: aim.fovDeg)).horizonY, last, accuracy: 1e-9)
    }

    func testOrdersCenterFirstWhenZoomedIn() {
        let peaks = [
            PanoramaFocus.Peak(priority: 5, distance: 0.9, shown: false), PanoramaFocus.Peak(priority: 3, distance: 0.1, shown: false),
            PanoramaFocus.Peak(priority: 1, distance: 0, shown: false),
        ]
        XCTAssertEqual(PanoramaFocus.order(peaks, zoom: 1), [0, 1, 2])
        XCTAssertEqual(PanoramaFocus.order(peaks, zoom: 0.5), [0, 1, 2])
        // 2 倍では 1.4・2.6・1.0、4 倍では −2.2・2.2・1.0 になる。
        XCTAssertEqual(PanoramaFocus.order(peaks, zoom: 2), [1, 0, 2])
        XCTAssertEqual(PanoramaFocus.order(peaks, zoom: 4), [1, 2, 0])
        // ほぼ同じ山では、もう出ている方を先にする。
        let close = [PanoramaFocus.Peak(priority: 2, distance: 0.30, shown: false), PanoramaFocus.Peak(priority: 2, distance: 0.35, shown: true)]
        XCTAssertEqual(PanoramaFocus.order(close, zoom: 2), [1, 0])
    }
}
