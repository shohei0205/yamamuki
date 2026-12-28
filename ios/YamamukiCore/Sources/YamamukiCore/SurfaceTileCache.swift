// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 復号済みのタイル。詳細画像の作成で広域用のタイルを追い出さないよう、容量を分ける。
/// 詳細画像の各帯と広域画像で共有する。使用順を更新するため、読み出し時もロックする。
public final class SurfaceTileCache<Value> {
    private let lock = NSLock()
    private struct Entry {
        let value: Value
        let bytes: Int
    }

    private final class Pool {
        let limit: Int
        var entries: [SurfaceTile: Entry] = [:]
        var recent: [SurfaceTile] = []
        var used = 0

        init(_ limit: Int) { self.limit = limit }

        func remove(_ tile: SurfaceTile) {
            guard let entry = entries.removeValue(forKey: tile) else { return }
            recent.removeAll { $0 == tile }
            used -= entry.bytes
        }

        func put(_ tile: SurfaceTile, _ entry: Entry) {
            while used + entry.bytes > limit, let oldest = recent.first { remove(oldest) }
            entries[tile] = entry
            recent.append(tile)
            used += entry.bytes
        }

        func get(_ tile: SurfaceTile) -> Entry? {
            guard let entry = entries[tile] else { return nil }
            if recent.last != tile {
                recent.removeAll { $0 == tile }
                recent.append(tile)
            }
            return entry
        }
    }

    private let wide: Pool
    private let detail: Pool

    public init(wideBytes: Int = 12 * 1024 * 1024, detailBytes: Int = 16 * 1024 * 1024) {
        wide = Pool(wideBytes)
        detail = Pool(detailBytes)
    }

    public func contains(_ tile: SurfaceTile) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return wide.entries[tile] != nil || detail.entries[tile] != nil
    }

    // 拡大前の詳細タイルを広域用に転用するときは、コピーせずに移す。
    public func get(_ tile: SurfaceTile, coarse: Bool) -> Value? {
        lock.lock()
        defer { lock.unlock() }
        if let hit = wide.get(tile) { return hit.value }
        guard let hit = detail.get(tile) else { return nil }
        if coarse && hit.bytes <= wide.limit {
            detail.remove(tile)
            wide.put(tile, hit)
        }
        return hit.value
    }

    public func put(_ tile: SurfaceTile, value: Value, bytes: Int, coarse: Bool) {
        lock.lock()
        defer { lock.unlock() }
        let pool = coarse || wide.entries[tile] != nil ? wide : detail
        wide.remove(tile)
        detail.remove(tile)
        if bytes > 0 && bytes <= pool.limit { pool.put(tile, Entry(value: value, bytes: bytes)) }
    }
}

extension SurfaceTileCache: @unchecked Sendable where Value: Sendable {}
