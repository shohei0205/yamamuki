// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.em
import androidx.compose.foundation.Canvas
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.shohei0205.yamamuki.settings.ObserverStyle
import io.github.shohei0205.yamamuki.settings.PinchMode
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import io.github.shohei0205.yamamuki.core.MapCenter
import io.github.shohei0205.yamamuki.core.MapCoverage
import io.github.shohei0205.yamamuki.core.PanoramaAim
import io.github.shohei0205.yamamuki.core.PanoramaFrame
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.displayTags
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.shohei0205.yamamuki.YamamukiApp
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.ads.AdBanner
import io.github.shohei0205.yamamuki.core.DialGeometry
import io.github.shohei0205.yamamuki.core.GeoMath
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceKind
import io.github.shohei0205.yamamuki.settings.AppSettings
import io.github.shohei0205.yamamuki.core.Heading
import io.github.shohei0205.yamamuki.core.PanGeometry
import io.github.shohei0205.yamamuki.core.PinchLock
import io.github.shohei0205.yamamuki.core.PinchStep
import io.github.shohei0205.yamamuki.core.PinchVelocity
import io.github.shohei0205.yamamuki.core.PlanOffset
import io.github.shohei0205.yamamuki.core.SwipeVelocity
import io.github.shohei0205.yamamuki.core.HeadingFilter
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.NearbyMountain
import io.github.shohei0205.yamamuki.core.PeakCoverage
import io.github.shohei0205.yamamuki.core.PeakDataset
import io.github.shohei0205.yamamuki.core.PeakGroupList
import io.github.shohei0205.yamamuki.core.PeakManifest
import io.github.shohei0205.yamamuki.core.byteSizeText
import io.github.shohei0205.yamamuki.core.degreeText
import io.github.shohei0205.yamamuki.core.distanceText
import io.github.shohei0205.yamamuki.core.elevationText
import io.github.shohei0205.yamamuki.sensor.gpsAltitude
import io.github.shohei0205.yamamuki.sensor.headingAccuracyLowUpdates
import io.github.shohei0205.yamamuki.sensor.isOnWifi
import io.github.shohei0205.yamamuki.sensor.locationUpdates
import io.github.shohei0205.yamamuki.sensor.magneticHeadingUpdates
import io.github.shohei0205.yamamuki.sensor.wifiUpdates
import kotlin.math.abs
import android.view.accessibility.AccessibilityManager
import io.github.shohei0205.yamamuki.core.PanoramaOriginRule
import io.github.shohei0205.yamamuki.core.PanoramaPeak
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.HeadingTurn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job

/** これより小さい方位の変化は画面に反映しない。 */
/**
 * 方位盤の左下・右下のボタンの、画面下端からの高さ。右下の出典が 2 行になっても、ボタンと重ならない高さにする。
 * 端末の文字サイズを大きくしたときは、2 行分の高さに合わせて上げる。
 */
private const val MAP_BUTTONS_BOTTOM_DP = 52

/** 右下の出典の、画面の端からの余白と、その上のボタンとの間。 */
private val ATTRIBUTION_MARGIN = 8.dp
private val ATTRIBUTION_GAP = 12.dp

/** 地表データのボタンに付ける、更新ありの印の色(赤)。 */
private val UPDATE_BADGE_COLOR = Color(0xFFE53935)

/**
 * 双眼鏡(描画原点)の、2D/3D の切り替えの上端からの高さ。双眼鏡の白い丸(半径 23dp と影)と切り替えの間を
 * 12dp ほどあけ、押し間違えにくくする。
 */
private val ORIGIN_ABOVE_VIEW_MODE = 42.dp

/** 眺望の地点の印・札と、2D/3D の切り替えの間。 */
private val VIEW_MODE_GAP = 14.dp

/** 左右の丸いボタンの、画面の端からの間。 */
internal val MAP_BUTTON_MARGIN = 16.dp

/** 左右の下の、縦に並べた丸いボタンの間。 */
private val MAP_BUTTON_GAP = 12.dp

/** 左右の下のボタンの列(2 つずつ)の高さ。 */
private val MAP_BUTTONS_HEIGHT = MAP_BUTTON_SIZE * 2 + MAP_BUTTON_GAP

/** 横画面プレビューの、画面の上下の端から部品までの間。 */
private val PREVIEW_MARGIN = 8.dp

/** 横画面プレビューの左下の地点と右下の出典が、下部中央のバーに重ならないよう、画面の中央からあける幅。 */
private val PREVIEW_BAR_SIDE = VIEW_MODE_ICONS_WIDTH / 2 + 8.dp

/** 横画面プレビューの下部中央のバーを、最後に指を離してから隠すまでの時間。 */
private const val PREVIEW_BAR_MS = 4_000L

/** 横画面プレビューで、ピンチするまでの方位の幅を決めるときに、眺望の画像の下端を合わせる高さ(左下の地点の札の中ほど)。 */
private val PREVIEW_ORIGIN_CENTER = 30.dp

/** 横画面プレビューの方位目盛りの幅が、画面の幅に占める割合。中央に置く。 */
private const val PREVIEW_TAPE_SHARE = 0.5f

/** 横画面プレビューの方位目盛りと、方位と標高の札を描く倍率。眺望を邪魔しないよう、縦画面より小さくする。 */
private const val PREVIEW_TAPE_ZOOM = 0.7f

/** 眺望の右下の出典に付ける影のぼかし。下地を敷かない白い文字を、明るい景色の上でも読めるようにする。 */
private val ATTRIBUTION_SHADOW_BLUR = 2.5.dp

/** 横画面プレビューの右下の出典の文字の大きさ。低い画面で眺望を広く見せるため、縦画面より小さくする。 */
private val PreviewAttributionSize = TextStyle(fontSize = 8.sp, lineHeight = 10.sp)

/** 横画面プレビューの左下の地点の稜線の頂と、その上の山名の札の間。 */
private val PREVIEW_ORIGIN_GAP = 2.dp

/** 左下の地点の飾り枠が、文字の右端から先で景色に溶けて消えるまでの長さ。 */
private val PREVIEW_ORIGIN_TAIL = 56.dp

/** 縦画面の下部中央の、検索した山の札の飾り枠が、文字の左右の端から先で景色に溶けて消えるまでの長さ。 */
private val VIEWPOINT_CAPTION_TAIL = 36.dp

/** 左下の地点の飾り枠の、上の縁の稜線の高さ。 */
private val PREVIEW_RIDGE_HEIGHT = 11.dp

/** 左下の地点の飾り枠の稜線。帯の左端からの横の位置と、上の縁からの高さ(dp)。 */
private val PreviewRidge = listOf(124f to 0f, 134.5f to 5.5f, 138.5f to 3.2f, 147.5f to 11f, 155f to 5f, 159.5f to 7f, 170f to 0f)

/** [PreviewRidge] の頂。 */
private val PreviewRidgeTop = listOf(143.5f to 7.5f, 147.5f to 11f, 151.5f to 7.8f)

/** 左下の地点の飾り枠の帯の色。 */
private val PreviewOriginPanel = Color(0xFF0E1822)

/** 3D の景色に重ねる緯度経度の、小数点以下の桁数。動いているときも読めて、狭い画面でも 1 行に収まるようにする(約 10m)。 */
private const val POSITION_FRACTION_DIGITS = 4

/** 3D の景色に重ねる緯度・経度・標高の、英字の見出しの色。 */
private val PositionLabelColor = Color(0xFFFFB066)

/** 地図の上に出す右下の出典の、白い下地の濃さ。後ろが少し透ける程度に、ほかの札([MAP_PANEL_ALPHA])より薄くする。 */
private const val ATTRIBUTION_PANEL_ALPHA = 0.7f

/** 切り替えを出さないときの、双眼鏡の左右の下の段のボタンの下端からの高さ(下の段の中心より少し下)。 */
private val ORIGIN_ABOVE_BUTTONS = 16.dp

private const val MIN_HEADING_CHANGE_DEG = 0.1

/** ヘディングアップと手動位置モードを切り替えるときの、方位目盛り・コンパス・視野の扇の動きの長さ。 */
private const val MODE_ANIMATION_MS = 350

/** 眺望の手動モードから方位モードへ戻すときに、向きを回す時間(0.5 秒、ナノ秒)。 */
private const val PANORAMA_RETURN_NANOS = 500_000_000.0

private val LOCATION_PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
)

/** 正確な位置を 2 回断られ、許可の画面が出なくなった(ボタンで端末の設定を開く)。first_launch に置く。 */
private const val KEY_OPEN_SETTINGS_FOR_PRECISE = "open_settings_for_precise_location"

/** 方位盤の画面。位置情報の権限、現在地、方位センサーをつないで [DialCanvas] に渡す。 */
@Composable
fun DialScreen(
    viewModel: DialViewModel = viewModel(),
    surfaceViewModel: SurfaceDataViewModel = viewModel(),
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var canvasHeight by remember { mutableStateOf(0.0) }
    var canvasWidth by remember { mutableStateOf(0.0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val mapPaused = state.mapPaused
    // 地表データ画面は最新の設定と取得状況を表示する。地図は閉じるまで直前の描画元を保つ。
    val mapSettings = if (mapPaused) remember { state.settings } else state.settings
    val surfaceState = if (mapPaused) {
        remember { surfaceViewModel.state.value }
    } else {
        surfaceViewModel.state.collectAsStateWithLifecycle().value
    }

    var hasPermission by remember { mutableStateOf(isLocationGranted(context)) }
    // 「おおよその位置」だけを許可されると、位置は 1〜2km ずれ、更新は 10 分おきになり、標高も届かない。
    // そのまま動くと近くの山の名前を取り違えるので、上部で知らせて正確な位置の許可を求め直せるようにする。
    var hasPreciseLocation by remember { mutableStateOf(isPreciseLocationGranted(context)) }
    // 正確な位置のボタンから許可を求めた。
    var preciseRequested by remember { mutableStateOf(false) }
    // 2 回断られると Android は許可の画面を出さなくなるので、次からは端末の設定のアプリの画面を開く。
    // 起動し直しても最初のタップが空振りしないよう、端末に覚えておく(許可と同じく、バックアップからは戻さない)。
    val firstLaunchPrefs = remember(context) {
        context.getSharedPreferences(AppSettings.FIRST_LAUNCH_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var openSettingsForPrecise by remember {
        mutableStateOf(firstLaunchPrefs.getBoolean(KEY_OPEN_SETTINGS_FOR_PRECISE, false))
    }
    fun updatePreciseLocation() {
        hasPreciseLocation = isPreciseLocationGranted(context)
        // 正確な位置が許可されたら忘れる。あとでおおよその位置に戻されたときは、もう一度許可の画面から求める。
        if (hasPreciseLocation && openSettingsForPrecise) {
            openSettingsForPrecise = false
            firstLaunchPrefs.edit().remove(KEY_OPEN_SETTINGS_FOR_PRECISE).apply()
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        // 要求が取り消されると結果は空になるので、結果ではなく今の許可を見る(おおよその位置の許可が残っていれば使い続ける)。
        hasPermission = isLocationGranted(context)
        updatePreciseLocation()
        // 取り消されたとき(結果が空)は断られていないので、設定を開くかを決めない。
        if (preciseRequested && !hasPreciseLocation && granted.isNotEmpty()) {
            val openSettings = context.findActivity()
                ?.let { !ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.ACCESS_FINE_LOCATION) }
                ?: true
            if (openSettings) {
                openSettingsForPrecise = true
                firstLaunchPrefs.edit().putBoolean(KEY_OPEN_SETTINGS_FOR_PRECISE, true).apply()
            }
        }
        preciseRequested = false
    }
    val requestPreciseLocation = {
        if (openSettingsForPrecise) {
            val intent = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            // Activity 以外の Context から開くときは、新しいタスクとして開かないと例外になる。
            val activity = context.findActivity()
            if (activity != null) activity.startActivity(intent) else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            preciseRequested = true
            permissionLauncher.launch(LOCATION_PERMISSIONS)
        }
    }
    // 端末の設定で正確な位置をオンにして戻ってきたときに、案内を消す。
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { updatePreciseLocation() }
    }

    // 初回は山データをダウンロードするかを先に聞き、答えてから位置情報の許可を求める(ダイアログを重ねない)。
    val peakDataAsked = state.settings.peakDataAsked
    LaunchedEffect(peakDataAsked) {
        if (peakDataAsked && !hasPermission) permissionLauncher.launch(LOCATION_PERMISSIONS)
    }
    // アプリが前面に出るたびに、設定で選んでいれば新しい山データがあるかを確かめる(前回から 30 日たっていなければ何もしない)。
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.autoCheckPeakData() }
    }
    // 地表データも同じ時機に、取得済みのタイプ(「低精細」「標準」)に更新があるかを確かめる(同じく 30 日おき)。
    LaunchedEffect(lifecycleOwner, surfaceViewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { surfaceViewModel.autoCheck() }
    }
    // 更新が見つかったら、地表データのボタンに印を出す。設定で自動の確認をオフにしたときは出さない。
    val surfaceUpdateFound = surfaceState.updateFound && state.settings.autoCheckPeakData
    // 設定の「位置と方位の精度」を変えたら、測り方を変えて頼み直す。
    val precision = state.settings.sensorPrecision
    // 位置の精度(おおよそか正確か)は頼んだときの権限で決まるので、正確な位置が許可されたら頼み直す。
    LaunchedEffect(hasPermission, hasPreciseLocation, precision) {
        if (!hasPermission) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            locationUpdates(context, precision.locationIntervalMs).collect {
                val gps = withContext(Dispatchers.IO) { gpsAltitude(context, it) }
                viewModel.onLocation(GeoPoint(it.latitude, it.longitude, it.altitude, gps?.altitudeM, gps))
            }
        }
    }

    // センサーは磁北基準なので、現在地の偏角(日本ではおよそ西へ 7〜10°)を足して真北基準にする。
    val magneticHeading by remember(context, precision, mapPaused) {
        // 地図が隠れている間は最後の方位を残したままセンサーの購読を止める。
        if (mapPaused) return@remember emptyFlow<Double>()
        // 値が届く間隔を変えても、平滑化で追いつくまでの時間は変わらないようにする。
        val filter = HeadingFilter(HeadingFilter.alphaForPeriod(precision.headingPeriodMs.toDouble()))
        magneticHeadingUpdates(context, precision.headingPeriodMs * 1_000)
            .map { filter.update(it) }
            // センサーは高精度なら毎秒 50 回ほど届く。端末を止めているときの細かな揺れで画面全体を描き直さないよう、
            // 画面上でほぼ動かない変化(表示範囲の上端でも数 px)は流さない。
            .distinctUntilChanged { old, new -> abs(Heading.delta(old, new)) < MIN_HEADING_CHANGE_DEG }
    }.collectAsStateWithLifecycle<Double?>(initialValue = null)
    // 方位センサーの精度が低いと、方位が数十度ずれたまま別の山の名前を出してしまうので、上部で知らせる。
    val headingAccuracyLow by remember(context, mapPaused) {
        if (mapPaused) return@remember emptyFlow<Boolean>()
        headingAccuracyLowUpdates(context).distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    // 双眼鏡の位置。検索位置モードでは選んだ山頂。
    val location = state.observer
    val declination = remember(location) {
        location?.let {
            GeomagneticField(
                it.latitude.toFloat(), it.longitude.toFloat(), it.altitudeM.toFloat(), System.currentTimeMillis(),
            ).declination.toDouble()
        } ?: 0.0
    }
    val compassHeading = magneticHeading?.let { Heading.normalize(it + declination) }
    val heading = state.lockedHeading ?: compassHeading
    val currentHeading by rememberUpdatedState(heading ?: 0.0)
    val currentCompassHeading by rememberUpdatedState(compassHeading ?: heading ?: 0.0)

    // 方位盤の背景には、地図を選んでいれば地図、選んでいなければ取得済みの地表データを貼る。
    val surfaceDataset = mapSettings.surfaceDataset
    val onlineSurface = mapSettings.onlineSurface
    val surfaceInstalled = surfaceState.installed[surfaceDataset]
        ?.takeIf { mapSettings.showSurface }
    // Wi-Fi 接続時だけ地図を取る設定で、Wi-Fi につながっていないあいだは、方位盤の背景を取得済みの地表データに替える。地表データが
    // 無ければ地図のままにし、メモリに覚えているタイルだけで描く。眺望は途中で作り直さないよう、地図を選んだままにする。
    val onWifi by remember { wifiUpdates(context) }.collectAsStateWithLifecycle(initialValue = remember { isOnWifi(context) })
    val mapWifi = if (mapPaused) remember { onWifi } else onWifi
    val mapBlocked = mapSettings.onlineSurfaceWifiOnly && !mapWifi
    val dialOnlineSurface = onlineSurface?.takeUnless { mapBlocked && surfaceInstalled != null }
    val app = context.applicationContext as YamamukiApp
    // タイプを選んでいて下部中央の切り替えで 3D にしていて、そのタイプの地形(カタログの terrain の役割)を取得済みのときと、
    // 開発用のアプリで地形データ(gsi-terrain)を直接選んでいるときは、方位盤の代わりに、視点から端末を向けた方角に見える
    // 地形と山名(眺望)を出す。通信して取る地図も選んでいれば、眺望の地面に貼る。
    val panoramaDataset: SurfaceDataset? = when {
        !mapSettings.showSurface -> null
        mapSettings.surfaceType != null ->
            surfaceState.types.firstOrNull { it.type == mapSettings.surfaceType }?.terrain?.takeIf { mapSettings.showPanorama }
        surfaceDataset.kind == SurfaceKind.TERRAIN -> surfaceDataset
        else -> null
    }
    val panoramaInstalled = panoramaDataset?.let { surfaceState.installed[it] }
    val panorama = panoramaDataset != null && panoramaInstalled != null
    // 眺望の地面を森林・水域で塗り分ける地表データ。タイプを選んでいればそのタイプの地表、地形を直接選んでいれば
    // 取得済みのタイプの地表(細かい方)。無ければ標高だけで塗る。
    val coverDataset: SurfaceDataset? = when {
        !panorama -> null
        mapSettings.surfaceType != null -> surfaceState.types.firstOrNull { it.type == mapSettings.surfaceType }?.current
        else -> surfaceState.types.lastOrNull { it.current != null }?.current
    }?.takeIf { it.kind == SurfaceKind.SURFACE }
    val coverInstalled = coverDataset?.let { surfaceState.installed[it] }
    // オフラインの地表データのタイプを選んでいて、カタログでそのタイプに地形があれば、下部中央に 2D/3D の切り替えを出す。
    val viewModeType = surfaceState.types.firstOrNull { it.type == mapSettings.surfaceType }
        ?.takeIf { mapSettings.showSurface }
    LaunchedEffect(viewModeType?.type) { if (viewModeType != null) surfaceViewModel.checkTerrainOffered() }
    val viewModeShown = viewModeType?.terrainOffered == true
    // 切り替えを置く下部中央のバー。眺望では横画面プレビューと方位モードの操作もここに出すので、切り替えが無くても出す。
    val viewModeBarShown = viewModeShown || panorama
    LaunchedEffect(panorama) { viewModel.setPanorama(panorama, canvasHeight) }
    // 3D から戻るときは、位置と向きの復元が済んでから地図の画像を作り、方位盤を描く。
    val dialReady = !panorama && !state.panorama
    // 3D→2D→3D と切り替えたときに作り直さないよう、最後に作った本番の眺望を 1 枚だけ覚えておく(地形・地表の版ごと)。
    val panoramaCacheKey = listOf(
        panoramaDataset?.id, panoramaInstalled?.version, panoramaInstalled?.datasetId,
        coverDataset?.id, coverInstalled?.version, coverInstalled?.datasetId, mapSettings.panoramaDistanceKm,
        onlineSurface?.id,
    ).joinToString("|")
    val panoramaTone = PanoramaTone.of(mapSettings.panoramaTime.at(rememberCurrentTimeOfDay()))
    val dialGroupCache = remember { DialGroupCache() }
    val panoramaCache = remember { PanoramaCache() }
    val panoramaBuilder = remember(
        panorama, panoramaDataset?.id, panoramaInstalled?.version, panoramaInstalled?.datasetId,
        coverDataset?.id, coverInstalled?.version, coverInstalled?.datasetId,
    ) {
        if (panoramaDataset != null && panoramaInstalled != null) {
            val cover = if (coverDataset != null && coverInstalled != null) {
                PanoramaSurface(app.surfaceDataStores.of(coverDataset).files.database, coverInstalled.datasetId)
            } else {
                null
            }
            PanoramaBuilder(app.surfaceDataStores.of(panoramaDataset).files.database, panoramaInstalled.datasetId, cover)
        } else {
            null
        }
    }
    LaunchedEffect(panoramaBuilder) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { panoramaBuilder?.close() }
        }
    }
    val panoramaModel = remember(panoramaBuilder, state.viewpoint?.id) { PanoramaModel(panoramaCache) }
    val panoramaImage = panoramaModel.image
    val panoramaFailed = panoramaModel.failed
    // 右下の「更新」を押した回数。押すたびに今の現在地から作り直す。
    var panoramaRequest by remember(panoramaBuilder) { mutableStateOf(0) }
    val panoramaProgress = panoramaBuilder?.progress?.collectAsStateWithLifecycle()?.value
    val stopProgress = panoramaStopProgress(panoramaProgress)
    val messageProgress = panoramaMessageProgress(stopProgress, panoramaImage != null)
    // 眺望の画面の幅に入れる方位の幅(°)。ピンチするまでは null で、眺望に合わせて決める(panoramaInitialFov)。
    var panoramaFov by rememberSaveable { mutableStateOf<Double?>(null) }
    // 拡大中に景色を上下にずらした角度(PanoramaAim.tiltDeg)。方位の幅と同じく、縦画面と横画面プレビューで別に持つ。
    var panoramaTilt by rememberSaveable { mutableStateOf(0.0) }
    // 眺望の手動モードで見ている向き。null なら端末の向きに合わせる(方位モード)。2D にすると方位モードに戻す。
    var panoramaManualHeading by rememberSaveable { mutableStateOf<Double?>(null) }
    // 手動モードから方位モードへ戻す途中の向き。戻していなければ null。
    var panoramaReturnHeading by remember { mutableStateOf<Double?>(null) }
    var panoramaReturnJob by remember { mutableStateOf<Job?>(null) }
    val panoramaReturnScope = rememberCoroutineScope()
    // 指を離したあとの慣性(2D の地図の移動・拡縮・回転と、3D の手動モードの向き・拡縮)。
    val flingScope = rememberCoroutineScope()
    val fling = remember { FlingRunner(flingScope) }
    fun stopMapMotion() {
        fling.stop()
        panoramaReturnJob?.cancel()
        panoramaReturnHeading = null
    }
    val panoramaDeviceHeading by rememberUpdatedState(compassHeading ?: 0.0)
    // 眺望の下部中央のバーの左端のアイコンで開く、横画面プレビュー。方位の幅は、画面の形が違うので縦画面とは別に持つ。
    var landscapeRequested by rememberSaveable { mutableStateOf(false) }
    var landscapeFov by rememberSaveable { mutableStateOf<Double?>(null) }
    var landscapeTilt by rememberSaveable { mutableStateOf(0.0) }
    val landscape = panorama && landscapeRequested
    BackHandler(enabled = landscape) { landscapeRequested = false }
    LandscapeEffect(landscape)
    // 左右移動のたびに画面全体を組み直さず、描画時に方位を読む。
    val panoramaHeading = remember { { panoramaManualHeading ?: panoramaReturnHeading ?: panoramaDeviceHeading } }
    var panoramaDragging by remember { mutableStateOf(false) }
    val panoramaPanning = panorama && (panoramaDragging || fling.panning)
    SideEffect { panoramaBuilder?.panning = panoramaPanning }
    val manualMode by remember { derivedStateOf { panoramaManualHeading != null } }
    // 描画のたびに画面を作り直さず、2D に切り替えるときだけ最後の山頂の位置を調べる。
    val lastView = remember(panorama, panoramaImage?.grid) { LastPanoramaView() }
    var bearingHint by remember { mutableStateOf<PanoramaBearing?>(null) }
    val hintAim = bearingHint?.aim?.takeUnless { panorama || state.panorama }
    val hintOpacity = remember(hintAim) { Animatable(1f) }
    LaunchedEffect(hintAim) {
        if (hintAim != null) {
            delay(PanGeometry.FAN_HOLD_MS.toLong())
            hintOpacity.animateTo(0f, tween(PanGeometry.FAN_FADE_MS, easing = LinearEasing))
            bearingHint = null
        }
    }
    LaunchedEffect(panorama) {
        if (panorama) bearingHint = null
        if (!panorama) {
            panoramaReturnJob?.cancel()
            panoramaReturnHeading = null
            panoramaManualHeading = null
            landscapeRequested = false
        }
    }
    // 縦の強調の倍率。画面のタップで切り替えると誤作動しやすいので、今は切り替えず 1 倍に固定する。
    val panoramaExaggeration = PanoramaScreen.VERTICAL_EXAGGERATION
    // 眺望は、入ったとき・検索した山を選んだとき(と山から現在地へ戻ったとき)・最初に現在地が分かったとき・「更新」を押したときに作る。
    // 歩いて現在地が変わっても、自動では作り直さない。
    val panoramaObserverKnown = state.observer != null
    val currentObserver by rememberUpdatedState(state.observer)
    val currentViewpoint by rememberUpdatedState(state.viewpoint)
    // 設定の「眺望の距離」と、地面に貼る地図を変えたら作り直す。
    val panoramaDistanceKm = mapSettings.panoramaDistanceKm
    // 画面を開いて中断した作成だけを再開する。完成済みなら、手動で更新した眺望もそのまま使う。
    var panoramaHandled by remember(panoramaModel, panoramaCacheKey, panoramaRequest) { mutableStateOf(false) }
    LaunchedEffect(panoramaModel, panoramaCacheKey, panoramaObserverKnown, panoramaRequest, mapPaused) {
        if (mapPaused || panoramaHandled) return@LaunchedEffect
        val builder = panoramaBuilder ?: return@LaunchedEffect
        val observer = currentObserver ?: return@LaunchedEffect
        val viewpoint = currentViewpoint
        val gps = if (viewpoint == null) observer.gpsAltitude else null
        panoramaModel.update(panoramaCacheKey, viewpoint?.id, observer, refresh = panoramaRequest != 0) { onPreview ->
            val map = onlineSurface?.let { PanoramaMap(app.onlineSurfaceClient, it) }
            builder.build(observer.latitude, observer.longitude, viewpoint?.elevationM, gps, panoramaDistanceKm, map, panoramaHeading(), onPreview)
        }
        panoramaHandled = true
    }

    // 手動位置モードの表示(上部の目盛りを隠し、向きの表示とコンパスを出す)。現在地へ戻り始めたらすぐ戻す。
    val manualChrome = state.exploring && !state.returning && !panorama
    val tapeHidden by animateFloatAsState(if (manualChrome) 1f else 0f, tween(MODE_ANIMATION_MS), label = "tapeHidden")
    // 視野の扇は、現在地に戻り終えてから出す。
    val viewFanAlpha by animateFloatAsState(if (state.exploring) 0f else 1f, tween(MODE_ANIMATION_MS), label = "viewFan")

    // 選んだ山は ID で持ち、表示中の一覧から引く。歩いて現在地が変わると距離も更新される。
    var selectedId by remember { mutableStateOf<String?>(null) }
    var showObserver by remember { mutableStateOf(false) }
    var showPanoramaOrigin by remember { mutableStateOf(false) }
    // 眺望の下部の、検索した山の札をタップしたときに開く、その山の詳細。
    var showViewpointDetail by remember { mutableStateOf(false) }
    var openGroup by remember { mutableStateOf<PeakGroupList?>(null) }
    LaunchedEffect(state.mountains) {
        openGroup?.let { openGroup = it.updated(state.mountains) }
    }
    val group = openGroup?.peaks
    val selected = selectedId?.let { id ->
        state.mountains.firstOrNull { it.mountain.id == id } ?: state.summit?.takeIf { it.mountain.id == id }
    }
    // 取り直しで一覧から消えたら選択も解く。残しておくと、その山が一覧に戻ったときにダイアログが勝手に開く。
    val selectionLost = selectedId != null && selected == null
    LaunchedEffect(selectionLost) {
        if (selectionLost) selectedId = null
    }

    // 2D と 3D の出典は共通の 2 行分を確保し、表示中の文言でボタンの位置を変えない。
    val buttonsBottom = with(LocalDensity.current) {
        val twoLines = MaterialTheme.typography.labelSmall.lineHeight.toDp() * 2
        maxOf(MAP_BUTTONS_BOTTOM_DP.dp, twoLines + ATTRIBUTION_MARGIN + ATTRIBUTION_GAP)
    }
    // 方位盤の双眼鏡(描画原点)の高さ。下部中央に 2D/3D の切り替えを出しているときはその上に載せ、出していなければ
    // 左右の下の段のボタンの少し上に置く。眺望の地点の印も同じ高さに来る。
    val originBottom = buttonsBottom + if (viewModeBarShown) VIEW_MODE_HEIGHT + ORIGIN_ABOVE_VIEW_MODE else ORIGIN_ABOVE_BUTTONS
    val originBottomDp = originBottom.value.toDouble()
    val viewport = state.location
    val unservedLand = remember(dialReady, location, viewport, heading, state.rangeKm, canvasWidth, canvasHeight, originBottomDp) {
        dialReady && location != null && viewport != null && heading != null && PeakCoverage.showsUnservedLand(
            MapCenter(location.latitude, location.longitude), MapCenter(viewport.latitude, viewport.longitude),
            heading, state.rangeKm, canvasWidth, canvasHeight, originBottomDp,
        )
    }
    SideEffect { viewModel.originBottomDp = originBottomDp }
    val currentOriginBottom by rememberUpdatedState(originBottom)
    // ピンチするまでの方位の幅。眺望の画像の下端を双眼鏡の高さに合わせる。起動直後は前回の位置で眺望を作ることがあるので、
    // 最初の 1 枚で確定せず、眺望を作り直すたびに合わせる。
    // 横画面プレビューは広く見せるため、縦画面の既定の幅より狭めない。
    // キーボードは検索画面だけで避け、閉じる途中も地図の高さを保つ。
    val dialInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val previewBottom = with(density) { dialInsets.getBottom(this).toDp() } + PREVIEW_MARGIN + PREVIEW_ORIGIN_CENTER
    val panoramaInitialFov = panoramaImage?.let {
        if (landscape) {
            PanoramaScreen.initialFov(
                canvasWidth, canvasHeight, previewBottom.value.toDouble(), it.skylineDeg, it.view.bottomDeg, panoramaExaggeration,
                minDeg = PanoramaScreen.DEFAULT_FOV_DEG, maxDeg = PanoramaScreen.MAX_FOV_DEG,
                skylineRatio = PanoramaScreen.LANDSCAPE_SKYLINE_RATIO,
            )
        } else {
            PanoramaScreen.initialFov(canvasWidth, canvasHeight, originBottomDp, it.skylineDeg, it.view.bottomDeg, panoramaExaggeration)
        }
    } ?: PanoramaScreen.DEFAULT_FOV_DEG
    // スワイプとピンチで見る所を決めるための、画面の大きさと眺望の上下の範囲(dp)。
    val panoramaFrame = PanoramaFrame(
        canvasWidth, canvasHeight, if (landscape) previewBottom.value.toDouble() else originBottomDp,
        skylineDeg = panoramaImage?.skylineDeg ?: Double.NaN,
        highestDeg = panoramaImage?.highestDeg ?: Double.NaN,
        bottomDeg = panoramaImage?.view?.bottomDeg ?: Double.NaN,
        initialFovDeg = panoramaInitialFov,
        skylineRatio = if (landscape) PanoramaScreen.LANDSCAPE_SKYLINE_RATIO else PanoramaScreen.SKYLINE_RATIO,
        verticalScale = panoramaExaggeration,
    )
    val currentPanoramaFrame by rememberUpdatedState(panoramaFrame)
    val shownFov = (if (landscape) landscapeFov else panoramaFov) ?: panoramaInitialFov
    fun displayedFov() = shownFov / fling.zoomPull.scale
    // 左右の操作にわずかな上下移動が混ざっても、描画時にだけ傾きを読む。
    val readTilt = remember(landscape, shownFov, panoramaFrame) {
        {
            val tilt = if (landscape) landscapeTilt else panoramaTilt
            val aim = panoramaFrame.fit(PanoramaAim(0.0, shownFov, tilt))
            panoramaFrame.displayTilt(aim, fling.tiltPull)
        }
    }

    // 眺望の方位モードと手動モードを切り替える。
    val togglePanoramaMode: () -> Unit = toggle@{
        // 2D にした直後の、消えていく途中のボタンは押しても何もしない(次に 3D にしたとき手動モードで始まってしまうため)。
        if (!panorama) return@toggle
        panoramaReturnJob?.cancel()
        val start = panoramaManualHeading
        if (start == null) {
            // 手動モードは、切り替えたときに見えている向き(ふだんは端末の向き)から始める。
            panoramaManualHeading = panoramaHeading()
            panoramaReturnHeading = null
        } else {
            // 方位モードへは急に切り替えず、見ていた向きから端末の向きまで、近い方へ約 0.5 秒で回す(2D で現在地へ戻るときと同じ)。
            panoramaReturnHeading = start
            panoramaManualHeading = null
            panoramaReturnJob = panoramaReturnScope.launch {
                val turn = HeadingTurn(start, panoramaDeviceHeading)
                val began = withFrameNanos { it }
                do {
                    val progress = withFrameNanos { ((it - began) / PANORAMA_RETURN_NANOS).coerceAtMost(1.0) }
                    panoramaReturnHeading = if (progress < 1.0) turn.headingAt(panoramaDeviceHeading, progress) else null
                } while (progress < 1.0)
            }
        }
    }

    // 横画面プレビューの左下の地点の高さ。アプリと端末の両方の文字サイズで変わるので、描いたものを測る。
    var previewOriginHeightPx by remember { mutableIntStateOf(0) }
    // 横画面プレビューは画面いっぱいに描き、上に重ねる部品だけをカメラの切り欠きなどから避ける。
    val previewChrome = if (landscape) with(density) {
        val direction = LocalLayoutDirection.current
        val top = dialInsets.getTop(this).toDp()
        val readoutTop = top + PREVIEW_MARGIN + (DialGeometry.TAPE_HEIGHT_DP.dp + READOUT_GAP) * PREVIEW_TAPE_ZOOM
        PanoramaChrome(
            skyBand = false,
            tapeShare = PREVIEW_TAPE_SHARE,
            readoutTop = readoutTop,
            // 方位の札は、端末の設定の文字サイズでも大きくなる。
            labelTop = readoutTop + 28.dp * ((15 * mapSettings.textScale).sp.toDp() / 15.dp) * PREVIEW_TAPE_ZOOM,
            buttonsHeight = null,
            insetLeft = dialInsets.getLeft(this, direction).toDp(),
            insetRight = dialInsets.getRight(this, direction).toDp(),
            // 左下の地点が山名の札のふだんの下限より上に出る分だけ、下限を上げる。
            insetBottom = dialInsets.getBottom(this).toDp() +
                (previewOriginHeightPx.toDp() + PREVIEW_MARGIN + PREVIEW_ORIGIN_GAP - DialGeometry.ORIGIN_BOTTOM_DP.dp).coerceAtLeast(0.dp),
            tapeZoom = PREVIEW_TAPE_ZOOM,
            skylineRatio = PanoramaScreen.LANDSCAPE_SKYLINE_RATIO,
        )
    } else null
    // 横画面プレビューは、バーを隠した状態から始める。
    val previewBar = remember(landscape) { PreviewBarState() }
    Box(
        Modifier
            .fillMaxSize()
            .background(DialGround)
            // ステータスバーの裏は、ヘッダー(眺望では最上部の帯)の空の上端と同じ色で塗り、空がつながって見えるようにする。
            .drawBehind { drawRect(if (panorama) panoramaTone.bandTopColor else HeaderSkyTop, size = Size(size.width, dialInsets.getTop(this).toFloat())) }
            .then(if (landscape) Modifier else Modifier.windowInsetsPadding(dialInsets))
            .onSizeChanged {
                canvasHeight = it.height / density.density.toDouble()
                canvasWidth = it.width / density.density.toDouble()
            }
            .pointerInput(landscape, previewBar) {
                // 触れたことだけを見て、動きは眺望の操作や山名の札・バーに任せる。
                if (landscape) awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    previewBar.touchDown()
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        previewBar.touching = false
                    }
                }
            }
            .pointerInput(mapPaused, panorama, landscape) {
                // 画面や表示を切り替えたら、慣性の動きは続けない。
                fling.stop()
                panoramaDragging = false
                if (mapPaused) return@pointerInput
                // 眺望では、ピンチで見える方位の幅を変える。手動モードでは、一本指で横にスワイプして向きを変える
                // (地図を動かす手動位置モードは使わない)。拡大中は、どちらのモードでも縦にスワイプして景色を上下に動かす。
                if (panorama) {
                    // 見ている所。方位モードの向きは端末で決まるので、方位は手動モードのときだけ使う。
                    fun aim() = PanoramaAim(
                        panoramaManualHeading ?: 0.0,
                        (if (landscape) landscapeFov else panoramaFov) ?: currentPanoramaFrame.initialFovDeg,
                        if (landscape) landscapeTilt else panoramaTilt,
                    )
                    fun lookAt(next: PanoramaAim) {
                        if (panoramaManualHeading != null) panoramaManualHeading = next.headingDeg
                        if (landscape) landscapeTilt = next.tiltDeg else panoramaTilt = next.tiltDeg
                    }
                    // 縦に動かせるのは拡大中だけ。
                    fun zoomedIn() = currentPanoramaFrame.zoom(aim().fovDeg) > 1
                    fun swipe(dx: Double, dy: Double) {
                        val before = aim()
                        val step = fling.tilt(dy, currentPanoramaFrame.travel(before))
                        lookAt(currentPanoramaFrame.swiped(before, dx, step, turns = panoramaManualHeading != null))
                    }
                    // 指の中点(dp)にあった景色が中点に残るように拡大・縮小する。
                    fun zoomBy(zoom: Double, from: Offset, to: Offset) {
                        val before = aim()
                        val factor = fling.zoom(zoom, before.fovDeg, true)
                        val locked = fling.zoomPull.distance != 0.0
                        if (locked && factor == 1.0) return
                        val target = if (locked) from else to
                        val next = currentPanoramaFrame.pinched(
                            before, factor, from.x.toDouble(), from.y.toDouble(), target.x.toDouble(), target.y.toDouble(),
                            turns = panoramaManualHeading != null,
                        )
                        if (landscape) landscapeFov = next.fovDeg else panoramaFov = next.fovDeg
                        lookAt(next)
                    }
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        fling.touchDown()
                        val velocity = SwipeVelocity()
                        val pinch = PinchVelocity()
                        var fingers = 1
                        var releasedAt = 0.0
                        var cancelled = false
                        var multiTouch = false
                        var dragging = false
                        var pending = Offset.Zero
                        // 二本指の中点(dp)。慣性で拡大・縮小を続けるときの中心にする。
                        var pinchCenter = Offset.Zero
                        do {
                            val event = awaitPointerEvent()
                            releasedAt = event.changes.first().uptimeMillis / 1000.0
                            cancelled = event.isCancellation()
                            val count = event.changes.count { it.pressed }
                            pinch.fingersChanged(fingers, count, releasedAt)
                            fingers = count
                            if (count >= 2) {
                                multiTouch = true
                                val zoom = event.calculateZoom()
                                pinch.add(releasedAt, zoom.toDouble(), 0.0)
                                val from = event.calculateCentroid(useCurrent = false)
                                val to = event.calculateCentroid(useCurrent = true)
                                if (from.isSpecified && to.isSpecified) {
                                    pinchCenter = to / density.density
                                    if (zoom != 1f || from != to) zoomBy(zoom.toDouble(), from / density.density, pinchCenter)
                                }
                                event.changes.forEach { it.consume() }
                            } else if (count == 1 && !multiTouch) {
                                // 横は手動モードのとき、縦は拡大中だけ動かせる。
                                val turns = panoramaManualHeading != null
                                val tilts = zoomedIn()
                                if (turns || tilts) {
                                    val pan = event.calculatePan().let { Offset(if (turns) it.x else 0f, if (tilts) it.y else 0f) }
                                    if (pan != Offset.Zero) {
                                        val p = event.changes.first { it.pressed }.position / density.density
                                        velocity.add(releasedAt, if (turns) p.x.toDouble() else 0.0, if (tilts) p.y.toDouble() else 0.0)
                                    }
                                    pending += pan
                                    val started = !dragging && pending.getDistance() > viewConfiguration.touchSlop
                                    if (started) {
                                        dragging = true
                                        panoramaDragging = true
                                    }
                                    if (dragging) {
                                        val step = (if (started) pending else pan) / density.density
                                        swipe(step.x.toDouble(), step.y.toDouble())
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        panoramaDragging = false
                        if (cancelled) fling.stop()
                        if (dragging && !multiTouch && !cancelled) fling.start(velocity.at(releasedAt)) { dx, dy -> swipe(dx, dy) }
                        if (multiTouch && !cancelled) fling.start(pinch.flingAt(releasedAt)) { zoom, _ -> zoomBy(zoom, pinchCenter, pinchCenter) }
                        if (!cancelled) fling.finishGesture()
                    }
                    return@pointerInput
                }
                fun chartHeight() = size.height - (DialGeometry.CHART_TOP_DP.dp + currentOriginBottom).toPx()
                fun transformMap(factor: Double, rotation: Double, from: PlanOffset, to: PlanOffset) {
                    val zoom = fling.zoom(factor, viewModel.state.value.rangeKm, false, from).toFloat()
                    val angle = fling.mapRotation.step(rotation, fling.zoomPull).toFloat()
                    // バネが伸びている間は、拡縮の中心を動かさずにその周りで回す。
                    val anchor = fling.zoomPull.anchor
                    if (anchor != null && zoom == 1f && angle == 0f) return
                    viewModel.onTransform(zoom, angle, anchor ?: from, anchor ?: to, chartHeight())
                }
                fun pan(dx: Float, dy: Float) = viewModel.onPan(dx, dy, chartHeight(), currentHeading)
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    fling.touchDown()
                    val velocity = SwipeVelocity()
                    val pinch = PinchVelocity()
                    val pinchLock = PinchLock()
                    // 二本指の中間点。慣性で拡大・縮小と回転を続けるときの中心にする。
                    var pinchCenter = PlanOffset(0.0, 0.0)
                    var fingers = 1
                    var releasedAt = 0.0
                    var cancelled = false
                    var multiTouch = false
                    var dragging = false
                    var pendingPan = Offset.Zero
                    do {
                        val event = awaitPointerEvent()
                        releasedAt = event.changes.first().uptimeMillis / 1000.0
                        cancelled = event.isCancellation()
                        val count = event.changes.count { it.pressed }
                        pinch.fingersChanged(fingers, count, releasedAt)
                        pinchLock.fingersChanged(fingers, count)
                        fingers = count
                        if (count == 1 && !multiTouch) {
                            val pan = event.calculatePan()
                            if (pan != Offset.Zero) {
                                val position = event.changes.first { it.pressed }.position / density.density
                                velocity.add(releasedAt, position.x.toDouble(), position.y.toDouble())
                            }
                            pendingPan += pan
                            val distance = pendingPan.getDistance()
                            val started = !dragging && distance > viewConfiguration.touchSlop
                            if (started) dragging = true
                            if (dragging) {
                                val delta = if (started) pendingPan else pan
                                pan(delta.x, delta.y)
                                event.changes.forEach { it.consume() }
                            }
                        } else if (count >= 2) {
                            multiTouch = true
                            // 方位モードでは地図を回せず、拡大・縮小しかしないので、設定が「別々」でもそのまま使う。
                            val exploring = viewModel.state.value.exploring
                            val separate = exploring && viewModel.state.value.settings.pinchMode == PinchMode.SEPARATE
                            fun step(rotationDeg: Float): PinchStep {
                                val zoom = event.calculateZoom().toDouble()
                                if (!exploring) return PinchStep(zoom, rotationDeg.toDouble())
                                // calculateCentroidSize は中間点から指までの長さなので、2 倍が指の間隔になる。
                                val span = event.calculateCentroidSize(useCurrent = false) * 2 / density.density
                                return pinchLock.filter(zoom, rotationDeg.toDouble(), span.toDouble(),
                                    rangeKm = viewModel.state.value.rangeKm, separate = separate)
                            }
                            if (count == 2 && event.changes.count { it.pressed && it.previousPressed } == 2) {
                                val origin = Offset(size.width / 2f, size.height - currentOriginBottom.toPx())
                                val previous = event.calculateCentroid(useCurrent = false) - origin
                                val current = event.calculateCentroid(useCurrent = true) - origin
                                val step = step(event.calculateRotation())
                                pinchCenter = PlanOffset(current.x.toDouble(), current.y.toDouble())
                                // 方位モードでは地図を回せないので、回転の慣性は付けない。
                                pinch.add(releasedAt, step.zoom, if (exploring) step.rotationDeg else 0.0)
                                transformMap(step.zoom, step.rotationDeg,
                                    PlanOffset(previous.x.toDouble(), previous.y.toDouble()), pinchCenter)
                            } else {
                                val zoom = step(0f).zoom.toFloat()
                                if (zoom != 1f) viewModel.onZoom(fling.zoom(zoom.toDouble(), viewModel.state.value.rangeKm, false, pinchCenter).toFloat())
                            }
                            event.changes.forEach { it.consume() }
                        } else if (multiTouch || dragging) {
                            // Finish a pinch without turning the remaining finger into a drag/tap.
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    // 手動位置モードのときだけ流す(方位モードでは地図を動かせないので、あとで切り替えても動き出さないように)。
                    if (dragging && !multiTouch && !cancelled && viewModel.state.value.exploring) {
                        fling.start(velocity.at(releasedAt)) { dx, dy -> pan((dx * density.density).toFloat(), (dy * density.density).toFloat()) }
                    }
                    if (cancelled) fling.stop()
                    if (multiTouch && !cancelled) fling.start(pinch.flingAt(releasedAt)) { zoom, rotation ->
                        transformMap(zoom, rotation, pinchCenter, pinchCenter)
                    }
                    if (!cancelled) fling.finishGesture()
                }
            },
    ) {
        val hillshade = mapSettings.showHillshade
        // 地図のタイルを取りに行けるか。圏外でなく、Wi-Fi 接続時だけ取る設定に止められてもいない。
        val mapReachable = state.connected && !mapBlocked
        val currentReachable by rememberUpdatedState(mapReachable)
        val surfaceRenderer: SurfaceRenderer? = remember(dialOnlineSurface, surfaceDataset, surfaceInstalled?.version, surfaceInstalled?.datasetId, hillshade) {
            val offline = surfaceInstalled?.let { FileSurfaceRenderer(app.surfaceDataStores.of(surfaceDataset).files.database, it.datasetId, hillshade) }
            when {
                dialOnlineSurface != null -> {
                    val map = OnlineSurfaceRenderer(app.onlineSurfaceClient, dialOnlineSurface)
                    // 圏外になっても描いてある地図は残し、動かして足りなくなったら地表データに替える。
                    if (offline != null) SubstitutingSurfaceRenderer(map, offline) { currentReachable } else map
                }
                else -> offline
            }
        }
        val bottomPixels = dialInsets.getBottom(density)
        val mapTop = with(density) { (DialGeometry.HEADER_HEIGHT_DP.dp + DialGeometry.TAPE_HEIGHT_DP.dp).toPx() }
        val mapOriginY = canvasHeight * density.density - with(density) { originBottom.toPx() }
        val chartPixels = mapOriginY - with(density) { DialGeometry.CHART_TOP_DP.dp.toPx() }
        val onlineFrame = if (dialReady && dialOnlineSurface != null && viewport != null && location != null &&
            canvasWidth > 0 && chartPixels > 0
        ) {
            val frame = SurfaceRaster.onlineFrame(dialOnlineSurface, viewport.latitude, viewport.longitude, state.rangeKm, chartPixels)
                .copy(onlineOrigin = MapCenter(location.latitude, location.longitude))
            val angle = heading ?: 0.0
            val view = SurfaceRaster.screenViewport(
                frame, MapCenter(location.latitude, location.longitude), MapCenter(viewport.latitude, viewport.longitude),
                if (state.exploring) angle else kotlin.math.round(angle / 4) * 4,
                canvasWidth * density.density, canvasHeight * density.density + bottomPixels - mapTop,
                mapOriginY - mapTop, chartPixels / state.rangeKm,
            )
            view?.let { frame.copy(onlineView = it) }
        } else null
        val surfaceImage = rememberSurfaceImage(
            renderer = surfaceRenderer,
            paused = !dialReady || mapPaused,
            onlineSurface = dialOnlineSurface,
            onlineFrame = onlineFrame,
            centerLat = state.location?.latitude,
            centerLon = state.location?.longitude,
            rangeKm = state.rangeKm,
            // 端末に置いた地表データは通信しない。
            connected = dialOnlineSurface == null || mapReachable,
        )
        // 地図(地理院タイル)を背景に描いているあいだは、地図の上で読みにくい文字に半透明の白い下地を敷く。
        val mapShown = dialOnlineSurface != null && surfaceImage != null && !surfaceImage.substitute
        val canShowUnderlay = !panorama && mapSettings.surfaceSelection.usesWaterUnderlay(surfaceInstalled != null)
        val map = surfaceImage?.detail ?: surfaceImage?.preview
        val center = state.location
        val visible = if (mapShown && map?.coverage != null && center != null && location != null) {
            val top = DialGeometry.HEADER_HEIGHT_DP + DialGeometry.TAPE_HEIGHT_DP
            val y = canvasHeight - originBottomDp
            val shift = if (state.exploring) fling.zoomPull.mapShift() else PlanOffset(0.0, 0.0)
            // 画面用に追加取得した地図も、描画に使った原点で出典を判定する。
            fun visiblePart(layer: SurfaceImage) = layer.coverage?.visible(
                layer.frame, MapCenter(location.latitude, location.longitude), MapCenter(center.latitude, center.longitude),
                heading ?: 0.0, canvasWidth, canvasHeight - top + dialInsets.getBottom(density) / density.density,
                canvasWidth / 2 + shift.x / density.density, y - top + shift.y / density.density,
                (y - DialGeometry.CHART_TOP_DP) / state.rangeKm * fling.zoomPull.scale,
            ) ?: MapCoverage.Visible.NONE
            val base = visiblePart(map)
            val source = surfaceImage?.source as? OnlineSurfaceRenderer
            if (base == MapCoverage.Visible.FULL) base
            else maxOf(base, source?.retainedScreenMap(map.frame)?.let(::visiblePart) ?: MapCoverage.Visible.NONE)
        } else MapCoverage.Visible.NONE
        val showingSurface = canShowUnderlay && (dialOnlineSurface == null || surfaceImage?.substitute == true ||
            (surfaceImage?.underlay != null && visible != MapCoverage.Visible.FULL))
        // 表示は即時。下地や圏外の地表が消えたときだけ、再表示に備えて 1 秒待つ。
        var keepSurface by remember(canShowUnderlay) { mutableStateOf(false) }
        LaunchedEffect(showingSurface, canShowUnderlay) {
            if (!showingSurface && keepSurface) delay(1000)
            keepSurface = showingSurface
        }
        if (panorama) PanoramaScene(
            paused = mapPaused,
            image = panoramaImage,
            tone = panoramaTone,
            readHeading = panoramaHeading,
            fovDeg = displayedFov(),
            readTilt = readTilt,
            zoom = panoramaFrame.zoom(shownFov),
            verticalScale = panoramaExaggeration,
            // 検索した山から見ているときは、現在地の標高を出さない(左上の札にその山を出す)。
            // 横画面プレビューでは、標高は左下の地点の札に出す。
            altitudeM = location?.mslAltitudeM?.takeIf { state.viewpoint == null && !landscape },
            mountains = state.mountains,
            maxPeaks = mapSettings.maxPeaks,
            textScale = mapSettings.textScale,
            // 慣性の動きを止めるために触れただけのときは、山名のタップとみなさない(2D も同じ)。
            onMountainTap = { if (!fling.stoppedByTouch) selectedId = it.id },
            prepareDetail = { panoramaImage, target -> panoramaBuilder?.prefetch(panoramaImage, target) },
            renderDetail = { panoramaImage, view, previous -> panoramaBuilder?.renderDetail(panoramaImage, view, previous) },
            bottomBleed = if (landscape) 0.dp else with(density) { dialInsets.getBottom(this).toDp() },
            onViewDrawn = lastView::record,
            chrome = previewChrome ?: PanoramaChrome.portrait(buttonsBottom + MAP_BUTTONS_HEIGHT),
            modifier = Modifier.fillMaxSize(),
        ) else if (dialReady) DialCanvas(
            loadingMountains = state.loading,
            groupCache = dialGroupCache,
            paused = mapPaused,
            headingDeg = heading ?: 0.0,
            readCompassHeading = { currentCompassHeading },
            headingUp = !state.exploring,
            tapeHidden = tapeHidden,
            viewFanAlpha = viewFanAlpha,
            bottomBleed = with(density) { dialInsets.getBottom(this).toDp() },
            mountains = state.mountains,
            rangeKm = state.rangeKm,
            zoomScale = fling.zoomPull.scale,
            mapShift = if (state.exploring) fling.zoomPull.mapShift() else PlanOffset(0.0, 0.0),
            modifier = Modifier.fillMaxSize(),
            onMountainTap = { if (!fling.stoppedByTouch) selectedId = it.mountain.id },
            onGroupTap = { peaks -> if (!fling.stoppedByTouch) openGroup = PeakGroupList(peaks) },
            onObserverTap = { if (!fling.stoppedByTouch) showObserver = true },
            summit = state.summit,
            searched = state.viewpoint != null,
            altitudeM = location?.mslAltitudeM,
            maxPeaks = mapSettings.maxPeaks,
            textScale = mapSettings.textScale,
            gridStyle = mapSettings.gridStyle,
            observerStyle = mapSettings.observerStyle,
            latitude = location?.latitude,
            longitude = location?.longitude,
            viewportLatitude = state.location?.latitude,
            viewportLongitude = state.location?.longitude,
            surface = surfaceImage,
            // 通信して取る地図は、取れるまで(圏外など)距離の帯を残す。
            surfaceShown = surfaceRenderer != null && (dialOnlineSurface == null || surfaceImage != null),
            mapShown = mapShown,
            originBottom = originBottom,
            buttonsBottom = buttonsBottom,
            modeHeight = if (viewModeBarShown) VIEW_MODE_HEIGHT else 0.dp,
            bearingHint = bearingHint?.takeIf { hintAim != null },
            hintOpacity = { hintOpacity.value },
        )
        // 配布版では、ヘッダーの中央にバナー広告(320×50)を出す。広告を入れないビルドでは何も出さない(build.gradle.kts の ads)。
        // 横画面プレビューは、低い画面で眺望を広く見せるため、広告を出さない。
        if (!landscape) {
            AdBanner(Modifier.align(Alignment.TopCenter).padding(top = ((DialGeometry.HEADER_HEIGHT_DP - 50) / 2).dp))
        }
        if (mapPaused) return@Box
        // 眺望では、景色を隠さないよう、出典に下地を敷かずに影付きの白い文字で出す。淡色地図・標準地図・陰影起伏図を貼っているあいだは、
        // 地面が明るく読みにくいので、2D の地図の上と同じ、白い下地と黒い文字にする。
        val attributionOnScenery = panorama && panoramaImage?.map?.whitish != true
        Column(
            Modifier
                .align(Alignment.BottomEnd)
                // 横画面プレビューでは、左下の地点の札に重ならないよう、画面の右半分に収めて折り返す。
                .then(
                    if (previewChrome == null) Modifier else {
                        Modifier
                            .windowInsetsPadding(dialInsets.only(WindowInsetsSides.End + WindowInsetsSides.Bottom))
                            .widthIn(max = (canvasWidth.dp / 2 - previewChrome.insetRight - PREVIEW_BAR_SIDE).coerceAtLeast(120.dp))
                    },
                )
                .padding(ATTRIBUTION_MARGIN)
                .then(
                    if ((panorama || mapShown) && !attributionOnScenery) {
                        Modifier
                            .background(Color.White.copy(alpha = ATTRIBUTION_PANEL_ALPHA), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp)
                    } else Modifier,
                ),
            horizontalAlignment = Alignment.End,
        ) {
            var attributionStyle = MaterialTheme.typography.labelSmall
            if (landscape) attributionStyle = attributionStyle.merge(PreviewAttributionSize)
            if (attributionOnScenery) {
                val blur = with(LocalDensity.current) { ATTRIBUTION_SHADOW_BLUR.toPx() }
                attributionStyle = attributionStyle.copy(
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                    shadow = Shadow(color = Color.Black.copy(alpha = 0.9f), blurRadius = blur),
                )
            }
            val attribution = when {
                panorama -> if (coverInstalled != null && panoramaImage?.mapOnly != true) {
                    R.string.surface_attribution
                } else R.string.terrain_attribution
                onlineSurface != null -> when (visible.sources(showingSurface || keepSurface)) {
                    MapCoverage.Sources.NONE -> null
                    MapCoverage.Sources.MAP -> R.string.online_surface_attribution
                    MapCoverage.Sources.SURFACE -> R.string.surface_attribution
                    MapCoverage.Sources.BOTH -> R.string.online_water_attribution
                }
                surfaceInstalled != null -> R.string.surface_attribution
                else -> null
            }
            if (attribution != null) AttributionLine(stringResource(attribution), attributionStyle)
            AttributionLine(stringResource(state.settings.peakDataset.attribution), attributionStyle)
        }

        if (previewChrome != null) {
            // 横画面プレビューには、設定・検索・更新・2D/3D の切り替えなどのボタンを出さない。
            PanoramaPreviewOverlay(
                bar = previewBar,
                manual = manualMode,
                onToggleMode = togglePanoramaMode,
                onExit = { landscapeRequested = false },
                dialInsets = dialInsets,
                statusTop = previewChrome.labelTop,
                status = {
                    StatusLine(
                        message = if (headingAccuracyLow && compassHeading != null) stringResource(R.string.dial_heading_accuracy_low) else null,
                        labeled = true,
                    )
                    if (messageProgress != null) {
                        ProgressStatusLine(message = stringResource(R.string.panorama_building), progress = messageProgress)
                    } else if (panoramaFailed && panoramaProgress == null) {
                        StatusLine(message = stringResource(R.string.panorama_no_terrain), labeled = true)
                    }
                },
                origin = {
                    panoramaImage?.let { image ->
                        val viewpoint = state.viewpoint
                        PanoramaPreviewOrigin(
                            viewpointName = viewpoint?.name,
                            latitude = viewpoint?.latitude ?: image.latitude,
                            longitude = viewpoint?.longitude ?: image.longitude,
                            elevationM = if (viewpoint != null) viewpoint.elevationM else location?.mslAltitudeM,
                            groundM = image.eyeM - TerrainPanorama.EYE_ABOVE_GROUND_M,
                            current = state.gpsLocation,
                            textScale = state.settings.textScale,
                            modifier = Modifier
                                .widthIn(max = canvasWidth.dp / 2 - previewChrome.insetLeft - PREVIEW_MARGIN - PREVIEW_BAR_SIDE)
                                .onSizeChanged { previewOriginHeightPx = it.height },
                        )
                    }
                },
            )
            return@Box
        }

        // 左上の検索した山の札。2D の検索位置モードで、ヘッダーの下に出す。
        // 眺望では、検索した山の札は下部中央に出すので、上部の案内は動かさない。
        val viewpointLabelShown = state.viewpoint != null && manualChrome
        val viewpointLabelTop = DialGeometry.HEADER_HEIGHT_DP.dp + 8.dp
        var viewpointLabelHeightPx by remember { mutableIntStateOf(0) }
        if (!hasPermission) {
            PermissionRequest(
                onRequest = { permissionLauncher.launch(LOCATION_PERMISSIONS) },
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            // 検索した山の札(左上)を出しているときは、案内がその下に隠れないよう、札の下から並べる(2D・眺望とも)。
            val statusTop = if (viewpointLabelShown && viewpointLabelHeightPx > 0) {
                maxOf(DialGeometry.CHART_TOP_DP.dp, viewpointLabelTop + with(LocalDensity.current) { viewpointLabelHeightPx.toDp() } + 8.dp)
            } else {
                DialGeometry.CHART_TOP_DP.dp
            }
            Column(Modifier.align(Alignment.TopCenter).padding(top = statusTop, start = 16.dp, end = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // 方位センサーの精度が低いときは、上部の情報ラベルの下に案内を出す。
                StatusLine(
                    message = if (headingAccuracyLow && compassHeading != null) stringResource(R.string.dial_heading_accuracy_low) else null,
                    // 距離の円が文字の後ろを通っても読めるよう、方位の札と同じ淡い白の札にする。
                    labeled = true,
                    mapShown = mapShown,
                )
                // 検索位置モードでは現在地を使わないので出さない。
                if (!hasPreciseLocation && state.viewpoint == null) {
                    StatusLine(message = stringResource(R.string.dial_location_approximate), labeled = true, mapShown = mapShown)
                    PeakDataLabel(stringResource(R.string.dial_location_precise_enable), icon = Icons.Filled.LocationOn, onClick = requestPreciseLocation)
                }
                StatusLine(message = statusMessage(state, headingAvailable = compassHeading != null, unservedLand = unservedLand), labeled = mapShown || panorama, mapShown = mapShown)
                if (panorama && messageProgress != null) {
                    ProgressStatusLine(message = stringResource(R.string.panorama_building), progress = messageProgress)
                } else if (panorama && panoramaFailed && panoramaProgress == null) {
                    StatusLine(message = stringResource(R.string.panorama_no_terrain), labeled = true)
                }
                // 古いデータのままでも使えるので、自動では取り直さず、いつ取りに行くかは利用者に任せる。
                // どちらも設定の「更新を確認」と同じ流れにする(新しい版の大きさを見せて確認する。圏外なら通信せずに知らせる)。
                if (state.peakDataMissing) {
                    // 初回のダウンロードを「あとで」にしたときに、設定画面を探さなくても取得できるようにする。
                    StatusLine(message = stringResource(R.string.dial_peak_data_missing), labeled = mapShown || panorama, mapShown = mapShown)
                    PeakDataLabel(stringResource(R.string.dial_peak_data_download), onClick = viewModel::updatePeakData)
                } else if (state.peakDataRefreshNeeded) {
                    PeakDataLabel(stringResource(R.string.peak_data_refresh_needed), onClick = viewModel::updatePeakData)
                } else if (state.peakDataUpdateLabelShown) {
                    // 設定で自動の確認をオンにしたときに、新しい版が見つかったら出す。
                    PeakDataLabel(stringResource(R.string.peak_data_update_found), onClick = viewModel::updatePeakData)
                }
            }
        }

        // 手動位置モードでは、方位目盛りの代わりに左上の向きの表示と右上のコンパスを左右から出す。どちらもヘッダーの下に置く。
        AnimatedVisibility(
            visible = manualChrome,
            enter = slideInHorizontally(tween(MODE_ANIMATION_MS)) { -it } + fadeIn(tween(MODE_ANIMATION_MS)),
            exit = slideOutHorizontally(tween(MODE_ANIMATION_MS)) { -it } + fadeOut(tween(MODE_ANIMATION_MS)),
            modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = DialGeometry.HEADER_HEIGHT_DP.dp + 8.dp),
        ) {
            // 検索位置モードでは、手動位置モードと見分けられるよう、向きの代わりに選んだ山の札を出す。
            val viewpoint = state.viewpoint
            if (viewpoint != null) {
                Box(Modifier.onSizeChanged { viewpointLabelHeightPx = it.height }) {
                    ViewpointLabel(mountain = viewpoint, headingDeg = compassHeading ?: heading, textScale = state.settings.textScale)
                }
            } else {
                HeadingLabel(
                    headingDeg = compassHeading ?: heading,
                    altitudeM = location?.mslAltitudeM,
                    textScale = state.settings.textScale,
                    panelAlpha = if (mapShown) MAP_PANEL_ALPHA else 0.5f,
                )
            }
        }
        AnimatedVisibility(
            visible = manualChrome,
            enter = slideInHorizontally(tween(MODE_ANIMATION_MS)) { it } + fadeIn(tween(MODE_ANIMATION_MS)),
            exit = slideOutHorizontally(tween(MODE_ANIMATION_MS)) { it } + fadeOut(tween(MODE_ANIMATION_MS)),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = DialGeometry.HEADER_HEIGHT_DP.dp + 8.dp, end = 8.dp),
        ) {
            // 北が上なら地図を端末の向きに合わせ、それ以外なら北を上にする。方位が未取得なら北を上にするだけ。
            val tapFacesDevice = compassHeading != null && PanGeometry.compassTapFacesDevice(heading ?: 0.0)
            CompassIndicator(
                heading = heading,
                tapFacesDevice = tapFacesDevice,
                onClick = {
                    if (tapFacesDevice) viewModel.faceDevice({ currentCompassHeading }, canvasWidth, canvasHeight)
                    else viewModel.faceNorth(heading ?: 0.0, canvasWidth, canvasHeight)
                },
                enabled = state.location != null && canvasHeight > DialGeometry.chartInsetFor(originBottomDp),
            )
        }

        // 方位盤(2D)と眺望(3D)の切り替え。下部中央(双眼鏡・眺望の地点の印の下)に、左右の下の段のボタンと下端をそろえて置く。
        // 3D にするときに地形がまだ無ければ、大きさを見せてダウンロードするかを聞く(取り込めたら 3D にする)。
        // 眺望では、横画面プレビューを開くアイコンと、方位モードと手動モードの切り替えを、バーの両端に広げて出す。
        val panoramaIconsShown by animateFloatAsState(if (panorama) 1f else 0f, tween(MODE_ANIMATION_MS), label = "panoramaIcons")
        if (viewModeBarShown) {
            val terrainDownloading = surfaceState.updatingType == viewModeType?.type &&
                surfaceState.updating?.kind == SurfaceKind.TERRAIN
            ViewModeBar(
                panorama = panorama,
                toggleShown = viewModeShown,
                progress = surfaceState.progress.takeIf { terrainDownloading },
                enabled = !surfaceState.busy,
                onToggle = {
                    val manual = panoramaManualHeading
                    if (panorama && manual != null) {
                        // 眺望の作成後に移動していても、見ていた地点を使う。作成中なら視点を直接使う。
                        val origin = panoramaImage?.let { MapCenter(it.latitude, it.longitude) }
                            ?: state.observer?.let { MapCenter(it.latitude, it.longitude) }
                        bearingHint = origin?.let {
                            val distance = lastView.farthestKm() ?: panoramaDistanceKm.toDouble()
                            PanoramaBearing(it, PanoramaAim(manual, displayedFov()), distance)
                        }
                    }
                    surfaceViewModel.setPanorama(!panorama)
                },
                iconsShown = panoramaIconsShown,
                // 左右の丸いボタンとの間を 4dp ずつあける。
                maxWidth = canvasWidth.dp - (MAP_BUTTON_MARGIN + MAP_BUTTON_SIZE + 4.dp) * 2,
                manual = manualMode,
                // 2D にした直後の、消えていく途中のアイコンは押しても何もしない。
                onOpenLandscape = { if (panorama) landscapeRequested = true },
                onToggleMode = togglePanoramaMode,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = buttonsBottom),
            )
        }

        // 眺望を作った地点を、下部の左右のボタンの間に出す。
        if (panorama && panoramaImage != null) {
            PanoramaOrigin(
                viewpoint = state.viewpoint,
                style = state.settings.observerStyle,
                textScale = state.settings.textScale,
                // 札の文字が、左右の丸いボタン(端から 16dp、幅 56dp)に重ならない幅にする(ボタンとの間は 4dp)。
                labelWidth = minOf(260.dp, LocalConfiguration.current.screenWidthDp.dp - 152.dp),
                onViewpointClick = { showViewpointDetail = true },
                onOriginClick = { showPanoramaOrigin = true },
                // 2D/3D の切り替えを出しているときは、その上に置く(印の中心が方位盤の双眼鏡の位置のあたりに来る)。
                modifier = Modifier.align(Alignment.BottomCenter).padding(
                    bottom = buttonsBottom + if (viewModeBarShown) VIEW_MODE_HEIGHT + VIEW_MODE_GAP else 0.dp,
                ),
            )
        }

        // 右下: 山の検索と、モードの切り替え。検索はどちらのモードからでも使える。
        // 右下の出典が 2 行(地表の出典と山データの出典)になっても重ならないよう、出典の上に置く。
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = MAP_BUTTON_MARGIN, bottom = buttonsBottom),
            verticalArrangement = Arrangement.spacedBy(MAP_BUTTON_GAP),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            RoundMapButton(
                onClick = {
                    stopMapMotion()
                    viewModel.openSearch()
                },
                enabled = canvasHeight > DialGeometry.chartInsetFor(originBottomDp),
                iconColor = SEARCH_BUTTON_ICON_COLOR,
            ) {
                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.search_open), Modifier.size(28.dp))
            }
            // 眺望では、作っているあいだは中止、検索した山から見ているときは現在地へ戻る、現在地から見ているときは「更新」にする。
            if (panorama) PanoramaActionButton(
                progress = stopProgress,
                searching = state.viewpoint != null,
                enabled = if (stopProgress != null) panoramaModel.canCancel else state.viewpoint != null || state.gpsLocation != null,
                onClick = {
                    if (stopProgress != null) panoramaModel.cancel()
                    else if (state.viewpoint != null) viewModel.leaveViewpoint { currentCompassHeading }
                    else panoramaRequest++
                },
            ) else MapModeButton(
                manual = state.exploring,
                searching = state.viewpoint != null,
                // 検索位置モードからは、現在地が分からなくても抜けられるようにする。
                enabled = state.viewpoint != null ||
                    (hasPermission && state.gpsLocation != null && canvasHeight > DialGeometry.chartInsetFor(originBottomDp)),
                onClick = {
                    // 検索位置モードは手動位置モードへ、手動位置モードはヘディングアップへ、ヘディングアップは手動位置モードへ。
                    if (state.viewpoint != null) viewModel.leaveViewpoint { currentCompassHeading }
                    else if (state.exploring) viewModel.resetCenter { currentCompassHeading }
                    else viewModel.enterManual(heading ?: 0.0)
                },
            )
        }

        // 左下: 設定と、その上に地表データ。右下のモード切替ボタンと同じ見た目・同じ高さにそろえる。
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = MAP_BUTTON_MARGIN, bottom = buttonsBottom),
            verticalArrangement = Arrangement.spacedBy(MAP_BUTTON_GAP),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box {
                RoundMapButton(onClick = {
                    stopMapMotion()
                    viewModel.openSettings(SettingsPage.SURFACE_DATA)
                }, iconColor = SETTINGS_BUTTON_ICON_COLOR) {
                    Icon(
                        painterResource(R.drawable.ic_surface_layers),
                        contentDescription = stringResource(
                            if (surfaceUpdateFound) R.string.surface_data_button_update_found else R.string.surface_data_section_title,
                        ),
                        Modifier.size(28.dp),
                    )
                }
                if (surfaceUpdateFound) {
                    // 更新ありの印。ボタンの右上に小さな丸を重ねる。
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(14.dp)
                            .background(Color.White, CircleShape)
                            .padding(2.dp)
                            .background(UPDATE_BADGE_COLOR, CircleShape),
                    )
                }
            }
            RoundMapButton(onClick = {
                stopMapMotion()
                viewModel.openSettings()
            }, iconColor = SETTINGS_BUTTON_ICON_COLOR) {
                Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title), Modifier.size(28.dp))
            }
        }
    }

    val settingsModifier = Modifier.background(MaterialTheme.colorScheme.surface).windowInsetsPadding(dialInsets)
    if (state.settingsPage == SettingsPage.SURFACE_DATA) {
        SurfaceDataScreen(
            modifier = settingsModifier,
            surface = surfaceViewModel,
            settings = state.settings,
            onBack = viewModel::closeSettings,
        )
    } else if (state.settingsPage == SettingsPage.GENERAL) {
        SettingsScreen(
            modifier = settingsModifier,
            settings = state.settings,
            onSettingsChange = viewModel::updateSettings,
            peakData = state.peakData,
            peakDataUpdating = state.peakDataUpdating,
            peakDataNotice = state.peakDataNotice,
            onUpdatePeakData = viewModel::updatePeakData,
            onOpen = viewModel::refreshPeakData,
            onClose = viewModel::closeSettings,
            peakGroups = state.peakGroups,
            loadCredits = viewModel::peakDataCredits,
            peakDataList = state.peakDataList,
            onOpenPeakDataList = viewModel::openPeakDataList,
            onClosePeakDataList = viewModel::closePeakDataList,
            onChoosePeakData = viewModel::choosePeakData,
            onDeletePeakData = viewModel::deletePeakData,
            surface = surfaceViewModel,
        )
    }

    // ナビゲーションバーの裏まで描いた地図を検索画面の背景で覆う。
    state.search?.let { search ->
        MountainSearchScreen(
            search = search,
            from = state.pendingLocation ?: state.gpsLocation,
            onQueryChange = viewModel::onSearchQuery,
            onSelect = { viewModel.showFromMountain(it, heading ?: 0.0, canvasHeight) },
            onClose = viewModel::closeSearch,
        )
    }

    // 屋外で山を見比べている間に画面が消えないようにする(設定で選んだときだけ)。
    val view = LocalView.current
    val keepScreenOn = state.settings.keepScreenOn
    DisposableEffect(view, keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    // 新しい山データの大きさを見せて、ダウンロードするかを聞く(初回の問い合わせのあとと、設定画面の確認から)。
    state.peakDataOffer?.let { manifest ->
        PeakDataOfferDialog(manifest = manifest, first = state.peakDataOfferFirst, onAnswer = viewModel::answerPeakDataOffer)
    }

    // 通信の失敗は、方位を待つ表示などに隠れて気づけないことがないよう、画面中央で知らせる。
    state.fetchErrorMessage?.let { message ->
        FetchErrorDialog(
            message = message,
            onRetry = viewModel::retryAfterFetchError,
            onDismiss = viewModel::dismissFetchError,
        )
    }

    if (selected != null && !mapPaused) {
        MountainDetailDialog(
            selected,
            viewpoint = state.viewpoint,
            current = state.gpsLocation,
            // 横画面プレビューは見るだけの画面なので、別の山頂へは移らない。
            onGoToSummit = if (landscape) null else {
                {
                    selectedId = null
                    viewModel.showFromMountain(selected.mountain, heading ?: 0.0, canvasHeight)
                }
            },
            onDismiss = { selectedId = null },
        )
    } else if (group != null && !mapPaused) {
        PeakGroupDialog(
            group,
            onSelect = {
                openGroup = null
                selectedId = it.mountain.id
            },
            onDismiss = { openGroup = null },
        )
    }

    // 現在地を取れる前は出す値がないので開かない。開いている間も歩けば値が更新される。
    val viewpointDetail = state.viewpoint
    if (showViewpointDetail && panorama && viewpointDetail != null && !mapPaused) {
        // 選んだ山頂そのものなので、山頂からの距離と「山頂へ移動」は出さず、現在地からの距離を出す。
        MountainDetailDialog(
            NearbyMountain(viewpointDetail, 0.0, 0.0),
            viewpoint = viewpointDetail,
            current = state.gpsLocation,
            onGoToSummit = null,
            onDismiss = { showViewpointDetail = false },
        )
    }
    val origin = panoramaImage
    if (showPanoramaOrigin && panorama && origin != null && !mapPaused) {
        PanoramaOriginDialog(
            latitude = origin.latitude,
            longitude = origin.longitude,
            elevationM = origin.eyeM - TerrainPanorama.EYE_ABOVE_GROUND_M,
            current = state.gpsLocation,
            onDismiss = { showPanoramaOrigin = false },
        )
    }
    if (showObserver && location != null && !mapPaused) {
        ObserverDetailDialog(location, onDismiss = { showObserver = false })
    }
    // 2D/3D の切り替えから地形をダウンロードするかを聞く。選択画面を開いているあいだは、その画面が聞く。
    if (!mapPaused) {
        surfaceState.offer?.let { offer -> SurfaceOfferDialog(offer, surfaceViewModel::answerOffer) }
        surfaceState.errorMessage?.let { message -> SurfaceErrorDialog(message, surfaceViewModel::dismissError) }
    }
}

/** 端末の文字サイズで 1 行分を測り、幅が足りない行だけ行の高さを保って文字を縦横同じ比率で縮める。 */
@Composable
internal fun AttributionLine(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    Text(
        text, style = style, maxLines = 1, softWrap = false,
        modifier = modifier.layout { measurable, constraints ->
            val line = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
            val width = line.width.coerceIn(constraints.minWidth, constraints.maxWidth)
            layout(width, line.height) {
                if (line.width <= width) {
                    line.place(width - line.width, 0)
                } else {
                    line.placeWithLayer(0, 0) {
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        val ratio = width.toFloat() / line.width
                        scaleX = ratio
                        scaleY = ratio
                    }
                }
            }
        },
    )
}

/**
 * 新しい山データを作った日と大きさを知らせ、ダウンロードするかを聞く。どちらかを選ぶまで閉じない。
 * まだ取得していない種類を初めて取得するとき([first])は、更新のように読めないよう、種類の名前を出して聞く。
 */
@Composable
private fun PeakDataOfferDialog(manifest: PeakManifest, first: PeakDataset?, onAnswer: (Boolean) -> Unit) {
    val size = byteSizeText(manifest.sizeBytes)
    // データを作った日が版の文字列から読めなければ、大きさだけを出す。
    val date = manifest.releaseDate
    val detail = if (date == null) {
        stringResource(R.string.peak_data_offer_size, size)
    } else {
        stringResource(R.string.peak_data_offer_detail, date, size)
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.peak_data_offer_title)) },
        text = {
            Text(
                if (first == null) {
                    stringResource(R.string.peak_data_offer_message, detail)
                } else {
                    stringResource(R.string.peak_data_offer_message_first, stringResource(first.label), detail)
                },
            )
        },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.peak_data_offer_download)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.peak_data_offer_later)) } },
    )
}

/** 山データの取得に失敗したことを知らせ、再取得できるようにする。 */
/**
 * OS に操作を取り消された(通知の表示やシステムのジェスチャーなど)か。Compose は取り消しを、消費済みの「全部の指が離れた」
 * イベントとして渡す。自分で消費する前に確かめる。
 */
private fun PointerEvent.isCancellation(): Boolean = changes.none { it.pressed } && changes.any { it.isConsumed }

@Composable
private fun FetchErrorDialog(message: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.peak_data_error_title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onRetry) { Text(stringResource(R.string.peak_data_error_retry)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/**
 * タップした山の詳細。検索位置モード([viewpoint] が非 null)では、[nearby] の距離は選んだ山頂から測ったもの。
 * そのときも、現在地([current])が分かれば現在地からの距離を添える(2D・眺望とも)。
 * 「山頂へ移動」で、その山頂を中心にした検索位置モードに移る([onGoToSummit]。null なら出さない)。
 */
@Composable
private fun MountainDetailDialog(
    nearby: NearbyMountain,
    viewpoint: Mountain?,
    current: GeoPoint?,
    onGoToSummit: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val m = nearby.mountain
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(m.name) },
        text = {
            // 横画面では高さが足りないことがあるので、めくれるようにする。
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MountainTags(m.displayTags)
                DetailRow(stringResource(R.string.detail_elevation), elevationLabel(m.elevationM))
                DetailRow(stringResource(R.string.detail_coordinate), coordinateLabel(m.latitude, m.longitude))
                if (viewpoint == null) {
                    DetailRow(stringResource(R.string.detail_distance), distanceText(nearby.distanceKm))
                } else {
                    // 選んだ山頂そのものは、山頂からの距離が 0 なので出さない。
                    if (viewpoint.id != m.id) {
                        DetailRow(stringResource(R.string.detail_distance_from_summit), distanceText(nearby.distanceKm))
                    }
                    if (current != null) {
                        val fromCurrent = GeoMath.distanceKm(current.latitude, current.longitude, m.latitude, m.longitude)
                        DetailRow(stringResource(R.string.detail_distance), distanceText(fromCurrent))
                    }
                }
                // 選んだ山頂にいるときは、移る先が今の場所と同じなので出さない。
                if (onGoToSummit != null && viewpoint?.id != m.id) {
                    TextButton(onClick = onGoToSummit, contentPadding = PaddingValues(0.dp)) {
                        Text(stringResource(R.string.detail_go_to_summit))
                    }
                }
            }
        },
    )
}

/** 山のタグ(「日本百名山」など)の札。幅に収まらなければ折り返す。タグが無ければ何も出さない。 */
@Composable
private fun MountainTags(tags: List<String>) {
    if (tags.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tag in tags) {
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(tag, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
            }
        }
    }
}

/** 重なる山をまとめた代表の山をタップしたときの一覧。山を選ぶと、その山の詳細を開く。 */
@Composable
private fun PeakGroupDialog(peaks: List<NearbyMountain>, onSelect: (NearbyMountain) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.detail_group_title)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(peaks, key = { it.mountain.id }) { nearby ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(nearby) }
                            .padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(nearby.mountain.name, style = MaterialTheme.typography.bodyLarge)
                        MountainTags(nearby.mountain.displayTags)
                        Text(
                            stringResource(
                                R.string.detail_group_item,
                                elevationListLabel(nearby.mountain.elevationM),
                                distanceText(nearby.distanceKm),
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        },
    )
}

/** 双眼鏡(現在地)をタップしたときの詳細。距離は常に 0 なので出さない。 */
@Composable
private fun ObserverDetailDialog(location: GeoPoint, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.detail_observer_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailRow(stringResource(R.string.detail_coordinate), coordinateLabel(location.latitude, location.longitude))
                DetailRow(stringResource(R.string.detail_elevation), elevationLabel(location.mslAltitudeM))
            }
        },
    )
}

/** 詳細表示の標高。「1,212 m」、不明なら「不明」。山と現在地で共通に使う。 */
@Composable
internal fun elevationLabel(elevationM: Double?): String =
    elevationText(elevationM) ?: stringResource(R.string.common_unknown)

/** 一覧や札に出す標高。「1,212 m」、不明なら「標高不明」(見出しが無いので、何が不明かを書く)。 */
@Composable
internal fun elevationListLabel(elevationM: Double?): String =
    elevationText(elevationM) ?: stringResource(R.string.elevation_unknown)

/** 詳細表示の緯度経度。狭い画面で途中で折り返さないよう、緯度と経度を改行で分ける。山と現在地で共通に使う。 */
@Composable
private fun coordinateLabel(latitude: Double, longitude: Double, separator: String = "\n", fractionDigits: Int = 5): String =
    "${latitudeLabel(latitude, fractionDigits)}$separator${longitudeLabel(longitude, fractionDigits)}"

@Composable
private fun latitudeLabel(latitude: Double, fractionDigits: Int = 5): String =
    stringResource(if (latitude >= 0) R.string.detail_latitude_north else R.string.detail_latitude_south, degreeText(latitude, fractionDigits))

@Composable
private fun longitudeLabel(longitude: Double, fractionDigits: Int = 5): String =
    stringResource(if (longitude >= 0) R.string.detail_longitude_east else R.string.detail_longitude_west, degreeText(longitude, fractionDigits))

/**
 * 眺望を作った地点。検索した山([viewpoint])から見ているときはその山の札(タップで山の詳細)、現在地から見ているときは
 * 方位盤の現在地の印を立体的に描いたもの(タップで眺望の地点の詳細)。
 * 札の文字の幅は [labelWidth] まで。
 */
@Composable
private fun PanoramaOrigin(
    viewpoint: Mountain?,
    style: ObserverStyle,
    textScale: Float,
    labelWidth: Dp,
    onViewpointClick: () -> Unit,
    onOriginClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        if (viewpoint != null) {
            PanoramaViewpointCaption(viewpoint, textScale, onViewpointClick, Modifier.widthIn(max = labelWidth))
        } else {
            PanoramaOriginMarker(style = style, onClick = onOriginClick)
        }
    }
}

/**
 * 横画面プレビューで眺望の上に重ねる部品。上部の札の下([statusTop])に案内([status])、左下に眺望の地点([origin])、
 * 下部中央に縦画面へ戻る「×」と方位モードと手動モードの切り替えのバーを置く。
 *
 * バーは、景色と見比べているときに邪魔にならないよう隠しておき、画面のどこかに触れたら下から出す。触れているあいだは出したままにし、
 * 指を離してしばらくしたら([PREVIEW_BAR_MS])画面の下の外へ隠す。触れて出す操作に気づきにくいので、TalkBack では隠さない。
 */
@Composable
private fun PanoramaPreviewOverlay(
    bar: PreviewBarState,
    manual: Boolean,
    onToggleMode: () -> Unit,
    onExit: () -> Unit,
    dialInsets: WindowInsets,
    statusTop: Dp,
    status: @Composable () -> Unit,
    origin: @Composable () -> Unit,
) {
    val talkBack = touchExplorationEnabled()
    // ユーザー補助の「操作までの時間」を長くしている端末では、その分だけ長く出しておく。
    val barMs = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(PREVIEW_BAR_MS, containsControls = true) ?: PREVIEW_BAR_MS
    LaunchedEffect(bar, bar.touches, bar.touching, barMs) {
        if (bar.touching || !bar.shown) return@LaunchedEffect
        delay(barMs)
        bar.shown = false
    }
    Column(
        Modifier.fillMaxWidth().padding(top = statusTop, start = 80.dp, end = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { status() }
    Box(Modifier.fillMaxSize().windowInsetsPadding(dialInsets.only(WindowInsetsSides.Start + WindowInsetsSides.Bottom))) {
        Box(Modifier.align(Alignment.BottomStart).padding(PREVIEW_MARGIN)) { origin() }
    }
    // 長い山名の札の帯の端がかからないよう、地点の札より後に描く。
    // 方位目盛りと中央がそろうよう、カメラの切り欠きがある側へは寄せない。
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = bar.shown || talkBack,
            // ナビゲーションバーの分の余白も中に入れて、画面の下の外から出し入れする。
            enter = slideInVertically(tween(MODE_ANIMATION_MS)) { it },
            exit = slideOutVertically(tween(MODE_ANIMATION_MS)) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            PanoramaPreviewBar(
                manual = manual,
                onExit = onExit,
                onToggleMode = onToggleMode,
                modifier = Modifier
                    .windowInsetsPadding(dialInsets.only(WindowInsetsSides.Bottom))
                    .padding(bottom = PREVIEW_MARGIN - VIEW_MODE_TOUCH_MARGIN),
            )
        }
    }
}

/**
 * 横画面プレビューの左下に出す、眺望を作った地点の札。検索した山からの眺望では、1 行目に山名([viewpointName])と標高([elevationM])、
 * 2 行目に緯度経度を出す。現在地からの眺望では、緯度・経度・標高だけを 3 段で出す([PositionCaption])。現在地から作ったあとに、今の現在地 [current] が離れたら、もう現在地ではないので
 * 「眺望の地点」の見出しと、その地面の高さ([groundM])を出す。標高が分からないときは出さない。
 * 山番組の山名のテロップのような飾り枠([drawPreviewOriginFrame])に、白い文字で出す。詳細は縦画面で見られるので、タップしても何も開かない。
 */
@Composable
private fun PanoramaPreviewOrigin(
    viewpointName: String?,
    latitude: Double,
    longitude: Double,
    elevationM: Double?,
    groundM: Double,
    current: GeoPoint?,
    textScale: Float,
    modifier: Modifier = Modifier,
) {
    // 離れたかの境目は離れるときと戻るときで変えるので、直前の判定を地点ごとに覚えておく。
    var left by remember(latitude, longitude) { mutableStateOf(false) }
    val moved = viewpointName == null &&
        PanoramaOriginRule.left(left, current?.let { GeoMath.distanceKm(it.latitude, it.longitude, latitude, longitude) })
    SideEffect { left = moved }
    if (viewpointName == null) {
        PositionCaption(
            title = if (moved) stringResource(R.string.panorama_origin) else null,
            latitude = latitude,
            longitude = longitude,
            elevationM = if (moved) groundM else elevationM,
            textScale = textScale,
            modifier = modifier,
        )
        return
    }
    val detail = TextStyle(fontSize = (11 * textScale).sp, lineHeight = (15 * textScale).sp, color = Color.White)
    Column(
        modifier
            .drawBehind { drawPreviewOriginFrame() }
            .padding(start = 13.dp, top = PREVIEW_RIDGE_HEIGHT + 5.dp, end = 8.dp, bottom = 6.dp),
    ) {
        Row {
            // 山名が長いときは山名の方を省略し、標高は必ず見せる。
            Text(
                viewpointName,
                Modifier.weight(1f, fill = false).alignByBaseline(),
                style = detail.copy(
                    fontSize = (20 * textScale).sp, lineHeight = (26 * textScale).sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (elevationM != null) {
                // 画面では数字だけにし、読み上げでは「標高」を付ける。
                val spoken = stringResource(R.string.dial_altitude, Math.round(elevationM)).trim()
                Text(
                    stringResource(R.string.panorama_origin_elevation, Math.round(elevationM)),
                    Modifier.padding(start = 10.dp).alignByBaseline().semantics { contentDescription = spoken },
                    style = detail.copy(fontSize = (14 * textScale).sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        PositionLine(latitude, longitude, textScale, detail)
    }
}

/**
 * 山頂でない地点から見た 3D の、左下に出す地点の札。航空機の計器のように、緯度・経度・標高を英字の見出しで 3 段に並べる。
 * 「眺望の地点」のような見出しが要るときだけ、[title] を渡すと上に小さく出す。
 * 山頂から見たときの札([PanoramaPreviewOrigin])と同じ稜線の飾り枠を使う。数字が変わっても幅や位置が揺れないよう、等幅の文字にする。
 * 標高([elevationM])が分からなければ出さない。iOS の PositionCaption と同じ。
 */
@Composable
private fun PositionCaption(
    title: String?,
    latitude: Double,
    longitude: Double,
    elevationM: Double?,
    textScale: Float,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .semantics(mergeDescendants = true) {}
            // 札の幅が狭いので、稜線が帯の消える所にかからないよう左へ寄せる。
            .drawBehind { drawPreviewOriginFrame(ridgeOffset = (-56).dp) }
            .padding(start = 13.dp, top = PREVIEW_RIDGE_HEIGHT + 6.dp, end = 8.dp, bottom = 7.dp),
        verticalArrangement = Arrangement.spacedBy((2 * textScale).dp),
    ) {
        if (title != null) {
            Text(
                title,
                style = TextStyle(
                    fontSize = (11 * textScale).sp, lineHeight = (14 * textScale).sp, fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp, color = Color.White,
                ),
                maxLines = 1,
            )
        }
        PositionRow(
            R.string.panorama_position_latitude,
            latitudeText(latitude),
            latitudeLabel(latitude, POSITION_FRACTION_DIGITS),
            textScale,
        )
        PositionRow(
            R.string.panorama_position_longitude,
            longitudeText(longitude),
            longitudeLabel(longitude, POSITION_FRACTION_DIGITS),
            textScale,
        )
        if (elevationM != null) {
            PositionRow(
                R.string.panorama_position_altitude,
                stringResource(R.string.panorama_origin_elevation, Math.round(elevationM)),
                stringResource(R.string.dial_altitude, Math.round(elevationM)).trim(),
                textScale,
            )
        }
    }
}

/** [PositionCaption] の 1 段。英字の見出し([label])の幅をそろえ、値の左端を縦に並べる。読み上げは日本語の [spoken] にする。 */
@Composable
private fun PositionRow(@StringRes label: Int, value: String, spoken: String, textScale: Float) {
    val labelWidth = with(LocalDensity.current) { (27 * textScale).sp.toDp() }
    Row(Modifier.clearAndSetSemantics { contentDescription = spoken }) {
        Text(
            stringResource(label),
            Modifier.width(labelWidth).alignByBaseline(),
            style = TextStyle(fontFamily = FontFamily.Monospace).merge(positionLabelStyle(textScale)),
            maxLines = 1,
            softWrap = false,
        )
        Text(
            value,
            Modifier.alignByBaseline(),
            style = TextStyle(
                fontSize = (12 * textScale).sp, lineHeight = (15 * textScale).sp, fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace, color = Color.White,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 山名の下に 1 行で出す緯度経度。[PositionCaption] と同じ英字の見出しと等幅の数字にし、読み上げは日本語にする。iOS の PositionText.line と同じ。 */
@Composable
private fun PositionLine(latitude: Double, longitude: Double, textScale: Float, style: TextStyle) {
    val spoken = coordinateLabel(latitude, longitude, separator = "　", fractionDigits = POSITION_FRACTION_DIGITS)
    val latitudeTitle = stringResource(R.string.panorama_position_latitude)
    val longitudeTitle = stringResource(R.string.panorama_position_longitude)
    val label = positionLabelStyle(textScale)
    Text(
        buildAnnotatedString {
            // 折り返すときも見出しと数字が別の行に分かれないよう、改行しない空白でつなぐ。
            withStyle(label) { append(latitudeTitle) }
            append("\u00A0${latitudeText(latitude)}  ")
            withStyle(label) { append(longitudeTitle) }
            append("\u00A0${longitudeText(longitude)}")
        },
        Modifier.semantics { contentDescription = spoken },
        style = style.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium),
    )
}

/** 緯度・経度の英字の見出しの書き方。色は飾り枠の稜線の頂に合わせた、暗い帯の上で読める明るい橙。 */
private fun positionLabelStyle(textScale: Float) = SpanStyle(
    fontSize = (8.5f * textScale).sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = PositionLabelColor,
)

@Composable
private fun latitudeText(latitude: Double): String =
    stringResource(if (latitude >= 0) R.string.panorama_position_north else R.string.panorama_position_south, degreeText(latitude, POSITION_FRACTION_DIGITS))

@Composable
private fun longitudeText(longitude: Double): String =
    stringResource(if (longitude >= 0) R.string.panorama_position_east else R.string.panorama_position_west, degreeText(longitude, POSITION_FRACTION_DIGITS))

/**
 * 縦画面の下部中央に出す、眺望を作った検索した山の札。横画面プレビューの左下の地点([PanoramaPreviewOrigin])と同じ飾り枠と文字で、
 * 中央に置くのに合わせて文字を中央にそろえ、帯の左右とも景色に溶かし、稜線の頂を真ん中に置く。
 * 山名が長いときは折り返す。タップ([onClick])で山の詳細を開く。
 */
@Composable
private fun PanoramaViewpointCaption(mountain: Mountain, textScale: Float, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val detail = TextStyle(
        fontSize = (11 * textScale).sp, lineHeight = (15 * textScale).sp, color = Color.White, textAlign = TextAlign.Center,
    )
    val elevation = mountain.elevationM?.let { stringResource(R.string.panorama_origin_elevation, Math.round(it)) }
        // 長い山名で折り返すときに「標高不明」の途中で行が分かれないよう、折り返さない印でつなぐ。
        ?: stringResource(R.string.elevation_unknown).toList().joinToString("\u2060")
    Column(
        modifier
            .drawBehind { drawPreviewOriginFrame(centered = true) }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 8.dp, top = PREVIEW_RIDGE_HEIGHT + 5.dp, end = 8.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            buildAnnotatedString {
                append(mountain.name)
                withStyle(SpanStyle(fontSize = (14 * textScale).sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)) {
                    append("  $elevation")
                }
            },
            style = detail.copy(
                fontSize = (20 * textScale).sp, lineHeight = (26 * textScale).sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
            ),
        )
        PositionLine(mountain.latitude, mountain.longitude, textScale, detail)
    }
}

/**
 * 眺望の地点の飾り枠。景色が透ける暗い帯で、文字の右端([DrawScope.size] の幅)から先は景色に溶けて消える。
 * 上の縁の白い細線は途中で稜線の形([PreviewRidge])に盛り上がり、頂だけ方位目盛りの下線と同じ色にする。
 * [centered] なら左端から先も同じように消し、稜線の頂を真ん中に置く(縦画面の下部中央)。[ridgeOffset] は稜線を右へずらす長さ。iOS と同じ。
 */
private fun DrawScope.drawPreviewOriginFrame(centered: Boolean = false, ridgeOffset: Dp = 0.dp) {
    val tail = (if (centered) VIEWPOINT_CAPTION_TAIL else PREVIEW_ORIGIN_TAIL).toPx()
    val left = if (centered) -tail else 0f
    val right = size.width + tail
    val base = PREVIEW_RIDGE_HEIGHT.toPx()
    val shift = if (centered) size.width / 2 - PreviewRidgeTop[1].first.dp.toPx() else ridgeOffset.toPx()
    fun ridge(point: Pair<Float, Float>) = Offset(shift + point.first.dp.toPx(), base - point.second.dp.toPx())
    fun line(points: List<Offset>) = Path().apply {
        points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
    }
    fun fade(color: Color): Brush {
        val clear = color.copy(alpha = 0f)
        val edge = tail / (right - left)
        return if (centered) Brush.horizontalGradient(0f to clear, edge to color, 1 - edge to color, 1f to clear, startX = left, endX = right)
        else Brush.horizontalGradient(0f to color, 1 - edge to color, 1f to clear, endX = right)
    }
    val edge = listOf(Offset(left, base)) + PreviewRidge.map(::ridge) + Offset(right, base)
    drawPath(line(edge + Offset(right, size.height) + Offset(left, size.height)).apply { close() }, fade(PreviewOriginPanel.copy(alpha = 0.6f)))
    // 雪面のような白い景色の上でも見えるよう、白い細線の下に濃い線を敷く。
    drawPath(line(edge), fade(PreviewOriginPanel.copy(alpha = 0.4f)), style = Stroke(2.8.dp.toPx(), join = StrokeJoin.Round))
    drawPath(line(edge), fade(Color.White), style = Stroke(1.4.dp.toPx(), join = StrokeJoin.Round))
    drawPath(line(PreviewRidgeTop.map(::ridge)), FanEdge, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
}

/** 横画面プレビューの下部中央のバーを出しているかと、画面に触れているか。 */
private class PreviewBarState {
    var shown by mutableStateOf(false)
    var touching by mutableStateOf(false)

    /** 触れた回数。短いタップでも、隠すまでの時間を数え直すきっかけにする。 */
    var touches by mutableIntStateOf(0)
        private set

    fun touchDown() {
        shown = true
        touching = true
        touches++
    }
}

/** TalkBack などで、画面をなぞって読み上げる操作になっているか。 */
@Composable
private fun touchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var enabled by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

/**
 * 横画面プレビュー([landscape])のあいだ、画面を横向き(左右どちらでも)にし、狭い高さを広く使うためステータスバーを隠す。
 * 終えたら縦に戻す。ナビゲーションバーも隠すと、OS が全画面表示の案内を出して眺望に重なるので、残す。
 */
@Composable
private fun LandscapeEffect(landscape: Boolean) {
    val view = LocalView.current
    LaunchedEffect(landscape) {
        val activity = view.context.findActivity() ?: return@LaunchedEffect
        activity.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val bars = WindowCompat.getInsetsController(activity.window, view)
        if (landscape) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            bars.show(WindowInsetsCompat.Type.statusBars())
        }
    }
}

/**
 * 眺望を作った地点の印。方位盤の現在地の印([style])を、球のように立体的に描く([drawGroundMarker])。
 * タップ([onClick])で詳細を開く。
 */
@Composable
private fun PanoramaOriginMarker(
    style: ObserverStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.panorama_origin)
    Canvas(
        modifier
            .size(width = 64.dp, height = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        // 下に落ちる影の分だけ、印は少し上に置く。
        drawGroundMarker(Offset(size.width / 2, size.height / 2 - 2.dp.toPx()), style)
    }
}

/** 眺望の地点の詳細。緯度経度と標高(地面の高さ)、今の現在地 [current] からの距離(分からなければ出さない)。 */
@Composable
private fun PanoramaOriginDialog(latitude: Double, longitude: Double, elevationM: Double, current: GeoPoint?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.panorama_origin)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailRow(stringResource(R.string.detail_coordinate), coordinateLabel(latitude, longitude))
                DetailRow(stringResource(R.string.detail_elevation), elevationLabel(elevationM))
                if (current != null) {
                    val distance = GeoMath.distanceKm(current.latitude, current.longitude, latitude, longitude)
                    DetailRow(stringResource(R.string.detail_distance), distanceText(distance))
                }
            }
        },
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun statusMessage(state: DialUiState, headingAvailable: Boolean, unservedLand: Boolean): String? {
    // 取得半径(表示範囲より広い)の中に未取得の区画があると incomplete になる。欠けているのはたいてい取得半径の外縁なので、周辺に保存済みの山があれば「周辺の一部」と言う。
    val missing = stringResource(
        if (state.mountains.isEmpty() && state.summit == null) R.string.dial_status_no_data_here else R.string.dial_status_partial_data,
    )
    return when {
        state.location == null -> stringResource(R.string.dial_status_locating)
        !headingAvailable -> stringResource(R.string.dial_status_waiting_heading)
        state.peakDataUpdating -> stringResource(R.string.dial_status_fetching)
        state.loading -> stringResource(R.string.dial_status_loading)
        // 山データを取り込んでいないときは、下のダウンロードのボタンと一緒に知らせるので、ここでは出さない。
        (state.incomplete || unservedLand) && !state.peakDataMissing -> missing
        else -> null
    }
}

/**
 * 手動位置モードの左上に出す、端末の向きと現在地の標高。コンパスと縦の中心をそろえる。
 * ヘディングアップの方位目盛りの下の札と同じ見た目(淡い白の札、方位は濃い色、標高は灰色)にする。
 */
@Composable
private fun HeadingLabel(headingDeg: Double?, altitudeM: Double?, textScale: Float, panelAlpha: Float = 0.5f) {
    val texts = rememberDialTexts()
    val parts = headingDeg?.let { texts.readoutParts(it, altitudeM) }
    val heading = if (parts == null) stringResource(R.string.dial_heading_loading) else parts.first
    val text = buildAnnotatedString {
        append(heading)
        if (parts != null) withStyle(SpanStyle(color = TapeSubtle)) { append(parts.second) }
    }
    Box(Modifier.height(56.dp), contentAlignment = Alignment.CenterStart) {
        Text(
            text,
            color = TapeInk,
            fontSize = 15.sp * textScale,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(Color.White.copy(alpha = panelAlpha), RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 3.dp),
        )
    }
}

/**
 * 検索位置モードの左上に出す、選んだ山の札。山頂の標識をまねた木の横板に、山名と標高、緯度経度を書き、
 * 支柱の横の白い小札に端末の向きを出す。向きは手動位置モードの左上の表示と同じく、端末が向いている方位にする。
 * そのまま画面を撮っても、どの山から見た方位盤かが分かるようにする。
 */
@Composable
private fun ViewpointLabel(mountain: Mountain, headingDeg: Double?, textScale: Float) {
    val texts = rememberDialTexts()
    val lat = stringResource(
        if (mountain.latitude >= 0) R.string.detail_latitude_north else R.string.detail_latitude_south,
        degreeText(mountain.latitude),
    )
    val lon = stringResource(
        if (mountain.longitude >= 0) R.string.detail_longitude_east else R.string.detail_longitude_west,
        degreeText(mountain.longitude),
    )
    val heading = headingDeg?.let { texts.readoutParts(it, null).first }
        ?: stringResource(R.string.dial_heading_loading)
    val elevation = elevationListLabel(mountain.elevationM)
    val boardShape = RoundedCornerShape(6.dp)
    // 山名の長さによらず、札の幅は決まった幅にする。撮った画面の見た目がそろう。長い山名は折り返す。
    Column(Modifier.width(260.dp)) {
        // 木の板。木目と、左右のビスを描く。
        Column(
            Modifier
                .fillMaxWidth()
                .shadow(4.dp, boardShape)
                .background(Brush.verticalGradient(listOf(WoodLight, WoodDark)), boardShape)
                .drawBehind { drawWoodGrain() }
                .border(2.dp, WoodEdge, boardShape)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, letterSpacing = 0.12.em)) {
                        append(mountain.name)
                    }
                    withStyle(SpanStyle(fontSize = 12.5.sp * textScale, fontWeight = FontWeight.Bold)) { append("  $elevation") }
                },
                color = WoodInk,
                fontSize = 21.sp * textScale,
                // 既定の文字の様式の行の高さ(24sp)のままだと、小さい文字の行間が広がる。iOS に合わせて文字の大きさの 1.2 倍にする。
                lineHeight = 1.2.em,
            )
            // 折り返すときも「北緯」と数字が別の行に分かれないよう、緯度と経度の中は改行しない空白でつなぐ。
            Text("${lat.replace(' ', '\u00A0')}  ${lon.replace(' ', '\u00A0')}", color = WoodInkSubtle, fontSize = 11.sp * textScale,
                fontWeight = FontWeight.Medium, lineHeight = 1.2.em)
        }
        // 支柱と、その横の向きの小札。
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                Modifier
                    .padding(start = 24.dp)
                    .size(width = 10.dp, height = 14.dp)
                    .background(Brush.horizontalGradient(listOf(PostDark, PostLight)))
                    .drawBehind {
                        val w = 1.dp.toPx()
                        drawRect(WoodEdge, size = Size(w, size.height))
                        drawRect(WoodEdge, topLeft = Offset(size.width - w, 0f), size = Size(w, size.height))
                    },
            )
            Text(
                heading,
                color = TapeInk,
                fontSize = 12.sp * textScale,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .padding(start = 10.dp, top = 3.dp)
                    .shadow(2.dp, RoundedCornerShape(50))
                    .background(Color.White, RoundedCornerShape(50))
                    .padding(horizontal = 9.dp, vertical = 1.dp),
            )
        }
    }
}

/** 札の板の木目(細い縦の筋)と、左右の端のビス。 */
private fun DrawScope.drawWoodGrain() {
    val step = 5.dp.toPx()
    var x = step / 2
    var i = 0
    while (x < size.width) {
        // 筋の濃さと間隔を少しずつ変えて、木目らしくする。文字が読みにくくならないよう、筋は薄くする。
        val light = i % 3 == 0
        drawRect(
            if (light) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.025f),
            topLeft = Offset(x, 0f),
            size = Size(if (light) 3.dp.toPx() else 2.dp.toPx(), size.height),
        )
        x += step + (i % 4) * 1.dp.toPx()
        i++
    }
    val r = 2.5f.dp.toPx()
    val inset = 6.5f.dp.toPx()
    for (cx in listOf(inset, size.width - inset)) {
        drawCircle(WoodScrew, radius = r, center = Offset(cx, size.height / 2))
        drawCircle(Color.White.copy(alpha = 0.3f), radius = r / 2.5f, center = Offset(cx - r / 3, size.height / 2 - r / 3))
    }
}

internal val WoodLight = Color(0xFFE9CFA2)
internal val WoodDark = Color(0xFFDDBB86)
internal val WoodEdge = Color(0xFF7A5230)
private val WoodScrew = Color(0xFF5B3A1E)
private val WoodInk = Color(0xFF1E140A)
private val WoodInkSubtle = Color(0xFF2B1D10)
private val PostDark = Color(0xFF8A6036)
private val PostLight = Color(0xFFA57646)

@Composable
private fun StatusLine(
    message: String?,
    modifier: Modifier = Modifier,
    labeled: Boolean = false,
    /** 地図を背景に描いている。札の白を濃くする([MAP_PANEL_ALPHA])。 */
    mapShown: Boolean = false,
) {
    if (message == null) return
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp).then(
            if (labeled) {
                Modifier
                    .background(Color.White.copy(alpha = if (mapShown) MAP_PANEL_ALPHA else 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 3.dp)
            } else {
                Modifier
            },
        ),
    )
}

// 下書きが出ると進捗は 100 % になり、本番を描いている間も通常のボタンに戻す。
internal fun panoramaStopProgress(progress: Float?): Float? = progress?.takeIf { it < 1f }

internal fun panoramaMessageProgress(progress: Float?, hasImage: Boolean): Float? = if (hasImage) null else progress

/** 時間のかかる処理(眺望の作成)をしていることを、山名の札と見分けられるよう青地に白い字で出し、進み具合を輪で添える。 */
@Composable
private fun ProgressStatusLine(message: String, progress: Float) {
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .background(MODE_BUTTON_ICON_COLOR, RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier.size(14.dp),
            color = Color.White,
            strokeWidth = 2.dp,
            trackColor = Color.White.copy(alpha = 0.35f),
        )
        Text(message, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

/**
 * 山データの取り直しが要ることや、新しい山データがあることを知らせるラベル。タップで更新を確かめる。
 * 正確な位置の許可を求め直すボタンにも使う([icon] を変える)。
 * ほかの知らせと見分けやすいよう、濃い白の札にする。
 */
@Composable
private fun PeakDataLabel(text: String, icon: ImageVector = Icons.Filled.Refresh, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.9f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = PEAK_DATA_LABEL_ICON_COLOR, modifier = Modifier.size(18.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = TapeInk,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun isLocationGranted(context: Context): Boolean =
    LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

private fun isPreciseLocationGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun Context.findActivity(): Activity? =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()

@Composable
private fun PermissionRequest(onRequest: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.dial_permission_message_with_hint), textAlign = TextAlign.Center)
        Button(onClick = onRequest) { Text(stringResource(R.string.dial_permission_allow)) }
    }
}

private class LastPanoramaView {
    private var screen: PanoramaScreen? = null
    private var height = 0.0
    private var peaks = emptyList<PanoramaPeak>()

    fun record(screen: PanoramaScreen, height: Double, peaks: List<PanoramaPeak>) {
        this.screen = screen
        this.height = height
        this.peaks = peaks
    }

    fun farthestKm() = screen?.let { PanGeometry.farthestPeakKm(it, height, peaks) }
}
