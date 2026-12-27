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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * 方位盤の背景に貼る地表の画像と、その範囲。[complete] が false なら、通信に失敗して取れなかったタイルがあり、
 * その場所は透明になっている(しばらくしてから作り直す)。[substitute] は、圏外で地図を描けず、代わりに地表データで作った画像。
 */
class SurfaceImage(
    val bitmap: ImageBitmap?,
    val frame: SurfaceFrame,
    val complete: Boolean = true,
    val substitute: Boolean = false,
    val gpu: SurfaceRaster.GpuInput? = null,
    val tiles: List<MapTile>? = null,
    val zoom: Int? = null,
)

data class SurfaceLayers(
    val detail: SurfaceImage?,
    val preview: SurfaceImage?,
    val motion: SurfaceImage?,
    val fallback: SurfaceImage?,
    val source: SurfaceRenderer?,
    val settled: Boolean = false,
) {
    val substitute get() = (detail ?: preview)?.substitute == true
}

internal data class Viewport(val lat: Double, val lon: Double, val rangeKm: Double)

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
 * 作るのは重い(タイルの復号と並べ直し)ので、画面を描くスレッドとは別のところで、1 つずつ順に行う。
 */
class FileSurfaceRenderer(
    private val file: File,
    private val datasetId: String,
    private val hillshade: Boolean,
    private val useGpu: Boolean,
) : SurfaceRenderer {
    private val mutex = Mutex()
    private var source: SurfaceTileSource? = null
    private val decoded = SurfaceTileCache<SurfaceRaster.TileLayers>()

    override suspend fun render(frame: SurfaceFrame) = make(frame, SurfaceRaster.SIZE)
    suspend fun motion(frame: SurfaceFrame) =
        if (useGpu) make(frame, SurfaceRaster.SIZE, moving = true) else null
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int) = make(frame, size)

    internal suspend fun screen(frame: SurfaceFrame, view: SurfaceRaster.Viewport): ImageBitmap? =
        if (useGpu) null else make(frame, SurfaceRaster.SIZE, view = view)?.bitmap

    private suspend fun make(
        frame: SurfaceFrame, size: Int, moving: Boolean = false, view: SurfaceRaster.Viewport? = null,
    ): SurfaceImage? = mutex.withLock {
        withContext(Dispatchers.Default) {
            val source = source ?: SurfaceTileSource(file, datasetId).also { source = it }
            val preview = size != SurfaceRaster.SIZE
            val level = SurfaceRaster.chooseLevel(source.levels, frame, size) ?: return@withContext null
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
            if (moving || (useGpu && !preview)) {
                val input = SurfaceRaster.gpuInput(frame, level, shade = shade, checkCancellation = { coroutineContext.ensureActive() }) {
                    load(it)
                }
                if (input != null) return@withContext SurfaceImage(null, frame, gpu = input)
                if (moving) return@withContext null
            }
            if (view != null) {
                val pixels = SurfaceRaster.renderViewport(frame, level, SurfacePalette.DIAL, shade, view, ::load)
                coroutineContext.ensureActive()
                val bitmap = Bitmap.createBitmap(pixels, view.width, view.height, Bitmap.Config.ARGB_8888)
                return@withContext SurfaceImage(bitmap.asImageBitmap(), frame)
            }
            val pixels = if (preview) {
                SurfaceRaster.render(
                    frame, level, SurfacePalette.DIAL, shade, size, sharpen = false,
                    checkCancellation = { coroutineContext.ensureActive() }, tile = ::load,
                )
            } else {
                SurfaceRaster.renderDetail(frame, level, SurfacePalette.DIAL, shade, size, ::load)
            }
            coroutineContext.ensureActive()
            SurfaceImage(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame)
        }
    }

    override suspend fun close() = mutex.withLock {
        source?.close()
        source = null
    }
}

// 表示済みの画像には書き込まない。元の 256 画素と、既に余白を付けた画像のどちらからもコピーできる。
internal fun paddedTile(center: Bitmap, neighbors: List<Bitmap?>): Bitmap {
    val side = OnlineSurface.TILE_PIXELS
    val result = Bitmap.createBitmap(side + 2, side + 2, Bitmap.Config.ARGB_8888)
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
            placed = next
            lastFrame = frame
            SurfaceImage(null, frame, complete = complete, tiles = tiles, zoom = keys.first().z)
        }
    }

    private suspend fun keys(frame: SurfaceFrame) = withContext(Dispatchers.Default) {
        SurfaceRaster.chooseLevel(surface.levels, frame)?.let { SurfaceRaster.detailTiles(frame, it) }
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
    private val map: SurfaceRenderer,
    private val offline: SurfaceRenderer,
    private val connected: () -> Boolean,
) : SurfaceRenderer {
    override val previewRevision get() = map.previewRevision
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int): SurfaceImage? {
        if (!substitute) return map.preview(frame, false, size)
        val made = offline.preview(frame, true, size) ?: return null
        return SurfaceImage(made.bitmap, frame, substitute = true)
    }

    override suspend fun render(frame: SurfaceFrame): SurfaceImage? {
        val image = map.render(frame)
        if (image?.complete == true || connected()) return image
        val substitute = offline.render(frame) ?: return image
        return SurfaceImage(substitute.bitmap, substitute.frame, substitute.complete, substitute = true, gpu = substitute.gpu)
    }

    override suspend fun close() {
        map.close()
        offline.close()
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
    useGpu: Boolean,
): SurfaceLayers? {
    // 地表の種類を変えたら、画像も捨てる。
    var image by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    var preview by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    fun zoom(frame: SurfaceFrame) = onlineSurface?.let { SurfaceRaster.chooseLevel(it.levels, frame)?.z }
    fun accepts(level: Int, complete: Boolean) =
        SurfaceRaster.canShowTiles(image?.zoom ?: preview?.zoom, level, complete)

    val view by rememberUpdatedState(
        if (centerLat != null && centerLon != null) Viewport(centerLat, centerLon, rangeKm) else null,
    )
    // 移動ごとに中断すると何も完成しない。作成中の要求は最新の位置だけ残す。
    LaunchedEffect(renderer) {
        if (renderer == null) return@LaunchedEffect
        var revision = renderer.previewRevision
        snapshotFlow { Triple(view, renderer.previewRevision, image?.substitute == true) }.conflate().collect { (v, next, substitute) ->
            if (v == null) return@collect
            val refresh = next != revision && !substitute
            revision = next
            val previous = preview?.takeIf { it.substitute == substitute && !refresh }
            val online = !substitute && renderer !is FileSurfaceRenderer
            val frame = if (online) {
                val radius = SurfaceRaster.radiusKm(v.rangeKm)
                if (previous?.frame?.radiusKm == radius &&
                    !SurfaceRaster.needsRender(previous.frame, v.lat, v.lon, v.rangeKm)
                ) return@collect
                val target = SurfaceFrame(v.lat, v.lon, radius)
                val level = zoom(target) ?: return@collect
                if (!accepts(level, false)) return@collect
                target
            } else SurfaceRaster.previewFrame(previous?.frame, v.lat, v.lon, v.rangeKm) ?: return@collect
            try {
                val size = SurfaceRaster.previewSizeForMove(previous?.frame, frame, online)
                val made = renderer.preview(frame, substitute, size)
                // 復号中に別のズームへ切り替わった場合は古い結果を捨てる。
                if (made != null && (made.zoom == null || accepts(made.zoom, false))) preview = made
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "広域画像を作れませんでした", e)
            }
            delay(if (online) 50 else 150)
        }
    }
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
    var moving by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    val target = view?.let { SurfaceRaster.detailFrame(it.lat, it.lon, it.rangeKm) }
    val substitute = image?.substitute == true
    if (useGpu && renderer is FileSurfaceRenderer) {
        // 準備中の移動要求は最新の位置だけを残す。GPU の結果で完成画像を上書きしない。
        LaunchedEffect(renderer, substitute) {
            var previousRange = Double.MAX_VALUE
            snapshotFlow { view }.conflate().collect { v ->
                if (v == null) return@collect
                val current = moving?.takeIf { it.substitute == substitute }
                // 端末内の地図を急に縮小するときだけ、少し先の倍率でタイルを用意する。
                val fast = v.rangeKm > previousRange * 1.03
                previousRange = v.rangeKm
                val range = if (fast) v.rangeKm * 1.5 else v.rangeKm
                if (!SurfaceRaster.needsRender(current?.frame, v.lat, v.lon, range, prefetch = true)) return@collect
                try {
                    val radius = if (!fast)
                        SurfaceRaster.motionRadiusKm(current?.frame, range) else SurfaceRaster.radiusKm(range)
                    val frame = SurfaceRaster.detailFrame(v.lat, v.lon, range).copy(radiusKm = radius)
                    renderer.motion(frame)?.let { moving = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "操作中の地図を準備できませんでした", e)
                }
            }
        }
    }
    // 同じタイルの段でもピンチ中は倍率が変わる。実際の倍率が落ち着くまで GPU 表示を続ける。
    var settledRange by remember(renderer) { mutableStateOf<Double?>(null) }
    if (renderer is FileSurfaceRenderer && !useGpu) {
        // 移動中も 1 枚ずつ仕上げる。描画中に届いた要求は最新の位置だけ残す。
        LaunchedEffect(renderer) {
            snapshotFlow { view to retry }.conflate().collect { (v, attempt) ->
                if (v == null) return@collect
                val frame = SurfaceRaster.cpuDetailFrame(image?.frame, v.lat, v.lon, v.rangeKm) ?: return@collect
                try {
                    val made = renderer.render(frame)
                    handled = attempt
                    failed = made == null
                    if (made != null) image = made
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    Log.w(TAG, "地表の詳細画像を作れませんでした", e)
                }
            }
        }
    } else LaunchedEffect(renderer, centerLat, centerLon, rangeKm, retry) {
        if (renderer == null || centerLat == null || centerLon == null) return@LaunchedEffect
        val frame = target ?: return@LaunchedEffect
        val changed = image?.zoom != null && image?.zoom != zoom(frame)
        val needsDetail = if (useGpu) image?.frame != frame else
            SurfaceRaster.needsRender(image?.frame, centerLat, centerLon, rangeKm)
        val refresh = retry != handled || changed || needsDetail
        if (!refresh && (!useGpu || settledRange == rangeKm)) return@LaunchedEffect
        delay(if (renderer is FileSurfaceRenderer) LOCAL_RENDER_DELAY_MS else CACHE_DELAY_MS)
        settledRange = rangeKm
        if (!refresh) return@LaunchedEffect
        try {
            val rendered = renderer.finish(frame, moving, retry != handled || substitute)
            handled = retry
            if (rendered == null || (rendered.zoom != null && !accepts(rendered.zoom, rendered.complete))) {
                failed = true
            } else {
                failed = false
                if (rendered.zoom != null && rendered.zoom != preview?.zoom) preview = null
                image = rendered
                moving = rendered.takeIf { it.gpu != null }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表の画像を作れませんでした\n${e.stackTraceToString()}")
        }
    }
    val background = preview?.takeIf { it.substitute == (image?.substitute == true) }
    // 地図は同じ区画を重ねず、現在の表示範囲を覆うタイルを一組だけ描く。
    if (background?.tiles != null && centerLat != null && centerLon != null &&
        (image?.complete != true || SurfaceRaster.needsRender(image?.frame, centerLat, centerLon, rangeKm)) &&
        !SurfaceRaster.needsRender(background.frame, centerLat, centerLon, rangeKm)
    ) return SurfaceLayers(background, null, null, null, renderer)
    // 急な拡大では、以前の完成画像より今の広域画像のほうが細かい場合がある。
    val fallback = image?.takeUnless { old ->
        val size = background?.bitmap?.width
        val v = view
        old.frame != target && background?.complete == true && size != null && v != null &&
            SurfaceRaster.finerPreview(old.frame, background.frame, size, v.lat, v.lon, v.rangeKm)
    }
    val visible = displaySurface(fallback, moving, target, view, settledRange == rangeKm)
    val gpu = visible?.takeIf { it.gpu != null } ?: moving?.takeIf { it.substitute == substitute && it.zoom == null && visible?.zoom == null }
    return if (visible == null && background == null) null else SurfaceLayers(
        visible, background.takeUnless { visible?.tiles != null }, gpu, fallback, renderer, settledRange == rangeKm,
    )
}

// 通信の再試行や代替表示からの復帰では、オンライン地図の取得を省かない。
internal suspend fun SurfaceRenderer.finish(target: SurfaceFrame, moving: SurfaceImage?, refresh: Boolean): SurfaceImage? {
    if (!refresh && moving?.gpu != null && moving.complete && !moving.substitute && moving.frame == target) return moving
    return render(target)
}

// 画面の中心と縮尺から決めた同じ範囲を仕上げる。移動方向や GPU の準備順に依存させない。
internal fun displaySurface(
    final: SurfaceImage?, moving: SurfaceImage?, target: SurfaceFrame?, view: Viewport?, settled: Boolean = true,
): SurfaceImage? {
    if (view == null || (settled && final?.frame == target)) return final
    if (moving == null || moving.zoom != final?.zoom || moving.substitute != (final?.substitute == true)) return final
    val zooming = !settled || (final != null && final.frame.radiusKm != target?.radiusKm)
    if (!SurfaceRaster.canReuseMotion(moving.frame, view.lat, view.lon, view.rangeKm, zooming)) return final
    if (zooming) return moving
    // 新しい完成画像だけが全体を覆う場合は、欠けた GPU 画像に戻さない。
    if (SurfaceRaster.needsRender(moving.frame, view.lat, view.lon, view.rangeKm) &&
        !SurfaceRaster.needsRender(final?.frame, view.lat, view.lon, view.rangeKm)) return final
    return moving
}

internal class ScreenSurface(val view: SurfaceRaster.Viewport, val bitmap: ImageBitmap)

@Composable
internal fun rememberScreenSurface(
    renderer: FileSurfaceRenderer, frame: SurfaceFrame, view: SurfaceRaster.Viewport?,
): ScreenSurface? {
    var screen by remember(renderer, frame) { mutableStateOf<ScreenSurface?>(null) }
    LaunchedEffect(renderer, frame, view) {
        if (view == null || screen?.view == view) return@LaunchedEffect
        delay(LOCAL_RENDER_DELAY_MS)
        try {
            renderer.screen(frame, view)?.let { screen = ScreenSurface(view, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表の画面用画像を作れませんでした", e)
        }
    }
    return screen
}

private const val LOCAL_RENDER_DELAY_MS = 100L
private const val CACHE_DELAY_MS = 50L
private const val ONLINE_RENDER_DELAY_MS = 200L

/** 通信に失敗したときに、作り直すまで待つ時間。 */
private const val RETRY_DELAY_MS = 10_000L
private const val TAG = "SurfaceLayer"
