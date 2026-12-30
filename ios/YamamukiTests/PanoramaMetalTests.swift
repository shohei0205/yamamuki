// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import Metal
import XCTest
import YamamukiCore
@testable import Yamamuki

final class PanoramaMetalTests: XCTestCase {
    func testPeakAcrossNorthAndTransparentDetail() throws {
        guard MTLCreateSystemDefaultDevice() != nil else { throw XCTSkip("Metal を使えない環境です") }
        let renderer = try XCTUnwrap(PanoramaMetalRenderer())
        let view = PanoramaView(degPerPx: 0.5, topDeg: 30, bottomDeg: -30)
        let grid = PanoramaGrid(rings: [PanoramaRing(halfKm: 4, samples: 3)], heights: [Array(repeating: 0, count: 9)])
        // 方位 20°、仰角 20° の山頂だけを赤で示す。
        let bitmap = try XCTUnwrap(CGContext(data: nil, width: view.width, height: view.height, bitsPerComponent: 8,
                                             bytesPerRow: view.width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                             bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        bitmap.clear(CGRect(x: 0, y: 0, width: view.width, height: view.height))
        bitmap.setFillColor(red: 1, green: 0, blue: 0, alpha: 1)
        bitmap.fill(CGRect(x: 36, y: view.height - 24, width: 8, height: 8))
        let image = PanoramaImage(chunks: [try XCTUnwrap(bitmap.makeImage())], view: view, grid: grid,
                                  eyeM: 0, latitude: 0, longitude: 0, skylineDeg: 0, highestDeg: 20,
                                  footColor: 0, cover: nil, texture: nil)
        bitmap.clear(CGRect(x: 0, y: 0, width: view.width, height: view.height))
        let detail = PanoramaDetailImage(image: try XCTUnwrap(bitmap.makeImage()), data: Data(),
                                         view: PanoramaView(degPerPx: 0.25, topDeg: 25, bottomDeg: 15, leftDeg: 15, spanDeg: 10))
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .bgra8Unorm, width: 900, height: 600, mipmapped: false)
        descriptor.usage = .renderTarget
        descriptor.storageMode = .shared
        let target = try XCTUnwrap(renderer.device.makeTexture(descriptor: descriptor))
        for heading in [350.0, 10.0] {
            let screen = PanoramaScreen(widthPx: 450, headingDeg: heading, pxPerDeg: 5, horizonY: 150, verticalScale: 1.2)
            let camera = PanoramaPerspective(screen, height: 300)
            let delta = Heading.delta(heading, 20)
            let x = Int(camera.x(delta) * 2), y = Int(camera.y(delta, 20) * 2)
            for overlay in [nil, detail] {
                let frame = PanoramaMetalFrame(image: image, detail: overlay, screen: screen, height: 300,
                                               scale: 2, ridgeWidth: 1, fade: 48, tone: .of(.day))
                let command = try XCTUnwrap(renderer.queue.makeCommandBuffer())
                XCTAssertTrue(renderer.encode(frame, into: target, command: command))
                command.commit()
                command.waitUntilCompleted()
                XCTAssertNil(command.error)
                var pixel: UInt32 = 0
                target.getBytes(&pixel, bytesPerRow: 4, from: MTLRegionMake2D(x, y, 1, 1), mipmapLevel: 0)
                XCTAssertEqual(pixel, overlay == nil ? 0xFFFF0000 : 0)
            }
        }
    }
}
