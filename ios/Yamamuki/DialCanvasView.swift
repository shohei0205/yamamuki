// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import QuartzCore
import SwiftUI
import UIKit
import YamamukiCore

/// 方位盤の地面のクリーム色。
let dialGround = Color(hex: PanoramaCover.dialGroundRGB)
/// 地図(地理院タイル)を背景に描いているあいだ、地図の上に載る文字に敷く白い下地の濃さ。
/// 地図の線や文字、色別標高図の濃い色の上でも読めるようにする。
let mapPanelOpacity = 0.85
/// 地図の上に出す右下の出典の、白い下地の濃さ。後ろが少し透ける程度に、ほかの札(`mapPanelOpacity`)より薄くする。
let attributionPanelOpacity = 0.7
/// 距離の円の間の帯。現在地に近い帯から順に塗り、ここにない遠くの帯は地面の色のままにする。
private let groundBands = [Color(hex: 0xFFE7B0), Color(hex: 0xFFEDC2), Color(hex: 0xFFF1CF)]
private let ringLine = Color(hex: 0xE8C98F)
private let ringTick = Color(hex: 0xC49A55)
private let bearingLine = Color(hex: 0xB88E4E)
private let headingLine = Color(hex: 0x3A7BD5)
/// 方位線の向き。北から 45° ごと。
private let bearingLineDegs = stride(from: 0, to: 360, by: 45).map { Double($0) }
private let shadowColor = Color.black.opacity(0.2)
/// 現在地をポイントで描くときの点の色。アプリアイコンの現在地の点と同じ。
private let observerDot = Color(hex: 0x2E3A40)
/// 現在地のポイントの白い丸の半径。
private let observerPointRadius: CGFloat = 8
private let northRed = Color(hex: 0xED1C24)
private let binocularBody = Color(hex: 0x333333)
private let binocularHinge = Color(hex: 0x777777)
private let lensBlue = Color(hex: 0x5B8DB8)
private let summitRock = Color(hex: 0x5D6D7E)
private let flagPole = Color(hex: 0x333333)
private let fanShade = Color(hex: 0xB08D57)
let fanEdge = Color(hex: 0xF2A65A)
let tapeInk = Color(hex: 0x2E3A40)
/// 眺望の夜空の上に描く、方位目盛りと札の色。
private let tapeInkDark = Color(hex: 0xF2F5FA)
private let tapeSubtleDark = Color(hex: 0xC3CCDA)
private let tapePanelDark = Color(hex: 0x16244A)
private let northRedDark = Color(hex: 0xFF8A80)
let tapeSubtle = Color(hex: 0x6B7178)
/// 方位目盛りの 10° ごとと 5° ごとの線の長さ。
private let tapeMajorTick: CGFloat = 14
private let tapeMinorTick: CGFloat = 8

extension Color {
    init(hex: UInt32) {
        self.init(
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255
        )
    }
}

/// 画面上部の方位目盛りに収める角度の幅。
let tapeSpanDeg = DialGeometry.tapeSpanDeg

/// 山名の札の、文字の周りの余白。
private let labelPadX: CGFloat = 7
private let labelPadY: CGFloat = 2

/// 方位盤。現在地(画面下部の双眼鏡)から向いている方向を上にとり、山をアイコンと山名で描く。
/// アイコンの色と形は標高の区分([ElevationClass])で変える。
/// 表示する山は、現在地から見上げる角度(仰角)の大きい順に選び、すぐそばの山どうしは標高の高いほうを残す([PeakLayout])。
/// 画面に描くときは前回描いた山を先に置くので、向きを変えても、描いている山は実際に重なるまで消えない。
/// 重なって山名を省いた山はアイコンだけを描き、代表の山の山名の下に「ほか 3 山」と添える。
/// 描いた山(アイコンか山名)をタップすると [onMountainTap] を呼ぶ。代表の山なら、まとめた山を含む一覧を [onGroupTap] に渡す。
/// 双眼鏡(現在地)をタップすると [onObserverTap] を呼ぶ。
/// 現在地がほぼ山頂([summit] が非 nil)のときは、双眼鏡の代わりに山頂アイコンと山名を描き、そのタップも [onMountainTap] に渡す。
/// [observerStyle] がポイントのときは、双眼鏡と山頂アイコンの代わりに小さなポイントを描く(山頂の山名は残す)。
/// 検索位置モード([searched])では、[observerStyle] によらず、選んだ山頂を検索位置モード専用の山頂アイコンで描く。
struct DialCanvasView: View, Animatable {
    let headingDeg: Double
    let loadingMountains: Bool
    let mountains: [NearbyMountain]
    let rangeKm: Double
    /// 現在地がほぼ山頂のとき、その山。
    let summit: NearbyMountain?
    /// 検索位置モードで、[summit] は選んだ山頂。左上の札と同じ木の色の丸に山頂アイコンを描き、
    /// 山名は札にあるので横に出さない。
    var searched = false
    /// 現在地の標高(海抜)。方位の表示の後ろに添え、山の仰角の計算にも使う。nil なら出さない(仰角は 0m とみなす)。
    let altitudeM: Double?
    /// 1 画面に出す山名の上限。山名を出さない山はアイコンだけで描く。
    let maxPeaks: Int
    /// 文字の大きさ(標準 = 1.0 に対する倍率)。
    let textScale: Double
    /// 補助線の種類。
    var gridStyle = GridStyle.rings
    /// 現在地の描き方。
    var observerStyle = ObserverStyle.icon
    /// 現在地をポイントで描くか。検索位置モードでは、ポイントでは選んだ山頂が分かりにくいので、いつも専用の山頂アイコンで描く。
    private var pointObserver: Bool { observerStyle == .point && !searched }
    let observerLocation: GeoPoint?
    let viewportLocation: GeoPoint?
    let compass: DialModel
    let headingUp: Bool
    /// 上部の方位目盛りの引っ込み具合。0 で表示(ヘディングアップ)、1 でヘッダーの下端へ隠れる(手動位置モード)。
    var tapeHidden: Double
    /// 現在地から画面上部へ広がる視野の扇の濃さ(0〜1)。双眼鏡の短い視野は残りの (1 - 濃さ) で描く。
    var viewFanAlpha: Double
    /// 画面下端の余白(ホームインジケーターなど)の高さ。視野の扇の外側の暗さだけを、ここまで描き足す。
    var bottomBleed: CGFloat = 0
    /// 描画原点(双眼鏡)の画面下端からの高さ。下部中央の 2D/3D の切り替えの上に載るよう、画面側で決める。
    var originBottom: CGFloat = CGFloat(DialGeometry.originBottom)
    var buttonsBottom: CGFloat = 52
    var modeHeight: CGFloat = 0
    /// 背景に貼る地表(森林・水域・陰影)の画像。地表を表示しないときと、まだ画像が無いときは nil。
    var surface: SurfaceLayers?
    /// 地表を表示している。距離の帯の色分けを地表に重ねず、同心円の線だけにする。
    var surfaceShown = false
    /// 地図(地理院タイル)を背景に描いている。地図の上で読みにくい文字(「ほか 3 山」、方位と標高の札)に、
    /// 半透明の白い下地(`mapPanelOpacity`)を敷く。
    var mapShown = false
    @ObservedObject var fling: FlingRunner
    /// 手動位置モードか。方位モードでは地図を動かしたり回したりできないので、その慣性も付けない(拡縮には付ける)。
    let canFling: () -> Bool
    /// 二本指で拡大・縮小を始めたら、地図を回さないようにするか。
    let separatesPinch: () -> Bool
    let bearingHint: (origin: MapCenter, aim: PanoramaAim, distanceKm: Double)?
    var hintOpacity: Double
    let onPan: (Double, Double, Double) -> Void
    let onTransform: (Double, Double, PlanOffset, PlanOffset, Double) -> Bool
    let onMountainTap: (NearbyMountain) -> Void
    /// 重なる山をまとめた代表の山をタップしたとき。代表の山を先頭に、まとめた山を優先順に並べて渡す。
    let onGroupTap: ([NearbyMountain]) -> Void
    let onObserverTap: () -> Void

    @State private var hitTargets = HitTargets()
    @State private var peakSelection = PeakSelection()
    @StateObject private var headingWorker = HeadingWorker()
    private var wideHeading: Bool { headingUp && rangeKm > 40 && mountains.count >= 300 }

    private struct HeadingRequest: Equatable, Sendable {
        let mountains: [NearbyMountain]
        let size: CGSize
        let bottom: Double
        let fontSize: CGFloat
        let heading: Double
        let range: Double
        let altitude: Double?
        let limit: Int
    }

    // 進行中の計算は終わらせ、待っている方位は最新の一つに絞る。
    @MainActor private final class HeadingWorker: ObservableObject {
        @Published var layout: PeakLayout.HeadingLayout?
        private var pending: HeadingRequest?
        private var previousInput: HeadingRequest?
        private var north: [PlanOffset] = []
        private var bounds: [String: ScreenBox] = [:]
        private var worker: Task<Void, Never>?

        func update(_ request: HeadingRequest?) {
            pending = request
            guard request != nil else {
                worker?.cancel()
                worker = nil
                layout = nil
                previousInput = nil
                north = []
                bounds = [:]
                return
            }
            guard worker == nil else { return }
            worker = Task {
                while let input = pending {
                    pending = nil
                    let previous = layout
                    let reuse = previousInput?.mountains == input.mountains && previousInput?.fontSize == input.fontSize
                    let result = await Task.detached(priority: .userInitiated) { [north = self.north, bounds = self.bounds] in
                        let points = reuse ? north : input.mountains.map {
                            DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: 0)
                        }
                        var boxes = reuse ? bounds : [:]
                        let font = UIFont.boldSystemFont(ofSize: input.fontSize)
                        let height = Double(2 + ceil(font.lineHeight) + labelPadY * 2)
                        let next = PeakLayout.HeadingLayout(input.mountains, north: points, heading: input.heading,
                            rangeKm: input.range, width: Double(input.size.width), height: Double(input.size.height),
                            bottom: input.bottom, altitude: input.altitude, limit: input.limit, previous: previous,
                            margin: newPeakMargin, icon: { m in
                                let icon = PeakIcon.of(m.mountain.elevationClass)
                                let half = Double(icon.halfWidth)
                                return ScreenBox(left: -half, top: -Double(icon.height), right: half, bottom: 0)
                            }, label: { m in
                                if let b = boxes[m.mountain.id] { return b }
                                let icon = PeakIcon.of(m.mountain.elevationClass)
                                let width = (m.mountain.name as NSString).size(withAttributes: [.font: font]).width
                                let half = Double(max(icon.halfWidth, width / 2 + labelPadX))
                                let b = ScreenBox(left: -half, top: -Double(icon.height), right: half, bottom: height)
                                boxes[m.mountain.id] = b
                                return b
                            })
                        return (next, points, boxes)
                    }.value
                    guard !Task.isCancelled else { return }
                    previousInput = input
                    north = result.1
                    bounds = result.2
                    layout = result.0
                }
                worker = nil
            }
        }
    }

    struct GroupInput: Equatable, Sendable {
        let mountains: [NearbyMountain]
        let scale: Double
        let thinIcons: Bool
        let fontSize: CGFloat
    }
    let drawingCache: DialDrawingCache
    @Binding var neighborhood: (input: GroupInput, groups: PeakLayout.WideGroups)?
    private func groupSource(height: CGFloat) -> GroupInput? {
        let scale = Double(height - originBottom - CGFloat(DialGeometry.chartTop)) / rangeKm
        guard !headingUp || DialGeometry.prepareManualMap(rangeKm), !mountains.isEmpty, scale > 0 else { return nil }
        return GroupInput(mountains: mountains, scale: PeakLayout.groupScale(scale, previous: neighborhood?.input.scale),
            thinIcons: rangeKm > 40, fontSize: TextStyles(scale: textScale).label)
    }
    /// 山名やアイコンの濃さを変えている途中か。途中の間は毎フレーム描き直す。
    @State private var animating = false

    /// モードを切り替えるときに、目盛りの出し入れと視野の扇の濃さを少しずつ変えて描き直す。
    var animatableData: AnimatablePair<Double, Double> {
        get { AnimatablePair(tapeHidden, viewFanAlpha) }
        set {
            tapeHidden = newValue.first
            viewFanAlpha = newValue.second
        }
    }

    private enum Layer { case ground, compassLine, rings, bearing, peaks, observer, header }

    // 端末の方位は、双眼鏡と青い破線を描くレイヤーで読む。
    private struct CompassLayer: View {
        @ObservedObject var model: DialModel
        let dial: DialCanvasView
        let layer: Layer

        var body: some View {
            let rotation = Heading.delta(dial.headingDeg, model.heading ?? dial.headingDeg)
            Canvas { context, size in
                dial.draw(context, size: CGSize(width: size.width, height: size.height - dial.bottomBleed),
                          layer: layer, rotation: rotation)
            }
            .allowsHitTesting(false)
        }
    }

    var body: some View {
        // 眺望の扇は地図と山名の間に置き、濃さだけを独立して変える。
        ZStack {
            Canvas { context, size in
                draw(context, size: CGSize(width: size.width, height: size.height - bottomBleed), layer: .ground)
            }
            if gridStyle == .bearingLines {
                CompassLayer(model: compass, dial: self, layer: .compassLine)
            }
            if gridStyle != .off {
                Canvas { context, size in
                    draw(context, size: CGSize(width: size.width, height: size.height - bottomBleed), layer: .rings)
                }
            }
            if bearingHint != nil {
                Canvas { context, size in
                    draw(context, size: CGSize(width: size.width, height: size.height - bottomBleed), layer: .bearing)
                }
                .opacity(hintOpacity)
                .allowsHitTesting(false)
                .transition(.identity)
            }
            TimelineView(.animation(minimumInterval: nil, paused: !animating)) { timeline in
                Canvas { context, size in
                    peakSelection.frameDate = timeline.date
                    draw(context, size: CGSize(width: size.width, height: size.height - bottomBleed), layer: .peaks)
                } symbols: {
                    ForEach(PeakIconSymbol.all, id: \.id) { $0 }
                }
            }
            CompassLayer(model: compass, dial: self, layer: .observer)
            Canvas { context, size in
                draw(context, size: CGSize(width: size.width, height: size.height - bottomBleed), layer: .header)
            }
        }
        .padding(.bottom, -bottomBleed)
        .background {
            GeometryReader { geometry in
                let bottom = Double(geometry.size.height - originBottom)
                let request = wideHeading && bottom > DialGeometry.chartTop && geometry.size.width > 0
                    ? HeadingRequest(mountains: mountains, size: geometry.size, bottom: bottom, fontSize: TextStyles(scale: textScale).label,
                                     heading: headingDeg, range: rangeKm, altitude: altitudeM, limit: maxPeaks) : nil
                Color.clear.onAppear { headingWorker.update(request) }
                    .onChange(of: request) { headingWorker.update($0) }
                    .onDisappear { headingWorker.update(nil) }
                // 全国分に切り替わる直前の周辺一覧を重複して集計しない。
                let pending = loadingMountains && rangeKm > 40 && mountains.count >= 300 && neighborhood == nil
                let source = pending ? nil : groupSource(height: geometry.size.height)
                Color.clear.task(id: source) {
                    guard let input = source, neighborhood?.input != input else { return }
                    let previous = neighborhood
                    // 初回と山の切り替えは待たず、連続した拡縮だけまとめる。
                    if let previous, previous.input.scale != input.scale {
                        do { try await Task.sleep(nanoseconds: 40_000_000) } catch { return }
                    }
                    let groups = await Task.detached(priority: .userInitiated) {
                        // 地図の移動量を足す前の座標で、画面外の山名も含めて配置する。
                        let font = UIFont.boldSystemFont(ofSize: input.fontSize)
                        let bottom = Double(2 + ceil(font.lineHeight) + labelPadY * 2)
                        let shape = PeakLayout.LabelShape(radius: (bottom - 2) / 2, iconHalfWidth: Double(PeakIcon.maxHalfWidth))
                        let cached = previous.flatMap { old -> PeakLayout.MapLabels? in
                            guard old.input.fontSize == input.fontSize, old.input.mountains == input.mountains else { return nil }
                            return old.groups.mapLabels
                        }
                        var widths: [String: CGFloat] = [:]
                        let labels = cached ?? PeakLayout.MapLabels(input.mountains) { m in
                            let icon = PeakIcon.of(m.mountain.elevationClass)
                            let name = m.mountain.name
                            let width = widths[name] ?? (name as NSString).size(withAttributes: [.font: font]).width
                            widths[name] = width
                            let half = Double(max(icon.halfWidth, width / 2 + labelPadX))
                            return ScreenBox(left: -half, top: -Double(icon.height), right: half, bottom: bottom)
                        }
                        return PeakLayout.WideGroups(labels, margin: newPeakMargin, scale: input.scale, shape: shape,
                                                     iconScale: input.thinIcons ? input.scale : nil)
                    }.value
                    if !Task.isCancelled { neighborhood = (input, groups) }
                }
            }
        }
        .overlay {
            DialTouchSurface(originBottom: Double(originBottom), fling: fling, canFling: canFling,
                             mapRangeKm: rangeKm, separatesPinch: separatesPinch, onPan: onPan, onTransform: onTransform) { point in
                if hitTargets.hitsObserver(point, slop: 8) {
                    onObserverTap()
                } else if let peak = hitTargets.find(point, slop: 8) {
                    if peak.members.isEmpty {
                        onMountainTap(peak.mountain)
                    } else {
                        onGroupTap([peak.mountain] + peak.members)
                    }
                }
            }
        }
    }

    private func draw(_ ctx: GraphicsContext, size: CGSize, layer: Layer, rotation: Double = 0) {
        let styles = TextStyles(scale: textScale)
        let headerHeight = CGFloat(DialGeometry.headerHeight)
        let tapeHeight = CGFloat(DialGeometry.tapeHeight)
        let chartTop = CGFloat(DialGeometry.chartTop)
        let origin = CGPoint(x: size.width / 2, y: size.height - originBottom)
        // バネで描画だけを伸縮させ、輪と帯の刻みは元の表示範囲で決める。
        let pxPerKm = (origin.y - chartTop) / CGFloat(rangeKm) * CGFloat(fling.zoomPull.scale)
        let shift = headingUp ? PlanOffset(x: 0, y: 0) : fling.zoomPull.mapShift()
        let mapOrigin = CGPoint(x: origin.x + CGFloat(shift.x), y: origin.y + CGFloat(shift.y))
        var observer = mapOrigin
        if let here = observerLocation, let viewport = viewportLocation {
            let offset = PanGeometry.observerOffset(MapCenter(here.latitude, here.longitude),
                viewport: MapCenter(viewport.latitude, viewport.longitude), heading: headingDeg)
            observer.x += CGFloat(offset.x) * pxPerKm
            observer.y -= CGFloat(offset.y) * pxPerKm
        }
        let groundTop = headerHeight + tapeHeight
        if layer == .ground {
            // 距離の帯と視野の扇は、画面下端の余白まで描く。
            var groundContext = ctx
            groundContext.clip(to: Path(CGRect(x: 0, y: groundTop, width: size.width, height: max(0, size.height + bottomBleed - groundTop))))
            if pxPerKm > 0, let surface, let center = viewportLocation ?? observerLocation {
                if surface.underlay != nil {
                    groundContext.fill(Path(groundContext.clipBoundingRect), with: .color(Color(hex: UInt32(SurfacePalette.mapUnderlay.ground))))
                }
                drawSurface(groundContext, surface: surface, origin: mapOrigin, pxPerKm: pxPerKm, location: center)
            }
            if pxPerKm > 0, !surfaceShown {
                drawGroundBands(groundContext, observer: observer, pxPerKm: pxPerKm)
            }
            if viewFanAlpha > 0 {
                // 扇は画面の真上に固定する。手動位置モードへ切り替えて消える間も、端末の向きにつられて回らない。
                drawViewFan(groundContext, size: size, apex: observer)
            }
            var ctx = ctx
            ctx.clip(to: Path(CGRect(origin: .zero, size: size)))
            if pxPerKm > 0, gridStyle == .bearingLines {
                drawBearingLines(ctx, size: size, observer: observer, chartTop: chartTop)
            }
            return
        }
        var ctx = ctx
        ctx.clip(to: Path(CGRect(origin: .zero, size: size)))
        if layer == .compassLine {
            if pxPerKm > 0 {
                drawBearingLines(ctx, size: size, observer: observer, chartTop: chartTop, rotation: rotation)
            }
            return
        }
        if layer == .rings {
            guard pxPerKm > 0 else { return }
            drawRings(ctx, size: size, observer: observer, pxPerKm: pxPerKm, chartTop: chartTop, styles: styles,
                ticks: gridStyle == .ringTicks)
            if gridStyle == .bearingLines {
                drawBearingLabels(ctx, size: size, observer: observer, chartTop: chartTop, styles: styles)
            }
            return
        }
        if layer == .bearing {
            if pxPerKm > 0, let bearingHint, let here = observerLocation, let viewport = viewportLocation {
                let shift = PanGeometry.fanOffset(MapCenter(here.latitude, here.longitude),
                    viewport: MapCenter(viewport.latitude, viewport.longitude), origin: bearingHint.origin,
                    heading: headingDeg, scale: Double(pxPerKm))
                let apex = CGPoint(x: mapOrigin.x + CGFloat(shift.x), y: mapOrigin.y + CGFloat(shift.y))
                let radius = PanGeometry.fanRadius(distanceKm: bearingHint.distanceKm, pxPerKm: Double(pxPerKm))
                drawPanoramaBearing(ctx, aim: bearingHint.aim, apex: apex, radius: CGFloat(radius))
            }
            return
        }
        if layer == .peaks {
            if pxPerKm > 0 {
                var peakContext = ctx
                peakContext.clip(to: Path(CGRect(x: 0, y: groundTop, width: size.width, height: max(0, size.height - groundTop))))
                hitTargets.peaks = drawPeaks(peakContext, size: size, observer: observer, pxPerKm: pxPerKm, chartTop: chartTop, styles: styles)
            } else {
                hitTargets.peaks = []
            }
            return
        }
        if layer == .observer {
            if let summit {
                hitTargets.summit = drawSummit(ctx, center: observer, summit: summit, styles: styles, searched: searched, rotation: rotation)
                hitTargets.observer = nil
            } else {
                hitTargets.observerCenter = observer
                hitTargets.observerRotation = rotation
                hitTargets.observer = pointObserver
                    ? drawObserverPoint(ctx, center: observer, rotation: rotation)
                    : drawBinoculars(rotatedObserver(ctx, center: observer, rotation: rotation), center: observer)
                hitTargets.summit = nil
            }
            return
        }
        // 上部の青空と山並みは、地図の上に重ねる。手動位置モードで地図を動かしても、双眼鏡などがヘッダーに重ならない。
        drawHeaderScenery(ctx, width: size.width, ground: dialGround)
        if tapeHidden < 1 {
            // 目盛りはヘッダーの下に置き、手動位置モードではヘッダーの下端で切って、ヘッダーに重ねずに消す。
            // 方位の表示の文字は大きくできるので、目盛りの帯より長めに動かして隠しきる。
            var tapeContext = ctx
            tapeContext.clip(to: Path(CGRect(x: 0, y: headerHeight, width: size.width, height: max(0, size.height - headerHeight))))
            tapeContext.translateBy(x: 0, y: headerHeight - CGFloat(tapeHidden) * (chartTop - headerHeight) * 1.5)
            drawHeadingTape(tapeContext, size: size, tapeHeight: tapeHeight, headingDeg: headingDeg)
            drawHeadingReadout(tapeContext, size: size, tapeHeight: tapeHeight, headingDeg: headingDeg, altitudeM: altitudeM,
                               fontSize: styles.readout, panelOpacity: mapShown ? mapPanelOpacity : 0.5)
        }
    }

    /// 眺望で見ていた方角を山名の下に扇形で示す。
    private func drawPanoramaBearing(_ ctx: GraphicsContext, aim: PanoramaAim, apex: CGPoint, radius: CGFloat) {
        guard radius > 0 else { return }
        var fan = Path()
        fan.move(to: apex)
        let start = PanGeometry.fanStartDeg(aim, mapHeading: headingDeg)
        fan.addArc(center: apex, radius: radius, startAngle: .degrees(start),
                   endAngle: .degrees(start + aim.fovDeg), clockwise: false)
        fan.closeSubpath()
        let tint = Color(hex: 0xF28C00)
        let gradient = Gradient(stops: [
            .init(color: tint.opacity(0.4), location: 0),
            .init(color: tint.opacity(0.26), location: 0.55),
            .init(color: tint.opacity(0), location: 1),
        ])
        ctx.fill(fan, with: .radialGradient(gradient, center: apex, startRadius: 0, endRadius: radius))
    }

    private func rotatedObserver(_ ctx: GraphicsContext, center: CGPoint, rotation: Double) -> GraphicsContext {
        var rotated = ctx
        rotated.translateBy(x: center.x, y: center.y)
        rotated.rotate(by: .degrees(rotation))
        rotated.translateBy(x: -center.x, y: -center.y)
        return rotated
    }

    private func imageHeading(_ layer: SurfaceLayerImage, _ location: GeoPoint) -> Double {
        let viewport = MapCenter(location.latitude, location.longitude)
        return PanGeometry.imageHeading(observerLocation.map { MapCenter($0.latitude, $0.longitude) } ?? viewport,
            viewport: viewport, imageCenter: layer.frame.projectionCenter, heading: headingDeg)
    }

    /// 地表の画像を地面に貼る。画像は北が上なので、表示の中心(`origin`。画面の基準の位置 `location`)が画像のどこにあたるかを、
    /// 画像の中心からの距離と方位で求めて原点に合わせ、地図の向きの分だけ回す。
    /// 山は現在地からの距離と方位で置くので、画像の中心を現在地からの距離と方位で置くと、中心から離れるほど画面の中央で山と
    /// ずれ、作り直した瞬間にずれが戻って画像が跳ぶ。画面の中央に合わせれば、ずれが出るのは画面の端だけになる。
    private func drawSurface(_ ctx: GraphicsContext, surface: SurfaceLayers, origin: CGPoint, pxPerKm: CGFloat, location: GeoPoint) {
        func bounds(_ layer: SurfaceLayerImage) -> CGRect {
            let frame = layer.frame
            let center = frame.projectionCenter
            let distanceKm = GeoMath.distanceKm(center.latitude, center.longitude, location.latitude, location.longitude)
            let bearingDeg = GeoMath.bearingDeg(center.latitude, center.longitude, location.latitude, location.longitude)
            let o = DialGeometry.project(distanceKm: distanceKm, bearingDeg: bearingDeg, headingDeg: 0)
            let half = CGFloat(frame.radiusKm) * pxPerKm
            return CGRect(x: -CGFloat(o.x) * pxPerKm - half, y: CGFloat(o.y) * pxPerKm - half, width: half * 2, height: half * 2)
        }

        var ctx = ctx
        ctx.translateBy(x: origin.x, y: origin.y)
        if let underlay = surface.underlay, let image = underlay.image {
            var background = ctx
            background.rotate(by: .degrees(-imageHeading(underlay, location)))
            background.draw(image, in: bounds(underlay))
        }
        func drawMap(_ layer: SurfaceLayerImage, in ctx: GraphicsContext, skip: Set<SurfaceTile> = []) {
            guard let tiles = layer.drawTiles ?? layer.tiles else { return }
            var ctx = ctx
            let rect = bounds(layer)
            ctx.rotate(by: .degrees(-imageHeading(layer, location)))
            ctx.translateBy(x: rect.midX, y: rect.midY)
            ctx.scaleBy(x: pxPerKm, y: pxPerKm)
            // CGContext には上の変換が反映されないため、表示範囲はここで地図座標（km）で取得する。
            let visible = ctx.clipBoundingRect
            let scale = Double(pxPerKm * ctx.environment.displayScale)
            // 隣り合う辺の頂点をそろえ、拡縮中もタイルの間に隙間を作らない。
            let step = tiles.lazy.map { $0.mesh.drawingStep(pixelsPerKm: scale) }.min() ?? 1
            ctx.withCGContext { canvas in
                canvas.setShouldAntialias(false)
                canvas.interpolationQuality = .low
                for tile in tiles where !skip.contains(tile.mesh.tile) {
                    drawTile(tile, step: step, on: canvas, visible: visible)
                }
            }
        }
        if let layer = surface.detail ?? surface.preview, layer.tiles != nil {
            drawMap(layer, in: ctx, skip: Set(surface.screenMap?.drawTiles?.map { $0.mesh.tile } ?? []))
            // 移動で地図の中心が変わるため、高精細タイルは作成時の原点から投影する。
            if let screenMap = surface.screenMap { drawMap(screenMap, in: ctx) }
            return
        }
        // 新しい画像から描き、描いた範囲は次の画像と下地から除いて半透明の色が重なるのを防ぐ。
        let viewport = MapCenter(location.latitude, location.longitude)
        let observer = observerLocation.map { MapCenter($0.latitude, $0.longitude) } ?? viewport
        for screen in surface.screens {
            guard let detail = surface.detail, detail.image == nil || screen.canDrawOver(detail.frame) else { continue }
            let view = screen.view
            let scale = pxPerKm / CGFloat(view.pixelsPerKm)
            let pixel = screen.pixelAt(viewport)
            let area = CGRect(x: -CGFloat(pixel.x) * scale, y: -CGFloat(pixel.y) * scale,
                              width: CGFloat(view.width) * scale, height: CGFloat(view.height) * scale)
            let angle = view.heading - PanGeometry.imageHeading(observer, viewport: viewport,
                                                                 imageCenter: screen.origin, heading: headingDeg)
            ctx.rotate(by: .degrees(angle))
            ctx.draw(screen.image, in: area)
            ctx.clip(to: Path(area), options: .inverse)
            ctx.rotate(by: .degrees(-angle))
        }
        var backdrop = surface.preview
        if let wider = surface.wider {
            let clip = ctx.clipBoundingRect
            let reach = hypot(max(abs(clip.minX), abs(clip.maxX)), max(abs(clip.minY), abs(clip.maxY))) / pxPerKm
            if SurfaceRaster.useWiderPreview(backdrop?.frame, wider: wider.frame,
                                           lat: location.latitude, lon: location.longitude, reachKm: Double(reach)) {
                backdrop = wider
            }
        }
        let angle = surface.detail.map { imageHeading($0, location) } ?? headingDeg
        ctx.rotate(by: .degrees(-angle))
        let rect = surface.detail.map(bounds)
        var background = ctx
        // 森林や水域の半透明の色を二重に重ねない。通信で欠けた部分には広域画像を残す。
        if let rect, surface.detail?.image != nil, surface.detail?.complete == true {
            background.clip(to: Path(rect), options: .inverse)
        }
        if let preview = backdrop, let image = preview.image {
            background.rotate(by: .degrees(angle - imageHeading(preview, location)))
            background.draw(image, in: bounds(preview))
        }
        guard let detail = surface.detail, let rect else { return }
        if let image = detail.image { ctx.draw(image, in: rect) }
    }

    /// 格子の各区画を三角形に分け、元のタイルの該当部分を地図の座標へ写す。
    private func drawTile(_ tile: MapTile, step: Int, on canvas: CGContext, visible: CGRect) {
        let n = tile.mesh.divisions / step
        let row = (tile.mesh.divisions + 1) * step
        let vertices = tile.mesh.vertices
        func point(_ i: Int) -> CGPoint {
            CGPoint(x: vertices[i].x, y: vertices[i].y)
        }
        func triangle(_ origin: CGPoint, _ right: CGPoint, _ down: CGPoint, _ x: Int, _ y: Int, reversed: Bool) {
            canvas.saveGState()
            canvas.beginPath()
            canvas.move(to: origin)
            canvas.addLine(to: right)
            canvas.addLine(to: down)
            canvas.closePath()
            canvas.clip()
            // 右下側は頂点の順と画像をともに 180 度回し、対角線を共有する。
            canvas.concatenate(CGAffineTransform(a: right.x - origin.x, b: right.y - origin.y,
                                                 c: down.x - origin.x, d: down.y - origin.y,
                                                 tx: origin.x, ty: origin.y))
            if reversed {
                canvas.translateBy(x: 1, y: 1)
                canvas.scaleBy(x: -1, y: -1)
            }
            canvas.translateBy(x: -CGFloat(x), y: CGFloat(n - y))
            canvas.scaleBy(x: 1, y: -1)
            // 三角形の位置は固定し、余白は境界の補間だけに使う。
            let inset = CGFloat(n) / CGFloat(OnlineSurface.tilePixels)
            canvas.draw(tile.image, in: CGRect(x: 0, y: 0, width: n, height: n).insetBy(dx: -inset, dy: -inset))
            canvas.restoreGState()
        }
        for y in 0..<n {
            for x in 0..<n {
                let i = y * row + x * step
                let a = point(i), b = point(i + step), c = point(i + row), d = point(i + row + step)
                if max(a.x, b.x, c.x, d.x) < visible.minX || min(a.x, b.x, c.x, d.x) > visible.maxX ||
                    max(a.y, b.y, c.y, d.y) < visible.minY || min(a.y, b.y, c.y, d.y) > visible.maxY { continue }
                triangle(a, b, c, x, y, reversed: false)
                triangle(d, c, b, x, y, reversed: true)
            }
        }
    }

    /// 距離の円の間を、現在地に近いほど濃い淡い色で塗り分ける(groundBands)。遠い帯から順に重ねる。
    private func drawGroundBands(_ ctx: GraphicsContext, observer: CGPoint, pxPerKm: CGFloat) {
        let step = CGFloat(DialGeometry.ringStepKm(rangeKm))
        for i in groundBands.indices.reversed() {
            let radius = step * CGFloat(i + 1) * pxPerKm
            ctx.fill(Path(ellipseIn: CGRect(x: observer.x - radius, y: observer.y - radius, width: radius * 2, height: radius * 2)),
                with: .color(groundBands[i]))
        }
    }

    /// 距離の円と距離の数字。[ticks] なら目盛りリングにして、円の内側に方位の刻みと角度の数字を入れる。
    private func drawRings(_ ctx: GraphicsContext, size: CGSize, observer: CGPoint, pxPerKm: CGFloat, chartTop: CGFloat, styles: TextStyles,
        ticks: Bool) {
        let step = CGFloat(DialGeometry.ringStepKm(rangeKm))
        let farthest = hypot(max(abs(observer.x), abs(size.width - observer.x)),
            max(abs(chartTop - observer.y), abs(size.height - observer.y)))
        let nearest = hypot(max(0, max(-observer.x, observer.x - size.width)),
            max(0, max(chartTop - observer.y, observer.y - size.height)))
        var ctx = ctx
        ctx.clip(to: Path(CGRect(x: 0, y: chartTop, width: size.width, height: max(0, size.height - originBottom - chartTop))))
        var i = max(1, Int(nearest / (step * pxPerKm)))
        var rings: [(CGFloat, MeasuredText)] = []
        while step * CGFloat(i) * pxPerKm <= farthest {
            let km = step * CGFloat(i)
            let radius = km * pxPerKm
            let circle = Path(ellipseIn: CGRect(x: observer.x - radius, y: observer.y - radius, width: radius * 2, height: radius * 2))
            ctx.stroke(circle, with: .color(ringLine), lineWidth: 1.5)
            let label = measuredText(ctx, DialGeometry.ringLabel(Double(km)), size: styles.ringLabel, color: tapeSubtle)
            rings.append((radius, label))
            i += 1
        }
        if ticks {
            for (radius, _) in rings { drawRingTicks(ctx, observer: observer, radius: radius) }
        }
        func placements(_ angle: Double) -> [(MeasuredText, CGRect)] {
            var labels: [(MeasuredText, CGRect)] = []
            for (radius, label) in rings {
            if let anchor = RingLabelGeometry.place(cx: Double(observer.x), cy: Double(observer.y), radius: Double(radius),
                left: 0, top: Double(chartTop), right: Double(size.width), bottom: Double(size.height - originBottom),
                width: Double(label.size.width + 12), height: Double(label.size.height + 6), angle: angle) {
                let box = CGRect(x: CGFloat(anchor.x) - label.size.width / 2 - 6,
                    y: CGFloat(anchor.y) - label.size.height / 2 - 3, width: label.size.width + 12, height: label.size.height + 6)
                if !labels.contains(where: { $0.1.intersects(box) }) { labels.append((label, box)) }
            }
            }
            return labels
        }
        let angle = headingUp ? -Double.pi / 2 : RingLabelGeometry.direction(cx: Double(observer.x), cy: Double(observer.y),
            left: 0, top: Double(chartTop), right: Double(size.width), bottom: Double(size.height - originBottom),
            previousAngle: RingLabelGeometry.rotatedAngle(hitTargets.ringLabelAngle,
                previousHeading: hitTargets.ringLabelHeading, heading: headingDeg), visibleCount: { placements($0).count })
        hitTargets.ringLabelAngle = angle
        hitTargets.ringLabelHeading = headingDeg
        for (label, box) in placements(angle) {
            // 距離の数字は白い札に載せ、円や帯と重なっても読めるようにする。
            ctx.fill(Path(roundedRect: box, cornerRadius: box.height / 2), with: .color(.white.opacity(0.9)))
            ctx.draw(label.text, at: CGPoint(x: box.minX + 6, y: box.minY + 3), anchor: .topLeading)
        }
        // 角度の数字は 30° ごとに、数字がいちばん多く画面に入る円の内側に置く。距離の数字と重なる向きと、画面に入らない数字は省く。
        if ticks {
            let margin = 10.0
            let bottom = Double(size.height - originBottom)
            let bearings = stride(from: 0, to: 360, by: 30).filter {
                abs(Heading.delta(angle * 180 / .pi, screenAngle(Double($0)) * 180 / .pi)) >= 12
            }
            let radii = rings.map { Double($0.0) - 20 }.filter { $0 > 0 }
            if let index = RingLabelGeometry.tickRingIndex(cx: Double(observer.x), cy: Double(observer.y), radii: radii,
                angles: bearings.map { screenAngle(Double($0)) }, left: 0, top: Double(chartTop), right: Double(size.width),
                bottom: bottom, margin: margin) {
                for bearing in bearings {
                    let a = screenAngle(Double(bearing))
                    let x = Double(observer.x) + radii[index] * cos(a)
                    let y = Double(observer.y) + radii[index] * sin(a)
                    guard RingLabelGeometry.inside(x: x, y: y, left: 0, top: Double(chartTop), right: Double(size.width),
                        bottom: bottom, margin: margin) else { continue }
                    let label = bearing == 0
                        ? measuredText(ctx, directionName(0), size: styles.ringLabel, color: northRed)
                        : measuredText(ctx, "\(bearing)", size: styles.tickLabel, color: ringTick)
                    ctx.draw(label.text, at: CGPoint(x: x, y: y))
                }
            }
        }
    }

    /// 方位 [bearingDeg] へ向かう線の画面上の角度(ラジアン、右が 0 で下回り)。
    private func screenAngle(_ bearingDeg: Double) -> Double {
        Heading.delta(headingDeg, bearingDeg) * .pi / 180 - .pi / 2
    }

    /// 目盛りリング。円の内側に 10° ごとの刻みを入れ、30° ごとは長くする。北の刻みは赤。
    private func drawRingTicks(_ ctx: GraphicsContext, observer: CGPoint, radius: CGFloat) {
        for bearing in stride(from: 0, to: 360, by: 10) {
            let major = bearing % 30 == 0
            let length: CGFloat = major ? 9 : 5
            guard radius > length else { continue }
            let a = screenAngle(Double(bearing))
            let dx = CGFloat(cos(a)), dy = CGFloat(sin(a))
            ctx.stroke(line(CGPoint(x: observer.x + dx * radius, y: observer.y + dy * radius),
                    CGPoint(x: observer.x + dx * (radius - length), y: observer.y + dy * (radius - length))),
                with: .color(bearing == 0 ? northRed : ringTick), lineWidth: major ? 1.8 : 1.2)
        }
    }

    /// 方位線。現在地から 45° ごとに細い破線を引く。方位名は drawBearingLabels で円の上に添える。
    /// あわせて、端末を向けている方向へ青い破線を引く。手動位置モードで地図を回していても、双眼鏡と同じ向きを指す。
    private func drawBearingLines(_ ctx: GraphicsContext, size: CGSize, observer: CGPoint, chartTop: CGFloat, rotation: Double? = nil) {
        var ctx = ctx
        let bottom = size.height - originBottom
        ctx.clip(to: Path(CGRect(x: 0, y: chartTop, width: size.width, height: max(0, bottom - chartTop))))
        // 双眼鏡(またはポイント)の白い丸の外から引く。
        let start: CGFloat = pointObserver ? observerPointRadius + 3 : 26
        let reach = hypot(size.width, size.height) * 2
        func ray(_ a: Double) -> Path {
            let dx = CGFloat(cos(a)), dy = CGFloat(sin(a))
            return line(CGPoint(x: observer.x + dx * start, y: observer.y + dy * start),
                CGPoint(x: observer.x + dx * reach, y: observer.y + dy * reach))
        }
        if let rotation {
            let forward = rotation * .pi / 180 - .pi / 2
            ctx.stroke(ray(forward), with: .color(headingLine), style: StrokeStyle(lineWidth: 2.5, lineCap: .round, dash: [9, 6]))
        } else {
            for bearing in bearingLineDegs {
                ctx.stroke(ray(screenAngle(bearing)), with: .color(bearingLine), style: StrokeStyle(lineWidth: 1.2, dash: [6, 5]))
            }
        }
    }

    /// 方位線の方位名。線が画面の縁に届くところに白い札で添える(北だけ赤)。
    private func drawBearingLabels(_ ctx: GraphicsContext, size: CGSize, observer: CGPoint, chartTop: CGFloat, styles: TextStyles) {
        var ctx = ctx
        let bottom = size.height - originBottom
        ctx.clip(to: Path(CGRect(x: 0, y: chartTop, width: size.width, height: max(0, bottom - chartTop))))
        for bearing in bearingLineDegs {
            let a = screenAngle(bearing)
            let label = measuredText(ctx, directionName(bearing), size: styles.ringLabel, color: bearing == 0 ? northRed : tapeSubtle)
            let width = label.size.width + 12, height = label.size.height + 6
            guard let anchor = RingLabelGeometry.edge(cx: Double(observer.x), cy: Double(observer.y), left: 0, top: Double(chartTop),
                right: Double(size.width), bottom: Double(bottom), width: Double(width), height: Double(height), angle: a, minDistance: 60)
            else { continue }
            let box = CGRect(x: CGFloat(anchor.x) - width / 2, y: CGFloat(anchor.y) - height / 2, width: width, height: height)
            ctx.fill(Path(roundedRect: box, cornerRadius: height / 2), with: .color(.white.opacity(0.9)))
            ctx.draw(label.text, at: CGPoint(x: box.minX + 6, y: box.minY + 3), anchor: .topLeading)
        }
    }

    /// 方位盤に山を描く。表示の優先度は、現在地から見上げる角度(仰角、[displayScore])に、モードごとに次の値を上乗せして決める。
    ///
    /// ヘディングアップ(端末を向けた方向が上):
    /// - 正面に近い山ほど優先する。正面で +1°、視野の扇の端(左右 30°)で 0([PeakLayout.forwardBonus])。
    /// - 表示範囲を広げるほど高い山を優先する。表示範囲 20km から 60km にかけて、標高 1000m あたり 0° から 2° まで増やす
    ///   ([PeakLayout.heightBonus])。遠くまで表示しているときは、近くの低い山より遠くの高い山の名前を知りたいことが多いため。
    /// - 視野の扇の中の山は、山名を出さない山もアイコンだけで描く。扇の端の 8° では、外へ行くほど薄くする。
    ///
    /// 手動位置モード(地図を指で動かす):
    /// - 仰角だけで決める(向きと表示範囲による上乗せはしない)。
    /// - 画面の中央の円(直径は画面の幅)の中の山は、山名を出さない山もアイコンだけで描く。円の縁では、外へ行くほど薄くする。
    ///
    /// どちらのモードでも:
    /// - 前回描いた山は少し優先する([PeakLayout.keptBonusDeg])。
    /// - 手動位置モードでは画面内の代表をすべて出し、それ以外では山名を [maxPeaks] 件まで出す。重なる山は山名を省き、代表の山の「ほか 3 山」にまとめる。
    ///   すぐそばの山どうし([PeakLayout.neighborKm] 以内)は、優先度によらず標高の高い山を代表にする。
    /// - 山名を出さない山のアイコンは、優先度が低いほど薄くする。山名にかかるアイコンは一番薄くする。
    /// - 山名とアイコンの濃さは時間をかけて変え、向きを変えたときに急に出たり消えたりしないようにする。
    private func drawPeaks(_ ctx: GraphicsContext, size: CGSize, observer: CGPoint, pxPerKm: CGFloat, chartTop: CGFloat, styles: TextStyles) -> [PlacedPeak] {
        let gap: CGFloat = 2
        let chartBottom = size.height - originBottom

        // 山は、画面より一回り大きい、画面の周りの円から集める。地図を少し動かしたり向きを少し変えたりしただけでは集め直さない。
        // 縮尺の基準線より先も地図は見えている。手動位置モードでは双眼鏡の下も含める。
        let mapTop = CGFloat(DialGeometry.headerHeight + DialGeometry.tapeHeight)
        let mapBottom = headingUp ? chartBottom : size.height
        let view = ScreenBox(left: 0, top: Double(mapTop), right: Double(size.width), bottom: Double(mapBottom))
        func visibleIcon(_ m: NearbyMountain, _ p: CGPoint) -> Bool {
            let icon = PeakIcon.of(m.mountain.elevationClass)
            return PeakLayout.iconIntersects(view, x: Double(p.x), y: Double(p.y),
                halfWidth: Double(icon.halfWidth), height: Double(icon.height))
        }
        let panStep = DialGeometry.panLayoutStepDp(rangeKm)
        // 画面の中央の位置(現在地からの距離と方角)。画面の中央を軸に回しても変わらない。
        let center = CGPoint(x: size.width / 2 - observer.x, y: (chartTop + chartBottom) / 2 - observer.y)
        let centerKm = Double(hypot(center.x, center.y) / pxPerKm)
        let centerBearingDeg = Heading.normalize(headingDeg + atan2(Double(center.x), Double(-center.y)) * 180 / .pi)

        // ヘディングアップでは、正面に近い山を優先する(向けた先の山が、横の山に押し出されにくくする)。
        let forwardHeading: Double? = headingUp ? headingDeg : nil
        // ヘディングアップでは、表示範囲を広げるほど高い山を優先する(遠くの高い山の名前を知りたいことが多いため)。
        let headingUpRangeKm: Double? = headingUp ? Double((chartBottom - chartTop) / pxPerKm) : nil
        func score(_ m: NearbyMountain) -> Double {
            m.displayScore(observerAltitudeM: altitudeM)
                + (headingUpRangeKm.map { PeakLayout.heightBonus(elevationM: m.mountain.elevationM, rangeKm: $0) } ?? 0)
        }
        func scoreAlpha(_ m: NearbyMountain, _ overlap: PeakLayout.IconOverlap = .none) -> Double {
            PeakLayout.iconAlpha(score(m), overlap)
        }

        // 拡縮中も次の配置ができるまでは前の全範囲の配置を保つ。
        let source = groupSource(height: size.height)
        let wideGroups: PeakLayout.WideGroups?
        if !headingUp, let source, let neighborhood,
           source.fontSize == neighborhood.input.fontSize,
           peakSelection.groups != nil || source == neighborhood.input {
            wideGroups = neighborhood.groups
        } else {
            wideGroups = nil
        }
        // 手動に切り替えた直後は、全範囲の配置が届くまで直前の山だけを回す。
        if headingUp || wideGroups != nil || self.mountains.isEmpty {
            peakSelection.lastHeading = wideHeading ? headingWorker.layout : nil
        }
        let headingLayout = peakSelection.lastHeading
        if !headingUp && wideGroups == nil && headingLayout == nil { return [] }
        if wideHeading && headingLayout == nil { return [] }
        let labelsById = headingLayout?.representatives ?? wideGroups?.representatives
        if let headingLayout { peakSelection.selectedIcons = headingLayout.icons }
        let margin = wideGroups == nil ? 0 : CGFloat(panStep)
        let labels = wideGroups?.mapLabels
        let countSize = labels == nil ? CGSize.zero : measuredText(ctx, othersText(self.mountains.count), size: styles.others, color: tapeSubtle).size
        let halfWidth = max(labels?.maxLabelHalfWidth ?? 0, Double(countSize.width / 2 + 4))
        let labelHeight = (labels?.maxLabelBottom ?? 0) + Double(countSize.height)
        let labelView = PeakLayout.labelBounds(view, halfWidth: halfWidth, height: labelHeight)
        let preparedView = PeakLayout.panBounds(ScreenBox(left: labelView.left, top: labelView.top,
            right: labelView.right, bottom: view.bottom + Double(PeakIcon.maxHeight)), step: Double(margin))
        func visibleLabel(_ m: NearbyMountain, _ p: CGPoint, _ bounds: ScreenBox) -> Bool {
            guard let wideGroups, Double(p.x) > bounds.left, Double(p.x) < bounds.right,
                  Double(p.y) > bounds.top, Double(p.y) < bounds.bottom else { return false }
            return wideGroups.representatives[m.mountain.id] != nil
        }
        let extra = max(chartTop - CGFloat(labelView.top), mapBottom - chartBottom + PeakIcon.maxHeight)
        let halfDiagonal = hypot(size.width / 2 + max(CGFloat(halfWidth), PeakIcon.maxHalfWidth), (chartBottom - chartTop) / 2 + extra)
        let mountains = headingLayout?.ordered ?? wideGroups?.drawing ?? self.mountains
        let labelLimit = headingUp ? maxPeaks : Int.max
        let key = PeakSelection.Key(mountains: mountains, pxPerKm: pxPerKm, observerAltitudeM: altitudeM,
            textScale: textScale, maxPeaks: labelLimit, width: size.width, chartHeight: chartBottom - chartTop,
            headingUp: headingUp, groupScale: wideGroups == nil ? nil : neighborhood?.input.scale)
        let selection = peakSelection
        let changed = selection.key != key
        let newMountains = selection.key?.mountains != mountains
        let moved = PeakLayout.planeDistanceKm(centerKm, centerBearingDeg, selection.centerKm, selection.centerBearingDeg)
        if let radius = PeakLayout.searchRadius(required: Double((halfDiagonal + margin) / pxPerKm),
            padding: Double(reachStep / pxPerKm), previous: newMountains ? 0 : selection.radiusKm, moved: moved) {
            let narrow = !newMountains && moved + radius <= selection.radiusKm
            selection.centerKm = centerKm
            selection.centerBearingDeg = centerBearingDeg
            selection.radiusKm = radius
            if newMountains {
                selection.north = wideGroups?.drawingNorth ?? mountains.map {
                    DialGeometry.project(distanceKm: $0.distanceKm, bearingDeg: $0.bearingDeg, headingDeg: 0)
                }
            }
            let origin = DialGeometry.project(distanceKm: centerKm, bearingDeg: centerBearingDeg, headingDeg: 0)
            let radiusSquared = radius * radius
            let north = selection.north
            func inside(_ i: Int) -> Bool {
                let dx = north[i].x - origin.x
                let dy = north[i].y - origin.y
                return dx * dx + dy * dy <= radiusSquared
            }
            // 拡大後の円が前の円に収まれば、前の候補だけを調べればよい。
            if narrow {
                selection.around.removeAll { !inside($0) }
            } else {
                selection.around.removeAll(keepingCapacity: true)
                for i in north.indices where inside(i) { selection.around.append(i) }
            }
        }
        drawingCache.prepare(size: styles.label, environment: ctx.environment)
        selection.key = key

        // 全範囲の配置を計算中でも、手動位置モードでは山名の件数で切らない。
        let now = CACurrentMediaTime()
        let preview = wideGroups?.shrinking(source?.scale ?? 0) == true
        let canPan = !headingUp && fling.zoomPull.scale == 1 && !preview
        let shift = selection.pan.shift(PlanOffset(x: Double(observer.x), y: Double(observer.y)), time: now, limit: panStep,
            canReuse: canPan && !changed && selection.hasPanPeaks && selection.groups != nil, heading: headingDeg, view: labelView)
        var screenCount = 0
        var prepared: [PlacedPeak] = []
        let forward = DialGeometry.project(distanceKm: 1, bearingDeg: headingDeg, headingDeg: 0)
        let visible: [PlacedPeak]
        if let shift {
            // 山名を描いた山と、半透明のアイコンを描いた山だけを動かす。タップの範囲も一緒に移す。
            visible = selection.panPeaks.compactMap { peak in
                let shift = selection.pan.displacement(shift, x: Double(peak.position.x), y: Double(peak.position.y))
                let p = CGPoint(x: peak.position.x + CGFloat(shift.x), y: peak.position.y + CGFloat(shift.y))
                guard visibleIcon(peak.mountain, p) || visibleLabel(peak.mountain, p, labelView) else { return nil }
                let b = peak.box
                let box = ScreenBox(left: b.left + shift.x, top: b.top + shift.y, right: b.right + shift.x, bottom: b.bottom + shift.y)
                return PlacedPeak(mountain: peak.mountain, position: p, box: box, label: peak.label)
            }
        } else {
            let spacing = wideGroups == nil ? nil : PeakIconSpacing(rangeKm: rangeKm, width: Double(size.width),
                height: Double(size.height), forward: forward)
            var representatives: [NearbyMountain] = []
            var coordinates: [CGPoint] = []
            var positions: [String: CGPoint] = [:]
            var onScreen: [NearbyMountain] = []
            var entering: [NearbyMountain] = []
            for i in selection.around {
                let m = mountains[i]
                let o = selection.north[i].rotatedTo(forward)
                let p = CGPoint(x: observer.x + CGFloat(o.x) * pxPerKm, y: observer.y - CGFloat(o.y) * pxPerKm)
                guard visibleIcon(m, p) || visibleLabel(m, p, labelView) else {
                    if canPan, visibleLabel(m, p, preparedView) {
                        entering.append(m)
                        positions[m.mountain.id] = p
                    }
                    continue
                }
                if spacing != nil { coordinates.append(p) }
                onScreen.append(m)
                if spacing == nil || wideGroups?.representatives[m.mountain.id] != nil {
                    positions[m.mountain.id] = p
                    if spacing != nil { representatives.append(m) }
                }
            }
            screenCount = onScreen.count
            let candidates: [NearbyMountain]
            if headingLayout != nil {
                candidates = onScreen
            } else if let wideGroups, let spacing {
                // 縮小中の重なり判定は代表だけで行う。省いた代表をアイコンとして復活させない。
                let kept = wideGroups.duringZoom(representatives, current: source?.scale ?? 0)
                screenCount -= representatives.count - kept.count
                let labels = Set(kept.map { $0.mountain.id })
                for m in kept {
                    guard let p = positions[m.mountain.id] else { continue }
                    spacing.reserve(x: Double(p.x), y: Double(p.y))
                }
                for (i, m) in onScreen.enumerated() {
                    let id = m.mountain.id
                    guard m.mountain.elevationM != nil, positions[id] == nil, selection.labelAlpha[id] == nil else { continue }
                    let p = coordinates[i]
                    spacing.offer(id: id, x: Double(p.x), y: Double(p.y))
                }
                selection.selectedIcons = spacing.select(limit: PeakIconSpacing.iconLimit(rangeKm), previous: selection.selectedIcons)
                candidates = onScreen.enumerated().compactMap { i, m in
                    let id = m.mountain.id
                    if positions[id] != nil { return labels.contains(id) ? m : nil }
                    guard selection.selectedIcons.contains(id) || selection.labelAlpha[id] != nil || selection.iconAlpha[id] != nil
                        else { return nil }
                    positions[id] = coordinates[i]
                    return m
                }
            } else if let wideGroups, let source {
                candidates = wideGroups.duringZoom(onScreen, current: source.scale)
            } else {
                candidates = PeakLayout.priorityOrder(onScreen, observerAltitudeM: altitudeM, keptIds: selection.drawnIds,
                    headingDeg: forwardHeading, rangeKm: headingUpRangeKm)
            }
            func place(_ m: NearbyMountain) -> PlacedPeak {
                let id = m.mountain.id
                let p = positions[id] ?? .zero
                // 代表以外のアイコンは山名の計測を省く。
                if let labelsById, labelsById[id] == nil, headingLayout == nil || selection.labelAlpha[id] == nil {
                    let box = ScreenBox(left: Double(p.x), top: Double(p.y), right: Double(p.x), bottom: Double(p.y))
                    return PlacedPeak(mountain: m, position: p, box: box)
                }
                // 山名の大きさは山ごとに一度だけ測る(画面に入る山が多いと、毎回測ると重い)。
                let measured: (text: MeasuredText, box: ScreenBox)
                let icon = PeakIcon.of(m.mountain.elevationClass)
                let name = m.mountain.name as NSString
                if let cached = drawingCache.labels.object(forKey: name), cached.icon == icon {
                    measured = cached.measured
                } else {
                    let label = measuredText(ctx, m.mountain.name, size: styles.label, color: tapeInk)
                    let labelHalf = label.size.width / 2 + labelPadX
                    measured = (label, ScreenBox(
                        left: Double(min(-icon.halfWidth, -labelHalf)),
                        top: Double(-icon.height),
                        right: Double(max(icon.halfWidth, labelHalf)),
                        bottom: Double(gap + label.size.height + labelPadY * 2)
                    ))
                    drawingCache.labels.setObject(DialDrawingCache.Label(icon: icon, measured: measured), forKey: name)
                }
                let rel = measured.box
                return PlacedPeak(mountain: m, position: p, box: ScreenBox(
                    left: Double(p.x) + rel.left, top: Double(p.y) + rel.top,
                    right: Double(p.x) + rel.right, bottom: Double(p.y) + rel.bottom), label: measured.text)
            }
            if canPan && screenCount >= 300 { prepared = entering.map(place) }
            visible = candidates.map(place)
        }
        let visibleById = Dictionary(visible.map { ($0.mountain.mountain.id, $0) }, uniquingKeysWith: { a, _ in a })
        let previous = fling.zoomPull.scale < 1 ? selection.groups : nil
        let groups: [PeakGroup<PlacedPeak>]
        if let labelsById {
            // 平行移動中も、枠外に準備した代表が入ったフレームから山名を出す。
            groups = visible.compactMap { peak in
                guard labelsById[peak.mountain.mountain.id] != nil else { return nil }
                return PeakGroup(peak: peak, members: [])
            }
            selection.drawnIds = Set(groups.map { $0.peak.mountain.mountain.id })
            selection.groups = groups
        } else if let shiftGroups = selection.groups, shift != nil {
            groups = shiftGroups.compactMap { group in
                guard let peak = visibleById[group.peak.mountain.mountain.id] else { return nil }
                return PeakGroup(peak: peak, members: group.members)
            }
        } else if let previous {
            groups = PeakLayout.followGroups(previous, current: visibleById) { $0.mountain.mountain.id }
        } else {
            groups = PeakLayout.placeVisible(
                visible,
                limit: labelLimit,
                box: { $0.box },
                drawnBefore: { selection.drawnIds.contains($0.mountain.mountain.id) },
                neighbors: { PeakLayout.areNeighbors($0.mountain, $1.mountain) },
                elevationM: { $0.mountain.mountain.elevationM },
                margin: newPeakMargin,
                tagCount: { $0.mountain.mountain.tagCount },
                mountain: { $0.mountain.mountain }
            )
            selection.drawnIds = Set(groups.map { $0.peak.mountain.mountain.id })
            selection.groups = groups
        }

        // 山名は、出すときも外すときも [labelFadeSeconds] かけて濃さを変える。外した山名は、薄くなりきるまでその場に描く。
        let dt = (!selection.fading || selection.lastTime == 0) ? 1.0 / 60 : min(max(now - selection.lastTime, 0), 0.1)
        selection.lastTime = now
        let fadeStep = wideGroups == nil ? dt / labelFadeSeconds : 1
        for id in selection.drawnIds { selection.labelAlpha[id] = min(1, (selection.labelAlpha[id] ?? 0) + fadeStep) }
        var fadingOut: [(peak: PlacedPeak, alpha: Double)] = []
        for (id, value) in selection.labelAlpha where !selection.drawnIds.contains(id) {
            let alpha = value - fadeStep
            if let peak = visibleById[id], alpha > 0 {
                selection.labelAlpha[id] = alpha
                fadingOut.append((peak, alpha))
            } else {
                selection.labelAlpha[id] = nil
            }
        }
        let fadingOutIds = Set(fadingOut.map { $0.peak.mountain.mountain.id })

        // 代表の山の山名と「ほか 3 山」の場所を先に決め、アイコンだけの山はそこを避けて描く。
        func labelBox(_ peak: PlacedPeak) -> ScreenBox {
            let p = peak.position
            let size = peak.label?.size ?? .zero
            let half = Double(size.width / 2 + labelPadX)
            return ScreenBox(left: Double(p.x) - half, top: Double(p.y + gap), right: Double(p.x) + half,
                bottom: Double(p.y + gap + size.height + labelPadY * 2))
        }
        let labelBoxes = groups.map { labelBox($0.peak) }
        let othersLabels: [(text: MeasuredText, box: ScreenBox)?] = groups.indices.map { i -> (text: MeasuredText, box: ScreenBox)? in
            let group = groups[i]
            let count = headingLayout?.members[group.peak.mountain.mountain.id]?.count
                ?? wideGroups?.otherCount(group.peak.mountain.mountain.id) ?? group.members.count
            guard count > 0 else { return nil }
            let peak = group.peak
            let others = measuredText(ctx, othersText(count), size: styles.others, color: tapeSubtle)
            let top = labelBoxes[i].bottom
            let half = Double(others.size.width / 2)
            let x = Double(peak.position.x)
            let below = ScreenBox(left: min(peak.box.left, x - half), top: top, right: max(peak.box.right, x + half), bottom: top + Double(others.size.height))
            return (text: others, box: below)
        }
        let countBoxes = othersLabels.compactMap { $0?.box }

        // 山名を出さない山のアイコンを描く。描くのは次の 2 つ。標高が不明な山は描かない(一覧には残る)。
        // - まとめた山(「ほか 3 山」に数えた山)。押すと、まとめた山の一覧を開く。
        // - 視界の正面(手動位置モードでは画面の中央)の山。山の多い方角から少ない方角へ向けたときに、
        //   山が急に現れたように見えないようにする。範囲の縁では、外へ行くほど薄くする。
        // 山名と重なるアイコンだけを一番薄くする。山名と件数のどちらに重なっても、タップは代表の山を優先する。
        // 濃さは [iconFadeSeconds] かけて変え、まとめた山でなくなった山や範囲を出た山も、急に消さずにだんだん薄くする。
        let focusCenter = CGPoint(x: size.width / 2, y: (chartTop + chartBottom) / 2)
        let focusRadius = size.width * focusRadiusRatio
        if shift == nil && labelsById == nil {
            selection.members.removeAll(keepingCapacity: true)
            selection.owners.removeAll(keepingCapacity: true)
            for group in groups {
                let id = group.peak.mountain.mountain.id
                selection.members[id] = group.members.map {
                    selection.owners[$0.mountain.mountain.id] = id
                    return $0.mountain
                }
            }
        }
        let owners = headingLayout?.owners ?? wideGroups?.owners ?? selection.owners
        let members = headingLayout?.members ?? wideGroups?.members ?? selection.members
        // 手動で広域を見ているときは中央の円の外も候補にする。平行移動中は配置を保つ。
        let wide = rangeKm > 40
        let limit = PeakIconSpacing.iconLimit(rangeKm)
        if shift == nil, labelsById == nil, let spacing = PeakIconSpacing(rangeKm: rangeKm, width: Double(size.width), height: Double(size.height)) {
            for group in groups {
                let p = group.peak.position
                spacing.reserve(x: Double(p.x), y: Double(p.y))
            }
            for peak in visible {
                let m = peak.mountain
                let id = m.mountain.id
                let p = peak.position
                if m.mountain.elevationM == nil || selection.drawnIds.contains(id) || fadingOutIds.contains(id) { continue }
                if headingUp && owners[id] == nil && abs(Heading.delta(headingDeg, m.bearingDeg)) >= tapeSpanDeg / 2 { continue }
                spacing.offer(id: id, x: Double(p.x), y: Double(p.y))
            }
            selection.selectedIcons = spacing.select(limit: limit, previous: selection.selectedIcons)
        } else if !wide {
            selection.selectedIcons = []
        }
        let iconStep = dt / iconFadeSeconds
        var iconTargets: [PlacedPeak] = []
        var fadeSlots = limit - selection.selectedIcons.count
        var iconFading = false
        for peak in visible {
            let m = peak.mountain
            let id = m.mountain.id
            if m.mountain.elevationM == nil { continue }
            if selection.drawnIds.contains(id) || fadingOutIds.contains(id) {
                // 山名を出している間は山名と一緒に描く。山名を外し終えたら、アイコンだけの濃さから続ける。
                selection.iconAlpha[id] = scoreAlpha(m)
                continue
            }
            let selected = !wide || selection.selectedIcons.contains(id)
            if !selected && (fadeSlots <= 0 || selection.iconAlpha[id] == nil) {
                selection.iconAlpha[id] = nil
                continue
            }
            let p = peak.position
            // 代表が枠外にあるときも、半透明の山を押すと同じ一覧を開く。
            let owner = owners[id].flatMap { labelsById?[$0] ?? visibleById[$0]?.mountain }
                ?? labelsById?[id]
            let focus: Double
            if owner != nil || (wide && !headingUp) {
                focus = 1
            } else if headingUp {
                focus = (tapeSpanDeg / 2 - abs(Heading.delta(headingDeg, m.bearingDeg))) / fanEdgeFadeDeg
            } else {
                focus = Double((focusRadius - hypot(p.x - focusCenter.x, p.y - focusCenter.y)) / (focusRadius * focusEdgeFadeRatio))
            }
            let weight = min(max(focus, 0), 1)
            let show = selected && weight > 0
            let current = selection.iconAlpha[id] ?? 0
            if !show && current == 0 { continue }
            let icon = PeakIcon.of(m.mountain.elevationClass)
            let iconBox = ScreenBox(left: Double(p.x - icon.halfWidth), top: Double(p.y - icon.height),
                right: Double(p.x + icon.halfWidth), bottom: Double(p.y))
            let overlap = show ? PeakLayout.iconOverlap(iconBox, names: labelBoxes, counts: countBoxes) : .none
            let target = show ? scoreAlpha(m, overlap) * weight : 0
            let alpha = current < target ? min(target, current + iconStep) : max(target, current - iconStep)
            if alpha != target { iconFading = true }
            if alpha <= 0 {
                selection.iconAlpha[id] = nil
                continue
            }
            selection.iconAlpha[id] = alpha
            if !selected { fadeSlots -= 1 }
            var faded = ctx
            faded.opacity = alpha
            drawPeakIcon(faded, at: p, icon: icon, shadow: false)
            if overlap != .none || target <= 0 { continue }
            if let owner {
                iconTargets.append(PlacedPeak(mountain: owner, position: p, box: iconBox, members: members[owner.mountain.id] ?? []))
            } else {
                iconTargets.append(PlacedPeak(mountain: m, position: p, box: iconBox))
            }
        }
        // 画面の外へ出た山は忘れる。
        selection.iconAlpha = selection.iconAlpha.filter { visibleById[$0.key] != nil }
        if shift == nil {
            selection.hasPanPeaks = canPan && screenCount >= 300
            selection.panPeaks = !selection.hasPanPeaks ? [] : visible.filter {
                let id = $0.mountain.mountain.id
                return selection.iconAlpha[id] != nil || selection.labelAlpha[id] != nil
            } + prepared
        }
        let fading = selection.pan.moving || selection.labelAlpha.values.contains { $0 < 1 } || iconFading
        if fading != selection.fading {
            selection.fading = fading
            // 濃さを変えている間だけ、毎フレーム描き直す(描画の途中では状態を変えられないので、描き終えてから切り替える)。
            DispatchQueue.main.async { animating = fading }
        }

        let sideWidth = Double(DialView.mapButtonMargin + DialView.mapButtonSize)
        let sideTop = Double(size.height - buttonsBottom - DialView.mapButtonSize * 2 - 12)
        let centerTop = Double(size.height - buttonsBottom - modeHeight)
        func bottomAlpha(_ bounds: ScreenBox) -> Double {
            if headingUp { return 1 }
            return PeakLayout.bottomAlpha(left: bounds.left, right: Double(size.width) - bounds.right,
                sideWidth: sideWidth,
                aboveSide: sideTop - bounds.bottom, aboveCenter: centerTop - bounds.bottom)
        }

        // 山名を外した山は、アイコンをアイコンだけの濃さへ、山名を透明へ近づけながら描く。
        for (peak, fade) in fadingOut {
            let alpha = fade * bottomAlpha(peak.box)
            guard let label = peak.label else { continue }
            let icon = PeakIcon.of(peak.mountain.mountain.elevationClass)
            var faded = ctx
            faded.opacity = labeledIconAlpha(scoreAlpha(peak.mountain), alpha)
            drawPeakIcon(faded, at: peak.position, icon: icon, shadow: false)
            var chip = ctx
            chip.opacity = alpha
            drawNameChip(chip, label: label, at: peak.position, box: labelBox(peak), edge: icon.color)
        }
        let reps = groups.indices.compactMap { i -> PlacedPeak? in
            let group = groups[i]
            let peak = group.peak
            let p = peak.position
            let icon = PeakIcon.of(peak.mountain.mountain.elevationClass)
            let edge = bottomAlpha(othersLabels[i]?.box ?? peak.box)
            let alpha = (selection.labelAlpha[peak.mountain.mountain.id] ?? 1) * edge
            var faded = ctx
            faded.opacity = labeledIconAlpha(scoreAlpha(peak.mountain), alpha)
            drawPeakIcon(faded, at: p, icon: icon, shadow: alpha >= 1)
            // 下端で山名が消えたら、残る半透明のアイコンにもタップ範囲を付けない。
            let box = othersLabels[i].map {
                ScreenBox(left: $0.box.left, top: peak.box.top, right: $0.box.right, bottom: $0.box.bottom)
            } ?? peak.box
            guard PeakLayout.labelTarget(view, box: box, alpha: alpha) else { return nil }
            var chip = ctx
            chip.opacity = alpha
            if let label = peak.label {
                drawNameChip(chip, label: label, at: p, box: labelBoxes[i], edge: icon.color)
            }
            if let others = othersLabels[i] {
                if mapShown {
                    // 下地は文字の幅より少し広げ、山名の札に重ならないよう高さは文字のままにする。
                    let panel = CGRect(x: p.x - others.text.size.width / 2 - 4, y: CGFloat(others.box.top),
                                       width: others.text.size.width + 8, height: others.text.size.height)
                    chip.fill(Path(roundedRect: panel, cornerRadius: panel.height / 2), with: .color(.white.opacity(mapPanelOpacity)))
                }
                chip.draw(others.text.text, at: CGPoint(x: p.x - others.text.size.width / 2, y: CGFloat(others.box.top)), anchor: .topLeading)
            }
            return PlacedPeak(mountain: peak.mountain, position: p, box: box, members: members[peak.mountain.mountain.id] ?? [])
        }
        return reps + iconTargets
    }

    /// 山アイコンを [p](底辺の中点)に描く。標高の区分と影の有無ごとに一度だけ描いた図([PeakIconSymbol])を貼る。
    /// 1 画面に数百のアイコンを描くことがあるので、毎回形を作って描くより軽くする。濃さは [ctx] の不透明度で変える。
    private func drawPeakIcon(_ ctx: GraphicsContext, at p: CGPoint, icon: PeakIcon, shadow: Bool = true) {
        let symbol = PeakIconSymbol.all[icon.rawValue * 2 + (shadow ? 1 : 0)]
        guard let resolved = ctx.resolveSymbol(id: symbol.id) else { return }
        ctx.draw(resolved, at: p, anchor: symbol.anchor)
    }

    /// 山名を白い札に載せ、札の縁をアイコンと同じ標高の色([edge])にする。どの山が高いかがひと目で分かるようにする。
    private func drawNameChip(_ ctx: GraphicsContext, label: MeasuredText, at p: CGPoint, box: ScreenBox, edge: Color) {
        let rect = CGRect(x: box.left, y: box.top, width: box.right - box.left, height: box.bottom - box.top)
        ctx.fill(Path(roundedRect: rect.offsetBy(dx: 0, dy: 1), cornerRadius: rect.height / 2), with: .color(shadowColor))
        ctx.fill(Path(roundedRect: rect, cornerRadius: rect.height / 2), with: .color(.white))
        let border: CGFloat = 2
        let inner = rect.insetBy(dx: border / 2, dy: border / 2)
        ctx.stroke(Path(roundedRect: inner, cornerRadius: inner.height / 2), with: .color(edge), lineWidth: border)
        ctx.draw(label.text, at: CGPoint(x: p.x - label.size.width / 2, y: rect.minY + labelPadY), anchor: .topLeading)
    }

    /// 現在地がほぼ山頂のとき(検索位置モードでは選んだ山頂)に双眼鏡の代わりに描く、頂上に赤い旗を立てた灰色の三角の山と山名。
    /// 方位盤の山アイコンと見分けられる形にし、双眼鏡と同じ白い丸の中に置いて、同じ視野の扇形を前方へ描く。
    /// 山名は右側に白い下地付きで置く(下は画面の端、上は方位盤のため)。タップの当たり判定用の範囲を返す。
    /// [searched](検索位置モード)のときは、白い丸の代わりに左上の札と同じ木の色の丸([drawSearchedDisc])に描き、
    /// 山名は札にあるので出さない。現在地の山頂と見分けられ、札の山だと分かる。
    private func drawSummit(_ ctx: GraphicsContext, center: CGPoint, summit: NearbyMountain, styles: TextStyles, searched: Bool, rotation: Double) -> PlacedPeak {
        func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: center.x + x, y: center.y + y) }
        let showLabel = !searched
        if pointObserver {
            let dot = drawObserverPoint(ctx, center: center, rotation: rotation)
            let icon = ScreenBox(left: Double(dot.minX), top: Double(dot.minY), right: Double(dot.maxX), bottom: Double(dot.maxY))
            // 山名の白い下地とポイントの白い丸がつながって見えないよう、間に地面の色が 4dp ほど見える位置に置く。
            return placeSummitLabel(ctx, center: center, summit: summit, styles: styles, icon: icon,
                labelLeft: center.x + observerPointRadius + 9, labelCenterY: center.y, showLabel: showLabel)
        }

        // 白い丸の真ん中に、灰色の三角の山と、頂上に立てた赤い旗を描く。
        let peak = polygon([at(-15, 12), at(0, -8), at(15, 12)])
        let flag = polygon([at(1, -19), at(10, -15.5), at(1, -12)])
        let pole = line(at(1, -19), at(1, -7))

        drawViewCone(rotatedObserver(ctx, center: center, rotation: rotation), apex: CGPoint(x: center.x, y: center.y - 10))
        if searched {
            drawSearchedDisc(ctx, center: center)
        } else {
            drawObserverDisc(ctx, center: center)
        }

        ctx.fill(peak, with: .color(summitRock))
        ctx.stroke(pole, with: .color(flagPole), style: StrokeStyle(lineWidth: 2, lineCap: .round))
        ctx.fill(flag, with: .color(northRed))

        // 白い丸の範囲。山名を出さないときは、これがタップの当たり判定になる。
        let disc = ScreenBox(left: Double(center.x - 23), top: Double(center.y - 24), right: Double(center.x + 23), bottom: Double(center.y + 22))
        return placeSummitLabel(ctx, center: center, summit: summit, styles: styles, icon: disc,
            labelLeft: center.x + 30, labelCenterY: center.y - 1, showLabel: showLabel)
    }

    /// 現在地の山頂の山名を、[labelLeft] から白い下地付きで描き、[icon] と山名を合わせた範囲を返す。
    /// 山名を出さないときは [icon] だけをタップの当たり判定にする。
    private func placeSummitLabel(
        _ ctx: GraphicsContext, center: CGPoint, summit: NearbyMountain, styles: TextStyles, icon: ScreenBox,
        labelLeft: CGFloat, labelCenterY: CGFloat, showLabel: Bool
    ) -> PlacedPeak {
        guard showLabel else { return PlacedPeak(mountain: summit, position: center, box: icon) }
        let label = measuredText(ctx, summit.mountain.name, size: styles.label, color: tapeInk)
        let padX: CGFloat = 5
        let padY: CGFloat = 2
        let labelTop = labelCenterY - label.size.height / 2
        let background = CGRect(x: labelLeft - padX, y: labelTop - padY, width: label.size.width + padX * 2, height: label.size.height + padY * 2)
        ctx.fill(Path(roundedRect: background, cornerRadius: 4), with: .color(.white.opacity(0.85)))
        ctx.draw(label.text, at: CGPoint(x: labelLeft, y: labelTop), anchor: .topLeading)

        let box = ScreenBox(
            left: icon.left,
            top: min(icon.top, Double(labelTop - padY)),
            right: Double(labelLeft + label.size.width + padX),
            bottom: max(icon.bottom, Double(labelTop + label.size.height + padY))
        )
        return PlacedPeak(mountain: summit, position: center, box: box)
    }

    /// 向いている方位(画面の上)を示す視野。[apex] から前方へ扇形に広がり、遠くほど薄くなる。
    /// 双眼鏡と山頂アイコンとポイントで共通に使う。
    private func drawViewCone(_ ctx: GraphicsContext, apex: CGPoint) {
        let alpha = 1 - viewFanAlpha
        guard alpha > 0 else { return }
        let reach: CGFloat = 70
        let halfAngle = 22.0
        var cone = Path()
        cone.move(to: apex)
        cone.addArc(center: apex, radius: reach, startAngle: .degrees(-90 - halfAngle), endAngle: .degrees(-90 + halfAngle), clockwise: false)
        cone.closeSubpath()
        ctx.fill(
            cone,
            with: .radialGradient(
                Gradient(colors: [lensBlue.opacity(0.35 * alpha), lensBlue.opacity(0)]),
                center: apex,
                startRadius: 0,
                endRadius: reach
            )
        )
    }

    /// ヘディングアップで、上部の方位目盛りと同じ幅(tapeSpanDeg)の視野。[apex] から画面の外まで扇を広げ、
    /// 縁を橙色の線にして、扇の外側をうっすら暗くする。山や同心円より下に描き、山名を隠さない。
    private func drawViewFan(_ ctx: GraphicsContext, size: CGSize, apex: CGPoint) {
        let reach = hypot(size.width, size.height) * 2
        let half = tapeSpanDeg / 2 * .pi / 180
        let left = CGPoint(x: apex.x - reach * CGFloat(sin(half)), y: apex.y - reach * CGFloat(cos(half)))
        let right = CGPoint(x: apex.x + reach * CGFloat(sin(half)), y: apex.y - reach * CGFloat(cos(half)))
        var outside = Path(CGRect(x: apex.x - reach, y: apex.y - reach, width: reach * 2, height: reach * 2))
        outside.addPath(polygon([apex, left, right]))
        ctx.fill(outside, with: .color(fanShade.opacity(0.12 * viewFanAlpha)), style: FillStyle(eoFill: true))
        var edge = Path()
        edge.move(to: left)
        edge.addLine(to: apex)
        edge.addLine(to: right)
        ctx.stroke(edge, with: .color(fanEdge.opacity(viewFanAlpha)), style: StrokeStyle(lineWidth: 2, lineJoin: .round))
    }

    /// 現在地を表す双眼鏡。対物レンズを上(向いている方位)に向け、前方へ広がる視野を薄く描いて
    /// 「前を覗いている」ように見せる。同心円や山と重なっても埋もれないよう、白い丸の上に置く。
    /// タップの当たり判定用に、白い丸まで含めた範囲を返す。
    private func drawBinoculars(_ ctx: GraphicsContext, center: CGPoint) -> CGRect {
        /// 中心からのずれで角丸の矩形を描く。[grow] だけ四方に広げる。
        func part(x: CGFloat, top: CGFloat, width: CGFloat, bottom: CGFloat, corner: CGFloat, color: Color, grow: CGFloat) {
            let rect = CGRect(
                x: center.x + x - width / 2 - grow,
                y: center.y + top - grow,
                width: width + grow * 2,
                height: bottom - top + grow * 2
            )
            ctx.fill(Path(roundedRect: rect, cornerRadius: corner + grow), with: .color(color))
        }

        func body(_ color: Color, grow: CGFloat) {
            for side: CGFloat in [-1, 1] {
                let x = side * 10
                part(x: x, top: -13, width: 15, bottom: 3, corner: 5, color: color, grow: grow) // 対物部
                part(x: x, top: 1, width: 9, bottom: 12, corner: 3, color: color, grow: grow) // 接眼部
            }
            part(x: 0, top: -1, width: 8, bottom: 6, corner: 2, color: color, grow: grow) // ブリッジ
        }

        drawViewCone(ctx, apex: CGPoint(x: center.x, y: center.y - 10))
        drawObserverDisc(ctx, center: center)
        body(.white, grow: 2)
        body(binocularBody, grow: 0)
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - 3, y: center.y + 2.5 - 3, width: 6, height: 6)), with: .color(binocularHinge))
        for side: CGFloat in [-1, 1] {
            // 前を向いたレンズ面を斜め後ろから見た楕円。
            let lens = CGPoint(x: center.x + side * 10, y: center.y - 10.5)
            ctx.fill(Path(ellipseIn: CGRect(x: lens.x - 5.5, y: lens.y - 2.5, width: 11, height: 5)), with: .color(lensBlue))
            ctx.fill(Path(ellipseIn: CGRect(x: lens.x - 3.5, y: lens.y - 1.5, width: 3, height: 1.4)), with: .color(.white.opacity(0.8)))
        }
        return CGRect(x: center.x - 23, y: center.y - 24, width: 46, height: 46)
    }

    /// 現在地を表す小さなポイント。アプリアイコンの現在地と同じく、影付きの白い丸に濃い点を描く。
    /// 双眼鏡より小さく、近くの山の山名を隠しにくい。向いている方位は、双眼鏡と同じ視野の扇で示す。
    /// タップの当たり判定用に、白い丸より少し広い範囲を返す(小さくて押しにくいため)。
    private func drawObserverPoint(_ ctx: GraphicsContext, center: CGPoint, rotation: Double) -> CGRect {
        // 視野の扇だけを端末を向けている方向へ回す。影は回さず、いつも下に落とす。
        drawViewCone(rotatedObserver(ctx, center: center, rotation: rotation), apex: center)
        let r = observerPointRadius
        let disc = CGRect(x: center.x - r, y: center.y - r, width: r * 2, height: r * 2)
        ctx.fill(Path(ellipseIn: disc.offsetBy(dx: 0, dy: 1.5)), with: .color(shadowColor))
        ctx.fill(Path(ellipseIn: disc), with: .color(.white))
        // 白い丸と点の大きさの比は、アプリアイコン(46 と 22)に合わせる。
        let dot = r * 22 / 46
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - dot, y: center.y - dot, width: dot * 2, height: dot * 2)), with: .color(observerDot))
        let hit = r + 6
        return CGRect(x: center.x - hit, y: center.y - hit, width: hit * 2, height: hit * 2)
    }

    /// 双眼鏡と山頂アイコンを載せる、影付きの白い丸。帯や円の上でも現在地が目立つようにする。
    private func drawObserverDisc(_ ctx: GraphicsContext, center: CGPoint) {
        let disc = CGRect(x: center.x - 23, y: center.y - 1 - 23, width: 46, height: 46)
        ctx.fill(Path(ellipseIn: disc.offsetBy(dx: 0, dy: 1.5)), with: .color(shadowColor))
        ctx.fill(Path(ellipseIn: disc), with: .color(.white))
    }

    /// 検索位置モードで選んだ山頂のアイコンを載せる、影付きの木の色の丸。左上の札と同じ明るい木の色に、札の縁と同じ茶色の縁を付ける。
    /// 大きさは [drawObserverDisc] と同じにし、タップの当たり判定も変えない。
    private func drawSearchedDisc(_ ctx: GraphicsContext, center: CGPoint) {
        let disc = CGRect(x: center.x - 23, y: center.y - 1 - 23, width: 46, height: 46)
        ctx.fill(Path(ellipseIn: disc.offsetBy(dx: 0, dy: 1.5)), with: .color(shadowColor))
        ctx.fill(Path(ellipseIn: disc), with: .linearGradient(Gradient(colors: [woodLight, woodDark]),
            startPoint: CGPoint(x: disc.midX, y: disc.minY), endPoint: CGPoint(x: disc.midX, y: disc.maxY)))
        let border: CGFloat = 2
        ctx.stroke(Path(ellipseIn: disc.insetBy(dx: border / 2, dy: border / 2)), with: .color(woodEdge), lineWidth: border)
    }
}

/// 画面上部の方位目盛り。向いている方位 `headingDeg` が中央に来る。上端は高さが決まっているので文字の倍率を掛けない。
/// 画面の幅に方位 `spanDeg` 度を入れる(眺望ではピンチで変わる)。幅が 30° 以下のときは、1° ごとに線を引き、10° ごとに数字を出す。
/// 方位盤と眺望(`PanoramaSceneView`)で使う。暗い空(眺望の夜)の上では `dark` にして、帯を暗く、線と文字を明るくする。Android の drawTape と同じ。
func drawHeadingTape(_ ctx: GraphicsContext, size: CGSize, tapeHeight: CGFloat, headingDeg: Double, spanDeg: Double = tapeSpanDeg, dark: Bool = false) {
    let panel = dark ? tapePanelDark : .white
    let ink = dark ? tapeInkDark : tapeInk
    let subtle = dark ? tapeSubtleDark : tapeSubtle
    let north = dark ? northRedDark : northRed
    let center = size.width / 2
    let half = spanDeg / 2
    let stepDeg = DialGeometry.tapeStepDeg(spanDeg)
    let fine = stepDeg == 1
    let baseline: CGFloat = 1.5
    // 帯は中央ほど明るく、左右の端で背景に溶かす。帯の両端は視野の扇の縁と同じ方位なので、下端の線も扇の縁と同じ橙色にする。
    // 上端も山並みに溶かし、ヘッダーとの境目に筋を作らない。横のぼかしに縦のぼかしを重ねるため、別の層に描いて上側を削る。
    let band = Path(CGRect(x: 0, y: 0, width: size.width, height: tapeHeight))
    ctx.drawLayer { layer in
        layer.fill(
            band,
            with: .linearGradient(
                Gradient(colors: [panel.opacity(0), panel.opacity(0.55), panel.opacity(0)]),
                startPoint: CGPoint(x: 0, y: 0), endPoint: CGPoint(x: size.width, y: 0)
            )
        )
        layer.blendMode = .destinationIn
        layer.fill(
            band,
            with: .linearGradient(
                Gradient(stops: [
                    .init(color: .black.opacity(0), location: 0),
                    .init(color: .black, location: HeaderScenery.tapeBandFadeFraction),
                ]),
                startPoint: CGPoint(x: 0, y: 0), endPoint: CGPoint(x: 0, y: tapeHeight)
            )
        )
    }
    ctx.fill(
        Path(CGRect(x: 0, y: tapeHeight - baseline, width: size.width, height: baseline)),
        with: .linearGradient(
            Gradient(colors: [fanEdge.opacity(0), fanEdge, fanEdge.opacity(0)]),
            startPoint: CGPoint(x: 0, y: 0), endPoint: CGPoint(x: size.width, y: 0)
        )
    )
    let labelBottom = tapeHeight - baseline - tapeMajorTick
    for tick in DialGeometry.tapeTicks(headingDeg: headingDeg, spanDeg: spanDeg, stepDeg: stepDeg) {
        let x = center + CGFloat(tick.offsetDeg / spanDeg) * size.width
        // 線と数字は端へ行くほど少し薄くして、中央の方位に目が行くようにする。東西南北の文字は薄くしない。
        let edge = min(1, abs(tick.offsetDeg) / half)
        let opacity = 1 - 0.4 * edge * edge
        let major = tick.angleDeg % (fine ? 5 : 10) == 0
        let length = major ? tapeMajorTick : tapeMinorTick
        ctx.stroke(
            line(CGPoint(x: x, y: tapeHeight - baseline), CGPoint(x: x, y: tapeHeight - baseline - length)),
            with: .color(ink.opacity(opacity)),
            style: StrokeStyle(lineWidth: major ? 2.5 : 1.5, lineCap: .round)
        )
        let label: MeasuredText
        if let cardinal = DialGeometry.cardinalLabel(tick.angleDeg) {
            label = measuredText(ctx, cardinal, size: cardinal.count == 1 ? 20 : 14, color: cardinal == "N" ? north : ink)
        } else if tick.angleDeg % (fine ? 10 : 30) == 0 {
            label = measuredText(ctx, String(tick.angleDeg), size: 11, color: subtle.opacity(opacity))
        } else {
            continue
        }
        ctx.draw(label.text, at: CGPoint(x: x - label.size.width / 2, y: (labelBottom - label.size.height) / 2 + 1), anchor: .topLeading)
    }
}

/// 目盛りの中央を指す赤い印と、その下の淡い白の札に「北東 45°　標高 312m」(標高 `altitudeM` は分かるときだけ)。
/// 文字の大きさは `fontSize`、札の白の濃さは `panelOpacity`。暗い空の上では `dark` にして、札を暗く、文字を明るくする。方位盤と眺望で使う。
func drawHeadingReadout(
    _ ctx: GraphicsContext, size: CGSize, tapeHeight: CGFloat, headingDeg: Double, altitudeM: Double?, fontSize: CGFloat,
    panelOpacity: Double, dark: Bool = false
) {
    let center = size.width / 2
    let caret: CGFloat = 5
    ctx.fill(
        polygon([
            CGPoint(x: center, y: tapeHeight - 2 * caret),
            CGPoint(x: center + caret, y: tapeHeight),
            CGPoint(x: center - caret, y: tapeHeight),
        ]),
        with: .color(dark ? northRedDark : northRed)
    )
    let parts = readoutParts(headingDeg: headingDeg, altitudeM: altitudeM)
    let font = Font.system(size: fontSize, weight: .bold)
    let text = ctx.resolve(Text(parts.direction).font(font).foregroundColor(dark ? tapeInkDark : tapeInk)
        + Text(parts.altitude).font(font).foregroundColor(dark ? tapeSubtleDark : tapeSubtle))
    let textSize = text.measure(in: CGSize(width: CGFloat.greatestFiniteMagnitude, height: .greatestFiniteMagnitude))
    let padX: CGFloat = 12
    let padY: CGFloat = 3
    let pill = CGRect(x: center - textSize.width / 2 - padX, y: tapeHeight + 4,
                      width: textSize.width + padX * 2, height: textSize.height + padY * 2)
    let radius = pill.height / 2
    // 札は目盛りの帯と同じくらいの淡い白にして、帯より目立たせない。同心円と重なっても文字が読める程度の濃さは残す。
    ctx.fill(Path(roundedRect: pill, cornerRadius: radius), with: .color((dark ? tapePanelDark : .white).opacity(panelOpacity)))
    ctx.draw(text, at: CGPoint(x: pill.minX + padX, y: pill.minY + padY), anchor: .topLeading)
}

/// 方位(「北東 45°」)と標高(「　標高 312m」、分からなければ空)に分けたもの。
func readoutParts(headingDeg: Double, altitudeM: Double?) -> (direction: String, altitude: String) {
    let deg = Int(headingDeg.rounded()) % 360
    let altitude = altitudeM.map { Strings.format("dial_altitude", groupedInteger(Int($0.rounded()))) } ?? ""
    return ("\(directionName(headingDeg)) \(deg)°", altitude)
}

/// 方位盤の文字の大きさ。設定の文字サイズ([scale])を山名・距離の目盛り・方位の表示に掛ける。
private struct TextStyles {
    let label: CGFloat
    /// 代表の山の山名の下に添える「ほか 3 山」。
    let others: CGFloat
    let ringLabel: CGFloat
    /// 目盛りリングの角度の数字。
    let tickLabel: CGFloat
    let readout: CGFloat

    init(scale: Double) {
        label = CGFloat(13 * scale)
        others = CGFloat(11 * scale)
        ringLabel = CGFloat(11 * scale)
        tickLabel = CGFloat(10 * scale)
        readout = CGFloat(15 * scale)
    }
}

/// 3D 表示中も残す山名の計測結果。位置とタップ範囲は 2D に戻ったときに求め直す。
final class DialDrawingCache {
    fileprivate final class Label {
        let icon: PeakIcon
        let measured: (text: MeasuredText, box: ScreenBox)

        init(icon: PeakIcon, measured: (text: MeasuredText, box: ScreenBox)) {
            self.icon = icon
            self.measured = measured
        }
    }

    fileprivate let labels = NSCache<NSString, Label>()
    private var size: CGFloat = 0
    private var scale: CGFloat = 0
    private var direction: LayoutDirection?
    private var locale: Locale?

    init() { labels.countLimit = 1024 }

    fileprivate func prepare(size: CGFloat, environment: EnvironmentValues) {
        guard self.size != size || scale != environment.displayScale ||
                direction != environment.layoutDirection || locale != environment.locale else { return }
        labels.removeAllObjects()
        self.size = size
        scale = environment.displayScale
        direction = environment.layoutDirection
        locale = environment.locale
    }
}

fileprivate struct MeasuredText {
    let text: GraphicsContext.ResolvedText
    let size: CGSize
}

private func measuredText(_ ctx: GraphicsContext, _ string: String, size: CGFloat, color: Color) -> MeasuredText {
    let text = ctx.resolve(Text(string).font(.system(size: size, weight: .bold)).foregroundColor(color))
    return MeasuredText(text: text, size: text.measure(in: CGSize(width: CGFloat.greatestFiniteMagnitude, height: .greatestFiniteMagnitude)))
}

/// 選んだ山の 1 件。範囲は山の位置を原点にしたアイコンと山名の範囲。
/// 候補を選ぶ円を、画面の角(画面の中央から対角線の半分)より広く取る幅。
/// 地図を少し動かしたり向きを少し変えたりしただけでは選び直さない(ヘディングアップでは、向きを 10〜15° ほど変えるごとに選び直す)。
private let reachStep: CGFloat = 64

/// 新しく画面に出す山に求める、ほかの山との余白(pt)。境目で出たり消えたりしないようにする。
private let newPeakMargin = 4.0

/// 手動位置モードで、山名を出さない山もアイコンで描く画面の中央の円の半径(画面の幅に対する比)。
private let focusRadiusRatio: CGFloat = 0.5

/// 山名を出し入れするときに、濃さを変える時間(秒)。
private let labelFadeSeconds = 0.25

/// 山名を出さない山のアイコンの濃さを、0 から 1 まで変えるのにかける時間(秒)。
private let iconFadeSeconds = 0.5

/// ヘディングアップで、視野の扇の端からこの角度(°)の内側まで、アイコンをだんだん薄くする。
private let fanEdgeFadeDeg = 8.0

/// 手動位置モードで、画面の中央の円の縁から半径のこの割合の内側まで、アイコンをだんだん薄くする。
private let focusEdgeFadeRatio: CGFloat = 0.2

/// 山名を出す山のアイコンの濃さ。山名の濃さ([labelAlpha])に合わせて、アイコンだけの濃さ([base])から 1 へ近づける。
private func labeledIconAlpha(_ base: Double, _ labelAlpha: Double) -> Double {
    base + (1 - base) * labelAlpha
}

/// 方位盤に出す山の候補。画面より一回り大きい、画面の周りの円から選び、山の一覧・表示範囲などが変わったときと、
/// 画面がその円からはみ出したときだけ選び直す。
/// 前回選んだ山と前回描いた山を覚えておき、境目にある山が出たり消えたりしないようにする。
private final class PeakSelection {
    struct Key: Equatable {
        let mountains: [NearbyMountain]
        let pxPerKm: CGFloat
        let observerAltitudeM: Double?
        let textScale: Double
        let maxPeaks: Int
        let width: CGFloat
        let chartHeight: CGFloat
        let headingUp: Bool
        let groupScale: Double?
    }

    var lastHeading: PeakLayout.HeadingLayout?
    var key: Key?
    var groups: [PeakGroup<PlacedPeak>]?
    let pan = PeakPan()
    var hasPanPeaks = false
    var panPeaks: [PlacedPeak] = []
    // 代表が画面を出ると添字が変わるため、一覧と所属先を山の ID で引く。
    var members: [String: [NearbyMountain]] = [:]
    var owners: [String: String] = [:]
    var drawnIds: Set<String> = []
    /// 山を集めた円の中心(現在地からの距離と方角)と半径(km)。
    var centerKm = 0.0
    var centerBearingDeg = 0.0
    var radiusKm = 0.0
    /// 円の中にある、すべての山。
    var around: [Int] = []
    // 山の一覧が変わるまで、北を上にした位置を使い回す。
    var north: [PlanOffset] = []
    /// 山名の濃さ(0〜1)。山名を出す山は 1 へ、山名を外した山は 0 へ近づける。0 になったら除く。
    var labelAlpha: [String: Double] = [:]
    /// 山名を出さない山のアイコンの濃さ。画面の外へ出た山は除く。
    var selectedIcons = Set<String>()
    var iconAlpha: [String: Double] = [:]
    /// 前回描いた時刻(秒)。山名とアイコンの濃さを時間に合わせて変える。
    var lastTime: CFTimeInterval = 0
    /// 山名かアイコンの濃さを変えている途中か。
    var fading = false
    /// 直近に描いた TimelineView の時刻。
    var frameDate = Date.distantPast
}

private struct PlacedPeak {
    let mountain: NearbyMountain
    let position: CGPoint
    /// アイコンと山名を合わせた範囲。重なりの判定とタップの当たり判定に使う。
    let box: ScreenBox
    /// 重なるので山名を省き、この山にまとめた山(優先順)。
    var members: [NearbyMountain] = []
    /// 山名。タップの当たり判定だけに使う山は nil。
    var label: MeasuredText? = nil
}

/// 直近に描いた山。描画のたびに差し替え、タップ位置から山を引く。
private final class HitTargets {
    var ringLabelAngle: Double?
    var ringLabelHeading: Double?
    var peaks: [PlacedPeak] = []
    /// 現在地の山頂アイコンと山名。山と重なっても優先する。
    var summit: PlacedPeak?
    /// 双眼鏡の範囲。山頂アイコンを描いているときは nil。山と重なっても優先する。
    var observer: CGRect?
    var observerCenter = CGPoint.zero
    var observerRotation = 0.0

    /// [tap] が双眼鏡に当たったか。枠を [slop] だけ広げて判定する。
    func hitsObserver(_ tap: CGPoint, slop: CGFloat) -> Bool {
        let angle = CGFloat(-observerRotation * .pi / 180)
        let dx = tap.x - observerCenter.x
        let dy = tap.y - observerCenter.y
        let localTap = CGPoint(
            x: observerCenter.x + dx * cos(angle) - dy * sin(angle),
            y: observerCenter.y + dx * sin(angle) + dy * cos(angle)
        )
        return observer?.insetBy(dx: -slop, dy: -slop).contains(localTap) ?? false
    }

    /// [tap] を含む山のうち、アイコンが最も近いもの。枠を [slop] だけ広げて判定する。
    func find(_ tap: CGPoint, slop: CGFloat) -> PlacedPeak? {
        let x = Double(tap.x)
        let y = Double(tap.y)
        let s = Double(slop)
        func hit(_ p: PlacedPeak) -> Bool {
            x >= p.box.left - s && x <= p.box.right + s && y >= p.box.top - s && y <= p.box.bottom + s
        }
        if let summit, hit(summit) { return summit }
        return peaks.filter(hit).min { a, b in
            hypot(a.position.x - tap.x, a.position.y - tap.y) < hypot(b.position.x - tap.x, b.position.y - tap.y)
        }
    }
}

/// 標高の区分ごとの山アイコン。形は同じ丸みのある山で、色と大きさを変え、2000m 以上には頂に雪を載せる。
/// 色だけに頼らず、高さと雪の有無でも区別できるようにする。底辺の中点が山の位置に来る。
fileprivate enum PeakIcon: Int, CaseIterable {
    /// 1000m 未満(標高不明を含む): 緑の低い山。
    case low
    /// 1000m 以上 2000m 未満: 橙の山。
    case middle
    /// 2000m 以上: 紫の高い山に雪。
    case high

    var halfWidth: CGFloat {
        switch self {
        case .low: return 11
        case .middle: return 13
        case .high: return 15
        }
    }

    var height: CGFloat {
        switch self {
        case .low: return 13
        case .middle: return 19
        case .high: return 25
        }
    }

    var color: Color {
        switch self {
        case .low: return Color(hex: 0x3DBB5C)
        case .middle: return Color(hex: 0xF39A2B)
        case .high: return Color(hex: 0x8E6CD8)
        }
    }

    /// 右の斜面の陰の色。
    var shade: Color {
        switch self {
        case .low: return Color(hex: 0x23853B)
        case .middle: return Color(hex: 0xC46A0C)
        case .high: return Color(hex: 0x5B3FA8)
        }
    }

    var snow: Bool { self == .high }

    static let maxHeight: CGFloat = 25
    static let maxHalfWidth: CGFloat = 15

    static func of(_ cls: ElevationClass) -> PeakIcon {
        switch cls {
        case .low: return .low
        case .middle: return .middle
        case .high: return .high
        }
    }
}

/// [points] を順に結んで閉じた多角形。
private func polygon(_ points: [CGPoint]) -> Path {
    var path = Path()
    path.addLines(points)
    path.closeSubpath()
    return path
}

private func line(_ from: CGPoint, _ to: CGPoint) -> Path {
    var path = Path()
    path.move(to: from)
    path.addLine(to: to)
    return path
}

/// 山アイコンの形を描く。白い縁と影で地面の色から浮かせ、右の斜面を少し暗くして立体に見せる。
/// 形の点は、底辺の中点を原点に、横は半幅、縦は高さを 1 とした割合で決める(Android と同じ)。
private func peakIconPaths(at p: CGPoint, icon: PeakIcon) -> (body: Path, slope: Path, snow: Path?) {
    let w = icon.halfWidth
    let h = icon.height
    func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: p.x + x * w, y: p.y - y * h) }
    var body = Path()
    body.move(to: pt(-1, 0))
    body.addQuadCurve(to: pt(-0.154, 0.93), control: pt(-0.615, 0.419))
    body.addQuadCurve(to: pt(0.154, 0.93), control: pt(0, 1.07))
    body.addQuadCurve(to: pt(1, 0), control: pt(0.615, 0.419))
    body.closeSubpath()
    var slope = Path()
    slope.move(to: pt(0.077, 0.884))
    slope.addQuadCurve(to: pt(0.769, 0.093), control: pt(0.462, 0.465))
    slope.addLine(to: pt(0.231, 0.093))
    slope.closeSubpath()
    if icon.snow {
        var snow = Path()
        snow.move(to: pt(-0.423, 0.605))
        snow.addQuadCurve(to: pt(0, 1), control: pt(-0.154, 0.977))
        snow.addQuadCurve(to: pt(0.423, 0.605), control: pt(0.154, 0.977))
        snow.addLine(to: pt(0.192, 0.512))
        snow.addLine(to: pt(0, 0.628))
        snow.addLine(to: pt(-0.192, 0.512))
        snow.closeSubpath()
        return (body, slope, snow)
    }
    return (body, slope, nil)
}

/// 山アイコンを一度だけ描いておく図。方位盤の [Canvas] に symbols として渡し、描くときは貼るだけにする。
/// 図にしておくと、薄く描いたときもアイコン全体が一様に薄くなる(縁や斜面が本体から透けない)。
private struct PeakIconSymbol: View {
    let icon: PeakIcon
    let shadow: Bool

    /// 白い縁と影がはみ出す分の余白。山の頂は高さの 1.07 倍まで膨らむ。
    private static let pad: CGFloat = 3
    private static let shadowOffset: CGFloat = 1.5

    // 描画先に依存するシンボルは Canvas ごとに解決し、輪郭・斜面・雪の形は 3D を挟んでも使い回す。
    private static let paths = PeakIcon.allCases.map { icon in
        peakIconPaths(at: CGPoint(x: pad + icon.halfWidth, y: pad + icon.height * 1.1), icon: icon)
    }

    static let all = PeakIcon.allCases.flatMap { icon in [false, true].map { PeakIconSymbol(icon: icon, shadow: $0) } }

    var id: Int { icon.rawValue * 2 + (shadow ? 1 : 0) }
    private var bottom: CGFloat { Self.pad + icon.height * 1.1 }
    private var size: CGSize { CGSize(width: (Self.pad + icon.halfWidth) * 2, height: bottom + Self.pad + Self.shadowOffset) }
    /// 図の中で、山の位置(底辺の中点)に当たる点。
    var anchor: UnitPoint { UnitPoint(x: 0.5, y: bottom / size.height) }

    var body: some View {
        Canvas { ctx, _ in
            let paths = Self.paths[icon.rawValue]
            if shadow {
                ctx.fill(paths.body.offsetBy(dx: 0, dy: Self.shadowOffset), with: .color(shadowColor))
            }
            ctx.stroke(paths.body, with: .color(.white), style: StrokeStyle(lineWidth: 2.5, lineJoin: .round))
            ctx.fill(paths.body, with: .color(icon.color))
            ctx.fill(paths.slope, with: .color(icon.shade.opacity(0.35)))
            if let snow = paths.snow { ctx.fill(snow, with: .color(.white)) }
        }
        .frame(width: size.width, height: size.height)
        .tag(id)
    }
}

/// 眺望の画面の下部に出す、眺望の地点の印。方位盤の現在地の印(双眼鏡かポイント)を、白い丸の代わりに
/// 左上から光の当たった白い球に載せ、地面に落ちる影を添えて立体的に描く。大きさは方位盤と同じ。
/// 形は方位盤(`DialCanvasView` の drawBinoculars・drawObserverPoint)と同じ。Android の drawGroundMarker と同じ。
func drawGroundMarker(_ ctx: GraphicsContext, center: CGPoint, style: ObserverStyle) {
    let radius: CGFloat = style == .point ? observerPointRadius : 23
    // 地面に落ちる影。球の真下に、横長の楕円でぼかして描く。
    let shadowCenter = CGPoint(x: center.x, y: center.y + radius * 0.95)
    ctx.fill(
        Path(ellipseIn: CGRect(x: shadowCenter.x - radius * 1.1, y: shadowCenter.y - radius * 0.35, width: radius * 2.2, height: radius * 0.7)),
        with: .radialGradient(Gradient(colors: [Color.black.opacity(0.28), Color.black.opacity(0)]),
                              center: shadowCenter, startRadius: 0, endRadius: radius * 1.1)
    )
    // 左上から光が当たった球。明るい点から右下の縁へかげらせる。
    let sphere = Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
    ctx.fill(sphere, with: .radialGradient(
        Gradient(stops: [
            .init(color: .white, location: 0),
            .init(color: sphereMid, location: 0.55),
            .init(color: sphereEdge, location: 1),
        ]),
        center: CGPoint(x: center.x - radius * 0.35, y: center.y - radius * 0.4), startRadius: 0, endRadius: radius * 1.45
    ))
    ctx.stroke(Path(ellipseIn: CGRect(x: center.x - radius + 0.5, y: center.y - radius + 0.5, width: radius * 2 - 1, height: radius * 2 - 1)),
               with: .color(Color.black.opacity(0.2)), lineWidth: 1)
    if style == .point {
        let inner = radius * 22 / 46
        ctx.fill(Path(ellipseIn: CGRect(x: center.x - inner, y: center.y - inner, width: inner * 2, height: inner * 2)), with: .color(observerDot))
        return
    }
    let c = CGPoint(x: center.x, y: center.y + 1)
    func part(x: CGFloat, top: CGFloat, width: CGFloat, bottom: CGFloat, corner: CGFloat, color: Color, grow: CGFloat) {
        let rect = CGRect(x: c.x + x - width / 2 - grow, y: c.y + top - grow, width: width + grow * 2, height: bottom - top + grow * 2)
        ctx.fill(Path(roundedRect: rect, cornerRadius: corner + grow), with: .color(color))
    }
    func body(_ color: Color, grow: CGFloat) {
        for side: CGFloat in [-1, 1] {
            part(x: side * 10, top: -13, width: 15, bottom: 3, corner: 5, color: color, grow: grow) // 対物部
            part(x: side * 10, top: 1, width: 9, bottom: 12, corner: 3, color: color, grow: grow) // 接眼部
        }
        part(x: 0, top: -1, width: 8, bottom: 6, corner: 2, color: color, grow: grow) // ブリッジ
    }
    body(.white, grow: 2)
    body(binocularBody, grow: 0)
    ctx.fill(Path(ellipseIn: CGRect(x: c.x - 3, y: c.y + 2.5 - 3, width: 6, height: 6)), with: .color(binocularHinge))
    for side: CGFloat in [-1, 1] {
        let lens = CGPoint(x: c.x + side * 10, y: c.y - 10.5)
        ctx.fill(Path(ellipseIn: CGRect(x: lens.x - 5.5, y: lens.y - 2.5, width: 11, height: 5)), with: .color(lensBlue))
        ctx.fill(Path(ellipseIn: CGRect(x: lens.x - 3.5, y: lens.y - 1.5, width: 3, height: 1.4)), with: .color(.white.opacity(0.8)))
    }
}

/// 眺望の地点の印の球の、中ほどと縁の色。
private let sphereMid = Color(hex: 0xE6EAED)
private let sphereEdge = Color(hex: 0xAEB6BD)
