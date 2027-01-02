// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class SurfaceRasterTests: XCTestCase {
    func testZoomBackUsesWidePreviewUntilTheNewOneCoversTheCorners() throws {
        let wide = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 36, lon: 138, rangeKm: 320))
        let close = try XCTUnwrap(SurfaceRaster.previewFrame(wide, lat: 36, lon: 138, rangeKm: 2))
        let reach = 320 * SurfaceRaster.reach
        XCTAssertFalse(SurfaceRaster.useWiderPreview(close, wider: wide, lat: 36, lon: 138, reachKm: 2.4))
        XCTAssertTrue(SurfaceRaster.useWiderPreview(close, wider: wide, lat: 36, lon: 138, reachKm: reach))
        XCTAssertTrue(SurfaceRaster.useWiderPreview(close, wider: wide, lat: 37, lon: 139, reachKm: reach * 1.3))
        XCTAssertFalse(SurfaceRaster.useWiderPreview(close, wider: wide, lat: 16, lon: 138, reachKm: reach))
        let next = try XCTUnwrap(SurfaceRaster.previewFrame(close, lat: 36, lon: 138, rangeKm: 160))
        XCTAssertFalse(SurfaceRaster.useWiderPreview(next, wider: wide, lat: 36, lon: 138, reachKm: reach))
    }

    func testWidePreviewStartsEarlyAndFollowsFastScroll() throws {
        let old = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 35, lon: 139, rangeKm: 320))
        let radius = old.radiusKm / 2
        let (lat, lon) = GeoMath.destination(35, 139, distanceKm: radius * 0.8, bearingDeg: 0)
        XCTAssertNil(SurfaceRaster.previewFrame(old, lat: lat, lon: lon, rangeKm: 320, online: true))
        let next = try XCTUnwrap(SurfaceRaster.previewFrame(old, lat: lat, lon: lon, rangeKm: 320))
        XCTAssertGreaterThan(next.centerLat, lat)
        XCTAssertNil(SurfaceRaster.previewFrame(next, lat: lat, lon: lon, rangeKm: 320))
        let back = try XCTUnwrap(SurfaceRaster.previewFrame(next, lat: 35, lon: 139, rangeKm: 320))
        XCTAssertLessThan(back.centerLat, 35)
        XCTAssertNil(SurfaceRaster.previewFrame(back, lat: 35, lon: 139, rangeKm: 320))
        let smaller = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 35, lon: 139, rangeKm: 160))
        XCTAssertEqual(old, SurfaceRaster.previewFrame(smaller, lat: 35, lon: 139, rangeKm: 320))
        XCTAssertFalse(SurfaceRaster.fastPreview(80))
        XCTAssertTrue(SurfaceRaster.fastPreview(160))
    }

    func testFastScrollReusesMovingSurfaceAcrossFrames() {
        var image: SurfaceFrame?
        var builds = 0
        for i in 0...180 {
            let lat = 43.06 + (32.8 - 43.06) * Double(i) / 180
            let lon = 141.35 + (130.7 - 141.35) * Double(i) / 180
            if let next = SurfaceRaster.cpuDetailFrame(image, lat, lon, 640) {
                image = next
                builds += 1
            }
            XCTAssertFalse(SurfaceRaster.needsRender(image, centerLat: lat, centerLon: lon, rangeKm: 640))
        }
        XCTAssertTrue((2...8).contains(builds))
    }

    func testScrollKeepsNearbyTilesUntilNextPreviewArrives() {
        let detail = SurfaceFrame(centerLat: 35, centerLon: 139, radiusKm: SurfaceRaster.radiusKm(4))
        let preview = SurfaceFrame(centerLat: 35.15, centerLon: 139, radiusKm: detail.radiusKm)
        func usePreview(_ lat: Double) -> Bool {
            SurfaceRaster.useMapPreview(detail, complete: true, preview: preview, lat: lat, lon: 139, rangeKm: 4)
        }

        XCTAssertTrue(usePreview(35.17))
        // 移動先の画像の端を越えても、画面中央のタイルはまだ残っている。
        XCTAssertTrue(SurfaceRaster.needsRender(preview, centerLat: 35.19, centerLon: 139, rangeKm: 4))
        XCTAssertTrue(usePreview(35.19))
        XCTAssertFalse(usePreview(35.05))
        XCTAssertFalse(usePreview(35))
    }

    func testWaterOverlayLeavesDryPixelsTransparent() throws {
        let pixels = try SurfaceRaster.render(SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 1.0),
            level: SurfaceLevel(z: 12, tilePixels: 16), palette: .mapUnderlay, shade: nil, size: 32, sharpen: false) { tile in
            SurfaceRaster.TileLayers(forest: nil, hillshade: nil, water: [UInt8](repeating: tile.x < 2048 ? 0 : 255, count: 256))
        }
        XCTAssertEqual(pixels.first, 0)
        XCTAssertEqual(pixels.last, 0xFFBAC8D1)
        XCTAssertTrue(pixels.contains { (1...254).contains($0 >> 24) })
    }

    func testMapUnderlayUsesGrayForOpenLandAndForest() throws {
        func draw(_ forest: UInt8, _ water: UInt8?) throws -> UInt32 {
            let pixels = try SurfaceRaster.render(SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 0.1),
                level: SurfaceLevel(z: 12, tilePixels: 16), palette: .mapUnderlay, shade: nil, size: 32, sharpen: false) { _ in
                SurfaceRaster.TileLayers(forest: [UInt8](repeating: forest, count: 256), hillshade: nil,
                                         water: water.map { [UInt8](repeating: $0, count: 256) })
            }
            return pixels[0]
        }
        XCTAssertEqual(try draw(0, nil), 0xFFE8E8E8)
        XCTAssertEqual(try draw(255, 0), 0xFFE8E8E8)
        XCTAssertEqual(try draw(255, 255), 0xFFBAC8D1)
        XCTAssertEqual(try draw(255, 128), 0xFFD1D8DC)
    }

    func testCpuPreparesDetailBeforeTheEdgeAndReusesIt() {
        let start = SurfaceRaster.detailFrame(35, 139, 4)
        XCTAssertEqual(start, SurfaceRaster.cpuDetailFrame(nil, 35, 139, 4))
        XCTAssertNil(SurfaceRaster.cpuDetailFrame(start, 35.001, 139, 4))
        XCTAssertFalse(SurfaceRaster.needsRender(start, centerLat: 35.02, centerLon: 139, rangeKm: 4))
        let next = SurfaceRaster.detailFrame(35.02, 139, 4)
        XCTAssertEqual(next, SurfaceRaster.cpuDetailFrame(start, 35.02, 139, 4))
        XCTAssertNil(SurfaceRaster.cpuDetailFrame(next, 35.02, 139, 4))
        XCTAssertEqual(SurfaceRaster.detailFrame(35.02, 139, 1), SurfaceRaster.cpuDetailFrame(next, 35.02, 139, 1))
    }

    func testForestSplineMeetsWithTheSameSlopeAcrossPixels() {
        let left = [10, 32, 160, 2, 40, 245, 90, 100, 220]
        let right = [32, 160, 180, 40, 245, 30, 100, 220, 90]
        let step = 1e-6
        for y in [0.0, 0.25, 0.5, 1.0] {
            let at = SurfaceRaster.forestSpline(left, 1, y)
            XCTAssertEqual(at, SurfaceRaster.forestSpline(right, 0, y), accuracy: 1e-9)
            let before = (at - SurfaceRaster.forestSpline(left, 1 - step, y)) / step
            let after = (SurfaceRaster.forestSpline(right, step, y) - at) / step
            XCTAssertEqual(before, after, accuracy: 0.001)
        }
        var clearing = [Int](repeating: 255, count: 9)
        XCTAssertEqual(SurfaceRaster.forestSpline(clearing, 0.31, 0.58), 255, accuracy: 1e-9)
        clearing[4] = 0
        XCTAssertLessThan(SurfaceRaster.forestSpline(clearing, 0.5, 0.5), 127.5)
    }

    func testWaterCorrectionChangesGraduallyAtTheBank() {
        func mask(_ peak: Int, _ bank: Int) -> Int {
            let raw: [UInt8] = [0, 0, 0, UInt8(peak), 110, UInt8(bank), 0, 0, 0]
            let tile = SurfaceTile(z: 10, x: 909, y: 403)
            let result = SurfaceRaster.waterMask(tile, side: 3, raw: raw, gain: 2048) { _ in nil }
            return Int(result[4])
        }
        for peak in 161...255 {
            XCTAssertLessThanOrEqual(abs(mask(peak, 160) - mask(peak - 1, 160)), 3)
        }
        XCTAssertLessThanOrEqual(abs(mask(210, 110) - mask(210, 111)), 2)
    }

    func testWaterBoundaryKeepsTheBankBetweenParallelChannelsAcrossTiles() {
        // 本流と細い水路の間に、水域の濃さが 1/3 残る中州を置く。
        let row: [UInt8] = [255, 255, 85, 187, 0, 50]
        let tile = SurfaceTile(z: 10, x: 909, y: 403)
        func mask(_ start: Int, _ side: Int) -> [UInt8] {
            func data(_ x: Int) -> [UInt8] {
                (0..<(side * side)).map { i in
                    let k = x + i % side
                    return row.indices.contains(k) ? row[k] : 0
                }
            }
            return SurfaceRaster.waterMask(tile, side: side, raw: data(start), gain: 2048) {
                SurfaceRaster.TileLayers(forest: nil, hillshade: nil, water: data(start + ($0.x - tile.x) * side))
            }
        }
        let whole = mask(0, 6)
        let split = Array(mask(0, 3).prefix(3)) + Array(mask(3, 3).prefix(3))
        XCTAssertEqual(Array(whole.prefix(6)), split)
        XCTAssertLessThan(whole[2], 40)
        XCTAssertGreaterThan(whole[3], 200)
        XCTAssertGreaterThan(whole[5], 128)
    }

    func testShadeDirectionUsesOuterSamplesForThinRidges() {
        // 左上の 2×2 だけでは、どちらの対角線も明暗差がゼロになる。
        let ridge = [180, 60, 60, 60, 180, 60, 60, 60, 180]
        let other = [60, 60, 180, 60, 180, 60, 180, 60, 60]
        let peak = [60, 60, 60, 60, 180, 60, 60, 60, 60]
        let direction = SurfaceRaster.shadeDirection(ridge, 0.25, 0.25)
        XCTAssertGreaterThan(direction, 0.95)
        XCTAssertEqual(-direction, SurfaceRaster.shadeDirection(other, 0.75, 0.25))
        XCTAssertEqual(0, SurfaceRaster.shadeDirection(peak, 0.5, 0.5))
        XCTAssertEqual(0, SurfaceRaster.shadeDirection([Int](repeating: 128, count: 9), 0.5, 0.5))
        // 接する区画の中心をまたいでも、共有する列が同じなら方向も同じ。
        let next = [60, 60, 30, 180, 60, 0, 60, 180, 200]
        XCTAssertEqual(SurfaceRaster.shadeDirection(ridge, 1, 0.25), SurfaceRaster.shadeDirection(next, 0, 0.25))
    }

    func testShadeFollowsEitherDiagonalAcrossFourTiles() throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 0.1)
        let level = SurfaceLevel(z: 12, tilePixels: 16)
        let palette = SurfacePalette(ground: 0x808080, forest: 0xFFFFFF, water: 0x0000FF)
        func draw(_ corners: [Int], _ detail: Bool) throws -> [Int] {
            let image = try SurfaceRaster.render(frame, level: level, palette: palette,
                shade: SurfaceShade(neutral: 128, strength: 1), size: 32, sharpen: detail) { tile in
                let index = (tile.y - 2047) * 2 + tile.x - 2047
                return SurfaceRaster.TileLayers(forest: [UInt8](repeating: 0, count: 256),
                    hillshade: [UInt8](repeating: UInt8(corners[index]), count: 256), water: nil)
            }
            return image.map { Int($0 & 255) }
        }
        // 赤道と本初子午線の交点で、異なる 4 枚から補間する。
        for corners in [[180, 60, 180, 180], [60, 180, 180, 180]] {
            let preview = try draw(corners, false)
            let detail = try draw(corners, true)
            XCTAssertTrue((149...151).contains(preview[16 * 32 + 16]))
            XCTAssertTrue((175...180).contains(detail[16 * 32 + 16]))
            XCTAssertTrue(detail.allSatisfy { (60...180).contains($0) })
        }
        for corners in [[80, 120, 140, 180], [40, 200, 200, 40]] {
            XCTAssertEqual(try draw(corners, false), try draw(corners, true))
        }
    }

    func testMissingTileUsesNearestParentAndPreservesExistingLayers() {
        let tile = SurfaceTile(z: 4, x: 5, y: 6)
        let level = SurfaceLevel(z: 4, tilePixels: 3)
        let levels = [1, 3, 2, 4].map { SurfaceLevel(z: $0, tilePixels: 8) }
        var seen: [SurfaceTile] = []
        let parent = SurfaceRaster.TileLayers(forest: nil, hillshade: nil, water: (0..<64).map { UInt8($0) })
        let result = SurfaceRaster.tileWithParents(tile, level: level, levels: levels) { key, _ in
            seen.append(key)
            return key.z <= 2 ? parent : nil
        }
        XCTAssertEqual(seen, [tile, SurfaceTile(z: 3, x: 2, y: 3), SurfaceTile(z: 2, x: 1, y: 1)])
        XCTAssertEqual(result?.water?.count, 9)
        XCTAssertEqual(result?.water?[4], 39)
        XCTAssertNil(result?.forest)
        let land = SurfaceRaster.TileLayers(forest: [UInt8](repeating: 0, count: 9), hillshade: nil, water: nil)
        let exact = SurfaceRaster.tileWithParents(tile, level: level, levels: levels) { key, _ in key == tile ? land : parent }
        XCTAssertEqual(exact?.forest, land.forest)
        XCTAssertNil(exact?.water)
        XCTAssertNil(SurfaceRaster.tileWithParents(tile, level: level, levels: levels) { _, _ in nil })
    }

    func testBosoOffshoreUsesLowerLeftPartOfZoomSeven() throws {
        let level = SurfaceLevel(z: 10, tilePixels: 384)
        let levels = (5...9).map { SurfaceLevel(z: $0, tilePixels: 512) }
        var parent = [UInt8](repeating: 0, count: 512 * 512)
        for y in 255...320 {
            for x in 0...64 { parent[y * 512 + x] = 255 }
        }
        let result = SurfaceRaster.tileWithParents(SurfaceTile(z: 10, x: 912, y: 404), level: level, levels: levels) { key, _ in
            key == SurfaceTile(z: 7, x: 114, y: 50) ? SurfaceRaster.TileLayers(forest: nil, hillshade: nil, water: parent) : nil
        }
        let water = try XCTUnwrap(result?.water)
        XCTAssertEqual(water.count, 384 * 384)
        XCTAssertTrue(water.allSatisfy { $0 == 255 })
    }

    func testParallelDetailReusesCachedTilesAcrossBandsAndFrames() async throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 1500)
        let level = SurfaceLevel(z: 4, tilePixels: 16)
        let cache = SurfaceTileCache<[UInt32]>()
        let data: @Sendable (SurfaceTile) -> [UInt32] = { key in
            Array(repeating: 0xff000000 | (UInt32(key.x) << 8) | UInt32(key.y), count: 256)
        }
        let expected = try SurfaceRaster.renderImage(frame, level: level, size: 67) { data($0) }
        let first = try await SurfaceRaster.renderImageDetail(frame, level: level, size: 67) { key in
            let pixels = data(key)
            cache.put(key, value: pixels, bytes: pixels.count * 4, coarse: false)
            return pixels
        }
        let second = try await SurfaceRaster.renderImageDetail(frame, level: level, size: 67) { key in
            cache.get(key, coarse: true)
        }
        XCTAssertEqual(expected, first)
        XCTAssertEqual(expected, second)
    }

    func testPreviewChoosesLevelByResolution() throws {
        let levels = (5...9).map { SurfaceLevel(z: $0, tilePixels: 512) }
        let frame = SurfaceFrame(centerLat: 36, centerLon: 138, radiusKm: 64)
        XCTAssertEqual(SurfaceRaster.chooseLevel(levels, frame: frame, size: 320)?.z, 7)
        XCTAssertEqual(SurfaceRaster.chooseLevel(levels, frame: frame, size: 640)?.z, 8)
        let wide = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 36, lon: 138, rangeKm: 320))
        XCTAssertEqual(SurfaceRaster.chooseLevel(levels, frame: wide, size: 640)?.z, 5)
    }

    func testDetailCannotEvictCoarseTilesAndZoomReusesPixels() {
        let cache = SurfaceTileCache<String>(wideBytes: 4, detailBytes: 3)
        let a = SurfaceTile(z: 5, x: 0, y: 0)
        let b = SurfaceTile(z: 6, x: 1, y: 1)
        let c = SurfaceTile(z: 7, x: 2, y: 2)
        let d = SurfaceTile(z: 7, x: 3, y: 2)
        cache.put(a, value: "a", bytes: 2, coarse: true)
        cache.put(b, value: "b", bytes: 2, coarse: false)
        XCTAssertEqual(cache.get(b, coarse: true), "b")
        cache.put(c, value: "c", bytes: 3, coarse: false)
        cache.put(d, value: "d", bytes: 3, coarse: false)
        XCTAssertFalse(cache.contains(c))
        XCTAssertTrue(cache.contains(b))
        XCTAssertEqual(cache.get(a, coarse: false), "a")
        cache.put(c, value: "c", bytes: 2, coarse: true)
        XCTAssertFalse(cache.contains(b))
        XCTAssertTrue(cache.contains(a) && cache.contains(d))
        cache.put(b, value: "large", bytes: 5, coarse: true)
        XCTAssertFalse(cache.contains(b))
        XCTAssertTrue(cache.contains(c))
    }

    func testPreviewLooksAheadWithoutLosingTheCurrentView() throws {
        let old = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 35, lon: 139, rangeKm: 10))
        let north = try XCTUnwrap(SurfaceRaster.previewFrame(old, lat: 35.5, lon: 139, rangeKm: 10))
        XCTAssertGreaterThan(north.centerLat, 35.5)
        XCTAssertNil(SurfaceRaster.previewFrame(north, lat: 35.5, lon: 139, rangeKm: 10))
        let south = try XCTUnwrap(SurfaceRaster.previewFrame(north, lat: 35, lon: 139, rangeKm: 10))
        XCTAssertLessThan(south.centerLat, 35)
        XCTAssertNil(SurfaceRaster.previewFrame(south, lat: 35, lon: 139, rangeKm: 10))
    }

    func testOnlinePreviewLeavesMissingTilesEmptyUntilTheSameZoomArrives() throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 40)
        let fine = (0..<65536).map { UInt32(0xFF000000) | UInt32($0 & 255) * 0x010101 }
        for surface in OnlineSurface.allCases {
            let level = try XCTUnwrap(SurfaceRaster.chooseLevel(surface.levels, frame: frame))
            let expected = try SurfaceRaster.renderImage(frame, level: level, size: 64) { _ in fine }
            var seen = Set<SurfaceTile>()
            let mixed = try SurfaceRaster.renderImage(frame, level: level, size: 64) { tile in
                XCTAssertTrue(seen.insert(tile).inserted)
                XCTAssertEqual(level.z, tile.z)
                return tile.x < (1 << (tile.z - 1)) ? fine : nil
            }
            XCTAssertEqual(expected[10], mixed[10])
            XCTAssertEqual(0, mixed[55])
            let filled = try SurfaceRaster.renderImage(frame, level: level, size: 64) { tile in
                XCTAssertEqual(level.z, tile.z)
                return fine
            }
            XCTAssertEqual(expected, filled)
        }
    }

    func testOnlineZoomChangesOnlyAfterAllRequestsFinish() {
        XCTAssertTrue(SurfaceRaster.canShowTiles(current: nil, next: 12, complete: false))
        XCTAssertTrue(SurfaceRaster.canShowTiles(current: 12, next: 12, complete: false))
        for target in [9, 11, 13, 15] {
            XCTAssertFalse(SurfaceRaster.canShowTiles(current: 12, next: target, complete: false))
            XCTAssertTrue(SurfaceRaster.canShowTiles(current: 12, next: target, complete: true))
        }
    }

    func testPreviewSizeAndTileSelectionStayWithinOneLevel() throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 40)
        XCTAssertEqual(SurfaceRaster.previewSizeForMove(nil, next: frame), 640)
        XCTAssertEqual(SurfaceRaster.previewSizeForMove(frame, next: SurfaceFrame(centerLat: 0.2, centerLon: 0, radiusKm: 40)), 640)
        XCTAssertEqual(SurfaceRaster.previewSizeForMove(frame, next: SurfaceFrame(centerLat: 1, centerLon: 0, radiusKm: 40)), 320)
        XCTAssertEqual(SurfaceRaster.previewSizeForMove(frame, next: SurfaceFrame(centerLat: 1, centerLon: 0, radiusKm: 40), online: true), 640)
        for surface in OnlineSurface.allCases {
            let level = try XCTUnwrap(SurfaceRaster.chooseLevel(surface.levels, frame: frame))
            let tiles = SurfaceRaster.detailTiles(frame, level: level)
            XCTAssertEqual(256, level.tilePixels)
            XCTAssertTrue(!tiles.isEmpty && tiles.allSatisfy { $0.z == level.z })
            let tile = SurfaceTiles.tileAt(0.001, -0.001, z: level.z)
            XCTAssertTrue(tiles.contains(tile))
            for depth in 1...3 {
                XCTAssertFalse(tiles.contains(SurfaceTiles.tileAt(0.001, -0.001, z: tile.z - depth)))
            }
        }
    }

    func testPreviewSurvivesSmallPansAndRefreshesOnLargeChanges() throws {
        let frame = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 35, lon: 139, rangeKm: 10))
        XCTAssertEqual(frame.radiusKm, 2 * SurfaceRaster.radiusKm(10))
        XCTAssertNil(SurfaceRaster.previewFrame(frame, lat: 35.01, lon: 139, rangeKm: 10))
        let wide = SurfaceFrame(centerLat: 35, centerLon: 139, radiusKm: 3 * SurfaceRaster.radiusKm(10))
        XCTAssertNil(SurfaceRaster.previewFrame(wide, lat: 35, lon: 139, rangeKm: 10))
        XCTAssertEqual(SurfaceRaster.previewFrame(wide, lat: 35, lon: 139, rangeKm: 10, online: true)?.radiusKm, frame.radiusKm)
        XCTAssertNil(SurfaceRaster.previewFrame(frame, lat: 35.01, lon: 139, rangeKm: 10, online: true))
        XCTAssertNotNil(SurfaceRaster.previewFrame(frame, lat: 36, lon: 139, rangeKm: 10))
        XCTAssertNotNil(SurfaceRaster.previewFrame(frame, lat: 35, lon: 139, rangeKm: 1))
        XCTAssertNotNil(SurfaceRaster.previewFrame(frame, lat: 35, lon: 139, rangeKm: 100))
    }

    private let fujiLat = 35.3606
    private let fujiLon = 138.7274
    private let z9Levels = (5...9).map { SurfaceLevel(z: $0, tilePixels: 512) }

    func testWaterNeighborsLoadOnceAndMatchSingleTile() throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 1500)
        let shade = SurfaceShade(neutral: 128, strength: 1)
        var seen = Set<SurfaceTile>()
        func draw(_ level: SurfaceLevel) throws -> [UInt32] {
            let side = level.tilePixels
            return try SurfaceRaster.render(frame, level: level, palette: gray, shade: shade, size: 65) { key in
                XCTAssertTrue(seen.insert(key).inserted)
                func mask(_ a: Int, _ b: Int) -> [UInt8] {
                    (0..<(side * side)).map { i in
                        let x = key.x * side + i % side
                        let y = key.y * side + i / side
                        return UInt8(truncatingIfNeeded: x * a + y * b)
                    }
                }
                return SurfaceRaster.TileLayers(forest: mask(19, 5), hillshade: mask(7, 17), water: mask(11, 13))
            }
        }
        XCTAssertEqual(try draw(SurfaceLevel(z: 0, tilePixels: 256)), try draw(SurfaceLevel(z: 4, tilePixels: 16)))
        XCTAssertGreaterThan(seen.count, 5)
    }

    func testWaterOutsideTheImageDoesNotLoadMoreNeighbors() throws {
        // 原点は 4 枚の境界。各タイルの外周にも水があるが、画面から遠い側の補正は不要。
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 300)
        var seen = Set<SurfaceTile>()
        func draw(_ level: SurfaceLevel) throws -> [UInt32] {
            try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: 65) { key in
                XCTAssertTrue(seen.insert(key).inserted)
                let water = [UInt8](repeating: 40, count: level.tilePixels * level.tilePixels)
                return SurfaceRaster.TileLayers(forest: nil, hillshade: nil, water: water)
            }
        }
        let expected = try draw(SurfaceLevel(z: 0, tilePixels: 256))
        seen.removeAll()
        XCTAssertEqual(expected, try draw(SurfaceLevel(z: 4, tilePixels: 16)))
        XCTAssertEqual(seen.count, 4)
    }

    func testZoomKeepsScreenUntilDetailIsFiner() {
        func frame(_ radius: Double) -> SurfaceFrame {
            SurfaceFrame(centerLat: 36.3, centerLon: 137.65, radiusKm: radius)
        }
        let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 2100,
                                          pixelsPerKm: 4, heading: 0)
        let screen = SurfaceRaster.ScreenImage(frame: frame(640), view: view, image: ())
        // 画面用画像は 250 m/画素。詳細画像が 500 m/画素になっても前の画像を使う。
        XCTAssertTrue(screen.canDrawOver(frame(640)))
        XCTAssertTrue(screen.canDrawOver(frame(320)))
        XCTAssertTrue(screen.canDrawOver(frame(160)))
        XCTAssertFalse(screen.canDrawOver(frame(80)))
        XCTAssertFalse(screen.canDrawOver(frame(1280)))
    }

    func testOffscreenTilesKeepRecentKeysAtCurrentZoomOnly() {
        let keys = (0...40).map { SurfaceTile(z: 8, x: $0, y: 100) }
        let visible = [keys[1], keys[4]]
        let older = [SurfaceTile(z: 7, x: 0, y: 50)] + keys
        XCTAssertEqual(SurfaceRaster.offscreenTiles(older, requested: visible),
                       Array(keys.filter { !visible.contains($0) }.prefix(24)))
        XCTAssertTrue(SurfaceRaster.offscreenTiles(keys, requested: []).isEmpty)
    }

    func testOnlineTilesStayAlignedWhenTheBaseMovesNorth() throws {
        let observer = MapCenter(32.8, 130.7)
        let center = MapCenter(43.06, 141.35)
        var before = SurfaceRaster.onlineFrame(.gsiPale, lat: 35.3, lon: 136, rangeKm: 640, chartPixels: 1800)
        before.onlineOrigin = observer
        var after = SurfaceFrame(centerLat: center.latitude, centerLon: center.longitude,
                                 radiusKm: before.radiusKm, onlineLevel: before.onlineLevel)
        after.onlineOrigin = observer
        func view(_ frame: SurfaceFrame) throws -> SurfaceRaster.Viewport {
            try XCTUnwrap(SurfaceRaster.screenViewport(frame, observer: observer, center: center, heading: 37,
                                                       width: 1200, height: 2000, originY: 1700, pixelsPerKm: 3))
        }
        let visible = try view(before)
        XCTAssertEqual(visible, try view(after))
        let keys = SurfaceRaster.screenTiles(before, view: visible)
        XCTAssertEqual(keys, SurfaceRaster.screenTiles(after, view: visible))
        let tile = try XCTUnwrap(keys.first)
        XCTAssertEqual(SurfaceRaster.TileMesh(before, tile: tile).vertices, SurfaceRaster.TileMesh(after, tile: tile).vertices)
    }

    func testOnlineAheadKeepsZoomAndFollowsPan() {
        func viewport(_ x: Double, _ y: Double, scale: Double = 4, heading: Double = 45) -> SurfaceRaster.Viewport {
            SurfaceRaster.Viewport(width: 1200, height: 2400, originX: x, originY: y, pixelsPerKm: scale, heading: heading)
        }
        let view = viewport(600, 2100)
        let area = view.onlineAhead(viewport(500, 2200))
        XCTAssertEqual(area.width, 2400)
        XCTAssertEqual(area.height, 3600)
        XCTAssertEqual(area.originX, 1500)
        XCTAssertEqual(area.originY, 2400)
        XCTAssertTrue(area.coversOnline(viewport(1200, 1500)))
        XCTAssertFalse(area.coversOnline(viewport(300, 2100)))
        XCTAssertFalse(area.coversOnline(viewport(600, 2100, heading: 90)))
        XCTAssertFalse(area.coversOnline(viewport(600, 2100, scale: 8)))
        XCTAssertEqual(view.onlineMargin, view.onlineAhead(viewport(600, 2100, scale: 8)))
        let frame = SurfaceRaster.onlineFrame(.gsiPale, lat: 36.3, lon: 137.65, rangeKm: 640, chartPixels: 1800)
        let keys = SurfaceRaster.screenTiles(frame, view: area)
        XCTAssertFalse(keys.isEmpty)
        XCTAssertTrue(keys.allSatisfy { $0.z == frame.onlineLevel?.z })
        XCTAssertTrue(Set(keys).isSuperset(of: SurfaceRaster.screenTiles(frame, view: view)))
    }

    func testMotionBackdropAddsSpaceWithoutMovingTheCenter() throws {
        let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 2100,
                                          pixelsPerKm: 4, heading: 45)
        XCTAssertEqual(view, view.onlineMargin.visible)
        XCTAssertEqual(view.onlineMargin.margin, 300)
        let frame = try XCTUnwrap(SurfaceRaster.previewFrame(nil, lat: 43.06, lon: 141.35, rangeKm: 640))
        let small = SurfaceRaster.backdropViewport(frame, size: SurfaceRaster.previewSize)
        XCTAssertEqual(small.originX / small.pixelsPerKm, frame.radiusKm, accuracy: 1e-6)
        XCTAssertEqual(small.originY / small.pixelsPerKm, frame.radiusKm, accuracy: 1e-6)
        let image = SurfaceRaster.ScreenImage(frame: frame, view: small, image: 1)
        let end = image.pixelAt(MapCenter(32.8, 130.7))
        XCTAssertTrue((0...Double(small.width)).contains(end.x) && (0...Double(small.height)).contains(end.y))
    }

    func testSmallPansKeepAnImageBehindTheMovingEdge() {
        let frame = SurfaceRaster.detailFrame(36.3, 137.65, 350)
        var history = [SurfaceRaster.ScreenImage<Int>]()
        for x in 0...120 {
            let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600 + Double(x),
                                              originY: 2100, pixelsPerKm: 4, heading: 0)
            history = SurfaceRaster.ScreenImage(frame: frame, view: view, image: x).addingTo(history)
        }
        XCTAssertEqual(history.map { $0.image }, [120, 0])
        let padded = SurfaceRaster.Viewport(width: 1400, height: 2600, originX: 820, originY: 2200,
                                            pixelsPerKm: 4, heading: 0, margin: 100)
        let ready = SurfaceRaster.ScreenImage(frame: frame, view: padded, image: 121).addingTo(history)
        XCTAssertEqual(ready.map { $0.image }, [121, 0])
    }

    func testZoomingInKeepsWidestScreen() {
        var screens = [SurfaceRaster.ScreenImage<Int>]()
        for range in [640, 80, 10, 1] {
            let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 2100,
                                              pixelsPerKm: 1800 / Double(range), heading: 0)
            let frame = SurfaceRaster.detailFrame(36.3, 137.65, Double(range))
            screens = SurfaceRaster.ScreenImage(frame: frame, view: view, image: range).addingTo(screens)
        }
        XCTAssertEqual(screens.map { $0.image }, [1, 10, 640])
    }

    func testSurfaceScreensKeepDistantRegionsAndPreviousView() throws {
        let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 2100,
                                          pixelsPerKm: 3, heading: 90)
        func screen(_ lat: Double, _ lon: Double) -> SurfaceRaster.ScreenImage<Double> {
            SurfaceRaster.ScreenImage(frame: SurfaceRaster.detailFrame(lat, lon, 640), view: view, image: lat)
        }
        let north = screen(43.06, 141.35)
        let south = screen(32.8, 130.7)
        let moved = screen(32.81, 130.7)
        let history = moved.addingTo(south.addingTo([north]))
        XCTAssertEqual(history.map { $0.image }, [moved.image, south.image, north.image])
        let point = GeoMath.destination(43.06, 141.35, distanceKm: 50, bearingDeg: 90)
        let pixel = try XCTUnwrap(history.last).pixelAt(MapCenter(point.lat, point.lon))
        XCTAssertEqual(pixel.x, 600, accuracy: 0.001)
        XCTAssertEqual(pixel.y, 1950, accuracy: 0.001)
        let tokyo = screen(35.68, 139.76)
        let osaka = screen(34.69, 135.5)
        XCTAssertEqual(osaka.addingTo(tokyo.addingTo(history)).map { $0.image }, [osaka.image, tokyo.image, moved.image])
    }

    func testScreenViewportKeepsMapOriginAndLimitsLargeImages() throws {
        let frame = SurfaceFrame(centerLat: 35, centerLon: 139, radiusKm: 4)
        let observer = MapCenter(35, 139)
        let center = MapCenter(35.005, 139.003)
        func view(_ width: Double, _ height: Double) -> SurfaceRaster.Viewport? {
            SurfaceRaster.screenViewport(frame, observer: observer, center: center, heading: 37,
                width: width, height: height, originY: 2023, pixelsPerKm: 900)
        }
        XCTAssertNil(view(0, 0))
        let v = try XCTUnwrap(view(1080, 2243))
        XCTAssertEqual(v.width, 1254)
        XCTAssertEqual(v.height, 2417)
        XCTAssertEqual(v.pixelsPerKm, 900)
        let offset = PanGeometry.observerOffset(observer, viewport: center, heading: 37)
        XCTAssertEqual(v.originX, 627 + offset.x * 900, accuracy: 1e-6)
        XCTAssertEqual(v.originY, 2110 - offset.y * 900, accuracy: 1e-6)
        let large = try XCTUnwrap(view(3840, 2160))
        XCTAssertLessThan(large.width * large.height, 4_010_000)
        XCTAssertLessThan(large.pixelsPerKm, 900)
    }

    func testBordersCoverExactlyTheOuterPixelAndUseTheFacingEdge() {
        let key = SurfaceTile(z: 12, x: 100, y: 200)
        var covered = Set<Int>()
        XCTAssertEqual(SurfaceRaster.tileBorders.count, 8)
        for edge in SurfaceRaster.tileBorders {
            let neighbor = edge.neighbor(key)
            XCTAssertEqual(key.z, neighbor.z)
            for y in 0..<edge.height {
                for x in 0..<edge.width {
                    let u = edge.x + x - 1
                    let v = edge.y + y - 1
                    XCTAssertTrue(!(0...255).contains(u) || !(0...255).contains(v))
                    XCTAssertTrue(covered.insert((v + 1) * 258 + u + 1).inserted)
                    XCTAssertEqual(u, (neighbor.x - key.x) * 256 + edge.sourceX(true) + x)
                    XCTAssertEqual(v, (neighbor.y - key.y) * 256 + edge.sourceY(true) + y)
                    XCTAssertEqual(min(255, max(0, u)), edge.sourceX(false) + x)
                    XCTAssertEqual(min(255, max(0, v)), edge.sourceY(false) + y)
                }
            }
        }
        XCTAssertEqual(258 * 258 - 256 * 256, covered.count)
    }

    func testTileDrawingStepChangesWithScreenScale() {
        let frame = SurfaceFrame(centerLat: 35.69, centerLon: 139.85, radiusKm: 50)
        for z in 10...13 {
            let tile = SurfaceTiles.tileAt(35.69, 139.85, z: z)
            let mesh = SurfaceRaster.TileMesh(frame, tile: tile)
            let width = mesh.vertices[mesh.divisions].x - mesh.vertices[0].x
            let step = mesh.drawingStep(pixelsPerKm: 300 / width)
            XCTAssertEqual(step, mesh.divisions)
            XCTAssertEqual(mesh.drawingStep(pixelsPerKm: 700 / width), z == 10 ? 4 : mesh.divisions)
            XCTAssertEqual(mesh.drawingStep(pixelsPerKm: 1), mesh.divisions)
            XCTAssertEqual(mesh.drawingStep(pixelsPerKm: 100000), 1)
        }
    }

    func testTileMeshesShareEdgesAndKeepTheMapOrigin() {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 2)
        for z in 7...18 {
            let half = 1 << (z - 1)
            let a = SurfaceRaster.TileMesh(frame, tile: SurfaceTile(z: z, x: half - 1, y: half))
            let b = SurfaceRaster.TileMesh(frame, tile: SurfaceTile(z: z, x: half, y: half))
            let n = a.divisions
            for y in 0...n {
                let i = y * (n + 1)
                XCTAssertEqual(a.vertices[i + n], b.vertices[i])
            }
            XCTAssertEqual(0, b.vertices[0].x, accuracy: 0.00001)
            XCTAssertEqual(0, b.vertices[0].y, accuracy: 0.00001)
            XCTAssertTrue(b.vertices[1].x > 0 && b.vertices[n + 1].y > 0)
        }
    }

    func testScreenLeavesMissingTilesTransparentOverPreview() async throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 40)
        let level = SurfaceLevel(z: 10, tilePixels: 256)
        let view = SurfaceRaster.Viewport(width: 80, height: 60, originX: 40, originY: 30, pixelsPerKm: 2, heading: 0)
        let tile = [UInt32](repeating: 0xFFFFFFFF, count: 256 * 256)
        let pixels = try await SurfaceRaster.renderImageDetail(frame, level: level, view: view) {
            $0.x < 512 ? tile : nil
        }
        XCTAssertEqual(80 * 60, pixels.count)
        XCTAssertEqual(0xFFFFFFFF, pixels[30 * 80 + 10])
        XCTAssertEqual(0, pixels[30 * 80 + 70])
    }

    func testSurfaceViewportUsesScreenScaleAndRotatesTheCrop() throws {
        let frame = SurfaceFrame(centerLat: 35, centerLon: 139, radiusKm: 64)
        let level = SurfaceLevel(z: 9, tilePixels: 32)
        func data(_ key: SurfaceTile) -> SurfaceRaster.TileLayers? {
            let forest = (0..<1024).map { UInt8(truncatingIfNeeded: $0 + key.x + key.y) }
            return SurfaceRaster.TileLayers(forest: forest, hillshade: nil, water: nil)
        }
        let full = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: 128, tile: data)
        for angle in [0.0, 90.0] {
            let view = SurfaceRaster.Viewport(width: 55, height: 79, originX: 32, originY: 64, pixelsPerKm: 1, heading: angle)
            let actual = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, view: view, tile: data)
            var expected = [UInt32]()
            for y in 0..<79 {
                for x in 0..<55 {
                    expected.append(angle == 0 ? full[y * 128 + x + 32] : full[(32 + x) * 128 + 127 - y])
                }
            }
            XCTAssertEqual(expected, actual)
        }
    }

    func testViewportMatchesCropAndRotation() async throws {
        let frame = SurfaceFrame(centerLat: 35, centerLon: 139, radiusKm: 64)
        let level = SurfaceLevel(z: 10, tilePixels: 32)
        let data: @Sendable (SurfaceTile) -> [UInt32]? = { key in
            (0..<1024).map { index in
                let gray = UInt32((index + key.x + key.y) & 255)
                return 0xFF000000 | gray * 0x010101
            }
        }
        let full = try SurfaceRaster.renderImage(frame, level: level, size: 128, tile: data)
        for angle in [0.0, 90.0] {
            let view = SurfaceRaster.Viewport(width: 55, height: 79, originX: 32, originY: 64, pixelsPerKm: 1, heading: angle)
            let keys = Set(SurfaceRaster.imageTiles(frame, level: level, view: view))
            let actual = try await SurfaceRaster.renderImageDetail(frame, level: level, view: view) {
                keys.contains($0) ? data($0) : nil
            }
            var expected = [UInt32]()
            for y in 0..<79 {
                for x in 0..<55 {
                    expected.append(angle == 0 ? full[y * 128 + x + 32] : full[(32 + x) * 128 + 127 - y])
                }
            }
            XCTAssertEqual(expected, actual)
        }
    }

    func testOnlineBandsMatchSequentialImage() async throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 1500)
        let level = SurfaceLevel(z: 4, tilePixels: 16)
        let data: @Sendable (SurfaceTile) -> [UInt32]? = { key in
            if key.x == 7 { return nil }
            return (0..<256).map { UInt32($0) &* 0x1234567 ^ UInt32(key.y) }
        }
        let expected = try SurfaceRaster.renderImage(frame, level: level, size: 67, tile: data)
        let actual = try await SurfaceRaster.renderImageDetail(frame, level: level, size: 67, tile: data)
        XCTAssertEqual(expected, actual)
    }

    func testTileBoundariesDoNotChangePixels() throws {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 1500)
        func draw(_ level: SurfaceLevel) throws -> [UInt32] {
            let side = level.tilePixels
            return try SurfaceRaster.renderImage(frame, level: level, size: 64) { tile in
                (0..<(side * side)).map { i -> UInt32 in
                    let x = tile.x * side + i % side
                    let y = tile.y * side + i / side
                    return 0x80330000 | (UInt32(x) << 8) | UInt32(y)
                }
            }
        }
        XCTAssertEqual(try draw(SurfaceLevel(z: 0, tilePixels: 256)), try draw(SurfaceLevel(z: 4, tilePixels: 16)))
    }

    func testBothRenderersStopBetweenRows() {
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 20)
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        var rows = 0
        func check() throws {
            rows += 1
            if rows == 2 { throw CancellationError() }
        }
        XCTAssertThrowsError(try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil,
                                                      size: 32, checkCancellation: check) { _ in nil }) {
            XCTAssertTrue($0 is CancellationError)
        }
        XCTAssertEqual(rows, 2)
        rows = 0
        XCTAssertThrowsError(try SurfaceRaster.renderImage(frame, level: level, size: 32, checkCancellation: check) { _ in nil }) {
            XCTAssertTrue($0 is CancellationError)
        }
        XCTAssertEqual(rows, 2)
    }

    func testDestinationIsTheInverseOfDistanceAndBearing() {
        for (distance, bearing) in [(0.5, 0.0), (20.0, 90.0), (80.0, 217.0), (250.0, 315.0)] {
            let p = GeoMath.destination(fujiLat, fujiLon, distanceKm: distance, bearingDeg: bearing)
            XCTAssertEqual(GeoMath.distanceKm(fujiLat, fujiLon, p.lat, p.lon), distance, accuracy: 1e-6)
            XCTAssertEqual(GeoMath.bearingDeg(fujiLat, fujiLon, p.lat, p.lon), bearing, accuracy: 1e-6)
        }
        let same = GeoMath.destination(fujiLat, fujiLon, distanceKm: 0, bearingDeg: 123)
        XCTAssertEqual(same.lat, fujiLat, accuracy: 1e-9)
        XCTAssertEqual(same.lon, fujiLon, accuracy: 1e-9)
        // 経度は -180〜180° に収める。
        XCTAssertLessThan(GeoMath.destination(0, 179.9, distanceKm: 100, bearingDeg: 90).lon, -179)
    }

    func testRadiusCoversTheScreenWithRoomToMove() {
        for range in [2.0, 5.0, 15.0, 37.0, 80.0] {
            let radius = SurfaceRaster.radiusKm(range)
            // 画面に要る半径の 1.5 倍以上で、その √2 倍より狭い。
            XCTAssertGreaterThanOrEqual(radius, range * SurfaceRaster.reach * 1.5)
            XCTAssertTrue(radius < range * SurfaceRaster.reach * 1.5 * 1.4143 || radius == 2)
        }
        // 少しの拡縮では変わらない。
        XCTAssertEqual(SurfaceRaster.radiusKm(15), SurfaceRaster.radiusKm(15.5))
    }

    func testRendersAgainOnlyWhenTheScreenLeavesTheImageOrItIsTooCoarse() {
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: SurfaceRaster.radiusKm(15))
        func needs(_ lat: Double, _ lon: Double, _ range: Double) -> Bool {
            SurfaceRaster.needsRender(frame, centerLat: lat, centerLon: lon, rangeKm: range)
        }
        XCTAssertTrue(SurfaceRaster.needsRender(nil, centerLat: fujiLat, centerLon: fujiLon, rangeKm: 15))
        XCTAssertFalse(needs(fujiLat, fujiLon, 15))
        // 少し歩いても、少し拡縮しても作り直さない。
        let near = GeoMath.destination(fujiLat, fujiLon, distanceKm: 3, bearingDeg: 45)
        XCTAssertFalse(needs(near.lat, near.lon, 15))
        XCTAssertFalse(needs(fujiLat, fujiLon, 18))
        XCTAssertFalse(needs(fujiLat, fujiLon, 8))
        // 画面が画像からはみ出すほど動かしたり、遠くまで表示したりしたら作り直す。
        let far = GeoMath.destination(fujiLat, fujiLon, distanceKm: 20, bearingDeg: 45)
        XCTAssertTrue(needs(far.lat, far.lon, 15))
        XCTAssertTrue(needs(fujiLat, fujiLon, 40))
        // 大きく拡大したら、粗すぎるので作り直す。
        XCTAssertTrue(needs(fujiLat, fujiLon, 3))
    }

    func testOnlineScreenTilesFollowRotatedViewportAndRespectZoomLimit() throws {
        let map = OnlineSurface.gsiPale
        let frame = SurfaceRaster.onlineFrame(map, lat: 36.3, lon: 137.65, rangeKm: 640, chartPixels: 1800)
        let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 1200,
                                          pixelsPerKm: 1800.0 / 640, heading: 45)
        let tiles = SurfaceRaster.screenTiles(frame, view: view)
        XCTAssertEqual(SurfaceRaster.chooseLevel(map.levels, frame: frame, view: view)?.z, 8)
        let level = try XCTUnwrap(map.levels.first { $0.z == 7 })
        let bounds = SurfaceRaster.imageTiles(frame, level: level, view: view)
        XCTAssertEqual(tiles.first, SurfaceTiles.tileAt(36.3, 137.65, z: 7))
        XCTAssertEqual(tiles.count, Set(tiles).count)
        XCTAssertTrue(tiles.count < bounds.count && Set(tiles).isSubset(of: Set(bounds)))
        XCTAssertLessThanOrEqual(tiles.count, 256)
        let close = SurfaceRaster.onlineFrame(map, lat: 36.3, lon: 137.65, rangeKm: 0.09, chartPixels: 1800)
        let zoomed = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 1200,
                                            pixelsPerKm: 20000, heading: 45)
        XCTAssertEqual(SurfaceRaster.screenTiles(close, view: zoomed).first?.z, 18)
    }

    func testOnlineBaseUsesOnlyRotatedScreenAndMargin() throws {
        let center = MapCenter(36.3, 137.65)
        for range in [10.0, 350.0, 640.0] {
            let frame = SurfaceRaster.onlineFrame(.gsiPale, lat: 36.3, lon: 137.65, rangeKm: range, chartPixels: 2000)
            let level = try XCTUnwrap(frame.onlineLevel)
            let square = SurfaceRaster.imageTiles(frame, level: level)
            for angle in [0.0, 45.0, 90.0] {
                let view = try XCTUnwrap(SurfaceRaster.screenViewport(frame, observer: center, center: center,
                    heading: angle, width: 1600, height: 2560, originY: 2240, pixelsPerKm: 2000 / range))
                var request = frame
                request.onlineView = view
                let tiles = SurfaceRaster.detailTiles(request, level: level)
                XCTAssertEqual(tiles, SurfaceRaster.screenTiles(frame, view: view.visible))
                XCTAssertLessThan(view.visible.width, view.width)
                XCTAssertEqual(view.pixelsPerKm, view.visible.pixelsPerKm)
                XCTAssertFalse(tiles.isEmpty)
                XCTAssertLessThan(tiles.count, square.count)
                XCTAssertTrue(SurfaceRaster.coversViewport(request, view: view))
                let rotated = SurfaceRaster.Viewport(width: view.width, height: view.height, originX: view.originX,
                    originY: view.originY, pixelsPerKm: view.pixelsPerKm, heading: angle + 45)
                XCTAssertFalse(SurfaceRaster.coversViewport(request, view: rotated))
            }
        }
    }

    func testLocalSurfaceReadsVisibleTilesBeforeMargin() throws {
        let center = MapCenter(36.3, 137.65)
        let frame = SurfaceRaster.detailFrame(36.3, 137.65, 350)
        let padded = try XCTUnwrap(SurfaceRaster.screenViewport(frame, observer: center, center: center,
            heading: 45, width: 1600, height: 2560, originY: 2240, pixelsPerKm: 2000.0 / 350))
        let level = try XCTUnwrap(SurfaceRaster.chooseLevel(z9Levels, frame: frame, view: padded))
        func read(_ view: SurfaceRaster.Viewport) throws -> Set<SurfaceTile> {
            var keys = Set<SurfaceTile>()
            _ = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, view: view) { key in
                keys.insert(key)
                return nil
            }
            return keys
        }
        let visible = try read(padded.visible)
        let all = try read(padded)
        XCTAssertLessThan(all.count, SurfaceRaster.imageTiles(frame, level: level, view: padded).count)
        XCTAssertLessThan(visible.count, all.count)
        XCTAssertFalse(visible.isEmpty)
        XCTAssertTrue(visible.isSubset(of: all))
        XCTAssertLessThan(visible.count, SurfaceRaster.imageTiles(frame, level: level).count)
        XCTAssertEqual(Double(padded.margin), padded.originY - padded.visible.originY, accuracy: 1e-6)
    }

    func testOnlineMapKeepsDisplayZoomWhenViewportIsDownscaled() throws {
        let frame = SurfaceRaster.onlineFrame(.gsiPale, lat: 36.3, lon: 137.65, rangeKm: 640, chartPixels: 3600)
        let level = try XCTUnwrap(frame.onlineLevel)
        XCTAssertEqual(level.z, 8)
        let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: 600, originY: 1200,
                                          pixelsPerKm: 1800.0 / 640, heading: 45)
        XCTAssertTrue(SurfaceRaster.coversViewport(frame, view: view))
        let shifted = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: -4000, originY: 1200,
                                             pixelsPerKm: 1800.0 / 640, heading: 45)
        XCTAssertFalse(SurfaceRaster.coversViewport(frame, view: shifted))
        XCTAssertEqual(Set(SurfaceRaster.detailTiles(frame, level: level).map { $0.z }), [level.z])
        XCTAssertEqual(Set(SurfaceRaster.screenTiles(frame, view: view).map { $0.z }), [level.z])
    }

    func testViewportChoosesLevelByScreenScaleWithinAvailableLevels() {
        let levels = (5...12).map { SurfaceLevel(z: $0, tilePixels: $0 <= 9 ? 512 : 384) }
        for i in 0...4 {
            let range = 640.0 / Double(1 << i)
            let frame = SurfaceFrame(centerLat: 36.3, centerLon: 137.65, radiusKm: SurfaceRaster.radiusKm(range))
            let view = SurfaceRaster.Viewport(width: 1080, height: 2404, originX: 540, originY: 2100,
                                              pixelsPerKm: 1800.0 / range, heading: 0)
            XCTAssertEqual(SurfaceRaster.chooseLevel(levels, frame: frame)?.z, max(5, 4 + i))
            XCTAssertEqual(SurfaceRaster.chooseLevel(levels, frame: frame, view: view)?.z, 7 + i)
            XCTAssertEqual(SurfaceRaster.chooseLevel(z9Levels, frame: frame, view: view)?.z, min(9, 7 + i))
            XCTAssertNil(SurfaceRaster.chooseLevel([], frame: frame, view: view))
        }
    }

    func testTwoPixelThresholdIncludesExactMatch() {
        let meters = SurfaceTiles.metersPerPixel(SurfaceLevel(z: 7, tilePixels: 512), lat: 36)
        func level(_ factor: Double) -> Int? {
            let frame = SurfaceFrame(centerLat: 36, centerLon: 138, radiusKm: meters * factor)
            return SurfaceRaster.chooseLevel(z9Levels, frame: frame, size: 4000)?.z
        }
        XCTAssertEqual(level(1), 7)
        XCTAssertEqual(level(0.999), 8)
    }

    func testLevelUsesTwoOutputPixels() {
        func z(_ range: Double) -> Int? {
            SurfaceRaster.chooseLevel(z9Levels, frame: SurfaceFrame(centerLat: 36, centerLon: 138, radiusKm: SurfaceRaster.radiusKm(range)))?.z
        }
        // 表示範囲 15km の画像は 1 画素が約 50m。ズーム 9(約 124m)でも粗いので、最も細かい段を使う。
        XCTAssertEqual(z(15), 9)
        XCTAssertEqual(z(2), 9)
        // 表示範囲 80 km では 2 画素分が約 560 m。ズーム 7（約 495 m）で足りる。
        XCTAssertEqual(z(80), 7)
        XCTAssertNil(SurfaceRaster.chooseLevel([], frame: SurfaceFrame(centerLat: 36, centerLon: 138, radiusKm: 20)))
    }

    func testTilesCoverTheCornersOfTheImage() {
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 100)
        let tiles = Set(SurfaceRaster.tiles(frame, z: 9))
        for bearing in [45.0, 135.0, 225.0, 315.0] {
            let p = GeoMath.destination(fujiLat, fujiLon, distanceKm: 100 * 1.4142, bearingDeg: bearing)
            XCTAssertTrue(tiles.contains(SurfaceTiles.tileAt(p.lat, p.lon, z: 9)))
        }
    }

    /// 緯度経度が、`frame` の一辺 `size` の画像のどの画素に当たるか(列, 行)。
    private func pixelOf(_ frame: SurfaceFrame, _ size: Int, _ lat: Double, _ lon: Double) -> (i: Int, j: Int) {
        let d = GeoMath.distanceKm(frame.centerLat, frame.centerLon, lat, lon)
        let b = GeoMath.bearingDeg(frame.centerLat, frame.centerLon, lat, lon) * .pi / 180
        let i = Int((d * sin(b) + frame.radiusKm) / (frame.radiusKm * 2) * Double(size))
        let j = Int((frame.radiusKm - d * cos(b)) / (frame.radiusKm * 2) * Double(size))
        return (i, j)
    }

    /// 森林の濃さがそのまま灰色の明るさになる配色(地面は黒、森林は白)。水域は青。
    private let gray = SurfacePalette(ground: 0x000000, forest: 0xFFFFFF, water: 0x0000FF)

    /// 森林の濃さだけを持つタイル。
    private func forestTile(_ pixels: Int, _ value: (Int) -> Int) -> SurfaceRaster.TileLayers {
        let forest: [UInt8] = (0..<(pixels * pixels)).map { UInt8(value($0)) }
        return SurfaceRaster.TileLayers(forest: forest, hillshade: nil, water: nil)
    }

    /// タイルごとに違う濃さ(20〜219)。
    private func valueOf(_ tile: SurfaceTile) -> Int {
        let mixed = tile.x * 7 + tile.y * 13
        return 20 + mixed % 200
    }

    private func grayOf(_ value: Int) -> UInt32 {
        // 古い Xcode では 1 つの式にすると型を決めきれないので、成分ごとに分ける。
        let v = UInt32(value)
        let opaque: UInt32 = 0xFF00_0000
        return opaque | (v << 16) | (v << 8) | v
    }

    func testRenderPutsEachTileWhereItsPlaceIs() throws {
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 80)
        let size = 128
        var requested: [SurfaceTile] = []
        let image = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: false) { tile in
            requested.append(tile)
            return self.forestTile(16) { _ in self.valueOf(tile) }
        }
        // 1 枚のタイルにつき 1 回だけ読む。
        XCTAssertEqual(Set(requested).count, requested.count)
        XCTAssertTrue(Set(requested).isSubset(of: Set(SurfaceRaster.tiles(frame, z: 9))))
        // タイルの中央は、そのタイルの濃さになる。
        var checked = 0
        for tile in SurfaceRaster.tiles(frame, z: 9) {
            let box = tile.bounds
            let p = pixelOf(frame, size, (box.north + box.south) / 2, (box.west + box.east) / 2)
            guard (0..<size).contains(p.i), (0..<size).contains(p.j) else { continue }
            XCTAssertEqual(image[p.j * size + p.i], grayOf(valueOf(tile)), "tile \(tile)")
            checked += 1
        }
        XCTAssertGreaterThanOrEqual(checked, 4)
        // 中心は画像の中央、北は上、東は右。
        let middle = pixelOf(frame, size, fujiLat, fujiLon)
        XCTAssertEqual(middle.i, size / 2)
        XCTAssertEqual(middle.j, size / 2)
        let north = GeoMath.destination(fujiLat, fujiLon, distanceKm: 40, bearingDeg: 0)
        XCTAssertLessThan(pixelOf(frame, size, north.lat, north.lon).j, size / 2)
        let east = GeoMath.destination(fujiLat, fujiLon, distanceKm: 40, bearingDeg: 90)
        XCTAssertGreaterThan(pixelOf(frame, size, east.lat, east.lon).i, size / 2)
    }

    func testRenderInterpolatesBetweenPixels() throws {
        // 右へ行くほど濃くなるタイル(列 × 10)。画像を元の画素より細かく作ると、間の値で埋まる。
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 8)
        let size = 96
        let tile = SurfaceTiles.tileAt(fujiLat, fujiLon, z: 9)
        let gradient = forestTile(16) { $0 % 16 * 10 }
        let image = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: false) { _ in gradient }
        var values = Set<Int>()
        for i in 0..<size {
            let east = (Double(i) + 0.5) / Double(size) * 16 - 8
            let p = GeoMath.destination(fujiLat, fujiLon, distanceKm: abs(east), bearingDeg: east >= 0 ? 90 : 270)
            guard SurfaceTiles.tileAt(p.lat, p.lon, z: 9) == tile else { continue }
            let column = (SurfaceTiles.worldU(p.lon) * 512 - Double(tile.x)) * 16 - 0.5
            guard column >= 0.5, column <= 14.5 else { continue }
            let value = image[size / 2 * size + i]
            XCTAssertEqual(Double(value & 0xFF), column * 10, accuracy: 2, "列 \(i)")
            XCTAssertEqual(value >> 24, 0xFF)
            values.insert(Int(value & 0xFF))
        }
        // 元の 16 段より細かい値が出ている。
        XCTAssertGreaterThan(values.count, 20)
    }

    func testRenderLeavesMissingTilesTransparent() throws {
        let level = SurfaceLevel(z: 9, tilePixels: 8)
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 40)
        let center = SurfaceTiles.tileAt(fujiLat, fujiLon, z: 9)
        let palette = SurfacePalette(ground: 0x445566, forest: 0x112233, water: 0x0000FF)
        let image = try SurfaceRaster.render(frame, level: level, palette: palette, shade: nil, size: 32) { tile in
            tile == center ? self.forestTile(8) { _ in 255 } : nil
        }
        XCTAssertEqual(image[16 * 32 + 16], 0xFF112233)
        XCTAssertTrue(image.contains(0))
        // データの無いタイルとの境目は透明度だけが変わり、色は混ざらない。
        XCTAssertTrue(image.allSatisfy { $0 == 0 || $0 & 0xFFFFFF == 0x112233 })
        // 大きさの合わないタイルは受け取らない。
        XCTAssertThrowsError(try SurfaceRaster.render(frame, level: level, palette: palette, shade: nil, size: 32) { _ in
            SurfaceRaster.TileLayers(forest: [UInt8](repeating: 0, count: 10), hillshade: nil, water: nil)
        })
    }

    func testSharpeningNarrowsTheEdgeOfAMagnifiedMask() throws {
        // 左半分が森林、右半分が森林なしのタイル。元の 1 画素が画像の十画素ほどに拡大される。
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 40)
        let size = 192
        let edge = forestTile(16) { $0 % 16 < 8 ? 255 : 0 }
        let soft = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: false) { _ in edge }
        let sharp = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: true) { _ in edge }
        func middle(_ image: [UInt32]) -> Int {
            (0..<size).filter { (30...225).contains(Int(image[size / 2 * size + $0] & 0xFF)) }.count
        }
        XCTAssertGreaterThanOrEqual(middle(soft), 8)
        XCTAssertLessThan(middle(sharp) * 3, middle(soft))
        // 森林と森林なしの面積はほぼ変わらない。
        func forestShare(_ image: [UInt32]) -> Int { image.filter { ($0 & 0xFF) >= 128 }.count }
        XCTAssertEqual(Double(forestShare(soft)), Double(forestShare(sharp)), accuracy: Double(size * size) * 0.02)
        // 拡大しないとき(画像のほうが粗いとき)は補間のまま。
        let coarse = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 4000)
        XCTAssertEqual(SurfaceRaster.magnification(coarse, level: level, size: size), 1.0)
        XCTAssertGreaterThan(SurfaceRaster.magnification(frame, level: level, size: size), 4.0)
    }

    func testViewportSharpensWaterOnlyWhenScreenEnlargesIt() throws {
        // 中間画像では縮小される細い川を、画面では約 4 倍に拡大する。
        let frame = SurfaceFrame(centerLat: 35, centerLon: 139, radiusKm: 640)
        let level = SurfaceLevel(z: 11, tilePixels: 32)
        XCTAssertEqual(SurfaceRaster.magnification(frame, level: level), 1)
        let water: [UInt8] = (0..<1024).map { $0 % 8 == 4 ? 100 : 0 }
        let river = SurfaceRaster.TileLayers(forest: [UInt8](repeating: 0, count: 1024), hillshade: nil, water: water)
        func maxBlue(_ scale: Double) throws -> UInt32 {
            let view = SurfaceRaster.Viewport(width: 128, height: 64, originX: 64, originY: 32, pixelsPerKm: scale, heading: 0)
            let image = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, view: view) { _ in river }
            return image.map { $0 & 0xFF }.max() ?? 0
        }
        XCTAssertLessThanOrEqual(try maxBlue(1), 110)
        XCTAssertGreaterThanOrEqual(try maxBlue(8), 200)
    }

    func testSharpeningKeepsAThinWater() throws {
        // 1 画素だけの細い水域(濃さ 100)。補間のままだと薄い線になるが、鋭くすると消えずにはっきり残る。
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 40)
        let size = 192
        let forest = [UInt8](repeating: 0, count: 256)
        let water: [UInt8] = (0..<256).map { $0 % 16 == 8 ? 100 : 0 }
        let river = SurfaceRaster.TileLayers(forest: forest, hillshade: nil, water: water)
        func maxBlue(_ sharpen: Bool) throws -> UInt32 {
            let image = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: sharpen) { _ in river }
            return image.map { $0 & 0xFF }.max() ?? 0
        }
        XCTAssertLessThanOrEqual(try maxBlue(false), 110)
        XCTAssertGreaterThanOrEqual(try maxBlue(true), 200)
    }

    func testNoWaterStaysClearAtAnyMagnification() throws {
        // 水域が無い(濃さ 0)場所と、ごく薄い場所(濃さ 8)は、拡大の倍率が小さくても青くならない。
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        let size = 192
        for radius in [30.0, 80.0, 150.0, 250.0, 400.0] {
            let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: radius)
            for faint in [0, 8] {
                let water = [UInt8](repeating: UInt8(faint), count: 256)
                let tile = SurfaceRaster.TileLayers(forest: [UInt8](repeating: 0, count: 256), hillshade: nil, water: water)
                let image = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: true) { _ in tile }
                XCTAssertTrue(image.allSatisfy { $0 & 0xFF <= 8 }, "半径 \(radius) km、濃さ \(faint) で青い画素がある")
            }
        }
    }

    func testSharpeningKeepsAFaintRiverVisible() throws {
        // データの中で薄く入っている川(濃さ 50、約 0.2)も、補間のままより濃く、途切れずに見える。
        let level = SurfaceLevel(z: 9, tilePixels: 16)
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 40)
        let size = 192
        let forest = [UInt8](repeating: 0, count: 256)
        let water: [UInt8] = (0..<256).map { $0 % 16 == 8 ? 50 : 0 }
        let river = SurfaceRaster.TileLayers(forest: forest, hillshade: nil, water: water)
        func maxBlue(_ sharpen: Bool) throws -> UInt32 {
            let image = try SurfaceRaster.render(frame, level: level, palette: gray, shade: nil, size: size, sharpen: sharpen) { _ in river }
            return image.map { $0 & 0xFF }.max() ?? 0
        }
        XCTAssertLessThanOrEqual(try maxBlue(false), 60)
        XCTAssertGreaterThanOrEqual(try maxBlue(true), 120)
    }
}
