// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 視点が動く 3D の画面に山名を出すときの、山の選び方。全部の山を毎コマ調べると重いので、候補は少し間をあけて選び直し、
/// 手前の地形に隠れるかは 1 コマに数座ずつ調べる。Android の DronePeaks と同じ。
public final class DronePeaks {
    public struct Peak: Sendable {
        public let mountain: Mountain
        /// 山頂の位置(東、北、標高。m)。
        public let summit: SIMD3<Double>
        let reliefM: Double
    }

    /// 画面に入る山。`peak` は `peaks` の番号、`x`・`y` は山頂の画面での位置。
    public struct Spot: Sendable {
        public let peak: Int
        public let x, y, priority: Double
        public let visible: Bool
    }

    /// 前もって残しておく山の数と、画面の候補の数。
    private static let maxPeaks = 1500
    private static let maxListed = 100
    /// 候補を選び直す間隔(秒)と、1 コマに見通しを調べる山の数。
    private static let listSeconds = 0.2
    private static let checksPerFrame = 10
    /// 視点が地点から離れる距離(m)。前もって山を選ぶときに、この分だけ近づくとみなす。
    private static let roamM = BenchmarkFlight.farM

    public let peaks: [Peak]
    private let terrain: DroneTerrain
    private var listed: [Int] = []
    private var listedAt: Double?
    private var visible: [Int: Bool] = [:]
    private var cursor = 0

    /// `latitude`・`longitude` は地形の中心。
    public init(_ mountains: [Mountain], terrain: DroneTerrain, latitude: Double, longitude: Double) {
        self.terrain = terrain
        let reach = terrain.grid.limitKm * 1000
        var found: [(peak: Peak, priority: Double)] = []
        for m in mountains {
            let p = GeoMath.localM(m.latitude, m.longitude, from: (latitude, longitude))
            guard max(abs(p.x), abs(p.y)) < reach else { continue }
            let summit = terrain.summit(east: p.x, north: p.y)
            let peak = Peak(mountain: m, summit: summit, reliefM: terrain.reliefM(summit))
            found.append((peak, Self.priority(peak, distanceM: max(1000, hypot(p.x, p.y) - Self.roamM))))
        }
        peaks = found.sorted { $0.priority > $1.priority }.prefix(Self.maxPeaks).map(\.peak)
    }

    /// 眺望(`PanoramaPeak.priority`)と同じく、山として見えている大きさが大きいほど、タグが多いほど先に出す。
    private static func priority(_ peak: Peak, distanceM: Double) -> Double {
        degrees(atan2(peak.reliefM, distanceM)) + TerrainPanorama.tagBonusDeg * Double(peak.mountain.tagCount)
    }

    /// 時刻 `time`(秒)に、画面の近くに写る山。`labels` は、この結果で出し入れする札。
    public func spots(_ camera: DroneCamera, width: Double, height: Double, time: Double, labels: DroneLabels) -> [Spot] {
        func place(_ i: Int, _ marginX: Double, _ marginY: Double) -> (x: Double, y: Double)? {
            let s = peaks[i].summit
            guard let at = camera.project(east: s.x, north: s.y, altitudeM: s.z, width: width, height: height),
                  at.x > -marginX, at.x < width + marginX, at.y > -marginY, at.y < height + marginY else { return nil }
            return at
        }
        func rank(_ i: Int) -> Double {
            let s = peaks[i].summit
            let dx = s.x - camera.east, dy = s.y - camera.north, dz = s.z - camera.altitudeM
            return Self.priority(peaks[i], distanceM: (dx * dx + dy * dy + dz * dz).squareRoot())
        }
        if listedAt.map({ time - $0 >= Self.listSeconds }) ?? true {
            listedAt = time
            let near = peaks.indices.filter { place($0, width / 2, height / 4) != nil }.map { ($0, rank($0)) }.sorted { $0.1 > $1.1 }
            // 描いている札は、急に消えないよう必ず残す。
            listed = near.enumerated().filter { $0.offset < Self.maxListed || labels.isDrawn(peaks[$0.element.0].mountain.id) }.map(\.element.0)
            let kept = Set(listed)
            visible = visible.filter { kept.contains($0.key) }
        }
        let shown = listed.compactMap { i in place(i, 80, 40).map { (peak: i, at: $0) } }
        for k in 0..<min(Self.checksPerFrame, shown.count) {
            let i = shown[(cursor + k) % shown.count].peak
            // 稜線すれすれの遠くの山で点滅しないよう、出している札は、少し深く隠れるまで残す。
            visible[i] = terrain.isVisible(peaks[i].summit, from: camera, slack: labels.isShown(peaks[i].mountain.id) ? 0.005 : 0.0015)
        }
        cursor = shown.isEmpty ? 0 : (cursor + Self.checksPerFrame) % shown.count
        return shown.map { Spot(peak: $0.peak, x: $0.at.x, y: $0.at.y, priority: rank($0.peak), visible: visible[$0.peak] ?? false) }
    }
}
