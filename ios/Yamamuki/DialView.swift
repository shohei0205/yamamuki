// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Combine
import SwiftUI
import UIKit
import YamamukiCore

/// 方位盤の画面。位置情報の許可、現在地、方位をつないで [DialCanvasView] に渡す。
struct DialView: View {
    @ObservedObject var model: DialModel
    @ObservedObject private var fling: FlingRunner

    init(model: DialModel) {
        self.model = model
        self.fling = model.fling
    }

    @Environment(\.scenePhase) private var scenePhase
    /// 背景に貼る地表の画像。
    @StateObject private var surfaceLayer = SurfaceLayerModel()
    /// 地形データを選んでいるときに、方位盤の代わりに出す眺望。
    @StateObject private var panorama = PanoramaModel()
    /// 右下の「更新」を押した回数。押すたびに今の現在地から眺望を作り直す。
    @State private var panoramaRefresh = 0
    /// 眺望の画面の幅に入れる方位の幅(°)。ピンチで変える。ピンチするまでは nil で、眺望に合わせて決める
    /// (`panoramaInitialFov`)。
    @State private var panoramaFov: Double?
    /// 拡大中に景色を上下にずらした角度(`PanoramaAim.tiltDeg`)。方位の幅と同じく、縦画面と横画面プレビューで別に持つ。
    @State private var panoramaTilt = 0.0
    /// 眺望の山名の札の、出し入れの途中の状態。
    @State private var panoramaLabels = PanoramaLabelState()
    /// 眺望の下部中央のバーの左端のアイコンで開く、横画面プレビュー。方位の幅は、画面の形が違うので縦画面とは別に持つ。
    @State private var landscapeRequested = false
    @State private var landscapeFov: Double?
    @State private var landscapeTilt = 0.0
    /// 横画面プレビューの下部中央のバーを出している。触れたら出し、指を離してしばらくしたら隠す(`touchPreview`)。
    @State private var previewBarShown = false
    @State private var previewBarTask: Task<Void, Never>?
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControl
    /// 縦の強調の倍率。画面のタップで切り替えると誤作動しやすいので、今は切り替えず 1 倍に固定する。
    private let panoramaExaggeration = PanoramaScreen.verticalExaggeration
    /// 眺望の手動モードで見ている向き。nil なら端末の向きに合わせる(方位モード)。2D にすると方位モードに戻す。
    @State private var panoramaManualHeading: Double?
    @State private var hintOpacity = 1.0
    @State private var bearingHint: (origin: MapCenter, aim: PanoramaAim, distanceKm: Double)?
    /// 手動モードから方位モードへ戻す途中の向き。戻していなければ nil。
    @State private var panoramaReturnHeading: Double?
    @State private var panoramaReturnTask: Task<Void, Never>?
    /// 選んだ山は ID で持ち、表示中の一覧から引く。歩いて現在地が変わると距離も更新される。
    @State private var selectedId: String?
    @State private var showSettings = false
    @State private var showSurfaceData = false
    @State private var showObserver = false
    /// 眺望の地点の詳細を開いている。
    @State private var showPanoramaOrigin = false
    #if DEBUG
    /// 飛行ベンチマークを出しているあいだの、始めたときの眺望。
    @State private var benchmark: FlightBenchmark?
    #endif
    /// 眺望の下部の、検索した山の札をタップしたときに開く、その山の詳細。
    @State private var showViewpointDetail = false
    /// 重なる山をまとめた代表の山をタップしたときの一覧。ID で持ち、表示中の一覧から引く。
    @State private var groupIds: [String]?
    /// 検索ボタンや山を押したときの方位盤の高さ。検索や山の詳細から山頂へ移るときに、山頂を中央に置くのに使う
    /// (検索画面のキーボードやシートの影響を受けないよう、開く前に覚える)。
    @State private var viewpointCanvasHeight = 0.0
    /// 左上の検索した山の札の高さ。案内(状態表示)を札の下から並べるのに使う。
    @State private var viewpointLabelHeight: CGFloat = 0
    /// 画面下端から、左右の下の段のボタンの下端までの高さ。双眼鏡(描画原点)の高さを決めるのに使う。
    @State private var buttonsBottomInset: CGFloat = 0
    /// 下部中央の 2D/3D の切り替えの高さ。出していなければ 0。
    @State private var viewModeHeight: CGFloat = 0
    /// 今の時間帯(日本時間)。眺望の時間帯を「自動」にしているときに使う。
    @State private var currentTimeOfDay = TimeOfDay.at(Date())

    /// 眺望の時間帯ごとの見た目。
    private var panoramaTone: PanoramaTone { .of(model.settings.panoramaTime.at(currentTimeOfDay)) }

    var body: some View {
        GeometryReader { geometry in
            ZStack {
                dialGround.ignoresSafeArea()
                SurfaceLayerDriver(model: model, surface: model.surface, layer: surfaceLayer,
                    size: geometry.size, originBottom: originBottom, bottomBleed: geometry.safeAreaInsets.bottom)
                PanoramaDriver(model: model, surface: model.surface, panorama: panorama, refresh: panoramaRefresh,
                               headingDeg: panoramaHeading, canvasHeight: Double(geometry.size.height))
                // ステータスバーの裏は、ヘッダー(眺望では最上部の帯)の空の上端と同じ色で塗り、空がつながって見えるようにする。
                VStack(spacing: 0) {
                    (model.panorama ? Color(hex: panoramaTone.bandTop) : headerSkyTop).frame(height: geometry.safeAreaInsets.top)
                    Spacer()
                }
                .ignoresSafeArea()

                if benchmarkShown {
                    // 計測が乱れないよう、飛行ベンチマークのあいだは眺望を描かない。
                    Color.black.ignoresSafeArea()
                } else if model.panorama {
                    // 地形データを選んでいるときは、方位盤の代わりに、視点から端末を向けた方角に見える地形と山名(眺望)を出す。
                    // ピンチで見える方位の幅を変える。手動モードでは、横にスワイプして向きを変える(地図を動かす手動位置モードは使わない)。
                    // 拡大中は、どちらのモードでも縦にスワイプして景色を上下に動かす。
                    let frame = panoramaFrame(geometry)
                    let aim = frame.fit(panoramaAim(geometry))
                    PanoramaSceneView(
                        image: panorama.image,
                        tone: panoramaTone,
                        detail: panorama.detail,
                        imageId: panorama.imageId,
                        visible: panorama.visible,
                        headingDeg: panoramaHeading,
                        fovDeg: aim.fovDeg / fling.zoomPull.scale,
                        tiltDeg: frame.displayTilt(aim, pull: fling.tiltPull),
                        zoom: frame.zoom(fovDeg: aim.fovDeg),
                        verticalScale: panoramaExaggeration,
                        // 検索した山から見ているときは、現在地の標高を出さない(左上の札にその山を出す)。
                        // 横画面プレビューでは、標高は左下の地点の札に出す。
                        altitudeM: model.viewpoint == nil && !landscape ? model.observer?.mslAltitudeM : nil,
                        maxPeaks: model.settings.maxPeaks,
                        textScale: model.settings.textScale,
                        chrome: landscape ? previewChrome(geometry.safeAreaInsets, originHeight: previewOriginHeight)
                            : .portrait(buttonsHeight: geometry.safeAreaInsets.bottom + buttonsBottomInset + Self.mapButtonsHeight),
                        onSwipe: { dx, dy in
                            let before = panoramaAim(geometry)
                            let step = fling.tilt(dy, range: frame.travel(before))
                            lookAt(frame.swiped(before, dxPx: dx, dyPx: step, turns: panoramaManualHeading != nil))
                        },
                        onZoom: { zoom, from, to in
                            let before = panoramaAim(geometry)
                            let factor = fling.zoom(zoom, span: before.fovDeg, panorama: true)
                            let locked = fling.zoomPull.distance != 0
                            if locked && factor == 1 { return false }
                            let target = locked ? from : to
                            let next = frame.pinched(
                                before, zoom: factor, fromX: Double(from.x), fromY: Double(from.y),
                                toX: Double(target.x), toY: Double(target.y),
                                turns: panoramaManualHeading != nil)
                            if landscape { landscapeFov = next.fovDeg } else { panoramaFov = next.fovDeg }
                            lookAt(next)
                            return next.fovDeg != before.fovDeg
                        },
                        onDetail: { panorama.updateDetail($0) },
                        onMountainTap: { mountain in
                            viewpointCanvasHeight = Double(geometry.size.height)
                            selectedId = mountain.id
                        },
                        onTouch: touchPreview,
                        fling: model.fling,
                        canFling: { panoramaManualHeading != nil },
                        labelState: panoramaLabels
                    )
                    // 横画面プレビューは画面いっぱいに描く。
                    .ignoresSafeArea(edges: landscape ? .all : .bottom)
                } else {
                    DialCanvasView(
                        headingDeg: model.displayHeading,
                        mountains: model.mountains,
                        rangeKm: model.rangeKm,
                        summit: model.summit,
                        // 検索位置モードでは、選んだ山頂を専用の山頂アイコンで描き、山名は左上の札に出すので横には出さない。
                        searched: model.viewpoint != nil,
                        altitudeM: model.observer?.mslAltitudeM,
                        maxPeaks: model.settings.maxPeaks,
                        textScale: model.settings.textScale,
                        gridStyle: model.settings.gridStyle,
                        observerStyle: model.settings.observerStyle,
                        // 双眼鏡の位置。検索位置モードでは選んだ山頂。
                        observerLocation: model.observer,
                        viewportLocation: model.location,
                        compassHeading: model.heading ?? model.displayHeading,
                        headingUp: !model.exploring,
                        tapeHidden: manualChrome ? 1 : 0,
                        // 視野の扇は、現在地に戻り終えてから出す。
                        viewFanAlpha: model.exploring ? 0 : 1,
                        bottomBleed: geometry.safeAreaInsets.bottom,
                        originBottom: originBottom,
                        surface: surfaceLayer.image,
                        // 通信して取る地図は、取れるまで(圏外など)距離の帯を残す。
                        surfaceShown: surfaceLayer.shown && (!surfaceLayer.online || surfaceLayer.image != nil),
                        mapShown: mapShown,
                        fling: model.fling,
                        canFling: { model.exploring },
                        // 方位モードでは地図を回せず、拡大・縮小しかしないので、設定が「別々」でもそのまま使う。
                        separatesPinch: { model.exploring && model.settings.pinchMode == .separate },
                        bearingHint: bearingHint,
                        hintOpacity: hintOpacity,
                        onPan: { model.onPan(dx: $0, dy: $1, chartHeight: $2) },
                        onTransform: {
                            let rangeKm = model.rangeKm
                            let zoom = fling.zoom($0, span: rangeKm, panorama: false, midpoint: $2)
                            let angle = fling.mapRotation.step($1, pull: fling.zoomPull)
                            // バネが伸びている間は、拡縮の中心を動かさずにその周りで回す。
                            let anchor = fling.zoomPull.anchor
                            if anchor != nil && zoom == 1 && angle == 0 { return false }
                            model.onTransform(zoom: zoom, rotation: angle, previous: anchor ?? $2, midpoint: anchor ?? $3, chartHeight: $4)
                            return model.rangeKm != rangeKm
                        },
                        onMountainTap: {
                            viewpointCanvasHeight = Double(geometry.size.height)
                            selectedId = $0.mountain.id
                        },
                        onGroupTap: {
                            viewpointCanvasHeight = Double(geometry.size.height)
                            groupIds = $0.map(\.mountain.id)
                        },
                        // 現在地を取れる前は出す値がないので開かない。
                        onObserverTap: { if model.gpsLocation != nil { showObserver = true } }
                    )
                    .animation(modeAnimation, value: manualChrome)
                    .animation(modeAnimation, value: model.exploring)
                    .task(id: bearingHint?.aim) {
                        guard bearingHint != nil else { return }
                        do {
                            try await Task.sleep(nanoseconds: UInt64(PanGeometry.fanHoldMs) * 1_000_000)
                            withAnimation(.linear(duration: Double(PanGeometry.fanFadeMs) / 1000)) { hintOpacity = 0 }
                            try await Task.sleep(nanoseconds: UInt64(PanGeometry.fanFadeMs) * 1_000_000)
                            bearingHint = nil
                        } catch { return }
                    }
                }

                // 配布版では、ヘッダーの中央にバナー広告(320×50)を出す(Ads.enabled)。
                // 横画面プレビューは、低い画面で眺望を広く見せるため、広告を出さない。
                if Ads.enabled && !landscape {
                    VStack {
                        AdBanner()
                            .frame(width: 320, height: 50)
                            .padding(.top, (CGFloat(DialGeometry.headerHeight) - 50) / 2)
                        Spacer()
                    }
                }

                if landscape {
                    // 横画面プレビューには、設定・検索・更新・2D/3D の切り替えなどのボタンを出さない。
                    previewOverlay(geometry)
                } else {
                    if model.settings.peakDataAsked && !model.hasLocationPermission {
                        PermissionRequest(denied: model.authorization == .denied || model.authorization == .restricted) {
                            model.requestLocationPermission()
                        }
                    } else if model.hasLocationPermission {
                        VStack {
                            // 方位センサーの精度が低いと、方位が数十度ずれたまま別の山の名前を出してしまうので、上部で知らせる。
                            StatusLine(
                                // 方位が無効なあいだは方位の値が届かないので、値の有無にかかわらず出す。
                                message: model.headingAccuracyLow ? Strings.text("dial_heading_accuracy_low") : nil,
                                // 距離の円が文字の後ろを通っても読めるよう、方位の札と同じ淡い白の札にする。
                                labeled: true,
                                mapShown: mapShown
                            )
                            // 「正確な位置情報」がオフだと位置が数 km ずれて近くの山の名前を取り違えるので、上部で知らせる。
                            // 検索位置モードでは現在地を使わないので出さない。
                            if !model.preciseLocation && model.viewpoint == nil {
                                StatusLine(message: Strings.text("dial_location_approximate"), labeled: true, mapShown: mapShown)
                                PeakDataLabel(
                                    text: Strings.text("dial_location_precise_enable"),
                                    identifier: "preciseLocationLabel",
                                    systemImage: "location.fill"
                                ) {
                                    // 断られたあとは許可の画面が出ないことがあるので、設定アプリの「正確な位置情報」へ案内する。
                                    if model.preciseLocationDeclined {
                                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                                    } else {
                                        model.requestPreciseLocation()
                                    }
                                }
                            }
                            StatusLine(message: statusMessage, labeled: mapShown || model.panorama, mapShown: mapShown)
                            // 下書きが出たらメッセージと停止ボタンを消す。
                            if model.panorama, let progress = panorama.stopProgress, panorama.image == nil {
                                ProgressStatusLine(message: Strings.text("panorama_building"), progress: progress)
                            } else if model.panorama && panorama.failed && panorama.progress == nil {
                                StatusLine(message: Strings.text("panorama_no_terrain"), labeled: true, mapShown: false)
                            }
                            // 古いデータのままでも使えるので、自動では取り直さず、いつ取りに行くかは利用者に任せる。
                            // どちらも設定の「更新を確認」と同じ流れにする(新しい版の大きさを見せて確認する。圏外なら通信せずに知らせる)。
                            if model.peakDataMissing {
                                // 初回のダウンロードを「あとで」にしたときに、設定画面を探さなくても取得できるようにする。
                                StatusLine(message: Strings.text("dial_peak_data_missing"), labeled: mapShown || model.panorama, mapShown: mapShown)
                                PeakDataLabel(text: Strings.text("dial_peak_data_download"), identifier: "peakDataDownloadLabel") {
                                    model.updatePeakData()
                                }
                            } else if model.peakDataRefreshNeeded {
                                PeakDataLabel(text: Strings.text("peak_data_refresh_needed"), identifier: "peakDataRefreshLabel") {
                                    model.updatePeakData()
                                }
                            } else if model.peakDataUpdateLabelShown {
                                // 設定で自動の確認をオンにしたときに、新しい版が見つかったら出す。
                                PeakDataLabel(text: Strings.text("peak_data_update_found"), identifier: "peakDataUpdateLabel") {
                                    model.updatePeakData()
                                }
                            }
                            Spacer()
                        }
                        .padding(.top, statusTop)
                        .padding(.horizontal, 16)
                    }

                    // 手動位置モードでは、方位目盛りの代わりに左上の向きの表示と右上のコンパスを左右から出す。どちらもヘッダーの下に置く。
                    VStack {
                        HStack(alignment: .top) {
                            // 眺望では上部に方位目盛りと方位・標高の札を出す(PanoramaSceneView)ので、左上には検索した山だけを出す。
                            // 眺望では、検索した山の札は下部中央に出す。
                            if manualChrome {
                                // 検索位置モードでは、手動位置モードと見分けられるよう、向きの代わりに選んだ山の札を出す。
                                Group {
                                    if let viewpoint = model.viewpoint {
                                        ViewpointLabel(mountain: viewpoint, headingDeg: model.heading, textScale: model.settings.textScale)
                                            .background(GeometryReader { proxy in
                                                Color.clear.preference(key: ViewpointLabelHeightKey.self, value: proxy.size.height)
                                            })
                                    } else {
                                        headingLabel
                                    }
                                }
                                .transition(.move(edge: .leading).combined(with: .opacity))
                            }
                            Spacer()
                            if manualChrome {
                                // 北が上なら地図を端末の向きに合わせ、それ以外なら北を上にする。方位が未取得なら北を上にするだけ。
                                let tapFacesDevice = model.heading != nil
                                    && PanGeometry.compassTapFacesDevice(heading: model.displayHeading)
                                Button {
                                    let width = Double(geometry.size.width), height = Double(geometry.size.height)
                                    if tapFacesDevice {
                                        model.faceDevice(canvasWidth: width, canvasHeight: height)
                                    } else {
                                        model.faceNorth(canvasWidth: width, canvasHeight: height)
                                    }
                                } label: {
                                    CompassIndicator(heading: model.lockedHeading ?? model.heading)
                                }
                                .buttonStyle(.plain)
                                .disabled(model.location == nil || Double(geometry.size.height) <= DialGeometry.chartInsetFor(originBottom: Double(originBottom)))
                                .accessibilityLabel(Strings.text(tapFacesDevice ? "compass_face_device" : "compass_face_north"))
                                .transition(.move(edge: .trailing).combined(with: .opacity))
                            }
                        }
                        Spacer()
                    }
                    // 眺望では、方位目盛りと方位の札の下に置く。
                    .padding(.top, viewpointLabelTop)
                    .padding(.horizontal, 8)
                    .animation(modeAnimation, value: manualChrome)
                    .onPreferenceChange(ViewpointLabelHeightKey.self) { viewpointLabelHeight = $0 }

                    VStack(spacing: 0) {
                        Spacer()
                        HStack(alignment: .bottom, spacing: 0) {
                            bottomButtons
                                .padding(.leading, 8)
                            Spacer(minLength: 0)
                            // 眺望を作った地点を、下部の左右のボタンの間に、方位盤の現在地の印を斜め上から見たように描いて出す。
                            // タップすると、その地点の緯度経度・標高・今の現在地からの距離を出す。
                            // 検索した山から見ているときはその山の札(タップで山の詳細)、現在地から見ているときは
                            // 方位盤の現在地の印を立体的に描いたもの(タップで眺望の地点の詳細)。Android と同じ。
                            // その下に、方位盤(2D)と眺望(3D)の切り替えを、左右の下の段のボタンと下端をそろえて置く
                            // (印の中心が方位盤の双眼鏡の位置のあたりに来る)。
                            VStack(spacing: 0) {
                                if model.panorama, panorama.image != nil {
                                    // 札の文字が、左右の丸いボタン(端から 16pt、幅 56pt)に重ならない幅にする。
                                    panoramaOrigin(labelWidth: min(260, geometry.size.width - 160))
                                    // 2D/3D の切り替えとの間をあけ、押し間違えにくくする。
                                    .padding(.bottom, viewModeHeight > 0 ? 14 : 0)
                                }
                                ViewModeControl(
                                    surface: model.surface,
                                    settings: model.settings,
                                    panorama: model.panorama,
                                    manual: panoramaManualHeading != nil,
                                    // 左右の丸いボタンとの間を 4pt ずつあける。
                                    maxWidth: geometry.size.width - (Self.mapButtonMargin + Self.mapButtonSize + 4) * 2,
                                    alertsEnabled: !sheetShown,
                                    // 2D にした直後の、消えていく途中のアイコンは押しても何もしない。
                                    onOpenLandscape: { if model.panorama { landscapeRequested = true } },
                                    onToggleMode: togglePanoramaMode,
                                    onToggleView: { toggleViewMode(geometry) }
                                )
                            }
                            // 下端は左右の下の段のボタンとそろう。双眼鏡の高さを決めるため、画面下端からの高さを測る。
                            .background(GeometryReader { proxy in
                                Color.clear.preference(key: ButtonsBottomKey.self,
                                                       value: geometry.size.height - proxy.frame(in: .named(dialSpace)).maxY)
                            })
                            // 長い山名の札の帯の端が、左右のボタンの上に重ならないようにする。
                            .zIndex(-1)
                            Spacer(minLength: 0)
                            VStack(alignment: .trailing, spacing: Self.mapButtonGap) {
                                // 山の検索。どちらのモードからでも使える。
                                RoundButton(label: Strings.text("search_open"), iconColor: searchButtonIconColor) {
                                    Image(systemName: "magnifyingglass")
                                } action: {
                                    viewpointCanvasHeight = Double(geometry.size.height)
                                    model.openSearch()
                                }
                                .disabled(Double(geometry.size.height) <= DialGeometry.chartInsetFor(originBottom: Double(originBottom)))
                                .padding(.trailing, 8)

                                if model.panorama {
                                    panoramaActionButton
                                } else {
                                    Button {
                                        // 検索位置モードは手動位置モードへ、手動位置モードはヘディングアップへ、ヘディングアップは手動位置モードへ。
                                        if model.viewpoint != nil {
                                            model.leaveViewpoint()
                                        } else if model.exploring {
                                            model.resetCenter()
                                        } else {
                                            model.enterManual()
                                        }
                                    } label: {
                                        Image(systemName: model.exploring ? "scope" : "location.north.fill")
                                            .font(.system(size: 26, weight: .medium))
                                            .foregroundStyle(modeButtonEnabled(geometry) ? modeButtonIconColor : Color.gray.opacity(0.4))
                                            .frame(width: 56, height: 56)
                                            .background(Circle().fill(Color.white))
                                            .shadow(color: .black.opacity(0.2), radius: 4, y: 2)
                                }
                                .buttonStyle(.plain)
                                .disabled(!modeButtonEnabled(geometry))
                                .accessibilityLabel(Strings.text(model.exploring ? "map_mode_to_heading_up" : "map_mode_to_manual"))
                                .accessibilityValue(Strings.text(model.viewpoint != nil ? "map_mode_search"
                                    : model.exploring ? "map_mode_manual" : "map_mode_heading_up"))
                                .padding(.trailing, 8)
                                }

                            }
                        }
                        HStack {
                            Spacer(minLength: 0)
                            // 2D と 3D で共通の 2 行分を確保し、ボタンの位置をそろえる。
                            ZStack(alignment: .bottomTrailing) {
                                Text("©\n©").font(.caption2).hidden()
                                attributionText(geometry)
                            }
                        }
                        .padding(.top, 12)
                    }
                    .padding(8)
                }
                #if DEBUG
                benchmarkLayer
                #endif
            }
            .coordinateSpace(name: dialSpace)
            .onPreferenceChange(ButtonsBottomKey.self) { buttonsBottomInset = $0 }
            .onPreferenceChange(ViewModeHeightKey.self) { viewModeHeight = $0 }
            // 画面が回り終えたら、方位を測る基準の辺を合わせる。
            .onChange(of: geometry.size.width > geometry.size.height) { _ in model.updateHeadingOrientation() }
        }
        .onChange(of: originBottom) { model.originBottom = Double($0) }
        .onChange(of: model.panorama) { on in
            keepSurface = false
            // 2D と 3D を切り替えたら、慣性の動きは続けない(Android と同じ)。
            model.fling.stop()
            guard !on else { return }
            panoramaReturnTask?.cancel()
            panoramaReturnHeading = nil
            panoramaManualHeading = nil
            landscapeRequested = false
        }
        .onChange(of: landscape) {
            // 画面を切り替えたら、慣性の動きは続けない(Android と同じ)。
            model.fling.stop()
            // 横画面プレビューは、バーを隠した状態から始める。
            previewBarTask?.cancel()
            previewBarShown = false
            ScreenOrientation.setLandscape($0)
        }
        .homeIndicatorHidden(landscape && !previewBarVisible)
        #if PROMO_EXPORT
        .task {
            if #available(iOS 16, *), PanoramaExport.isRequested { await PanoramaExport.run(exportPanorama) }
            if #available(iOS 16, *), DroneExport.isRequested { await DroneExport.run(model) }
        }
        #endif
        .onAppear {
            model.start()
            autoCheckSurface()
        }
        // 1 分ごとと、アプリに戻ったときに確かめ直す。
        .task(id: scenePhase) {
            while scenePhase == .active, !Task.isCancelled {
                currentTimeOfDay = TimeOfDay.at(Date())
                try? await Task.sleep(nanoseconds: 60_000_000_000)
            }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                model.start()
                autoCheckSurface()
            } else {
                model.stop()
            }
        }
        // 屋外で山を見比べている間に画面が消えないようにする(設定で選んだときだけ)。
        // @Published は購読した時点の値も流すので、起動時の設定もここで反映される。
        .onReceive(model.$settings.map(\.keepScreenOn).removeDuplicates()) { on in
            UIApplication.shared.isIdleTimerDisabled = on
        }
        // シートを開いている間は、ダウンロードの確認と通信の失敗の知らせをシートの中身からだけ出す。下の画面からも
        // 出そうとすると、シートの上に出た知らせとぶつかり、知らせがシートごと閉じてしまう。
        .peakDataAlerts(model, presents: !sheetShown)
        // シートを開いている間は下の画面からアラートを出せないので、シートの中身にも付ける。
        .sheet(isPresented: $showSettings) {
            SettingsView(model: model).peakDataAlerts(model)
        }
        .sheet(isPresented: $showSurfaceData) {
            SurfaceDataView(model: model).peakDataAlerts(model)
        }
        .sheet(item: selectedMountain) { nearby in
            // 横画面プレビューは見るだけの画面なので、別の山頂へは移らない。
            MountainDetailView(nearby: nearby, viewpoint: model.viewpoint, current: model.gpsLocation, onGoToSummit: landscape ? nil : {
                selectedId = nil
                goToSummit(nearby.mountain)
            })
            .peakDataAlerts(model)
        }
        .sheet(isPresented: showGroup) {
            PeakGroupView(peaks: group, viewpoint: model.viewpoint, current: model.gpsLocation) {
                groupIds = nil
                goToSummit($0)
            }
            .peakDataAlerts(model)
        }
        // 開いている間も歩けば値が更新される。
        .sheet(isPresented: $showObserver) {
            ObserverDetailView(model: model).peakDataAlerts(model)
        }
        .sheet(isPresented: $showViewpointDetail) {
            if let viewpoint = model.viewpoint {
                // 選んだ山頂そのものなので、山頂からの距離と「山頂へ移動」は出さず、現在地からの距離を出す。
                MountainDetailView(nearby: NearbyMountain(mountain: viewpoint, distanceKm: 0, bearingDeg: 0), viewpoint: viewpoint,
                                   current: model.gpsLocation, onGoToSummit: nil)
                    .peakDataAlerts(model)
            }
        }
        .sheet(isPresented: $showPanoramaOrigin) {
            if let image = panorama.image {
                PanoramaOriginDetailView(latitude: image.latitude, longitude: image.longitude,
                                         elevationM: image.eyeM - TerrainPanorama.eyeAboveGroundM, current: model.gpsLocation)
                    .peakDataAlerts(model)
            }
        }
        .sheet(isPresented: showSearch) {
            MountainSearchView(model: model) { goToSummit($0) }
                .peakDataAlerts(model)
        }
    }

    private var benchmarkShown: Bool {
        #if DEBUG
        return benchmark != nil
        #else
        return false
        #endif
    }

    #if DEBUG
    /// 眺望の右上の、飛行ベンチマークを始めるボタンと、始めたあとの画面。ボタンは方位目盛りと方位の札の下に置く。
    @ViewBuilder private var benchmarkLayer: some View {
        if let benchmark {
            FlightBenchmarkView(benchmark: benchmark, attribution: surfaceAttribution(.none) ?? Strings.text("terrain_attribution")) {
                self.benchmark = nil
            }
            .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
            .onDisappear { UIApplication.shared.isIdleTimerDisabled = model.settings.keepScreenOn }
        } else if Features.flightBenchmark, model.panorama, !landscape, let image = panorama.image, !image.preview {
            VStack {
                HStack {
                    Spacer()
                    Button {
                        model.fling.stop()
                        benchmark = FlightBenchmark(image: image, headingDeg: panoramaHeading, tone: panoramaTone,
                                                    mountains: ([model.summit].compactMap { $0 } + model.mountains).map(\.mountain), maxPeaks: model.settings.maxPeaks,
                                                    textScale: model.settings.textScale)
                    } label: {
                        BenchmarkButtonLabel(systemImage: "play.fill", color: modeButtonIconColor)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Strings.text("benchmark_start"))
                    .accessibilityIdentifier("benchmarkStart")
                }
                Spacer()
            }
            .padding(.top, CGFloat(DialGeometry.chartTop) + 8)
            .padding(.horizontal, 8)
        }
    }
    #endif

    /// 選んだ山頂を中心にした検索位置モードに移る。
    private func goToSummit(_ mountain: Mountain) {
        model.showFromMountain(mountain, canvasHeight: viewpointCanvasHeight)
    }

    /// 右下のモード切替ボタンを押せるか。検索位置モードからは、現在地が分からなくても抜けられるようにする。
    private func modeButtonEnabled(_ geometry: GeometryProxy) -> Bool {
        model.viewpoint != nil
            || (model.hasLocationPermission && model.gpsLocation != nil && Double(geometry.size.height) > DialGeometry.chartInsetFor(originBottom: Double(originBottom)))
    }

    /// 検索画面のシート。下に引いて閉じたときも、読み込んだ山を手放す。
    private var showSearch: Binding<Bool> {
        Binding(
            get: { model.search != nil },
            set: { if !$0 { model.closeSearch() } }
        )
    }

    /// いずれかのシートを開いている。
    private var sheetShown: Bool {
        showSettings || showSurfaceData || selectedMountain.wrappedValue != nil || showGroup.wrappedValue || showObserver
            || showPanoramaOrigin || showViewpointDetail || showSearch.wrappedValue
    }

    /// 手動位置モードの表示(上部の目盛りを隠し、向きの表示とコンパスを出す)。現在地へ戻り始めたらすぐ戻す。眺望では出さない。
    private var manualChrome: Bool { model.exploring && !model.returning && !model.panorama }

    /// 眺望の右下のボタン。方位盤のモード切替と同じ位置に置き、そのときにできることを 1 つだけ出す。
    /// - 作っているあいだ: 進み具合を輪で出し、輪の中に停止の印を描く。押すと作るのをやめる(時間のかかる端末向け)。
    /// - 検索した山から見ているとき: 照準マーク。押すと現在地へ戻る(山は動かないので、作り直す必要が無い)。
    /// - 現在地から見ているとき: 丸い矢印。押すと今の現在地から作り直す。
    ///
    /// Android と同じ。
    private var panoramaActionButton: some View {
        let building = panorama.stopProgress != nil
        let searching = model.viewpoint != nil
        let enabled = building || searching || model.gpsLocation != nil
        return Button {
            if building {
                panorama.cancel()
            } else if searching {
                model.leaveViewpoint()
            } else {
                panoramaRefresh += 1
            }
        } label: {
            Group {
                if let progress = panorama.stopProgress {
                    ZStack {
                        Circle().stroke(modeButtonIconColor.opacity(0.25), lineWidth: 3)
                        Circle().trim(from: 0, to: progress).stroke(modeButtonIconColor, lineWidth: 3).rotationEffect(.degrees(-90))
                        // 停止の印。押すと作るのをやめる。
                        RoundedRectangle(cornerRadius: 2).fill(modeButtonIconColor).frame(width: 10, height: 10)
                    }
                    .frame(width: 26, height: 26)
                } else {
                    Image(systemName: searching ? "scope" : "arrow.clockwise")
                        .font(.system(size: 26, weight: .medium))
                        .foregroundStyle(enabled ? modeButtonIconColor : Color.gray.opacity(0.4))
                }
            }
            .frame(width: 56, height: 56)
            .background(Circle().fill(Color.white))
            .shadow(color: .black.opacity(0.2), radius: 4, y: 2)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .accessibilityLabel(Strings.text(building ? "panorama_cancel" : searching ? "panorama_leave_viewpoint" : "panorama_refresh"))
        .padding(.trailing, 8)
    }

    /// 左右の下の丸いボタンの大きさと、画面の端からの間、縦に並べたボタンの間。Android と同じ。
    static let mapButtonSize: CGFloat = 56
    static let mapButtonMargin: CGFloat = 16
    private static let mapButtonGap: CGFloat = 12
    /// 左右の下のボタンの列(2 つずつ)の高さ。山名の札も、ここを避けて並べる。
    private static let mapButtonsHeight = mapButtonSize * 2 + mapButtonGap

    private func toggleViewMode(_ geometry: GeometryProxy) {
        // 眺望の作成後に移動していても、見ていた地点を使う。作成中なら視点を直接使う。
        bearingHint = nil
        hintOpacity = 1
        if model.panorama, panoramaManualHeading != nil {
            let origin = panorama.image.map { MapCenter($0.latitude, $0.longitude) }
                ?? model.observer.map { MapCenter($0.latitude, $0.longitude) }
            if let origin {
                var aim = panoramaAim(geometry)
                aim.fovDeg /= fling.zoomPull.scale
                let distance = panoramaLabels.farthestKm(in: panorama.image?.grid) ?? Double(model.settings.panoramaDistanceKm)
                bearingHint = (origin, aim, distance)
            }
        }
        model.surface.setPanorama(!model.panorama)
    }

    /// 眺望で今見ている向き。
    private var panoramaHeading: Double { panoramaManualHeading ?? panoramaReturnHeading ?? model.heading ?? 0 }

    /// 眺望の方位モードと手動モードを切り替える。手動モードは、切り替えたときに見えている向き(ふだんは端末の向き)から始める。
    /// 方位モードへは急に切り替えず、見ていた向きから端末の向きまで、近い方へ約 0.5 秒で回す(2D で現在地へ戻るときと同じ)。
    private func togglePanoramaMode() {
        // 2D にした直後の、消えていく途中のボタンは押しても何もしない(次に 3D にしたとき手動モードで始まってしまうため)。
        guard model.panorama else { return }
        panoramaReturnTask?.cancel()
        model.fling.stop()
        guard let start = panoramaManualHeading else {
            panoramaManualHeading = panoramaHeading
            panoramaReturnHeading = nil
            return
        }
        panoramaReturnHeading = start
        panoramaManualHeading = nil
        panoramaReturnTask = Task { @MainActor in
            var turn = HeadingTurn(start: start, target: model.heading ?? 0)
            _ = await DialModel.animateTurn { progress in
                let heading = turn.heading(target: model.heading ?? 0, progress: progress)
                panoramaReturnHeading = progress < 1 ? heading : nil
                return true
            }
        }
    }

    /// ヘディングアップと手動位置モードを切り替えるときの、方位目盛り・コンパス・視野の扇の動き。
    private let modeAnimation = Animation.easeInOut(duration: 0.35)

    /// 手動位置モードの左上に出す、端末の向きと現在地の標高。
    /// ヘディングアップの方位目盛りの下の札と同じ見た目(淡い白の札、方位は濃い色、標高は灰色)にする。
    private var headingLabel: some View {
        let parts = model.heading.map { readoutParts(headingDeg: $0, altitudeM: model.observer?.mslAltitudeM) }
        let text = parts.map {
            Text($0.direction).foregroundColor(tapeInk) + Text($0.altitude).foregroundColor(tapeSubtle)
        } ?? Text(Strings.text("dial_heading_loading")).foregroundColor(tapeInk)
        return text
            .font(.system(size: 15 * model.settings.textScale, weight: .bold))
            .padding(.horizontal, 12)
            .padding(.vertical, 3)
            .background(Capsule().fill(Color.white.opacity(mapShown ? mapPanelOpacity : 0.5)))
    }

    /// 地図(地理院タイル)を背景に描いている。地図の上で読みにくい文字に、半透明の白い下地を敷く。
    private var mapShown: Bool { surfaceLayer.online && surfaceLayer.image != nil }

    /// 山データと同じ時機に、取得済みの地表データのタイプ(「低精細」「標準」)に更新があるかを確かめる(同じく 30 日おき)。
    @MainActor private func autoCheckSurface() {
        model.surface.settleSelection()
        model.surface.autoCheck()
    }

    /// 左下: 地表データと設定。右下のモード切替ボタンと同じ見た目にする。
    private var bottomButtons: some View {
        VStack(alignment: .leading, spacing: Self.mapButtonGap) {
            // 地表データ(方位盤の背景)の選択画面を、設定の上のボタンから開く。
            SurfaceDataButton(surface: model.surface, autoCheck: model.settings.autoCheckPeakData) {
                showSurfaceData = true
            }
            RoundButton(label: Strings.text("settings_title"), iconColor: settingsButtonIconColor) {
                Image(systemName: "gearshape.fill")
            } action: {
                showSettings = true
            }
        }
    }

    /// 方位盤の双眼鏡(描画原点)の画面下端からの高さ。下部中央に 2D/3D の切り替えを出しているときはその上に載せ、
    /// 出していなければ左右の下の段のボタンの少し上に置く(Android と同じ)。眺望の地点の印も同じ高さに来る。
    private var originBottom: CGFloat {
        guard buttonsBottomInset > 0 else { return CGFloat(DialGeometry.originBottom) }
        return buttonsBottomInset + (viewModeHeight > 0 ? viewModeHeight + 42 : 16)
    }

    /// ピンチするまでの眺望の方位の幅(°)。画像の下端を双眼鏡の高さに合わせる(Android と同じ)。
    /// 起動直後は前回の位置で眺望を作ることがあるので、最初の 1 枚で確定せず、眺望を作り直すたびに合わせる。
    /// 眺望は画面下端の余白の裏まで描くので、その高さも入れる。
    private func panoramaInitialFov(_ geometry: GeometryProxy) -> Double {
        guard let image = panorama.image else { return PanoramaScreen.defaultFovDeg }
        let bleed = Double(geometry.safeAreaInsets.bottom)
        if landscape { return previewInitialFov(image, size: fullSize(geometry), bottomInset: bleed) }
        return PanoramaScreen.initialFov(
            widthPx: Double(geometry.size.width), heightPx: Double(geometry.size.height) + bleed,
            bottomInsetPx: Double(originBottom) + bleed, skylineDeg: image.skylineDeg, bottomDeg: image.view.bottomDeg,
            verticalScale: panoramaExaggeration)
    }

    /// 横画面プレビューの、ピンチするまでの方位の幅(°)。広く見せるため、縦画面の既定の幅より狭めない。
    private func previewInitialFov(_ image: PanoramaImage, size: CGSize, bottomInset: Double) -> Double {
        PanoramaScreen.initialFov(
            widthPx: Double(size.width), heightPx: Double(size.height),
            bottomInsetPx: bottomInset + Double(Self.previewMargin + Self.previewOriginCenter),
            skylineDeg: image.skylineDeg, bottomDeg: image.view.bottomDeg, verticalScale: panoramaExaggeration,
            minDeg: PanoramaScreen.defaultFovDeg, maxDeg: PanoramaScreen.maxFovDeg,
            skylineRatio: PanoramaScreen.landscapeSkylineRatio)
    }

    /// スワイプとピンチで見る所を決めるための、画面の大きさと眺望の上下の範囲。眺望は画面下端の余白の裏まで描くので、その高さも入れる。
    private func panoramaFrame(_ geometry: GeometryProxy) -> PanoramaFrame {
        let image = panorama.image
        let bleed = Double(geometry.safeAreaInsets.bottom)
        let size = landscape ? fullSize(geometry) : CGSize(width: geometry.size.width, height: geometry.size.height + geometry.safeAreaInsets.bottom)
        return PanoramaFrame(
            widthPx: Double(size.width), heightPx: Double(size.height),
            bottomInsetPx: bleed + Double(landscape ? Self.previewMargin + Self.previewOriginCenter : originBottom),
            skylineDeg: image?.skylineDeg ?? .nan, highestDeg: image?.highestDeg ?? .nan, bottomDeg: image?.view.bottomDeg ?? .nan,
            initialFovDeg: panoramaInitialFov(geometry),
            skylineRatio: landscape ? PanoramaScreen.landscapeSkylineRatio : PanoramaScreen.skylineRatio,
            verticalScale: panoramaExaggeration)
    }

    /// 今の画面の向きで、眺望で見ている所。
    private func panoramaAim(_ geometry: GeometryProxy) -> PanoramaAim {
        PanoramaAim(headingDeg: panoramaHeading, fovDeg: (landscape ? landscapeFov : panoramaFov) ?? panoramaInitialFov(geometry),
                    tiltDeg: landscape ? landscapeTilt : panoramaTilt)
    }

    /// 眺望で見る所を変える。方位モードの向きは端末で決まるので、向きは手動モードのときだけ変える。
    private func lookAt(_ aim: PanoramaAim) {
        if panoramaManualHeading != nil { panoramaManualHeading = aim.headingDeg }
        if landscape { landscapeTilt = aim.tiltDeg } else { panoramaTilt = aim.tiltDeg }
    }

    /// 横画面プレビューを出している。
    private var landscape: Bool { model.panorama && landscapeRequested }

    /// 横画面プレビューの下部中央のバーを、最後に指を離してから隠すまでの秒数。Android と同じ。
    private static let previewBarSeconds = 4.0

    /// 横画面プレビューの下部中央のバーを見せるか。画面に触れて出す操作に気づきにくいので、VoiceOver とスイッチコントロールでは隠さない。
    private var previewBarVisible: Bool { previewBarShown || voiceOver || switchControl }

    /// 横画面プレビューに触れた(`down`)か、指をすべて離した。触れているあいだはバーを出したままにし、離してしばらくしたら隠す。
    private func touchPreview(down: Bool) {
        guard landscape else { return }
        previewBarTask?.cancel()
        previewBarShown = true
        guard !down else { return }
        previewBarTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: UInt64(Self.previewBarSeconds * 1_000_000_000))
            if !Task.isCancelled { previewBarShown = false }
        }
    }

    /// 余白(カメラの切り欠きやホームバーの裏)も入れた画面の大きさ。
    private func fullSize(_ geometry: GeometryProxy) -> CGSize {
        let insets = geometry.safeAreaInsets
        return CGSize(width: geometry.size.width + insets.leading + insets.trailing,
                      height: geometry.size.height + insets.top + insets.bottom)
    }

    /// 横画面プレビューの寸法。Android と同じ。
    private static let previewMargin: CGFloat = 8
    /// ピンチするまでの方位の幅を決めるときに、眺望の画像の下端を合わせる高さ(左下の地点の札の中ほど)。
    private static let previewOriginCenter: CGFloat = 30
    /// 方位目盛りの幅が、画面の幅に占める割合。中央に置く。
    private static let previewTapeShare: CGFloat = 0.5
    /// 方位目盛りと、方位と標高の札を描く倍率。眺望を邪魔しないよう、縦画面より小さくする。
    private static let previewTapeZoom: CGFloat = 0.7
    /// 山名の札と、左下の地点の札の間。
    private static let previewOriginGap: CGFloat = 2
    /// 左下の地点の札の高さ。見出しの有無や文字の大きさ、折り返しで変わるので、描いたものを測る。
    @State private var previewOriginHeight: CGFloat = 0
    /// 横画面プレビューの右下の出典の文字の大きさ。端末の設定の文字サイズに合わせて変わる。
    @ScaledMetric(relativeTo: .caption2) private var previewAttributionSize: CGFloat = 8

    /// 方位と標高の札の上端。方位目盛りはそのすぐ上に置く。`zoom` は目盛りと札を描く倍率。
    private static func previewReadoutTop(zoom: CGFloat) -> CGFloat {
        previewMargin + (CGFloat(DialGeometry.tapeHeight) + PanoramaChrome.readoutGap) * zoom
    }

    private func previewLabelTop(zoom: CGFloat) -> CGFloat {
        Self.previewReadoutTop(zoom: zoom) + 28 * CGFloat(model.settings.textScale) * zoom
    }

    private func previewChrome(_ insets: EdgeInsets, originHeight: CGFloat, zoom: CGFloat = previewTapeZoom) -> PanoramaChrome {
        // 左下の地点の札が山名の札のふだんの下限より上に出る分だけ、下限を上げる。
        let originTop = max(0, originHeight + Self.previewMargin + Self.previewOriginGap - CGFloat(DialGeometry.originBottom))
        return PanoramaChrome(
            skyBand: false, tapeShare: Self.previewTapeShare, readoutTop: insets.top + Self.previewReadoutTop(zoom: zoom),
            labelTop: insets.top + previewLabelTop(zoom: zoom), buttonsHeight: nil,
            insetBottom: insets.bottom + originTop,
            tapeZoom: zoom, skylineRatio: PanoramaScreen.landscapeSkylineRatio)
    }

    /// 横画面プレビューで眺望の上に重ねる部品。上部の札の下に案内、左下に眺望の地点、下部中央に縦画面へ戻る「×」と方位モードと
    /// 手動モードの切り替えのバー、右下に出典を置く。バーは触れたときだけ出す(`touchPreview`)。Android と同じ。
    @ViewBuilder private func previewOverlay(_ geometry: GeometryProxy) -> some View {
        VStack {
            StatusLine(message: model.headingAccuracyLow ? Strings.text("dial_heading_accuracy_low") : nil, labeled: true, mapShown: false)
            if let progress = panorama.stopProgress, panorama.image == nil {
                ProgressStatusLine(message: Strings.text("panorama_building"), progress: progress)
            } else if panorama.failed && panorama.progress == nil {
                StatusLine(message: Strings.text("panorama_no_terrain"), labeled: true, mapShown: false)
            }
            Spacer()
        }
        .padding(.top, previewLabelTop(zoom: Self.previewTapeZoom))
        .padding(.horizontal, 80)
        ZStack(alignment: .bottom) {
            Color.clear.allowsHitTesting(false)
            // 地点の札と出典が重ならないよう、バーの左右に分けて収める。
            HStack(alignment: .bottom, spacing: Self.previewMargin) {
                Group {
                    if let image = panorama.image {
                        previewOrigin(image).background(GeometryReader { box in
                            Color.clear
                                .onAppear { previewOriginHeight = box.size.height }
                                .onChange(of: box.size.height) { previewOriginHeight = $0 }
                        })
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // 隠しているあいだは部品ごと取り除き、押したり読み上げたりできないようにする。場所はあけておく。
                ZStack {
                    if previewBarVisible {
                        ViewModeBar(shown: true, landscape: true, manual: panoramaManualHeading != nil,
                                    onToggleOrientation: { landscapeRequested = false },
                                    onToggleMode: {
                                        togglePanoramaMode()
                                        touchPreview(down: false)
                                    }) { EmptyView() }
                            // ホームバーの分の余白も越えて、画面の下の外から出し入れする。
                            .transition(.offset(y: viewModeTouchHeight + Self.previewMargin + geometry.safeAreaInsets.bottom))
                    }
                }
                .frame(width: viewModeIconWidth * 2 + 6, height: viewModeBarHeight)
                .animation(.easeInOut(duration: 0.35), value: previewBarVisible)
                panoramaAttribution(.system(size: previewAttributionSize))
                    // 出典の上から触れても、バーを出せるようにする。
                    .allowsHitTesting(false)
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .padding(.horizontal, Self.previewMargin)
        }
        .padding(.bottom, Self.previewMargin)
    }

    #if PROMO_EXPORT
    /// 動画の素材での、眺望の上に重ねる部品の置き方。4K では小さくても読めるので、上部の方位目盛りと札を画面よりさらに小さく描く。
    /// 文字や線は動画の解像度で描くので、小さくてもぼやけない。空いた分だけ、山名の札を上まで置ける。
    /// 書き出しでは札の高さを測れないので、山名と緯度経度が 1 行ずつの札の高さを、文字の大きさから見積もる。
    private var promoChrome: PanoramaChrome {
        previewChrome(EdgeInsets(), originHeight: 62 + 41 * CGFloat(max(0, model.settings.textScale - 1)), zoom: 0.55)
    }

    /// 山頂から見た横画面プレビューを、1 コマずつ描いて動画に書き出す(`PanoramaExport`)。バーは描かない。
    @available(iOS 16, *)
    private func exportPanorama(_ job: PanoramaExport.Job, to url: URL, fps: Int) async throws {
        model.updateSettings { $0.onlineSurface = PanoramaExport.surface }
        guard model.settings.showSurface else {
            throw PanoramaExport.Failure(description: "オフラインデータを使わない設定です。開発版の地表のボタンで、オフラインデータを選んでください") // 文言チェック対象外
        }
        model.surface.setPanorama(true)
        // 3D の地形データを使えるときは、すぐに 3D になる(`PanoramaDriver`)。使えないときは、眺望を待ち続けずに知らせる。
        for _ in 0..<20 where !model.panorama { try await Task.sleep(nanoseconds: 500_000_000) }
        guard model.panorama else {
            throw PanoramaExport.Failure(description: "3D にできません。地形データをダウンロードして、開発版で 3D を表示できるか確かめてください") // 文言チェック対象外
        }
        let mountain = try await model.exportMountain(named: job.name, near: job.coordinate)
        PanoramaExport.log("  \(mountain.name) \(mountain.latitude),\(mountain.longitude) \(mountain.elevationM.map { "\($0) m" } ?? "標高不明")")
        model.showFromMountain(mountain, canvasHeight: 400)
        // 本番の眺望ができ、その山の周りの山データを読み終わるまで待つ。
        let deadline = Date().addingTimeInterval(360)
        while true {
            try await Task.sleep(nanoseconds: 500_000_000)
            if let image = panorama.image, !image.preview, panorama.progress == nil, !model.loading,
               image.latitude == mountain.latitude, image.longitude == mountain.longitude { break }
            if Date() > deadline { throw PanoramaExport.Failure(description: "6 分待っても眺望ができませんでした") } // 文言チェック対象外
        }
        await panorama.updateVisible(model.mountains.map(\.mountain))
        guard let image = panorama.image else { return }
        if PanoramaExport.surface != nil, !image.mapOnly {
            throw PanoramaExport.Failure(description: "地面に貼る地図をすべては取れませんでした") // 文言チェック対象外
        }

        let size = PanoramaExport.size
        let fov = previewInitialFov(image, size: size, bottomInset: 0)
        let movie = try PanoramaExport.Movie(url: url, fps: fps)
        let count = Int((job.seconds * Double(fps)).rounded())
        // 360° の画像は 4K には粗いので、見えている範囲を、30° ごとの区切りで描き直して重ねる。
        let step = 30.0
        var detail: PanoramaDetailImage?
        var drawnCenter: Double?
        // 札は出し入れに時間をかけるので、始めのコマから出ているよう、手前の 1 秒分を動画に入れずに描いておく。
        let labels = PanoramaLabelState()
        let lead = fps
        // 書き出しの途中で時間帯をまたいでも色が変わらないよう、始めの時間帯のまま描く。
        let tone = panoramaTone
        let began = Date()
        for i in -lead..<count {
            let heading = job.heading(at: Double(i) / Double(count))
            let center = (heading / step).rounded() * step
            if center != drawnCenter {
                detail = await panorama.exportDetail(center: center, spanDeg: fov + step + 2, factor: 4)
                drawnCenter = center
            }
            try await movie.append(ZStack {
                PanoramaSceneView(
                    image: image, tone: tone, detail: detail, imageId: 0, visible: panorama.visible, headingDeg: heading, fovDeg: fov,
                    verticalScale: panoramaExaggeration, altitudeM: nil, maxPeaks: model.settings.maxPeaks,
                    textScale: model.settings.textScale, chrome: promoChrome,
                    onSwipe: { _, _ in }, onZoom: { _, _, _ in false }, onDetail: { _ in }, onMountainTap: { _ in },
                    fling: model.fling, canFling: { false }, interactive: false,
                    labelState: labels, labelTimeMs: Double(i) * 1000 / Double(fps))
                HStack(alignment: .bottom) {
                    previewOrigin(image)
                    Spacer()
                    PanoramaExport.Credit(surface: PanoramaExport.surface, withCover: panorama.withSurface, peaks: model.dataset.attribution)
                }
                .padding(Self.previewMargin)
                .frame(maxHeight: .infinity, alignment: .bottom)
            }, record: i >= 0)
            if i >= 0, (i + 1) % (fps * 5) == 0 {
                PanoramaExport.log("  \(i + 1)/\(count) コマ(1 コマ \(Int(Date().timeIntervalSince(began) * 1000) / (i + 1 + lead)) ミリ秒)") // 文言チェック対象外
            }
        }
        try await movie.finish()
        PanoramaExport.log("  書き出しました: \(url.lastPathComponent)") // 文言チェック対象外
    }
    #endif

    /// 眺望を作った地点。検索した山から見ているときはその山の札(タップで山の詳細)、現在地から見ているときは
    /// 方位盤の現在地の印を立体的に描いたもの(タップで眺望の地点の詳細)。Android と同じ。
    /// 札の文字の幅は `labelWidth` まで。
    @ViewBuilder private func panoramaOrigin(labelWidth: CGFloat) -> some View {
        if let viewpoint = model.viewpoint {
            PanoramaViewpointCaption(mountain: viewpoint, textScale: CGFloat(model.settings.textScale)) { showViewpointDetail = true }
                .frame(maxWidth: labelWidth)
        } else {
            PanoramaOriginMarker(style: model.settings.observerStyle) { showPanoramaOrigin = true }
        }
    }

    /// 横画面プレビューの左下に出す、眺望を作った地点の札。
    private func previewOrigin(_ image: PanoramaImage) -> some View {
        let viewpoint = model.viewpoint
        return PanoramaPreviewOrigin(
            viewpointName: viewpoint?.name,
            latitude: viewpoint?.latitude ?? image.latitude, longitude: viewpoint?.longitude ?? image.longitude,
            elevationM: viewpoint != nil ? viewpoint?.elevationM : model.observer?.mslAltitudeM,
            groundM: image.eyeM - TerrainPanorama.eyeAboveGroundM,
            current: model.gpsLocation, textScale: CGFloat(model.settings.textScale))
            // 眺望を作り直して地点が変わったら、離れたかの判定をやり直す。
            .id("\(image.latitude),\(image.longitude),\(viewpoint?.id ?? "")")
    }

    private var canShowUnderlay: Bool {
        let selection = model.settings.surfaceSelection
        return selection.usesWaterUnderlay(datasetInstalled: model.surface.installed(selection.dataset))
    }

    private func visibleMap(_ geometry: GeometryProxy) -> MapCoverage.Visible {
        let layers = surfaceLayer.image
        guard surfaceLayer.online, let map = layers?.detail ?? layers?.preview, let coverage = map.coverage,
              let location = model.location ?? model.observer else { return .none }
        let center = MapCenter(location.latitude, location.longitude)
        let observer = model.observer.map { MapCenter($0.latitude, $0.longitude) } ?? center
        let top = Double(DialGeometry.headerHeight + DialGeometry.tapeHeight)
        let y = Double(geometry.size.height - originBottom)
        let shift = model.exploring ? model.fling.zoomPull.mapShift() : PlanOffset(x: 0, y: 0)
        return coverage.visible(map.frame, observer: observer, center: center, heading: model.displayHeading,
            width: Double(geometry.size.width), height: Double(geometry.size.height + geometry.safeAreaInsets.bottom) - top,
            originX: Double(geometry.size.width) / 2 + shift.x, originY: y - top + shift.y,
            pixelsPerKm: (y - Double(DialGeometry.chartTop)) / model.rangeKm * model.fling.zoomPull.scale)
    }

    @State private var keepSurface = false

    /// 縦画面の右下の出典。下地や圏外の地表が消えたときだけ、再表示に備えて 1 秒待つ。
    @ViewBuilder private func attributionText(_ geometry: GeometryProxy) -> some View {
        if model.panorama {
            panoramaAttribution(.caption2)
        } else {
            let visible = visibleMap(geometry)
            // 3D から戻った直後は、眺望用の地形がまだ shown に残っていることがある。
            let showingSurface = canShowUnderlay && !surfaceLayer.terrain && (surfaceLayer.online
                ? surfaceLayer.image?.underlay != nil && visible != .full : surfaceLayer.shown)
            let sources = visible.sources(includeSurface: showingSurface || (canShowUnderlay && keepSurface))
            plainAttribution(.caption2, panel: mapShown, sources: sources)
                .task(id: showingSurface) {
                    if !showingSurface && keepSurface {
                        do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { return }
                    }
                    if !Task.isCancelled { keepSurface = showingSurface }
                }
        }
    }

    /// 眺望の出典。景色を隠さないよう、下地を敷かずに白い文字で出し、明るい景色の上でも読めるよう影を付ける。
    /// 淡色地図・標準地図・陰影起伏図を貼っているあいだは、地面が明るく読みにくいので、2D の地図の上と同じ、白い下地と黒い文字にする。
    /// 横画面プレビューでは、縦画面より小さい文字(`previewAttributionSize`)にする。
    @ViewBuilder private func panoramaAttribution(_ font: Font) -> some View {
        if panorama.image?.map?.whitish == true {
            plainAttribution(font, panel: true)
        } else {
            attributionLines(font.weight(.medium), color: .white)
                .shadow(color: .black.opacity(0.8), radius: 1)
                .shadow(color: .black.opacity(0.5), radius: 2)
        }
    }

    /// 黒い文字の出典。`panel` なら、地図の上でも読めるよう、白い下地を敷く。
    private func plainAttribution(_ font: Font, panel: Bool, sources: MapCoverage.Sources = .none) -> some View {
        attributionLines(font, color: .black, sources: sources)
            .padding(.horizontal, panel ? 4 : 0)
            .background(RoundedRectangle(cornerRadius: 4).fill(Color.white.opacity(panel ? attributionPanelOpacity : 0)))
    }

    private func attributionLines(_ font: Font, color: Color, sources: MapCoverage.Sources = .none) -> some View {
        VStack(alignment: .trailing, spacing: 0) {
            if let source = surfaceAttribution(sources) {
                attributionLine(source, font: font, color: color)
            }
            attributionLine(model.dataset.attribution, font: font, color: color)
        }
    }

    private func surfaceAttribution(_ sources: MapCoverage.Sources) -> String? {
        if !model.panorama && model.settings.onlineSurface != nil {
            switch sources {
            case .none: return nil
            case .map: return Strings.text("online_surface_attribution")
            case .surface: return Strings.text("surface_attribution")
            case .both: return Strings.text("online_water_attribution")
            }
        }
        guard surfaceLayer.shown else { return nil }
        return Strings.text(surfaceLayer.terrain && !panorama.withSurface ? "terrain_attribution" : "surface_attribution")
    }

    /// 端末の文字サイズで 1 行分を確保し、幅が足りない行だけ文字を縦横同じ比率で縮める。読み上げには全文を渡す。
    private func attributionLine(_ value: String, font: Font, color: Color) -> some View {
        let text = Text(verbatim: value).font(font)
        return text.foregroundColor(.clear)
            .lineLimit(1)
            .overlay {
                Canvas { context, size in
                    let line = context.resolve(text.foregroundColor(color))
                    let width = line.measure(in: CGSize(width: CGFloat.greatestFiniteMagnitude, height: .greatestFiniteMagnitude)).width
                    guard width > 0 else { return }
                    context.translateBy(x: size.width, y: size.height / 2)
                    let ratio = min(1, size.width / width)
                    context.scaleBy(x: ratio, y: ratio)
                    context.draw(line, at: .zero, anchor: .trailing)
                }
                .accessibilityHidden(true)
            }
            .accessibilityLabel(Text(verbatim: value))
    }

    /// 左上の札(検索した山・手動位置モードの向き)の上端。眺望では方位目盛りと方位の札の下、2D ではヘッダーの下。
    private var viewpointLabelTop: CGFloat {
        CGFloat(model.panorama ? DialGeometry.chartTop : DialGeometry.headerHeight) + 8
    }

    /// 上部の案内(状態表示)の上端。検索した山の札を出しているときは、案内がその下に隠れないよう、札の下から並べる
    /// (2D・眺望とも。Android と同じ)。
    private var statusTop: CGFloat {
        // 眺望では、検索した山の札は下部中央に出すので、上部の案内は動かさない。
        let labelShown = model.viewpoint != nil && manualChrome
        guard labelShown, viewpointLabelHeight > 0 else { return CGFloat(DialGeometry.chartTop) }
        return max(CGFloat(DialGeometry.chartTop), viewpointLabelTop + viewpointLabelHeight + 8)
    }

    /// 取り直しで一覧から消えたら選択も解く(シートが閉じる)。
    private var selectedMountain: Binding<NearbyMountain?> {
        Binding(
            get: {
                guard let id = selectedId else { return nil }
                return model.mountains.first { $0.mountain.id == id }
                    ?? model.summit.flatMap { $0.mountain.id == id ? $0 : nil }
            },
            set: { if $0 == nil { selectedId = nil } }
        )
    }

    /// まとめた山のうち、今の一覧にある山。取り直しで消えた山は除く。
    private var group: [NearbyMountain] {
        (groupIds ?? []).compactMap { id in model.mountains.first { $0.mountain.id == id } }
    }

    /// 取り直しで一覧の山がすべて消えたら、一覧のシートを閉じる。
    private var showGroup: Binding<Bool> {
        Binding(
            get: { groupIds != nil && !group.isEmpty },
            set: { if !$0 { groupIds = nil } }
        )
    }

    private var statusMessage: String? {
        if model.location == nil { return Strings.text("dial_status_locating") }
        if model.heading == nil { return Strings.text("dial_status_waiting_heading") }
        if model.peakDataUpdating { return Strings.text("dial_status_fetching") }
        if model.loading { return Strings.text("dial_status_loading") }
        // 取得半径(表示範囲より広い)の中に未取得の区画があると incomplete になる。欠けているのはたいてい取得半径の外縁なので、周辺に保存済みの山があれば「周辺の一部」と言う。
        let missing = Strings.text(model.mountains.isEmpty && model.summit == nil ? "dial_status_no_data_here" : "dial_status_partial_data")
        // 山データを取り込んでいないときは、下のダウンロードのボタンと一緒に知らせるので、ここでは出さない。
        if model.incomplete { return model.peakDataMissing ? nil : missing }
        return nil
    }
}

/// 通信に失敗したら画面中央で知らせる。方位を待つ表示などに隠れて気づけないことがないようにする。
private struct FetchErrorAlert: ViewModifier {
    @ObservedObject var model: DialModel
    /// この画面から知らせを出す。シートの下になっている画面では false にする。
    var enabled = true

    func body(content: Content) -> some View {
        content.alert(
            Strings.text("peak_data_error_title"),
            isPresented: Binding(
                get: { enabled && model.fetchErrorMessage != nil },
                set: { if !$0 { model.dismissFetchError() } }
            )
        ) {
            Button(Strings.text("peak_data_error_retry")) { model.retryAfterFetchError() }
            Button(Strings.text("common_close"), role: .cancel) { model.dismissFetchError() }
        } message: {
            Text(model.fetchErrorMessage ?? "")
        }
    }
}

/// 新しい山データを作った日と大きさを知らせ、ダウンロードするかを聞く(初回の問い合わせのあとと、設定画面の確認から)。
private struct PeakDataOfferAlert: ViewModifier {
    @ObservedObject var model: DialModel
    /// この画面から確認を出す。シートの下になっている画面では false にする。
    var enabled = true

    func body(content: Content) -> some View {
        content.alert(
            Strings.text("peak_data_offer_title"),
            // 閉じるのはボタンの答えだけで行う(閉じる通知で「あとで」と扱うと、ダウンロードのボタンより先に届いたときに取り消してしまう)。
            isPresented: Binding(
                get: { enabled && model.peakDataOffer != nil },
                set: { _ in }
            )
        ) {
            Button(Strings.text("peak_data_offer_later"), role: .cancel) { model.answerPeakDataOffer(download: false) }
            Button(Strings.text("peak_data_offer_download")) { model.answerPeakDataOffer(download: true) }
        } message: {
            if let first = model.peakDataOfferFirst {
                Text(Strings.format("peak_data_offer_message_first", first.label, detail))
            } else {
                Text(Strings.format("peak_data_offer_message", detail))
            }
        }
    }
}

private extension PeakDataOfferAlert {
    /// 確認の 2 行目。データを作った日が版の文字列から読めなければ、大きさだけを出す。
    var detail: String {
        guard let manifest = model.peakDataOffer?.manifest else { return "" }
        let size = byteSizeText(Int64(manifest.sizeBytes))
        guard let date = manifest.releaseDate else { return Strings.format("peak_data_offer_size", size) }
        return Strings.format("peak_data_offer_detail", date, size)
    }
}

private extension View {
    /// 触っていないあいだ、端末のホームバーも隠す(iOS 16 以降)。触れると OS が出す。
    @ViewBuilder func homeIndicatorHidden(_ hidden: Bool) -> some View {
        if #available(iOS 16, *) { persistentSystemOverlays(hidden ? .hidden : .automatic) } else { self }
    }

    /// 山データの通信に関わる知らせ(ダウンロードの確認と、通信の失敗)。
    func peakDataAlerts(_ model: DialModel, presents: Bool = true) -> some View {
        modifier(PeakDataOfferAlert(model: model, enabled: presents)).modifier(FetchErrorAlert(model: model, enabled: presents))
    }
}

/// 設定ボタンのアイコンの色(緑)。
private let settingsButtonIconColor = Color(hex: 0x43A047)
/// 山データの更新などを知らせるラベルのアイコンの色(橙)。
private let peakDataLabelIconColor = Color(hex: 0xFB8C00)
/// モード切替ボタンのアイコンの色(青)。
private let modeButtonIconColor = Color(hex: 0x1A73E8)
/// 2D/3D の切り替えの、選んでいない方の字の色(灰色)。
private let mapButtonGray = Color(hex: 0x5F6368)
/// 山の検索ボタンのアイコンの色(紫)。
private let searchButtonIconColor = Color(hex: 0x8E24AA)

/// 方位盤の下の角に置く丸いボタン。右下のモード切替ボタンと同じく、白地に影を付けて地図の上でも見分けやすくする。
/// アイコンはボタンごとに色を変える([iconColor])。
private struct RoundButton<Content: View>: View {
    let label: String
    let iconColor: Color
    @ViewBuilder let content: () -> Content
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            content()
                .font(.system(size: 26, weight: .medium))
                .foregroundStyle(iconColor)
                .tint(iconColor)
                .frame(width: 56, height: 56)
                .background(Circle().fill(Color.white))
                .shadow(color: .black.opacity(0.2), radius: 4, y: 2)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

/// 方位磁針のアイコン。丸い枠の中に、右上を指す針を描き、北の半分を塗る(Android と同じ形)。色は前景の色を使う。
private struct CompassIcon: View {
    var body: some View {
        Canvas { context, size in
            let u = size.width / 28
            context.stroke(Path(ellipseIn: CGRect(x: 2 * u, y: 2 * u, width: 24 * u, height: 24 * u)),
                           with: .foreground, lineWidth: 2 * u)
            var north = Path()
            north.move(to: CGPoint(x: 20.4 * u, y: 7.6 * u))
            north.addLine(to: CGPoint(x: 15.8 * u, y: 15.8 * u))
            north.addLine(to: CGPoint(x: 12.2 * u, y: 12.2 * u))
            north.closeSubpath()
            var south = Path()
            south.move(to: CGPoint(x: 7.6 * u, y: 20.4 * u))
            south.addLine(to: CGPoint(x: 12.2 * u, y: 12.2 * u))
            south.addLine(to: CGPoint(x: 15.8 * u, y: 15.8 * u))
            south.closeSubpath()
            context.fill(north, with: .foreground)
            context.stroke(south, with: .foreground, lineWidth: 1.5 * u)
        }
    }
}

/// 山を映した横長の端末のアイコン(横画面プレビューを開く)。Android と同じ形。色は前景の色を使う。
private struct PhoneIcon: View {
    var body: some View {
        Canvas { context, size in
            let u = size.width / 28
            let frame = CGRect(x: 2 * u, y: 6 * u, width: 24 * u, height: 16 * u)
            context.stroke(Path(roundedRect: frame, cornerRadius: 3 * u), with: .foreground, lineWidth: 2 * u)
            let points: [(CGFloat, CGFloat)] = [(5, 19), (11, 10), (14.5, 15), (17, 12), (23, 19)]
            var mountains = Path()
            mountains.addLines(points.map { CGPoint(x: $0.0 * u, y: $0.1 * u) })
            mountains.closeSubpath()
            context.fill(mountains, with: .foreground)
        }
    }
}

/// 「×」のアイコン(横画面プレビューを閉じて縦画面に戻る)。Android と同じ形。色は前景の色を使う。
private struct CloseIcon: View {
    var body: some View {
        Canvas { context, size in
            let u = size.width / 28
            var cross = Path()
            cross.move(to: CGPoint(x: 6 * u, y: 6 * u))
            cross.addLine(to: CGPoint(x: 22 * u, y: 22 * u))
            cross.move(to: CGPoint(x: 22 * u, y: 6 * u))
            cross.addLine(to: CGPoint(x: 6 * u, y: 22 * u))
            context.stroke(cross, with: .foreground, style: StrokeStyle(lineWidth: 3 * u, lineCap: .round))
        }
    }
}

/// 左右の矢印のアイコン(左右のスワイプで向きを変える手動モード)。Android と同じ形。色は前景の色を使う。
private struct SwipeIcon: View {
    var body: some View {
        Canvas { context, size in
            let u = size.width / 28
            var line = Path()
            line.move(to: CGPoint(x: 8 * u, y: 14 * u))
            line.addLine(to: CGPoint(x: 20 * u, y: 14 * u))
            context.stroke(line, with: .foreground, lineWidth: 2.5 * u)
            for (tip, base) in [(2.0, 10.0), (26.0, 18.0)] {
                var head = Path()
                head.move(to: CGPoint(x: tip * u, y: 14 * u))
                head.addLine(to: CGPoint(x: base * u, y: 8 * u))
                head.addLine(to: CGPoint(x: base * u, y: 20 * u))
                head.closeSubpath()
                context.fill(head, with: .foreground)
            }
        }
    }
}

/// 地表データの選択画面を開くボタン。取得済みのタイプに更新が見つかったら、右上に印を出す(設定で自動の確認を
/// オフにしたときは出さない)。
private struct SurfaceDataButton: View {
    @ObservedObject var surface: SurfaceDataModel
    let autoCheck: Bool
    let action: () -> Void

    private var badge: Bool { autoCheck && surface.updateFound }

    var body: some View {
        RoundButton(
            label: Strings.text(badge ? "surface_data_button_update_found" : "surface_data_section_title"),
            iconColor: settingsButtonIconColor
        ) {
            Image(systemName: "square.3.layers.3d")
        } action: {
            action()
        }
        .overlay(alignment: .topTrailing) {
            if badge {
                // 更新ありの印。ボタンの右上に小さな丸を重ねる。
                Circle()
                    .fill(Color(red: 229.0 / 255, green: 57.0 / 255, blue: 53.0 / 255))
                    .frame(width: 10, height: 10)
                    .padding(2)
                    .background(Circle().fill(Color.white))
                    .allowsHitTesting(false)
            }
        }
    }
}

private struct StatusLine: View {
    let message: String?
    var labeled = false
    /// 地図を背景に描いている。札の白を濃くする(`mapPanelOpacity`)。
    var mapShown = false

    var body: some View {
        if let message {
            Group {
                if labeled {
                    Text(message).font(.footnote).foregroundStyle(.black)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 3)
                        .background(Capsule().fill(Color.white.opacity(mapShown ? mapPanelOpacity : 0.5)))
                } else {
                    Text(message).font(.footnote).foregroundStyle(.black)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
        }
    }
}

/// 時間のかかる処理(眺望の作成)をしていることを、山名の札と見分けられるよう青地に白い字で出し、進み具合を輪で添える。
private struct ProgressStatusLine: View {
    let message: String
    /// 進み具合(0〜1)。
    let progress: Double

    var body: some View {
        HStack(spacing: 8) {
            ZStack {
                Circle().stroke(Color.white.opacity(0.35), lineWidth: 2)
                Circle().trim(from: 0, to: progress).stroke(Color.white, lineWidth: 2).rotationEffect(.degrees(-90))
            }
            .frame(width: 14, height: 14)
            Text(message).font(.footnote.weight(.bold)).foregroundStyle(.white)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 5)
        .background(Capsule().fill(modeButtonIconColor))
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
    }
}

/// 方位盤(2D)と眺望(3D)を切り替えるボタン。下部中央に置く。オフラインの地表データのタイプを選んでいて、カタログでそのタイプに地形が
/// あるときだけ出す。「2D」「3D」を並べ、今の表示を青地に白い字で示し、どこを押しても切り替わる。3D にするときに地形が
/// まだ無ければ、大きさを見せてダウンロードするかを聞き(取り込めたら 3D にする)、ダウンロード中は「3D」の代わりに
/// 進み具合を輪で出す。
///
/// 眺望ではバーを左右に広げ、左端に横画面プレビューを開くアイコン、右端に方位モードと手動モードの切り替えを出す。左右の丸いボタンを
/// 2D と同じ数に保つため、眺望だけの操作はここにまとめる。地形を直接選んでいて切り替えが無いときも、この 2 つは出す。
/// Android と同じ。
private struct ViewModeControl: View {
    @ObservedObject var surface: SurfaceDataModel
    let settings: Settings
    let panorama: Bool
    /// 眺望が手動モードか。
    let manual: Bool
    /// 広がったバーを収める幅。収まらない狭い画面では、両端のアイコンの幅を縮める。
    let maxWidth: CGFloat
    /// ほかのシートを開いていない。開いているあいだは、ダウンロードの確認などはその画面が出す。
    let alertsEnabled: Bool
    let onOpenLandscape: () -> Void
    let onToggleMode: () -> Void
    let onToggleView: () -> Void

    /// 広がったときのバーの幅。広がる途中も中央からずれないよう、場所はいつもこの幅でとる。
    private var fullWidth: CGFloat { iconWidth * 2 + Self.toggleWidth }
    private var iconWidth: CGFloat { min(viewModeIconWidth, max(22, (maxWidth - Self.toggleWidth) / 2)) }
    /// 「2D」「3D」と、バーの左右の余白の幅。
    private static let toggleWidth: CGFloat = 40 * 2 + 3 * 2

    private var entry: SurfaceTypeEntry? {
        guard settings.showSurface, let t = settings.surfaceType else { return nil }
        return surface.types.first { $0.type == t }
    }

    private var downloading: Bool {
        guard let entry, surface.updatingType == entry.type else { return false }
        return surface.updating?.kind == .terrain
    }

    var body: some View {
        ZStack {
            Color.clear.frame(width: 0, height: 0)
            if toggleShown || panorama {
                ViewModeBar(shown: panorama, landscape: false, manual: manual, iconWidth: iconWidth,
                            onToggleOrientation: onOpenLandscape, onToggleMode: onToggleMode) {
                    if toggleShown { toggle }
                }
                    .frame(width: fullWidth)
                    .animation(.easeInOut(duration: 0.35), value: panorama)
                    .background(GeometryReader { proxy in
                        Color.clear.preference(key: ViewModeHeightKey.self, value: proxy.size.height)
                    })
            }
        }
        .task(id: settings.surfaceType) {
            if entry != nil { surface.checkTerrainOffered() }
        }
        .alert(
            Strings.text("surface_data_offer_title"),
            isPresented: Binding(
                get: { alertsEnabled && surface.offer != nil },
                set: { if !$0 { surface.answerOffer(download: false) } }
            ),
            presenting: surface.offer
        ) { _ in
            Button(Strings.text("peak_data_offer_download")) { surface.answerOffer(download: true) }
            Button(Strings.text("peak_data_offer_later"), role: .cancel) { surface.answerOffer(download: false) }
        } message: { offer in
            Text(surfaceOfferMessage(offer))
        }
        .alert(
            Strings.text("surface_data_error_title"),
            isPresented: Binding(
                get: { alertsEnabled && surface.errorMessage != nil },
                set: { if !$0 { surface.errorMessage = nil } }
            )
        ) {
            Button(Strings.text("common_close"), role: .cancel) {}
        } message: {
            Text(surface.errorMessage ?? "")
        }
    }

    private var toggleShown: Bool { entry?.terrainOffered == true }

    private var toggle: some View {
        Button(action: onToggleView) {
            HStack(spacing: 0) {
                segment(Strings.text("view_mode_2d"), selected: !panorama)
                if downloading {
                    ZStack {
                        Circle().stroke(modeButtonIconColor.opacity(0.25), lineWidth: 2)
                        Circle().trim(from: 0, to: surface.progress).stroke(modeButtonIconColor, lineWidth: 2)
                            .rotationEffect(.degrees(-90))
                    }
                    .frame(width: 18, height: 18)
                    .frame(width: 40, height: 30)
                } else {
                    segment(Strings.text("view_mode_3d"), selected: panorama)
                }
            }
            .frame(height: viewModeTouchHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(surface.updating != nil)
        .accessibilityLabel(Strings.text(panorama ? "view_mode_to_dial" : "view_mode_to_panorama"))
        .accessibilityValue(Strings.text(panorama ? "view_mode_3d" : "view_mode_2d"))
    }

    /// 切り替えの片方。選んでいる方は青地に白い字にする。
    private func segment(_ text: String, selected: Bool) -> some View {
        let accent = surface.updating == nil ? modeButtonIconColor : Color.gray.opacity(0.4)
        return Text(text)
            .font(.system(size: 14, weight: .bold))
            .foregroundStyle(selected ? Color.white : mapButtonGray)
            .frame(width: 40, height: 30)
            .background(Capsule().fill(selected ? accent : Color.clear))
    }
}

/// 下部中央のバーの、見た目の高さと、押せる範囲の高さ、端のアイコンの幅。
private let viewModeBarHeight: CGFloat = 36
private let viewModeTouchHeight: CGFloat = 48
private let viewModeIconWidth: CGFloat = 48
/// バーの下地の不透明度。
private let viewModeBarOpacity = 0.82

/// 下部中央に置く横長のバー。下地は、景色や地図に馴染むよう半透明の白にする(影は半透明の下地に透けて濁るので付けない)。左端に横画面プレビューを開くアイコン(横画面プレビューでは、閉じて縦画面へ戻る「×」)、右端に方位モードと手動モードの切り替えを置き、間に `toggle`
/// (縦画面では 2D/3D の切り替え、横画面プレビューでは無し)を挟む。両端のアイコンは `shown` のときだけ、幅を広げながら出す。
/// 押せる範囲は見た目より上下に 6pt ずつ広げる。Android の ViewModeBar・PanoramaPreviewBar と同じ。
private struct ViewModeBar<Toggle: View>: View {
    let shown: Bool
    /// 今が横画面プレビューか。
    let landscape: Bool
    /// 眺望が手動モードか。
    let manual: Bool
    var iconWidth = viewModeIconWidth
    let onToggleOrientation: () -> Void
    let onToggleMode: () -> Void
    @ViewBuilder let toggle: () -> Toggle

    var body: some View {
        HStack(spacing: 0) {
            icon(label: Strings.text(landscape ? "panorama_to_portrait" : "panorama_to_landscape"), action: onToggleOrientation) {
                if landscape { CloseIcon() } else { PhoneIcon() }
            }
            toggle()
            // 方位モード(端末の向きに合わせる。方位磁針)と手動モード(左右のスワイプで向きを変える。左右の矢印)の切り替え。右下の
            // 照準マーク(現在地へ戻る)と見分けられるよう、方位盤のモード切替とは違うアイコンにする。
            icon(label: Strings.text(manual ? "panorama_mode_to_compass" : "panorama_mode_to_manual"),
                 value: Strings.text(manual ? "panorama_mode_manual" : "panorama_mode_compass"), action: onToggleMode) {
                if manual { SwipeIcon() } else { CompassIcon() }
            }
        }
        .padding(.horizontal, 3)
        .background(
            Capsule().fill(Color.white.opacity(viewModeBarOpacity)).frame(height: viewModeBarHeight)
        )
        // 押せる範囲だけを上下に広げ、置き場所の高さは見た目に合わせる。
        .padding(.vertical, (viewModeBarHeight - viewModeTouchHeight) / 2)
    }

    private func icon<Icon: View>(label: String, value: String = "", action: @escaping () -> Void,
                                  @ViewBuilder content: () -> Icon) -> some View {
        Button(action: action) {
            content()
                .frame(width: 22, height: 22)
                .foregroundStyle(modeButtonIconColor)
                .frame(width: shown ? iconWidth : 0, height: viewModeTouchHeight)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .opacity(shown ? 1 : 0)
        .allowsHitTesting(shown)
        .accessibilityHidden(!shown)
        .accessibilityLabel(label)
        .accessibilityValue(value)
    }
}

/// 方位盤の座標の名前。下部のボタンの位置を測るのに使う。
private let dialSpace = "dial"

/// 画面下端から、左右の下の段のボタンの下端までの高さ。
private struct ButtonsBottomKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}

/// 下部中央の 2D/3D の切り替えの高さ(出していなければ 0)。
private struct ViewModeHeightKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}

/// 山データの取り直しが要ることや、新しい山データがあることを知らせるラベル。タップで更新を確かめる。
/// 正確な位置の許可を求め直すボタンにも使う(`systemImage` を変える)。
/// ほかの知らせと見分けやすいよう、濃い白の札にする。
private struct PeakDataLabel: View {
    let text: String
    let identifier: String
    var systemImage = "arrow.clockwise"
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: systemImage).foregroundStyle(peakDataLabelIconColor)
                Text(text).foregroundStyle(tapeInk)
            }
            .font(.footnote.bold())
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Capsule().fill(Color.white.opacity(0.9)))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
    }
}

private struct PermissionRequest: View {
    /// 一度断られていると、iOS はアプリから許可の画面を出せないので、設定アプリに案内する。
    let denied: Bool
    let onRequest: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Text(Strings.text(denied ? "dial_permission_denied_message" : "dial_permission_message"))
            .multilineTextAlignment(.center)
            .foregroundStyle(.black)
            Button(Strings.text(denied ? "dial_permission_open_settings" : "dial_permission_allow")) {
                if denied {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                } else {
                    onRequest()
                }
            }
            .buttonStyle(.borderedProminent)
        }
        .padding(32)
    }
}

/// タップした山の詳細。検索位置モード(viewpoint が非 nil)では、nearby の距離は選んだ山頂から測ったもの。
/// そのときも、現在地(current)が分かれば現在地からの距離を添える(2D・眺望とも。Android と同じ)。
/// 「山頂へ移動」で、その山頂を中心にした検索位置モードに移る(onGoToSummit)。
private struct MountainDetailView: View {
    let nearby: NearbyMountain
    let viewpoint: Mountain?
    let current: GeoPoint?
    /// 「山頂へ移動」。nil なら出さない。
    let onGoToSummit: (() -> Void)?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let m = nearby.mountain
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(m.name).font(.title2.bold())
                Spacer()
                Button(Strings.text("common_close")) { dismiss() }
            }
            // シートは半分の高さなので、小さい画面や、タグが多いとき、文字を大きくしているときに備えてめくれるようにする。
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    MountainTagsView(tags: m.displayTags)
                    details(m)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // 最後までめくったとき、下端に付かないようにする。
                .padding(.bottom, 24)
            }
        }
        .padding([.horizontal, .top], 24)
        .mediumDetent()
    }

    @ViewBuilder
    private func details(_ m: Mountain) -> some View {
        DetailRow(label: Strings.text("detail_elevation"), value: elevationLabel(m.elevationM))
        DetailRow(label: Strings.text("detail_coordinate"), value: coordinateLabel(latitude: m.latitude, longitude: m.longitude))
        if let viewpoint {
            // 選んだ山頂そのものは、山頂からの距離が 0 なので出さない。
            if viewpoint.id != m.id {
                DetailRow(label: Strings.text("detail_distance_from_summit"), value: distanceText(nearby.distanceKm))
            }
            if let current {
                let fromCurrent = GeoMath.distanceKm(current.latitude, current.longitude, m.latitude, m.longitude)
                DetailRow(label: Strings.text("detail_distance"), value: distanceText(fromCurrent))
            }
        } else {
            DetailRow(label: Strings.text("detail_distance"), value: distanceText(nearby.distanceKm))
        }
        // 選んだ山頂にいるときは、移る先が今の場所と同じなので出さない。
        if let onGoToSummit, viewpoint?.id != m.id {
            Button(Strings.text("detail_go_to_summit"), action: onGoToSummit)
        }
    }
}

/// 検索位置モードの左上に出す、選んだ山の札。山頂の標識をまねた木の横板に、山名と標高、緯度経度を書き、
/// 支柱の横の白い小札に端末の向きを出す。向きは手動位置モードの左上の表示と同じく、端末が向いている方位にする。
/// そのまま画面を撮っても、どの山から見た方位盤かが分かるようにする。
private struct ViewpointLabel: View {
    let mountain: Mountain
    let headingDeg: Double?
    let textScale: Double

    var body: some View {
        let lat = Strings.format(mountain.latitude >= 0 ? "detail_latitude_north" : "detail_latitude_south", degreeText(mountain.latitude))
        let lon = Strings.format(mountain.longitude >= 0 ? "detail_longitude_east" : "detail_longitude_west", degreeText(mountain.longitude))
        let heading = headingDeg.map { readoutParts(headingDeg: $0, altitudeM: nil).direction }
            ?? Strings.text("dial_heading_loading")
        let board = RoundedRectangle(cornerRadius: 6)
        VStack(alignment: .leading, spacing: 0) {
            // 木の板。木目と、左右のビスを描く。
            VStack(alignment: .leading, spacing: 1) {
                (Text(mountain.name).font(.system(size: 21 * textScale, weight: .black, design: .serif)).kerning(21 * textScale * 0.12)
                    + Text("  " + elevationListLabel(mountain.elevationM)).font(.system(size: 12.5 * textScale, weight: .bold)))
                    .foregroundColor(woodInk)
                // 折り返すときも「北緯」と数字が別の行に分かれないよう、緯度と経度の中は改行しない空白でつなぐ。Android と同じ。
                Text(verbatim: "\(lat.replacingOccurrences(of: " ", with: "\u{00A0}"))  \(lon.replacingOccurrences(of: " ", with: "\u{00A0}"))").font(.system(size: 11 * textScale, weight: .medium)).foregroundColor(woodInkSubtle)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .background(
                board.fill(LinearGradient(colors: [woodLight, woodDark], startPoint: .top, endPoint: .bottom))
                    .overlay(WoodGrain().clipShape(board))
                    .overlay(board.strokeBorder(woodEdge, lineWidth: 2))
                    .shadow(color: .black.opacity(0.3), radius: 2, y: 2)
            )
            // 支柱と、その横の向きの小札。Android と同じ。
            HStack(alignment: .top, spacing: 10) {
                LinearGradient(colors: [postDark, postLight], startPoint: .leading, endPoint: .trailing)
                    .frame(width: 10, height: 14)
                    .overlay(HStack(spacing: 0) { woodEdge.frame(width: 1); Spacer(minLength: 0); woodEdge.frame(width: 1) })
                    .padding(.leading, 24)
                Text(heading)
                    .font(.system(size: 12 * textScale, weight: .bold))
                    .foregroundColor(tapeInk)
                    .padding(.horizontal, 9)
                    .padding(.vertical, 1)
                    .background(Capsule().fill(Color.white).shadow(color: .black.opacity(0.25), radius: 1.5, y: 1))
                    .padding(.top, 3)
            }
        }
        // 山名の長さによらず、札の幅は決まった幅にする。撮った画面の見た目がそろう。長い山名は折り返す。
        .frame(width: 260, alignment: .leading)
        .fixedSize(horizontal: false, vertical: true)
    }
}

/// 札の板の木目(細い縦の筋)と、左右の端のビス。
private struct WoodGrain: View {
    var body: some View {
        Canvas { ctx, size in
            var x: CGFloat = 2.5
            var i = 0
            while x < size.width {
                // 筋の濃さと間隔を少しずつ変えて、木目らしくする。文字が読みにくくならないよう、筋は薄くする。
                let light = i % 3 == 0
                ctx.fill(Path(CGRect(x: x, y: 0, width: light ? 3 : 2, height: size.height)),
                         with: .color(light ? .white.opacity(0.04) : .black.opacity(0.025)))
                x += 5 + CGFloat(i % 4)
                i += 1
            }
            let r: CGFloat = 2.5
            for cx in [6.5, size.width - 6.5] {
                ctx.fill(Path(ellipseIn: CGRect(x: cx - r, y: size.height / 2 - r, width: r * 2, height: r * 2)), with: .color(woodScrew))
                ctx.fill(Path(ellipseIn: CGRect(x: cx - r / 3 - 1, y: size.height / 2 - r / 3 - 1, width: 2, height: 2)), with: .color(.white.opacity(0.3)))
            }
        }
    }
}

let woodLight = Color(hex: 0xE9CFA2)
let woodDark = Color(hex: 0xDDBB86)
let woodEdge = Color(hex: 0x7A5230)
private let woodScrew = Color(hex: 0x5B3A1E)
private let woodInk = Color(hex: 0x1E140A)
private let woodInkSubtle = Color(hex: 0x2B1D10)
private let postDark = Color(hex: 0x8A6036)
private let postLight = Color(hex: 0xA57646)

/// 重なる山をまとめた代表の山をタップしたときの一覧。山を選ぶと、その山の詳細を開く。
private struct PeakGroupView: View {
    let peaks: [NearbyMountain]
    /// 検索位置モードで選んだ山。詳細の距離の見出しを変えるのに使う。
    let viewpoint: Mountain?
    /// 現在地。検索位置モードの詳細に、現在地からの距離を添えるのに使う。
    let current: GeoPoint?
    /// 一覧から開いた詳細で「山頂へ移動」を押したとき。
    let onGoToSummit: (Mountain) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        // iOS 15 でも使えるよう NavigationView にする。
        NavigationView {
            List(peaks) { nearby in
                NavigationLink {
                    MountainDetailView(nearby: nearby, viewpoint: viewpoint, current: current) { onGoToSummit(nearby.mountain) }
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(nearby.mountain.name).font(.body)
                        MountainTagsView(tags: nearby.mountain.displayTags)
                        Text(Strings.format("detail_group_item", elevationListLabel(nearby.mountain.elevationM), distanceText(nearby.distanceKm)))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle(Strings.text("detail_group_title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(Strings.text("common_close")) { dismiss() }
                }
            }
        }
        .navigationViewStyle(.stack)
        .mediumDetent()
    }
}

/// 双眼鏡(現在地)をタップしたときの詳細。距離は常に 0 なので出さない。
private struct ObserverDetailView: View {
    @ObservedObject var model: DialModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(Strings.text("detail_observer_title")).font(.title2.bold())
                Spacer()
                Button(Strings.text("common_close")) { dismiss() }
            }
            if let here = model.gpsLocation {
                DetailRow(label: Strings.text("detail_coordinate"), value: coordinateLabel(latitude: here.latitude, longitude: here.longitude))
                DetailRow(label: Strings.text("detail_elevation"), value: elevationLabel(here.mslAltitudeM))
            }
            Spacer()
        }
        .padding(24)
        .mediumDetent()
    }
}

private struct DetailRow: View {
    let label: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.body)
        }
    }
}

private extension View {
    /// 詳細のシートを半分の高さで出す。iOS 15 には高さの指定がないので、全画面のシートになる。
    @ViewBuilder
    func mediumDetent() -> some View {
        if #available(iOS 16, *) {
            presentationDetents([.medium])
        } else {
            self
        }
    }
}

/// 眺望を作った地点の印。方位盤の現在地の印(`style`)を、球のように立体的に描く(`drawGroundMarker`)。
/// タップ(`onTap`)で眺望の地点の詳細を開く。Android と同じ。
private struct PanoramaOriginMarker: View {
    let style: ObserverStyle
    let onTap: () -> Void

    var body: some View {
        Canvas { context, size in
            // 下に落ちる影の分だけ、印は少し上に置く。
            drawGroundMarker(context, center: CGPoint(x: size.width / 2, y: size.height / 2 - 2), style: style)
        }
        .frame(width: 64, height: 56)
        .contentShape(Rectangle())
        .onTapGesture(perform: onTap)
        .accessibilityElement()
        .accessibilityLabel(Strings.text("panorama_origin"))
        .accessibilityAddTraits(.isButton)
    }
}

/// 眺望の地点の飾り枠。景色が透ける暗い帯で、文字の右端から先(`tail`)は景色に溶けて消える。
/// 上の縁の白い細線は途中で稜線の形(`ridge`)に盛り上がり、頂だけ方位目盛りの下線と同じ色にする。
/// `centered` なら左端から先も同じように消し、稜線の頂を真ん中に置く(縦画面の下部中央)。Android の drawPreviewOriginFrame と同じ。
struct PreviewOriginFrame: View {
    /// 文字の右端から先で、景色に溶けて消えるまでの長さ。
    static let tail: CGFloat = 56
    /// `centered` のときの、文字の左右の端から先で消えるまでの長さ。
    static let centeredTail: CGFloat = 36
    /// 上の縁の稜線の高さ。
    static let ridgeHeight: CGFloat = 11

    /// 稜線。帯の左端からの横の位置と、上の縁からの高さ。
    private static let ridge: [(CGFloat, CGFloat)] =
        [(124, 0), (134.5, 5.5), (138.5, 3.2), (147.5, 11), (155, 5), (159.5, 7), (170, 0)]
    /// 稜線の頂。
    private static let ridgeTop: [(CGFloat, CGFloat)] = [(143.5, 7.5), (147.5, 11), (151.5, 7.8)]
    /// 帯の色。
    private static let panel = Color(hex: 0x0E1822)

    var centered = false
    /// 稜線を右へずらす長さ。幅の狭い札で、稜線が帯の消える所にかからないよう左へ寄せるときに使う。
    var ridgeOffset: CGFloat = 0

    var body: some View {
        // 頂の線が上で切れないよう、上を 2pt 広げて描く(呼び出し側で同じだけ上へ広げる)。
        Canvas { context, size in
            let base = Self.ridgeHeight + 2
            let shift = centered ? size.width / 2 - Self.ridgeTop[1].0 : ridgeOffset
            let edgeShare = min(0.5, (centered ? Self.centeredTail : Self.tail) / max(size.width, 1))
            func points(_ values: [(CGFloat, CGFloat)]) -> [CGPoint] { values.map { CGPoint(x: shift + $0.0, y: base - $0.1) } }
            func fade(_ color: Color, _ opacity: Double) -> GraphicsContext.Shading {
                .linearGradient(
                    Gradient(stops: [
                        .init(color: color.opacity(centered ? 0 : opacity), location: 0),
                        .init(color: color.opacity(opacity), location: centered ? edgeShare : 0),
                        .init(color: color.opacity(opacity), location: 1 - edgeShare),
                        .init(color: color.opacity(0), location: 1),
                    ]),
                    startPoint: .zero, endPoint: CGPoint(x: size.width, y: 0))
            }
            var edge = Path()
            edge.addLines([CGPoint(x: 0, y: base)] + points(Self.ridge) + [CGPoint(x: size.width, y: base)])
            var band = edge
            band.addLine(to: CGPoint(x: size.width, y: size.height))
            band.addLine(to: CGPoint(x: 0, y: size.height))
            band.closeSubpath()
            context.fill(band, with: fade(Self.panel, 0.6))
            // 雪面のような白い景色の上でも見えるよう、白い細線の下に濃い線を敷く。
            context.stroke(edge, with: fade(Self.panel, 0.4), style: StrokeStyle(lineWidth: 2.8, lineJoin: .round))
            context.stroke(edge, with: fade(.white, 1), style: StrokeStyle(lineWidth: 1.4, lineJoin: .round))
            var top = Path()
            top.addLines(points(Self.ridgeTop))
            context.stroke(top, with: .color(fanEdge), style: StrokeStyle(lineWidth: 2, lineJoin: .round))
        }
    }
}

/// 縦画面の下部中央に出す、眺望を作った検索した山の札。横画面プレビューの左下の地点(`PanoramaPreviewOrigin`)と同じ飾り枠と文字で、
/// 中央に置くのに合わせて文字を中央にそろえ、帯の左右とも景色に溶かし、稜線の頂を真ん中に置く。
/// 山名が長いときは折り返す。タップ(`onTap`)で山の詳細を開く。Android の PanoramaViewpointCaption と同じ。
private struct PanoramaViewpointCaption: View {
    let mountain: Mountain
    let textScale: CGFloat
    let onTap: () -> Void

    private var elevation: String {
        mountain.elevationM.map { Strings.format("panorama_origin_elevation", groupedInteger(Int($0.rounded()))) }
            // 長い山名で折り返すときに「標高不明」の途中で行が分かれないよう、折り返さない印でつなぐ。
            ?? Strings.text("elevation_unknown").map(String.init).joined(separator: "\u{2060}")
    }

    var body: some View {
        VStack(spacing: 2 * textScale) {
            Text(mountain.name).font(.system(size: 20 * textScale, weight: .bold)).kerning(1)
                + Text("  " + elevation).font(.system(size: 14 * textScale, weight: .medium))
            PositionText.line(latitude: mountain.latitude, longitude: mountain.longitude, textScale: textScale)
        }
        .multilineTextAlignment(.center)
        .foregroundStyle(.white)
        .fixedSize(horizontal: false, vertical: true)
        .padding(EdgeInsets(top: PreviewOriginFrame.ridgeHeight + 5, leading: 8, bottom: 6, trailing: 8))
        .background(PreviewOriginFrame(centered: true)
            .padding(.horizontal, -PreviewOriginFrame.centeredTail).padding(.top, -2).allowsHitTesting(false))
        .contentShape(Rectangle())
        .onTapGesture(perform: onTap)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("panoramaViewpointCaption")
    }
}

/// 横画面プレビューの左下に出す、眺望を作った地点の札。検索した山からの眺望では、1 行目に山名(`viewpointName`)と標高(`elevationM`)、
/// 2 行目に緯度経度を出す。現在地からの眺望では、緯度・経度・標高だけを 3 段で出す(`PositionCaption`)。
/// 現在地から作ったあとに、今の現在地 `current` が離れたら、もう現在地ではないので
/// 「眺望の地点」の見出しと、その地面の高さ(`groundM`)を出す。標高が分からないときは出さない。
/// 山番組の山名のテロップのような飾り枠(`PreviewOriginFrame`)に、白い文字で出す。詳細は縦画面で見られるので、タップしても何も開かない。Android の PanoramaPreviewOrigin と同じ。
private struct PanoramaPreviewOrigin: View {
    let viewpointName: String?
    let latitude: Double
    let longitude: Double
    let elevationM: Double?
    let groundM: Double
    let current: GeoPoint?
    let textScale: CGFloat

    /// 離れたかの直前の判定。境目は離れるときと戻るときで変えるので、覚えておく。
    @State private var left = false

    private var moved: Bool {
        guard viewpointName == nil else { return false }
        return PanoramaOriginRule.left(wasLeft: left, distanceKm: current.map {
            GeoMath.distanceKm($0.latitude, $0.longitude, latitude, longitude)
        })
    }

    var body: some View {
        Group {
            if let viewpointName {
                summit(viewpointName)
            } else {
                PositionCaption(title: moved ? Strings.text("panorama_origin") : nil,
                                latitude: latitude, longitude: longitude, elevationM: moved ? groundM : elevationM, textScale: textScale)
            }
        }
        .accessibilityIdentifier("panoramaPreviewOrigin")
        .onAppear { left = moved }
        .onChange(of: moved) { left = $0 }
    }

    private func summit(_ name: String) -> some View {
        VStack(alignment: .leading, spacing: 2 * textScale) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                // 山名が長いときは山名の方を省略し、標高は必ず見せる。
                Text(name).tracking(1)
                    .font(.system(size: 20 * textScale, weight: .bold))
                if let elevationM {
                    // 画面では数字だけにし、読み上げでは「標高」を付ける。
                    let value = groupedInteger(Int(elevationM.rounded()))
                    Text(Strings.format("panorama_origin_elevation", value))
                        .font(.system(size: 14 * textScale, weight: .medium))
                        .fixedSize()
                        .accessibilityLabel(Strings.format("dial_altitude", value).trimmingCharacters(in: .whitespaces))
                }
            }
            .lineLimit(1)
            PositionText.line(latitude: latitude, longitude: longitude, textScale: textScale)
        }
        .foregroundStyle(.white)
        .padding(EdgeInsets(top: PreviewOriginFrame.ridgeHeight + 5, leading: 13, bottom: 6, trailing: 8))
        .background(PreviewOriginFrame().padding(.trailing, -PreviewOriginFrame.tail).padding(.top, -2))
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
    }
}

/// 眺望の地点の詳細。緯度経度と標高(地面の高さ)、今の現在地 `current` からの距離(分からなければ出さない)。
private struct PanoramaOriginDetailView: View {
    let latitude: Double
    let longitude: Double
    let elevationM: Double
    let current: GeoPoint?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(Strings.text("panorama_origin")).font(.title2.bold())
                Spacer()
                Button(Strings.text("common_close")) { dismiss() }
            }
            DetailRow(label: Strings.text("detail_coordinate"), value: coordinateLabel(latitude: latitude, longitude: longitude))
            DetailRow(label: Strings.text("detail_elevation"), value: elevationLabel(elevationM))
            if let current {
                let distance = GeoMath.distanceKm(current.latitude, current.longitude, latitude, longitude)
                DetailRow(label: Strings.text("detail_distance"), value: distanceText(distance))
            }
            Spacer()
        }
        .padding(24)
        .mediumDetent()
    }
}

/// 左上の検索した山の札の高さを、親へ伝える。
private struct ViewpointLabelHeightKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = max(value, nextValue()) }
}
