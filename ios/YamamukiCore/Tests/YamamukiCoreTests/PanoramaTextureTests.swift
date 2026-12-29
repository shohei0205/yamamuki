// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

/// 眺望の地面に貼る地図。Android の PanoramaTextureTest と同じ確認。
final class PanoramaTextureTests: XCTestCase {
    private let red: UInt32 = 0xFFFF0000
    private let blue: UInt32 = 0xFF0000FF

    private func layer(_ halfKm: Double, _ size: Int, _ color: (Int, Int) -> UInt32) -> PanoramaTexture.Layer {
        PanoramaTexture.Layer(halfKm: halfKm, size: size, pixels: (0..<(size * size)).map { color($0 % size, $0 / size) })
    }

    func testColorComesFromTheNarrowestLayerThatHasTheMap() {
        // 狭い画像の北東の 1/4 は、タイルが取れずに透明。
        let near = layer(1, 4) { x, y in x >= 2 && y < 2 ? 0 : red }
        let far = layer(4, 4) { x, _ in x == 3 ? 0 : blue }
        let texture = PanoramaTexture(layers: [near, far], shadeStrength: 0)
        XCTAssertEqual(texture.colorAt(-0.5, -0.5), red)
        XCTAssertEqual(texture.colorAt(0.75, 0.75), blue)
        XCTAssertEqual(texture.colorAt(-2, 2), blue)
        // 広い画像でも透明な所と、画像の外は色なし。
        XCTAssertEqual(texture.colorAt(3.5, 0), 0)
        XCTAssertEqual(texture.colorAt(5, 0), 0)
    }

    func testColorIsInterpolatedWithoutMixingTransparentPixels() {
        // 北が上、西が左。左半分が赤、右半分が青。
        let texture = PanoramaTexture(layers: [layer(1, 2) { x, _ in x == 0 ? red : blue }], shadeStrength: 0)
        XCTAssertEqual(texture.colorAt(-0.9, 0.9), red)
        XCTAssertEqual(texture.colorAt(0, 0), 0xFF800080)
        // 透明な画素との間では、色は変えずに透明度だけを下げる。
        let half = PanoramaTexture(layers: [layer(1, 2) { x, _ in x == 0 ? red : 0x000000FF }], shadeStrength: 0)
        XCTAssertEqual(half.colorAt(0, 0), 0x80FF0000)
    }

    func testLayersReachTheFarthestDistance() {
        XCTAssertEqual(PanoramaTexture.halfKms(reachKm: 30), [1, 4, 16, 30])
        XCTAssertEqual(PanoramaTexture.halfKms(reachKm: 144), [1, 4, 16, 64, 144])
        XCTAssertEqual(PanoramaTexture.halfKms(reachKm: 4), [1, 4])
    }

    func testTilesAreLimited() throws {
        // どの地図でも、日本の南北のどこでも、1 枚の画像で取るタイルは 49 枚まで、全部で 180 枚まで。
        for surface in OnlineSurface.allCases {
            for lat in [24.3, 35.36, 45.5] {
                let counts = try PanoramaTexture.halfKms(reachKm: 144).map { halfKm -> Int in
                    let frame = SurfaceFrame(centerLat: lat, centerLon: 138.7, radiusKm: halfKm)
                    let level = try XCTUnwrap(PanoramaTexture.level(surface.levels, frame: frame))
                    return SurfaceRaster.imageTiles(frame, level: level, size: PanoramaTexture.size).count
                }
                XCTAssertTrue(counts.allSatisfy { (1...49).contains($0) } && counts.reduce(0, +) <= 180, "\(surface) \(lat): \(counts)")
            }
        }
    }

    func testRenderDrapesTheMapOverTheGround() {
        let rings = [PanoramaRing(halfKm: 4, samples: 41)]
        let grid = PanoramaGrid(rings: rings, heights: [[Float](repeating: 100, count: 41 * 41)])
        let view = PanoramaView(degPerPx: 1, topDeg: 5, bottomDeg: -30)
        func draw(_ texture: PanoramaTexture?) -> [UInt32] {
            TerrainPanorama.render(grid, eyeM: 103.6, view: view, palette: .view, texture: texture)
        }
        let plain = draw(nil)
        // 透明な地図なら、地図が無いときと同じ絵になる。
        XCTAssertEqual(draw(PanoramaTexture(layers: [layer(4, 4) { _, _ in 0 }], shadeStrength: 0.5)), plain)
        let draped = draw(PanoramaTexture(layers: [layer(1, 200) { x, _ in x < 100 ? red : blue }], shadeStrength: 0.5))
        let bottom = (view.height - 1) * view.width
        // 東(方位 90°)の足もとは青、西(270°)は赤。空は変わらない。
        XCTAssertGreaterThan(draped[bottom + 90] & 0xFF, 200)
        XCTAssertGreaterThan(draped[bottom + 270] >> 16 & 0xFF, 200)
        XCTAssertEqual(draped[0], plain[0])
        XCTAssertNotEqual(draped[bottom + 90], plain[bottom + 90])
    }

    func testRidgeLineIsLighterOnTheMap() throws {
        // 平らな地面の上端(空との境)の 2 行に線を引く。
        let grid = PanoramaGrid(rings: [PanoramaRing(halfKm: 4, samples: 41)], heights: [[Float](repeating: 100, count: 41 * 41)])
        let view = PanoramaView(degPerPx: 1, topDeg: 5, bottomDeg: -30)
        func line(_ ridgeShade: Double) throws -> Double {
            let white = PanoramaTexture(layers: [layer(4, 4) { _, _ in 0xFFFFFFFF }], shadeStrength: 0, ridgeShade: ridgeShade)
            let out = TerrainPanorama.render(grid, eyeM: 103.6, view: view, palette: .view, texture: white)
            let top = try XCTUnwrap((0..<view.height).first {
                out[$0 * view.width] != TerrainPanorama.sky
            })
            return Double(out[top * view.width] & 0xFF)
        }
        let none = try line(1)
        // 約 4 km 先の稜線は通常の地表で 43%。写真でも同じ比率で薄くする。
        XCTAssertEqual(try line(0.8), none * (1 - 0.2 * 43 / 45), accuracy: 1)
        XCTAssertEqual(try line(0.55), none * 0.57, accuracy: 1)
        // 地図を貼ると薄く、写真ではさらに薄くする。
        let plain = PanoramaPalette.view.ridgeShade
        XCTAssertTrue(OnlineSurface.allCases.allSatisfy { PanoramaTexture.ridgeShade($0) > plain })
        XCTAssertGreaterThan(PanoramaTexture.ridgeShade(.gsiPhoto), PanoramaTexture.ridgeShade(.gsiPale))
    }

    func testFootIsFadedToOneColor() {
        let view = PanoramaView(degPerPx: 1, topDeg: 5, bottomDeg: -27)
        var pixels = (0..<(view.width * view.height)).map { $0 % 2 == 0 ? red : blue }
        let foot = TerrainPanorama.footColor(pixels, view: view)
        TerrainPanorama.fadeFoot(&pixels, view: view)
        // いちばん下の行は一様な色になり、平均の色は変わらない。下端から離れた所は変わらない。
        XCTAssertTrue(pixels.suffix(view.width).allSatisfy { $0 == foot })
        XCTAssertEqual(TerrainPanorama.footColor(pixels, view: view), foot)
        XCTAssertEqual(pixels[(view.height - 1 - view.height / 16) * view.width], red)
    }

    func testGpuInputPutsTheMapAfterTheCover() {
        let rings = [PanoramaRing(halfKm: 1, samples: 3), PanoramaRing(halfKm: 4, samples: 5)]
        let grid = PanoramaGrid(rings: rings, heights: [[Float](repeating: 0, count: 9), [Float](repeating: 0, count: 25)])
        let texture = PanoramaTexture(layers: [layer(1, 2) { _, _ in red }, layer(4, 3) { _, _ in blue }], shadeStrength: 0.25, ridgeShade: 0.75)
        let empty = [[UInt8](repeating: 0, count: 9), [UInt8](repeating: 0, count: 25)]
        let cover = PanoramaCover(rings: rings, forest: empty, water: empty)
        for (c, start) in [(nil, 1), (cover, 34)] as [(PanoramaCover?, Int32)] {
            let input = PanoramaGpuInput(grid: grid, eyeM: 0, view: PanoramaView(), palette: .view, cover: c, texture: texture)
            XCTAssertEqual(input.ints[10], 2)
            XCTAssertEqual(Array(input.ints[Int(input.ints[11])...]), [2, start, 3, start + 4])
            XCTAssertEqual(Array(input.floats[Int(input.ints[12])...]), [1, 4])
            XCTAssertEqual(input.floats[5], 0.75)
            XCTAssertEqual(input.floats[6], 0.25)
        }
    }
}
