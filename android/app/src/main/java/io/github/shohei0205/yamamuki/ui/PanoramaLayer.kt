// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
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
import io.github.shohei0205.yamamuki.core.PanoramaDetail
import io.github.shohei0205.yamamuki.core.PanoramaFocus
import io.github.shohei0205.yamamuki.core.PanoramaLabelTracker
import io.github.shohei0205.yamamuki.core.PanoramaLabels
import io.github.shohei0205.yamamuki.core.PanoramaPeak
import io.github.shohei0205.yamamuki.core.PanoramaPerspective
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaStars
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.TimeOfDay
import io.github.shohei0205.yamamuki.core.displayTags
import io.github.shohei0205.yamamuki.core.seenFrom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
    useGpu: Boolean = true,
    perspective: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // 歩いて距離が変わるたびに見え方を計算し直さないよう、山そのものの一覧が変わったときだけ計算する。
    val peaks = remember(mountains) { mountains.map { it.mountain } }
    // 同じ格子を使う下書きと本番では、山の見通し判定をやり直さない。
    val grid = image?.grid
    var visible by remember(grid) { mutableStateOf<List<PanoramaPeak>>(emptyList()) }
    LaunchedEffect(grid, peaks) {
        val img = image ?: return@LaunchedEffect
        val heading = readHeading()
        val first = visible.isEmpty()
        visible = withContext(Dispatchers.Default) {
            val reach = img.grid.viewKm
            val front = ArrayList<NearbyMountain>()
            val rest = ArrayList<NearbyMountain>()
            for (peak in peaks) {
                ensureActive()
                val seen = peak.seenFrom(img.latitude, img.longitude)
                if (seen.distanceKm > reach) continue
                // 横画面の最大視野 120° に左右 10° ずつ余裕を持たせる。
                if (!first || abs(Heading.delta(heading, seen.bearingDeg)) <= 70.0) front.add(seen) else rest.add(seen)
            }
            fun checkPeaks(list: List<NearbyMountain>) =
                TerrainPanorama.visiblePeaks(img.grid, img.eyeM, list, img.view) { !isActive }
            val shown = checkPeaks(front)
            if (rest.isEmpty()) return@withContext shown
            withContext(Dispatchers.Main) { visible = shown }
            val others = checkPeaks(rest)
            (shown + others).sortedByDescending { it.priority }
        }
    }
    // 拡大しているときに重ねる、細かく描き直した画像。
    var detail by remember(image) { mutableStateOf<PanoramaDetailImage?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val bleedPx = with(LocalDensity.current) { bottomBleed.toPx() }
    // 方位が変わっても、細かく描く範囲が同じなら描画要求を出し直さない。
    val detailView = remember(image, readHeading, fovDeg, readTilt, verticalScale, chrome.skylineRatio, bleedPx, perspective) {
        derivedStateOf {
            image?.takeIf { !it.preview && canvasSize != IntSize.Zero }?.let {
                val screen = panoramaScreen(it, canvasSize.width.toDouble(), canvasSize.height.toDouble(),
                    readHeading(), fovDeg, readTilt(), verticalScale, chrome.skylineRatio)
                val camera = PanoramaPerspective(screen, canvasSize.height + bleedPx.toDouble(), perspective)
                detailForScreen(it.view, camera.source, camera.sourceHeight, detail?.view)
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
    val placedLabels = remember(grid) { ArrayList<Pair<Rect, Mountain>>() }
    val tracker = remember(grid) { PanoramaLabelTracker(showFirstImmediately = true) }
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
    val shader = perspective && useGpu && android.os.Build.VERSION.SDK_INT >= 33
    val projection = remember(shader) { PerspectiveLayer(shader) }
    var glFailed by remember(useGpu) { mutableStateOf(false) }
    val context = LocalContext.current
    val gl = if (perspective && useGpu && !shader && !glFailed && image != null && LocalView.current.isHardwareAccelerated) {
        remember(context) { PanoramaGlView(context) { glFailed = true } }
    } else null
    val sprites = if (gl != null) remember(layouts, tone.dark, density) { PanoramaSprites() } else null
    val tapeMeasurer = rememberTextMeasurer()
    val tapeStyles = remember(textScale) { DialTextStyles(textScale) }
    val tapeTexts = rememberDialTexts()
    Box(modifier.drawWithContent {
        clipPanorama(bottomBleed) { this@drawWithContent.drawContent() }
    }) {
        if (gl != null) {
            Canvas(Modifier.matchParentSize()) {
                val screen = panoramaScreen(image, size.width.toDouble(), size.height.toDouble(),
                    readHeading(), fovDeg, readTilt(), verticalScale, chrome.skylineRatio)
                val height = size.height + bottomBleed.toPx()
                drawSky(screen, PanoramaPerspective(screen, height.toDouble(), perspective), tone, height)
            }
            // 画面下端の余白にも地形を描く。山名や操作の基準は余白を含めない高さのままにする。
            AndroidView(factory = { gl }, modifier = Modifier.matchParentSize().layout { measurable, constraints ->
                val h = constraints.maxHeight + bottomBleed.roundToPx()
                val view = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                layout(constraints.maxWidth, constraints.maxHeight) { view.place(0, 0) }
            })
        }
        Canvas(
            Modifier.matchParentSize().onSizeChanged { canvasSize = it }.pointerInput(grid) {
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
            val camera = PanoramaPerspective(screen, groundBottom.toDouble(), perspective)
            if (gl == null) drawSky(screen, camera, tone, groundBottom)
            if (image == null) {
                synchronized(placedLabels) { placedLabels.clear() }
                labelsAnimating = false
                if (chrome.skyBand) drawSkyBand(screen, tone)
                drawHeadingTape(chrome, headingDeg, altitudeM, screen.fovDeg, tapeMeasurer, tapeStyles, tapeTexts, tone.dark, perspective)
                return@Canvas
            }
            val ridgeWidth = PanoramaDetail.ridgeWidth(view, detailView.value, camera.source).toFloat()
            val currentDetail = detail
            if (gl == null) projection.draw(this, camera, groundBottom) { source ->
                val groundBottom = if (perspective) size.height else size.height + bottomBleed.toPx()
                val scale = pxPerDeg * view.degPerPx
                // 上下移動だけで高さが 1 画素変わって線のキャッシュが無効にならないよう、高さを先に丸める。
                fun drawnHeight(v: PanoramaView) = ((v.topDeg - v.bottomDeg) * pxPerDeg * source.verticalScale).roundToInt()
                val top = source.y(view.topDeg).roundToInt()
                val bottom = top + drawnHeight(view)
                val fullWidth = 360 * pxPerDeg
                val drawChunks: () -> Unit = {
                    var chunkStart = 0
                    for (chunk in image.chunks) {
                        val left0 = source.x(view.leftDeg + chunkStart * view.degPerPx)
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
                            val left = source.x(view.leftDeg) + turn * fullWidth
                            strokes.draw(drawContext.canvas.nativeCanvas, left.toFloat(), top.toFloat(), scale.toFloat(),
                                (bottom - top).toFloat() / view.height, size.width, ridgeWidth)
                        }
                    }
                }
                val detailArea = currentDetail?.let { d ->
                    val left = source.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * pxPerDeg
                    val t = source.y(d.view.topDeg).roundToInt()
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
                currentDetail?.let { d ->
                    val left = source.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * pxPerDeg
                    val t = source.y(d.view.topDeg).roundToInt()
                    val b = t + drawnHeight(d.view)
                    var x = 0
                    for (chunk in d.chunks) {
                        val l = (left + x * d.view.degPerPx * pxPerDeg).toFloat()
                        x += chunk.width
                        val r = (left + x * d.view.degPerPx * pxPerDeg).toFloat()
                        if (r < 0 || l > size.width) continue
                        drawTerrainChunk(chunk.bitmap, l, r - l, t, b, terrainPaint, srcX = chunk.left, srcWidth = chunk.width)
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
            }

            // 山名の札。画面に入る山だけを、出す順に測って並べる。
            // 画面の端から出た札が消えきるまでは、少し外の山も渡す。
            val half = screen.fovDeg / 2 + max(5.0, LABEL_OUTSIDE.toPx() / pxPerDeg)
            val near = visible.filter { abs(Heading.delta(headingDeg, it.peak.bearingDeg)) < minOf(half, 89.0) }
            // 拡大中は、画面の中央に近い山ほど先にする。
            val shown = PanoramaFocus.order(near.map { p ->
                PanoramaFocus.Peak(
                    p.priority,
                    hypot(camera.x(Heading.delta(headingDeg, p.peak.bearingDeg)) - size.width / 2, camera.y(Heading.delta(headingDeg, p.peak.bearingDeg), p.angleDeg) - size.height / 2) / (size.width / 2),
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
                    x = camera.x(Heading.delta(headingDeg, p.peak.bearingDeg)),
                    bottom = camera.y(Heading.delta(headingDeg, p.peak.bearingDeg), p.angleDeg) - leader,
                    width = text.size.width + padX * 2.0 + if (p.peak.mountain.displayTags.isEmpty()) 0f else tagMarkSpace(text),
                    height = max(text.size.height, rowHeight) + padY * 2.0,
                    peakY = camera.y(Heading.delta(headingDeg, p.peak.bearingDeg), p.angleDeg),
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
            val labelLine = if (tone.dark) PanoramaLabelLineDark else PanoramaLabelLine
            val pointers = ArrayList<GlSprite>()
            val labels = ArrayList<GlSprite>()
            val drawPointers: DrawScope.() -> Unit = {
                placed.forEachIndexed { i, p ->
                    // 大きく拡大していて札が山頂のすぐ下にあるときは、線も山頂の点も描かない。
                    if (!p.pointer) return@forEachIndexed
                    val c = candidates[p.index]
                    val peak = Offset(c.x.toFloat(), c.peakY.toFloat())
                    // 線は札の近い方の端まで引く(札が山頂より下にあるときは下へ)。
                    val end = peak.y.coerceIn(boxes[i].top, boxes[i].bottom)
                    val alpha = p.alpha.toFloat()
                    if (sprites == null) {
                        drawLine(labelLine, peak, Offset(peak.x, end), strokeWidth = 1.dp.toPx(), alpha = alpha)
                        drawCircle(labelLine, radius = 2.5.dp.toPx(), center = peak, alpha = alpha)
                    } else {
                        val width = 1.dp.toPx()
                        val radius = 2.5.dp.toPx()
                        val line = sprites.bitmap(this, "line", Size(width + 2, 1f)) {
                            drawRect(labelLine, Offset((size.width - width) / 2, 0f), Size(width, 1f))
                        }
                        val dot = sprites.bitmap(this, "dot", Size(radius * 2 + 2, radius * 2 + 2)) {
                            drawCircle(labelLine, radius)
                        }
                        pointers += GlSprite(line, Rect(peak.x - line.width / 2f, minOf(end, peak.y),
                            peak.x + line.width / 2f, maxOf(end, peak.y)), alpha)
                        pointers += GlSprite(dot, Rect(peak, dot.width / 2f), alpha)
                    }
                }
            }
            if (sprites == null) {
                val boxArea = Path().apply { boxes.forEach { addRoundRect(RoundRect(it, corner)) } }
                clipPath(boxArea, ClipOp.Difference, drawPointers)
            } else drawPointers()
            placed.forEachIndexed { i, p ->
                val text = texts[p.index]
                val box = boxes[i]
                val mountain = shown[p.index].peak.mountain
                val tagged = mountain.displayTags.isNotEmpty()
                if (sprites == null) {
                    drawLabel(text, tagged, box, p.alpha.toFloat(), tone.dark)
                } else {
                    val bitmap = sprites.bitmap(this, "name:${mountain.id}", box.size) {
                        drawLabel(text, tagged, Rect(Offset.Zero, box.size), 1f, tone.dark)
                    }
                    // 文字は画素の境界に合わせ、スクロール中も縁取りの濃さを一定にする。
                    val origin = Offset(box.left.roundToInt().toFloat(), box.top.roundToInt().toFloat())
                    labels += GlSprite(bitmap, Rect(origin, Size(bitmap.width.toFloat(), bitmap.height.toFloat())), p.alpha.toFloat())
                }
                // 消えかけの札はタップを受けない。
                if (p.tappable) hits += box to shown[p.index].peak.mountain
            }
            gl?.submit(GlFrame(image, currentDetail, screen, groundBottom.roundToInt(), tone, ridgeWidth,
                FOOT_FADE.toPx(), pointers, labels))
            synchronized(placedLabels) {
                placedLabels.clear()
                placedLabels.addAll(hits)
            }
            if (chrome.skyBand) drawSkyBand(screen, tone)
            drawHeadingTape(chrome, headingDeg, altitudeM, screen.fovDeg, tapeMeasurer, tapeStyles, tapeTexts, tone.dark, perspective)
        }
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
private fun DrawScope.drawSky(screen: PanoramaScreen, camera: PanoramaPerspective, tone: PanoramaTone, height: Float) {
    val (lowDeg, _) = tone.skyStops.first()
    val (highDeg, _) = tone.skyStops.last()
    val stops = tone.skyStops.reversed().map { (deg, color) -> ((highDeg - deg) / (highDeg - lowDeg)).toFloat() to rgb(color) }
    drawRect(
        Brush.verticalGradient(*stops.toTypedArray(), startY = screen.y(highDeg).toFloat(), endY = screen.y(lowDeg).toFloat()),
        size = Size(size.width, height),
    )
    if (!tone.dark) return
    for (star in PanoramaStars.ALL) {
        val delta = Heading.delta(screen.headingDeg, star.bearingDeg)
        if (abs(delta) > screen.fovDeg / 2) continue
        val y = camera.y(delta, star.elevationDeg).toFloat()
        if (y < 0 || y > height) continue
        val x = camera.x(delta).toFloat()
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
    perspective: Boolean,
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
        val span = if (perspective) {
            Math.toDegrees(kotlin.math.atan(kotlin.math.tan(Math.toRadians(spanDeg / 2)) * chrome.tapeShare)) * 2
        } else spanDeg * chrome.tapeShare
        drawTape(headingDeg, tapeHeight, textMeasurer, span, dark, perspective)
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

/** 札を初めて表示するときだけ文字を画像にし、移動中は同じテクスチャを使う。 */
private class PanoramaSprites {
    private val cache = android.util.LruCache<String, android.graphics.Bitmap>(192)
    private val scope = CanvasDrawScope()

    fun bitmap(source: DrawScope, key: String, size: Size, draw: DrawScope.() -> Unit): android.graphics.Bitmap {
        cache.get(key)?.let { return it }
        val w = kotlin.math.ceil(size.width).toInt()
        val h = kotlin.math.ceil(size.height).toInt()
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = androidx.compose.ui.graphics.Canvas(android.graphics.Canvas(bitmap))
        scope.draw(source, source.layoutDirection, canvas, Size(w.toFloat(), h.toFloat()), draw)
        cache.put(key, bitmap)
        return bitmap
    }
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

/** 左右の端を個別に丸めると、移動中に画像が 1 画素ずつ伸び縮みする。小数のまま移動・拡縮する。 */
private fun DrawScope.drawTerrainChunk(
    chunk: ImageBitmap, left: Float, widthPx: Float, top: Int, bottom: Int, paint: Paint,
    lastRow: Boolean = false, srcX: Int = 0, srcWidth: Int = chunk.width,
) {
    withTransform({
        translate(left, 0f)
        scale(widthPx / srcWidth, 1f, Offset.Zero)
    }) {
        val y = if (lastRow) chunk.height - 1 else 0
        drawContext.canvas.drawImageRect(chunk, IntOffset(srcX, y), IntSize(srcWidth, chunk.height - y),
            IntOffset(0, top), IntSize(srcWidth, bottom - top), paint)
    }
}
