// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Combine
import QuartzCore
import YamamukiCore

/// フリックのあとの慣性(`Fling`)と、二本指の操作のあとの慣性(`PinchFling`)を、画面の描き直しに合わせて進める。
/// メインスレッドで使う。
final class FlingRunner: NSObject, ObservableObject {
    private let zoomClock = FrameClock()
    private let panClock = FrameClock()
    var isRunning: Bool { zoomClock.isRunning || panClock.isRunning }

    @Published var mapPull = MapPull()
    var mapRotation = MapRotation()
    @Published private(set) var zoomPull = EdgePull()
    @Published private(set) var tiltPull = EdgePull()

    func zoom(_ factor: Double, span: Double, panorama: Bool, midpoint: PlanOffset? = nil) -> Double {
        // 二本指に移ったら、上下のバネだけを戻しながらピンチを受け付ける。
        settleTilt()
        let (step, pull) = zoomPull.zoom(factor, span: span, panorama: panorama, midpoint: midpoint)
        if pull != zoomPull { zoomPull = pull }
        return step
    }

    func tilt(_ dy: Double, range: ClosedRange<Double>) -> Double {
        settleZoom()
        let (step, pull) = tiltPull.move(dy, range: range)
        if pull != tiltPull { tiltPull = pull }
        return step
    }

    func start(velocity: PlanOffset, step: @escaping (Double, Double) -> Void) {
        guard mapPull == MapPull() else { return }
        let fling = Fling(velocity: velocity)
        var last = PlanOffset(x: 0, y: 0)
        run(duration: fling?.durationS ?? 0, zoom: false) { time, returning in
            let offset = fling?.offset(at: time) ?? last
            let dx = offset.x - last.x, dy = offset.y - last.y
            last = offset
            if dx != 0 || !returning { step(dx, returning ? 0 : dy) }
            return (dy, dx != 0)
        }
    }

    func start(_ fling: PinchFling?, step: @escaping (Double, Double) -> Bool) {
        var lastZoom = 1.0, lastRotation = 0.0
        run(duration: fling?.durationS ?? 0, zoom: true) { time, returning in
            let zoom = fling?.zoom(at: time) ?? lastZoom
            let rotation = fling?.rotation(at: time) ?? lastRotation
            let factor = zoom / lastZoom, angle = rotation - lastRotation
            lastZoom = zoom
            lastRotation = rotation
            if !returning || angle != 0 { _ = step(returning ? 1 : factor, angle) }
            return (log(factor), angle != 0)
        }
    }

    /// 触れ直したときは伸びを残し、次の指の動きに引き継ぐ。
    func touchDown() {
        zoomClock.stop()
        panClock.stop()
        mapRotation = MapRotation()
    }

    /// 動かさずに離したときも、残った伸びを戻す。
    func finishGesture() {
        settleTilt()
        settleZoom()
        settleMap()
    }

    private func settleMap() {
        guard mapPull != MapPull(), !isRunning else { return }
        let initial = mapPull
        panClock.start { [weak self] time in
            guard let self else { return }
            self.mapPull = initial.returning(time)
            if self.mapPull == MapPull() { self.panClock.stop() }
        }
    }

    private func settleTilt() {
        if tiltPull.distance != 0 && !panClock.isRunning { run(duration: 0, zoom: false) { _, _ in (0, false) } }
    }

    private func settleZoom() {
        if zoomPull.distance != 0 && !zoomClock.isRunning { run(duration: 0, zoom: true) { _, _ in (0, false) } }
    }

    func stop() {
        touchDown()
        if mapPull != MapPull() { mapPull = MapPull() }
        if zoomPull.distance != 0 { zoomPull = EdgePull() }
        if tiltPull.distance != 0 { tiltPull = EdgePull() }
    }

    /// 境界でバネに切り替える。上下の端では横移動を、拡縮の端では回転を続ける。
    private func run(duration: Double, zoom: Bool, step: @escaping (Double, Bool) -> (Double, Bool)) {
        var initial = zoom ? zoomPull : tiltPull
        guard duration > 0 || initial.distance != 0 else { return }
        var hit = initial.distance != 0 ? 0.0 : Double.infinity
        var speed = 0.0, previous = 0.0
        let clock = zoom ? zoomClock : panClock
        clock.start { [weak self, weak clock] time in
            guard let self else { clock?.stop(); return }
            guard time > previous else { return }
            let (delta, other) = step(time, hit.isFinite)
            if !zoom && self.mapPull != MapPull() {
                clock?.stop()
                self.settleMap()
                return
            }
            if previous == 0 && hit == 0 { speed = delta / time }
            let pull = zoom ? self.zoomPull : self.tiltPull
            if !hit.isFinite && pull.distance != 0 {
                initial = pull
                hit = time
                speed = delta / (time - previous)
            }
            previous = time
            if hit.isFinite {
                let next = initial.returning(seconds: time - hit, speed: speed)
                if zoom { self.zoomPull = next } else { self.tiltPull = next }
                if next.distance == 0 && !other { clock?.stop() }
            } else if time >= duration { clock?.stop() }
            if clock?.isRunning == false { self.settleMap() }
        }
    }
}

/// 拡縮と上下の移動を別々に止められるように、描画の時刻をそれぞれで測る。
private final class FrameClock: NSObject {
    private var link: CADisplayLink?
    private var began: CFTimeInterval?
    private var frame: ((Double) -> Void)?
    var isRunning: Bool { link != nil }

    func stop() {
        link?.invalidate()
        link = nil
        frame = nil
        began = nil
    }

    func start(_ frame: @escaping (Double) -> Void) {
        stop()
        self.frame = frame
        let link = CADisplayLink(target: self, selector: #selector(tick(_:)))
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    @objc private func tick(_ link: CADisplayLink) {
        guard let began else {
            began = link.timestamp
            return
        }
        frame?(link.timestamp - began)
    }
}
