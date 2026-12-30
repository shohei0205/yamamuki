// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit
import YamamukiCore

/// 方位盤(2D)と眺望(3D)で、Canvasと同じ座標系でタップと複数指を扱う。上に重なるボタンは通常のSwiftUI操作を保つ。
struct DialTouchSurface: UIViewRepresentable {
    /// 描画原点(双眼鏡)の画面下端からの高さ。
    let originBottom: Double
    /// フリックや二本指の操作で指を離したあとの慣性。触れたら止める。
    let fling: FlingRunner
    /// 一本指のドラッグの移動と二本指の回転を、離したあとも慣性で動かし続けてよいか。拡大・縮小はいつでも続ける。
    let canFling: () -> Bool
    /// 3D で、縦にも動かせるか(透視投影か拡大中なら true を返す)。nil なら 2D。3D では、横は `canFling`、縦はこれが true のときだけ速さを数え、
    /// 動かせない向きに慣性が付かないようにする。二本指の回転の速さは数えない。
    var pansVertically: (() -> Bool)?
    /// 2D の表示範囲。拡縮の限界付近で回転を見分けるために使う。
    var mapRangeKm: Double?
    /// 二本指で拡大・縮小を始めたら、地図を回さないようにするか(`PinchLock`)。
    var separatesPinch: () -> Bool = { false }
    let onPan: (Double, Double, Double) -> Void
    /// 拡縮で表示が変わったかを返す(限界に当たっていれば false)。
    let onTransform: (Double, Double, PlanOffset, PlanOffset, Double) -> Bool
    /// 最初の指が触れたとき(true)と、すべての指が離れたとき(false)に呼ぶ。
    var onTouch: (Bool) -> Void = { _ in }
    let onTap: (CGPoint) -> Void

    func makeUIView(context: Context) -> TouchView {
        let view = TouchView()
        view.isMultipleTouchEnabled = true
        view.backgroundColor = .clear
        view.callbacks = self
        return view
    }

    func updateUIView(_ view: TouchView, context: Context) { view.callbacks = self }

    final class TouchView: UIView {
        var callbacks: DialTouchSurface?
        private var active: [UITouch] = []
        private var previous: [CGPoint] = []
        private var start = CGPoint.zero
        private var dragging = false
        private var multiTouch = false
        /// 今の指が、慣性の動きを止めるために触れたものか。そのまま離しても、山名などのタップとみなさない。
        private var stoppedFling = false
        private var velocity = SwipeVelocity()
        private var pinch = PinchVelocity()
        private var pinchLock = PinchLock()
        /// 二本指の中間点。慣性で拡大・縮小と回転を続けるときの中心にする。
        private var pinchCenter = PlanOffset(x: 0, y: 0)

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
            if active.isEmpty, let first = touches.first {
                start = first.location(in: self)
                dragging = false
                multiTouch = false
                stoppedFling = callbacks?.fling.isRunning == true
                callbacks?.fling.touchDown()
                callbacks?.onTouch(true)
                velocity = SwipeVelocity()
            }
            let count = active.count
            active.append(contentsOf: touches)
            if active.count > 1 { multiTouch = true }
            pinchLock.fingersChanged(from: count, to: active.count)
            if let time = touches.first?.timestamp { pinch.fingersChanged(from: count, to: active.count, timeS: time) }
            previous = active.map { $0.location(in: self) }
        }

        override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
            let points = active.map { $0.location(in: self) }
            defer { previous = points }
            guard points.count == previous.count else { return }
            let originBottom = callbacks?.originBottom ?? DialGeometry.originBottom
            if points.count == 1 && !multiTouch {
                let p = points[0]
                let pansVertically = callbacks?.pansVertically
                velocity.add(timeS: active[0].timestamp, x: pansVertically != nil && callbacks?.canFling() == false ? 0 : Double(p.x),
                             y: pansVertically?() == false ? 0 : Double(p.y))
                let distance = hypot(p.x - start.x, p.y - start.y)
                guard dragging || distance > 8 else { return }
                let old = dragging ? previous[0] : start
                dragging = true
                pan(Double(p.x - old.x), Double(p.y - old.y))
            } else if points.count == 2 {
                let a = previous[0], b = previous[1], c = points[0], d = points[1]
                let oldDistance = hypot(b.x - a.x, b.y - a.y)
                guard oldDistance > 0 else { return }
                let zoom = Double(hypot(d.x - c.x, d.y - c.y) / oldDistance)
                let angle = Double(atan2(d.y - c.y, d.x - c.x) - atan2(b.y - a.y, b.x - a.x)) * 180 / .pi
                func midpoint(_ p: CGPoint, _ q: CGPoint) -> PlanOffset {
                    PlanOffset(x: Double((p.x + q.x - bounds.width) / 2),
                        y: Double((p.y + q.y) / 2 - bounds.height) + originBottom)
                }
                var step = PinchStep(zoom: zoom, rotationDeg: Heading.delta(0, angle))
                if let callbacks, let range = callbacks.mapRangeKm, callbacks.canFling() {
                    step = pinchLock.filter(zoom: step.zoom, rotationDeg: step.rotationDeg, span: Double(oldDistance),
                                            rangeKm: range, separate: callbacks.separatesPinch())
                }
                pinchCenter = midpoint(c, d)
                if let callbacks, let time = touches.first?.timestamp {
                    let rotates = callbacks.pansVertically == nil && callbacks.canFling()
                    pinch.add(timeS: time, zoom: step.zoom, rotationDeg: rotates ? step.rotationDeg : 0)
                }
                transform(step.zoom, step.rotationDeg, from: midpoint(a, b), to: pinchCenter)
            }
        }

        private func pan(_ dx: Double, _ dy: Double) {
            guard let callbacks else { return }
            callbacks.onPan(dx, dy, Double(bounds.height) - DialGeometry.chartInsetFor(originBottom: callbacks.originBottom))
        }

        @discardableResult
        private func transform(_ zoom: Double, _ rotation: Double, from previous: PlanOffset, to midpoint: PlanOffset) -> Bool {
            guard let callbacks else { return false }
            return callbacks.onTransform(zoom, rotation, previous, midpoint, Double(bounds.height) - DialGeometry.chartInsetFor(originBottom: callbacks.originBottom))
        }

        override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
            if !dragging && !multiTouch && !stoppedFling, let touch = touches.first {
                let p = touch.location(in: self)
                if hypot(p.x - start.x, p.y - start.y) <= 8 { callbacks?.onTap(p) }
            }
            if dragging && !multiTouch, let touch = touches.first, let callbacks, callbacks.canFling() || callbacks.pansVertically?() == true {
                callbacks.fling.start(velocity: velocity.at(timeS: touch.timestamp)) { [weak self] dx, dy in self?.pan(dx, dy) }
            }
            let count = active.count
            active.removeAll { touches.contains($0) }
            if active.isEmpty { callbacks?.onTouch(false) }
            previous = active.map { $0.location(in: self) }
            if let time = touches.first?.timestamp {
                pinch.fingersChanged(from: count, to: active.count, timeS: time)
                if multiTouch && active.isEmpty, let callbacks {
                    let center = pinchCenter
                    callbacks.fling.start(pinch.fling(at: time)) { [weak self] zoom, rotation in
                        self?.transform(zoom, rotation, from: center, to: center) ?? false
                    }
                }
            }
            if active.isEmpty { callbacks?.fling.finishGesture() }
        }

        override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
            // 残った指を新しいドラッグやタップとして扱わない。
            multiTouch = true
            callbacks?.fling.stop()
            pinch = PinchVelocity()
            active.removeAll { touches.contains($0) }
            if active.isEmpty { callbacks?.onTouch(false) }
            previous = active.map { $0.location(in: self) }
        }
    }
}
