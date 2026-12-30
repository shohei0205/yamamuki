// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaFrameTests: XCTestCase {
    /// 足もとを 40° 見下ろせる山頂からの、縦画面の眺望。
    private let summit = PanoramaFrame(widthPx: 400, heightPx: 870, bottomInsetPx: 220, skylineDeg: 0, highestDeg: 2, bottomDeg: -40, initialFovDeg: 60)

    func testOnlyPerspectivePansAtFullZoomOut() {
        let flat = PanoramaFrame(widthPx: 400, heightPx: 870, bottomInsetPx: 220, skylineDeg: 0,
                                 highestDeg: 2, bottomDeg: -40, initialFovDeg: 60, perspective: false)
        for fov in [60.0, 90, PanoramaScreen.maxFovDeg] {
            let start = PanoramaAim(headingDeg: 10, fovDeg: fov)
            XCTAssertEqual(flat.tiltRange(fovDeg: fov), 0...0)
            XCTAssertEqual(flat.swiped(start, dxPx: 0, dyPx: -100, turns: false).tiltDeg, 0)
            for dy in [-500.0, -100, 100, 500] {
                let after = summit.swiped(start, dxPx: 0, dyPx: dy, turns: false)
                XCTAssertEqual(summit.screen(after).horizonY - summit.screen(start).horizonY, min(174, max(-174, dy)), accuracy: 1e-9)
                XCTAssertEqual(after.headingDeg, start.headingDeg)
            }
        }
        let nothing = PanoramaFrame(widthPx: 400, heightPx: 870, bottomInsetPx: 220, skylineDeg: .nan, highestDeg: .nan, bottomDeg: .nan, initialFovDeg: 60)
        XCTAssertEqual(nothing.tiltRange(fovDeg: 20), 0...0)
    }

    func testLooksDownUntilImageBottom() {
        let aim = summit.swiped(PanoramaAim(headingDeg: 10, fovDeg: 15), dxPx: 30, dyPx: -5000, turns: false)
        let screen = summit.screen(aim)
        // 画像の下端をふだんより画面の高さの 20 % 上に動かせる。
        XCTAssertEqual(PanoramaPerspective(screen, height: summit.heightPx).y(0, -40), 650 - 174, accuracy: 1e-9)
        XCTAssertLessThan(screen.horizonY, 0)
        // 方位モードでは向きを変えない。
        XCTAssertEqual(aim.headingDeg, 10)
        // 見上げる側も、最も高い稜線を画面の高さの 20 % だけ下に動かせる。
        let up = summit.screen(summit.swiped(PanoramaAim(headingDeg: 10, fovDeg: 15), dxPx: 0, dyPx: 5000, turns: false))
        XCTAssertEqual(PanoramaPerspective(up, height: summit.heightPx).y(0, 2), 870 * PanoramaScreen.skylineRatio + 174, accuracy: 1e-9)
    }

    func testPerspectiveKeepsExtraTravelInLandscape() {
        // 地形が上下の基準に届かない場合でも、透視投影なら両方向に動かせる。
        func flat(_ perspective: Bool) -> PanoramaFrame {
            PanoramaFrame(widthPx: 900, heightPx: 400, bottomInsetPx: 60, skylineDeg: 0, highestDeg: 0,
                          bottomDeg: -1, initialFovDeg: 90, skylineRatio: 0.5, perspective: perspective)
        }
        for zoom in [0.75, 1.0, sqrt(1.5), 1.5, 3.0] {
            let extra = 80.0
            let aim = PanoramaAim(headingDeg: 0, fovDeg: 90 / zoom)
            let travel = flat(true).travel(aim)
            XCTAssertEqual(travel.lowerBound, -extra, accuracy: 1e-9)
            XCTAssertEqual(travel.upperBound, extra, accuracy: 1e-9)
            XCTAssertEqual(flat(false).travel(aim), 0...0)
        }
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

    func testCylindricalViewKeepsAnglesAndPinchAnchor() {
        let frame = PanoramaFrame(widthPx: 400, heightPx: 870, bottomInsetPx: 220, skylineDeg: 0,
                                  highestDeg: 2, bottomDeg: -40, initialFovDeg: 60, perspective: false)
        let aim = PanoramaAim(headingDeg: 350, fovDeg: 30, tiltDeg: -8)
        let screen = frame.screen(aim)
        let camera = PanoramaPerspective(screen, height: frame.heightPx, enabled: false)
        XCTAssertEqual(camera.source, screen)
        XCTAssertEqual(camera.sourceHeight, frame.heightPx)
        let x = camera.x(12), y = camera.y(12, -12)
        XCTAssertEqual(x, screen.x(2), accuracy: 1e-9)
        XCTAssertEqual(y, screen.y(-12), accuracy: 1e-9)
        let next = frame.pinched(aim, zoom: 1.5, fromX: x, fromY: y, toX: x - 20, toY: y + 15, turns: true)
        XCTAssertEqual(frame.screen(next).x(2), x - 20, accuracy: 1e-6)
        XCTAssertEqual(frame.screen(next).y(-12), y + 15, accuracy: 1e-6)
        XCTAssertEqual(frame.screen(PanoramaAim(headingDeg: 0, fovDeg: 15, tiltDeg: -90)).y(-40), 650, accuracy: 1e-9)
    }

    func testPerspectiveAcrossNorth() {
        let screen = PanoramaScreen(widthPx: 900, headingDeg: 350, pxPerDeg: 10, horizonY: -80, verticalScale: 1)
        let p = PanoramaPerspective(screen, height: 500)
        XCTAssertEqual(p.x(Heading.delta(350, 35)), 900, accuracy: 1e-9)
        XCTAssertEqual(p.y(0, -45), 370, accuracy: 1e-9)
        for x in [0.0, 450.0, 900.0] {
            for y in [0.0, 500.0] {
                let angle = p.elevation(x, y)
                XCTAssertEqual(p.y(p.offset(x), angle), y, accuracy: 1e-9)
                XCTAssertGreaterThanOrEqual(p.source.y(angle), -1e-9)
                XCTAssertLessThanOrEqual(p.source.y(angle), p.sourceHeight + 1e-9)
            }
        }
    }

    func testPinchKeepsSceneBetweenFingers() {
        let before = PanoramaAim(headingDeg: 100, fovDeg: 30, tiltDeg: -8)
        let old = PanoramaPerspective(summit.screen(before), height: summit.heightPx)
        let x = old.x(6), y = old.y(6, -12)
        let after = summit.pinched(before, zoom: 1.5, fromX: x, fromY: y, toX: x - 20, toY: y + 15, turns: true)
        XCTAssertEqual(after.fovDeg, 20, accuracy: 1e-5)
        XCTAssertEqual(PanoramaPerspective(summit.screen(after), height: summit.heightPx).x(106 - after.headingDeg), x - 20, accuracy: 1e-6)
        XCTAssertEqual(PanoramaPerspective(summit.screen(after), height: summit.heightPx).y(106 - after.headingDeg, -12), y + 15, accuracy: 1e-6)
        // 方位モードでは、上下だけを合わせる。
        let fixed = summit.pinched(before, zoom: 1.5, fromX: x, fromY: y, toX: x, toY: y, turns: false)
        XCTAssertEqual(fixed.headingDeg, 100)
        XCTAssertEqual(PanoramaPerspective(summit.screen(fixed), height: summit.heightPx).y(6, -12), y, accuracy: 1e-6)
    }

    func testReturnsSmoothlyWhenZoomedOut() {
        var aim = PanoramaAim(headingDeg: 100, fovDeg: 15, tiltDeg: -30)
        var last = summit.screen(aim).horizonY
        while aim.fovDeg < PanoramaScreen.maxFovDeg {
            aim = summit.pinched(aim, zoom: 0.99, fromX: 200, fromY: 435, toX: 200, toY: 435, turns: false)
            let y = summit.screen(aim).horizonY
            XCTAssertLessThan(abs(y - last), 40)
            last = y
        }
        XCTAssertLessThan(aim.tiltDeg, 0)
        XCTAssertTrue((0.0...174.0).contains(summit.screen(PanoramaAim(headingDeg: 100, fovDeg: aim.fovDeg)).horizonY - last))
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
