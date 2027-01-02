// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if DEBUG || PROMO_EXPORT
import CoreGraphics
import Metal
import simd
import YamamukiCore

/// 空撮の動画(`DroneExport`)と飛行ベンチマーク(`FlightBenchmarkView`)の地形と空を、GPU で 1 コマずつ描く。
/// 眺望(`TerrainPanorama.render`)は 1 か所から見回す絵なので、視点が動く空撮では地形を立体のまま描く。色・陰影・かすみ・稜線の線は眺望に合わせる。
/// 動画では、縦横 2 倍の大きさで描いてから縮め、縁のぎざぎざを消す。ベンチマークでは、画面の画素のまま描く。
final class DroneRenderer {
    struct Failure: Error, CustomStringConvertible { let description: String }

    /// 出す大きさ(画素)と、描く大きさの倍率。倍率が 1 なら、稜線の線を少ない画素から求める軽い仕上げにする。
    private(set) var width = 0
    private(set) var height = 0
    private let oversample: Int
    /// 描く三角形の数。
    var triangles: Int { levels.reduce(0) { $0 + $1.count } / 3 }

    /// 仕上げた画面に重ねる絵。`rect` の単位は画素。`tint` は絵に掛ける、透明度を掛けた色。
    struct Sprite {
        let texture: MTLTexture
        let rect: CGRect
        let tint: SIMD4<Float>
    }

    private struct Level {
        let heights: MTLBuffer
        let covers: MTLBuffer
        let indices: MTLBuffer
        let count: Int
        let samples: Int
        let halfM: Float
        let stepM: Float
    }

    let device: MTLDevice
    private let queue: MTLCommandQueue
    private let terrainPipeline, skyPipeline, finishPipeline, spritePipeline: MTLRenderPipelineState
    private let depthWrite: MTLDepthStencilState
    private let levels: [Level]
    private let lut: MTLTexture
    private let maps: [MTLTexture]
    private let mapHalfM: [Float]
    private var color, distance, depth: MTLTexture!
    private let look = DroneTerrain.Look.view
    private let tone: PanoramaTone
    private let texture: PanoramaTexture?

    /// シェーダーの `Uniforms` と同じ並び。
    private struct Uniforms {
        var viewProjection = simd_float4x4()
        var camera = SIMD4<Float>()
        var forward = SIMD4<Float>()
        /// 画面の端までの傾きを掛けた、右と上の向き。
        var right = SIMD4<Float>()
        var up = SIMD4<Float>()
        var light = SIMD4<Float>()
        var sea = SIMD4<Float>()
        var skyLow = SIMD4<Float>()
        /// w はかすみの距離(m)。
        var haze = SIMD4<Float>()
        var gap = SIMD4<Float>()
        /// w は濃さ。
        var tint = SIMD4<Float>()
        /// 空の色。w は仰角(°)。
        var sky = (SIMD4<Float>(), SIMD4<Float>(), SIMD4<Float>(), SIMD4<Float>())
        var mapHalf = SIMD4<Float>()
        /// 陰影の強さ、地図の陰影の強さ、稜線の線の濃さ、地球の丸みで下がる量(`DroneCamera.dropPerM2`)。
        var strength = SIMD4<Float>()
        /// 空の色の数、地図の枚数、描く大きさの倍率、画面に出すときの稜線の線の太さ(画素)。
        var counts = SIMD4<Float>()
    }

    private static func need<T>(_ value: T?, _ what: String) throws -> T {
        guard let value else { throw Failure(description: "GPU の準備に失敗しました: \(what)") } // 文言チェック対象外
        return value
    }

    init(terrain: DroneTerrain, cover: PanoramaCover?, texture: PanoramaTexture?, tone: PanoramaTone, oversample: Int) throws {
        func need<T>(_ value: T?, _ what: String) throws -> T { try Self.need(value, what) }
        self.oversample = oversample
        self.tone = tone
        self.texture = texture
        let device = try need(MTLCreateSystemDefaultDevice(), "device")
        self.device = device
        queue = try need(device.makeCommandQueue(), "queue")
        let library = try device.makeLibrary(source: Self.shaders, options: nil)
        func pipeline(_ vertex: String, _ fragment: String, targets: [MTLPixelFormat], depth: Bool, blend: Bool = false) throws -> MTLRenderPipelineState {
            let d = MTLRenderPipelineDescriptor()
            d.vertexFunction = library.makeFunction(name: vertex)
            d.fragmentFunction = library.makeFunction(name: fragment)
            for (i, format) in targets.enumerated() { d.colorAttachments[i].pixelFormat = format }
            if depth { d.depthAttachmentPixelFormat = .depth32Float }
            if blend {
                d.colorAttachments[0].isBlendingEnabled = true
                d.colorAttachments[0].destinationRGBBlendFactor = .oneMinusSourceAlpha
                d.colorAttachments[0].destinationAlphaBlendFactor = .oneMinusSourceAlpha
            }
            return try device.makeRenderPipelineState(descriptor: d)
        }
        let scene: [MTLPixelFormat] = [.bgra8Unorm, .r32Float]
        terrainPipeline = try pipeline("terrainVertex", "terrainFragment", targets: scene, depth: true)
        skyPipeline = try pipeline("screenVertex", "skyFragment", targets: scene, depth: true)
        finishPipeline = try pipeline("screenVertex", oversample == 1 ? "liveFragment" : "finishFragment", targets: [.bgra8Unorm], depth: false)
        spritePipeline = try pipeline("spriteVertex", "spriteFragment", targets: [.bgra8Unorm], depth: false, blend: true)
        let d = MTLDepthStencilDescriptor()
        d.depthCompareFunction = .greater
        d.isDepthWriteEnabled = true
        depthWrite = try need(device.makeDepthStencilState(descriptor: d), "depth")

        func buffer<T>(_ values: [T]) throws -> MTLBuffer {
            try need(device.makeBuffer(bytes: values, length: MemoryLayout<T>.stride * values.count), "buffer")
        }
        levels = try terrain.grid.rings.enumerated().map { k, ring in
            let indices = terrain.triangles(k)
            // 地表データが無ければ、森林の濃さが分からない印(最上位のバイト)を入れ、標高だけで塗る。
            let covers = cover.map { DroneTerrain.covers($0, k) } ?? [UInt32](repeating: 255 << 24, count: ring.samples * ring.samples)
            return Level(heights: try buffer(terrain.heights(k)), covers: try buffer(covers), indices: try buffer(indices),
                         count: indices.count, samples: ring.samples, halfM: Float(ring.halfKm * 1000), stepM: Float(ring.stepKm * 1000))
        }

        func target(_ w: Int, _ h: Int, mips: Bool = false) throws -> MTLTexture {
            try need(Self.texture(device, w, h, .bgra8Unorm, usage: .shaderRead, shared: true, mips: mips), "texture")
        }

        func fill(_ texture: MTLTexture, _ pixels: [UInt32], _ w: Int, _ h: Int) {
            pixels.withUnsafeBytes {
                texture.replace(region: MTLRegionMake2D(0, 0, w, h), mipmapLevel: 0, withBytes: $0.baseAddress!, bytesPerRow: w * 4)
            }
        }
        lut = try target(DroneTerrain.Look.lutSize, 3)
        fill(lut, look.colors, DroneTerrain.Look.lutSize, 3)
        let layers = texture?.layers ?? []
        maps = try layers.map { layer in
            let t = try target(layer.size, layer.size, mips: true)
            // 縮めた画像を作るときに、欠けた所の色がにじまないよう、透明度を掛けておく。
            fill(t, layer.pixels.map { p in
                let a = p >> 24
                if a == 255 { return p }
                return a << 24 | ((p >> 16 & 255) * a / 255) << 16 | ((p >> 8 & 255) * a / 255) << 8 | (p & 255) * a / 255
            }, layer.size, layer.size)
            return t
        }
        mapHalfM = layers.map { Float($0.halfKm * 1000) }
        if !maps.isEmpty {
            let commands = try need(queue.makeCommandBuffer(), "mipmap")
            let blit = try need(commands.makeBlitCommandEncoder(), "mipmap")
            for t in maps { blit.generateMipmaps(for: t) }
            blit.endEncoding()
            commands.commit()
            commands.waitUntilCompleted()
        }
    }

    private static func texture(_ device: MTLDevice, _ w: Int, _ h: Int, _ format: MTLPixelFormat, usage: MTLTextureUsage,
                                shared: Bool = false, mips: Bool = false) -> MTLTexture? {
        let d = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: format, width: w, height: h, mipmapped: mips)
        d.usage = usage
        d.storageMode = shared ? .shared : .private
        return device.makeTexture(descriptor: d)
    }

    /// `draw` で描いた、幅 `width`・高さ `height` 画素の絵。座標は左上が原点。
    func image(width: Int, height: Int, draw: (CGContext) -> Void) throws -> MTLTexture {
        let info = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        let cg = try Self.need(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                         space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: info), "sprite")
        cg.translateBy(x: 0, y: CGFloat(height))
        cg.scaleBy(x: 1, y: -1)
        draw(cg)
        let out = try Self.need(Self.texture(device, width, height, .bgra8Unorm, usage: .shaderRead, shared: true), "sprite")
        out.replace(region: MTLRegionMake2D(0, 0, width, height), mipmapLevel: 0, withBytes: try Self.need(cg.data, "sprite"), bytesPerRow: width * 4)
        return out
    }

    /// 出す大きさを変える。描く前に 1 度は呼ぶ。
    func resize(width: Int, height: Int) throws {
        guard width != self.width || height != self.height else { return }
        let w = width * oversample, h = height * oversample
        color = try Self.need(Self.texture(device, w, h, .bgra8Unorm, usage: [.renderTarget, .shaderRead]), "color")
        distance = try Self.need(Self.texture(device, w, h, .r32Float, usage: [.renderTarget, .shaderRead]), "distance")
        depth = try Self.need(Self.texture(device, w, h, .depth32Float, usage: .renderTarget), "depth")
        self.width = width
        self.height = height
    }

    private static func rgb(_ c: UInt32, _ w: Double = 0) -> SIMD4<Float> {
        SIMD4(Float(c >> 16 & 255) / 255, Float(c >> 8 & 255) / 255, Float(c & 255) / 255, Float(w))
    }

    private func uniforms(_ camera: DroneCamera) -> Uniforms {
        var u = Uniforms()
        let a = camera.axes
        func f(_ v: SIMD3<Double>, _ w: Double = 0) -> SIMD4<Float> { SIMD4(Float(v.x), Float(v.y), Float(v.z), Float(w)) }
        let tanX = tan(camera.fovDeg * .pi / 360), tanY = tanX * Double(height) / Double(width)
        // 奥行きは、遠くまで細かさを保てるよう、近いほど大きい値(1〜0)にする。近い側は 1m。
        let rows = [f(a.right / tanX), f(a.up / tanY), SIMD4<Float>(0, 0, 0, 1), f(a.forward)]
        u.viewProjection = simd_float4x4(rows: rows)
        u.camera = f(SIMD3(camera.east, camera.north, camera.altitudeM))
        u.forward = f(a.forward)
        u.right = f(a.right * tanX)
        u.up = f(a.up * tanY)
        u.light = f(look.light)
        u.sea = Self.rgb(look.sea)
        u.skyLow = Self.rgb(look.sky)
        u.haze = Self.rgb(look.haze, look.hazeKm * 1000)
        u.gap = Self.rgb(look.gap)
        u.tint = Self.rgb(tone.groundTint, tone.groundTintAlpha)
        let stops = tone.skyStops.map { Self.rgb($0.rgb, $0.elevationDeg) }
        func stop(_ i: Int) -> SIMD4<Float> { stops[min(i, stops.count - 1)] }
        u.sky = (stop(0), stop(1), stop(2), stop(3))
        func half(_ i: Int) -> Float { i < mapHalfM.count ? mapHalfM[i] : 0 }
        u.mapHalf = SIMD4(half(0), half(1), half(2), half(3))
        u.strength = SIMD4(Float(look.shadeStrength), Float(texture?.shadeStrength ?? 0), Float(texture?.ridgeShade ?? look.ridgeShade),
                           Float(DroneCamera.dropPerM2))
        u.counts = SIMD4(Float(min(stops.count, 4)), Float(maps.count), Float(oversample), Float(max(1, min(width, height) / 600)))
        return u
    }

    /// 1 コマを描く命令。呼ぶ側で `commit` する。
    func makeCommands() throws -> MTLCommandBuffer {
        guard let commands = queue.makeCommandBuffer() else { throw Failure(description: "GPU で描けません") } // 文言チェック対象外
        return commands
    }

    /// 動画の 1 コマを、画像にする。
    func render(_ camera: DroneCamera) throws -> CGImage {
        let output = try Self.need(Self.texture(device, width, height, .bgra8Unorm, usage: .renderTarget, shared: true), "output")
        let commands = try makeCommands()
        try drawScene(camera, commands)
        try finish(camera, commands, to: output)
        commands.commit()
        commands.waitUntilCompleted()
        if let error = commands.error { throw error }
        var data = Data(count: width * height * 4)
        data.withUnsafeMutableBytes {
            output.getBytes($0.baseAddress!, bytesPerRow: width * 4, from: MTLRegionMake2D(0, 0, width, height), mipmapLevel: 0)
        }
        let info = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue
        guard let provider = CGDataProvider(data: data as CFData), let image = CGImage(
            width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGBitmapInfo(rawValue: info),
            provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent) else {
            throw Failure(description: "画像を作れません") // 文言チェック対象外
        }
        return image
    }

    /// 地形と空を描く。
    func drawScene(_ camera: DroneCamera, _ commands: MTLCommandBuffer) throws {
        var u = uniforms(camera)
        let size = MemoryLayout<Uniforms>.stride
        let pass = MTLRenderPassDescriptor()
        for (i, t) in [color, distance].enumerated() {
            pass.colorAttachments[i].texture = t
            pass.colorAttachments[i].loadAction = .dontCare
            pass.colorAttachments[i].storeAction = .store
        }
        pass.depthAttachment.texture = depth
        pass.depthAttachment.loadAction = .clear
        pass.depthAttachment.clearDepth = 0
        pass.depthAttachment.storeAction = .dontCare
        guard let scene = commands.makeRenderCommandEncoder(descriptor: pass) else {
            throw Failure(description: "GPU で描けません") // 文言チェック対象外
        }
        scene.setRenderPipelineState(skyPipeline)
        scene.setVertexBytes(&u, length: size, index: 0)
        scene.setFragmentBytes(&u, length: size, index: 0)
        scene.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        scene.setRenderPipelineState(terrainPipeline)
        scene.setDepthStencilState(depthWrite)
        scene.setFragmentTexture(lut, index: 0)
        for i in 0..<4 { scene.setFragmentTexture(i < maps.count ? maps[i] : lut, index: i + 1) }
        for level in levels {
            var grid = SIMD4<Float>(level.halfM, level.stepM, Float(level.samples), 0)
            scene.setVertexBuffer(level.heights, offset: 0, index: 1)
            scene.setVertexBuffer(level.covers, offset: 0, index: 2)
            scene.setVertexBytes(&grid, length: 16, index: 3)
            scene.drawIndexedPrimitives(type: .triangle, indexCount: level.count, indexType: .uint32, indexBuffer: level.indices, indexBufferOffset: 0)
        }
        scene.endEncoding()
    }

    /// 描いた地形に稜線の線を引いて `output` に写し、`sprites` を順に重ねる。
    func finish(_ camera: DroneCamera, _ commands: MTLCommandBuffer, to output: MTLTexture, sprites: [Sprite] = []) throws {
        var u = uniforms(camera)
        let size = MemoryLayout<Uniforms>.stride
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = output
        pass.colorAttachments[0].loadAction = .dontCare
        pass.colorAttachments[0].storeAction = .store
        guard let last = commands.makeRenderCommandEncoder(descriptor: pass) else {
            throw Failure(description: "GPU で描けません") // 文言チェック対象外
        }
        last.setRenderPipelineState(finishPipeline)
        last.setVertexBytes(&u, length: size, index: 0)
        last.setFragmentBytes(&u, length: size, index: 0)
        last.setFragmentTexture(color, index: 0)
        last.setFragmentTexture(distance, index: 1)
        last.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if !sprites.isEmpty { last.setRenderPipelineState(spritePipeline) }
        for s in sprites {
            let w = Double(width), h = Double(height)
            var values = [SIMD4<Float>(Float(s.rect.minX / w * 2 - 1), Float(1 - s.rect.minY / h * 2),
                                       Float(s.rect.maxX / w * 2 - 1), Float(1 - s.rect.maxY / h * 2)), s.tint]
            last.setVertexBytes(&values, length: 32, index: 0)
            last.setFragmentTexture(s.texture, index: 0)
            last.drawPrimitives(type: .triangleStrip, vertexStart: 0, vertexCount: 4)
        }
        last.endEncoding()
    }

    // `.metal` のファイルにすると配布版にも入るので、文字列で持ち、使うときにだけコンパイルする。
    private static let shaders = """
    #include <metal_stdlib>
    using namespace metal;

    struct Uniforms {
        float4x4 viewProjection;
        float4 camera, forward, right, up, light, sea, skyLow, haze, gap, tint;
        float4 sky[4];
        float4 mapHalf, strength, counts;
    };

    struct Scene {
        float4 color [[color(0)]];
        float distance [[color(1)]];
    };

    struct Screen {
        float4 position [[position]];
        float2 at;
    };

    vertex Screen screenVertex(uint id [[vertex_id]]) {
        float2 p = float2(id == 1 ? 3 : -1, id == 2 ? 3 : -1);
        return { float4(p, 0, 1), p };
    }

    // 空。地平線より下は、いちばん低い所の色にする。
    fragment Scene skyFragment(Screen in [[stage_in]], constant Uniforms &u [[buffer(0)]]) {
        float3 ray = u.forward.xyz + u.right.xyz * in.at.x + u.up.xyz * in.at.y;
        float angle = atan2(ray.z, length(ray.xy)) * 180 / M_PI_F;
        float3 c = u.sky[0].rgb;
        for (int i = 1; i < int(u.counts.x); i++) {
            c = mix(c, u.sky[i].rgb, saturate((angle - u.sky[i - 1].w) / (u.sky[i].w - u.sky[i - 1].w)));
        }
        return { float4(c, 1), 1e9 };
    }

    struct Sprite {
        float4 position [[position]];
        float2 at;
        float4 tint;
    };

    // 重ねる絵。values は、左・上・右・下と、掛ける色。
    vertex Sprite spriteVertex(uint id [[vertex_id]], constant float4 *values [[buffer(0)]]) {
        float2 at = float2(id & 1, id >> 1);
        return { float4(mix(values[0].xy, values[0].zw, at), 0, 1), at, values[1] };
    }

    fragment float4 spriteFragment(Sprite in [[stage_in]], texture2d<float> image [[texture(0)]]) {
        constexpr sampler smooth(filter::linear, address::clamp_to_edge);
        return image.sample(smooth, in.at) * in.tint;
    }

    struct Ground {
        float4 position [[position]];
        float3 ray;
        float2 at;
        float2 slope;
        float height;
        float4 cover;
    };

    vertex Ground terrainVertex(uint id [[vertex_id]], constant Uniforms &u [[buffer(0)]], const device float *heights [[buffer(1)]],
                                const device uchar4 *covers [[buffer(2)]], constant float4 &grid [[buffer(3)]]) {
        uint n = uint(grid.z);
        uint a = id % n, b = id / n;
        float step = grid.y;
        Ground out;
        out.at = float2(float(a) * step - grid.x, grid.x - float(b) * step);
        out.height = heights[id];
        uint l = a == 0 ? a : a - 1, r = min(a + 1, n - 1), t = b == 0 ? b : b - 1, d = min(b + 1, n - 1);
        out.slope = float2((heights[b * n + r] - heights[b * n + l]) / (float(r - l) * step),
                           (heights[t * n + a] - heights[d * n + a]) / (float(d - t) * step));
        out.cover = float4(covers[id]) / 255;
        float2 flat = out.at - u.camera.xy;
        out.ray = float3(flat, out.height - u.camera.z - dot(flat, flat) * u.strength.w);
        out.position = u.viewProjection * float4(out.ray, 1);
        return out;
    }

    fragment Scene terrainFragment(Ground in [[stage_in]], constant Uniforms &u [[buffer(0)]], texture2d<float> lut [[texture(0)]],
                                   array<texture2d<float>, 4> maps [[texture(1)]]) {
        constexpr sampler smooth(filter::linear, address::clamp_to_edge);
        constexpr sampler fine(filter::linear, mip_filter::linear, address::clamp_to_edge, max_anisotropy(8));
        float d = length(in.ray);
        // 陰影。平らな所で 1。
        float lambert = dot(float3(-in.slope, 1), u.light.xyz) / sqrt(dot(in.slope, in.slope) + 1);
        float shade = min(lambert / u.light.z, 1.6);
        // 眺望では日陰を一様な暗さにするが、近くを飛ぶと山の形が消えて見えるので、日陰の中にも傾きの差を残す。
        if (shade < 0.3) shade = 0.3 * exp((shade - 0.3) / 0.6);
        float x = clamp(in.height / \(DroneTerrain.Look.lutStepM) + 0.5, 0.5, \(DroneTerrain.Look.lutSize).0 - 0.5) / \(DroneTerrain.Look.lutSize).0;
        float3 base = in.cover.w > 0.5 ? lut.sample(smooth, float2(x, 0.5 / 3)).rgb
            : mix(lut.sample(smooth, float2(x, 1.5 / 3)).rgb, lut.sample(smooth, float2(x, 2.5 / 3)).rgb, in.cover.x);
        float lit = 1 + (shade - 1) * u.strength.x;
        float angle = atan2(in.ray.z, length(in.ray.xy)) * 180 / M_PI_F;
        float3 water = mix(u.sea.rgb, u.skyLow.rgb, 0.5 * exp(-max(0.0, -angle) / 2));
        float3 c = mix(saturate(base * lit), water, smoothstep(\(PanoramaCover.waterLow), \(PanoramaCover.waterHigh), in.cover.y));
        c = mix(c, saturate(u.gap.rgb * lit), in.cover.z);
        // 地図。細かい段で欠けた所は、次の段で補う。
        float2 dx = dfdx(in.at), dy = dfdy(in.at);
        float left = 1;
        float3 map = 0;
        for (int i = 0; i < int(u.counts.y) && left > 0.004; i++) {
            float half_ = u.mapHalf[i];
            float edge = max(abs(in.at.x), abs(in.at.y)) / half_;
            if (edge >= 1) continue;
            float2 scale = float2(1, -1) / (2 * half_);
            float4 m = maps[i].sample(fine, in.at * scale + 0.5, gradient2d(dx * scale, dy * scale));
            m *= left * saturate((1 - edge) * 12);
            map += m.rgb;
            left -= m.a;
        }
        c = c * left + saturate(map * (1 + (shade - 1) * u.strength.y));
        c = mix(c, u.haze.rgb, 1 - exp(-d / u.haze.w));
        return { float4(mix(c, u.tint.rgb, u.tint.a), 1), d };
    }

    // 稜線の線の濃さ(手前で 1)。眺望の TerrainPanorama.ridgeOpacity と同じ。
    static float ridgeLevel(float km) {
        float v = km <= 1 ? 45 : km <= 10 ? 45 - (km - 1) * 5 / 9 : km <= 30 ? 40 - (km - 10) / 2 : km <= 50 ? 30 - (km - 30) * 0.4
            : km <= 100 ? 22 - (km - 50) * 0.2 : km <= 140 ? 12 - (km - 100) * 0.1 : 8;
        return v / 45;
    }

    // 奥の地面や空との距離が大きく離れている縁に、手前の側だけ線を引き、縦横半分に縮める。
    fragment float4 finishFragment(Screen in [[stage_in]], constant Uniforms &u [[buffer(0)]], texture2d<float> color [[texture(0)]],
                                   texture2d<float> distance [[texture(1)]]) {
        int k = int(u.counts.z);
        int2 origin = int2(in.position.xy) * k;
        int2 limit = int2(distance.get_width(), distance.get_height()) - 1;
        float3 sum = 0;
        for (int y = 0; y < k; y++) {
            for (int x = 0; x < k; x++) {
                int2 p = origin + int2(x, y);
                float3 c = color.read(uint2(p)).rgb;
                float d = distance.read(uint2(p)).r;
                float line = 0;
                if (d < 1e8) {
                    for (int i = 0; i < 8; i++) {
                        float2 way = float2(cos(float(i) * M_PI_F / 4), sin(float(i) * M_PI_F / 4));
                        for (int s = 1; s <= 2; s++) {
                            int2 o = int2(round(way * float(s) * 2.5));
                            float far = distance.read(uint2(clamp(p + o, int2(0), limit))).r;
                            float back = distance.read(uint2(clamp(p - o, int2(0), limit))).r;
                            // 斜面をかすめて見る所では、隣の画素でも距離が離れるので、反対側の変わり方を差し引く。
                            if (far - d - 3 * max(0.0, d - back) > max(80.0, d * 0.03)) line = max(line, s == 1 ? 1.0 : 0.6);
                        }
                    }
                }
                sum += c * (1 - (1 - u.strength.z) * ridgeLevel(d / 1000) * line);
            }
        }
        return float4(sum / float(k * k), 1);
    }

    static bool isEdge(float d, float far, float back) {
        return far - d - 3 * max(0.0, d - back) > max(80.0, d * 0.03);
    }

    // 画面に出すときの仕上げ。上下左右の画素だけから線を求める。Android の BenchmarkRenderer と同じ。
    fragment float4 liveFragment(Screen in [[stage_in]], constant Uniforms &u [[buffer(0)]], texture2d<float> color [[texture(0)]],
                                 texture2d<float> distance [[texture(1)]]) {
        int2 p = int2(in.position.xy);
        int2 limit = int2(distance.get_width(), distance.get_height()) - 1;
        int w = int(u.counts.w);
        float3 c = color.read(uint2(p)).rgb;
        float d = distance.read(uint2(p)).r;
        if (d < 1e8) {
            float l = distance.read(uint2(clamp(p - int2(w, 0), int2(0), limit))).r;
            float r = distance.read(uint2(clamp(p + int2(w, 0), int2(0), limit))).r;
            float t = distance.read(uint2(clamp(p - int2(0, w), int2(0), limit))).r;
            float b = distance.read(uint2(clamp(p + int2(0, w), int2(0), limit))).r;
            if (isEdge(d, l, r) || isEdge(d, r, l) || isEdge(d, t, b) || isEdge(d, b, t)) c *= 1 - (1 - u.strength.z) * ridgeLevel(d / 1000);
        }
        return float4(c, 1);
    }
    """
}
#endif
