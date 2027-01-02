// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box as DialBox
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import io.github.shohei0205.yamamuki.core.SurfaceTile
import io.github.shohei0205.yamamuki.core.SurfacePalette
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import io.github.shohei0205.yamamuki.core.GeoMath
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.shohei0205.yamamuki.core.Box
import io.github.shohei0205.yamamuki.core.DialGeometry
import io.github.shohei0205.yamamuki.core.ElevationClass
import io.github.shohei0205.yamamuki.core.Heading
import io.github.shohei0205.yamamuki.core.HeaderScenery
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.NearbyMountain
import io.github.shohei0205.yamamuki.core.PlanOffset
import io.github.shohei0205.yamamuki.core.RingLabelGeometry
import io.github.shohei0205.yamamuki.core.PanGeometry
import io.github.shohei0205.yamamuki.core.PanoramaAim
import io.github.shohei0205.yamamuki.core.PanoramaCover
import io.github.shohei0205.yamamuki.core.MapCenter
import io.github.shohei0205.yamamuki.core.PeakGroup
import io.github.shohei0205.yamamuki.core.PeakIconSpacing
import io.github.shohei0205.yamamuki.core.PeakLayout
import io.github.shohei0205.yamamuki.core.PeakPan
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.settings.GridStyle
import io.github.shohei0205.yamamuki.settings.ObserverStyle
import io.github.shohei0205.yamamuki.core.displayScore
import io.github.shohei0205.yamamuki.core.elevationClass
import io.github.shohei0205.yamamuki.core.tagCount
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 方位盤の地面のクリーム色。 */
val DialGround = Color(0xFF000000.toInt() or PanoramaCover.DIAL_GROUND_RGB)

/** 距離の円の間の帯。現在地に近い帯から順に塗り、ここにない遠くの帯は地面の色のままにする。 */
private val GroundBands = listOf(Color(0xFFFFE7B0), Color(0xFFFFEDC2), Color(0xFFFFF1CF))
private val RingLine = Color(0xFFE8C98F)
private val RingTick = Color(0xFFC49A55)
private val BearingLine = Color(0xFFB88E4E)
private val HeadingLine = Color(0xFF3A7BD5)
private val NorthRed = Color(0xFFED1C24)
private val BinocularBody = Color(0xFF333333)
private val BinocularHinge = Color(0xFF777777)
private val LensBlue = Color(0xFF5B8DB8)
private val SummitRock = Color(0xFF5D6D7E)
private val FlagPole = Color(0xFF333333)
private val FanShade = Color(0xFFB08D57)
internal val FanEdge = Color(0xFFF2A65A)
private val ShadowColor = Color.Black.copy(alpha = 0.2f)
/** 現在地をポイントで描くときの点の色。アプリアイコンの現在地の点と同じ。 */
private val ObserverDot = Color(0xFF2E3A40)
internal val TapeInk = Color(0xFF2E3A40)
internal val TapeSubtle = Color(0xFF6B7178)

/** 眺望の夜空の上に描く、方位目盛りと札の色。 */
private val TapeInkDark = Color(0xFFF2F5FA)
private val TapeSubtleDark = Color(0xFFC3CCDA)
private val TapePanelDark = Color(0xFF16244A)
private val NorthRedDark = Color(0xFFFF8A80)

/**
 * 地図(地理院タイル)を背景に描いているあいだ、地図の上に載る文字に敷く白い下地の濃さ。
 * 地図の線や文字、色別標高図の濃い色の上でも読めるようにする。
 */
internal const val MAP_PANEL_ALPHA = 0.85f

/** 方位目盛りの 10° ごとと 5° ごとの線の長さ。 */
private const val TAPE_MAJOR_TICK_DP = 14f
private const val TAPE_MINOR_TICK_DP = 8f

/** 画面上部の方位目盛りに収める角度の幅。 */
private const val TAPE_SPAN_DEG = DialGeometry.TAPE_SPAN_DEG

/**
 * 方位盤の文字。設定の文字サイズ([scale])を山名・距離の目盛り・方位の表示に掛ける。
 * 上端の方位目盛りは高さが決まっているので倍率を掛けない。
 */
internal class DialTextStyles(scale: Float) {
    val label = TextStyle(color = TapeInk, fontSize = 13.sp * scale, fontWeight = FontWeight.Bold)
    val others = TextStyle(color = TapeSubtle, fontSize = 11.sp * scale, fontWeight = FontWeight.Bold)
    val ringLabel = TextStyle(color = TapeSubtle, fontSize = 11.sp * scale, fontWeight = FontWeight.Bold)
    val northLabel = ringLabel.copy(color = NorthRed)
    val tickLabel = TextStyle(color = RingTick, fontSize = 10.sp * scale, fontWeight = FontWeight.Bold)
    val readout = TextStyle(color = Color.Black, fontSize = 15.sp * scale, fontWeight = FontWeight.Bold)
}

// 表示位置や山の ID に依存しない計測結果だけを残す。文字やアイコンが違えば別の札として扱う。
internal class PeakLabelCache<T : Any>(private val limit: Int = 1024) {
    private val entries = LinkedHashMap<Pair<String, ElevationClass>, T>(128, 0.75f, true)
    private var style: TextStyle? = null
    private var density = 0f
    private var fontScale = 0f
    private var direction: LayoutDirection? = null

    fun prepare(style: TextStyle, density: Float, fontScale: Float, direction: LayoutDirection) {
        if (this.style == style && this.density == density && this.fontScale == fontScale && this.direction == direction) return
        entries.clear()
        this.style = style
        this.density = density
        this.fontScale = fontScale
        this.direction = direction
    }

    fun get(name: String, elevation: ElevationClass, measure: () -> T): T {
        val key = name to elevation
        entries[key]?.let { return it }
        val result = measure()
        if (entries.size >= limit) entries.remove(entries.keys.first())
        entries[key] = result
        return result
    }
}

private data class HeadingRequest(val angle: Double, val range: Double, val altitude: Double?, val limit: Int)

// 3D の表示中も、最後まで計算できた 2D の配置を一つだけ残す。
internal class DialGroupCache {
    val sprites = PeakIconSprites()
    val labels = PeakLabelCache<Pair<TextLayoutResult, Box>>()
    var size = IntSize.Zero
    data class Input(
        val scale: Double,
        val thinIcons: Boolean,
        val textScale: Float,
        val density: Float,
        val fontScale: Float,
        val mountains: List<NearbyMountain>,
    )
    var entry: Pair<Input, PeakLayout.WideGroups>? = null
}

/**
 * 方位盤。現在地(画面下部の双眼鏡)から向いている方向を上にとり、山をアイコンと山名で描く。
 * アイコンの色と形は標高の区分([ElevationClass])で変える。
 * 表示する山は、現在地から見上げる角度(仰角)の大きい順に選び、すぐそばの山どうしは標高の高いほうを残す([PeakLayout])。
 * 画面に描くときは前回描いた山を先に置くので、向きを変えても、描いている山は実際に重なるまで消えない。
 * 重なって山名を省いた山はアイコンだけを描き、代表の山の山名の下に「ほか 3 山」と添える。
 * 描いた山(アイコンか山名)をタップすると [onMountainTap] を呼ぶ。代表の山なら、まとめた山を含む一覧を [onGroupTap] に渡す。
 * 双眼鏡(現在地)をタップすると [onObserverTap] を呼ぶ。
 * 現在地がほぼ山頂([summit] が非 null)のときは、双眼鏡の代わりに山頂アイコンと山名を描き、そのタップも [onMountainTap] に渡す。
 * [observerStyle] がポイントのときは、双眼鏡と山頂アイコンの代わりに小さなポイントを描く(山頂の山名は残す)。
 * 検索位置モード([searched])では、[observerStyle] によらず、選んだ山頂を検索位置モード専用の山頂アイコンで描く。
 */
@Composable
internal fun DialCanvas(
    headingDeg: Double,
    mountains: List<NearbyMountain>,
    rangeKm: Double,
    zoomScale: Double = 1.0,
    mapShift: PlanOffset = PlanOffset(0.0, 0.0),
    modifier: Modifier = Modifier,
    onMountainTap: (NearbyMountain) -> Unit = {},
    /** 重なる山をまとめた代表の山をタップしたとき。代表の山を先頭に、まとめた山を優先順に並べて渡す。 */
    onGroupTap: (List<NearbyMountain>) -> Unit = {},
    onObserverTap: () -> Unit = {},
    /** 現在地がほぼ山頂のとき、その山。 */
    summit: NearbyMountain? = null,
    /**
     * 検索位置モードで、[summit] は選んだ山頂。左上の札と同じ木の色の丸に山頂アイコンを描き、
     * 山名は札にあるので横に出さない。
     */
    searched: Boolean = false,
    /** 現在地の標高(海抜)。方位の表示の後ろに添え、山の仰角の計算にも使う。null なら出さない(仰角は 0m とみなす)。 */
    altitudeM: Double? = null,
    /** 1 画面に出す山名の上限。山名を出さない山はアイコンだけで描く。 */
    maxPeaks: Int = 40,
    /** 文字の大きさ(標準 = 1.0 に対する倍率)。 */
    textScale: Float = 1f,
    /** 補助線の種類。 */
    gridStyle: GridStyle = GridStyle.RINGS,
    /** 現在地の描き方。 */
    observerStyle: ObserverStyle = ObserverStyle.ICON,
    latitude: Double? = null,
    longitude: Double? = null,
    viewportLatitude: Double? = latitude,
    viewportLongitude: Double? = longitude,
    readCompassHeading: () -> Double = { headingDeg },
    headingUp: Boolean = true,
    /** 上部の方位目盛りの引っ込み具合。0 で表示(ヘディングアップ)、1 でヘッダーの下端へ隠れる(手動位置モード)。 */
    tapeHidden: Float = 0f,
    /** 現在地から画面上部へ広がる視野の扇の濃さ(0〜1)。双眼鏡の短い視野は残りの (1 - 濃さ) で描く。 */
    viewFanAlpha: Float = 1f,
    /** 画面下端の余白(ジェスチャーバーなど)の高さ。視野の扇の外側の暗さだけを、ここまで描き足す。 */
    bottomBleed: Dp = 0.dp,
    /** 背景に貼る地表(森林・水域・陰影)の画像。地表を表示しないときと、まだ画像が無いときは null。 */
    surface: SurfaceLayers? = null,
    /** 地表を表示している。距離の帯の色分けを地表に重ねず、同心円の線だけにする。 */
    surfaceShown: Boolean = false,
    /**
     * 地図(地理院タイル)を背景に描いている。地図の上で読みにくい文字(「ほか 3 山」、方位と標高の札)に、
     * 半透明の白い下地([MAP_PANEL_ALPHA])を敷く。
     */
    mapShown: Boolean = false,
    /** 描画原点(双眼鏡)の画面下端からの高さ。下部中央の 2D/3D の切り替えの上に載るよう、画面側で決める。 */
    originBottom: Dp = DialGeometry.ORIGIN_BOTTOM_DP.dp,
    buttonsBottom: Dp = 52.dp,
    modeHeight: Dp = 0.dp,
    bearingHint: PanoramaBearing? = null,
    hintOpacity: () -> Float = { 1f },
    loadingMountains: Boolean = false,
    groupCache: DialGroupCache = remember { DialGroupCache() },
    paused: Boolean = false,
) {
    val styles = remember(textScale) { DialTextStyles(textScale) }
    val texts = rememberDialTexts()
    val labelMeasurer = rememberTextMeasurer(cacheSize = 0)
    val direction = LocalLayoutDirection.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 512)
    // 件数の表示は、画面内で同じ数が繰り返し現れる。
    val countLabels = remember(textMeasurer, texts, styles) {
        android.util.LruCache<Int, TextLayoutResult>(256)
    }
    val hitTargets = remember { HitTargets() }
    val peakSelection = remember(groupCache) { PeakSelection(groupCache) }
    var mapSize by remember { mutableStateOf(groupCache.size) }
    if (paused) return
    // 山名をふわっと出し入れしている間だけ、毎フレーム描き直す。
    var frameTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(peakSelection.fading) {
        if (peakSelection.fading) while (true) withFrameNanos { frameTick = it }
    }
    val currentOnTap by rememberUpdatedState(onMountainTap)
    val currentOnGroupTap by rememberUpdatedState(onGroupTap)
    val currentOnObserverTap by rememberUpdatedState(onObserverTap)
    val tapModifier = Modifier.pointerInput(Unit) {
        val slop = 8.dp.toPx()
        detectTapGestures { tap ->
            if (hitTargets.hitsObserver(tap, slop)) {
                currentOnObserverTap()
            } else {
                hitTargets.find(tap, slop)?.let { peak ->
                    if (peak.members.isEmpty()) currentOnTap(peak.mountain) else currentOnGroupTap(listOf(peak.mountain) + peak.members)
                }
            }
        }
    }
    val groupDensity = LocalDensity.current
    val mapScale = with(groupDensity) {
        (mapSize.height - originBottom.toPx() - DialGeometry.CHART_TOP_DP.dp.toPx()) / rangeKm
    }
    val wideHeading = headingUp && rangeKm > 40 && mountains.size >= 300
    var headingLayout by remember(wideHeading, mountains, textScale, groupDensity) {
        mutableStateOf<PeakLayout.HeadingLayout?>(null)
    }
    val request by rememberUpdatedState(HeadingRequest(headingDeg, rangeKm, altitudeM, maxPeaks))
    // 回転中も進行中の計算は終わらせ、待っている方位は最新の一つに絞る。
    LaunchedEffect(wideHeading, mountains, mapSize, originBottom, styles, groupDensity) {
        if (!wideHeading || mapSize.width == 0 || mapScale <= 0) return@LaunchedEffect
        val density = groupDensity.density.toDouble()
        val width = mapSize.width / density
        val height = mapSize.height / density
        val bottom = height - originBottom.value
        val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = with(groupDensity) { styles.label.fontSize.toPx() }
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val labelBottom = (2 + LABEL_PAD_Y.value * 2 + paint.fontMetricsInt.let { it.descent - it.ascent } / density).toFloat()
        val icons = PeakIcon.entries.associateWith { Box(-it.halfWidthDp, -it.heightDp, it.halfWidthDp, 0f) }
        val bounds = HashMap<String, Box>()
        val north = withContext(Dispatchers.Default) {
            mountains.map { DialGeometry.project(it.distanceKm, it.bearingDeg, 0.0) }
        }
        snapshotFlow { request }.conflate().collect { r ->
            if (r.range <= 40) return@collect
            val previous = headingLayout
            headingLayout = withContext(Dispatchers.Default) {
                PeakLayout.HeadingLayout(mountains, north, r.angle, r.range, width, height, bottom, r.altitude,
                    r.limit, previous, NEW_PEAK_MARGIN.value,
                    icon = { icons.getValue(PeakIcon.of(it.mountain.elevationClass())) },
                    label = { m ->
                        bounds.getOrPut(m.mountain.id) {
                            val icon = PeakIcon.of(m.mountain.elevationClass())
                            val half = max(icon.halfWidthDp, (paint.measureText(m.mountain.name) / (2 * density)).toFloat() + LABEL_PAD_X.value)
                            Box(-half, -icon.heightDp, half, labelBottom)
                        }
                    })
            }
        }
    }
    val groupScale = PeakLayout.groupScale(mapScale, groupCache.entry?.first?.scale)
    val source = mountains.takeIf {
        (!headingUp || DialGeometry.prepareManualMap(rangeKm)) && it.isNotEmpty() && groupScale > 0
    }
    val input = source?.let {
        DialGroupCache.Input(groupScale, rangeKm > 40, textScale, groupDensity.density, groupDensity.fontScale, it)
    }
    // 拡縮中も次の配置ができるまでは前の全範囲の配置を保つ。
    var preparedGroups by remember(source != null, styles, groupDensity) {
        mutableStateOf(groupCache.entry?.takeIf { it.first == input }?.second)
    }
    // 全国分に切り替わる直前の周辺一覧を重複して集計しない。
    val pending = loadingMountains && input?.thinIcons == true && preparedGroups == null && input.mountains.size >= 300
    LaunchedEffect(input, pending, labelMeasurer, texts) {
        if (source == null || input == null || pending) return@LaunchedEffect
        groupCache.entry?.takeIf { it.first == input }?.let {
            preparedGroups = it.second
            return@LaunchedEffect
        }
        val previous = groupCache.entry
        // 初回と山の切り替えは待たず、連続した拡縮だけまとめる。
        if (previous != null && previous.first.scale != groupScale) kotlinx.coroutines.delay(40)
        val groups = withContext(Dispatchers.Default) {
            with(groupDensity) {
                // 地図の移動量を足す前の座標で、画面外の山名も含めて配置する。
                val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = styles.label.fontSize.toPx()
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                val bottom = 2.dp.toPx() + paint.fontMetricsInt.let { it.descent - it.ascent } + LABEL_PAD_Y.toPx() * 2
                val shape = PeakLayout.LabelShape((bottom - 2.dp.toPx()) / 2, PeakIcon.MAX_HALF_WIDTH_DP.dp.toPx())
                val cached = previous?.takeIf { it.first.copy(scale = groupScale) == input }?.second?.mapLabels
                val widths = HashMap<String, Float>()
                val labels = cached ?: PeakLayout.MapLabels(source) { m ->
                    val icon = PeakIcon.of(m.mountain.elevationClass())
                    val width = widths.getOrPut(m.mountain.name) { paint.measureText(m.mountain.name) }
                    val half = max(icon.halfWidthDp.dp.toPx(), width / 2 + LABEL_PAD_X.toPx())
                    Box(-half, -icon.heightDp.dp.toPx(), half, bottom)
                }
                PeakLayout.WideGroups(labels, NEW_PEAK_MARGIN.toPx(), scale = groupScale, shape = shape,
                    iconScale = if (input.thinIcons) groupScale / input.density else null)
            }
        }
        // 広域の初回表示で、山名と件数を一度に画面スレッドで測るのを避ける。
        if (input.thinIcons && source.size >= 300 && preparedGroups == null) {
            val labels = groupCache.labels
            labels.prepare(styles.label, input.density, input.fontScale, direction)
            val names = groups.representatives.values.asSequence()
                .filter { it.distanceKm <= rangeKm * 1.5 }
                .take(256).toList()
            val prepared = withContext(Dispatchers.Default) {
                val counts = mutableMapOf<Int, TextLayoutResult>()
                val measured = names.map { peak ->
                    ensureActive()
                    val m = peak.mountain
                    val count = groups.otherCount(m.id)
                    if (count > 0 && count !in counts) counts[count] = labelMeasurer.measure(texts.others(count), styles.others)
                    with(groupDensity) { measurePeakLabel(m.name, m.elevationClass(), labelMeasurer, styles.label) }
                }
                measured to counts
            }
            names.forEachIndexed { i, peak ->
                labels.get(peak.mountain.name, peak.mountain.elevationClass()) { prepared.first[i] }
            }
            prepared.second.forEach { (count, label) -> countLabels.put(count, label) }
        }
        groupCache.entry = input to groups
        preparedGroups = groups
    }
    val wideGroups = if (headingUp) null else preparedGroups
    val lat = viewportLatitude ?: latitude
    val lon = viewportLongitude ?: longitude
    val local = surface?.source as? FileSurfaceRenderer
    val base = surface?.detail
    val online = surface?.source as? OnlineSurfaceRenderer
    val stale = lat == null || lon == null || SurfaceRaster.needsRender(base?.frame, lat, lon, rangeKm)
    val view = if (base != null && lat != null && lon != null &&
        (local != null || (online != null && base.tiles != null))
    ) {
        val density = LocalDensity.current
        val originY = mapSize.height - with(density) { originBottom.toPx() }.toDouble()
        val top = with(density) { (DialGeometry.HEADER_HEIGHT_DP.dp + DialGeometry.TAPE_HEIGHT_DP.dp).toPx() }
        val height = mapSize.height + with(density) { bottomBleed.roundToPx() }
        val pixels = (originY - with(density) { DialGeometry.CHART_TOP_DP.dp.toPx() }) / rangeKm
        // 方位センサーの小さな揺れには、作成済みの画像を回して追従する。
        val angle = if (headingUp) kotlin.math.round(headingDeg / 4) * 4 else headingDeg
        if (online == null && stale) null else
            SurfaceRaster.screenViewport(base.frame, MapCenter(latitude ?: lat, longitude ?: lon), MapCenter(lat, lon),
                angle, mapSize.width.toDouble(), height.toDouble() - top, originY - top, pixels)
    } else null
    val screens = if (local != null && base != null) {
        rememberScreenSurfaces(local, base, view, rangeKm)
    } else emptyList()
    val screenMap = if (online != null && base?.tiles != null) {
        rememberScreenMap(online, base, view, surface.connected)
    } else null
    val headerHeight = with(groupDensity) { DialGeometry.HEADER_HEIGHT_DP.dp.toPx() }
    val tapeHeight = with(groupDensity) { DialGeometry.TAPE_HEIGHT_DP.dp.toPx() }
    val chartTop = with(groupDensity) { DialGeometry.CHART_TOP_DP.dp.toPx() }
    val bottom = with(groupDensity) { originBottom.toPx() }
    val point = observerStyle == ObserverStyle.POINT && !searched
    val offset = if (latitude != null && longitude != null && viewportLatitude != null && viewportLongitude != null)
        PanGeometry.observerOffset(MapCenter(latitude, longitude), MapCenter(viewportLatitude, viewportLongitude), headingDeg)
    else PlanOffset(0.0, 0.0)
    // 描画時の大きさから各レイヤーで同じ縮尺と現在地を求める。
    fun Size.scale() = ((height - bottom - chartTop) / rangeKm * zoomScale).toFloat()
    fun Size.mapOrigin() = Offset(width / 2 + mapShift.x.toFloat(), height - bottom + mapShift.y.toFloat())
    fun Size.observer(): Offset {
        val pixels = scale()
        return mapOrigin() + Offset((offset.x * pixels).toFloat(), (-offset.y * pixels).toFloat())
    }
    fun rotation() = Heading.delta(headingDeg, readCompassHeading()).toFloat()

    DialBox(modifier.onSizeChanged { mapSize = it; groupCache.size = it }.then(tapModifier)) {
        val plane = Modifier.matchParentSize()
        Canvas(plane) {
            val pxPerKm = size.scale()
            val mapOrigin = size.mapOrigin()
            val observer = size.observer()
            // 距離の帯と視野の扇は、画面下端の余白まで描く。
            clipRect(top = headerHeight + tapeHeight, bottom = size.height + bottomBleed.toPx()) {
                if (pxPerKm > 0f && surface != null && latitude != null && longitude != null) {
                    if (surface.underlay != null) {
                        drawRect(Color(0xFF000000.toInt() or SurfacePalette.MAP_UNDERLAY.ground),
                            size = Size(size.width, size.height + bottomBleed.toPx()))
                    }
                    drawSurface(surface, mapOrigin, pxPerKm, headingDeg, MapCenter(latitude, longitude),
                        MapCenter(viewportLatitude ?: latitude, viewportLongitude ?: longitude), screens, screenMap,
                        headerHeight + tapeHeight, size.height + bottomBleed.toPx())
                }
                if (pxPerKm > 0f && !surfaceShown) drawGroundBands(observer, pxPerKm, rangeKm)
                if (viewFanAlpha > 0f) {
                    // 扇は画面の真上に固定する。手動位置モードへ切り替えて消える間も、端末の向きにつられて回らない。
                    drawViewFan(observer, viewFanAlpha)
                }
            }
            if (pxPerKm > 0 && gridStyle == GridStyle.BEARING_LINES) {
                drawBearingLines(observer, headingDeg, null, chartTop, size.height - bottom, point)
            }
        }
        // 端末の方位は青い破線と現在地のレイヤーだけで読む。破線は距離の輪より下に置く。
        if (gridStyle == GridStyle.BEARING_LINES) {
            Canvas(plane.graphicsLayer {}) {
                if (size.scale() > 0) drawBearingLines(size.observer(), headingDeg, rotation(), chartTop, size.height - bottom, point)
            }
        }
        if (gridStyle != GridStyle.NONE) {
            Canvas(plane) {
                val pxPerKm = size.scale()
                val observer = size.observer()
                val chartBottom = size.height - bottom
                if (pxPerKm <= 0f) return@Canvas
                val previousAngle = RingLabelGeometry.rotatedAngle(hitTargets.ringLabelAngle, hitTargets.ringLabelHeading, headingDeg)
                hitTargets.ringLabelAngle = drawRings(observer, pxPerKm, rangeKm, chartTop, chartBottom, textMeasurer, styles, texts,
                    previousAngle, headingUp, ticksHeadingDeg = headingDeg.takeIf { gridStyle == GridStyle.RING_TICKS })
                hitTargets.ringLabelHeading = headingDeg
                if (gridStyle == GridStyle.BEARING_LINES) drawBearingLabels(observer, headingDeg, chartTop, chartBottom, textMeasurer, styles, texts)
            }
        }
        if (bearingHint != null && latitude != null && longitude != null &&
            viewportLatitude != null && viewportLongitude != null) {
            // 濃さの変化はこのレイヤーだけで処理する。描くのは扇 1 個なので合成用の画像も要らない。
            Canvas(plane.graphicsLayer {
                alpha = hintOpacity()
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }) {
                val pxPerKm = size.scale()
                val (hintOrigin, aim, distanceKm) = bearingHint
                val shift = PanGeometry.fanOffset(MapCenter(latitude, longitude),
                    MapCenter(viewportLatitude, viewportLongitude), hintOrigin, headingDeg, pxPerKm.toDouble())
                val apex = size.mapOrigin() + Offset(shift.x.toFloat(), shift.y.toFloat())
                val radius = PanGeometry.fanRadius(distanceKm, pxPerKm.toDouble()).toFloat()
                drawPanoramaBearing(aim, apex, headingDeg, radius)
            }
        }
        Canvas(plane) {
            peakSelection.frameTick = frameTick
            val observer = size.observer()
            val pxPerKm = size.scale()
            // 手動に切り替えた直後は、全範囲の配置が届くまで直前の山だけを回す。
            if (headingUp || wideGroups != null || mountains.isEmpty()) peakSelection.lastHeading = headingLayout
            val layout = peakSelection.lastHeading
            hitTargets.peaks = if (pxPerKm > 0f && (!wideHeading || layout != null)) {
                var targets = emptyList<PlacedPeak>()
                clipRect(top = headerHeight + tapeHeight) {
                    targets = drawPeaks(
                        observer, pxPerKm, headingDeg, layout?.ordered ?: wideGroups?.drawing ?: mountains, altitudeM, chartTop, size.height - bottom, textMeasurer,
                        styles, texts, countLabels, maxPeaks, peakSelection, headingUp, rangeKm, wideGroups, layout, groupScale,
                        buttonsBottom = buttonsBottom.toPx(), modeHeight = modeHeight.toPx(),
                        shrinkingPastLimit = zoomScale < 1.0, othersPanel = mapShown,
                    )
                }
                targets
            } else {
                emptyList()
            }
        }
        // 青い扇と双眼鏡は山名の上。山頂やポイントのときも同じ位置でタップを受ける。
        Canvas(plane.graphicsLayer {}) {
            val observer = size.observer()
            val observerRotation = rotation()
            val coneAlpha = 1f - viewFanAlpha
            clipRect {
                if (summit != null) {
                    hitTargets.summit = drawSummit(observer, summit, textMeasurer, styles, observerRotation, coneAlpha, searched, point)
                    hitTargets.observer = null
                } else {
                    hitTargets.observerCenter = observer
                    hitTargets.observerRotation = observerRotation
                    if (point) {
                        hitTargets.observer = drawObserverPoint(observer, observerRotation, coneAlpha)
                    } else {
                        rotate(observerRotation, pivot = observer) {
                            hitTargets.observer = drawBinoculars(observer, coneAlpha)
                        }
                    }
                    hitTargets.summit = null
                }
            }
        }
        Canvas(plane) {
            clipRect {
                // 上部の青空と山並みは、地図の上に重ねる。手動位置モードで地図を動かしても、双眼鏡などがヘッダーに重ならない。
                drawHeaderScenery(DialGround)
                if (tapeHidden < 1f) {
                    // 目盛りはヘッダーの下に置き、手動位置モードではヘッダーの下端で切って、ヘッダーに重ねずに消す。
                    // 方位の表示の文字は大きくできるので、目盛りの帯より長めに動かして隠しきる。
                    clipRect(top = headerHeight) {
                        translate(top = headerHeight - tapeHidden * (chartTop - headerHeight) * 1.5f) {
                            drawTape(headingDeg, tapeHeight, textMeasurer)
                            drawReadout(headingDeg, altitudeM, tapeHeight, textMeasurer, styles, texts, panelAlpha = if (mapShown) MAP_PANEL_ALPHA else 0.5f)
                        }
                    }
                }
            }
        }
    }
}

private fun SurfaceImage.imageHeading(observer: MapCenter, viewport: MapCenter, heading: Double) =
    PanGeometry.imageHeading(observer, viewport, frame.projectionCenter, heading)

/**
 * 地表の画像を地面に貼る。画像は北が上なので、表示の中心([origin]。画面の基準の位置 [viewport])が画像の
 * どこにあたるかを、画像の中心からの距離と方位で求めて原点に合わせ、地図の向きの分だけ回す。
 * 山は現在地からの距離と方位で置くので、画像の中心を現在地からの距離と方位で置くと、中心から離れるほど画面の中央で山と
 * ずれ、作り直した瞬間にずれが戻って画像が跳ぶ。画面の中央に合わせれば、ずれが出るのは画面の端だけになる。
 * 回す量は、画像の中心と現在地([observer])での真北の向きの違いを直したもの([PanGeometry.imageHeading])。
 */
private fun DrawScope.drawSurface(
    surface: SurfaceLayers,
    origin: Offset,
    pxPerKm: Float,
    headingDeg: Double,
    observer: MapCenter,
    viewport: MapCenter,
    screens: List<ScreenSurface>,
    screenMap: SurfaceImage?,
    topPx: Float,
    bottomPx: Float,
) {
    fun bounds(layer: SurfaceImage): IntRect {
        val frame = layer.frame
        val distanceKm = GeoMath.distanceKm(frame.centerLat, frame.centerLon, viewport.latitude, viewport.longitude)
        val bearingDeg = GeoMath.bearingDeg(frame.centerLat, frame.centerLon, viewport.latitude, viewport.longitude)
        val o = DialGeometry.project(distanceKm, bearingDeg, 0.0)
        val half = (frame.radiusKm * pxPerKm).toFloat()
        val left = (origin.x - o.x * pxPerKm - half).roundToInt()
        val top = (origin.y + o.y * pxPerKm - half).roundToInt()
        val side = (2 * half).roundToInt().coerceAtLeast(1)
        return IntRect(left, top, left + side, top + side)
    }

    fun DrawScope.paint(layer: SurfaceImage, rect: IntRect) {
        drawImage(layer.bitmap ?: return, dstOffset = rect.topLeft, dstSize = rect.size, filterQuality = FilterQuality.Medium)
    }

    val detail = surface.detail
    surface.underlay?.let { underlay ->
        rotate(-underlay.imageHeading(observer, viewport, headingDeg).toFloat(), pivot = origin) {
            paint(underlay, bounds(underlay))
        }
    }
    fun drawMap(map: SurfaceImage, skip: Set<SurfaceTile> = emptySet()) {
        val tiles = map.drawTiles ?: return
        val frame = map.frame.projectionCenter
        val offset = DialGeometry.project(
            GeoMath.distanceKm(frame.latitude, frame.longitude, viewport.latitude, viewport.longitude),
            GeoMath.bearingDeg(frame.latitude, frame.longitude, viewport.latitude, viewport.longitude), 0.0,
        )
        rotate(-map.imageHeading(observer, viewport, headingDeg).toFloat(), pivot = origin) {
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                canvas.save()
                try {
                    canvas.translate(origin.x - offset.x.toFloat() * pxPerKm, origin.y + offset.y.toFloat() * pxPerKm)
                    canvas.scale(pxPerKm, pxPerKm)
                    // 三角形ごとに描く場合だけ、全タイルで共通の間隔に間引く。
                    val step = if (android.os.Build.VERSION.SDK_INT < 29 && canvas.isHardwareAccelerated) {
                        tiles.minOfOrNull { tile -> tile.mesh.drawingStep(pxPerKm.toDouble()) } ?: 1
                    } else 1
                    for (tile in tiles) {
                        if (tile.mesh.tile in skip) continue
                        @Suppress("DEPRECATION")
                        if (canvas.quickReject(tile.bounds, android.graphics.Canvas.EdgeType.AA)) continue
                        tile.draw(canvas, step)
                    }
                } finally {
                    canvas.restore()
                }
            }
        }
    }
    val map = detail ?: surface.preview
    if (map?.tiles != null) {
        drawMap(map, screenMap?.drawTiles?.mapTo(mutableSetOf()) { it.mesh.tile } ?: emptySet())
        // 移動で地図の中心が変わるため、画面用タイルは作成時の原点から投影する。
        if (screenMap != null) drawMap(screenMap)
        return
    }
    fun DrawScope.drawBase() {
        val angle = detail?.imageHeading(observer, viewport, headingDeg) ?: headingDeg
        rotate(-angle.toFloat(), pivot = origin) {
            val rect = detail?.let(::bounds)
            val preview = surface.wider?.takeIf { wider ->
                val reach = hypot(max(abs(origin.x), abs(size.width - origin.x)),
                    max(abs(origin.y - topPx), abs(bottomPx - origin.y))) / pxPerKm
                SurfaceRaster.useWiderPreview(surface.preview?.frame, wider.frame, viewport.latitude, viewport.longitude, reach.toDouble())
            } ?: surface.preview
            if (preview != null) {
                fun DrawScope.paintBackground() {
                    rotate((angle - preview.imageHeading(observer, viewport, headingDeg)).toFloat(), pivot = origin) {
                        paint(preview, bounds(preview))
                    }
                }
                // 森林や水域の半透明の色を二重に重ねない。
                if (rect != null && detail.bitmap != null && detail.complete) {
                    clipRect(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(), ClipOp.Difference) {
                        paintBackground()
                    }
                } else {
                    paintBackground()
                }
            }
            if (detail != null && rect != null) paint(detail, rect)
        }
    }

    // 新しい画像から描き、描いた範囲は次の画像と下地から除いて半透明の色が重なるのを防ぐ。
    fun DrawScope.drawScreens(index: Int) {
        val screen = screens.getOrNull(index) ?: return drawBase()
        if (detail == null || (detail.bitmap != null && !screen.canDrawOver(detail.frame))) return drawScreens(index + 1)
        val view = screen.view
        val ratio = pxPerKm / view.pixelsPerKm
        val pixel = screen.pixelAt(viewport)
        val left = (origin.x - pixel.x * ratio).roundToInt()
        val top = (origin.y - pixel.y * ratio).roundToInt()
        val width = (view.width * ratio).roundToInt().coerceAtLeast(1)
        val height = (view.height * ratio).roundToInt().coerceAtLeast(1)
        val angle = (view.heading - PanGeometry.imageHeading(observer, viewport, screen.origin, headingDeg)).toFloat()
        rotate(angle, pivot = origin) {
            drawImage(screen.image, dstOffset = IntOffset(left, top), dstSize = IntSize(width, height), filterQuality = FilterQuality.Low)
            clipRect(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat(), ClipOp.Difference) {
                rotate(-angle, pivot = origin) { drawScreens(index + 1) }
            }
        }
    }
    drawScreens(0)
}

/** 距離の円の間を、現在地に近いほど濃い淡い色で塗り分ける([GroundBands])。遠い帯から順に重ねる。 */
private fun DrawScope.drawGroundBands(observer: Offset, pxPerKm: Float, rangeKm: Double) {
    val step = DialGeometry.ringStepKm(rangeKm)
    for (i in GroundBands.indices.reversed()) {
        drawCircle(GroundBands[i], radius = (step * (i + 1) * pxPerKm).toFloat(), center = observer)
    }
}

private fun DrawScope.drawRings(
    observer: Offset,
    pxPerKm: Float,
    rangeKm: Double,
    chartTop: Float,
    /** 地図の下端(描画原点の高さ)。 */
    chartBottom: Float,
    textMeasurer: TextMeasurer,
    styles: DialTextStyles,
    texts: DialTexts,
    previousAngle: Double?,
    headingUp: Boolean,
    /** 目盛りリングにするときの、地図の上の方位。null なら円に刻みを入れない。 */
    ticksHeadingDeg: Double? = null,
): Double {
    val step = DialGeometry.ringStepKm(rangeKm)
    val farthestPx = hypot(max(kotlin.math.abs(observer.x), kotlin.math.abs(size.width - observer.x)),
        max(kotlin.math.abs(chartTop - observer.y), kotlin.math.abs(size.height - observer.y)))
    val nearestPx = hypot(max(0f, max(-observer.x, observer.x - size.width)),
        max(0f, max(chartTop - observer.y, observer.y - size.height)))
    var i = max(1, (nearestPx / (step * pxPerKm)).toInt())
    val rings = mutableListOf<Pair<Float, TextLayoutResult>>()
    var angle = -Math.PI / 2
    val pad = 3.dp.toPx()
    val padX = 6.dp.toPx()
    clipRect(top = chartTop, bottom = chartBottom) {
        while (step * i * pxPerKm <= farthestPx) {
            val km = step * i
            val radius = (km * pxPerKm).toFloat()
            drawCircle(RingLine, radius = radius, center = observer, style = Stroke(width = 1.5.dp.toPx()))
            val label = textMeasurer.measure(DialGeometry.ringLabel(km), styles.ringLabel)
            rings += radius to label
            i++
        }
        if (ticksHeadingDeg != null) {
            for ((radius, _) in rings) drawRingTicks(observer, radius, ticksHeadingDeg)
        }
        fun placements(direction: Double): List<Triple<TextLayoutResult, Offset, Box>> {
            val labels = mutableListOf<Triple<TextLayoutResult, Offset, Box>>()
            for ((radius, label) in rings) {
            val anchor = RingLabelGeometry.place(observer.x.toDouble(), observer.y.toDouble(), radius.toDouble(),
                0.0, chartTop.toDouble(), size.width.toDouble(), chartBottom.toDouble(),
                (label.size.width + padX * 2).toDouble(), (label.size.height + pad * 2).toDouble(),
                direction)
            if (anchor != null) {
                val textOrigin = Offset(anchor.x.toFloat() - label.size.width / 2f, anchor.y.toFloat() - label.size.height / 2f)
                val box = Box(textOrigin.x - padX, textOrigin.y - pad,
                    textOrigin.x + label.size.width + padX, textOrigin.y + label.size.height + pad)
                if (labels.none { it.third.intersects(box) }) labels += Triple(label, textOrigin, box)
            }
            }
            return labels
        }
        if (!headingUp) angle = RingLabelGeometry.direction(observer.x.toDouble(), observer.y.toDouble(),
            0.0, chartTop.toDouble(), size.width.toDouble(), chartBottom.toDouble(),
            previousAngle, visibleCount = { placements(it).size })
        for ((label, origin, box) in placements(angle)) {
            // 距離の数字は白い札に載せ、円や帯と重なっても読めるようにする。
            val height = box.bottom - box.top
            drawRoundRect(Color.White.copy(alpha = 0.9f), topLeft = Offset(box.left, box.top),
                size = Size(box.right - box.left, height), cornerRadius = CornerRadius(height / 2))
            drawText(label, topLeft = origin)
        }
        // 角度の数字は 30° ごとに、数字がいちばん多く画面に入る円の内側に置く。距離の数字と重なる向きと、画面に入らない数字は省く。
        if (ticksHeadingDeg != null) {
            val margin = 10.dp.toPx().toDouble()
            val bottom = chartBottom.toDouble()
            val bearings = (0 until 360 step 30).filter {
                abs(Heading.delta(Math.toDegrees(angle), Math.toDegrees(screenAngle(ticksHeadingDeg, it.toDouble())))) >= 12.0
            }
            val radii = rings.map { (it.first - 20.dp.toPx()).toDouble() }.filter { it > 0 }
            val index = RingLabelGeometry.tickRingIndex(observer.x.toDouble(), observer.y.toDouble(), radii,
                bearings.map { screenAngle(ticksHeadingDeg, it.toDouble()) }, 0.0, chartTop.toDouble(), size.width.toDouble(), bottom, margin)
            if (index != null) for (bearing in bearings) {
                val a = screenAngle(ticksHeadingDeg, bearing.toDouble())
                val x = observer.x + radii[index] * cos(a)
                val y = observer.y + radii[index] * sin(a)
                if (!RingLabelGeometry.inside(x, y, 0.0, chartTop.toDouble(), size.width.toDouble(), bottom, margin)) continue
                val label = textMeasurer.measure(if (bearing == 0) texts.direction(0.0) else "$bearing",
                    if (bearing == 0) styles.northLabel else styles.tickLabel)
                drawText(label, topLeft = Offset(x.toFloat() - label.size.width / 2f, y.toFloat() - label.size.height / 2f))
            }
        }
    }
    return angle
}

/** 地図の上が [headingDeg] のとき、方位 [bearingDeg] へ向かう線の画面上の角度(ラジアン、右が 0 で下回り)。 */
private fun screenAngle(headingDeg: Double, bearingDeg: Double): Double =
    Math.toRadians(Heading.delta(headingDeg, bearingDeg)) - PI / 2

/** 目盛りリング。円の内側に 10° ごとの刻みを入れ、30° ごとは長くする。北の刻みは赤。 */
private fun DrawScope.drawRingTicks(observer: Offset, radius: Float, headingDeg: Double) {
    for (bearing in 0 until 360 step 10) {
        val major = bearing % 30 == 0
        val length = (if (major) 9 else 5).dp.toPx()
        if (radius <= length) continue
        val a = screenAngle(headingDeg, bearing.toDouble())
        val dir = Offset(cos(a).toFloat(), sin(a).toFloat())
        drawLine(if (bearing == 0) NorthRed else RingTick, observer + dir * radius, observer + dir * (radius - length),
            strokeWidth = (if (major) 1.8 else 1.2).dp.toPx())
    }
}

/** 方位線の向き。北から 45° ごと。 */
private val BEARING_LINE_DEGS = (0 until 360 step 45).map { it.toDouble() }

/**
 * 方位線。現在地から 45° ごとに細い破線を引く。方位名は [drawBearingLabels] で円の上に添える。
 * あわせて、端末を向けている方向へ青い破線を引く。手動位置モードで地図を回していても、双眼鏡と同じ向きを指す。
 */
private fun DrawScope.drawBearingLines(
    observer: Offset,
    headingDeg: Double,
    observerRotation: Float?,
    chartTop: Float,
    chartBottom: Float,
    point: Boolean,
) {
    // 双眼鏡(またはポイント)の白い丸の外から引く。
    val start = (if (point) POINT_RADIUS_DP + 3f else 26f).dp.toPx()
    val reach = hypot(size.width, size.height) * 2
    fun direction(a: Double) = Offset(cos(a).toFloat(), sin(a).toFloat())
    clipRect(top = chartTop, bottom = chartBottom) {
        if (observerRotation == null) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
            for (bearing in BEARING_LINE_DEGS) {
                val dir = direction(screenAngle(headingDeg, bearing))
                drawLine(BearingLine, observer + dir * start, observer + dir * reach, strokeWidth = 1.2.dp.toPx(), pathEffect = dash)
            }
        } else {
            val forward = direction(Math.toRadians(observerRotation.toDouble()) - PI / 2)
            drawLine(HeadingLine, observer + forward * start, observer + forward * reach, strokeWidth = 2.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 6.dp.toPx())), cap = StrokeCap.Round)
        }
    }
}

/** 方位線の方位名。線が画面の縁に届くところに白い札で添える(北だけ赤)。 */
private fun DrawScope.drawBearingLabels(
    observer: Offset,
    headingDeg: Double,
    chartTop: Float,
    /** 地図の下端(描画原点の高さ)。 */
    chartBottom: Float,
    textMeasurer: TextMeasurer,
    styles: DialTextStyles,
    texts: DialTexts,
) {
    val bottom = chartBottom
    val pad = 3.dp.toPx()
    val padX = 6.dp.toPx()
    clipRect(top = chartTop, bottom = bottom) {
        for (bearing in BEARING_LINE_DEGS) {
            val a = screenAngle(headingDeg, bearing)
            val label = textMeasurer.measure(texts.direction(bearing), if (bearing == 0.0) styles.northLabel else styles.ringLabel)
            val width = label.size.width + padX * 2
            val height = label.size.height + pad * 2
            val anchor = RingLabelGeometry.edge(observer.x.toDouble(), observer.y.toDouble(), 0.0, chartTop.toDouble(),
                size.width.toDouble(), bottom.toDouble(), width.toDouble(), height.toDouble(), a, minDistance = 60.dp.toPx().toDouble())
                ?: continue
            val topLeft = Offset(anchor.x.toFloat() - width / 2f, anchor.y.toFloat() - height / 2f)
            drawRoundRect(Color.White.copy(alpha = 0.9f), topLeft = topLeft, size = Size(width, height), cornerRadius = CornerRadius(height / 2f))
            drawText(label, topLeft = topLeft + Offset(padX, pad))
        }
    }
}

private class PlacedPeak(
    val mountain: NearbyMountain,
    val position: Offset,
    val label: TextLayoutResult?,
    /** アイコンと山名を合わせた範囲。重なりの判定とタップの当たり判定に使う。 */
    val box: Box,
    /** 重なるので山名を省き、この山にまとめた山(優先順)。 */
    val members: List<NearbyMountain> = emptyList(),
)

/** 直近に描いた山。描画のたびに差し替え、タップ位置から山を引く。 */
private class HitTargets {
    var ringLabelAngle: Double? = null
    var ringLabelHeading: Double? = null
    var peaks: List<PlacedPeak> = emptyList()

    /** 現在地の山頂アイコンと山名。山と重なっても優先する。 */
    var summit: PlacedPeak? = null

    /** 双眼鏡の範囲。山頂アイコンを描いているときは null。山と重なっても優先する。 */
    var observer: Box? = null
    var observerCenter = Offset.Zero
    var observerRotation = 0f

    /** [tap] が双眼鏡に当たったか。枠を [slop] だけ広げて判定する。 */
    fun hitsObserver(tap: Offset, slop: Float): Boolean {
        val angle = Math.toRadians(-observerRotation.toDouble())
        val delta = tap - observerCenter
        val localTap = observerCenter + Offset(
            (delta.x * kotlin.math.cos(angle) - delta.y * kotlin.math.sin(angle)).toFloat(),
            (delta.x * kotlin.math.sin(angle) + delta.y * kotlin.math.cos(angle)).toFloat(),
        )
        return observer?.contains(localTap, slop) ?: false
    }

    /** [tap] を含む山のうち、アイコンが最も近いもの。枠を [slop] だけ広げて判定する。 */
    fun find(tap: Offset, slop: Float): PlacedPeak? {
        summit?.takeIf { it.box.contains(tap, slop) }?.let { return it }
        return peaks.filter { it.box.contains(tap, slop) }.minByOrNull { (it.position - tap).getDistanceSquared() }
    }
}

private fun Box.contains(p: Offset, slop: Float) =
    p.x in left - slop..right + slop && p.y in top - slop..bottom + slop

/**
 * 方位盤に出す山の候補。画面より一回り大きい、画面の周りの円から選び、山の一覧・表示範囲などが変わったときと、
 * 画面がその円からはみ出したときだけ選び直す。
 * 前回選んだ山と前回描いた山を覚えておき、境目にある山が出たり消えたりしないようにする。
 */
private class PeakSelection(val cache: DialGroupCache) {
    var lastHeading: PeakLayout.HeadingLayout? = null
    var mountains: List<NearbyMountain>? = null
    var groups: List<PeakGroup<PlacedPeak>>? = null
    val pan = PeakPan()
    var panKey: List<Any?>? = null
    var panPeaks: List<PlacedPeak> = emptyList()
    // 代表が画面を出ると添字が変わるため、一覧と所属先を山の ID で引く。
    val members = HashMap<String, List<NearbyMountain>>()
    val owners = HashMap<String, String>()
    var drawnIds: Set<String> = emptySet()
    // 広域では、間引く前の座標を画面内の山と同じ順に詰める。
    var coordinates = FloatArray(0)
    /** 候補を選んだ円の中にある、すべての山。 */
    var around = IntArray(0)
    var count = 0
    // 山の一覧が変わるまで、北を上にした位置を使い回す。
    var north = emptyList<PlanOffset>()
    /** 山名の濃さ(0〜1)。山名を出す山は 1 へ、山名を外した山は 0 へ近づける。0 になったら除く。 */
    val labelAlpha = HashMap<String, Float>()
    /** 山名を出さない山のアイコンの濃さ。画面の外へ出た山は除く。 */
    var selectedIcons = emptySet<String>()
    val iconAlpha = HashMap<String, Float>()
    /** 前回描いた時刻(ns)。山名とアイコンの濃さを時間に合わせて変える。 */
    var lastNanos = 0L
    var frameTick = 0L
    /** 山名かアイコンの濃さを変えている途中か。途中の間は毎フレーム描き直す。 */
    var fading by mutableStateOf(false)
    /** 候補を選んだ円の中心(現在地からの距離と方角)と半径(km)。 */
    var centerKm = 0.0
    var centerBearingDeg = 0.0
    var radiusKm = 0.0
}

/**
 * 候補を選ぶ円を、画面の角(画面の中央から対角線の半分)より広く取る幅。
 * 地図を少し動かしたり向きを少し変えたりしただけでは選び直さない(ヘディングアップでは、向きを 10〜15° ほど変えるごとに選び直す)。
 */
private val REACH_STEP = 64.dp

/** 新しく画面に出す山に求める、ほかの山との余白。境目で出たり消えたりしないようにする。 */
private val NEW_PEAK_MARGIN = 4.dp

/**
 * 方位盤に山を描く。表示の優先度は、現在地から見上げる角度(仰角、[displayScore])に、モードごとに次の値を上乗せして決める。
 *
 * ヘディングアップ(端末を向けた方向が上):
 * - 正面に近い山ほど優先する。正面で +1°、視野の扇の端(左右 30°)で 0([PeakLayout.forwardBonus])。
 * - 表示範囲を広げるほど高い山を優先する。表示範囲 20km から 60km にかけて、標高 1000m あたり 0° から 2° まで増やす
 *   ([PeakLayout.heightBonus])。遠くまで表示しているときは、近くの低い山より遠くの高い山の名前を知りたいことが多いため。
 * - 視野の扇の中の山は、山名を出さない山もアイコンだけで描く。扇の端の 8° では、外へ行くほど薄くする。
 *
 * 手動位置モード(地図を指で動かす):
 * - 仰角だけで決める(向きと表示範囲による上乗せはしない)。
 * - 画面の中央の円(直径は画面の幅)の中の山は、山名を出さない山もアイコンだけで描く。円の縁では、外へ行くほど薄くする。
 *
 * どちらのモードでも:
 * - 前回描いた山は少し優先する([PeakLayout.KEPT_BONUS_DEG])。
 * - 手動位置モードでは画面内の代表をすべて出し、それ以外では山名を [maxPeaks] 件まで出す。重なる山は山名を省き、代表の山の「ほか 3 山」にまとめる。
 *   すぐそばの山どうし([PeakLayout.NEIGHBOR_KM] 以内)は、優先度によらず標高の高い山を代表にする。
 * - 山名を出さない山のアイコンは、優先度が低いほど薄くする。山名にかかるアイコンは一番薄くする。
 * - 山名とアイコンの濃さは時間をかけて変え、向きを変えたときに急に出たり消えたりしないようにする。
 */
private fun DrawScope.drawPeaks(
    observer: Offset,
    pxPerKm: Float,
    headingDeg: Double,
    mountains: List<NearbyMountain>,
    observerAltitudeM: Double?,
    chartTop: Float,
    /** 地図の下端(描画原点の高さ)。 */
    chartBottom: Float,
    textMeasurer: TextMeasurer,
    styles: DialTextStyles,
    texts: DialTexts,
    countLabels: android.util.LruCache<Int, TextLayoutResult>,
    maxPeaks: Int,
    selection: PeakSelection,
    headingUp: Boolean,
    rangeKm: Double,
    wideGroups: PeakLayout.WideGroups?,
    headingLayout: PeakLayout.HeadingLayout?,
    groupScaleForZoom: Double,
    buttonsBottom: Float,
    modeHeight: Float,
    shrinkingPastLimit: Boolean,
    /** 「ほか 3 山」に白い下地を敷く(地図を背景に描いているとき)。 */
    othersPanel: Boolean = false,
): List<PlacedPeak> {
    // 復帰直後に画面内だけでまとめた仮の代表を見せない。
    if (!headingUp && wideGroups == null && headingLayout == null) return emptyList()
    if (headingLayout != null) selection.selectedIcons = headingLayout.icons
    val representatives = headingLayout?.representatives ?: wideGroups?.representatives
    val gap = 2.dp.toPx()

    // 候補は、画面より一回り大きい、画面の周りの円から選ぶ。現在地の周り全体から選ぶと、ほかの方角の山に候補の数を取られ、
    // 向けた先に山が出なかったり、拡大率のわずかな違いで画面の山が候補から外れたり戻ったりする。
    // 縮尺の基準線より先も地図は見えている。手動位置モードでは双眼鏡の下も含める。
    val mapTop = (DialGeometry.HEADER_HEIGHT_DP + DialGeometry.TAPE_HEIGHT_DP).dp.toPx()
    val view = Box(0f, mapTop, size.width, if (headingUp) chartBottom else size.height)
    val panStep = DialGeometry.panLayoutStepDp(rangeKm) * density
    val margin = if (wideGroups != null) panStep.toFloat() else 0f
    val labels = wideGroups?.mapLabels
    fun countLabel(count: Int): TextLayoutResult = countLabels.get(count)
        ?: textMeasurer.measure(texts.others(count), styles.others).also { countLabels.put(count, it) }
    val countSize = labels?.let { countLabel(mountains.size).size }
    val halfWidth = max(labels?.maxLabelHalfWidth ?: 0f, (countSize?.width ?: 0) / 2f + 4.dp.toPx())
    val labelHeight = (labels?.maxLabelBottom ?: 0f) + (countSize?.height ?: 0)
    val labelView = PeakLayout.labelBounds(view, halfWidth, labelHeight)
    val preparedView = PeakLayout.panBounds(
        labelView.copy(bottom = view.bottom + PeakIcon.MAX_HEIGHT_DP.dp.toPx()), margin,
    )
    fun visibleLabel(m: NearbyMountain, p: Offset, bounds: Box = labelView) =
        wideGroups != null && p.x > bounds.left && p.x < bounds.right && p.y > bounds.top &&
            p.y < bounds.bottom && m.mountain.id in wideGroups.representatives
    fun visibleIcon(m: NearbyMountain, p: Offset): Boolean {
        val icon = PeakIcon.of(m.mountain.elevationClass())
        return PeakLayout.iconIntersects(view, p.x, p.y, icon.halfWidthDp.dp.toPx(), icon.heightDp.dp.toPx())
    }
    // 候補の円は、アイコンや山名、件数だけが見えている山まで覆う。
    val halfDiagonal = hypot(size.width / 2 + max(halfWidth, PeakIcon.MAX_HALF_WIDTH_DP.dp.toPx()),
        (chartBottom - chartTop) / 2 + max(chartTop - labelView.top, view.bottom - chartBottom + PeakIcon.MAX_HEIGHT_DP.dp.toPx()))
    // 画面の中央の位置(現在地からの距離と方角)。画面の中央を軸に回しても変わらない。
    val center = Offset(size.width / 2, (chartTop + chartBottom) / 2) - observer
    val centerKm = (center.getDistance() / pxPerKm).toDouble()
    val centerBearingDeg = Heading.normalize(headingDeg + Math.toDegrees(atan2(center.x.toDouble(), -center.y.toDouble())))

    // ヘディングアップでは、正面に近い山を優先する(向けた先の山が、横の山に押し出されにくくする)。
    val forwardHeading = if (headingUp) headingDeg else null
    // ヘディングアップでは、表示範囲を広げるほど高い山を優先する(遠くの高い山の名前を知りたいことが多いため)。
    val headingUpRangeKm = if (headingUp) ((chartBottom - chartTop) / pxPerKm).toDouble() else null
    fun score(m: NearbyMountain) =
        m.displayScore(observerAltitudeM) + (headingUpRangeKm?.let { PeakLayout.heightBonus(m.mountain.elevationM, it) } ?: 0.0)
    fun scoreAlpha(m: NearbyMountain, overlap: PeakLayout.IconOverlap = PeakLayout.IconOverlap.NONE) =
        PeakLayout.iconAlpha(score(m), overlap)

    val changed = selection.mountains != mountains
    val moved = PeakLayout.planeDistanceKm(centerKm, centerBearingDeg, selection.centerKm, selection.centerBearingDeg)
    val radius = PeakLayout.searchRadius(
        ((halfDiagonal + margin) / pxPerKm).toDouble(), (REACH_STEP.toPx() / pxPerKm).toDouble(),
        if (changed) 0.0 else selection.radiusKm, moved,
    )
    if (radius != null) {
        val narrow = !changed && moved + radius <= selection.radiusKm
        selection.centerKm = centerKm
        selection.centerBearingDeg = centerBearingDeg
        selection.radiusKm = radius
        if (changed) {
            selection.mountains = mountains
            selection.north = wideGroups?.drawingNorth ?: mountains.map { DialGeometry.project(it.distanceKm, it.bearingDeg, 0.0) }
            selection.around = IntArray(mountains.size)
        }
        val origin = DialGeometry.project(centerKm, centerBearingDeg, 0.0)
        val radiusSquared = selection.radiusKm * selection.radiusKm
        // 拡大後の円が前の円に収まれば、前の候補だけを調べればよい。
        val end = if (narrow) selection.count else selection.north.size
        selection.count = 0
        for (index in 0 until end) {
            val i = if (narrow) selection.around[index] else index
            val point = selection.north[i]
            val dx = point.x - origin.x
            val dy = point.y - origin.y
            if (dx * dx + dy * dy <= radiusSquared) selection.around[selection.count++] = i
        }
    }
    selection.cache.labels.prepare(styles.label, density, fontScale, layoutDirection)

    // 全範囲の配置を計算中でも、手動位置モードでは山名の件数で切らない。
    val labelLimit = if (headingUp) maxPeaks else Int.MAX_VALUE
    val now = System.nanoTime()
    val panKey = listOf(observerAltitudeM, labelLimit, styles, size, pxPerKm, density, wideGroups)
    val preview = wideGroups?.shrinking(groupScaleForZoom) == true
    val canPan = !headingUp && !shrinkingPastLimit && !preview
    val shift = selection.pan.shift(
        PlanOffset(observer.x.toDouble(), observer.y.toDouble()), now / 1e9, panStep,
        canPan && !changed && selection.panKey == panKey && selection.groups != null,
        headingDeg, labelView,
    )
    var screenCount = 0
    var prepared = emptyList<PlacedPeak>()
    val forward = DialGeometry.project(1.0, headingDeg, 0.0)
    val visible = if (shift != null) {
        // 山名とアイコンの位置だけを動かし、タップの範囲も一緒に移す。
        selection.panPeaks.mapNotNull { peak ->
            val delta = selection.pan.displacement(shift, peak.position.x.toDouble(), peak.position.y.toDouble())
            val dx = delta.x.toFloat()
            val dy = delta.y.toFloat()
            val p = peak.position + Offset(dx, dy)
            if (!visibleIcon(peak.mountain, p) && !visibleLabel(peak.mountain, p)) return@mapNotNull null
            val b = peak.box
            PlacedPeak(peak.mountain, p, peak.label, Box(b.left + dx, b.top + dy, b.right + dx, b.bottom + dy))
        }
    } else {
        val inView = ArrayList<NearbyMountain>(selection.count)
        val entering = ArrayList<NearbyMountain>()
        val spacing = if (wideGroups != null) {
            PeakIconSpacing.forMap(rangeKm, size.width.toDouble() / density, size.height.toDouble() / density, forward)
        } else null
        if (spacing != null && selection.coordinates.size < selection.count * 2) {
            selection.coordinates = FloatArray(selection.count * 2)
        }
        val xy = selection.coordinates
        val inViewLabels = ArrayList<NearbyMountain>()
        val positions = HashMap<String, Offset>()
        for (index in 0 until selection.count) {
            val i = selection.around[index]
            val m = mountains[i]
            val o = selection.north[i].rotatedTo(forward)
            val p = Offset(observer.x + (o.x * pxPerKm).toFloat(), observer.y - (o.y * pxPerKm).toFloat())
            if (!visibleIcon(m, p) && !visibleLabel(m, p)) {
                if (canPan && visibleLabel(m, p, preparedView)) {
                    entering.add(m)
                    positions[m.mountain.id] = p
                }
                continue
            }
            if (spacing != null) {
                xy[2 * inView.size] = p.x
                xy[2 * inView.size + 1] = p.y
            }
            inView.add(m)
            if (spacing == null || wideGroups?.representatives?.containsKey(m.mountain.id) == true) {
                positions[m.mountain.id] = p
                if (spacing != null) inViewLabels.add(m)
            }
        }
        screenCount = inView.size
        val candidates = if (headingLayout != null) inView else if (wideGroups == null) {
            PeakLayout.priorityOrder(inView, observerAltitudeM, selection.drawnIds, forwardHeading, headingUpRangeKm)
        } else if (spacing == null) {
            wideGroups.duringZoom(inView, groupScaleForZoom)
        } else {
            // 縮小中の重なり判定は代表だけで行う。省いた代表をアイコンとして復活させない。
            val kept = wideGroups.duringZoom(inViewLabels, groupScaleForZoom)
            screenCount -= inViewLabels.size - kept.size
            val labels = kept.mapTo(HashSet()) { it.mountain.id }
            for (m in kept) {
                val p = positions.getValue(m.mountain.id)
                spacing.reserve(p.x.toDouble() / density, p.y.toDouble() / density)
            }
            for ((i, m) in inView.withIndex()) {
                val id = m.mountain.id
                if (m.mountain.elevationM == null || id in positions || id in selection.labelAlpha) continue
                spacing.offer(id, xy[2 * i].toDouble() / density, xy[2 * i + 1].toDouble() / density)
            }
            selection.selectedIcons = spacing.select(PeakIconSpacing.iconLimit(rangeKm), selection.selectedIcons)
            inView.filterIndexed { i, m ->
                val id = m.mountain.id
                if (id in positions) id in labels
                else if (id in selection.selectedIcons || id in selection.labelAlpha || id in selection.iconAlpha) {
                    positions[id] = Offset(xy[2 * i], xy[2 * i + 1])
                    true
                } else false
            }
        }
        fun place(m: NearbyMountain): PlacedPeak {
            val p = positions.getValue(m.mountain.id)
            // 代表以外はアイコンだけを描く。タップ範囲も描画時にアイコンから求める。
            if (representatives != null && m.mountain.id !in representatives &&
                (headingLayout == null || m.mountain.id !in selection.labelAlpha)) {
                return PlacedPeak(m, p, null, Box(p.x, p.y, p.x, p.y))
            }
            // 山名の大きさは山ごとに一度だけ測る(画面に入る山が多いと、毎回測ると重い)。
            val elevation = m.mountain.elevationClass()
            val (label, rel) = selection.cache.labels.get(m.mountain.name, elevation) {
                measurePeakLabel(m.mountain.name, elevation, textMeasurer, styles.label)
            }
            return PlacedPeak(m, p, label, Box(p.x + rel.left, p.y + rel.top, p.x + rel.right, p.y + rel.bottom))
        }
        if (canPan && screenCount >= 300) prepared = entering.map(::place)
        candidates.map(::place)
    }
    val visibleById = visible.associateBy { it.mountain.mountain.id }
    val previous = selection.groups.takeIf { shrinkingPastLimit }
    val groups = if (representatives != null) {
        // 平行移動中も、枠外に準備した代表が入ったフレームから山名を出す。
        val ids = visibleById.keys.filterTo(LinkedHashSet()) { it in representatives }
        selection.drawnIds = ids
        ids.map { PeakGroup(visibleById.getValue(it), emptyList()) }.also { selection.groups = it }
    } else if (shift != null) {
        selection.groups.orEmpty().mapNotNull { group ->
            visibleById[group.peak.mountain.mountain.id]?.let { PeakGroup(it, group.members) }
        }
    } else if (previous != null) {
        PeakLayout.followGroups(previous, visibleById) { it.mountain.mountain.id }
    } else {
        val groups = PeakLayout.placeVisible(
            visible,
            limit = labelLimit,
            box = { it.box },
            drawnBefore = { it.mountain.mountain.id in selection.drawnIds },
            neighbors = { a, b -> PeakLayout.areNeighbors(a.mountain, b.mountain) },
            elevationM = { it.mountain.mountain.elevationM },
            margin = NEW_PEAK_MARGIN.toPx(),
            tagCount = { it.mountain.mountain.tagCount },
            mountain = { it.mountain.mountain },
        )
        selection.drawnIds = groups.mapTo(HashSet()) { it.peak.mountain.mountain.id }
        selection.groups = groups
        groups
    }

    // 山名は、出すときも外すときも [LABEL_FADE_SECONDS] かけて濃さを変える。外した山名は、薄くなりきるまでその場に描く。
    val dt = if (!selection.fading || selection.lastNanos == 0L) 1f / 60 else ((now - selection.lastNanos) / 1e9f).coerceIn(0f, 0.1f)
    selection.lastNanos = now
    val fadeStep = if (wideGroups != null) 1f else dt / LABEL_FADE_SECONDS
    for (id in selection.drawnIds) selection.labelAlpha[id] = min(1f, (selection.labelAlpha[id] ?: 0f) + fadeStep)
    val fadingOut = mutableListOf<Pair<PlacedPeak, Float>>()
    val iterator = selection.labelAlpha.entries.iterator()
    while (iterator.hasNext()) {
        val entry = iterator.next()
        if (entry.key in selection.drawnIds) continue
        val peak = visibleById[entry.key]
        val alpha = entry.value - fadeStep
        if (peak == null || alpha <= 0f) iterator.remove() else {
            entry.setValue(alpha)
            fadingOut += peak to alpha
        }
    }
    val fadingOutIds = fadingOut.mapTo(HashSet()) { it.first.mountain.mountain.id }

    // 代表の山の山名と「ほか 3 山」の場所を先に決め、まとめた山のアイコンはそこを避けて描く。
    val labelBoxes = groups.map { labelBox(it.peak, gap) }
    val othersLabels = groups.mapIndexed { i, group ->
        val peak = group.peak
        val count = headingLayout?.members?.get(peak.mountain.mountain.id)?.size
            ?: wideGroups?.otherCount(peak.mountain.mountain.id) ?: group.members.size
        if (count == 0) return@mapIndexed null
        val others = countLabel(count)
        val p = peak.position
        val top = labelBoxes[i].bottom
        val half = others.size.width / 2f
        val below = Box(min(peak.box.left, p.x - half), top, max(peak.box.right, p.x + half), top + others.size.height)
        others to below
    }
    val countBoxes = othersLabels.mapNotNull { it?.second }

    // 山名を出さない山のアイコンを描く。描くのは次の 2 つ。標高が不明な山は描かない(一覧には残る)。
    // - まとめた山(「ほか 3 山」に数えた山)。押すと、まとめた山の一覧を開く。
    // - 視界の正面(手動位置モードでは画面の中央)の山。山の多い方角から少ない方角へ向けたときに、
    //   山が急に現れたように見えないようにする。範囲の縁では、外へ行くほど薄くする。
    // 山名と重なるアイコンだけを一番薄くする。山名と件数のどちらに重なっても、タップは代表の山を優先する。
    // 濃さは [ICON_FADE_SECONDS] かけて変え、まとめた山でなくなった山や範囲を出た山も、急に消さずにだんだん薄くする。
    val focusCenter = Offset(size.width / 2, (chartTop + chartBottom) / 2)
    val focusRadius = size.width * FOCUS_RADIUS_RATIO
    if (shift == null && representatives == null) {
        val members = selection.members
        val owners = selection.owners
        members.clear()
        owners.clear()
        for (group in groups) {
            val id = group.peak.mountain.mountain.id
            members[id] = group.members.map {
                owners[it.mountain.mountain.id] = id
                it.mountain
            }
        }
    }
    val members = headingLayout?.members ?: wideGroups?.members ?: selection.members
    val owners = headingLayout?.owners ?: wideGroups?.owners ?: selection.owners
    // 手動で広域を見ているときは中央の円の外も候補にする。平行移動中は配置を保つ。
    val wide = rangeKm > 40
    val limit = PeakIconSpacing.iconLimit(rangeKm)
    if (wide && shift == null && representatives == null) {
        val spacing = PeakIconSpacing.forRange(rangeKm, size.width.toDouble() / density, size.height.toDouble() / density)!!
        for (group in groups) {
            val p = group.peak.position
            spacing.reserve(p.x.toDouble() / density, p.y.toDouble() / density)
        }
        for (peak in visible) {
            val m = peak.mountain
            val id = m.mountain.id
            val p = peak.position
            if (m.mountain.elevationM == null || id in selection.drawnIds || id in fadingOutIds) continue
            if (headingUp && id !in owners && abs(Heading.delta(headingDeg, m.bearingDeg)) >= DialGeometry.TAPE_SPAN_DEG / 2) continue
            spacing.offer(id, p.x.toDouble() / density, p.y.toDouble() / density)
        }
        selection.selectedIcons = spacing.select(limit, selection.selectedIcons)
    } else if (!wide) {
        selection.selectedIcons = emptySet()
    }
    val iconStep = dt / ICON_FADE_SECONDS
    val iconTargets = mutableListOf<PlacedPeak>()
    var fadeSlots = limit - selection.selectedIcons.size
    var iconFading = false
    for (peak in visible) {
        val m = peak.mountain
        val id = m.mountain.id
        if (m.mountain.elevationM == null) continue
        if (id in selection.drawnIds || id in fadingOutIds) {
            // 山名を出している間は山名と一緒に描く。山名を外し終えたら、アイコンだけの濃さから続ける。
            selection.iconAlpha[id] = scoreAlpha(m)
            continue
        }
        val selected = !wide || id in selection.selectedIcons
        if (!selected && (fadeSlots <= 0 || id !in selection.iconAlpha)) {
            selection.iconAlpha.remove(id)
            continue
        }
        val p = peak.position
        // 代表が枠外にあるときも、半透明の山を押すと同じ一覧を開く。
        val owner = owners[id]?.let { representatives?.get(it) ?: visibleById[it]?.mountain }
            ?: representatives?.get(id)
        val weight = if (owner != null || (wide && !headingUp)) 1f else if (headingUp) {
            ((DialGeometry.TAPE_SPAN_DEG / 2 - abs(Heading.delta(headingDeg, m.bearingDeg))) / FAN_EDGE_FADE_DEG).toFloat()
        } else {
            (focusRadius - (p - focusCenter).getDistance()) / (focusRadius * FOCUS_EDGE_FADE_RATIO)
        }.coerceIn(0f, 1f)
        val show = selected && weight > 0f
        val current = selection.iconAlpha[id] ?: 0f
        if (!show && current == 0f) continue
        val icon = PeakIcon.of(m.mountain.elevationClass())
        val halfWidth = icon.halfWidthDp.dp.toPx()
        val iconBox = Box(p.x - halfWidth, p.y - icon.heightDp.dp.toPx(), p.x + halfWidth, p.y)
        val overlap = if (show) PeakLayout.iconOverlap(iconBox, labelBoxes, countBoxes) else PeakLayout.IconOverlap.NONE
        val target = if (!show) 0f else scoreAlpha(m, overlap) * weight
        val alpha = if (current < target) min(target, current + iconStep) else max(target, current - iconStep)
        if (alpha != target) iconFading = true
        if (alpha <= 0f) {
            selection.iconAlpha.remove(id)
            continue
        }
        selection.iconAlpha[id] = alpha
        if (!selected) fadeSlots--
        drawPeakIcon(selection.cache.sprites, p, icon, alpha = alpha, shadow = false)
        if (overlap != PeakLayout.IconOverlap.NONE || target <= 0f) continue
        iconTargets += if (owner != null) {
            PlacedPeak(owner, p, peak.label, iconBox, members.getValue(owner.mountain.id))
        } else {
            PlacedPeak(m, p, peak.label, iconBox)
        }
    }
    // 画面の外へ出た山は忘れる。
    selection.iconAlpha.keys.retainAll(visibleById.keys)
    if (shift == null) {
        selection.panKey = panKey.takeIf { canPan && screenCount >= 300 }
        selection.panPeaks = if (selection.panKey == null) emptyList() else visible.filter {
            val id = it.mountain.mountain.id
            id in selection.iconAlpha || id in selection.labelAlpha
        } + prepared
    }
    selection.fading = selection.pan.moving || selection.labelAlpha.values.any { it < 1f } || iconFading

    val sideWidth = (MAP_BUTTON_MARGIN + MAP_BUTTON_SIZE).toPx()
    val sideTop = size.height - buttonsBottom - (MAP_BUTTON_SIZE * 2 + 12.dp).toPx()
    val centerTop = size.height - buttonsBottom - modeHeight
    fun bottomAlpha(bounds: Box): Float {
        if (headingUp) return 1f
        return PeakLayout.bottomAlpha(
            left = (bounds.left / density).toDouble(), right = ((size.width - bounds.right) / density).toDouble(),
            sideWidth = (sideWidth / density).toDouble(),
            aboveSide = ((sideTop - bounds.bottom) / density).toDouble(),
            aboveCenter = ((centerTop - bounds.bottom) / density).toDouble(),
        ).toFloat()
    }

    // 山名を外した山は、アイコンをアイコンだけの濃さへ、山名を透明へ近づけながら描く。
    for ((peak, fade) in fadingOut) {
        val alpha = fade * bottomAlpha(peak.box)
        val icon = PeakIcon.of(peak.mountain.mountain.elevationClass())
        drawPeakIcon(selection.cache.sprites, peak.position, icon, alpha = labeledIconAlpha(scoreAlpha(peak.mountain), alpha), shadow = false)
        drawNameChip(peak, gap, icon.color, alpha)
    }
    val reps = groups.mapIndexedNotNull { i, group ->
        val peak = group.peak
        val p = peak.position
        val icon = PeakIcon.of(peak.mountain.mountain.elevationClass())
        val edge = bottomAlpha(othersLabels[i]?.second ?: peak.box)
        val alpha = (selection.labelAlpha[peak.mountain.mountain.id] ?: 1f) * edge
        drawPeakIcon(selection.cache.sprites, p, icon, alpha = labeledIconAlpha(scoreAlpha(peak.mountain), alpha), shadow = alpha >= 1f)
        // 下端で山名が消えたら、残る半透明のアイコンにもタップ範囲を付けない。
        val below = othersLabels[i]?.second
        val box = if (below == null) peak.box else Box(below.left, peak.box.top, below.right, below.bottom)
        if (!PeakLayout.labelTarget(view, box, alpha)) return@mapIndexedNotNull null
        drawNameChip(peak, gap, icon.color, alpha)
        othersLabels[i]?.let { (others, below) ->
            val topLeft = Offset(p.x - others.size.width / 2f, below.top)
            if (othersPanel) {
                // 下地は文字の幅より少し広げ、山名の札に重ならないよう高さは文字のままにする。
                val padX = 4.dp.toPx()
                val height = others.size.height.toFloat()
                drawRoundRect(Color.White.copy(alpha = MAP_PANEL_ALPHA * alpha), topLeft = topLeft - Offset(padX, 0f),
                    size = Size(others.size.width + padX * 2, height), cornerRadius = CornerRadius(height / 2))
            }
            drawText(others, topLeft = topLeft, alpha = alpha)
        }
        PlacedPeak(peak.mountain, p, peak.label, box, members.getValue(peak.mountain.mountain.id))
    }
    return reps + iconTargets
}

/** 山名を出す山のアイコンの濃さ。山名の濃さ([labelAlpha])に合わせて、アイコンだけの濃さ([base])から 1 へ近づける。 */
private fun labeledIconAlpha(base: Float, labelAlpha: Float): Float = base + (1f - base) * labelAlpha

/** 山名を出し入れするときに、濃さを変える時間(秒)。 */
private const val LABEL_FADE_SECONDS = 0.25f

/** 山名を出さない山のアイコンの濃さを、0 から 1 まで変えるのにかける時間(秒)。 */
private const val ICON_FADE_SECONDS = 0.5f

/** ヘディングアップで、視野の扇の端からこの角度(°)の内側まで、アイコンをだんだん薄くする。 */
private const val FAN_EDGE_FADE_DEG = 8.0

/** 手動位置モードで、画面の中央の円の縁から半径のこの割合の内側まで、アイコンをだんだん薄くする。 */
private const val FOCUS_EDGE_FADE_RATIO = 0.2f

private fun Density.measurePeakLabel(
    name: String, elevation: ElevationClass, measurer: TextMeasurer, style: TextStyle,
): Pair<TextLayoutResult, Box> {
    val icon = PeakIcon.of(elevation)
    val label = measurer.measure(name, style)
    val half = max(icon.halfWidthDp.dp.toPx(), label.size.width / 2f + LABEL_PAD_X.toPx())
    return label to Box(-half, -icon.heightDp.dp.toPx(), half, 2.dp.toPx() + label.size.height + LABEL_PAD_Y.toPx() * 2)
}

/** 山名の札の範囲。 */
private fun DrawScope.labelBox(peak: PlacedPeak, gap: Float): Box = peak.labelBox(gap, LABEL_PAD_X.toPx(), LABEL_PAD_Y.toPx())

private fun PlacedPeak.labelBox(gap: Float, padX: Float, padY: Float): Box {
    val label = requireNotNull(label)
    val half = label.size.width / 2f + padX
    return Box(position.x - half, position.y + gap, position.x + half, position.y + gap + label.size.height + padY * 2)
}

/** 山名の札の、文字の周りの余白。 */
private val LABEL_PAD_X = 7.dp
private val LABEL_PAD_Y = 2.dp

/** 山名を白い札に載せ、札の縁をアイコンと同じ標高の色([edge])にする。どの山が高いかがひと目で分かるようにする。 */
private fun DrawScope.drawNameChip(peak: PlacedPeak, gap: Float, edge: Color, alpha: Float = 1f) {
    val box = labelBox(peak, gap)
    val chip = Size(box.right - box.left, box.bottom - box.top)
    val radius = CornerRadius(chip.height / 2)
    drawRoundRect(ShadowColor, Offset(box.left, box.top + 1.dp.toPx()), chip, radius, alpha = alpha)
    drawRoundRect(Color.White, Offset(box.left, box.top), chip, radius, alpha = alpha)
    val border = 2.dp.toPx()
    drawRoundRect(
        edge,
        Offset(box.left + border / 2, box.top + border / 2),
        Size(chip.width - border, chip.height - border),
        CornerRadius((chip.height - border) / 2),
        style = Stroke(width = border),
        alpha = alpha,
    )
    val label = requireNotNull(peak.label)
    drawText(label, topLeft = Offset(peak.position.x - label.size.width / 2f, box.top + LABEL_PAD_Y.toPx()), alpha = alpha)
}

/** 手動位置モードで、山名を出さない山もアイコンで描く画面の中央の円の半径(画面の幅に対する比)。 */
private const val FOCUS_RADIUS_RATIO = 0.5f

/**
 * 標高の区分ごとの山アイコン。形は同じ丸みのある山で、色と大きさを変え、2000m 以上には頂に雪を載せる。
 * 色だけに頼らず、高さと雪の有無でも区別できるようにする。底辺の中点が山の位置に来る。
 */
internal enum class PeakIcon(val halfWidthDp: Float, val heightDp: Float, val color: Color, val shade: Color, val snow: Boolean) {
    /** 1000m 未満(標高不明を含む): 緑の低い山。 */
    LOW(halfWidthDp = 11f, heightDp = 13f, color = Color(0xFF3DBB5C), shade = Color(0xFF23853B), snow = false),

    /** 1000m 以上 2000m 未満: 橙の山。 */
    MIDDLE(halfWidthDp = 13f, heightDp = 19f, color = Color(0xFFF39A2B), shade = Color(0xFFC46A0C), snow = false),

    /** 2000m 以上: 紫の高い山に雪。 */
    HIGH(halfWidthDp = 15f, heightDp = 25f, color = Color(0xFF8E6CD8), shade = Color(0xFF5B3FA8), snow = true),
    ;

    companion object {
        val MAX_HEIGHT_DP = entries.maxOf { it.heightDp }
        val MAX_HALF_WIDTH_DP = entries.maxOf { it.halfWidthDp }

        fun of(cls: ElevationClass): PeakIcon = when (cls) {
            ElevationClass.LOW -> LOW
            ElevationClass.MIDDLE -> MIDDLE
            ElevationClass.HIGH -> HIGH
        }
    }
}

/**
 * 山アイコンを [p](底辺の中点)に描く。[sprites] に覚えた画像を、濃さ([alpha])を変えて貼る。
 * 1 画面に数百のアイコンを描くことがあるので、毎回形を作って描くより軽くする。
 * 位置は画素にそろえて貼り、画像がにじまないようにする。
 */
private fun DrawScope.drawPeakIcon(sprites: PeakIconSprites, p: Offset, icon: PeakIcon, alpha: Float = 1f, shadow: Boolean = true) {
    val sprite = sprites.get(this, icon, shadow)
    drawImage(
        sprite.image,
        dstOffset = IntOffset(p.x.roundToInt() - sprite.anchor.x, p.y.roundToInt() - sprite.anchor.y),
        dstSize = IntSize(sprite.image.width, sprite.image.height),
        alpha = alpha,
    )
}

/**
 * 山アイコンの画像。標高の区分と影の有無ごとに一度だけ描いて覚え、画面の画素の細かさが変わったら描き直す。
 * 画像にしておくと、薄く描いたときもアイコン全体が一様に薄くなる(縁や斜面が本体から透けない)。
 */
internal class PeakIconSprites {
    class Sprite(val image: ImageBitmap, val anchor: IntOffset)

    private var density = 0f
    private val sprites = HashMap<Pair<PeakIcon, Boolean>, Sprite>()

    fun get(scope: DrawScope, icon: PeakIcon, shadow: Boolean): Sprite {
        if (scope.density != density) {
            sprites.clear()
            density = scope.density
        }
        return sprites.getOrPut(icon to shadow) {
            with(scope) {
                // 白い縁と影がはみ出す分の余白をとる。山の頂は高さの 1.07 倍まで膨らむ。
                val pad = 3.dp.toPx()
                val halfWidth = icon.halfWidthDp.dp.toPx()
                val height = icon.heightDp.dp.toPx()
                val anchor = IntOffset((pad + halfWidth).roundToInt(), (pad + height * 1.1f).roundToInt())
                val image = ImageBitmap((anchor.x * 2), (anchor.y + pad + 1.5.dp.toPx()).roundToInt())
                CanvasDrawScope().draw(
                    Density(scope.density, scope.fontScale), LayoutDirection.Ltr, GraphicsCanvas(image),
                    Size(image.width.toFloat(), image.height.toFloat()),
                ) {
                    drawPeakIconShape(Offset(anchor.x.toFloat(), anchor.y.toFloat()), icon, shadow)
                }
                Sprite(image, anchor)
            }
        }
    }
}

/**
 * 山アイコンの形を描く。白い縁と影で地面の色から浮かせ、右の斜面を少し暗くして立体に見せる。
 * 形の点は、底辺の中点を原点に、横は半幅、縦は高さを 1 とした割合で決める(iOS と同じ)。
 */
private fun DrawScope.drawPeakIconShape(p: Offset, icon: PeakIcon, shadow: Boolean, alpha: Float = 1f) {
    val w = icon.halfWidthDp.dp.toPx()
    val h = icon.heightDp.dp.toPx()
    fun x(f: Float) = p.x + f * w
    fun y(f: Float) = p.y - f * h
    val body = Path().apply {
        moveTo(x(-1f), y(0f))
        quadraticTo(x(-0.615f), y(0.419f), x(-0.154f), y(0.93f))
        quadraticTo(x(0f), y(1.07f), x(0.154f), y(0.93f))
        quadraticTo(x(0.615f), y(0.419f), x(1f), y(0f))
        close()
    }
    if (shadow) translate(top = 1.5.dp.toPx()) { drawPath(body, ShadowColor, alpha = alpha) }
    drawPath(body, Color.White, alpha = alpha, style = Stroke(width = 2.5.dp.toPx(), join = StrokeJoin.Round))
    drawPath(body, icon.color, alpha = alpha)
    val slope = Path().apply {
        moveTo(x(0.077f), y(0.884f))
        quadraticTo(x(0.462f), y(0.465f), x(0.769f), y(0.093f))
        lineTo(x(0.231f), y(0.093f))
        close()
    }
    drawPath(slope, icon.shade, alpha = 0.35f * alpha)
    if (icon.snow) {
        val snow = Path().apply {
            moveTo(x(-0.423f), y(0.605f))
            quadraticTo(x(-0.154f), y(0.977f), x(0f), y(1f))
            quadraticTo(x(0.154f), y(0.977f), x(0.423f), y(0.605f))
            lineTo(x(0.192f), y(0.512f))
            lineTo(x(0f), y(0.628f))
            lineTo(x(-0.192f), y(0.512f))
            close()
        }
        drawPath(snow, Color.White, alpha = alpha)
    }
}

/** [points] を順に結んで閉じた多角形。Offset は value class で vararg にできないため List で受ける。 */
private fun polygon(points: List<Offset>): Path = Path().apply {
    moveTo(points[0].x, points[0].y)
    for (p in points.drop(1)) lineTo(p.x, p.y)
    close()
}

/**
 * 現在地がほぼ山頂のとき(検索位置モードでは選んだ山頂)に双眼鏡の代わりに描く、頂上に赤い旗を立てた灰色の三角の山と山名。
 * 方位盤の山アイコンと見分けられる形にし、双眼鏡と同じ白い丸の中に置いて、同じ視野の扇形を前方へ描く。
 * 山名は右側に白い下地付きで置く(下は画面の端、上は方位盤のため)。タップの当たり判定用の範囲を返す。
 * [point] のときは、山頂アイコンの代わりにポイント([drawObserverPoint])を描き、山名をそのすぐ右に置く。
 * [searched](検索位置モード)のときは、白い丸の代わりに左上の札と同じ木の色の丸([drawSearchedDisc])に描き、
 * 山名は札にあるので出さない。現在地の山頂と見分けられ、札の山だと分かる。
 */
private fun DrawScope.drawSummit(
    center: Offset,
    summit: NearbyMountain,
    textMeasurer: TextMeasurer,
    styles: DialTextStyles,
    observerRotation: Float,
    coneAlpha: Float,
    searched: Boolean,
    point: Boolean,
): PlacedPeak {
    val showLabel = !searched
    val u = 1.dp.toPx()
    val label = textMeasurer.measure(summit.mountain.name, styles.label)
    if (point) {
        val dot = drawObserverPoint(center, observerRotation, coneAlpha)
        // 山名の白い下地とポイントの白い丸がつながって見えないよう、間に地面の色が 4dp ほど見える位置に置く。
        return placeSummitLabel(summit, center, label, dot, labelLeft = center.x + (POINT_RADIUS_DP + 9f) * u, labelCenterY = center.y, showLabel)
    }

    if (coneAlpha > 0f) rotate(observerRotation, pivot = center) { drawViewCone(Offset(center.x, center.y - 10f * u), coneAlpha) }
    if (searched) drawSearchedDisc(center) else drawObserverDisc(center)
    drawSummitMark(center)

    // 白い丸の範囲。山名を出さないときは、これがタップの当たり判定になる。
    val disc = Box(left = center.x - 23f * u, top = center.y - 24f * u, right = center.x + 23f * u, bottom = center.y + 22f * u)
    return placeSummitLabel(summit, center, label, disc, labelLeft = center.x + 30f * u, labelCenterY = center.y - 1f * u, showLabel)
}

/** 白い丸の真ん中に、灰色の三角の山と、頂上に立てた赤い旗を描く。 */
private fun DrawScope.drawSummitMark(center: Offset) {
    val u = 1.dp.toPx()
    fun at(x: Float, y: Float) = Offset(center.x + x * u, center.y + y * u)
    drawPath(polygon(listOf(at(-15f, 12f), at(0f, -8f), at(15f, 12f))), SummitRock)
    drawLine(FlagPole, at(1f, -19f), at(1f, -7f), strokeWidth = 2f * u, cap = StrokeCap.Round)
    drawPath(polygon(listOf(at(1f, -19f), at(10f, -15.5f), at(1f, -12f))), NorthRed)
}

/**
 * 眺望の画面の下部に出す、眺望の地点の印。方位盤の現在地の印(双眼鏡かポイント)を、白い丸の代わりに
 * 左上から光の当たった白い球に載せ、地面に落ちる影を添えて立体的に描く。大きさは方位盤と同じ。
 */
internal fun DrawScope.drawGroundMarker(center: Offset, style: ObserverStyle) {
    val u = 1.dp.toPx()
    val radius = (if (style == ObserverStyle.POINT) POINT_RADIUS_DP else 23f) * u
    // 地面に落ちる影。球の真下に、横長の楕円でぼかして描く。
    val shadowCenter = Offset(center.x, center.y + radius * 0.95f)
    drawOval(
        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent), center = shadowCenter, radius = radius * 1.1f),
        topLeft = Offset(shadowCenter.x - radius * 1.1f, shadowCenter.y - radius * 0.35f),
        size = Size(radius * 2.2f, radius * 0.7f),
    )
    // 左上から光が当たった球。明るい点から右下の縁へかげらせる。
    drawCircle(
        Brush.radialGradient(
            0f to Color.White,
            0.55f to SphereMid,
            1f to SphereEdge,
            center = Offset(center.x - radius * 0.35f, center.y - radius * 0.4f),
            radius = radius * 1.45f,
        ),
        radius = radius,
        center = center,
    )
    drawCircle(SphereRim, radius = radius - 0.5f * u, center = center, style = Stroke(width = 1f * u))
    if (style == ObserverStyle.POINT) {
        drawCircle(ObserverDot, radius = radius * 22f / 46f, center = center)
    } else {
        drawBinoculars(Offset(center.x, center.y + 1f * u), coneAlpha = 0f, disc = false)
    }
}

/** 眺望の地点の印の球の、中ほどと縁の色。 */
private val SphereMid = Color(0xFFE6EAED)
private val SphereEdge = Color(0xFFAEB6BD)
private val SphereRim = Color(0x33000000)

/**
 * 現在地の山頂の山名を、[labelLeft] から白い下地付きで描き、[icon] と山名を合わせた範囲を返す。
 * 山名を出さないときは [icon] だけをタップの当たり判定にする。
 */
private fun DrawScope.placeSummitLabel(
    summit: NearbyMountain,
    center: Offset,
    label: TextLayoutResult,
    icon: Box,
    labelLeft: Float,
    labelCenterY: Float,
    showLabel: Boolean,
): PlacedPeak {
    if (!showLabel) return PlacedPeak(summit, center, label, icon)
    val u = 1.dp.toPx()
    val padX = 5f * u
    val padY = 2f * u
    val labelTop = labelCenterY - label.size.height / 2f
    drawRoundRect(
        Color.White.copy(alpha = 0.85f),
        topLeft = Offset(labelLeft - padX, labelTop - padY),
        size = Size(label.size.width + padX * 2, label.size.height + padY * 2),
        cornerRadius = CornerRadius(4f * u),
    )
    drawText(label, topLeft = Offset(labelLeft, labelTop))

    val box = Box(
        left = icon.left,
        top = min(icon.top, labelTop - padY),
        right = labelLeft + label.size.width + padX,
        bottom = max(icon.bottom, labelTop + label.size.height + padY),
    )
    return PlacedPeak(summit, center, label, box)
}

/**
 * 向いている方位(画面の上)を示す視野。[apex] から前方へ扇形に広がり、遠くほど薄くなる。
 * 双眼鏡と山頂アイコンとポイントで共通に使う。
 */
private fun DrawScope.drawViewCone(apex: Offset, alpha: Float) {
    val reach = 70.dp.toPx()
    val halfAngle = 22f
    drawArc(
        brush = Brush.radialGradient(
            colors = listOf(LensBlue.copy(alpha = 0.35f * alpha), LensBlue.copy(alpha = 0f)),
            center = apex,
            radius = reach,
        ),
        startAngle = -90f - halfAngle,
        sweepAngle = halfAngle * 2,
        useCenter = true,
        topLeft = Offset(apex.x - reach, apex.y - reach),
        size = Size(reach * 2, reach * 2),
    )
}

/**
 * ヘディングアップで、上部の方位目盛りと同じ幅([TAPE_SPAN_DEG])の視野。[apex] から画面の外まで扇を広げ、
 * 縁を橙色の線にして、扇の外側をうっすら暗くする。山や同心円より下に描き、山名を隠さない。
 */
private fun DrawScope.drawViewFan(apex: Offset, alpha: Float) {
    val reach = hypot(size.width, size.height) * 2
    val half = Math.toRadians(TAPE_SPAN_DEG / 2).toFloat()
    val left = apex + Offset(-reach * kotlin.math.sin(half), -reach * kotlin.math.cos(half))
    val right = apex + Offset(reach * kotlin.math.sin(half), -reach * kotlin.math.cos(half))
    val outside = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(apex.x - reach, apex.y - reach, apex.x + reach, apex.y + reach))
        addPath(polygon(listOf(apex, left, right)))
    }
    drawPath(outside, FanShade.copy(alpha = 0.12f * alpha))
    val edge = Path().apply {
        moveTo(left.x, left.y)
        lineTo(apex.x, apex.y)
        lineTo(right.x, right.y)
    }
    drawPath(edge, FanEdge.copy(alpha = alpha), style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
}

/**
 * 現在地を表す双眼鏡。対物レンズを上(向いている方位)に向け、前方へ広がる視野を薄く描いて
 * 「前を覗いている」ように見せる。同心円や山と重なっても埋もれないよう、白い丸の上に置く。
 * タップの当たり判定用に、白い丸まで含めた範囲を返す。
 */
private fun DrawScope.drawBinoculars(center: Offset, coneAlpha: Float, disc: Boolean = true): Box {
    val u = 1.dp.toPx()

    /** 中心からのずれ(dp)で矩形を描く。[grow] だけ四方に広げる。 */
    fun part(x: Float, top: Float, width: Float, bottom: Float, corner: Float, color: Color, grow: Float = 0f) {
        drawRoundRect(
            color,
            topLeft = Offset(center.x + (x - width / 2 - grow) * u, center.y + (top - grow) * u),
            size = Size((width + grow * 2) * u, (bottom - top + grow * 2) * u),
            cornerRadius = CornerRadius((corner + grow) * u),
        )
    }

    fun body(color: Color, grow: Float) {
        for (side in listOf(-1f, 1f)) {
            val x = side * 10f
            part(x, top = -13f, width = 15f, bottom = 3f, corner = 5f, color = color, grow = grow) // 対物部
            part(x, top = 1f, width = 9f, bottom = 12f, corner = 3f, color = color, grow = grow) // 接眼部
        }
        part(0f, top = -1f, width = 8f, bottom = 6f, corner = 2f, color = color, grow = grow) // ブリッジ
    }

    if (coneAlpha > 0f) drawViewCone(Offset(center.x, center.y - 10f * u), coneAlpha)
    if (disc) drawObserverDisc(center)
    body(Color.White, grow = 2f)
    body(BinocularBody, grow = 0f)
    drawCircle(BinocularHinge, radius = 3f * u, center = Offset(center.x, center.y + 2.5f * u))
    for (side in listOf(-1f, 1f)) {
        // 前を向いたレンズ面を斜め後ろから見た楕円。
        val lens = Offset(center.x + side * 10f * u, center.y - 10.5f * u)
        drawOval(LensBlue, topLeft = lens - Offset(5.5f * u, 2.5f * u), size = Size(11f * u, 5f * u))
        drawOval(
            Color.White.copy(alpha = 0.8f),
            topLeft = lens + Offset(-3.5f * u, -1.5f * u),
            size = Size(3f * u, 1.4f * u),
        )
    }
    return Box(left = center.x - 23f * u, top = center.y - 24f * u, right = center.x + 23f * u, bottom = center.y + 22f * u)
}

/**
 * 現在地を表す小さなポイント。アプリアイコンの現在地と同じく、影付きの白い丸に濃い点を描く。
 * 双眼鏡より小さく、近くの山の山名を隠しにくい。向いている方位は、双眼鏡と同じ視野の扇で示す。
 * タップの当たり判定用に、白い丸より少し広い範囲を返す(小さくて押しにくいため)。
 */
private fun DrawScope.drawObserverPoint(center: Offset, observerRotation: Float, coneAlpha: Float): Box {
    val u = 1.dp.toPx()
    // 視野の扇だけを端末を向けている方向へ回す。影は回さず、いつも下に落とす。
    if (coneAlpha > 0f) rotate(observerRotation, pivot = center) { drawViewCone(center, coneAlpha) }
    drawCircle(ShadowColor, radius = POINT_RADIUS_DP * u, center = center + Offset(0f, 1.5f * u))
    drawCircle(Color.White, radius = POINT_RADIUS_DP * u, center = center)
    // 白い丸と点の大きさの比は、アプリアイコン(46 と 22)に合わせる。
    drawCircle(ObserverDot, radius = POINT_RADIUS_DP * 22f / 46f * u, center = center)
    val hit = (POINT_RADIUS_DP + 6f) * u
    return Box(left = center.x - hit, top = center.y - hit, right = center.x + hit, bottom = center.y + hit)
}

/** 現在地のポイントの白い丸の半径(dp)。 */
private const val POINT_RADIUS_DP = 8f

/** 双眼鏡と山頂アイコンを載せる、影付きの白い丸。帯や円の上でも現在地が目立つようにする。 */
private fun DrawScope.drawObserverDisc(center: Offset) {
    val u = 1.dp.toPx()
    val disc = Offset(center.x, center.y - 1f * u)
    drawCircle(ShadowColor, radius = 23f * u, center = disc + Offset(0f, 1.5f * u))
    drawCircle(Color.White, radius = 23f * u, center = disc)
}

/**
 * 検索位置モードで選んだ山頂のアイコンを載せる、影付きの木の色の丸。左上の札と同じ明るい木の色に、札の縁と同じ茶色の縁を付ける。
 * 大きさは [drawObserverDisc] と同じにし、タップの当たり判定も変えない。
 */
private fun DrawScope.drawSearchedDisc(center: Offset) {
    val u = 1.dp.toPx()
    val disc = Offset(center.x, center.y - 1f * u)
    val radius = 23f * u
    drawCircle(ShadowColor, radius = radius, center = disc + Offset(0f, 1.5f * u))
    drawCircle(
        Brush.verticalGradient(listOf(WoodLight, WoodDark), startY = disc.y - radius, endY = disc.y + radius),
        radius = radius,
        center = disc,
    )
    val border = 2f * u
    drawCircle(WoodEdge, radius = radius - border / 2, center = disc, style = Stroke(width = border))
}

/**
 * 画面上部の方位目盛り。向いている方位が中央に来る。画面の幅に方位 [spanDeg] 度を入れる(眺望ではピンチで変わる)。
 * 幅が 30° 以下のときは、1° ごとに線を引き、10° ごとに数字を出す。
 */
internal fun DrawScope.drawTape(
    headingDeg: Double,
    tapeHeight: Float,
    textMeasurer: TextMeasurer,
    spanDeg: Double = TAPE_SPAN_DEG,
    /** 暗い空(眺望の夜)の上に描く。帯を暗く、線と文字を明るくする。 */
    dark: Boolean = false,
) {
    val panel = if (dark) TapePanelDark else Color.White
    val inkColor = if (dark) TapeInkDark else TapeInk
    val subtle = if (dark) TapeSubtleDark else TapeSubtle
    val north = if (dark) NorthRedDark else NorthRed
    val center = size.width / 2
    val half = spanDeg / 2
    val stepDeg = DialGeometry.tapeStepDeg(spanDeg)
    val fine = stepDeg == 1
    val baseline = 1.5.dp.toPx()
    // 帯は中央ほど明るく、左右の端で背景に溶かす。帯の両端は視野の扇の縁と同じ方位なので、下端の線も扇の縁と同じ橙色にする。
    // 上端も山並みに溶かし、ヘッダーとの境目に筋を作らない。横のぼかしに縦のぼかしを重ねるため、別の層に描いて上側を削る。
    val band = Size(size.width, tapeHeight)
    drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, band), Paint()) }
    drawRect(
        Brush.horizontalGradient(listOf(panel.copy(alpha = 0f), panel.copy(alpha = 0.55f), panel.copy(alpha = 0f))),
        size = band,
    )
    drawRect(
        Brush.verticalGradient(
            0f to Color.Transparent,
            HeaderScenery.TAPE_BAND_FADE_FRACTION.toFloat() to Color.Black,
            startY = 0f,
            endY = tapeHeight,
        ),
        size = band,
        blendMode = BlendMode.DstIn,
    )
    drawIntoCanvas { it.restore() }
    drawRect(
        Brush.horizontalGradient(listOf(FanEdge.copy(alpha = 0f), FanEdge, FanEdge.copy(alpha = 0f))),
        topLeft = Offset(0f, tapeHeight - baseline),
        size = Size(size.width, baseline),
    )
    val labelBottom = tapeHeight - baseline - TAPE_MAJOR_TICK_DP.dp.toPx()
    for (tick in DialGeometry.tapeTicks(headingDeg, spanDeg, stepDeg)) {
        val x = center + (tick.offsetDeg / spanDeg * size.width).toFloat()
        // 線と数字は端へ行くほど少し薄くして、中央の方位に目が行くようにする。東西南北の文字は薄くしない。
        val edge = (kotlin.math.abs(tick.offsetDeg) / half).toFloat().coerceAtMost(1f)
        val ink = inkColor.copy(alpha = 1f - 0.4f * edge * edge)
        val major = tick.angleDeg % (if (fine) 5 else 10) == 0
        val length = (if (major) TAPE_MAJOR_TICK_DP else TAPE_MINOR_TICK_DP).dp.toPx()
        drawLine(
            ink,
            Offset(x, tapeHeight - baseline),
            Offset(x, tapeHeight - baseline - length),
            strokeWidth = (if (major) 2.5f else 1.5f).dp.toPx(),
            cap = StrokeCap.Round,
        )
        val cardinal = DialGeometry.cardinalLabel(tick.angleDeg)
        val style = when {
            cardinal != null -> TextStyle(
                color = if (cardinal == "N") north else inkColor,
                fontSize = if (cardinal.length == 1) 20.sp else 14.sp,
                fontWeight = FontWeight.Bold,
            )
            tick.angleDeg % (if (fine) 10 else 30) == 0 -> TextStyle(color = subtle.copy(alpha = ink.alpha), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            else -> null
        } ?: continue
        val label = textMeasurer.measure(cardinal ?: tick.angleDeg.toString(), style)
        drawText(label, topLeft = Offset(x - label.size.width / 2f, (labelBottom - label.size.height) / 2 + 1.dp.toPx()))
    }
}

/** 目盛りの中央を指す赤い印と、その下の淡い白の札に「北東 45°　標高 312m」(標高は分かるときだけ)。 */
internal fun DrawScope.drawReadout(
    headingDeg: Double,
    altitudeM: Double?,
    tapeHeight: Float,
    textMeasurer: TextMeasurer,
    styles: DialTextStyles,
    texts: DialTexts,
    /** 札の白の濃さ。地図を背景に描いているときは濃くする([MAP_PANEL_ALPHA])。 */
    panelAlpha: Float = 0.5f,
    /** 暗い空(眺望の夜)の上に描く。札を暗く、文字を明るくする。 */
    dark: Boolean = false,
) {
    val center = size.width / 2
    val caret = 5.dp.toPx()
    drawPath(
        polygon(
            listOf(
                Offset(center, tapeHeight - 2 * caret),
                Offset(center + caret, tapeHeight),
                Offset(center - caret, tapeHeight),
            ),
        ),
        if (dark) NorthRedDark else NorthRed,
    )
    val (direction, altitude) = texts.readoutParts(headingDeg, altitudeM)
    val text = androidx.compose.ui.text.buildAnnotatedString {
        append(direction)
        if (altitude.isNotEmpty()) {
            pushStyle(androidx.compose.ui.text.SpanStyle(color = if (dark) TapeSubtleDark else TapeSubtle))
            append(altitude)
            pop()
        }
    }
    val label = textMeasurer.measure(text, styles.readout.copy(color = if (dark) TapeInkDark else TapeInk))
    val padX = 12.dp.toPx()
    val padY = 3.dp.toPx()
    val pill = Size(label.size.width + padX * 2, label.size.height + padY * 2)
    val topLeft = Offset(center - pill.width / 2, tapeHeight + 4.dp.toPx())
    val radius = CornerRadius(pill.height / 2)
    // 札は目盛りの帯と同じくらいの淡い白にして、帯より目立たせない。同心円と重なっても文字が読める程度の濃さは残す。
    drawRoundRect((if (dark) TapePanelDark else Color.White).copy(alpha = panelAlpha), topLeft, pill, radius)
    drawText(label, topLeft = topLeft + Offset(padX, padY))
}

/** 16 方位の名前の文字列リソース。[Heading.directionIndex] の番号の順(北から時計回り)。 */
private val DIRECTION_NAMES = listOf(
    R.string.direction_n, R.string.direction_nne, R.string.direction_ne, R.string.direction_ene,
    R.string.direction_e, R.string.direction_ese, R.string.direction_se, R.string.direction_sse,
    R.string.direction_s, R.string.direction_ssw, R.string.direction_sw, R.string.direction_wsw,
    R.string.direction_w, R.string.direction_wnw, R.string.direction_nw, R.string.direction_nnw,
)

/** 方位盤に描く文言。描画(DrawScope)の中では stringResource を呼べないので、先に文字列リソースから読んでおく。 */
internal class DialTexts(
    private val directionNames: List<String>,
    /** 「ほか %1$d 山」。 */
    private val othersFormat: String,
    /** 「　標高 %1$,dm」。 */
    private val altitudeFormat: String,
) {
    /** 16 方位の名前(北、北北東、…)。 */
    fun direction(headingDeg: Double): String = directionNames[Heading.directionIndex(headingDeg)]

    /** 重なって山名を省いた山の数を、代表の山の山名の下に添える文言。「ほか 3 山」。 */
    fun others(count: Int): String = String.format(othersFormat, count)

    /** 方位(「北東 45°」)と標高(「　標高 312m」、分からなければ空)に分けたもの。 */
    fun readoutParts(headingDeg: Double, altitudeM: Double?): Pair<String, String> {
        val deg = headingDeg.roundToInt() % 360
        val altitude = altitudeM?.let { String.format(altitudeFormat, Math.round(it)) } ?: ""
        return "${direction(headingDeg)} $deg°" to altitude
    }
}

@Composable
internal fun rememberDialTexts(): DialTexts {
    val names = DIRECTION_NAMES.map { stringResource(it) }
    val others = stringResource(R.string.dial_others)
    val altitude = stringResource(R.string.dial_altitude)
    return remember(names, others, altitude) { DialTexts(names, others, altitude) }
}

@Preview(widthDp = 320, heightDp = 560)
@Composable
private fun DialCanvasPreview() {
    fun peak(name: String, ele: Double, km: Double, bearing: Double) =
        NearbyMountain(Mountain(name, name, 0.0, 0.0, ele), km, bearing)
    DialCanvas(
        headingDeg = 0.0,
        mountains = listOf(
            // プレビュー用の仮の山名なので、文字列リソースにしない。
            peak("□□山", 1212.0, 8.0, 20.0), // 文言チェック対象外
            peak("○○山", 560.0, 12.5, -18.0), // 文言チェック対象外
            peak("○×山", 122.0, 3.5, -20.0), // 文言チェック対象外
            peak("△△岳", 2456.0, 15.0, 5.0), // 文言チェック対象外
        ),
        rangeKm = DialGeometry.DEFAULT_RANGE_KM,
        modifier = Modifier.fillMaxSize().background(DialGround),
    )
}

internal data class PanoramaBearing(val origin: MapCenter, val aim: PanoramaAim, val distanceKm: Double)

/** 眺望で見ていた方角を山名の下に扇形で示す。 */
private fun DrawScope.drawPanoramaBearing(aim: PanoramaAim, apex: Offset, heading: Double, radius: Float) {
    if (radius <= 0f) return
    val fan = Color(0xFFF28C00)
    val gradient = Brush.radialGradient(
        0f to fan.copy(alpha = 0.4f),
        0.55f to fan.copy(alpha = 0.26f),
        1f to fan.copy(alpha = 0f),
        center = apex, radius = radius,
    )
    drawArc(gradient, PanGeometry.fanStartDeg(aim, heading).toFloat(), aim.fovDeg.toFloat(), true,
        apex - Offset(radius, radius), Size(2 * radius, 2 * radius))
}
