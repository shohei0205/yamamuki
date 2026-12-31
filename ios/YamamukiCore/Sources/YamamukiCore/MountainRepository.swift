// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 山データのローカルキャッシュ。アプリでは [FileMountainCache] を使う。
public protocol MountainCache: Sendable {
    /// 指定タイルのうち取得済みのものと、その取得時刻。
    func fetchedAt(_ tiles: [Tile]) async throws -> [Tile: Date]

    func mountains(in box: BoundingBox) async throws -> [Mountain]

    /// この種類の山と取得済みの区画を、新しい配信内容に入れ替える。
    func replaceAll(_ tiles: [Tile], mountains: [Mountain], fetchedAt: Date) async throws

    /// 指定タイルの内容を mountains で置き換え、取得時刻を記録する。
    func replaceTiles(_ tiles: [Tile], mountains: [Mountain], fetchedAt: Date) async throws
}

public struct MountainQueryResult {
    /// 距離の近い順。
    public let mountains: [NearbyMountain]
    /// 範囲内に一度も取得できていないタイルがある(オフラインで未取得の地域など)。
    public let incomplete: Bool
}

/// 保存している山データから、現在地周辺の山を返す。通信はしない(山データは `PeakDataUpdater` が取り込む)。
public final class MountainRepository: Sendable {
    private let cache: MountainCache

    public init(cache: MountainCache) {
        self.cache = cache
    }

    /// - Parameter ignoreMissing: true を返すタイルは、取得していなくても欠けたものとして数えない(日本の外の陸地など)。
    public func mountainsAround(
        latitude: Double,
        longitude: Double,
        radiusKm: Double,
        ignoreMissing: (Tile) -> Bool = { _ in false }
    ) async throws -> MountainQueryResult {
        let box = BoundingBox.around(latitude, longitude, radiusKm: radiusKm)
        let incomplete = try await isIncomplete(box, ignoreMissing: ignoreMissing)
        let nearby = try await cache.mountains(in: box)
            .map { $0.seen(fromLatitude: latitude, longitude: longitude) }
            .filter { $0.distanceKm <= radiusKm }
            .sorted { $0.distanceKm < $1.distanceKm }
        return MountainQueryResult(mountains: nearby, incomplete: incomplete)
    }

    /// 広域で山の一覧を固定している間も、移動先の未取得区画だけは確認する。
    public func isIncomplete(_ box: BoundingBox, ignoreMissing: (Tile) -> Bool) async throws -> Bool {
        let tiles = Tile.covering(box)
        let fetched = try await cache.fetchedAt(tiles)
        return tiles.contains { fetched[$0] == nil && !ignoreMissing($0) }
    }
}
