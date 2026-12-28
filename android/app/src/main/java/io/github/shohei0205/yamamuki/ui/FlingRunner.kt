// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import io.github.shohei0205.yamamuki.core.EdgePull
import io.github.shohei0205.yamamuki.core.Fling
import io.github.shohei0205.yamamuki.core.MapRotation
import io.github.shohei0205.yamamuki.core.PinchFling
import io.github.shohei0205.yamamuki.core.PlanOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.ln

/** フリックのあとの慣性([Fling])と、二本指の操作のあとの慣性([PinchFling])を、画面の描き直しに合わせて進める。 */
class FlingRunner(private val scope: CoroutineScope) {
    private var job: Job? = null

    /** 今の指が、慣性の動きを止めるために触れたものか。そのまま離しても、山名などのタップとみなさない。 */
    var stoppedByTouch = false
        private set

    /** 指が触れた。慣性で動いていたら止める。 */
    fun touchDown() {
        stoppedByTouch = job?.isActive == true
        stop()
    }

    var mapRotation = MapRotation()
        private set
    var zoomPull by mutableStateOf(EdgePull())
        private set
    var tiltPull by mutableStateOf(EdgePull())
        private set

    fun zoom(factor: Double, span: Double, panorama: Boolean, midpoint: PlanOffset? = null): Double {
        tiltPull = EdgePull()
        val (step, pull) = zoomPull.zoom(factor, span, panorama, midpoint)
        zoomPull = pull
        return step
    }

    fun tilt(dy: Double, range: ClosedFloatingPointRange<Double>): Double {
        val (step, pull) = tiltPull.move(dy, range)
        tiltPull = pull
        return step
    }

    fun stop() {
        job?.cancel()
        job = null
        mapRotation = MapRotation()
        zoomPull = EdgePull()
        tiltPull = EdgePull()
    }

    fun start(velocity: PlanOffset, step: (Double, Double) -> Unit) {
        val fling = Fling.of(velocity)
        var last = PlanOffset(0.0, 0.0)
        run(fling?.durationS ?: 0.0, false) { time, returning ->
            val offset = fling?.offsetAt(time) ?: last
            val dx = offset.x - last.x
            val dy = offset.y - last.y
            last = offset
            if (dx != 0.0 || !returning) step(dx, if (returning) 0.0 else dy)
            dy to (dx != 0.0)
        }
    }

    fun start(fling: PinchFling?, step: (Double, Double) -> Unit) {
        // 上下に引いたまま二本目の指を添え、ピンチせずに離したとき。
        if (tiltPull.distance != 0.0) {
            start(PlanOffset(0.0, 0.0)) { _, _ -> }
            return
        }
        var lastZoom = 1.0
        var lastRotation = 0.0
        run(fling?.durationS ?: 0.0, true) { time, returning ->
            val zoom = fling?.zoomAt(time) ?: lastZoom
            val rotation = fling?.rotationAt(time) ?: lastRotation
            val factor = zoom / lastZoom
            val angle = rotation - lastRotation
            lastZoom = zoom
            lastRotation = rotation
            if (!returning || angle != 0.0) step(if (returning) 1.0 else factor, angle)
            ln(factor) to (angle != 0.0)
        }
    }

    /** 境界でバネに切り替える。上下の端では横移動を、拡縮の端では回転を続ける。 */
    private fun run(duration: Double, zoom: Boolean, frame: (Double, Boolean) -> Pair<Double, Boolean>) {
        job?.cancel()
        fun pull() = if (zoom) zoomPull else tiltPull
        var initial = pull()
        if (duration == 0.0 && initial.distance == 0.0) return
        job = scope.launch {
            var hit = if (initial.distance != 0.0) 0.0 else Double.POSITIVE_INFINITY
            var speed = 0.0
            var previous = 0.0
            val began = withFrameNanos { it }
            while (true) {
                val time = withFrameNanos { (it - began) / 1e9 }
                if (time <= previous) continue
                val (delta, other) = frame(time, hit.isFinite())
                if (previous == 0.0 && hit == 0.0) speed = delta / time
                if (!hit.isFinite() && pull().distance != 0.0) {
                    initial = pull()
                    hit = time
                    speed = delta / (time - previous)
                }
                previous = time
                if (hit.isFinite()) {
                    val next = initial.returning(time - hit, speed)
                    if (zoom) zoomPull = next else tiltPull = next
                    if (next.distance == 0.0 && !other) break
                } else if (time >= duration) break
            }
        }
    }
}
