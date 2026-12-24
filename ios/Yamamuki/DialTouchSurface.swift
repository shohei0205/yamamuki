// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI
import UIKit
import YamamukiCore

/// 方位盤(2D)と眺望(3D)で、Canvasと同じ座標系でタップと複数指を扱う。上に重なるボタンは通常のSwiftUI操作を保つ。
struct DialTouchSurface: UIViewRepresentable {
    /// 描画原点(双眼鏡)の画面下端からの高さ。
    let originBottom: Double
    /// フリックして指を離したあとの慣性。触れたら止める。
    let fling: FlingRunner
    /// 一本指のドラッグを離したあと、慣性で動かし続けてよいか。
    let canFling: () -> Bool
    /// 横の動きだけを使う(3D)。縦に払っても慣性が付かないよう、縦の速さを数えない。
    var horizontalOnly = false
    let onPan: (Double, Double, Double) -> Void
    let onTransform: (Double, Double, PlanOffset, PlanOffset, Double) -> Void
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

        override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
            if active.isEmpty, let first = touches.first {
                start = first.location(in: self)
                dragging = false
                multiTouch = false
                stoppedFling = callbacks?.fling.isRunning == true
                callbacks?.fling.stop()
                velocity = SwipeVelocity()
            }
            active.append(contentsOf: touches)
            if active.count > 1 { multiTouch = true }
            previous = active.map { $0.location(in: self) }
        }

        override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
            let points = active.map { $0.location(in: self) }
            defer { previous = points }
            guard points.count == previous.count else { return }
            let originBottom = callbacks?.originBottom ?? DialGeometry.originBottom
            if points.count == 1 && !multiTouch {
                let p = points[0]
                velocity.add(timeS: active[0].timestamp, x: Double(p.x), y: callbacks?.horizontalOnly == true ? 0 : Double(p.y))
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
                callbacks?.onTransform(zoom, Heading.delta(0, angle), midpoint(a, b), midpoint(c, d), Double(bounds.height) - DialGeometry.chartInsetFor(originBottom: originBottom))
            }
        }

        private func pan(_ dx: Double, _ dy: Double) {
            guard let callbacks else { return }
            callbacks.onPan(dx, dy, Double(bounds.height) - DialGeometry.chartInsetFor(originBottom: callbacks.originBottom))
        }

        override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
            if !dragging && !multiTouch && !stoppedFling, let touch = touches.first {
                let p = touch.location(in: self)
                if hypot(p.x - start.x, p.y - start.y) <= 8 { callbacks?.onTap(p) }
            }
            if dragging && !multiTouch, let touch = touches.first, let callbacks, callbacks.canFling() {
                callbacks.fling.start(velocity: velocity.at(timeS: touch.timestamp)) { [weak self] dx, dy in self?.pan(dx, dy) }
            }
            active.removeAll { touches.contains($0) }
            previous = active.map { $0.location(in: self) }
        }

        override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
            // 残った指を新しいドラッグやタップとして扱わない。
            multiTouch = true
            active.removeAll { touches.contains($0) }
            previous = active.map { $0.location(in: self) }
        }
    }
}
