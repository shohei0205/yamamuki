// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の PanoramaCoverTest と同じ確認。
final class PanoramaCoverTests: XCTestCase {
    private let ring = PanoramaRing(halfKm: 2, samples: 5)

    private func cover(forest: UInt8, water: UInt8) -> PanoramaCover {
        PanoramaCover(rings: [ring], forest: [[UInt8](repeating: forest, count: 25)], water: [[UInt8](repeating: water, count: 25)])
    }

    func testSharedWeightsKeepForestAndWaterSeparate() {
        let forest = (0..<25).map { UInt8(($0 % 5) * 50) }
        let water = (0..<25).map { UInt8($0 / 5 == 3 ? 153 : 0) }
        let cover = PanoramaCover(rings: [ring], forest: [forest], water: [water])
        let inside = cover.valuesAt(0.5, -0.5)
        XCTAssertEqual(inside.forest, 125.0 / 255, accuracy: 1e-12)
        XCTAssertEqual(inside.water, 0.5, accuracy: 1e-12)
        let outside = cover.valuesAt(2.1, 0)
        XCTAssertTrue(outside.forest.isNaN)
        XCTAssertEqual(outside.water, 0)
    }

    func testSwitchesBetweenPresentAndMissingTilesAcrossTheDateLine() {
        let level = SurfaceLevel(z: 2, tilePixels: 4)
        let lat = SurfaceTiles.latitude(5.5 / 16)
        let points = [lat, 180, lat, 179, lat, -135, lat, -180]
        var calls: [SurfaceTile] = []
        let (forest, water, _) = PanoramaCover.sample(points, level: level, levels: [level]) { key, _ in
            calls.append(key)
            guard key.x == 3 else { return nil }
            return SurfaceRaster.TileLayers(forest: [UInt8](repeating: 100, count: 16), hillshade: nil,
                                            water: [UInt8](repeating: 60, count: 16))
        }
        XCTAssertEqual(forest, [50, 54, 0, 50])
        XCTAssertEqual(water, [30, 33, 0, 30])
        XCTAssertEqual(calls.map { $0.x }, [3, 0])
    }

    func testPreparedColorsFallBackOnlyAroundMissingTiles() {
        let grid = PanoramaGrid(rings: [ring], heights: [[Float](repeating: 0, count: 25)])
        let empty = [UInt8](repeating: 0, count: 25)
        var gaps = empty
        gaps[18] = 255
        let land = PanoramaCover(rings: [ring], forest: [empty], water: [empty], gaps: [gaps])
        let colors = PanoramaMaterials(grid, land)
        XCTAssertNotEqual(colors.color(-0.5, 0.5, 0, 0, nil), 0)
        XCTAssertEqual(colors.color(0.5, -0.5, 0, 0, nil), 0)
        XCTAssertEqual(land.valuesAt(0.5, -0.5).gap, 0.25)
    }

    func testKeepsFaintWaterBetweenGridPoints() {
        // 木曽付近の z9/451/201 にある、濃さ 51 の細い筋と両岸の並び。
        let water: [UInt8] = [0, 51, 34, 17, 51, 17, 17, 51, 17]
        let river = PanoramaCover(rings: [PanoramaRing(halfKm: 1, samples: 3)],
                                  forest: [[UInt8](repeating: 0, count: 9)], water: [water])
        for y in [-1.0, -0.5, 0.0, 0.5, 1.0] {
            XCTAssertGreaterThan(river.waterAt(0, y), 0)
            XCTAssertEqual(river.waterAt(-1, y), 0)
            XCTAssertEqual(river.waterAt(1, y), 0)
        }
        XCTAssertEqual(cover(forest: 0, water: 38).waterAt(0, 0), 0)
        XCTAssertTrue((0.3...0.4).contains(cover(forest: 0, water: 68).waterAt(0, 0)))
    }

    func testNarrowRiverKeepsItsCenterWithoutTintingTheBanks() {
        // 中央の列だけ水域の濃さが 0.4。岸へ向かって左右対称に薄くなる。
        let water: [UInt8] = (0..<25).map { $0 % 5 == 2 ? 102 : 0 }
        let river = PanoramaCover(rings: [ring], forest: [[UInt8](repeating: 0, count: 25)], water: [water])
        XCTAssertEqual(river.waterAt(0, 0), 1)
        for sign in [-1.0, 1.0] {
            XCTAssertEqual(river.waterAt(sign * 0.25, 0), 0.5, accuracy: 1e-9)
            XCTAssertEqual(river.waterAt(sign * 0.35, 0), 0)
        }
    }

    func testSamplesOffshoreWaterFromGrandparent() {
        let levels = (7...9).map { SurfaceLevel(z: $0, tilePixels: 8) }
        var calls: [SurfaceTile] = []
        let (_, water, _) = PanoramaCover.sample([33.1, 134.17], level: levels[2], levels: levels) { t, zoom in
            calls.append(t)
            XCTAssertEqual(t.z, zoom.z)
            guard t.z == 7 else { return nil }
            return SurfaceRaster.TileLayers(forest: nil, hillshade: nil, water: [UInt8](repeating: 255, count: 64))
        }
        XCTAssertEqual(calls, [
            SurfaceTile(z: 9, x: 446, y: 206), SurfaceTile(z: 8, x: 223, y: 103), SurfaceTile(z: 7, x: 111, y: 51),
        ])
        XCTAssertEqual(water, [255])
    }

    func testSamplesTilePixels() {
        // z2・一辺 4 画素のタイル(2, 1) だけがあり、森林は画素の列の番号×60、水域は行の番号×80。
        let level = SurfaceLevel(z: 2, tilePixels: 4)
        var calls: [SurfaceTile] = []
        let layers = SurfaceRaster.TileLayers(
            forest: (0..<16).map { UInt8(($0 % 4) * 60) },
            hillshade: nil,
            water: (0..<16).map { UInt8(($0 / 4) * 80) }
        )
        // 世界全体の画素(16 × 16)の中心の緯度経度。
        func point(_ px: Int, _ py: Int) -> [Double] {
            [SurfaceTiles.latitude((Double(py) + 0.5) / 16), SurfaceTiles.longitude((Double(px) + 0.5) / 16)]
        }
        let points = point(9, 6) + point(10, 7) + point(1, 1)
        let (forest, water, gaps) = PanoramaCover.sample(points, level: level, levels: [level]) { t, _ in
            calls.append(t)
            return t == SurfaceTile(z: 2, x: 2, y: 1) ? layers : nil
        }
        XCTAssertEqual(forest, [60, 120, 0])
        XCTAssertEqual(gaps, [0, 0, 255])
        XCTAssertEqual(water, [160, 240, 0])
        // 同じタイルは 1 回だけ読む。
        XCTAssertEqual(Set(calls).count, calls.count)
    }

    func testChoosesLevelPerRing() {
        let levels = [SurfaceLevel(z: 9, tilePixels: 512), SurfaceLevel(z: 10, tilePixels: 384),
                      SurfaceLevel(z: 8, tilePixels: 512), SurfaceLevel(z: 6, tilePixels: 512)]
        // 緯度 35° の画素の間隔は z10 で約 83 m、z9 で 125 m、z8 で 250 m、z6 で 1,002 m。
        // 段の点の間隔は 25 m・100 m・300 m・1,000 m。どの段も粗い 25 m は、最も細かい z10。
        let z = TerrainPanorama.rings.map { PanoramaCover.level(levels, ring: $0, lat: 35)?.z }
        XCTAssertEqual(z, [10, 10, 8, 8])
        XCTAssertNil(PanoramaCover.level([], ring: ring, lat: 35))
    }

    func testReadsCoverAtPoints() {
        let c = cover(forest: 255, water: 0)
        XCTAssertEqual(c.forestAt(0.3, -0.7), 1, accuracy: 1e-9)
        XCTAssertEqual(c.waterAt(0.3, -0.7), 0, accuracy: 1e-9)
        XCTAssertTrue(c.forestAt(3, 0).isNaN, "格子の外")
        XCTAssertEqual(c.waterAt(3, 0), 0, accuracy: 1e-9)
        // 水域の濃さは、0.15 以下の所を塗らず、濃い所を塗り切る。
        XCTAssertEqual(cover(forest: 0, water: 25).waterAt(0, 0), 0, accuracy: 1e-9)
        XCTAssertEqual(cover(forest: 0, water: 77).waterAt(0, 0), 0.55, accuracy: 0.01)
        XCTAssertEqual(cover(forest: 0, water: 130).waterAt(0, 0), 1, accuracy: 1e-9)
    }

    func testPaletteMixesForestAndWater() {
        let p = PanoramaPalette(
            [(0, 0x808080)], sea: 0x0000FF, haze: 0xFFFFFF, skyHorizon: 0xFF0000,
            shadeStrength: 0, openStops: [(0, 0x000000)], forestStops: [(0, 0xC8C8C8)]
        )
        // 地表データが無ければ標高の段彩だけで塗る。
        XCTAssertEqual(p.ground(500, sea: false, shade: 1, haze: 0), 0xFF80_8080)
        XCTAssertEqual(p.ground(500, sea: false, shade: 1, haze: 0, forest: 0.5), 0xFF64_6464)
        XCTAssertEqual(p.ground(500, sea: false, shade: 1, haze: 0, forest: 0.5, water: 1), 0xFF00_00FF)
        // 水面は空を映す。
        XCTAssertEqual(p.ground(500, sea: false, shade: 1, haze: 0, forest: 0, water: 1, reflection: 1), 0xFFFF_0000)
        XCTAssertEqual(p.ground(0, sea: true, shade: 1, haze: 0, reflection: 0.5), 0xFF80_0080)
    }

    func testMissingTileGraduallyReplacesFullWaterColor() {
        var water = [UInt8](repeating: 255, count: 25)
        var gaps = [UInt8](repeating: 0, count: 25)
        water[13] = 0
        gaps[13] = 255
        let cover = PanoramaCover(rings: [ring], forest: [[UInt8](repeating: 0, count: 25)], water: [water], gaps: [gaps])
        func color(_ x: Double) -> UInt32 {
            let land = cover.valuesAt(x, 0)
            XCTAssertEqual(land.water, 1)
            return PanoramaPalette.view.surface(0, sea: false, shade: 1, forest: land.forest,
                                                water: land.water, reflection: 0, gap: land.gap)
        }
        XCTAssertEqual(color(0), 0xFF7FA3BE)
        XCTAssertEqual(color(0.1), 0xFF8CABC1)
        XCTAssertEqual(color(0.3), 0xFFA5BBC6)
        XCTAssertEqual(color(0.6), 0xFFCCD4CE)
    }

    func testShadesAndHazesMissingTiles() {
        let p = PanoramaPalette([(0, 0)], sea: 0, haze: 0, skyHorizon: 0, shadeStrength: 1)
        let shaded = p.surface(0, sea: false, shade: 0.5, forest: 0, water: 0, reflection: 0, gap: 1)
        XCTAssertEqual(shaded, 0xFF807A6C)
        XCTAssertEqual(p.hazed(shaded, 0.5), 0xFF403D36)
    }

    func testRendersWaterFromCover() {
        let p = PanoramaPalette(
            [(0, 0xFFFFFF)], sea: 0x0000FF, haze: 0x0000FF, skyHorizon: 0x0000FF,
            shadeStrength: 0, openStops: [(0, 0xFFFFFF)], forestStops: [(0, 0xFFFFFF)]
        )
        let view = PanoramaView(degPerPx: 0.5, topDeg: 1, bottomDeg: -30)
        func bottom(_ c: PanoramaCover?, _ elevation: Float = 100) -> UInt32 {
            let flat = PanoramaGrid(rings: [ring], heights: [[Float](repeating: elevation, count: 25)])
            let eyeM = TerrainPanorama.eyeAltitude(nil, terrainM: Double(elevation))
            var image = [UInt32](repeating: 0, count: view.width * view.height)
            image.withUnsafeMutableBufferPointer {
                TerrainPanorama.render(flat, eyeM: eyeM, view: view, palette: p, into: $0, fromX: 0, untilX: 1, cover: c)
            }
            return image[(view.height - 1) * view.width] & 0xFF_FFFF
        }
        let level = SurfaceLevel(z: 9, tilePixels: 8)
        let points = [Double](repeating: 0, count: 50)
        let (f, w, g) = PanoramaCover.sample(points, level: level, levels: [level]) { _, _ in nil }
        let absent = PanoramaCover(rings: [ring], forest: [f], water: [w], gaps: [g])
        XCTAssertEqual(bottom(absent), 0xFFF4D8)
        XCTAssertEqual(bottom(absent, .nan), 0xFFF4D8)
        XCTAssertEqual(absent.valuesAt(0, 0).gap, 1)
        XCTAssertEqual(bottom(nil), 0xFF_FFFF)
        XCTAssertEqual(bottom(cover(forest: 0, water: 0)), 0xFF_FFFF)
        XCTAssertEqual(bottom(cover(forest: 0, water: 255)), 0x00_00FF)
        for h: Float in [0, -2.8, -3.85] {
            XCTAssertEqual(TerrainPanorama.eyeAltitude(nil, terrainM: Double(h)), TerrainPanorama.eyeAboveGroundM)
            XCTAssertEqual(bottom(cover(forest: 0, water: 0), h), 0xFF_FFFF)
            XCTAssertEqual(bottom(cover(forest: 0, water: 255), h), 0x00_00FF)
            XCTAssertEqual(bottom(nil, h), 0xFF_FFFF)
        }
        XCTAssertEqual(bottom(nil, .nan), 0xFF_FFFF)
        XCTAssertEqual(bottom(cover(forest: 0, water: 0), .nan), 0xFF_FFFF)
        XCTAssertEqual(bottom(cover(forest: 0, water: 255), .nan), 0x00_00FF)
    }
}
