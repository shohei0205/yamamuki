// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.runtime.withFrameNanos
import io.github.shohei0205.yamamuki.core.Fling
import io.github.shohei0205.yamamuki.core.PlanOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** フリックのあとの慣性([Fling])を、画面の描き直しに合わせて進める。 */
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
    fun start(velocity: PlanOffset, step: (dx: Double, dy: Double) -> Unit) {
        stop()
        val fling = Fling.of(velocity) ?: return
        job = scope.launch {
            val began = withFrameNanos { it }
            var last = PlanOffset(0.0, 0.0)
            do {
                val elapsed = withFrameNanos { (it - began) / 1_000_000_000.0 }
                val offset = fling.offsetAt(elapsed)
                step(offset.x - last.x, offset.y - last.y)
                last = offset
            } while (elapsed < fling.durationS)
        }
    }
}
