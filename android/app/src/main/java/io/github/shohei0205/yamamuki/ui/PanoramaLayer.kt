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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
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
import io.github.shohei0205.yamamuki.core.PanoramaPreviewKey
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaRingShift
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaSequence
import io.github.shohei0205.yamamuki.core.PanoramaStars
import io.github.shohei0205.yamamuki.core.PanoramaTexture
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TerrainElevation
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.TerrainSurfaceCache
import io.github.shohei0205.yamamuki.core.displayTags
import io.github.shohei0205.yamamuki.core.seenFrom
import io.github.shohei0205.yamamuki.data.SurfaceTileSource
import io.github.shohei0205.yamamuki.data.TerrainTileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime
import java.util.concurrent.Executors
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
    val strokes: PanoramaStrokes? = null,
)

/** 線の座標だけを事前に作る。表示時には見えている区間を地形画像の 2 行分の太さで描く。 */
class PanoramaStrokes(val lines: PanoramaSequence.Lines, texture: PanoramaTexture?) {
    private val starts = IntArray(lines.width + 1)
    private val points: FloatArray
    // 実画素のマスクを再利用する。全周や深いズームでも画面外をまとめて確保しない。
    private val masks = object : android.util.LruCache<Long, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
    }
    private var scaleX = 0f
    private var scaleY = 0f
    private var cachedThickness = 0f
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
        alpha = ((1 - (texture?.ridgeShade ?: PanoramaPalette.VIEW.ridgeShade)) * 255).roundToInt()
    }

    init {
        val joined = lines.joinedRidges()
        for (x in 0 until lines.width) starts[x + 1] = starts[x] + joined[x].size * 4
        points = FloatArray(starts.last())
        for (x in 0 until lines.width) {
            var p = starts[x]
            for (item in joined[x]) {
                val row = item shr 6
                points[p++] = side(joined, x - 1, row)
                points[p++] = row / 64f
                points[p++] = side(joined, x + 1, row)
                points[p++] = (item and 63) * (255f / 45f)
            }
        }
    }

    // 隣の列で 1 行以内の線だけ、列の境で高さをそろえる。
    private fun side(joined: Array<IntArray>, x: Int, row: Int): Float {
        var closest = row
        var distance = 65
        if (x in 0 until lines.width) for (item in joined[x]) {
            val other = item shr 6
            val delta = kotlin.math.abs(other - row)
            if (delta < distance) {
                closest = other
                distance = delta
            }
        }
        return (row + closest) / 128f
    }

    private fun mask(left: Int, top: Int, sx: Float, sy: Float, thickness: Float): Bitmap {
        val key = (left.toLong() shl 32) or top.toLong()
        masks.get(key)?.let { return it }
        // 詳細画像を待つ間は、引き伸ばした地形の境目に線の中心を寄せる。
        val lift = (sy - thickness / 2).coerceIn(0f, thickness / 2)
        var alpha: ByteArray? = null
        for (x in 0 until SIDE) {
            val source = (left + x + 0.5f) / sx
            val col = source.toInt()
            if (col >= lines.width) break
            // 地形の色と同じく、列の中心を通るように左右を補間する。
            val f = (source - col) * 2
            val side = if (f < 1) 0 else 2
            val weight = kotlin.math.abs(f - 1)
            var i = starts[col]
            while (i < starts[col + 1]) {
                val center = points[i + 1]
                val y = (center + (points[i + side] - center) * weight) * sy - top - lift
                val strength = points[i + 3]
                i += 4
                val end = y + thickness
                if (end <= 0 || y >= SIDE) continue
                val data = alpha ?: ByteArray(SIDE * SIDE).also { alpha = it }
                // タイルの境をまたぐ線も、各行と重なる部分の長さで濃さを決める。
                for (r in max(0, y.toInt()) until min(SIDE, kotlin.math.ceil(end).toInt())) {
                    val coverage = ((min(end, r + 1f) - max(y, r.toFloat())) * strength).roundToInt()
                    val p = r * SIDE + x
                    if (coverage > (data[p].toInt() and 255)) data[p] = coverage.toByte()
                }
            }
        }
        val result = alpha?.let {
            Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ALPHA_8).apply {
                copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(it))
                prepareToDraw()
            }
        } ?: empty
        masks.put(key, result)
        return result
    }

    fun draw(canvas: android.graphics.Canvas, left: Float, top: Float, sx: Float, sy: Float, width: Float, thickness: Float) {
        if (sx <= 0 || sy <= 0 || left >= width || left + lines.width * sx <= 0) return
        if (scaleX != sx || scaleY != sy || cachedThickness != thickness) {
            masks.evictAll()
            scaleX = sx
            scaleY = sy
            cachedThickness = thickness
        }
        val right = min(width - left, lines.width * sx)
        val bottom = min(canvas.height - top, lines.height * sy)
        for (x in max(0, (-left / SIDE).toInt()) * SIDE until kotlin.math.ceil(right).toInt() step SIDE) {
            for (y in max(0, (-top / SIDE).toInt()) * SIDE until kotlin.math.ceil(bottom).toInt() step SIDE) {
                val bitmap = mask(x, y, sx, sy, thickness)
                if (bitmap !== empty) canvas.drawBitmap(bitmap, x + left, y + top, paint)
            }
        }
    }

    private companion object {
        const val SIDE = 256
        val empty by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8) }
    }
}

/** 拡大したときに、画面に見えている範囲([view])だけを細かく描き直した画像。360° の画像([PanoramaImage])に重ね、同じ幅ずつに分けて持つ。 */
class PanoramaDetailImage(val chunks: List<ImageBitmap>, val view: PanoramaView, val strokes: PanoramaStrokes? = null)

/** 眺望の地面を塗り分けるのに使う地表データ(esa-worldcover)の SQLite と、その中のデータセットの ID。 */
data class PanoramaSurface(val file: File, val datasetId: String)

/**
 * 地形データ(gsi-terrain)の SQLite から、視点の眺望の画像を作る。SQLite は最初に作るときに開く。
 * 視点の周りの格子の標高を計算し([TerrainPanorama.ringPoints])、列ごとに見上げる角度をたどって描く。
 * どちらも重いので、画面を描くスレッドとは別のところで、行・列のまとまりごとに並行に計算する。
 * [surface] があれば、格子の点の森林と水域の濃さも読み([PanoramaCover])、地面を塗り分ける。
 */
class PanoramaBuilder(private val file: File, private val datasetId: String, private val surface: PanoramaSurface? = null) {
    // スクロール中は画面更新に GPU を空け、地形は同じ解像度のまま低優先度で計算する。
    @Volatile var panning = false
    // 操作中の列計算と画面外の先読みを低い優先度で行う。
    private val background = Executors.newSingleThreadExecutor { task ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "PanoramaBackground")
    }.asCoroutineDispatcher()
    private val mutex = Mutex()

    // 最初の拡大画像と移動で描き足した帯を可変サイズのタイルとして保持する。
    // 上下の余白も含めて 16 MiB まで。描画済みの配列そのものを使う。
    private class Tile(val view: PanoramaView, val pixels: IntArray, val first: Int, val lines: PanoramaSequence.Lines)
    private val tiles = ArrayDeque<Tile>()
    private var tileOwner = java.lang.ref.WeakReference<PanoramaImage>(null)
    private var tileGpu = false

    private fun saveTile(tile: Tile) {
        if (tile.pixels.size > PanoramaDetail.TILE_PIXELS) return
        var size = tiles.sumOf { it.pixels.size } + tile.pixels.size
        while (tiles.size >= 64 || size > PanoramaDetail.TILE_PIXELS) size -= tiles.removeLast().pixels.size
        tiles.addFirst(tile)
    }
    private var source: TerrainTileSource? = null
    private var surfaceSource: SurfaceTileSource? = null
    private var gpuRenderer: PanoramaGpuRenderer? = null
    private var gpuGrid = java.lang.ref.WeakReference<PanoramaGrid>(null)
    private var geometry: PanoramaSequence? = null
    private var gpuInput: PanoramaGpuInput? = null

    /**
     * 同じ地点では全段、近くで作り直すときには外側の粗い段だけ、前にその場で求めた標高と地表の濃さを使う
     * ([PanoramaRingShift])。写したものは入れない(写すたびにぼやけるため)。
     */
    private val ringSources = HashMap<PanoramaRing, RingSource>()
    private var initialTerrain: Triple<Double, Double, Double>? = null
    private var lastPreview: Pair<PanoramaPreviewKey, PanoramaImage>? = null
    private val _progress = MutableStateFlow<Float?>(null)

    /** 作っている途中の進み具合(0〜1)。作っていなければ null。 */
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    /**
     * 緯度 [lat]・経度 [lon] の眺望を作る。目の高さは、地面の標高 [groundM](山頂から見るときはその標高)に人の背丈を足す。
     * [groundM] が null なら格子の地面の高さを使う。地形データが無い・使えるレベルが無ければ null。
     * 作るのに時間がかかる端末でも早めに見られるよう、先に粗い下書き([TerrainPanorama.previewRings])を作って
     * [onPreview] に渡し、そのあと本番の眺望を作って返す。[gpu] なら、下書きを GPU で描く(使えなければ CPU で描く)。
     * [distanceKm] km より遠くは描かない(短いほど早く作れる。[TerrainPanorama.rings])。
     * [map] があれば、本番の地面に地図を貼る。下書きは地図を待たずに地表データの色で描き、そのあいだに地図を取る。
     * 地図が取れなければ(圏外など)、本番も地表データの色で描く。
     */
    suspend fun build(
        lat: Double,
        lon: Double,
        groundM: Double?,
        gpu: Boolean = false,
        distanceKm: Int = TerrainPanorama.DEFAULT_DISTANCE_KM,
        map: PanoramaMap? = null,
        onPreview: (PanoramaImage) -> Unit = {},
    ): PanoramaImage? = mutex.withLock {
        try {
            gpuInput = null
            tiles.clear()
            _progress.value = 0f
            withContext(Dispatchers.Default) {
                // 地形タイルの補間の準備(三角形分割など)は、下書きと本番・並行に計算する処理・段のあいだで共有する。
                // 作り終えたら捨てる(眺望を出しているあいだ、メモリに残さない)。
                val meshes = TerrainSurfaceCache()
                val rings = TerrainPanorama.rings(distanceKm)
                val mapScope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
                try {
                    val mapLoaded = map?.start(mapScope, lat, lon, rings.last().halfKm)
                    val key = PanoramaPreviewKey(lat, lon, groundM, distanceKm, gpu)
                    val cached = lastPreview?.takeIf { it.first == key }?.second
                    lastPreview = null
                    val draftRings = TerrainPanorama.previewRings(rings)
                    val renderPreview: suspend () -> PanoramaImage = if (cached != null) {
                        { setProgress(PREVIEW_SHARE); cached }
                    } else {
                        if (gpu && gpuRenderer == null) gpuRenderer = PanoramaGpuRenderer().also { it.prepare() }
                        prepareLocked(lat, lon, groundM, draftRings, TerrainPanorama.PREVIEW_VIEW, 0f, PREVIEW_SHARE,
                            preview = true, meshes = meshes, gpu = gpu) ?: return@withContext null
                    }
                    // 下書きを描く間に本番の格子を作る。GPU と描画用キャッシュは順番に使う。
                    val preview = async {
                        val image = renderPreview()
                        withContext(Dispatchers.Main) { onPreview(image) }
                        image
                    }
                    val renderFull = prepareLocked(lat, lon, groundM, rings, PanoramaView(), PREVIEW_SHARE, 1f, preview = false, meshes = meshes, gpu = gpu,
                        map = mapLoaded)
                    val draft = preview.await()
                    // 移動に合わせて補間した格子や、地表を読み込めなかった画像は次回作り直す。
                    if ((surface == null || draft.cover != null) && (!gpu || gpuInput != null || cached != null) &&
                        draftRings.all { ring -> ringSources[ring]?.let { it.lat == lat && it.lon == lon } == true }) {
                        lastPreview = key to draft
                    }
                    renderFull?.invoke()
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
     * [gpu] なら、下書きを GPU で描く(使えなければ CPU で描く)。[map] は、地面に貼る地図がそろうのを待つ処理([PanoramaMap.start])。
     */
    private suspend fun prepareLocked(
        lat: Double,
        lon: Double,
        groundM: Double?,
        rings: List<PanoramaRing>,
        base: PanoramaView,
        progressFrom: Float,
        progressTo: Float,
        preview: Boolean,
        meshes: TerrainSurfaceCache,
        gpu: Boolean,
        map: (suspend () -> PanoramaMap.Loaded?)? = null,
    ): (suspend () -> PanoramaImage)? = coroutineScope {
        val source = source ?: TerrainTileSource(file, datasetId).also { source = it }
        val levels = rings.map { TerrainPanorama.ringLevel(source.levels, it, lat) ?: return@coroutineScope null }
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
        val span = progressTo - progressFrom
        // 進み具合は、格子の行を 8 割、描く列を 2 割とみなす。
        val totalRows = rings.sumOf { it.samples }
        val doneRows = AtomicInteger()
        // 段ができたら、次の段の標高と並行して地表を読む。地表の読み込み同士は直列にする。
        val covers = mutableListOf<Deferred<Pair<ByteArray, ByteArray>?>>()
        fun startCover(ring: PanoramaRing, points: DoubleArray, shift: PanoramaRingShift?) {
            if (surface == null) return
            val from = ringSources[ring]
            val previous = covers.lastOrNull()
            covers += async {
                if (previous != null && previous.await() == null) return@async null
                ensureActive()
                readCover(lat, ring, points, shift, from)
            }
        }
        // タイルの準備を待つ間に別の段も進める。全段で同じ並列数の上限を使う。
        val dispatcher = Dispatchers.Default.limitedParallelism(workers)
        suspend fun sample(k: Int, ring: PanoramaRing): Pair<DoubleArray, FloatArray> = coroutineScope {
            // CPU で下書きを描くときは、最初の段を 1 並列にして本番の標高計算との競合を減らす。
            val rowWorkers = when {
                k == 0 && !gpu -> 1
                preview || k == 0 -> minOf(2, workers)
                else -> workers
            }
            val n = ring.samples
            val points = DoubleArray(n * n * 2)
            val out = FloatArray(n * n)
            // 最初は離れた行を担当し、同じタイルの準備を待つ時間を減らす。以降は空いた処理に配る。
            val nextBlock = AtomicInteger()
            val blockRows = if (preview) (n + rowWorkers - 1) / rowWorkers else 16
            val blocks = (n + blockRows - 1) / blockRows
            val perWorker = (blocks + rowWorkers - 1) / rowWorkers
            (0 until rowWorkers).map {
                async(dispatcher) {
                    val elevation = TerrainElevation(source.store, levels[k], shared = meshes)
                    while (true) {
                        ensureActive()
                        val index = nextBlock.getAndIncrement()
                        if (index >= perWorker * rowWorkers) break
                        val first = (index % rowWorkers * perWorker + index / rowWorkers) * blockRows
                        if (first >= n) continue
                        val end = minOf(n, first + blockRows)
                        TerrainPanorama.ringPoints(lat, lon, ring, points, first, end)
                        for (b in first until end) {
                            ensureActive()
                            for (a in 0 until n) {
                                val i = b * n + a
                                out[i] = elevation.elevationM(points[i * 2], points[i * 2 + 1])?.toFloat() ?: Float.NaN
                            }
                            setProgress(progressFrom + span * 0.8f * doneRows.incrementAndGet() / totalRows)
                        }
                    }
                }
            }.awaitAll()
            points to out
        }
        // 同じ地点は足もとを調整する前の格子をそのまま使う。視点の高さは毎回反映する。
        val exact = rings.map { ring -> ringSources[ring]?.takeIf { it.lat == lat && it.lon == lon } }
        val shifts = rings.mapIndexed { k, ring ->
            if (exact[k] != null) null else ringSources[ring]?.let { from ->
                PanoramaRingShift.of(ring, from.lat, from.lon, lat, lon)?.let { shift -> from to shift }
            }
        }
        // 下書きの描画中は本番の最初の段だけを進め、残りの段はその後に並行して作る。
        val pending = arrayOfNulls<Deferred<Pair<DoubleArray, FloatArray>>>(rings.size)
        fun startRings(first: Int) {
            for (k in first until rings.size) {
                if (exact[k] == null && shifts[k] == null) pending[k] = async { sample(k, rings[k]) }
            }
        }
        if (preview) startRings(0)
        // 結果は内側から順に受け取り、地表の読み込みとキャッシュの更新は従来の順を保つ。
        val heights = rings.mapIndexed { k, ring ->
            val n = ring.samples
            if (!preview && k == 1) startRings(1)
            val cached = exact[k]
            if (cached != null) {
                ensureActive()
                val forest = cached.forest
                val water = cached.water
                if (forest != null && water != null) {
                    val previous = covers.lastOrNull()
                    covers += async { if (previous != null && previous.await() == null) null else forest to water }
                } else if (surface != null) {
                    startCover(ring, TerrainPanorama.ringPoints(lat, lon, ring), null)
                }
                setProgress(progressFrom + span * 0.8f * doneRows.addAndGet(n) / totalRows)
                return@mapIndexed cached.heights
            }
            val reused = shifts[k]
            if (reused != null) {
                val points = DoubleArray(n * n * 2)
                val (from, shift) = reused
                TerrainPanorama.ringPoints(lat, lon, ring, points)
                val out = shift.heights(from.heights)
                val elevation = TerrainElevation(source.store, levels[k], shared = meshes)
                for ((j, i) in shift.missing.withIndex()) {
                    if (j % n == 0) ensureActive()
                    out[i] = elevation.elevationM(points[i * 2], points[i * 2 + 1])?.toFloat() ?: Float.NaN
                }
                setProgress(progressFrom + span * 0.8f * doneRows.addAndGet(n) / totalRows)
                startCover(ring, points, shift)
                return@mapIndexed out
            }
            val (points, out) = pending[k]?.await() ?: sample(k, ring)
            ringSources[ring] = RingSource(lat, lon, out)
            startCover(ring, points, null)
            out
        }
        val measured = PanoramaGrid(rings, heights)
        // 視点のまわりに地形データが無ければ(海外、収録の無い島など)、作れなかったことにする。
        if (!TerrainPanorama.hasTerrain(measured)) return@coroutineScope null
        ensureActive()
        // 同じ地点では、地形の解像度が変わっても最初の視点を保つ。
        val terrainM = initialTerrain?.takeIf { it.first == lat && it.second == lon }?.third
            ?: measured.heightAt(0.0, 0.0).also { initialTerrain = Triple(lat, lon, it) }
        val eyeM = TerrainPanorama.eyeAltitude(groundM, terrainM)
        // 足もとの地形が景色を遮らないように下げる。描画・稜線の目安・山の見え方のどれも、下げた同じ格子を使う。
        val grid = PanoramaFoot.lowered(measured, eyeM)
        // 稜線の見上げる角度は、地平線の位置の目安と、急な斜面の山頂が切れないような画像の上端に使う。
        // 方位を分担し、結果は北から時計回りの順に戻す。
        val skyline = (0 until workers).map { worker ->
            async {
                TerrainPanorama.skylineAngles(grid, eyeM, fromDeg = 360 * worker / workers, untilDeg = 360 * (worker + 1) / workers)
            }
        }.awaitAll().flatten()
        // 山頂から見下ろす足もとの斜面や、下げた地面の縁が切れないよう、画像の下端を広げる。
        val view = TerrainPanorama.fitView(skyline, base, TerrainPanorama.footBottomDeg(measured, grid, eyeM))
        val samples = covers.awaitAll().filterNotNull()
        val cover = if (samples.size == rings.size) PanoramaCover(rings, samples.map { it.first }, samples.map { it.second }) else null
        ensureActive()
        val render: suspend () -> PanoramaImage = {
            val loadedMap = map?.invoke()
            val texture = loadedMap?.texture
            val lines = if (preview) null else PanoramaSequence.Lines(view.width, view.height)
            val pixels = draw(grid, eyeM, view, cover, texture, gpu, prepare = !preview, lines = lines) { setProgress(progressFrom + span * (0.8f + 0.2f * it)) }
            if (texture != null) TerrainPanorama.fadeFoot(pixels, view)
            PanoramaImage(toChunks(pixels, view), view, grid, eyeM, lat, lon, TerrainPanorama.skylineDeg(skyline), skyline.maxOrNull() ?: Double.NaN, TerrainPanorama.footColor(pixels, view),
                cover, texture, preview, mapOnly = loadedMap?.complete == true, map = loadedMap?.surface,
                strokes = lines?.let { PanoramaStrokes(it, texture) })
        }
        render
    }

    /** 先読み中は描画用のロックを離す。次の操作が来たら小さな列のまとまりごとに中断する。 */
    internal suspend fun prefetch(panorama: PanoramaImage, target: PanoramaView, gpu: Boolean): Boolean {
        fun needed() = tileOwner.get() === panorama && tileGpu == gpu &&
            tiles.none { PanoramaDetail.tileOffset(it.view, target) != null }
        val sequence = mutex.withLock {
            if (!needed()) return false
            geometry?.takeIf { it.grid === panorama.grid && it.eyeM == panorama.eyeM &&
                it.cover === panorama.cover && it.texture === panorama.texture } ?: return false
        }
        val (area, first) = PanoramaDetail.padded(target, panorama.view)
        val lines = PanoramaSequence.Lines(area.width, area.height)
        val pixels = withContext(background) {
            val out = IntArray(area.width * area.height)
            for (x in 0 until area.width step 16) {
                ensureActive()
                val frame = sequence.colors(area, x, minOf(x + 16, area.width))
                lines.terrain(frame, out, 0, minOf(16, area.width - x), offset = x, firstX = x)
            }
            ensureActive()
            if (panorama.texture != null) TerrainPanorama.fadeFoot(out, area, panorama.view, panorama.footColor)
            out
        }
        return mutex.withLock {
            if (!needed() || geometry !== sequence) return@withLock false
            saveTile(Tile(target, pixels, first, lines))
            true
        }
    }

    /**
     * 眺望 [panorama] のうち [view] の範囲だけを、眺望を作ったときの格子から細かく描き直す([PanoramaDetail])。
     * [gpu] が有効なときは、斜め移動で拡大画像全体を描き直す。
     */
    suspend fun renderDetail(
        panorama: PanoramaImage, view: PanoramaView, gpu: Boolean, previous: PanoramaDetailImage?,
    ): PanoramaDetailImage = mutex.withLock {
        withContext(Dispatchers.Default) {
            val useGpu = gpu && !panning
            if (tileOwner.get() !== panorama || tileGpu != gpu) {
                tiles.clear()
                tileOwner = java.lang.ref.WeakReference(panorama)
                tileGpu = gpu
            }
            val update = previous?.let { PanoramaDetail.update(it.view, view, useGpu) }
            val lines = PanoramaSequence.Lines(view.width, view.height)
            if (update != null) previous.strokes?.let {
                lines.copy(it.lines, update.oldX, update.oldY, update.newX, update.newY, update.copyWidth, update.copyHeight)
            }
            fun image(chunks: List<ImageBitmap>) = PanoramaDetailImage(chunks, view, PanoramaStrokes(lines, panorama.texture))
            suspend fun render(target: PanoramaView, dx: Int = 0, dy: Int = 0): Pair<IntArray, Int> {
                // GPU の斜め移動では従来どおり全体を描く。
                if (previous == null || update != null || !useGpu) {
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
                }
                val (area, firstRow) = PanoramaDetail.padded(target, panorama.view)
                val added = PanoramaSequence.Lines(area.width, area.height)
                val part = draw(panorama.grid, panorama.eyeM, area, panorama.cover, panorama.texture, useGpu, prepare = true, lines = added)
                lines.copy(added, 0, firstRow, dx, dy, target.width, target.height)
                if (panorama.texture != null) TerrainPanorama.fadeFoot(part, area, panorama.view, panorama.footColor)
                ensureActive()
                saveTile(Tile(target, part, firstRow, added))
                return part to firstRow
            }
            if (update == null) {
                val (part, firstRow) = render(view)
                return@withContext image(toChunks(part, view, firstRow))
            }

            // 左右移動なら、残る画像は CPU に読み戻さずそのまま画面で使う。
            // 細い帯が増えすぎたときは通常のコピーでまとめ直す。
            if (update.copyHeight == view.height && previous.view.height == view.height &&
                update.strips.size == 1 && previous.chunks.size < 16) {
                val strip = update.strips.single()
                val (part, firstRow) = render(strip.view, strip.x, strip.y)
                val added = toChunks(part, strip.view, firstRow)
                var x = 0
                val kept = previous.chunks.mapNotNull { chunk ->
                    val start = max(0, update.oldX - x)
                    val end = min(chunk.width, update.oldX + update.copyWidth - x)
                    x += chunk.width
                    when {
                        end <= start -> null
                        start == 0 && end == chunk.width -> chunk
                        else -> Bitmap.createBitmap(chunk.asAndroidBitmap(), start, 0, end - start, chunk.height).asImageBitmap()
                    }
                }
                return@withContext image(if (strip.x == 0) added + kept else kept + added)
            }
            // 表示中の画像から重なる部分だけを写す。元の画素配列を別に保持する必要はない。
            val out = IntArray(view.width * view.height)
            val end = update.oldX + update.copyWidth
            var nextX = 0
            previous.chunks.forEach { chunk ->
                val left = nextX
                nextX += chunk.width
                val start = max(left, update.oldX)
                val count = min(left + chunk.width, end) - start
                val offset = update.newY * view.width + update.newX + start - update.oldX
                if (count > 0) chunk.asAndroidBitmap().getPixels(out, offset, view.width,
                    start - left, update.oldY, count, update.copyHeight)
            }
            for (strip in update.strips) {
                val target = strip.view
                val (part, firstRow) = render(target, strip.x, strip.y)
                for (y in 0 until target.height) {
                    val src = (y + firstRow) * target.width
                    part.copyInto(out, (y + strip.y) * view.width + strip.x, src, src + target.width)
                }
            }
            image(toChunks(out, view))
        }
    }

    /** [view] の範囲の画像 [pixels] を、横に [CHUNK_WIDTH] 画素ずつに分ける。 */
    private fun toChunks(pixels: IntArray, view: PanoramaView, firstRow: Int = 0): List<ImageBitmap> = (0 until view.width step CHUNK_WIDTH).map { x ->
        Bitmap.createBitmap(pixels, firstRow * view.width + x, view.width, minOf(CHUNK_WIDTH, view.width - x), view.height, Bitmap.Config.ARGB_8888).also { it.prepareToDraw() }.asImageBitmap()
    }

    /** [view] の範囲の画像(0xAARRGGBB)を描く。[lines] を渡すと CPU で地形と稜線を分ける。[onProgress] には割合(0〜1)を渡す。 */
    private suspend fun draw(
        grid: PanoramaGrid,
        eyeM: Double,
        view: PanoramaView,
        cover: PanoramaCover?,
        texture: PanoramaTexture?,
        gpu: Boolean,
        prepare: Boolean = false,
        lines: PanoramaSequence.Lines? = null,
        lineOffset: Int = 0,
        onProgress: (Float) -> Unit = {},
    ): IntArray = coroutineScope {
        val width = view.width
        val pixels = IntArray(width * view.height)
        // 見通しのよい平野では遠くまでほぼ全ての区間が残る。360° 分の色と転送用配列を同時に持たない。
        if (prepare && width > 1200) {
            for (x in 0 until width step 1200) {
                ensureActive()
                val count = min(1200, width - x)
                val part = view.copy(leftDeg = view.leftDeg + x * view.degPerPx, spanDeg = count * view.degPerPx)
                val data = draw(grid, eyeM, part, cover, texture, gpu, prepare = true, lines = lines, lineOffset = x) {
                    onProgress((x + count * it) / width)
                }
                for (y in 0 until view.height) {
                    data.copyInto(pixels, y * width + x, y * count, (y + 1) * count)
                }
            }
            return@coroutineScope pixels
        }
        val started = SystemClock.elapsedRealtime()
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
        val frame = if (prepare) {
            val sequence = geometry?.takeIf { it.grid === grid && it.eyeM == eyeM && it.cover === cover && it.texture === texture }
                ?: PanoramaSequence.prepared(grid, eyeM, cover, texture).also {
                    geometry = it
                }
            val parts = (0 until workers).map { i ->
                async {
                    val from = width * i / workers
                    val until = width * (i + 1) / workers
                    if (panning) withContext(background) { sequence.colors(view, from, until) }
                    else sequence.colors(view, from, until)
                }
            }.awaitAll()
            sequence.combine(parts)
        } else null
        if (frame != null && lines != null) {
            // 線は表示時に端末の画素で描く。画像に焼き込むための GPU 転送は不要。
            (0 until workers).map { i ->
                async { lines.terrain(frame, pixels, width * i / workers, width * (i + 1) / workers, lineOffset) }
            }.awaitAll()
            onProgress(1f)
            return@coroutineScope pixels
        }
        val onGpu = if (gpu && !panning) {
            val cached = gpuInput
            val input = if (frame != null) {
                PanoramaGpuInput(view, texture?.ridgeShade ?: PanoramaPalette.VIEW.ridgeShade)
            } else if (cached != null && gpuGrid.get() === grid) {
                PanoramaGpuInput(cached, view)
            } else {
                PanoramaGpuInput(grid, eyeM, view, PanoramaPalette.VIEW, cover, texture)
            }
            val ridges = frame?.let { colors ->
                (0 until workers).map { i ->
                    async { colors.collectRidges(pixels, width * i / workers, width * (i + 1) / workers) }
                }.awaitAll()
            }
            val drawn = renderOnGpu(input, pixels, ridges)
            gpuGrid = java.lang.ref.WeakReference(if (frame == null) grid else null)
            gpuInput = if (drawn) input else null
            drawn
        } else false
        if (onGpu) {
            onProgress(1f)
        } else {
            // 山や空の割合で列ごとの負荷が違うので、描き終えた処理から次の範囲を引き取る。
            val next = AtomicInteger()
            val done = AtomicInteger()
            val batch = 96
            (0 until workers).map {
                async {
                    while (true) {
                        ensureActive()
                        val moving = panning
                        if (moving && it >= 2) break
                        val from = next.getAndAdd(batch)
                        if (from >= width) break
                        val until = minOf(width, from + batch)
                        fun renderColumns() = frame?.draw(pixels, from, until)
                            ?: TerrainPanorama.render(grid, eyeM, view, PanoramaPalette.VIEW, pixels, from, until, cover, texture)
                        if (moving) withContext(background) { renderColumns() } else renderColumns()
                        onProgress(done.addAndGet(until - from).toFloat() / width)
                    }
                }
            }.awaitAll()
        }
        Log.d(TAG, "眺望を${if (onGpu) "GPU" else "CPU"}で描きました: ${width}×${view.height} 画素、${SystemClock.elapsedRealtime() - started} ms")
        pixels
    }

    /** [input] の眺望を GPU で [pixels] に描く。GPU を使えない・描けなかったら false(CPU で描き直す)。 */
    private fun renderOnGpu(input: PanoramaGpuInput, pixels: IntArray, ridges: List<PanoramaSequence.Ridges>?): Boolean {
        val renderer = gpuRenderer ?: PanoramaGpuRenderer().also { gpuRenderer = it }
        return try {
            renderer.render(input, pixels, ridges)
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

    /** 1 段の森林と水域の濃さ。前の段から写せるときは、新しく入った点だけ読む。 */
    private fun readCover(
        lat: Double,
        ring: PanoramaRing,
        points: DoubleArray,
        shift: PanoramaRingShift?,
        from: RingSource?,
    ): Pair<ByteArray, ByteArray>? {
        val surface = surface ?: return null
        val source = surfaceSource ?: try {
            SurfaceTileSource(surface.file, surface.datasetId).also { surfaceSource = it }
        } catch (e: SQLiteException) {
            Log.w(TAG, "地表データを開けないので、眺望を標高だけで塗る\n${e.stackTraceToString()}")
            return null
        }
        // タイルが途中で読めなくても(壊れたファイルなど)、眺望は作れなくせず、標高だけで塗る。iOS と同じ。
        return try {
            val level = PanoramaCover.level(source.levels, ring, lat) ?: return null
            val read = { points: DoubleArray ->
                PanoramaCover.sample(points, level) { tile -> source.tile(tile, level, hillshade = false) }
            }
            val oldForest = from?.forest
            val oldWater = from?.water
            if (shift != null && oldForest != null && oldWater != null) {
                val forest = shift.bytes(oldForest)
                val water = shift.bytes(oldWater)
                val missing = shift.missing
                val sub = DoubleArray(missing.size * 2)
                for ((j, i) in missing.withIndex()) {
                    sub[j * 2] = points[i * 2]
                    sub[j * 2 + 1] = points[i * 2 + 1]
                }
                val (f, w) = read(sub)
                for ((j, i) in missing.withIndex()) {
                    forest[i] = f[j]
                    water[i] = w[j]
                }
                forest to water
            } else {
                read(points).also { (f, w) ->
                    // その場で計算した段なら、次に写すもととして覚える。
                    if (shift == null && from != null) {
                        from.forest = f
                        from.water = w
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表データのタイルを読めないので、眺望を標高だけで塗る\n${e.stackTraceToString()}")
            return null
        }
    }

    suspend fun close() = mutex.withLock {
        geometry = null
        background.close()
        lastPreview = null
        tiles.clear()
        ringSources.clear()
        source?.close()
        source = null
        surfaceSource?.close()
        surfaceSource = null
        gpuRenderer?.close()
        gpuRenderer = null
        gpuInput = null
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

/** 上下にも少し余分に描き、左右のドラッグで指がぶれても同じ行を使う。 */
internal fun detailForScreen(base: PanoramaView, screen: PanoramaScreen, height: Double, current: PanoramaView?): PanoramaView? {
    val view = PanoramaDetail.view(base, screen, height, current) ?: return null
    if (view == current) return current
    if (current != null && current.width == view.width && current.degPerPx == view.degPerPx &&
        current.topDeg >= view.topDeg && current.bottomDeg <= view.bottomDeg) {
        return view.copy(topDeg = current.topDeg, bottomDeg = current.bottomDeg)
    }
    // 画素数の上限で解像度や左右の余白が減るときは、元の範囲を優先する。
    val margin = min(96.0, height * 0.05)
    val padded = PanoramaDetail.view(base, screen.copy(horizonY = screen.horizonY + margin), height + 2 * margin, current)
    return if (padded != null && padded.width == view.width && padded.degPerPx == view.degPerPx) padded else view
}

/** 描画中は取り消さず、完了するたびに最新の範囲だけを読み直す。先読みは次の要求を優先して止める。 */
internal suspend fun renderDetailRequests(
    base: PanoramaView,
    requested: () -> PanoramaView?,
    current: () -> PanoramaDetailImage?,
    render: suspend (PanoramaView, PanoramaDetailImage?) -> PanoramaDetailImage?,
    show: (PanoramaDetailImage) -> Unit,
    prepare: suspend (PanoramaView) -> Unit = {},
) = coroutineScope {
    var prefetch: Job? = null
    snapshotFlow(requested).collect { view ->
        prefetch?.cancel()
        val previous = current()
        if (view == null || view == previous?.view) return@collect
        val built = render(view, previous) ?: return@collect
        ensureActive()
        show(built)
        if (requested() == view) {
            val targets = PanoramaDetail.prefetch(base, previous?.view, view)
            if (targets.isNotEmpty()) prefetch = launch {
                for (target in targets) prepare(target)
            }
        }
    }
}

/** 方位目盛りの下端から、方位と標高の札までの間([drawReadout] が空ける)。 */
internal val READOUT_GAP = 4.dp

/**
 * 眺望の画像を、方位 [readHeading] が画面の中央に来るように描き、見えている山に山名の札を付ける。
 * 画面の幅に入る方位の幅は [fovDeg]。縦は [verticalScale] 倍に強調し、地平線は稜線の目安が
 * 画面の中ほどに来る高さに置く。札は [PanoramaLabelTracker] で出し入れをなめらかにし、半分より濃く見えているものだけ
 * タップできる([onMountainTap])。札の外をタップすると [onBackgroundTap] を呼ぶ。
 * 足もとの地面は、画面下端の余白(ナビゲーションバーなど)の高さ [bottomBleed] だけ下まで描き足す。
 * 上部にはヘディングアップの方位盤と同じ方位目盛りと、方位と標高([altitudeM]。分からなければ出さない)の札を出す。
 * 目盛りの幅は [fovDeg] に合わせ、目盛りの方位と眺望の方位をそろえる。これらの置き方は [chrome] で決める(横画面プレビューでは目盛りを画面の中央に狭めて出す)。
 * 拡大中は、景色を [readTilt] が返す角度だけ上下にずらし([PanoramaAim.tiltDeg])、倍率 [zoom]([PanoramaFrame.zoom])に応じて画面の中央に近い山の名前を
 * 先に出す([PanoramaFocus])。
 * 拡大して 360° の画像が粗く見えるときは、見えている範囲を [renderDetail] で細かく描き直して重ねる(描けなければ null を返す)。
 * 空と山肌の色は時間帯の見た目 [tone] に合わせる。画像の空は透明なので後ろに空を描き、地面には色を重ねる(画像は作り直さない)。
 * [mountains] は今の視点から見た山の一覧で、画像を作った場所から見直して、地形に隠れていない山だけに札を付ける。
 */
@Composable
fun PanoramaScene(
    image: PanoramaImage?,
    tone: PanoramaTone,
    readHeading: () -> Double,
    fovDeg: Double,
    readTilt: () -> Double,
    zoom: Double,
    verticalScale: Double,
    altitudeM: Double?,
    mountains: List<NearbyMountain>,
    maxPeaks: Int,
    textScale: Float,
    onMountainTap: (Mountain) -> Unit,
    renderDetail: suspend (PanoramaImage, PanoramaView, PanoramaDetailImage?) -> PanoramaDetailImage?,
    prepareDetail: suspend (PanoramaImage, PanoramaView) -> Unit = { _, _ -> },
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
    // 方位が変わっても、細かく描く範囲が同じなら描画要求を出し直さない。
    val detailView = remember(image, readHeading, fovDeg, readTilt, verticalScale, chrome.skylineRatio, bleedPx) {
        derivedStateOf {
            image?.takeIf { !it.preview && canvasSize != IntSize.Zero }?.let {
                val screen = panoramaScreen(it, canvasSize.width.toDouble(), canvasSize.height.toDouble(),
                    readHeading(), fovDeg, readTilt(), verticalScale, chrome.skylineRatio)
                detailForScreen(it.view, screen, canvasSize.height + bleedPx.toDouble(), detail?.view)
            }
        }
    }
    val currentRenderDetail by rememberUpdatedState(renderDetail)
    val currentPrepare by rememberUpdatedState(prepareDetail)
    val requested by rememberUpdatedState(detailView)
    val enabled by remember(detailView) { derivedStateOf { detailView.value != null } }
    LaunchedEffect(image, enabled) {
        if (image == null || !enabled) {
            detail = null
        } else {
            renderDetailRequests(image.view, { requested.value }, { detail },
                { view, previous -> currentRenderDetail(image, view, previous) },
                { detail = it }, { target -> currentPrepare(image, target) })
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
    val terrainPaint = remember(tone) {
        Paint().apply {
            // 画像の端を半透明にすると、帯の境界に背景の空が透ける。
            isAntiAlias = false
            filterQuality = FilterQuality.Low
            if (tone.groundTintAlpha != 0.0) {
                colorFilter = ColorFilter.tint(rgb(tone.groundTint).copy(alpha = tone.groundTintAlpha.toFloat()), BlendMode.SrcAtop)
            }
        }
    }
    val tapeMeasurer = rememberTextMeasurer()
    val tapeStyles = remember(textScale) { DialTextStyles(textScale) }
    val tapeTexts = rememberDialTexts()
    Canvas(
        modifier.drawWithContent {
            clipPanorama(bottomBleed) {
                this@drawWithContent.drawContent()
            }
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
        val headingDeg = readHeading()
        val tiltDeg = readTilt()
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
        val ridgeWidth = PanoramaDetail.ridgeWidth(view, detailView.value, screen).toFloat()
        val scale = pxPerDeg * view.degPerPx
        // 上下移動だけで高さが 1 画素変わって線のキャッシュが無効にならないよう、高さを先に丸める。
        fun drawnHeight(v: PanoramaView) = ((v.topDeg - v.bottomDeg) * pxPerDeg * screen.verticalScale).roundToInt()
        val top = screen.y(view.topDeg).roundToInt()
        val bottom = top + drawnHeight(view)
        val fullWidth = 360 * pxPerDeg
        val drawChunks = {
            var chunkStart = 0
            for (chunk in image.chunks) {
                val left0 = screen.x(chunkStart * view.degPerPx)
                for (turn in -1..1) {
                    val left = left0 + turn * fullWidth
                    val right = left + chunk.width * scale
                    if (right < 0 || left > size.width) continue
                    val widthPx = (right - left).toFloat()
                    drawTerrainChunk(chunk, left.toFloat(), widthPx, top, bottom, terrainPaint)
                    // 画像の下より下は、いちばん下の行を引き伸ばして足元の地面にする(その上に一様な色を重ねて縦縞を消す)。
                    if (bottom < groundBottom) {
                        drawTerrainChunk(chunk, left.toFloat(), widthPx, bottom, groundBottom.roundToInt() + 1, terrainPaint, lastRow = true)
                    }
                }
                chunkStart += chunk.width
            }
            image.strokes?.let { strokes ->
                for (turn in -1..1) {
                    val left = screen.x(view.leftDeg) + turn * fullWidth
                    strokes.draw(drawContext.canvas.nativeCanvas, left.toFloat(), top.toFloat(), scale.toFloat(),
                        (bottom - top).toFloat() / view.height, size.width, ridgeWidth)
                }
            }
        }
        val detailArea = detail?.let { d ->
            val left = screen.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * pxPerDeg
            val t = screen.y(d.view.topDeg).roundToInt()
            Rect(left.toFloat(), t.toFloat(),
                (left + d.view.width * d.view.degPerPx * pxPerDeg).toFloat(), (t + drawnHeight(d.view)).toFloat())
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
            val b = t + drawnHeight(d.view)
            var x = 0
            for (chunk in d.chunks) {
                val l = (left + x * d.view.degPerPx * pxPerDeg).toFloat()
                x += chunk.width
                val r = (left + x * d.view.degPerPx * pxPerDeg).toFloat()
                if (r < 0 || l > size.width) continue
                drawTerrainChunk(chunk, l, r - l, t, b, terrainPaint)
            }
            clipRect(left.toFloat(), t.toFloat(), (left + d.view.spanDeg * pxPerDeg).toFloat(), b.toFloat()) {
                d.strokes?.draw(drawContext.canvas.nativeCanvas, left.toFloat(), t.toFloat(), (d.view.degPerPx * pxPerDeg).toFloat(),
                    (b - t).toFloat() / d.view.height, size.width, ridgeWidth)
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

/** 今の時(0〜23、端末の時計)。1 分ごとと、アプリに戻ったときに確かめ直す。 */
@Composable
internal fun rememberCurrentHour(): Int {
    var hour by remember { mutableIntStateOf(LocalTime.now().hour) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                hour = LocalTime.now().hour
                delay(60_000)
            }
        }
    }
    return hour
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
    var forest: ByteArray? = null
    var water: ByteArray? = null
}

/** 左右の端を個別に丸めると、移動中に画像が 1 画素ずつ伸び縮みする。小数のまま移動・拡縮する。 */
private fun DrawScope.drawTerrainChunk(
    chunk: ImageBitmap, left: Float, widthPx: Float, top: Int, bottom: Int, paint: Paint, lastRow: Boolean = false,
) {
    withTransform({
        translate(left, 0f)
        scale(widthPx / chunk.width, 1f, Offset.Zero)
    }) {
        val y = if (lastRow) chunk.height - 1 else 0
        drawContext.canvas.drawImageRect(chunk, IntOffset(0, y), IntSize(chunk.width, chunk.height - y),
            IntOffset(0, top), IntSize(chunk.width, bottom - top), paint)
    }
}
