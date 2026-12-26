// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import os
import SwiftUI
import YamamukiCore

/// 方位盤の背景に貼る地表の画像と、その範囲。
struct SurfaceLayerImage {
    let image: Image?
    var gpu: SurfaceRaster.GpuInput? = nil
    let frame: SurfaceFrame
    let complete: Bool
    var pixels = SurfaceRaster.size
}

struct SurfaceLayers {
    let detail: SurfaceLayerImage?
    let preview: SurfaceLayerImage?
    let motion: SurfaceLayerImage?
    let fallback: SurfaceLayerImage?
}

/// 方位盤に貼る地表の画像を作ったもの。`complete` が false なら、通信に失敗して取れなかったタイルがあり、その場所は透明。
private struct RenderedSurface {
    let image: CGImage?
    var gpu: SurfaceRaster.GpuInput? = nil
    let complete: Bool
    var deferred = false
}

/// 方位盤に貼る地表の画像を作るもの。地表データ(`FileSurfaceRenderer`)と、通信して取る地図(`OnlineSurfaceRenderer`)がある。
/// 地形データは方位盤の代わりに眺望に使う(`PanoramaModel`)。
private protocol SurfaceRenderer: Actor {
    func preview(_ frame: SurfaceFrame, size: Int, deferFine: Bool) async -> RenderedSurface?

    /// `frame` の画像を作る。作れなければ nil。
    func render(_ frame: SurfaceFrame) async -> RenderedSurface?
    func motion(_ frame: SurfaceFrame) async -> SurfaceRaster.GpuInput?
}

/// 0xAARRGGBB(透明度を掛けていない色)の画素を、一辺 `size` の CGImage にする。
private func makeImage(_ pixels: [UInt32], size: Int) -> CGImage? {
    var pixels = pixels
    // CGImage は色に透明度を掛けた形で持つ。
    for index in pixels.indices {
        let pixel = pixels[index]
        let alpha = pixel >> 24
        if alpha == 255 { continue }
        let r = (pixel >> 16 & 0xFF) * alpha / 255
        let g = (pixel >> 8 & 0xFF) * alpha / 255
        let b = (pixel & 0xFF) * alpha / 255
        pixels[index] = alpha << 24 | r << 16 | g << 8 | b
    }
    let data = pixels.withUnsafeBufferPointer { Data(buffer: $0) }
    guard let provider = CGDataProvider(data: data as CFData) else { return nil }
    // 0xAARRGGBB を下位のバイトから並べると、青・緑・赤・透明度の順になる。
    let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
    return CGImage(
        width: size, height: size, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: size * 4,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: bitmapInfo),
        provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent
    )
}

/// 地表データの SQLite から、方位盤に貼る画像を作る。SQLite は最初に画像を作るときに開く。
/// 作るのは重い(タイルの復号と並べ直し)ので、画面を描くスレッドとは別のところで、1 つずつ順に行う。
private actor FileSurfaceRenderer: SurfaceRenderer {
    private let file: URL
    private let datasetId: String
    private let hillshade: Bool
    private var source: SurfaceTileSource?
    private let decoded = SurfaceTileCache<SurfaceRaster.TileLayers>()
    private let useGpu: Bool

    init(file: URL, datasetId: String, hillshade: Bool, useGpu: Bool) {
        self.useGpu = useGpu
        self.file = file
        self.datasetId = datasetId
        self.hillshade = hillshade
    }

    func render(_ frame: SurfaceFrame) async -> RenderedSurface? {
        make(frame, size: SurfaceRaster.size)
    }

    func preview(_ frame: SurfaceFrame, size: Int, deferFine: Bool) async -> RenderedSurface? {
        make(frame, size: size)
    }

    func motion(_ frame: SurfaceFrame) async -> SurfaceRaster.GpuInput? {
        guard useGpu else { return nil }
        return make(frame, size: SurfaceRaster.size, moving: true)?.gpu
    }

    private func make(_ frame: SurfaceFrame, size: Int, moving: Bool = false) -> RenderedSurface? {
        if source == nil { source = SurfaceTileSource(file: file, datasetId: datasetId) }
        let preview = size != SurfaceRaster.size
        guard let source, let level = SurfaceRaster.chooseLevel(source.levels, frame: frame, size: size) else { return nil }
        let shade = hillshade ? source.shade : nil
        var missing = Set<SurfaceTile>()
        func load(_ tile: SurfaceTile) -> SurfaceRaster.TileLayers? {
            SurfaceRaster.tileWithParents(tile, level: level, levels: source.levels) { key, zoom in
                guard !Task.isCancelled, !missing.contains(key) else { return nil }
                let coarse = preview || zoom.z < level.z
                if let hit = decoded.get(key, coarse: coarse) { return hit }
                guard let layers = source.tile(key, level: zoom, hillshade: hillshade) else {
                    missing.insert(key)
                    return nil
                }
                let bytes = (layers.forest?.count ?? 0) + (layers.hillshade?.count ?? 0) + (layers.water?.count ?? 0)
                decoded.put(key, value: layers, bytes: bytes, coarse: coarse)
                return layers
            }
        }
        if moving {
            guard let input = SurfaceRaster.gpuInput(frame, level: level, shade: shade, layers: load) else { return nil }
            return RenderedSurface(image: nil, gpu: input, complete: true)
        }
        guard !Task.isCancelled, let pixels = try? SurfaceRaster.render(
            frame, level: level, palette: .dial, shade: shade, size: size, sharpen: !preview,
            checkCancellation: { try Task.checkCancellation() },
            tile: { load($0) }
        ), let image = makeImage(pixels, size: size) else { return nil }
        return RenderedSurface(image: image, complete: true)
    }
}

/// 通信して取る地図(地理院タイル)から、方位盤に貼る画像を作る。画像の範囲にかかるタイルをまとめて取り、並べ直す。
/// 取ったタイルは `client` がメモリにだけ覚え、ファイルには保存しない。通信できなければ画像を作らない。
private actor OnlineSurfaceRenderer: SurfaceRenderer {
    private let client: OnlineSurfaceClient
    private let surface: OnlineSurface

    private let useGpu: Bool

    private let onTile: @Sendable () -> Void
    private struct Decoded {
        let data: Data
        let pixels: [UInt32]
    }

    private let decoded = SurfaceTileCache<Decoded>()

    private func decode(_ tile: SurfaceTile, _ data: Data?, coarse: Bool) -> [UInt32]? {
        let hit = decoded.get(tile, coarse: coarse)
        guard let data else { return hit?.pixels }
        if let hit, hit.data == data { return hit.pixels }
        guard let pixels = decodeOnlineTile(data) else { return nil }
        decoded.put(tile, value: Decoded(data: data, pixels: pixels), bytes: data.count + pixels.count * 4, coarse: coarse)
        return pixels
    }

    func preview(_ frame: SurfaceFrame, size: Int, deferFine: Bool) async -> RenderedSurface? {
        guard let lod = SurfaceRaster.PreviewLod(frame, surface: surface, size: size) else { return nil }
        let tiles = await client.cachedTiles(surface, tiles: lod.candidates)
        // 圧縮データが通信側のキャッシュから消えた後も、復号済みのタイルは使える。
        let available = lod.candidates.filter { tiles[$0] != nil || decoded.contains($0) }
        // 詳細の段しかなければ、間引かず元の画素から直接補間する。
        let mixed = available.contains { $0.z < lod.level.z }
        let level = mixed ? lod.level : SurfaceLevel(z: lod.level.z, tilePixels: OnlineSurface.tilePixels)
        // 中央を粗いタイルで表示できるなら、周辺の細かいタイルの復号は次回に回す。
        let quick = deferFine && available.contains {
            $0.z < level.z && $0 == SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, z: $0.z)
        }
        var deferred = false
        func load(_ tile: SurfaceTile) -> [UInt32]? {
            if quick && tile.z == level.z && tiles[tile] != nil && !decoded.contains(tile) {
                deferred = true
                return nil
            }
            return decode(tile, tiles[tile], coarse: tile.z < level.z)
        }
        guard !available.isEmpty, !Task.isCancelled, let pixels = try? SurfaceRaster.renderImage(
            frame, level: level, size: size, checkCancellation: { try Task.checkCancellation() },
            tile: { tile in
                mixed ? lod.pixels(tile, read: load) : load(tile)
            }
        ), let image = makeImage(pixels, size: size) else { return nil }
        return RenderedSurface(image: image, complete: false, deferred: deferred)
    }

    init(client: OnlineSurfaceClient, surface: OnlineSurface, useGpu: Bool, onTile: @escaping @Sendable () -> Void) {
        self.onTile = onTile
        self.useGpu = useGpu
        self.client = client
        self.surface = surface
    }

    // 操作中は手元のタイルだけを使う。
    func motion(_ frame: SurfaceFrame) async -> SurfaceRaster.GpuInput? {
        guard useGpu, let level = SurfaceRaster.chooseLevel(surface.levels, frame: frame, size: SurfaceRaster.size) else { return nil }
        let keys = SurfaceRaster.detailTiles(frame, level: level)
        let tiles = await client.cachedTiles(surface, tiles: keys)
        guard keys.allSatisfy({ tiles[$0] != nil || decoded.contains($0) }) else { return nil }
        var missing = false
        let input = SurfaceRaster.gpuInput(frame, level: level, online: surface, image: { tile in
            let pixels = decode(tile, tiles[tile], coarse: false)
            if pixels == nil { missing = true }
            return pixels
        })
        return missing ? nil : input
    }

    func render(_ frame: SurfaceFrame) async -> RenderedSurface? {
        let size = SurfaceRaster.size
        guard let level = SurfaceRaster.chooseLevel(surface.levels, frame: frame, size: size),
              let fetched = try? await client.fetch(surface, tiles: SurfaceRaster.detailTiles(frame, level: level), onTile: onTile)
        else { return nil }
        // 1 枚も取れなかった(圏外など)ときは、前の画像を残す。
        if fetched.tiles.isEmpty && fetched.failed > 0 { return nil }
        func load(_ tile: SurfaceTile) -> [UInt32]? {
            fetched.tiles[tile].flatMap { decode(tile, $0, coarse: false) }
        }
        guard !Task.isCancelled, let pixels = try? SurfaceRaster.renderImage(
            frame, level: level, size: size, checkCancellation: { try Task.checkCancellation() },
            tile: { load($0) }
        ), let image = makeImage(pixels, size: size) else { return nil }
        return RenderedSurface(image: image, complete: fetched.failed == 0)
    }
}

/// 通信して取る地図のタイルの画像(PNG か JPEG)を、透明度を掛けていない 0xAARRGGBB の画素にする。読めない、大きさが違うときは nil。
func decodeOnlineTile(_ data: Data) -> [UInt32]? {
    let tilePixels = OnlineSurface.tilePixels
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          let image = CGImageSourceCreateImageAtIndex(source, 0, nil),
          image.width == tilePixels, image.height == tilePixels
    else { return nil }
    var pixels = [UInt32](repeating: 0, count: tilePixels * tilePixels)
    let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
    let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
        guard let context = CGContext(
            data: buffer.baseAddress, width: tilePixels, height: tilePixels, bitsPerComponent: 8, bytesPerRow: tilePixels * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: bitmapInfo
        ) else { return false }
        context.draw(image, in: CGRect(x: 0, y: 0, width: tilePixels, height: tilePixels))
        return true
    }
    guard drawn else { return nil }
    // CGContext は色に透明度を掛けた形で描くので、掛けない形に戻す。
    for index in pixels.indices {
        let pixel = pixels[index]
        let alpha = pixel >> 24
        if alpha == 255 { continue }
        if alpha == 0 {
            pixels[index] = 0
            continue
        }
        let r = min((pixel >> 16 & 0xFF) * 255 / alpha, 255)
        let g = min((pixel >> 8 & 0xFF) * 255 / alpha, 255)
        let b = min((pixel & 0xFF) * 255 / alpha, 255)
        pixels[index] = alpha << 24 | r << 16 | g << 8 | b
    }
    return pixels
}

/// 方位盤の背景に貼る地表の画像を持つ。画面の基準の位置と表示範囲に合わせて作り、大きく動かしたり拡縮したりしたときだけ作り直す。
/// 通信に失敗して作れなかった、または欠けた画像は、しばらくしてから作り直す。通信できないあいだは、できるようになるまで待つ。
@MainActor
final class SurfaceLayerModel: ObservableObject {
    /// 貼る画像。地表を表示しないあいだと、最初の画像ができるまでは nil。
    @Published var gpuFailed = false
    @Published private var detail: SurfaceLayerImage?
    @Published private var preview: SurfaceLayerImage?
    @Published private var moving: SurfaceLayerImage?
    @Published private var target: SurfaceFrame?
    @Published private var settledRange: Double?
    var image: SurfaceLayers? {
        // GPU の準備が遅れて完了しても、同じ位置の完成画像を上書きしない。
        // 準備中やタイル不足で古い GPU 画像が残っていても、範囲外では広域画像を使う。
        var fallback = detail
        if let old = detail, old.frame != target, let preview, preview.complete,
           let view = latest, let lat = view.centerLat, let lon = view.centerLon,
           SurfaceRaster.finerPreview(old.frame, preview.frame, preview.pixels, lat, lon, view.rangeKm) {
            fallback = nil
        }
        var visible = fallback
        let zooming = settledRange != latest?.rangeKm || (fallback != nil && fallback?.frame.radiusKm != target?.radiusKm)
        if let moving, let view = latest, detail?.frame != target || settledRange != view.rangeKm,
           let lat = view.centerLat, let lon = view.centerLon,
           SurfaceRaster.canReuseMotion(moving.frame, lat, lon, view.rangeKm, zooming: zooming),
           zooming || !SurfaceRaster.needsRender(moving.frame, centerLat: lat, centerLon: lon, rangeKm: view.rangeKm) ||
            SurfaceRaster.needsRender(fallback?.frame, centerLat: lat, centerLon: lon, rangeKm: view.rangeKm) {
            visible = moving
        }
        guard visible != nil || preview != nil else { return nil }
        return SurfaceLayers(detail: visible, preview: preview, motion: moving, fallback: fallback)
    }

    private var latest: Request?
    private var tileTask: Task<Void, Never>?
    private var previousRange = Double.greatestFiniteMagnitude

    func stopTiles() {
        tileTask?.cancel()
        tileTask = nil
        previousRange = Double.greatestFiniteMagnitude
        moving = nil
    }

    // 移動のたびに処理を中断せず、準備が終わったら最新の位置に追いつく。
    private func prepareTiles(_ source: any SurfaceRenderer) {
        guard tileTask == nil else { return }
        tileTask = Task { [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.tileTask = nil } }
            while !Task.isCancelled, let view = self.latest, let lat = view.centerLat, let lon = view.centerLon {
                // 端末内の地図を急に縮小するときだけ、少し先の倍率でタイルを用意する。
                let local = source is FileSurfaceRenderer
                let fast = local && view.rangeKm > self.previousRange * 1.03
                self.previousRange = view.rangeKm
                let range = fast ? view.rangeKm * 1.5 : view.rangeKm
                guard SurfaceRaster.needsRender(self.moving?.frame, centerLat: lat, centerLon: lon, rangeKm: range, prefetch: true) else { return }
                let radius = local && !fast ? SurfaceRaster.motionRadiusKm(self.moving?.frame, range) : SurfaceRaster.radiusKm(range)
                let frame = SurfaceFrame(centerLat: lat, centerLon: lon, radiusKm: radius)
                guard let input = await source.motion(frame), !Task.isCancelled else { return }
                self.moving = SurfaceLayerImage(image: nil, gpu: input, frame: frame, complete: true)
                if self.latest == view { return }
            }
        }
    }

    private var previewTask: Task<Void, Never>?
    private var pending = false
    private var refresh = false

    func stopPreview() {
        previewTask?.cancel()
        previewTask = nil
        latest = nil
        pending = false
        refresh = false
    }

    // 移動中も作成中の画像は仕上げ、次は最新の位置で作る。
    private func requestPreview(newTile: Bool = false) {
        guard latest != nil else { return }
        pending = true
        refresh = refresh || newTile
        guard previewTask == nil else { return }
        previewTask = Task { [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.previewTask = nil } }
            while self.pending && !Task.isCancelled {
                self.pending = false
                guard let view = self.latest, let lat = view.centerLat, let lon = view.centerLon,
                      let source = self.substituted ? self.substituteRenderer : self.renderer else { return }
                let force = self.refresh && !self.substituted && (self.detail?.complete != true ||
                    SurfaceRaster.needsRender(self.detail?.frame, centerLat: lat, centerLon: lon, rangeKm: view.rangeKm))
                self.refresh = false
                guard let frame = SurfaceRaster.previewFrame(force ? nil : self.preview?.frame,
                                                            lat: lat, lon: lon, rangeKm: view.rangeKm) else { return }
                let size = SurfaceRaster.previewSizeForMove(force ? nil : self.preview?.frame, next: frame)
                if let made = await source.preview(frame, size: size, deferFine: !force), !Task.isCancelled {
                    self.preview = SurfaceLayerImage(image: made.image.map { Image(decorative: $0, scale: 1) }, gpu: made.gpu, frame: frame, complete: made.complete, pixels: size)
                    if made.deferred {
                        try? await Task.sleep(nanoseconds: 150_000_000)
                        guard !Task.isCancelled, let latest = self.latest, let lat = latest.centerLat, let lon = latest.centerLon else { return }
                        if self.refresh || SurfaceRaster.previewFrame(frame, lat: lat, lon: lon, rangeKm: latest.rangeKm) != nil { continue }
                        if let filled = await source.preview(frame, size: size, deferFine: false), !Task.isCancelled {
                            self.preview = SurfaceLayerImage(image: filled.image.map { Image(decorative: $0, scale: 1) }, gpu: filled.gpu, frame: frame, complete: filled.complete, pixels: size)
                        }
                    }
                }
                try? await Task.sleep(nanoseconds: 150_000_000)
            }
        }
    }

    /// 地表を表示している(設定がオンで、通信して取る地図を選んでいるか、その地表データを取得済み)。出典を添える。
    @Published private(set) var shown = false
    /// 通信して取る地図を表示している。出典を地理院タイルにする。
    @Published private(set) var online = false
    /// 地形データの眺望を出している。出典を地理院タイルの加工にする。
    @Published private(set) var terrain = false

    /// 画像を作るのに要る、今の画面の状態。
    struct Request: Equatable {
        /// 表示する地表データのファイルと、SQLite の中のデータセットの ID、版。表示しないときは nil。
        var file: URL?
        var datasetId: String?
        var version: String?
        /// 地表データの代わりに表示する、通信して取る地図。圏外で描けなくなったら `file` の地表データに替える。
        var online: OnlineSurface?
        /// 地図のタイルを取りに行ける(圏外でなく、Wi-Fi 接続時だけ取る設定に止められてもいない)。地図でなければ true。
        var connected = true
        var centerLat: Double?
        var centerLon: Double?
        var rangeKm: Double
        /// 陰影も重ねる。
        var hillshade = false
        /// 表示するデータが地形データ(`SurfaceKind.terrain`)。
        var terrain = false
        var useGpu = false
    }

    private var renderer: (any SurfaceRenderer)?
    /// 圏外で地図を描けないときに、代わりの画像を作るもの(取得済みの地表データ)。
    private var substituteRenderer: (any SurfaceRenderer)?
    /// 今の画像は、地図の代わりに地表データで作った。つながったら地図で作り直す。
    private var substituted = false
    /// 今、地図のタイルを取りに行けるか。画像を作っているあいだに変わることがある。
    private var connected = true
    private var rendererKey: [String?] = []
    /// 通信に失敗して作れなかった、または欠けた画像になった。しばらくしてから作り直す。
    private var retryNeeded = false
    /// 通信できるときに、最後に作ろうとした時刻。通信できるようになった直後は、待たずに作り直す。
    private var lastAttempt: Date?
    private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "SurfaceLayer")

    /// 詳細画像は拡縮や移動が落ち着いてから作る。
    private static let localRenderDelay = 0.1
    private static let onlineRenderDelay = 0.2
    /// 通信に失敗したときに、作り直すまで待つ時間(秒)。
    private static let retryDelay = 10.0

    /// 画面の状態が変わるたびに呼ぶ。端末内の GPU 用タイルは待たずに準備する。
    /// - Parameter onlineClient: 通信して取る地図のタイルを取るもの。
    func update(_ request: Request, onlineClient: OnlineSurfaceClient) async {
        let key = [
            request.online?.id, request.file?.path, request.datasetId, request.version, request.hillshade ? "hillshade" : nil,
            request.terrain ? "terrain" : nil, request.useGpu ? "gpu" : nil,
        ]
        if key != rendererKey {
            // 地表の種類や地表データが変わったら、作り直す。地表を表示しなくなったら、画像も捨てる。
            stopTiles()
            rendererKey = key
            stopPreview()
            detail = nil
            preview = nil
            substituted = false
            retryNeeded = false
            lastAttempt = nil
            substituteRenderer = nil
            if let online = request.online {
                renderer = OnlineSurfaceRenderer(client: onlineClient, surface: online, useGpu: request.useGpu) { [weak self] in
                    Task { @MainActor in
                        guard let self, self.rendererKey == key else { return }
                        self.requestPreview(newTile: true)
                    }
                }
                if !request.terrain, let file = request.file, let datasetId = request.datasetId {
                    substituteRenderer = FileSurfaceRenderer(file: file, datasetId: datasetId, hillshade: request.hillshade, useGpu: request.useGpu)
                }
            } else if request.terrain {
                // 地形データは眺望に使うので、方位盤の画像は作らない。
                renderer = nil
            } else if let file = request.file, let datasetId = request.datasetId {
                renderer = FileSurfaceRenderer(file: file, datasetId: datasetId, hillshade: request.hillshade, useGpu: request.useGpu)
            } else {
                renderer = nil
            }
        }
        latest = request
        requestPreview()
        connected = request.connected
        // 通信できないあいだに前の失敗の時刻を捨て、つながったらすぐ作り直す。
        if !connected { lastAttempt = nil }
        // 地形データの眺望を出しているときも、出典を添える。
        terrain = request.online == nil && request.terrain && request.file != nil
        shown = renderer != nil || terrain
        online = request.online != nil && renderer != nil && !substituted
        guard let renderer, let lat = request.centerLat, let lon = request.centerLon else { return }
        let frame = SurfaceRaster.detailFrame(lat, lon, request.rangeKm)
        target = frame
        if request.useGpu { prepareTiles(substituted ? (substituteRenderer ?? renderer) : renderer) }
        while !Task.isCancelled {
            // 通信できないあいだは作り直しても同じなので、待たない。つながったら `connected` が変わり、また呼ばれる。
            let retry = retryNeeded && connected
            // 同じ段の拡縮中も、倍率が落ち着くまで GPU の画像を表示する。
            let refresh = retry || (substituted && connected) || detail?.frame != frame
            guard refresh || settledRange != request.rangeKm else { return }
            var wait = request.online == nil ? Self.localRenderDelay : Self.onlineRenderDelay
            if retry, let lastAttempt { wait = max(wait, Self.retryDelay + lastAttempt.timeIntervalSinceNow) }
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            if Task.isCancelled { return }
            settledRange = request.rangeKm
            guard refresh else { return }
            lastAttempt = connected ? Date() : nil
            var rendered = await renderer.render(frame)
            // 圏外になっても描いてある地図は残し、動かして足りなくなったら地表データに替える。
            var substitute = false
            // 途中で取り消されたときは、地図を描けないとは限らないので替えない。
            if rendered?.complete != true, !connected, !Task.isCancelled, let made = await substituteRenderer?.render(frame) {
                rendered = made
                substitute = true
            }
            // 作っている間に地表の種類が変わっていたら、古い画像は使わない。
            guard !Task.isCancelled, key == rendererKey else { return }
            if let rendered {
                detail = SurfaceLayerImage(image: rendered.image.map { Image(decorative: $0, scale: 1) }, gpu: rendered.gpu, frame: frame, complete: rendered.complete)
                if substituted != substitute {
                    stopTiles()
                    stopPreview()
                    preview = nil
                    latest = request
                    requestPreview()
                }
                retryNeeded = !rendered.complete
                substituted = substitute
                online = request.online != nil && !substitute
            } else {
                logger.warning("地表の画像を作れませんでした")
                retryNeeded = true
            }
            if retryNeeded && !connected { return }
        }
    }
}

/// 方位盤の状態(設定・地表データ・表示位置・表示範囲)を見て、地表の画像を作り直させる。画面には何も描かない。
struct SurfaceLayerDriver: View {
    @ObservedObject var model: DialModel
    @ObservedObject var surface: SurfaceDataModel
    @ObservedObject var layer: SurfaceLayerModel

    var body: some View {
        Color.clear
            .allowsHitTesting(false)
            .onDisappear {
                layer.stopTiles()
                layer.stopPreview()
            }
            .onChange(of: model.settings.hardwareAcceleration) { _ in layer.gpuFailed = false }
            .task(id: request) { await layer.update(request, onlineClient: model.onlineSurfaceClient) }
    }

    private var request: SurfaceLayerModel.Request {
        let dataset = model.settings.surfaceDataset
        // 背景には、地図を選んでいれば地図、選んでいなければ取得済みの地表データを貼る。眺望を出しているあいだは、地図は眺望の
        // 地面に貼る(`PanoramaModel`)。Wi-Fi 接続時だけ地図を取る設定で、Wi-Fi につながっていないあいだは、取得済みの地表データに
        // 替える。地表データが無ければ地図のままにし、メモリに覚えているタイルだけで描く。
        let offline = model.settings.showSurface ? surface.installedData[dataset] : nil
        let online = model.panorama || (model.mapBlocked && offline != nil) ? nil : model.settings.onlineSurface
        let useGpu = model.settings.hardwareAcceleration && !layer.gpuFailed
        return SurfaceLayerModel.Request(
            file: offline.map { _ in surface.databaseFile(dataset) },
            datasetId: offline?.datasetId,
            version: offline?.version,
            online: online,
            connected: online == nil || (model.isConnected && !model.mapBlocked),
            centerLat: model.location?.latitude,
            centerLon: model.location?.longitude,
            rangeKm: model.rangeKm,
            hillshade: model.settings.showHillshade,
            // 眺望を出しているあいだは、方位盤の画像は作らず、地形データの出典を添える。
            terrain: dataset.kind == .terrain || model.panorama,
            useGpu: useGpu
        )
    }
}
