// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 飛行ベンチマークの計測の集計。1 コマごとの時間を受け取り、直近 1 秒ほどの値と、始めてからの値を出す。
 * 1 つのスレッドから使う。iOS の FrameMeter と同じ。
 */
class FrameMeter {
    /**
     * 画面に出す値。時間はミリ秒。[fps] は直近の毎秒のコマ数、[averageFps] は始めてからの平均。[lowFps] は、コマの間隔の長い方から
     * 1% の境目を毎秒のコマ数にしたもので、引っかかりの目安。[frameMs]・[worstMs] は直近のコマの間隔の平均と最大。
     * [cpuMs] は直近の 1 コマに CPU で描画の命令を作った時間、[gpuMs] は GPU で描いた時間の平均で、計測していなければ null。
     */
    data class Snapshot(
        val fps: Double,
        val averageFps: Double,
        val lowFps: Double,
        val frameMs: Double,
        val worstMs: Double,
        val cpuMs: Double,
        val gpuMs: Double?,
    ) {
        /** GPU が描いていた時間の割合(%)。 */
        val gpuPercent: Double? get() = gpuMs?.let { min(100.0, it * fps / 10) }
    }

    private var elapsed = 0.0
    private var windowFrames = 0
    private var windowSeconds = 0.0
    private var windowWorst = 0.0
    private var windowCpuMs = 0.0
    private var windowGpuMs = 0.0
    private var windowGpuFrames = 0
    private var frames = 0
    private var total = 0.0

    /** コマの間隔ごとの数。0.1 ミリ秒刻み。 */
    private val histogram = IntArray((GAP_SECONDS * 1000 / BUCKET_MS).roundToInt() + 1)

    /** 前のコマから [interval] 秒で出したコマ。[cpuMs] は描画の命令を作った時間。 */
    fun add(interval: Double, cpuMs: Double) {
        if (interval <= 0 || interval > GAP_SECONDS) return
        elapsed += interval
        windowFrames++
        windowSeconds += interval
        windowWorst = max(windowWorst, interval)
        windowCpuMs += cpuMs
        if (elapsed <= WARM_UP_SECONDS) return
        frames++
        total += interval
        histogram[min(histogram.size - 1, (interval * 1000 / BUCKET_MS).roundToInt())]++
    }

    /** GPU で 1 コマを描き終えた時間。 */
    fun addGpu(ms: Double) {
        if (ms <= 0) return
        windowGpuMs += ms
        windowGpuFrames++
    }

    /** 前に取り出してからの値をまとめ、次の区切りを始める。1 コマも出していなければ null。 */
    fun take(): Snapshot? {
        if (windowFrames == 0) return null
        val fps = windowFrames / windowSeconds
        val result = Snapshot(
            fps = fps,
            averageFps = if (frames > 0) frames / total else fps,
            lowFps = if (frames > 0) 1000 / slowMs() else 1 / windowWorst,
            frameMs = windowSeconds * 1000 / windowFrames,
            worstMs = windowWorst * 1000,
            cpuMs = windowCpuMs / windowFrames,
            gpuMs = if (windowGpuFrames > 0) windowGpuMs / windowGpuFrames else null,
        )
        windowFrames = 0
        windowSeconds = 0.0
        windowWorst = 0.0
        windowCpuMs = 0.0
        windowGpuMs = 0.0
        windowGpuFrames = 0
        return result
    }

    private fun slowMs(): Double {
        var left = max(1, ceil(frames * 0.01).toInt())
        for (i in histogram.indices.reversed()) {
            left -= histogram[i]
            if (left <= 0) return max(BUCKET_MS, i * BUCKET_MS)
        }
        return BUCKET_MS
    }

    private companion object {
        /** 始めの、シェーダーや地形の転送で乱れるあいだ(秒)は、始めてからの値に入れない。 */
        const val WARM_UP_SECONDS = 1.0

        /** これより長く空いたら(秒)、アプリが裏に回っていたとみなして数えない。 */
        const val GAP_SECONDS = 1.0
        const val BUCKET_MS = 0.1
    }
}
