// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import io.github.shohei0205.yamamuki.core.PanoramaDetail
import io.github.shohei0205.yamamuki.core.PanoramaSequence
import io.github.shohei0205.yamamuki.core.PanoramaView

/** 眺望ごとの拡大画像と帯を保持する。描画と先読みのどちらからも Builder のロック内で使う。 */
internal class PanoramaTileCache {
    private class Tile(val view: PanoramaView, val pixels: IntArray, val first: Int, val lines: PanoramaSequence.Lines)
    private val tiles = ArrayDeque<Tile>()
    private var owner = java.lang.ref.WeakReference<PanoramaImage>(null)

    fun clear() {
        owner.clear()
        tiles.clear()
    }

    fun select(image: PanoramaImage) {
        if (owner.get() === image) return
        tiles.clear()
        owner = java.lang.ref.WeakReference(image)
    }

    fun needs(image: PanoramaImage, target: PanoramaView) =
        owner.get() === image && tiles.none { PanoramaDetail.tileOffset(it.view, target) != null }

    /** 上下の余白も含めて 16 MiB まで。描画済みの配列そのものを使う。 */
    fun save(view: PanoramaView, pixels: IntArray, first: Int, lines: PanoramaSequence.Lines) {
        if (pixels.size > PanoramaDetail.TILE_PIXELS) return
        var size = tiles.sumOf { it.pixels.size } + pixels.size
        while (tiles.size >= 64 || size > PanoramaDetail.TILE_PIXELS) size -= tiles.removeLast().pixels.size
        tiles.addFirst(Tile(view, pixels, first, lines))
    }

    /** 稜線を写し、地形の画素と先頭行を返す。幅が同じなら元の配列を使う。 */
    fun read(target: PanoramaView, lines: PanoramaSequence.Lines, dx: Int, dy: Int): Pair<IntArray, Int>? {
        for (tile in tiles) {
            val (x, y) = PanoramaDetail.tileOffset(tile.view, target) ?: continue
            lines.copy(tile.lines, x, tile.first + y, dx, dy, target.width, target.height)
            if (tile.view.width == target.width) return tile.pixels to tile.first + y
            val part = IntArray(target.width * target.height)
            for (row in 0 until target.height) {
                val src = (tile.first + y + row) * tile.view.width + x
                tile.pixels.copyInto(part, row * target.width, src, src + target.width)
            }
            return part to 0
        }
        return null
    }
}
