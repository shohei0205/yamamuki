// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の TerrainRasterTest と同じ確認。
final class TerrainRasterTests: XCTestCase {
    private let frame = SurfaceFrame(centerLat: 35.3606, centerLon: 138.7274, radiusKm: 32)
    private let levels = (6...13).map { TerrainLevel(levelKey: $0, z: $0, errorUpMetres: 1, errorDownMetres: 1, slopeMode: .localHermite) }
    private let palette = TerrainPalette([(0, 0x000000), (1000, 0x6464C8)])

    func testChoosesCoarsestLevelFinerThanSamples() {
        // 格子の間隔は 64 km / 128 = 500 m。緯度 35° の制御点の間隔は z10 で約 489 m、z9 で約 978 m。
        XCTAssertEqual(TerrainRaster.chooseLevel(levels, frame: frame)?.z, 10)
        XCTAssertEqual(TerrainRaster.chooseLevel(levels, frame: SurfaceFrame(centerLat: 35.3606, centerLon: 138.7274, radiusKm: 1))?.z, 13)
        XCTAssertEqual(TerrainRaster.chooseLevel(levels, frame: SurfaceFrame(centerLat: 35.3606, centerLon: 138.7274, radiusKm: 2000))?.z, 6)
        XCTAssertNil(TerrainRaster.chooseLevel([], frame: frame))
    }

    func testPlansSamplesForFinestLevel() {
        // 緯度 35° の制御点の間隔は z12 で約 125 m、z11 で約 249 m、z9 で約 997 m。一辺 64 km。
        XCTAssertEqual(TerrainRaster.plan(levels, frame: frame), TerrainRasterPlan(level: levels[6], samples: 513))
        XCTAssertEqual(TerrainRaster.plan(levels.filter { $0.z <= 11 }, frame: frame), TerrainRasterPlan(level: levels[5], samples: 257))
        // 粗い段しか無ければ、点は増やさない
        XCTAssertEqual(TerrainRaster.plan(levels.filter { $0.z <= 9 }, frame: frame), TerrainRasterPlan(level: levels[3], samples: 129))
        // 狭い範囲は最も細かい段で、最小の点の数
        let narrow = SurfaceFrame(centerLat: 35.3606, centerLon: 138.7274, radiusKm: 2)
        XCTAssertEqual(TerrainRaster.plan(levels, frame: narrow), TerrainRasterPlan(level: levels[7], samples: 129))
        XCTAssertNil(TerrainRaster.plan([], frame: frame))
    }

    func testSamplesFromNorthWestByDistanceAndBearing() {
        let points = TerrainRaster.samplePoints(frame, samples: 3)
        XCTAssertEqual(points.count, 18)
        // 真ん中の点は中心。
        XCTAssertEqual(points[8], frame.centerLat, accuracy: 1e-9)
        XCTAssertEqual(points[9], frame.centerLon, accuracy: 1e-9)
        // 北西の角は北にも西にもずれ、南東の角は逆。
        XCTAssertTrue(points[0] > frame.centerLat && points[1] < frame.centerLon)
        XCTAssertTrue(points[16] < frame.centerLat && points[17] > frame.centerLon)
        // 真北の点は中心から 32 km。
        XCTAssertEqual(GeoMath.distanceKm(frame.centerLat, frame.centerLon, points[2], points[3]), 32, accuracy: 1e-6)
    }

    func testPaintsElevationAndLeavesSeaTransparent() {
        let samples = 3
        let flat = [Double](repeating: 500, count: samples * samples)
        let image = TerrainRaster.render(frame, elevations: flat, palette: palette, hillshade: true, samples: samples, size: 4)
        // 平らなら陰影は付かず、500 m の色(黒と青紫の中間)になる。
        XCTAssertTrue(image.allSatisfy { $0 == 0xFF32_3264 })

        let sea = (0..<(samples * samples)).map { $0 % samples == 0 ? Double.nan : -5 }
        XCTAssertTrue(TerrainRaster.render(frame, elevations: sea, palette: palette, hillshade: true, samples: samples, size: 4).allSatisfy { $0 == 0 })
    }

    func testLitFromNorthWest() {
        let samples = 5
        func image(_ rising: (Int, Int) -> Double, hillshade: Bool = true) -> [UInt32] {
            let e = (0..<(samples * samples)).map { rising($0 % samples, $0 / samples) }
            return TerrainRaster.render(frame, elevations: e, palette: palette, hillshade: hillshade, samples: samples, size: 8)
        }
        func blue(_ pixel: UInt32) -> UInt32 { pixel & 0xFF }
        // 南東へ上る斜面(北西を向く)は明るく、北西へ上る斜面(南東を向く)は暗い。段彩はどちらも最も高い色。
        let facingNorthWest = image { a, b in 3000 + 300 * Double(a + b - 4) }
        let facingSouthEast = image { a, b in 3000 - 300 * Double(a + b - 4) }
        let flat = image({ _, _ in 3000 }, hillshade: false)
        let center = 4 * 8 + 4
        XCTAssertGreaterThan(blue(facingNorthWest[center]), blue(flat[center]))
        XCTAssertLessThan(blue(facingSouthEast[center]), blue(flat[center]))
        // 陰影を付けなければ、中心の色は平らなときと同じ。
        XCTAssertEqual(image({ a, b in 3000 + 300 * Double(a + b - 4) }, hillshade: false)[center], flat[center])
    }

    func testPaletteMixesBetweenStops() {
        XCTAssertEqual(palette.paint(-10, brightness: 1), 0xFF00_0000)
        XCTAssertEqual(palette.paint(5000, brightness: 1), 0xFF64_64C8)
        XCTAssertEqual(palette.paint(250, brightness: 1), 0xFF19_1932)
        XCTAssertEqual(TerrainPalette([(0, 0xC8C8C8)]).paint(0, brightness: 2), 0xFFFF_FFFF)
    }
}
