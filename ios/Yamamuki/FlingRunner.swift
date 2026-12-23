// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import QuartzCore
import YamamukiCore

/// フリックのあとの慣性(`Fling`)を、画面の描き直しに合わせて進める。メインスレッドで使う。
final class FlingRunner: NSObject {
    private var link: CADisplayLink?
    private var fling: Fling?
    private var began: CFTimeInterval?
    private var last = PlanOffset(x: 0, y: 0)
    private var step: ((Double, Double) -> Void)?

    var isRunning: Bool { link != nil }

    /// 指を離したときの速さ `velocity`(pt/秒)で動かし始め、描き直すたびに `step` へ前からの動き(pt)を渡す。
    func start(velocity: PlanOffset, step: @escaping (Double, Double) -> Void) {
        stop()
        guard let fling = Fling(velocity: velocity) else { return }
        self.fling = fling
        self.step = step
        let link = CADisplayLink(target: self, selector: #selector(tick(_:)))
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    func stop() {
        link?.invalidate()
        link = nil
        fling = nil
        step = nil
        began = nil
        last = PlanOffset(x: 0, y: 0)
    }

    @objc private func tick(_ link: CADisplayLink) {
        guard let fling, let step else { return }
        guard let began else {
            began = link.timestamp
            return
        }
        let elapsed = link.timestamp - began
        let offset = fling.offset(at: elapsed)
        let dx = offset.x - last.x, dy = offset.y - last.y
        last = offset
        if elapsed >= fling.durationS { stop() }
        step(dx, dy)
    }
}
