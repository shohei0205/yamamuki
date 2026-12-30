// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 眺望の山名の札が、向きを変えている途中で点滅したり位置が跳んだりしないよう、前に出した札を覚えておき、出す・残す・消すを決める。
///
/// - 出すときと消すときは、`fadeMs` かけて濃さを変える。
/// - 一度出した札は、向きを変えても段を変えない。新しく入る山の札を、今ある札を避けて置く。
/// - 数の上限からあふれた札は、`holdMs` のあいだ残してから消す。そのあいだは上限より多く出る。
/// - 画面の横の端にかかった札は、すぐに消し始める。端での行き来で点滅しないよう、出すのは端から少し内側に入ってから。
/// - 今ある札に場所をふさがれて出せない山は、通常は `holdMs` 待ってから、じゃまをしている後の順の札をほかの段へ
///   滑らせて出す。空いている段が無ければ、じゃまをしている札を消す。
/// - 新しく入る山の山頂を今ある札が隠すときは、その札を隠さない段へ滑らせる。空いている段が無ければ動かさない。
/// - 拡大・縮小のときは全体を並べ直し、札を新しい位置まで滑らせる。
///
/// 時計は読まず、時刻は `update` の引数で受け取る。Android の PanoramaLabelTracker と同じ。
public final class PanoramaLabelTracker {
    /// 札が出きる・消えきるまでの時間(ミリ秒)。
    public static let fadeMs = 300.0
    /// 上限からあふれた札を残す時間、場所をふさがれた山を待たせる時間、消した山を出し直さない時間(ミリ秒)。
    public static let holdMs = 2000.0
    /// 今の速さで動くと、これより早く(ミリ秒)画面から出る山は、新しく出さない。
    public static let minShownMs = 600.0
    /// 札を滑らせる速さ。この時間(ミリ秒)で残りのずれが約 1/3 になる。
    private static let glideMs = 80.0
    /// 札の動く速さをならす時間(ミリ秒)。
    private static let speedMs = 100.0
    /// 計算の誤差で、ちょうど gap だけ離れた札を重なっている、消えきった札をまだ見えているとみなさないための余裕。
    private static let slack = 1e-6

    /// 描く札。`index` は候補の番号、`bottom` は札の下端(画素)、`pointer` は線と山頂の点を描くか(`PanoramaLabels.Placed`)、
    /// `alpha` は濃さ(0〜1)。
    public struct Shown: Equatable, Sendable {
        public let index: Int
        public let bottom: Double
        public let pointer: Bool
        public let alpha: Double

        /// タップを受けるか。ほとんど見えない札を押したことにならないよう、半分より薄い札では受けない。
        public var tappable: Bool { alpha >= 0.5 }
    }

    /// 出している札。`offset` は 0 段目からの縦のずれ、`glide` は滑らせている途中の残りのずれ(画素)。
    private struct Entry {
        var offset: Double
        var pointer: Bool
        var alpha = 0.0
        var glide = 0.0
        var leaving = false
        /// 先の順の山に場所を空けるために消しているか。消しきるまで出し直さない。
        var evicted = false
        /// 待っていた山に場所を空けて動いたか。ほかの山頂を隠しても戻さない。戻すと、また場所を空けることを繰り返すため。
        var yielded = false
        /// 上限からあふれた時刻。
        var overSince: Double?
    }

    private var entries: [String: Entry] = [:]
    /// 今ある札に場所をふさがれて出せない山と、その時刻。
    private var blocked: [String: Double] = [:]
    /// 場所や上限のために消した山と、消えた時刻。すぐに出し直すと点滅に見えるので、`holdMs` のあいだ出さない。
    private var rested: [String: Double] = [:]
    /// 前回の山頂の横の位置と、そこから求めた札の動く速さ(画素/ミリ秒。右が正)。
    private var lastX: [String: Double] = [:]
    private var speed = 0.0
    private var lastMs: Double?
    private var lastLayoutKey: [Double]?

    /// 時間がたつと見た目が変わるか。true のあいだは、向きが変わらなくても描き直す。
    public private(set) var animating = false

    private var showFirstImmediately: Bool

    public init(showFirstImmediately: Bool = false) {
        self.showFirstImmediately = showFirstImmediately
    }

    /// 山の札を出しているか(消しかけのものは除く)。
    public func isShown(_ id: String) -> Bool { entries[id]?.leaving == false }

    /// 時刻 `nowMs`(ミリ秒。起点は問わない)に出す札を、出す順に返す。`ids` は `candidates`(出す順)の山の ID。
    /// `layoutKey` は拡大の倍率や画面の大きさなど、変わったら札を並べ直すもの。`edgeMargin` は、札を出し始める端からの距離(画素)。
    /// ほかの引数は `PanoramaLabels.place` と同じ。
    public func update(
        nowMs: Double, ids: [String], candidates: [PanoramaLabels.Candidate], widthPx: Double, maxCount: Int,
        layoutKey: [Double], edgeMargin: Double, gap: Double = 4,
        minTop: Double = -.infinity, maxBottom: Double = .infinity, avoid: [PanoramaLabels.Area] = [], visibleTop: Double = -.infinity,
        fovDeg: Double = PanoramaScreen.defaultFovDeg
    ) -> [Shown] {
        let dt = lastMs.map { max(0, nowMs - $0) } ?? 0
        lastMs = nowMs
        advance(nowMs: nowMs, dtMs: dt)
        // 拡大・縮小の限界を超えても、始まっていた濃さの変化と移動は続ける。札は並べ直さない。
        if fovDeg < PanoramaScreen.minFovDeg || fovDeg > PanoramaScreen.maxFovDeg {
            animating = entries.values.contains { $0.leaving || $0.alpha < 1 || $0.glide != 0 }
            return currentLabels(ids, candidates)
        }

        // 画面から離れた山と、一覧から無くなった山は、位置が分からないのですぐに忘れる。
        let known = Set(ids)
        entries = entries.filter { known.contains($0.key) }
        // 札が横へ動く速さ。同じ向きで続けて描いたり、方位が細かく揺れたりしても変わりすぎないよう、ならす。
        if dt > 0 {
            let moves = candidates.indices.compactMap { i in lastX[ids[i]].map { candidates[i].x - $0 } }
            let now = moves.isEmpty ? 0 : moves.reduce(0, +) / Double(moves.count) / dt
            speed += (now - speed) * (1 - exp(-dt / Self.speedMs))
        }
        lastX = Dictionary(zip(ids, candidates.map(\.x)), uniquingKeysWith: { $1 })

        func inside(_ c: PanoramaLabels.Candidate, by margin: Double) -> Bool {
            let m = min(margin, max(0, (widthPx - c.width) / 2))
            return c.x - c.width / 2 >= m && c.x + c.width / 2 <= widthPx - m
        }
        // 今の速さで動くと、まもなく端にかかるか。
        func leavingSoon(_ i: Int) -> Bool {
            let c = candidates[i]
            let room = speed > 0 ? widthPx - c.x - c.width / 2 : c.x - c.width / 2
            return room < abs(speed) * Self.minShownMs
        }
        rested = rested.filter { nowMs - $0.value < Self.holdMs }
        let eligible = candidates.indices.filter { i in
            guard let entry = entries[ids[i]], !entry.leaving else { return inside(candidates[i], by: edgeMargin) }
            if inside(candidates[i], by: 0) { return true }
            entries[ids[i]]?.leaving = true
            return false
        }

        // 札でなるべく隠さない山頂。今ある札と、これから出す札の山。
        var summits: [PanoramaLabels.Summit] = []
        func place(_ indices: [Int], _ count: Int, _ areas: [PanoramaLabels.Area]) -> [(index: Int, placed: PanoramaLabels.Placed)] {
            PanoramaLabels.place(
                indices.map { candidates[$0] }, widthPx: widthPx, maxCount: count, gap: gap, minTop: minTop, maxBottom: maxBottom,
                avoid: areas, visibleTop: visibleTop, summits: summits
            ).map { (indices[$0.index], $0) }
        }
        func box(_ index: Int, _ bottom: Double) -> PanoramaLabels.Area {
            let c = candidates[index]
            return PanoramaLabels.Area(left: c.x - c.width / 2, top: bottom - c.height, right: c.x + c.width / 2, bottom: bottom)
        }
        func boxOf(_ index: Int) -> PanoramaLabels.Area { box(index, candidates[index].bottom + (entries[ids[index]]?.offset ?? 0)) }
        func free(_ area: PanoramaLabels.Area, _ others: [PanoramaLabels.Area]) -> Bool {
            !others.contains {
                $0.left < area.right + gap && area.left - gap < $0.right
                    && $0.top < area.bottom + gap - Self.slack && area.top - gap + Self.slack < $0.bottom
            }
        }

        // どの山の札が出るかを先に調べ、その山の山頂を隠さないように並べ直す。
        let coming = Set(place(eligible, maxCount, avoid).map(\.index))
        func summitOf(_ index: Int) -> PanoramaLabels.Summit { PanoramaLabels.Summit(x: candidates[index].x, y: candidates[index].peakY) }
        summits = eligible.filter { coming.contains($0) }.map(summitOf)
        // 前の札が無いとしたときに出す札。消しかけの札も、ここに入れば出し直す。
        // 今ある札によって変わると、消すと出す側に入り、出すと外れることを繰り返すので、山頂も今ある札の分は入れない。
        let ideal = place(eligible, maxCount, avoid)
        let idealIndices = Set(ideal.map(\.index))
        for i in idealIndices where entries[ids[i]]?.evicted == false { entries[ids[i]]?.leaving = false }
        // ここからは、今ある札の山の山頂も隠さないようにする。
        summits = eligible.filter { coming.contains($0) || entries[ids[$0]]?.leaving == false }.map(summitOf)
        let relayout = layoutKey != lastLayoutKey
        lastLayoutKey = layoutKey

        let active = eligible.filter { entries[ids[$0]]?.leaving == false }
        var taken = avoid
        // これから出す札のために空けておく場所。
        var reserved: [Int: PanoramaLabels.Area] = [:]
        func move(_ index: Int, _ placed: PanoramaLabels.Placed) {
            guard var entry = entries[ids[index]] else { return }
            let offset = placed.bottom - candidates[index].bottom
            entry.glide += entry.offset - offset
            entry.offset = offset
            entry.pointer = placed.pointer
            entries[ids[index]] = entry
        }
        if relayout {
            for (i, placed) in ideal {
                if entries[ids[i]] != nil {
                    move(i, placed)
                    entries[ids[i]]?.yielded = false
                    taken.append(box(i, placed.bottom))
                } else {
                    reserved[i] = box(i, placed.bottom)
                }
            }
        }
        // 消しかけの札と、滑っている途中の札の、今の位置。
        func unsettled(except: Int? = nil) -> [PanoramaLabels.Area] {
            candidates.indices.compactMap { i in
                guard i != except, let entry = entries[ids[i]], entry.leaving || entry.glide != 0 else { return nil }
                return box(i, candidates[i].bottom + entry.offset + entry.glide)
            }
        }

        func hidesSummit(_ index: Int, _ area: PanoramaLabels.Area) -> Bool {
            PanoramaLabels.others(summits, candidates[index]).contains { PanoramaLabels.covers(area, $0) }
        }
        for i in active where !(relayout && idealIndices.contains(i)) {
            let area = boxOf(i)
            // 山頂の下へずらした札は、山頂が見えなくなったら残さない(新しく出すときと同じ)。
            let lost = (entries[ids[i]]?.offset ?? 0) > Self.slack && candidates[i].peakY < visibleTop
            if lost || area.top < minTop - Self.slack || area.bottom > maxBottom + Self.slack || !free(area, taken + reserved.values) {
                // ボタンなどに当たったら、空いている所へ移す。無ければ消す。
                guard let other = place([i], 1, taken + reserved.values).first else {
                    entries[ids[i]]?.leaving = true
                    continue
                }
                move(i, other.placed)
            } else if entries[ids[i]]?.yielded == false, hidesSummit(i, area) {
                // ほかの山の山頂を隠していたら、ほかの札に当たらずに隠さない所があるときだけ移す。
                let rest = active.filter { $0 != i && entries[ids[$0]]?.leaving == false }.map { boxOf($0) }
                if let other = place([i], 1, taken + Array(reserved.values) + rest + unsettled(except: i)).first, !hidesSummit(i, box(i, other.placed.bottom)) {
                    move(i, other.placed)
                }
            }
            taken.append(boxOf(i))
        }

        let waiting = ideal.map(\.index).filter { entries[ids[$0]] == nil && rested[ids[$0]] == nil }
        let fresh = waiting.filter { !leavingSoon($0) }
        // 2 秒たつ前にタグのある山に場所を譲るのは、山頂の点が札の高さの半分以内にある、
        // 順が後でタグのない札だけ。滑っている途中の札は止まるまで待つ。
        for i in fresh {
            let c = candidates[i]
            let waitingForSpace = nowMs - (blocked[ids[i]] ?? nowMs) < Self.holdMs
            if waitingForSpace && !c.tagged { continue }
            let lower = active.filter { j in
                let other = candidates[j]
                guard j > i, entries[ids[j]]?.leaving == false, entries[ids[j]]?.glide == 0,
                      abs(other.x - c.x) < (other.width + c.width) / 2 + gap else { return false }
                return !waitingForSpace || (!other.tagged && hypot(c.x - other.x, c.peakY - other.peakY) <= c.height / 2)
            }
            // 前衛の札が消えかけると候補から外れる。移動対象がなくても、空けた場所は主峰のために確保する。
            for count in 0...lower.count {
                let removed = lower.suffix(count)
                let removedBoxes = removed.map(boxOf)
                let areas = taken.filter { !removedBoxes.contains($0) }
                // ほかの待っている山のために空けた場所も避ける。同じ場所を取り合うと、どちらも出せなくなる。
                guard let found = place([i], 1, areas + reserved.filter { $0.key != i }.values).first else { continue }
                // 消えきるまでのあいだ、空けた場所をほかの新しい札に取られないようにする。
                let spot = box(i, found.placed.bottom)
                reserved[i] = spot
                // 外して試した札のうち、決まった場所に重ならないものは、そのまま残す。
                let blocking = removed.filter { !free(spot, [boxOf($0)]) }
                taken = areas + removed.filter { !blocking.contains($0) }.map(boxOf)
                for j in blocking {
                    if let other = place([j], 1, taken + reserved.values + removedBoxes + unsettled()).first {
                        move(j, other.placed)
                        entries[ids[j]]?.yielded = true
                        taken.append(boxOf(j))
                    } else {
                        entries[ids[j]]?.leaving = true
                        entries[ids[j]]?.evicted = true
                    }
                }
                break
            }
        }

        // 新しい札は、消しかけの札と、滑っている途中の札も避けて置く。
        let fading = unsettled()
        for i in fresh {
            let others = reserved.filter { $0.key != i }.values
            guard let spot = place([i], 1, taken + fading + others).first else { continue }
            entries[ids[i]] = Entry(offset: spot.placed.bottom - candidates[i].bottom, pointer: spot.placed.pointer)
            if showFirstImmediately { entries[ids[i]]?.alpha = 1 }
            taken.append(box(i, spot.placed.bottom))
        }
        var stillBlocked: [String: Double] = [:]
        for i in fresh where entries[ids[i]] == nil { stillBlocked[ids[i]] = blocked[ids[i]] ?? nowMs }
        if !entries.isEmpty { showFirstImmediately = false }
        blocked = stillBlocked

        // 上限からあふれた分は、出す順が後の札から、しばらく残して消す。
        let extra = active.filter { !idealIndices.contains($0) && entries[ids[$0]]?.leaving == false }
        let over = Set(extra.suffix(max(0, ideal.count + extra.count - maxCount)))
        for i in active {
            let since = over.contains(i) ? entries[ids[i]]?.overSince ?? nowMs : nil
            entries[ids[i]]?.overSince = since
            if let since, nowMs - since >= Self.holdMs { entries[ids[i]]?.leaving = true }
        }

        // 待っても場所が空かない山だけが残っているときは、描き直しを止める。
        animating = !rested.isEmpty || waiting.count > fresh.count || blocked.values.contains { nowMs - $0 < Self.holdMs }
            || entries.values.contains { $0.leaving || $0.alpha < 1 || $0.glide != 0 || $0.overSince != nil }
        return currentLabels(ids, candidates)
    }

    private func currentLabels(_ ids: [String], _ candidates: [PanoramaLabels.Candidate]) -> [Shown] {
        return candidates.indices.compactMap { i in
            entries[ids[i]].map {
                Shown(index: i, bottom: candidates[i].bottom + $0.offset + $0.glide, pointer: $0.pointer, alpha: $0.alpha)
            }
        }
    }

    /// 前回から `dtMs` たって `nowMs` になった分だけ、濃さと滑らせている位置を進める。
    private func advance(nowMs: Double, dtMs: Double) {
        let step = dtMs / Self.fadeMs
        for (id, old) in entries {
            var entry = old
            entry.alpha = entry.leaving ? entry.alpha - step : min(1, entry.alpha + step)
            entry.glide *= exp(-dtMs / Self.glideMs)
            if abs(entry.glide) < 0.5 { entry.glide = 0 }
            if entry.leaving && entry.alpha <= Self.slack {
                entries[id] = nil
                if entry.evicted || entry.overSince != nil { rested[id] = nowMs }
            } else {
                entries[id] = entry
            }
        }
    }
}
