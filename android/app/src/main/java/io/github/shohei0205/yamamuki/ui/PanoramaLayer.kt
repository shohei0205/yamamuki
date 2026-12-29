// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.shohei0205.yamamuki.core.DialGeometry
import io.github.shohei0205.yamamuki.core.GpsAltitude
import io.github.shohei0205.yamamuki.core.Heading
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.NearbyMountain
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.PanoramaCover
import io.github.shohei0205.yamamuki.core.PanoramaDetail
import io.github.shohei0205.yamamuki.core.PanoramaFocus
import io.github.shohei0205.yamamuki.core.PanoramaFoot
import io.github.shohei0205.yamamuki.core.PanoramaGpuInput
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaLabelTracker
import io.github.shohei0205.yamamuki.core.PanoramaLabels
import io.github.shohei0205.yamamuki.core.PanoramaPalette
import io.github.shohei0205.yamamuki.core.PanoramaPeak
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaRingShift
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaStars
import io.github.shohei0205.yamamuki.core.PanoramaTexture
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TerrainElevation
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.TerrainSurfaceCache
import io.github.shohei0205.yamamuki.core.TimeOfDay
import io.github.shohei0205.yamamuki.core.displayTags
import io.github.shohei0205.yamamuki.core.seenFrom
import io.github.shohei0205.yamamuki.data.SurfaceTileSource
import io.github.shohei0205.yamamuki.data.TerrainTileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 視点から見た 360° の眺望の画像。端末の GPU が一度に扱える幅を超えないよう、横に [CHUNK_WIDTH] 画素ずつに分けて持つ。
 * 山が見えるかを確かめるため、作るのに使った格子([grid])と目の高さ([eyeM])、視点の位置も残す。
 * [skylineDeg] は稜線の見上げる角度の目安([TerrainPanorama.skylineDeg])で、画面の地平線の高さを決めるのに使う。
 * [highestDeg] は最も高い稜線を見上げる角度で、拡大中に見上げられる範囲を決めるのに使う(地形が無ければ NaN)。
 * [footColor] は画像のいちばん下の行の平均の色([TerrainPanorama.footColor])で、画像より下の足もとを塗るのに使う。
 * [preview] は、本番の眺望ができるまで先に見せる粗い下書きか。[mapOnly] は、地面をすべて通信して取った地図([PanoramaMap])で
 * 描けたか(地表データの色が見えないので、出典も地図だけにする)。[map] は貼った地図の種類(貼っていなければ null)。[cover] と [texture] は地面の塗り分けと貼った地図で、
 * 拡大したときに細かく描き直す([PanoramaBuilder.renderDetail])のに使う。
 */
class PanoramaImage(
    val chunks: List<ImageBitmap>,
    val view: PanoramaView,
    val grid: PanoramaGrid,
    val eyeM: Double,
    val latitude: Double,
    val longitude: Double,
    val skylineDeg: Double,
    val highestDeg: Double,
    val footColor: Int,
    val cover: PanoramaCover?,
    val texture: PanoramaTexture?,
    val preview: Boolean = false,
    val mapOnly: Boolean = false,
    val map: OnlineSurface? = null,
)

/** 拡大したときに、画面に見えている範囲([view])だけを細かく描き直した画像。360° の画像([PanoramaImage])に重ね、同じ幅ずつに分けて持つ。 */
class PanoramaDetailImage(val chunks: List<ImageBitmap>, val view: PanoramaView)

/** 眺望の地面を塗り分けるのに使う地表データ(esa-worldcover)の SQLite と、その中のデータセットの ID。 */
data class PanoramaSurface(val file: File, val datasetId: String)

/**
 * 地形データ(gsi-terrain)の SQLite から、視点の眺望の画像を作る。SQLite は最初に作るときに開く。
 * 視点の周りの格子の標高を計算し([TerrainPanorama.ringPoints])、列ごとに見上げる角度をたどって描く。
 * どちらも重いので、画面を描くスレッドとは別のところで、行・列のまとまりごとに並行に計算する。
 * [surface] があれば、格子の点の森林と水域の濃さも読み([PanoramaCover])、地面を塗り分ける。
 */
class PanoramaBuilder(private val file: File, private val datasetId: String, private val surface: PanoramaSurface? = null) {
    private val mutex = Mutex()
    private var source: TerrainTileSource? = null
    private var surfaceSource: SurfaceTileSource? = null
    private var gpuRenderer: PanoramaGpuRenderer? = null

    /**
     * 段ごとに、前にその場で計算した標高と地表の濃さ。近くで作り直すときに、外側の粗い段を写して使い回す
     * ([PanoramaRingShift])。写したものは入れない(写すたびにぼやけるため)。
     */
    private val ringSources = HashMap<PanoramaRing, RingSource>()
    private val _progress = MutableStateFlow<Float?>(null)

    /** 作っている途中の進み具合(0〜1)。作っていなければ null。 */
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    /**
     * 緯度 [lat]・経度 [lon] の眺望を作る。目の高さは、地面の標高 [groundM](山頂から見るときはその標高)に人の背丈を足す。
     * [groundM] が null なら格子の地面の高さを使う。ただし、GPS の標高 [gps] がそれよりはっきり高ければ [gps] を使う
     * ([TerrainPanorama.observerGroundM])。地形データが無い・使えるレベルが無ければ null。
     * 作るのに時間がかかる端末でも早めに見られるよう、先に粗い下書き([TerrainPanorama.previewRings])を作って
     * [onPreview] に渡し、そのあと本番の眺望を作って返す。[gpu] なら、画像を GPU で描く(使えなければ CPU で描く)。
     * [distanceKm] km より遠くは描かない(短いほど早く作れる。[TerrainPanorama.rings])。
     * [map] があれば、本番の地面に地図を貼る。下書きは地図を待たずに地表データの色で描き、そのあいだに地図を取る。
     * 地図が取れなければ(圏外など)、本番も地表データの色で描く。
     */
    suspend fun build(
        lat: Double,
        lon: Double,
        groundM: Double?,
        gps: GpsAltitude?,
        gpu: Boolean = false,
        distanceKm: Int = TerrainPanorama.DEFAULT_DISTANCE_KM,
        map: PanoramaMap? = null,
        onPreview: (PanoramaImage) -> Unit = {},
    ): PanoramaImage? = mutex.withLock {
        try {
            _progress.value = 0f
            withContext(Dispatchers.Default) {
                // 地形タイルの補間の準備(三角形分割など)は、下書きと本番・並行に計算する処理・段のあいだで共有する。
                // 作り終えたら捨てる(眺望を出しているあいだ、メモリに残さない)。
                val meshes = TerrainSurfaceCache()
                val rings = TerrainPanorama.rings(distanceKm)
                val mapScope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
                try {
                    val mapLoaded = map?.start(mapScope, lat, lon, rings.last().halfKm)
                    val preview = buildLocked(lat, lon, groundM, gps, TerrainPanorama.previewRings(rings), TerrainPanorama.PREVIEW_VIEW, 0f, PREVIEW_SHARE,
                        preview = true, meshes = meshes, gpu = gpu)
                        ?: return@withContext null
                    withContext(Dispatchers.Main) { onPreview(preview) }
                    buildLocked(lat, lon, groundM, gps, rings, PanoramaView(), PREVIEW_SHARE, 1f, preview = false, meshes = meshes, gpu = gpu,
                        map = mapLoaded)
                } finally {
                    // 途中でやめたときと、地形データが無くて作れなかったときは、地図を取るのもやめる。
                    mapScope.cancel()
                }
            }
        } finally {
            _progress.value = null
        }
    }

    /**
     * 段 [rings] の格子から、[base] の細かさの眺望を作る。進み具合は [progressFrom] から [progressTo] まで進める。
     * [preview] なら、できた眺望を下書き([PanoramaImage.preview])とする。地形タイルの補間の準備は [meshes] で共有する。
     * [gpu] なら、画像を GPU で描く(使えなければ CPU で描く)。[map] は、地面に貼る地図がそろうのを待つ処理([PanoramaMap.start])。
     */
    private suspend fun buildLocked(
        lat: Double,
        lon: Double,
        groundM: Double?,
        gps: GpsAltitude?,
        rings: List<PanoramaRing>,
        base: PanoramaView,
        progressFrom: Float,
        progressTo: Float,
        preview: Boolean,
        meshes: TerrainSurfaceCache,
        gpu: Boolean,
        map: (suspend () -> PanoramaMap.Loaded?)? = null,
    ): PanoramaImage? = coroutineScope {
        val source = source ?: TerrainTileSource(file, datasetId).also { source = it }
        val levels = rings.map { TerrainPanorama.ringLevel(source.levels, it, lat) ?: return@coroutineScope null }
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
        val span = progressTo - progressFrom
        // 進み具合は、格子の行を 8 割、描く列を 2 割とみなす。
        val totalRows = rings.sumOf { it.samples }
        val doneRows = AtomicInteger()
        // 段ごとの点の緯度経度。地表データの濃さを読むときにも使う。
        val ringPoints = rings.map { DoubleArray(it.samples * it.samples * 2) }
        // 段ごとの、前の計算から写したときの写し方(写さずに計算した段は null)。
        val shifts = arrayOfNulls<PanoramaRingShift>(rings.size)
        val heights = rings.mapIndexed { k, ring ->
            val n = ring.samples
            val points = ringPoints[k]
            // 外側の粗い段は、前に近くで計算していれば写して使い回し、前の格子の外になる点だけ計算する。
            val reused = ringSources[ring]?.let { from ->
                PanoramaRingShift.of(ring, from.lat, from.lon, lat, lon)?.let { shift -> from to shift }
            }
            if (reused != null) {
                val (from, shift) = reused
                shifts[k] = shift
                TerrainPanorama.ringPoints(lat, lon, ring, points)
                val out = shift.heights(from.heights)
                val elevation = TerrainElevation(source.store, levels[k], shared = meshes)
                for ((j, i) in shift.missing.withIndex()) {
                    if (j % n == 0) ensureActive()
                    out[i] = elevation.elevationM(points[i * 2], points[i * 2 + 1])?.toFloat() ?: Float.NaN
                }
                setProgress(progressFrom + span * 0.8f * doneRows.addAndGet(n) / totalRows)
                return@mapIndexed out
            }
            val out = FloatArray(n * n)
            val rowsPerWorker = (n + workers - 1) / workers
            (0 until workers).map { worker ->
                async {
                    val rows = worker * rowsPerWorker until minOf(n, (worker + 1) * rowsPerWorker)
                    if (rows.isEmpty()) return@async
                    // 点の緯度経度も、受け持つ行の分だけ並行に計算する。
                    TerrainPanorama.ringPoints(lat, lon, ring, points, rows.first, rows.last + 1)
                    // TerrainElevation は 1 つずつしか計算しないので、並行に計算する分だけ作る(制御点と補間の準備は共有する)。
                    val elevation = TerrainElevation(source.store, levels[k], shared = meshes)
                    for (b in rows) {
                        ensureActive()
                        for (a in 0 until n) {
                            val i = b * n + a
                            out[i] = elevation.elevationM(points[i * 2], points[i * 2 + 1])?.toFloat() ?: Float.NaN
                        }
                        setProgress(progressFrom + span * 0.8f * doneRows.incrementAndGet() / totalRows)
                    }
                }
            }.awaitAll()
            if (ring.stepKm >= PanoramaRingShift.MIN_STEP_KM) ringSources[ring] = RingSource(lat, lon, out)
            out
        }
        val measured = PanoramaGrid(rings, heights)
        // 眺望の届く範囲に地形データがまったく無ければ(遠い沖、海外など)、作れなかったことにする。
        if (!TerrainPanorama.hasTerrain(measured)) return@coroutineScope null
        ensureActive()
        val cover = readCover(lat, lon, rings, ringPoints, shifts)
        ensureActive()
        val loadedMap = map?.invoke()
        val texture = loadedMap?.texture
        val eyeM = TerrainPanorama.eyeAltitude(groundM, TerrainPanorama.observerGroundM(measured.heightAt(0.0, 0.0), gps))
        // 足もとの地形が景色を遮らないように下げる。描画・稜線の目安・山の見え方のどれも、下げた同じ格子を使う。
        val grid = PanoramaFoot.lowered(measured, eyeM)
        // 稜線の見上げる角度は、地平線の位置の目安と、急な斜面の山頂が切れないような画像の上端に使う。
        val skyline = TerrainPanorama.skylineAngles(grid, eyeM)
        // 山頂から見下ろす足もとの斜面や、下げた地面の縁が切れないよう、画像の下端を広げる。
        val view = TerrainPanorama.fitView(skyline, base, TerrainPanorama.footBottomDeg(measured, grid, eyeM))
        val pixels = draw(grid, eyeM, view, cover, texture, gpu) { setProgress(progressFrom + span * (0.8f + 0.2f * it)) }
        if (texture != null) TerrainPanorama.fadeFoot(pixels, view)
        PanoramaImage(toChunks(pixels, view), view, grid, eyeM, lat, lon, TerrainPanorama.skylineDeg(skyline), skyline.maxOrNull() ?: Double.NaN, TerrainPanorama.footColor(pixels, view),
            cover, texture, preview, mapOnly = loadedMap?.complete == true, map = loadedMap?.surface)
    }

    /**
     * 眺望 [panorama] のうち [view] の範囲だけを、眺望を作ったときの格子から細かく描き直す([PanoramaDetail])。
     * [gpu] なら GPU で描く(使えなければ CPU で描く)。
     */
    suspend fun renderDetail(panorama: PanoramaImage, view: PanoramaView, gpu: Boolean): PanoramaDetailImage = mutex.withLock {
        withContext(Dispatchers.Default) {
            val pixels = draw(panorama.grid, panorama.eyeM, view, panorama.cover, panorama.texture, gpu)
            if (panorama.texture != null) TerrainPanorama.fadeFoot(pixels, view, panorama.view, panorama.footColor)
            PanoramaDetailImage(toChunks(pixels, view), view)
        }
    }

    /** [view] の範囲の画像 [pixels] を、横に [CHUNK_WIDTH] 画素ずつに分ける。 */
    private fun toChunks(pixels: IntArray, view: PanoramaView): List<ImageBitmap> = (0 until view.width step CHUNK_WIDTH).map { x ->
        Bitmap.createBitmap(pixels, x, view.width, minOf(CHUNK_WIDTH, view.width - x), view.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    /** [view] の範囲の画像(0xAARRGGBB)を描く。[gpu] なら GPU で描き、使えなければ CPU で並行に描く。[onProgress] には割合(0〜1)を渡す。 */
    private suspend fun draw(
        grid: PanoramaGrid,
        eyeM: Double,
        view: PanoramaView,
        cover: PanoramaCover?,
        texture: PanoramaTexture?,
        gpu: Boolean,
        onProgress: (Float) -> Unit = {},
    ): IntArray = coroutineScope {
        val width = view.width
        val pixels = IntArray(width * view.height)
        val started = SystemClock.elapsedRealtime()
        val onGpu = gpu && renderOnGpu(PanoramaGpuInput(grid, eyeM, view, PanoramaPalette.VIEW, cover, texture), pixels)
        if (onGpu) {
            onProgress(1f)
        } else {
            val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
            val columnsPerWorker = (width + workers - 1) / workers
            val doneWorkers = AtomicInteger()
            (0 until workers).map { worker ->
                async {
                    ensureActive()
                    TerrainPanorama.render(grid, eyeM, view, PanoramaPalette.VIEW, pixels,
                        worker * columnsPerWorker, minOf(width, (worker + 1) * columnsPerWorker), cover, texture)
                    onProgress(doneWorkers.incrementAndGet().toFloat() / workers)
                }
            }.awaitAll()
        }
        Log.d(TAG, "眺望を${if (onGpu) "GPU" else "CPU"}で描きました: ${width}×${view.height} 画素、${SystemClock.elapsedRealtime() - started} ms")
        pixels
    }

    /** [input] の眺望を GPU で [pixels] に描く。GPU を使えない・描けなかったら false(CPU で描き直す)。 */
    private fun renderOnGpu(input: PanoramaGpuInput, pixels: IntArray): Boolean {
        val renderer = gpuRenderer ?: PanoramaGpuRenderer().also { gpuRenderer = it }
        return try {
            renderer.render(input, pixels)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GPU で眺望を描けないので、CPU で描きます\n${e.stackTraceToString()}")
            false
        }
    }

    /** 進み具合を [value] に進める。並行に計算している処理が順不同に書くので、戻らないよう大きい方を残す。 */
    private fun setProgress(value: Float) {
        _progress.update { maxOf(it ?: 0f, value) }
    }

    /**
     * 格子の点の森林と水域の濃さ。地表データが無い、開けない、使える段が無いときは null(標高だけで塗る)。
     * [ringPoints] は段ごとの点の緯度経度([TerrainPanorama.ringPoints])。読むタイルは段ごとに数枚なので、1 つのスレッドで順に読む。
     * 標高を前の計算から写した段([shifts])は、地表も前に読んだ濃さを写し、前の格子の外になる点だけ読む。
     */
    private fun readCover(
        lat: Double,
        lon: Double,
        rings: List<PanoramaRing>,
        ringPoints: List<DoubleArray>,
        shifts: Array<PanoramaRingShift?>,
    ): PanoramaCover? {
        val surface = surface ?: return null
        val source = surfaceSource ?: try {
            SurfaceTileSource(surface.file, surface.datasetId).also { surfaceSource = it }
        } catch (e: SQLiteException) {
            Log.w(TAG, "地表データを開けないので、眺望を標高だけで塗る\n${e.stackTraceToString()}")
            return null
        }
        // タイルが途中で読めなくても(壊れたファイルなど)、眺望は作れなくせず、標高だけで塗る。iOS と同じ。
        val samples = try {
            rings.mapIndexed { k, ring ->
                val level = PanoramaCover.level(source.levels, ring, lat) ?: return null
                val read = { points: DoubleArray ->
                    PanoramaCover.sample(points, level, source.levels) { tile, zoom ->
                        source.tile(tile, zoom, hillshade = false)
                    }
                }
                val shift = shifts[k]
                val from = ringSources[ring]
                val old = from?.cover
                if (shift != null && old != null) {
                    val forest = shift.bytes(old.forest)
                    val water = shift.bytes(old.water)
                    val gaps = shift.bytes(old.gaps)
                    val points = ringPoints[k]
                    val missing = shift.missing
                    val sub = DoubleArray(missing.size * 2)
                    for ((j, i) in missing.withIndex()) {
                        sub[j * 2] = points[i * 2]
                        sub[j * 2 + 1] = points[i * 2 + 1]
                    }
                    val (f, w, g) = read(sub)
                    for ((j, i) in missing.withIndex()) {
                        forest[i] = f[j]
                        water[i] = w[j]
                        gaps[i] = g[j]
                    }
                    PanoramaCover.Samples(forest, water, gaps)
                } else {
                    read(ringPoints[k]).also { sampled ->
                        // その場で計算した段なら、次に写すもととして覚える。
                        if (shift == null && from != null && from.lat == lat && from.lon == lon) {
                            from.cover = sampled
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表データのタイルを読めないので、眺望を標高だけで塗る\n${e.stackTraceToString()}")
            return null
        }
        return PanoramaCover(rings, samples.map { it.forest }, samples.map { it.water }, samples.map { it.gaps })
    }

    suspend fun close() = mutex.withLock {
        source?.close()
        source = null
        surfaceSource?.close()
        surfaceSource = null
        gpuRenderer?.close()
        gpuRenderer = null
    }

    companion object {
        private const val TAG = "PanoramaBuilder"

        /** 進み具合のうち、下書きに当てる割合(PC で測った計算時間の比の目安)。 */
        private const val PREVIEW_SHARE = 0.15f

        /** 眺望の画像を分ける幅(画素)。古い端末でも 1 枚の画像として描ける大きさにする。 */
        const val CHUNK_WIDTH = 1024
    }
}

/** 眺望の格子の標高を並行に計算する数の上限。 */
private const val MAX_PANORAMA_WORKERS = 4

/** 眺望の画像の下端から、足もとを一様な色に変えるまでの高さ。 */
private val FOOT_FADE = 48.dp

/** ピンチやスワイプが落ち着くまで、細かく描き直すのを待つ時間(ミリ秒)。 */
private const val DETAIL_DELAY_MS = 120L

/** 山頂から山名の札までの線の長さ。 */
private val LABEL_LEADER = 10.dp

/**
 * 眺望の上に重ねる部品の置き方。最上部に空の色の帯を敷くか([skyBand])、方位目盛りの幅が画面の幅に占める割合([tapeShare]。中央に置く)、
 * 方位と標高の札の上端([readoutTop]。方位目盛りはそのすぐ上)、山名の札を置ける上端([labelTop])、
 * 画面の下端から左右の下の丸いボタンの列の上端までの高さ([buttonsHeight]。横画面プレビューには無いので null)、
 * 画面の左右の端からの、カメラの切り欠きなどの幅([insetLeft]・[insetRight])。
 * [tapeZoom] は方位目盛りと、方位と標高の札を描く倍率。縦画面では 1 のまま使い、横画面プレビューでは小さくする。
 * [skylineRatio] は稜線の目安を置く高さ([PanoramaScreen.horizonY])。
 * [insetBottom] は、画面下端の余白(ナビゲーションバーなど)や下部の部品の分だけ、山名の札の下限を上げる高さ。
 */
data class PanoramaChrome(
    val skyBand: Boolean,
    val tapeShare: Float,
    val readoutTop: Dp,
    val labelTop: Dp,
    val buttonsHeight: Dp?,
    val insetLeft: Dp = 0.dp,
    val insetRight: Dp = 0.dp,
    val insetBottom: Dp = 0.dp,
    val tapeZoom: Float = 1f,
    val skylineRatio: Double = PanoramaScreen.SKYLINE_RATIO,
) {
    companion object {
        /** 縦画面。ヘッダーの下に方位目盛り、その下に札を出す。[buttonsHeight] は、画面の下端から左右の下のボタンの列の上端までの高さ。 */
        fun portrait(buttonsHeight: Dp) = PanoramaChrome(
            skyBand = true,
            tapeShare = 1f,
            readoutTop = (DialGeometry.HEADER_HEIGHT_DP + DialGeometry.TAPE_HEIGHT_DP).dp + READOUT_GAP,
            labelTop = DialGeometry.CHART_TOP_DP.dp,
            buttonsHeight = buttonsHeight,
        )
    }
}

/** 方位目盛りの下端から、方位と標高の札までの間([drawReadout] が空ける)。 */
internal val READOUT_GAP = 4.dp

/**
 * 眺望の画像を、端末の向き [headingDeg] が画面の中央に来るように描き、見えている山に山名の札を付ける。
 * 画面の幅に入る方位の幅は [fovDeg]。縦は [verticalScale] 倍に強調し、地平線は稜線の目安が
 * 画面の中ほどに来る高さに置く。札は [PanoramaLabelTracker] で出し入れをなめらかにし、半分より濃く見えているものだけ
 * タップできる([onMountainTap])。札の外をタップすると [onBackgroundTap] を呼ぶ。
 * 足もとの地面は、画面下端の余白(ナビゲーションバーなど)の高さ [bottomBleed] だけ下まで描き足す。
 * 上部にはヘディングアップの方位盤と同じ方位目盛りと、方位と標高([altitudeM]。分からなければ出さない)の札を出す。
 * 目盛りの幅は [fovDeg] に合わせ、目盛りの方位と眺望の方位をそろえる。これらの置き方は [chrome] で決める(横画面プレビューでは目盛りを画面の中央に狭めて出す)。
 * 拡大中は、景色を [tiltDeg] 度だけ上下にずらし([PanoramaAim.tiltDeg])、倍率 [zoom]([PanoramaFrame.zoom])に応じて画面の中央に近い山の名前を
 * 先に出す([PanoramaFocus])。
 * 拡大して 360° の画像が粗く見えるときは、見えている範囲を [renderDetail] で細かく描き直して重ねる(描けなければ null を返す)。
 * 空と山肌の色は時間帯の見た目 [tone] に合わせる。画像の空は透明なので後ろに空を描き、地面には色を重ねる(画像は作り直さない)。
 * [mountains] は今の視点から見た山の一覧で、画像を作った場所から見直して、地形に隠れていない山だけに札を付ける。
 */
@Composable
fun PanoramaScene(
    image: PanoramaImage?,
    tone: PanoramaTone,
    headingDeg: Double,
    fovDeg: Double,
    tiltDeg: Double,
    zoom: Double,
    verticalScale: Double,
    altitudeM: Double?,
    mountains: List<NearbyMountain>,
    maxPeaks: Int,
    textScale: Float,
    onMountainTap: (Mountain) -> Unit,
    renderDetail: suspend (PanoramaImage, PanoramaView) -> PanoramaDetailImage?,
    onBackgroundTap: () -> Unit = {},
    bottomBleed: Dp = 0.dp,
    chrome: PanoramaChrome,
    modifier: Modifier = Modifier,
) {
    // 歩いて距離が変わるたびに見え方を計算し直さないよう、山そのものの一覧が変わったときだけ計算する。
    val peaks = remember(mountains) { mountains.map { it.mountain } }
    // 画像が替わっても(下書きから本番など)、新しい結果が出るまで前の札を残す。iOS と同じ。
    var visible by remember { mutableStateOf<List<PanoramaPeak>>(emptyList()) }
    LaunchedEffect(image, peaks) {
        val img = image ?: run {
            visible = emptyList()
            return@LaunchedEffect
        }
        visible = withContext(Dispatchers.Default) {
            val seen = peaks.map { it.seenFrom(img.latitude, img.longitude) }
                .filter { it.distanceKm <= min(TerrainPanorama.MAX_DISTANCE_KM, img.grid.reachKm) }
            // 足もとのすぐ近くの山(谷川岳のオキノ耳から 0.3 km のトマノ耳など)も、画像の範囲に入れば札を付ける。
            // 山の一覧が変わって計算し直すときは、前の計算を途中でやめる。
            TerrainPanorama.visiblePeaks(img.grid, img.eyeM, seen, img.view) { !isActive }
        }
    }
    // 拡大しているときに重ねる、細かく描き直した画像。
    var detail by remember(image) { mutableStateOf<PanoramaDetailImage?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val bleedPx = with(LocalDensity.current) { bottomBleed.toPx() }
    val detailView = image?.takeIf { !it.preview && canvasSize != IntSize.Zero }?.let {
        PanoramaDetail.view(it.view, panoramaScreen(it, canvasSize.width.toDouble(), canvasSize.height.toDouble(), headingDeg, fovDeg, tiltDeg, verticalScale, chrome.skylineRatio),
            canvasSize.height + bleedPx.toDouble(), detail?.view)
    }
    val currentRenderDetail by rememberUpdatedState(renderDetail)
    LaunchedEffect(image, detailView) {
        if (image == null || detailView == null) {
            detail = null
        } else if (detail?.view != detailView) {
            delay(DETAIL_DELAY_MS)
            currentRenderDetail(image, detailView)?.let { detail = it }
        }
    }
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = (13 * textScale).sp, fontWeight = FontWeight.Medium, color = PanoramaLabelText)
    // タグ(「日本百名山」など)のある山は、少し大きい太字にする。
    val taggedStyle = TextStyle(fontSize = (14 * textScale).sp, fontWeight = FontWeight.Bold, color = PanoramaLabelText)
    // 札の高さは、タグの有無によらず背の高い方(タグのある山)にそろえる。ばらばらだと、重ねるときにわずかに足りず段が余分に空く。
    val rowHeight = remember(measurer, taggedStyle) { measurer.measure("山", taggedStyle).size.height } // 高さを測るだけ。文言チェック対象外
    // 札の文字の大きさは山と文字の大きさで決まるので、覚えておいて向きを変えるたびに測り直さない。
    val layouts = remember(visible, textScale) { HashMap<String, TextLayoutResult>() }
    // タップを受けたときに、最後に描いた札から山を探す。
    val placedLabels = remember { ArrayList<Pair<Rect, Mountain>>() }
    val tracker = remember { PanoramaLabelTracker() }
    // 札の濃さや位置が変わっている途中は、向きが変わらなくても画面の更新ごとに描き直す。
    var labelsAnimating by remember { mutableStateOf(false) }
    var labelFrame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(labelsAnimating) {
        while (labelsAnimating) withFrameMillis { labelFrame = it }
    }
    val currentOnTap by rememberUpdatedState(onMountainTap)
    val currentOnBackgroundTap by rememberUpdatedState(onBackgroundTap)
    val density = LocalDensity.current
    // 画像の地面に重ねる色。透明な空には色が付かない。昼は重ねない。
    val groundFilter = remember(tone) {
        if (tone.groundTintAlpha == 0.0) null else ColorFilter.tint(rgb(tone.groundTint).copy(alpha = tone.groundTintAlpha.toFloat()), BlendMode.SrcAtop)
    }
    val tapeMeasurer = rememberTextMeasurer()
    val tapeStyles = remember(textScale) { DialTextStyles(textScale) }
    val tapeTexts = rememberDialTexts()
    Canvas(
        modifier.drawWithContent {
            clipPanorama(bottomBleed) { this@drawWithContent.drawContent() }
        }.onSizeChanged { canvasSize = it }.pointerInput(Unit) {
            detectTapGestures { offset ->
                val hit = synchronized(placedLabels) {
                    val boxes = placedLabels.map { (box, _) ->
                        PanoramaLabels.Area(box.left.toDouble(), box.top.toDouble(), box.right.toDouble(), box.bottom.toDouble())
                    }
                    PanoramaLabels.nearest(boxes, offset.x.toDouble(), offset.y.toDouble(), LABEL_TOUCH.toPx().toDouble())
                        ?.let { placedLabels[it] }
                }
                if (hit != null) currentOnTap(hit.second) else currentOnBackgroundTap()
            }
        },
    ) {
        val screen = panoramaScreen(image, size.width.toDouble(), size.height.toDouble(), headingDeg, fovDeg, tiltDeg, verticalScale, chrome.skylineRatio)
        val pxPerDeg = screen.pxPerDeg
        // 画面下端の余白の裏まで地面を描く(Canvas は自分の大きさの外にも描ける)。
        val groundBottom = size.height + bottomBleed.toPx()
        val view = image?.view ?: PanoramaView()
        drawSky(screen, tone, groundBottom)
        if (image == null) {
            synchronized(placedLabels) { placedLabels.clear() }
            labelsAnimating = false
            if (chrome.skyBand) drawSkyBand(screen, tone)
            drawHeadingTape(chrome, headingDeg, altitudeM, screen.fovDeg, tapeMeasurer, tapeStyles, tapeTexts, tone.dark)
            return@Canvas
        }
        val scale = pxPerDeg * view.degPerPx
        val top = screen.y(view.topDeg)
        val bottom = screen.y(view.bottomDeg)
        val fullWidth = 360 * pxPerDeg
        val drawChunks = {
            var chunkStart = 0
            for (chunk in image.chunks) {
                val left0 = screen.x(chunkStart * view.degPerPx)
                for (turn in -1..1) {
                    val left = left0 + turn * fullWidth
                    val right = left + chunk.width * scale
                    if (right < 0 || left > size.width) continue
                    val l = left.roundToInt()
                    val r = right.roundToInt()
                    val t = top.roundToInt()
                    val b = bottom.roundToInt()
                    drawImage(chunk, dstOffset = IntOffset(l, t), dstSize = IntSize(r - l, b - t), colorFilter = groundFilter, filterQuality = FilterQuality.Low)
                    // 画像の下より下は、いちばん下の行を引き伸ばして足元の地面にする(その上に一様な色を重ねて縦縞を消す)。
                    if (b < groundBottom) {
                        drawImage(chunk, srcOffset = IntOffset(0, chunk.height - 1), srcSize = IntSize(chunk.width, 1),
                            dstOffset = IntOffset(l, b), dstSize = IntSize(r - l, groundBottom.roundToInt() - b + 1),
                            colorFilter = groundFilter, filterQuality = FilterQuality.Low)
                    }
                }
                chunkStart += chunk.width
            }
        }
        val detailArea = detail?.let { d ->
            val left = screen.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * pxPerDeg
            Rect(left.roundToInt().toFloat(), screen.y(d.view.topDeg).roundToInt().toFloat(),
                (left + d.view.width * d.view.degPerPx * pxPerDeg).roundToInt().toFloat(), screen.y(d.view.bottomDeg).roundToInt().toFloat())
        }
        // 細かく描き直した画像の空も透明なので、重ねる所には粗い画像を描かない(粗い稜線が空に透けて見えるため)。
        if (detailArea == null) {
            drawChunks()
        } else {
            clipRect(detailArea.left, detailArea.top, detailArea.right, detailArea.bottom, ClipOp.Difference) { drawChunks() }
        }
        // 拡大しているときは、細かく描き直した範囲を重ねる。
        detail?.let { d ->
            val left = screen.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * pxPerDeg
            val t = screen.y(d.view.topDeg).roundToInt()
            val b = screen.y(d.view.bottomDeg).roundToInt()
            var x = 0
            for (chunk in d.chunks) {
                val l = (left + x * d.view.degPerPx * pxPerDeg).roundToInt()
                x += chunk.width
                val r = (left + x * d.view.degPerPx * pxPerDeg).roundToInt()
                if (r < 0 || l > size.width) continue
                drawImage(chunk, dstOffset = IntOffset(l, t), dstSize = IntSize(r - l, b - t), colorFilter = groundFilter, filterQuality = FilterQuality.Low)
            }
        }
        // 画像の下端から [FOOT_FADE] のあいだに、引き伸ばした行の色から足もとの一様な色へ変え、その下は一様な色で塗る。
        // 1 行を引き伸ばしたままだと、列ごとの色の違いが縦縞の壁に見えるため。
        if (bottom < groundBottom) {
            val foot = Color(tone.ground(image.footColor))
            val fade = FOOT_FADE.toPx()
            val start = bottom.toFloat()
            drawRect(
                Brush.verticalGradient(listOf(foot.copy(alpha = 0f), foot), startY = start, endY = start + fade),
                topLeft = Offset(0f, start),
                size = Size(size.width, fade),
            )
            if (start + fade < groundBottom) drawRect(foot, topLeft = Offset(0f, start + fade), size = Size(size.width, groundBottom - start - fade))
        }

        // 山名の札。画面に入る山だけを、出す順に測って並べる。
        // 画面の端から出た札が消えきるまでは、少し外の山も渡す。
        val half = screen.fovDeg / 2 + max(5.0, LABEL_OUTSIDE.toPx() / pxPerDeg)
        val near = visible.filter { abs(Heading.delta(headingDeg, it.peak.bearingDeg)) < half }
        // 拡大中は、画面の中央に近い山ほど先にする。
        val shown = PanoramaFocus.order(near.map { p ->
            PanoramaFocus.Peak(
                p.priority,
                hypot(screen.x(p.peak.bearingDeg) - size.width / 2, screen.y(p.angleDeg) - size.height / 2) / (size.width / 2),
                tracker.isShown(p.peak.mountain.id),
            )
        }, zoom).map { near[it] }
        val padX = LABEL_PAD_X.toPx()
        val padY = LABEL_PAD_Y.toPx()
        val leader = LABEL_LEADER.toPx()
        val texts = shown.map { p ->
            val mountain = p.peak.mountain
            layouts.getOrPut(mountain.id) { measurer.measure(mountain.name, if (mountain.displayTags.isEmpty()) style else taggedStyle) }
        }
        val candidates = shown.mapIndexed { i, p ->
            val text = texts[i]
            PanoramaLabels.Candidate(
                x = screen.x(p.peak.bearingDeg),
                bottom = screen.y(p.angleDeg) - leader,
                width = text.size.width + padX * 2.0 + if (p.peak.mountain.displayTags.isEmpty()) 0f else tagMarkSpace(text),
                height = max(text.size.height, rowHeight) + padY * 2.0,
                peakY = screen.y(p.angleDeg),
            )
        }
        // 札は上の方位の目盛りと、左右の丸いボタンに重ねない。
        val buttonAreas = chrome.buttonsHeight?.let { height ->
            val top = size.height - height.toPx().toDouble()
            val side = (MAP_BUTTON_MARGIN + MAP_BUTTON_SIZE).toPx().toDouble()
            listOf(
                PanoramaLabels.Area(0.0, top, side, size.height.toDouble()),
                PanoramaLabels.Area(size.width - side, top, size.width.toDouble(), size.height.toDouble()),
            )
        }.orEmpty()
        labelFrame // 読んでおき、変わるたびに描き直す。
        val placed = tracker.update(
            SystemClock.uptimeMillis(), shown.map { it.peak.mountain.id }, candidates, size.width.toDouble(), maxPeaks,
            // 上下に動かしただけでは並べ直さない(向きを変えたときと同じ)よう、ずらす前の地平線の高さを使う。
            layoutKey = listOf(pxPerDeg, baseHorizonY(image, size.height.toDouble(), pxPerDeg, verticalScale, chrome.skylineRatio), size.width, size.height, textScale),
            edgeMargin = LABEL_EDGE_MARGIN.toPx().toDouble(),
            minTop = chrome.labelTop.toPx().toDouble(),
            maxBottom = size.height - (DialGeometry.ORIGIN_BOTTOM_DP.dp + chrome.insetBottom).toPx().toDouble(),
            avoid = buttonAreas,
            // 縦画面の最上部は不透明な帯に隠れる。
            // 見下ろしているときは、方位目盛りの裏に入った遠くの山の札を、目盛りの下に並べない(見たい手前の景色を隠すため)。
            visibleTop = when {
                tiltDeg < 0 -> chrome.labelTop.toPx().toDouble()
                chrome.skyBand -> DialGeometry.HEADER_HEIGHT_DP.dp.toPx().toDouble()
                else -> 0.0
            },
        )
        labelsAnimating = tracker.animating
        val hits = ArrayList<Pair<Rect, Mountain>>()
        val corner = CornerRadius(4.dp.toPx())
        val boxes = placed.map { p ->
            val c = candidates[p.index]
            Rect(Offset((c.x - c.width / 2).toFloat(), p.bottom.toFloat() - c.height.toFloat()), Size(c.width.toFloat(), c.height.toFloat()))
        }
        // 線と山頂の点は、山名より先にまとめて描く。山名には下地が無いので、山名に重なる部分は描かない。
        val boxArea = Path().apply { boxes.forEach { addRoundRect(RoundRect(it, corner)) } }
        val labelLine = if (tone.dark) PanoramaLabelLineDark else PanoramaLabelLine
        clipPath(boxArea, ClipOp.Difference) {
            placed.forEachIndexed { i, p ->
                // 大きく拡大していて札が山頂のすぐ下にあるときは、線も山頂の点も描かない。
                if (!p.pointer) return@forEachIndexed
                val c = candidates[p.index]
                val peak = Offset(c.x.toFloat(), c.peakY.toFloat())
                // 線は札の近い方の端まで引く(札が山頂より下にあるときは下へ)。
                drawLine(labelLine, peak, Offset(peak.x, peak.y.coerceIn(boxes[i].top, boxes[i].bottom)),
                    strokeWidth = with(density) { 1.dp.toPx() }, alpha = p.alpha.toFloat())
                drawCircle(labelLine, radius = with(density) { 2.5.dp.toPx() }, center = peak, alpha = p.alpha.toFloat())
            }
        }
        placed.forEachIndexed { i, p ->
            val text = texts[p.index]
            val box = boxes[i]
            drawLabel(text, tagged = shown[p.index].peak.mountain.displayTags.isNotEmpty(), box, alpha = p.alpha.toFloat(), dark = tone.dark)
            // 消えかけの札はタップを受けない。
            if (p.tappable) hits += box to shown[p.index].peak.mountain
        }
        synchronized(placedLabels) {
            placedLabels.clear()
            placedLabels.addAll(hits)
        }
        if (chrome.skyBand) drawSkyBand(screen, tone)
        drawHeadingTape(chrome, headingDeg, altitudeM, screen.fovDeg, tapeMeasurer, tapeStyles, tapeTexts, tone.dark)
    }
}

/** 拡大や上下移動で地形がステータスバーに重ならないよう、下端の余白だけ描画範囲に含める。 */
internal inline fun DrawScope.clipPanorama(bottomBleed: Dp, draw: DrawScope.() -> Unit) {
    clipRect(bottom = size.height + bottomBleed.toPx(), block = draw)
}

/**
 * 縦画面の最上部、方位盤のヘッダーと同じ高さに敷く、空の色だけの不透明な帯。配布版ではこの上に広告を出し、眺望は帯の下から見せる。
 * ステータスバーの裏の色から、帯のすぐ下に見える空の色へなだらかにつなぎ、境目を目立たせない。
 */
private fun DrawScope.drawSkyBand(screen: PanoramaScreen, tone: PanoramaTone) {
    val height = DialGeometry.HEADER_HEIGHT_DP.dp.toPx()
    val belowDeg = (screen.horizonY - height) / (screen.pxPerDeg * screen.verticalScale)
    val below = Color(tone.sky(belowDeg))
    drawRect(Brush.verticalGradient(listOf(tone.bandTopColor, below), startY = 0f, endY = height), size = Size(size.width, height))
}

/** 0xRRGGBB の不透明な色。 */
private fun rgb(value: Int) = Color(0xFF000000.toInt() or value)

/** 最上部の帯の上端とステータスバーの裏の色([PanoramaTone.bandTop])。 */
internal val PanoramaTone.bandTopColor: Color get() = rgb(bandTop)

/** 画像の後ろの空を、高さ [height] まで描く。夜は星も散らす。 */
private fun DrawScope.drawSky(screen: PanoramaScreen, tone: PanoramaTone, height: Float) {
    val (lowDeg, _) = tone.skyStops.first()
    val (highDeg, _) = tone.skyStops.last()
    val stops = tone.skyStops.reversed().map { (deg, color) -> ((highDeg - deg) / (highDeg - lowDeg)).toFloat() to rgb(color) }
    drawRect(
        Brush.verticalGradient(*stops.toTypedArray(), startY = screen.y(highDeg).toFloat(), endY = screen.y(lowDeg).toFloat()),
        size = Size(size.width, height),
    )
    if (!tone.dark) return
    for (star in PanoramaStars.ALL) {
        val y = screen.y(star.elevationDeg).toFloat()
        if (y < 0 || y > height) continue
        val x = screen.x(star.bearingDeg).toFloat()
        if (x < 0 || x > size.width) continue
        drawCircle(Color.White, radius = star.radius.dp.toPx(), center = Offset(x, y), alpha = star.alpha.toFloat())
    }
}

/** 今の時間帯(日本時間)。1 分ごとと、アプリに戻ったときに確かめ直す。 */
@Composable
internal fun rememberCurrentTimeOfDay(): TimeOfDay {
    var time by remember { mutableStateOf(TimeOfDay.at(Instant.now())) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                time = TimeOfDay.at(Instant.now())
                delay(60_000)
            }
        }
    }
    return time
}

/** 幅 [widthPx]・高さ [heightPx] の画面に [image] の眺望を出すときの位置。 */
private fun panoramaScreen(
    image: PanoramaImage?,
    widthPx: Double,
    heightPx: Double,
    headingDeg: Double,
    fovDeg: Double,
    tiltDeg: Double,
    verticalScale: Double,
    skylineRatio: Double,
): PanoramaScreen {
    // 描画だけは、バネで一時的に広がったり狭まったりする幅をそのまま使う。
    val pxPerDeg = widthPx / fovDeg
    val horizonY = baseHorizonY(image, heightPx, pxPerDeg, verticalScale, skylineRatio) + tiltDeg * pxPerDeg * verticalScale
    return PanoramaScreen(widthPx, headingDeg, pxPerDeg, horizonY, verticalScale)
}

/** 景色を上下にずらす前の、地平線の高さ(画素)。 */
private fun baseHorizonY(image: PanoramaImage?, heightPx: Double, pxPerDeg: Double, verticalScale: Double, skylineRatio: Double): Double =
    PanoramaScreen.horizonY(heightPx, pxPerDeg * verticalScale, image?.skylineDeg ?: Double.NaN, skylineRatio)

/**
 * [chrome] の位置に、方位目盛りと、方位と標高の札を描く(ヘディングアップの方位盤と同じ見た目)。画面の幅に入る方位の幅が [spanDeg] 度で、
 * 目盛りの幅が画面より狭いときも、目盛りの方位の真下にその方位の景色が来る。
 */
private fun DrawScope.drawHeadingTape(
    chrome: PanoramaChrome,
    headingDeg: Double,
    altitudeM: Double?,
    spanDeg: Double,
    textMeasurer: TextMeasurer,
    styles: DialTextStyles,
    texts: DialTexts,
    dark: Boolean,
) {
    val tapeHeight = DialGeometry.TAPE_HEIGHT_DP.dp.toPx()
    val zoom = chrome.tapeZoom
    val side = size.width * (1 - chrome.tapeShare) / 2
    val tapeWidth = size.width * chrome.tapeShare
    val top = chrome.readoutTop.toPx() - (READOUT_GAP.toPx() + tapeHeight) * zoom
    withTransform({
        translate(left = side, top = top)
        scale(zoom, zoom, pivot = Offset.Zero)
        // 縮めたあとに目盛りの幅になるよう、描く範囲を倍率の分だけ広げておく。
        inset(left = 0f, top = 0f, right = size.width - tapeWidth / zoom, bottom = 0f)
    }) {
        drawTape(headingDeg, tapeHeight, textMeasurer, spanDeg * chrome.tapeShare, dark)
        drawReadout(headingDeg, altitudeM, tapeHeight, textMeasurer, styles, texts, dark = dark)
    }
}

/** タグの印([drawLabel])のために、山名の左に空ける幅(画素)。印の大きさは文字の大きさに合わせる。 */
private fun tagMarkSpace(text: TextLayoutResult): Float = text.size.height * (TAG_MARK_WIDTH + TAG_MARK_GAP)

/**
 * 山名の札 1 枚。景色を隠さないよう下地は敷かず、空でも山肌でも読めるように文字を白く縁取る。
 * 夜([dark])は、明るい文字を紺で縁取る。
 * タグのある山([tagged])は、色だけに頼らず見分けられるよう、山名の左に金色の三角の印を付ける(文字も太字にしてある)。
 */
private fun DrawScope.drawLabel(text: TextLayoutResult, tagged: Boolean, box: Rect, alpha: Float, dark: Boolean) {
    val haloColor = if (dark) PanoramaLabelHaloDark else Color.White
    val halo = Stroke(width = LABEL_HALO.toPx() * 2, join = StrokeJoin.Round)
    val left = box.left + LABEL_PAD_X.toPx()
    val topLeft = Offset(if (tagged) left + tagMarkSpace(text) else left, box.center.y - text.size.height / 2f)
    if (tagged) {
        val width = text.size.height * TAG_MARK_WIDTH
        val half = width * 0.43f
        val mark = Path().apply {
            moveTo(left, box.center.y + half)
            lineTo(left + width / 2, box.center.y - half)
            lineTo(left + width, box.center.y + half)
            close()
        }
        drawPath(mark, haloColor, alpha = alpha, style = halo)
        drawPath(mark, PanoramaTagMark, alpha = alpha)
    }
    drawText(text, color = haloColor, topLeft = topLeft, alpha = alpha, drawStyle = halo)
    // 描き方は前に描いたときのものが残るので、塗りに戻す。
    drawText(text, color = if (dark) PanoramaLabelTextDark else PanoramaLabelText, topLeft = topLeft, alpha = alpha, drawStyle = Fill)
}

/** 山名の文字のまわりの余白。文字の縁取りが収まる幅にする。 */
private val LABEL_PAD_X = 3.dp
private val LABEL_PAD_Y = 1.dp

/** 山名の文字の縁取りの太さ。 */
private val LABEL_HALO = 1.6.dp

/** 山名のまわりの、タップを受ける幅。文字だけの小さな札でも押しやすいように広めにとる。 */
private val LABEL_TOUCH = 12.dp

/** タグの印の幅と、山名との間。どちらも文字の行の高さに対する比。 */
private const val TAG_MARK_WIDTH = 0.65f
private const val TAG_MARK_GAP = 0.12f

/** 札を出し始める、画面の横の端からの距離。端を行き来して点滅しないようにする。 */
private val LABEL_EDGE_MARGIN = 8.dp

/** 山頂が画面の横の端からこれだけ外に出るまで、消えかけの札を描く。 */
private val LABEL_OUTSIDE = 80.dp

private val PanoramaLabelText = Color(0xFF2E3A40)
private val PanoramaTagMark = Color(0xFFE08A00)
private val PanoramaLabelLine = Color(0xCC2E3A40)
private val PanoramaLabelTextDark = Color(0xFFF2F5FA)
private val PanoramaLabelHaloDark = Color(0xFF0B1533)
private val PanoramaLabelLineDark = Color(0xCCF2F5FA)

/** 眺望の格子の段を、その場で計算したときの視点と標高、地表の濃さ(読んでいれば)。[PanoramaBuilder] が近くで作り直すときに写すもと。 */
private class RingSource(val lat: Double, val lon: Double, val heights: FloatArray) {
    var cover: PanoramaCover.Samples? = null
}
