// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の TerrainPanoramaTest と同じ確認。
final class TerrainPanoramaTests: XCTestCase {
    func testResumedRaysMatchFullTraversal() {
        for altitude in [eye, 1200.0, eye] {
            for (top, bottom) in [(8.0, -8.0), (8.0, 1.0), (-1.0, -8.0)] {
                let v = PanoramaView(degPerPx: 0.125, topDeg: top, bottomDeg: bottom, leftDeg: 355, spanDeg: 10)
                let expected = TerrainPanorama.render(grid, eyeM: altitude, view: v, palette: .view)
                var pixels = [UInt32](repeating: 0, count: v.width * v.height)
                pixels.withUnsafeMutableBufferPointer {
                    TerrainPanorama.render(grid, eyeM: altitude, view: v, palette: .view, into: $0, rememberRays: true)
                }
                XCTAssertEqual(expected, pixels)
            }
        }
        // 200 km まで延ばしても、140 km までにたどる地点は変わらない。
        XCTAssertEqual(TerrainPanorama.distances.filter { $0 <= 140 }.count, 1060)
        XCTAssertEqual(TerrainPanorama.distances.count, 1131)
    }

    func testShadeTablesMatchDirectColor() {
        let p = PanoramaPalette([(0, 0), (2550, 0xFFFFFF)], sea: 0, haze: 0, skyHorizon: 0, shadeStrength: 0.5)
        for h in [0.0, 4.9, 5.1, 100.5, 2549.0, 5000.0] {
            for s in [0.0, 0.7, 1.0, 1.6] {
                let c = (min(h / 2550, 1) * 255).rounded()
                let lit = UInt32(min((c * (1 + (s - 1) * 0.5)).rounded(), 255))
                XCTAssertEqual(0xFF00_0000 | (lit * 0x010101), p.surface(h, sea: false, shade: s, forest: .nan, water: 0, reflection: 0))
            }
        }
    }

    /// 標高 100 m の平地の、北へ 10 km の所に高さ 1,100 m・裾の半径 3 km の円すいの山がある地形。
    private static func ground(_ east: Double, _ north: Double) -> Double {
        100 + max(0, 1000 * (1 - hypot(east, north - 10) / 3))
    }

    private let rings = [PanoramaRing(halfKm: 2, samples: 81), PanoramaRing(halfKm: 20, samples: 401)]
    private lazy var grid = PanoramaGrid(rings: rings, heights: rings.map { ring in
        (0..<(ring.samples * ring.samples)).map { i in
            let a = i % ring.samples
            let b = i / ring.samples
            return Float(Self.ground(Double(a) * ring.stepKm - ring.halfKm, ring.halfKm - Double(b) * ring.stepKm))
        }
    })
    private let eye = TerrainPanorama.eyeAltitude(100)

    func testEyeStaysFixedAtHaruna() {
        // 榛名山の登録標高と地形 z11 での補間値。従来は足もとを下げても地面の中にいた。
        let summit = 1218.51
        let terrain = 1248.6484375
        let flat = PanoramaGrid(rings: [PanoramaRing(halfKm: 1, samples: 81)],
                                heights: [[Float](repeating: Float(terrain), count: 81 * 81)])
        let eyeM = TerrainPanorama.eyeAltitude(summit, terrainM: flat.heightAt(0, 0))
        XCTAssertEqual(eyeM, summit + TerrainPanorama.eyeAboveGroundM)
        let lowered = PanoramaFoot.lowered(flat, eyeM: eyeM)
        XCTAssertLessThanOrEqual(lowered.heightAt(0, 0), eyeM - 1.99)
        XCTAssertEqual(lowered.heightAt(0, 0.25), terrain)
        XCTAssertEqual(PanoramaFoot.of(flat, eyeM: eyeM).lower(terrain + 40, distanceKm: 0.05), terrain + 40)
        XCTAssertEqual(TerrainPanorama.eyeAltitude(summit), TerrainPanorama.eyeAltitude(summit, terrainM: 1217.45))
        XCTAssertEqual(TerrainPanorama.eyeAltitude(summit), TerrainPanorama.eyeAltitude(summit, terrainM: .nan))
        XCTAssertEqual(TerrainPanorama.eyeAltitude(terrain), TerrainPanorama.eyeAltitude(nil, terrainM: terrain))
        XCTAssertEqual(TerrainPanorama.eyeAltitude(terrain), TerrainPanorama.eyeAltitude(.nan, terrainM: terrain))
        XCTAssertEqual(TerrainPanorama.eyeAboveGroundM, TerrainPanorama.eyeAltitude(nil, terrainM: .nan))
    }

    func testHeightsFromFinestRing() {
        XCTAssertEqual(grid.heightAt(0.5, -1), 100, accuracy: 1e-3)
        XCTAssertEqual(grid.heightAt(0, 10), 1100, accuracy: 1)
        XCTAssertEqual(grid.heightAt(1.5, 10), 600, accuracy: 10)
        XCTAssertTrue(grid.heightAt(25, 0).isNaN, "格子の外")
        XCTAssertEqual(grid.stepAt(1, 1), 0.05, accuracy: 1e-9)
        XCTAssertEqual(grid.stepAt(5, 1), 0.1, accuracy: 1e-9)
    }

    func testDrawsMountainWhereItIsSeen() {
        let view = PanoramaView(degPerPx: 0.1, topDeg: 10, bottomDeg: -5)
        let image = TerrainPanorama.render(grid, eyeM: eye, view: view, palette: .view)
        let x = Int(view.x(0))
        let peakRow = Int(view.y(GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: 1100, distanceKm: 10)).rounded())
        // 山頂の少し上は空、少し下は地面
        XCTAssertEqual(image[(peakRow - 3) * view.width + x], TerrainPanorama.sky)
        XCTAssertNotEqual(image[(peakRow + 3) * view.width + x], TerrainPanorama.sky)
        // 東には山が無いので、同じ高さは空
        let east = Int(view.x(90))
        XCTAssertEqual(image[(peakRow + 3) * view.width + east], TerrainPanorama.sky)
        // 地平線の下は地面で埋まる
        let below = Int(view.y(-1))
        XCTAssertNotEqual(image[below * view.width + east], TerrainPanorama.sky)
    }

    func testHidesPeaksBehindNearMountain() {
        XCTAssertFalse(TerrainPanorama.isVisible(grid, eyeM: eye, distanceKm: 15, bearingDeg: 0, targetM: 500), "山の向こうの低い山")
        XCTAssertTrue(TerrainPanorama.isVisible(grid, eyeM: eye, distanceKm: 15, bearingDeg: 0, targetM: 3000), "山より高く見える山")
        XCTAssertTrue(TerrainPanorama.isVisible(grid, eyeM: eye, distanceKm: 5, bearingDeg: 0, targetM: 300), "手前の山")
        XCTAssertTrue(TerrainPanorama.isVisible(grid, eyeM: eye, distanceKm: 15, bearingDeg: 90, targetM: 500), "山の無い方角")
        XCTAssertTrue(TerrainPanorama.isVisible(grid, eyeM: eye, distanceKm: 10, bearingDeg: 0, targetM: 1100), "山頂そのもの")
        XCTAssertFalse(TerrainPanorama.isVisible(grid, eyeM: eye, distanceKm: 30, bearingDeg: 90, targetM: 500), "格子の外")
    }

    /// 一辺 `halfKm` km・`samples` 点の 1 段だけの格子。標高は `height`(東・北の km から m)。
    private func singleRing(_ halfKm: Double, _ samples: Int, _ height: (Double, Double) -> Double) -> PanoramaGrid {
        let ring = PanoramaRing(halfKm: halfKm, samples: samples)
        return PanoramaGrid(rings: [ring], heights: [(0..<(samples * samples)).map { i in
            Float(height(Double(i % samples) * ring.stepKm - halfKm, halfKm - Double(i / samples) * ring.stepKm))
        }])
    }

    func testSkipUnusedSurfaceColors() {
        let p = PanoramaPalette.view
        let reflected = PanoramaPalette.blend(p.sea, p.skyHorizon, 0.4)
        for forest in [0.0, 0.35, 1.0] {
            let land = PanoramaPalette.blend(p.openStops[0].rgb, p.forestStops[0].rgb, forest)
            for water in [0.0, 0.65, 1.0] {
                XCTAssertEqual(PanoramaPalette.blend(land, reflected, water),
                               p.surface(0, sea: false, shade: 1, forest: forest, water: water, reflection: 0.4))
            }
        }
        XCTAssertEqual(reflected, p.surface(0, sea: true, shade: 0.3, forest: 0, water: 0, reflection: 0.4))
        let map: UInt32 = 0xFF56789A
        XCTAssertEqual(map, p.draped(0, map: map, sea: false, shade: 1, strength: 0.7))
        XCTAssertEqual(map, p.draped(0, map: map, sea: true, shade: 0.3, strength: 0.7))
    }

    func testSharedShadeMatchesFourHeights() {
        let light = (0.3, -0.4, 0.8)
        for east in [0.0, 0.123, 1.999, 2.01, 2.213, 19.99] {
            for north in [-0.721, 0.0, 9.367] {
                let s = grid.stepAt(east, north)
                let dx = (grid.heightAt(east + s, north) - grid.heightAt(east - s, north)) / (2 * s * 1000)
                let dy = (grid.heightAt(east, north + s) - grid.heightAt(east, north - s)) / (2 * s * 1000)
                let lambert = (-dx * light.0 - dy * light.1 + light.2) / (dx * dx + dy * dy + 1).squareRoot()
                let expected = lambert.isNaN ? 1 : min(max(lambert / light.2, 0), 1.6)
                XCTAssertEqual(grid.shade(east, north, light), expected)
            }
        }
    }

    func testHeightAtEveryCornerAndJustOutside() {
        let ring = PanoramaRing(halfKm: 1, samples: 4)
        let terrain = PanoramaGrid(rings: [ring], heights: [(0..<16).map { Float($0) }])
        XCTAssertEqual(terrain.heightAt(-1, 1), 0)
        XCTAssertEqual(terrain.heightAt(1, 1), 3)
        XCTAssertEqual(terrain.heightAt(-1, -1), 12)
        XCTAssertEqual(terrain.heightAt(1, -1), 15)
        XCTAssertTrue(terrain.heightAt(-1.00001, 1).isNaN)
    }

    func testInterpolateInsideCellAndOnEdge() {
        let grid = PanoramaGrid(rings: [PanoramaRing(halfKm: 1, samples: 2)], heights: [[10, 50, 90, 130]])
        XCTAssertEqual(grid.heightAt(-0.5, -0.5), 80)
        XCTAssertEqual(grid.heightAt(0.5, 0.5), 60)
        XCTAssertEqual(grid.heightAt(-1, -0.5), 70)
        XCTAssertEqual(grid.heightAt(1, -1), 130)
    }

    func testMissingNeighbourDoesNotLoseTheHeightOnAGridPoint() {
        // 中心の東隣の 1 点だけが求められない。中心の標高は、重みが 0 の東隣に関わらず求まる。
        let ring = PanoramaRing(halfKm: 1, samples: 21)
        let center = 10 * 21 + 10
        var heights = [Float](repeating: 100, count: 21 * 21)
        heights[center + 1] = .nan
        let single = PanoramaGrid(rings: [ring], heights: [heights])
        XCTAssertEqual(single.heightAt(0, 0), 100, accuracy: 1e-9)
        XCTAssertEqual(TerrainPanorama.eyeAltitude(single.heightAt(0, 0)), 100 + TerrainPanorama.eyeAboveGroundM, accuracy: 1e-9)
        // 点の間で求められない点があれば、求められた点だけで重みを割り直す。
        XCTAssertEqual(single.heightAt(0.05, 0.02), 100, accuracy: 1e-6)
        // 細かい段で求められない点があれば、粗い段で求め直す。
        let coarse = PanoramaRing(halfKm: 2, samples: 21)
        let twoRings = PanoramaGrid(rings: [ring, coarse], heights: [heights, [Float](repeating: 200, count: 21 * 21)])
        XCTAssertEqual(twoRings.heightAt(0.05, 0.02), 200, accuracy: 1e-6)
        XCTAssertEqual(twoRings.heightAt(0, 0), 100, accuracy: 1e-9)
    }

    func testRidgeInFrontOfThePeakHidesIt() {
        // 標高 100 m の平地で、北へ 0.8 km に標高 200 m の尾根(東西に延びる)、1 km に標高 120 m の山頂がある。
        let ridge = singleRing(2, 161) { _, north in abs(north - 0.8) <= 0.03 ? 200 : 100 }
        let eyeM = TerrainPanorama.eyeAltitude(100)
        XCTAssertFalse(TerrainPanorama.isVisible(ridge, eyeM: eyeM, distanceKm: 1, bearingDeg: 0, targetM: 120), "手前の高い尾根に隠れる")
        // 山頂より低い自分の斜面は、山頂のすぐ手前で見上げる角度が高くても隠さない。
        let slope = singleRing(2, 161) { _, north in (0.9...1.0).contains(north) ? 100 + 20 * (north - 0.9) / 0.1 : 100 }
        XCTAssertTrue(TerrainPanorama.isVisible(slope, eyeM: eyeM, distanceKm: 1, bearingDeg: 0, targetM: 120), "山頂の手前の自分の斜面")
    }

    func testRidgeSurvivesWhenTheFarSlopeStartsInTheSameRow() {
        // 手前の尾根は約 1.14°。奥の斜面が同じ行から見え始めても、列ごとに線が残る。
        let grid = singleRing(4, 161) { _, north in
            north <= 1 ? 100 + 20 * north : 100 + max(0, north - 2) * 80
        }
        let view = PanoramaView(degPerPx: 0.25, topDeg: 6, bottomDeg: -1, leftDeg: -1, spanDeg: 2)
        let white = PanoramaPalette([(0, 0xffffff)], sea: 0xffffff, haze: 0xffffff, skyHorizon: 0, shadeStrength: 0)
        var pixels = [UInt32](repeating: 0, count: view.width * view.height)
        pixels.withUnsafeMutableBufferPointer {
            TerrainPanorama.render(grid, eyeM: 100, view: view, palette: white, into: $0, fromX: 0, untilX: view.width)
        }
        for x in 0..<view.width {
            XCTAssertLessThan(pixels[20 * view.width + x] & 255, 200)
        }
    }

    func testFlatGroundHasOnlyTheSkylineLine() {
        // 標高 100 m の平地では、幅 2 画素の線が空との境の 3 行にまたがる。
        let flat = singleRing(20, 401) { _, _ in 100 }
        let white = PanoramaPalette([(0, 0xFFFFFF)], sea: 0xFFFFFF, haze: 0xFFFFFF, skyHorizon: 0x000000,
                                    shadeStrength: 0)
        let view = PanoramaView(degPerPx: 0.06, topDeg: 1, bottomDeg: -3)
        var image = [UInt32](repeating: 0, count: view.width * view.height)
        image.withUnsafeMutableBufferPointer {
            TerrainPanorama.render(flat, eyeM: TerrainPanorama.eyeAltitude(100), view: view, palette: white, into: $0, fromX: 0, untilX: 1)
        }
        let column = (0..<view.height).map { image[$0 * view.width] & 0xFFFFFF }
        let top = column.firstIndex { $0 != 0 }!
        let darkened = column.enumerated().filter { $0.offset >= top && $0.element != 0xFFFFFF }.map(\.offset)
        XCTAssertEqual(darkened, [top, top + 1, top + 2])
    }

    func testRidgeLineIsNotDrawnOnTheBottomRows() {
        // 空との境が画像の下端の近くに来るとき、下の 2 行には線を引かない(画面で下へ引き伸ばすため)。
        let flat = singleRing(20, 401) { _, _ in 100 }
        let white = PanoramaPalette([(0, 0xFFFFFF)], sea: 0xFFFFFF, haze: 0xFFFFFF, skyHorizon: 0x000000,
                                    shadeStrength: 0)
        func column(_ rows: Int) -> [UInt32] {
            let view = PanoramaView(degPerPx: 0.06, topDeg: 1, bottomDeg: 1 - Double(rows) * 0.06)
            XCTAssertEqual(view.height, rows)
            var image = [UInt32](repeating: 0, count: view.width * view.height)
            image.withUnsafeMutableBufferPointer {
                TerrainPanorama.render(flat, eyeM: TerrainPanorama.eyeAltitude(100), view: view, palette: white, into: $0, fromX: 0, untilX: 1)
            }
            return (0..<rows).map { image[$0 * view.width] & 0xFFFFFF }
        }
        let top = column(60).firstIndex { $0 != 0 }!
        for below in 0...3 {
            let darkened = column(top + 1 + below).dropFirst(top).map { $0 != 0xFFFFFF }
            XCTAssertEqual(darkened, (0...below).map { $0 < below - 1 }, "below=\(below)")
        }
    }

    func testGroundUnderfootIsNotPaintedWithOneColor() {
        // 標高 100 m の平地の、視点から 20 m より外だけを水域にする。30 m 先から描き始めていたときは、足もとまで水の色で塗っていた。
        let ring = PanoramaRing(halfKm: 0.5, samples: 201)
        let flat = singleRing(ring.halfKm, ring.samples) { _, _ in 100 }
        let water: [UInt8] = (0..<(ring.samples * ring.samples)).map { i in
            let e = Double(i % ring.samples) * ring.stepKm - ring.halfKm
            let n = ring.halfKm - Double(i / ring.samples) * ring.stepKm
            return hypot(e, n) > 0.02 ? 255 : 0
        }
        let cover = PanoramaCover(rings: [ring], forest: [[UInt8](repeating: 0, count: water.count)], water: [water])
        let view = PanoramaView(degPerPx: 0.1, topDeg: 1, bottomDeg: -30)
        let eyeM = TerrainPanorama.eyeAltitude(100)
        let image = TerrainPanorama.render(flat, eyeM: eyeM, view: view, palette: .view, cover: cover)
        func colorAt(_ km: Double) -> UInt32 {
            image[Int(view.y(GeoMath.elevationAngleDeg(observerAltitudeM: eyeM, targetElevationM: 100, distanceKm: km))) * view.width]
        }
        XCTAssertNotEqual(colorAt(0.04), colorAt(0.01))
    }

    func testViewGrowsForSteepPeaks() {
        XCTAssertEqual(TerrainPanorama.fitView([5, 12]), PanoramaView())
        XCTAssertEqual(TerrainPanorama.fitView([5, 26.6]).topDeg, 28)
        XCTAssertEqual(TerrainPanorama.fitView([70]).topDeg, TerrainPanorama.maxTopDeg)
        XCTAssertEqual(TerrainPanorama.fitView([]), PanoramaView())
    }

    func testViewGrowsDownForSteepSlopesUnderfoot() {
        // 1 km 下ると 1,000 m 下がる円錐の山頂では、足もとの斜面を 45° より深く見下ろすので、画像の下端を広げる。
        let cone = singleRing(2, 201) { e, n in 1000 - 1000 * hypot(e, n) }
        let lowest = TerrainPanorama.lowestGroundDeg(cone, eyeM: TerrainPanorama.eyeAltitude(1000))
        XCTAssertTrue(lowest < -45 && lowest > -50, "lowest=\(lowest)")
        let view = TerrainPanorama.fitView([5], lowestDeg: lowest)
        XCTAssertEqual(view.bottomDeg, (lowest - 1).rounded(.down))
        XCTAssertEqual(view.topDeg, PanoramaView().topDeg)
        // 平地では足もとが浅いので広げない。崖は下限で止める。
        let flat = singleRing(2, 41) { _, _ in 100 }
        let flatLowest = TerrainPanorama.lowestGroundDeg(flat, eyeM: TerrainPanorama.eyeAltitude(100))
        XCTAssertEqual(TerrainPanorama.fitView([5], lowestDeg: flatLowest), PanoramaView())
        XCTAssertEqual(TerrainPanorama.fitView([5], lowestDeg: -80).bottomDeg, TerrainPanorama.minBottomDeg)
        let empty = PanoramaGrid(rings: [PanoramaRing(halfKm: 2, samples: 3)], heights: [[Float](repeating: .nan, count: 9)])
        XCTAssertTrue(TerrainPanorama.lowestGroundDeg(empty, eyeM: 100).isNaN)
    }

    func testPreviewDrawingStopsShortOfCompletionUntilShown() {
        XCTAssertEqual(TerrainPanorama.previewDrawProgress(0), 0.8)
        XCTAssertEqual(TerrainPanorama.previewDrawProgress(0.5), 0.895, accuracy: 1e-6)
        XCTAssertEqual(TerrainPanorama.previewDrawProgress(1), 0.99, accuracy: 1e-6)
    }

    func testPreviewAndFullShareTerrainAndVerticalRange() {
        let k = Double(TerrainPanorama.previewCoarseness)
        let draft = PanoramaView(degPerPx: 0.24, topDeg: 36, bottomDeg: -27, leftDeg: 312)
        XCTAssertEqual(TerrainPanorama.fullView(draft), PanoramaView(topDeg: 36, bottomDeg: -27))
        XCTAssertEqual(TerrainPanorama.previewView.degPerPx, PanoramaView().degPerPx * k, accuracy: 1e-12)
        XCTAssertEqual(TerrainPanorama.previewView.width, PanoramaView().width / TerrainPanorama.previewCoarseness)
    }

    func testFootColorAveragesTheBottomRow() {
        let view = PanoramaView(degPerPx: 90, topDeg: 0, bottomDeg: -180)
        var pixels = [UInt32](repeating: 0xFF00_0000, count: view.width * view.height)
        let row = (view.height - 1) * view.width
        pixels[row] = 0xFF20_4060
        pixels[row + 1] = 0xFF40_60A0
        pixels[row + 2] = 0xFF20_4060
        pixels[row + 3] = 0xFF40_60A0
        XCTAssertEqual(TerrainPanorama.footColor(pixels, view: view), 0xFF30_5080)
    }

    func testChoosesLevelPerRing() {
        let levels = (9...13).map { TerrainLevel(levelKey: $0, z: $0, errorUpMetres: 1, errorDownMetres: 1, slopeMode: .localHermite) }
        // 緯度 35° の制御点の間隔は z13 で約 62 m、z12 で 125 m、z11 で 250 m、z10 で 501 m、z9 で 1,002 m。
        let z = TerrainPanorama.rings.map { TerrainPanorama.ringLevel(levels, ring: $0, lat: 35)?.z }
        XCTAssertEqual(z, [13, 13, 11, 10])
        XCTAssertNil(TerrainPanorama.ringLevel([], ring: TerrainPanorama.rings[0], lat: 35))
    }

    func testRingPointsAroundViewer() {
        let ring = PanoramaRing(halfKm: 10, samples: 3)
        let p = TerrainPanorama.ringPoints(lat: 35, lon: 138, ring: ring)
        XCTAssertEqual(p.count, 18)
        // 真ん中は視点、北西の角は方位 315° へ 14.1 km
        XCTAssertEqual(p[8], 35, accuracy: 1e-9)
        XCTAssertEqual(p[9], 138, accuracy: 1e-9)
        XCTAssertEqual(GeoMath.distanceKm(35, 138, p[0], p[1]), hypot(10, 10), accuracy: 1e-6)
        XCTAssertEqual(GeoMath.bearingDeg(35, 138, p[0], p[1]), 315, accuracy: 0.1)
    }

    func testRingPointsMatchDestinationAcrossDateLine() {
        for n in [8, 9] {
            let ring = PanoramaRing(halfKm: 144, samples: n)
            let points = TerrainPanorama.ringPoints(lat: 36.3, lon: 179.9, ring: ring)
            for i in 0..<(n * n) {
                let east = Double(i % n) * ring.stepKm - ring.halfKm
                let north = ring.halfKm - Double(i / n) * ring.stepKm
                let p = GeoMath.destination(36.3, 179.9, distanceKm: hypot(east, north), bearingDeg: atan2(east, north) * 180 / .pi)
                XCTAssertEqual(p.lat, points[i * 2], accuracy: 1e-10)
                XCTAssertEqual(p.lon, points[i * 2 + 1], accuracy: 1e-10)
            }
        }
    }

    func testRingPointsByRows() {
        let ring = PanoramaRing(halfKm: 16, samples: 9)
        let whole = TerrainPanorama.ringPoints(lat: 36.3, lon: 137.6, ring: ring)
        // 行を分けて別々に書いても、まとめて求めたものと同じになる。
        var out = [Double](repeating: 0, count: whole.count)
        out.withUnsafeMutableBufferPointer {
            TerrainPanorama.ringPoints(lat: 36.3, lon: 137.6, ring: ring, into: $0, fromRow: 5, untilRow: 9)
            TerrainPanorama.ringPoints(lat: 36.3, lon: 137.6, ring: ring, into: $0, fromRow: 0, untilRow: 5)
        }
        XCTAssertEqual(out, whole)
    }

    func testViewMapsAnglesToPixels() {
        let view = PanoramaView(degPerPx: 0.5, topDeg: 10, bottomDeg: -10)
        XCTAssertEqual(view.width, 720)
        XCTAssertEqual(view.height, 40)
        XCTAssertEqual(view.x(90), 180, accuracy: 1e-9)
        XCTAssertEqual(view.x(360), 0, accuracy: 1e-9)
        XCTAssertEqual(view.y(0), 20, accuracy: 1e-9)
        XCTAssertEqual(view.y(10), 0, accuracy: 1e-9)
    }

    func testPaletteBlendsHazeAndSea() {
        let p = PanoramaPalette([(0, 0x000000), (1000, 0xC8C8C8)], sea: 0x0000FF, haze: 0xFFFFFF,
                                skyHorizon: 0x000000, shadeStrength: 0)
        XCTAssertEqual(p.ground(500, sea: false, shade: 1, haze: 0), 0xFF64_6464)
        XCTAssertEqual(p.ground(500, sea: false, shade: 1, haze: 1), 0xFFFF_FFFF)
        XCTAssertEqual(p.ground(500, sea: true, shade: 0.3, haze: 0), 0xFF00_00FF)
    }

    func testListsVisiblePeaksByPriority() {
        func peak(_ id: String, _ distance: Double, _ bearing: Double, _ elevation: Double?, tags: [String] = []) -> NearbyMountain {
            NearbyMountain(
                mountain: Mountain(id: id, name: id, latitude: 0, longitude: 0, elevationM: elevation, tags: tags),
                distanceKm: distance, bearingDeg: bearing
            )
        }
        let peaks = [
            peak("behind", 15, 0, 500),
            peak("cone", 10, 0, 1100),
            peak("east", 8, 90, 400),
            peak("famous", 12, 180, 300, tags: ["日本百名山"]),
            peak("unknown", 5, 200, nil),
            peak("here", 0.01, 0, 100),
        ]
        let visible = TerrainPanorama.visiblePeaks(grid, eyeM: eye, peaks: peaks)
        // 山として見えている高さの順。タグ 1 つの上乗せ(1°)では、高さの小さい famous は east を抜かない。
        XCTAssertEqual(visible.map(\.peak.mountain.id), ["cone", "east", "famous"])
        XCTAssertEqual(
            visible[0].angleDeg,
            GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: 1100, distanceKm: 10), accuracy: 1e-9
        )
        // 画像の範囲(上端 5°)の外になる cone(約 5.7°)は除く。
        let inView = TerrainPanorama.visiblePeaks(grid, eyeM: eye, peaks: peaks, view: PanoramaView(topDeg: 5))
        XCTAssertEqual(inView.map(\.peak.mountain.id), ["east", "famous"])
    }

    func testDrawsAndNamesFarPeaksOnlyWithinTheChosenDistance() {
        // 北へ 157 km(筑波山から富士山まで)に、標高 3,776 m の山を置く。
        func build(_ km: Int) -> PanoramaGrid {
            let rings = TerrainPanorama.ringsFor(distanceKm: km)
            let heights = rings.map { ring in
                (0..<(ring.samples * ring.samples)).map { i -> Float in
                    let east = Double(i % ring.samples) * ring.stepKm - ring.halfKm
                    let north = ring.halfKm - Double(i / ring.samples) * ring.stepKm
                    return Float(max(0, 3776 * (1 - hypot(east, north - 157) / 15)))
                }
            }
            return PanoramaGrid(rings: rings, heights: heights, limitKm: Double(km))
        }
        let eye = 880.0
        let fuji = [NearbyMountain(mountain: Mountain(id: "fuji", name: "富士山", latitude: 0, longitude: 0, elevationM: 3776),
                                   distanceKm: 157, bearingDeg: 0)]
        let view = PanoramaView(degPerPx: 0.1, topDeg: 5, bottomDeg: -5, leftDeg: 359, spanDeg: 2)
        for (km, seen) in [(140, false), (200, true)] {
            let grid = build(km)
            XCTAssertEqual(grid.viewKm, Double(km), accuracy: 1e-9)
            XCTAssertEqual(PanoramaFoot.lowered(grid, eyeM: eye).viewKm, grid.viewKm, accuracy: 1e-9)
            XCTAssertEqual(TerrainPanorama.visiblePeaks(grid, eyeM: eye, peaks: fuji).map(\.peak.mountain.id), seen ? ["fuji"] : [])
            // 山頂の少し下の行が、地面の色で塗られているか。
            let row = Int(view.y(GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: 3000, distanceKm: 157)))
            var direct = [UInt32](repeating: 0, count: view.width * view.height)
            direct.withUnsafeMutableBufferPointer {
                TerrainPanorama.render(grid, eyeM: eye, view: view, palette: .view, into: $0)
            }
            XCTAssertEqual(direct[row * view.width + view.width / 2] != TerrainPanorama.sky, seen)
            // 本番の描画に使う記録も、同じ距離で打ち切る。
            let last = PanoramaSequence(grid: grid, eyeM: eye).prepare(view).columns[view.width / 2].steps.last!
            XCTAssertLessThanOrEqual(TerrainPanorama.distances[last.index], Double(km))
            XCTAssertEqual(last.angle > 0, seen)
        }
    }

    func testRingsFollowTheChosenDistance() {
        // 既定(140 km)は今までの段のまま。
        XCTAssertEqual(TerrainPanorama.ringsFor(distanceKm: TerrainPanorama.defaultDistanceKm), TerrainPanorama.rings)
        XCTAssertTrue(TerrainPanorama.distanceChoicesKm.contains(TerrainPanorama.defaultDistanceKm))
        XCTAssertEqual(TerrainPanorama.distanceChoicesKm.last.map(Double.init), TerrainPanorama.maxDistanceKm)
        // 200 km は、外側の段だけを同じ間隔のまま広げる。
        let far = TerrainPanorama.ringsFor(distanceKm: 200)
        XCTAssertEqual(Array(far.dropLast()), Array(TerrainPanorama.rings.dropLast()))
        XCTAssertEqual(far[3].stepKm, TerrainPanorama.rings[3].stepKm, accuracy: 1e-9)
        XCTAssertGreaterThan(far[3].halfKm, 200)
        // 短くすると、内側の 2 段の外に、その距離までの 1 段だけを置く。
        for km in [30, 50] {
            let rings = TerrainPanorama.ringsFor(distanceKm: km)
            XCTAssertEqual(Array(rings.prefix(2)), Array(TerrainPanorama.rings.prefix(2)))
            XCTAssertEqual(rings.count, 3)
            let grid = PanoramaGrid(rings: rings, heights: rings.map { [Float](repeating: 0, count: $0.samples * $0.samples) })
            XCTAssertEqual(grid.reachKm, Double(km), accuracy: 1e-9)
        }
        // 下書きと本番に共通の格子。
        let preview = TerrainPanorama.ringsFor(distanceKm: 30)
        XCTAssertEqual(preview.map(\.halfKm), [4, 16, 30])
        // 遠い山は格子の外なので見えない。
        XCTAssertFalse(TerrainPanorama.isVisible(singleRing(30, 61) { _, _ in 0 }, eyeM: 100, distanceKm: 40, bearingDeg: 0, targetM: 3000))
    }

    func testPrefersNearPeaksThatLookLargeOverFarFamousPeaks() {
        // 標高 2,000 m の山頂(裾の半径 2 km)から見る。北へ 6 km に標高 1,500 m の山(裾の半径 3 km)、
        // 東へ 40 km に、平地から頭だけ出る標高 1,400 m のタグ 2 つの山。
        let grid = singleRing(50, 401) { east, north in
            100 + max(0, 1900 * (1 - hypot(east, north) / 2)) + max(0, 1400 * (1 - hypot(east, north - 6) / 3))
        }
        let eye = TerrainPanorama.eyeAltitude(2000)
        func peak(_ id: String, _ distance: Double, _ bearing: Double, _ elevation: Double, tags: [String] = []) -> NearbyMountain {
            NearbyMountain(
                mountain: Mountain(id: id, name: id, latitude: 0, longitude: 0, elevationM: elevation, tags: tags),
                distanceKm: distance, bearingDeg: bearing
            )
        }
        let near = peak("near", 6, 0, 1500)
        let far = peak("far", 40, 90, 1400, tags: ["日本百名山", "日本の主な山岳標高"])
        let visible = TerrainPanorama.visiblePeaks(grid, eyeM: eye, peaks: [far, near])
        // 見上げる角度は far の方が大きい(near は見下ろす)が、山として大きく見える near を先にする。
        XCTAssertGreaterThan(visible.first { $0.peak.mountain.id == "far" }!.angleDeg, visible.first { $0.peak.mountain.id == "near" }!.angleDeg)
        XCTAssertEqual(visible.map(\.peak.mountain.id), ["near", "far"])
        // near は麓から山頂まで見えるので 10° を超え、far は 2° 程度。
        XCTAssertGreaterThan(visible[0].apparentDeg, 10)
        XCTAssertEqual(visible[1].apparentDeg, 2, accuracy: 1)
    }

    func testPlacesPeaksOnScreen() {
        let screen = PanoramaScreen(widthPx: 600, headingDeg: 350, pxPerDeg: PanoramaScreen.pxPerDeg(widthPx: 600, fovDeg: 60), horizonY: 300)
        XCTAssertEqual(screen.pxPerDeg, 10, accuracy: 1e-9)
        XCTAssertEqual(screen.fovDeg, 60, accuracy: 1e-9)
        XCTAssertEqual(screen.x(0), 400, accuracy: 1e-9)
        XCTAssertEqual(screen.x(330), 100, accuracy: 1e-9)
        XCTAssertEqual(screen.y(5), 250, accuracy: 1e-9)
        XCTAssertEqual(PanoramaScreen.zoomedFov(60, zoom: 2), 30, accuracy: 1e-9)
        XCTAssertEqual(PanoramaScreen.zoomedFov(60, zoom: 0.1), PanoramaScreen.maxFovDeg, accuracy: 1e-9)
        // 幅 800 画素に 60° なので、右へ 200 画素で 15° 左を向く。北をまたいでも 0〜360° に収める。
        XCTAssertEqual(PanoramaScreen.swipedHeading(10, dxPx: 200, widthPx: 800, fovDeg: 60), 355, accuracy: 1e-9)
        XCTAssertEqual(PanoramaScreen.swipedHeading(350, dxPx: -400, widthPx: 800, fovDeg: 60), 20, accuracy: 1e-9)
        XCTAssertEqual(PanoramaScreen.swipedHeading(10, dxPx: 200, widthPx: 0, fovDeg: 60), 10, accuracy: 1e-9)
        // 縦を強調すると、縦の位置だけが伸びる
        let tall = PanoramaScreen(widthPx: 600, headingDeg: 350, pxPerDeg: 10, horizonY: 300, verticalScale: 2.5)
        XCTAssertEqual(tall.y(5), 175, accuracy: 1e-9)
        XCTAssertEqual(tall.x(0), 400, accuracy: 1e-9)
    }

    func testInitialFovPutsImageBottomAtIcons() {
        // 画像の下端が、画面の下端から inset の高さに来る。
        func bottomY(_ fov: Double, _ width: Double, _ height: Double, _ skyline: Double, _ bottom: Double) -> Double {
            let pxPerDeg = PanoramaScreen.pxPerDeg(widthPx: width, fovDeg: fov)
            let horizon = PanoramaScreen.horizonY(heightPx: height, verticalPxPerDeg: pxPerDeg, skylineDeg: skyline)
            let screen = PanoramaScreen(widthPx: width, headingDeg: 0, pxPerDeg: pxPerDeg, horizonY: horizon)
            return PanoramaPerspective(screen, height: height).y(0, bottom)
        }
        func fov(_ width: Double, _ height: Double, _ inset: Double, _ skyline: Double, _ bottom: Double) -> Double {
            PanoramaScreen.initialFov(widthPx: width, heightPx: height, bottomInsetPx: inset, skylineDeg: skyline, bottomDeg: bottom)
        }
        // iPhone SE の大きさ
        let small = fov(375, 647, 146, 2.5, -15)
        XCTAssertGreaterThan(small, 30)
        XCTAssertLessThan(small, 35)
        XCTAssertEqual(bottomY(small, 375, 647, 2.5, -15), 501, accuracy: 0.01)
        // 地平線が上限・下限に当たるとき、稜線が分からないとき
        for skyline in [-8.0, 12, .nan] {
            let f = fov(400, 800, 100, skyline, -20)
            if f > 30 && f < 60 {
                XCTAssertEqual(bottomY(f, 400, 800, skyline, -20), 700, accuracy: 0.01, "\(skyline)")
            } else {
                XCTAssertTrue(f == 30 || f == 60)
            }
        }
        // 縦に長い画面の平地では下限で止める。足もとまで描いた山頂では広げたままにする。
        XCTAssertEqual(fov(411, 870, 140, 1, -15), 30, accuracy: 1e-9)
        XCTAssertEqual(fov(411, 870, 140, 1, -60), 60, accuracy: 1e-9)
        // 横画面など、範囲を変えられる。
        let wide = PanoramaScreen.initialFov(widthPx: 870, heightPx: 411, bottomInsetPx: 60, skylineDeg: 1, bottomDeg: -15,
                                             maxDeg: PanoramaScreen.maxFovDeg)
        XCTAssertGreaterThan(wide, 60)
        XCTAssertLessThan(wide, 120)
        XCTAssertEqual(bottomY(wide, 870, 411, 1, -15), 351, accuracy: 0.01)
        // 稜線を置く高さを変えると、その高さで画像の下端を合わせる。
        let ratio = PanoramaScreen.landscapeSkylineRatio
        let lowered = PanoramaScreen.initialFov(widthPx: 870, heightPx: 411, bottomInsetPx: 60, skylineDeg: 1, bottomDeg: -15,
                                                maxDeg: 120, skylineRatio: ratio)
        let vertical = PanoramaScreen.pxPerDeg(widthPx: 870, fovDeg: lowered)
        XCTAssertGreaterThan(lowered, wide)
        XCTAssertLessThan(lowered, 120)
        let horizon = PanoramaScreen.horizonY(heightPx: 411, verticalPxPerDeg: vertical, skylineDeg: 1, skylineRatio: ratio)
        let screen = PanoramaScreen(widthPx: 870, headingDeg: 0, pxPerDeg: vertical, horizonY: horizon)
        XCTAssertEqual(PanoramaPerspective(screen, height: 411).y(0, -15), 351, accuracy: 0.01)
        // 大きさが決まる前は既定の幅
        XCTAssertEqual(fov(0, 0, 0, 1, -15), 60, accuracy: 1e-9)
    }

    func testOriginRuleDoesNotFlickerAtBoundary() {
        // 30m で離れたとみなし、20m 以内に戻るまでは離れたまま。
        XCTAssertFalse(PanoramaOriginRule.left(wasLeft: false, distanceKm: 0.029))
        XCTAssertTrue(PanoramaOriginRule.left(wasLeft: false, distanceKm: 0.03))
        XCTAssertTrue(PanoramaOriginRule.left(wasLeft: true, distanceKm: 0.021))
        XCTAssertFalse(PanoramaOriginRule.left(wasLeft: true, distanceKm: 0.02))
        // 現在地が分からないあいだは変えない。
        XCTAssertTrue(PanoramaOriginRule.left(wasLeft: true, distanceKm: nil))
        XCTAssertFalse(PanoramaOriginRule.left(wasLeft: false, distanceKm: nil))
    }

    func testPreviewRequiresSameViewpointAndDistance() {
        func key(lat: Double = 35, lon: Double = 139, groundM: Double? = nil, distanceKm: Int = 140, gps: GpsAltitude? = nil) -> PanoramaPreviewKey {
            PanoramaPreviewKey(lat: lat, lon: lon, groundM: groundM, distanceKm: distanceKm, gps: gps)
        }
        XCTAssertEqual(key(), key())
        XCTAssertNotEqual(key(), key(lat: 35.00001))
        XCTAssertNotEqual(key(), key(lon: 139.00001))
        XCTAssertNotEqual(key(), key(groundM: 0))
        XCTAssertNotEqual(key(), key(distanceKm: 50))
        let current = key(gps: GpsAltitude(altitudeM: 266, accuracyM: 5))
        XCTAssertNotEqual(key(), current)
        XCTAssertNotEqual(current, key(gps: GpsAltitude(altitudeM: 266, accuracyM: 50)))
    }

    func testSkylineMatchesMaximumAngleAtEveryPoint() {
        // 北は山頂、南は平地。山頂より高い視点からの負の仰角も比べる。
        for altitude in [eye, 1500.0] {
            let angles = TerrainPanorama.skylineAngles(grid, eyeM: altitude, stepDeg: 180)
            for (i, direction) in [1.0, -1.0].enumerated() {
                var best = -Double.infinity
                var d = TerrainPanorama.startKm
                while d <= grid.reachKm {
                    best = max(best, GeoMath.elevationAngleDeg(observerAltitudeM: altitude,
                        targetElevationM: grid.heightAt(0, d * direction), distanceKm: d))
                    d += max(TerrainPanorama.minStepKm, d * TerrainPanorama.stepRatio)
                }
                XCTAssertEqual(best, angles[i], accuracy: 1e-10)
            }
        }
    }

    func testSkylineSectionsMatchFullCircle() {
        let expected = TerrainPanorama.skylineAngles(grid, eyeM: eye)
        for workers in 2...4 {
            let parts = (0..<workers).flatMap { i in
                TerrainPanorama.skylineAngles(grid, eyeM: eye, fromDeg: 360 * i / workers, untilDeg: 360 * (i + 1) / workers)
            }
            XCTAssertEqual(expected, parts)
        }
    }

    func testSkylineFollowsTerrain() {
        // 北の山の方位だけ高く、ほかの方位は平地なので地平線(0° のわずか下)
        let peak = GeoMath.elevationAngleDeg(observerAltitudeM: eye, targetElevationM: 1100, distanceKm: 10)
        XCTAssertEqual(TerrainPanorama.skylineDeg(grid, eyeM: eye, fraction: 1), peak, accuracy: 0.2)
        let median = TerrainPanorama.skylineDeg(grid, eyeM: eye, fraction: 0.5)
        XCTAssertTrue(median < 0 && median > -0.5, "平地の方位の稜線は地平線のすぐ下: \(median)")
        let empty = PanoramaGrid(rings: [PanoramaRing(halfKm: 2, samples: 3)], heights: [[Float](repeating: .nan, count: 9)])
        XCTAssertTrue(TerrainPanorama.skylineDeg(empty, eyeM: eye).isNaN)
    }

    func testNeedsTerrainWithinReach() {
        XCTAssertTrue(TerrainPanorama.hasTerrain(grid))
        let rings = [PanoramaRing(halfKm: 2, samples: 11), PanoramaRing(halfKm: 20, samples: 11)]
        func heights(_ known: Int) -> [Float] { (0..<121).map { $0 < known ? 100 : .nan } }
        func withKnown(_ near: Int, _ far: Int) -> PanoramaGrid {
            PanoramaGrid(rings: rings, heights: [heights(near), heights(far)])
        }
        // どの段もデータの外(遠い沖、海外など)なら、眺望を作らない。
        XCTAssertFalse(TerrainPanorama.hasTerrain(withKnown(0, 0)))
        // 船の上のように視点のまわりが海だけでも、遠くに陸があれば作る。
        XCTAssertTrue(TerrainPanorama.hasTerrain(withKnown(0, 1)))
        XCTAssertTrue(TerrainPanorama.hasTerrain(withKnown(1, 0)))
        XCTAssertEqual(withKnown(25, 0).knownFraction(0), 25.0 / 121, accuracy: 1e-12)
    }

    func testSeesPeakFromTheSea() {
        // 視点のまわり 8 km は標高が分からない(海)。北 15 km に、標高 1,000 m の円すいの島がある。
        func islandHeights(_ ring: PanoramaRing) -> [Float] {
            var out: [Float] = []
            for b in 0..<ring.samples {
                let north: Double = ring.halfKm - Double(b) * ring.stepKm - 15
                for a in 0..<ring.samples {
                    let east: Double = Double(a) * ring.stepKm - ring.halfKm
                    let h: Double = 1000 - (east * east + north * north).squareRoot() * 250
                    out.append(h > 0 ? Float(h) : Float.nan)
                }
            }
            return out
        }
        let rings = [PanoramaRing(halfKm: 4, samples: 41), PanoramaRing(halfKm: 40, samples: 161)]
        let sea = PanoramaGrid(rings: rings, heights: rings.map(islandHeights))
        XCTAssertTrue(TerrainPanorama.hasTerrain(sea))
        let eyeM = TerrainPanorama.eyeAltitude(nil, terrainM: TerrainPanorama.observerGroundM(terrainM: sea.heightAt(0, 0), gps: GpsAltitude(altitudeM: 12, accuracyM: 5)))
        XCTAssertEqual(eyeM, TerrainPanorama.eyeAboveGroundM)
        // 海岸の近くの海は補間で標高が負になることがある。視点が海面の下に入らないようにする。
        XCTAssertEqual(TerrainPanorama.eyeAltitude(nil, terrainM: -16), TerrainPanorama.eyeAboveGroundM)
        let lowered = PanoramaFoot.lowered(sea, eyeM: eyeM)
        let island = NearbyMountain(mountain: Mountain(id: "island", name: "island", latitude: 0, longitude: 0, elevationM: 1000),
                                    distanceKm: 15, bearingDeg: 0)
        XCTAssertEqual(TerrainPanorama.visiblePeaks(lowered, eyeM: eyeM, peaks: [island]).count, 1)
    }

    func testStopsCheckingPeaksWhenCancelled() {
        let peaks = [NearbyMountain(mountain: Mountain(id: "cone", name: "cone", latitude: 0, longitude: 0, elevationM: 1100),
                                    distanceKm: 10, bearingDeg: 0)]
        XCTAssertEqual(TerrainPanorama.visiblePeaks(grid, eyeM: eye, peaks: peaks).count, 1)
        XCTAssertEqual(TerrainPanorama.visiblePeaks(grid, eyeM: eye, peaks: peaks) { true }, [])
    }

    func testHorizonKeepsSkylineInView() {
        // 稜線 2° を、縦 20 画素/° で高さ 1,000 画素の 45% に置く
        XCTAssertEqual(PanoramaScreen.horizonY(heightPx: 1000, verticalPxPerDeg: 20, skylineDeg: 2), 490, accuracy: 1e-9)
        // 谷底で稜線が高くても、地平線は画面の 8 割より下に下げない
        XCTAssertEqual(PanoramaScreen.horizonY(heightPx: 1000, verticalPxPerDeg: 20, skylineDeg: 30), 800, accuracy: 1e-9)
        // 山頂で稜線が地平線より下でも、3.5 割より上に上げない
        XCTAssertEqual(PanoramaScreen.horizonY(heightPx: 1000, verticalPxPerDeg: 20, skylineDeg: -10), 350, accuracy: 1e-9)
        XCTAssertEqual(PanoramaScreen.horizonY(heightPx: 1000, verticalPxPerDeg: 20, skylineDeg: .nan), 600, accuracy: 1e-9)
        // 横画面は稜線を下げ、上に山名の札の余白をとる。
        XCTAssertEqual(PanoramaScreen.horizonY(heightPx: 1000, verticalPxPerDeg: 20, skylineDeg: 2,
                                               skylineRatio: PanoramaScreen.landscapeSkylineRatio), 540, accuracy: 1e-9)
    }

    func testPicksNearestLabelWithinReach() {
        // 4 だけ離れて縦に並ぶ札。
        let boxes = [PanoramaLabels.Area(left: 100, top: 100, right: 180, bottom: 116),
                     PanoramaLabels.Area(left: 100, top: 120, right: 180, bottom: 136)]
        XCTAssertEqual(PanoramaLabels.nearest(boxes, x: 140, y: 110, reach: 12), 0)
        // 先の札からも 12 以内だが、中に入っている後の札を選ぶ。
        XCTAssertEqual(PanoramaLabels.nearest(boxes, x: 140, y: 121, reach: 12), 1)
        XCTAssertEqual(PanoramaLabels.nearest(boxes, x: 140, y: 148, reach: 12), 1)
        XCTAssertNil(PanoramaLabels.nearest(boxes, x: 140, y: 149, reach: 12))
        XCTAssertNil(PanoramaLabels.nearest([], x: 140, y: 110, reach: 12))
    }

    func testStacksLabelsWithoutOverlap() {
        let c = { (x: Double) in PanoramaLabels.Candidate(x: x, bottom: 200, width: 80, height: 20) }
        let placed = PanoramaLabels.place([c(100), c(120), c(140), c(160), c(400), c(590)], widthPx: 600, maxCount: 10)
        // 近い 4 つのうち 3 つを 3 段に積み、4 つ目は出さない。画面からはみ出す札も出さない。
        XCTAssertEqual(placed, [
            PanoramaLabels.Placed(index: 0, bottom: 200), PanoramaLabels.Placed(index: 1, bottom: 176),
            PanoramaLabels.Placed(index: 2, bottom: 152), PanoramaLabels.Placed(index: 4, bottom: 200),
        ])
        XCTAssertEqual(PanoramaLabels.place([c(100), c(120), c(400)], widthPx: 600, maxCount: 2).count, 2)
        // 0 段目は 180〜200、1 段目は 156〜176、2 段目は 132〜152(上の目盛り 150 にかかるので使わない)。
        let bounded = PanoramaLabels.place([c(100), c(120), c(140), c(500)], widthPx: 600, maxCount: 3, minTop: 150, maxBottom: 210)
        XCTAssertEqual(bounded, [
            PanoramaLabels.Placed(index: 0, bottom: 200), PanoramaLabels.Placed(index: 1, bottom: 176),
            PanoramaLabels.Placed(index: 3, bottom: 200),
        ])
        // 下端 230 の札は、0 段目(210〜230)が下のボタン 210 にかかるので 1 段目(186〜206)に置く。
        let shifted = PanoramaLabels.place([PanoramaLabels.Candidate(x: 300, bottom: 230, width: 80, height: 20)],
                                           widthPx: 600, maxCount: 5, minTop: 150, maxBottom: 210)
        XCTAssertEqual(shifted, [PanoramaLabels.Placed(index: 0, bottom: 206)])
    }

    func testKeepsLabelsAwayFromAvoidedArea() {
        let c = { (x: Double) in PanoramaLabels.Candidate(x: x, bottom: 200, width: 80, height: 20) }
        // 右端のボタン(540〜600、170〜210)にかかる札は、1 段目(156〜176)でもかかるので 2 段目(132〜152)に置く。
        let button = [PanoramaLabels.Area(left: 540, top: 170, right: 600, bottom: 210)]
        XCTAssertEqual(PanoramaLabels.place([c(550), c(300)], widthPx: 600, maxCount: 5, avoid: button), [
            PanoramaLabels.Placed(index: 0, bottom: 152), PanoramaLabels.Placed(index: 1, bottom: 200),
        ])
        // どこにも置けなければ出さず、数にも入れない。
        XCTAssertEqual(PanoramaLabels.place([c(550), c(300)], widthPx: 600, maxCount: 1, minTop: 160, maxBottom: 210, avoid: button), [
            PanoramaLabels.Placed(index: 1, bottom: 200),
        ])
    }

    func testSlidesLabelsWhenTopIsBlocked() {
        // 札の高さ 20、山頂は札の下端の 10 下。上端 100。
        func placed(_ peakY: [Double]) -> [PanoramaLabels.Placed] {
            PanoramaLabels.place(
                peakY.map { PanoramaLabels.Candidate(x: 300, bottom: $0 - 10, width: 80, height: 20, peakY: $0) },
                widthPx: 600, maxCount: 5, minTop: 100, maxBottom: 300, visibleTop: 0)
        }
        func place(_ peakY: Double...) -> [PanoramaLabels.Placed] {
            placed(peakY).map { PanoramaLabels.Placed(index: $0.index, bottom: $0.bottom) }
        }
        func bottoms(_ values: Double...) -> [PanoramaLabels.Placed] {
            values.enumerated().map { PanoramaLabels.Placed(index: $0.offset, bottom: $0.element) }
        }
        // 余白があれば山頂の上、足りなければ上端(100)に付ける。山頂が札より上に来ても、画面に見えていれば出す。
        XCTAssertEqual(place(140), bottoms(130))
        XCTAssertEqual(place(125), bottoms(120))
        XCTAssertEqual(place(20), bottoms(120))
        // 上端に付けると山頂(110)にかかるときは、山頂を隠さないように 10 下(120〜140)へ置く。
        XCTAssertEqual(place(110), bottoms(140))
        XCTAssertEqual(place(110, 110), bottoms(140, 164))
        XCTAssertEqual(place(-1), [])
        // 同じ場所の 2 つ目は、上が空いていれば上、空いていなければ山頂の下。
        XCTAssertEqual(place(160, 160), bottoms(150, 126))
        XCTAssertEqual(place(125, 125), bottoms(120, 155))
        // 上の段が上端にかかっても、すきまがあれば 1 つ目の上の空いた所に置く。
        XCTAssertEqual(place(154, 156), bottoms(144, 120))
        // 離れすぎる所までは動かさない。
        XCTAssertEqual(place(125, 125, 125, 125), bottoms(120, 155, 179))
        // ほかの札に押されて山頂の下に来た札には線を引く。1 枚だけでも山頂の上に収まらないほど拡大したら、
        // 山頂のすぐ下(札 1 枚分のずれまで)では引かず、それより離れたら引く。
        XCTAssertEqual(placed([125, 125]).map(\.pointer), [true, true])
        XCTAssertEqual(placed([120]).map(\.pointer), [true])
        XCTAssertEqual(placed([119, 119, 119]).map(\.pointer), [false, false, true])
        XCTAssertEqual(placed([20]).map(\.pointer), [false])
    }

    func testObserverUsesGpsAltitudeOnlyWhenClearlyHigher() {
        // 日和田山の山頂近く(低精細の地形では 179 m、GPS では 266 m)と、上空。
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 179, gps: GpsAltitude(altitudeM: 266, accuracyM: 5)), 266)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 1500, accuracyM: 5)), 1500)
        // 差が小さい・GPS の方が低い・GPS の標高が分からないときは、地形の標高。
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 230, accuracyM: 5)), 230)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 229.9, accuracyM: 5)), 200)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 100, accuracyM: 5)), 200)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: nil), 200)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: .nan, accuracyM: 5)), 200)
        // 誤差が大きければ、その 2 倍以上高いときだけ使う。誤差が分からなければ使わない。
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 279, accuracyM: 40)), 200)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 280, accuracyM: 40)), 280)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 1500, accuracyM: nil)), 200)
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: 200, gps: GpsAltitude(altitudeM: 1500, accuracyM: -1)), 200)
        // 海(0 m 未満)とデータの外は 0 m と比べる。
        XCTAssertEqual(TerrainPanorama.observerGroundM(terrainM: .nan, gps: GpsAltitude(altitudeM: 40, accuracyM: 5)), 40)
        XCTAssertTrue(TerrainPanorama.observerGroundM(terrainM: .nan, gps: GpsAltitude(altitudeM: 10, accuracyM: 5)).isNaN)
    }

    func testLabelsDoNotHideOtherSummits() {
        // 手前の低い山(0)の札が、奥の高い山(1)の山頂(300, 185)にちょうど重なる。
        let candidates = [
            PanoramaLabels.Candidate(x: 310, bottom: 195, width: 80, height: 20, peakY: 205),
            PanoramaLabels.Candidate(x: 300, bottom: 175, width: 80, height: 20, peakY: 185),
        ]
        let summits = candidates.map { PanoramaLabels.Summit(x: $0.x, y: $0.peakY) }
        let plain = PanoramaLabels.place(candidates, widthPx: 600, maxCount: 5, minTop: 0)
        XCTAssertEqual(plain.first?.bottom, 195)
        // 1 段上げて山頂を見せる。奥の山の札は、それを避けてさらに上へ置く。
        let clear = PanoramaLabels.place(candidates, widthPx: 600, maxCount: 5, minTop: 0, summits: summits)
        XCTAssertEqual(clear.map(\.index), [0, 1])
        XCTAssertEqual(clear.map(\.bottom), [171, 127])
        // 隠さずに置ける所が無ければ、隠れても札を出す。
        let low = PanoramaLabels.place([candidates[0]], widthPx: 600, maxCount: 5, minTop: 170, maxBottom: 200, summits: summits)
        XCTAssertEqual(low.map(\.bottom), [195])
    }
}
