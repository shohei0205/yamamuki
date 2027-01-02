// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class HeadingTests: XCTestCase {
    func testDeltaTakesShortestWay() {
        XCTAssertEqual(Heading.delta(359, 1), 2, accuracy: 1e-9)
        XCTAssertEqual(Heading.delta(1, 359), -2, accuracy: 1e-9)
        XCTAssertEqual(Heading.delta(0, 180), -180, accuracy: 1e-9)
    }

    func testDirectionIndexes() {
        XCTAssertEqual(Heading.directionIndex(0), 0)
        XCTAssertEqual(Heading.directionIndex(355), 0)
        XCTAssertEqual(Heading.directionIndex(20), 1)
        XCTAssertEqual(Heading.directionIndex(135), 6)
        XCTAssertEqual(Heading.directionIndex(-90), 12)
        XCTAssertEqual(Heading.directionIndex(340), 15)
    }

    /// 背面を `back` の方位へ向け、上へ `pitch`、時計回りの反対(右の辺が上)へ `roll` 傾けた端末の回転行列。
    private func rotation(back: Double, pitch: Double, roll: Double) -> [Double] {
        let (b, p, q) = (back * .pi / 180, pitch * .pi / 180, roll * .pi / 180)
        let forward = [sin(b) * cos(p), cos(b) * cos(p), sin(p)]
        let right = [cos(b), -sin(b), 0]
        let up = [-sin(b) * sin(p), -cos(b) * sin(p), cos(p)]
        let x = (0..<3).map { cos(q) * right[$0] + sin(q) * up[$0] }
        let y = (0..<3).map { -sin(q) * right[$0] + cos(q) * up[$0] }
        return (0..<3).flatMap { [x[$0], y[$0], -forward[$0]] }
    }

    private func assertAzimuth(_ expected: Double, _ r: [Double], screen: Int = 0, accuracy: Double = 1e-6,
                               _ message: String = "", line: UInt = #line) {
        guard let actual = Heading.azimuthFromRotationMatrix(r, screenRotationDeg: screen) else {
            return XCTFail("方位なし \(message)", line: line)
        }
        XCTAssertEqual(Heading.delta(expected, actual), 0, accuracy: accuracy, message, line: line)
    }

    func testAzimuthWhenFlat() {
        // 水平に置き、上端が北・東
        assertAzimuth(0, [1, 0, 0, 0, 1, 0, 0, 0, 1])
        assertAzimuth(90, [0, 1, 0, -1, 0, 0, 0, 0, 1])
        // 横画面では画面の上に当たる辺
        assertAzimuth(90, [1, 0, 0, 0, 1, 0, 0, 0, 1], screen: 90)
        assertAzimuth(180, [1, 0, 0, 0, 1, 0, 0, 0, 1], screen: 180)
        assertAzimuth(270, [1, 0, 0, 0, 1, 0, 0, 0, 1], screen: 270)
    }

    func testAzimuthWhenUpright() {
        // 縦に立てて背面が北・西
        assertAzimuth(0, [1, 0, 0, 0, 0, -1, 0, 1, 0])
        assertAzimuth(270, [0, 0, 1, -1, 0, 0, 0, 1, 0])
        // 横画面にして立てる
        assertAzimuth(0, [0, -1, 0, 0, 0, -1, 1, 0, 0], screen: 90)
        assertAzimuth(0, [0, 1, 0, 0, 0, -1, -1, 0, 0], screen: 270)
    }

    func testAzimuthKeepsBackDirectionWhenRolledUpright() {
        // 縦画面のまま背面を東に向けて、左右の横置きまで倒す。
        for roll in stride(from: -90.0, through: 90, by: 1) {
            assertAzimuth(90, rotation(back: 90, pitch: 0, roll: roll), "左右の傾き \(roll)°")
        }
    }

    func testSidewaysPhoneKeepsBearingWhenAimingUpAndDown() {
        // 縦画面のまま横に倒し、背面を上下 45° まで傾ける。
        for roll in [-90.0, 90] {
            for pitch in stride(from: -45.0, through: 45, by: 1) {
                assertAzimuth(350, rotation(back: 350, pitch: pitch, roll: roll), "左右 \(roll)° 上下 \(pitch)°")
            }
        }
    }

    func testAzimuthDoesNotFlipWhenLookingUp() {
        // 縦に持って見上げる。45° を超えても方位が裏返らない。
        for pitch in stride(from: 0.0, through: 85, by: 1) {
            assertAzimuth(120, rotation(back: 120, pitch: pitch, roll: 0), "上 \(pitch)°")
            assertAzimuth(120, rotation(back: 120, pitch: pitch, roll: 5), accuracy: 5.1, "上 \(pitch)°")
        }
    }

    func testAzimuthBlendsFromTopToBack() {
        // 上端が北から西へ 5° ずれた状態から、背面を北に向けて起こす。
        let (c, s) = (cos(5 * Double.pi / 180), sin(5 * Double.pi / 180))
        var previous = -5.0
        for tilt in 0...90 {
            let (a, b) = (cos(Double(tilt) * .pi / 180), sin(Double(tilt) * .pi / 180))
            let r = [c, -s, 0, a * s, a * c, -b, b * s, b * c, a]
            guard let azimuth = Heading.azimuthFromRotationMatrix(r) else { return XCTFail("傾き \(tilt)° で方位なし") }
            let angle = Heading.delta(0, azimuth)
            XCTAssertLessThan(abs(angle - previous), 0.2, "傾き \(tilt)°")
            if tilt == 0 { XCTAssertEqual(angle, -5, accuracy: 1e-6) }
            previous = angle
        }
        XCTAssertEqual(previous, 0, accuracy: 1e-6)
    }

    func testAzimuthIsNilWhenHorizontalPartsCancel() {
        // 上下を逆さに持って 45° 見下ろすと、上端と背面の水平成分が打ち消し合う。
        XCTAssertNil(Heading.azimuthFromRotationMatrix(rotation(back: 0, pitch: -45, roll: 180)))
    }

}

final class DialGeometryTests: XCTestCase {
    func testProjectRelativeToHeading() {
        let ahead = DialGeometry.project(distanceKm: 10, bearingDeg: 90, headingDeg: 90)
        XCTAssertEqual(ahead.x, 0, accuracy: 1e-9)
        XCTAssertEqual(ahead.y, 10, accuracy: 1e-9)

        let right = DialGeometry.project(distanceKm: 5, bearingDeg: 10, headingDeg: 280)
        XCTAssertEqual(right.x, 5, accuracy: 1e-9)
        XCTAssertEqual(right.y, 0, accuracy: 1e-9)

        let behind = DialGeometry.project(distanceKm: 3, bearingDeg: 180, headingDeg: 0)
        XCTAssertEqual(behind.y, -3, accuracy: 1e-9)
    }

    func testRotatingNorthUpPointsMatchesProjection() {
        for heading in [0.0, 45.0, 180.0, 359.9] {
            let forward = DialGeometry.project(distanceKm: 1, bearingDeg: heading, headingDeg: 0)
            let point = DialGeometry.project(distanceKm: 320, bearingDeg: 7, headingDeg: 0)
            let rotated = point.rotatedTo(forward)
            let expected = DialGeometry.project(distanceKm: 320, bearingDeg: 7, headingDeg: heading)
            XCTAssertEqual(expected.x, rotated.x, accuracy: 1e-9)
            XCTAssertEqual(expected.y, rotated.y, accuracy: 1e-9)
        }
    }

    func testZoomIsClamped() {
        XCTAssertEqual(DialGeometry.zoomedRange(15, zoom: 2), 7.5, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(3, zoom: 10), DialGeometry.minRangeKm, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(80, zoom: 0.5), 160, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(160, zoom: 0.5), 320, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(320, zoom: 0.5), 640, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(80, zoom: 0.1), 640, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(15, zoom: 0), 15, accuracy: 1e-9)
    }

    func testFetchRadiusCoversScreenCorners() {
        XCTAssertEqual(DialGeometry.fetchRadiusKm(DialGeometry.minRangeKm), 20)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(DialGeometry.defaultRangeKm), 50)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(80), 120)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(120), 180)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(160), 240)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(240), 340)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(320), 450)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(480), 680)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(DialGeometry.maxRangeKm), 900)
    }

    func testPanRefetchRespectsLoadedArea() {
        XCTAssertEqual(DialGeometry.panRefetchKm(40, loadedKm: 120), 1)
        XCTAssertEqual(DialGeometry.panRefetchKm(320, loadedKm: 450), 2)
        let radius = DialGeometry.fetchRadiusKm(320) + DialGeometry.panMarginKm(320)
        XCTAssertEqual(DialGeometry.panRefetchKm(320, loadedKm: radius), 32)
        XCTAssertEqual(DialGeometry.panLayoutStepDp(320), 48)
        XCTAssertEqual(DialGeometry.panLayoutStepDp(640), 96)
        XCTAssertEqual(DialGeometry.panRefetchKm(640, loadedKm: 1028), 128)
        XCTAssertEqual(DialGeometry.panRefetchKm(320, loadedKm: 240), 1)
    }

    func testRingSteps() {
        XCTAssertEqual(DialGeometry.ringStepKm(15), 5)
        XCTAssertEqual(DialGeometry.ringStepKm(3), 1)
        XCTAssertEqual(DialGeometry.ringStepKm(80), 20)
        XCTAssertEqual(DialGeometry.ringStepKm(160), 50)
        XCTAssertEqual(DialGeometry.ringStepKm(320), 100)
        XCTAssertEqual(DialGeometry.ringStepKm(DialGeometry.maxRangeKm), 200)
        XCTAssertEqual(DialGeometry.ringStepKm(0.5), 0.5)
        XCTAssertEqual(DialGeometry.ringLabel(0.5), "500m")
        XCTAssertEqual(DialGeometry.ringLabel(10), "10km")
    }

    func testTapeStepIsFineUpTo30Degrees() {
        XCTAssertEqual(DialGeometry.tapeStepDeg(15), 1)
        XCTAssertEqual(DialGeometry.tapeStepDeg(31), 5)
        XCTAssertEqual(DialGeometry.tapeStepDeg(60), 5)
        // 画素数から割り戻した幅は、30° をわずかに超えることがある。
        XCTAssertGreaterThan(1344.0 / (1344.0 / 30.0), 30)
        for widthPx in 300...3000 {
            XCTAssertEqual(DialGeometry.tapeStepDeg(Double(widthPx) / (Double(widthPx) / 30)), 1)
        }
    }

    func testTapeTicksWrapAroundNorth() {
        let ticks = DialGeometry.tapeTicks(headingDeg: 3, spanDeg: 20)
        XCTAssertEqual(ticks.map(\.angleDeg), [355, 0, 5, 10])
        XCTAssertEqual(ticks.map(\.offsetDeg), [-8, -3, 2, 7])
        XCTAssertEqual(DialGeometry.cardinalLabel(0), "N")
        XCTAssertEqual(DialGeometry.cardinalLabel(225), "SW")
        XCTAssertNil(DialGeometry.cardinalLabel(10))
    }
}

final class PeakLayoutTests: XCTestCase {
    private func m(_ name: String, _ ele: Double?, _ km: Double) -> NearbyMountain {
        NearbyMountain(mountain: Mountain(id: name, name: name, latitude: 0, longitude: 0, elevationM: ele), distanceKm: km, bearingDeg: 0)
    }

    func testElevationAngleAccountsForEarthCurve() {
        // 1km 先の 1000m 上は、ほぼ 45° に見える。
        XCTAssertEqual(GeoMath.elevationAngleDeg(observerAltitudeM: 0, targetElevationM: 1000, distanceKm: 1), 45, accuracy: 0.01)
        // 100km 先では、地球の丸みで約 683m 沈む(屈折で少し浮き上がった後の値)。
        XCTAssertEqual(GeoMath.elevationAngleDeg(observerAltitudeM: 0, targetElevationM: 682.8, distanceKm: 100), 0, accuracy: 0.001)
        XCTAssertLessThan(GeoMath.elevationAngleDeg(observerAltitudeM: 0, targetElevationM: 600, distanceKm: 100), 0)
        // 自分より低い山は負の角度になる。
        XCTAssertLessThan(GeoMath.elevationAngleDeg(observerAltitudeM: 1500, targetElevationM: 1400, distanceKm: 1), 0)
    }

    func testPriorityPrefersHigherLookingPeaks() {
        // 近くの低い山は、遠くの高い山より見かけが高いので先。標高不明は最後。
        let mountains = [m("富士", 3776, 80), m("不明", nil, 0.5), m("裏山", 300, 2), m("遠い丘", 300, 30)]
        XCTAssertEqual(PeakLayout.priorityOrder(mountains, observerAltitudeM: 0).map(\.mountain.name), ["裏山", "富士", "遠い丘", "不明"])
    }

    func testPriorityUsesObserverAltitude() {
        let near = m("近い", 1400, 1)
        let far = m("遠い", 2000, 20)
        XCTAssertEqual(PeakLayout.priorityOrder([far, near], observerAltitudeM: nil).map(\.mountain.name), ["近い", "遠い"])
        // 自分が 1500m にいると、1400m の山は見下ろすので後ろに回る。
        XCTAssertEqual(PeakLayout.priorityOrder([near, far], observerAltitudeM: 1500).map(\.mountain.name), ["遠い", "近い"])
    }

    func testKeptPeaksGetBonus() {
        let a = m("A", 1000, 10)
        let b = m("B", 1010, 10)
        XCTAssertEqual(PeakLayout.priorityOrder([a, b], observerAltitudeM: 0).map(\.mountain.name), ["B", "A"])
        // 前回選んだ A は、わずかな差なら B より先に残る。
        XCTAssertEqual(PeakLayout.priorityOrder([a, b], observerAltitudeM: 0, keptIds: [a.mountain.id]).map(\.mountain.name), ["A", "B"])
    }

    func testCandidatesAreLimitedByReachAndCount() {
        let all = [m("遠い", 3000, 30), m("低い", 100, 3), m("近い", 1000, 2)]
        XCTAssertEqual(PeakLayout.candidates(all, observerAltitudeM: 0, keptIds: [], reachKm: 10, limit: 5).map(\.mountain.name), ["近い", "低い"])
        XCTAssertEqual(PeakLayout.candidates(all, observerAltitudeM: 0, keptIds: [], reachKm: 50, limit: 1).map(\.mountain.name), ["近い"])
    }

    func testCandidatesAroundScreenCenter() {
        // 現在地のそばの高い山は、画面の周りの円(現在地から北東 60km の点を中心に 5km)の外なので選ばない。
        func at(_ id: Int64, _ name: String, _ ele: Double, _ km: Double, _ bearing: Double) -> NearbyMountain {
            NearbyMountain(mountain: Mountain(id: "osm:\(id)", name: name, latitude: 0, longitude: 0, elevationM: ele), distanceKm: km, bearingDeg: bearing)
        }
        let all = [at(1, "手前", 2000, 5, 180), at(2, "筑波山", 877, 60, 45), at(3, "宝篋山", 461, 62, 47), at(4, "外", 900, 60, 60)]
        XCTAssertEqual(PeakLayout.candidates(all, observerAltitudeM: 0, keptIds: [], reachKm: 70, limit: 1).map(\.mountain.name), ["手前"])
        XCTAssertEqual(PeakLayout.candidates(all, observerAltitudeM: 0, keptIds: [], reachKm: 5, limit: 2, centerKm: 60, centerBearingDeg: 45)
            .map(\.mountain.name), ["筑波山", "宝篋山"])
    }

    func testCandidatesKeepDrawnPeaks() {
        let high = m("高い", 3000, 10), mid = m("中", 2000, 10), low = m("低い", 1000, 10), out = m("外", 500, 40)
        // 前回描いた「低い」は上限によらず残し、残りの枠を優先順に埋める。円の外の山は描いていても残さない。
        let drawn: Set<String> = [low.mountain.id, out.mountain.id]
        XCTAssertEqual(PeakLayout.candidates([high, mid, low, out], observerAltitudeM: 0, keptIds: [], reachKm: 20, limit: 2, drawnIds: drawn)
            .map(\.mountain.name), ["高い", "低い"])
    }

    func testForwardBonusFadesToTheEdgeOfTheFan() {
        XCTAssertEqual(PeakLayout.forwardBonus(bearingDeg: 0, headingDeg: 0), 1, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.forwardBonus(bearingDeg: 15, headingDeg: 0), 0.5, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.forwardBonus(bearingDeg: 350, headingDeg: 0), 2.0 / 3, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.forwardBonus(bearingDeg: 45, headingDeg: 0), 0, accuracy: 1e-9)
    }

    func testHeadingUpPrefersPeaksAhead() {
        // 横の山のほうが少し高く見えても、ヘディングアップでは正面の山を先にする。
        let ahead = NearbyMountain(mountain: Mountain(id: "osm:1", name: "正面", latitude: 0, longitude: 0, elevationM: 1000), distanceKm: 10, bearingDeg: 0)
        let side = NearbyMountain(mountain: Mountain(id: "osm:2", name: "横", latitude: 0, longitude: 0, elevationM: 1100), distanceKm: 10, bearingDeg: 90)
        XCTAssertEqual(PeakLayout.priorityOrder([ahead, side], observerAltitudeM: 0).map(\.mountain.name), ["横", "正面"])
        XCTAssertEqual(PeakLayout.priorityOrder([ahead, side], observerAltitudeM: 0, headingDeg: 0).map(\.mountain.name), ["正面", "横"])
        XCTAssertEqual(PeakLayout.candidates([ahead, side], observerAltitudeM: 0, keptIds: [], reachKm: 20, limit: 1, headingDeg: 0)
            .map(\.mountain.name), ["正面"])
    }

    func testHeightBonusGrowsWithRange() {
        XCTAssertEqual(PeakLayout.heightBonus(elevationM: 2000, rangeKm: 20), 0, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.heightBonus(elevationM: 2000, rangeKm: 40), 2, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.heightBonus(elevationM: 2000, rangeKm: 60), 4, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.heightBonus(elevationM: 2000, rangeKm: 80), 4, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.heightBonus(elevationM: nil, rangeKm: 80), 0, accuracy: 1e-9)
    }

    func testWideRangePrefersHighPeaksFarAway() {
        // 近くの低い山のほうが高く見えても、表示範囲が広いときは遠くの高い山を先にする。
        let near = NearbyMountain(mountain: Mountain(id: "osm:1", name: "近くの低い山", latitude: 0, longitude: 0, elevationM: 400), distanceKm: 5, bearingDeg: 0)
        let far = NearbyMountain(mountain: Mountain(id: "osm:2", name: "遠くの高い山", latitude: 0, longitude: 0, elevationM: 2500), distanceKm: 70, bearingDeg: 0)
        XCTAssertEqual(PeakLayout.priorityOrder([near, far], observerAltitudeM: 0, rangeKm: 15).map(\.mountain.name), ["近くの低い山", "遠くの高い山"])
        XCTAssertEqual(PeakLayout.priorityOrder([near, far], observerAltitudeM: 0, rangeKm: 80).map(\.mountain.name), ["遠くの高い山", "近くの低い山"])
    }

    func testSearchRadiusDuringZoom() {
        XCTAssertEqual(PeakLayout.searchRadius(required: 100, padding: 5, previous: 0, moved: 0), 115)
        XCTAssertNil(PeakLayout.searchRadius(required: 110, padding: 5, previous: 115, moved: 5))
        XCTAssertNil(PeakLayout.searchRadius(required: 90, padding: 5, previous: 115, moved: 1))
        XCTAssertEqual(PeakLayout.searchRadius(required: 110, padding: 5, previous: 115, moved: 6), 126.5)
        XCTAssertEqual(PeakLayout.searchRadius(required: 20, padding: 5, previous: 115, moved: 0), 25)
    }

    func testPlaneDistance() {
        XCTAssertEqual(PeakLayout.planeDistanceKm(3, 0, 4, 90), 5, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.planeDistanceKm(1, 350, 1, 170), 2, accuracy: 1e-9)
        XCTAssertEqual(PeakLayout.planeDistanceKm(7, 30, 7, 30), 0, accuracy: 1e-9)
    }

    func testNeighbors() {
        func at(_ name: String, _ lat: Double) -> NearbyMountain {
            NearbyMountain(mountain: Mountain(id: name, name: name, latitude: lat, longitude: 137, elevationM: 1000), distanceKm: 5, bearingDeg: 0)
        }
        XCTAssertTrue(PeakLayout.areNeighbors(at("奥穂高岳", 36.2894), at("ジャンダルム", 36.2862)))
        XCTAssertFalse(PeakLayout.areNeighbors(at("奥穂高岳", 36.2894), at("遠い山", 36.40)))
    }

    private struct Group: Equatable {
        let peak: String
        let members: [String]
        init(_ peak: String, _ members: [String] = []) {
            self.peak = peak
            self.members = members
        }
    }

    /// 名前の 1 文字目が同じ山を同じ山塊とし、名前の数字を標高とみなす。箱は x の位置に幅 10。
    private func place(_ visible: [String], _ xs: [String: Double], limit: Int = 10, drawn: Set<String> = [], margin: Double = 0,
                       tags: [String: Int] = [:]) -> [Group] {
        PeakLayout.placeVisible(
            visible, limit: limit,
            box: { ScreenBox(left: xs[$0]!, top: 0, right: xs[$0]! + 10, bottom: 10) },
            drawnBefore: { drawn.contains($0) },
            neighbors: { $0.first == $1.first },
            elevationM: { Double($0.dropFirst()) },
            margin: margin,
            tagCount: { tags[$0] ?? 0 }
        ).map { Group($0.peak, $0.members) }
    }

    func testIconsCoverSeparateAreasAndKeepTheirPlaces() throws {
        func select(_ dx: Double, _ limit: Int, _ previous: Set<String>) throws -> Set<String> {
            let grid = try XCTUnwrap(PeakIconSpacing(rangeKm: 320, width: 600, height: 800))
            grid.reserve(x: 20 + dx, y: 50)
            for (i, x) in [21, 50, 80, 220, 250, 480].enumerated() {
                grid.offer(id: String(i), x: Double(x) + dx, y: 50)
            }
            return grid.select(limit: limit, previous: previous)
        }
        let first = try select(0, 2, [])
        XCTAssertEqual(first, ["3", "5"])
        XCTAssertEqual(try select(12, 2, first), first)
        XCTAssertEqual(try select(0, 2, ["4"]), ["4", "5"])
        XCTAssertEqual(try select(0, 5, first), ["1", "2", "3", "4", "5"])
        XCTAssertEqual(try select(0, 4, first).count, 4)
    }

    func testIconLimitDecreasesAsRangeGrows() {
        XCTAssertEqual(PeakIconSpacing.iconLimit(40), Int.max)
        XCTAssertEqual(PeakIconSpacing.iconLimit(60), 225)
        XCTAssertEqual(PeakIconSpacing.iconLimit(80), 150)
        XCTAssertEqual(PeakIconSpacing.iconLimit(120), 115)
        XCTAssertEqual(PeakIconSpacing.iconLimit(160), 80)
        XCTAssertEqual(PeakIconSpacing.iconLimit(240), 60)
        XCTAssertEqual(PeakIconSpacing.iconLimit(320), 40)
        XCTAssertEqual(PeakIconSpacing.iconLimit(640), 40)
    }

    func testPanReusesLayoutAtTheBoundaryAndRefreshesAfterRelease() {
        let pan = PeakPan()
        let origin = PlanOffset(x: 800, y: 1200)
        let moved = PlanOffset(x: 800, y: 1152)
        XCTAssertNil(pan.shift(origin, time: 0, limit: 48, canReuse: false))
        XCTAssertEqual(pan.shift(moved, time: 0.01, limit: 48, canReuse: true), PlanOffset(x: 0, y: -48))
        XCTAssertEqual(pan.shift(moved, time: 0.06, limit: 48, canReuse: true), PlanOffset(x: 0, y: -48))
        XCTAssertNil(pan.shift(moved, time: 0.10, limit: 48, canReuse: true))
        XCTAssertNil(pan.shift(PlanOffset(x: 835, y: 1187), time: 0.12, limit: 48, canReuse: true))
    }

    func testPanUsesTotalShiftUntilStopOrLayoutChange() {
        let pan = PeakPan()
        func step(_ x: Double, _ t: Double, _ reuse: Bool = true) -> PlanOffset? {
            pan.shift(PlanOffset(x: x, y: 5), time: t, limit: 48, canReuse: reuse)
        }
        XCTAssertNil(step(100, 0, false))
        XCTAssertEqual(step(110, 0.02), PlanOffset(x: 10, y: 0))
        XCTAssertEqual(step(140, 0.04), PlanOffset(x: 40, y: 0))
        XCTAssertNil(step(150, 0.06))
        XCTAssertEqual(step(145, 0.08), PlanOffset(x: -5, y: 0))
        XCTAssertTrue(pan.moving)
        XCTAssertNil(step(145, 0.17))
        XCTAssertEqual(step(145, 0.175), PlanOffset(x: 0, y: 0))
        XCTAssertFalse(pan.moving)
        XCTAssertNil(step(148, 0.18, false))
    }

    func testPanPreparesTheNextLabelsAndFadesOnlyNearButtons() {
        let view = ScreenBox(left: 0, top: 100, right: 400, bottom: 640)
        let prepared = PeakLayout.panBounds(view, step: 96)
        XCTAssertFalse(PeakLayout.iconIntersects(view, x: 510, y: 400, halfWidth: 15, height: 25))
        XCTAssertTrue(PeakLayout.iconIntersects(prepared, x: 510, y: 400, halfWidth: 15, height: 25))
        XCTAssertTrue(PeakLayout.iconIntersects(view, x: 510 - 96, y: 400, halfWidth: 15, height: 25))
        XCTAssertEqual(PeakLayout.bottomAlpha(left: 122, right: 200, sideWidth: 72, aboveSide: -20, aboveCenter: 40), 1)
        XCTAssertEqual(PeakLayout.bottomAlpha(left: 67, right: 200, sideWidth: 72, aboveSide: 12, aboveCenter: 90), 0.5)
        XCTAssertEqual(PeakLayout.bottomAlpha(left: 67, right: 200, sideWidth: 72, aboveSide: -1, aboveCenter: 90), 0)
        XCTAssertEqual(PeakLayout.bottomAlpha(left: 162, right: 200, sideWidth: 72, aboveSide: -50, aboveCenter: 0), 0)
    }

    func testLabelsStayOpaqueThroughTheLastPixelAndHiddenLabelsCannotBeTapped() {
        let view = ScreenBox(left: 0, top: 100, right: 400, bottom: 640)
        XCTAssertEqual(PeakLayout.labelBounds(view, halfWidth: 40, height: 40),
                       ScreenBox(left: -40, top: 60, right: 440, bottom: 640))
        for box in [ScreenBox(left: -79, top: 101, right: 1, bottom: 140),
                    ScreenBox(left: 399, top: 101, right: 479, bottom: 140),
                    ScreenBox(left: 100, top: 61, right: 180, bottom: 101)] {
            let alpha = PeakLayout.bottomAlpha(left: box.left, right: 400 - box.right, sideWidth: 72, aboveSide: 100, aboveCenter: 150)
            XCTAssertEqual(alpha, 1)
            XCTAssertTrue(PeakLayout.labelTarget(view, box: box, alpha: alpha))
        }
        XCTAssertFalse(PeakLayout.labelTarget(view, box: ScreenBox(left: 0, top: 60, right: 80, bottom: 100), alpha: 1))
        let bottom = ScreenBox(left: 120, top: 570, right: 200, bottom: 610)
        XCTAssertFalse(PeakLayout.labelTarget(view, box: bottom, alpha: 0))
        XCTAssertTrue(PeakLayout.labelTarget(view, box: bottom, alpha: 0.5))
    }

    func testPartlyVisibleIconsRemainAtAllFourEdges() throws {
        let view = ScreenBox(left: 0, top: 100, right: 400, bottom: 640)
        func visible(_ x: Double, _ y: Double) -> Bool {
            PeakLayout.iconIntersects(view, x: x, y: y, halfWidth: 15, height: 25)
        }
        XCTAssertTrue(visible(200, 101))
        XCTAssertTrue(visible(-14, 300))
        XCTAssertTrue(visible(414, 300))
        XCTAssertTrue(visible(200, 664))
        XCTAssertFalse(visible(200, 100))
        XCTAssertFalse(visible(-15, 300))
        XCTAssertFalse(visible(415, 300))
        XCTAssertFalse(visible(200, 665))
        let grid = try XCTUnwrap(PeakIconSpacing(rangeKm: 40.1, width: 400, height: 640))
        XCTAssertTrue(grid.place(x: -14, y: 664))
        XCTAssertTrue(grid.place(x: 414, y: 664))
        XCTAssertFalse(grid.place(x: 413, y: 664))
    }

    func testIconSpacingKeepsPriorityAcrossCellEdges() throws {
        XCTAssertNil(PeakIconSpacing(rangeKm: 40, width: 400, height: 640))
        let spacing = try XCTUnwrap(PeakIconSpacing(rangeKm: 320, width: 400, height: 640))
        XCTAssertTrue(spacing.place(x: 21, y: 15))
        XCTAssertFalse(spacing.place(x: 23, y: 17))
        XCTAssertFalse(spacing.place(x: 0, y: 0))
        XCTAssertTrue(spacing.place(x: 43, y: 15))
        XCTAssertTrue(spacing.place(x: 21, y: 31))
        XCTAssertTrue(spacing.place(x: 400, y: 640))
        XCTAssertFalse(spacing.place(x: 399, y: 639))
    }

    func testGroupListKeepsOrderAndRefreshesDistances() {
        let all = (0..<17000).map { i -> NearbyMountain in
            let mountain = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137, elevationM: 1000)
            return NearbyMountain(mountain: mountain, distanceKm: 10, bearingDeg: 0)
        }
        let tapped = Array(all.suffix(500).reversed())
        let group = PeakGroupList(tapped)
        XCTAssertEqual(group.peaks, tapped)
        XCTAssertEqual(group.updated(all)?.peaks, tapped)
        let moved = NearbyMountain(mountain: tapped.last!.mountain, distanceKm: 5, bearingDeg: 0)
        let partial = group.updated([moved, tapped[0]])
        XCTAssertEqual(partial?.peaks, [tapped[0], moved])
        XCTAssertEqual(partial?.updated(all)?.peaks, tapped)
        XCTAssertNil(group.updated([]))
    }

    func testWideGroupsKeepMembersAcrossViewportEdgesAndReturnTrips() {
        // 3 km 以上離れた山でも、山名が重なれば画面外の山も含めてまとめる。
        let peaks = (0...3).map { i -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + Double(i) * 0.1, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        func layout(_ input: [NearbyMountain]) -> PeakLayout.WideGroups {
            PeakLayout.WideGroups(input, margin: 0) {
                let x = Double($0.mountain.id)! * 6
                return ScreenBox(left: x, top: 0, right: x + 10, bottom: 10)
            }
        }
        let groups = layout(peaks)
        func screen(_ start: Int) -> [String] {
            groups.visibleIds { (start...(start + 2)).contains(Int($0)!) }
        }
        XCTAssertEqual(screen(0), ["0", "2"])
        XCTAssertEqual(screen(1), ["2"])
        XCTAssertEqual(screen(0), ["0", "2"])
        XCTAssertEqual(groups.members["0"], [peaks[1]])
        XCTAssertEqual(groups.members["2"], [peaks[3]])
        XCTAssertEqual(groups.owners, ["1": "0", "3": "2"])
        XCTAssertEqual(groups.members, layout(Array(peaks.reversed())).members)
    }

    func testDisplacedNeighborDoesNotHideTheNextPeak() {
        // 0 が 1 を隠す。1 に譲っていた 2 は 0 と重ならず、低い 3 より先に置ける。
        var peaks: [NearbyMountain] = []
        for (i, km) in [0.0, 4.0, 6.0, 8.0].enumerated() {
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + km / 90,
                             elevationM: 3000 - Double(i))
            peaks.append(NearbyMountain(mountain: m, distanceKm: km, bearingDeg: 90))
        }
        let labels = PeakLayout.MapLabels(peaks) { _ in ScreenBox(left: -25, top: -5, right: 25, bottom: 5) }
        let shape = PeakLayout.LabelShape(radius: 3, iconHalfWidth: 4)
        let reused = PeakLayout.WideGroups(labels, margin: 0, scale: 10, shape: shape)
        let direct = PeakLayout.WideGroups(peaks, margin: 0, scale: 10, rotatable: true, shape: shape) {
            let x = $0.distanceKm * 10
            return ScreenBox(left: x - 25, top: -5, right: x + 25, bottom: 5)
        }
        for groups in [reused, direct] {
            XCTAssertEqual(Set(groups.representatives.keys), ["0", "2"])
            XCTAssertEqual(groups.owners, ["1": "0", "3": "2"])
        }
    }

    func testMapLabelsReuseMeasurementsWithoutChangingGroups() {
        var peaks: [NearbyMountain] = []
        for i in (0..<250).reversed() {
            let lat = 36 + Double(i / 20) * 0.01
            let lon = 137 + Double(i % 20) * 0.01
            let m = Mountain(id: String(i), name: "山\(i)", latitude: lat, longitude: lon,
                elevationM: 3000 - Double(i % 8), tags: i % 7 == 0 ? ["百名山"] : [])
            peaks.append(m.seen(fromLatitude: 36.05, longitude: 137.1))
        }
        var calls = 0
        let labels = PeakLayout.MapLabels(peaks) { _ in
            calls += 1
            return ScreenBox(left: -26, top: -20, right: 26, bottom: 22)
        }
        let shape = PeakLayout.LabelShape(radius: 10, iconHalfWidth: 15)
        for scale in [320.0, 32.0, 1.0, 64.0] {
            let reused = PeakLayout.WideGroups(labels, margin: 4, scale: scale, shape: shape)
            let direct = PeakLayout.WideGroups(peaks, margin: 4, scale: scale, rotatable: true, shape: shape) {
                let o = DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: 0)
                let x = o.x * scale, y = -o.y * scale
                return ScreenBox(left: x - 26, top: y - 20, right: x + 26, bottom: y + 22)
            }
            XCTAssertEqual(direct.ordered, reused.ordered)
            XCTAssertEqual(direct.members, reused.members)
            XCTAssertEqual(direct.owners, reused.owners)
            XCTAssertEqual(peaks.count, reused.representatives.count + reused.owners.count)
        }
        XCTAssertEqual(peaks.count, calls)
    }

    func testRotatePreparedPeaksUntilTheCornersLeaveTheMargin() throws {
        let pan = PeakPan()
        let view = ScreenBox(left: 0, top: 0, right: 100, bottom: 100)
        let start = PlanOffset(x: 50, y: 50)
        let moved = PlanOffset(x: 52, y: 51)
        XCTAssertNil(pan.shift(start, time: 0, limit: 60, canReuse: false, heading: 359, view: view))
        let shift = try XCTUnwrap(pan.shift(moved, time: 0.01, limit: 60, canReuse: true, heading: 29, view: view))
        let delta = pan.displacement(shift, x: 70, y: 50)
        XCTAssertEqual(52 + 10 * sqrt(3.0), 70 + delta.x, accuracy: 1e-6)
        XCTAssertEqual(41, 50 + delta.y, accuracy: 1e-6)
        XCTAssertNil(pan.shift(moved, time: 0.02, limit: 60, canReuse: true, heading: 89, view: view))
        XCTAssertNotNil(pan.shift(moved, time: 0.03, limit: 60, canReuse: true, heading: 91, view: view))
        XCTAssertNil(pan.shift(moved, time: 0.12, limit: 60, canReuse: true, heading: 91, view: view))
    }

    func testPrepareManualMapOnlyAtWideRanges() {
        XCTAssertFalse(DialGeometry.prepareManualMap(319.9))
        XCTAssertTrue(DialGeometry.prepareManualMap(320))
        XCTAssertTrue(DialGeometry.prepareManualMap(640))
    }

    func testDenseMapDrawingKeepsAllRepresentativesAndCounts() {
        var peaks: [NearbyMountain] = []
        for i in 0..<400 {
            let lat = 36 + Double(i / 20) * 0.01
            let lon = 137 + Double(i % 20) * 0.01
            let mountain = Mountain(id: String(i), name: "山\(i)", latitude: lat, longitude: lon, elevationM: 3000 - Double(i))
            peaks.append(mountain.seen(fromLatitude: 36.05, longitude: 137.1))
        }
        let labels = PeakLayout.MapLabels(peaks) { _ in ScreenBox(left: -26, top: -20, right: 26, bottom: 22) }
        let shape = PeakLayout.LabelShape(radius: 10, iconHalfWidth: 15)
        let full = PeakLayout.WideGroups(labels, margin: 4, scale: 3, shape: shape)
        let dense = PeakLayout.WideGroups(labels, margin: 4, scale: 3, shape: shape, iconScale: 1.5)
        XCTAssertEqual(full.ordered, full.drawing)
        XCTAssertLessThan(dense.drawing.count, peaks.count)
        XCTAssertTrue(full.representatives.values.allSatisfy { dense.drawing.contains($0) })
        XCTAssertEqual(full.members, dense.members)
        XCTAssertEqual(full.owners, dense.owners)
        XCTAssertEqual(dense.drawing.map { DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: 0) }, dense.drawingNorth)
    }

    func testHeadingLayoutKeepsMembersAndOnlyProjectsDrawnPeaks() {
        func peak(_ id: String, _ height: Double, _ bearing: Double, _ distance: Double = 100) -> NearbyMountain {
            let mountain = Mountain(id: id, name: id, latitude: 36, longitude: 137, elevationM: height)
            return NearbyMountain(mountain: mountain, distanceKm: distance, bearingDeg: bearing)
        }
        let high = peak("high", 3000, 0), low = peak("low", 1500, 0)
        let south = peak("south", 2000, 180), icon = peak("icon", 500, 0, 40)
        let peaks = [low, high, south, icon]
        let north = peaks.map { DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: 0) }
        func layout(_ heading: Double, _ previous: PeakLayout.HeadingLayout? = nil) -> PeakLayout.HeadingLayout {
            PeakLayout.HeadingLayout(peaks, north: north, heading: heading, rangeKm: 200, width: 600, height: 900,
                bottom: 800, altitude: 0, limit: 1, previous: previous, margin: 4,
                icon: { _ in ScreenBox(left: -15, top: -25, right: 15, bottom: 0) },
                label: { _ in ScreenBox(left: -25, top: -25, right: 25, bottom: 20) })
        }
        let first = layout(359)
        XCTAssertEqual(Set(first.representatives.keys), ["high"])
        XCTAssertEqual(first.members["high"], [low])
        XCTAssertEqual(first.owners["low"], "high")
        XCTAssertEqual(first.icons, ["icon"])
        XCTAssertEqual(Set(first.ordered.map { $0.mountain.id }), ["high", "icon"])
        XCTAssertEqual(layout(180, first).ordered, [south])
    }

    func testRapidZoomOutDoesNotDrawAllPreviousLabels() {
        let peaks = (0..<1600).map { i -> NearbyMountain in
            let lat = 36 + Double(i / 40) * 0.01
            let lon = 137 + Double(i % 40) * 0.01
            let m = Mountain(id: String(i), name: String(i), latitude: lat, longitude: lon, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: 1, bearingDeg: 0)
        }
        let groups = PeakLayout.WideGroups(peaks, margin: 4, scale: 320, rotatable: true) {
            let i = Int($0.mountain.id)!
            let x = Double(i % 40) * 100
            let y = Double(i / 40) * 100
            return ScreenBox(left: x - 20, top: y - 12, right: x + 20, bottom: y)
        }
        XCTAssertEqual(groups.representatives.count, 1600)
        XCTAssertEqual(groups.duringZoom(peaks, current: 310), peaks)
        XCTAssertEqual(groups.duringZoom(peaks, current: 1), [peaks[0]])
        XCTAssertEqual(groups.duringZoom(peaks, current: 320), peaks)
    }

    func testRotationWithPinchNoiseKeepsLayoutScaleAndIconSpacing() throws {
        XCTAssertEqual(PeakLayout.groupScale(100, previous: nil), 100)
        for angle in stride(from: 0, through: 360, by: 5) {
            let forward = DialGeometry.project(distanceKm: 1, bearingDeg: Double(angle), headingDeg: 0)
            XCTAssertEqual(PeakLayout.groupScale(100 + 3 * forward.x, previous: 100), 100)
            let spacing = try XCTUnwrap(PeakIconSpacing(rangeKm: 160, width: 320, height: 640, forward: forward))
            spacing.reserve(x: 160, y: 320)
            // 横の 19 pt は間引き、縦の 19 pt は残す。回転しても同じ 1 山を残す。
            let east = PlanOffset(x: 19, y: 0).rotatedTo(forward)
            let north = PlanOffset(x: 0, y: 19).rotatedTo(forward)
            spacing.offer(id: "east", x: 160 + east.x, y: 320 - east.y)
            spacing.offer(id: "north", x: 160 + north.x, y: 320 - north.y)
            XCTAssertEqual(spacing.select(limit: 40, previous: []), ["north"])
        }
        XCTAssertEqual(PeakLayout.groupScale(95, previous: 100), 95)
        XCTAssertEqual(PeakLayout.groupScale(105, previous: 100), 105)
    }

    func testRoundedLabelsLeaveRoomBesideIconsWhileRotating() {
        let high = NearbyMountain(mountain: Mountain(id: "a", name: "槍ヶ岳", latitude: 36.34, longitude: 137.65,
            elevationM: 3180), distanceKm: 0, bearingDeg: 0)
        let low = NearbyMountain(mountain: Mountain(id: "b", name: "大喰岳", latitude: 36.33, longitude: 137.65,
            elevationM: 3101), distanceKm: 1, bearingDeg: 0)
        let shape = PeakLayout.LabelShape(radius: 10, iconHalfWidth: 15)
        func layout(_ angle: Double, _ gap: Double) -> PeakLayout.WideGroups {
            PeakLayout.WideGroups([low, high], margin: 4, scale: gap, rotatable: true, shape: shape) {
                let p = DialGeometry.project(distanceKm: $0.distanceKm * gap, bearingDeg: $0.bearingDeg, headingDeg: angle)
                return ScreenBox(left: p.x - 26.5, top: p.y - 25, right: p.x + 26.5, bottom: p.y + 22)
            }
        }
        for angle in stride(from: 0, through: 360, by: 5) {
            let groups = layout(Double(angle), 65)
            XCTAssertEqual(groups.visibleIds { _ in true }, ["a", "b"])
            XCTAssertEqual(groups.duringZoom(groups.ordered, current: 65), [high, low])
            XCTAssertEqual(groups.duringZoom(groups.ordered, current: 60), [high])
            XCTAssertEqual(layout(Double(angle), 60).members["a"], [low])
        }
    }

    func testRotationKeepsRepresentativesMembersAndCounts() {
        let peaks = [0.0, 32.0, 47.0, 48.0, 150.0, 151.0].enumerated().map { i, km -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + km / 90, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: km, bearingDeg: 90)
        }
        for angle in stride(from: 0, through: 360, by: 5) {
            let groups = PeakLayout.WideGroups(peaks, margin: 0, rotatable: true) {
                let o = DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: Double(angle))
                return ScreenBox(left: o.x - 20, top: -o.y - 12, right: o.x + 20, bottom: -o.y)
            }
            XCTAssertEqual(groups.visibleIds { _ in true }, ["0", "2", "4"])
            XCTAssertEqual(groups.owners, ["1": "0", "3": "2", "5": "4"])
            XCTAssertEqual(groups.visibleIds { _ in true }.map(groups.otherCount), [1, 1, 1])
        }
    }

    func testNameTakesPriorityOverCountForIconOverlap() {
        let names = [ScreenBox(left: 0, top: 0, right: 20, bottom: 10)]
        let counts = [ScreenBox(left: 0, top: 10, right: 20, bottom: 20)]
        func overlap(_ y: Double) -> PeakLayout.IconOverlap {
            PeakLayout.iconOverlap(ScreenBox(left: 5, top: y, right: 15, bottom: y + 8), names: names, counts: counts)
        }
        XCTAssertEqual(overlap(11), .count)
        XCTAssertEqual(overlap(6), .name)
        XCTAssertEqual(overlap(21), .none)
    }

    func testShowCountsForAllGroupedPeaks() {
        let peaks = [0.0, 1.0, 45.0, 46.0, 120.0].enumerated().map { i, km -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + km / 90, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: km, bearingDeg: 90)
        }
        let groups = PeakLayout.WideGroups(peaks, margin: 0, rotatable: true) {
            ScreenBox(left: $0.distanceKm - 20, top: -12, right: $0.distanceKm + 20, bottom: 0)
        }
        XCTAssertEqual(groups.visibleIds { _ in true }.map(groups.otherCount), [1, 1, 0])
        XCTAssertEqual(groups.owners, ["1": "0", "3": "2"])
    }

    func testCountVisibilityDoesNotDependOnTheNextLabelBeingOnScreen() {
        let peaks = (0...3).map { i -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + Double(i) * 0.05, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        let groups = PeakLayout.WideGroups(peaks, margin: 0) {
            let y = Int($0.mountain.id)! < 2 ? 0.0 : 14.0
            return ScreenBox(left: 0, top: y, right: 10, bottom: y + 10)
        }
        XCTAssertEqual(groups.visibleIds { _ in true }.map(groups.otherCount), [1, 1])
        XCTAssertEqual(groups.visibleIds { $0 == "0" }, ["0"])
        XCTAssertEqual(groups.visibleIds { _ in true }, ["0", "2"])
        XCTAssertEqual(groups.visibleIds { _ in true }.map(groups.otherCount), [1, 1])
        XCTAssertEqual(groups.members["0"], [peaks[1]])
    }

    func testManualGroupsFollowLabelOverlapAtEveryScale() {
        let peaks = [0.0, 0.01, 0.5].enumerated().map { i, km -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + km / 90, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: km, bearingDeg: 90)
        }
        for range in [2.0, 20.0, 39.9, 40.0, 40.1, 160.0, 640.0] {
            let groups = PeakLayout.WideGroups(peaks, margin: 4) {
                let x = $0.distanceKm * 640 / range
                return ScreenBox(left: x - 20, top: 0, right: x + 20, bottom: 30)
            }
            XCTAssertEqual(groups.owners["1"], "0")
            XCTAssertEqual(groups.visibleIds { _ in true }, range == 2 ? ["0", "2"] : ["0"])
            XCTAssertEqual(groups.visibleIds { $0 == "1" }, [])
            XCTAssertEqual(groups.representatives.count + groups.owners.count, peaks.count)
        }
    }

    func testWidePanKeepsAllRepresentativesBeyondTheSettingsLimit() {
        let peaks = (0...49).map { i -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + Double(i) * 0.05, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        let groups = PeakLayout.WideGroups(peaks, margin: 0) {
            let x = Double($0.mountain.id)! * 20
            return ScreenBox(left: x, top: 0, right: x + 10, bottom: 10)
        }
        let before = groups.visibleIds { Int($0)! >= 10 }
        let after = groups.visibleIds { _ in true }
        XCTAssertEqual(before.count, 40)
        XCTAssertEqual(after.count, 50)
        XCTAssertEqual(before, after.filter { Int($0)! >= 10 })
    }

    func testWideGridMatchesFullScanAtNegativeCoordinatesAndMargins() {
        let peaks = (0..<120).map { i -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 35, longitude: 130 + Double(i) * 0.05, elevationM: 3000 - Double(i))
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        func box(_ m: NearbyMountain) -> ScreenBox {
            let i = Int(m.mountain.id)!
            let x = Double(i % 12 - 6) * 10
            let y = Double(i / 12 - 5) * 9
            return ScreenBox(left: x, top: y, right: x + 8 + Double(i % 3), bottom: y + 7)
        }
        let expected = PeakLayout.placeVisible(peaks, limit: peaks.count, box: box, drawnBefore: { _ in false },
            neighbors: PeakLayout.areNeighbors, elevationM: { $0.mountain.elevationM }, margin: 3, mountain: { $0.mountain })
        let groups = PeakLayout.WideGroups(peaks, margin: 3, box: box)
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: expected.map { ($0.peak.mountain.id, $0.members) }), groups.members)
        XCTAssertEqual(peaks.count, groups.representatives.count + groups.owners.count)
    }

    func testWideGroupsUseVisibleOwnersOnly() {
        let peaks = [2000.0, 3000.0, 1000.0].enumerated().map { i, height -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + Double(i) * 0.005, elevationM: height)
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        let owners = PeakLayout.nearbyOwners(peaks)
        XCTAssertEqual(owners, ["0": "1", "2": "1"])
        func place(_ input: [NearbyMountain], _ gap: Double) -> [NearbyMountain] {
            PeakLayout.placeVisible(
                input, limit: 3,
                box: {
                    let x = Double($0.mountain.id)! * gap
                    return ScreenBox(left: x, top: 0, right: x + 10, bottom: 10)
                },
                drawnBefore: { _ in false },
                neighbors: { _, _ in XCTFail("距離の再計算"); return false },
                elevationM: { $0.mountain.elevationM },
                nearbyOwners: owners,
                mountain: { $0.mountain }
            ).map { $0.peak }
        }
        XCTAssertEqual(place(peaks, 0), [peaks[1]])
        XCTAssertEqual(place([peaks[0], peaks[2]], 0), [peaks[0]])
        XCTAssertEqual(place(peaks, 20).count, 3)
    }

    func testOverlappingPeakBelongsToHighestNeighbor() {
        let peaks = [2000.0, 3000.0, 1000.0].enumerated().map { i, height -> NearbyMountain in
            let m = Mountain(id: String(i), name: String(i), latitude: 36, longitude: 137 + Double(i) * 0.005, elevationM: height)
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        let groups = PeakLayout.placeVisible(
            peaks, limit: 2,
            box: {
                let x = [0.0, 12.0, 6.0][Int($0.mountain.id)!]
                return ScreenBox(left: x, top: 0, right: x + 10, bottom: 10)
            },
            drawnBefore: { _ in false },
            neighbors: { PeakLayout.areNeighbors($0, $1) },
            elevationM: { $0.mountain.elevationM },
            mountain: { $0.mountain }
        )
        XCTAssertEqual(groups.map { $0.peak }, [peaks[0], peaks[1]])
        XCTAssertEqual(groups.map { $0.members }, [[], [peaks[2]]])
    }

    func testNearbyCellsPreserveGroupsAndReduceDistanceChecks() {
        let peaks = (0..<400).map { i -> NearbyMountain in
            let lat = 36.0 + Double(i / 20) * 0.02
            let lon = 137.0 + Double(i % 20) * 0.02
            let m = Mountain(id: String(i), name: String(i), latitude: lat, longitude: lon, elevationM: 1000 + Double(i))
            return NearbyMountain(mountain: m, distanceKm: 10, bearingDeg: 0)
        }
        var checks = 0
        func place(_ mountain: ((NearbyMountain) -> Mountain)?) -> [Group] {
            PeakLayout.placeVisible(
                peaks, limit: 15,
                box: { _ in ScreenBox(left: 0, top: 0, right: 10, bottom: 10) },
                drawnBefore: { _ in false },
                neighbors: { a, b in
                    checks += 1
                    return PeakLayout.areNeighbors(a, b)
                },
                elevationM: { $0.mountain.elevationM },
                mountain: mountain
            ).map { Group($0.peak.mountain.id, $0.members.map { $0.mountain.id }) }
        }
        let expected = place(nil)
        let allChecks = checks
        checks = 0
        XCTAssertEqual(place { $0.mountain }, expected)
        XCTAssertLessThan(checks, allChecks / 4)
    }

    func testPlaceVisibleGroupsOverlapsAtCurrentHeading() {
        let xs = ["A1": 0.0, "B1": 5, "C1": 20]
        // B1 は A1 と重なるので山名を省き、A1 にまとめる。
        XCTAssertEqual(place(["A1", "B1", "C1"], xs), [Group("A1", ["B1"]), Group("C1")])
        // 上限で省いた C1 は、どの山とも重ならないのでまとめない。
        XCTAssertEqual(place(["A1", "B1", "C1"], xs, limit: 1), [Group("A1", ["B1"])])
    }

    func testPlaceVisibleKeepsDrawnPeaks() {
        let xs = ["A1": 0.0, "B1": 5, "C1": 40]
        // 前回描いた B1 は、優先度の高い A1 が入ってきても残る。順は優先順のまま。
        XCTAssertEqual(place(["A1", "B1", "C1"], xs, drawn: ["B1", "C1"]), [Group("B1", ["A1"]), Group("C1")])
        // 上限に達しているときも、前回描いた山を先に残す。
        XCTAssertEqual(place(["A1", "C1"], xs, limit: 1, drawn: ["C1"]), [Group("C1")])
    }

    func testPlaceVisibleNeedsMarginForNewPeaks() {
        let xs = ["A1": 0.0, "B1": 12]
        // 2pt しか離れていない B1 は、新しく出すときは余白 4pt に足りないので山名を出さないが、描いているなら残す。
        XCTAssertEqual(place(["A1", "B1"], xs, drawn: ["A1"], margin: 4), [Group("A1", ["B1"])])
        XCTAssertEqual(place(["A1", "B1"], xs, drawn: ["A1", "B1"], margin: 4), [Group("A1"), Group("B1")])
    }

    func testPlaceVisiblePrefersHigherNeighbor() {
        let xs = ["A2900": 0.0, "A3190": 5]
        // 仰角で先に来る A2900 が描いてあっても、そばの高い A3190 と重なるなら A3190 を出す。
        XCTAssertEqual(place(["A2900", "A3190"], xs, drawn: ["A2900"]), [Group("A3190", ["A2900"])])
    }

    func testPlaceVisibleResolvesChainOfNeighborsByHeight() {
        // A1 < A2 < A3 が鎖のように並び、A1 と A2、A2 と A3 は重なるが、A1 と A3 は重ならない。
        // 並ぶ順によらず、A3 を残して A2 を省き、A2 が省かれたので A1 は残す。
        let xs = ["A1": 0.0, "A2": 8, "A3": 16]
        XCTAssertEqual(place(["A1", "A2", "A3"], xs), [Group("A1"), Group("A3", ["A2"])])
        XCTAssertEqual(place(["A3", "A2", "A1"], xs), [Group("A3", ["A2"]), Group("A1")])
    }

    func testPlaceVisibleDoesNotLetOtherMassifsDominate() {
        // 別の山塊の高い山は、重なっても優先しない(優先順で先に置いた山が残る)。
        let xs = ["A1000": 0.0, "B3000": 5]
        XCTAssertEqual(place(["A1000", "B3000"], xs), [Group("A1000", ["B3000"])])
    }

    func testTagCountCountsDistinctTags() {
        func count(_ tags: String...) -> Int {
            Mountain(id: "osm:1", name: "山", latitude: 0, longitude: 0, elevationM: 1000, tags: tags).tagCount
        }
        XCTAssertEqual(count(), 0)
        XCTAssertEqual(count("日本百名山"), 1)
        XCTAssertEqual(count("日本百名山", "日本百名山", ""), 1)
        XCTAssertEqual(count("日本百名山", "花の百名山"), 2)
    }

    func testPriorityOrderAddsBonusPerTag() {
        func at(_ name: String, _ ele: Double, _ km: Double, _ tags: String...) -> NearbyMountain {
            NearbyMountain(mountain: Mountain(id: name, name: name, latitude: 0, longitude: 0, elevationM: ele, tags: tags),
                           distanceKm: km, bearingDeg: 0)
        }
        let near = at("裏山", 600, 2)
        let plain = at("遠い山", 1500, 40)
        let one = at("百名山", 1500, 40, "日本百名山")
        let two = at("二つ", 1200, 50, "日本百名山", "花の百名山")
        let high = at("高い山", 2500, 40)
        // タグ 1 つにつき仰角に 3° を上乗せする。すぐ近くの大きく見える山(約 17°)は、タグの付いた遠くの山より先のまま。
        XCTAssertEqual(PeakLayout.priorityOrder([plain, high, one, two, near], observerAltitudeM: 0).map(\.mountain.name),
                       ["裏山", "二つ", "百名山", "高い山", "遠い山"])
        // 候補の枠が足りないときも、同じ見かけの高さならタグの付いた山を先に選ぶ。
        XCTAssertEqual(PeakLayout.candidates([plain, one], observerAltitudeM: 0, keptIds: [], reachKm: 100, limit: 1).map(\.mountain.name),
                       ["百名山"])
        // タグの無い山データでは、今までと同じ順。
        XCTAssertEqual(PeakLayout.priorityOrder([plain, high, near], observerAltitudeM: 0).map(\.mountain.name),
                       ["裏山", "高い山", "遠い山"])
    }

    func testPlaceVisiblePrefersTaggedNeighbor() {
        let xs = ["A2900": 0.0, "A3190": 5]
        // そばの高い A3190 より、タグの付いた A2900 を代表にする。
        XCTAssertEqual(place(["A3190", "A2900"], xs, tags: ["A2900": 1]), [Group("A2900", ["A3190"])])
        // タグの数が多いほうを代表にする。
        XCTAssertEqual(place(["A3190", "A2900"], xs, tags: ["A2900": 2, "A3190": 1]), [Group("A2900", ["A3190"])])
        // タグの数が同じなら、今までどおり高い山を代表にする。
        XCTAssertEqual(place(["A2900", "A3190"], xs, tags: ["A2900": 1, "A3190": 1]), [Group("A3190", ["A2900"])])
    }

    func testPlaceVisiblePrefersTaggedPeakOverDrawnPeak() {
        let xs = ["A1000": 0.0, "B800": 5, "C1": 40]
        // 別の山塊でも、重なるならタグの付いた B800 の山名を出す。前回描いた A1000 より先にする。
        XCTAssertEqual(place(["B800", "A1000", "C1"], xs, drawn: ["A1000", "C1"], tags: ["B800": 1]), [Group("B800", ["A1000"]), Group("C1")])
        // 上限に達しているときも、タグの付いた山を先に残す。
        XCTAssertEqual(place(["B800", "A1000", "C1"], xs, limit: 1, drawn: ["A1000", "C1"], tags: ["B800": 1]), [Group("B800", ["A1000"])])
    }

    func testIconAlpha() {
        XCTAssertEqual(PeakLayout.iconAlpha(-1), 0.32)
        XCTAssertEqual(PeakLayout.iconAlpha(1.5), 0.52, accuracy: 1e-8)
        XCTAssertEqual(PeakLayout.iconAlpha(4), 0.72, accuracy: 1e-8)
        XCTAssertEqual(PeakLayout.iconAlpha(4, .name), 0.15)
        XCTAssertEqual(PeakLayout.iconAlpha(0), 0.32)
        XCTAssertEqual(PeakLayout.iconAlpha(3, .count), 0.72, accuracy: 1e-8)
    }

    func testElevationClass() {
        func cls(_ ele: Double?) -> ElevationClass {
            Mountain(id: "osm:1", name: "山", latitude: 0, longitude: 0, elevationM: ele).elevationClass
        }
        XCTAssertEqual(cls(nil), .low)
        XCTAssertEqual(cls(999.9), .low)
        XCTAssertEqual(cls(1000), .middle)
        XCTAssertEqual(cls(1999.9), .middle)
        XCTAssertEqual(cls(2000), .high)
        XCTAssertEqual(cls(3776), .high)
    }

    func testFollowsGroupsWhileZoomingOutPastTheLimit() {
        let previous = [PeakGroup(peak: "a1", members: ["b1", "c1"]), PeakGroup(peak: "d1", members: [])]
        // 並び順が変わっても代表と仲間はそのまま。画面を出た山は外し、新しく入った山は追加しない。
        let current = ["b": "b2", "a": "a2", "e": "e2"]
        let groups = PeakLayout.followGroups(previous, current: current) { String($0.prefix(1)) }
        XCTAssertEqual(groups.map { $0.peak }, ["a2"])
        XCTAssertEqual(groups.first?.members, ["b2"])
    }
}
