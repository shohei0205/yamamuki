// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 広域表示で半透明の山が重ならないようにする。画面上の位置はポイントで渡す。
/// 先に置いた山の位置を区画ごとに覚え、境界をまたいでも同じ間隔を保つ。
public final class PeakIconSpacing {
    private let width: Double
    private let height: Double
    private let scale: Double
    private let dx: Double
    private let dy: Double
    // 底辺の中点が画面外でも一部が見えるアイコンのために、左右と下に余白を取る。
    private static let padding = 32.0
    private let columns: Int
    private var points: [PlanOffset?]

    /// 山名のないアイコンだけを数える。縮小中に一斉に消えないよう、上限を区間ごとに少しずつ下げる。
    public static func iconLimit(_ rangeKm: Double) -> Int {
        if rangeKm <= 40 { return .max }
        if rangeKm <= 80 { return Int((150 + (80 - rangeKm) * 150 / 40).rounded()) }
        if rangeKm <= 160 { return Int((80 + (160 - rangeKm) * 70 / 80).rounded()) }
        return Int((40 + max(0, 320 - rangeKm) * 40 / 160).rounded())
    }

    public convenience init?(rangeKm: Double, width: Double, height: Double) {
        guard rangeKm > 40 else { return nil }
        self.init(width: width, height: height, scale: min(rangeKm / 80, 1))
    }

    private init(width: Double, height: Double, scale: Double) {
        self.width = width
        self.height = height
        self.scale = scale
        dx = 22 * scale
        dy = 16 * scale
        columns = Int((width + 2 * Self.padding) / dx) + 3
        points = Array(repeating: nil, count: columns * (Int((height + Self.padding) / dy) + 3))
    }

    /// 画面内の山を優先順に渡す。同じ区画には最大 1 山しか入らない。
    @discardableResult
    public func place(x: Double, y: Double) -> Bool {
        let index = (Int(y / dy) + 1) * columns + Int((x + Self.padding) / dx) + 1
        for row in -1...1 {
            for col in -1...1 {
                guard let p = points[index + row * columns + col] else { continue }
                if abs(p.x - x) < dx && abs(p.y - y) < dy { return false }
            }
        }
        points[index] = PlanOffset(x: x, y: y)
        return true
    }

    private var center: PlanOffset?
    private var forward = PlanOffset(x: 0, y: 1)

    public convenience init?(rangeKm: Double, width: Double, height: Double, forward: PlanOffset) {
        // どの角度でも画面端のアイコンまで収まる正方形。
        let side = hypot(width + 64, height + 64)
        self.init(rangeKm: rangeKm, width: side, height: side)
        self.center = PlanOffset(x: width / 2, y: height / 2)
        self.forward = forward
    }

    // 画面の中央を基準に北が上の座標へ戻し、間引きの縦横の間隔が地図と一緒に回るようにする。
    private func point(_ x: Double, _ y: Double) -> PlanOffset {
        guard let center else { return PlanOffset(x: x, y: y) }
        let p = PlanOffset(x: x - center.x, y: y - center.y).rotatedTo(forward)
        return PlanOffset(x: p.x + width / 2, y: p.y + height / 2)
    }

    private var labels: [PlanOffset] = []
    private var candidates: [(id: String, point: PlanOffset)] = []

    public func reserve(x: Double, y: Double) {
        let p = point(x, y)
        labels.append(p)
        place(x: p.x, y: p.y)
    }

    public func offer(id: String, x: Double, y: Double) {
        let p = point(x, y)
        if place(x: p.x, y: p.y) { candidates.append((id, p)) }
    }

    /// 山名から離れた場所を先に埋め、空きがあれば山の多い場所にも追加する。
    public func select(limit: Int, previous: Set<String>) -> Set<String> {
        if candidates.count <= limit { return Set(candidates.map { $0.id }) }
        var chosen = Set<String>()
        var positions: [PlanOffset] = []
        for factor in [6.0, 3.0, 1.5, 1.0] {
            let grid = PeakIconSpacing(width: width, height: height, scale: scale * factor)
            for p in labels { grid.place(x: p.x, y: p.y) }
            for p in positions { grid.place(x: p.x, y: p.y) }
            // 同じ間隔で置けるなら、スクロール前から見えている山を残す。
            for keep in [true, false] {
                for (id, p) in candidates {
                    if previous.contains(id) != keep || chosen.contains(id) { continue }
                    if grid.place(x: p.x, y: p.y) {
                        chosen.insert(id)
                        positions.append(p)
                    }
                    if chosen.count >= limit { return chosen }
                }
            }
        }
        return chosen
    }
}

/// 広域の平行移動中は、最後に山名を配置した地点から短い距離だけ同じ配置を使う。
public final class PeakPan {
    private var anchor = PlanOffset(x: 0, y: 0)
    private var last = PlanOffset(x: 0, y: 0)
    private var until = 0.0
    public private(set) var moving = false

    public init() {}

    private var anchorHeading = 0.0
    private var lastHeading = 0.0
    private var sine = 0.0
    private var cosine = 1.0

    // 札は水平のまま、山頂だけを前回の観測点の周りで回してから平行移動する。
    public func displacement(_ shift: PlanOffset, x: Double, y: Double) -> PlanOffset {
        if sine == 0 && cosine == 1 { return shift }
        let rx = x - anchor.x
        let ry = y - anchor.y
        return PlanOffset(x: shift.x + (cosine - 1) * rx + sine * ry,
                          y: shift.y + (cosine - 1) * ry - sine * rx)
    }

    public func shift(_ point: PlanOffset, time: Double, limit: Double, canReuse: Bool,
                      heading: Double = 0, view: ScreenBox? = nil) -> PlanOffset? {
        if point != last || heading != lastHeading { until = time + 0.08 }
        last = point
        lastHeading = heading
        let dx = point.x - anchor.x
        let dy = point.y - anchor.y
        let angle = (heading - anchorHeading) * .pi / 180
        sine = sin(angle)
        cosine = cos(angle)
        // 今の表示範囲の四隅を元の向きに戻し、画面外に用意した余白に収まるか確かめる。
        func inside(_ x: Double, _ y: Double) -> Bool {
            let rx = x - point.x
            let ry = y - point.y
            return abs((cosine - 1) * rx - sine * ry - dx) <= limit &&
                abs((cosine - 1) * ry + sine * rx - dy) <= limit
        }
        let same = point == anchor && heading == anchorHeading
        moving = canReuse && !same && time < until
        if angle == 0 {
            moving = moving && dx * dx + dy * dy <= limit * limit
        } else if let view {
            moving = moving && inside(view.left, view.top) && inside(view.right, view.top) &&
                inside(view.left, view.bottom) && inside(view.right, view.bottom)
        } else {
            moving = false
        }
        if moving || (canReuse && same) { return PlanOffset(x: dx, y: dy) }
        anchor = point
        anchorHeading = heading
        return nil
    }
}

extension NearbyMountain {
    /// 表示の優先度のスコア。現在地から山を見上げる角度(仰角、°)。
    /// 近くの低い山も、遠くの高い山も、見かけの高さで比べる。地平線の下に沈む遠くの山は低くなる。
    /// 標高が分からない山は、いちばん後ろに回す。
    /// [observerAltitudeM] は現在地の標高(海抜)。分からなければ 0m とみなす。
    public func displayScore(observerAltitudeM: Double?) -> Double {
        guard let ele = mountain.elevationM else { return -.infinity }
        return GeoMath.elevationAngleDeg(observerAltitudeM: observerAltitudeM ?? 0, targetElevationM: ele, distanceKm: distanceKm)
    }
}

extension Mountain {
    /// 山の持つタグ(「日本百名山」などの分類ラベル)の数。同じタグの重なりは 1 つと数える。
    /// 方位盤では、タグの多い山ほど山名を出しやすくする([PeakLayout.tagBonusDeg])。タグの無い山データでは、どの山も 0。
    public var tagCount: Int { tags.isEmpty ? 0 : Set(tags.filter { !$0.isEmpty }).count }
}

/// 画面に描く山 1 件([peak])と、その山に重なるので山名を省き、アイコンだけを描く山([members]、優先順)。
public struct PeakGroup<T> {
    public let peak: T
    public let members: [T]

    public init(peak: T, members: [T]) {
        self.peak = peak
        self.members = members
    }
}

/// 「周辺の山」はタップした一覧をそのまま開く。山データや現在地が変わったときだけ距離などを更新する。
public struct PeakGroupList: Sendable {
    private let ids: [String]
    public let peaks: [NearbyMountain]

    public init(_ peaks: [NearbyMountain]) {
        self.init(ids: peaks.map(\.mountain.id), peaks: peaks)
    }

    private init(ids: [String], peaks: [NearbyMountain]) {
        self.ids = ids
        self.peaks = peaks
    }

    public func updated(_ mountains: [NearbyMountain]) -> PeakGroupList? {
        var wanted = Set(ids)
        var found: [String: NearbyMountain] = [:]
        for peak in mountains {
            let id = peak.mountain.id
            if wanted.remove(id) != nil { found[id] = peak }
            if wanted.isEmpty { break }
        }
        return found.isEmpty ? nil : PeakGroupList(ids: ids, peaks: ids.compactMap { found[$0] })
    }
}


/// 方位盤に出す山の選び方。2 段階で決める。
///
/// 1. 候補を選ぶ([candidates])。画面より一回り大きい、画面の周りの円から仰角の大きい順に選ぶ。
///    現在地の周り全体から選ぶと、ほかの方角の山に候補の枠を取られ、向けた先に山が出ないことがある。
///    山の一覧・表示範囲・文字の大きさなどが変わったときと、向きを変えたり地図を動かしたりして画面が円からはみ出したときだけ選び直す。
///    前回描いた山は、円の中にある限り候補に残す。
///    タグ([tagCount])の付いた山は、タグの数だけ優先する([tagBonusDeg])。
///    ヘディングアップでは、正面に近い山ほど優先する([forwardBonus])。表示範囲を広げるほど、高い山を優先する([heightBonus])。
/// 2. 画面に描く山を決める([placeVisible])。描くたびに、画面に入る候補を今の向きで重ならないように並べる。
///    重なる山は山名を省いてアイコンだけを残し、代表の山にまとめる。タグの多い山を代表にし、タグの数が同じなら、
///    すぐそばの山どうしは標高の高いほうを代表にする。
///    タグの数が同じなら前回描いた山を先に置くので、向きを変えても、描いている山が後から入ってきた山に押し出されない。
///    新しく出す山は少し余白をとって判定し、境目で出たり消えたりしないようにする。
public enum PeakLayout {
    // 表示範囲が前の円に収まる間は候補を使い回す。大きく拡大したら候補を絞り直す。
    public static func searchRadius(required: Double, padding: Double, previous: Double, moved: Double) -> Double? {
        let next = required + max(padding, required * 0.15)
        if moved + required <= previous && previous <= next * 1.5 { return nil }
        return next
    }

    // 回転中の指の間隔のぶれを吸収する。直前のフレームではなく、配置を決めた縮尺からの変化を測る。
    public static func groupScale(_ scale: Double, previous: Double?) -> Double {
        guard let previous, previous > 0, abs(scale - previous) <= previous * 0.04 else { return scale }
        return previous
    }

    public enum IconOverlap: Sendable { case none, name, count }

    public static func iconOverlap(_ icon: ScreenBox, names: [ScreenBox], counts: [ScreenBox]) -> IconOverlap {
        if names.contains(where: { $0.intersects(icon) }) { return .name }
        if counts.contains(where: { $0.intersects(icon) }) { return .count }
        return .none
    }

    /// 全色とも仰角 0〜3° で濃くする。山名と重なるときだけ薄くする。
    public static func iconAlpha(_ scoreDeg: Double, _ overlap: IconOverlap = .none) -> Double {
        if overlap == .name { return 0.15 }
        let t = min(max(scoreDeg / 3, 0), 1)
        return 0.32 + 0.40 * t
    }

    /// 下部のボタンや出典までの最後の 24 pt だけ山名と件数を薄くする。
    public static func bottomAlpha(left: Double, right: Double, sideWidth: Double,
                                   aboveSide: Double, aboveCenter: Double) -> Double {
        let horizontal = min(left, right)
        let bottom = min(max(horizontal - sideWidth, aboveSide), aboveCenter)
        let t = min(1, max(0, bottom / 24))
        return t * t * (3 - 2 * t)
    }

    // アイコンが枠外でも山名や件数が残る範囲。下側の文字はボタンの手前で消える。
    public static func labelBounds(_ view: ScreenBox, halfWidth: Double, height: Double) -> ScreenBox {
        ScreenBox(left: view.left - halfWidth, top: view.top - height, right: view.right + halfWidth, bottom: view.bottom)
    }

    public static func labelTarget(_ view: ScreenBox, box: ScreenBox, alpha: Double) -> Bool {
        alpha * 255 >= 0.5 && box.intersects(view)
    }

    /// 次の配置更新までに画面に入り得る山名を準備する範囲。
    public static func panBounds(_ view: ScreenBox, step: Double) -> ScreenBox {
        ScreenBox(left: view.left - step, top: view.top - step, right: view.right + step, bottom: view.bottom + step)
    }

    /// 山の位置は底辺の中点。アイコンの一部でも地図にかかれば描く。
    public static func iconIntersects(_ view: ScreenBox, x: Double, y: Double, halfWidth: Double, height: Double) -> Bool {
        x + halfWidth > view.left && x - halfWidth < view.right && y > view.top && y - height < view.bottom
    }

    /// 縮小の限界を超えている間は、代表の山とその仲間を選び直さず、画面に残る山の位置だけを更新する。
    public static func followGroups<T>(_ previous: [PeakGroup<T>], current: [String: T], id: (T) -> String) -> [PeakGroup<T>] {
        return previous.compactMap { group in
            guard let peak = current[id(group.peak)] else { return nil }
            return PeakGroup(peak: peak, members: group.members.compactMap { current[id($0)] })
        }
    }

    /// 前回選んだ山の仰角に上乗せする値(°)。GPS の標高の揺れで、順位が入れ替わって点滅しないようにする。
    public static let keptBonusDeg = 0.3

    /// 同じ山塊の主峰と肩・前衛峰とみなす、山どうしの距離(km)。
    /// 奥穂高岳とジャンダルム(約 0.4km)、奥穂高岳と前穂高岳(約 1.5km)、槍ヶ岳と中岳(約 1km)が入り、
    /// 尾根続きでも別の山として数えたい隣の峰(数 km 先)は入りにくい長さにする。
    public static let neighborKm = 3.0

    /// ヘディングアップで、正面にある山の仰角に上乗せする値(°)。正面から離れるほど減らし、
    /// 視野の扇の端([forwardSpanDeg])で 0 にする。向けた先の山が、横の山に押し出されにくくする。
    public static let forwardBonusDeg = 1.0

    /// [forwardBonusDeg] を上乗せする、正面からの角度の範囲(°)。視野の扇の片側の幅。
    public static let forwardSpanDeg = DialGeometry.tapeSpanDeg / 2

    /// 正面([headingDeg])からのずれに応じた上乗せ(°)。正面で [forwardBonusDeg]、[forwardSpanDeg] より外で 0。
    public static func forwardBonus(bearingDeg: Double, headingDeg: Double) -> Double {
        forwardBonusDeg * max(0, 1 - abs(Heading.delta(headingDeg, bearingDeg)) / forwardSpanDeg)
    }

    /// ヘディングアップで表示範囲を広げたときに、標高 1000m あたり仰角に上乗せする値の最大(°)。
    /// 遠くまで表示しているときは、近くの低い山より遠くの高い山の名前を知りたいことが多いため。
    public static let heightBonusDegPerKm = 2.0

    /// 標高の上乗せを始める表示範囲(km)。これより狭いときは上乗せしない。
    public static let heightBonusStartKm = 20.0

    /// 標高の上乗せを最大にする表示範囲(km)。[heightBonusStartKm] からここまで、だんだん増やす。
    public static let heightBonusFullKm = 60.0

    /// 表示範囲([rangeKm])に応じた、標高([elevationM])の上乗せ(°)。標高が分からない山は 0。
    public static func heightBonus(elevationM: Double?, rangeKm: Double) -> Double {
        guard let elevation = elevationM else { return 0 }
        let weight = min(max((rangeKm - heightBonusStartKm) / (heightBonusFullKm - heightBonusStartKm), 0), 1)
        return weight * heightBonusDegPerKm * max(0, elevation) / 1000
    }

    /// タグ(「日本百名山」など)1 つあたり、仰角に上乗せする値(°)。タグの付いた山の山名を出しやすくする。
    /// 一律に先にはせず、すぐ近くの大きく見える山や正面の山とは見かけの高さで比べる。
    public static let tagBonusDeg = 3.0

    /// 選ぶ順。見上げる角度([displayScore])の大きい順で、同じなら近い順。角度には、タグの数([tagCount])× [tagBonusDeg] を上乗せし、
    /// 前回選んだ山([keptIds]、地点の ID)は [keptBonusDeg] だけ上乗せする。
    /// ヘディングアップでは向いている方角([headingDeg])と表示範囲([rangeKm])を渡し、
    /// 正面に近い山に [forwardBonus] を、表示範囲が広いときは高い山に [heightBonus] を上乗せする。
    public static func priorityOrder(
        _ mountains: [NearbyMountain],
        observerAltitudeM: Double?,
        keptIds: Set<String> = [],
        headingDeg: Double? = nil,
        rangeKm: Double? = nil
    ) -> [NearbyMountain] {
        func score(_ m: NearbyMountain) -> Double {
            m.displayScore(observerAltitudeM: observerAltitudeM) + (keptIds.contains(m.mountain.id) ? keptBonusDeg : 0)
                + tagBonusDeg * Double(m.mountain.tagCount)
                + (headingDeg.map { forwardBonus(bearingDeg: m.bearingDeg, headingDeg: $0) } ?? 0)
                + (rangeKm.map { heightBonus(elevationM: m.mountain.elevationM, rangeKm: $0) } ?? 0)
        }
        return mountains
            .map { (m: $0, score: score($0)) }
            .sorted { a, b in a.score != b.score ? a.score > b.score : a.m.distanceKm < b.m.distanceKm }
            .map(\.m)
    }

    // 北極側からの投影で距離は伸びないので、3 km 以内の山は同じ区画か隣の区画に入る。
    // 1 行の幅は地球の直径を区画の一辺で割った値より大きく取る。
    private static let row = 8192
    private static func cell(_ m: Mountain) -> Int {
        let radius = GeoMath.earthRadiusKm * cos(m.latitude * .pi / 180) / neighborKm
        let lon = m.longitude * .pi / 180
        return Int(floor(radius * cos(lon))) + row * Int(floor(radius * sin(lon)))
    }

    /// [a] と [b] が [neighborKm] 以内にある、同じ山塊の山か。
    public static func areNeighbors(_ a: NearbyMountain, _ b: NearbyMountain) -> Bool {
        GeoMath.distanceKm(a.mountain.latitude, a.mountain.longitude, b.mountain.latitude, b.mountain.longitude) <= neighborKm
    }

    /// 候補の山。[priorityOrder] の順で、円の中心から [reachKm] 以内(画面に入りうる距離)の山を最大 [limit] 件。
    /// 円の中心は、現在地から [centerBearingDeg] の方角へ [centerKm] 離れた点。0 なら現在地。
    /// 前回描いた山([drawnIds])は、円の中にあれば上限によらず残す(選び直したときに、描いている山が消えないようにする)。
    /// [headingDeg] は [priorityOrder] に渡す(ヘディングアップのときだけ)。
    public static func candidates(
        _ mountains: [NearbyMountain],
        observerAltitudeM: Double?,
        keptIds: Set<String>,
        reachKm: Double,
        limit: Int,
        centerKm: Double = 0,
        centerBearingDeg: Double = 0,
        drawnIds: Set<String> = [],
        headingDeg: Double? = nil
    ) -> [NearbyMountain] {
        let inReach = priorityOrder(mountains, observerAltitudeM: observerAltitudeM, keptIds: keptIds, headingDeg: headingDeg)
            .filter { planeDistanceKm($0.distanceKm, $0.bearingDeg, centerKm, centerBearingDeg) <= reachKm }
        var room = max(limit, 0) - inReach.filter { drawnIds.contains($0.mountain.id) }.count
        return inReach.filter { m in
            if drawnIds.contains(m.mountain.id) { return true }
            room -= 1
            return room >= 0
        }
    }

    /// 現在地から見た 2 点(距離 km と方角)の、方位盤の平面上での距離(km)。
    public static func planeDistanceKm(_ aKm: Double, _ aBearingDeg: Double, _ bKm: Double, _ bBearingDeg: Double) -> Double {
        let delta = Heading.delta(aBearingDeg, bBearingDeg) * .pi / 180
        return (max(0, aKm * aKm + bKm * bKm - 2 * aKm * bKm * cos(delta))).squareRoot()
    }

    /// 山名の札は両端が半円。アイコンの左右の空白は重なりに含めない。
    public struct LabelShape: Sendable {
        let radius: Double
        let iconHalfWidth: Double

        public init(radius: Double, iconHalfWidth: Double) {
            self.radius = radius
            self.iconHalfWidth = iconHalfWidth
        }
    }

    // 山名の下端中央は山頂から一定の距離にある。回転しても変わらない 2 点間の距離で判定する。
    private static func rotatingOverlap(
        _ a: ScreenBox, _ b: ScreenBox, margin: Double, shape: LabelShape? = nil
    ) -> Bool {
        let dx = (a.left + a.right - b.left - b.right) / 2
        let dy = a.bottom - b.bottom
        let distance = dx * dx + dy * dy
        if let shape {
            let halfA = (a.right - a.left) / 2, halfB = (b.right - b.left) / 2
            let heightA = a.bottom - a.top, heightB = b.bottom - b.top
            let r = min(shape.radius, halfA, halfB)
            let iconA = min(shape.iconHalfWidth, halfA), iconB = min(shape.iconHalfWidth, halfB)
            // 札同士は真横が最も近い。札とアイコンは半円の中心から相手の上隅までを測る。
            let labels = halfA + halfB + margin
            if distance < labels * labels { return true }
            let reach = sqrt(distance) - margin
            let clear = (reach - r) * (reach - r)
            let xA = halfA - r + iconB, xB = halfB - r + iconA
            let yA = heightA - r, yB = heightB - r
            if clear < xA * xA + yB * yB || clear < xB * xB + yA * yA { return true }
            let width = iconA + iconB
            let height = max(heightA, heightB) - 2 * r
            return reach * reach < width * width + height * height
        }
        let width = (a.right - a.left + b.right - b.left) / 2 + margin
        let height = max(a.bottom - a.top, b.bottom - b.top) + margin
        return distance < width * width + height * height
    }

    /// 広域のヘディングアップで、描画前に選んだ山とタップ時に開く一覧。座標の単位は pt。
    public struct HeadingLayout: Sendable {
        public let representatives: [String: NearbyMountain]
        public let members: [String: [NearbyMountain]]
        public let owners: [String: String]
        public let icons: Set<String>
        public let ordered: [NearbyMountain]

        public init(_ mountains: [NearbyMountain], north: [PlanOffset], heading: Double, rangeKm: Double,
                    width: Double, height: Double, bottom: Double, altitude: Double?, limit: Int,
                    previous: HeadingLayout?, margin: Double,
                    icon: (NearbyMountain) -> ScreenBox, label: (NearbyMountain) -> ScreenBox) {
            let forward = DialGeometry.project(distanceKm: 1, bearingDeg: heading, headingDeg: 0)
            let scale = (bottom - DialGeometry.chartTop) / rangeKm
            let view = ScreenBox(left: 0, top: DialGeometry.headerHeight + DialGeometry.tapeHeight, right: width, bottom: bottom)
            var points: [String: PlanOffset] = [:]
            var visible: [NearbyMountain] = []
            for (i, m) in mountains.enumerated() {
                let o = north[i].rotatedTo(forward)
                let x = width / 2 + o.x * scale
                let y = bottom - o.y * scale
                let b = icon(m)
                guard PeakLayout.iconIntersects(view, x: x, y: y, halfWidth: b.right, height: -b.top) else { continue }
                visible.append(m)
                points[m.mountain.id] = PlanOffset(x: x, y: y)
            }
            let kept = Set((previous?.representatives ?? [:]).keys)
            let sorted = PeakLayout.priorityOrder(visible, observerAltitudeM: altitude, keptIds: kept, headingDeg: heading, rangeKm: rangeKm)
            let groups = PeakLayout.placeVisible(sorted, limit: limit, box: { m in
                let p = points[m.mountain.id]!
                let b = label(m)
                return ScreenBox(left: p.x + b.left, top: p.y + b.top, right: p.x + b.right, bottom: p.y + b.bottom)
            }, drawnBefore: { kept.contains($0.mountain.id) }, neighbors: PeakLayout.areNeighbors,
                elevationM: { $0.mountain.elevationM }, margin: margin, tagCount: { $0.mountain.tagCount }, mountain: { $0.mountain })
            let reps = Dictionary(uniqueKeysWithValues: groups.map { ($0.peak.mountain.id, $0.peak) })
            representatives = reps
            members = Dictionary(uniqueKeysWithValues: groups.map { ($0.peak.mountain.id, $0.members) })
            var owner: [String: String] = [:]
            for (id, others) in members {
                for other in others { owner[other.mountain.id] = id }
            }
            owners = owner
            let spacing = PeakIconSpacing(rangeKm: rangeKm, width: width, height: height)!
            for group in groups {
                let p = points[group.peak.mountain.id]!
                spacing.reserve(x: p.x, y: p.y)
            }
            for m in sorted {
                let id = m.mountain.id
                if m.mountain.elevationM == nil || reps[id] != nil { continue }
                if owner[id] == nil && abs(Heading.delta(heading, m.bearingDeg)) >= PeakLayout.forwardSpanDeg { continue }
                let p = points[id]!
                spacing.offer(id: id, x: p.x, y: p.y)
            }
            let chosen = spacing.select(limit: PeakIconSpacing.iconLimit(rangeKm), previous: previous?.icons ?? [])
            icons = chosen
            // 直前の山も残し、消えかけの山名とアイコンを描けるようにする。
            ordered = sorted.filter {
                let id = $0.mountain.id
                return reps[id] != nil || chosen.contains(id) || kept.contains(id) || previous?.icons.contains(id) == true
            }
        }
    }

    /// 縮尺に依存しない山の優先順・近隣の山・北を上にした位置・山頂から見た札の範囲。
    public struct MapLabels: Sendable {
        public let ordered: [NearbyMountain]
        public let north: [PlanOffset]
        private let sizes: [ScreenBox]
        public let maxLabelHalfWidth: Double
        public let maxLabelBottom: Double
        fileprivate let nearby: [Int]

        public init(_ mountains: [NearbyMountain], measure: (NearbyMountain) -> ScreenBox) {
            let sorted = PeakLayout.priorityPeaks(mountains)
            ordered = sorted
            north = sorted.map { DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: 0) }
            let boxes = sorted.map(measure)
            sizes = boxes
            maxLabelHalfWidth = boxes.lazy.map { $0.right }.max() ?? 0
            maxLabelBottom = boxes.lazy.map { $0.bottom }.max() ?? 0
            nearby = PeakLayout.dominators(sorted, tags: sorted.map { $0.mountain.tagCount },
                elevationM: { $0.mountain.elevationM }, mountain: { $0.mountain }, neighbors: PeakLayout.areNeighbors,
                sorted: true) { _, _ in true }
        }

        fileprivate func boxes(_ scale: Double) -> [ScreenBox] {
            sizes.enumerated().map { i, b in
                let x = north[i].x * scale, y = -north[i].y * scale
                return ScreenBox(left: x + b.left, top: y + b.top, right: x + b.right, bottom: y + b.bottom)
            }
        }
    }

    private static func priorityPeaks(_ mountains: [NearbyMountain]) -> [NearbyMountain] {
        let tags = mountains.map { $0.mountain.tagCount }
        return mountains.indices.sorted { a, b in
            if tags[a] != tags[b] { return tags[a] > tags[b] }
            let x = mountains[a].mountain, y = mountains[b].mountain
            if x.elevationM != y.elevationM { return (x.elevationM ?? -.infinity) > (y.elevationM ?? -.infinity) }
            return x.id < y.id
        }.map { mountains[$0] }
    }

    /// 全範囲で決めた所属先と一覧。画面の移動では代表の表示範囲だけを切り替える。
    public struct WideGroups: Sendable {
        public let drawing: [NearbyMountain]
        public let drawingNorth: [PlanOffset]?
        public let mapLabels: MapLabels?
        public let ordered: [NearbyMountain]
        private let representativeIds: [String]
        public let representatives: [String: NearbyMountain]
        public let members: [String: [NearbyMountain]]
        public let owners: [String: String]

        public func otherCount(_ id: String) -> Int { members[id]?.count ?? 0 }

        private let shape: LabelShape?
        private let labels: [String: ScreenBox]
        private let scale: Double
        private let margin: Double

        public func shrinking(_ current: Double) -> Bool {
            PeakLayout.groupScale(current, previous: scale) < scale
        }

        // 全国分を計算中だけ、元の代表のうち縮小後も重ならない山を残す。
        // 山の所属は変えず、半透明アイコンの候補は通常の間引きに渡す。
        public func duringZoom(_ visible: [NearbyMountain], current: Double) -> [NearbyMountain] {
            guard shrinking(current) else { return visible }
            let ratio = current / scale
            let candidates = visible.filter { labels[$0.mountain.id] != nil }
            let groups = PeakLayout.placeVisible(
                candidates, limit: candidates.count, box: { m in
                    let b = labels[m.mountain.id]!
                    let dx = (b.left + b.right) / 2 * (ratio - 1)
                    let dy = b.bottom * (ratio - 1)
                    return ScreenBox(left: b.left + dx, top: b.top + dy, right: b.right + dx, bottom: b.bottom + dy)
                }, drawnBefore: { _ in false }, neighbors: PeakLayout.areNeighbors,
                elevationM: { $0.mountain.elevationM }, margin: margin, tagCount: { $0.mountain.tagCount },
                nearbyOwners: [:], mountain: { $0.mountain }, rotatable: true, shape: shape
            )
            let kept = Set(groups.map { $0.peak.mountain.id })
            return visible.filter { labels[$0.mountain.id] == nil || kept.contains($0.mountain.id) }
        }

        public init(_ mountains: [NearbyMountain], margin: Double, scale: Double = 0,
                    rotatable: Bool = false, shape: LabelShape? = nil,
                    box: (NearbyMountain) -> ScreenBox) {
            self.init(mountains, margin: margin, scale: scale, rotatable: rotatable, shape: shape,
                      mapLabels: nil, iconScale: nil, measure: { $0.map(box) })
        }

        public init(_ labels: MapLabels, margin: Double, scale: Double, shape: LabelShape, iconScale: Double? = nil) {
            self.init(labels.ordered, margin: margin, scale: scale, rotatable: true, shape: shape,
                      mapLabels: labels, iconScale: iconScale, measure: { _ in labels.boxes(scale) })
        }

        private init(_ mountains: [NearbyMountain], margin: Double, scale: Double, rotatable: Bool,
                     shape: LabelShape?, mapLabels: MapLabels?, iconScale: Double?,
                     measure: ([NearbyMountain]) -> [ScreenBox]) {
            self.scale = scale
            self.margin = margin
            self.shape = shape
            self.mapLabels = mapLabels
            let sorted = mapLabels?.ordered ?? PeakLayout.priorityPeaks(mountains)
            ordered = sorted
            let bounds = measure(sorted)
            let groups = PeakLayout.placeMeasured(
                sorted, limit: sorted.count, boxes: bounds, drawnBefore: { _ in false },
                neighbors: PeakLayout.areNeighbors, elevationM: { $0.mountain.elevationM },
                margin: margin, tagCount: { $0.mountain.tagCount },
                nearbyOwners: mapLabels == nil ? PeakLayout.nearbyOwners(sorted) : nil,
                mountain: { $0.mountain }, rotatable: rotatable, shape: shape,
                priorityOwners: mapLabels?.nearby, prioritySorted: true
            )
            representativeIds = groups.map { $0.peak.mountain.id }
            representatives = Dictionary(groups.map { ($0.peak.mountain.id, $0.peak) }, uniquingKeysWith: { a, _ in a })
            var lists: [String: [NearbyMountain]] = [:]
            var ids: [String: String] = [:]
            for group in groups {
                let id = group.peak.mountain.id
                lists[id] = group.members
                for other in group.members { ids[other.mountain.id] = id }
            }
            members = lists
            owners = ids
            var boxes = Dictionary<String, ScreenBox>(minimumCapacity: groups.count)
            for (i, m) in sorted.enumerated() where lists[m.mountain.id] != nil {
                boxes[m.mountain.id] = bounds[i]
            }
            // 山名と件数は全件から決め、アイコン候補だけを通常の間隔の半分の小区画で絞る。
            if let mapLabels, let iconScale, sorted.count >= 300 {
                var cells = Set<PlanOffset>()
                let indices = sorted.indices.filter { i in
                    let m = sorted[i].mountain
                    let p = mapLabels.north[i]
                    let cell = PlanOffset(x: floor(p.x * iconScale / 11), y: floor(p.y * iconScale / 8))
                    return lists[m.id] != nil || (m.elevationM != nil && cells.insert(cell).inserted)
                }
                drawing = indices.map { sorted[$0] }
                drawingNorth = indices.map { mapLabels.north[$0] }
            } else {
                drawing = sorted
                drawingNorth = mapLabels?.north
            }
            labels = boxes
        }

        // 画面の端から優先度の高い山が入っても、ほかの代表を押し出さない。
        public func visibleIds(visible: (String) -> Bool) -> [String] {
            representativeIds.filter(visible)
        }
    }

    /// 手動位置モードでは、読み込んだ全範囲で 3 km 以内の山の代表を先に求める。
    public static func nearbyOwners(_ mountains: [NearbyMountain]) -> [String: String] {
        let tags = mountains.map { $0.mountain.tagCount }
        let owners = dominators(mountains, tags: tags, elevationM: { $0.mountain.elevationM },
                                mountain: { $0.mountain }, neighbors: areNeighbors) { _, _ in true }
        var result: [String: String] = [:]
        for i in owners.indices where owners[i] >= 0 {
            result[mountains[i].mountain.id] = mountains[owners[i]].mountain.id
        }
        return result
    }

    private static func dominators<T>(
        _ visible: [T], tags: [Int], elevationM: (T) -> Double?, mountain: ((T) -> Mountain)?,
        neighbors: (T, T) -> Bool, sorted: Bool = false, overlaps: (Int, Int) -> Bool
    ) -> [Int] {
        let heights = visible.map { elevationM($0) ?? -.infinity }
        // タグの多い山が先、タグの数が同じなら標高の高い山が先。
        func before(_ j: Int, _ i: Int) -> Bool { tags[j] > tags[i] || (tags[j] == tags[i] && heights[j] > heights[i]) }
        // タグの多い順、標高の高い順に、すでに残した山と重なる山を省く。
        var dominator = [Int](repeating: -1, count: visible.count)
        // 各区画には残した山だけをつなぐ。隣の 8 区画に同じ山を複製しない。
        let ranked = sorted ? Array(visible.indices) : visible.indices.sorted { before($0, $1) || (!before($1, $0) && $0 < $1) }
        let reach = mountain == nil ? 0 : 1
        var first = Dictionary<Int, Int>(minimumCapacity: visible.count)
        var next = [Int](repeating: -1, count: visible.count)
        for (rank, i) in ranked.enumerated() {
            let key = mountain.map { cell($0(visible[i])) } ?? 0
            // 区画を調べる順によらず、重なる山のうち最も優先順位が高いものを選ぶ。
            var best = rank
            for y in -reach...reach {
                for x in -reach...reach {
                    var r = first[key + y * row + x] ?? -1
                    while r >= 0 {
                        let j = ranked[r]
                        if r < best && before(j, i) && overlaps(i, j) && neighbors(visible[i], visible[j]) {
                            best = r
                        }
                        r = next[r]
                    }
                }
            }
            if best < rank {
                dominator[i] = ranked[best]
            } else {
                next[rank] = first.updateValue(rank, forKey: key) ?? -1
            }
        }
        return dominator
    }

    /// 画面に描く山を決める。画面に入る山([visible]、優先順)を、今の向きの範囲([box]、画面上の位置)で重ならないように置く。
    ///
    /// - すぐそばの山どうし([neighbors])が今重なるときは、タグ([tagCount])の多い順、タグの数が同じなら標高([elevationM])の高い順に決め、
    ///   先の山を残してあとの山を省く。どの順で山が来ても同じ結果になる。
    /// - 残りはタグの多い順に、タグの数が同じなら前回描いた山([drawnBefore])を先に、それぞれ優先順に置き、置いた山と重なる山を省く。最大 [limit] 件。
    ///   優先度の高い山が画面の端から入ってきたり、向きが変わったりしても、描いている山は、タグの多い山と重なるか、実際に重なるまで消えない。
    /// - 新しく出す山は、範囲を [margin] だけ広げて判定する(境目で出たり消えたりしないようにする)。
    /// - 省いた山は、重なっている置いた山(すぐそばの高い山があればその山)の [PeakGroup.members] に入れる。
    ///   上限で省いた山など、どの山とも重ならない山は入れない。
    ///
    /// 返す順は優先順のまま。
    public static func placeVisible<T>(
        _ visible: [T],
        limit: Int,
        box: (T) -> ScreenBox,
        drawnBefore: (T) -> Bool,
        neighbors: (T, T) -> Bool,
        elevationM: (T) -> Double?,
        margin: Double = 0,
        tagCount: (T) -> Int = { _ in 0 },
        nearbyOwners: [String: String]? = nil,
        mountain: ((T) -> Mountain)? = nil,
        rotatable: Bool = false,
        shape: LabelShape? = nil
    ) -> [PeakGroup<T>] {
        placeMeasured(visible, limit: limit, boxes: visible.map(box), drawnBefore: drawnBefore,
            neighbors: neighbors, elevationM: elevationM, margin: margin, tagCount: tagCount,
            nearbyOwners: nearbyOwners, mountain: mountain, rotatable: rotatable, shape: shape, priorityOwners: nil)
    }

    private static func placeMeasured<T>(
        _ visible: [T], limit: Int, boxes: [ScreenBox], drawnBefore: (T) -> Bool,
        neighbors: (T, T) -> Bool, elevationM: (T) -> Double?, margin: Double,
        tagCount: (T) -> Int, nearbyOwners: [String: String]?, mountain: ((T) -> Mountain)?,
        rotatable: Bool, shape: LabelShape?, priorityOwners: [Int]?, prioritySorted: Bool = false
    ) -> [PeakGroup<T>] {
        let drawn = visible.map(drawnBefore)
        let tags = priorityOwners == nil ? visible.map(tagCount) : []
        func testBox(_ i: Int) -> ScreenBox {
            let b = boxes[i]
            return drawn[i] ? b : ScreenBox(left: b.left - margin, top: b.top - margin, right: b.right + margin, bottom: b.bottom + margin)
        }

        func overlaps(_ i: Int, _ j: Int) -> Bool {
            rotatable ? rotatingOverlap(boxes[i], boxes[j], margin: margin, shape: shape) : boxes[j].intersects(testBox(i))
        }

        var dominator: [Int]
        if let priorityOwners {
            dominator = visible.indices.map { i in
                let owner = priorityOwners[i]
                return owner >= 0 && overlaps(i, owner) ? owner : -1
            }
        } else if let nearbyOwners, let mountain {
            // 代表が画面外にあるか、山名が重ならなくなった山は、単独で表示できる。
            let indices = Dictionary(visible.indices.map { (mountain(visible[$0]).id, $0) }, uniquingKeysWith: { a, _ in a })
            dominator = visible.indices.map { i in
                guard let id = nearbyOwners[mountain(visible[i]).id], let owner = indices[id],
                      overlaps(i, owner) else { return -1 }
                return owner
            }
        } else {
            dominator = dominators(visible, tags: tags, elevationM: elevationM, mountain: mountain,
                                    neighbors: neighbors) { i, j in overlaps(i, j) }
        }

        var placed: [Int] = []
        // 全国分は優先順なので、譲り先の採否が必ず先に決まる。
        // 画面内だけで選ぶときは、譲り先の候補を先に処理する。
        let order = prioritySorted ? Array(visible.indices) : visible.indices.sorted { a, b in
            if (dominator[a] < 0) != (dominator[b] < 0) { return dominator[a] < 0 }
            if tags[a] != tags[b] { return tags[a] > tags[b] }
            if drawn[a] != drawn[b] { return drawn[a] }
            return a < b
        }
        // 全国分を配置するときは左上の位置を区画に分ける。最大幅・高さに余白を足せば、
        // 重なり得る相手は同じ区画か隣の 8 区画に限られる。区画をまたいでも優先順を保つ。
        let indexed = (priorityOwners != nil || nearbyOwners != nil) && !boxes.isEmpty
        let dx = indexed ? max(1, (boxes.map { $0.right - $0.left }.max() ?? 0) + margin) : 1
        let dy = indexed ? max(1, (boxes.map { $0.bottom - $0.top }.max() ?? 0) + margin) : 1
        let span = hypot(dx, dy)
        var grid: [SIMD2<Int>: [Int]] = [:]
        var rank = [Int](repeating: 0, count: boxes.count)
        func cellOf(_ i: Int) -> SIMD2<Int> {
            if rotatable {
                let b = boxes[i]
                return SIMD2(Int(floor((b.left + b.right) / (2 * span))), Int(floor(b.bottom / span)))
            }
            return SIMD2(Int(floor(boxes[i].left / dx)), Int(floor(boxes[i].top / dy)))
        }
        func overlap(_ i: Int) -> Int? {
            if !indexed { return placed.first { overlaps(i, $0) } }
            let c = cellOf(i)
            var best = -1
            for row in (c.y - 1)...(c.y + 1) {
                for col in (c.x - 1)...(c.x + 1) {
                    guard let indices = grid[SIMD2(col, row)] else { continue }
                    for j in indices {
                        if best >= 0 && rank[j] >= rank[best] { break }
                        if overlaps(i, j) {
                            best = j
                            break
                        }
                    }
                }
            }
            return best >= 0 ? best : nil
        }
        var isPlaced = [Bool](repeating: false, count: visible.count)
        for i in order {
            if placed.count >= limit { break }
            // 近隣の優先候補が別の山に隠れたら、この山も通常どおり配置を試す。
            if dominator[i] >= 0 && isPlaced[dominator[i]] { continue }
            // 後から置く山の優先順位は必ず低いので、見つけた所属先をそのまま使える。
            if let owner = overlap(i) {
                dominator[i] = owner
                continue
            }
            if indexed {
                rank[i] = placed.count
                grid[cellOf(i), default: []].append(i)
            }
            isPlaced[i] = true
            placed.append(i)
        }

        var members: [Int: [Int]] = [:]
        for i in visible.indices where !isPlaced[i] {
            let owner = dominator[i] >= 0 && isPlaced[dominator[i]] ? dominator[i] : overlap(i)
            if let owner { members[owner, default: []].append(i) }
        }
        return placed.sorted().map { i in
            PeakGroup(peak: visible[i], members: (members[i] ?? []).map { visible[$0] })
        }
    }
}
