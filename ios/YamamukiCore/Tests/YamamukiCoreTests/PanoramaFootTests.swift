// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の PanoramaFootTest と同じ確認。
final class PanoramaFootTests: XCTestCase {
    private func grid(_ height: (Double, Double) -> Double) -> PanoramaGrid {
        let ring = PanoramaRing(halfKm: 1, samples: 81)
        return PanoramaGrid(rings: [ring], heights: [(0..<(81 * 81)).map { i in
            Float(height(Double(i % 81) * ring.stepKm - ring.halfKm, ring.halfKm - Double(i / 81) * ring.stepKm))
        }])
    }

    func testHarunaGroundIsLoweredWithoutMovingTheEye() {
        // 榛名山の登録標高と、地形 z11・z9 で補間した足もとの標高。
        let eye = TerrainPanorama.eyeAltitude(1218.51)
        for center in [1248.6484375, 1339.4322509765625] {
            let original = grid { _, _ in center }
            let lowered = PanoramaFoot.lowered(original, eyeM: eye)
            XCTAssertEqual(lowered.heightAt(0, 0), eye - PanoramaFoot.clearanceM, accuracy: 1e-3)
            XCTAssertEqual(lowered.heightAt(0.25, 0), center, accuracy: 1e-3)
            XCTAssertEqual(PanoramaFoot.of(original, eyeM: eye).lower(center + 40, distanceKm: 0.05), center + 40)
        }
    }

    func testTargetIsTheMedianWithinTheDepth() throws {
        // 視点 1,000 m、周りの中央値が 996 m ならそのまま、980 m なら 10 m 下まで、視点より高ければ 2 m 下まで。
        XCTAssertEqual(try XCTUnwrap(PanoramaFoot.of(grid { _, _ in 996 }, eyeM: 1000).targetM), 996, accuracy: 1e-3)
        XCTAssertEqual(try XCTUnwrap(PanoramaFoot.of(grid { _, _ in 980 }, eyeM: 1000).targetM), 990, accuracy: 1e-3)
        XCTAssertEqual(try XCTUnwrap(PanoramaFoot.of(grid { _, _ in 1050 }, eyeM: 1000).targetM), 998, accuracy: 1e-3)
        // 北だけにある深い谷には引っ張られない。
        XCTAssertEqual(try XCTUnwrap(PanoramaFoot.of(grid { _, n in n > 0.09 ? 500 : 996 }, eyeM: 1000).targetM), 996, accuracy: 1e-3)
    }

    func testLowersOnlyHighGroundNearTheEye() {
        let foot = PanoramaFoot(eyeM: 1000, targetM: 990)
        XCTAssertEqual(foot.lower(1000, distanceKm: 0), 990, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(1000, distanceKm: 0.1), 990, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(1000, distanceKm: 0.15), 995, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(1000, distanceKm: 0.2), 1000, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(1000, distanceKm: 5), 1000, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(950, distanceKm: 0.05), 950, accuracy: 1e-9)
        XCTAssertTrue(foot.lower(.nan, distanceKm: 0.05).isNaN)
    }

    func testFewKnownDirectionsUseEachPoint() {
        // 東側の 3 方向だけ標高が分かる。
        let foot = PanoramaFoot.of(grid { e, _ in e > 0.02 ? 995 : .nan }, eyeM: 1000)
        XCTAssertNil(foot.targetM)
        // 半径の 2 割(20 m)を引いた高さを、視点の 10〜2 m 下に収める。
        XCTAssertEqual(foot.lower(995, distanceKm: 0.05), 990, accuracy: 1e-9)
        // 視点より 15 m 高い所は、下げる量(995 m までの 20 m)を 84.375 % に減らす。
        XCTAssertEqual(foot.lower(1015, distanceKm: 0.05), 998.125, accuracy: 1e-9)
    }

    func testKeepsGroundWellAboveTheEye() {
        let foot = PanoramaFoot(eyeM: 1000, targetM: 990)
        XCTAssertEqual(foot.lower(1010, distanceKm: 0.05), 990, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(1020, distanceKm: 0.05), 1005, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(1030, distanceKm: 0.05), 1030, accuracy: 1e-9)
        // もとの地形が高いほど、下げたあとも高い(途中で上下が入れ替わらない)。
        let lowered = (0...40).map { foot.lower(1000 + Double($0), distanceKm: 0.05) }
        XCTAssertTrue(zip(lowered, lowered.dropFirst()).allSatisfy { $1 >= $0 }, "lowered=\(lowered)")
    }

    func testRockPeakInFrontKeepsItsHeight() throws {
        // 視点の北 100 m に、高さ 100 m・底の半径 100 m の円すいの岩峰がある(槍ヶ岳の穂先を近くから見上げるとき)。
        let original = grid { e, n in 1000 + 100 * max(0, 1 - hypot(e, n - 0.1) / 0.1) }
        let eye = TerrainPanorama.eyeAltitude(1000)
        let lowered = PanoramaFoot.lowered(original, eyeM: eye)
        XCTAssertEqual(lowered.heightAt(0, 0.1), 1100, accuracy: 1e-3)
        let peak = NearbyMountain(mountain: Mountain(id: "rock", name: "rock", latitude: 0, longitude: 0, elevationM: 1100),
                                  distanceKm: 0.1, bearingDeg: 0)
        let found = TerrainPanorama.visiblePeaks(lowered, eyeM: eye, peaks: [peak])
        XCTAssertEqual(try XCTUnwrap(found.first).angleDeg,
                       GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: 1100, distanceKm: 0.1), accuracy: 1e-9)
    }

    func testCoastalLandDoesNotBecomeSea() {
        let foot = PanoramaFoot.of(grid { _, _ in 0 }, eyeM: 5.6)
        XCTAssertEqual(foot.lower(2, distanceKm: 0.03), 0.1, accuracy: 1e-9)
        XCTAssertEqual(foot.lower(-1, distanceKm: 0.03), -1, accuracy: 1e-9)
    }

    func testRidgeInFrontNoLongerHidesTheView() {
        // 視点の北 50〜100 m に、目の高さより高い尾根がある。
        let original = grid { _, n in n >= 0.04 && n <= 0.11 ? 1008 : 1000 - 200 * max(0, n) }
        let eye = TerrainPanorama.eyeAltitude(1000)
        XCTAssertFalse(TerrainPanorama.isVisible(original, eyeM: eye, distanceKm: 0.9, bearingDeg: 0, targetM: 990))
        let before = original.heightAt(0, 0.075)
        let lowered = PanoramaFoot.lowered(original, eyeM: eye)
        XCTAssertTrue(TerrainPanorama.isVisible(lowered, eyeM: eye, distanceKm: 0.9, bearingDeg: 0, targetM: 990))
        XCTAssertEqual(before, original.heightAt(0, 0.075), "もとの格子は変えない")
        for km in [0.2, 0.5] { XCTAssertEqual(original.heightAt(km, km), lowered.heightAt(km, km)) }
    }

    func testImageBottomIncludesTheEdgeOfTheLoweredGround() {
        // 25 m 先まで緩く、その先は東だけ急に落ちる山頂(奥穂高岳に似た形)。下げた地面の縁は、東では -15° より低い。
        let original = grid { e, n in
            let d = hypot(e, n)
            let east = e > 2.5 * abs(n)
            return 1000 - 40 * d - max(0, d - 0.025) * (east ? 380 : 60) - max(0, d - 0.05) * (east ? 480 : 0)
        }
        let eye = TerrainPanorama.eyeAltitude(1000)
        let lowered = PanoramaFoot.lowered(original, eyeM: eye)
        // いちばん近い地面を見る角度だけでは、下端が広がらない。
        XCTAssertEqual(TerrainPanorama.fitView([5], lowestDeg: TerrainPanorama.lowestGroundDeg(original, eyeM: eye)), PanoramaView())
        let edge = TerrainPanorama.footEdgeDeg(lowered, eyeM: eye)
        XCTAssertTrue(edge < -15 && edge > -19, "edge=\(edge)")
        XCTAssertEqual(TerrainPanorama.footBottomDeg(measured: original, lowered: lowered, eyeM: eye), edge)
        let view = TerrainPanorama.fitView([5], lowestDeg: edge)
        XCTAssertTrue(view.bottomDeg <= edge - 1 && view.bottomDeg >= -20, "bottom=\(view.bottomDeg)")
        // 縁が画像に入っていれば、どの方位でも下端の行に足もとの地面が写る。
        for bearing in 0..<360 {
            let r = (Double(bearing) + 0.5) * .pi / 180
            var near = -Double.infinity
            for m in 1...200 {
                let km = Double(m) / 1000
                near = max(near, GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: lowered.heightAt(km * sin(r), km * cos(r)),
                                                           distanceKm: km))
            }
            XCTAssertTrue(near > view.bottomDeg, "bearing=\(bearing) near=\(near)")
        }
        // 地形データが無ければ NaN。
        let empty = grid { _, _ in .nan }
        XCTAssertTrue(TerrainPanorama.footBottomDeg(measured: empty, lowered: empty, eyeM: eye).isNaN)
    }

    func testNearbyPeakLabelFollowsTheLoweredGround() throws {
        // 視点から 100 m の所にある山頂。札は下げた地面の高さに付ける。
        let eye = TerrainPanorama.eyeAltitude(1000)
        let lowered = PanoramaFoot.lowered(grid { e, n in 1000 - 100 * hypot(e, n) }, eyeM: eye)
        let peak = NearbyMountain(mountain: Mountain(id: "near", name: "near", latitude: 0, longitude: 0, elevationM: 1002),
                                  distanceKm: 0.1, bearingDeg: 90)
        let found = TerrainPanorama.visiblePeaks(lowered, eyeM: eye, peaks: [peak])
        XCTAssertEqual(found.count, 1)
        let target = try XCTUnwrap(lowered.foot?.targetM)
        XCTAssertEqual(try XCTUnwrap(found.first).angleDeg,
                       GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: target, distanceKm: 0.1), accuracy: 1e-9)
    }

    func testLabelDoesNotFloatWhenTheDataIsLowerThanTheSummit() throws {
        // 視点の北 100 m に、公表の標高より地形データが低い山頂がある。札と地面の差は、下げる前より広がらない。
        let eye = TerrainPanorama.eyeAltitude(1000)
        for ground in [1008.0, 1015, 1025, 1040] {
            let original = grid { e, n in 1000 + (ground - 1000) * max(0, 1 - hypot(e, n - 0.1) / 0.1) }
            let lowered = PanoramaFoot.lowered(original, eyeM: eye)
            for gap in [0.0, 10, 20] {
                let summit = lowered.loweredSummitM(ground + gap, distanceKm: 0.1, bearingDeg: 0)
                let floating = summit - lowered.heightAt(0, 0.1)
                XCTAssertTrue(floating >= -1e-3 && floating <= gap + 1e-3, "ground=\(ground) gap=\(gap) floating=\(floating)")
                let peak = NearbyMountain(mountain: Mountain(id: "near", name: "near", latitude: 0, longitude: 0, elevationM: ground + gap),
                                          distanceKm: 0.1, bearingDeg: 0)
                let found = TerrainPanorama.visiblePeaks(lowered, eyeM: eye, peaks: [peak])
                XCTAssertEqual(try XCTUnwrap(found.first).angleDeg,
                               GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: summit, distanceKm: 0.1), accuracy: 1e-9)
            }
            // 下げる範囲の外の山と、下げていない格子では変えない。
            XCTAssertEqual(lowered.loweredSummitM(1030, distanceKm: 0.5, bearingDeg: 0), 1030, accuracy: 1e-9)
            XCTAssertEqual(original.loweredSummitM(1030, distanceKm: 0.1, bearingDeg: 0), 1030, accuracy: 1e-9)
        }
    }
}
