// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import io.github.shohei0205.yamamuki.core.SurfaceTiles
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

/**
 * 方位盤の背景に貼る地表の画像と、その範囲。[complete] が false なら、通信に失敗して取れなかったタイルがあり、
 * その場所は透明になっている(しばらくしてから作り直す)。[substitute] は、圏外で地図を描けず、代わりに地表データで作った画像。
 */
class SurfaceImage(
    val bitmap: ImageBitmap?,
    val frame: SurfaceFrame,
    val complete: Boolean = true,
    val substitute: Boolean = false,
    val deferred: Boolean = false,
    val gpu: SurfaceRaster.GpuInput? = null,
)

data class SurfaceLayers(
    val detail: SurfaceImage?,
    val preview: SurfaceImage?,
    val motion: SurfaceImage?,
    val fallback: SurfaceImage?,
    val source: SurfaceRenderer?,
) {
    val substitute get() = (detail ?: preview)?.substitute == true
}

internal data class Viewport(val lat: Double, val lon: Double, val rangeKm: Double)

/**
 * 方位盤に貼る地表の画像を作るもの。地表データ([FileSurfaceRenderer])と、通信して取る地図([OnlineSurfaceRenderer])がある。
 * 地形データは方位盤の代わりに眺望に使う([PanoramaBuilder])。
 */
interface SurfaceRenderer {
    val previewRevision: Int get() = 0
    suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int, deferFine: Boolean): SurfaceImage? = null

    /** [frame] の画像を作る。作れなければ null。 */
    suspend fun render(frame: SurfaceFrame): SurfaceImage?

    // 操作中に使う画像。停止後は設定にかかわらず render の結果を使う。
    suspend fun motion(frame: SurfaceFrame, substitute: Boolean): SurfaceImage? = null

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
    override suspend fun motion(frame: SurfaceFrame, substitute: Boolean) =
        if (useGpu) make(frame, SurfaceRaster.SIZE, moving = true) else null
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int, deferFine: Boolean) = make(frame, size)

    private suspend fun make(frame: SurfaceFrame, size: Int, moving: Boolean = false): SurfaceImage? = mutex.withLock {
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
            if (moving) {
                val input = SurfaceRaster.gpuInput(frame, level, shade = shade, checkCancellation = { coroutineContext.ensureActive() }) {
                    load(it)
                }
                return@withContext input?.let { SurfaceImage(null, frame, gpu = it) }
            }
            val pixels = SurfaceRaster.render(
                frame, level, SurfacePalette.DIAL, shade, size, sharpen = !preview,
                checkCancellation = { coroutineContext.ensureActive() },
            ) { tile -> load(tile) }
            coroutineContext.ensureActive()
            SurfaceImage(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame)
        }
    }

    override suspend fun close() = mutex.withLock {
        source?.close()
        source = null
    }
}

/**
 * 通信して取る地図(地理院タイル)から、方位盤に貼る画像を作る。画像の範囲にかかるタイルをまとめて取り、並べ直す。
 * 取ったタイルは [client] がメモリにだけ覚え、ファイルには保存しない。通信できなければ画像を作らない。
 */
class OnlineSurfaceRenderer(
    private val client: OnlineSurfaceClient,
    private val surface: OnlineSurface,
    private val useGpu: Boolean,
) : SurfaceRenderer {
    private val mutex = Mutex()

    override var previewRevision by mutableStateOf(0)
        private set

    private class Decoded(val data: ByteArray, val pixels: IntArray)
    private val decoded = SurfaceTileCache<Decoded>()

    private fun decode(tile: SurfaceTile, data: ByteArray?, coarse: Boolean): IntArray? {
        val hit = decoded.get(tile, coarse)
        if (data == null) return hit?.pixels
        if (hit != null && hit.data === data) return hit.pixels
        val pixels = decodeOnlineTile(data) ?: return null
        decoded.put(tile, Decoded(data, pixels), data.size + pixels.size * 4, coarse)
        return pixels
    }

    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int, deferFine: Boolean) = withContext(Dispatchers.Default) {
        val lod = SurfaceRaster.PreviewLod(frame, surface, size)
        val tiles = client.cachedTiles(surface, lod.candidates)
        // 圧縮データが通信側のキャッシュから消えた後も、復号済みのタイルは使える。
        val available = lod.candidates.filter { it in tiles || decoded.contains(it) }
        if (available.isEmpty()) return@withContext null
        // 詳細の段しかなければ、間引かず元の画素から直接補間する。
        val mixed = available.any { it.z < lod.level.z }
        val level = if (mixed) lod.level else lod.level.copy(tilePixels = OnlineSurface.TILE_PIXELS)
        // 中央を粗いタイルで表示できるなら、周辺の細かいタイルの復号は次回に回す。
        val quick = deferFine && available.any {
            it.z < level.z && it == SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, it.z)
        }
        var deferred = false
        fun load(tile: SurfaceTile): IntArray? {
            if (quick && tile.z == level.z && tile in tiles && !decoded.contains(tile)) {
                deferred = true
                return null
            }
            return decode(tile, tiles[tile], tile.z < level.z)
        }
        val pixels = SurfaceRaster.renderImage(frame, level, size, checkCancellation = { coroutineContext.ensureActive() }) { tile ->
            if (mixed) lod.pixels(tile, ::load) else load(tile)
        }
        SurfaceImage(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame, complete = false, deferred = deferred)
    }

    // スクロールのために新しい通信は始めない。欠けた範囲には広域画像を残す。
    override suspend fun motion(frame: SurfaceFrame, substitute: Boolean): SurfaceImage? = withContext(Dispatchers.Default) {
        if (!useGpu) return@withContext null
        val level = SurfaceRaster.chooseLevel(surface.levels, frame) ?: return@withContext null
        val keys = SurfaceRaster.detailTiles(frame, level)
        val tiles = client.cachedTiles(surface, keys)
        if (keys.any { it !in tiles && !decoded.contains(it) }) return@withContext null
        var missing = false
        val input = SurfaceRaster.gpuInput(frame, level, online = surface, checkCancellation = { coroutineContext.ensureActive() },
            image = { tile -> decode(tile, tiles[tile], false).also { if (it == null) missing = true } })
        if (missing || input == null) null else SurfaceImage(null, frame, gpu = input)
    }

    override suspend fun render(frame: SurfaceFrame): SurfaceImage? = mutex.withLock {
        val size = SurfaceRaster.SIZE
        val level = SurfaceRaster.chooseLevel(surface.levels, frame, size) ?: return@withLock null
        val fetched = client.fetch(surface, SurfaceRaster.detailTiles(frame, level)) { previewRevision++ }
        // 1 枚も取れなかった(圏外など)ときは、前の画像を残す。
        if (fetched.tiles.isEmpty() && fetched.failed > 0) return@withLock null
        withContext(Dispatchers.Default) {
            val pixels = SurfaceRaster.renderImage(
                frame, level, size, checkCancellation = { coroutineContext.ensureActive() },
            ) { tile -> fetched.tiles[tile]?.let { decode(tile, it, false) } }
            coroutineContext.ensureActive()
            SurfaceImage(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame, complete = fetched.failed == 0)
        }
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
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int, deferFine: Boolean): SurfaceImage? {
        if (!substitute) return map.preview(frame, false, size, deferFine)
        val made = offline.preview(frame, true, size, false) ?: return null
        return SurfaceImage(made.bitmap, frame, substitute = true)
    }

    override suspend fun motion(frame: SurfaceFrame, substitute: Boolean): SurfaceImage? {
        if (!substitute) return map.motion(frame, false)
        val made = offline.motion(frame, true) ?: return null
        return SurfaceImage(null, frame, substitute = true, gpu = made.gpu)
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
    centerLat: Double?,
    centerLon: Double?,
    rangeKm: Double,
    connected: Boolean,
    useGpu: Boolean,
): SurfaceLayers? {
    // 地表の種類を変えたら、画像も捨てる。
    var image by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    var preview by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    val view by rememberUpdatedState(
        if (centerLat != null && centerLon != null) Viewport(centerLat, centerLon, rangeKm) else null,
    )
    // 移動ごとに中断すると何も完成しない。作成中の要求は最新の位置だけ残す。
    LaunchedEffect(renderer) {
        if (renderer == null) return@LaunchedEffect
        var revision = renderer.previewRevision
        snapshotFlow { Triple(view, renderer.previewRevision, image?.substitute == true) }.conflate().collect { (v, next, substitute) ->
            if (v == null) return@collect
            val refresh = next != revision && !substitute && (image?.complete != true ||
                SurfaceRaster.needsRender(image?.frame, v.lat, v.lon, v.rangeKm))
            revision = next
            val previous = preview?.takeIf { it.substitute == substitute && !refresh }
            val frame = SurfaceRaster.previewFrame(previous?.frame, v.lat, v.lon, v.rangeKm) ?: return@collect
            try {
                val size = SurfaceRaster.previewSizeForMove(previous?.frame, frame)
                val made = renderer.preview(frame, substitute, size, deferFine = !refresh)
                if (made != null) preview = made
                if (made?.deferred == true) {
                    delay(150)
                    // 移動中なら最新の位置を優先し、次の更新で欠けた部分を補う。
                    if (renderer.previewRevision != revision || image?.substitute == true) return@collect
                    val latest = view ?: return@collect
                    if (SurfaceRaster.previewFrame(frame, latest.lat, latest.lon, latest.rangeKm) != null) return@collect
                    renderer.preview(frame, substitute, size, deferFine = false)?.let { preview = it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "広域画像を作れませんでした", e)
            }
            delay(150)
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
    var retryRequested by remember(renderer) { mutableStateOf(false) }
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
        retryRequested = true
    }
    LaunchedEffect(renderer, connected, image) {
        if (connected && image?.substitute == true) retryRequested = true
    }
    var moving by remember(renderer) { mutableStateOf<SurfaceImage?>(null) }
    val target = view?.let { SurfaceRaster.detailFrame(it.lat, it.lon, it.rangeKm) }
    val substitute = image?.substitute == true
    if (useGpu && renderer != null) {
        // 準備中の移動要求は最新の位置だけを残す。GPU の結果で完成画像を上書きしない。
        LaunchedEffect(renderer, substitute) {
            var previousRange = Double.MAX_VALUE
            snapshotFlow { view }.conflate().collect { v ->
                if (v == null) return@collect
                val current = moving?.takeIf { it.substitute == substitute }
                // 端末内の地図を急に縮小するときだけ、少し先の倍率でタイルを用意する。
                val fast = renderer is FileSurfaceRenderer && v.rangeKm > previousRange * 1.03
                previousRange = v.rangeKm
                val range = if (fast) v.rangeKm * 1.5 else v.rangeKm
                if (!SurfaceRaster.needsRender(current?.frame, v.lat, v.lon, range, prefetch = true)) return@collect
                try {
                    val radius = if (renderer is FileSurfaceRenderer && !fast)
                        SurfaceRaster.motionRadiusKm(current?.frame, range) else SurfaceRaster.radiusKm(range)
                    val frame = SurfaceFrame(v.lat, v.lon, radius)
                    renderer.motion(frame, substitute)?.let { moving = it }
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
    LaunchedEffect(renderer, target, rangeKm, retryRequested) {
        if (renderer == null || target == null) return@LaunchedEffect
        if (!retryRequested && image?.frame == target && settledRange == rangeKm) return@LaunchedEffect
        // 詳細画像は拡縮や移動が落ち着いてから作る。
        delay(if (renderer is FileSurfaceRenderer) LOCAL_RENDER_DELAY_MS else ONLINE_RENDER_DELAY_MS)
        settledRange = rangeKm
        if (!retryRequested && image?.frame == target) return@LaunchedEffect
        try {
            val rendered = renderer.render(target)
            retryRequested = false
            if (rendered != null) image = rendered else failed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表の画像を作れませんでした\n${e.stackTraceToString()}")
        }
    }
    val background = preview?.takeIf { it.substitute == (image?.substitute == true) }
    // 急な拡大では、以前の完成画像より今の広域画像のほうが細かい場合がある。
    val fallback = image?.takeUnless { old ->
        val size = background?.bitmap?.width
        val v = view
        old.frame != target && background?.complete == true && size != null && v != null &&
            SurfaceRaster.finerPreview(old.frame, background.frame, size, v.lat, v.lon, v.rangeKm)
    }
    val visible = displaySurface(fallback, moving, target, view, settledRange == rangeKm)
    return if (visible == null && background == null) null else SurfaceLayers(
        visible, background, moving?.takeIf { it.substitute == substitute }, fallback, renderer,
    )
}

// 画面の中心と縮尺から決めた同じ範囲を仕上げる。移動方向や GPU の準備順に依存させない。
internal fun displaySurface(
    final: SurfaceImage?, moving: SurfaceImage?, target: SurfaceFrame?, view: Viewport?, settled: Boolean = true,
): SurfaceImage? {
    if (view == null || (settled && final?.frame == target)) return final
    if (moving == null || moving.substitute != (final?.substitute == true)) return final
    val zooming = !settled || (final != null && final.frame.radiusKm != target?.radiusKm)
    if (!SurfaceRaster.canReuseMotion(moving.frame, view.lat, view.lon, view.rangeKm, zooming)) return final
    if (zooming) return moving
    // 新しい完成画像だけが全体を覆う場合は、欠けた GPU 画像に戻さない。
    if (SurfaceRaster.needsRender(moving.frame, view.lat, view.lon, view.rangeKm) &&
        !SurfaceRaster.needsRender(final?.frame, view.lat, view.lon, view.rangeKm)) return final
    return moving
}

private const val LOCAL_RENDER_DELAY_MS = 100L
private const val ONLINE_RENDER_DELAY_MS = 200L

/** 通信に失敗したときに、作り直すまで待つ時間。 */
private const val RETRY_DELAY_MS = 10_000L
private const val TAG = "SurfaceLayer"
