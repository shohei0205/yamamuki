// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

/** 山データのローカルキャッシュ。Android では Room で実装する。 */
interface MountainCache {
    /** 指定タイルのうち取得済みのものと、その取得時刻(epoch ms)。 */
    suspend fun fetchedAt(tiles: Collection<Tile>): Map<Tile, Long>

    suspend fun mountainsIn(box: BoundingBox): List<Mountain>

    /** この種類の山と取得済みの区画を、新しい配信内容に入れ替える。 */
    suspend fun replaceAll(tiles: Collection<Tile>, mountains: List<Mountain>, fetchedAtMillis: Long)

    /** 指定タイルの内容を mountains で置き換え、取得時刻を記録する。 */
    suspend fun replaceTiles(tiles: Collection<Tile>, mountains: List<Mountain>, fetchedAtMillis: Long)
}

data class MountainQueryResult(
    /** 距離の近い順。 */
    val mountains: List<NearbyMountain>,
    /** 範囲内に一度も取得できていないタイルがある(オフラインで未取得の地域など)。 */
    val incomplete: Boolean,
)

/** 保存している山データ([cache])から、現在地周辺の山を返す。通信はしない(山データは [PeakDataUpdater] が取り込む)。 */
class MountainRepository(private val cache: MountainCache) {
    suspend fun mountainsAround(
        latitude: Double,
        longitude: Double,
        radiusKm: Double,
        /** true を返すタイルは、取得していなくても欠けたものとして数えない(日本の外の陸地など)。 */
        ignoreMissing: (Tile) -> Boolean = { false },
    ): MountainQueryResult {
        val box = BoundingBox.around(latitude, longitude, radiusKm)
        val incomplete = isIncomplete(box, ignoreMissing)
        val nearby = cache.mountainsIn(box)
            .map { it.seenFrom(latitude, longitude) }
            .filter { it.distanceKm <= radiusKm }
            .sortedBy { it.distanceKm }
        return MountainQueryResult(nearby, incomplete)
    }

    /** 広域で山の一覧を固定している間も、移動先の未取得区画だけは確認する。 */
    suspend fun isIncomplete(box: BoundingBox, ignoreMissing: (Tile) -> Boolean): Boolean {
        val tiles = Tile.covering(box)
        val fetched = cache.fetchedAt(tiles)
        return tiles.any { it !in fetched && !ignoreMissing(it) }
    }
}
