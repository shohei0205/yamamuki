// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OnlineSurfaceTest {
    private val fujiLat = 35.3606
    private val fujiLon = 138.7274

    @Test
    fun paleStandardAndHillshadeMapsAreWhitish() {
        assertEquals(listOf(OnlineSurface.GSI_PALE, OnlineSurface.GSI_STD, OnlineSurface.GSI_HILLSHADE), OnlineSurface.entries.filter { it.whitish })
    }

    @Test
    fun urlAndLevelsFollowTheGsiTiles() {
        assertEquals("https://cyberjapandata.gsi.go.jp/xyz/pale/15/29099/12902.png", OnlineSurface.GSI_PALE.url(SurfaceTile(15, 29099, 12902)))
        assertEquals("https://cyberjapandata.gsi.go.jp/xyz/seamlessphoto/18/1/2.jpg", OnlineSurface.GSI_PHOTO.url(SurfaceTile(18, 1, 2)))
        assertEquals(15, OnlineSurface.GSI_RELIEF.levels.last().z)
        assertTrue(OnlineSurface.entries.flatMap { it.levels }.all { it.tilePixels == 256 })
        assertEquals(OnlineSurface.GSI_HILLSHADE, OnlineSurface.of("gsi-hillshade"))
        assertEquals(null, OnlineSurface.of("esa-worldcover-z9"))
        // 地表データの種類と ID がかぶらない(設定に並べて覚えるため)。
        assertTrue(OnlineSurface.entries.none { o -> SurfaceDataset.entries.any { it.id == o.id } })
    }

    @Test
    fun imageTilesCoverEveryTileTheImageReads() {
        for (radiusKm in listOf(2.0, 8.0, 45.0)) {
            val frame = SurfaceFrame(fujiLat, fujiLon, radiusKm)
            val level = SurfaceRaster.chooseLevel(OnlineSurface.GSI_PALE.levels, frame, size = 256)!!
            val planned = SurfaceRaster.imageTiles(frame, level, size = 256).toSet()
            val read = mutableSetOf<SurfaceTile>()
            SurfaceRaster.renderImage(frame, level, size = 256) { tile ->
                read += tile
                null
            }
            assertTrue(planned.containsAll(read), "半径 $radiusKm km で読むタイルが足りません: ${read - planned}")
            // 画像の範囲より大きくは取らない(周りに 1 枚ずつまで)。
            assertTrue(planned.size <= (kotlin.math.sqrt(read.size.toDouble()) + 2).let { it * it }, "半径 $radiusKm km で ${planned.size} 枚")
        }
    }

    @Test
    fun renderImageCopiesOpaqueTilesAndLeavesMissingTilesTransparent() {
        val frame = SurfaceFrame(fujiLat, fujiLon, 2.0)
        val level = SurfaceLevel(15, 256)
        val color = 0xFF336699.toInt()
        val opaque = SurfaceRaster.renderImage(frame, level, size = 64) { IntArray(256 * 256) { color } }
        assertTrue(opaque.all { it == color })
        val missing = SurfaceRaster.renderImage(frame, level, size = 64) { null }
        assertTrue(missing.all { it == 0 })
    }

    @Test
    fun renderImageDoesNotDarkenEdgesOfTransparentPixels() {
        // 左半分が透明な黒、右半分が不透明な白のタイル。境目の半透明な画素も白のまま(黒が混ざらない)。
        val frame = SurfaceFrame(fujiLat, fujiLon, 2.0)
        val level = SurfaceLevel(12, 256)
        val tile = IntArray(256 * 256) { if (it % 256 < 128) 0 else 0xFFFFFFFF.toInt() }
        val out = SurfaceRaster.renderImage(frame, level, size = 256) { tile }
        val visible = out.filter { it ushr 24 > 0 }
        assertTrue(visible.isNotEmpty())
        assertTrue(visible.all { it and 0xFFFFFF == 0xFFFFFF })
        assertTrue(out.any { it ushr 24 in 1..254 }, "境目の半透明な画素がありません")
    }

    @Test
    fun clientKeepsFetchedTilesInMemoryAndCountsFailures() = runTest {
        // MockEngine は同時に来た要求を別々のスレッドで受けるので、記録はスレッドを守るリストにする。
        val requested = java.util.Collections.synchronizedList(mutableListOf<String>())
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            requested += path
            when {
                path.endsWith("/1.png") -> respond(byteArrayOf(1, 2, 3))
                path.endsWith("/2.png") -> respondError(HttpStatusCode.NotFound)
                else -> respondError(HttpStatusCode.InternalServerError)
            }
        }
        val client = OnlineSurfaceClient(HttpClient(engine), userAgent = "test")
        val tiles = listOf(SurfaceTile(15, 0, 1), SurfaceTile(15, 0, 2), SurfaceTile(15, 0, 3))
        assertEquals(0, client.cachedTiles(OnlineSurface.GSI_PALE, tiles).size)
        var updates = 0
        val first = client.fetch(OnlineSurface.GSI_PALE, tiles) { updates++ }
        assertEquals(1, updates)
        assertEquals(first.tiles, client.cachedTiles(OnlineSurface.GSI_PALE, tiles))
        assertEquals(null, client.cachedDetail(OnlineSurface.GSI_PALE, tiles))
        assertEquals(first.tiles, client.cachedDetail(OnlineSurface.GSI_PALE, tiles.take(2))?.tiles)
        assertEquals(setOf(SurfaceTile(15, 0, 1)), first.tiles.keys)
        assertContentEquals(byteArrayOf(1, 2, 3), first.tiles.getValue(SurfaceTile(15, 0, 1)))
        // 404 はタイルが無いだけなので失敗に数えない。
        assertEquals(1, first.failed)
        assertEquals(3, requested.size)

        // 取れたタイルと 404 だったタイルは取り直さない。失敗したタイルだけ取り直す。
        val second = client.fetch(OnlineSurface.GSI_PALE, tiles)
        assertEquals(first.tiles.keys, second.tiles.keys)
        assertEquals(listOf("/xyz/pale/15/0/3.png"), requested.drop(3))
    }

    @Test
    fun cacheHoldsJapanWithoutFetchingTilesAgain() = runTest {
        val engine = MockEngine { respond(byteArrayOf(1, 2, 3)) }
        val client = OnlineSurfaceClient(HttpClient(engine), userAgent = "test")
        val map = OnlineSurface.GSI_PALE
        val japan = listOf(6, 8).flatMap { SurfaceTiles.covering(PeakData.COVERAGE, it) }
        assertEquals(601, japan.size)
        for (batch in japan.chunked(40)) client.fetch(map, batch)
        client.fetch(map, listOf(SurfaceTile(15, 0, 1)))
        assertEquals(japan.size, client.cachedDetail(map, japan)?.tiles?.size)
        assertTrue(client.cachedTiles(OnlineSurface.GSI_STD, japan).isEmpty())
        client.fetch(map, japan)
        assertEquals(japan.size + 1, engine.requestHistory.size)
    }

    @Test
    fun cacheBoundsCompressedBytesAndSkipsOversizedTiles() = runTest {
        val client = OnlineSurfaceClient(HttpClient(MockEngine { request ->
            respond(ByteArray(request.url.encodedPath.substringAfterLast('/').substringBefore('.').toInt()))
        }), "test", maxCachedBytes = 6)
        val map = OnlineSurface.GSI_PALE
        val (a, b, c, large, oversized) = listOf(2, 2, 2, 5, 7).mapIndexed { x, size -> SurfaceTile(15, x, size) }
        val tiles = listOf(a, b, c, large, oversized)
        for (tile in listOf(a, b, c)) client.fetch(map, listOf(tile))
        assertEquals(setOf(a, b, c), client.cachedTiles(map, tiles).keys)
        client.fetch(map, listOf(large))
        assertEquals(setOf(large), client.cachedTiles(map, tiles).keys)
        val result = client.fetch(map, listOf(oversized))
        assertEquals(7, result.tiles[oversized]?.size)
        assertEquals(setOf(large), client.cachedTiles(map, tiles).keys)
    }

    @Test
    fun cacheEvictsByLastUseRegardlessOfZoom() = runTest {
        val client = OnlineSurfaceClient(HttpClient(MockEngine { respond(byteArrayOf(1)) }), "test", maxCachedTiles = 2)
        val map = OnlineSurface.GSI_PALE
        val wide = SurfaceTiles.tileAt(36.3, 137.65, 8)
        val close = SurfaceTile(15, 0, 1)
        val next = SurfaceTile(15, 1, 1)
        val tiles = listOf(wide, close, next)
        client.fetch(map, listOf(close))
        client.fetch(map, listOf(wide))
        client.cachedDetail(map, listOf(close))
        client.cachedTiles(map, listOf(wide))
        client.fetch(map, listOf(next))
        assertEquals(setOf(close, next), client.cachedTiles(map, tiles).keys)
        client.fetch(map, listOf(wide))
        assertEquals(setOf(next, wide), client.cachedTiles(map, tiles).keys)
    }

    @Test
    fun clientUsesOnlyKnownTilesWhileNotAllowed() = runTest {
        var allowed = true
        var requests = 0
        val engine = MockEngine {
            requests++
            respond(byteArrayOf(1, 2, 3))
        }
        val client = OnlineSurfaceClient(HttpClient(engine), userAgent = "test", allowed = { allowed })
        val known = SurfaceTile(15, 0, 1)
        val unknown = SurfaceTile(15, 0, 2)
        client.fetch(OnlineSurface.GSI_PALE, listOf(known))

        allowed = false
        val blocked = client.fetch(OnlineSurface.GSI_PALE, listOf(known, unknown))
        assertEquals(setOf(known), blocked.tiles.keys)
        assertEquals(1, blocked.failed)
        assertEquals(1, requests)

        // 通信してよくなったら、足りないタイルを取る。
        allowed = true
        val resumed = client.fetch(OnlineSurface.GSI_PALE, listOf(known, unknown))
        assertEquals(setOf(known, unknown), resumed.tiles.keys)
        assertEquals(2, requests)
    }
}
