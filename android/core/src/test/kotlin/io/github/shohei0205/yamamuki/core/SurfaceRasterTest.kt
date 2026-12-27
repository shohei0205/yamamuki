// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SurfaceRasterTest {
    @Test
    fun cpuPreparesDetailBeforeTheEdgeAndReusesIt() {
        val start = SurfaceRaster.detailFrame(35.0, 139.0, 4.0)
        assertEquals(start, SurfaceRaster.cpuDetailFrame(null, 35.0, 139.0, 4.0))
        assertNull(SurfaceRaster.cpuDetailFrame(start, 35.001, 139.0, 4.0))
        assertFalse(SurfaceRaster.needsRender(start, 35.02, 139.0, 4.0))
        val next = SurfaceRaster.detailFrame(35.02, 139.0, 4.0)
        assertEquals(next, SurfaceRaster.cpuDetailFrame(start, 35.02, 139.0, 4.0))
        assertNull(SurfaceRaster.cpuDetailFrame(next, 35.02, 139.0, 4.0))
        assertEquals(SurfaceRaster.detailFrame(35.02, 139.0, 1.0), SurfaceRaster.cpuDetailFrame(next, 35.02, 139.0, 1.0))
    }

    @Test
    fun forestSplineMeetsWithTheSameSlopeAcrossPixels() {
        val left = intArrayOf(10, 32, 160, 2, 40, 245, 90, 100, 220)
        val right = intArrayOf(32, 160, 180, 40, 245, 30, 100, 220, 90)
        val step = 1e-6
        for (y in listOf(0.0, 0.25, 0.5, 1.0)) {
            val at = SurfaceRaster.forestSpline(left, 1.0, y)
            assertEquals(at, SurfaceRaster.forestSpline(right, 0.0, y), 1e-9)
            val before = (at - SurfaceRaster.forestSpline(left, 1 - step, y)) / step
            val after = (SurfaceRaster.forestSpline(right, step, y) - at) / step
            assertEquals(before, after, 0.001)
        }
        val clearing = IntArray(9) { if (it == 4) 0 else 255 }
        assertTrue(SurfaceRaster.forestSpline(clearing, 0.5, 0.5) < 127.5)
        assertEquals(255.0, SurfaceRaster.forestSpline(IntArray(9) { 255 }, 0.31, 0.58), 1e-9)
    }

    @Test
    fun zoomKeepsTheCenterAndPreparesOneWiderLevel() {
        val frame = SurfaceFrame(35.0, 139.0, 8.0)
        assertTrue(SurfaceRaster.canReuseMotion(frame, 35.0, 139.0, 40.0, zooming = true))
        assertFalse(SurfaceRaster.canReuseMotion(frame, 36.0, 139.0, 40.0, zooming = true))
        val radius = SurfaceRaster.motionRadiusKm(frame, 40.0)
        assertTrue(radius > SurfaceRaster.radiusKm(40.0))
        assertFalse(SurfaceRaster.needsRender(frame.copy(radiusKm = radius), 35.0, 139.0, 40.0, prefetch = true))
        assertEquals(SurfaceRaster.radiusKm(2.0), SurfaceRaster.motionRadiusKm(frame, 2.0))
    }

    @Test
    fun rapidZoomDoesNotCoverFinerPreviewWithOldFinalImage() {
        val old = SurfaceFrame(35.0, 139.0, 128.0)
        val preview = SurfaceFrame(35.0, 139.0, 40.0)
        assertTrue(SurfaceRaster.finerPreview(old, preview, 640, 35.0, 139.0, 10.0))
        assertFalse(SurfaceRaster.finerPreview(old, preview, 320, 35.0, 139.0, 10.0))
        assertFalse(SurfaceRaster.finerPreview(old, preview, 640, 36.0, 139.0, 10.0))
    }

    @Test
    fun detailGridIgnoresGpsNoiseAndKeepsTheViewportCovered() {
        val center = SurfaceRaster.detailFrame(35.0, 139.0, 1.1)
        assertEquals(center, SurfaceRaster.detailFrame(35.0001, 138.9999, 1.1))
        assertFalse(SurfaceRaster.needsRender(center, 35.0001, 138.9999, 1.1))
        assertTrue(SurfaceRaster.needsRender(center, 35.02, 139.0, 1.1))
        assertEquals(35.00025, SurfaceRaster.detailFrame(35.0002, 139.0, 1.1).centerLat)
        assertTrue(center.radiusKm < SurfaceRaster.detailFrame(35.0, 139.0, 2.0).radiusKm)
    }

    @Test
    fun nextTilesStartBeforeTheOldMapLeavesTheScreen() {
        val frame = SurfaceFrame(35.0, 139.0, 2.0)
        assertFalse(SurfaceRaster.needsRender(frame, 35.006, 139.0, 1.0))
        assertTrue(SurfaceRaster.needsRender(frame, 35.006, 139.0, 1.0, prefetch = true))
        assertTrue(SurfaceRaster.canReuseMotion(frame, 35.01, 139.0, 1.0))
        assertFalse(SurfaceRaster.canReuseMotion(frame, 35.02, 139.0, 1.0))
    }

    @Test
    fun zoomKeepsThePreviousImageWhilePreparingTheNextLevel() {
        val frame = SurfaceFrame(35.0, 139.0, 8.0)
        assertTrue(SurfaceRaster.needsRender(frame, 35.0, 139.0, 2.0, prefetch = true))
        assertFalse(SurfaceRaster.needsRender(frame, 35.0, 139.0, 2.0))
        for (range in listOf(1.5, 8.0)) {
            assertTrue(SurfaceRaster.needsRender(frame, 35.0, 139.0, range))
            assertTrue(SurfaceRaster.canReuseMotion(frame, 35.0, 139.0, range))
        }
        assertFalse(SurfaceRaster.canReuseMotion(frame, 35.0, 139.0, 16.0))
    }

    @Test
    fun waterCorrectionChangesGraduallyAtTheBank() {
        fun mask(peak: Int, bank: Int): Int {
            val raw = ByteArray(9)
            raw[3] = peak.toByte()
            raw[4] = 110
            raw[5] = bank.toByte()
            return SurfaceRaster.waterMask(SurfaceTile(10, 909, 403), 3, raw, 2048) { null }[4].toInt() and 255
        }
        for (peak in 161..255) {
            assertTrue(kotlin.math.abs(mask(peak, 160) - mask(peak - 1, 160)) <= 3)
        }
        assertTrue(kotlin.math.abs(mask(210, 110) - mask(210, 111)) <= 2)
    }

    @Test
    fun waterBoundaryKeepsTheBankBetweenParallelChannelsAcrossTiles() {
        // 本流と細い水路の間に、水域の濃さが 1/3 残る中州を置く。
        val row = intArrayOf(255, 255, 85, 187, 0, 50)
        val tile = SurfaceTile(10, 909, 403)
        fun mask(start: Int, side: Int): ByteArray {
            fun data(x: Int) = ByteArray(side * side) { row.getOrElse(x + it % side) { 0 }.toByte() }
            return SurfaceRaster.waterMask(tile, side, data(start), 2048) {
                SurfaceRaster.TileLayers(null, null, data(start + (it.x - tile.x) * side))
            }
        }
        val whole = mask(0, 6)
        val split = mask(0, 3).take(3) + mask(3, 3).take(3)
        assertEquals(whole.take(6), split)
        assertTrue((whole[2].toInt() and 255) < 40)
        assertTrue((whole[3].toInt() and 255) > 200)
        assertTrue((whole[5].toInt() and 255) > 128)
    }


    @Test
    fun gpuViewFollowsPanRotationAndZoom() {
        val frame = SurfaceFrame(0.0, 0.0, 10.0)
        val north = SurfaceRaster.gpuView(frame, 0.0, 0.0, 0.0, 64.0)
        assertEquals(640f, north.u)
        assertEquals(640f, north.v)
        assertEquals(1f, north.cosine)
        val east = SurfaceRaster.gpuView(frame, 0.0, 0.01, 90.0, 128.0)
        assertEquals(711.17f, east.u, 0.2f)
        assertEquals(640f, east.v)
        assertEquals(0f, east.cosine, 0.00001f)
        assertEquals(0.5f, east.sine)
    }

    @Test
    fun shadeDirectionUsesOuterSamplesForThinRidges() {
        // 左上の 2×2 だけでは、どちらの対角線も明暗差がゼロになる。
        val ridge = intArrayOf(180, 60, 60, 60, 180, 60, 60, 60, 180)
        val other = intArrayOf(60, 60, 180, 60, 180, 60, 180, 60, 60)
        val peak = intArrayOf(60, 60, 60, 60, 180, 60, 60, 60, 60)
        val direction = SurfaceRaster.shadeDirection(ridge, 0.25, 0.25)
        assertTrue(direction > 0.95)
        assertEquals(-direction, SurfaceRaster.shadeDirection(other, 0.75, 0.25))
        assertEquals(0.0, SurfaceRaster.shadeDirection(peak, 0.5, 0.5))
        assertEquals(0.0, SurfaceRaster.shadeDirection(IntArray(9) { 128 }, 0.5, 0.5))
        // 接する区画の中心をまたいでも、共有する列が同じなら方向も同じ。
        val next = intArrayOf(60, 60, 30, 180, 60, 0, 60, 180, 200)
        assertEquals(SurfaceRaster.shadeDirection(ridge, 1.0, 0.25), SurfaceRaster.shadeDirection(next, 0.0, 0.25))
    }

    @Test
    fun shadeFollowsEitherDiagonalAcrossFourTiles() {
        val frame = SurfaceFrame(0.0, 0.0, 0.1)
        val level = SurfaceLevel(12, 16)
        val palette = SurfacePalette(ground = 0x808080, forest = 0xFFFFFF, water = 0x0000FF)
        fun draw(corners: IntArray, detail: Boolean): IntArray =
            SurfaceRaster.render(frame, level, palette, SurfaceShade(128, 1.0), 32, sharpen = detail) { tile ->
                val index = (tile.y - 2047) * 2 + tile.x - 2047
                SurfaceRaster.TileLayers(ByteArray(256), ByteArray(256) { corners[index].toByte() }, null)
            }.map { it and 255 }.toIntArray()
        // 赤道と本初子午線の交点で、異なる 4 枚から補間する。
        for (corners in listOf(intArrayOf(180, 60, 180, 180), intArrayOf(60, 180, 180, 180))) {
            val preview = draw(corners, false)
            val detail = draw(corners, true)
            assertTrue(preview[16 * 32 + 16] in 149..151)
            assertTrue(detail[16 * 32 + 16] in 175..180)
            assertTrue(detail.all { it in 60..180 })
        }
        for (corners in listOf(intArrayOf(80, 120, 140, 180), intArrayOf(40, 200, 200, 40))) {
            assertTrue(draw(corners, false).contentEquals(draw(corners, true)))
        }
    }

    @Test
    fun missingTileUsesNearestParentAndPreservesExistingLayers() {
        val tile = SurfaceTile(4, 5, 6)
        val level = SurfaceLevel(4, 3)
        val levels = listOf(1, 3, 2, 4).map { SurfaceLevel(it, 8) }
        val seen = mutableListOf<SurfaceTile>()
        val parent = SurfaceRaster.TileLayers(null, null, ByteArray(64) { it.toByte() })
        val result = SurfaceRaster.tileWithParents(tile, level, levels) { key, _ ->
            seen.add(key)
            parent.takeIf { key.z <= 2 }
        }
        assertEquals(listOf(tile, SurfaceTile(3, 2, 3), SurfaceTile(2, 1, 1)), seen)
        assertEquals(9, result?.water?.size)
        assertEquals(39, result?.water?.get(4)?.toInt())
        assertNull(result?.forest)
        val land = SurfaceRaster.TileLayers(ByteArray(9), null, null)
        assertTrue(land === SurfaceRaster.tileWithParents(tile, level, levels) { key, _ ->
            if (key == tile) land else parent
        })
        assertNull(SurfaceRaster.tileWithParents(tile, level, levels) { _, _ -> null })
    }

    @Test
    fun bosoOffshoreUsesLowerLeftPartOfZoomSeven() {
        val level = SurfaceLevel(10, 384)
        val parent = ByteArray(512 * 512)
        for (y in 255..320) parent.fill(255.toByte(), y * 512, y * 512 + 65)
        val result = SurfaceRaster.tileWithParents(SurfaceTile(10, 912, 404), level, (5..9).map { SurfaceLevel(it, 512) }) { key, _ ->
            if (key == SurfaceTile(7, 114, 50)) SurfaceRaster.TileLayers(null, null, parent) else null
        }
        val water = requireNotNull(result?.water)
        assertEquals(384 * 384, water.size)
        assertTrue(water.all { it == 255.toByte() })
    }

    @Test
    fun parallelDetailReusesCachedTilesAcrossBandsAndFrames() = kotlinx.coroutines.runBlocking {
        val frame = SurfaceFrame(0.0, 0.0, 1500.0)
        val level = SurfaceLevel(4, 16)
        val cache = SurfaceTileCache<IntArray>()
        fun data(key: SurfaceTile) = IntArray(256) { 0xff000000.toInt() or (key.x shl 8) or key.y }
        val expected = SurfaceRaster.renderImage(frame, level, 67, tile = ::data)
        val first = SurfaceRaster.renderImageDetail(frame, level, 67) { key ->
            data(key).also { cache.put(key, it, it.size * 4, coarse = false) }
        }
        val second = SurfaceRaster.renderImageDetail(frame, level, 67) { key ->
            checkNotNull(cache.get(key, coarse = true))
        }
        kotlin.test.assertContentEquals(expected, first)
        kotlin.test.assertContentEquals(expected, second)
    }

    @Test
    fun detailCannotEvictCoarseTilesAndZoomReusesPixels() {
        val cache = SurfaceTileCache<String>(wideBytes = 4, detailBytes = 3)
        val a = SurfaceTile(5, 0, 0)
        val b = SurfaceTile(6, 1, 1)
        val c = SurfaceTile(7, 2, 2)
        val d = SurfaceTile(7, 3, 2)
        cache.put(a, "a", 2, true)
        cache.put(b, "b", 2, false)
        assertEquals("b", cache.get(b, true))
        cache.put(c, "c", 3, false)
        cache.put(d, "d", 3, false)
        assertFalse(cache.contains(c))
        assertTrue(cache.contains(b))
        assertEquals("a", cache.get(a, false))
        cache.put(c, "c", 2, true)
        assertFalse(cache.contains(b))
        assertTrue(cache.contains(a) && cache.contains(d))
        cache.put(b, "large", 5, true)
        assertFalse(cache.contains(b))
        assertTrue(cache.contains(c))
    }

    @Test
    fun previewLooksAheadWithoutLosingTheCurrentView() {
        val old = requireNotNull(SurfaceRaster.previewFrame(null, 35.0, 139.0, 10.0))
        val north = requireNotNull(SurfaceRaster.previewFrame(old, 35.5, 139.0, 10.0))
        assertTrue(north.centerLat > 35.5)
        assertNull(SurfaceRaster.previewFrame(north, 35.5, 139.0, 10.0))
        val south = requireNotNull(SurfaceRaster.previewFrame(north, 35.0, 139.0, 10.0))
        assertTrue(south.centerLat < 35.0)
        assertNull(SurfaceRaster.previewFrame(south, 35.0, 139.0, 10.0))
    }

    @Test
    fun onlinePreviewLeavesMissingTilesEmptyUntilTheSameZoomArrives() {
        val frame = SurfaceFrame(0.0, 0.0, 40.0)
        val fine = IntArray(65536) { grayOf(it and 255) }
        for (surface in OnlineSurface.entries) {
            val level = requireNotNull(SurfaceRaster.chooseLevel(surface.levels, frame))
            val expected = SurfaceRaster.renderImage(frame, level, 64) { fine }
            val seen = mutableSetOf<SurfaceTile>()
            val mixed = SurfaceRaster.renderImage(frame, level, 64) {
                assertTrue(seen.add(it))
                assertEquals(level.z, it.z)
                if (it.x < (1 shl (it.z - 1))) fine else null
            }
            assertEquals(expected[10], mixed[10])
            assertEquals(0, mixed[55])
            val filled = SurfaceRaster.renderImage(frame, level, 64) { assertEquals(level.z, it.z); fine }
            kotlin.test.assertContentEquals(expected, filled)
        }
    }

    @Test
    fun onlineZoomChangesOnlyAfterAllRequestsFinish() {
        assertTrue(SurfaceRaster.canShowTiles(null, 12, false))
        assertTrue(SurfaceRaster.canShowTiles(12, 12, false))
        for (target in listOf(9, 11, 13, 15)) {
            assertFalse(SurfaceRaster.canShowTiles(12, target, false))
            assertTrue(SurfaceRaster.canShowTiles(12, target, true))
        }
    }

    @Test
    fun previewSizeAndTileSelectionStayWithinOneLevel() {
        val frame = SurfaceFrame(0.0, 0.0, 40.0)
        assertEquals(640, SurfaceRaster.previewSizeForMove(null, frame))
        assertEquals(640, SurfaceRaster.previewSizeForMove(frame, frame.copy(centerLat = 0.2)))
        assertEquals(320, SurfaceRaster.previewSizeForMove(frame, frame.copy(centerLat = 1.0)))
        assertEquals(640, SurfaceRaster.previewSizeForMove(frame, frame.copy(centerLat = 1.0), online = true))
        for (surface in OnlineSurface.entries) {
            val level = requireNotNull(SurfaceRaster.chooseLevel(surface.levels, frame))
            val tiles = SurfaceRaster.detailTiles(frame, level)
            assertEquals(256, level.tilePixels)
            assertTrue(tiles.isNotEmpty() && tiles.all { it.z == level.z })
            val tile = SurfaceTiles.tileAt(0.001, -0.001, level.z)
            assertTrue(tile in tiles)
            for (depth in 1..3) assertFalse(SurfaceTiles.tileAt(0.001, -0.001, tile.z - depth) in tiles)
        }
    }

    @Test
    fun previewSurvivesSmallPansAndRefreshesOnLargeChanges() {
        val frame = requireNotNull(SurfaceRaster.previewFrame(null, 35.0, 139.0, 10.0))
        assertEquals(2 * SurfaceRaster.radiusKm(10.0), frame.radiusKm)
        assertNull(SurfaceRaster.previewFrame(frame, 35.01, 139.0, 10.0))
        val wide = frame.copy(radiusKm = 3 * SurfaceRaster.radiusKm(10.0))
        assertNull(SurfaceRaster.previewFrame(wide, 35.0, 139.0, 10.0))
        assertEquals(frame, SurfaceRaster.previewFrame(wide, 35.0, 139.0, 10.0, online = true))
        assertNull(SurfaceRaster.previewFrame(frame, 35.01, 139.0, 10.0, online = true))
        assertTrue(SurfaceRaster.previewFrame(frame, 36.0, 139.0, 10.0) != null)
        assertTrue(SurfaceRaster.previewFrame(frame, 35.0, 139.0, 1.0) != null)
        assertTrue(SurfaceRaster.previewFrame(frame, 35.0, 139.0, 100.0) != null)
    }

    private val fujiLat = 35.3606
    private val fujiLon = 138.7274
    private val z9Levels = (5..9).map { SurfaceLevel(it, 512) }

    @Test
    fun waterNeighborsLoadOnceAndParallelBandsMatchSingleTile() = kotlinx.coroutines.runBlocking {
        val frame = SurfaceFrame(0.0, 0.0, 1500.0)
        val shade = SurfaceShade(128, 1.0)
        val seen = mutableSetOf<SurfaceTile>()
        fun data(key: SurfaceTile, side: Int): SurfaceRaster.TileLayers {
            assertTrue(seen.add(key), "同じタイルを再読込: $key")
            fun mask(a: Int, b: Int) = ByteArray(side * side) { i ->
                val x = key.x * side + i % side
                val y = key.y * side + i / side
                (x * a + y * b).toByte()
            }
            return SurfaceRaster.TileLayers(mask(19, 5), mask(7, 17), mask(11, 13))
        }
        val expected = SurfaceRaster.render(frame, SurfaceLevel(0, 256), gray, shade, 65) { data(it, 256) }
        val split = SurfaceLevel(4, 16)
        val actual = SurfaceRaster.renderDetail(frame, split, gray, shade, 65) { data(it, 16) }
        kotlin.test.assertContentEquals(expected, actual)
        assertTrue(seen.size > 5)
    }

    @Test
    fun waterOutsideTheImageDoesNotLoadMoreNeighbors() = kotlinx.coroutines.runBlocking {
        // 原点は 4 枚の境界。各タイルの外周にも水があるが、画面から遠い側の補正は不要。
        val frame = SurfaceFrame(0.0, 0.0, 300.0)
        val seen = mutableSetOf<SurfaceTile>()
        fun layers(side: Int) = SurfaceRaster.TileLayers(null, null, ByteArray(side * side) { 40 })
        val expected = SurfaceRaster.render(frame, SurfaceLevel(0, 256), gray, null, 65) { layers(256) }
        val actual = SurfaceRaster.renderDetail(frame, SurfaceLevel(4, 16), gray, null, 65) {
            assertTrue(seen.add(it))
            layers(16)
        }
        kotlin.test.assertContentEquals(expected, actual)
        assertEquals(4, seen.size)
    }

    @Test
    fun bandDrawingMatchesSequentialDrawWhenZoomedOut() = kotlinx.coroutines.runBlocking {
        val level = SurfaceLevel(5, 16)
        fun data(key: SurfaceTile) = if (key.x == key.y) null else SurfaceRaster.TileLayers(
            ByteArray(256) { (key.x * 11 + key.y * 13 + it).toByte() }, null, null)
        for (radius in listOf(3200.0, 7500.0)) {
            val frame = SurfaceFrame(0.0, 0.0, radius)
            val expected = SurfaceRaster.render(frame, level, gray, null, 67, tile = ::data)
            val actual = SurfaceRaster.renderDetail(frame, level, gray, null, 67, ::data)
            kotlin.test.assertContentEquals(expected, actual)
        }
    }

    @Test
    fun parallelDrawSharesMissingTilesAndPropagatesErrors() = kotlinx.coroutines.runBlocking {
        val frame = SurfaceFrame(0.0, 0.0, 1500.0)
        val level = SurfaceLevel(4, 16)
        val seen = mutableSetOf<SurfaceTile>()
        val pixels = SurfaceRaster.renderDetail(frame, level, gray, null, 65) {
            assertTrue(seen.add(it))
            null
        }
        assertTrue(pixels.all { it == 0 })
        assertFailsWith<IllegalStateException> {
            SurfaceRaster.renderDetail(frame, level, gray, null, 65) { error("読込失敗") }
        }
        Unit
    }

    @Test
    fun screenViewportKeepsMapOriginAndLimitsLargeImages() {
        val frame = SurfaceFrame(35.0, 139.0, 4.0)
        val observer = MapCenter(35.0, 139.0)
        val center = MapCenter(35.005, 139.003)
        fun view(width: Double, height: Double) =
            SurfaceRaster.screenViewport(frame, observer, center, 37.0, width, height, 2023.0, 900.0)
        assertNull(view(0.0, 0.0))
        val v = checkNotNull(view(1080.0, 2243.0))
        assertEquals(1254, v.width)
        assertEquals(2417, v.height)
        assertEquals(900.0, v.pixelsPerKm)
        val offset = PanGeometry.observerOffset(observer, center, 37.0)
        assertEquals(627.0 + offset.x * 900, v.originX, 1e-6)
        assertEquals(2110.0 - offset.y * 900, v.originY, 1e-6)
        val large = checkNotNull(view(3840.0, 2160.0))
        assertTrue(large.width * large.height < 4_010_000)
        assertTrue(large.pixelsPerKm < 900)
    }

    @Test
    fun bordersCoverExactlyTheOuterPixelAndUseTheFacingEdge() {
        val key = SurfaceTile(12, 100, 200)
        val covered = mutableSetOf<Pair<Int, Int>>()
        assertEquals(8, SurfaceRaster.tileBorders.size)
        for (edge in SurfaceRaster.tileBorders) {
            val neighbor = edge.neighbor(key)
            assertEquals(key.z, neighbor.z)
            for (y in 0 until edge.height) for (x in 0 until edge.width) {
                val u = edge.x + x - 1
                val v = edge.y + y - 1
                assertTrue(u !in 0..255 || v !in 0..255)
                assertTrue(covered.add(u to v))
                assertEquals(u, (neighbor.x - key.x) * 256 + edge.sourceX(true) + x)
                assertEquals(v, (neighbor.y - key.y) * 256 + edge.sourceY(true) + y)
                assertEquals(u.coerceIn(0, 255), edge.sourceX(false) + x)
                assertEquals(v.coerceIn(0, 255), edge.sourceY(false) + y)
            }
        }
        assertEquals(258 * 258 - 256 * 256, covered.size)
    }

    @Test
    fun tileDrawingStepChangesWithScreenScale() {
        val frame = SurfaceFrame(35.69, 139.85, 50.0)
        for (z in 10..13) {
            val tile = SurfaceTiles.tileAt(35.69, 139.85, z)
            val mesh = SurfaceRaster.TileMesh(frame, tile)
            val width = mesh.vertices[2 * mesh.divisions] - mesh.vertices[0]
            val step = mesh.drawingStep(300.0 / width)
            assertEquals(mesh.divisions, step, "z=$z")
            assertEquals(if (z == 10) 4 else mesh.divisions, mesh.drawingStep(700.0 / width), "z=$z")
            assertEquals(mesh.divisions, mesh.drawingStep(1.0))
            assertEquals(1, mesh.drawingStep(100000.0))
        }
    }

    @Test
    fun tileMeshesShareEdgesAndKeepTheMapOrigin() {
        val frame = SurfaceFrame(0.0, 0.0, 2.0)
        for (z in 7..18) {
            val half = 1 shl (z - 1)
            val a = SurfaceRaster.TileMesh(frame, SurfaceTile(z, half - 1, half))
            val b = SurfaceRaster.TileMesh(frame, SurfaceTile(z, half, half))
            val n = a.divisions
            for (y in 0..n) {
                val i = y * (n + 1) * 2
                assertEquals(a.vertices[i + 2 * n], b.vertices[i])
                assertEquals(a.vertices[i + 2 * n + 1], b.vertices[i + 1])
            }
            assertEquals(0f, b.vertices[0], 0.00001f)
            assertEquals(0f, b.vertices[1], 0.00001f)
            assertTrue(b.vertices[2] > 0 && b.vertices[2 * (n + 1) + 1] > 0)
        }
    }

    @Test
    fun screenLeavesMissingTilesTransparentOverPreview() = kotlinx.coroutines.runBlocking<Unit> {
        val frame = SurfaceFrame(0.0, 0.0, 40.0)
        val level = SurfaceLevel(10, 256)
        val view = SurfaceRaster.Viewport(80, 60, 40.0, 30.0, 2.0, 0.0)
        val tile = IntArray(256 * 256) { -1 }
        val pixels = SurfaceRaster.renderImageDetail(frame, level, view = view) {
            if (it.x < 512) tile else null
        }
        assertEquals(80 * 60, pixels.size)
        assertEquals(-1, pixels[30 * 80 + 10])
        assertEquals(0, pixels[30 * 80 + 70])
    }

    @Test
    fun surfaceViewportUsesScreenScaleAndRotatesTheCrop() = kotlinx.coroutines.runBlocking<Unit> {
        val frame = SurfaceFrame(35.0, 139.0, 64.0)
        val level = SurfaceLevel(9, 32)
        fun data(key: SurfaceTile) = SurfaceRaster.TileLayers(
            ByteArray(1024) { (it + key.x + key.y).toByte() }, null, null,
        )
        val full = SurfaceRaster.render(frame, level, gray, null, 128, tile = ::data)
        for (angle in listOf(0.0, 90.0)) {
            val view = SurfaceRaster.Viewport(55, 79, 32.0, 64.0, 1.0, angle)
            val actual = SurfaceRaster.renderViewport(frame, level, gray, null, view, ::data)
            val expected = IntArray(55 * 79) {
                val x = it % 55
                val y = it / 55
                if (angle == 0.0) full[y * 128 + x + 32] else full[(32 + x) * 128 + 127 - y]
            }
            kotlin.test.assertContentEquals(expected, actual)
        }
    }

    @Test
    fun viewportMatchesCropAndRotation() = kotlinx.coroutines.runBlocking<Unit> {
        val frame = SurfaceFrame(35.0, 139.0, 64.0)
        val level = SurfaceLevel(10, 32)
        fun data(key: SurfaceTile) = IntArray(1024) { grayOf((it + key.x + key.y) and 255) }
        val full = SurfaceRaster.renderImage(frame, level, 128, tile = ::data)
        for (angle in listOf(0.0, 90.0)) {
            val view = SurfaceRaster.Viewport(55, 79, 32.0, 64.0, 1.0, angle)
            val keys = SurfaceRaster.imageTiles(frame, level, view = view).toSet()
            val actual = SurfaceRaster.renderImageDetail(frame, level, view = view) {
                check(it in keys)
                data(it)
            }
            val expected = IntArray(55 * 79) {
                val x = it % 55
                val y = it / 55
                if (angle == 0.0) full[y * 128 + x + 32] else full[(32 + x) * 128 + 127 - y]
            }
            kotlin.test.assertContentEquals(expected, actual)
        }
    }

    @Test
    fun onlineBandsShareDecodedAndMissingTiles() = kotlinx.coroutines.runBlocking<Unit> {
        val frame = SurfaceFrame(0.0, 0.0, 1500.0)
        val level = SurfaceLevel(4, 16)
        fun data(key: SurfaceTile) = if (key.x == 7) null else IntArray(256) { (it * 0x1234567) xor key.y }
        val expected = SurfaceRaster.renderImage(frame, level, 67, tile = ::data)
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<SurfaceTile>()
        val actual = SurfaceRaster.renderImageDetail(frame, level, 67) {
            check(seen.add(it))
            data(it)
        }
        kotlin.test.assertContentEquals(expected, actual)
        assertFailsWith<IllegalStateException> {
            SurfaceRaster.renderImageDetail(frame, level, 67) { error("復号失敗") }
        }
    }

    @Test
    fun onlyOfflineEsaUsesSurfaceGpu() {
        val esa = listOf(SurfaceDataset.ESA_WORLDCOVER_Z9, SurfaceDataset.ESA_WORLDCOVER_Z10,
            SurfaceDataset.ESA_WORLDCOVER_Z11, SurfaceDataset.ESA_WORLDCOVER_Z12)
        for (dataset in esa) {
            assertTrue(SurfaceRaster.supportsGpu(dataset, null))
            for (online in OnlineSurface.entries) assertFalse(SurfaceRaster.supportsGpu(dataset, online))
        }
        assertFalse(SurfaceRaster.supportsGpu(SurfaceDataset.GSI_TERRAIN_Z10, null))
        assertFalse(SurfaceRaster.supportsGpu(requireNotNull(SurfaceDataset.of("other-surface")), null))
    }

    @Test
    fun gpuUsesTheSameTilesAndLocalCoordinates() {
        val frame = SurfaceFrame(0.0, 0.0, 1.0)
        val level = SurfaceLevel(12, 16)
        val seen = mutableListOf<SurfaceTile>()
        val input = requireNotNull(SurfaceRaster.gpuInput(frame, level, layers = {
            seen.add(it)
            if (seen.size == 1) SurfaceRaster.TileLayers(ByteArray(256) { 64 }, null, null) else null
        }))
        assertEquals(SurfaceRaster.imageTiles(frame, level), seen)
        val order = SurfaceRaster.detailTiles(frame, level)
        assertEquals(seen.toSet(), order.toSet())
        assertEquals(seen.size, order.size)
        assertEquals(SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, level.z), order.first())
        assertEquals(4, seen.size)
        assertEquals(0xff408000.toInt(), input.pixels[255])
        assertEquals(0, input.pixels[256])
        val center = 12 + input.meta[4] * input.meta[4] / 2 * 2
        assertEquals(16f, Float.fromBits(input.meta[center]))
        assertEquals(16f, Float.fromBits(input.meta[center + 1]))
    }

    @Test
    fun gpuUsesTheSameMaskMagnificationAsCpu() {
        val level = SurfaceLevel(12, 256)
        val radius = SurfaceTiles.metersPerPixel(level, 36.0) * SurfaceRaster.SIZE / 2000.0
        for ((scale, expected) in listOf(0.8 to 256, 1.0 to 256, 2.8125 to 720, 12.0 to 2048)) {
            val input = requireNotNull(SurfaceRaster.gpuInput(SurfaceFrame(36.0, 138.0, radius / scale), level))
            val nodes = input.meta[4]
            assertEquals(12 + 2 * nodes * nodes, input.meta.size)
            assertEquals(expected, input.meta[6])
        }
    }

    @Test
    fun gpuPacksMasksAndLimitsMemoryBeforeLoading() {
        val frame = SurfaceFrame(0.0, 0.0, 1.0)
        val input = requireNotNull(SurfaceRaster.gpuInput(frame, SurfaceLevel(12, 16), shade = SurfaceShade(100, 0.5)) {
            SurfaceRaster.TileLayers(ByteArray(256) { -2 }, null, ByteArray(256) { 7 })
        })
        assertEquals(100, input.meta[7])
        assertTrue(input.pixels.all { it == 0xfffe6407.toInt() })
        assertNull(SurfaceRaster.gpuInput(frame, SurfaceLevel(21, 512)) { error("転送量の上限を超えた") })
    }

    @Test
    fun tileBoundariesDoNotChangePixels() {
        val frame = SurfaceFrame(0.0, 0.0, 1500.0)
        fun draw(level: SurfaceLevel): IntArray {
            val side = level.tilePixels
            return SurfaceRaster.renderImage(frame, level, 64) { tile ->
                IntArray(side * side) { i ->
                    val x = tile.x * side + i % side
                    val y = tile.y * side + i / side
                    0x80330000.toInt() or (x shl 8) or y
                }
            }
        }
        kotlin.test.assertContentEquals(draw(SurfaceLevel(0, 256)), draw(SurfaceLevel(4, 16)))
    }

    @Test
    fun bothRenderersStopBetweenRows() {
        val frame = SurfaceFrame(fujiLat, fujiLon, 20.0)
        val level = SurfaceLevel(9, 16)
        var rows = 0
        val check = { if (++rows == 2) error("中断") }
        assertFailsWith<IllegalStateException> {
            SurfaceRaster.render(frame, level, gray, null, 32, checkCancellation = check) { null }
        }
        assertEquals(2, rows)
        rows = 0
        assertFailsWith<IllegalStateException> {
            SurfaceRaster.renderImage(frame, level, 32, checkCancellation = check) { null }
        }
        assertEquals(2, rows)
    }

    @Test
    fun destinationIsTheInverseOfDistanceAndBearing() {
        for ((distance, bearing) in listOf(0.5 to 0.0, 20.0 to 90.0, 80.0 to 217.0, 250.0 to 315.0)) {
            val (lat, lon) = GeoMath.destination(fujiLat, fujiLon, distance, bearing)
            assertEquals(distance, GeoMath.distanceKm(fujiLat, fujiLon, lat, lon), 1e-6)
            assertEquals(bearing, GeoMath.bearingDeg(fujiLat, fujiLon, lat, lon), 1e-6)
        }
        val (lat, lon) = GeoMath.destination(fujiLat, fujiLon, 0.0, 123.0)
        assertEquals(fujiLat, lat, 1e-9)
        assertEquals(fujiLon, lon, 1e-9)
        // 経度は -180〜180° に収める。
        assertTrue(GeoMath.destination(0.0, 179.9, 100.0, 90.0).second < -179.0)
    }

    @Test
    fun radiusCoversTheScreenWithRoomToMove() {
        for (range in listOf(2.0, 5.0, 15.0, 37.0, 80.0)) {
            val radius = SurfaceRaster.radiusKm(range)
            // 画面に要る半径の 1.5 倍以上で、その √2 倍より狭い。
            assertTrue(radius >= range * SurfaceRaster.REACH * 1.5, "range $range radius $radius")
            assertTrue(radius < range * SurfaceRaster.REACH * 1.5 * 1.4143 || radius == 2.0, "range $range radius $radius")
        }
        // 少しの拡縮では変わらない。
        assertEquals(SurfaceRaster.radiusKm(15.0), SurfaceRaster.radiusKm(15.5))
    }

    @Test
    fun rendersAgainOnlyWhenTheScreenLeavesTheImageOrItIsTooCoarse() {
        val frame = SurfaceFrame(fujiLat, fujiLon, SurfaceRaster.radiusKm(15.0))
        assertTrue(SurfaceRaster.needsRender(null, fujiLat, fujiLon, 15.0))
        assertFalse(SurfaceRaster.needsRender(frame, fujiLat, fujiLon, 15.0))
        // 少し歩いても、少し拡縮しても作り直さない。
        val (nearLat, nearLon) = GeoMath.destination(fujiLat, fujiLon, 3.0, 45.0)
        assertFalse(SurfaceRaster.needsRender(frame, nearLat, nearLon, 15.0))
        assertFalse(SurfaceRaster.needsRender(frame, fujiLat, fujiLon, 18.0))
        assertFalse(SurfaceRaster.needsRender(frame, fujiLat, fujiLon, 8.0))
        // 画面が画像からはみ出すほど動かしたり、遠くまで表示したりしたら作り直す。
        val (farLat, farLon) = GeoMath.destination(fujiLat, fujiLon, 20.0, 45.0)
        assertTrue(SurfaceRaster.needsRender(frame, farLat, farLon, 15.0))
        assertTrue(SurfaceRaster.needsRender(frame, fujiLat, fujiLon, 40.0))
        // 大きく拡大したら、粗すぎるので作り直す。
        assertTrue(SurfaceRaster.needsRender(frame, fujiLat, fujiLon, 3.0))
    }

    @Test
    fun levelIsTheCoarsestOneFinerThanTheImage() {
        fun z(range: Double) = SurfaceRaster.chooseLevel(z9Levels, SurfaceFrame(36.0, 138.0, SurfaceRaster.radiusKm(range)))?.z
        // 表示範囲 15km の画像は 1 画素が約 50m。ズーム 9(約 124m)でも粗いので、最も細かい段を使う。
        assertEquals(9, z(15.0))
        assertEquals(9, z(2.0))
        // 表示範囲 80km の画像は 1 画素が約 280m。ズーム 8(約 247m)で足りる。
        assertEquals(8, z(80.0))
        assertNull(SurfaceRaster.chooseLevel(emptyList(), SurfaceFrame(36.0, 138.0, 20.0)))
    }

    @Test
    fun tilesCoverTheCornersOfTheImage() {
        val frame = SurfaceFrame(fujiLat, fujiLon, 100.0)
        val tiles = SurfaceRaster.tiles(frame, 9).toSet()
        for (bearing in listOf(45.0, 135.0, 225.0, 315.0)) {
            val (lat, lon) = GeoMath.destination(fujiLat, fujiLon, 100.0 * 1.4142, bearing)
            assertTrue(SurfaceTiles.tileAt(lat, lon, 9) in tiles)
        }
    }

    /** 緯度経度が、[frame] の一辺 [size] の画像のどの画素に当たるか(列, 行)。 */
    private fun pixelOf(frame: SurfaceFrame, size: Int, lat: Double, lon: Double): Pair<Int, Int> {
        val d = GeoMath.distanceKm(frame.centerLat, frame.centerLon, lat, lon)
        val b = Math.toRadians(GeoMath.bearingDeg(frame.centerLat, frame.centerLon, lat, lon))
        val i = ((d * kotlin.math.sin(b) + frame.radiusKm) / (frame.radiusKm * 2) * size).toInt()
        val j = ((frame.radiusKm - d * kotlin.math.cos(b)) / (frame.radiusKm * 2) * size).toInt()
        return i to j
    }

    /** 森林の濃さがそのまま灰色の明るさになる配色(地面は黒、森林は白)。水域は青。 */
    private val gray = SurfacePalette(ground = 0x000000, forest = 0xFFFFFF, water = 0x0000FF)

    /** 森林の濃さだけを持つタイル。 */
    private fun forestTile(pixels: Int, value: (Int) -> Int) =
        SurfaceRaster.TileLayers(ByteArray(pixels * pixels) { value(it).toByte() }, null, null)

    /** タイルごとに違う濃さ(20〜219)。 */
    private fun valueOf(tile: SurfaceTile) = 20 + (tile.x * 7 + tile.y * 13) % 200

    private fun grayOf(value: Int) = (0xFF shl 24) or (value shl 16) or (value shl 8) or value

    @Test
    fun renderPutsEachTileWhereItsPlaceIs() {
        val level = SurfaceLevel(9, 16)
        val frame = SurfaceFrame(fujiLat, fujiLon, 80.0)
        val size = 128
        val requested = mutableListOf<SurfaceTile>()
        val image = SurfaceRaster.render(frame, level, gray, null, size, sharpen = false) { tile ->
            requested += tile
            forestTile(16) { valueOf(tile) }
        }
        // 1 枚のタイルにつき 1 回だけ読む。
        assertEquals(requested.size, requested.toSet().size)
        assertTrue(requested.toSet().all { it in SurfaceRaster.tiles(frame, 9).toSet() })
        // タイルの中央は、そのタイルの濃さになる。
        var checked = 0
        for (tile in SurfaceRaster.tiles(frame, 9)) {
            val box = tile.bounds
            val (i, j) = pixelOf(frame, size, (box.north + box.south) / 2, (box.west + box.east) / 2)
            if (i !in 0 until size || j !in 0 until size) continue
            assertEquals(grayOf(valueOf(tile)), image[j * size + i], "tile $tile")
            checked++
        }
        assertTrue(checked >= 4, "確かめたタイル $checked 枚")
        // 中心は画像の中央、北は上、東は右。
        assertEquals(size / 2 to size / 2, pixelOf(frame, size, fujiLat, fujiLon))
        val (northLat, northLon) = GeoMath.destination(fujiLat, fujiLon, 40.0, 0.0)
        assertTrue(pixelOf(frame, size, northLat, northLon).second < size / 2)
        val (eastLat, eastLon) = GeoMath.destination(fujiLat, fujiLon, 40.0, 90.0)
        assertTrue(pixelOf(frame, size, eastLat, eastLon).first > size / 2)
    }

    @Test
    fun renderInterpolatesBetweenPixels() {
        // 右へ行くほど濃くなるタイル(列 × 10)。画像を元の画素より細かく作ると、間の値で埋まる。
        val level = SurfaceLevel(9, 16)
        val frame = SurfaceFrame(fujiLat, fujiLon, 8.0)
        val size = 96
        val tile = SurfaceTiles.tileAt(fujiLat, fujiLon, 9)
        val image = SurfaceRaster.render(frame, level, gray, null, size, sharpen = false) { forestTile(16) { index -> index % 16 * 10 } }
        val values = mutableSetOf<Int>()
        for (i in 0 until size) {
            val east = (i + 0.5) / size * 16.0 - 8.0
            val (lat, lon) = GeoMath.destination(fujiLat, fujiLon, kotlin.math.abs(east), if (east >= 0) 90.0 else 270.0)
            if (SurfaceTiles.tileAt(lat, lon, 9) != tile) continue
            val column = (SurfaceTiles.worldU(lon) * 512 - tile.x) * 16 - 0.5
            if (column < 0.5 || column > 14.5) continue
            val value = image[size / 2 * size + i] and 0xFF
            assertEquals(column * 10, value.toDouble(), 2.0, "列 $i")
            assertEquals(0xFF, image[size / 2 * size + i] ushr 24)
            values += value
        }
        // 元の 16 段より細かい値が出ている。
        assertTrue(values.size > 20, "濃さの値 ${values.size} 種類")
    }

    @Test
    fun renderLeavesMissingTilesTransparent() {
        val level = SurfaceLevel(9, 8)
        val frame = SurfaceFrame(fujiLat, fujiLon, 40.0)
        val center = SurfaceTiles.tileAt(fujiLat, fujiLon, 9)
        val palette = SurfacePalette(ground = 0x445566, forest = 0x112233, water = 0x0000FF)
        val image = SurfaceRaster.render(frame, level, palette, null, 32) { tile -> if (tile == center) forestTile(8) { 255 } else null }
        assertEquals(0xFF112233.toInt(), image[16 * 32 + 16])
        assertTrue(image.any { it == 0 })
        // データの無いタイルとの境目は透明度だけが変わり、色は混ざらない。
        assertTrue(image.all { it == 0 || it and 0xFFFFFF == 0x112233 })
        // 大きさの合わないタイルは受け取らない。
        assertFailsWith<IllegalArgumentException> {
            SurfaceRaster.render(frame, level, palette, null, 32) { SurfaceRaster.TileLayers(ByteArray(10), null, null) }
        }
    }

    @Test
    fun sharpeningNarrowsTheEdgeOfAMagnifiedMask() {
        // 左半分が森林、右半分が森林なしのタイル。元の 1 画素が画像の十画素ほどに拡大される。
        val level = SurfaceLevel(9, 16)
        val frame = SurfaceFrame(fujiLat, fujiLon, 40.0)
        val size = 192
        val edge = { _: SurfaceTile -> forestTile(16) { index -> if (index % 16 < 8) 255 else 0 } }
        val soft = SurfaceRaster.render(frame, level, gray, null, size, sharpen = false, tile = edge)
        val sharp = SurfaceRaster.render(frame, level, gray, null, size, sharpen = true, tile = edge)
        fun middle(image: IntArray) = (0 until size).count { (image[size / 2 * size + it] and 0xFF) in 30..225 }
        assertTrue(middle(soft) >= 8, "補間だけの境目 ${middle(soft)} 画素")
        assertTrue(middle(sharp) * 3 < middle(soft), "鋭くした境目 ${middle(sharp)} 画素、補間だけ ${middle(soft)} 画素")
        // 森林と森林なしの面積はほぼ変わらない。
        fun forestShare(image: IntArray) = image.count { (it and 0xFF) >= 128 }
        assertEquals(forestShare(soft).toDouble(), forestShare(sharp).toDouble(), size * size * 0.02)
        // 拡大しないとき(画像のほうが粗いとき)は補間のまま。
        val coarse = SurfaceFrame(fujiLat, fujiLon, 4000.0)
        assertEquals(1.0, SurfaceRaster.magnification(coarse, level, size))
        assertTrue(SurfaceRaster.magnification(frame, level, size) > 4.0)
    }

    @Test
    fun sharpeningKeepsAThinWater() {
        // 1 画素だけの細い水域(濃さ 100)。補間のままだと薄い線になるが、鋭くすると消えずにはっきり残る。
        val level = SurfaceLevel(9, 16)
        val frame = SurfaceFrame(fujiLat, fujiLon, 40.0)
        val size = 192
        val river = { _: SurfaceTile ->
            SurfaceRaster.TileLayers(
                ByteArray(256) { 0 },
                null,
                ByteArray(256) { if (it % 16 == 8) 100 else 0 },
            )
        }
        fun maxBlue(image: IntArray) = image.maxOf { it and 0xFF }
        assertTrue(maxBlue(SurfaceRaster.render(frame, level, gray, null, size, sharpen = false, tile = river)) <= 110)
        assertTrue(maxBlue(SurfaceRaster.render(frame, level, gray, null, size, sharpen = true, tile = river)) >= 200)
    }

    @Test
    fun noWaterStaysClearAtAnyMagnification() {
        // 水域が無い(濃さ 0)場所と、ごく薄い場所(濃さ 8)は、拡大の倍率が小さくても青くならない。
        val level = SurfaceLevel(9, 16)
        val size = 192
        for (radius in listOf(30.0, 80.0, 150.0, 250.0, 400.0)) {
            val frame = SurfaceFrame(fujiLat, fujiLon, radius)
            for (faint in listOf(0, 8)) {
                val tile = { _: SurfaceTile -> SurfaceRaster.TileLayers(ByteArray(256), null, ByteArray(256) { faint.toByte() }) }
                val image = SurfaceRaster.render(frame, level, gray, null, size, sharpen = true, tile = tile)
                assertTrue(image.all { it and 0xFF <= 8 }, "半径 $radius km、濃さ $faint で青い画素がある(倍率 ${SurfaceRaster.magnification(frame, level, size)})")
            }
        }
    }

    @Test
    fun sharpeningKeepsAFaintRiverVisible() {
        // データの中で薄く入っている川(濃さ 50、約 0.2)も、補間のままより濃く、途切れずに見える。
        val level = SurfaceLevel(9, 16)
        val frame = SurfaceFrame(fujiLat, fujiLon, 40.0)
        val size = 192
        val river = { _: SurfaceTile ->
            SurfaceRaster.TileLayers(ByteArray(256), null, ByteArray(256) { if (it % 16 == 8) 50 else 0 })
        }
        fun maxBlue(image: IntArray) = image.maxOf { it and 0xFF }
        assertTrue(maxBlue(SurfaceRaster.render(frame, level, gray, null, size, sharpen = false, tile = river)) <= 60)
        assertTrue(maxBlue(SurfaceRaster.render(frame, level, gray, null, size, sharpen = true, tile = river)) >= 120)
    }
}
