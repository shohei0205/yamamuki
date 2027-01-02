// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 先読みの範囲を除き、画面内で地図と下地のどちらが見えるかを判定する。
public struct MapCoverage: Sendable {
    public enum Sources: Sendable { case none, map, surface, both }

    public enum Visible: Sendable {
        case none, partial, full

        // 地表が隠れた直後も、出典を残す間は地図と同じ行にまとめる。
        public func sources(includeSurface: Bool) -> Sources {
            if self == .none { return includeSurface ? .surface : .none }
            return includeSurface ? .both : .map
        }
    }

    // タイルが届いたときだけ外周と穴の縁を拾う。隣り合うタイルの共通辺は数えない。
    private let edges: [(PlanOffset, PlanOffset)]

    public init(_ tiles: [SurfaceTile: SurfaceRaster.TileMesh]) {
        var segments: [(PlanOffset, PlanOffset)] = []
        for (tile, mesh) in tiles {
            let n = mesh.divisions
            func side(_ dx: Int, _ dy: Int, _ first: Int, _ step: Int) {
                guard tiles[SurfaceTile(z: tile.z, x: tile.x + dx, y: tile.y + dy)] == nil else { return }
                for j in 0..<n {
                    let a = first + j * step
                    segments.append((mesh.vertices[a], mesh.vertices[a + step]))
                }
            }
            side(0, -1, 0, 1)
            side(0, 1, n * (n + 1), 1)
            side(-1, 0, 0, n + 1)
            side(1, 0, n, n + 1)
        }
        edges = segments
    }

    public func visible(_ frame: SurfaceFrame, observer: MapCenter, center: MapCenter, heading: Double,
                        width: Double, height: Double, originX: Double, originY: Double, pixelsPerKm: Double) -> Visible {
        guard width > 0, height > 0, pixelsPerKm > 0 else { return .none }
        let angle = PanGeometry.imageHeading(observer, viewport: center,
            imageCenter: frame.projectionCenter, heading: heading)
        let offset = DialGeometry.project(
            distanceKm: GeoMath.distanceKm(frame.projectionCenter.latitude, frame.projectionCenter.longitude, center.latitude, center.longitude),
            bearingDeg: GeoMath.bearingDeg(frame.projectionCenter.latitude, frame.projectionCenter.longitude, center.latitude, center.longitude),
            headingDeg: angle)
        let ox = originX - offset.x * pixelsPerKm
        let oy = originY + offset.y * pixelsPerKm
        let c = cos(angle * .pi / 180) * pixelsPerKm
        let s = sin(angle * .pi / 180) * pixelsPerKm
        var inside = false
        for (a, b) in edges {
            let x = ox + a.x * c + a.y * s
            let y = oy + a.y * c - a.x * s
            let u = ox + b.x * c + b.y * s
            let v = oy + b.y * c - b.x * s
            if max(y, v) <= 0 || min(y, v) >= height { continue }
            // 辺を画面の上下で切り、左右の間に入れば地図と下地が両方見える。
            func at(_ h: Double) -> Double { x + (u - x) * min(1, max(0, (h - y) / (v - y))) }
            let left = y == v ? x : at(0)
            let right = y == v ? u : at(height)
            if max(left, right) > 0 && min(left, right) < width { return .partial }
            // 画面に縁がなければ、中心から右向きに縁を奇数回横切るときだけ全面が地図。
            if (y > height / 2) != (v > height / 2) && at(height / 2) > width / 2 { inside.toggle() }
        }
        return inside ? .full : .none
    }
}
