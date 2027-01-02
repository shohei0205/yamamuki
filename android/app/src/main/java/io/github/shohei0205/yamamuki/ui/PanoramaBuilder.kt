// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.shohei0205.yamamuki.core.GpsAltitude
import io.github.shohei0205.yamamuki.core.PanoramaCover
import io.github.shohei0205.yamamuki.core.PanoramaDetail
import io.github.shohei0205.yamamuki.core.PanoramaFoot
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaPalette
import io.github.shohei0205.yamamuki.core.PanoramaPreviewKey
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaRingShift
import io.github.shohei0205.yamamuki.core.PanoramaSequence
import io.github.shohei0205.yamamuki.core.PanoramaTexture
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TerrainElevation
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.TerrainSurfaceCache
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/** 眺望の地面を塗り分けるのに使う地表データ(esa-worldcover)の SQLite と、その中のデータセットの ID。 */
data class PanoramaSurface(val file: File, val datasetId: String)

/**
 * 地形データ(gsi-terrain)の SQLite から、視点の眺望の画像を作る。SQLite は最初に作るときに開く。
 * 視点の周りの格子の標高を計算し([TerrainPanorama.ringPoints])、列ごとに見上げる角度をたどって描く。
 * どちらも重いので、画面を描くスレッドとは別のところで、行・列のまとまりごとに並行に計算する。
 * [surface] があれば、格子の点の森林と水域の濃さも読み([PanoramaCover])、地面を塗り分ける。
 */
class PanoramaBuilder(private val file: File, private val datasetId: String, private val surface: PanoramaSurface? = null) {
    // スクロール中は画面更新を優先し、地形は同じ解像度のまま低優先度で計算する。
    @Volatile var panning = false
    // 操作中の列計算と画面外の先読みを低い優先度で行う。
    private val background = Executors.newSingleThreadExecutor { task ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "PanoramaBackground")
    }.asCoroutineDispatcher()
    private val mutex = Mutex()
    private val tiles = PanoramaTileCache()
    private var source: TerrainTileSource? = null
    private var surfaceSource: SurfaceTileSource? = null
    private var geometry: PanoramaSequence? = null

    /**
     * 同じ地点では全段、近くで作り直すときには外側の粗い段だけ、前にその場で求めた標高と地表の濃さを使う
     * ([PanoramaRingShift])。写したものは入れない(写すたびにぼやけるため)。
     */
    private val ringSources = HashMap<PanoramaRing, RingSource>()
    private var initialTerrain: Triple<Double, Double, Double>? = null
    private var lastPreview: Pair<PanoramaPreviewKey, PanoramaImage>? = null
    private val _progress = MutableStateFlow<Float?>(null)

    /** 下書きの表示で 1 になり、本番を作り終えるか中止すると null に戻る。 */
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    /**
     * 緯度 [lat]・経度 [lon] の眺望を作る。目の高さは、地面の標高 [groundM](山頂から見るときはその標高)に人の背丈を足す。
     * [groundM] が null なら地形と GPS の標高から地面の高さを決める。地形データが無い・使えるレベルが無ければ null。
     * 本番の地形が全段そろったら下書きを作って
     * [onPreview] に渡し、そのあと本番の眺望を作って返す。
     * [distanceKm] km より遠くは描かない(短いほど早く作れる。[TerrainPanorama.rings])。
     * [map] があれば、本番の地面に地図を貼る。下書きは地図を待たずに地表データの色で描き、そのあいだに地図を取る。
     * 地図が取れなければ(圏外など)、本番も地表データの色で描く。
     */
    suspend fun build(
        lat: Double,
        lon: Double,
        groundM: Double?,
        gps: GpsAltitude?,
        distanceKm: Int = TerrainPanorama.DEFAULT_DISTANCE_KM,
        map: PanoramaMap? = null,
        previewHeading: Double = 0.0,
        onPreview: (PanoramaImage) -> Unit = {},
    ): PanoramaImage? = mutex.withLock {
        try {
            tiles.clear()
            _progress.value = 0f
            withContext(Dispatchers.Default) {
                val rings = TerrainPanorama.rings(distanceKm)
                val mapScope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
                try {
                    val mapLoaded = map?.start(mapScope, lat, lon, rings.last().halfKm)
                    val key = PanoramaPreviewKey(lat, lon, groundM, distanceKm, gps)
                    val cached = lastPreview?.takeIf { it.first == key && it.second.view.leftDeg == previewHeading }?.second
                    lastPreview = null
                    val draft = cached
                        ?: buildPreview(lat, lon, groundM, gps, distanceKm, rings, TerrainPanorama.previewView(previewHeading))
                        ?: return@withContext null
                    withContext(Dispatchers.Main) {
                        setProgress(1f)
                        onPreview(draft)
                    }
                    // 移動に合わせて補間した格子や、地表を読み込めなかった画像は次回作り直す。
                    if ((surface == null || draft.cover != null) &&
                        rings.all { ring -> ringSources[ring]?.let { it.lat == lat && it.lon == lon } == true }) {
                        lastPreview = key to draft
                    }
                    ensureActive()
                    renderFull(draft, mapLoaded?.invoke())
                } finally {
                    // 途中でやめたときと、地形データが無くて作れなかったときは、地図を取るのもやめる。
                    mapScope.cancel()
                }
            }
        } finally {
            _progress.value = null
        }
    }

    /** 全段の標高と地表を用意してから、最初の画像を描く。 */
    private suspend fun buildPreview(
        lat: Double,
        lon: Double,
        groundM: Double?,
        gps: GpsAltitude?,
        distanceKm: Int,
        rings: List<PanoramaRing>,
        base: PanoramaView,
    ): PanoramaImage? = coroutineScope {
        val meshes = TerrainSurfaceCache()
        val source = source ?: TerrainTileSource(file, datasetId).also { source = it }
        val levels = rings.map { TerrainPanorama.ringLevel(source.levels, it, lat) ?: return@coroutineScope null }
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
        // 進み具合は、格子の行に 8 割を割り当て、残りを下書きの描画と表示に使う。
        val totalRows = rings.sumOf { it.samples }
        val doneRows = AtomicInteger()
        // 段ができたら、次の段の標高と並行して地表を読む。地表の読み込み同士は直列にする。
        val covers = mutableListOf<Deferred<PanoramaCover.Samples?>>()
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
            val n = ring.samples
            val points = DoubleArray(n * n * 2)
            val out = FloatArray(n * n)
            // 最初は離れた行を担当し、同じタイルの準備を待つ時間を減らす。以降は空いた処理に配る。
            val nextBlock = AtomicInteger()
            val blockRows = 16
            val blocks = (n + blockRows - 1) / blockRows
            val perWorker = (blocks + workers - 1) / workers
            (0 until workers).map {
                async(dispatcher) {
                    val elevation = TerrainElevation(source.store, levels[k], shared = meshes)
                    while (true) {
                        ensureActive()
                        val index = nextBlock.getAndIncrement()
                        if (index >= perWorker * workers) break
                        val first = (index % workers * perWorker + index / workers) * blockRows
                        if (first >= n) continue
                        val end = minOf(n, first + blockRows)
                        TerrainPanorama.ringPoints(lat, lon, ring, points, first, end)
                        for (b in first until end) {
                            ensureActive()
                            for (a in 0 until n) {
                                val i = b * n + a
                                out[i] = elevation.elevationM(points[i * 2], points[i * 2 + 1])?.toFloat() ?: Float.NaN
                            }
                            setProgress(0.8f * doneRows.incrementAndGet() / totalRows)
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
        val pending = rings.mapIndexed { k, ring ->
            if (exact[k] == null && shifts[k] == null) async { sample(k, ring) } else null
        }
        // 結果は内側から順に受け取り、地表の読み込みとキャッシュの更新は従来の順を保つ。
        val heights = rings.mapIndexed { k, ring ->
            val n = ring.samples
            val cached = exact[k]
            if (cached != null) {
                ensureActive()
                val cachedCover = cached.cover
                if (cachedCover != null) {
                    val previous = covers.lastOrNull()
                    covers += async { if (previous != null && previous.await() == null) null else cachedCover }
                } else if (surface != null) {
                    startCover(ring, TerrainPanorama.ringPoints(lat, lon, ring), null)
                }
                setProgress(0.8f * doneRows.addAndGet(n) / totalRows)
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
                setProgress(0.8f * doneRows.addAndGet(n) / totalRows)
                startCover(ring, points, shift)
                return@mapIndexed out
            }
            val (points, out) = checkNotNull(pending[k]).await()
            ringSources[ring] = RingSource(lat, lon, out)
            startCover(ring, points, null)
            out
        }
        val measured = PanoramaGrid(rings, heights, limitKm = distanceKm.toDouble())
        // 眺望の届く範囲に地形データが無ければ(遠い沖、海外など)、作れなかったことにする。
        if (!TerrainPanorama.hasTerrain(measured)) return@coroutineScope null
        ensureActive()
        // 同じ地点では、地形の解像度が変わっても最初の視点を保つ。
        val terrainM = initialTerrain?.takeIf { it.first == lat && it.second == lon }?.third
            ?: measured.heightAt(0.0, 0.0).also { initialTerrain = Triple(lat, lon, it) }
        val eyeM = TerrainPanorama.eyeAltitude(groundM, TerrainPanorama.observerGroundM(terrainM, gps))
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
        val cover = if (samples.size == rings.size) PanoramaCover(
            rings, samples.map { it.forest }, samples.map { it.water }, samples.map { it.gaps },
        ) else null
        ensureActive()
        // 正面は 0.08° ごとに計算し、背面に近づくほど列を減らす。
        val narrow = view.copy(compactDraft = true)
        val data = drawPreview(grid, eyeM, narrow, cover) { setProgress(TerrainPanorama.previewDrawProgress(it)) }
        val src = Bitmap.createBitmap(data, narrow.width, view.height, Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        // 描画時と同じ方位で 10 列ずつ広げ、等間隔の全周画像に戻す。
        val steps = narrow.width / 10
        val vertices = FloatArray(4 * (steps + 1))
        for (i in 0..steps) {
            val x = (narrow.columnAngle(i * 10.0) / view.degPerPx).toFloat()
            val j = (steps + 1 + i) * 2
            vertices[i * 2] = x
            vertices[j] = x
            vertices[j + 1] = view.height.toFloat()
        }
        val bottom = IntArray(view.width)
        val chunks = (0 until view.width step CHUNK_WIDTH).map { x ->
            val dst = Bitmap.createBitmap(minOf(CHUNK_WIDTH, view.width - x), view.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(dst)
            canvas.translate(-x.toFloat(), 0f)
            canvas.drawBitmapMesh(src, steps, 1, vertices, 0, null, 0, paint)
            dst.getPixels(bottom, x, view.width, 0, view.height - 1, dst.width, 1)
            dst.prepareToDraw()
            dst.asImageBitmap()
        }
        val row = view.copy(topDeg = view.bottomDeg + view.degPerPx)
        PanoramaImage(chunks, view, grid, eyeM, lat, lon, TerrainPanorama.skylineDeg(skyline),
            skyline.maxOrNull() ?: Double.NaN, TerrainPanorama.footColor(bottom, row), cover, null, true)
    }

    /** 下書きと同じ地形と視点を使い、地図と画像の細かさだけを切り替える。 */
    internal suspend fun renderFull(draft: PanoramaImage, loadedMap: PanoramaMap.Loaded?): PanoramaImage {
        val view = TerrainPanorama.fullView(draft.view)
        val texture = loadedMap?.texture
        val lines = PanoramaSequence.Lines(view.width, view.height)
        val pixels = drawTerrain(draft.grid, draft.eyeM, view, draft.cover, texture, lines = lines)
        if (texture != null) TerrainPanorama.fadeFoot(pixels, view)
        val chunks = coroutineScope {
            (0 until view.width step CHUNK_WIDTH).map { x ->
                async { toChunk(pixels, view, 0, x) }
            }.awaitAll()
        }
        return PanoramaImage(chunks, view, draft.grid, draft.eyeM, draft.latitude, draft.longitude,
            draft.skylineDeg, draft.highestDeg, TerrainPanorama.footColor(pixels, view), draft.cover, texture,
            mapOnly = loadedMap?.complete == true, map = loadedMap?.surface, strokes = PanoramaStrokes(lines, texture))
    }

    /** 先読み中は描画用のロックを離す。次の操作が来たら小さな列のまとまりごとに中断する。 */
    internal suspend fun prefetch(panorama: PanoramaImage, target: PanoramaView): Boolean {
        fun needed() = tiles.needs(panorama, target)
        val sequence = mutex.withLock {
            if (!needed()) return false
            matchingSequence(panorama.grid, panorama.eyeM, panorama.cover, panorama.texture) ?: return false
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
            tiles.save(target, pixels, first, lines)
            true
        }
    }

    /**
     * 眺望 [panorama] のうち [view] の範囲だけを、眺望を作ったときの格子から細かく描き直す([PanoramaDetail])。
     */
    suspend fun renderDetail(
        panorama: PanoramaImage, view: PanoramaView, previous: PanoramaDetailImage?,
    ): PanoramaDetailImage = mutex.withLock {
        withContext(Dispatchers.Default) {
            tiles.select(panorama)
            val update = previous?.let { PanoramaDetail.update(it.view, view) }
            val lines = PanoramaSequence.Lines(view.width, view.height)
            if (update != null) previous.strokes?.let {
                lines.copy(it.lines, update.oldX, update.oldY, update.newX, update.newY, update.copyWidth, update.copyHeight)
            }
            fun image(chunks: List<PanoramaChunk>) = PanoramaDetailImage(chunks, view, PanoramaStrokes(lines, panorama.texture))
            suspend fun render(target: PanoramaView, dx: Int = 0, dy: Int = 0): Pair<IntArray, Int> {
                tiles.read(target, lines, dx, dy)?.let { return it }
                val (area, firstRow) = PanoramaDetail.padded(target, panorama.view)
                val added = PanoramaSequence.Lines(area.width, area.height)
                val part = drawTerrain(panorama.grid, panorama.eyeM, area, panorama.cover, panorama.texture, lines = added)
                lines.copy(added, 0, firstRow, dx, dy, target.width, target.height)
                if (panorama.texture != null) TerrainPanorama.fadeFoot(part, area, panorama.view, panorama.footColor)
                ensureActive()
                tiles.save(target, part, firstRow, added)
                return part to firstRow
            }
            if (update == null) {
                val (part, firstRow) = render(view)
                return@withContext image(toChunks(part, view, firstRow).map { PanoramaChunk(it) })
            }

            // 左右移動なら、残る画像は CPU に読み戻さずそのまま画面で使う。
            // 細い帯が増えすぎたときは通常のコピーでまとめ直す。
            if (update.copyHeight == view.height && previous.view.height == view.height &&
                update.strips.size == 1 && previous.chunks.size < 16) {
                val strip = update.strips.single()
                val (part, firstRow) = render(strip.view, strip.x, strip.y)
                val added = toChunks(part, strip.view, firstRow).map { PanoramaChunk(it) }
                var x = 0
                val kept = previous.chunks.mapNotNull { chunk ->
                    val start = max(0, update.oldX - x)
                    val end = min(chunk.width, update.oldX + update.copyWidth - x)
                    x += chunk.width
                    if (end <= start) null else chunk.slice(start, end)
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
                if (count > 0) chunk.bitmap.asAndroidBitmap().getPixels(out, offset, view.width,
                    chunk.left + start - left, update.oldY, count, update.copyHeight)
            }
            for (strip in update.strips) {
                val target = strip.view
                val (part, firstRow) = render(target, strip.x, strip.y)
                for (y in 0 until target.height) {
                    val src = (y + firstRow) * target.width
                    part.copyInto(out, (y + strip.y) * view.width + strip.x, src, src + target.width)
                }
            }
            image(toChunks(out, view).map { PanoramaChunk(it) })
        }
    }

    /** [view] の範囲の画像 [pixels] を、横に [CHUNK_WIDTH] 画素ずつに分ける。 */
    private fun toChunks(pixels: IntArray, view: PanoramaView, firstRow: Int = 0): List<ImageBitmap> = (0 until view.width step CHUNK_WIDTH).map { x ->
        toChunk(pixels, view, firstRow, x)
    }

    private fun toChunk(pixels: IntArray, view: PanoramaView, firstRow: Int, x: Int): ImageBitmap =
        Bitmap.createBitmap(pixels, firstRow * view.width + x, view.width, minOf(CHUNK_WIDTH, view.width - x), view.height, Bitmap.Config.ARGB_8888).also { it.prepareToDraw() }.asImageBitmap()

    /** 下書きは列ごとに地形を直接たどり、描き終えた列数を進捗に反映する。 */
    private suspend fun drawPreview(
        grid: PanoramaGrid, eyeM: Double, view: PanoramaView, cover: PanoramaCover?, onProgress: (Float) -> Unit,
    ): IntArray = coroutineScope {
        val width = view.width
        val pixels = IntArray(width * view.height)
        val started = SystemClock.elapsedRealtime()
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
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
                    fun renderColumns() =
                        TerrainPanorama.render(grid, eyeM, view, PanoramaPalette.VIEW, pixels, from, until, cover, null)
                    if (moving) withContext(background) { renderColumns() } else renderColumns()
                    onProgress(done.addAndGet(until - from).toFloat() / width)
                }
            }
        }.awaitAll()
        Log.d(TAG, "下書きを描きました: ${width}×${view.height} 画素、${SystemClock.elapsedRealtime() - started} ms")
        pixels
    }

    private fun matchingSequence(grid: PanoramaGrid, eyeM: Double, cover: PanoramaCover?, texture: PanoramaTexture?) =
        geometry?.takeIf { it.grid === grid && it.eyeM == eyeM && it.cover === cover && it.texture === texture }

    /** 本番と拡大画像は同じ描画データを使い、地形と稜線を分けて描く。 */
    private suspend fun drawTerrain(
        grid: PanoramaGrid, eyeM: Double, view: PanoramaView, cover: PanoramaCover?, texture: PanoramaTexture?,
        lines: PanoramaSequence.Lines,
    ): IntArray {
        val sequence = matchingSequence(grid, eyeM, cover, texture)
            ?: PanoramaSequence.prepared(grid, eyeM, cover, texture).also { geometry = it }
        val width = view.width
        val pixels = IntArray(width * view.height)
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_PANORAMA_WORKERS)
        // 各担当が色を求めた列をそのまま書き込む。別の方位の計算が終わるのを待つ必要はない。
        val batch = if (width >= 480) 48 else (width + workers - 1) / workers
        val next = AtomicInteger()
        coroutineScope {
            (0 until min(workers, (width + batch - 1) / batch)).map {
                async {
                    while (true) {
                        ensureActive()
                        val from = next.getAndAdd(batch)
                        if (from >= width) break
                        val until = min(width, from + batch)
                        val colors = if (panning) withContext(background) { sequence.colors(view, from, until) }
                        else sequence.colors(view, from, until)
                        lines.terrain(colors, pixels, 0, until - from, offset = from, firstX = from)
                    }
                }
            }.awaitAll()
        }
        return pixels
    }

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
    ): PanoramaCover.Samples? {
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
                PanoramaCover.sample(points, level, source.levels) { tile, zoom -> source.tile(tile, zoom, hillshade = false) }
            }
            val old = from?.cover
            if (shift != null && old != null) {
                val forest = shift.bytes(old.forest)
                val water = shift.bytes(old.water)
                val gaps = shift.bytes(old.gaps)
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
                read(points).also { sampled ->
                    // その場で計算した段なら、次に写すもととして覚える。
                    if (shift == null && from != null) {
                        from.cover = sampled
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
    }

    companion object {
        private const val TAG = "PanoramaBuilder"

        /** 眺望の画像を分ける幅(画素)。古い端末でも 1 枚の画像として描ける大きさにする。 */
        const val CHUNK_WIDTH = 1024
    }
}

/** 眺望の格子の標高を並行に計算する数の上限。 */
private const val MAX_PANORAMA_WORKERS = 4

/** 眺望の格子の段を、その場で計算したときの視点と標高、地表の濃さ(読んでいれば)。[PanoramaBuilder] が近くで作り直すときに写すもと。 */
private class RingSource(val lat: Double, val lon: Double, val heights: FloatArray) {
    var cover: PanoramaCover.Samples? = null
}
