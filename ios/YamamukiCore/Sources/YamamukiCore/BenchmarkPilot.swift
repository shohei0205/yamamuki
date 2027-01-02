// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 飛行ベンチマークの操作。ふだんは `BenchmarkFlight` の道筋を進み、左右のスワイプで、その時の距離と高さのまま中心のまわりを回る。
/// 遠くの景色が指に付いてくる速さで回し、指を離すと少し滑って止まる。Android の BenchmarkPilot と同じ。
public struct BenchmarkPilot: Sendable {
    /// 滑る速さが約 4 割に落ちるまでの時間(秒)。
    public static let glideSeconds = 0.4
    /// 滑る速さの上限と、止まったとみなす速さ(°/秒)。
    static let maxGlide = 180.0
    private static let stopGlide = 0.2

    /// 飛行の道筋を進んだ時間(秒)。
    public private(set) var time = 0.0
    /// 道筋から時計回りに回した角度(°)。
    public private(set) var turnDeg = 0.0
    /// 道筋を進んでいるか。スワイプすると止まる。
    public private(set) var flying = true
    private var glide = 0.0

    public init() {}

    /// 指を右へ、画面の幅の `fraction` だけ動かした。`aspect` は画面の幅÷高さ。
    public mutating func drag(fraction: Double, aspect: Double) {
        flying = false
        glide = 0
        turnDeg -= fraction * BenchmarkFlight.fovDeg(aspect: aspect)
    }

    /// 右へ毎秒、画面の幅の `fractionPerSecond` の速さで指を離した。
    public mutating func release(fractionPerSecond: Double, aspect: Double) {
        glide = min(max(-fractionPerSecond * BenchmarkFlight.fovDeg(aspect: aspect), -Self.maxGlide), Self.maxGlide)
    }

    /// 飛行を止める。止まっていれば、今の向きから続ける。
    public mutating func toggle() {
        flying.toggle()
        glide = 0
    }

    /// `interval` 秒進める。
    public mutating func advance(_ interval: Double) {
        if flying { time += interval }
        let kept = exp(-interval / Self.glideSeconds)
        turnDeg += glide * Self.glideSeconds * (1 - kept)
        glide *= kept
        if abs(glide) < Self.stopGlide { glide = 0 }
    }
}
