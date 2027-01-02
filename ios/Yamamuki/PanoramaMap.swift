// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import os
import YamamukiCore

/// 眺望の地面に貼る、通信して取る地図。作った時点で取り始め、眺望の本番を描く直前に `loaded()` で受け取る。
/// タイルは方位盤と同じ `OnlineSurfaceClient` で取り、端末には保存しない。Android 版の PanoramaMap と同じ。
final class PanoramaMap: Sendable {
    /// 取れた地図。`complete` が false なら、通信に失敗したか間に合わずに欠けた所がある(下の地表データの色が見える)。
    struct Loaded: Sendable {
        let surface: OnlineSurface
        let texture: PanoramaTexture
        let complete: Bool
    }

    private struct LoadedLayer: Sendable {
        let layer: PanoramaTexture.Layer
        let complete: Bool
    }

    private let surface: OnlineSurface
    private let layers: [Task<LoadedLayer?, Never>]
    private static let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "PanoramaMap")

    /// 地形の計算が終わってから、地図がそろうのを待つ時間の上限(秒)。
    #if PROMO_EXPORT
    private static let waitSeconds = 240.0
    #else
    private static let waitSeconds = 15.0
    #endif

    /// 1 枚の画像の一辺の画素数。動画の素材(`PanoramaExport`)は 4K で描くので、画面より細かくする(取るタイルは約 4 倍になる)。
    #if PROMO_EXPORT
    private static let textureSize = PanoramaTexture.size * 2
    #else
    private static let textureSize = PanoramaTexture.size
    #endif

    /// 緯度 `lat`・経度 `lon` から `reachKm` km 先までの地図を取り始める。
    init(client: OnlineSurfaceClient, surface: OnlineSurface, lat: Double, lon: Double, reachKm: Double) {
        self.surface = surface
        layers = PanoramaTexture.halfKms(reachKm: reachKm).map { halfKm in
            Task.detached(priority: .userInitiated) {
                await Self.load(client, surface, SurfaceFrame(centerLat: lat, centerLon: lon, radiusKm: halfKm), size: Self.textureSize)
            }
        }
    }

    #if PROMO_EXPORT
    /// 空撮の動画(`DroneExport`)の、飛ぶ範囲(中心から端まで `flightKm` km)に合わせた地図を取り始める。
    init(client: OnlineSurfaceClient, surface: OnlineSurface, lat: Double, lon: Double, flightKm: Double, reachKm: Double) {
        self.surface = surface
        let near = max(2, flightKm + 1)
        layers = [(near, 4096), (near * 4, 4096), (max(near * 16, 32), Self.textureSize), (reachKm, Self.textureSize)].map { halfKm, size in
            Task.detached(priority: .userInitiated) {
                await Self.load(client, surface, SurfaceFrame(centerLat: lat, centerLon: lon, radiusKm: halfKm), size: size)
            }
        }
    }
    #endif

    /// 地図がそろうまで、上限の時間だけ待つ。間に合わない範囲は待つのをやめ、取れた範囲だけを使う。1 つも取れなければ nil。
    /// 呼び出し元のタスクが取り消されたら、取るのもやめる。
    func loaded() async -> Loaded? {
        let started = Date()
        let timeout = Task {
            try await Task.sleep(nanoseconds: UInt64(Self.waitSeconds * 1_000_000_000))
            self.cancel()
        }
        defer { timeout.cancel() }
        let results = await withTaskCancellationHandler {
            var results: [LoadedLayer?] = []
            for layer in layers { results.append(await layer.value) }
            return results
        } onCancel: {
            cancel()
        }
        let ready = results.compactMap { $0 }
        let waitedMs = Int(Date().timeIntervalSince(started) * 1000)
        Self.logger.debug("眺望の地図を \(ready.count)/\(results.count) 枚用意しました: \(waitedMs) ms 待ち")
        if ready.isEmpty { return nil }
        return Loaded(
            surface: surface,
            texture: PanoramaTexture(layers: ready.map(\.layer), shadeStrength: PanoramaTexture.shadeStrength(surface),
                                     ridgeShade: PanoramaTexture.ridgeShade(surface)),
            complete: results.allSatisfy { $0?.complete == true }
        )
    }

    /// 取るのをやめる(途中でやめたときと、地形データが無くて眺望を作れなかったとき)。
    func cancel() {
        for layer in layers { layer.cancel() }
    }

    /// `frame` の範囲の画像を作る。1 枚も取れない、作れないときは nil(眺望は地表データの色で描く)。
    private static func load(_ client: OnlineSurfaceClient, _ surface: OnlineSurface, _ frame: SurfaceFrame, size: Int) async -> LoadedLayer? {
        // 段は一辺 `PanoramaTexture.size` の画像として選ばれるので、1 画素の大きさが同じになる範囲で選ぶ。
        let levelFrame = SurfaceFrame(centerLat: frame.centerLat, centerLon: frame.centerLon,
                                      radiusKm: frame.radiusKm * Double(PanoramaTexture.size) / Double(size))
        guard let level = PanoramaTexture.level(surface.levels, frame: levelFrame),
              let fetched = try? await client.fetch(surface, tiles: SurfaceRaster.imageTiles(frame, level: level, size: size)),
              !fetched.tiles.isEmpty,
              let pixels = try? SurfaceRaster.renderImage(frame, level: level, size: size, tile: { tile in
                  fetched.tiles[tile].flatMap(decodeOnlineTile)
              })
        else { return nil }
        return LoadedLayer(layer: PanoramaTexture.Layer(halfKm: frame.radiusKm, size: size, pixels: pixels), complete: fetched.failed == 0)
    }
}
