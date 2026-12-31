// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanGeometryTests: XCTestCase {
    func testFanUsesFarthestSummitInsideScreen() {
        let screen = PanoramaScreen(widthPx: 100, headingDeg: 355, pxPerDeg: 5, horizonY: 40, verticalScale: 2)
        func peak(_ km: Double, _ bearing: Double, _ angle: Double) -> PanoramaPeak {
            let mountain = Mountain(id: "m", name: "山", latitude: 0, longitude: 0, elevationM: 1000)
            let nearby = NearbyMountain(mountain: mountain, distanceKm: km, bearingDeg: bearing)
            return PanoramaPeak(peak: nearby, angleDeg: angle, apparentDeg: 1)
        }
        let outside = [peak(90, 6, 0), peak(80, 344, 0), peak(70, 355, 4.1), peak(60, 355, -6.1)]
        XCTAssertNil(PanGeometry.farthestPeakKm(screen: screen, height: 100, visible: outside))
        let peaks = [peak(10, 350, 0), peak(42.75, 5, -6), peak(20, 355, 0)]
        XCTAssertEqual(PanGeometry.farthestPeakKm(screen: screen, height: 100, visible: outside + peaks), 42.75)
        let zoom = PanoramaScreen(widthPx: 100, headingDeg: 355, pxPerDeg: 10, horizonY: 40, verticalScale: 2)
        XCTAssertEqual(PanGeometry.farthestPeakKm(screen: zoom, height: 100, visible: peaks), 20)
    }

    func testFanRadiusFollowsDistanceAndZoom() {
        XCTAssertEqual(PanGeometry.fanRadius(distanceKm: 30, pxPerKm: 0.5), 15)
        XCTAssertEqual(PanGeometry.fanRadius(distanceKm: 50, pxPerKm: 0.5), 25)
        XCTAssertEqual(PanGeometry.fanRadius(distanceKm: 140, pxPerKm: 0.5), 70)
        XCTAssertEqual(PanGeometry.fanRadius(distanceKm: 200, pxPerKm: 0.5), 100)
        XCTAssertEqual(PanGeometry.fanRadius(distanceKm: 200, pxPerKm: 10), 2000)
    }

    func testFanOnRotatedMapStartsAwayFromCenter() {
        let aim = PanoramaAim(headingDeg: 90, fovDeg: 60)
        let offset = PlanOffset(x: 40, y: 150)
        XCTAssertEqual(PanGeometry.fanStartDeg(aim, mapHeading: 90), -120)
        func tip(_ heading: Double) -> PlanOffset {
            PanGeometry.bearingTip(aim.headingDeg - heading, halfWidth: 100, halfHeight: 200, fromCenter: offset)
        }
        XCTAssertEqual(tip(90).y, -350, accuracy: 1e-8)
        XCTAssertEqual(tip(0).x, 60, accuracy: 1e-8)
        XCTAssertEqual(tip(180).x, -140, accuracy: 1e-8)
    }

    func testFanFollowsMapWhileFading() {
        for origin in [tokyo, MapCenter(35.7, 139.8)] {
            let viewport = PanGeometry.centeredViewport(origin, heading: 0, rangeKm: range800, canvasHeight: 800)
            let moved = PanGeometry.pan(tokyo, viewport: viewport, dx: 73, dy: -42, scale: 10, heading: 0)
            let before = PanGeometry.fanOffset(tokyo, viewport: viewport, origin: origin, heading: 0, scale: 10)
            let after = PanGeometry.fanOffset(tokyo, viewport: moved, origin: origin, heading: 0, scale: 10)
            XCTAssertEqual(after.x - before.x, 73, accuracy: 1e-6)
            XCTAssertEqual(after.y - before.y, -42, accuracy: 1e-6)
        }
        XCTAssertEqual(PanGeometry.fanStartDeg(PanoramaAim(headingDeg: 90, fovDeg: 60), mapHeading: 90), -120)
    }

    func testFanFadesOnTheOriginalScheduleDuringMapOperations() {
        XCTAssertEqual(PanGeometry.fanHoldMs, 1000)
        XCTAssertEqual(PanGeometry.fanHoldMs + PanGeometry.fanFadeMs, 3000)
    }

    func testFanMatchesPanoramaAcrossNorthAndAfterZoom() {
        var aim = PanoramaAim(headingDeg: 350, fovDeg: 120)
        XCTAssertEqual(PanGeometry.fanStartDeg(aim), 200)
        aim.fovDeg = 15
        XCTAssertEqual(PanGeometry.fanStartDeg(aim), 252.5)
        XCTAssertEqual(PanGeometry.fanStartDeg(PanoramaAim(headingDeg: 90, fovDeg: 60)), -30)
    }

    func testBearingTipKeepsDirectionWithinMap() {
        let ne = PanGeometry.bearingTip(45, halfWidth: 100, halfHeight: 200)
        XCTAssertEqual(ne.x, 100, accuracy: 1e-8)
        XCTAssertEqual(ne.y, -100, accuracy: 1e-8)
        XCTAssertEqual(PanGeometry.bearingTip(180, halfWidth: 100, halfHeight: 200).y, 200, accuracy: 1e-8)
        XCTAssertEqual(PanGeometry.bearingTip(270, halfWidth: 100, halfHeight: 200).x, -100, accuracy: 1e-8)
    }

    private let tokyo = MapCenter(35.696, 139.814)
    /// 高さ 800pt の画面で 1km = 10pt になる表示範囲。
    private let range800 = (800 - DialGeometry.chartInsetFor(originBottom: DialGeometry.originBottom)) / 10

    /// コンパスのタップで北へ回すときの、進み具合 progress での向き。
    private func northUpHeading(_ heading: Double, progress: Double) -> Double {
        var turn = HeadingTurn(start: heading, target: 0)
        return turn.heading(target: 0, progress: progress)
    }

    /// コンパスのタップで北へ回すときの、進み具合 progress での表示位置。
    private func northUpViewport(_ observer: MapCenter, viewport: MapCenter, heading: Double,
        rangeKm: Double, canvasHeight: Double, progress: Double = 1, aroundCenter: Bool = true) -> MapCenter {
        PanGeometry.rotateViewport(observer, viewport: viewport, heading: heading,
            nextHeading: northUpHeading(heading, progress: progress),
            rangeKm: rangeKm, canvasHeight: canvasHeight, aroundCenter: aroundCenter)
    }

    func testReturnPathIsStraightOnScreenWhileHeadingAndGpsChange() {
        for offset in [PlanOffset(x: 12, y: -8), PlanOffset(x: -30, y: 20), PlanOffset(x: 0, y: 0)] {
            for targetHeading in [10.0, 90.0, 180.0, 270.0] {
                for t in [0.0, 0.25, 0.5, 0.75, 1.0] {
                    let fraction = t * t * (3 - 2 * t)
                    // 復帰中に GPS の現在地が少しずつ動いても、双眼鏡は画面上の直線に沿って戻る。
                    let observer = MapCenter(tokyo.latitude + 0.004 * t, tokyo.longitude + 0.006 * t)
                    var turn = HeadingTurn(start: 350, target: targetHeading)
                    let heading = turn.heading(target: targetHeading, progress: t)
                    let viewport = PanGeometry.returnViewport(observer, initialOffset: offset, heading: heading, fraction: fraction)
                    let actual = PanGeometry.observerOffset(observer, viewport: viewport, heading: heading)
                    XCTAssertEqual(actual.x, offset.x * (1 - fraction), accuracy: 1e-7)
                    XCTAssertEqual(actual.y, offset.y * (1 - fraction), accuracy: 1e-7)
                    if t == 1 { XCTAssertEqual(observer, viewport) }
                }
            }
        }
    }

    func testHeadingTurnCrossesNorthTheShortWay() {
        var forward = HeadingTurn(start: 350, target: 10)
        XCTAssertEqual(forward.heading(target: 10, progress: 0), 350, accuracy: 1e-8)
        XCTAssertEqual(forward.heading(target: 10, progress: 0.5), 0, accuracy: 1e-8)
        XCTAssertEqual(forward.heading(target: 10, progress: 1), 10, accuracy: 1e-8)
        var backward = HeadingTurn(start: 10, target: 310)
        XCTAssertEqual(backward.heading(target: 310, progress: 0.5), 340, accuracy: 1e-8)
    }

    func testHeadingDragKeepsChosenPivotAcrossNorthAndRepeatedUpdates() {
        for aroundCenter in [false, true] {
            var viewport = PanGeometry.drag(tokyo, dx: -100, dy: -100, scale: 10, heading: 359)
            var heading = 359.0
            let pivot = aroundCenter ? PlanOffset(x: 0, y: DialGeometry.originBottom - 800 / 2) : screen(tokyo, viewport: viewport, heading: heading, scale: 10)
            let landmark = aroundCenter ? PanGeometry.transformViewport(tokyo, viewport: viewport,
                previous: pivot, midpoint: PlanOffset(x: 0, y: 0), oldScale: 10, newScale: 10,
                oldHeading: heading, newHeading: heading) : tokyo
            for dx in [-12.0, -60.0, 180.0, -360.0] {
                let nextHeading = DialGeometry.swipedHeading(heading, dx: dx, width: 360)
                viewport = PanGeometry.rotateViewport(tokyo, viewport: viewport, heading: heading, nextHeading: nextHeading,
                    rangeKm: range800, canvasHeight: 800, aroundCenter: aroundCenter)
                heading = nextHeading
                let actual = screen(landmark, viewport: viewport, heading: heading, scale: 10)
                XCTAssertEqual(actual.x, pivot.x, accuracy: 1e-6)
                XCTAssertEqual(actual.y, pivot.y, accuracy: 1e-6)
            }
        }
    }

    func testVisibleBinocularsStayFixedEvenAfterPanning() {
        for heading in [45.0, 90.0, 270.0, 359.0] {
            let viewport = PanGeometry.drag(tokyo, dx: -100, dy: -100, scale: 10, heading: heading)
            XCTAssertTrue(PanGeometry.isObserverVisible(tokyo, viewport: viewport, heading: heading,
                rangeKm: range800, canvasWidth: 360, canvasHeight: 800))
            let before = screen(tokyo, viewport: viewport, heading: heading, scale: 10)
            for progress in [0.0, 0.25, 0.5, 0.75, 1.0] {
                let next = northUpViewport(tokyo, viewport: viewport, heading: heading,
                    rangeKm: range800, canvasHeight: 800, progress: progress, aroundCenter: false)
                let after = screen(tokyo, viewport: next, heading: northUpHeading(heading, progress: progress), scale: 10)
                XCTAssertEqual(before.x, after.x, accuracy: 1e-6)
                XCTAssertEqual(before.y, after.y, accuracy: 1e-6)
            }
            for (dx, dy) in [(300.0, -100.0), (-300.0, -100.0), (0.0, -750.0), (0.0, 100.0)] {
                let outside = PanGeometry.drag(tokyo, dx: dx, dy: dy, scale: 10, heading: heading)
                XCTAssertFalse(PanGeometry.isObserverVisible(tokyo, viewport: outside, heading: heading,
                    rangeKm: range800, canvasWidth: 360, canvasHeight: 800))
            }
        }
    }

    func testNorthUpKeepsScreenCenterAfterPanningAtDifferentSizesAndRanges() {
        let panned = PanGeometry.drag(tokyo, dx: 100, dy: -50, scale: 10, heading: 30)
        for viewport in [tokyo, panned] {
            for height in [480.0, 900.0] {
                for range in [10.0, 80.0] {
                    for heading in [0.0, 45.0, 90.0, 180.0, 359.0] {
                        let scale = (height - DialGeometry.chartInsetFor(originBottom: DialGeometry.originBottom)) / range
                        let pivotY = DialGeometry.originBottom - height / 2
                        let center = DialGeometry.project(
                            distanceKm: GeoMath.distanceKm(tokyo.latitude, tokyo.longitude, viewport.latitude, viewport.longitude),
                            bearingDeg: GeoMath.bearingDeg(tokyo.latitude, tokyo.longitude, viewport.latitude, viewport.longitude),
                            headingDeg: 0)
                        let angle = heading * .pi / 180
                        let east = -pivotY * sin(angle) / scale
                        let north = -pivotY * cos(angle) / scale
                        let landmark = PanGeometry.drag(tokyo, dx: -(center.x + east), dy: center.y + north, scale: 1, heading: 0)
                        let before = screen(landmark, viewport: viewport, heading: heading, scale: scale)
                        XCTAssertEqual(before.x, 0, accuracy: 1e-6)
                        XCTAssertEqual(before.y, pivotY, accuracy: 1e-6)
                        for progress in [0.0, 0.25, 0.5, 0.75, 1.0] {
                            let animated = northUpViewport(tokyo, viewport: viewport, heading: heading,
                                rangeKm: range, canvasHeight: height, progress: progress)
                            let angle = northUpHeading(heading, progress: progress)
                            let position = screen(landmark, viewport: animated, heading: angle, scale: scale)
                            XCTAssertEqual(position.x, before.x, accuracy: 1e-6)
                            XCTAssertEqual(position.y, before.y, accuracy: 1e-6)
                            let normal = northUpViewport(tokyo, viewport: tokyo, heading: heading,
                                rangeKm: range, canvasHeight: height, progress: progress, aroundCenter: false)
                            XCTAssertEqual(normal, tokyo)
                            let binoculars = screen(tokyo, viewport: normal, heading: angle, scale: scale)
                            XCTAssertEqual(binoculars.x, 0, accuracy: 1e-6)
                            XCTAssertEqual(binoculars.y, 0, accuracy: 1e-6)
                        }
                        let next = northUpViewport(tokyo, viewport: viewport, heading: heading, rangeKm: range, canvasHeight: height)
                        let after = screen(landmark, viewport: next, heading: 0, scale: scale)
                        XCTAssertEqual(after.x, before.x, accuracy: 1e-6)
                        XCTAssertEqual(after.y, before.y, accuracy: 1e-6)
                        XCTAssertEqual(next, northUpViewport(tokyo, viewport: next, heading: 0, rangeKm: range, canvasHeight: height))
                    }
                }
            }
        }
    }

    private func screen(_ point: MapCenter, viewport: MapCenter, heading: Double, scale: Double) -> PlanOffset {
        let p = DialGeometry.project(
            distanceKm: GeoMath.distanceKm(tokyo.latitude, tokyo.longitude, point.latitude, point.longitude),
            bearingDeg: GeoMath.bearingDeg(tokyo.latitude, tokyo.longitude, point.latitude, point.longitude),
            headingDeg: heading)
        let offset = PanGeometry.observerOffset(tokyo, viewport: viewport, heading: heading)
        return PlanOffset(x: (p.x + offset.x) * scale, y: -(p.y + offset.y) * scale)
    }

    func testNorthUpAnimationUsesShortestTurnAndStopsExactlyAtNorth() {
        XCTAssertEqual(northUpHeading(90, progress: 0.5), 45, accuracy: 1e-8)
        XCTAssertEqual(northUpHeading(270, progress: 0.5), 315, accuracy: 1e-8)
        XCTAssertEqual(northUpHeading(359, progress: 0.5), 359.5, accuracy: 1e-8)
        XCTAssertEqual(northUpHeading(90, progress: 0), 90)
        XCTAssertEqual(northUpHeading(359, progress: 1), 0)
    }

    func testHeadingSwipeAcrossNorth() {
        for dx in [-90.0, 90.0] {
            let next = DialGeometry.swipedHeading(0, dx: dx, width: 360)
            let north = DialGeometry.tapeTicks(headingDeg: next, spanDeg: DialGeometry.tapeSpanDeg).first { $0.angleDeg == 0 }!
            XCTAssertEqual(north.offsetDeg / DialGeometry.tapeSpanDeg * 360, dx, accuracy: 1e-8)
        }
        XCTAssertEqual(DialGeometry.swipedHeading(45, dx: 10, width: 0), 45)
        XCTAssertEqual(DialGeometry.swipedHeading(0, dx: 2160, width: 360), 0)
    }

    func testObserverAndRingsFollowDragAtEveryHeading() {
        for heading in [0.0, 45, 90, 180, 270, 359] {
            let viewport = PanGeometry.drag(tokyo, dx: 60, dy: -120, scale: 10, heading: heading)
            let offset = PanGeometry.observerOffset(tokyo, viewport: viewport, heading: heading)
            XCTAssertEqual(offset.x * 10, 60, accuracy: 1e-7)
            XCTAssertEqual(-offset.y * 10, -120, accuracy: 1e-7)
        }
    }

    func testOffCenterRotationPreservesFingerPivot() {
        let viewport = PanGeometry.drag(tokyo, dx: 100, dy: -50, scale: 10, heading: 30)
        let landmark = PanGeometry.drag(tokyo, dx: -70, dy: 120, scale: 10, heading: 0)
        for heading in [0.0, 45, 270, 359] {
            let pivot = screen(landmark, viewport: viewport, heading: heading, scale: 10)
            let nextHeading = Heading.normalize(heading - 70)
            let next = PanGeometry.transformViewport(tokyo, viewport: viewport, previous: pivot, midpoint: pivot,
                oldScale: 10, newScale: 10, oldHeading: heading, newHeading: nextHeading)
            let actual = screen(landmark, viewport: next, heading: nextHeading, scale: 10)
            XCTAssertEqual(actual.x, pivot.x, accuracy: 1e-6)
            XCTAssertEqual(actual.y, pivot.y, accuracy: 1e-6)
        }
    }

    func testSimultaneousPinchRotationAndPan() {
        let landmark = PanGeometry.drag(tokyo, dx: -80, dy: 100, scale: 10, heading: 0)
        let before = screen(landmark, viewport: tokyo, heading: 20, scale: 10)
        let after = PlanOffset(x: before.x + 60, y: before.y - 40)
        let viewport = PanGeometry.transformViewport(tokyo, viewport: tokyo, previous: before, midpoint: after,
            oldScale: 10, newScale: 17, oldHeading: 20, newHeading: 315)
        let actual = screen(landmark, viewport: viewport, heading: 315, scale: 17)
        XCTAssertEqual(actual.x, after.x, accuracy: 1e-6)
        XCTAssertEqual(actual.y, after.y, accuracy: 1e-6)
    }

    func testResetRestoresObserverToOrigin() {
        let offset = PanGeometry.observerOffset(tokyo, viewport: tokyo, heading: 123)
        XCTAssertEqual(offset.x, 0)
        XCTAssertEqual(offset.y, 0)
    }

    func testCenteredViewportPutsObserverAtScreenCenter() {
        for heading in [0.0, 75, 200, 359] {
            let viewport = PanGeometry.centeredViewport(tokyo, heading: heading, rangeKm: range800, canvasHeight: 800)
            let offset = PanGeometry.observerOffset(tokyo, viewport: viewport, heading: heading)
            // 1km = 10pt。双眼鏡は原点(下端から originBottom)から画面の中央(400pt)まで上がる。
            XCTAssertEqual(offset.x * 10, 0, accuracy: 1e-6)
            XCTAssertEqual(offset.y * 10, 400 - DialGeometry.originBottom, accuracy: 1e-6)
            XCTAssertTrue(PanGeometry.isObserverVisible(tokyo, viewport: viewport, heading: heading,
                rangeKm: range800, canvasWidth: 400, canvasHeight: 800))
        }
    }

    func testOriginHeightFromTheAppIsUsedForCenteringAndVisibility() {
        // 双眼鏡を下端から 120pt に置くとき。1km = 10pt になる表示範囲。
        let origin = 120.0
        let range = (800 - DialGeometry.chartInsetFor(originBottom: origin)) / 10
        let viewport = PanGeometry.centeredViewport(tokyo, heading: 30, rangeKm: range, canvasHeight: 800, originBottom: origin)
        XCTAssertEqual(PanGeometry.observerOffset(tokyo, viewport: viewport, heading: 30).y * 10, 400 - origin, accuracy: 1e-6)
        // 原点から 100pt 下は画面内(下端から 20pt)、150pt 下は画面の外。既定の高さ(68pt)なら 100pt 下でも外。
        let down100 = PanGeometry.drag(tokyo, dx: 0, dy: 100, scale: 10, heading: 0)
        let down150 = PanGeometry.drag(tokyo, dx: 0, dy: 150, scale: 10, heading: 0)
        XCTAssertTrue(PanGeometry.isObserverVisible(tokyo, viewport: down100, heading: 0, rangeKm: range,
            canvasWidth: 360, canvasHeight: 800, originBottom: origin))
        XCTAssertFalse(PanGeometry.isObserverVisible(tokyo, viewport: down150, heading: 0, rangeKm: range,
            canvasWidth: 360, canvasHeight: 800, originBottom: origin))
        XCTAssertFalse(PanGeometry.isObserverVisible(tokyo, viewport: down100, heading: 0, rangeKm: range800,
            canvasWidth: 360, canvasHeight: 800))
    }

    func testCenteredViewportKeepsObserverWhenCanvasIsUnknown() {
        XCTAssertEqual(PanGeometry.centeredViewport(tokyo, heading: 30, rangeKm: range800, canvasHeight: 0), tokyo)
        XCTAssertEqual(PanGeometry.centeredViewport(tokyo, heading: 30, rangeKm: 0, canvasHeight: 800), tokyo)
    }

    func testInvalidInputAndDateLine() {
        XCTAssertEqual(PanGeometry.drag(tokyo, dx: 10, dy: 5, scale: 0, heading: 0), tokyo)
        XCTAssertEqual(PanGeometry.drag(tokyo, dx: .nan, dy: 0, scale: 10, heading: 0), tokyo)
        let p = PanGeometry.drag(MapCenter(0, 179.99), dx: -100, dy: 0, scale: 10, heading: 0)
        XCTAssertTrue(p.longitude < -179 && p.longitude >= -180)
        let zero = PlanOffset(x: 0, y: 0)
        XCTAssertEqual(PanGeometry.transformViewport(tokyo, viewport: tokyo, previous: zero, midpoint: zero,
            oldScale: 0, newScale: 10, oldHeading: 0, newHeading: 90), tokyo)
    }

    func testCompassTapFacesDeviceOnlyWhenNorthIsUp() {
        // 北が上なら端末の向きに合わせる。
        XCTAssertTrue(PanGeometry.compassTapFacesDevice(heading: 0))
        XCTAssertTrue(PanGeometry.compassTapFacesDevice(heading: 0.3))
        XCTAssertTrue(PanGeometry.compassTapFacesDevice(heading: 359.8))
        // 北が上でなければ北を上にする。
        XCTAssertFalse(PanGeometry.compassTapFacesDevice(heading: 45))
        XCTAssertFalse(PanGeometry.compassTapFacesDevice(heading: 180))
        XCTAssertFalse(PanGeometry.compassTapFacesDevice(heading: 359))
        // 境界(±0.5° ちょうど)は北が上とみなさない。
        XCTAssertTrue(PanGeometry.compassTapFacesDevice(heading: 0.49))
        XCTAssertTrue(PanGeometry.compassTapFacesDevice(heading: 359.51))
        XCTAssertFalse(PanGeometry.compassTapFacesDevice(heading: 0.5))
        XCTAssertFalse(PanGeometry.compassTapFacesDevice(heading: 359.5))
    }

    func testHeadingTurnKeepsDirectionWhenTargetCrossesBehind() {
        // 時計回りに回し始めたら、行き先が 180° をまたいでも時計回りのまま。
        var clockwise = HeadingTurn(start: 0, target: 179.9)
        XCTAssertEqual(clockwise.heading(target: 179.9, progress: 0.5), 89.95, accuracy: 1e-8)
        XCTAssertEqual(clockwise.heading(target: 180.1, progress: 0.5), 90.05, accuracy: 1e-8)
        XCTAssertEqual(clockwise.heading(target: 180.1, progress: 1), 180.1, accuracy: 1e-8)
        // 反時計回りも同じ。
        var counter = HeadingTurn(start: 0, target: 180.1)
        XCTAssertEqual(counter.heading(target: 180.1, progress: 0.5), 270.05, accuracy: 1e-8)
        XCTAssertEqual(counter.heading(target: 179.9, progress: 0.5), 269.95, accuracy: 1e-8)
        XCTAssertEqual(counter.heading(target: 179.9, progress: 1), 179.9, accuracy: 1e-8)
    }

    func testHeadingTurnFollowsMovingTargetAcrossNorth() {
        var turn = HeadingTurn(start: 90, target: 10)
        XCTAssertEqual(turn.heading(target: 10, progress: 0), 90, accuracy: 1e-8)
        // 行き先が北をまたいで 350° へ動いても、近い向きで付いていく。
        XCTAssertEqual(turn.heading(target: 350, progress: 0.5), 40, accuracy: 1e-8)
        XCTAssertEqual(turn.heading(target: 350, progress: 1), 350, accuracy: 1e-8)
        // 読めなかった向きは無視する。
        XCTAssertEqual(turn.heading(target: .nan, progress: 1), 350, accuracy: 1e-8)
    }

    func testHeadingTurnStartsInPlaceWhenFirstTargetIsUnreadable() {
        var turn = HeadingTurn(start: 0, target: .nan)
        XCTAssertEqual(turn.heading(target: .nan, progress: 0.5), 0, accuracy: 1e-8)
        // あとから読めた向きへ回す。
        XCTAssertEqual(turn.heading(target: 90, progress: 0.5), 45, accuracy: 1e-8)
        XCTAssertEqual(turn.heading(target: 90, progress: 1), 90, accuracy: 1e-8)
        var infinite = HeadingTurn(start: 10, target: .infinity)
        XCTAssertEqual(infinite.heading(target: .nan, progress: 1), 10, accuracy: 1e-8)
    }

    /// center からの距離と方位で置いたときの、viewport から見た地点 place の画面上の位置(1km = 10pt、y は下向き)。
    private func planePoint(_ center: MapCenter, viewport: MapCenter, place: MapCenter, heading: Double) -> PlanOffset {
        let a = PanGeometry.observerOffset(center, viewport: viewport, heading: heading)
        let b = PanGeometry.observerOffset(center, viewport: place, heading: heading)
        return PlanOffset(x: (a.x - b.x) * 10, y: -(a.y - b.y) * 10)
    }

    private func away(_ km: Double, _ bearing: Double, from: MapCenter) -> MapCenter {
        PanGeometry.drag(from, dx: 0, dy: km, scale: 1, heading: bearing)
    }

    func testRedrawingTheMapImageFarAwayDoesNotRotateIt() {
        for bearing in [0.0, 60, 90, 200, 270] {
            for heading in [0.0, 37, 250] {
                let viewport = away(200, bearing, from: tokyo)
                for placeBearing in [0.0, 90, 215] {
                    let place = away(60, placeBearing, from: viewport)
                    // 山は現在地からの距離と方位で置く。
                    let mountain = planePoint(tokyo, viewport: viewport, place: place, heading: heading)
                    // 作り直す前(現在地が中心)、途中で一度作った画像、作り直した後(移動先が中心)。
                    for center in [tokyo, away(90, 120, from: tokyo), viewport] {
                        let drawn = PanGeometry.imageHeading(tokyo, viewport: viewport, imageCenter: center, heading: heading)
                        let point = planePoint(center, viewport: viewport, place: place, heading: drawn)
                        // 1km = 10pt なので、0.02km まで。補正しないと東西では 1km 以上ずれる。
                        XCTAssertEqual(point.x, mountain.x, accuracy: 0.2)
                        XCTAssertEqual(point.y, mountain.y, accuracy: 0.2)
                    }
                }
            }
        }
    }

    func testImageHeadingIsUnchangedWithoutPanning() {
        XCTAssertEqual(PanGeometry.imageHeading(tokyo, viewport: tokyo, imageCenter: tokyo, heading: 123), 123, accuracy: 1e-9)
    }

    func testConvergenceMatchesTheChangeOfBearing() {
        for (a, b) in [(tokyo, MapCenter(35, 137)), (tokyo, MapCenter(43, 145)), (MapCenter(-30, 179), MapCenter(-32, -179))] {
            let outward = GeoMath.bearingDeg(b.latitude, b.longitude, a.latitude, a.longitude) + 180
            let expected = Heading.delta(GeoMath.bearingDeg(a.latitude, a.longitude, b.latitude, b.longitude), Heading.normalize(outward))
            XCTAssertEqual(GeoMath.convergenceDeg(a.latitude, a.longitude, b.latitude, b.longitude), expected, accuracy: 1e-8)
        }
        XCTAssertEqual(GeoMath.convergenceDeg(35, 139, 35, 139), 0, accuracy: 1e-12)
    }

    func testOneFingerPanFollowsTheFingerFarFromTheObserver() {
        let start = away(500, 270, from: tokyo)
        for heading in [0.0, 75, 310] {
            let before = PanGeometry.observerOffset(tokyo, viewport: start, heading: heading)
            let next = PanGeometry.pan(tokyo, viewport: start, dx: 80, dy: -30, scale: 10, heading: heading)
            let after = PanGeometry.observerOffset(tokyo, viewport: next, heading: heading)
            XCTAssertEqual(after.x - before.x, 8, accuracy: 1e-6)
            XCTAssertEqual(after.y - before.y, 3, accuracy: 1e-6)
        }
        XCTAssertEqual(PanGeometry.pan(tokyo, viewport: start, dx: 0, dy: 0, scale: 10, heading: 0), start)
        XCTAssertEqual(PanGeometry.pan(tokyo, viewport: start, dx: .nan, dy: 0, scale: 10, heading: 0), start)
        XCTAssertEqual(PanGeometry.pan(tokyo, viewport: start, dx: 10, dy: 0, scale: 0, heading: 0), start)
    }
}
