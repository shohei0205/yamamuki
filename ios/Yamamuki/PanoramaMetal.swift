// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Metal
import QuartzCore
import SwiftUI
import UIKit
import YamamukiCore

struct PanoramaMetalFrame {
    let image: PanoramaImage
    let detail: PanoramaDetailImage?
    let screen: PanoramaScreen
    let height: Double
    let scale: Double
    let ridgeWidth: Double
    let fade: Double
    let tone: PanoramaTone

    var drawableSize: CGSize {
        CGSize(width: (screen.widthPx * scale).rounded(), height: (height * scale).rounded())
    }
}

/// 正距円筒の地形と稜線を GPU 上で重ね、投影結果を画面に直接書き込む。
final class PanoramaMetalRenderer {
    let device: MTLDevice
    let queue: MTLCommandQueue
    private let terrain: MTLRenderPipelineState
    private let ridge: MTLRenderPipelineState
    private let projection: MTLRenderPipelineState
    private var composite: MTLTexture?
    private let cache = NSCache<CGImage, CachedTexture>()
    private final class CachedTexture {
        let texture: MTLTexture
        init(_ texture: MTLTexture) { self.texture = texture }
    }

    init?() {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue(),
              let library = device.makeDefaultLibrary() else { return nil }
        func pipeline(_ name: String, blend: Bool = false) -> MTLRenderPipelineState? {
            let descriptor = MTLRenderPipelineDescriptor()
            descriptor.vertexFunction = library.makeFunction(name: "panoramaQuad")
            descriptor.fragmentFunction = library.makeFunction(name: name)
            let color = descriptor.colorAttachments[0]!
            color.pixelFormat = .bgra8Unorm
            color.isBlendingEnabled = blend
            color.sourceRGBBlendFactor = .one
            color.sourceAlphaBlendFactor = .one
            color.destinationRGBBlendFactor = .oneMinusSourceAlpha
            color.destinationAlphaBlendFactor = .oneMinusSourceAlpha
            return try? device.makeRenderPipelineState(descriptor: descriptor)
        }
        guard let terrain = pipeline("panoramaTile"), let ridge = pipeline("panoramaTile", blend: true),
              let projection = pipeline("panoramaProject") else { return nil }
        self.device = device
        self.queue = queue
        self.terrain = terrain
        self.ridge = ridge
        self.projection = projection
        cache.totalCostLimit = 48 * 1024 * 1024
    }

    // 地形の半透明な境界も、稜線と同じく透明度を掛けた色で補間する。
    private func texture(_ image: CGImage) -> MTLTexture? {
        if let cached = cache.object(forKey: image) { return cached.texture }
        let w = image.width, h = image.height
        let format = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .bgra8Unorm, width: w, height: h, mipmapped: false)
        descriptor.usage = .shaderRead
        descriptor.storageMode = .shared
        guard let texture = device.makeTexture(descriptor: descriptor),
              let context = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: format) else { return nil }
        context.setBlendMode(.copy)
        context.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
        guard let data = context.data else { return nil }
        texture.replace(region: MTLRegionMake2D(0, 0, w, h), mipmapLevel: 0, withBytes: data, bytesPerRow: context.bytesPerRow)
        cache.setObject(CachedTexture(texture), forKey: image, cost: w * h * 4)
        return texture
    }

    private func encoder(_ command: MTLCommandBuffer, _ target: MTLTexture) -> MTLRenderCommandEncoder? {
        let pass = MTLRenderPassDescriptor()
        let color = pass.colorAttachments[0]!
        color.texture = target
        color.loadAction = .clear
        color.clearColor = MTLClearColorMake(0, 0, 0, 0)
        color.storeAction = .store
        return command.makeRenderCommandEncoder(descriptor: pass)
    }

    func encode(_ frame: PanoramaMetalFrame, into target: MTLTexture, command: MTLCommandBuffer) -> Bool {
        let scale = frame.scale
        let screen = frame.screen
        let camera = PanoramaPerspective(screen, height: frame.height)
        let source = camera.source
        let width = target.width
        let height = Int(ceil(camera.sourceHeight * scale))
        guard height > 0 else { return false }
        if composite?.width != width || (composite?.height ?? 0) < height {
            let desc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .bgra8Unorm, width: width,
                                                                height: (height + 63) / 64 * 64, mipmapped: false)
            desc.storageMode = .private
            desc.usage = [.renderTarget, .shaderRead]
            composite = device.makeTexture(descriptor: desc)
        }
        guard let composite, let tiles = encoder(command, composite) else { return false }
        let pixels = source.pxPerDeg * scale
        let size = CGSize(width: width, height: height)
        let viewport = CGRect(origin: .zero, size: size)
        let view = frame.image.view
        let bottom = source.y(view.bottomDeg) * scale
        var failed = false
        func tile(_ image: CGImage, _ rect: CGRect, opacity: Double = 1, lastRow: Bool = false) {
            guard rect.intersects(viewport), !failed else { return }
            guard let texture = self.texture(image) else { failed = true; return }
            func x(_ v: CGFloat) -> Float { Float(2 * v / CGFloat(width) - 1) }
            func y(_ v: CGFloat) -> Float { Float(1 - 2 * v / CGFloat(composite.height)) }
            var bounds = SIMD4<Float>(x(rect.minX), y(rect.minY), x(rect.maxX), y(rect.maxY))
            var options = SIMD2<Float>(Float(opacity), lastRow ? 1 : 0)
            tiles.setVertexBytes(&bounds, length: MemoryLayout.size(ofValue: bounds), index: 0)
            tiles.setFragmentBytes(&options, length: MemoryLayout.size(ofValue: options), index: 0)
            tiles.setFragmentTexture(texture, index: 0)
            tiles.drawPrimitives(type: .triangleStrip, vertexStart: 0, vertexCount: 4)
        }
        func ridges(_ strokes: PanoramaStrokes?, _ rect: CGRect) {
            let area = rect.intersection(viewport)
            guard let strokes, !area.isEmpty else { return }
            let x = Int(area.minX.rounded()), y = Int(area.minY.rounded())
            let w = Int(area.maxX.rounded()) - x, h = Int(area.maxY.rounded()) - y
            guard w > 0 && h > 0 else { return }
            tiles.setScissorRect(MTLScissorRect(x: x, y: y, width: w, height: h))
            tiles.setRenderPipelineState(ridge)
            strokes.forEachTile(rect, size, frame.ridgeWidth * scale, 1) { image, area, alpha in
                tile(image, area, opacity: alpha)
            }
            tiles.setScissorRect(MTLScissorRect(x: 0, y: 0, width: width, height: height))
            tiles.setRenderPipelineState(terrain)
        }
        tiles.setRenderPipelineState(terrain)
        let top = source.y(view.topDeg) * scale
        let span = view.spanDeg * pixels
        for turn in -1...1 {
            let left = source.x(view.leftDeg) * scale + Double(turn) * 360 * pixels
            guard left < Double(width), left + span > 0 else { continue }
            var start = 0
            for chunk in frame.image.chunks {
                let x = left + Double(start) * view.degPerPx * pixels
                start += chunk.width
                let end = left + Double(start) * view.degPerPx * pixels
                tile(chunk, CGRect(x: x, y: top, width: end - x, height: bottom - top))
                if bottom < Double(height) {
                    tile(chunk, CGRect(x: x, y: bottom, width: end - x, height: Double(height) - bottom), lastRow: true)
                }
            }
            ridges(frame.image.strokes, CGRect(x: left, y: top, width: span, height: bottom - top))
        }
        if let detail = frame.detail {
            let v = detail.view
            let left = source.x(v.leftDeg + v.spanDeg / 2) * scale - v.spanDeg * pixels / 2
            let rect = CGRect(x: left, y: source.y(v.topDeg) * scale, width: v.spanDeg * pixels,
                              height: (v.topDeg - v.bottomDeg) * pixels * source.verticalScale)
            tile(detail.image, rect)
            ridges(detail.strokes, rect)
        }
        tiles.endEncoding()
        guard !failed, let output = encoder(command, target) else { return false }
        func color(_ rgb: UInt32, _ alpha: Double) -> SIMD4<Float> {
            SIMD4(Float((rgb >> 16) & 255) / 255, Float((rgb >> 8) & 255) / 255, Float(rgb & 255) / 255, Float(alpha))
        }
        var bounds = SIMD4<Float>(-1, 1, 1, -1)
        let params: [SIMD4<Float>] = [
            SIMD4(Float(screen.widthPx * scale / 2), Float(screen.horizonY * scale), Float(camera.focal * scale), Float(screen.verticalScale)),
            SIMD4(Float(source.horizonY * scale), Float(pixels * 180 / .pi), Float(bottom), Float(frame.fade * scale)),
            color(frame.image.footColor, 1), color(frame.tone.groundTint, frame.tone.groundTintAlpha)
        ]
        output.setRenderPipelineState(projection)
        output.setVertexBytes(&bounds, length: MemoryLayout.size(ofValue: bounds), index: 0)
        params.withUnsafeBytes { output.setFragmentBytes($0.baseAddress!, length: $0.count, index: 0) }
        output.setFragmentTexture(composite, index: 0)
        output.drawPrimitives(type: .triangleStrip, vertexStart: 0, vertexCount: 4)
        output.endEncoding()
        return true
    }
}

/// 山名を描く SwiftUI と同じ Core Animation の更新で地形を表示する。
struct PanoramaMetalSurface: UIViewRepresentable {
    let frame: PanoramaMetalFrame
    let onFailure: () -> Void

    final class Surface: UIView {
        override class var layerClass: AnyClass { CAMetalLayer.self }
        let renderer = PanoramaMetalRenderer()
        var previous: PanoramaMetalFrame?
    }

    func makeUIView(context: Context) -> Surface {
        let view = Surface()
        view.isOpaque = false
        view.isUserInteractionEnabled = false
        let layer = view.layer as! CAMetalLayer
        layer.device = view.renderer?.device
        layer.pixelFormat = .bgra8Unorm
        layer.isOpaque = false
        layer.presentsWithTransaction = true
        return view
    }

    func updateUIView(_ view: Surface, context: Context) {
        let size = frame.drawableSize
        guard size.width > 0, size.height > 0 else { return }
        let layer = view.layer as! CAMetalLayer
        // 札だけが動く間は、前の地形をそのまま表示する。
        if let old = view.previous, old.image.tileOwner == frame.image.tileOwner,
           old.detail?.image === frame.detail?.image, old.screen == frame.screen, old.height == frame.height,
           old.scale == frame.scale, old.ridgeWidth == frame.ridgeWidth, old.fade == frame.fade,
           old.tone.groundTint == frame.tone.groundTint, old.tone.groundTintAlpha == frame.tone.groundTintAlpha,
           layer.drawableSize == size { return }
        if layer.drawableSize != size { layer.drawableSize = size }
        guard let renderer = view.renderer, let command = renderer.queue.makeCommandBuffer(),
              let drawable = layer.nextDrawable(), renderer.encode(frame, into: drawable.texture, command: command) else {
            DispatchQueue.main.async { onFailure() }
            return
        }
        command.addCompletedHandler { buffer in
            if buffer.status == .error { DispatchQueue.main.async { onFailure() } }
        }
        command.commit()
        command.waitUntilScheduled()
        drawable.present()
        view.previous = frame
    }
}
