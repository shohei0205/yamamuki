// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

/** 復号済みのタイル。詳細画像の作成で広域用のタイルを追い出さないよう、容量を分ける。 */
class SurfaceTileCache<T : Any>(
    private val wideBytes: Int = 12 * 1024 * 1024,
    private val detailBytes: Int = 16 * 1024 * 1024,
) {
    private class Entry<T>(val value: T, val bytes: Int)
    private class Pool<T>(val limit: Int) {
        val entries = LinkedHashMap<SurfaceTile, Entry<T>>(16, 0.75f, true)
        var used = 0

        fun remove(tile: SurfaceTile) {
            used -= entries.remove(tile)?.bytes ?: 0
        }

        fun put(tile: SurfaceTile, entry: Entry<T>) {
            while (used + entry.bytes > limit) remove(entries.keys.first())
            entries[tile] = entry
            used += entry.bytes
        }
    }

    private val wide = Pool<T>(wideBytes)
    private val detail = Pool<T>(detailBytes)

    @Synchronized
    fun contains(tile: SurfaceTile) = wide.entries.containsKey(tile) || detail.entries.containsKey(tile)

    // 拡大前の詳細タイルを広域用に転用するときは、コピーせずに移す。
    @Synchronized
    fun get(tile: SurfaceTile, coarse: Boolean): T? {
        wide.entries[tile]?.let { return it.value }
        val hit = detail.entries[tile] ?: return null
        if (coarse && hit.bytes <= wideBytes) {
            detail.remove(tile)
            wide.put(tile, hit)
        }
        return hit.value
    }

    @Synchronized
    fun put(tile: SurfaceTile, value: T, bytes: Int, coarse: Boolean) {
        val pool = if (coarse || wide.entries.containsKey(tile)) wide else detail
        wide.remove(tile)
        detail.remove(tile)
        if (bytes in 1..pool.limit) pool.put(tile, Entry(value, bytes))
    }
}
