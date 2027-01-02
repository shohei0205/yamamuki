// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaSequenceTests: XCTestCase {
    func testRidgeMaskKeepsTheStrongerLineAcrossBoundaries() {
        let row = 256 * 64 << 6
        var columns = Array(repeating: [row | 45], count: 512)
        columns[128] = [row | 30, row | 45]
        columns[255] = [row | 45, row | 30]
        columns[257] = [row | 30, row | 15]
        let mask = PanoramaRidgeMask(joined: columns)
        func tile(_ x: Int, _ y: Int) -> [UInt32] {
            mask.tile(left: x, top: y, sx: 1, sy: 1, thickness: 1.5)
        }
        let above = tile(0, 0)
        let left = tile(0, 256)
        let right = tile(256, 256)
        guard above.count == 65536, left.count == 65536, right.count == 65536 else {
            return XCTFail("区画をまたぐ線が欠けている")
        }
        // 線は 255.75 行目から 257.25 行目まで。上下の端は 1/4 ずつ塗る。
        for x in [127, 128, 129, 255] {
            XCTAssertEqual(above[255 * 256 + x], 0x40000000)
            XCTAssertEqual(left[x], 0xFF000000)
            XCTAssertEqual(left[256 + x], 0x40000000)
        }
        XCTAssertEqual(right[0], left[255])
        XCTAssertEqual(right[1], 0xAA000000)
    }

    func testTerrainKeepsRidgesSeparateAcrossColumns() {
        let view = PanoramaView(degPerPx: 1, topDeg: 7, bottomDeg: -7, spanDeg: 5)
        let slices = [10, 0, 1].map { count -> PanoramaSequence.Slice in
            let data: [UInt32] = (0..<15).map { $0 >= 2 && $0 < count + 2 ? 1 : .max }
            return .init(strip: PanoramaSequence.Strip(view, data), first: 1)
        }
        let frame = PanoramaSequence.Colors(slices: slices, height: 14, shade: 0.55)
        let lines = PanoramaSequence.Lines(view)
        var pixels = [UInt32](repeating: 0, count: 70)
        pixels.withUnsafeMutableBufferPointer { lines.terrain(frame, $0, from: 0, until: 3, offset: 1, firstX: 1) }
        XCTAssertEqual(lines.rows(1), (1...10).map { $0 * 64 })
        XCTAssertEqual(lines.rows(2), [])
        XCTAssertEqual(lines.rows(3), [64])
        XCTAssertEqual(pixels, (0..<70).map { (1...3).contains($0 % 5) ? UInt32.max : 0 })
    }

    func testTerrainChangesColorAtTheFractionalRidgePosition() {
        // 奥から青・赤・緑。連続する境目でも直上の元の色だけを混ぜる。
        let view = PanoramaView(degPerPx: 1, topDeg: 3, bottomDeg: -3, spanDeg: 1)
        var data: [UInt32] = [0, 0xff0000ff, 0xffff0000, 0xff00ff00, .max, .max]
        data.withUnsafeMutableBufferPointer {
            TerrainPanorama.ridgeLine($0, 0, 1, 6, 2, 2.25, false, 0.55, true)
            TerrainPanorama.ridgeLine($0, 0, 1, 6, 3, 3.50, false, 0.55, true)
        }
        let strip = PanoramaSequence.Strip(view, data)
        let frame = PanoramaSequence.Colors(slices: [.init(strip: strip, first: 0)], height: 6, shade: 0.55)
        var pixels = [UInt32](repeating: 0, count: 6)
        let lines = PanoramaSequence.Lines(view)
        pixels.withUnsafeMutableBufferPointer { lines.terrain(frame, $0, from: 0, until: 1) }
        XCTAssertEqual(lines.rows(0), [144, 224])
        XCTAssertEqual(pixels[2], 0xffbf0040)
        XCTAssertEqual(pixels[3], 0xff808000)
    }

    func testRidgeDistanceControlsOpacityAcrossUpdates() {
        let distances = [0.0, 1, 10, 20, 30, 50, 100, 140, 200]
        XCTAssertEqual(distances.map(TerrainPanorama.ridgeOpacity), [45, 45, 40, 35, 30, 22, 12, 8, 8])
        XCTAssertEqual(TerrainPanorama.fadedShade(0.7, 12), 0.92, accuracy: 1e-9)
        let view = PanoramaView(degPerPx: 1, topDeg: 3, bottomDeg: -3, spanDeg: 1)
        let strip = PanoramaSequence.Strip(view, [0, 0, 1, .max, .max, .max], [2: 12])
        let frame = PanoramaSequence.Colors(slices: [.init(strip: strip, first: 0)], height: 6, shade: 0.55)
        let lines = PanoramaSequence.Lines(view)
        var pixels = [UInt32](repeating: 0, count: 6)
        pixels.withUnsafeMutableBufferPointer { lines.terrain(frame, $0, from: 0, until: 1) }
        let moved = PanoramaSequence.Lines(view)
        moved.copy(lines, 0, 1, 0, 0, 1, 5)
        XCTAssertEqual(moved.joinedRidges()[0], [4096 + 12])
    }

    func testJoinsOnlyShortGapsBetweenAlignedRidges() {
        func joined(_ heights: [Int]) -> [Int] {
            let view = PanoramaView(degPerPx: 1, topDeg: 5, bottomDeg: -5, spanDeg: Double(heights.count))
            let slices = heights.map { y -> PanoramaSequence.Slice in
                var data = [UInt32](repeating: .max, count: 10)
                if y > 0 { data[y] = 1 }
                return .init(strip: .init(view, data), first: 0)
            }
            let lines = PanoramaSequence.Lines(view)
            let frame = PanoramaSequence.Colors(slices: slices, height: 10, shade: 0.5)
            var pixels = [UInt32](repeating: 0, count: heights.count * 10)
            pixels.withUnsafeMutableBufferPointer { lines.terrain(frame, $0, from: 0, until: heights.count) }
            let result = lines.joinedRows()
            XCTAssertTrue(lines.rows(2).isEmpty)
            return result.map { $0.first ?? 0 }
        }
        XCTAssertEqual(joined([1, 2, 0, 4, 5]), [64, 128, 192, 256, 320])
        XCTAssertEqual(joined([3, 3, 0, 0, 0, 3, 3])[3], 192)
        XCTAssertEqual(joined([3, 3, 0, 0, 0, 0, 3, 3])[3], 0)
        XCTAssertEqual(joined([1, 2, 0, 4, 3])[2], 0)
        XCTAssertEqual(joined([1, 1, 0, 5, 5])[2], 0)
    }

    func testFractionalRidgesKeepSkyAlphaAndMoveWithTerrain() {
        let view = PanoramaView(degPerPx: 1, topDeg: 5, bottomDeg: -4, spanDeg: 1)
        var encoded = [UInt32](repeating: .max, count: 9)
        encoded[0] = 0
        encoded.withUnsafeMutableBufferPointer {
            TerrainPanorama.ridgeLine($0, 0, 1, 9, 1, 1.75, true, 0.5, true)
            TerrainPanorama.ridgeLine($0, 0, 1, 9, 4, 4.25, false, 0.5, true)
        }
        let slice = PanoramaSequence.Slice(strip: .init(view, encoded), first: 0)
        let frame = PanoramaSequence.Colors(slices: [slice], height: 9, shade: 0.5)
        let lines = PanoramaSequence.Lines(view)
        var pixels = [UInt32](repeating: 0, count: 9)
        pixels.withUnsafeMutableBufferPointer { lines.terrain(frame, $0, from: 0, until: 1) }
        XCTAssertEqual(lines.rows(0), [112, 272])
        XCTAssertEqual(pixels[1], 0x40ffffff)
        XCTAssertEqual(pixels[4], .max)
        let shifted = PanoramaSequence.Lines(view)
        shifted.copy(lines, 0, 2, 0, 1, 1, 7)
        XCTAssertEqual(shifted.rows(0), [208])
        pixels.withUnsafeMutableBufferPointer { frame.draw($0, from: 0, until: 1) }
        XCTAssertEqual(pixels[1], 0x40808080)
        XCTAssertEqual(pixels[4...6].map { $0 & 255 }, [159, 128, 223])
    }

    private let ring = PanoramaRing(halfKm: 4, samples: 81)

    func testSplitColumnsMatchWholeImageWithOverlapsAndCroppedColumns() {
        let color: UInt32 = 0xff8090a0
        let marker = 0 &- color
        func slice(_ values: [UInt32]) -> PanoramaSequence.Slice {
            .init(strip: .init(PanoramaView(degPerPx: 0.1), values), first: 1)
        }
        let ridge = slice([0, marker, marker, marker, color, marker, marker])
        let plain = slice([0, 0, 0, color, color, color, color])
        let frame = PanoramaSequence.Colors(slices: [ridge, plain, ridge], height: 6, shade: 0.55)
        var expected = [UInt32](repeating: 0, count: 18)
        var actual = expected
        expected.withUnsafeMutableBufferPointer { frame.draw($0, from: 0, until: 3) }
        actual.withUnsafeMutableBufferPointer { out in
            for x in 0..<3 {
                frame.draw(out, from: x, until: x + 1)
            }
        }
        XCTAssertEqual(actual, expected)
    }

    func testHazeMatchesExponentialAtEdgesAndBetweenSamples() {
        for km in [0.0, 0.005, 1.234, 45.0, 139.999, 140.0, 199.999, 200.0] {
            XCTAssertEqual(1 - exp(-km / TerrainPanorama.hazeKm), TerrainPanorama.haze(km), accuracy: 7e-9)
        }
    }

    func testLongSlopesKeepMapPositionsAcrossLayers() {
        let h = [Float](repeating: 100, count: 81 * 81)
        let flat = PanoramaGrid(rings: [PanoramaRing(halfKm: 1, samples: 81), ring], heights: [h, h])
        let v = PanoramaView(degPerPx: 0.05, topDeg: 1, bottomDeg: -25, leftDeg: 44, spanDeg: 2)
        var layers: [PanoramaTexture.Layer] = []
        for (k, half) in [0.1, 1.0, 4.0].enumerated() {
            let base: UInt32 = 0xff000000 | (UInt32(k) << 16)
            let pixels = (0..<256).map { base | (UInt32($0) << 8) }
            layers.append(.init(halfKm: half, size: 16, pixels: pixels))
        }
        let map = PanoramaTexture(layers: layers, shadeStrength: 0.6)
        func draw(_ sequence: PanoramaSequence) -> [UInt32] {
            var pixels = [UInt32](repeating: 0, count: v.width * v.height)
            let colors = sequence.colors(v)
            pixels.withUnsafeMutableBufferPointer { colors.draw($0, from: 0, until: v.width) }
            return pixels
        }
        XCTAssertEqual(draw(PanoramaSequence(grid: flat, eyeM: 125, texture: map)),
                       draw(.prepared(grid: flat, eyeM: 125, cover: nil, texture: map)))
    }

    func testMapOnlyNeedsLandAtTransparentPixels() {
        let v = PanoramaView(degPerPx: 0.125, topDeg: 4, bottomDeg: -8, leftDeg: 353, spanDeg: 14)
        let heights = (0..<(81 * 81)).map { 95 + Float($0 % 5) }
        let grid = PanoramaGrid(rings: [ring], heights: [heights])
        let forest = heights.indices.map { UInt8(truncatingIfNeeded: $0) }
        let water: [UInt8] = heights.indices.map { $0 % 7 == 1 ? 120 : 0 }
        let cover = PanoramaCover(rings: [ring], forest: [forest], water: [water])
        let shades = PanoramaMaterials(grid, cover, prepareLand: false)
        for color: UInt32 in [0, 0x80405060, 0xff405060] {
            let layer = PanoramaTexture.Layer(halfKm: 4, size: 2, pixels: Array(repeating: color, count: 4))
            let map = PanoramaTexture(layers: [layer], shadeStrength: 0.6)
            XCTAssertEqual(shades.color(0, 0, -1, color, map) != 0, color >> 24 == 255)
            if color >> 24 == 255 { continue }
            let expected = TerrainPanorama.render(grid, eyeM: 105, view: v, palette: .view, cover: cover, texture: map)
            var actual = [UInt32](repeating: 0, count: expected.count)
            let colors = PanoramaSequence.prepared(grid: grid, eyeM: 105, cover: cover, texture: map).colors(v)
            actual.withUnsafeMutableBufferPointer { colors.draw($0, from: 0, until: v.width) }
            XCTAssertEqual(expected, actual)
        }
    }

    func testPreparedColorsKeepWaterEdgesAndFallBackAtMissingHeights() {
        var h = [Float](repeating: 100, count: 81 * 81)
        let flat = PanoramaGrid(rings: [ring], heights: [h])
        var water = [UInt8](repeating: 0, count: h.count)
        for x in 0..<81 { water[38 * 81 + x] = 255 }
        let cover = PanoramaCover(rings: [ring], forest: [[UInt8](repeating: 80, count: h.count)], water: [water])
        let v = PanoramaView(degPerPx: 0.1, topDeg: 1, bottomDeg: -5, leftDeg: 357, spanDeg: 6)
        func draw(_ sequence: PanoramaSequence) -> [UInt32] {
            var pixels = [UInt32](repeating: 0, count: v.width * v.height)
            let colors = sequence.colors(v)
            pixels.withUnsafeMutableBufferPointer { colors.draw($0, from: 0, until: v.width) }
            return pixels
        }
        XCTAssertEqual(draw(.prepared(grid: flat, eyeM: 105, cover: cover, texture: nil)),
                       draw(PanoramaSequence(grid: flat, eyeM: 105, cover: cover)))
        let colors = PanoramaMaterials(flat, cover)
        XCTAssertEqual(colors.color(0, 0.2, -1, 0, nil) >> 24, 255)
        XCTAssertEqual(colors.color(3.95, 0, -1, 0, nil), 0)
        h[40 * 81 + 40] = .nan
        let missing = PanoramaGrid(rings: [ring], heights: [h])
        XCTAssertEqual(PanoramaMaterials(missing, nil).color(0, 0, -1, 0, nil), 0)
    }

    func testSameDirectionSurvivesZoomAndNorthCrossing() {
        let grid = PanoramaGrid(rings: [ring], heights: [[Float](repeating: 100, count: 81 * 81)])
        let sequence = PanoramaSequence(grid: grid, eyeM: 105)
        let full = sequence.prepare(PanoramaView(degPerPx: 0.1, topDeg: 10, bottomDeg: -4, leftDeg: 359.9, spanDeg: 1.2))
        let part = sequence.prepare(PanoramaView(degPerPx: 0.3, topDeg: 12, bottomDeg: -6, leftDeg: -0.1, spanDeg: 1.2))
        for x in 0..<4 { XCTAssertTrue(full.columns[1 + 3 * x] === part.columns[x]) }
    }

    func testZoomedColorsKeepSkyAndMatchAcrossBatchesAtNorth() {
        let grid = PanoramaGrid(rings: [ring], heights: [[Float](repeating: 100, count: 81 * 81)])
        let v = PanoramaView(degPerPx: 0.015, topDeg: 10, bottomDeg: -5, leftDeg: 359.535, spanDeg: 1.17)
        let expected = TerrainPanorama.render(grid, eyeM: 105, view: v, palette: .view)
        var full = [UInt32](repeating: 0, count: expected.count)
        let seq = PanoramaSequence(grid: grid, eyeM: 105)
        let colors = seq.colors(v, workers: 3)
        full.withUnsafeMutableBufferPointer { colors.draw($0, from: 0, until: v.width) }
        var parts = [UInt32](repeating: 0, count: expected.count)
        for x in stride(from: 0, to: v.width, by: 13) {
            let count = min(13, v.width - x)
            let band = PanoramaView(degPerPx: v.degPerPx, topDeg: v.topDeg, bottomDeg: v.bottomDeg,
                                    leftDeg: Heading.normalize(v.leftDeg + Double(x) * v.degPerPx), spanDeg: Double(count) * v.degPerPx)
            let part = PanoramaSequence(grid: grid, eyeM: 105).colors(band)
            parts.withUnsafeMutableBufferPointer { part.draw($0, from: 0, until: count, firstX: x) }
        }
        XCTAssertEqual(parts, full)
        for i in full.indices {
            XCTAssertEqual(expected[i] >> 24, full[i] >> 24)
            if i % v.width % 2 == 1 { XCTAssertEqual(expected[i], full[i]) }
        }
    }

    func testUseBothColorsOnlyOnSimilarTerrain() {
        let v = PanoramaView(degPerPx: 0.015)
        func slice(_ value: UInt32) -> PanoramaSequence.Slice {
            .init(strip: .init(v, [0, value]), first: 1)
        }
        func mix(_ right: UInt32) -> UInt32 {
            PanoramaSequence.Neighbors(left: slice(0xff203040), right: slice(right), first: 0).color(0)
        }
        XCTAssertEqual(mix(0xff243444), 0xff223242)
        XCTAssertEqual(mix(0), 0)
        XCTAssertEqual(mix(1), 0)
        XCTAssertEqual(mix(0xff20304d), 0)
    }

    func testRayHeightsMatchIndividualSamplesAtEdgesAndMissingPoints() {
        let rings = [PanoramaRing(halfKm: 1, samples: 5), PanoramaRing(halfKm: 4, samples: 9)]
        var fine = (0..<25).map { Float($0) }
        fine[12] = .nan
        let grid = PanoramaGrid(rings: rings, heights: [fine, (0..<81).map { Float(100 + $0) }])
        let distances = [0, 0.123, 0.5, 1, 1.01, 2.33, 4, 5]
        for (x, y) in [(0.0, 1.0), (0.6, -0.8), (-0.8, 0.6)] {
            let expected = distances.dropLast().map { grid.heightAt($0 * x, $0 * y) }
            XCTAssertEqual(grid.rayHeights(x, y, distances), expected)
        }
    }

    func testWideViewKeepsColumnOrderAcrossUnevenBatches() {
        let heights = (0..<(81 * 81)).map { Float(100 + $0 % 37) }
        let grid = PanoramaGrid(rings: [ring], heights: [heights])
        let view = PanoramaView(degPerPx: 0.02, topDeg: 1, bottomDeg: -1, leftDeg: 355.02, spanDeg: 10.1)
        let expected = PanoramaSequence(grid: grid, eyeM: 135).colors(view).pack()
        let actual = PanoramaSequence(grid: grid, eyeM: 135).colors(view, workers: 4).pack()
        XCTAssertEqual(actual, expected)
    }

    func testStripsMatchAfterPanningCroppingAndChangingScale() {
        let grid = PanoramaGrid(rings: [ring], heights: [[Float](repeating: 100, count: 81 * 81)])
        let seq = PanoramaSequence(grid: grid, eyeM: 105)
        for (step, top, bottom) in [(0.125, 12.0, -12.0), (0.125, 14, -10), (0.125, 12, -12),
                                    (0.125, 1.125, -3), (0.125, 1.0625, -12), (0.375, 12, -12), (0.125, 0.125, 0)] {
            let v = PanoramaView(degPerPx: step, topDeg: top, bottomDeg: bottom, leftDeg: 353, spanDeg: 14)
            let expected = TerrainPanorama.render(grid, eyeM: 105, view: v, palette: .view)
            let colors = seq.colors(v, workers: 3)
            var actual = [UInt32](repeating: 0, count: expected.count)
            actual.withUnsafeMutableBufferPointer { colors.draw($0, from: 0, until: v.width) }
            XCTAssertEqual(expected, actual)
            let packed = colors.pack()
            for i in packed.indices {
                let slice = colors.slices[i % v.width]
                XCTAssertEqual(slice.strip.values[slice.first + i / v.width], UInt32(bitPattern: Int32(packed[i])))
            }
        }
    }

    func testHiddenValleyAndTransparentMapMatchDirectRendering() {
        let heights: [Float] = (0..<(81 * 81)).map { i in
            switch i / 81 {
            case 24: return 290
            case 36: return 125
            case 33: return .nan
            default: return 95 + Float(i % 5)
            }
        }
        let grid = PanoramaGrid(rings: [ring], heights: [heights])
        let sequence = PanoramaSequence(grid: grid, eyeM: 105)
        let forest = (0..<(81 * 81)).map { UInt8(truncatingIfNeeded: $0) }
        let water: [UInt8] = (0..<(81 * 81)).map { $0 % 7 == 1 ? 120 : 0 }
        let cover = PanoramaCover(rings: [ring], forest: [forest], water: [water])
        let pixels: [UInt32] = (0..<1024).map { $0 % 3 == 0 ? 0 : 0xff000000 | UInt32($0 * 713) }
        let map = PanoramaTexture(layers: [.init(halfKm: 4, size: 32, pixels: pixels)], shadeStrength: 0.6)
        let view = PanoramaView(degPerPx: 0.125, topDeg: 12, bottomDeg: -12, leftDeg: 353, spanDeg: 14)
        let frame = sequence.prepare(view, workers: 3)
        for (top, bottom) in [(12.0, -12.0), (5, -12), (12, 8)] {
            let v = PanoramaView(degPerPx: 0.125, topDeg: top, bottomDeg: bottom, leftDeg: 353, spanDeg: 14)
            for texture in [nil, map] {
                let expected = TerrainPanorama.render(grid, eyeM: 105, view: v, palette: .view, cover: cover, texture: texture)
                var actual = [UInt32](repeating: 0, count: expected.count)
                actual.withUnsafeMutableBufferPointer {
                    TerrainPanorama.render(grid, eyeM: 105, view: v, palette: .view, into: $0,
                                           cover: cover, texture: texture, sequence: frame)
                }
                XCTAssertEqual(expected, actual)
                let colors = PanoramaSequence(grid: grid, eyeM: 105, cover: cover, texture: texture).colors(v, workers: 3)
                actual.withUnsafeMutableBufferPointer { colors.draw($0, from: 0, until: v.width) }
                XCTAssertEqual(expected, actual)
                XCTAssertEqual(colors.pack().count, actual.count)
                let prefetch = PanoramaSequence(grid: grid, eyeM: 105, cover: cover, texture: texture)
                XCTAssertEqual(prefetch.prefetch(v), expected)
            }
        }
    }
}
