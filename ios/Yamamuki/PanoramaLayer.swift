// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import CoreImage
import CoreText
import SwiftUI
import UIKit
import YamamukiCore

/// 眺望の上に重ねる部品の置き方。Android の PanoramaChrome と同じ。
struct PanoramaChrome {
    /// 最上部に空の色の帯を敷くか。
    let skyBand: Bool
    /// 方位目盛りの幅が画面の幅に占める割合。中央に置く。
    let tapeShare: CGFloat
    /// 方位と標高の札の上端。方位目盛りはそのすぐ上に置く。
    let readoutTop: CGFloat
    /// 山名の札を置ける上端。
    let labelTop: CGFloat
    /// 画面の下端から、左右の下の丸いボタンの列の上端までの高さ。横画面プレビューには無いので nil。
    let buttonsHeight: CGFloat?
    /// 画面下端の余白(ホームバーなど)や下部の部品の分だけ、山名の札の下限を上げる高さ。
    var insetBottom: CGFloat = 0
    /// 方位目盛りと、方位と標高の札を描く倍率。縦画面では 1 のまま使い、横画面プレビューと動画の書き出し(`PanoramaExport`)では小さくする。
    var tapeZoom: CGFloat = 1
    /// 稜線の目安を置く高さ(`PanoramaScreen.horizonY`)。
    var skylineRatio = PanoramaScreen.skylineRatio

    /// 方位目盛りの下端から、方位と標高の札までの間(`drawHeadingReadout` が空ける)。
    static let readoutGap: CGFloat = 4

    /// 縦画面。ヘッダーの下に方位目盛り、その下に札を出す。`buttonsHeight` は、画面の下端から左右の下のボタンの列の上端までの高さ。
    static func portrait(buttonsHeight: CGFloat) -> PanoramaChrome {
        PanoramaChrome(
            skyBand: true, tapeShare: 1, readoutTop: CGFloat(DialGeometry.headerHeight + DialGeometry.tapeHeight) + readoutGap,
            labelTop: CGFloat(DialGeometry.chartTop), buttonsHeight: buttonsHeight)
    }
}

/// 眺望の山名の札の、前に描いたときからの続きの状態。描くたびに書き換えるが、画面を作り直すきっかけにはしない。
@MainActor
final class PanoramaLabelState {
    /// 山名のまわりの、タップを受ける幅。文字だけの小さな札でも押しやすいように広めにとる。
    private static let touch = 12.0

    private(set) var tracker = PanoramaLabelTracker(showFirstImmediately: true)
    private weak var grid: PanoramaGrid?

    fileprivate func prepare(_ next: PanoramaGrid?) {
        guard grid !== next else { return }
        grid = next
        tracker = PanoramaLabelTracker(showFirstImmediately: true)
        hits = []
    }
    /// 最後に描いた札のうち、タップを受けるもの(出す順)。
    fileprivate(set) var hits: [(box: CGRect, mountain: Mountain)] = []

    /// 札の少し外側までを含めて、`point` にある札の山を探す。
    func mountain(at point: CGPoint) -> Mountain? {
        let boxes = hits.map {
            PanoramaLabels.Area(left: Double($0.box.minX), top: Double($0.box.minY), right: Double($0.box.maxX), bottom: Double($0.box.maxY))
        }
        return PanoramaLabels.nearest(boxes, x: Double(point.x), y: Double(point.y), reach: Self.touch).map { hits[$0].mountain }
    }
}

/// 眺望の画像を、端末の向き `headingDeg` が画面の中央に来るように描き、見えている山に山名の札を付ける。
/// 画面の幅に入る方位の幅は `fovDeg`。縦は `verticalScale` 倍に強調し、地平線は稜線の目安が
/// 画面の中ほどに来る高さに置く。札は `PanoramaLabelTracker` で出し入れをなめらかにし、半分より濃く見えているものだけ
/// タップできる(`onMountainTap`)。札の外をタップすると `onBackgroundTap` を呼ぶ。
/// 上部にはヘディングアップの方位盤と同じ方位目盛りと、方位と標高(`altitudeM`。分からなければ出さない)の札を出す。
/// 目盛りの幅は `fovDeg` に合わせ、目盛りの方位と眺望の方位をそろえる。これらの置き方は `chrome` で決める(横画面プレビューでは
/// 目盛りを画面の中央に狭めて出す)。Android 版の PanoramaScene と同じ。
struct PanoramaSceneView: View {
    let image: PanoramaImage?
    /// 時間帯ごとの空と山肌の見た目。画像の空は透明なので後ろに空を描き、地面には色を重ねる(画像は作り直さない)。
    let tone: PanoramaTone
    /// `image` に重ねる、拡大して見えている範囲の細かい画像。
    let detail: PanoramaDetailImage?
    /// `image` を作り直すたびに変わる番号。
    let imageId: Int
    let visible: [PanoramaPeak]
    let headingDeg: Double
    let fovDeg: Double
    /// 景色を上下にずらす角度(`PanoramaAim.tiltDeg`)。
    var tiltDeg = 0.0
    /// ピンチするまでと比べた倍率(`PanoramaFrame.zoom`)。大きいほど、画面の中央に近い山の名前を先に出す(`PanoramaFocus`)。
    var zoom = 1.0
    let verticalScale: Double
    var perspective = true
    let altitudeM: Double?
    let maxPeaks: Int
    let textScale: Double
    let chrome: PanoramaChrome
    /// 一本指で横と縦に動かした量。一度ピンチしたら、全部の指を離すまで呼ばない(Android と同じ)。
    let onSwipe: (Double, Double) -> Void
    /// ピンチの、直前からの倍率と、二本指の中点の前と今の位置(この View の左上が原点)。方位の幅が変わったかを返す(限界に当たっていれば false)。
    let onZoom: (Double, CGPoint, CGPoint) -> Bool
    /// 拡大して見えている範囲を細かく描き直す。拡大していなければ nil で呼ぶ。
    let onDetail: (PanoramaView?) -> Void
    let onMountainTap: (Mountain) -> Void
    /// 最初の指が触れたとき(true)と、すべての指が離れたとき(false)に呼ぶ。
    var onTouch: (Bool) -> Void = { _ in }
    let fling: FlingRunner
    /// 手動モードか。方位モードではスワイプで向きを変えないので、その慣性も付けない(拡縮には付ける)。
    let canFling: () -> Bool
    /// 山名の札の外をタップしたとき。
    var onBackgroundTap: () -> Void = {}
    /// 指の操作を受け取るか。動画に書き出すとき(`PanoramaExport`)は受け取らない。
    var interactive = true

    /// 札の状態。動画の書き出しのように 1 コマずつ描くときは、同じものを渡し続け、`labelTimeMs` にそのコマの時刻を渡す。
    var labelState: PanoramaLabelState
    /// 札の濃さを決める時刻(ミリ秒)。nil なら端末の時計を使い、変わっている途中は画面の更新ごとに描き直す。
    var labelTimeMs: Double?

    @Environment(\.displayScale) private var displayScale
    /// 札の濃さや位置が変わっている途中か。
    @State private var labelsAnimating = false
    @State private var metalFailed = false

    /// 細かく描き直すきっかけ。
    private struct DetailKey: Equatable {
        let imageId: Int
        let view: PanoramaView?
    }

    /// 山名の文字・線と、その縁取りの色。夜は、明るい文字を紺で縁取る。
    private var labelText: Color { tone.dark ? Color(hex: 0xF2F5FA) : Color(hex: 0x2E3A40) }
    private var labelHalo: Color { tone.dark ? Color(hex: 0x0B1533) : .white }
    private static let leader: CGFloat = 10
    /// 札を出し始める、画面の横の端からの距離。端を行き来して点滅しないようにする。
    private static let labelEdgeMargin = 8.0
    /// 山頂が画面の横の端からこれだけ外に出るまで、消えかけの札を描く。
    private static let labelOutside = 80.0
    /// 眺望の画像の下端から、足もとを一様な色に変えるまでの高さ。
    private static let footFade: CGFloat = 48
    /// 山名の文字のまわりの余白。文字の縁取りが収まる幅にする。
    private static let padX: CGFloat = 3
    private static let padY: CGFloat = 1
    /// 山名の文字の縁取りの太さ。
    private static let halo: CGFloat = 1.6
    private static let tagMark = Color(hex: 0xE08A00)
    /// タグの印の幅と、山名との間。どちらも文字の行の高さに対する比。
    private static let tagMarkWidth: CGFloat = 0.65
    private static let tagMarkGap: CGFloat = 0.12

    var body: some View {
        GeometryReader { geometry in
            let size = geometry.size
            TimelineView(.animation(paused: labelTimeMs != nil || !labelsAnimating)) { _ in
                // 止まっているあいだの `TimelineView` の時刻は進まないので、描くときの時計を読む。
                let labels = layout(size, nowMs: labelTimeMs ?? CACurrentMediaTime() * 1000)
                ZStack {
                    if let image, interactive && perspective && !metalFailed && size.width > 0 && size.height > 0 {
                        let screen = screen(size)
                        let ridge = PanoramaDetail.ridgeWidth(base: image.view, requested: detailView(size),
                                                               screen: screen, displayScale: Double(displayScale))
                        let frame = PanoramaMetalFrame(image: image, detail: detail, screen: screen, height: size.height,
                                                       scale: displayScale, ridgeWidth: ridge, fade: Self.footFade, tone: tone)
                        Canvas { context, size in drawSky(context, size: size) }
                        PanoramaMetalSurface(frame: frame) { metalFailed = true }
                            .frame(width: size.width, height: size.height)
                        Canvas { context, size in
                            drawLabels(context, labels)
                            if chrome.skyBand { drawSkyBand(context, size: size) }
                            drawTape(context, size: size)
                        }
                    } else {
                        // 動画の書き出しでは ImageRenderer に取り込める Canvas だけで描く。
                        Canvas { context, size in
                            draw(&context, size: size, labels: labels)
                        }
                    }
                }
                .clipped() // 拡大してもステータスバーの裏に地形を描かない。
                .onChange(of: image != nil && labelState.tracker.animating) { labelsAnimating = $0 }
                .onAppear { labelsAnimating = image != nil && labelState.tracker.animating }
            }
            .overlay {
                if interactive {
                    DialTouchSurface(
                        originBottom: DialGeometry.originBottom,
                        fling: fling,
                        canFling: canFling,
                        pansVertically: { perspective || zoom > 1 },
                        onPan: { dx, dy, _ in onSwipe(dx, dy) },
                        onTransform: { scale, _, from, to, _ in
                            // 中点は、画面の下端から `originBottom` 上の中央を原点にして届く。
                            func point(_ p: PlanOffset) -> CGPoint {
                                CGPoint(x: size.width / 2 + p.x, y: size.height - DialGeometry.originBottom + p.y)
                            }
                            return onZoom(scale, point(from), point(to))
                        },
                        onTouch: onTouch
                    ) { point in
                        if let mountain = labelState.mountain(at: point) {
                            onMountainTap(mountain)
                        } else {
                            onBackgroundTap()
                        }
                    }
                }
            }
            .onAppear { onDetail(detailView(size)) }
            .onChange(of: DetailKey(imageId: imageId, view: detailView(size))) { onDetail($0.view) }
            .onDisappear { onDetail(nil) }
        }
    }

    /// 今の向きと拡大に合わせて細かく描く範囲。拡大していない・粗い下書きのときは nil。
    private func detailView(_ size: CGSize) -> PanoramaView? {
        guard let image, !image.preview else { return nil }
        let camera = PanoramaPerspective(screen(size), height: Double(size.height), enabled: perspective)
        let s = camera.source
        let scale = Double(displayScale)
        let pixels = PanoramaScreen(widthPx: s.widthPx * scale, headingDeg: s.headingDeg, pxPerDeg: s.pxPerDeg * scale,
                                    horizonY: s.horizonY * scale, verticalScale: s.verticalScale)
        return PanoramaDetail.view(base: image.view, screen: pixels, heightPx: camera.sourceHeight * scale, current: detail?.view)
    }

    /// 札 1 枚。
    private struct Label {
        let mountain: Mountain
        let text: LabelText
        let peak: CGPoint
        let box: CGRect
        /// 山頂へ線を引き、点を描くか(`PanoramaLabels.Placed.pointer`)。
        let pointer: Bool
        let alpha: Double
    }

    /// 札の山名と、その大きさ。
    private struct LabelText {
        let line: CTLine
        let tagged: Bool
        let width: CGFloat
        let height: CGFloat
        let ascent: CGFloat
        /// タグの印のために、山名の左に空ける幅。
        let markSpace: CGFloat
    }

    /// 山名の文字を測る。タグ(「日本百名山」など)のある山は、少し大きい太字にする。
    private func labelText(_ name: String, tagged: Bool) -> LabelText {
        let font = UIFont.systemFont(ofSize: (tagged ? 14 : 13) * textScale, weight: tagged ? .bold : .medium)
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: name, attributes: [
            .font: font,
            // 縁と文字を別の色で描けるよう、色は描くときに決める。
            NSAttributedString.Key(kCTForegroundColorFromContextAttributeName as String): true,
        ]))
        var ascent: CGFloat = 0, descent: CGFloat = 0
        let width = CGFloat(CTLineGetTypographicBounds(line, &ascent, &descent, nil))
        let height = ascent + descent
        return LabelText(line: line, tagged: tagged, width: width, height: height, ascent: ascent,
                         markSpace: tagged ? height * (Self.tagMarkWidth + Self.tagMarkGap) : 0)
    }

    private func screen(_ size: CGSize) -> PanoramaScreen {
        // 描画だけは、バネで一時的に広がったり狭まったりする幅をそのまま使う。
        let pxPerDeg = Double(size.width) / fovDeg
        let horizonY = baseHorizonY(size, pxPerDeg: pxPerDeg) + tiltDeg * pxPerDeg * verticalScale
        return PanoramaScreen(widthPx: Double(size.width), headingDeg: headingDeg, pxPerDeg: pxPerDeg, horizonY: horizonY,
                              verticalScale: verticalScale)
    }

    /// 景色を上下にずらす前の、地平線の高さ(画素)。
    private func baseHorizonY(_ size: CGSize, pxPerDeg: Double) -> Double {
        PanoramaScreen.horizonY(heightPx: Double(size.height), verticalPxPerDeg: pxPerDeg * verticalScale,
                                skylineDeg: image?.skylineDeg ?? .nan, skylineRatio: chrome.skylineRatio)
    }

    /// 画面に入る山の札を、出す順に測って並べる。
    private func layout(_ size: CGSize, nowMs: Double) -> [Label] {
        labelState.prepare(image?.grid)
        guard image != nil, size.width > 0 else {
            labelState.hits = []
            return []
        }
        let screen = screen(size)
        // 画面の端から出た札が消えきるまでは、少し外の山も渡す。
        let camera = PanoramaPerspective(screen, height: Double(size.height), enabled: perspective)
        let half = screen.fovDeg / 2 + max(5, Self.labelOutside / screen.pxPerDeg)
        let near = visible.filter { abs(Heading.delta(headingDeg, $0.peak.bearingDeg)) < min(half, 89) }
        // 拡大中は、画面の中央に近い山ほど先にする。
        let halfWidth = Double(size.width) / 2
        let shown = PanoramaFocus.order(near.map { p in
            let delta = Heading.delta(headingDeg, p.peak.bearingDeg)
            let peakY = camera.y(delta, p.angleDeg)
            return PanoramaFocus.Peak(
                priority: p.priority,
                distance: hypot(camera.x(delta) - halfWidth, peakY - Double(size.height) / 2) / halfWidth,
                shown: labelState.tracker.isShown(p.peak.mountain.id))
        }, zoom: zoom).map { near[$0] }
        let texts = shown.map { labelText($0.peak.mountain.name, tagged: !$0.peak.mountain.displayTags.isEmpty) }
        // 札の高さは、タグの有無によらず背の高い方(タグのある山)にそろえる。ばらばらだと、重ねるときにわずかに足りず段が余分に空く。
        let rowHeight = labelText("山", tagged: true).height // 高さを測るだけ。文言チェック対象外
        let candidates = zip(shown, texts).map { (p, text) in
            let delta = Heading.delta(headingDeg, p.peak.bearingDeg)
            let peakY = camera.y(delta, p.angleDeg)
            return PanoramaLabels.Candidate(
                x: camera.x(delta),
                bottom: peakY - Double(Self.leader),
                width: Double(text.width + text.markSpace + Self.padX * 2),
                height: Double(max(text.height, rowHeight) + Self.padY * 2),
                peakY: peakY
            )
        }
        // 札は上の方位の目盛りと、左右の丸いボタンに重ねない。
        let buttonAreas = chrome.buttonsHeight.map { height -> [PanoramaLabels.Area] in
            let top = Double(size.height - height), side = Double(DialView.mapButtonMargin + DialView.mapButtonSize)
            return [
                PanoramaLabels.Area(left: 0, top: top, right: side, bottom: Double(size.height)),
                PanoramaLabels.Area(left: Double(size.width) - side, top: top, right: Double(size.width), bottom: Double(size.height)),
            ]
        } ?? []
        let placedLabels = labelState.tracker.update(
            nowMs: nowMs, ids: shown.map(\.peak.mountain.id), candidates: candidates, widthPx: Double(size.width), maxCount: maxPeaks,
            // 上下に動かしただけでは並べ直さない(向きを変えたときと同じ)よう、ずらす前の地平線の高さを使う。
            layoutKey: [screen.pxPerDeg, baseHorizonY(size, pxPerDeg: screen.pxPerDeg), Double(size.width), Double(size.height), textScale],
            edgeMargin: Self.labelEdgeMargin,
            minTop: Double(chrome.labelTop), maxBottom: Double(size.height - chrome.insetBottom) - DialGeometry.originBottom,
            avoid: buttonAreas,
            // 縦画面の最上部は不透明な帯に隠れる。
            // 見下ろしているときは、方位目盛りの裏に入った遠くの山の札を、目盛りの下に並べない(見たい手前の景色を隠すため)。
            visibleTop: tiltDeg < 0 ? Double(chrome.labelTop) : chrome.skyBand ? DialGeometry.headerHeight : 0
        )
        let labels = placedLabels.map { placed in
            let c = candidates[placed.index]
            let p = shown[placed.index]
            return Label(
                mountain: p.peak.mountain,
                text: texts[placed.index],
                peak: CGPoint(x: c.x, y: c.peakY),
                box: CGRect(x: c.x - c.width / 2, y: placed.bottom - c.height, width: c.width, height: c.height),
                pointer: placed.pointer,
                alpha: placed.alpha
            )
        }
        // 消えかけの札はタップを受けない。
        labelState.hits = zip(placedLabels, labels).filter { $0.0.tappable }.map { ($0.1.box, $0.1.mountain) }
        return labels
    }

    private func draw(_ context: inout GraphicsContext, size: CGSize, labels: [Label]) {
        let view = image?.view ?? PanoramaView()
        drawSky(context, size: size)
        defer {
            if chrome.skyBand { drawSkyBand(context, size: size) }
            drawTape(context, size: size)
        }
        guard let image else { return }
        let screen = screen(size)
        let ridgeWidth = PanoramaDetail.ridgeWidth(base: view, requested: detailView(size), screen: screen, displayScale: Double(displayScale))
        let camera = PanoramaPerspective(screen, height: Double(size.height), enabled: perspective)
        let area = CGRect(origin: .zero, size: size)
        guard camera.sourceHeight > 0,
              let source = groundImage(image, view, camera.source, CGSize(width: size.width, height: camera.sourceHeight), ridgeWidth) else { return }
        let projected: CGImage
        if perspective {
            guard let result = Self.project(source, screen, camera, size, Double(displayScale)) else { return }
            projected = result
        } else {
            projected = source
        }
        func drawGround(_ context: inout GraphicsContext) {
            context.draw(Image(decorative: projected, scale: displayScale), in: area)
        }
        if tone.groundTintAlpha == 0 {
            drawGround(&context)
        } else {
            // 地面だけに時間帯の色を重ねる。透明な空に色が付かないよう、別の層に描いてから重ねる。
            context.drawLayer { layer in
                drawGround(&layer)
                layer.blendMode = .sourceAtop
                layer.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(hex: tone.groundTint).opacity(tone.groundTintAlpha)))
            }
        }
        drawLabels(context, labels)
    }

    private func drawLabels(_ context: GraphicsContext, _ labels: [Label]) {
        // 線と山頂の点は、山名より先にまとめて描く。山名には下地が無いので、山名に重なる部分は描かない。Android と同じ。
        var lines = context
        if !labels.isEmpty {
            var boxArea = Path()
            for label in labels { boxArea.addPath(Path(roundedRect: label.box, cornerRadius: 4)) }
            lines.clip(to: boxArea, options: .inverse)
        }
        // 大きく拡大していて札が山頂のすぐ下にあるときは、線も山頂の点も描かない。
        for label in labels where label.pointer {
            // 線は札の近い方の端まで引く(札が山頂より下にあるときは下へ)。
            var leader = Path()
            leader.move(to: label.peak)
            leader.addLine(to: CGPoint(x: label.peak.x, y: min(max(label.peak.y, label.box.minY), label.box.maxY)))
            lines.stroke(leader, with: .color(labelText.opacity(0.8 * label.alpha)), lineWidth: 1)
            lines.fill(Path(ellipseIn: CGRect(x: label.peak.x - 2.5, y: label.peak.y - 2.5, width: 5, height: 5)),
                       with: .color(labelText.opacity(0.8 * label.alpha)))
        }
        for label in labels {
            drawLabel(context, label)
        }
    }

    // Core Image は左下原点。出力の各画素から正距円筒画像上の位置を逆算する。
    private static let projectionContext = CIContext()
    private static let projection = CIWarpKernel(source: """
        kernel vec2 perspective(float center, float horizon, float focal, float originY, float pixels, float vertical) {
            vec2 p = destCoord();
            float dx = p.x - center;
            float angle = atan((p.y - horizon) / (length(vec2(focal, dx)) * vertical));
            return vec2(center + pixels * atan(dx / focal), originY + pixels * vertical * angle);
        }
        """)

    private static func project(_ image: CGImage, _ screen: PanoramaScreen, _ camera: PanoramaPerspective,
                                _ size: CGSize, _ scale: Double) -> CGImage? {
        let input = CIImage(cgImage: image)
        let area = CGRect(x: 0, y: 0, width: image.width, height: Int(ceil(Double(size.height) * scale)))
        let args: [Any] = [screen.widthPx * scale / 2, Double(area.height) - screen.horizonY * scale,
                           camera.focal * scale, Double(image.height) - camera.source.horizonY * scale,
                           screen.pxPerDeg * scale * 180 / Double.pi, screen.verticalScale]
        guard let output = projection?.apply(extent: area, roiCallback: { _, _ in input.extent },
                                             image: input.clampedToExtent(), arguments: args) else { return nil }
        return projectionContext.createCGImage(output, from: area)
    }

    /// 地形と稜線を同じ画像に重ねてから投影する。
    private func groundImage(_ image: PanoramaImage, _ view: PanoramaView, _ screen: PanoramaScreen,
                             _ size: CGSize, _ ridgeWidth: Double) -> CGImage? {
        let scale = screen.pxPerDeg * view.degPerPx
        let top = CGFloat(screen.y(view.topDeg)).rounded()
        let bottom = CGFloat(screen.y(view.bottomDeg)).rounded()
        let fullWidth = 360 * screen.pxPerDeg
        let detailArea = detail.map { d -> CGRect in
            let left = screen.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * screen.pxPerDeg
            let minX = left.rounded(), minY = screen.y(d.view.topDeg).rounded()
            return CGRect(x: minX, y: minY, width: (left + d.view.spanDeg * screen.pxPerDeg).rounded() - minX,
                          height: screen.y(d.view.bottomDeg).rounded() - minY)
        }
        let format = UIGraphicsImageRendererFormat()
        format.scale = displayScale
        format.preferredRange = .standard
        let terrain = UIGraphicsImageRenderer(size: size, format: format).image { renderer in
            let context = renderer.cgContext
            context.interpolationQuality = .low
            context.setShouldAntialias(false)
            context.saveGState()
            // 細かく描き直した画像の空も透明なので、重ねる所には粗い画像を描かない(粗い稜線が空に透けて見えるため)。
            if let detailArea {
                context.addRect(CGRect(origin: .zero, size: size))
                context.addRect(detailArea)
                context.clip(using: .evenOdd)
            }
            var chunkStart = 0
            for chunk in image.chunks {
                let left0 = screen.x(Double(chunkStart) * view.degPerPx)
                let resolved = UIImage(cgImage: chunk)
                for turn in -1...1 {
                    let left = left0 + Double(turn) * fullWidth
                    let right = left + Double(chunk.width) * scale
                    if right < 0 || left > Double(size.width) { continue }
                    let rect = CGRect(x: left, y: top, width: right - left, height: bottom - top)
                    resolved.draw(in: rect)
                    // 画像の下より下は、いちばん下の行を引き伸ばして足元の地面にする(その上に一様な色を重ねて縦縞を消す)。
                    if bottom < size.height, let row = chunk.cropping(to: CGRect(x: 0, y: chunk.height - 1, width: chunk.width, height: 1)) {
                        let floor = UIImage(cgImage: row)
                        floor.draw(in: CGRect(x: left, y: bottom, width: right - left, height: size.height - bottom + 1))
                    }
                }
                chunkStart += chunk.width
            }
            if let strokes = image.strokes {
                for turn in -1...1 {
                    let left = screen.x(view.leftDeg) + Double(turn) * fullWidth
                    strokes.draw(context, CGRect(x: left, y: top, width: fullWidth, height: bottom - top), size, CGFloat(ridgeWidth), displayScale)
                }
            }
            context.restoreGState()
            // 拡大しているときは、細かく描き直した範囲を重ねる。
            if let detail, let detailArea {
                UIImage(cgImage: detail.image).draw(in: detailArea)
                detail.strokes?.draw(context, detailArea, size, CGFloat(ridgeWidth), displayScale)
            }
            // 画像の下端から `footFade` のあいだに、引き伸ばした行の色から足もとの一様な色へ変え、その下は一様な色で塗る。
            // 1 行を引き伸ばしたままだと、列ごとの色の違いが縦縞の壁に見えるため。Android と同じ。
            if bottom < size.height {
                let foot = UIColor(Color(hex: image.footColor & 0xFFFFFF))
                let fadeEnd = bottom + Self.footFade
                let colors = [foot.withAlphaComponent(0).cgColor, foot.cgColor] as CFArray
                if let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: nil) {
                    context.drawLinearGradient(gradient, start: CGPoint(x: 0, y: bottom),
                                               end: CGPoint(x: 0, y: fadeEnd), options: .drawsAfterEndLocation)
                }
            }
        }
        return terrain.cgImage
    }

    /// 山名の札 1 枚。景色を隠さないよう下地は敷かず、空でも山肌でも読めるように文字を白く縁取る。
    /// タグのある山は、色だけに頼らず見分けられるよう、山名の左に金色の三角の印を付ける(文字も太字にしてある)。
    private func drawLabel(_ context: GraphicsContext, _ label: Label) {
        let text = label.text
        let left = label.box.minX + Self.padX
        if text.tagged {
            let width = text.height * Self.tagMarkWidth
            let half = width * 0.43
            var mark = Path()
            mark.move(to: CGPoint(x: left, y: label.box.midY + half))
            mark.addLine(to: CGPoint(x: left + width / 2, y: label.box.midY - half))
            mark.addLine(to: CGPoint(x: left + width, y: label.box.midY + half))
            mark.closeSubpath()
            context.stroke(mark, with: .color(labelHalo.opacity(label.alpha)), style: StrokeStyle(lineWidth: Self.halo * 2, lineJoin: .round))
            context.fill(mark, with: .color(Self.tagMark.opacity(label.alpha)))
        }
        // SwiftUI の Text は縁取れないので、Core Text で縁と文字を順に描く。
        context.withCGContext { cg in
            cg.setAlpha(label.alpha)
            // 画面は下向きが正、文字は上向きが正なので、文字だけ上下を返す。
            cg.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
            let origin = CGPoint(x: left + text.markSpace, y: label.box.midY - text.height / 2 + text.ascent)
            cg.setLineWidth(Self.halo * 2)
            cg.setLineJoin(.round)
            cg.setStrokeColor(UIColor(labelHalo).cgColor)
            cg.setTextDrawingMode(.stroke)
            cg.textPosition = origin
            CTLineDraw(text.line, cg)
            cg.setFillColor(UIColor(labelText).cgColor)
            cg.setTextDrawingMode(.fill)
            cg.textPosition = origin
            CTLineDraw(text.line, cg)
        }
    }

    /// 画像の後ろの空を描く。夜は星も散らす。Android の drawSky と同じ。
    private func drawSky(_ context: GraphicsContext, size: CGSize) {
        let screen = screen(size)
        guard let low = tone.skyStops.first, let high = tone.skyStops.last else { return }
        let span = high.elevationDeg - low.elevationDeg
        let stops = tone.skyStops.reversed().map {
            Gradient.Stop(color: Color(hex: $0.rgb), location: CGFloat((high.elevationDeg - $0.elevationDeg) / span))
        }
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
            Gradient(stops: stops), startPoint: CGPoint(x: 0, y: screen.y(high.elevationDeg)), endPoint: CGPoint(x: 0, y: screen.y(low.elevationDeg))))
        guard tone.dark else { return }
        let camera = PanoramaPerspective(screen, height: Double(size.height), enabled: perspective)
        for star in PanoramaStars.all {
            let delta = Heading.delta(headingDeg, star.bearingDeg)
            guard abs(delta) <= screen.fovDeg / 2 else { continue }
            let y = camera.y(delta, star.elevationDeg)
            guard y >= 0, y <= Double(size.height) else { continue }
            let x = camera.x(delta)
            guard x >= 0, x <= Double(size.width) else { continue }
            context.fill(Path(ellipseIn: CGRect(x: x - star.radius, y: y - star.radius, width: star.radius * 2, height: star.radius * 2)),
                         with: .color(.white.opacity(star.alpha)))
        }
    }

    /// 縦画面の最上部、方位盤のヘッダーと同じ高さに敷く、空の色だけの不透明な帯。配布版ではこの上に広告を出し、眺望は帯の下から見せる。
    /// ステータスバーの裏の色から、帯のすぐ下に見える空の色へなだらかにつなぎ、境目を目立たせない。Android の drawSkyBand と同じ。
    private func drawSkyBand(_ context: GraphicsContext, size: CGSize) {
        let height = CGFloat(DialGeometry.headerHeight)
        let screen = screen(size)
        let belowDeg = (screen.horizonY - Double(height)) / (screen.pxPerDeg * screen.verticalScale)
        let below = Color(hex: tone.sky(belowDeg) & 0xFFFFFF)
        context.fill(Path(CGRect(x: 0, y: 0, width: size.width, height: height)),
                     with: .linearGradient(Gradient(colors: [Color(hex: tone.bandTop), below]), startPoint: .zero, endPoint: CGPoint(x: 0, y: height)))
    }

    /// `chrome` の位置に、方位目盛りと、方位と標高の札を描く(ヘディングアップの方位盤と同じ見た目)。
    /// 目盛りの幅が画面より狭いときも、目盛りの方位の真下にその方位の景色が来る。
    private func drawTape(_ context: GraphicsContext, size: CGSize) {
        var tape = context
        let tapeHeight = CGFloat(DialGeometry.tapeHeight)
        let zoom = chrome.tapeZoom
        let tapeSize = CGSize(width: size.width * chrome.tapeShare / zoom, height: size.height / zoom)
        tape.translateBy(x: size.width * (1 - chrome.tapeShare) / 2, y: chrome.readoutTop - (PanoramaChrome.readoutGap + tapeHeight) * zoom)
        tape.scaleBy(x: zoom, y: zoom)
        let halfFov = screen(size).fovDeg * .pi / 360
        let share = Double(chrome.tapeShare)
        let half = perspective ? atan(tan(halfFov) * share) : halfFov * share
        drawHeadingTape(tape, size: tapeSize, tapeHeight: tapeHeight, headingDeg: headingDeg,
                        spanDeg: half * 360 / .pi, dark: tone.dark, perspective: perspective)
        drawHeadingReadout(tape, size: tapeSize, tapeHeight: tapeHeight, headingDeg: headingDeg, altitudeM: altitudeM,
                           fontSize: CGFloat(15 * textScale), panelOpacity: 0.5, dark: tone.dark)
    }
}
