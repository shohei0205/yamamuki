// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.OnlineSurfaceClient
import io.github.shohei0205.yamamuki.core.PanoramaCover
import io.github.shohei0205.yamamuki.core.SurfaceFrame
import io.github.shohei0205.yamamuki.core.SurfaceTiles
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import io.github.shohei0205.yamamuki.data.SurfaceTileSource
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SubstitutingSurfaceRendererTest {
    private val frame = SurfaceFrame(36.5, 137.6, 10.0)

    private class Fixed(private val image: SurfaceImage?) : SurfaceRenderer {
        override suspend fun render(frame: SurfaceFrame): SurfaceImage? = image
    }

    private fun image(complete: Boolean = true) =
        SurfaceImage(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap(), frame, complete)

    private fun render(map: SurfaceImage?, offline: SurfaceImage?, connected: Boolean) =
        runBlocking { SubstitutingSurfaceRenderer(Fixed(map), Fixed(offline)) { connected }.render(frame) }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun failedMapRequestStopsRetryingWhenTheViewportChanges() = withMap(status = 503) { renderer, requests ->
        val view = SurfaceRaster.Viewport(320, 480, 160.0, 300.0, 200.0, 45.0)
        val target = SurfaceRaster.onlineFrame(OnlineSurface.GSI_PALE, 36.5, 137.6, 4.0, 800.0)
        var waits = 0
        assertNull(renderer.screenMap(target, view, true) {
            waits++
            false
        })
        assertEquals(1, waits)
        assertEquals(SurfaceRaster.screenTiles(target, view).size, requests.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun screenMapFetchesOnlyViewportTilesAndReusesThemOffline() = withMap { renderer, requests ->
        val map = OnlineSurface.GSI_PALE
        val view = SurfaceRaster.Viewport(320, 480, 160.0, 300.0, 200.0, 45.0)
        val frame = SurfaceRaster.onlineFrame(map, 36.5, 137.6, 4.0, 800.0)
        val keys = SurfaceRaster.screenTiles(frame, view)
        assertNull(renderer.screenMap(frame, view, connected = false))
        assertEquals(0, requests.get())
        val made = requireNotNull(renderer.screenMap(frame, view, connected = true))
        assertEquals(keys.first().z, made.zoom)
        assertEquals(keys.size, made.tiles?.size)
        assertEquals(keys.size, requests.get())
        // 移動先の高精細タイルが足りないときも、元の地図と重なる部分はそのまま表示する。
        val moved = frame.copy(centerLon = frame.centerLon + 0.01)
        assertSame(made, renderer.retainedScreenMap(moved))
        assertNull(renderer.screenMap(moved, view.copy(originX = -400.0), connected = false))
        assertSame(made, renderer.retainedScreenMap(moved))
        assertNull(renderer.retainedScreenMap(moved.copy(radiusKm = 20.0)))
        val saved = requireNotNull(renderer.screenMap(frame, view, connected = false))
        assertSame(made.tiles?.first(), saved.tiles?.first())
        assertEquals(keys.size, requests.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun returningFromKyushuRestoresHokkaidoBeforeFetchingMissingEdges() = withMap { renderer, requests ->
        val north = SurfaceRaster.onlineFrame(OnlineSurface.GSI_PALE, 43.06, 141.35, 640.0, 1800.0)
        val south = SurfaceRaster.onlineFrame(OnlineSurface.GSI_PALE, 32.8, 130.7, 640.0, 1800.0)
        val view = SurfaceRaster.Viewport(1200, 2400, 600.0, 2100.0, 1800.0 / 640, 0.0)
        val first = requireNotNull(renderer.screenMap(north, view, true))
        val known = requireNotNull(first.tiles).map { it.mesh.tile }.toSet()
        requireNotNull(renderer.screenMap(south, view, true))
        val before = requests.get()
        val shifted = view.copy(originX = -300.0)
        val wanted = SurfaceRaster.screenTiles(north, shifted)
        val partial = requireNotNull(renderer.cachedScreenMap(north, shifted))
        assertEquals(false, partial.complete)
        assertEquals(known.intersect(wanted.toSet()), partial.tiles?.map { it.mesh.tile }?.toSet())
        assertSame(partial, renderer.retainedScreenMap(north))
        val restored = requireNotNull(renderer.cachedScreenMap(north, view))
        assertEquals(true, restored.complete)
        assertEquals(known, restored.tiles?.map { it.mesh.tile }?.toSet())
        assertEquals(before, requests.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onlineBaseCompletesBeforeMarginIsRequested() = withMap { renderer, requests ->
        val view = SurfaceRaster.Viewport(1600, 2400, 800.0, 2000.0, 1800.0 / 350, 45.0, margin = 240)
        val target = SurfaceRaster.onlineFrame(OnlineSurface.GSI_PALE, 36.3, 137.65, 350.0, 1800.0)
            .copy(onlineView = view)
        val visible = SurfaceRaster.screenTiles(target, view.visible()).toSet()
        val all = visible + SurfaceRaster.screenTiles(target, view)
        assertTrue(all.size > visible.size)
        val made = requireNotNull(renderer.render(target))
        assertTrue(made.complete)
        assertEquals(visible, made.tiles?.map { it.mesh.tile }?.toSet())
        assertEquals(visible.size, requests.get())
        renderer.prefetchMargin(target, view)
        assertEquals(all.size, requests.get())
        assertEquals(all, renderer.retainedScreenMap(target)?.drawTiles?.map { it.mesh.tile }?.toSet())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun panningRetainsDrawableTilesWithoutExtraRequests() = withMap { renderer, requests ->
        val frame = SurfaceRaster.onlineFrame(OnlineSurface.GSI_PALE, 36.3, 137.65, 350.0, 1800.0)
        val view = SurfaceRaster.Viewport(1200, 2400, 600.0, 2100.0, 1800.0 / 350, 0.0)
        val first = requireNotNull(renderer.screenMap(frame, view, true))
        val shifted = view.copy(originX = -300.0)
        val moved = requireNotNull(renderer.screenMap(frame, shifted, true))
        val requested = SurfaceRaster.screenTiles(frame, shifted).toSet()
        val outside = requireNotNull(first.tiles).filter { it.mesh.tile !in requested }
        assertTrue(outside.isNotEmpty())
        assertEquals(requested, moved.tiles?.map { it.mesh.tile }?.toSet())
        assertTrue(requireNotNull(moved.drawTiles).containsAll(outside))
        assertEquals(requested.size + outside.size, requests.get())
        val restored = requireNotNull(renderer.screenMap(frame, view, false))
        assertEquals(first.tiles.map { it.mesh.tile }, restored.tiles?.map { it.mesh.tile })
        assertEquals(requested.size + outside.size, requests.get())
    }

    private fun withMap(status: Int = 200, test: suspend (OnlineSurfaceRenderer, AtomicInteger) -> Unit) = runBlocking<Unit> {
        val png = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val requests = AtomicInteger()
        val http = HttpClient(OkHttp) {
            engine {
                addInterceptor { chain ->
                    requests.incrementAndGet()
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status)
                        .message("OK").body(png.toResponseBody()).build()
                }
            }
        }
        try {
            val map = OnlineSurface.GSI_PALE
            val renderer = OnlineSurfaceRenderer(OnlineSurfaceClient(http, "test"), map)
            test(renderer, requests)
        } finally {
            http.close()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun underlayReadsOnlyWaterFromSurfaceDatabase() {
        val file = File.createTempFile("surface", ".db")
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL("CREATE TABLE datasets(dataset_key INTEGER, id TEXT, kind TEXT)")
                db.execSQL("INSERT INTO datasets VALUES(1, 'test', 'surface')")
                db.execSQL("CREATE TABLE surface_layers(dataset_key INTEGER, layer_key INTEGER, id TEXT, role TEXT, settings_json TEXT)")
                db.execSQL("CREATE TABLE surface_levels(dataset_key INTEGER, layer_key INTEGER, z INTEGER, tile_pixels INTEGER)")
                db.execSQL("CREATE TABLE surface_tiles(dataset_key INTEGER, layer_key INTEGER, z INTEGER, x INTEGER, y INTEGER, payload BLOB)")
                val bytes = ByteArrayOutputStream()
                val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
                for ((key, name) in listOf("forest", "hillshade", "water").withIndex()) {
                    val role = if (name == "hillshade") name else "mask"
                    db.execSQL("INSERT INTO surface_layers VALUES(1, ?, ?, ?, NULL)", arrayOf<Any>(key, name, role))
                    db.execSQL("INSERT INTO surface_levels VALUES(1, ?, 1, 2)", arrayOf(key))
                    db.execSQL("INSERT INTO surface_tiles VALUES(1, ?, 1, 1, 0, ?)", arrayOf<Any>(key, bytes.toByteArray()))
                }
            }
            fun read(waterOnly: Boolean) = SurfaceTileSource(file, "test", waterOnly).use { source ->
                requireNotNull(source.tile(SurfaceTiles.tileAt(35.0, 139.0, 1), source.levels.single(), hillshade = true))
            }
            val underlay = read(true)
            assertNull(underlay.forest)
            assertNull(underlay.hillshade)
            assertEquals(4, underlay.water?.size)
            val offline = read(false)
            assertEquals(4, offline.forest?.size)
            assertEquals(4, offline.hillshade?.size)
            assertEquals(4, offline.water?.size)
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transparentMapPixelsHideLabelsFromLowerZoom() {
        val clear = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val tile = paddedTile(clear, List(8) { null })
        val ground = 0xFF000000.toInt() or PanoramaCover.DIAL_GROUND_RGB
        assertEquals(ground, tile.getPixel(128, 128))
        assertEquals(ground, tile.getPixel(0, 0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transparentMapTileHidesUnderlay() {
        val transparent = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val tile = paddedTile(transparent, List(SurfaceRaster.tileBorders.size) { null })
        assertEquals(0xFFFFF4D8.toInt(), tile.getPixel(128, 128))
        assertEquals(0xFFFFF4D8.toInt(), tile.getPixel(0, 0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun adjacentTilesInterpolateAcrossTheSharedEdge() {
        fun solid(color: Int) = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val black = solid(Color.BLACK)
        val white = solid(Color.WHITE)
        val center = SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, 14)
        val edges = SurfaceRaster.tileBorders
        val first = paddedTile(black, List(edges.size) { null })
        val left = paddedTile(first, edges.map { if (it.neighbor(center).x > center.x) white else null })
        val right = paddedTile(white, edges.map { if (it.neighbor(center).x < center.x) left else null })
        assertEquals(Color.BLACK, first.getPixel(257, 10))
        assertEquals(Color.WHITE, left.getPixel(257, 10))
        assertEquals(Color.BLACK, right.getPixel(0, 10))
        // 8 倍に拡大し、境界の両側が 1 枚の画像と同じ勾配でつながることを確かめる。
        val result = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        for ((index, bitmap) in listOf(left, right).withIndex()) {
            val mesh = SurfaceRaster.TileMesh(frame, center)
            val x = 8f + (index - 1) * 2048
            floatArrayOf(x, 0f, x + 2048, 0f, x, 2048f, x + 2048, 2048f).copyInto(mesh.vertices)
            MapTile(bitmap, mesh).draw(canvas)
        }
        for (x in 0 until 16) {
            val color = result.getPixel(x, 10)
            assertEquals(255, Color.alpha(color))
            val expected = ((x - 3.5) * 255 / 8).coerceIn(0.0, 255.0)
            assertEquals(expected, Color.red(color).toDouble(), 2.0)
        }
    }

    @Test
    fun screenUsesDetailTilesAndKeepsPreviewSeparate() {
        val bitmap = Bitmap.createBitmap(IntArray(256 * 256) { -1 }, 256, 256, Bitmap.Config.ARGB_8888)
        val mesh = SurfaceRaster.TileMesh(frame, SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, 10))
        val tiles = listOf(MapTile(bitmap, mesh))
        val base = SurfaceImage(null, frame, tiles = tiles)
        val preview = image(complete = false)
        val layers = SurfaceLayers(base, preview)
        assertNull(layers.detail?.bitmap)
        assertSame(tiles, layers.detail?.tiles)
        val direct = requireNotNull(layers.detail?.tiles).single()
        assertSame(bitmap, direct.bitmap)
        assertEquals(256, direct.bitmap.width)
        assertEquals(256, direct.bitmap.height)
        assertEquals(-1, direct.bitmap.getPixel(27, 60))
        assertSame(preview, layers.preview)
        assertSame(mesh, direct.mesh)
        assertNull(layers.preview?.tiles)
    }

    @Test
    fun partialScreenLeavesMissingTilesTransparentForPreview() {
        val tiles = emptyList<MapTile>()
        val partial = SurfaceImage(null, frame, complete = false, tiles = tiles)
        val result = requireNotNull(render(partial, null, connected = true))
        assertEquals(false, result.complete)
        assertNull(result.bitmap)
        assertSame(tiles, result.tiles)
        assertEquals(0, result.tiles?.size)
    }

    @Test
    fun keepsMapWhenAllTilesAreRemembered() {
        val map = image()
        assertSame(map, render(map, image(), connected = false))
    }

    @Test
    fun substitutesOfflineDataWhenMapIsMissingOutOfRange() {
        val offline = image()
        for (map in listOf(null, image(complete = false))) {
            val made = render(map, offline, connected = false)
            assertSame(offline.bitmap, made?.bitmap)
            assertEquals(true, made?.substitute)
        }
    }

    @Test
    fun doesNotSubstituteWhileConnected() {
        val partial = image(complete = false)
        assertSame(partial, render(partial, image(), connected = true))
        assertNull(render(null, image(), connected = true))
    }

    @Test
    fun keepsPartialMapWithoutOfflineImage() {
        val partial = image(complete = false)
        assertSame(partial, render(partial, null, connected = false))
    }
}
