// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import Metal
import os
import YamamukiCore

/// 各描画器の actor 内でのみ使用。最初の描画時に準備し、使えないときは CPU に戻す。
final class SurfaceGpuRenderer {
    private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "SurfaceGpu")
    private var pipeline: MTLComputePipelineState?
    private var queue: MTLCommandQueue?
    private var failed = false

    private func prepare() throws -> Bool {
        guard let device = MTLCreateSystemDefaultDevice(),
              let file = Bundle.main.url(forResource: "Surface2D", withExtension: "txt"),
              let queue = device.makeCommandQueue() else { return false }
        let source = try String(contentsOf: file, encoding: .utf8)
        let library = try device.makeLibrary(source: source, options: nil)
        guard let function = library.makeFunction(name: "drawSurface") else { return false }
        let pipeline = try device.makeComputePipelineState(function: function)
        guard pipeline.maxTotalThreadsPerThreadgroup >= 64 else { return false }
        self.pipeline = pipeline
        self.queue = queue
        logger.info("GPU で方位盤の背景を描きます")
        return true
    }

    func render(_ input: () -> SurfaceRaster.GpuInput?) -> [UInt32]? {
        guard !failed, !Task.isCancelled else { return nil }
        do {
            if pipeline == nil {
                guard try prepare() else { return disable() }
            }
        } catch {
            logger.warning("方位盤のシェーダーを作れませんでした。\(error.localizedDescription, privacy: .public)")
            return disable()
        }
        guard !Task.isCancelled, let data = input(), !Task.isCancelled,
              let pipeline, let queue else { return nil }
        let device = queue.device
        func buffer(_ values: [UInt32]) -> MTLBuffer? {
            values.withUnsafeBytes { bytes in
                guard let start = bytes.baseAddress else { return nil }
                return device.makeBuffer(bytes: start, length: bytes.count, options: .storageModeShared)
            }
        }
        let size = SurfaceRaster.size
        guard let meta = buffer(data.meta), let tiles = buffer(data.pixels),
              let output = device.makeBuffer(length: size * size * 4, options: .storageModeShared),
              let command = queue.makeCommandBuffer(), let encoder = command.makeComputeCommandEncoder()
        else { return disable() }
        encoder.setComputePipelineState(pipeline)
        encoder.setBuffer(meta, offset: 0, index: 0)
        encoder.setBuffer(tiles, offset: 0, index: 1)
        encoder.setBuffer(output, offset: 0, index: 2)
        let groups = (size + 7) / 8
        encoder.dispatchThreadgroups(MTLSize(width: groups, height: groups, depth: 1),
                                     threadsPerThreadgroup: MTLSize(width: 8, height: 8, depth: 1))
        encoder.endEncoding()
        guard !Task.isCancelled else { return nil }
        command.commit()
        command.waitUntilCompleted()
        guard command.status == .completed else { return disable() }
        guard !Task.isCancelled else { return nil }
        let pixels = output.contents().assumingMemoryBound(to: UInt32.self)
        return Array(UnsafeBufferPointer(start: pixels, count: size * size))
    }

    private func disable() -> [UInt32]? {
        failed = true
        logger.warning("GPU を使えないので方位盤の背景は CPU で描きます")
        return nil
    }
}
