// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の PanoramaGpuTest と同じ確認と、Metal で描いた眺望と CPU で描いた眺望の比較。
final class PanoramaGpuTests: XCTestCase {
    private let rings = [PanoramaRing(halfKm: 1, samples: 3), PanoramaRing(halfKm: 4, samples: 5)]

    func testPacksGridCoverAndPalette() {
        var fine = (0..<9).map { Float($0) }
        fine[4] = .nan
        let grid = PanoramaGrid(rings: rings, heights: [fine, (0..<25).map { 100 + Float($0) }])
        let cover = PanoramaCover(rings: rings, forest: [[UInt8](repeating: 10, count: 9), [UInt8](repeating: 0xF0, count: 25)],
                                  water: [[UInt8](repeating: 1, count: 9), [UInt8](repeating: 2, count: 25)])
        let view = PanoramaView(degPerPx: 1, topDeg: 10, bottomDeg: -10)
        let input = PanoramaGpuInput(grid: grid, eyeM: 1234.5, view: view, palette: .view, cover: cover)
        let detail = PanoramaView(degPerPx: 0.25, topDeg: 9, bottomDeg: -5, leftDeg: 355, spanDeg: 30)
        let updated = input.changingView(detail)
        let fresh = PanoramaGpuInput(grid: grid, eyeM: 1234.5, view: detail, palette: .view, cover: cover)
        XCTAssertEqual(updated.ints, fresh.ints)
        XCTAssertEqual(updated.floats, fresh.floats)
        XCTAssertEqual(updated.heights, fresh.heights)
        XCTAssertEqual(updated.cover, fresh.cover)
        XCTAssertEqual(input.width, 360)
        XCTAssertEqual(input.height, 20)
        let ih = PanoramaGpuInput.intHeader
        let fh = PanoramaGpuInput.floatHeader
        XCTAssertEqual(Array(input.ints[0..<4]), [360, 20, 2, 1])
        XCTAssertEqual(Array(input.ints[ih..<(ih + 4)]), [3, 0, 5, 9])
        XCTAssertEqual(Array(input.floats[0..<4]), [10, 1, 1234.5, 4])
        XCTAssertEqual(Array(input.floats[fh..<(fh + 4)]), [1, 1, 4, 2])
        let stops = Int(input.ints[4] + input.ints[5] + input.ints[6])
        XCTAssertEqual(input.ints.count, ih + 4 + stops)
        XCTAssertEqual(input.floats.count, fh + 4 + stops)
        XCTAssertEqual(input.heights.count, 34)
        XCTAssertEqual(input.heights[4], PanoramaGpuInput.missingM)
        XCTAssertEqual(input.heights[3], 3)
        XCTAssertEqual(input.heights[33], 124)
        XCTAssertEqual(input.cover[0], 10 | 1 << 8)
        XCTAssertEqual(input.cover[33], 0xF0 | 2 << 8)
    }

    func testWithoutCover() {
        let grid = PanoramaGrid(rings: rings, heights: [[Float](repeating: 0, count: 9), [Float](repeating: 0, count: 25)])
        let input = PanoramaGpuInput(grid: grid, eyeM: 0, view: PanoramaView(), palette: .view)
        XCTAssertEqual(input.ints[3], 0)
        XCTAssertEqual(input.cover, [0])
    }

    #if canImport(Metal)
    /// 山と谷・低地・データの外のある地形を、CPU と Metal で描き比べる。GPU は単精度で計算するので、稜線の境目など
    /// ごく一部の画素だけ違ってよい。
    func testMetalDrawsLikeCpu() throws {
        guard let renderer = PanoramaGpuRenderer.make() else { throw XCTSkip("Metal を使えない環境") }
        let rings = [PanoramaRing(halfKm: 4, samples: 161), PanoramaRing(halfKm: 40, samples: 401)]
        func ground(_ e: Double, _ n: Double) -> Float {
            if e < -30 { return .nan }  // データの外
            if n < -25 { return -5 }  // 低地
            let hills: Double = 900 * sin(e / 3) * cos(n / 5)
            let slope: Double = 1 - hypot(e - 8, n - 20) / 6
            let mountain: Double = max(0, 2500 * slope)
            return Float(300 + hills + mountain)
        }
        let heights: [[Float]] = rings.map { ring -> [Float] in
            let count: Int = ring.samples * ring.samples
            return (0..<count).map { i -> Float in
                let east: Double = Double(i % ring.samples) * ring.stepKm - ring.halfKm
                let north: Double = ring.halfKm - Double(i / ring.samples) * ring.stepKm
                return ground(east, north)
            }
        }
        let grid = PanoramaGrid(rings: rings, heights: heights)
        func forestAt(_ i: Int) -> UInt8 {
            let value: Int = i / 7 + (i % 13) * 19
            return UInt8(value % 256)
        }
        func waterAt(_ i: Int) -> UInt8 { i % 11 < 3 ? 200 : 0 }
        let forest: [[UInt8]] = heights.map { h in h.indices.map(forestAt) }
        let water: [[UInt8]] = heights.map { h in h.indices.map(waterAt) }
        let cover = PanoramaCover(rings: rings, forest: forest, water: water)
        /// 2 つの色の、いちばん大きく違う成分の差。
        func difference(_ a: UInt32, _ b: UInt32) -> Int {
            var largest = 0
            for shift: UInt32 in [0, 8, 16, 24] {
                let x = Int((a >> shift) & 0xFF)
                let y = Int((b >> shift) & 0xFF)
                largest = max(largest, abs(x - y))
            }
            return largest
        }
        let eye = TerrainPanorama.eyeAltitude(Double(grid.heightAt(0, 0)))
        // 地面に貼る地図。細かい市松模様に、取れなかったタイル(透明)のある狭い画像と、広い画像。
        let texture = PanoramaTexture(layers: [(2.0, 256), (40.0, 512)].map { halfKm, size in
            PanoramaTexture.Layer(halfKm: halfKm, size: size, pixels: (0..<(size * size)).map { i -> UInt32 in
                let x = i % size
                let y = i / size
                if halfKm < 10 && x < size / 4 { return 0 }
                return (x / 16 + y / 16) % 2 == 0 ? 0xFFE0D0A0 : 0xFF406080
            })
        }, shadeStrength: 0.5, ridgeShade: 0.8)
        for (withCover, withTexture) in [(false, false), (true, false), (false, true), (true, true)] {
            let t = withTexture ? texture : nil
            let view = PanoramaView(degPerPx: 0.2, topDeg: 25, bottomDeg: -30)
            let c = withCover ? cover : nil
            let cpu = TerrainPanorama.render(grid, eyeM: eye, view: view, palette: .view, cover: c, texture: t)
            var gpu = [UInt32](repeating: 0, count: cpu.count)
            let drawn = gpu.withUnsafeMutableBufferPointer {
                renderer.render(PanoramaGpuInput(grid: grid, eyeM: eye, view: view, palette: .view, cover: c, texture: t), into: $0)
            }
            XCTAssertTrue(drawn)
            var different = 0
            for i in cpu.indices where difference(cpu[i], gpu[i]) > 8 { different += 1 }
            XCTAssertLessThan(Double(different) / Double(cpu.count), withTexture ? 0.01 : 0.002, "地表 \(withCover)・地図 \(withTexture): 色が大きく違う画素が多すぎる")
            XCTAssertGreaterThan(Set(gpu).count, 100, "地面と空が描けている")
        }
    }
    #endif
}
