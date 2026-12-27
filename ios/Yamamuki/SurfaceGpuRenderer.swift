// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import MetalKit
import OSLog
import SwiftUI
import YamamukiCore

/// 元のタイルを保持し、表示位置が変わったときだけ画面の解像度で描く。
struct SurfaceMapView: UIViewRepresentable {
    let active: Bool
    let input: SurfaceRaster.GpuInput
    let frame: SurfaceFrame
    let center: GeoPoint
    let rangeKm: Double
    let heading: Double
    let bottom: CGFloat
    let onFailure: () -> Void
    let onReady: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> MTKView {
        let view = MTKView(frame: .zero, device: MTLCreateSystemDefaultDevice())
        view.isOpaque = false
        view.backgroundColor = .clear
        view.isPaused = true
        view.enableSetNeedsDisplay = true
        view.clearColor = MTLClearColorMake(0, 0, 0, 0)
        view.delegate = context.coordinator
        return view
    }

    func updateUIView(_ view: MTKView, context: Context) {
        let old = context.coordinator.state
        context.coordinator.state = self
        view.isHidden = !active
        guard active else { return }
        guard view.device != nil else { return context.coordinator.fail("MTLCreateSystemDefaultDevice") }
        if old?.active != true || old?.input !== input || old?.center.latitude != center.latitude || old?.center.longitude != center.longitude ||
            old?.rangeKm != rangeKm || old?.heading != heading || old?.bottom != bottom {
            view.setNeedsDisplay()
        }
    }

    @MainActor
    final class Coordinator: NSObject, MTKViewDelegate {
        var state: SurfaceMapView?
        private var queue: MTLCommandQueue?
        private var pipeline: MTLRenderPipelineState?
        private var uploaded: SurfaceRaster.GpuInput?
        private var grid: MTLBuffer?
        private var atlas: MTLTexture?
        private var ready = false
        private var failed = false

        private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "SurfaceGpuRenderer")

        fileprivate func fail(_ reason: String) {
            guard !failed else { return }
            failed = true
            logger.error("2D 地表の Metal 描画に失敗したため CPU に切り替えます。\(reason, privacy: .public)")
            DispatchQueue.main.async { [weak self] in self?.state?.onFailure() }
        }

        private func prepare(_ device: MTLDevice) {
            guard let url = Bundle.main.url(forResource: "Surface2D", withExtension: "txt") else {
                return fail("Bundle.main.url(Surface2D.txt)")
            }
            var stage = "Surface2D.txt"
            do {
                let source = try String(contentsOf: url, encoding: .utf8)
                stage = "makeLibrary(Surface2D.txt)"
                let library = try device.makeLibrary(source: source, options: nil)
                guard let vertex = library.makeFunction(name: "surfaceVertex") else {
                    return fail("makeFunction(surfaceVertex)")
                }
                guard let fragment = library.makeFunction(name: "drawSurface") else {
                    return fail("makeFunction(drawSurface)")
                }
                let descriptor = MTLRenderPipelineDescriptor()
                descriptor.colorAttachments[0].pixelFormat = .bgra8Unorm
                descriptor.vertexFunction = vertex
                descriptor.fragmentFunction = fragment
                stage = "makeRenderPipelineState"
                pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
                queue = device.makeCommandQueue()
                if queue == nil { fail("makeCommandQueue") }
            } catch {
                fail("\(stage) \(error)")
            }
        }

        private func upload(_ input: SurfaceRaster.GpuInput, device: MTLDevice, command: MTLCommandBuffer) -> Bool {
            let side = Int(input.meta[1]), cols = Int(input.meta[2]), rows = Int(input.meta[3])
            let descriptor = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .bgra8Unorm,
                width: cols * side, height: rows * side, mipmapped: true)
            descriptor.storageMode = .shared
            descriptor.usage = .shaderRead
            guard let texture = device.makeTexture(descriptor: descriptor),
                  let blit = command.makeBlitCommandEncoder() else { return false }
            input.pixels.withUnsafeBytes { bytes in
                for i in 0..<(rows * cols) {
                    let region = MTLRegionMake2D(i % cols * side, i / cols * side, side, side)
                    texture.replace(region: region, mipmapLevel: 0,
                                    withBytes: bytes.baseAddress!.advanced(by: i * side * side * 4), bytesPerRow: side * 4)
                }
            }
            blit.generateMipmaps(for: texture)
            blit.endEncoding()
            grid = input.meta.withUnsafeBytes { device.makeBuffer(bytes: $0.baseAddress!, length: $0.count, options: .storageModeShared) }
            atlas = texture
            uploaded = input
            return grid != nil
        }

        func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) { view.setNeedsDisplay() }

        func draw(in view: MTKView) {
            guard !failed, let state, state.active, view.bounds.height > 0, state.rangeKm > 0 else { return }
            let size = view.drawableSize
            let scale = size.height / view.bounds.height
            let origin = size.height - state.bottom * scale
            let height = origin - CGFloat(DialGeometry.chartTop) * scale
            guard height > 0, size.width > 0 else { return }
            guard let device = view.device else { return fail("MTKView.device") }
            if pipeline == nil { prepare(device) }
            guard !failed, let pipeline else { return }
            guard let command = queue?.makeCommandBuffer() else { return fail("makeCommandBuffer") }
            guard let pass = view.currentRenderPassDescriptor, let drawable = view.currentDrawable else { return }
            if uploaded !== state.input && !upload(state.input, device: device, command: command) { return fail("upload") }
            guard let encoder = command.makeRenderCommandEncoder(descriptor: pass) else { return fail("makeRenderCommandEncoder") }
            let pos = SurfaceRaster.gpuView(state.frame, lat: state.center.latitude, lon: state.center.longitude,
                                            heading: state.heading, pixelsPerKm: Double(height) / state.rangeKm)
            let top = CGFloat(DialGeometry.headerHeight + DialGeometry.tapeHeight) * scale
            let data: [Float] = [Float(size.width / 2), Float(origin), pos.u, pos.v, pos.cosine, pos.sine, Float(top), 0]
            encoder.setRenderPipelineState(pipeline)
            encoder.setFragmentBuffer(grid, offset: 0, index: 0)
            data.withUnsafeBytes { encoder.setFragmentBytes($0.baseAddress!, length: $0.count, index: 1) }
            encoder.setFragmentTexture(atlas, index: 0)
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            encoder.endEncoding()
            command.present(drawable)
            command.addCompletedHandler { [weak self] buffer in
                let failure = buffer.status == .completed ? nil : (buffer.error?.localizedDescription ?? "MTLCommandBuffer")
                DispatchQueue.main.async {
                    guard let self else { return }
                    if let failure { return self.fail(failure) }
                    if !self.ready {
                        self.ready = true
                        self.state?.onReady()
                    }
                }
            }
            command.commit()
        }
    }
}
