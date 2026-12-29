// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// Android の PanoramaDetailTest と同じ確認。
final class PanoramaDetailTests: XCTestCase {
    private let base = PanoramaView()

    func testPrefetchStaysOutsideViewAndFollowsMovement() throws {
        let v = PanoramaView(degPerPx: 0.125, topDeg: 4, bottomDeg: -4, leftDeg: 356, spanDeg: 8)
        let sides = PanoramaDetail.prefetch(base, old: nil, current: v)
        XCTAssertEqual(sides.map { $0.leftDeg }, [4, 354.5])
        XCTAssertEqual(sides.map { $0.width }, [12, 12])
        XCTAssertTrue(PanoramaDetail.prefetch(base, old: nil, current: base).isEmpty)
        let up = PanoramaView(degPerPx: 0.125, topDeg: 5, bottomDeg: -3, leftDeg: 356, spanDeg: 8)
        let next = try XCTUnwrap(PanoramaDetail.ahead(base, old: v, current: up))
        XCTAssertEqual(PanoramaDetail.prefetch(base, old: v, current: up), [next])
        let wide = PanoramaView(degPerPx: 0.005, topDeg: 4, bottomDeg: -4, leftDeg: 356, spanDeg: 100)
        let pixels = PanoramaDetail.prefetch(base, old: nil, current: wide).reduce(0) { $0 + $1.width * $1.height }
        XCTAssertLessThanOrEqual(pixels, PanoramaDetail.tilePixels / 4)
    }

    func testTilesAndLookAheadRespectPixelAlignment() throws {
        func view(_ left: Double, _ top: Double = 4, _ step: Double = 0.125) -> PanoramaView {
            PanoramaView(degPerPx: step, topDeg: top, bottomDeg: top - 8, leftDeg: left, spanDeg: 8)
        }
        let a = view(356)
        let target = PanoramaView(degPerPx: 0.125, topDeg: 3, bottomDeg: 0, leftDeg: 0, spanDeg: 2)
        let offset = try XCTUnwrap(PanoramaDetail.tileOffset(a, target: target))
        XCTAssertEqual(offset.0, 32)
        XCTAssertEqual(offset.1, 8)
        XCTAssertNil(PanoramaDetail.tileOffset(a, target: view(356.01)))
        XCTAssertNil(PanoramaDetail.tileOffset(a, target: view(356, 4, 0.25)))
        let side = try XCTUnwrap(PanoramaDetail.ahead(base, old: a, current: view(358)))
        XCTAssertEqual(side.leftDeg, 6)
        XCTAssertEqual(side.width, 16)
        let up = view(356, 5)
        let strip = try XCTUnwrap(PanoramaDetail.ahead(base, old: a, current: up))
        XCTAssertEqual(strip.topDeg, 6)
        XCTAssertEqual(strip.height, 8)
        XCTAssertNil(PanoramaDetail.ahead(up, old: a, current: up))
        XCTAssertNil(PanoramaDetail.ahead(base, old: a, current: view(358, 5)))
    }

    /// iPhone SE(750×1334 画素)で、方位の幅 `fov` 度を入れたときの画面。
    private func screen(_ fov: Double, heading: Double = 100, width: Double = 750) -> PanoramaScreen {
        PanoramaScreen(widthPx: width, headingDeg: heading, pxPerDeg: PanoramaScreen.pxPerDeg(widthPx: width, fovDeg: fov), horizonY: 700)
    }

    func testStripAcrossNorth() throws {
        let old = PanoramaView(degPerPx: 0.5, leftDeg: 358, spanDeg: 20)
        let next = PanoramaView(degPerPx: 0.5, leftDeg: 2, spanDeg: 20)
        let right = try XCTUnwrap(PanoramaDetail.update(old: old, next: next))
        XCTAssertEqual(right.strips[0].view.width, 8)
        XCTAssertEqual(right.strips[0].view.leftDeg, 18)
        XCTAssertEqual([right.strips[0].x, right.oldX, right.newX], [32, 8, 0])
        let left = try XCTUnwrap(PanoramaDetail.update(old: next, next: old))
        XCTAssertEqual(left.strips[0].view.leftDeg, 358)
        XCTAssertEqual([left.strips[0].x, left.oldX, left.newX], [0, 0, 8])
        XCTAssertNil(PanoramaDetail.update(old: old, next: old))
        XCTAssertNil(PanoramaDetail.update(old: old, next: PanoramaView(degPerPx: 0.5, leftDeg: 2.1, spanDeg: 20)))
        XCTAssertNil(PanoramaDetail.update(old: old, next: PanoramaView(degPerPx: 0.5, leftDeg: 18, spanDeg: 20)))
        XCTAssertNil(PanoramaDetail.update(old: old, next: PanoramaView(degPerPx: 0.5, topDeg: 21.1, leftDeg: 2, spanDeg: 20)))
        XCTAssertNil(PanoramaDetail.update(old: old, next: PanoramaView(degPerPx: 0.25, leftDeg: 2, spanDeg: 20)))
    }

    func testGpuOnlyRedrawsWholeImageWhenBothAxesNeedStrips() {
        let old = PanoramaView(degPerPx: 0.125, topDeg: 5, bottomDeg: -5, leftDeg: 30, spanDeg: 20)
        let up = PanoramaView(degPerPx: 0.125, topDeg: 6, bottomDeg: -4, leftDeg: 30, spanDeg: 20)
        let diagonal = PanoramaView(degPerPx: 0.125, topDeg: 6, bottomDeg: -4, leftDeg: 31, spanDeg: 20)
        XCTAssertNil(PanoramaDetail.update(old: old, next: diagonal, gpu: true))
        XCTAssertNil(PanoramaDetail.update(old: diagonal, next: old, gpu: true))
        XCTAssertEqual(PanoramaDetail.update(old: old, next: diagonal, gpu: false)?.strips.count, 2)
        XCTAssertNotNil(PanoramaDetail.update(old: old, next: up, gpu: true))
        XCTAssertNotNil(PanoramaDetail.update(old: up, next: diagonal, gpu: true))
    }

    func testVerticalStripHandlesClippedEdges() throws {
        func view(_ top: Double, _ bottom: Double, left: Double = 30) -> PanoramaView {
            PanoramaView(degPerPx: 0.125, topDeg: top, bottomDeg: bottom, leftDeg: left, spanDeg: 20)
        }
        let old = view(5, -5)
        let up = view(6, -3)
        let top = try XCTUnwrap(PanoramaDetail.update(old: old, next: up))
        XCTAssertEqual([top.strips[0].y, top.strips[0].view.height, top.oldY, top.newY, top.copyHeight], [0, 8, 0, 8, 64])
        let bottom = try XCTUnwrap(PanoramaDetail.update(old: up, next: old))
        XCTAssertEqual([bottom.strips[0].y, bottom.strips[0].view.height, bottom.oldY, bottom.newY, bottom.copyHeight], [64, 16, 8, 0, 64])
        XCTAssertEqual(PanoramaDetail.padded(bottom.strips[0].view, base: old).firstRow, 2)
        XCTAssertEqual(PanoramaDetail.padded(bottom.strips[0].view, base: old).view.height, 18)
        XCTAssertNil(PanoramaDetail.update(old: old, next: view(6.01, -3)))
        XCTAssertNil(PanoramaDetail.update(old: old, next: view(6, 5)))
        let expanded = try XCTUnwrap(PanoramaDetail.update(old: old, next: view(6, -6)))
        XCTAssertEqual(expanded.strips.count, 2)
        let diagonal = try XCTUnwrap(PanoramaDetail.update(old: old, next: view(6, -3, left: 31)))
        XCTAssertEqual([diagonal.oldX, diagonal.oldY, diagonal.newX, diagonal.newY], [8, 0, 0, 8])
        XCTAssertEqual([diagonal.copyWidth, diagonal.copyHeight], [152, 64])
        XCTAssertEqual(diagonal.strips.map { [$0.x, $0.y, $0.view.width, $0.view.height] },
                       [[152, 0, 8, 72], [0, 0, 152, 8]])
    }

    func testVerticalPanKeepsColumnsWhenHeadingDrifts() throws {
        let first = PanoramaScreen(widthPx: 1600, headingDeg: 90, pxPerDeg: 1600.0 / 15, horizonY: 1152)
        let moved = PanoramaScreen(widthPx: 1600, headingDeg: 93, pxPerDeg: 1600.0 / 15, horizonY: 1472)
        let old = try XCTUnwrap(PanoramaDetail.view(base: base, screen: first, heightPx: 2560))
        let next = try XCTUnwrap(PanoramaDetail.view(base: base, screen: moved, heightPx: 2560, current: old))
        let strip = try XCTUnwrap(PanoramaDetail.update(old: old, next: next))
        XCTAssertEqual(old.leftDeg, next.leftDeg)
        XCTAssertEqual(strip.strips[0].view.height, 200)
        XCTAssertEqual(strip.strips[0].view.width, old.width)
    }

    func testLoadingUsesRequestedRidgeWidth() throws {
        let zoom = screen(15)
        let target = try XCTUnwrap(PanoramaDetail.view(base: base, screen: zoom, heightPx: 1334))
        let loading = PanoramaDetail.ridgeWidth(base: base, requested: target, screen: zoom)
        XCTAssertEqual(loading, 2, accuracy: 1e-9)
        XCTAssertEqual(loading, PanoramaDetail.ridgeWidth(base: target, requested: nil, screen: zoom))
        XCTAssertEqual(PanoramaDetail.ridgeWidth(base: base, requested: nil, screen: screen(60)), 1.5, accuracy: 1e-9)
        XCTAssertEqual(PanoramaDetail.ridgeWidth(base: base, requested: nil, screen: screen(60, width: 300)), 1)
    }

    func testDrawsOnlyWhenMagnified() {
        XCTAssertNil(PanoramaDetail.view(base: base, screen: screen(60), heightPx: 1334), "360° の画像で足りる")
        XCTAssertNil(PanoramaDetail.view(base: base, screen: screen(31), heightPx: 1334))
        XCTAssertEqual(PanoramaDetail.view(base: base, screen: screen(29), heightPx: 1334)?.degPerPx, 0.03)
        XCTAssertEqual(PanoramaDetail.view(base: base, screen: screen(15), heightPx: 1334)!.degPerPx, 0.02, accuracy: 1e-12)
        // 画素の多い端末でも、細かさは上限まで。
        XCTAssertEqual(PanoramaDetail.view(base: base, screen: screen(15, width: 1320), heightPx: 2868)!.degPerPx, 0.015, accuracy: 1e-12)
        XCTAssertNil(PanoramaDetail.view(base: base, screen: screen(15, width: 0), heightPx: 1334))
    }

    func testCoversTheScreenAndStaysInsideTheBase() {
        for heading in [0.0, 3, 100, 359.9] {
            let s = screen(15, heading: heading)
            let view = PanoramaDetail.view(base: base, screen: s, heightPx: 1334)!
            let center = Heading.delta(view.leftDeg + view.spanDeg / 2, heading)
            XCTAssertLessThanOrEqual(abs(center) + 7.5, view.spanDeg / 2, "左右が画面を覆う")
            // 上は地平線から 14°、下は 12.68°。
            XCTAssertGreaterThanOrEqual(view.topDeg, 14)
            XCTAssertEqual(view.topDeg, 14, accuracy: 0.0601)
            XCTAssertLessThanOrEqual(view.bottomDeg, -12.68)
            XCTAssertEqual(view.bottomDeg, -12.68, accuracy: 0.0601)
            XCTAssertLessThan(view.width * view.height, base.width * base.height, "360° の画像より画素が少ない")
        }
        // 画像の範囲の外は描かない。
        let narrow = PanoramaView(topDeg: 5, bottomDeg: -5)
        let view = PanoramaDetail.view(base: narrow, screen: screen(15), heightPx: 1334)!
        XCTAssertEqual(view.topDeg, 5, accuracy: 1e-9)
        XCTAssertEqual(view.bottomDeg, -5, accuracy: 1e-9)
    }

    func testKeepsTheCurrentRangeWhileItIsEnough() {
        let view = PanoramaDetail.view(base: base, screen: screen(15), heightPx: 1334)!
        XCTAssertEqual(PanoramaDetail.view(base: base, screen: screen(15, heading: 104), heightPx: 1334, current: view), view)
        XCTAssertEqual(PanoramaDetail.view(base: base, screen: screen(15.5), heightPx: 1300, current: view)?.degPerPx, view.degPerPx)
        XCTAssertNotEqual(PanoramaDetail.view(base: base, screen: screen(15, heading: 110), heightPx: 1334, current: view), view, "端に近づいた")
        XCTAssertNotEqual(PanoramaDetail.view(base: base, screen: screen(25), heightPx: 1334, current: view), view, "細かさが変わった")
        XCTAssertNil(PanoramaDetail.view(base: base, screen: screen(60), heightPx: 1334, current: view))
    }

    func testLimitsPixelsOnLargeScreens() {
        // 折りたたみ端末やタブレットでも、画素数の上限に収め、画面を覆う。
        let sizes: [(width: Double, height: Double)] = [(2076, 2152), (1848, 2960), (2960, 1848)]
        for size in sizes {
            for fov in stride(from: 15.0, through: 120, by: 2.5) {
                for bottomDeg in [-15.0, -60] {
                    let large = PanoramaScreen(widthPx: size.width, headingDeg: 100,
                                               pxPerDeg: PanoramaScreen.pxPerDeg(widthPx: size.width, fovDeg: fov), horizonY: size.height * 0.5)
                    let base = PanoramaView(topDeg: 45, bottomDeg: bottomDeg)
                    guard let view = PanoramaDetail.view(base: base, screen: large, heightPx: size.height) else { continue }
                    XCTAssertLessThanOrEqual(Double(view.width * view.height), PanoramaDetail.maxPixels * 1.01, "\(size) \(fov)°")
                    let center = Heading.delta(view.leftDeg + view.spanDeg / 2, 100)
                    XCTAssertLessThanOrEqual(abs(center) + fov / 2, view.spanDeg / 2, "\(size) \(fov)°")
                }
            }
        }
        let fold = screen(60, width: 2076)
        XCTAssertEqual(PanoramaDetail.view(base: base, screen: fold, heightPx: 2152)?.degPerPx, 0.03, "拡大しなくても粗く見える画面では描き直す")
    }

    private func hills() -> PanoramaGrid {
        let ring = PanoramaRing(halfKm: 10, samples: 201)
        // 古い Xcode でも型の推論が時間切れにならないよう、式を分けて型を書く。
        let heights: [Float] = (0..<(201 * 201)).map { (i: Int) -> Float in
            let east: Double = sin(Double(i % 201) / 9)
            let north: Double = cos(Double(i / 201) / 7)
            return Float(500 + 300 * east * north)
        }
        return PanoramaGrid(rings: [ring], heights: [heights])
    }

    func testPartOfTheViewMatchesTheWholeImage() {
        // 同じ細かさなら、一部の方位・仰角だけを描いても 360° の画像と同じ絵になる(北をまたぐ範囲も)。
        let grid = hills()
        let eye = TerrainPanorama.eyeAltitude(grid.heightAt(0, 0))
        let whole = PanoramaView(degPerPx: 0.5, topDeg: 20, bottomDeg: -30)
        let part = PanoramaView(degPerPx: 0.5, topDeg: 10, bottomDeg: -30, leftDeg: 350, spanDeg: 30)
        let a = TerrainPanorama.render(grid, eyeM: eye, view: whole, palette: .view)
        let b = TerrainPanorama.render(grid, eyeM: eye, view: part, palette: .view)
        XCTAssertEqual(part.width, 60)
        XCTAssertEqual(part.x(355), 10, accuracy: 1e-9)
        var different = 0
        for y in 0..<part.height {
            for x in 0..<part.width {
                let inPart: Int = y * part.width + x
                let inWhole: Int = (y + 20) * whole.width + (700 + x) % 720
                if b[inPart] != a[inWhole] { different += 1 }
            }
        }
        // 北をまたぐと角度の端数が変わるので、ごく一部の画素は違ってよい。
        XCTAssertLessThan(Double(different) / Double(b.count), 0.01)
    }

    func testSlopeIsNotPaintedInFlatBands() {
        // 1 歩(10 m)が 10 行ほどになる急な斜面でも、行ごとの標高の色で塗る。1 歩ごとの色なら 91 色までしか出ない。
        let ring = PanoramaRing(halfKm: 4, samples: 321)
        let heights: [Float] = (0..<(321 * 321)).map { (i: Int) -> Float in
            let steps: Int = max(0, 160 - i / 321)
            return Float(steps * 20)
        }
        let slope = PanoramaGrid(rings: [ring], heights: [heights])
        let gray = PanoramaPalette([(0, 0x000000), (1100, 0xFFFFFF)], sea: 0, haze: 0, skyHorizon: 0, shadeStrength: 0)
        let view = PanoramaView(degPerPx: 0.015, topDeg: 36, bottomDeg: 30, leftDeg: 0, spanDeg: 0.15)
        let image = TerrainPanorama.render(slope, eyeM: 100, view: view, palette: gray)
        XCTAssertGreaterThan(Set((0..<view.height).map { image[$0 * view.width] }).count, 130)
    }

    func testFadesFootLikeTheWholeImage() {
        let whole = PanoramaView(degPerPx: 0.5, topDeg: 20, bottomDeg: -20)
        let part = PanoramaView(degPerPx: 0.25, topDeg: 0, bottomDeg: -20, leftDeg: 10, spanDeg: 5)
        let foot: UInt32 = 0xFF000000
        var image = [UInt32](repeating: 0xFFFFFFFF, count: part.width * part.height)
        TerrainPanorama.fadeFoot(&image, view: part, base: whole, foot: foot)
        // 360° の画像は 80 行のうち下の 5 行(2.5°)でなじませるので、倍の細かさでは 10 行になる。
        XCTAssertEqual(image[69 * part.width], 0xFFFFFFFF)
        XCTAssertNotEqual(image[70 * part.width], 0xFFFFFFFF)
        XCTAssertEqual(image[79 * part.width], foot)
    }

    func testGpuInputHasTheLeftBearing() {
        let part = PanoramaView(degPerPx: 0.5, topDeg: 10, bottomDeg: -10, leftDeg: 350, spanDeg: 30)
        let input = PanoramaGpuInput(grid: hills(), eyeM: 0, view: part, palette: .view)
        XCTAssertEqual(input.width, 60)
        XCTAssertEqual(input.floats[7], 350)
    }

    #if canImport(Metal)
    func testMetalDrawsThePartLikeCpu() throws {
        guard let renderer = PanoramaGpuRenderer.make() else { throw XCTSkip("Metal を使えない環境") }
        let grid = hills()
        let eye = TerrainPanorama.eyeAltitude(grid.heightAt(0, 0))
        let part = PanoramaView(degPerPx: 0.02, topDeg: 10, bottomDeg: -15, leftDeg: 350, spanDeg: 30)
        let cpu = TerrainPanorama.render(grid, eyeM: eye, view: part, palette: .view)
        var gpu = [UInt32](repeating: 0, count: cpu.count)
        XCTAssertTrue(gpu.withUnsafeMutableBufferPointer {
            renderer.render(PanoramaGpuInput(grid: grid, eyeM: eye, view: part, palette: .view), into: $0)
        })
        var different = 0
        for i in cpu.indices {
            var largest = 0
            for shift: UInt32 in [0, 8, 16] {
                let x = Int((cpu[i] >> shift) & 0xFF)
                let y = Int((gpu[i] >> shift) & 0xFF)
                largest = max(largest, abs(x - y))
            }
            if largest > 8 { different += 1 }
        }
        XCTAssertLessThan(Double(different) / Double(cpu.count), 0.005)
    }
    #endif
}
