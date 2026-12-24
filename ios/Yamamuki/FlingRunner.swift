// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import QuartzCore
import YamamukiCore

/// フリックのあとの慣性(`Fling`)と、二本指の操作のあとの慣性(`PinchFling`)を、画面の描き直しに合わせて進める。
/// メインスレッドで使う。
final class FlingRunner: NSObject {
    private var link: CADisplayLink?
    private var began: CFTimeInterval?
    private var durationS = 0.0
    /// 描き直すたびに、始めてからの秒数を渡して呼ぶ。
    private var frame: ((Double) -> Void)?

    var isRunning: Bool { link != nil }

    /// 指を離したときの速さ `velocity`(pt/秒)で動かし始め、描き直すたびに `step` へ前からの動き(pt)を渡す。
    func start(velocity: PlanOffset, step: @escaping (Double, Double) -> Void) {
        stop()
        guard let fling = Fling(velocity: velocity) else { return }
        var last = PlanOffset(x: 0, y: 0)
        run(durationS: fling.durationS) { elapsed in
            let offset = fling.offset(at: elapsed)
            let dx = offset.x - last.x, dy = offset.y - last.y
            last = offset
            step(dx, dy)
        }
    }

    /// 二本指の操作のあとの慣性 `fling` で動かし始め、描き直すたびに `step` へ前からの倍率と角度(°)を渡す。nil なら動かさない。
    /// `step` は、拡縮で表示が変わったかを返す。限界に当たって変わらず、回転も残っていなければ終える(止まって見えるのに、
    /// 次のタップを慣性を止めるためのものとみなさないように)。
    func start(_ fling: PinchFling?, step: @escaping (_ zoom: Double, _ rotationDeg: Double) -> Bool) {
        stop()
        guard let fling else { return }
        var lastZoom = 1.0, lastRotation = 0.0
        run(durationS: fling.durationS) { [weak self] elapsed in
            let zoom = fling.zoom(at: elapsed), rotation = fling.rotation(at: elapsed)
            let zoomStep = zoom / lastZoom, rotationStep = rotation - lastRotation
            lastZoom = zoom
            lastRotation = rotation
            let zoomed = step(zoomStep, rotationStep)
            if zoomStep != 1 && !zoomed && rotationStep == 0 { self?.stop() }
        }
    }

    func stop() {
        link?.invalidate()
        link = nil
        frame = nil
        began = nil
    }

    private func run(durationS: Double, frame: @escaping (Double) -> Void) {
        self.durationS = durationS
        self.frame = frame
        let link = CADisplayLink(target: self, selector: #selector(tick(_:)))
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    @objc private func tick(_ link: CADisplayLink) {
        guard let frame else { return }
        guard let began else {
            began = link.timestamp
            return
        }
        let elapsed = link.timestamp - began
        if elapsed >= durationS { stop() }
        frame(elapsed)
    }
}
