// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.exp

/**
 * 飛行ベンチマークの操作。ふだんは [BenchmarkFlight] の道筋を進み、左右のスワイプで、その時の距離と高さのまま中心のまわりを回る。
 * 遠くの景色が指に付いてくる速さで回し、指を離すと少し滑って止まる。iOS の BenchmarkPilot と同じ。
 */
class BenchmarkPilot {
    /** 飛行の道筋を進んだ時間(秒)。 */
    var time = 0.0
        private set

    /** 道筋から時計回りに回した角度(°)。 */
    var turnDeg = 0.0
        private set

    /** 道筋を進んでいるか。スワイプすると止まる。 */
    var flying = true
        private set

    private var glide = 0.0

    /** 指を右へ、画面の幅の [fraction] だけ動かした。[aspect] は画面の幅÷高さ。 */
    fun drag(fraction: Double, aspect: Double) {
        flying = false
        glide = 0.0
        turnDeg -= fraction * BenchmarkFlight.fovDeg(aspect)
    }

    /** 右へ毎秒、画面の幅の [fractionPerSecond] の速さで指を離した。 */
    fun release(fractionPerSecond: Double, aspect: Double) {
        glide = (-fractionPerSecond * BenchmarkFlight.fovDeg(aspect)).coerceIn(-MAX_GLIDE, MAX_GLIDE)
    }

    /** 飛行を止める。止まっていれば、今の向きから続ける。 */
    fun toggle() {
        flying = !flying
        glide = 0.0
    }

    /** [interval] 秒進める。 */
    fun advance(interval: Double) {
        if (flying) time += interval
        val kept = exp(-interval / GLIDE_SECONDS)
        turnDeg += glide * GLIDE_SECONDS * (1 - kept)
        glide *= kept
        if (abs(glide) < STOP_GLIDE) glide = 0.0
    }

    companion object {
        /** 滑る速さが約 4 割に落ちるまでの時間(秒)。 */
        const val GLIDE_SECONDS = 0.4

        /** 滑る速さの上限と、止まったとみなす速さ(°/秒)。 */
        internal const val MAX_GLIDE = 180.0
        private const val STOP_GLIDE = 0.2
    }
}
