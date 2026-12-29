// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaSequenceTests: XCTestCase {
    private let ring = PanoramaRing(halfKm: 4, samples: 81)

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
