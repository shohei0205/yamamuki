// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 空撮の動画と飛行ベンチマークでの、山名の札の出し入れ。Android の DroneLabels と同じ。眺望(`PanoramaLabelTracker`)と違い、見下ろすと地平線が画面の上に寄り、
/// 山頂も奥行きの方向に重なって動くので、どの山の名前か分かるよう、札は必ず山頂の真上に置く。
/// 置けない山の札は出さない。点滅しないよう、一度出した札は優先し、消した札はしばらく出し直さない。
public final class DroneLabels {
    /// 出したい札。`x`・`y` は山頂の画面での位置。
    public struct Candidate: Sendable {
        public let id: String
        public let x, y, width, height: Double
        /// 大きいほど先に出す。
        public let priority: Double
        /// 手前の地形に隠れずに見えているか。
        public let visible: Bool

        public init(id: String, x: Double, y: Double, width: Double, height: Double, priority: Double, visible: Bool = true) {
            self.id = id
            self.x = x
            self.y = y
            self.width = width
            self.height = height
            self.priority = priority
            self.visible = visible
        }
    }

    /// 描く札。`index` は候補の番号、`bottom` は札の下端。
    public struct Shown: Equatable, Sendable {
        public let index: Int
        public let bottom: Double
        public let alpha: Double
    }

    private struct Entry {
        /// 山頂から札の下端までの高さと、そこへ滑っている途中のずれ。
        var lift: Double
        var glide = 0.0
        var alpha: Double
        /// 出した時刻。
        let since: Double
        var leaving = false
        /// 消えたあと、しばらく出し直さないか。画面の端に出て消えた札は、戻ったらすぐに出し直す。
        var rests = true
    }

    /// 札の出し入れにかける時間(秒)。
    public struct Timing: Sendable {
        let fade: Double
        /// 消した札を出し直すまでの時間。
        let rest: Double
        /// 出した札を、後から見えてきた山に場所や数の枠を譲らずに残す時間。優先度が `hold` 倍を超える目立つ山には譲る。
        let hold: Double
        /// 今の動きで、これより早く画面から出る山は、新しく出さない。
        let minShown: Double
        /// 手前の尾根に見え隠れする遠くの山で点滅しないよう、これだけ見え続けてから出し、隠れてもこれだけは残す。
        let appear: Double
        let hidden: Double

        /// 動画。落ち着いて読めるよう、ゆっくり出し入れする。
        public static let video = Timing(fade: 0.4, rest: 4, hold: 4, minShown: 1.5, appear: 1, hidden: 1.5)
        /// 指で回す画面。止めたらすぐに読めるよう、早く出し入れする。
        public static let live = Timing(fade: 0.2, rest: 0.6, hold: 1.5, minShown: 0.3, appear: 0.15, hidden: 0.5)
    }

    private let timing: Timing
    private static let hold = 6.0
    private static let glideSeconds = 0.2
    /// 札の下端を置く、山頂からの高さ。低い方から試す。
    private static let lifts = [10.0, 32, 54, 76]
    /// 札の間と、画面の端からの間。
    private static let gap = 5.0
    private static let edge = 8.0
    /// 出している札の順を、この倍率で先にする。
    private static let keep = 1.5

    private var entries: [String: Entry] = [:]
    private var rested: [String: Double] = [:]
    /// 見え始めた時刻と、最後に見えた時刻。
    private var sight: [String: (since: Double, last: Double)] = [:]
    private var last: Double?
    /// 前のコマでの山頂の位置。
    private var lastPoints: [String: (x: Double, y: Double)] = [:]

    public init(_ timing: Timing = .video) { self.timing = timing }

    /// 札を出しているか(消えかけは含まない)。
    public func isShown(_ id: String) -> Bool { entries[id]?.leaving == false }

    /// 札を描いているか(消えかけも含む)。
    public func isDrawn(_ id: String) -> Bool { entries[id] != nil }

    /// 時刻 `time`(秒)の札。`avoid` には、札も山頂も重ねない所を渡す。
    public func update(time: Double, candidates: [Candidate], width: Double, height: Double, maxCount: Int,
                       avoid: [PanoramaLabels.Area]) -> [Shown] {
        let dt = last.map { max(0, time - $0) }
        last = time
        rested = rested.filter { time - $0.value < timing.rest }
        // 画面の外へ出た山は、すぐに忘れる。
        let known = Set(candidates.map(\.id))
        entries = entries.filter { known.contains($0.key) }
        for c in candidates where c.visible {
            sight[c.id] = (dt == nil ? time - timing.appear : sight[c.id]?.since ?? time, time)
        }
        // 出していない山は、一度でも隠れたら数え直す。
        sight = sight.filter { known.contains($0.key) && (time - $0.value.last <= (isShown($0.key) ? timing.hidden : 0)) }

        func box(_ c: Candidate, _ lift: Double) -> PanoramaLabels.Area {
            PanoramaLabels.Area(left: c.x - c.width / 2, top: c.y - lift - c.height, right: c.x + c.width / 2, bottom: c.y - lift)
        }
        func meets(_ a: PanoramaLabels.Area, _ b: PanoramaLabels.Area, _ gap: Double) -> Bool {
            a.left < b.right + gap && b.left < a.right + gap && a.top < b.bottom + gap && b.top < a.bottom + gap
        }
        let ranks = candidates.map { c -> Double in
            guard isShown(c.id), let entry = entries[c.id] else { return c.priority }
            return c.priority * (time - entry.since < timing.hold ? Self.hold : Self.keep)
        }
        let order = candidates.indices.sorted { ranks[$0] > ranks[$1] }
        // 前のコマで描いた札の、今の位置。消えかけと、滑っている途中も含む。
        let drawn = candidates.compactMap { c in entries[c.id].map { (id: c.id, box: box(c, $0.lift + $0.glide)) } }
        var taken: [PanoramaLabels.Area] = []
        // 札で隠さない山頂。
        var summits: [(x: Double, y: Double)] = []
        for i in order {
            let c = candidates[i], entry = entries[c.id], stays = isShown(c.id)
            // 山頂が横に `dx`、縦に `dy` 動くと、ほかの札が無くても、画面に置く所が無いか。
            func outside(_ dx: Double = 0, _ dy: Double = 0) -> Bool {
                func moved(_ a: PanoramaLabels.Area) -> PanoramaLabels.Area {
                    PanoramaLabels.Area(left: a.left + dx, top: a.top + dy, right: a.right + dx, bottom: a.bottom + dy)
                }
                return avoid.contains { meets(moved(point), $0, 2) } || !Self.lifts.contains { lift in
                    let b = moved(box(c, lift))
                    return b.left >= 0 && b.right <= width && b.top >= 0 && c.y + dy <= height && !avoid.contains { meets(b, $0, 1) }
                }
            }
            func leavingSoon() -> Bool {
                guard let dt, dt > 0, let old = lastPoints[c.id] else { return false }
                return outside((c.x - old.x) / dt * timing.minShown, (c.y - old.y) / dt * timing.minShown)
            }
            func leave() {
                guard stays else { return }
                entries[c.id]?.leaving = true
                entries[c.id]?.rests = !outside()
            }
            let point = PanoramaLabels.Area(left: c.x, top: c.y, right: c.x, bottom: c.y)
            guard let seen = sight[c.id], stays || time - seen.since >= timing.appear - 1e-9,
                  summits.count < maxCount, entry == nil || stays, rested[c.id] == nil,
                  !(avoid + taken).contains(where: { meets(point, $0, 2) }) else {
                leave()
                continue
            }
            // 新しく出す札は、少し内側に入ってから出す。端での行き来で点滅しないようにするため。
            let margin = stays ? 0 : Self.edge
            func fits(_ lift: Double) -> Bool {
                let b = box(c, lift)
                return b.left >= margin && b.right <= width - margin && b.top >= margin && c.y <= height - margin
                    && !(avoid + taken).contains { meets(b, $0, stays ? 1 : Self.gap) }
                    && !summits.contains { $0.x > b.left - 2 && $0.x < b.right + 2 && $0.y > b.top - 2 && $0.y < b.bottom + 2 }
            }
            let choices = (stays ? [entry!.lift] : []) + Self.lifts
            guard let lift = choices.first(where: fits) else {
                leave()
                continue
            }
            if stays {
                entries[c.id]!.glide += entry!.lift - lift
                entries[c.id]!.lift = lift
            } else if leavingSoon() {
                continue
            } else if !drawn.contains(where: { $0.id != c.id && meets(box(c, lift), $0.box, 1) }) {
                // 動画の最初のコマでは、はじめから出しておく。
                entries[c.id] = Entry(lift: lift, alpha: dt == nil ? 1 : 0, since: time)
            }
            // 場所を譲る札が消えきるまでは、場所だけ取っておき、重ねて出さない。
            taken.append(box(c, lift))
            summits.append((c.x, c.y))
        }
        lastPoints = Dictionary(candidates.map { ($0.id, ($0.x, $0.y)) }, uniquingKeysWith: { $1 })
        for (id, old) in entries {
            var entry = old
            let step = (dt ?? 0) / timing.fade
            entry.alpha = entry.leaving ? entry.alpha - step : min(1, entry.alpha + step)
            entry.glide *= exp(-(dt ?? 0) / Self.glideSeconds)
            entries[id] = entry
            if entry.leaving, entry.alpha <= 0 {
                entries[id] = nil
                if entry.rests { rested[id] = time }
            }
        }
        return candidates.indices.compactMap { i in
            entries[candidates[i].id].map { Shown(index: i, bottom: candidates[i].y - $0.lift - $0.glide, alpha: $0.alpha) }
        }
    }
}
