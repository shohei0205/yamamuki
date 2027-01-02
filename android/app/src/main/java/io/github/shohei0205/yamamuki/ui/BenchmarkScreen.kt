// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.Surface
import android.view.SurfaceHolder
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.core.BenchmarkFlight
import io.github.shohei0205.yamamuki.core.BenchmarkPilot
import io.github.shohei0205.yamamuki.core.DronePeaks
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.PanoramaLabels
import io.github.shohei0205.yamamuki.core.PanoramaTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** 飛行ベンチマークを始めたときの眺望と、見ていた方位(°)・空の色。山名を [mountains] から [maxPeaks] 件まで、文字の大きさ [textScale] で出す。 */
class BenchmarkStart(
    val image: PanoramaImage,
    val headingDeg: Double,
    val tone: PanoramaTone,
    val mountains: List<Mountain>,
    val maxPeaks: Int,
    val textScale: Float,
)

/**
 * 飛行ベンチマークの画面。眺望の地点のまわりを回り込む飛行([BenchmarkFlight])を、閉じるまで繰り返し描き、性能を重ねて出す。
 * 左右のスワイプで地点のまわりを回り、タップで飛行を止める・続ける([BenchmarkPilot])。
 * [attributions] は、描いているデータの出典。[insets] は、重ねる部品が避ける範囲。
 */
@Composable
fun BenchmarkScreen(start: BenchmarkStart, attributions: List<String>, insets: WindowInsets, onClose: () -> Unit) {
    val context = LocalContext.current
    var scene by remember(start) { mutableStateOf<BenchmarkScene?>(null) }
    var failed by remember(start) { mutableStateOf(!supportsGles3(context)) }
    var snapshot by remember(start) { mutableStateOf<BenchmarkRenderer.Snapshot?>(null) }
    var system by remember(start) { mutableStateOf<SystemLoad?>(null) }
    BackHandler(onBack = onClose)
    LaunchedEffect(start) {
        if (!failed) scene = withContext(Dispatchers.Default) { BenchmarkScene(start.image, start.headingDeg, start.tone) }
    }
    LaunchedEffect(start) {
        val meter = SystemMeter(context)
        while (true) {
            delay(1000)
            system = withContext(Dispatchers.Default) { meter.read() }
        }
    }
    val density = LocalDensity.current
    // 札を重ねない、計測欄と閉じるボタンと出典。
    val covered = remember(start) { mutableStateMapOf<String, PanoramaLabels.Area>() }
    fun Modifier.covers(key: String) = onGloballyPositioned {
        val b = it.boundsInRoot()
        val d = density.density.toDouble()
        covered[key] = PanoramaLabels.Area(b.left / d, b.top / d, b.right / d, b.bottom / d)
    }
    // 下の画面の操作に触れないよう、タップを受け止める。
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }) {
        val ready = scene
        if (ready != null && !failed) {
            val renderer = remember(ready) { BenchmarkRenderer(ready, { s -> snapshot = s }, { failed = true }) }
            val view = remember(ready) { BenchmarkView(context, renderer) }
            // 山頂を調べるのに時間がかかるので、飛行を始めてから山名を足す。
            LaunchedEffect(ready) {
                val labels = withContext(Dispatchers.Default) {
                    val peaks = DronePeaks(start.mountains, ready.terrain, start.image.latitude, start.image.longitude)
                    with(density) {
                        BenchmarkLabels(peaks, start.tone.dark, this.density, (13 * start.textScale).sp.toPx(), (14 * start.textScale).sp.toPx(), start.maxPeaks)
                    }
                }
                snapshotFlow { covered.values.toList() }.collect {
                    labels.avoid = it
                    renderer.labels = labels
                }
            }
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(view, lifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) view.onResume()
                    if (event == Lifecycle.Event.ON_PAUSE) view.onPause()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            AndroidView(
                factory = { view },
                modifier = Modifier.fillMaxSize()
                    .pointerInput(view) { detectTapGestures { view.steer { toggle() } } }
                    .pointerInput(view) {
                        val velocity = VelocityTracker()
                        val release = {
                            val aspect = size.width.toDouble() / size.height
                            val speed = velocity.calculateVelocity().x.toDouble() / size.width
                            view.steer { release(speed, aspect) }
                        }
                        detectHorizontalDragGestures(
                            onDragStart = { velocity.resetTracking() },
                            onDragEnd = release,
                            onDragCancel = release,
                        ) { change, amount ->
                            velocity.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            val aspect = size.width.toDouble() / size.height
                            val fraction = amount.toDouble() / size.width
                            view.steer { drag(fraction, aspect) }
                        }
                    },
            )
        }
        Box(Modifier.fillMaxSize().windowInsetsPadding(insets)) {
            val message = if (failed) R.string.benchmark_unavailable else R.string.benchmark_preparing
            if (failed || snapshot == null) {
                Text(stringResource(message), color = Color.White, modifier = Modifier.align(Alignment.Center).panel())
            }
            snapshot?.takeUnless { failed }?.let {
                BenchmarkPanel(it, system, ready?.triangles ?: 0, Modifier.align(Alignment.TopStart).padding(8.dp).covers("panel"))
            }
            RoundMapButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).covers("close").size(44.dp)) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_close))
            }
            Column(Modifier.align(Alignment.BottomEnd).padding(8.dp).covers("credit"), horizontalAlignment = Alignment.End) {
                val style = MaterialTheme.typography.labelSmall.copy(
                    color = Color.White, fontWeight = FontWeight.Medium, shadow = Shadow(Color.Black.copy(alpha = 0.9f), blurRadius = 6f),
                )
                attributions.forEach { AttributionLine(it, style) }
            }
        }
    }
}

private fun Modifier.panel() =
    background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)

/** 計測の一覧。 */
@Composable
private fun BenchmarkPanel(snapshot: BenchmarkRenderer.Snapshot, system: SystemLoad?, triangles: Int, modifier: Modifier) {
    val m = snapshot.meter
    val none = stringResource(R.string.benchmark_unmeasured)
    val gpuMs = m.gpuMs
    val gpuPercent = m.gpuPercent
    val rows = listOf(
        R.string.benchmark_fps to stringResource(R.string.benchmark_fps_value, m.fps, m.averageFps, m.lowFps),
        R.string.benchmark_frame to stringResource(R.string.benchmark_frame_value, m.frameMs, m.worstMs),
        R.string.benchmark_gpu to
            if (gpuMs != null && gpuPercent != null) stringResource(R.string.benchmark_load_value, gpuMs, gpuPercent.roundToInt()) else none,
        R.string.benchmark_cpu to stringResource(R.string.benchmark_load_value, m.cpuMs, system?.cpuPercent ?: 0),
        R.string.benchmark_labels to stringResource(R.string.benchmark_labels_value, snapshot.labels, snapshot.labelMs),
        R.string.benchmark_memory to stringResource(R.string.benchmark_memory_value, system?.memoryMb ?: 0),
        R.string.benchmark_thermal to (system?.thermal?.let { stringResource(it) } ?: none),
        R.string.benchmark_size to stringResource(R.string.benchmark_size_value, snapshot.width, snapshot.height, triangles / 10_000),
        R.string.benchmark_elapsed to
            stringResource(R.string.benchmark_elapsed_value, snapshot.seconds.toInt(), snapshot.lap),
    )
    // 数字が変わっても幅が揺れないよう、数字の幅をそろえる。
    val style = TextStyle(color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum")
    // 端末の文字を大きくしていても見出しが折れないよう、3 文字と少しの幅にする。大きい sp は拡大が抑えられるので、文字の大きさから求める。
    val labelWidth = with(LocalDensity.current) { style.fontSize.toDp() * 3.5f }
    Column(modifier.panel()) {
        for ((label, value) in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(label), style = style.copy(color = Color.White.copy(alpha = 0.7f)), softWrap = false, modifier = Modifier.width(labelWidth).alignByBaseline())
                Text(value, style = style, modifier = Modifier.alignByBaseline())
            }
        }
    }
}

/** アプリ全体の負荷。[cpuPercent] は 1 コアを使い切って 100%。[thermal] は発熱の文言で、測れない端末では null。 */
private class SystemLoad(val cpuPercent: Int, val memoryMb: Int, val thermal: Int?)

private class SystemMeter(context: Context) {
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val pageBytes = Os.sysconf(OsConstants._SC_PAGESIZE)
    private var cpuMs = Process.getElapsedCpuTime()
    private var wallMs = SystemClock.elapsedRealtime()

    fun read(): SystemLoad {
        val cpu = Process.getElapsedCpuTime()
        val wall = SystemClock.elapsedRealtime()
        val percent = (cpu - cpuMs) * 100 / (wall - wallMs).coerceAtLeast(1)
        cpuMs = cpu
        wallMs = wall
        // 2 番目の値が、実際に使っているメモリのページ数。
        val pages = File("/proc/self/statm").readText().split(' ').getOrNull(1)?.toLongOrNull() ?: 0
        val thermal = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) null else when (power.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> R.string.benchmark_thermal_normal
            PowerManager.THERMAL_STATUS_LIGHT, PowerManager.THERMAL_STATUS_MODERATE -> R.string.benchmark_thermal_light
            PowerManager.THERMAL_STATUS_SEVERE -> R.string.benchmark_thermal_high
            else -> R.string.benchmark_thermal_critical
        }
        return SystemLoad(percent.toInt(), (pages * pageBytes / (1024 * 1024)).toInt(), thermal)
    }
}

private fun supportsGles3(context: Context): Boolean =
    (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo.reqGlEsVersion >= 0x30000

private class BenchmarkView(context: Context, private val renderer: BenchmarkRenderer) : GLSurfaceView(context) {
    init {
        setEGLContextClientVersion(3)
        // 奥行きは自前の描画先に持つので、画面の側には要らない。
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        preserveEGLContextOnPause = true
        keepScreenOn = true
        setRenderer(renderer)
    }

    /** 操作を描画のスレッドへ渡す。 */
    fun steer(action: BenchmarkPilot.() -> Unit) = queueEvent { renderer.pilot.action() }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        // 端末の出せるいちばん速い更新で描き、上限で余裕が隠れないようにする。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.supportedModes?.maxOfOrNull { it.refreshRate }?.let {
                holder.surface.setFrameRate(it, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
    }
}
