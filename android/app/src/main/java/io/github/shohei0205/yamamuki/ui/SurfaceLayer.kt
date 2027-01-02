// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.OnlineSurfaceClient
import io.github.shohei0205.yamamuki.core.SurfaceFrame
import io.github.shohei0205.yamamuki.core.SurfacePalette
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import io.github.shohei0205.yamamuki.core.MapCoverage
import io.github.shohei0205.yamamuki.core.SurfaceTile
import io.github.shohei0205.yamamuki.core.SurfaceTileCache
import io.github.shohei0205.yamamuki.data.SurfaceTileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 方位盤の背景に貼る地表の画像と、その範囲。[complete] が false なら、通信に失敗して取れなかったタイルがあり、
 * その場所は透明になっている(しばらくしてから作り直す)。[substitute] は、圏外で地図を描けず、代わりに地表データで作った画像。
 */
class SurfaceImage(
    val bitmap: ImageBitmap?,
    val frame: SurfaceFrame,
    val complete: Boolean = true,
    val substitute: Boolean = false,
    val tiles: List<MapTile>? = null,
    val drawTiles: List<MapTile>? = tiles,
    val zoom: Int? = null,
    val coverage: MapCoverage? = null,
)

data class SurfaceLayers(
    val detail: SurfaceImage?,
    val preview: SurfaceImage?,
    val source: SurfaceRenderer? = null,
    val wider: SurfaceImage? = null,
    val connected: Boolean = false,
    val underlay: SurfaceImage? = null,
) {
    val substitute get() = detail?.substitute == true
}

private data class Viewport(val lat: Double, val lon: Double, val rangeKm: Double)

// 頂点は元のタイルの位置に固定し、画像の四辺の 1 画素は補間のときだけ参照する。
private class TileTexture(divisions: Int) {
    val uv = FloatArray((divisions + 1) * (divisions + 1) * 2)
    val indices = ShortArray(divisions * divisions * 6)

    init {
        val step = OnlineSurface.TILE_PIXELS.toFloat() / divisions
        var i = 0
        for (y in 0..divisions) for (x in 0..divisions) {
            val a = y * (divisions + 1) + x
            uv[2 * a] = 1 + x * step
            uv[2 * a + 1] = 1 + y * step
            if (x == divisions || y == divisions) continue
            val c = a + divisions + 1
            for (index in intArrayOf(a, a + 1, c, c + 1, c, a + 1)) indices[i++] = index.toShort()
        }
    }
}

private val tileTextures = listOf(1, 2, 4, 8).associateWith { TileTexture(it) }

class MapTile(val bitmap: Bitmap, val mesh: SurfaceRaster.TileMesh) {
    val bounds = android.graphics.RectF().apply {
        val v = mesh.vertices
        set(v[0], v[1], v[0], v[1])
        for (i in 2 until v.size step 2) union(v[i], v[i + 1])
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    fun draw(canvas: Canvas, step: Int = 1) {
        val singleDraw = Build.VERSION.SDK_INT >= 29 || !canvas.isHardwareAccelerated
        val divisions = if (singleDraw) mesh.divisions else mesh.divisions / step
        val texture = tileTextures.getValue(divisions)
        val vertices = mesh.vertices
        val indices = texture.indices
        if (singleDraw) {
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertices.size, vertices, 0,
                texture.uv, 0, null, 0, indices, 0, indices.size, paint)
            return
        }
        // Android 9 以前のハードウェア Canvas では drawVertices を使えない。
        val from = FloatArray(6)
        val to = FloatArray(6)
        val matrix = Matrix()
        val triangle = Path()
        for (start in indices.indices step 3) {
            for (i in 0..2) {
                val index = indices[start + i].toInt()
                texture.uv.copyInto(from, i * 2, index * 2, index * 2 + 2)
                val x = index % (divisions + 1)
                val y = index / (divisions + 1)
                val p = 2 * step * (y * (mesh.divisions + 1) + x)
                vertices.copyInto(to, i * 2, p, p + 2)
            }
            if (!matrix.setPolyToPoly(from, 0, to, 0, 3)) continue
            triangle.rewind()
            triangle.moveTo(from[0], from[1])
            triangle.lineTo(from[2], from[3])
            triangle.lineTo(from[4], from[5])
            triangle.close()
            canvas.save()
            canvas.concat(matrix)
            canvas.drawPath(triangle, paint)
            canvas.restore()
        }
    }
}

/**
 * 方位盤に貼る地表の画像を作るもの。地表データ([FileSurfaceRenderer])と、通信して取る地図([OnlineSurfaceRenderer])がある。
 * 地形データは方位盤の代わりに眺望に使う([PanoramaBuilder])。
 */
interface SurfaceRenderer {
    val previewRevision: Int get() = 0
    suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int): SurfaceImage? = null

    /** [frame] の画像を作る。作れなければ null。 */
    suspend fun render(frame: SurfaceFrame): SurfaceImage?

    suspend fun close() {}
}

/**
 * 地表データの SQLite から、方位盤に貼る画像を作る。SQLite は最初に画像を作るときに開く。
 * 詳細画像の完成を待たずに広域画像を作れるよう、読み取り専用の接続を分け、復号したタイルは共有する。
 */
class FileSurfaceRenderer(
    private val file: File, private val datasetId: String, hillshade: Boolean, waterOnly: Boolean = false,
) : SurfaceRenderer {
    // 地図の下地は圏外用の地表と接続・キャッシュを分け、水域だけを読む。
    internal fun mapUnderlay() = FileSurfaceRenderer(file, datasetId, hillshade = false, waterOnly = true)

    private val decoded = SurfaceTileCache<SurfaceRaster.TileLayers>()
    private val wide = SurfaceImageReader(file, datasetId, hillshade, decoded, waterOnly)
    private val detail = SurfaceImageReader(file, datasetId, hillshade, decoded, waterOnly)

    override suspend fun render(frame: SurfaceFrame) = detail.make(frame, SurfaceRaster.SIZE)
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int) = wide.make(frame, size)

    internal var screens by mutableStateOf<List<ScreenSurface>>(emptyList())
        private set

    internal var backdrop by mutableStateOf<ScreenSurface?>(null)
        private set

    internal var moving by mutableStateOf<ScreenSurface?>(null)
        private set

    private suspend fun prepareMoving(frame: SurfaceFrame, rangeKm: Double) {
        val next = SurfaceRaster.cpuDetailFrame(moving?.frame, frame.centerLat, frame.centerLon, rangeKm) ?: return
        val size = 1024
        val bitmap = wide.make(next, size)?.bitmap ?: return
        moving = ScreenSurface(next, SurfaceRaster.backdropViewport(next, size), bitmap)
    }

    internal suspend fun prepareBackdrop(frame: SurfaceFrame, rangeKm: Double) {
        val old = backdrop?.frame
        val next = SurfaceRaster.previewFrame(old, frame.centerLat, frame.centerLon, rangeKm)
        if (next != null) {
            val size = SurfaceRaster.previewSizeForMove(old, next)
            val bitmap = wide.make(next, size)?.bitmap ?: return
            backdrop = ScreenSurface(next, SurfaceRaster.backdropViewport(next, size), bitmap)
        }
        prepareMoving(frame, rangeKm)
    }

    internal fun reuseScreen(frame: SurfaceFrame, view: SurfaceRaster.Viewport): Boolean {
        val hit = screens.firstOrNull { it.frame == frame && it.view == view } ?: return false
        if (hit !== screens.first()) screens = hit.addingTo(screens)
        return true
    }

    internal suspend fun screen(frame: SurfaceFrame, view: SurfaceRaster.Viewport) {
        val reader = if (view.margin == 0) detail else wide
        val bitmap = reader.make(frame, SurfaceRaster.SIZE, view)?.bitmap ?: return
        screens = ScreenSurface(frame, view, bitmap).addingTo(screens)
    }

    override suspend fun close() {
        wide.close()
        detail.close()
    }
}

private class SurfaceImageReader(
    private val file: File,
    private val datasetId: String,
    private val hillshade: Boolean,
    private val decoded: SurfaceTileCache<SurfaceRaster.TileLayers>,
    private val waterOnly: Boolean,
) {
    private val palette = if (waterOnly) SurfacePalette.MAP_UNDERLAY else SurfacePalette.DIAL

    private val mutex = Mutex()
    private var source: SurfaceTileSource? = null

    suspend fun make(frame: SurfaceFrame, size: Int, view: SurfaceRaster.Viewport? = null): SurfaceImage? = mutex.withLock {
        withContext(Dispatchers.Default) {
            val source = source ?: SurfaceTileSource(file, datasetId, waterOnly).also { source = it }
            val preview = size != SurfaceRaster.SIZE
            val level = SurfaceRaster.chooseLevel(source.levels, frame, size, view) ?: return@withContext null
            val shade = source.shade.takeIf { hillshade }
            val missing = mutableSetOf<SurfaceTile>()
            fun load(tile: SurfaceTile) = SurfaceRaster.tileWithParents(tile, level, source.levels) { key, zoom ->
                coroutineContext.ensureActive()
                val coarse = preview || zoom.z < level.z
                if (key in missing) return@tileWithParents null
                decoded.get(key, coarse) ?: source.tile(key, zoom, hillshade)?.also {
                    val bytes = (it.forest?.size ?: 0) + (it.hillshade?.size ?: 0) + (it.water?.size ?: 0)
                    decoded.put(key, it, bytes, coarse)
                } ?: run {
                    missing.add(key)
                    null
                }
            }
            val pixels = if (view != null) {
                SurfaceRaster.renderViewport(frame, level, palette, shade, view, ::load)
            } else if (preview) {
                SurfaceRaster.render(
                    frame, level, palette, shade, size, sharpen = false,
                    checkCancellation = { coroutineContext.ensureActive() }, tile = ::load,
                )
            } else {
                SurfaceRaster.renderDetail(frame, level, palette, shade, size, ::load)
            }
            coroutineContext.ensureActive()
            SurfaceImage(Bitmap.createBitmap(pixels, view?.width ?: size, view?.height ?: size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame)
        }
    }

    suspend fun close() = mutex.withLock {
        source?.close()
        source = null
    }
}

// 表示済みの画像には書き込まない。元の 256 画素と、既に余白を付けた画像のどちらからもコピーできる。
internal fun paddedTile(center: Bitmap, neighbors: List<Bitmap?>): Bitmap {
    val side = OnlineSurface.TILE_PIXELS
    val result = Bitmap.createBitmap(side + 2, side + 2, Bitmap.Config.ARGB_8888)
    // 画面用タイルの透明な部分から、下の地図の文字や道路が透けないようにする。
    result.eraseColor(0xFF000000.toInt() or SurfacePalette.DIAL.ground)
    val canvas = Canvas(result)
    val src = Rect()
    val dst = Rect()
    fun copy(from: Bitmap, sx: Int, sy: Int, x: Int, y: Int, width: Int, height: Int) {
        val inset = (from.width - side) / 2
        src.set(sx, sy, sx + width, sy + height)
        src.offset(inset, inset)
        dst.set(x, y, x + width, y + height)
        canvas.drawBitmap(from, src, dst, null)
    }
    copy(center, 0, 0, 1, 1, side, side)
    SurfaceRaster.tileBorders.forEachIndexed { i, edge ->
        val neighbor = neighbors[i]
        copy(neighbor ?: center, edge.sourceX(neighbor != null), edge.sourceY(neighbor != null),
            edge.x, edge.y, edge.width, edge.height)
    }
    return result
}

/**
 * 地理院タイルを元の解像度で保持し、表示時に格子の頂点を地図の位置に合わせる。
 * 取ったタイルは [client] がメモリにだけ覚え、ファイルには保存しない。通信できなければ画像を作らない。
 */
class OnlineSurfaceRenderer(
    private val client: OnlineSurfaceClient,
    private val surface: OnlineSurface,
) : SurfaceRenderer {
    private val mutex = Mutex()

    override var previewRevision by mutableStateOf(0)
        private set

    private class Decoded(val data: ByteArray, var bitmap: Bitmap)
    private val decoded = SurfaceTileCache<Decoded>()

    // 表示中のタイルは容量制限でキャッシュから押し出されても再復号しない。
    private var lastFrame: SurfaceFrame? = null
    private var recent = emptyList<MapTile>()
    private var placed = emptyMap<SurfaceTile, Pair<Decoded, MapTile>>()

    private fun decode(key: SurfaceTile, data: ByteArray?): Decoded? {
        val hit = placed[key]?.first ?: decoded.get(key, coarse = false)
        if (data == null || hit?.data === data) return hit
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        if (bitmap.width != OnlineSurface.TILE_PIXELS || bitmap.height != OnlineSurface.TILE_PIXELS) return null
        val entry = Decoded(data, bitmap)
        val paddedSide = OnlineSurface.TILE_PIXELS + 2
        decoded.put(key, entry, data.size + paddedSide * paddedSide * 4, coarse = false)
        return entry
    }

    private suspend fun prepare(
        frame: SurfaceFrame, keys: List<SurfaceTile>, fetched: OnlineSurfaceClient.Result?,
    ) = withContext(Dispatchers.Default) {
        mutex.withLock {
            val cache = fetched?.tiles ?: client.cachedTiles(surface, keys)
            val next = mutableMapOf<SurfaceTile, Pair<Decoded, MapTile>>()
            var complete = fetched?.failed == 0
            // 先に全タイルを復号し、今回届いた画像を両側の補間に反映する。
            val sources = mutableMapOf<SurfaceTile, Decoded>()
            for (key in keys) {
                coroutineContext.ensureActive()
                val source = decode(key, cache[key])
                if (source != null) sources[key] = source
                else if (key in cache) complete = false // 404 は画像なし。復号エラーのときだけ切り替えを保留する。
            }
            val tiles = sources.map { (key, source) ->
                coroutineContext.ensureActive()
                val old = placed[key]
                val reusable = old?.second?.takeIf {
                    old.first === source && SurfaceRaster.tileBorders.all { edge ->
                        val adjacent = edge.neighbor(key)
                        placed[adjacent]?.first === sources[adjacent]
                    }
                }
                val tile = if (reusable != null && frame == lastFrame) reusable else {
                    val grid = old?.second?.mesh?.takeIf { frame == lastFrame } ?: SurfaceRaster.TileMesh(frame, key)
                    // 復号時の画像と余白付き画像を二重にキャッシュしない。
                    source.bitmap = reusable?.bitmap ?: paddedTile(
                        source.bitmap, SurfaceRaster.tileBorders.map { sources[it.neighbor(key)]?.bitmap },
                    )
                    MapTile(source.bitmap, grid)
                }
                next[key] = source to tile
                tile
            }
            if (tiles.isEmpty() && fetched == null) return@withLock null
            // 読み込み対象と分けて保持し、反対に動いたときは次の取得を待たずに描く。
            val previous = recent.associateBy { it.mesh.tile }
            val retained = SurfaceRaster.offscreenTiles(previous.keys.toList(), keys).map { key ->
                val old = previous.getValue(key)
                if (frame == lastFrame) old else MapTile(old.bitmap, SurfaceRaster.TileMesh(frame, key))
            }
            recent = tiles + retained
            placed = next
            lastFrame = frame
            SurfaceImage(null, frame, complete = complete, tiles = tiles, drawTiles = recent, zoom = keys.first().z,
                coverage = MapCoverage(recent.associate { it.mesh.tile to it.mesh }))
        }
    }

    // 取得の中断と表示の寿命を分ける。移動中や通信失敗時も前のタイルを地図と一緒に動かす。
    private var lastScreenMap by mutableStateOf<SurfaceImage?>(null)

    internal fun retainedScreenMap(frame: SurfaceFrame): SurfaceImage? =
        lastScreenMap?.takeIf { it.frame.radiusKm == frame.radiusKm && it.zoom == frame.onlineLevel?.z }

    // 移動中でも手元にある区画を先に戻す。余白の 1 枚が足りなくても通信を待たない。
    internal suspend fun cachedScreenMap(frame: SurfaceFrame, view: SurfaceRaster.Viewport): SurfaceImage? {
        val previous = lastScreenMap
        val made = withContext(Dispatchers.Default) {
            val keys = SurfaceRaster.screenTiles(frame, view)
            if (keys.isEmpty()) return@withContext null
            val hit = client.cachedDetail(surface, keys)
            if (hit != null && hit.tiles.isEmpty()) return@withContext null
            if (previous?.frame == frame && previous.complete && hit != null &&
                previous.tiles != null && hit.tiles.keys.all { key -> previous.tiles.any { it.mesh.tile == key } }
            ) return@withContext previous
            prepare(frame, keys, hit)
        }
        if (made != null) lastScreenMap = made
        return made
    }

    internal suspend fun screenMap(
        frame: SurfaceFrame, view: SurfaceRaster.Viewport, connected: Boolean,
        waitForRetry: suspend () -> Boolean = { delay(RETRY_DELAY_MS); true },
    ): SurfaceImage? =
        withContext(Dispatchers.Default) {
            val keys = SurfaceRaster.screenTiles(frame, view)
            if (keys.isEmpty()) return@withContext null
            var fetched = client.cachedDetail(surface, keys)
            while (fetched == null || fetched.failed > 0) {
                if (!connected) return@withContext null
                if (fetched != null && !waitForRetry()) return@withContext null
                coroutineContext.ensureActive()
                fetched = client.fetch(surface, keys)
            }
            if (fetched.tiles.isEmpty()) return@withContext null
            prepare(frame, keys, fetched)?.takeIf { it.complete }
        }?.also { lastScreenMap = it }

    // 先に画面内を表示し、外周も取得後にすぐ描ける状態で残す。
    internal suspend fun prefetchMargin(
        frame: SurfaceFrame, view: SurfaceRaster.Viewport, connected: Boolean = true,
        area: SurfaceRaster.Viewport = view,
    ): Boolean {
        if (view.margin == 0) return false
        val made = withContext(Dispatchers.Default) {
            val visible = SurfaceRaster.screenTiles(frame, view.visible())
            val shown = visible.toHashSet()
            val extra = SurfaceRaster.screenTiles(frame, area).filterNot { it in shown }
            if (extra.isEmpty()) return@withContext null
            val previous = lastScreenMap
            if (previous?.frame == frame && previous.complete && previous.tiles != null &&
                (visible + extra).all { key -> previous.tiles.any { it.mesh.tile == key } }
            ) return@withContext previous
            if (connected && client.cachedDetail(surface, extra) == null) client.fetch(surface, extra)
            val keys = visible + extra
            val cached = client.cachedDetail(surface, keys) ?: return@withContext null
            prepare(frame, keys, cached)
        }
        if (made != null) lastScreenMap = made
        return made?.complete == true
    }

    private suspend fun keys(frame: SurfaceFrame) = withContext(Dispatchers.Default) {
        frame.onlineLevel?.let { SurfaceRaster.detailTiles(frame, it) }?.takeIf { it.isNotEmpty() }
    }

    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int): SurfaceImage? {
        return prepare(frame, keys(frame) ?: return null, null)
    }

    override suspend fun render(frame: SurfaceFrame): SurfaceImage? {
        val keys = keys(frame) ?: return null
        // 手元にそろっていればすぐに描く。通信だけは操作が落ち着くまで待つ。
        val fetched = client.cachedDetail(surface, keys) ?: run {
            delay(ONLINE_RENDER_DELAY_MS - CACHE_DELAY_MS)
            client.fetch(surface, keys) { previewRevision++ }
        }
        // 1 枚も取れなかった(圏外など)ときは、前の画像を残す。
        if (fetched.tiles.isEmpty() && fetched.failed > 0) return null
        return prepare(frame, keys, fetched)
    }
}

/**
 * 地図([map])の画像を作る。圏外([connected] が false)で、メモリに覚えているタイルだけでは欠けるときは、代わりに
 * 取得済みの地表データ([offline])で作る。
 */
class SubstitutingSurfaceRenderer(
    internal val map: SurfaceRenderer,
    internal val offline: SurfaceRenderer,
    private val connected: () -> Boolean,
) : SurfaceRenderer {
    internal val underlay = (offline as? FileSurfaceRenderer)?.mapUnderlay()
    override val previewRevision get() = map.previewRevision
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int): SurfaceImage? {
        if (!substitute) return map.preview(frame, false, size)
        val made = offline.preview(frame, true, size) ?: return null
        return SurfaceImage(made.bitmap, frame, substitute = true)
    }

    override suspend fun render(frame: SurfaceFrame): SurfaceImage? {
        val image = map.render(frame)
        if (image?.complete == true || connected()) return image
        if (offline is FileSurfaceRenderer) return SurfaceImage(null, frame, substitute = true)
        val substitute = offline.render(frame) ?: return image
        return SurfaceImage(substitute.bitmap, substitute.frame, substitute.complete, substitute = true)
    }

    override suspend fun close() {
        map.close()
        offline.close()
        underlay?.close()
    }
}

/** 通信して取る地図のタイルの画像(PNG か JPEG)を、透明度を掛けていない 0xAARRGGBB の画素にする。読めない、大きさが違うときは null。 */
internal fun decodeOnlineTile(bytes: ByteArray): IntArray? {
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPremultiplied = false
    }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    try {
        val tilePixels = OnlineSurface.TILE_PIXELS
        if (bitmap.width != tilePixels || bitmap.height != tilePixels) return null
        val pixels = IntArray(tilePixels * tilePixels)
        bitmap.getPixels(pixels, 0, tilePixels, 0, 0, tilePixels, tilePixels)
        return pixels
    } finally {
        bitmap.recycle()
    }
}

/**
 * 方位盤の背景に貼る地表の画像。[renderer] で、画面の基準の位置([centerLat]・[centerLon])と表示範囲に合わせて作り、
 * 大きく動かしたり拡縮したりしたときだけ作り直す。通信に失敗して欠けた画像は、しばらくしてから作り直す。
 * 通信できない([connected] が false。圏外か、Wi-Fi 接続時だけ取る設定)あいだは欠けたままにし、できるようになったら作り直す。
 * そのあいだに地表データで代わりに作った画像も、地図で作り直す。
 * 地表を表示しない([renderer] が null)あいだと、最初の画像ができるまでは null。
 */
@Composable
fun rememberSurfaceImage(
    renderer: SurfaceRenderer?,
    onlineSurface: OnlineSurface?,
    centerLat: Double?,
    centerLon: Double?,
    rangeKm: Double,
    connected: Boolean,
    paused: Boolean,
    onlineFrame: SurfaceFrame? = null,
): SurfaceLayers? {
    // 地表の種類を変えたら、画像も捨てる。
    var image by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    var underlay by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    var preview by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    // 地表を切り替えるまで、最も広い下絵を 1 枚だけ残す。同じ広さなら新しい方を使う。
    var widest by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    LaunchedEffect(renderer) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { renderer?.close() }
        }
    }
    // 通信に失敗して作れなかった、または欠けた画像になったら、しばらくしてから作り直させる。
    var failed by remember(renderer) { mutableStateOf(false) }
    var retry by remember(renderer) { mutableStateOf(0) }
    var handled by remember(renderer) { mutableStateOf(0) }
    // 通信できないので、作り直すのを見合わせている。
    var held by remember(renderer) { mutableStateOf(false) }
    // 眺望では画像と描画元を残し、方位盤の描画と再取得だけを止める。
    if (paused) return null

    if (renderer is FileSurfaceRenderer) {
        if (centerLat == null || centerLon == null) return null
        // 原点だけを先に渡し、正方形の画像を待たずに画面内を描き始める。
        val frame = SurfaceRaster.detailFrame(centerLat, centerLon, rangeKm)
        return remember(renderer, frame) { SurfaceLayers(SurfaceImage(null, frame), null, renderer) }
    }
    val currentFrame by rememberUpdatedState(onlineFrame)
    fun accepts(level: Int, complete: Boolean) =
        SurfaceRaster.canShowTiles(image?.zoom ?: preview?.zoom, level, complete)

    val view by rememberUpdatedState(
        if (centerLat != null && centerLon != null) Viewport(centerLat, centerLon, rangeKm) else null,
    )
    val water = (renderer as? SubstitutingSurfaceRenderer)?.underlay
    if (water != null && image?.substitute != true) {
        // 通信を待たずに広域の下地を作り、移動中も範囲内なら使い回す。
        LaunchedEffect(water) {
            snapshotFlow { view }.conflate().collect { v ->
                if (v == null) return@collect
                val old = underlay?.frame
                val next = SurfaceRaster.previewFrame(old, v.lat, v.lon, v.rangeKm) ?: return@collect
                try {
                    water.preview(next, false, SurfaceRaster.previewSizeForMove(old, next))?.let { underlay = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "地図の下地を読み込めませんでした", e)
                }
            }
        }
    }
    // 移動ごとに中断すると何も完成しない。作成中の要求は最新の位置だけ残す。
    LaunchedEffect(renderer) {
        if (renderer == null) return@LaunchedEffect
        var revision = renderer.previewRevision
        snapshotFlow { Triple(view to currentFrame, renderer.previewRevision, image?.substitute == true) }.conflate().collect { (request, next, substitute) ->
            val (v, onlineTarget) = request
            if (v == null) return@collect
            if (substitute && (renderer as? SubstitutingSurfaceRenderer)?.offline is FileSurfaceRenderer) return@collect
            val refresh = next != revision && !substitute
            revision = next
            val previous = preview?.takeIf { it.substitute == substitute && !refresh }
            val online = !substitute
            val frame = if (online) {
                val target = onlineTarget ?: return@collect
                val level = target.onlineLevel?.z ?: return@collect
                if (previous?.frame?.radiusKm == target.radiusKm && previous.zoom == level &&
                    !SurfaceRaster.needsRender(previous.frame, v.lat, v.lon, v.rangeKm)
                ) return@collect
                if (!accepts(level, false)) return@collect
                target
            } else SurfaceRaster.previewFrame(previous?.frame, v.lat, v.lon, v.rangeKm) ?: return@collect
            try {
                val size = SurfaceRaster.previewSizeForMove(previous?.frame, frame, online)
                val made = renderer.preview(frame, substitute, size)
                // 復号中に別のズームへ切り替わった場合は古い結果を捨てる。
                if (made != null && (made.zoom == null || accepts(made.zoom, false))) {
                    if (!online && made.bitmap != null && made.complete && made.frame.radiusKm >= (widest?.frame?.radiusKm ?: 0.0)) {
                        widest = made
                    }
                    preview = made
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "広域画像を作れませんでした", e)
            }
            delay(if (online) 50 else 150)
        }
    }
    LaunchedEffect(renderer, failed, image, connected) {
        if (!failed && image?.complete != false) return@LaunchedEffect
        if (!connected) {
            held = true
            return@LaunchedEffect
        }
        if (!held) delay(RETRY_DELAY_MS)
        held = false
        failed = false
        retry++
    }
    LaunchedEffect(renderer, connected, image) {
        if (connected && image?.substitute == true) retry++
    }
    LaunchedEffect(renderer, centerLat, centerLon, rangeKm, onlineFrame?.onlineLevel, retry) {
        // 方位が変わるたびに下地の取得を中断せず、回転で見えた部分は画面用タイルで補う。
        if (renderer == null || centerLat == null || centerLon == null) return@LaunchedEffect
        if (onlineSurface != null && onlineFrame == null) return@LaunchedEffect
        val frame = onlineFrame ?: SurfaceFrame(centerLat, centerLon, SurfaceRaster.radiusKm(rangeKm))
        val changed = image?.zoom != null && image?.zoom != frame.onlineLevel?.z
        if (retry == handled && !changed && !SurfaceRaster.needsRender(image?.frame, centerLat, centerLon, rangeKm)) {
            return@LaunchedEffect
        }
        // 詳細画像は拡縮や移動が落ち着いてから作る。
        delay(CACHE_DELAY_MS)
        try {
            val rendered = renderer.render(currentFrame ?: frame)
            handled = retry
            if (rendered == null || (rendered.zoom != null && !accepts(rendered.zoom, rendered.complete))) {
                failed = true
            } else {
                failed = false
                if (rendered.zoom != null && rendered.zoom != preview?.zoom) preview = null
                image = rendered
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表の画像を作れませんでした\n${e.stackTraceToString()}")
        }
    }
    val local = (renderer as? SubstitutingSurfaceRenderer)?.offline as? FileSurfaceRenderer
    if (image?.substitute == true && local != null && centerLat != null && centerLon != null) {
        val frame = SurfaceRaster.detailFrame(centerLat, centerLon, rangeKm)
        return SurfaceLayers(SurfaceImage(null, frame, substitute = true), null, local)
    }
    val background = preview?.takeIf { it.substitute == (image?.substitute == true) }
    // 下地が一時的に移動先の地図に替わっても、同じズームの画面用タイルは残す。
    val map = (renderer as? SubstitutingSurfaceRenderer)?.map ?: renderer
    if (background?.tiles != null && centerLat != null && centerLon != null &&
        SurfaceRaster.useMapPreview(image?.frame, image?.complete == true, background.frame, centerLat, centerLon, rangeKm)
    ) return SurfaceLayers(background, null, map, underlay = underlay, connected = connected && image?.tiles != null && background.zoom == onlineFrame?.onlineLevel?.z)
    if (image?.tiles != null) return SurfaceLayers(image, null, map, underlay = underlay, connected = connected && image?.zoom == onlineFrame?.onlineLevel?.z)
    val wider = widest?.takeIf { it !== background && it.substitute == (image?.substitute == true) }
    if (image == null && background == null && underlay == null) return null
    return SurfaceLayers(image, background, renderer, wider, underlay = underlay.takeUnless { image?.substitute == true })
}

@Composable
internal fun rememberScreenMap(
    renderer: OnlineSurfaceRenderer, base: SurfaceImage, view: SurfaceRaster.Viewport?, connected: Boolean,
): SurfaceImage? {
    if (view == null) return null
    val latest by rememberUpdatedState(view)
    // 移動ごとに通信を取り消すと、画面端のタイルがいつまでも届かない。
    LaunchedEffect(renderer, base.frame, base.complete, connected) {
        var ready: SurfaceRaster.Viewport? = null
        var previous: SurfaceRaster.Viewport? = null
        snapshotFlow { latest }.conflate().collect { target ->
            try {
                val last = previous
                previous = target
                val visible = target.visible()
                if (ready?.coversOnline(visible) == true) return@collect
                ready = null
                val area = visible.onlineAhead(last?.visible())
                if (!base.complete || !SurfaceRaster.coversViewport(base.frame, target)) {
                    val cached = renderer.cachedScreenMap(base.frame, visible)
                    if (cached?.complete != true) {
                        if (!connected) return@collect
                        renderer.screenMap(base.frame, visible, true) {
                            // 通信中は仕上げるが、再試行の待ち時間は移動先の取得を妨げない。
                            withTimeoutOrNull(RETRY_DELAY_MS) {
                                snapshotFlow { latest }.first { it != target }
                            } == null
                        } ?: return@collect
                    }
                }
                if (renderer.prefetchMargin(base.frame, target.onlineMargin(), connected, area)) ready = area
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "画面用の地図を作れませんでした", e)
            }
        }
    }
    return renderer.retainedScreenMap(base.frame)
}

internal typealias ScreenSurface = SurfaceRaster.ScreenImage<ImageBitmap>

@Composable
internal fun rememberScreenSurfaces(
    renderer: FileSurfaceRenderer, base: SurfaceImage, view: SurfaceRaster.Viewport?, rangeKm: Double,
): List<ScreenSurface> {
    val screens = renderer.screens
    val request by rememberUpdatedState(view?.let { base.frame to it })
    // 移動中も作りかけの 1 枚を仕上げ、次は最新の画面だけを描く。
    LaunchedEffect(renderer) {
        snapshotFlow { request }.conflate().collect { pair ->
            val (frame, target) = pair ?: return@collect
            val visible = target.visible()
            if (renderer.reuseScreen(frame, target) || renderer.reuseScreen(frame, visible)) return@collect
            try {
                // 初回はすぐに描く。移動中に古くなる大きな画像は作らず、下地で端を補う。
                if (renderer.backdrop != null && renderer.screens.isNotEmpty()) {
                    delay(80)
                    if (request != pair) return@collect
                }
                renderer.screen(frame, visible)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表の画面用画像を作れませんでした", e)
            }
        }
    }
    // 最初の表示を優先し、その後は移動しても作りかけの下地を捨てない。
    val area by rememberUpdatedState(base.frame to rangeKm)
    if (screens.isNotEmpty()) LaunchedEffect(renderer) {
        snapshotFlow { area }.conflate().collect { (frame, range) ->
            try {
                renderer.prepareBackdrop(frame, range)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表の移動用画像を作れませんでした", e)
            }
        }
    }
    // 画面内の完成後、別の読み取り接続で余白を用意する。移動したら余白だけ中断する。
    val ready = view != null && view.margin > 0 &&
        screens.firstOrNull()?.let { it.frame == base.frame && it.view == view.visible() } == true
    LaunchedEffect(renderer, base.frame, view, ready) {
        if (!ready) return@LaunchedEffect
        delay(LOCAL_RENDER_DELAY_MS)
        try {
            renderer.screen(base.frame, view)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表の余白を作れませんでした", e)
        }
    }
    return screens + listOfNotNull(renderer.moving, renderer.backdrop)
}

private const val LOCAL_RENDER_DELAY_MS = 100L
private const val CACHE_DELAY_MS = 50L
private const val ONLINE_RENDER_DELAY_MS = 200L

/** 通信に失敗したときに、作り直すまで待つ時間。 */
private const val RETRY_DELAY_MS = 10_000L
private const val TAG = "SurfaceLayer"
