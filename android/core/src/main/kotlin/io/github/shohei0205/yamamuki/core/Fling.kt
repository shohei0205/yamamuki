// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** 境界を越えて引いた距離。上下は画面上の距離、拡縮は倍率の自然対数で扱う。 */
data class EdgePull(val distance: Double = 0.0, val anchor: PlanOffset? = null) {
    /** 指を戻すときは、境界の外に出た分を先に戻す。 */
    fun move(delta: Double, range: ClosedFloatingPointRange<Double>): Pair<Double, EdgePull> {
        if (!delta.isFinite() || range.start == range.endInclusive) return 0.0 to EdgePull()
        val requested = distance + delta
        val applied = requested.coerceIn(range)
        return applied to EdgePull(requested - applied)
    }

    fun zoom(factor: Double, span: Double, panorama: Boolean, midpoint: PlanOffset? = null): Pair<Double, EdgePull> {
        if (factor <= 0 || !factor.isFinite()) return 1.0 to this
        val near = if (panorama) PanoramaScreen.MIN_FOV_DEG else DialGeometry.MIN_RANGE_KM
        val far = if (panorama) PanoramaScreen.MAX_FOV_DEG else DialGeometry.MAX_RANGE_KM
        val (step, pull) = move(ln(factor), ln(span / far)..ln(span / near))
        // 限界に着いたときの指の中点を、戻り切るまで拡縮の中心にする。
        return exp(step) to if (pull.distance == 0.0) pull else pull.copy(anchor = anchor ?: midpoint)
    }

    /** 引くほど重くし、表示上のずれを limit 以内に抑える。 */
    fun offset(limit: Double) = if (limit > 0) distance / (1.5 + abs(distance) / limit) else 0.0
    val scale: Double get() = exp(offset(0.24))

    /** 拡縮しても中点の下の地図が動かないよう、描画原点を補正する。 */
    fun mapShift(): PlanOffset {
        val point = anchor ?: return PlanOffset(0.0, 0.0)
        return PlanOffset(point.x * (1 - scale), point.y * (1 - scale))
    }

    /** 境界に着いた速さを引き継ぎ、臨界減衰で戻す。 */
    fun returning(seconds: Double, speed: Double): EdgePull {
        if (seconds >= RETURN_S) return EdgePull()
        val v = if (speed * distance > 0) speed else 0.0
        val t = 24 * seconds
        return copy(distance = (distance * (1 + t) + v * seconds) * exp(-t))
    }

    companion object {
        const val RETURN_S = 0.45
    }
}

/** 二本指を置いてからの回転を追い、拡縮の限界では小さなねじれだけを無視する。 */
class MapRotation {
    private var totalDeg = 0.0
    private var rotating = false

    fun step(angle: Double, pull: EdgePull): Double {
        if (!angle.isFinite()) return 0.0
        totalDeg += angle
        // 一度回し始めたら、限界に達したり逆向きに回したりしても止めない。
        if (abs(totalDeg) >= 3.0) rotating = true
        return if (pull.distance == 0.0 || rotating) angle else 0.0
    }
}

/** ドラッグ中の指の位置から、離したときの速さを求める。位置は dp(iOS は pt)、時刻は秒。 */
class SwipeVelocity {
    private class Sample(val time: Double, val x: Double, val y: Double)

    private val samples = ArrayDeque<Sample>()

    fun add(timeS: Double, x: Double, y: Double) {
        samples.addLast(Sample(timeS, x, y))
        // 指の位置が届く間隔が [WINDOW_S] より長くても速さを求められるよう、最後の 2 点は残す。
        while (samples.size > 2 && samples.first().time < timeS - WINDOW_S) samples.removeFirst()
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
        /** 速さを求めるのに使う、直近の時間(秒)。長いと、加速しながら離したときに実際より遅くなる。 */
        const val WINDOW_S = 0.05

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
        const val DECAY_S = 0.15

        /** これより遅く離したら、慣性を付けない(dp/秒)。位置を細かく合わせたいときに流れないようにする。 */
        const val MIN_SPEED = 120.0

        /** 速さの上限(dp/秒)。強く払っても行き過ぎないようにする。 */
        const val MAX_SPEED = 6000.0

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

/**
 * 二本指の操作(拡大・縮小と回転)の動きから、離したときの慣性([PinchFling])を求める。時刻は秒。
 * 二本の指は少しずれて離れるので、1 本目が離れた時点の速さを使う。
 */
class PinchVelocity {
    private var moves = SwipeVelocity()
    private var logZoom = 0.0
    private var rotation = 0.0
    private var liftedAt: Double? = null
    private var lifted = PlanOffset(0.0, 0.0)

    /** 直前からの拡大の倍率 [zoom] と、回した角度 [rotationDeg]。 */
    fun add(timeS: Double, zoom: Double, rotationDeg: Double) {
        if (!zoom.isFinite() || zoom <= 0 || !rotationDeg.isFinite()) return
        if (zoom == 1.0 && rotationDeg == 0.0) return
        logZoom += ln(zoom)
        rotation += rotationDeg
        moves.add(timeS, logZoom, rotation)
    }

    /**
     * 触れている指の数が [from] から [to] になった。二本指でなくなったら、そのときの速さを覚える。
     * 二本以上のまま増減したら、操作を始め直したとみなし、前の動きは使わない。
     */
    fun fingersChanged(from: Int, to: Int, timeS: Double) {
        if (from == to) return
        if (to >= 2) {
            moves = SwipeVelocity()
            liftedAt = null
        } else if (from >= 2) {
            lifted = moves.at(timeS)
            liftedAt = timeS
        }
    }

    /** 時刻 [timeS] に最後の指が離れたときの慣性。遅かった、または 1 本を残して止めていたときは null。 */
    fun flingAt(timeS: Double): PinchFling? {
        val at = liftedAt ?: return null
        return if (timeS - at > LIFT_GAP_S) null else PinchFling.of(lifted.x, lifted.y)
    }

    private companion object {
        /** 1 本目が離れてから最後の指が離れるまでがこれ(秒)より長ければ、慣性を付けない。 */
        const val LIFT_GAP_S = 0.15
    }
}

/**
 * 二本指の操作のあとの、拡大・縮小と回転の慣性。[Fling] と同じように、だんだん遅くなって止まる。
 * 拡大・縮小は倍率の自然対数で扱い、拡大と縮小が同じ効き具合になるようにする。
 * 片方だけがゆっくりなら、そちらは流さない(拡大しただけで地図が回らないように)。
 */
class PinchFling private constructor(private val zoomSpeed: Double, private val rotationSpeed: Double) {
    private val zoomS = duration(zoomSpeed, STOP_ZOOM_SPEED, Fling.DECAY_S)
    private val rotationS = duration(rotationSpeed, STOP_ROTATION_SPEED, ROTATION_DECAY_S)

    /** 止まるまでの時間(秒)。 */
    val durationS: Double = max(zoomS, rotationS)

    /** 指を離してから [timeS] 秒後までに拡大した倍率。 */
    fun zoomAt(timeS: Double): Double = exp(zoomSpeed * travelled(timeS, zoomS, Fling.DECAY_S))

    /** 指を離してから [timeS] 秒後までに回った角度(°)。 */
    fun rotationAt(timeS: Double): Double = rotationSpeed * travelled(timeS, rotationS, ROTATION_DECAY_S)

    companion object {
        /** 回転の速さが約 37 % に減るまでの時間(秒)。拡大・縮小と同じだと回り過ぎるので、半分にする。 */
        const val ROTATION_DECAY_S = Fling.DECAY_S / 2

        /** これより遅く離したら流さない。倍率の自然対数(毎秒)と、角度(°/秒)。 */
        const val MIN_ZOOM_SPEED = 0.5
        const val MIN_ROTATION_SPEED = 45.0

        /** 速さの上限。拡大・縮小は約 2.4 倍、回転は約 54° まで流れる。 */
        const val MAX_ZOOM_SPEED = 6.0
        const val MAX_ROTATION_SPEED = 720.0

        /** ここまで遅くなったら止める。 */
        const val STOP_ZOOM_SPEED = 0.05
        const val STOP_ROTATION_SPEED = 5.0

        /** 離したときの、倍率の自然対数の速さ [zoomSpeed](毎秒)と回す速さ [rotationSpeed](°/秒)からの慣性。どちらも遅ければ null。 */
        fun of(zoomSpeed: Double, rotationSpeed: Double): PinchFling? {
            val zoom = limited(zoomSpeed, MIN_ZOOM_SPEED, MAX_ZOOM_SPEED)
            val rotation = limited(rotationSpeed, MIN_ROTATION_SPEED, MAX_ROTATION_SPEED)
            return if (zoom == 0.0 && rotation == 0.0) null else PinchFling(zoom, rotation)
        }

        private fun limited(speed: Double, min: Double, max: Double): Double =
            if (!speed.isFinite() || abs(speed) < min) 0.0 else speed.coerceIn(-max, max)

        private fun duration(speed: Double, stop: Double, decayS: Double): Double =
            if (speed == 0.0) 0.0 else decayS * ln(abs(speed) / stop)

        private fun travelled(timeS: Double, durationS: Double, decayS: Double): Double =
            decayS * (1 - exp(-timeS.coerceIn(0.0, durationS) / decayS))
    }
}
