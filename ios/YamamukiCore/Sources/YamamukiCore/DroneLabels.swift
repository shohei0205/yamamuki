// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if PROMO_EXPORT
import Foundation

/// 空撮の動画での、山名の札の出し入れ。眺望(`PanoramaLabelTracker`)と違い、見下ろすと地平線が画面の上に寄り、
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
    }

    private static let fadeSeconds = 0.4
    /// 消した札を出し直すまでの時間。
    private static let restSeconds = 4.0
    /// 出した札を、後から見えてきた山に場所や数の枠を譲らずに残す時間。
    private static let holdSeconds = 4.0
    private static let glideSeconds = 0.2
    /// 手前の尾根に見え隠れする遠くの山で点滅しないよう、これだけ見え続けてから出し、隠れてもこれだけは残す。
    private static let appearSeconds = 1.0
    private static let hiddenSeconds = 1.5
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

    public init() {}

    /// 札を出しているか(消えかけは含まない)。
    public func isShown(_ id: String) -> Bool { entries[id]?.leaving == false }

    /// 時刻 `time`(秒)の札。`avoid` には、札も山頂も重ねない所を渡す。
    public func update(time: Double, candidates: [Candidate], width: Double, height: Double, maxCount: Int,
                       avoid: [PanoramaLabels.Area]) -> [Shown] {
        let dt = last.map { max(0, time - $0) }
        last = time
        rested = rested.filter { time - $0.value < Self.restSeconds }
        // 画面の外へ出た山は、すぐに忘れる。
        let known = Set(candidates.map(\.id))
        entries = entries.filter { known.contains($0.key) }
        for c in candidates where c.visible {
            sight[c.id] = (dt == nil ? time - Self.appearSeconds : sight[c.id]?.since ?? time, time)
        }
        // 出していない山は、一度でも隠れたら数え直す。
        sight = sight.filter { known.contains($0.key) && (time - $0.value.last <= (isShown($0.key) ? Self.hiddenSeconds : 0)) }

        func box(_ c: Candidate, _ lift: Double) -> PanoramaLabels.Area {
            PanoramaLabels.Area(left: c.x - c.width / 2, top: c.y - lift - c.height, right: c.x + c.width / 2, bottom: c.y - lift)
        }
        func meets(_ a: PanoramaLabels.Area, _ b: PanoramaLabels.Area, _ gap: Double) -> Bool {
            a.left < b.right + gap && b.left < a.right + gap && a.top < b.bottom + gap && b.top < a.bottom + gap
        }
        let ranks = candidates.map { c -> (held: Int, priority: Double) in
            guard isShown(c.id), let entry = entries[c.id] else { return (0, c.priority) }
            return (time - entry.since < Self.holdSeconds ? 1 : 0, c.priority * Self.keep)
        }
        let order = candidates.indices.sorted { ranks[$0] > ranks[$1] }
        var taken: [PanoramaLabels.Area] = []
        // 札で隠さない山頂。
        var summits: [(x: Double, y: Double)] = []
        for i in order {
            let c = candidates[i], entry = entries[c.id], stays = isShown(c.id)
            func leave() { if stays { entries[c.id]?.leaving = true } }
            let point = PanoramaLabels.Area(left: c.x, top: c.y, right: c.x, bottom: c.y)
            guard let seen = sight[c.id], stays || time - seen.since >= Self.appearSeconds - 1e-9,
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
            } else {
                // 動画の最初のコマでは、はじめから出しておく。
                entries[c.id] = Entry(lift: lift, alpha: dt == nil ? 1 : 0, since: time)
            }
            taken.append(box(c, lift))
            summits.append((c.x, c.y))
        }
        for (id, old) in entries {
            var entry = old
            let step = (dt ?? 0) / Self.fadeSeconds
            entry.alpha = entry.leaving ? entry.alpha - step : min(1, entry.alpha + step)
            entry.glide *= exp(-(dt ?? 0) / Self.glideSeconds)
            entries[id] = entry
            if entry.leaving, entry.alpha <= 0 {
                entries[id] = nil
                rested[id] = time
            }
        }
        return candidates.indices.compactMap { i in
            entries[candidates[i].id].map { Shown(index: i, bottom: candidates[i].y - $0.lift - $0.glide, alpha: $0.alpha) }
        }
    }
}
#endif
