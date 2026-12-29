// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
#if canImport(Metal)
import Metal
#endif

/// 眺望を GPU で描くときに渡す値。`TerrainPanorama.render` と同じ絵を描くため、格子・地表・色・画像の範囲を平らな配列にする。
/// 単精度にし、求められない標高(NaN)は `missingM` にする(GPU での NaN の扱いに頼らないため)。
/// 並びは Android の PanoramaGpuInput と同じ(説明はそちらを参照)。
public struct PanoramaGpuInput: Sendable {
    public private(set) var width: Int
    public private(set) var height: Int
    public private(set) var ints: [Int32]
    public private(set) var floats: [Float]
    public let heights: [Float]
    public let cover: [UInt32]
    /// 地面に貼る地図。`cover` と同じバッファに続けて入れる。
    public let texture: PanoramaTexture?

    /// 求められない標高の代わりの値(m)。
    public static let missingM: Float = -1.0e9
    /// `ints`・`floats` の、段の値より前に置く値の数。
    public static let intHeader = 13
    public static let floatHeader = 8

    fileprivate let scene = UUID()

    /// 地表色を生成済みのときは、格子と地図を転送しない。
    public init(view: PanoramaView, ridgeShade: Double) {
        width = view.width
        height = view.height
        ints = [Int32](repeating: 0, count: Self.intHeader)
        floats = [Float](repeating: 0, count: Self.floatHeader)
        heights = [0]
        cover = [0]
        texture = nil
        ints[0] = Int32(width)
        ints[1] = Int32(height)
        floats[5] = Float(ridgeShade)
    }

    /// 同じ眺望で範囲だけを変える。標高・地表・地図の配列を作り直さない。
    public func changingView(_ view: PanoramaView) -> Self {
        var next = self
        next.width = view.width
        next.height = view.height
        next.ints[0] = Int32(view.width)
        next.ints[1] = Int32(view.height)
        next.floats[0] = Float(view.topDeg)
        next.floats[1] = Float(view.degPerPx)
        next.floats[7] = Float(view.leftDeg)
        return next
    }

    public init(grid: PanoramaGrid, eyeM: Double, view: PanoramaView, palette: PanoramaPalette, cover: PanoramaCover? = nil,
                texture: PanoramaTexture? = nil) {
        let rings = grid.rings
        if let cover {
            precondition(cover.rings.map(\.halfKm) == rings.map(\.halfKm) && cover.rings.map(\.samples) == rings.map(\.samples),
                         "格子と地表の段が合わない")
        }
        width = view.width
        height = view.height
        let stopLists = [palette.stops, palette.openStops, palette.forestStops]
        var offsets = [0]
        for ring in rings { offsets.append(offsets[offsets.count - 1] + ring.samples * ring.samples) }
        let layers = texture?.layers ?? []
        let beforeTexture = rings.count * 2 + stopLists.reduce(0) { $0 + $1.count }
        self.texture = texture
        var ints: [Int32] = [
            Int32(width), Int32(height), Int32(rings.count), cover == nil ? 0 : 1,
            Int32(palette.stops.count), Int32(palette.openStops.count), Int32(palette.forestStops.count),
            Int32(bitPattern: palette.sea), Int32(bitPattern: palette.hazeColor),
            Int32(bitPattern: palette.skyHorizon),
            Int32(layers.count), Int32(Self.intHeader + beforeTexture), Int32(Self.floatHeader + beforeTexture),
        ]
        var floats: [Double] = [
            view.topDeg, view.degPerPx, eyeM, min(TerrainPanorama.maxDistanceKm, grid.reachKm),
            palette.shadeStrength, texture?.ridgeShade ?? palette.ridgeShade, texture?.shadeStrength ?? 0, view.leftDeg,
        ]
        for (k, ring) in rings.enumerated() {
            ints += [Int32(ring.samples), Int32(offsets[k])]
            floats += [ring.halfKm, ring.stepKm]
        }
        for stops in stopLists {
            ints += stops.map { Int32(bitPattern: $0.rgb) }
            floats += stops.map(\.elevation)
        }
        var textureOffset = cover == nil ? 1 : offsets[offsets.count - 1]
        for layer in layers {
            ints += [Int32(layer.size), Int32(textureOffset)]
            floats += [layer.halfKm]
            textureOffset += layer.pixels.count
        }
        self.ints = ints
        self.floats = floats.map { Float($0) }
        var heights = [Float](repeating: 0, count: offsets[offsets.count - 1])
        for k in rings.indices {
            for (i, h) in grid.heights[k].enumerated() { heights[offsets[k] + i] = h.isNaN ? Self.missingM : h }
        }
        self.heights = heights
        if let cover {
            var packed = [UInt32](repeating: 0, count: offsets[offsets.count - 1])
            for k in rings.indices {
                let forest = cover.forest[k]
                let water = cover.water[k]
                for i in forest.indices { packed[offsets[k] + i] = UInt32(forest[i]) | UInt32(water[i]) << 8 }
            }
            self.cover = packed
        } else {
            self.cover = [0]
        }
    }
}

#if canImport(Metal)
/// 眺望の画像を GPU(Metal のコンピュートシェーダー)で描く。1 つのスレッドが画像の 1 列を、`TerrainPanorama.render` と
/// 同じ手順で描く。Metal を使えない環境では `make()` が nil を返す(呼び出し側は CPU で描く)。
public final class PanoramaGpuRenderer: @unchecked Sendable {
    private let device: MTLDevice
    private let queue: MTLCommandQueue
    private let pipeline: MTLComputePipelineState
    private let lock = NSLock()
    private var uploaded: (scene: UUID, heights: MTLBuffer, cover: MTLBuffer)?
    private var output: MTLBuffer?

    private init(device: MTLDevice, queue: MTLCommandQueue, pipeline: MTLComputePipelineState) {
        self.device = device
        self.queue = queue
        self.pipeline = pipeline
    }

    /// GPU の名前(ログ用)。
    public var deviceName: String { device.name }

    /// Metal の準備をする。GPU が無い・シェーダーを作れないときは nil。
    public static func make() -> PanoramaGpuRenderer? {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else { return nil }
        let options = MTLCompileOptions()
        // CPU と同じ絵になるよう、精度を落とす最適化をしない。
        if #available(iOS 18, macOS 15, *) {
            options.mathMode = .safe
        } else {
            options.fastMathEnabled = false
        }
        do {
            let library = try device.makeLibrary(source: shaderSource, options: options)
            guard let function = library.makeFunction(name: "renderPanorama") else { return nil }
            let pipeline = try device.makeComputePipelineState(function: function)
            return PanoramaGpuRenderer(device: device, queue: queue, pipeline: pipeline)
        } catch {
            return nil
        }
    }

    /// `input` の眺望を `out`(幅 × 高さ、0xAARRGGBB)に描く。描けたら true。並行に呼んでもよい。
    public func render(_ input: PanoramaGpuInput, into out: UnsafeMutableBufferPointer<UInt32>, frame: PanoramaSequence.Colors? = nil, workers: Int = 1) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        precondition(out.count == input.width * input.height, "画像の大きさが合わない")
        func buffer<T>(_ values: [T]) -> MTLBuffer? {
            values.withUnsafeBytes { device.makeBuffer(bytes: $0.baseAddress!, length: $0.count, options: .storageModeShared) }
        }
        if uploaded?.scene != input.scene {
            uploaded = nil
            guard let heights = buffer(input.heights), let cover = coverBuffer(input) else { return false }
            uploaded = (input.scene, heights, cover)
        }
        var parts = [PanoramaSequence.Ridges]()
        if let frame {
            let n = max(1, min(workers, input.width))
            parts = Array(repeating: PanoramaSequence.Ridges(), count: n)
            parts.withUnsafeMutableBufferPointer { buffer in
                let results = buffer
                DispatchQueue.concurrentPerform(iterations: n) { i in
                    results[i] = frame.collectRidges(out, from: i * input.width / n, until: (i + 1) * input.width / n)
                }
            }
        }
        let count = parts.reduce(0) { $0 + $1.codes.count }
        if frame != nil && count == 0 { return true }
        let bytes = (frame == nil ? out.count : count) * 4
        if (output?.length ?? 0) < bytes {
            output = device.makeBuffer(length: bytes, options: .storageModeShared)
        }
        var packed = input.floats
        var ridgeCount = Int32(count)
        for part in parts { packed.append(contentsOf: part.codes) }
        guard let ints = buffer(input.ints), let floats = buffer(packed), let uploaded, let pixels = output,
              let commands = queue.makeCommandBuffer(), let encoder = commands.makeComputeCommandEncoder()
        else { return false }
        encoder.setComputePipelineState(pipeline)
        for (i, b) in [ints, floats, uploaded.heights, uploaded.cover, pixels].enumerated() { encoder.setBuffer(b, offset: 0, index: i) }
        encoder.setBytes(&ridgeCount, length: MemoryLayout<Int32>.size, index: 5)
        let perGroup = min(64, pipeline.maxTotalThreadsPerThreadgroup)
        let threads = frame == nil ? input.width : count
        encoder.dispatchThreadgroups(
            MTLSize(width: (threads + perGroup - 1) / perGroup, height: 1, depth: 1),
            threadsPerThreadgroup: MTLSize(width: perGroup, height: 1, depth: 1)
        )
        encoder.endEncoding()
        commands.commit()
        commands.waitUntilCompleted()
        guard commands.status == .completed else { return false }
        if frame == nil {
            memcpy(out.baseAddress!, pixels.contents(), bytes)
        } else {
            var source = pixels.contents().assumingMemoryBound(to: UInt32.self)
            for part in parts {
                part.apply(to: out, pixels: source)
                source = source.advanced(by: part.codes.count)
            }
        }
        return true
    }

    /// 地表に続けて、地図の画像を狭い順に並べたバッファ。
    private func coverBuffer(_ input: PanoramaGpuInput) -> MTLBuffer? {
        let parts = [input.cover] + (input.texture?.layers.map(\.pixels) ?? [])
        let stride = MemoryLayout<UInt32>.stride
        guard let buffer = device.makeBuffer(length: parts.reduce(0) { $0 + $1.count } * stride, options: .storageModeShared) else { return nil }
        var offset = 0
        for part in parts {
            part.withUnsafeBytes { buffer.contents().advanced(by: offset).copyMemory(from: $0.baseAddress!, byteCount: $0.count) }
            offset += part.count * stride
        }
        return buffer
    }

    /// シェーダーに埋め込む定数。Android の PanoramaGpuShader.constants と同じ。
    static var constants: [(String, Double)] {
        let azimuth = TerrainPanorama.lightAzimuth * .pi / 180
        let altitude = TerrainPanorama.lightAltitude * .pi / 180
        return [
            ("START_KM", TerrainPanorama.drawStartKm),
            ("NEAR_STEP_RATIO", TerrainPanorama.nearStepRatio),
            ("STEP_RATIO", TerrainPanorama.stepRatio),
            ("MIN_STEP_KM", TerrainPanorama.minStepKm),
            ("HAZE_KM", TerrainPanorama.hazeKm),
            ("MAX_REFLECTION", TerrainPanorama.maxReflection),
            ("REFLECTION_DEG", TerrainPanorama.reflectionDeg),
            ("RIDGE_RATIO", TerrainPanorama.ridgeRatio),
            ("RIDGE_MIN_KM", TerrainPanorama.ridgeMinKm),
            ("EARTH_RADIUS_M", GeoMath.earthRadiusKm * 1000),
            ("REFRACTION", GeoMath.refractionCoefficient),
            ("WATER_LOW", PanoramaCover.waterLow),
            ("WATER_HIGH", PanoramaCover.waterHigh),
            ("LIGHT_X", sin(azimuth) * cos(altitude)),
            ("LIGHT_Y", cos(azimuth) * cos(altitude)),
            ("LIGHT_Z", sin(altitude)),
            ("MISSING_M", Double(PanoramaGpuInput.missingM)),
        ]
    }

    static var shaderSource: String {
        let defines = constants.map { "constant float \($0.0) = \(Float($0.1));" }.joined(separator: "\n")
        return """
        #include <metal_stdlib>
        using namespace metal;
        \(defines)
        constant int IH = \(PanoramaGpuInput.intHeader);
        constant int FH = \(PanoramaGpuInput.floatHeader);

        struct Data {
            device const int* I;
            device const float* F;
            device const float* H;
            device const uint* C;
        };

        bool missing(float h) { return h < MISSING_M * 0.5; }
        float3 rgb(int c) { return float3(float((c >> 16) & 255), float((c >> 8) & 255), float(c & 255)); }
        float3 rgbu(uint c) { return float3(float((c >> 16) & 255u), float((c >> 8) & 255u), float(c & 255u)); }
        float3 roundc(float3 v) { return clamp(floor(v + 0.5), 0.0, 255.0); }
        float3 blend(float3 a, float3 b, float t) { return roundc(a * (1.0 - t) + b * t); }
        uint pack(float3 c) { return 0xFF000000u | (uint(c.r) << 16) | (uint(c.g) << 8) | uint(c.b); }

        float heightAt(thread const Data& d, float e, float n) {
            float r = max(abs(e), abs(n));
            int rings = d.I[2];
            for (int k = 0; k < rings; k++) {
                float halfKm = d.F[FH + 2 * k];
                if (r > halfKm) continue;
                float stepKm = d.F[FH + 2 * k + 1];
                int count = d.I[IH + 2 * k];
                int offset = d.I[IH + 2 * k + 1];
                float gx = (e + halfKm) / stepKm;
                float gy = (halfKm - n) / stepKm;
                int a = clamp(int(floor(gx)), 0, count - 2);
                int b = clamp(int(floor(gy)), 0, count - 2);
                float fx = gx - float(a);
                float fy = gy - float(b);
                int i = offset + b * count + a;
                int idx[4] = { i, i + 1, i + count, i + count + 1 };
                float ws[4] = { (1.0f - fx) * (1.0f - fy), fx * (1.0f - fy), (1.0f - fx) * fy, fx * fy };
                float sum = 0.0;
                float weight = 0.0;
                bool lacking = false;
                for (int j = 0; j < 4; j++) {
                    if (ws[j] <= 0.0) continue;
                    float v = d.H[idx[j]];
                    if (missing(v)) { lacking = true; } else { sum += v * ws[j]; weight += ws[j]; }
                }
                if (!lacking) return sum / weight;
                if (k == rings - 1) return weight > 0.0 ? sum / weight : MISSING_M;
            }
            return MISSING_M;
        }

        float stepAt(thread const Data& d, float e, float n) {
            float r = max(abs(e), abs(n));
            int rings = d.I[2];
            for (int k = 0; k < rings; k++) if (r <= d.F[FH + 2 * k]) return d.F[FH + 2 * k + 1];
            return d.F[FH + 2 * (rings - 1) + 1];
        }

        // 地表の濃さ(0〜1)。shift が 0 なら森林、8 なら水域。格子の外は -1。
        float coverAt(thread const Data& d, float e, float n, uint shift) {
            float r = max(abs(e), abs(n));
            int rings = d.I[2];
            for (int k = 0; k < rings; k++) {
                float halfKm = d.F[FH + 2 * k];
                if (r > halfKm) continue;
                float stepKm = d.F[FH + 2 * k + 1];
                int count = d.I[IH + 2 * k];
                int offset = d.I[IH + 2 * k + 1];
                float gx = (e + halfKm) / stepKm;
                float gy = (halfKm - n) / stepKm;
                int a = clamp(int(floor(gx)), 0, count - 2);
                int b = clamp(int(floor(gy)), 0, count - 2);
                float fx = clamp(gx - float(a), 0.0, 1.0);
                float fy = clamp(gy - float(b), 0.0, 1.0);
                int i = offset + b * count + a;
                float v00 = float((d.C[i] >> shift) & 255u) / 255.0;
                float v10 = float((d.C[i + 1] >> shift) & 255u) / 255.0;
                float v01 = float((d.C[i + count] >> shift) & 255u) / 255.0;
                float v11 = float((d.C[i + count + 1] >> shift) & 255u) / 255.0;
                return (v00 * (1.0 - fx) + v10 * fx) * (1.0 - fy) + (v01 * (1.0 - fx) + v11 * fx) * fy;
            }
            return -1.0;
        }

        float shade(thread const Data& d, float e, float n) {
            float s = stepAt(d, e, n);
            float h1 = heightAt(d, e + s, n);
            float h2 = heightAt(d, e - s, n);
            float h3 = heightAt(d, e, n + s);
            float h4 = heightAt(d, e, n - s);
            if (missing(h1) || missing(h2) || missing(h3) || missing(h4)) return 1.0;
            float dx = (h1 - h2) / (2.0 * s * 1000.0);
            float dy = (h3 - h4) / (2.0 * s * 1000.0);
            float lambert = (-dx * LIGHT_X - dy * LIGHT_Y + LIGHT_Z) / sqrt(dx * dx + dy * dy + 1.0);
            return clamp(lambert / LIGHT_Z, 0.0, 1.6);
        }

        float3 elevationColor(thread const Data& d, int fBase, int iBase, int count, float h) {
            if (h <= d.F[fBase]) return rgb(d.I[iBase]);
            for (int i = 1; i < count; i++) {
                float h1 = d.F[fBase + i];
                if (h <= h1) {
                    float h0 = d.F[fBase + i - 1];
                    return blend(rgb(d.I[iBase + i - 1]), rgb(d.I[iBase + i]), (h - h0) / (h1 - h0));
                }
            }
            return rgb(d.I[iBase + count - 1]);
        }

        // 地図の色(0〜255)と透明度(0〜1)。透明なら次に広い画像で求め直し、どこにも無ければ透明度は 0。
        float4 textureAt(thread const Data& d, float e, float n) {
            float r = max(abs(e), abs(n));
            int layers = d.I[10];
            for (int k = 0; k < layers; k++) {
                float halfKm = d.F[d.I[12] + k];
                if (r > halfKm) continue;
                int size = d.I[d.I[11] + 2 * k];
                int offset = d.I[d.I[11] + 2 * k + 1];
                float perKm = float(size) / (2.0 * halfKm);
                float gx = (e + halfKm) * perKm - 0.5;
                float gy = (halfKm - n) * perKm - 0.5;
                int a = clamp(int(floor(gx)), 0, size - 2);
                int b = clamp(int(floor(gy)), 0, size - 2);
                float fx = clamp(gx - float(a), 0.0, 1.0);
                float fy = clamp(gy - float(b), 0.0, 1.0);
                float alpha = 0.0;
                float3 sum = float3(0.0);
                for (int j = 0; j < 4; j++) {
                    uint p = d.C[offset + (b + j / 2) * size + a + j % 2];
                    float w = (j % 2 == 0 ? 1.0f - fx : fx) * (j / 2 == 0 ? 1.0f - fy : fy) * float(p >> 24);
                    alpha += w;
                    sum += rgbu(p) * w;
                }
                float outAlpha = floor(alpha + 0.5);
                if (outAlpha <= 0.0) continue;
                return float4(roundc(sum / alpha), outAlpha / 255.0);
            }
            return float4(0.0);
        }

        // かすませる前の地面の色。
        float3 ground(thread const Data& d, float h, float shadeValue, float forest, float water, float reflection) {
            float3 waterColor = blend(rgb(d.I[7]), rgb(d.I[9]), clamp(reflection, 0.0, 1.0));
            if (water >= 1.0) return waterColor;
            int rings = d.I[2];
            int nStops = d.I[4];
            int nOpen = d.I[5];
            int nForest = d.I[6];
            int fStops = FH + 2 * rings;
            int iStops = IH + 2 * rings;
            float3 base;
            if (forest < 0.0) {
                base = elevationColor(d, fStops, iStops, nStops, h);
            } else {
                float3 open = elevationColor(d, fStops + nStops, iStops + nStops, nOpen, h);
                float3 wood = elevationColor(d, fStops + nStops + nOpen, iStops + nStops + nOpen, nForest, h);
                base = blend(open, wood, clamp(forest, 0.0, 1.0));
            }
            float3 lit = roundc(base * (1.0 + (shadeValue - 1.0) * d.F[4]));
            return water > 0.0 ? blend(lit, waterColor, clamp(water, 0.0, 1.0)) : lit;
        }

        // 稜線の線。いちばん下の行は画面で下へ引き伸ばして足もとを塗り、そのとき 1 つ上の行の色も混ざることがあるので、下の 2 行には線を引かない(線のある列だけが縦の筋になるため)。
        float ridgeStrength(float km) {
            float level = km <= 1.0 ? 45.0 :
                km <= 10.0 ? 45.0 - (km - 1.0) * 5.0 / 9.0 :
                km <= 30.0 ? 40.0 - (km - 10.0) * 0.5 :
                km <= 50.0 ? 30.0 - (km - 30.0) * 0.4 :
                km <= 100.0 ? 22.0 - (km - 50.0) * 0.2 :
                km <= 140.0 ? 12.0 - (km - 100.0) * 0.1 : 8.0;
            return floor(level + 0.5) / 45.0;
        }

        void darkenRows(thread const Data& d, device uint* P, int x, int width, int top, int height, float y, bool skyEdge, float km) {
            float strength = ridgeStrength(km);
            float f = clamp(floor((y - float(top)) * 64.0 + 0.5), 0.0, 63.0) / 64.0;
            for (int r = top; r < min(top + 3, height); r++) {
                int i = r * width + x;
                float weight = r == top ? (skyEdge ? 1.0 : 1.0 - f) : (r == top + 1 ? 1.0 : f);
                if (r < height - 2 && weight > 0.0) {
                    float factor = 1.0 - (1.0 - d.F[5]) * weight * strength;
                    P[i] = pack(roundc(rgbu(P[i]) * factor));
                }
                if (skyEdge && r == top) {
                    uint alpha = uint(255.0 * (1.0 - f) + 0.5);
                    P[i] = (P[i] & 0xffffffu) | (alpha << 24);
                }
            }
        }

        kernel void renderPanorama(
            device const int* I [[buffer(0)]],
            device const float* F [[buffer(1)]],
            device const float* H [[buffer(2)]],
            device const uint* C [[buffer(3)]],
            device uint* P [[buffer(4)]],
            constant int& ridgeCount [[buffer(5)]],
            uint gid [[thread_position_in_grid]]
        ) {
            Data d = { I, F, H, C };
            int x = int(gid);
            int width = I[0];
            int height = I[1];
            if (ridgeCount > 0) {
                if (x >= ridgeCount) return;
                float code = F[FH + x];
                uint value = uint(-int(abs(code)));
                value = pack(roundc(rgbu(value) * F[5]));
                if (code < 0.0) value = pack(roundc(rgbu(value) * F[5]));
                P[x] = value;
                return;
            }
            if (x >= width) return;
            float topDeg = F[0];
            float degPerPx = F[1];
            float eyeM = F[2];
            float maxKm = F[3];
            bool hasCover = I[3] != 0;
            // 空は透明にする(TerrainPanorama.sky)。
            for (int y = 0; y < height; y++) P[y * width + x] = 0u;
            float bearing = (F[7] + (float(x) + 0.5) * degPerPx) * M_PI_F / 180.0;
            float se = sin(bearing);
            float ce = cos(bearing);
            int top = height;
            float maxAngle = -1.0e30;
            float lastVisibleKm = 0.0;
            float pendingY = -1.0;
            float pendingKm = 0.0;
            float previousKm = 0.0;
            float previousAngle = -1.0e30;
            float dist = START_KM;
            while (dist <= maxKm) {
                float raw = heightAt(d, dist * se, dist * ce);
                float g = (missing(raw) || raw < 0.0) ? 0.0 : raw;
                float dm = dist * 1000.0;
                float drop = dm * dm / (2.0 * EARTH_RADIUS_M) * (1.0 - REFRACTION);
                float angle = atan2(g - eyeM - drop, dm) * 180.0 / M_PI_F;
                bool ridge = dist - lastVisibleKm > max(RIDGE_MIN_KM, lastVisibleKm * RIDGE_RATIO);
                if (angle >= maxAngle) {
                    int row = int(floor(clamp((topDeg - angle) / degPerPx, -1.0, float(height) + 1.0)));
                    if (top < height && pendingY < 0.0 && ridge) {
                        pendingY = (topDeg - maxAngle) / degPerPx;
                        pendingKm = lastVisibleKm;
                    }
                    if (row < top) {
                        int start = max(row, 0);
                        if (pendingY >= 0.0) {
                            darkenRows(d, P, x, width, top, height, pendingY, false, pendingKm);
                            pendingY = -1.0;
                        }
                        for (int r = start; r < top; r++) {
                            // 1 歩が何行にもなる斜面で同じ色が縦に続いて粗く見えないよう、行ごとの距離を、1 つ手前の点との間で求め、
                            // その地点の色で塗る。
                            float rowKm = dist;
                            float rowDeg = angle;
                            if (previousAngle > -1.0e29 && angle > previousAngle) {
                                rowDeg = clamp(topDeg - (float(r) + 0.5) * degPerPx, previousAngle, angle);
                                rowKm = previousKm + (dist - previousKm) * (rowDeg - previousAngle) / (angle - previousAngle);
                            }
                            float e = rowKm * se;
                            float n = rowKm * ce;
                            float rowRaw = heightAt(d, e, n);
                            float ground0 = missing(rowRaw) ? 0.0 : max(0.0, rowRaw);
                            float forest = hasCover ? coverAt(d, e, n, 0u) : -1.0;
                            float water = 0.0;
                            if (hasCover) {
                                float w = coverAt(d, e, n, 8u);
                                if (w >= 0.0) {
                                    float t = clamp((w - WATER_LOW) / (WATER_HIGH - WATER_LOW), 0.0, 1.0);
                                    water = t * t * (3.0 - 2.0 * t);
                                }
                            }
                            float reflection = MAX_REFLECTION * exp(-max(0.0, -rowDeg) / REFLECTION_DEG);
                            float shadeValue = missing(rowRaw) ? 1.0 : shade(d, e, n);
                            float3 color = ground(d, ground0, shadeValue, forest, water, reflection);
                            if (d.I[10] > 0) {
                                float4 map = textureAt(d, e, n);
                                if (map.a > 0.0) {
                                    float3 lit = roundc(map.rgb * (1.0 + (shadeValue - 1.0) * d.F[6]));
                                    color = blend(color, lit, map.a);
                                }
                            }
                            P[r * width + x] = pack(blend(color, rgb(d.I[8]), 1.0 - exp(-rowKm / HAZE_KM)));
                        }
                        top = start;
                    }
                    maxAngle = angle;
                    lastVisibleKm = dist;
                    if (top == 0) break;
                }
                previousKm = dist;
                previousAngle = angle;
                dist += max(min(MIN_STEP_KM, dist * NEAR_STEP_RATIO), dist * STEP_RATIO);
            }
            if (top >= 1 && top < height) darkenRows(d, P, x, width, top, height, (topDeg - maxAngle) / degPerPx, true, lastVisibleKm);
        }
        """
    }
}
#endif
