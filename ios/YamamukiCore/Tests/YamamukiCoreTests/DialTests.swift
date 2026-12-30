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

    func testPhotoDirectionIsRoundedBelow360() {
        XCTAssertEqual(Heading.photoDirection(123.456), 123.46, accuracy: 1e-9)
        XCTAssertEqual(Heading.photoDirection(359.996), 0, accuracy: 1e-9)
        XCTAssertEqual(Heading.photoDirection(-0.01), 359.99, accuracy: 1e-9)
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

    func testZoomIsClamped() {
        XCTAssertEqual(DialGeometry.zoomedRange(15, zoom: 2), 7.5, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(3, zoom: 10), DialGeometry.minRangeKm, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(60, zoom: 0.1), DialGeometry.maxRangeKm, accuracy: 1e-9)
        XCTAssertEqual(DialGeometry.zoomedRange(15, zoom: 0), 15, accuracy: 1e-9)
    }

    func testFetchRadiusCoversScreenCorners() {
        XCTAssertEqual(DialGeometry.fetchRadiusKm(DialGeometry.minRangeKm), 20)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(DialGeometry.defaultRangeKm), 50)
        XCTAssertEqual(DialGeometry.fetchRadiusKm(DialGeometry.maxRangeKm), 120)
    }

    func testRingSteps() {
        XCTAssertEqual(DialGeometry.ringStepKm(15), 5)
        XCTAssertEqual(DialGeometry.ringStepKm(3), 1)
        XCTAssertEqual(DialGeometry.ringStepKm(80), 20)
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
