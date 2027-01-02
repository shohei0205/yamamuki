// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 飛行ベンチマークの計測の集計。1 コマごとの時間を受け取り、直近 1 秒ほどの値と、始めてからの値を出す。
/// 描画と GPU の完了は別のスレッドで届くので、呼ぶ側で排他する。Android の FrameMeter と同じ。
public struct FrameMeter: Sendable {
    /// 画面に出す値。時間はミリ秒。計測していなければ nil。
    public struct Snapshot: Equatable, Sendable {
        /// 直近の毎秒のコマ数と、始めてからの平均。
        public let fps, averageFps: Double
        /// コマの間隔の長い方から 1% の境目を、毎秒のコマ数にしたもの。引っかかりの目安。
        public let lowFps: Double
        /// 直近のコマの間隔の平均と最大。
        public let frameMs, worstMs: Double
        /// 直近の 1 コマに CPU で描画の命令を作った時間と、GPU で描いた時間の平均。
        public let cpuMs: Double
        public let gpuMs: Double?

        /// GPU が描いていた時間の割合(%)。
        public var gpuPercent: Double? { gpuMs.map { min(100, $0 * fps / 10) } }
    }

    /// 始めの、シェーダーや地形の転送で乱れるあいだ(秒)は、始めてからの値に入れない。
    static let warmUpSeconds = 1.0
    /// これより長く空いたら(秒)、アプリが裏に回っていたとみなして数えない。
    static let gapSeconds = 1.0
    private static let bucketMs = 0.1

    private var elapsed = 0.0
    private var windowFrames = 0, windowSeconds = 0.0, windowWorst = 0.0, windowCpuMs = 0.0
    private var windowGpuMs = 0.0, windowGpuFrames = 0
    private var frames = 0, total = 0.0
    /// コマの間隔ごとの数。0.1 ミリ秒刻み。
    private var histogram = [Int](repeating: 0, count: Int((gapSeconds * 1000 / bucketMs).rounded()) + 1)

    public init() {}

    /// 前のコマから `interval` 秒で出したコマ。`cpuMs` は描画の命令を作った時間。
    public mutating func add(interval: Double, cpuMs: Double) {
        guard interval > 0, interval <= Self.gapSeconds else { return }
        elapsed += interval
        windowFrames += 1
        windowSeconds += interval
        windowWorst = max(windowWorst, interval)
        windowCpuMs += cpuMs
        guard elapsed > Self.warmUpSeconds else { return }
        frames += 1
        total += interval
        histogram[min(histogram.count - 1, Int((interval * 1000 / Self.bucketMs).rounded()))] += 1
    }

    /// GPU で 1 コマを描き終えた時間。
    public mutating func addGpu(ms: Double) {
        guard ms > 0 else { return }
        windowGpuMs += ms
        windowGpuFrames += 1
    }

    /// 前に取り出してからの値をまとめ、次の区切りを始める。1 コマも出していなければ nil。
    public mutating func take() -> Snapshot? {
        guard windowFrames > 0 else { return nil }
        let count = Double(windowFrames)
        let fps = count / windowSeconds
        let result = Snapshot(
            fps: fps, averageFps: frames > 0 ? Double(frames) / total : fps, lowFps: frames > 0 ? 1000 / slowMs() : 1 / windowWorst,
            frameMs: windowSeconds * 1000 / count, worstMs: windowWorst * 1000, cpuMs: windowCpuMs / count,
            gpuMs: windowGpuFrames > 0 ? windowGpuMs / Double(windowGpuFrames) : nil)
        (windowFrames, windowSeconds, windowWorst, windowCpuMs, windowGpuMs, windowGpuFrames) = (0, 0, 0, 0, 0, 0)
        return result
    }

    private func slowMs() -> Double {
        var left = max(1, Int((Double(frames) * 0.01).rounded(.up)))
        for i in histogram.indices.reversed() {
            left -= histogram[i]
            if left <= 0 { return max(Self.bucketMs, Double(i) * Self.bucketMs) }
        }
        return Self.bucketMs
    }
}
