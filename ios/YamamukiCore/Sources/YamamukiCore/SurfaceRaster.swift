// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 方位盤の背景に貼る地表の画像 1 枚の範囲。中心から東西南北へ `radiusKm` の正方形で、北が上。
/// 画像の中の位置は、山と同じく中心からの距離と方位で決める(方位盤の上で山とずれないように)。
public struct SurfaceFrame: Hashable, Sendable {
    public let centerLat: Double
    public let centerLon: Double
    public let radiusKm: Double

    public let onlineLevel: SurfaceLevel?
    public var onlineView: SurfaceRaster.Viewport?

    // 取得範囲が移っても、タイルは山と同じ観測点から投影する。
    public var onlineOrigin: MapCenter?
    public var projectionCenter: MapCenter { onlineOrigin ?? MapCenter(centerLat, centerLon) }

    public init(centerLat: Double, centerLon: Double, radiusKm: Double, onlineLevel: SurfaceLevel? = nil) {
        self.onlineLevel = onlineLevel
        self.centerLat = centerLat
        self.centerLon = centerLon
        self.radiusKm = radiusKm
    }
}

/// 地表のタイルを、方位盤に貼る 1 枚の画像に並べ直す。
///
/// タイルは Web メルカトルで、方位盤は現在地からの距離と方位の平面図なので、タイルをそのまま貼ると継ぎ目がずれる。
/// そこで、表示している場所を中心に北が上の広域画像と詳細画像を作り、方位盤では一緒に回して貼る。オンライン地図では実画面の縮尺で選んだタイルを直接描く。
/// 画像は、表示する場所や表示範囲が大きく変わったときだけ作り直す(`needsRender`)。
public enum SurfaceRaster {
    /// 画像の一辺の画素数。
    public static let size = 1280

    /// 画面のいちばん遠い端までの距離の、表示範囲(現在地から画面上端まで)に対する比。画面の角と、上端より上の余白の分。
    public static let reach = 1.2

    /// 作る画像の半径を、画面に要る半径よりどれだけ広くするか。少し動かしたくらいでは作り直さないための余裕。
    private static let margin = 1.5

    /// 画像の半径の刻み。拡縮のたびに作り直さないよう、段階にする。
    private static let minRadiusKm = 2.0
    private static let radiusStep = 2.0.squareRoot()

    /// 画像が、今の表示範囲に合う半径のこの倍より広くなったら、粗すぎるので作り直す。
    private static let tooWide = 2.0

    /// 緯度経度を正確に求める格子の間隔(画素)。間の画素は、格子の値から直線で求める。
    private static let grid = 32

    /// 表示範囲 `rangeKm` のときに作る画像の半径。
    public static func radiusKm(_ rangeKm: Double) -> Double {
        let needed = rangeKm * reach * margin
        var radius = minRadiusKm
        while radius < needed { radius *= radiusStep }
        return radius
    }

    // 作成する画像の中心だけを緯度・経度 0.00025 度刻みにする。表示位置は丸めない。
    // 移動の履歴にかかわらず同じ画像を選び、格子内の GPS の揺れでは作り直さない。
    public static func detailFrame(_ lat: Double, _ lon: Double, _ rangeKm: Double) -> SurfaceFrame {
        func snap(_ value: Double) -> Double { floor(value * 4000 + 0.5) / 4000 }
        return SurfaceFrame(centerLat: snap(lat), centerLon: snap(lon), radiusKm: radiusKm(rangeKm))
    }

    /// 画像を作り直すか。まだ無いとき、画面が画像からはみ出すとき、画像が粗すぎるときに作り直す。
    /// `centerLat`・`centerLon` は画面の基準の位置(ヘディングアップでは現在地、手動位置モードでは動かした先)。
    public static func needsRender(_ frame: SurfaceFrame?, centerLat: Double, centerLon: Double, rangeKm: Double, prefetch: Bool = false) -> Bool {
        guard let frame else { return true }
        let drift = GeoMath.distanceKm(frame.centerLat, frame.centerLon, centerLat, centerLon)
        // 先読みでは余白を使い切る前に次の範囲の準備を始める。
        if drift + rangeKm * reach * (prefetch ? 1.25 : 1) > frame.radiusKm { return true }
        // 拡大中は次の解像度の準備を、通常の作り直しより 1 段早める。
        let limit = prefetch ? 1.5 : tooWide
        return frame.radiusKm > radiusKm(rangeKm) * limit
    }

    // 拡大前の画像は、今の下絵が画面を覆えず、元の画像なら端まで届く間だけ使う。
    // 粗さは問わず、描画原点から最も遠い角までの距離で判定する。
    public static func useWiderPreview(_ current: SurfaceFrame?, wider: SurfaceFrame, lat: Double, lon: Double, reachKm: Double) -> Bool {
        func covers(_ frame: SurfaceFrame) -> Bool {
            frame.radiusKm >= reachKm &&
                GeoMath.distanceKm(frame.centerLat, frame.centerLon, lat, lon) <= frame.radiusKm - reachKm
        }
        if let current, current.radiusKm >= wider.radiusKm || covers(current) { return false }
        return covers(wider)
    }

    // CPU でも余白がなくなる前に次の詳細画像を準備し、同じ範囲は二度描かない。
    public static func cpuDetailFrame(_ current: SurfaceFrame?, _ lat: Double, _ lon: Double, _ rangeKm: Double) -> SurfaceFrame? {
        guard needsRender(current, centerLat: lat, centerLon: lon, rangeKm: rangeKm, prefetch: true) else { return nil }
        let next = detailFrame(lat, lon, rangeKm)
        return next == current ? nil : next
    }

    public static func useMapPreview(_ detail: SurfaceFrame?, complete: Bool, preview: SurfaceFrame,
                                     lat: Double, lon: Double, rangeKm: Double) -> Bool {
        guard let detail else { return true }
        if complete && !needsRender(detail, centerLat: lat, centerLon: lon, rangeKm: rangeKm) { return false }
        if !needsRender(preview, centerLat: lat, centerLon: lon, rangeKm: rangeKm) { return true }
        // 次の画像が届くまで、同じ縮尺なら画面中心に近い方のタイルを残す。
        guard preview.radiusKm == detail.radiusKm else { return false }
        return GeoMath.distanceKm(preview.centerLat, preview.centerLon, lat, lon) <
            GeoMath.distanceKm(detail.centerLat, detail.centerLon, lat, lon)
    }

    public static let previewSize = size / 2

    // 前の広域画像の外まで一気に動いたら、画素数を 1/4 にして表示を急ぐ。
    public static func previewSizeForMove(_ previous: SurfaceFrame?, next: SurfaceFrame, online: Bool = false) -> Int {
        guard !online, let previous else { return previewSize }
        let drift = GeoMath.distanceKm(previous.centerLat, previous.centerLon, next.centerLat, next.centerLon)
        return drift >= previous.radiusKm ? previewSize / 2 : previewSize
    }

    // 初回と同じズームでの移動は届いた分から表示する。別のズームは全区画の取得が終わるまで待つ。
    public static func canShowTiles(current: Int?, next: Int, complete: Bool) -> Bool {
        current == nil || current == next || complete
    }

    // 同じズームの隣接タイルから、補間に使う四辺と四隅を 1 画素ずつ取る。
    // 座標は元画像の左上から数える。隣が未取得なら自分の端を延ばす。
    public struct TileBorder: Sendable {
        let dx: Int
        let dy: Int
        private var side: Int { OnlineSurface.tilePixels }
        public func neighbor(_ tile: SurfaceTile) -> SurfaceTile {
            SurfaceTile(z: tile.z, x: tile.x + dx, y: tile.y + dy)
        }
        public var x: Int { dx < 0 ? 0 : (dx > 0 ? side + 1 : 1) }
        public var y: Int { dy < 0 ? 0 : (dy > 0 ? side + 1 : 1) }
        public var width: Int { dx == 0 ? side : 1 }
        public var height: Int { dy == 0 ? side : 1 }
        public func sourceX(_ adjacent: Bool) -> Int { (adjacent ? -dx : dx) > 0 ? side - 1 : 0 }
        public func sourceY(_ adjacent: Bool) -> Int { (adjacent ? -dy : dy) > 0 ? side - 1 : 0 }
    }

    public static let tileBorders: [TileBorder] = (-1...1).flatMap { y in
        (-1...1).filter { x in x != 0 || y != 0 }.map { x in TileBorder(dx: x, dy: y) }
    }

    /// 隣り合う区画の辺は同じ世界座標から計算する。頂点は中心から東・南への距離（km）。
    public struct TileMesh: Sendable {
        public let tile: SurfaceTile
        public let divisions: Int
        public let vertices: [PlanOffset]

        public init(_ frame: SurfaceFrame, tile: SurfaceTile) {
            self.tile = tile
            divisions = 1 << min(3, max(0, 13 - tile.z))
            let origin = frame.projectionCenter
            let count = SurfaceTiles.tileCount(tile.z) * Double(divisions)
            var points: [PlanOffset] = []
            for y in 0...divisions {
                let lat = SurfaceTiles.latitude(Double(tile.y * divisions + y) / count)
                for x in 0...divisions {
                    let lon = SurfaceTiles.longitude(Double(tile.x * divisions + x) / count)
                    let p = DialGeometry.project(
                        distanceKm: GeoMath.distanceKm(origin.latitude, origin.longitude, lat, lon),
                        bearingDeg: GeoMath.bearingDeg(origin.latitude, origin.longitude, lat, lon), headingDeg: 0)
                    points.append(PlanOffset(x: p.x, y: -p.y))
                }
            }
            vertices = points
            errorsKm = Self.coarseningErrors(points, divisions)
        }

        private let errorsKm: [Double]

        // 格子を半分にすると、消える頂点は水平・垂直・右上から左下への辺の中点になる。
        // 各段の最大のずれを足し、元の格子からのずれの上限を求める。
        private static func coarseningErrors(_ points: [PlanOffset], _ n: Int) -> [Double] {
            var errors: [Double] = []
            var h = 1
            while h < n {
                var worst = 0.0
                for y in stride(from: 0, through: n, by: h) {
                    for x in stride(from: 0, through: n, by: h) {
                        let dx = x & h
                        let dy = y & h
                        if dx == 0 && dy == 0 { continue }
                        let i = y * (n + 1) + x
                        let offset = dy * (n + 1) - dx
                        let a = points[i - offset], b = points[i + offset], p = points[i]
                        worst = max(worst, hypot(p.x - (a.x + b.x) / 2, p.y - (a.y + b.y) / 2))
                    }
                }
                errors.append((errors.last ?? 0) + worst)
                h *= 2
            }
            return errors
        }

        public func drawingStep(pixelsPerKm: Double) -> Int {
            var step = 1
            for error in errorsKm {
                if error * pixelsPerKm > 0.5 { break }
                step *= 2
            }
            return step
        }
    }

    // 広い範囲では一度のフリックで数百 km 動くので、広域画像の更新を早める。
    public static func fastPreview(_ rangeKm: Double) -> Bool { rangeKm >= 160 }

    // 広域画像の中心を進行方向にずらした直後は、同じ場所で作り直さないだけの余裕を残す。
    public static func previewFrame(_ previous: SurfaceFrame?, lat: Double, lon: Double, rangeKm: Double, online: Bool = false) -> SurfaceFrame? {
        let radius = radiusKm(rangeKm)
        // オンライン地図は拡大したら新しい縮尺のキャッシュを探す。
        let maxRadius = online ? 2 * radius : 4 * radius
        let reserve = !online && fastPreview(rangeKm) ? 1.25 * radius : radius
        if let previous, previous.radiusKm <= maxRadius,
           GeoMath.distanceKm(previous.centerLat, previous.centerLon, lat, lon) + reserve <= previous.radiusKm {
            return nil
        }
        // 同じ縮尺で移動したら、後方の詳細範囲を残しつつ進行方向を先読みする。
        if let previous, previous.radiusKm == 2 * radius {
            let bearing = GeoMath.bearingDeg(lat, lon, previous.centerLat, previous.centerLon) + 180
            let ahead = GeoMath.destination(lat, lon, distanceKm: radius / 2, bearingDeg: bearing)
            return SurfaceFrame(centerLat: ahead.lat, centerLon: ahead.lon, radiusKm: 2 * radius)
        }
        return SurfaceFrame(centerLat: lat, centerLon: lon, radiusKm: 2 * radius)
    }

    /// `frame` の画像の 1 画素の長さ(m)。
    public static func metersPerPixel(_ frame: SurfaceFrame, size: Int = SurfaceRaster.size) -> Double {
        frame.radiusKm * 2000 / Double(size)
    }

    /// 出力の 2 画素分の距離に収まる最も粗い段を選ぶ。該当しなければ最も細かい段、段が無ければ nil。
    public static func chooseLevel(_ levels: [SurfaceLevel], frame: SurfaceFrame, size: Int = SurfaceRaster.size,
                                   view: Viewport? = nil) -> SurfaceLevel? {
        // 操作停止後は、画面用画像の画素数の上限を反映した倍率を使う。
        let target = view.map { 1000.0 / $0.pixelsPerKm } ?? metersPerPixel(frame, size: size)
        return chooseLevel(levels, frame: frame, target: 2 * target)
    }

    // 移動中と停止後で地名や道路が切り替わらないよう、実画面の縮尺で一度だけ選ぶ。
    public static func onlineFrame(_ surface: OnlineSurface, lat: Double, lon: Double, rangeKm: Double,
                                   chartPixels: Double) -> SurfaceFrame {
        let frame = SurfaceFrame(centerLat: lat, centerLon: lon, radiusKm: radiusKm(rangeKm))
        let level = chooseLevel(surface.levels, frame: frame, target: 4000 * rangeKm / chartPixels)
        return SurfaceFrame(centerLat: lat, centerLon: lon, radiusKm: frame.radiusKm, onlineLevel: level)
    }

    private static func chooseLevel(_ levels: [SurfaceLevel], frame: SurfaceFrame, target: Double) -> SurfaceLevel? {
        let coarseFirst = levels.sorted {
            SurfaceTiles.metersPerPixel($0, lat: frame.centerLat) > SurfaceTiles.metersPerPixel($1, lat: frame.centerLat)
        }
        // 単位換算で境界値が丸められても、同じ解像度なら粗い段を選ぶ。
        let limit = target.nextUp
        return coarseFirst.first { SurfaceTiles.metersPerPixel($0, lat: frame.centerLat) <= limit } ?? coarseFirst.last
    }

    /// 補間の重みを整数で持つときの 1.0。
    private static let weightOne = 256

    /// 濃さ 255 を、補間の重みを掛けた値で持つときの値(重みの合計は `weightOne` の 2 乗)。
    private static let full = 255 * weightOne * weightOne

    private static let maxSharpness = 8.0

    /// 傾きを整数で持つときの 1.0。
    private static let gainOne = 256

    /// 1 枚のタイルの、森林・陰影・水域の濃さ(1 画素 1 バイト、0〜255)。無いレイヤーは nil。
    public struct TileLayers {
        public let forest: [UInt8]?
        public let hillshade: [UInt8]?
        public let water: [UInt8]?

        public init(forest: [UInt8]?, hillshade: [UInt8]?, water: [UInt8]?) {
            self.forest = forest
            self.hillshade = hillshade
            self.water = water
        }
    }

    // 水面の濃い場所では中州が埋まらないよう、周囲 3×3 の最高濃度の 55% を境にする。
    // 細い川では 34/255 まで下げる。境界を 128 にそろえてから画素間を補間する。
    static func waterMask(_ tile: SurfaceTile, side: Int, raw: [UInt8], gain: Int,
                          columns: Range<Int>? = nil, rows: Range<Int>? = nil,
                          load: (SurfaceTile) throws -> TileLayers?) rethrows -> [UInt8] {
        guard gain > gainOne else { return raw }
        var result = raw
        let blend = min(gain - gainOne, gainOne)
        let count = Int(SurfaceTiles.tileCount(tile.z))
        var neighbors = [SurfaceTile: [UInt8]?]()
        func sample(_ x: Int, _ y: Int) throws -> Int {
            if x >= 0, x < side, y >= 0, y < side { return Int(raw[y * side + x]) }
            let dx = x < 0 ? -1 : (x >= side ? 1 : 0)
            let dy = y < 0 ? -1 : (y >= side ? 1 : 0)
            let key = SurfaceTile(z: tile.z, x: tile.x + dx, y: tile.y + dy)
            guard (0..<count).contains(key.x), (0..<count).contains(key.y) else { return 0 }
            if neighbors[key] == nil { neighbors[key] = .some(try load(key)?.water) }
            guard let data = neighbors[key] ?? nil, data.count == raw.count else { return 0 }
            return Int(data[(y - dy * side) * side + x - dx * side])
        }
        for y in rows ?? (0..<side) {
            for x in columns ?? (0..<side) {
                let i = y * side + x
                let v = Int(raw[i])
                if v <= 12 || v == 255 { continue }
                let left = try sample(x - 1, y)
                let right = try sample(x + 1, y)
                let up = try sample(x, y - 1)
                let down = try sample(x, y + 1)
                let nw = try sample(x - 1, y - 1)
                let ne = try sample(x + 1, y - 1)
                let sw = try sample(x - 1, y + 1)
                let se = try sample(x + 1, y + 1)
                let peak = max(v, max(max(left, right), max(up, down)), max(max(nw, ne), max(sw, se)))
                // 両側に濃い水面があるときだけ、間の薄い画素を中州として残す。
                let banks = max(max(min(left, right), min(up, down)), max(min(nw, se), min(ne, sw)))
                // 水面の濃さと中州との濃度差の両方に応じて補正を徐々に強める。
                let strength = min(70, max(0, peak - 145))
                let valley = (strength * min(46, max(0, banks - v)) + 23) / 46
                let edge = max(34, (peak * 55 + 50) / 100)
                let normalized = max(0, min(255, (128 * v + edge / 2) / edge - valley))
                result[i] = UInt8(v + (((normalized - v) * blend + 128) >> 8))
            }
        }
        return result
    }

    // 2 次 B スプライン。中心の切り替わりで両側の重みと傾きが一致する。
    static func forestSpline(_ s: [Int], _ x: Double, _ y: Double) -> Double {
        let a = 0.5 * (1 - x) * (1 - x), c = 0.5 * x * x
        let b = 1 - a - c
        func row(_ i: Int) -> Double { a * Double(s[i]) + b * Double(s[i + 1]) + c * Double(s[i + 2]) }
        let u = 0.5 * (1 - y) * (1 - y), w = 0.5 * y * y
        return u * row(0) + (1 - u - w) * row(3) + w * row(6)
    }

    // 3×3 の中の 4 区画で対角方向の勾配を二乗し、描画位置に応じて重み付けする。
    // 構造テンソルの -2Jxy / (Jxx + Jyy) に相当。明暗差の小さい場所では通常補間に近づける。
    static func shadeDirection(_ s: [Int], _ x: Double, _ y: Double) -> Double {
        func square(_ v: Int) -> Double { Double(v * v) }
        func energy(_ a: Int, _ b: Int, _ c: Int, _ d: Int) -> Double {
            let top = square(a) * (1 - x) + square(b) * x
            let bottom = square(c) * (1 - x) + square(d) * x
            return top * (1 - y) + bottom * y
        }
        let down = energy(s[0] - s[4], s[1] - s[5], s[3] - s[7], s[4] - s[8])
        let up = energy(s[1] - s[3], s[2] - s[4], s[4] - s[6], s[5] - s[7])
        return (up - down) / (up + down + 64)
    }

    /// 区画全体が欠けたときだけ、最も近い親の該当部分を元の画素数に拡大する。
    public static func tileWithParents(
        _ tile: SurfaceTile, level: SurfaceLevel, levels: [SurfaceLevel],
        read: (SurfaceTile, SurfaceLevel) -> TileLayers?
    ) -> TileLayers? {
        if let exact = read(tile, level) { return exact }
        for parent in levels.filter({ $0.z < tile.z }).sorted(by: { $0.z > $1.z }) {
            let shift = tile.z - parent.z
            let key = SurfaceTile(z: parent.z, x: tile.x >> shift, y: tile.y >> shift)
            guard let layers = read(key, parent) else { continue }
            let parts = 1 << shift
            let side = level.tilePixels
            let width = parent.tilePixels
            // 親子でタイルの一辺が異なる場合も、画素の中心を親の座標に合わせる。
            func axis(_ index: Int) -> [Double] {
                (0..<side).map { i in
                    let offset = Double(index % parts) + (Double(i) + 0.5) / Double(side)
                    return min(max(offset * Double(width) / Double(parts) - 0.5, 0), Double(width - 1))
                }
            }
            let xs = axis(tile.x)
            let ys = axis(tile.y)
            func expand(_ mask: [UInt8]?) -> [UInt8]? {
                guard let mask else { return nil }
                var out = [UInt8](repeating: 0, count: side * side)
                for y in ys.indices {
                    let top = Int(ys[y])
                    let bottom = min(top + 1, width - 1)
                    let fy = ys[y] - Double(top)
                    func column(_ x: Int) -> Double {
                        Double(mask[top * width + x]) * (1 - fy) + Double(mask[bottom * width + x]) * fy
                    }
                    for x in xs.indices {
                        let left = Int(xs[x])
                        let fx = xs[x] - Double(left)
                        let value = column(left) * (1 - fx) + column(min(left + 1, width - 1)) * fx
                        out[y * side + x] = UInt8(value.rounded())
                    }
                }
                return out
            }
            return TileLayers(forest: expand(layers.forest), hillshade: expand(layers.hillshade), water: expand(layers.water))
        }
        return nil
    }

    /// 元の画素が画像の何画素に拡大されるか(1 以上)。1 画素より細かい段が無くて拡大するときだけ、1 より大きくなる。
    /// 輪郭を鋭くする傾きに使う。
    public static func magnification(_ frame: SurfaceFrame, level: SurfaceLevel, size: Int = SurfaceRaster.size) -> Double {
        let scale = SurfaceTiles.metersPerPixel(level, lat: frame.centerLat) / metersPerPixel(frame, size: size)
        return min(max(scale, 1.0), maxSharpness)
    }

    // 森林と水域で共通の境目を画像ごとに一度だけ求め、濃さが飽和する画素は除算を省く。
    private struct Contrast {
        let low: Int
        let high: Int

        init(_ gain: Int) {
            let half = 0.5 * Double(gainOne) / Double(gain)
            low = Int(Double(full) * (0.5 - half))
            high = Int(Double(full) * (0.5 + half))
        }

        func apply(_ value: Int) -> Int {
            if value <= low { return 0 }
            if value >= high { return 255 }
            let scaled = low == 0 ? value : (value - low) * full / (high - low)
            let unit = weightOne * weightOne
            return (scaled + unit / 2) / unit
        }
    }

    /// `frame` の画像を作るのに要る、ズーム `z` のタイル。
    public static func tiles(_ frame: SurfaceFrame, z: Int) -> [SurfaceTile] {
        // 画像の角は、中心から半径の √2 倍の距離にある。
        let box = BoundingBox.around(frame.centerLat, frame.centerLon, radiusKm: frame.radiusKm * 2.0.squareRoot())
        return SurfaceTiles.covering(box, z: z)
    }

    /// `frame` の画像を作る。左上から行ごとに並べた一辺 `size` の画像で、1 画素(0xAARRGGBB)は周りの 4 画素の濃さから求める。
    ///
    /// 色にする前の濃さを補間し、森林と水域は境目の濃さで切って輪郭を鋭くする。色を補間すると、元の画素より細かく作ったときに
    /// 輪郭がぼけるため。切る急さは拡大の倍率(`magnification`)で決め、拡大しないときは補間のままにする。
    /// 森林が無い場所(データの端)は地面を塗らず、色は混ぜずに透明度だけが変わる。拡大時の陰影は3×3 画素の勾配から方向を推定して補間する。
    ///
    /// - Parameter tile: `level` のタイルの濃さ。データの無いタイルは nil を返す。その場所は透明(0)になる。1 枚のタイルにつき 1 回だけ呼ぶ。
    /// - Parameter sharpen: false なら森林・水域・陰影に通常のバイリニア補間を使う。
    /// - Throws: タイルの画素数が `tilePixels` の 2 乗と合わないとき。
    public static func render(_ frame: SurfaceFrame, level: SurfaceLevel, palette: SurfacePalette, shade: SurfaceShade?,
                              size: Int = SurfaceRaster.size, sharpen: Bool = true, view: Viewport? = nil,
                              checkCancellation: () throws -> Void = {},
                              tile: (SurfaceTile) throws -> TileLayers?) throws -> [UInt32] {
        guard size > 0 else { throw SurfaceDataError("画像の一辺 \(size) が正の数ではありません") }
        let width = view?.width ?? size
        let height = view?.height ?? size
        var out = [UInt32](repeating: 0, count: width * height)
        let tileCount = SurfaceTiles.tileCount(level.z)
        let last = Int(tileCount) - 1
        let tilePixels = level.tilePixels
        let painter = SurfaceCompositor.Painter(palette: palette, shade: shade)
        // 水域・森林・陰影は画面上の拡大率で補間する。
        let gain: Int
        if !sharpen {
            gain = gainOne
        } else if let view {
            let scale = SurfaceTiles.metersPerPixel(level, lat: frame.centerLat) * view.pixelsPerKm / 1000
            gain = Int((min(max(scale, 1), maxSharpness) * Double(gainOne)).rounded())
        } else {
            gain = Int((magnification(frame, level: level, size: size) * Double(gainOne)).rounded())
        }
        let blend = min(1.0, Double(gain) / Double(gainOne) - 1.0)
        let contrast = Contrast(gain)
        let shadeBlend = shade == nil ? 0.0 : blend
        let unit = weightOne * weightOne

        let worldGrid = WorldGrid(frame, size: size, view: view)
        let nodes = worldGrid.nodes
        let us = worldGrid.us
        let vs = worldGrid.vs

        // タイルをまたいで、世界全体の画素の位置(列・行)から濃さを読む。データの無い場所は、すべて 0。
        // 水域の補正には隣のタイルの補正前の値が必要。欠損も含め、同じタイルは一度だけ復号する。
        var originals: [SurfaceTile: TileLayers?] = [:]
        func original(_ key: SurfaceTile) throws -> TileLayers? {
            if let known = originals[key] { return known }
            let data = try tile(key)
            originals[key] = .some(data)
            return data
        }
        var loaded: [Int: TileLayers?] = [:]
        var currentKey = -1
        var current: TileLayers?
        let worldPixels = (last + 1) * tilePixels
        // 格子内は 4 隅の加重平均。丸めと 3×3 補間の分を含めて外側に 2 画素足す。
        func bounds(_ values: [Double]) -> Range<Int> {
            let lo = Int(floor((values.min() ?? 0) * Double(worldPixels))) - 2
            let hi = Int(floor((values.max() ?? 0) * Double(worldPixels))) + 3
            return lo..<hi
        }
        let xs = bounds(us), ys = bounds(vs)
        func local(_ range: Range<Int>, _ index: Int) -> Range<Int> {
            let start = index * tilePixels
            return ((range.lowerBound - start)..<(range.upperBound - start)).clamped(to: 0..<tilePixels)
        }
        // 4 画素ぶんの、地面を塗る範囲・森林・陰影・水域の濃さ。
        var ground = [Int](repeating: 0, count: 4)
        var forest = [Int](repeating: 0, count: 4)
        var hillshade = [Int](repeating: 0, count: 4)
        var water = [Int](repeating: 0, count: 4)
        var left = 0
        var top = 0
        func store(_ k: Int, _ layers: TileLayers?, _ index: Int) {
            ground[k] = 0
            forest[k] = 0
            hillshade[k] = painter.neutral
            water[k] = 0
            guard let layers else { return }
            if let layer = layers.forest {
                ground[k] = 255
                forest[k] = Int(layer[index])
            }
            if let layer = layers.hillshade { hillshade[k] = Int(layer[index]) }
            if let layer = layers.water { water[k] = Int(layer[index]) }
        }
        func selectTile(_ gx: Int, _ gy: Int) throws {
            let tx = gx / tilePixels
            let ty = gy / tilePixels
            let key = ty * (last + 1) + tx
            if key != currentKey {
                currentKey = key
                left = tx * tilePixels
                top = ty * tilePixels
                if let known = loaded[key] {
                    current = known
                } else {
                    let keyTile = SurfaceTile(z: level.z, x: tx, y: ty)
                    var layers = try original(keyTile)
                    if let layers {
                        for (name, layer) in [("forest", layers.forest), ("hillshade", layers.hillshade), ("water", layers.water)] {
                            if let layer, layer.count != tilePixels * tilePixels {
                                throw SurfaceDataError("タイルの \(name) の画素数 \(layer.count) が \(tilePixels * tilePixels) ではありません")
                            }
                        }
                    }
                    if let source = layers, let raw = source.water, gain > gainOne {
                        let mask = try waterMask(keyTile, side: tilePixels, raw: raw, gain: gain,
                                                 columns: local(xs, tx), rows: local(ys, ty), load: original)
                        layers = TileLayers(forest: source.forest, hillshade: source.hillshade, water: mask)
                    }
                    loaded[key] = .some(layers)
                    current = layers
                }
            }
        }
        func read(_ k: Int, _ gx: Int, _ gy: Int) throws {
            if gx < 0 || gy < 0 || gx >= worldPixels || gy >= worldPixels { store(k, nil, 0); return }
            try selectTile(gx, gy)
            let index = (gy - top) * tilePixels + (gx - left)
            store(k, current, index)
        }

        // 拡大時は同じ 9 画素を何度も使うので、中心が変わったときだけ読み直す。
        var forestSamples = [Int](repeating: 0, count: 9)
        var samples = [Int](repeating: 0, count: 9)
        var sampleX = -2
        var sampleY = -2
        func neighborhood(_ cx: Int, _ cy: Int) throws -> Bool {
            if cx == sampleX && cy == sampleY { return true }
            sampleX = -2
            guard cx >= 1, cy >= 1, cx + 1 < worldPixels, cy + 1 < worldPixels else { return false }
            // 9 画素が同じタイルなら行ごとに続けて読み、タイル境界の判定を一度で済ませる。
            let x = cx - left, y = cy - top
            if let mask = current?.forest, x >= 1, y >= 1, x < tilePixels - 1, y < tilePixels - 1 {
                let relief = current?.hillshade
                var index = (y - 1) * tilePixels + x - 1
                for row in 0..<3 {
                    let k = row * 3
                    forestSamples[k] = Int(mask[index])
                    forestSamples[k + 1] = Int(mask[index + 1])
                    forestSamples[k + 2] = Int(mask[index + 2])
                    if let relief {
                        samples[k] = Int(relief[index])
                        samples[k + 1] = Int(relief[index + 1])
                        samples[k + 2] = Int(relief[index + 2])
                    }
                    index += tilePixels
                }
                sampleX = cx
                sampleY = cy
                return true
            }
            for k in 0..<9 {
                let sx = cx + k % 3 - 1
                let sy = cy + k / 3 - 1
                if sx < left || sx >= left + tilePixels || sy < top || sy >= top + tilePixels { try selectTile(sx, sy) }
                guard let layers = current, let mask = layers.forest else { return false }
                let index = (sy - top) * tilePixels + sx - left
                forestSamples[k] = Int(mask[index])
                samples[k] = layers.hillshade.map { Int($0[index]) } ?? painter.neutral
            }
            sampleX = cx
            sampleY = cy
            return true
        }

        var previousX = Int.min, previousY = Int.min
        for j in 0..<height {
            try checkCancellation()
            let b = j / grid
            let fy = (Double(j) + 0.5 - Double(b * grid)) / Double(grid)
            for i in 0..<width {
                let a = i / grid
                let fx = (Double(i) + 0.5 - Double(a * grid)) / Double(grid)
                let n = b * nodes + a
                let u = (us[n] * (1 - fx) + us[n + 1] * fx) * (1 - fy) + (us[n + nodes] * (1 - fx) + us[n + nodes + 1] * fx) * fy
                let v = (vs[n] * (1 - fx) + vs[n + 1] * fx) * (1 - fy) + (vs[n + nodes] * (1 - fx) + vs[n + nodes + 1] * fx) * fy
                // 画素の中心を基準に、周りの 4 画素から求める。
                let gx = u * Double(worldPixels) - 0.5
                let gy = v * Double(worldPixels) - 0.5
                let x0 = Int(floor(gx))
                let y0 = Int(floor(gy))
                let wx = Int((gx - Double(x0)) * Double(weightOne))
                let wy = Int((gy - Double(y0)) * Double(weightOne))
                // 拡大時に同じ 4 画素を使う間は、重みだけを更新する。
                if x0 != previousX || y0 != previousY {
                    previousX = x0
                    previousY = y0
                    // 4 画素が先ほどのタイルに収まれば、タイルの位置を求め直さずに読む。
                    let dx = x0 - left
                    let dy = y0 - top
                    if let layers = current, dx >= 0, dy >= 0, dx < tilePixels - 1, dy < tilePixels - 1 {
                        let index = dy * tilePixels + dx
                        store(0, layers, index)
                        store(1, layers, index + 1)
                        store(2, layers, index + tilePixels)
                        store(3, layers, index + tilePixels + 1)
                    } else {
                        try read(0, x0, y0)
                        try read(1, x0 + 1, y0)
                        try read(2, x0, y0 + 1)
                        try read(3, x0 + 1, y0 + 1)
                    }
                }
                let w00 = (weightOne - wx) * (weightOne - wy)
                let w10 = wx * (weightOne - wy)
                let w01 = (weightOne - wx) * wy
                let w11 = wx * wy
                let groundValue = ground[0] * w00 + ground[1] * w10 + ground[2] * w01 + ground[3] * w11
                var forestValue = forest[0] * w00 + forest[1] * w10 + forest[2] * w01 + forest[3] * w11
                let waterValue = water[0] * w00 + water[1] * w10 + water[2] * w01 + water[3] * w11
                if groundValue == 0 && waterValue == 0 {
                    out[j * width + i] = 0
                    continue
                }
                var shadeValue = painter.neutral
                if groundValue > 0 {
                    // 地面を塗らない場所(データの端)の分は、色に混ぜない。
                    let h = hillshade[0] * w00 + hillshade[1] * w10 + hillshade[2] * w01 + hillshade[3] * w11
                    if groundValue < full {
                        forestValue = forestValue * full / groundValue
                        shadeValue = min(max((h - painter.neutral * (full - groundValue) / 255) * 255 / groundValue, 0), 255)
                    } else {
                        var correction = 0
                        let cross = hillshade[0] + hillshade[3] - hillshade[1] - hillshade[2]
                        if blend > 0 {
                            let ox = wx >= weightOne / 2 ? 1 : 0
                            let oy = wy >= weightOne / 2 ? 1 : 0
                            if try neighborhood(x0 + ox, y0 + oy) {
                                let x = gx - Double(x0 + ox) + 0.5, y = gy - Double(y0 + oy) + 0.5
                                let smooth = forestSpline(forestSamples, x, y) * Double(unit)
                                forestValue += Int(((smooth - Double(forestValue)) * blend).rounded())
                                let dir = shadeBlend > 0 && cross != 0 ? shadeDirection(samples, x, y) : 0
                                let weight = dir > 0 ? min(w10, w01) : min(w00, w11)
                                correction = Int((Double(cross * weight) * dir * shadeBlend).rounded())
                            }
                        }
                        shadeValue = (h + correction + unit / 2) / unit
                    }
                }
                out[j * width + i] = painter.paint(
                    ground: (groundValue + unit / 2) / unit,
                    forest: contrast.apply(forestValue),
                    hillshade: shadeValue,
                    water: contrast.apply(waterValue)
                )
            }
        }
        return out
    }

    /// 画像の格子の点ごとの、世界全体を 0〜1 とした位置。格子の間隔は `grid` 画素で、間の画素は格子の値から直線で求める。
    /// 画面の実画素で指定する描画範囲。原点は方位盤の中心で、上方向が heading 度。
    public struct Viewport: Hashable, Sendable {
        public let width: Int
        public let height: Int
        public let originX: Double
        public let originY: Double
        public let pixelsPerKm: Double
        public let heading: Double

        public let margin: Int

        // 余白を取り除いても縮尺と格子の基準は変えない。
        public var visible: Viewport {
            guard margin > 0 else { return self }
            return Viewport(width: width - 2 * margin, height: height - 2 * margin,
                            originX: originX - Double(margin), originY: originY - Double(margin),
                            pixelsPerKm: pixelsPerKm, heading: heading)
        }

        // 向きの変化で四隅が動く距離も見込み、余白が短辺の 1/8 を切る前に再確認する。
        public func coversOnline(_ view: Viewport) -> Bool {
            guard pixelsPerKm == view.pixelsPerKm else { return false }
            let radius = hypot(max(view.originX, Double(view.width) - view.originX),
                               max(view.originY, Double(view.height) - view.originY))
            let pad = Double(min(view.width, view.height)) / 8 + radius * abs(heading - view.heading) * .pi / 180
            return originX - view.originX >= pad && Double(width - view.width) - originX + view.originX >= pad &&
                originY - view.originY >= pad && Double(height - view.height) - originY + view.originY >= pad
        }

        // 移動方向にだけ先読みを延ばす。画面内の取得範囲や地図のズームは変えない。
        public func onlineAhead(_ previous: Viewport?) -> Viewport {
            let area = onlineMargin
            guard let previous, previous.pixelsPerKm == pixelsPerKm,
                  previous.width == width, previous.height == height,
                  abs(previous.heading - heading) <= 1 else { return area }
            let limit = Double(min(width, height) / 2)
            let dx = Int(max(-limit, min(limit, (originX - previous.originX) * 16)))
            let dy = Int(max(-limit, min(limit, (originY - previous.originY) * 16)))
            return Viewport(width: area.width + abs(dx), height: area.height + abs(dy),
                            originX: area.originX + Double(max(dx, 0)), originY: area.originY + Double(max(dy, 0)),
                            pixelsPerKm: pixelsPerKm, heading: heading)
        }

        // オンライン地図は画面内を表示した後だけ、同じズームのまま短辺の 1/4 まで備える。
        public var onlineMargin: Viewport {
            let extra = (min(width, height) - 2 * margin) / 4 - margin
            guard extra > 0 else { return self }
            return Viewport(width: width + 2 * extra, height: height + 2 * extra,
                            originX: originX + Double(extra), originY: originY + Double(extra),
                            pixelsPerKm: pixelsPerKm, heading: heading, margin: margin + extra)
        }

        public init(width: Int, height: Int, originX: Double, originY: Double, pixelsPerKm: Double, heading: Double,
                    margin: Int = 0) {
            self.margin = margin
            precondition(width > 0 && height > 0 && width <= Int.max / height)
            precondition(pixelsPerKm.isFinite && pixelsPerKm > 0 && heading.isFinite)
            precondition(originX.isFinite && originY.isFinite)
            self.width = width
            self.height = height
            self.originX = originX
            self.originY = originY
            self.pixelsPerKm = pixelsPerKm
            self.heading = heading
        }
    }

    // 北を上にした広域画像を、画面用画像と同じ座標変換で背面に貼る。
    public static func backdropViewport(_ frame: SurfaceFrame, size: Int) -> Viewport {
        Viewport(width: size, height: size, originX: Double(size) / 2, originY: Double(size) / 2,
                 pixelsPerKm: Double(size) / (2 * frame.radiusKm), heading: 0)
    }

    // 画面に合わせて取得した下地は、位置や向きが変わったら画面端のタイルを確認する。
    public static func coversViewport(_ frame: SurfaceFrame, view: Viewport) -> Bool {
        if let original = frame.onlineView { return original == view }
        let x = max(view.originX, Double(view.width) - view.originX)
        let y = max(view.originY, Double(view.height) - view.originY)
        return hypot(x, y) <= frame.radiusKm * view.pixelsPerKm
    }

    /// 描画に使った原点と向きを残し、下地が切り替わっても同じ場所に貼る。
    public struct ScreenImage<T> {
        public let frame: SurfaceFrame
        public let view: Viewport
        public let image: T
        public let origin: MapCenter
        private let middle: MapCenter

        public init(frame: SurfaceFrame, view: Viewport, image: T) {
            self.frame = frame
            self.view = view
            self.image = image
            origin = MapCenter(frame.centerLat, frame.centerLon)
            let x = Double(view.width) / 2 - view.originX
            let y = view.originY - Double(view.height) / 2
            let point = GeoMath.destination(frame.centerLat, frame.centerLon,
                distanceKm: hypot(x, y) / view.pixelsPerKm, bearingDeg: view.heading + atan2(x, y) * 180 / .pi)
            middle = MapCenter(point.lat, point.lon)
        }

        // 拡大で下地が切り替わっても、直前の画面用画像の方が細かいうちは残す。
        public func canDrawOver(_ detail: SurfaceFrame) -> Bool {
            frame.radiusKm == detail.radiusKm ||
                (frame.radiusKm > detail.radiusKm && 1000 / view.pixelsPerKm <= SurfaceRaster.metersPerPixel(detail))
        }

        // 現在の表示原点が、保存した画像の左上から何画素目にあるか。
        public func pixelAt(_ center: MapCenter) -> PlanOffset {
            let offset = PanGeometry.observerOffset(origin, viewport: center, heading: view.heading)
            return PlanOffset(x: view.originX - offset.x * view.pixelsPerKm, y: view.originY + offset.y * view.pixelsPerKm)
        }

        // 少しずつ動くたびに同じ地域で枠を埋めない。約 400 万画素の画像を最大 3 枚に抑える。
        // 小刻みに動いても、移動前の端を覆う画像を 1 枚残す。同じ位置の余白付き画像は入れ替える。
        public func addingTo(_ previous: [Self]) -> [Self] {
            let near = Double(min(view.width, view.height)) * 0.25
            var kept = [Self]()
            var anchor: Self?
            for old in previous {
                let shift = GeoMath.distanceKm(middle.latitude, middle.longitude,
                    old.middle.latitude, old.middle.longitude) * view.pixelsPerKm
                if frame.radiusKm != old.frame.radiusKm || shift >= near {
                    kept.append(old)
                } else if shift >= 0.5 || view.heading != old.view.heading || view.pixelsPerKm != old.view.pixelsPerKm {
                    anchor = old
                }
            }
            if let anchor { kept.insert(anchor, at: 0) }
            // 拡大してから縮小したときのために、最大の表示範囲を 1 枚残す。
            if kept.count > 2, let widest = kept.max(by: { $0.frame.radiusKm < $1.frame.radiusKm }),
               widest.frame.radiusKm > frame.radiusKm,
               kept.prefix(2).allSatisfy({ $0.frame.radiusKm < widest.frame.radiusKm }) {
                return [self, kept[0], widest]
            }
            return [self] + kept.prefix(2)
        }
    }

    /// 広域画像と同じ投影で、画面と短辺の 8% の余白だけを描く。大画面では約 400 万画素に抑える。
    public static func screenViewport(_ frame: SurfaceFrame, observer: MapCenter, center: MapCenter, heading: Double,
                                      width: Double, height: Double, originY: Double, pixelsPerKm: Double) -> Viewport? {
        guard width > 0, height > 0, pixelsPerKm > 0 else { return nil }
        let margin = ceil(min(width, height) * 0.08)
        let w = width + 2 * margin
        let h = height + 2 * margin
        let scale = min(1.0, sqrt(4_000_000.0 / (w * h)), 4096.0 / max(w, h))
        let origin = frame.projectionCenter
        let angle = PanGeometry.imageHeading(observer, viewport: center,
            imageCenter: origin, heading: heading)
        let offset = DialGeometry.project(
            distanceKm: GeoMath.distanceKm(origin.latitude, origin.longitude, center.latitude, center.longitude),
            bearingDeg: GeoMath.bearingDeg(origin.latitude, origin.longitude, center.latitude, center.longitude),
            headingDeg: angle)
        return Viewport(width: Int(ceil(w * scale)), height: Int(ceil(h * scale)),
            originX: (w / 2 - offset.x * pixelsPerKm) * scale, originY: (originY + margin + offset.y * pixelsPerKm) * scale,
            pixelsPerKm: pixelsPerKm * scale, heading: angle, margin: Int(margin * scale))
    }

    private struct WorldGrid {
        let nodes: Int
        var us: [Double]
        var vs: [Double]

        init(_ frame: SurfaceFrame, size: Int, view: Viewport? = nil) {
            nodes = ((view?.width ?? size) + grid - 1) / grid + 1
            let rows = ((view?.height ?? size) + grid - 1) / grid + 1
            us = [Double](repeating: 0, count: nodes * rows)
            vs = [Double](repeating: 0, count: nodes * rows)
            let origin = frame.projectionCenter
            let kmPerPixel = view.map { 1.0 / $0.pixelsPerKm } ?? (frame.radiusKm * 2 / Double(size))
            let angle = (view?.heading ?? 0) * Double.pi / 180
            let c = cos(angle), s = sin(angle)
            let x0 = view.map { $0.originX * kmPerPixel } ?? frame.radiusKm
            let y0 = view.map { $0.originY * kmPerPixel } ?? frame.radiusKm
            for b in 0..<rows {
                for a in 0..<nodes {
                    let right = Double(a * grid) * kmPerPixel - x0
                    let up = y0 - Double(b * grid) * kmPerPixel
                    let east = right * c + up * s
                    let north = up * c - right * s
                    let point = GeoMath.destination(
                        origin.latitude, origin.longitude, distanceKm: hypot(east, north), bearingDeg: degrees(atan2(east, north))
                    )
                    us[b * nodes + a] = SurfaceTiles.worldU(point.lon)
                    vs[b * nodes + a] = SurfaceTiles.worldV(point.lat)
                }
            }
        }
    }

    /// `frame` の画像を地図の画像のタイル(`OnlineSurface`)から作るのに読む、`level` のタイル。画像の範囲にかかるものだけ
    /// (補間で読む隣の画素の分を含む)を、北西から行ごとに並べる。
    public static func imageTiles(_ frame: SurfaceFrame, level: SurfaceLevel, size: Int = SurfaceRaster.size,
                                  view: Viewport? = nil) -> [SurfaceTile] {
        let (xs, ys) = tileBounds(WorldGrid(frame, size: size, view: view), level: level)
        return ys.flatMap { y in xs.map { x in SurfaceTile(z: level.z, x: x, y: y) } }
    }

    /// 2D 地図は、中央に近いタイルから取る。
    public static func detailTiles(_ frame: SurfaceFrame, level: SurfaceLevel) -> [SurfaceTile] {
        if let view = frame.onlineView { return screenTiles(frame, view: view.visible) }
        let center = SurfaceTiles.tileAt(frame.centerLat, frame.centerLon, z: level.z)
        func distance(_ tile: SurfaceTile) -> Int { abs(tile.x - center.x) + abs(tile.y - center.y) }
        return imageTiles(frame, level: level).sorted { distance($0) < distance($1) }
    }

    // 画面から出た順に新しいものを残す。読み込みや完成判定の対象には加えない。
    public static func offscreenTiles(_ previous: [SurfaceTile], requested: [SurfaceTile]) -> [SurfaceTile] {
        guard let zoom = requested.first?.z else { return [] }
        let current = Set(requested)
        return Array(previous.lazy.filter { $0.z == zoom && !current.contains($0) }.prefix(24))
    }

    // 画面と余白を覆う区画だけを中央から取る。回転した画面を囲む長方形の四隅は含めない。
    public static func screenTiles(_ frame: SurfaceFrame, view: Viewport) -> [SurfaceTile] {
        guard let z = frame.onlineLevel?.z else { return [] }
        let grid = WorldGrid(frame, size: size, view: view)
        let columns = grid.nodes
        let center = (grid.us.count / columns / 2) * columns + columns / 2
        let n = Int(SurfaceTiles.tileCount(z))
        func index(_ v: Double) -> Int { min(max(Int(v * Double(n)), 0), n - 1) }
        let xs = grid.us.map(index), ys = grid.vs.map(index)
        var tiles = Set<SurfaceTile>()
        for i in (columns + 1)..<xs.count where i % columns != 0 {
            let j = i - columns
            let left = min(xs[i], xs[i - 1], xs[j], xs[j - 1])
            let right = max(xs[i], xs[i - 1], xs[j], xs[j - 1])
            let top = min(ys[i], ys[i - 1], ys[j], ys[j - 1])
            let bottom = max(ys[i], ys[i - 1], ys[j], ys[j - 1])
            for y in top...bottom {
                for x in left...right {
                    tiles.insert(SurfaceTile(z: z, x: x, y: y))
                    if tiles.count > 256 { return [] }
                }
            }
        }
        func distance(_ tile: SurfaceTile) -> Int { abs(tile.x - xs[center]) + abs(tile.y - ys[center]) }
        return tiles.sorted { (distance($0), $0.y, $0.x) < (distance($1), $1.y, $1.x) }
    }

    private static func tileBounds(_ worldGrid: WorldGrid, level: SurfaceLevel) -> (ClosedRange<Int>, ClosedRange<Int>) {
        let tilesPerSide = Int(SurfaceTiles.tileCount(level.z))
        let worldPixels = Double(tilesPerSide * level.tilePixels)
        // 画像の縁は格子の点の外周にある。格子の点のあいだは直線で求めるので、外周の点の最小と最大で足りる。
        let minU = worldGrid.us.min() ?? 0
        let maxU = worldGrid.us.max() ?? 0
        let minV = worldGrid.vs.min() ?? 0
        let maxV = worldGrid.vs.max() ?? 0
        func tileIndex(_ world: Double, _ offset: Double) -> Int {
            min(max(Int(floor((world * worldPixels + offset) / Double(level.tilePixels))), 0), tilesPerSide - 1)
        }
        let x0 = tileIndex(minU, -1), x1 = tileIndex(maxU, 1)
        let y0 = tileIndex(minV, -1), y1 = tileIndex(maxV, 1)
        return (x0...x1, y0...y1)
    }

    /// `frame` の画像を、地図の画像のタイル(`OnlineSurface`)から作る。左上から行ごとに並べた一辺 `size` の画像で、
    /// 1 画素(0xAARRGGBB、透明度を掛けていない色)は周りの 4 画素から求める。透明な画素の色が混ざって縁が暗くならないよう、
    /// 透明度を掛けた色で補間する。
    ///
    /// - Parameter tile: `level` のタイルの画素(0xAARRGGBB、透明度を掛けていない色、一辺は tilePixels)。無いタイルは nil を返し、
    ///   その場所は透明(0)になる。1 枚のタイルにつき 1 回だけ呼ぶ。
    /// - Throws: タイルの画素数が `tilePixels` の 2 乗と合わないとき。
    public static func renderImage(_ frame: SurfaceFrame, level: SurfaceLevel, size: Int = SurfaceRaster.size,
                                   checkCancellation: () throws -> Void = {},
                                   tile: (SurfaceTile) throws -> [UInt32]?) throws -> [UInt32] {
        guard size > 0 else { throw SurfaceDataError("画像の一辺 \(size) が正の数ではありません") }
        return try drawImageRows(WorldGrid(frame, size: size), level: level, size: size, rows: 0..<size,
                                 checkCancellation: checkCancellation, tile: tile)
    }

    // 辞書のロックは復号前に放し、同じタイルを使う帯だけが復号を待つ。
    private final class ImageTiles: @unchecked Sendable {
        private final class Entry {
            let lock = NSLock()
            var decoded = false
            var pixels: [UInt32]?
        }

        private let lock = NSLock()
        private var entries: [SurfaceTile: Entry] = [:]

        func pixels(_ key: SurfaceTile, decode: (SurfaceTile) -> [UInt32]?) -> [UInt32]? {
            lock.lock()
            let entry = entries[key] ?? Entry()
            entries[key] = entry
            lock.unlock()
            entry.lock.lock()
            defer { entry.lock.unlock() }
            if !entry.decoded {
                entry.pixels = decode(key)
                entry.decoded = true
            }
            return entry.pixels
        }
    }

    /// 方位盤の地図を横長の帯に分けて描く。異なるタイルは同時に復号できる。
    public static func renderImageDetail(_ frame: SurfaceFrame, level: SurfaceLevel, size: Int = SurfaceRaster.size,
                                         view: Viewport? = nil,
                                         tile: @escaping @Sendable (SurfaceTile) -> [UInt32]?) async throws -> [UInt32] {
        guard size > 0 else { throw SurfaceDataError("画像の一辺 \(size) が正の数ではありません") }
        let width = view?.width ?? size
        let height = view?.height ?? size
        let workers = min(height, 4, max(1, ProcessInfo.processInfo.activeProcessorCount - 1))
        let world = WorldGrid(frame, size: size, view: view)
        let shared = ImageTiles()
        return try await withThrowingTaskGroup(of: (Int, [UInt32]).self) { group in
            for i in 0..<workers {
                let rows = (height * i / workers)..<(height * (i + 1) / workers)
                group.addTask {
                    let pixels = try drawImageRows(world, level: level, size: width, rows: rows,
                                                   checkCancellation: { try Task.checkCancellation() }) {
                        shared.pixels($0, decode: tile)
                    }
                    return (rows.lowerBound * width, pixels)
                }
            }
            var out = [UInt32](repeating: 0, count: width * height)
            for try await (start, pixels) in group {
                out.replaceSubrange(start..<(start + pixels.count), with: pixels)
            }
            return out
        }
    }

    private static func drawImageRows(_ worldGrid: WorldGrid, level: SurfaceLevel, size: Int, rows: Range<Int>,
                                      checkCancellation: () throws -> Void,
                                      tile: (SurfaceTile) throws -> [UInt32]?) throws -> [UInt32] {
        var out = [UInt32](repeating: 0, count: size * rows.count)
        let tilePixels = level.tilePixels
        let tilesPerSide = Int(SurfaceTiles.tileCount(level.z))
        let worldPixels = tilesPerSide * tilePixels
        let nodes = worldGrid.nodes
        let us = worldGrid.us
        let vs = worldGrid.vs
        let unit = weightOne * weightOne

        var loaded: [Int: [UInt32]?] = [:]
        var currentKey = -1
        var current: [UInt32]?
        // 4 画素ぶんの、透明度と、透明度を掛けた赤・緑・青。
        var alpha = [Int](repeating: 0, count: 4)
        var red = [Int](repeating: 0, count: 4)
        var green = [Int](repeating: 0, count: 4)
        var blue = [Int](repeating: 0, count: 4)
        var left = 0
        var top = 0
        func store(_ k: Int, _ p: UInt32) {
            let a = Int(p >> 24)
            alpha[k] = a
            red[k] = Int(p >> 16 & 0xFF) * a
            green[k] = Int(p >> 8 & 0xFF) * a
            blue[k] = Int(p & 0xFF) * a
        }
        func read(_ k: Int, _ gx: Int, _ gy: Int) throws {
            if gx < 0 || gy < 0 || gx >= worldPixels || gy >= worldPixels { store(k, 0); return }
            let tx = gx / tilePixels
            let ty = gy / tilePixels
            let key = ty * tilesPerSide + tx
            if key != currentKey {
                currentKey = key
                left = tx * tilePixels
                top = ty * tilePixels
                if let known = loaded[key] {
                    current = known
                } else {
                    let pixels = try tile(SurfaceTile(z: level.z, x: tx, y: ty))
                    if let pixels, pixels.count != tilePixels * tilePixels {
                        throw SurfaceDataError("タイルの画素数 \(pixels.count) が \(tilePixels * tilePixels) ではありません")
                    }
                    loaded[key] = .some(pixels)
                    current = pixels
                }
            }
            guard let pixels = current else { return store(k, 0) }
            let index = (gy - top) * tilePixels + (gx - left)
            store(k, pixels[index])
        }

        for j in rows {
            try checkCancellation()
            let b = j / grid
            let fy = (Double(j) + 0.5 - Double(b * grid)) / Double(grid)
            for i in 0..<size {
                let a = i / grid
                let fx = (Double(i) + 0.5 - Double(a * grid)) / Double(grid)
                let n = b * nodes + a
                let u = (us[n] * (1 - fx) + us[n + 1] * fx) * (1 - fy) + (us[n + nodes] * (1 - fx) + us[n + nodes + 1] * fx) * fy
                let v = (vs[n] * (1 - fx) + vs[n + 1] * fx) * (1 - fy) + (vs[n + nodes] * (1 - fx) + vs[n + nodes + 1] * fx) * fy
                let gx = u * Double(worldPixels) - 0.5
                let gy = v * Double(worldPixels) - 0.5
                let x0 = Int(floor(gx))
                let y0 = Int(floor(gy))
                let wx = Int((gx - Double(x0)) * Double(weightOne))
                let wy = Int((gy - Double(y0)) * Double(weightOne))
                // 4 画素が先ほどのタイルに収まれば、タイルの位置を求め直さずに読む。
                let dx = x0 - left
                let dy = y0 - top
                if let pixels = current, dx >= 0, dy >= 0, dx < tilePixels - 1, dy < tilePixels - 1 {
                    let index = dy * tilePixels + dx
                    store(0, pixels[index])
                    store(1, pixels[index + 1])
                    store(2, pixels[index + tilePixels])
                    store(3, pixels[index + tilePixels + 1])
                } else {
                    try read(0, x0, y0)
                    try read(1, x0 + 1, y0)
                    try read(2, x0, y0 + 1)
                    try read(3, x0 + 1, y0 + 1)
                }
                let w00 = (weightOne - wx) * (weightOne - wy)
                let w10 = wx * (weightOne - wy)
                let w01 = (weightOne - wx) * wy
                let w11 = wx * wy
                // 透明度は 0〜255 に重み(合計 weightOne の 2 乗)を掛けた値、色はさらに透明度を掛けた値。
                let alphaSum = alpha[0] * w00 + alpha[1] * w10 + alpha[2] * w01 + alpha[3] * w11
                if alphaSum == 0 {
                    out[(j - rows.lowerBound) * size + i] = 0
                    continue
                }
                func unpremultiply(_ c: [Int]) -> UInt32 {
                    let sum = c[0] * w00 + c[1] * w10 + c[2] * w01 + c[3] * w11
                    return UInt32(min(max((sum + alphaSum / 2) / alphaSum, 0), 255))
                }
                let outAlpha = UInt32((alphaSum + unit / 2) / unit)
                out[(j - rows.lowerBound) * size + i] = outAlpha << 24 | unpremultiply(red) << 16 | unpremultiply(green) << 8 | unpremultiply(blue)
            }
        }
        return out
    }
}
