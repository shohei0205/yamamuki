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
import io.github.shohei0205.yamamuki.core.SurfaceLevel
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

/**
 * 方位盤の背景に貼る地表の画像と、その範囲。[complete] が false なら、通信に失敗して取れなかったタイルがあり、
 * その場所は透明になっている(しばらくしてから作り直す)。[substitute] は、圏外で地図を描けず、代わりに地表データで作った画像。
 */
class SurfaceImage(
    val bitmap: ImageBitmap,
    val frame: SurfaceFrame,
    val complete: Boolean = true,
    val substitute: Boolean = false,
    val tiles: OnlineTiles? = null,
    val screen: MapDetail? = null,
)

data class SurfaceLayers(val detail: SurfaceImage?, val preview: SurfaceImage?) {
    val substitute get() = detail?.substitute == true
}

private data class Viewport(val lat: Double, val lon: Double, val rangeKm: Double)

class MapDetail(val bitmap: ImageBitmap, val view: SurfaceRaster.Viewport)

// 詳細画像と同じタイルを使い、画面の解像度で描き直すための通信はしない。
class OnlineTiles(private val level: SurfaceLevel, private val tile: (SurfaceTile) -> IntArray?) {
    suspend fun draw(frame: SurfaceFrame, view: SurfaceRaster.Viewport): MapDetail = withContext(Dispatchers.Default) {
        val pixels = SurfaceRaster.renderImageDetail(frame, level, view = view, tile = tile)
        coroutineContext.ensureActive()
        MapDetail(Bitmap.createBitmap(pixels, view.width, view.height, Bitmap.Config.ARGB_8888).asImageBitmap(), view)
    }
}

@Composable
internal fun rememberMapDetail(base: SurfaceImage?, view: SurfaceRaster.Viewport?): SurfaceImage? {
    val tiles = base?.tiles ?: return base
    var detail by remember(base) { mutableStateOf(base.screen) }
    LaunchedEffect(base, view) {
        if (view == null || detail?.view == view) return@LaunchedEffect
        if (detail != null) delay(ONLINE_RENDER_DELAY_MS)
        try {
            detail = tiles.draw(base.frame, view)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地図の詳細を描けませんでした", e)
        }
    }
    return remember(base, detail) { SurfaceImage(base.bitmap, base.frame, tiles = tiles, screen = detail) }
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
) : SurfaceRenderer {
    private val mutex = Mutex()
    private var source: SurfaceTileSource? = null
    private val decoded = SurfaceTileCache<SurfaceRaster.TileLayers>()

    override suspend fun render(frame: SurfaceFrame) = make(frame, SurfaceRaster.SIZE)
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int) = make(frame, size)

    private suspend fun make(frame: SurfaceFrame, size: Int): SurfaceImage? = mutex.withLock {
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

/**
 * 通信して取る地図(地理院タイル)から、方位盤に貼る画像を作る。画像の範囲にかかるタイルをまとめて取り、並べ直す。
 * 取ったタイルは [client] がメモリにだけ覚え、ファイルには保存しない。通信できなければ画像を作らない。
 */
class OnlineSurfaceRenderer(
    private val client: OnlineSurfaceClient,
    private val surface: OnlineSurface,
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

    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int) = withContext(Dispatchers.Default) {
        val lod = SurfaceRaster.PreviewLod(frame, surface, size)
        val tiles = client.cachedTiles(surface, lod.candidates)
        // 圧縮データが通信側のキャッシュから消えた後も、復号済みのタイルは使える。
        if (tiles.isEmpty() && lod.candidates.none { decoded.contains(it) }) return@withContext null
        val pixels = lod.render(checkCancellation = { coroutineContext.ensureActive() }) { tile ->
            decode(tile, tiles[tile], tile.z < lod.level.z)
        }
        SurfaceImage(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame, complete = false)
    }

    override suspend fun render(frame: SurfaceFrame): SurfaceImage? = mutex.withLock {
        val size = SurfaceRaster.SIZE
        val level = SurfaceRaster.chooseLevel(surface.levels, frame, size) ?: return@withLock null
        val keys = SurfaceRaster.detailTiles(frame, level)
        // 手元にそろっていればすぐに描く。通信だけは操作が落ち着くまで待つ。
        val fetched = client.cachedDetail(surface, keys) ?: run {
            delay(ONLINE_RENDER_DELAY_MS - CACHE_DELAY_MS)
            client.fetch(surface, keys) { previewRevision++ }
        }
        // 1 枚も取れなかった(圏外など)ときは、前の画像を残す。
        if (fetched.tiles.isEmpty() && fetched.failed > 0) return@withLock null
        withContext(Dispatchers.Default) {
            val pixels = SurfaceRaster.renderImageDetail(frame, level, size) { tile ->
                fetched.tiles[tile]?.let { decode(tile, it, false) }
            }
            coroutineContext.ensureActive()
            SurfaceImage(
                Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap(), frame,
                complete = fetched.failed == 0, tiles = if (fetched.failed == 0) OnlineTiles(level) { tile ->
                    fetched.tiles[tile]?.let { decode(tile, it, false) }
                } else null,
            )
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
    override suspend fun preview(frame: SurfaceFrame, substitute: Boolean, size: Int): SurfaceImage? {
        if (!substitute) return map.preview(frame, false, size)
        val made = offline.preview(frame, true, size) ?: return null
        return SurfaceImage(made.bitmap, frame, substitute = true)
    }

    override suspend fun render(frame: SurfaceFrame): SurfaceImage? {
        val image = map.render(frame)
        if (image?.complete == true || connected()) return image
        val substitute = offline.render(frame) ?: return image
        return SurfaceImage(substitute.bitmap, substitute.frame, substitute.complete, substitute = true)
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
    screenView: (SurfaceFrame) -> SurfaceRaster.Viewport?,
): SurfaceLayers? {
    val latestScreenView by rememberUpdatedState(screenView)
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
            val online = !substitute && renderer !is FileSurfaceRenderer
            val frame = SurfaceRaster.previewFrame(previous?.frame, v.lat, v.lon, v.rangeKm, online) ?: return@collect
            try {
                val size = SurfaceRaster.previewSizeForMove(previous?.frame, frame, online)
                val made = renderer.preview(frame, substitute, size)
                if (made != null) preview = made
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
    LaunchedEffect(renderer, centerLat, centerLon, rangeKm, retryRequested) {
        if (renderer == null || centerLat == null || centerLon == null) return@LaunchedEffect
        if (!retryRequested && !SurfaceRaster.needsRender(image?.frame, centerLat, centerLon, rangeKm)) return@LaunchedEffect
        // 詳細画像は拡縮や移動が落ち着いてから作る。
        delay(if (renderer is FileSurfaceRenderer) LOCAL_RENDER_DELAY_MS else CACHE_DELAY_MS)
        try {
            val rendered = renderer.render(SurfaceFrame(centerLat, centerLon, SurfaceRaster.radiusKm(rangeKm)))
            // 画面用の画像と端を補う画像を同時に切り替える。
            val tiles = rendered?.tiles
            // まだ何もない初回は、先にできた画像を表示して空白を短くする。
            val target = if (tiles != null && (image != null || preview != null)) latestScreenView(rendered.frame) else null
            val screen = if (tiles != null && target != null) {
                try {
                    tiles.draw(rendered.frame, target)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "地図の詳細を描けませんでした", e)
                    null
                }
            } else null
            retryRequested = false
            if (rendered == null) failed = true
            else image = if (screen == null) rendered else SurfaceImage(
                rendered.bitmap, rendered.frame, tiles = tiles, screen = screen,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表の画像を作れませんでした\n${e.stackTraceToString()}")
        }
    }
    val background = preview?.takeIf { it.substitute == (image?.substitute == true) }
    return if (image == null && background == null) null else SurfaceLayers(image, background)
}

private const val LOCAL_RENDER_DELAY_MS = 100L
private const val CACHE_DELAY_MS = 50L
private const val ONLINE_RENDER_DELAY_MS = 200L

/** 通信に失敗したときに、作り直すまで待つ時間。 */
private const val RETRY_DELAY_MS = 10_000L
private const val TAG = "SurfaceLayer"
