// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min

/** ドラッグ中の指の位置から、離したときの速さを求める。位置は dp(iOS は pt)、時刻は秒。 */
class SwipeVelocity {
    private class Sample(val time: Double, val x: Double, val y: Double)

    private val samples = ArrayDeque<Sample>()

    fun add(timeS: Double, x: Double, y: Double) {
        samples.addLast(Sample(timeS, x, y))
        while (samples.first().time < timeS - WINDOW_S) samples.removeFirst()
    }

    /** 時刻 [timeS] に指を離したときの速さ(1 秒あたり)。離す前に指を止めていたら 0。 */
    fun at(timeS: Double): PlanOffset {
        val first = samples.firstOrNull() ?: return PlanOffset(0.0, 0.0)
        val last = samples.last()
        val elapsed = last.time - first.time
        if (elapsed <= 0 || timeS - last.time > STILL_S) return PlanOffset(0.0, 0.0)
        return PlanOffset((last.x - first.x) / elapsed, (last.y - first.y) / elapsed)
    }

    private companion object {
        /** 速さを求めるのに使う、直近の時間(秒)。 */
        const val WINDOW_S = 0.1

        /** 最後に動いてからこれだけ(秒)たって離したら、止めてから離したとみなす。 */
        const val STILL_S = 0.05
    }
}

/**
 * フリックして指を離したあとの、慣性での動き。速さは時間とともに指数で減り、[STOP_SPEED] まで落ちたら止まる。
 * 地図の移動(2D)と、眺望の左右の向き(3D)に使う。
 */
class Fling private constructor(private val vx: Double, private val vy: Double) {
    /** 止まるまでの時間(秒)。 */
    val durationS: Double = DECAY_S * ln(hypot(vx, vy) / STOP_SPEED)

    /** 指を離してから [timeS] 秒後までに動いた量(dp)。 */
    fun offsetAt(timeS: Double): PlanOffset {
        val travelled = DECAY_S * (1 - exp(-timeS.coerceIn(0.0, durationS) / DECAY_S))
        return PlanOffset(vx * travelled, vy * travelled)
    }

    companion object {
        /** 速さが約 37 % に減るまでの時間(秒)。 */
        const val DECAY_S = 0.325

        /** これより遅く離したら、慣性を付けない(dp/秒)。位置を細かく合わせたいときに流れないようにする。 */
        const val MIN_SPEED = 120.0

        /** 速さの上限(dp/秒)。強く払っても行き過ぎないようにする。 */
        const val MAX_SPEED = 3000.0

        /** ここまで遅くなったら止める(dp/秒)。 */
        const val STOP_SPEED = 15.0

        /** 指を離したときの速さ [velocity] からの慣性。遅すぎる・求められないときは null。 */
        fun of(velocity: PlanOffset): Fling? {
            val speed = hypot(velocity.x, velocity.y)
            if (!speed.isFinite() || speed < MIN_SPEED) return null
            val scale = min(1.0, MAX_SPEED / speed)
            return Fling(velocity.x * scale, velocity.y * scale)
        }
    }
}
