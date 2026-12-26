// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.withFrameNanos
import io.github.shohei0205.yamamuki.core.Fling
import io.github.shohei0205.yamamuki.core.PinchFling
import io.github.shohei0205.yamamuki.core.PlanOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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

    fun stop() {
        job?.cancel()
        job = null
    }

    /** 指を離したときの速さ [velocity](dp/秒)で動かし始め、描き直すたびに [step] へ前からの動き(dp)を渡す。 */
    fun start(velocity: PlanOffset, releasedAt: Double? = null, step: (dx: Double, dy: Double) -> Unit) {
        stop()
        val fling = Fling.of(velocity) ?: return
        var last = PlanOffset(0.0, 0.0)
        run(fling.durationS, releasedAt) { elapsed ->
            val offset = fling.offsetAt(elapsed)
            step(offset.x - last.x, offset.y - last.y)
            last = offset
        }
    }

    /**
     * 二本指の操作のあとの慣性 [fling] で動かし始め、描き直すたびに [step] へ前からの倍率と角度(°)を渡す。null なら動かさない。
     * [step] は、拡縮で表示が変わったかを返す。限界に当たって変わらず、回転も残っていなければ終える(止まって見えるのに、
     * 次のタップを慣性を止めるためのものとみなさないように)。
     */
    fun start(fling: PinchFling?, step: (zoom: Double, rotationDeg: Double) -> Boolean) {
        stop()
        if (fling == null) return
        var lastZoom = 1.0
        var lastRotation = 0.0
        run(fling.durationS) { elapsed ->
            val zoom = fling.zoomAt(elapsed)
            val rotation = fling.rotationAt(elapsed)
            val zoomStep = zoom / lastZoom
            val rotationStep = rotation - lastRotation
            lastZoom = zoom
            lastRotation = rotation
            val zoomed = step(zoomStep, rotationStep)
            if (zoomStep != 1.0 && !zoomed && rotationStep == 0.0) stop()
        }
    }

    /** 描き直すたびに、始めてからの秒数を [frame] へ渡す。[durationS] 秒たったら終わる。 */
    private fun run(durationS: Double, releasedAt: Double? = null, frame: (Double) -> Unit) {
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // 2D のドラッグでは指を離した時刻を使い、最初の描画機会から動かす。
            val began = releasedAt?.let { (it * 1_000_000_000).toLong() } ?: withFrameNanos { it }
            do {
                val elapsed = withFrameNanos { (it - began) / 1_000_000_000.0 }
                if (elapsed > 0) frame(elapsed)
            } while (elapsed < durationS)
        }
    }
}
