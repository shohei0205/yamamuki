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
    /// 山と谷・海・データの外のある地形を、CPU と Metal で描き比べる。GPU は単精度で計算するので、稜線の境目など
    /// ごく一部の画素だけ違ってよい。
    func testMetalDrawsLikeCpu() throws {
        guard let renderer = PanoramaGpuRenderer.make() else { throw XCTSkip("Metal を使えない環境") }
        let rings = [PanoramaRing(halfKm: 4, samples: 161), PanoramaRing(halfKm: 40, samples: 401)]
        func ground(_ e: Double, _ n: Double) -> Float {
            if e < -30 { return .nan }  // データの外
            if n < -25 { return -5 }  // 海
            return Float(300 + 900 * sin(e / 3) * cos(n / 5) + max(0, 2500 * (1 - hypot(e - 8, n - 20) / 6)))
        }
        let heights = rings.map { ring in
            (0..<(ring.samples * ring.samples)).map { i in
                ground(Double(i % ring.samples) * ring.stepKm - ring.halfKm, ring.halfKm - Double(i / ring.samples) * ring.stepKm)
            }
        }
        let grid = PanoramaGrid(rings: rings, heights: heights)
        let cover = PanoramaCover(
            rings: rings,
            forest: rings.map { r in (0..<(r.samples * r.samples)).map { UInt8(($0 / 7 + $0 % 13 * 19) % 256) } },
            water: rings.map { r in (0..<(r.samples * r.samples)).map { $0 % 11 < 3 ? 200 : 0 } }
        )
        let eye = TerrainPanorama.eyeAltitude(Double(grid.heightAt(0, 0)))
        for withCover in [false, true] {
            let view = PanoramaView(degPerPx: 0.2, topDeg: 25, bottomDeg: -30)
            let c = withCover ? cover : nil
            let cpu = TerrainPanorama.render(grid, eyeM: eye, view: view, palette: .view, cover: c)
            var gpu = [UInt32](repeating: 0, count: cpu.count)
            let drawn = gpu.withUnsafeMutableBufferPointer {
                renderer.render(PanoramaGpuInput(grid: grid, eyeM: eye, view: view, palette: .view, cover: c), into: $0)
            }
            XCTAssertTrue(drawn)
            var different = 0
            for i in cpu.indices {
                let diff = [0, 8, 16, 24].map { abs(Int(cpu[i] >> UInt32($0) & 0xFF) - Int(gpu[i] >> UInt32($0) & 0xFF)) }.max()!
                if diff > 8 { different += 1 }
            }
            XCTAssertLessThan(Double(different) / Double(cpu.count), 0.002, "地表 \(withCover): 色が大きく違う画素が多すぎる")
            XCTAssertGreaterThan(Set(gpu).count, 100, "地面と空が描けている")
        }
    }
    #endif
}
