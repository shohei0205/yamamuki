// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaLabelTrackerTests: XCTestCase {
    func testFirstLabelsAreTappableImmediatelyAfterChangingViewpoint() throws {
        let tracker = PanoramaLabelTracker(showFirstImmediately: true)
        XCTAssertTrue(at(tracker, 0, []).isEmpty)
        let first = try XCTUnwrap(at(tracker, 50, [("a", 300)])["a"])
        XCTAssertEqual(first.alpha, 1)
        XCTAssertTrue(first.tappable)
        XCTAssertEqual(at(tracker, 100, [("a", 300), ("b", 100)])["b"]?.alpha, 0)
    }

    /// 幅 80・高さ 20 の札。山の名前と横の位置を、出す順に渡す。0 段目の下端は、`bottoms` に無ければ 200。
    @discardableResult
    private func at(
        _ tracker: PanoramaLabelTracker, _ ms: Double, _ peaks: [(String, Double)], max: Int = 15, key: Double = 0,
        avoid: [PanoramaLabels.Area] = [], bottoms: [String: Double] = [:], fovDeg: Double = PanoramaScreen.defaultFovDeg
    ) -> [String: PanoramaLabelTracker.Shown] {
        let shown = tracker.update(
            nowMs: ms, ids: peaks.map(\.0),
            candidates: peaks.map { PanoramaLabels.Candidate(x: $0.1, bottom: bottoms[$0.0] ?? 200, width: 80, height: 20) },
            widthPx: 600, maxCount: max, layoutKey: [key], edgeMargin: 8, avoid: avoid, fovDeg: fovDeg)
        return Dictionary(uniqueKeysWithValues: shown.map { (peaks[$0.index].0, $0) })
    }

    func testFadesInAndThenStops() throws {
        let tracker = PanoramaLabelTracker()
        XCTAssertEqual(0.0, at(tracker, 0, [("a", 300)])["a"]?.alpha)
        let half = try XCTUnwrap(at(tracker, 150, [("a", 300)])["a"])
        XCTAssertEqual(half.alpha, 0.5, accuracy: 1e-9)
        XCTAssertTrue(half.tappable)
        XCTAssertTrue(tracker.animating)
        XCTAssertEqual(1.0, at(tracker, 300, [("a", 300)])["a"]?.alpha)
        XCTAssertFalse(tracker.animating)
        // 長く止まっていたあとに出る札も、薄いところから出す。
        XCTAssertEqual(0.0, at(tracker, 60_000, [("a", 300), ("b", 100)])["b"]?.alpha)
    }

    func testFadesOutAtTheEdgeAndReturnsOnlyFromInside() throws {
        let tracker = PanoramaLabelTracker()
        at(tracker, 0, [("a", 45)]) // 端から 5。まだ出さない。
        XCTAssertTrue(at(tracker, 10, [("a", 45)]).isEmpty)
        at(tracker, 1000, [("a", 50)])
        XCTAssertEqual(1.0, at(tracker, 1300, [("a", 41)])["a"]?.alpha) // 出したあとは、端に触れるまで残す。
        at(tracker, 1310, [("a", 39)])
        let fading = try XCTUnwrap(at(tracker, 1510, [("a", 39)])["a"])
        XCTAssertEqual(fading.alpha, 1.0 / 3, accuracy: 1e-9)
        XCTAssertFalse(fading.tappable)
        // 端のすぐ内側へ戻っただけでは出し直さない。
        XCTAssertTrue(at(tracker, 1650, [("a", 42)]).isEmpty)
        // 消しきる前に十分内側へ戻ったら、途中の濃さから出し直す。
        at(tracker, 5000, [("a", 60)])
        at(tracker, 5300, [("a", 39)])
        at(tracker, 5400, [("a", 60)])
        XCTAssertEqual(try XCTUnwrap(at(tracker, 5500, [("a", 60)])["a"]).alpha, 1.0, accuracy: 1e-9)
    }

    func testKeepsLabelsOverTheLimitForAWhile() throws {
        let tracker = PanoramaLabelTracker()
        at(tracker, 0, [("b", 100), ("c", 300)], max: 2)
        at(tracker, 300, [("b", 100), ("c", 300)], max: 2)
        // 先の順の山が入ると上限を超えるが、c はしばらく残す。
        let all: [(String, Double)] = [("a", 500), ("b", 100), ("c", 300)]
        XCTAssertEqual(["a", "b", "c"], at(tracker, 1000, all, max: 2).keys.sorted())
        XCTAssertEqual(1.0, at(tracker, 2990, all, max: 2)["c"]?.alpha)
        at(tracker, 3000, all, max: 2)
        XCTAssertEqual(try XCTUnwrap(at(tracker, 3150, all, max: 2)["c"]).alpha, 0.5, accuracy: 1e-9)
        XCTAssertEqual(["a", "b"], at(tracker, 3300, all, max: 2).keys.sorted())
        // 消えた直後に枠が空いても、すぐには出し直さない。
        XCTAssertEqual(["b"], at(tracker, 3400, [("b", 100), ("c", 300)], max: 2).keys.sorted())
        XCTAssertEqual(["b", "c"], at(tracker, 5300, [("b", 100), ("c", 300)], max: 2).keys.sorted())
    }

    func testReturningUnderTheLimitCancelsTheRemoval() throws {
        let tracker = PanoramaLabelTracker()
        at(tracker, 0, [("b", 100)], max: 1)
        at(tracker, 1000, [("a", 500), ("b", 100)], max: 1)
        at(tracker, 2500, [("b", 100)], max: 1)
        at(tracker, 2600, [("a", 500), ("b", 100)], max: 1)
        XCTAssertEqual(1.0, at(tracker, 4500, [("a", 500), ("b", 100)], max: 1)["b"]?.alpha)
    }

    func testTurningDoesNotMoveLabelsToAnotherLevel() throws {
        let tracker = PanoramaLabelTracker()
        at(tracker, 0, [("a", 500), ("b", 550)])
        XCTAssertEqual(176.0, at(tracker, 300, [("a", 500), ("b", 550)])["b"]?.bottom)
        // a が左へ出ても b は上の段のまま。先の順の c が入っても、今ある札は動かさず c が避ける。
        for step in 1...100 {
            let dx = Double(step) * 5
            let shown = at(tracker, 300 + Double(step) * 16, [("c", 1040 - dx), ("a", 500 - dx), ("b", 550 - dx)])
            if let label = shown["b"] { XCTAssertEqual(label.bottom, 176.0) }
            if let label = shown["c"] { XCTAssertEqual(label.bottom, 200.0) }
        }
    }

    func testBlockedPeakWaitsAndThenTakesThePlace() throws {
        let tracker = PanoramaLabelTracker()
        let low: [(String, Double)] = [("b", 300), ("c", 310), ("d", 320)]
        at(tracker, 0, low)
        at(tracker, 300, low)
        let all: [(String, Double)] = [("a", 305)] + low
        XCTAssertEqual(["b", "c", "d"], at(tracker, 1000, all).keys.sorted())
        XCTAssertTrue(tracker.animating)
        XCTAssertEqual(1.0, at(tracker, 2900, all)["d"]?.alpha)
        at(tracker, 3000, all) // いちばん後の d を消し始める。
        XCTAssertNil(at(tracker, 3200, all)["a"])
        let shown = at(tracker, 3300, all)
        XCTAssertEqual(["a", "b", "c"], shown.keys.sorted())
        XCTAssertEqual(152.0, shown["a"]?.bottom)
        at(tracker, 3600, all)
        XCTAssertFalse(at(tracker, 6000, all).isEmpty)
        XCTAssertFalse(tracker.animating)
    }

    func testTwoBlockedPeaksDoNotFightForTheSamePlace() {
        let tracker = PanoramaLabelTracker()
        let low: [(String, Double)] = [("x", 300), ("y", 310), ("z", 320)]
        at(tracker, 0, low)
        at(tracker, 300, low)
        let all = [("a", 305), ("b", 315)] + low
        for ms in stride(from: 1000.0, through: 8000, by: 16) { at(tracker, ms, all) }
        let shown = at(tracker, 8016, all)
        XCTAssertEqual(["a", "b", "x"], shown.keys.sorted())
        XCTAssertEqual([152, 176, 200], shown.values.map(\.bottom).sorted())
        XCTAssertFalse(tracker.animating)
    }

    func testMakingRoomKeepsLabelsThatAreNotInTheWay() {
        let tracker = PanoramaLabelTracker()
        // e は横の位置が同じでも、縦に離れていてじゃまをしていない。
        let bottoms = ["e": 400.0]
        let low: [(String, Double)] = [("b", 300), ("c", 310), ("d", 320), ("e", 305)]
        at(tracker, 0, low, bottoms: bottoms)
        at(tracker, 300, low, bottoms: bottoms)
        let all = [("a", 305)] + low
        for ms in stride(from: 1000.0, through: 5000, by: 16) {
            let e = at(tracker, ms, all, bottoms: bottoms)["e"]
            XCTAssertEqual(1.0, e?.alpha)
            XCTAssertEqual(400.0, e?.bottom)
        }
        XCTAssertEqual(["a", "b", "c", "e"], at(tracker, 5016, all, bottoms: bottoms).keys.sorted())
    }

    func testZoomSlidesLabelsInsteadOfJumping() throws {
        let tracker = PanoramaLabelTracker()
        at(tracker, 0, [("a", 300), ("b", 350)], key: 1)
        XCTAssertEqual(176.0, at(tracker, 300, [("a", 300), ("b", 350)], key: 1)["b"]?.bottom)
        // 広がって重ならなくなると、下の段へ滑る。
        XCTAssertEqual(176.0, at(tracker, 316, [("a", 300), ("b", 400)], key: 2)["b"]?.bottom)
        let sliding = try XCTUnwrap(at(tracker, 400, [("a", 300), ("b", 400)], key: 2)["b"]).bottom
        XCTAssertTrue((180...199).contains(sliding))
        XCTAssertEqual(200.0, at(tracker, 900, [("a", 300), ("b", 400)], key: 2)["b"]?.bottom)
    }

    func testAvoidsButtonsWhileTurning() throws {
        let tracker = PanoramaLabelTracker()
        let button = [PanoramaLabels.Area(left: 0, top: 170, right: 100, bottom: 210)]
        at(tracker, 0, [("a", 160)], avoid: button)
        at(tracker, 300, [("a", 160)], avoid: button)
        at(tracker, 316, [("a", 140)], avoid: button)
        XCTAssertEqual(152.0, at(tracker, 900, [("a", 140)], avoid: button)["a"]?.bottom)
    }

    /// 上限を超える山を並べて 1 周し、濃さが急に変わらず、止まっている札どうしが重ならず、消えてすぐ戻る札が無いことを確かめる。
    func testFullTurnHasNoBlinking() {
        checkFullTurn(withTags: false)
        checkFullTurn(withTags: true)
    }

    private func checkFullTurn(withTags: Bool) {
        let fov = 60.0
        var peaks: [(id: String, bearing: Double, angle: Double, width: Double, tagged: Bool)] = []
        for i in 0..<600 {
            let bearing = (Double(i) * 137.508).truncatingRemainder(dividingBy: 360)
            let angle = Double(i * 53 % 300) / 100 - 1.5
            let tagged = withTags && i % 5 == 0
            peaks.append((String(i), bearing, angle, Double(40 + i * 17 % 60), tagged))
            // 先に画面に入るよう、主峰より 0.5° 手前に幅の狭い前衛の札を置く。
            if tagged { peaks.append(("front-\(i)", bearing - 0.5, angle, 40, false)) }
        }
        for speed in [3.0, 10.0] {
            let tracker = PanoramaLabelTracker()
            var before: [String: Double] = [:]
            var goneAt: [String: Double] = [:]
            var offsetsBefore: [String: Double] = [:]
            var ms = 0.0
            while ms * speed / 1000 < 380 {
                let screen = PanoramaScreen(
                    widthPx: 844, headingDeg: (ms * speed / 1000).truncatingRemainder(dividingBy: 360), pxPerDeg: 844 / fov, horizonY: 195,
                    verticalScale: 1)
                let near = peaks.filter { abs(Heading.delta(screen.headingDeg, $0.bearing)) < fov / 2 + 6 }
                let candidates = near.map {
                    PanoramaLabels.Candidate(x: screen.x($0.bearing), bottom: screen.y($0.angle) - 10, width: $0.width, height: 23,
                                             peakY: screen.y($0.angle), tagged: $0.tagged)
                }
                let shown = tracker.update(nowMs: ms, ids: near.map(\.id), candidates: candidates, widthPx: 844, maxCount: 15,
                                           layoutKey: [0], edgeMargin: 8, minTop: 100, maxBottom: 330)
                let now = Dictionary(uniqueKeysWithValues: shown.map { (near[$0.index].id, $0.alpha) })
                for id in Set(now.keys).union(before.keys) {
                    XCTAssertLessThanOrEqual(abs((now[id] ?? 0) - (before[id] ?? 0)), 16 / PanoramaLabelTracker.fadeMs + 1e-9, "\(id) at \(ms)")
                    if now[id] == nil { goneAt[id] = ms }
                    if before[id] == nil, let gone = goneAt[id] {
                        XCTAssertGreaterThan(ms - gone, PanoramaLabelTracker.holdMs - 100, "\(id) returned at \(ms)")
                    }
                }
                // 札どうしが重なるのは、滑っている札がほかの札の前を通るあいだだけ。
                let offsets = Dictionary(uniqueKeysWithValues: shown.map { (near[$0.index].id, $0.bottom - candidates[$0.index].bottom) })
                let sliding = Set(offsets.filter { abs($0.value - (offsetsBefore[$0.key] ?? $0.value)) > 0.01 }.keys)
                offsetsBefore = offsets
                for (n, a) in shown.enumerated() {
                    for b in shown.dropFirst(n + 1) {
                        let (ca, cb) = (candidates[a.index], candidates[b.index])
                        if abs(ca.x - cb.x) < (ca.width + cb.width) / 2, abs(a.bottom - b.bottom) < 22.9 {
                            XCTAssertTrue(sliding.contains(near[a.index].id) || sliding.contains(near[b.index].id), "overlap at \(ms)")
                        }
                    }
                }
                before = now
                ms += 16
            }
        }
    }

    func testDropsLoweredLabelWhenPeakGoesOutOfSight() throws {
        let tracker = PanoramaLabelTracker()
        func at(_ ms: Double, _ peakY: Double) -> [PanoramaLabelTracker.Shown] {
            tracker.update(
                nowMs: ms, ids: ["a"], candidates: [PanoramaLabels.Candidate(x: 300, bottom: peakY - 10, width: 80, height: 20, peakY: peakY)],
                widthPx: 600, maxCount: 15, layoutKey: [0], edgeMargin: 8, minTop: 100, maxBottom: 400, visibleTop: 100)
        }
        // 山頂のすぐ上には置けないので、山頂の下へずらして出す。
        _ = at(0, 105)
        XCTAssertGreaterThan(try XCTUnwrap(at(300, 105).first).bottom, 105)
        XCTAssertTrue(tracker.isShown("a"))
        // 山頂が目盛りの裏に入ったら消す。
        _ = at(310, 98)
        XCTAssertFalse(tracker.isShown("a"))
        XCTAssertTrue(at(700, 98).isEmpty)
    }

    func testSlidesLabelOffSummitOfNewPeak() throws {
        let tracker = PanoramaLabelTracker()
        let front = PanoramaLabels.Candidate(x: 310, bottom: 195, width: 80, height: 20, peakY: 205)
        let back = PanoramaLabels.Candidate(x: 300, bottom: 175, width: 80, height: 20, peakY: 185)
        func at(_ ms: Double, _ ids: [String], _ candidates: [PanoramaLabels.Candidate]) -> [String: Double] {
            let shown = tracker.update(nowMs: ms, ids: ids, candidates: candidates, widthPx: 600, maxCount: 15, layoutKey: [0], edgeMargin: 8)
            return Dictionary(uniqueKeysWithValues: shown.map { (ids[$0.index], $0.bottom) })
        }
        _ = at(0, ["front"], [front])
        XCTAssertEqual(at(300, ["front"], [front])["front"], 195)
        // 奥の山が出る前は動かさず、出るときに、その山頂を隠さない段へ滑らせて、あとは止まる。
        for ms in stride(from: 400.0, to: 6000.0, by: 16.0) { _ = at(ms, ["front", "back"], [front, back]) }
        let settled = at(6000, ["front", "back"], [front, back])
        XCTAssertEqual(settled.keys.sorted(), ["back", "front"])
        let bottom = try XCTUnwrap(settled["front"])
        XCTAssertTrue(bottom - 20 > 185 || bottom < 185)
        XCTAssertFalse(tracker.animating)
        XCTAssertEqual(settled, at(9000, ["front", "back"], [front, back]))
    }

    /// 山が多いときに向きを変えて止めたら、札も止まる。山頂を隠さない所へ動かす処理が、場所を空ける処理などと取り合って、動き続けないこと。
    func testSettlesAfterTurningStops() {
        for (count, seed) in [(20, 169), (20, 218), (30, 96), (30, 118), (30, 250), (40, 31), (40, 49), (40, 131)] {
            // 両 OS で同じ並びになるよう、乱数は自前で作る。
            var state = Int64(seed * 7919 + count)
            func random() -> Double {
                state = (state * 1_103_515_245 + 12_345) & 0x7fff_ffff
                return Double(state >> 8) / 8_388_608
            }
            var peaks: [(x: Double, peakY: Double, width: Double)] = []
            for _ in 0..<count {
                let x: Double = random() * 900 - 150
                let peakY: Double = 200 + random() * 100
                let width: Double = 40 + random() * 60
                peaks.append((x, peakY, width))
            }
            let speed: Double = (random() - 0.5) * 0.1
            let ids = peaks.indices.map { String($0) }
            let tracker = PanoramaLabelTracker()
            for ms in stride(from: 0.0, to: 24_600.0, by: 16.0) {
                let moved: Double = speed * min(ms, 9600)
                let candidates = peaks.map {
                    PanoramaLabels.Candidate(x: $0.x + moved, bottom: $0.peakY - 10, width: $0.width, height: 23, peakY: $0.peakY)
                }
                _ = tracker.update(nowMs: ms, ids: ids, candidates: candidates, widthPx: 844, maxCount: 15, layoutKey: [0],
                                   edgeMargin: 8, minTop: 100, maxBottom: 330)
            }
            XCTAssertFalse(tracker.animating, "\(count) peaks, seed \(seed)")
        }
    }

    func testReservesSummitSpaceUntilNearbyLabelFades() {
        let tracker = PanoramaLabelTracker(showFirstImmediately: true)
        func frame(_ ms: Double, _ start: Int) -> [String] {
            let ids = Array(["x", "主峰", "前衛", "a", "b"].dropFirst(start))
            let labels = [320.0, 300, 306, 312, 318].dropFirst(start).map { x in
                PanoramaLabels.Candidate(x: x, bottom: 200, width: 70, height: 20, peakY: 215, tagged: x == 300)
            }
            return tracker.update(nowMs: ms, ids: ids, candidates: labels, widthPx: 600, maxCount: 30,
                                  layoutKey: [0], edgeMargin: 8).map { ids[$0.index] }
        }
        XCTAssertEqual(frame(0, 2), ["前衛", "a", "b"])
        _ = frame(1000, 1)
        // 前衛の札が消えきる前に、主峰より先の順の山が入る。
        _ = frame(1100, 0)
        XCTAssertEqual(frame(1300, 0), ["主峰", "a", "b"])
    }

    func testWaitsForDistantOrUntaggedPeaks() {
        for (tagged, dx) in [(true, 11.0), (false, 6.0)] {
            let tracker = PanoramaLabelTracker(showFirstImmediately: true)
            func frame(_ ms: Double) -> [Int] {
                let labels = [0.0, dx, 15, 20].map { offset in
                    PanoramaLabels.Candidate(x: 300 + offset, bottom: 200, width: 80, height: 20,
                                             tagged: tagged && offset == 0)
                }
                let start = ms == 0 ? 1 : 0
                return tracker.update(nowMs: ms, ids: Array(["a", "b", "c", "d"].dropFirst(start)),
                                      candidates: Array(labels.dropFirst(start)), widthPx: 600, maxCount: 30,
                                      layoutKey: [0], edgeMargin: 8).map { $0.index + start }
            }
            _ = frame(0)
            _ = frame(100)
            XCTAssertEqual(frame(2099), [1, 2, 3])
            _ = frame(2100)
            XCTAssertTrue(frame(2400).contains(0))
        }
    }

    func testFujiDoesNotWaitBehindHakusandakeWhenTurning() {
        let tracker = PanoramaLabelTracker()
        func frame(_ ms: Double, _ x: Double) -> [PanoramaLabelTracker.Shown] {
            // 左端から幅の狭い白山岳と周囲の札が先に入り、3 段とも埋まる。
            let labels = [0.0, 6, 8, 18].map { dx in
                PanoramaLabels.Candidate(x: x + dx, bottom: 200, width: dx == 0 ? 90 : 70,
                                         height: 20, peakY: 215, tagged: dx == 0 || dx == 8)
            }
            return tracker.update(nowMs: ms, ids: ["富士山", "白山岳", "a", "b"], candidates: labels,
                                  widthPx: 600, maxCount: 30, layoutKey: [0], edgeMargin: 8)
        }
        _ = frame(0, 42)
        XCTAssertEqual(frame(300, 42).map(\.index), [1, 2, 3])
        _ = frame(1000, 300)
        _ = frame(1300, 300)
        // 近くてもタグのある a と、離れた b は元の段に残す。
        let shown = frame(1600, 300)
        XCTAssertTrue(shown.contains { $0.index == 0 && $0.tappable })
        XCTAssertEqual(shown.map { $0.index }, [0, 2, 3])
        XCTAssertEqual(shown.map { $0.bottom }, [200, 176, 152])
    }

    func testHoldsLabelLevelsWhileZoomBounces() {
        let tracker = PanoramaLabelTracker(showFirstImmediately: true)
        let limit = [("a", 260.0), ("b", 338.0)]
        XCTAssertEqual(at(tracker, 0, limit)["b"]?.bottom, 176)
        // 引き伸ばして横に空きができても段を変えず、山頂と一緒に 10 画素上がる。
        let pulled = at(tracker, 50, [("b", 346), ("a", 252), ("c", 500)], key: 1,
                        bottoms: ["b": 190], fovDeg: 13)
        XCTAssertEqual(pulled["b"]?.bottom, 166)
        XCTAssertNil(pulled["c"])
        XCTAssertFalse(tracker.animating)
        XCTAssertEqual(at(tracker, 500, limit)["b"]?.bottom, 176)
        XCTAssertFalse(tracker.animating)
        // 通常の操作に戻れば新しい札も出せる。
        XCTAssertNotNil(at(tracker, 600, limit + [("c", 500)])["c"])
    }

    func testKeepsLabelLevelsPastTheZoomOutLimit() {
        let tracker = PanoramaLabelTracker(showFirstImmediately: true)
        let limit = [("a", 255.0), ("b", 345.0)]
        XCTAssertEqual(at(tracker, 0, limit, fovDeg: 120)["b"]?.bottom, 200)
        // 縮んで札が一時的に重なっても段を変えず、端から入った山の札も増やさない。
        for (ms, fov) in [(50.0, 140.0), (200.0, 130.0)] {
            let pulled = at(tracker, ms, [("a", 260), ("b", 340), ("c", 520)], key: fov, fovDeg: fov)
            XCTAssertEqual(Set(pulled.keys), ["a", "b"])
            XCTAssertEqual(pulled["b"]?.bottom, 200)
            XCTAssertFalse(tracker.animating)
        }
        XCTAssertEqual(at(tracker, 500, limit, fovDeg: 120)["b"]?.bottom, 200)
        XCTAssertFalse(tracker.animating)
    }

    func testFadesContinueBeyondZoomLimits() {
        for fov in [13.0, 140.0] {
            let tracker = PanoramaLabelTracker()
            _ = at(tracker, 0, [("a", 60)])
            _ = at(tracker, 300, [("a", 20), ("b", 400)])
            let half = at(tracker, 450, [("a", 100), ("b", 400)], fovDeg: fov)
            XCTAssertEqual(half["a"]?.alpha, 0.5)
            XCTAssertEqual(half["b"]?.tappable, true)
            XCTAssertTrue(tracker.animating)
            let end = at(tracker, 600, [("a", 100), ("b", 400)], fovDeg: fov)
            XCTAssertNil(end["a"])
            XCTAssertEqual(end["b"]?.alpha, 1)
            XCTAssertFalse(tracker.animating)
        }
    }
}
