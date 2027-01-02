// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import os
import SwiftUI
import YamamukiCore

/// 方位盤の背景に貼る地表の画像と、その範囲。
struct SurfaceLayerImage {
    let image: Image?
    let frame: SurfaceFrame
    let complete: Bool
    var tiles: [MapTile]?
    var drawTiles: [MapTile]?
    var zoom: Int?
    var coverage: MapCoverage?
}

typealias ScreenSurface = SurfaceRaster.ScreenImage<Image>

struct SurfaceLayers {
    let detail: SurfaceLayerImage?
    let preview: SurfaceLayerImage?
    var wider: SurfaceLayerImage? = nil
    var screens: [ScreenSurface] = []
    var screenMap: SurfaceLayerImage? = nil
    var underlay: SurfaceLayerImage? = nil
}

struct MapTile: Sendable {
    let image: CGImage
    let mesh: SurfaceRaster.TileMesh
}

/// 方位盤に貼る地表の画像を作ったもの。`complete` が false なら、通信に失敗して取れなかったタイルがあり、その場所は透明。
private struct RenderedSurface {
    let image: CGImage?
    let complete: Bool
    var tiles: [MapTile]?
    var drawTiles: [MapTile]?
    var zoom: Int?
    var coverage: MapCoverage?
}

/// 方位盤に貼る地表の画像を作るもの。地表データ(`FileSurfaceRenderer`)と、通信して取る地図(`OnlineSurfaceRenderer`)がある。
/// 地形データは方位盤の代わりに眺望に使う(`PanoramaModel`)。
private protocol SurfaceRenderer: Actor {
    func preview(_ frame: SurfaceFrame, size: Int) async -> RenderedSurface?

    /// `frame` の画像を作る。作れなければ nil。
    func render(_ frame: SurfaceFrame) async -> RenderedSurface?
}

/// 0xAARRGGBB(透明度を掛けていない色)の画素を、幅 `size` の CGImage にする。
private func makeImage(_ pixels: [UInt32], size: Int, height: Int? = nil) -> CGImage? {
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
        width: size, height: height ?? size, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: size * 4,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: bitmapInfo),
        provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent
    )
}

/// 地表データの SQLite から、方位盤に貼る画像を作る。SQLite は最初に画像を作るときに開く。
/// 詳細画像の完成を待たずに広域画像を作れるよう、読み取り専用の接続を分け、復号したタイルは共有する。
private actor FileSurfaceRenderer: SurfaceRenderer {
    private let wide: SurfaceImageReader
    private let detail: SurfaceImageReader

    init(file: URL, datasetId: String, hillshade: Bool, waterOnly: Bool = false) {
        let decoded = SurfaceTileCache<SurfaceRaster.TileLayers>()
        wide = SurfaceImageReader(file: file, datasetId: datasetId, hillshade: hillshade, decoded: decoded, waterOnly: waterOnly)
        detail = SurfaceImageReader(file: file, datasetId: datasetId, hillshade: hillshade, decoded: decoded, waterOnly: waterOnly)
    }

    func render(_ frame: SurfaceFrame) async -> RenderedSurface? {
        await detail.make(frame, size: SurfaceRaster.size)
    }

    func preview(_ frame: SurfaceFrame, size: Int) async -> RenderedSurface? {
        await wide.make(frame, size: size)
    }

    func screen(_ frame: SurfaceFrame, view: SurfaceRaster.Viewport) async -> CGImage? {
        let reader = view.margin == 0 ? detail : wide
        return await reader.make(frame, size: SurfaceRaster.size, view: view)?.image
    }
}

private actor SurfaceImageReader {
    private let file: URL
    private let datasetId: String
    private let hillshade: Bool
    private let waterOnly: Bool
    private var source: SurfaceTileSource?
    private let decoded: SurfaceTileCache<SurfaceRaster.TileLayers>

    init(file: URL, datasetId: String, hillshade: Bool, decoded: SurfaceTileCache<SurfaceRaster.TileLayers>,
         waterOnly: Bool) {
        self.waterOnly = waterOnly
        self.file = file
        self.datasetId = datasetId
        self.hillshade = hillshade
        self.decoded = decoded
    }

    func make(_ frame: SurfaceFrame, size: Int, view: SurfaceRaster.Viewport? = nil) -> RenderedSurface? {
        if source == nil { source = SurfaceTileSource(file: file, datasetId: datasetId, waterOnly: waterOnly) }
        let preview = size != SurfaceRaster.size
        guard let source, let level = SurfaceRaster.chooseLevel(source.levels, frame: frame, size: size, view: view) else { return nil }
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
        guard !Task.isCancelled, let pixels = try? SurfaceRaster.render(
            frame, level: level, palette: waterOnly ? .mapUnderlay : .dial, shade: shade,
            size: size, sharpen: !preview, view: view,
            checkCancellation: { try Task.checkCancellation() },
            tile: { load($0) }
        ), !Task.isCancelled, let image = makeImage(pixels, size: view?.width ?? size, height: view?.height) else { return nil }
        return RenderedSurface(image: image, complete: true)
    }
}

// 表示済みの画像を変更せず、同じ縮尺の隣から補間用の余白を作る。
private func paddedTile(_ center: CGImage, neighbors: [CGImage?]) -> CGImage? {
    let side = OnlineSurface.tilePixels
    let size = side + 2
    guard let context = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: size * 4,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    else { return nil }
    context.interpolationQuality = .none
    // 画面用タイルの透明な部分から、下の地図の文字や道路が透けないようにする。
    let rgb = SurfacePalette.dial.ground
    context.setFillColor(red: CGFloat(rgb >> 16 & 255) / 255, green: CGFloat(rgb >> 8 & 255) / 255,
                         blue: CGFloat(rgb & 255) / 255, alpha: 1)
    context.fill(CGRect(x: 0, y: 0, width: size, height: size))
    func copy(_ image: CGImage, sx: Int, sy: Int, x: Int, y: Int, width: Int, height: Int) {
        let inset = (image.width - side) / 2
        // タイルの座標は左上が原点。描画先の原点は左下にある。
        context.saveGState()
        context.clip(to: CGRect(x: x, y: size - y - height, width: width, height: height))
        context.draw(image, in: CGRect(x: x - sx - inset, y: size - y + sy + inset - image.height,
                                       width: image.width, height: image.height))
        context.restoreGState()
    }
    copy(center, sx: 0, sy: 0, x: 1, y: 1, width: side, height: side)
    for (i, edge) in SurfaceRaster.tileBorders.enumerated() {
        let neighbor = neighbors[i]
        copy(neighbor ?? center, sx: edge.sourceX(neighbor != nil), sy: edge.sourceY(neighbor != nil),
             x: edge.x, y: edge.y, width: edge.width, height: edge.height)
    }
    return context.makeImage()
}

/// 地理院タイルを元の解像度で保持し、表示時に格子の頂点を地図の位置に合わせる。
/// 取ったタイルは `client` がメモリにだけ覚え、ファイルには保存しない。通信できなければ画像を作らない。
private actor OnlineSurfaceRenderer: SurfaceRenderer {
    private let client: OnlineSurfaceClient
    private let surface: OnlineSurface

    private let onTile: @Sendable () -> Void
    private final class Decoded {
        let data: Data
        var image: CGImage

        init(data: Data, image: CGImage) { self.data = data; self.image = image }
    }

    private let decoded = SurfaceTileCache<Decoded>()
    // 表示中のタイルは容量制限でキャッシュから押し出されても再復号しない。
    private var lastFrame: SurfaceFrame?
    private var recent: [MapTile] = []
    private var placed: [SurfaceTile: (Decoded, MapTile)] = [:]

    private func decode(_ key: SurfaceTile, _ data: Data?) -> Decoded? {
        let hit = placed[key]?.0 ?? decoded.get(key, coarse: false)
        guard let data, data != hit?.data else { return hit }
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCacheImmediately: true] as CFDictionary),
              image.width == OnlineSurface.tilePixels, image.height == OnlineSurface.tilePixels else { return nil }
        let entry = Decoded(data: data, image: image)
        let paddedSide = OnlineSurface.tilePixels + 2
        decoded.put(key, value: entry, bytes: data.count + paddedSide * paddedSide * 4, coarse: false)
        return entry
    }

    private func prepare(_ frame: SurfaceFrame, keys: [SurfaceTile], fetched: OnlineSurfaceClient.Result?) async -> RenderedSurface? {
        let cache: [SurfaceTile: Data]
        if let fetched { cache = fetched.tiles }
        else { cache = await client.cachedTiles(surface, tiles: keys) }
        var next: [SurfaceTile: (Decoded, MapTile)] = [:]
        var complete = fetched?.failed == 0
        // 先に全タイルを復号し、今回届いた画像を両側の補間に反映する。
        var sources: [SurfaceTile: Decoded] = [:]
        for key in keys {
            if Task.isCancelled { return nil }
            if let source = decode(key, cache[key]) {
                sources[key] = source
            } else if cache[key] != nil {
                complete = false // 404 は画像なし。復号エラーのときだけ切り替えを保留する。
            }
        }
        var tiles: [MapTile] = []
        for key in keys {
            if Task.isCancelled { return nil }
            guard let source = sources[key] else { continue }
            let old = placed[key]
            let unchanged = old?.0 === source && SurfaceRaster.tileBorders.allSatisfy { edge in
                let adjacent = edge.neighbor(key)
                return placed[adjacent]?.0 === sources[adjacent]
            }
            let tile: MapTile
            if unchanged, frame == lastFrame, let old {
                tile = old.1
            } else {
                let image: CGImage
                if unchanged, let old {
                    image = old.1.image
                } else {
                    let neighbors = SurfaceRaster.tileBorders.map { sources[$0.neighbor(key)]?.image }
                    guard let padded = paddedTile(source.image, neighbors: neighbors) else { return nil }
                    image = padded
                }
                // 復号時の画像と余白付き画像を二重にキャッシュしない。
                source.image = image
                let mesh = frame == lastFrame ? old?.1.mesh : nil
                tile = MapTile(image: image, mesh: mesh ?? SurfaceRaster.TileMesh(frame, tile: key))
            }
            next[key] = (source, tile)
            tiles.append(tile)
        }
        if tiles.isEmpty && fetched == nil { return nil }
        // 読み込み対象と分けて保持し、反対に動いたときは次の取得を待たずに描く。
        let retained = Set(SurfaceRaster.offscreenTiles(recent.map { $0.mesh.tile }, requested: keys))
        let extra = recent.filter { retained.contains($0.mesh.tile) }.map { old in
            frame == lastFrame ? old : MapTile(image: old.image, mesh: SurfaceRaster.TileMesh(frame, tile: old.mesh.tile))
        }
        recent = tiles + extra
        placed = next
        lastFrame = frame
        return RenderedSurface(image: nil, complete: complete, tiles: tiles, drawTiles: recent, zoom: keys.first?.z,
                               coverage: MapCoverage(Dictionary(uniqueKeysWithValues: recent.map { ($0.mesh.tile, $0.mesh) })))
    }

    // 移動中でも手元にある区画を先に戻す。余白の 1 枚が足りなくても通信を待たない。
    func screenMap(_ frame: SurfaceFrame, view: SurfaceRaster.Viewport, connected: Bool,
                   previous: [MapTile]? = nil, previousDrawTiles: [MapTile]? = nil,
                   waitForRetry: (@MainActor @Sendable () async -> Bool)? = nil) async -> RenderedSurface? {
        let keys = SurfaceRaster.screenTiles(frame, view: view)
        guard !keys.isEmpty else { return nil }
        var fetched = await client.cachedDetail(surface, tiles: keys)
        if !connected {
            if let fetched {
                if fetched.tiles.isEmpty { return nil }
                if let previous, Set(previous.map { $0.mesh.tile }).isSuperset(of: fetched.tiles.keys) {
                    return RenderedSurface(image: nil, complete: true, tiles: previous, drawTiles: previousDrawTiles, zoom: keys.first?.z)
                }
            }
            return await prepare(frame, keys: keys, fetched: fetched)
        }
        do {
            while fetched == nil || fetched?.failed != 0 {
                if fetched != nil {
                    guard let waitForRetry, await waitForRetry() else { return nil }
                }
                try Task.checkCancellation()
                fetched = try await client.fetch(surface, tiles: keys)
            }
        } catch { return nil }
        guard let fetched, !fetched.tiles.isEmpty, !Task.isCancelled,
              let made = await prepare(frame, keys: keys, fetched: fetched), made.complete else { return nil }
        return made
    }

    // 先に画面内を表示し、外周も取得後にすぐ描ける状態で残す。
    func prefetchMargin(_ frame: SurfaceFrame, view: SurfaceRaster.Viewport, connected: Bool,
                        area: SurfaceRaster.Viewport, previous: [MapTile]?, previousDrawTiles: [MapTile]?) async -> RenderedSurface? {
        guard view.margin > 0 else { return nil }
        let visible = SurfaceRaster.screenTiles(frame, view: view.visible)
        let shown = Set(visible)
        let extra = SurfaceRaster.screenTiles(frame, view: area).filter { !shown.contains($0) }
        guard !extra.isEmpty, !Task.isCancelled else { return nil }
        if let previous, Set(previous.map { $0.mesh.tile }).isSuperset(of: visible + extra) {
            return RenderedSurface(image: nil, complete: true, tiles: previous, drawTiles: previousDrawTiles, zoom: visible.first?.z)
        }
        if connected, await client.cachedDetail(surface, tiles: extra) == nil {
            _ = try? await client.fetch(surface, tiles: extra)
        }
        let keys = visible + extra
        guard !Task.isCancelled, let cached = await client.cachedDetail(surface, tiles: keys) else { return nil }
        return await prepare(frame, keys: keys, fetched: cached)
    }

    func preview(_ frame: SurfaceFrame, size: Int) async -> RenderedSurface? {
        guard let level = frame.onlineLevel else { return nil }
        return await prepare(frame, keys: SurfaceRaster.detailTiles(frame, level: level), fetched: nil)
    }

    init(client: OnlineSurfaceClient, surface: OnlineSurface, onTile: @escaping @Sendable () -> Void) {
        self.onTile = onTile
        self.client = client
        self.surface = surface
    }

    func render(_ frame: SurfaceFrame) async -> RenderedSurface? {
        guard let level = frame.onlineLevel else { return nil }
        let keys = SurfaceRaster.detailTiles(frame, level: level)
        guard !keys.isEmpty else { return nil }
        let fetched: OnlineSurfaceClient.Result
        // 手元にそろっていればすぐに描く。通信だけは操作が落ち着くまで待つ。
        if let cached = await client.cachedDetail(surface, tiles: keys) {
            fetched = cached
        } else {
            do {
                try await Task.sleep(nanoseconds: 150_000_000)
                fetched = try await client.fetch(surface, tiles: keys, onTile: onTile)
            } catch { return nil }
        }
        // 1 枚も取れなかった(圏外など)ときは、前の画像を残す。
        if fetched.tiles.isEmpty && fetched.failed > 0 { return nil }
        return await prepare(frame, keys: keys, fetched: fetched)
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
    @Published private var detail: SurfaceLayerImage?
    @Published private var moving: ScreenSurface?
    @Published private var backdrop: ScreenSurface?
    @Published private var screens: [ScreenSurface] = []
    @Published private var screenMap: SurfaceLayerImage?
    @Published private var preview: SurfaceLayerImage?
    @Published private var underlay: SurfaceLayerImage?
    // 地表を切り替えるまで、最も広い下絵を 1 枚だけ残す。同じ広さなら新しい方を使う。
    private var widest: SurfaceLayerImage?
    var image: SurfaceLayers? {
        let background = online ? underlay : nil
        guard detail != nil || preview != nil || background != nil else { return nil }
        // 下地が一時的に移動先の地図に替わっても、同じズームの画面用タイルは残す。
        func mapLayers(_ base: SurfaceLayerImage) -> SurfaceLayers {
            let retained = screenMap?.frame.radiusKm == base.frame.radiusKm && screenMap?.zoom == base.zoom ? screenMap : nil
            return SurfaceLayers(detail: base, preview: nil, screenMap: retained, underlay: background)
        }
        if let preview, preview.tiles != nil, let view = latest, let lat = view.centerLat, let lon = view.centerLon,
           SurfaceRaster.useMapPreview(detail?.frame, complete: detail?.complete == true, preview: preview.frame,
                                       lat: lat, lon: lon, rangeKm: view.rangeKm) {
            return mapLayers(preview)
        }
        if let detail, detail.tiles != nil { return mapLayers(detail) }
        let wider = online || widest?.frame == preview?.frame ? nil : widest
        return SurfaceLayers(detail: detail, preview: preview, wider: wider, screens: screens + [moving, backdrop].compactMap { $0 }, underlay: background)
    }

    private func accepts(_ level: Int?, complete: Bool) -> Bool {
        guard let level else { return true }
        return SurfaceRaster.canShowTiles(current: detail?.zoom ?? preview?.zoom, next: level, complete: complete)
    }

    private var latest: Request?
    private var tileTask: Task<Void, Never>?

    private var pendingBackdrop: (SurfaceFrame, Double)?
    private var backdropTask: Task<Void, Never>?

    private func prepareBackdrop(_ source: FileSurfaceRenderer, frame: SurfaceFrame) {
        guard let range = latest?.rangeKm else { return }
        pendingBackdrop = (frame, range)
        guard backdropTask == nil else { return }
        backdropTask = Task { [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.backdropTask = nil } }
            while !Task.isCancelled, let (frame, range) = self.pendingBackdrop {
                self.pendingBackdrop = nil
                let old = self.backdrop?.frame
                if let next = SurfaceRaster.previewFrame(old, lat: frame.centerLat, lon: frame.centerLon, rangeKm: range) {
                    let size = SurfaceRaster.previewSizeForMove(old, next: next)
                    guard let image = await source.preview(next, size: size)?.image, !Task.isCancelled else { continue }
                    let view = SurfaceRaster.backdropViewport(next, size: size)
                    self.backdrop = ScreenSurface(frame: next, view: view, image: Image(decorative: image, scale: 1))
                }
                if let next = SurfaceRaster.cpuDetailFrame(self.moving?.frame, frame.centerLat, frame.centerLon, range) {
                    let size = 1024
                    guard let image = await source.preview(next, size: size)?.image, !Task.isCancelled else { continue }
                    let view = SurfaceRaster.backdropViewport(next, size: size)
                    self.moving = ScreenSurface(frame: next, view: view, image: Image(decorative: image, scale: 1))
                }
            }
        }
    }

    private var pendingScreen: (SurfaceFrame, SurfaceRaster.Viewport)?
    private var marginTask: Task<Void, Never>?

    // 移動中も作りかけの 1 枚を仕上げ、次は最新の画面だけを描く。
    private func prepareLocalDetail(_ source: FileSurfaceRenderer, frame: SurfaceFrame, view: SurfaceRaster.Viewport) {
        marginTask?.cancel()
        if !screens.isEmpty { prepareBackdrop(source, frame: frame) }
        pendingScreen = (frame, view)
        guard tileTask == nil else { return }
        tileTask = Task { [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.tileTask = nil } }
            while !Task.isCancelled, let (frame, view) = self.pendingScreen {
                self.pendingScreen = nil
                if let index = self.screens.firstIndex(where: { $0.frame == frame && $0.view == view }) {
                    if index != 0 { self.screens = self.screens[index].addingTo(self.screens) }
                    continue
                }
                let visible = view.visible
                if let index = self.screens.firstIndex(where: { $0.frame == frame && $0.view == visible }) {
                    if index != 0 { self.screens = self.screens[index].addingTo(self.screens) }
                } else {
                    // 初回はすぐに描く。移動中に古くなる大きな画像は作らず、下地で端を補う。
                    if self.backdrop != nil && !self.screens.isEmpty {
                        try? await Task.sleep(nanoseconds: 80_000_000)
                        if Task.isCancelled || self.pendingScreen != nil { continue }
                    }
                    guard let image = await source.screen(frame, view: visible), !Task.isCancelled else { continue }
                    self.screens = ScreenSurface(frame: frame, view: visible, image: Image(decorative: image, scale: 1))
                        .addingTo(self.screens)
                }
                if self.backdrop == nil && self.backdropTask == nil { self.prepareBackdrop(source, frame: frame) }
                guard self.pendingScreen == nil, view.margin > 0 else { continue }
                self.marginTask = Task { [weak self] in
                    try? await Task.sleep(nanoseconds: UInt64(Self.localRenderDelay * 1_000_000_000))
                    guard !Task.isCancelled, let image = await source.screen(frame, view: view),
                          !Task.isCancelled, let self, (self.substituted ? self.substituteRenderer : self.renderer) === source else { return }
                    self.screens = ScreenSurface(frame: frame, view: view, image: Image(decorative: image, scale: 1))
                        .addingTo(self.screens)
                }
            }
        }
    }

    // 通信中は仕上げるが、再試行の待ち時間は移動先の取得を妨げない。
    private var mapRetry: Task<Bool, Never>?

    private func waitForMapRetry() async -> Bool {
        guard pendingMap == nil, !Task.isCancelled else { return false }
        let retry = Task {
            do { try await Task.sleep(nanoseconds: UInt64(Self.retryDelay * 1_000_000_000)) }
            catch { return false }
            return true
        }
        mapRetry = retry
        return await retry.value && pendingMap == nil
    }

    private var mapTask: Task<Void, Never>?
    private var pendingMap: (SurfaceFrame, SurfaceRaster.Viewport, Bool)?
    private var readyMapArea: SurfaceRaster.Viewport?
    var hasMapTiles: Bool { detail?.tiles != nil }
    private var previousMapView: SurfaceRaster.Viewport?
    private var mapFrame: SurfaceFrame?
    private var mapConnected = false

    func updateDetail(_ frame: SurfaceFrame, view: SurfaceRaster.Viewport, connected: Bool) async {
        guard !substituted, renderer is OnlineSurfaceRenderer else {
            await drawDetail(frame, view: view, connected: connected)
            return
        }
        // 同じ下地なら取得中の分を仕上げ、次は最新の位置だけを読み込む。
        if mapFrame != frame || mapConnected != connected {
            mapTask?.cancel()
            mapTask = nil
            readyMapArea = nil
            previousMapView = nil
            mapFrame = frame
            mapConnected = connected
        }
        mapRetry?.cancel()
        mapRetry = nil
        pendingMap = (frame, view, connected)
        guard mapTask == nil else { return }
        mapTask = Task { [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.mapTask = nil } }
            while !Task.isCancelled, let (frame, view, connected) = self.pendingMap {
                self.pendingMap = nil
                await self.drawDetail(frame, view: view, connected: connected)
            }
        }
    }

    private func drawDetail(_ frame: SurfaceFrame, view: SurfaceRaster.Viewport, connected: Bool) async {
        if !substituted, let source = renderer as? OnlineSurfaceRenderer {
            let last = previousMapView
            previousMapView = view.visible
            if screenMap != nil, readyMapArea?.coversOnline(view.visible) == true { return }
            readyMapArea = nil
            let area = view.visible.onlineAhead(last)
            let covered = detail?.frame == frame && detail?.complete == true && SurfaceRaster.coversViewport(frame, view: view)
            if !covered {
                let previous = screenMap?.frame == frame && screenMap?.complete == true ? screenMap?.tiles : nil
                let cached = await source.screenMap(frame, view: view.visible, connected: false, previous: previous, previousDrawTiles: screenMap?.drawTiles)
                guard !Task.isCancelled, renderer === source else { return }
                if let cached {
                    screenMap = SurfaceLayerImage(image: nil, frame: frame, complete: cached.complete,
                                                  tiles: cached.tiles, drawTiles: cached.drawTiles, zoom: cached.zoom, coverage: cached.coverage ?? screenMap?.coverage)
                }
                if cached?.complete != true {
                    guard connected, detail?.tiles != nil else { return }
                    guard !Task.isCancelled, let made = await source.screenMap(
                        frame, view: view.visible, connected: true,
                        waitForRetry: { [weak self] in await self?.waitForMapRetry() ?? false }
                    ),
                          !Task.isCancelled, mapFrame == frame, renderer === source else { return }
                    screenMap = SurfaceLayerImage(image: nil, frame: frame, complete: true, tiles: made.tiles, drawTiles: made.drawTiles, zoom: made.zoom, coverage: made.coverage ?? screenMap?.coverage)
                }
            }
            let previous = screenMap?.frame == frame && screenMap?.complete == true ? screenMap?.tiles : nil
            if !Task.isCancelled, let ready = await source.prefetchMargin(frame, view: view.onlineMargin, connected: connected,
                                                                        area: area, previous: previous, previousDrawTiles: screenMap?.drawTiles),
               !Task.isCancelled, renderer === source {
                if ready.complete { readyMapArea = area }
                screenMap = SurfaceLayerImage(image: nil, frame: frame, complete: ready.complete,
                                              tiles: ready.tiles, drawTiles: ready.drawTiles, zoom: ready.zoom, coverage: ready.coverage ?? screenMap?.coverage)
            }
            return
        }
        guard let source = (substituted ? substituteRenderer : renderer) as? FileSurfaceRenderer, detail?.frame == frame else { return }
        prepareLocalDetail(source, frame: frame, view: view)
    }

    private var previewTask: Task<Void, Never>?
    private var pending = false
    private var refresh = false

    private var underlayRenderer: FileSurfaceRenderer?
    private var underlayTask: Task<Void, Never>?

    // 移動中も作りかけの下地は仕上げ、次は最新の位置だけを描く。
    private func requestUnderlay() {
        guard let source = underlayRenderer, underlayTask == nil else { return }
        underlayTask = Task { [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.underlayTask = nil } }
            while !Task.isCancelled, let view = self.latest, let lat = view.centerLat, let lon = view.centerLon {
                let old = self.underlay?.frame
                guard let frame = SurfaceRaster.previewFrame(old, lat: lat, lon: lon, rangeKm: view.rangeKm) else { return }
                let size = SurfaceRaster.previewSizeForMove(old, next: frame)
                guard let image = await source.preview(frame, size: size)?.image, !Task.isCancelled else { return }
                self.underlay = SurfaceLayerImage(image: Image(decorative: image, scale: 1), frame: frame, complete: true)
                if self.latest == view { return }
            }
        }
    }

    func stopPreview() {
        readyMapArea = nil
        previousMapView = nil
        mapRetry?.cancel()
        mapRetry = nil
        pendingMap = nil
        mapTask?.cancel()
        mapTask = nil
        pendingBackdrop = nil
        backdropTask?.cancel()
        backdropTask = nil
        pendingScreen = nil
        marginTask?.cancel()
        marginTask = nil
        underlayTask?.cancel()
        underlayTask = nil
        tileTask?.cancel()
        tileTask = nil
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
                let force = self.refresh && !self.substituted
                self.refresh = false
                let previous = force ? nil : self.preview?.frame
                let frame: SurfaceFrame
                if self.online {
                    guard let target = view.onlineFrame, let level = target.onlineLevel,
                          self.accepts(level.z, complete: false) else { return }
                    if previous?.radiusKm == target.radiusKm, previous?.onlineLevel == level,
                       !SurfaceRaster.needsRender(previous, centerLat: lat, centerLon: lon, rangeKm: view.rangeKm) { return }
                    frame = target
                } else {
                    guard let wide = SurfaceRaster.previewFrame(previous, lat: lat, lon: lon, rangeKm: view.rangeKm) else { return }
                    frame = wide
                }
                let size = SurfaceRaster.previewSizeForMove(previous, next: frame, online: self.online)
                // 復号中に別のズームへ切り替わった場合は古い結果を捨てる。
                if let made = await source.preview(frame, size: size), !Task.isCancelled,
                   self.accepts(made.zoom, complete: false) {
                    self.preview = SurfaceLayerImage(image: made.image.map { Image(decorative: $0, scale: 1) },
                                                     frame: frame, complete: made.complete, tiles: made.tiles, drawTiles: made.drawTiles, zoom: made.zoom, coverage: made.coverage)
                    if !self.online, made.image != nil, made.complete, frame.radiusKm >= (self.widest?.frame.radiusKm ?? 0) {
                        self.widest = self.preview
                    }
                }
                try? await Task.sleep(nanoseconds: self.online ? 50_000_000 : 150_000_000)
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
        var onlineFrame: SurfaceFrame?
        // 方位が変わるたびに下地の取得を中断せず、回転で見えた部分は画面用タイルで補う。
        var baseKey: Request {
            var key = self
            key.onlineFrame?.onlineView = nil
            return key
        }
        /// 陰影も重ねる。
        var hillshade = false
        /// 表示するデータが地形データ(`SurfaceKind.terrain`)。
        var terrain = false
        var panorama = false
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
    /// 通信に失敗したときに、作り直すまで待つ時間(秒)。
    private static let retryDelay = 10.0

    /// 画面の状態が変わるたびに呼ぶ。作り直す必要があれば、少し待ってから作る。呼び出し元のタスクが取り消されたらやめる。
    /// - Parameter onlineClient: 通信して取る地図のタイルを取るもの。
    func update(_ request: Request, onlineClient: OnlineSurfaceClient) async {
        let key = [
            request.online?.id, request.file?.path, request.datasetId, request.version, request.hillshade ? "hillshade" : nil,
            request.terrain ? "terrain" : nil,
        ]
        if key != rendererKey {
            // 地表の種類や地表データが変わったら、作り直す。地表を表示しなくなったら、画像も捨てる。
            rendererKey = key
            moving = nil
            backdrop = nil
            screens = []
            screenMap = nil
            stopPreview()
            detail = nil
            preview = nil
            widest = nil
            substituted = false
            retryNeeded = false
            lastAttempt = nil
            substituteRenderer = nil
            underlayRenderer = nil
            underlay = nil
            if let online = request.online {
                renderer = OnlineSurfaceRenderer(client: onlineClient, surface: online) { [weak self] in
                    Task { @MainActor in
                        guard let self, self.rendererKey == key else { return }
                        self.requestPreview(newTile: true)
                    }
                }
                if !request.terrain, let file = request.file, let datasetId = request.datasetId {
                    // 下地を描いている間も、圏外用の詳細画像は別の接続ですぐに作れるようにする。
                    underlayRenderer = FileSurfaceRenderer(file: file, datasetId: datasetId, hillshade: false, waterOnly: true)
                    substituteRenderer = FileSurfaceRenderer(file: file, datasetId: datasetId, hillshade: request.hillshade)
                }
            } else if request.terrain {
                // 地形データは眺望に使うので、方位盤の画像は作らない。
                renderer = nil
            } else if let file = request.file, let datasetId = request.datasetId {
                renderer = FileSurfaceRenderer(file: file, datasetId: datasetId, hillshade: request.hillshade)
            } else {
                renderer = nil
            }
        }
        // 眺望では方位盤の画像を残し、描画と再取得だけを止める。
        if request.panorama {
            stopPreview()
            terrain = request.file != nil
            shown = terrain
            online = false
            return
        }
        latest = request
        if !substituted, renderer is OnlineSurfaceRenderer { requestPreview() }
        connected = request.connected
        // 通信できないあいだに前の失敗の時刻を捨て、つながったらすぐ作り直す。
        if !connected { lastAttempt = nil }
        // 地形データの眺望を出しているときも、出典を添える。
        terrain = request.online == nil && request.terrain && request.file != nil
        shown = renderer != nil || terrain
        online = request.online != nil && renderer != nil && !substituted
        guard let renderer, let lat = request.centerLat, let lon = request.centerLon else { return }
        if renderer is FileSurfaceRenderer {
            let frame = SurfaceRaster.detailFrame(lat, lon, request.rangeKm)
            if detail?.frame != frame { detail = SurfaceLayerImage(image: nil, frame: frame, complete: true) }
            return
        }
        if !substituted { requestUnderlay() }
        guard let frame = request.onlineFrame else { return }
        let zoom = frame.onlineLevel?.z
        while !Task.isCancelled {
            // 通信できないあいだは作り直しても同じなので、待たない。つながったら `connected` が変わり、また呼ばれる。
            let retry = retryNeeded && connected
            let changed = detail?.zoom != nil && detail?.zoom != zoom
            guard retry || changed || (substituted && connected) || SurfaceRaster.needsRender(detail?.frame, centerLat: lat, centerLon: lon, rangeKm: request.rangeKm)
            else { return }
            var wait = 0.05
            if retry, let lastAttempt { wait = max(wait, Self.retryDelay + lastAttempt.timeIntervalSinceNow) }
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            if Task.isCancelled { return }
            lastAttempt = connected ? Date() : nil
            var rendered = await renderer.render(frame)
            // 圏外になっても描いてある地図は残し、動かして足りなくなったら地表データに替える。
            var substitute = false
            // 途中で取り消されたときは、地図を描けないとは限らないので替えない。
            if rendered?.complete != true, !connected, !Task.isCancelled, substituteRenderer != nil {
                rendered = RenderedSurface(image: nil, complete: true)
                substitute = true
            }
            // 作っている間に地表の種類が変わっていたら、古い画像は使わない。
            guard !Task.isCancelled, key == rendererKey else { return }
            if let rendered, accepts(rendered.zoom, complete: rendered.complete) {
                if rendered.zoom != nil && rendered.zoom != preview?.zoom { preview = nil }
                detail = SurfaceLayerImage(image: rendered.image.map { Image(decorative: $0, scale: 1) },
                                           frame: frame, complete: rendered.complete, tiles: rendered.tiles, drawTiles: rendered.drawTiles, zoom: rendered.zoom, coverage: rendered.coverage)
                if substituted != substitute {
                    stopPreview()
                    preview = nil
                    widest = nil
                    latest = request
                    if !substitute {
                        requestPreview()
                        requestUnderlay()
                    }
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

    let size: CGSize
    let originBottom: CGFloat
    let bottomBleed: CGFloat
    @Environment(\.displayScale) private var displayScale

    private struct DetailRequest: Equatable {
        let frame: SurfaceFrame
        let dataset: SurfaceLayerModel.Request
        let view: SurfaceRaster.Viewport
        let canFetch: Bool
    }

    private func viewport(_ frame: SurfaceFrame) -> SurfaceRaster.Viewport? {
        guard let center = model.location, let observer = model.observer else { return nil }
        let scale = Double(displayScale)
        let originY = Double(size.height - originBottom) * scale
        let angle = model.displayHeading
        let top = (DialGeometry.headerHeight + DialGeometry.tapeHeight) * scale
        return SurfaceRaster.screenViewport(frame,
            observer: MapCenter(observer.latitude, observer.longitude), center: MapCenter(center.latitude, center.longitude),
            heading: model.exploring ? angle : (angle / 4).rounded() * 4,
            width: Double(size.width) * scale, height: Double(size.height + bottomBleed) * scale - top,
            originY: originY - top, pixelsPerKm: (originY - DialGeometry.chartTop * scale) / model.rangeKm)
    }

    private var detailRequest: DetailRequest? {
        guard !model.panorama, let base = layer.image?.detail,
              (request.online == nil || !layer.online || base.tiles != nil),
              let center = model.location else { return nil }
        let stale = SurfaceRaster.needsRender(base.frame, centerLat: center.latitude, centerLon: center.longitude, rangeKm: model.rangeKm)
        if request.online == nil && stale { return nil }
        guard let view = viewport(base.frame) else { return nil }
        return DetailRequest(frame: base.frame, dataset: request, view: view, canFetch: layer.hasMapTiles && base.zoom == request.onlineFrame?.onlineLevel?.z && request.connected)
    }

    var body: some View {
        let detail = detailRequest
        Color.clear
            .allowsHitTesting(false)
            .onDisappear { layer.stopPreview() }
            .task(id: request.baseKey) { await layer.update(request, onlineClient: model.onlineSurfaceClient) }
            .task(id: detail) {
                if !Task.isCancelled, let detail {
                    await layer.updateDetail(detail.frame, view: detail.view, connected: detail.canFetch)
                }
            }
    }

    private var request: SurfaceLayerModel.Request {
        let dataset = model.settings.surfaceDataset
        // 背景には、地図を選んでいれば地図、選んでいなければ取得済みの地表データを貼る。眺望を出しているあいだは、地図は眺望の
        // 地面に貼る(`PanoramaModel`)。Wi-Fi 接続時だけ地図を取る設定で、Wi-Fi につながっていないあいだは、取得済みの地表データに
        // 替える。地表データが無ければ地図のままにし、メモリに覚えているタイルだけで描く。
        let offline = model.settings.showSurface ? surface.installedData[dataset] : nil
        let online = model.mapBlocked && offline != nil ? nil : model.settings.onlineSurface
        var onlineFrame: SurfaceFrame?
        let pixels = (Double(size.height - originBottom) - DialGeometry.chartTop) * Double(displayScale)
        if let online, !model.panorama, let center = model.location, pixels > 0 {
            var frame = SurfaceRaster.onlineFrame(online, lat: center.latitude, lon: center.longitude,
                                                  rangeKm: model.rangeKm, chartPixels: pixels)
            frame.onlineOrigin = model.observer.map { MapCenter($0.latitude, $0.longitude) }
            if let view = viewport(frame) {
                frame.onlineView = view
                onlineFrame = frame
            }
        }
        return SurfaceLayerModel.Request(
            file: offline.map { _ in surface.databaseFile(dataset) },
            datasetId: offline?.datasetId,
            version: offline?.version,
            online: online,
            connected: online == nil || (model.isConnected && !model.mapBlocked),
            centerLat: model.location?.latitude,
            centerLon: model.location?.longitude,
            rangeKm: model.rangeKm,
            onlineFrame: onlineFrame,
            hillshade: model.settings.showHillshade,
            // 眺望を出しているあいだは、方位盤の画像は作らず、地形データの出典を添える。
            terrain: dataset.kind == .terrain,
            panorama: model.panorama
        )
    }
}
