// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import os
import SwiftUI
import YamamukiCore

/// 眺望の画像と、見えている山を持つ。入ったとき・視点が変わったとき・「更新」を押したときに作り直す。
@MainActor
final class PanoramaModel: ObservableObject {
    /// 眺望の画像。作るまでは nil(作り直している間は前の画像を残す)。
    @Published private(set) var image: PanoramaImage? {
        didSet {
            clearDetail()
            if oldValue?.grid !== image?.grid { visible = [] }
        }
    }
    /// 拡大しているときに、`image` に重ねる細かい画像。拡大していなければ nil。
    @Published private(set) var detail: PanoramaDetailImage?
    /// 細かく描き直したい範囲。描いているあいだに拡大をやめたら nil になり、できた画像を使わない。
    private var detailRequest: PanoramaView?
    private var detailTask: Task<Void, Never>?
    private var prefetchTask: Task<Void, Never>?
    /// 下書きの表示で 1 になり、本番を作り終えるか中止すると nil に戻る。
    @Published private(set) var progress: Double?
    /// この場所の地形データが無く、眺望を作れなかった。
    @Published private(set) var failed = false
    /// 眺望で見えている山(出す順)。
    @Published private(set) var visible: [PanoramaPeak] = []
    /// 画像を作り直すたびに変わる番号。拡大用の画像を作り直すきっかけにする。
    @Published private(set) var imageId = 0
    /// 地表データ(森林・水域)で地面を塗り分けている。出典に地表データも添える。地面がすべて地図(地理院タイル)になったら、
    /// 地表データの色は見えないので添えない。
    var withSurface: Bool { surfaceUsed && image?.mapOnly != true }
    /// 地面を塗り分ける地表データがある。
    @Published private var surfaceUsed = false

    /// 眺望を作るのに要る、今の画面の状態。
    struct Request: Equatable {
        /// 地形データのファイルと、SQLite の中のデータセットの ID、版。眺望を出さないときは nil。
        var file: URL?
        var datasetId: String?
        var version: String?
        /// 地面を森林・水域で塗り分ける地表データのファイルと、データセットの ID、版。無ければ nil(標高だけで塗る)。
        var surfaceFile: URL?
        var surfaceDatasetId: String?
        var surfaceVersion: String?
        /// 視点。検索した山から見るときはその山頂。
        var latitude: Double?
        var longitude: Double?
        /// 山頂から見るときの標高。
        var groundM: Double?
        /// 現在地から眺望を作り始めたときの GPS 標高。変化だけでは作り直さない。
        var gps: GpsAltitude?
        /// 検索した山の ID。山が変わったら作り直す。
        var viewpointId: String?
        /// 「更新」を押した回数。押すたびに作り直す。
        var refresh = 0
        /// 眺望を描く最も遠い距離(km、設定の「眺望の距離」)。変えたら作り直す。
        var distanceKm = TerrainPanorama.defaultDistanceKm
        /// 地面に貼る、通信して取る地図。無ければ nil(地表データの色で塗る)。変えたら作り直す。
        var online: OnlineSurface?

        /// 作り直すきっかけ。歩いて位置が変わっただけでは作り直さないよう、位置そのものは入れない。
        fileprivate var trigger: [String?] {
            [file?.path, datasetId, version, surfaceFile?.path, surfaceDatasetId, surfaceVersion, viewpointId, String(refresh),
             latitude == nil ? nil : "located", String(distanceKm), online?.id]
        }

        /// きっかけが同じなら同じとみなす(位置が変わるたびに、作っている途中の眺望を取り消さない)。
        static func == (a: Request, b: Request) -> Bool { a.trigger == b.trigger }
    }

    private var builder: PanoramaBuilder?
    private var builderKey: [String?] = []
    private var currentViewpointId: String?
    private var lastTrigger: [String?] = []
    private var generation = 0
    /// 作っている途中の眺望(下書きか本番)。右下のボタンで取り消すのに使う。
    private var buildTask: Task<PanoramaImage?, Never>?
    /// 右下のボタンで、作るのをやめた。
    private var userCancelled = false
    /// 最後に作り終えた眺望と、そのときの地形・地表データ、検索した山、「更新」の回数。
    /// 2D と 3D を行き来したとき、近くなら作り直さずに使う。
    private var cached: (key: [String?], viewpointId: String?, refresh: Int, distanceKm: Int, online: OnlineSurface?, image: PanoramaImage)?
    /// 前の眺望をそのまま使う、視点のずれの上限(m)。Android と同じ。
    private static let reuseM = 30.0
    private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "PanoramaLayer")

    /// 下書きが表示されたら、本番の描画中も通常のボタンに戻す。
    var stopProgress: Double? {
        guard let progress, progress < 1 else { return nil }
        return progress
    }

    func cancel() {
        guard stopProgress != nil, let buildTask else { return }
        userCancelled = true
        buildTask.cancel()
    }

    /// `body` で眺望を作る。`cancel()` か呼び出し元のタスクの取り消しで途中でやめる(やめたら nil)。
    private func run(_ body: @escaping @MainActor () async -> PanoramaImage?) async -> PanoramaImage? {
        let work = Task { @MainActor in await body() }
        buildTask = work
        // 先に始めた作成処理が遅れて終わっても、次の処理の中止ボタンを無効にしない。
        defer { if buildTask == work { buildTask = nil } }
        return await withTaskCancellationHandler {
            await work.value
        } onCancel: {
            work.cancel()
        }
    }

    /// 画面の状態が変わるたびに呼ぶ。作り直すきっかけが変わったときだけ作る。呼び出し元のタスクが取り消されたらやめる。
    /// - Parameter onlineClient: 通信して取る地図のタイルを取るもの。
    func update(_ request: Request, onlineClient: OnlineSurfaceClient) async {
        let key = [request.file?.path, request.datasetId, request.version, request.surfaceFile?.path, request.surfaceDatasetId,
                   request.surfaceVersion]
        if currentViewpointId != request.viewpointId {
            currentViewpointId = request.viewpointId
            generation += 1
            lastTrigger = []
            image = nil
            imageId += 1
            failed = false
            progress = nil
        }
        if key != builderKey {
            builderKey = key
            image = nil
            imageId += 1
            visible = []
            failed = false
            lastTrigger = []
            surfaceUsed = request.file != nil && request.surfaceFile != nil
            if let file = request.file, let datasetId = request.datasetId {
                builder = PanoramaBuilder(file: file, datasetId: datasetId, surfaceFile: request.surfaceFile,
                                          surfaceDatasetId: request.surfaceDatasetId)
            } else {
                builder = nil
            }
        }
        guard let builder, let lat = request.latitude, let lon = request.longitude, request.trigger != lastTrigger else { return }
        lastTrigger = request.trigger
        // 2D から戻ったときなど、同じデータ・同じ山で「更新」も押しておらず、前に作った地点から 30m 以内なら、
        // 前の眺望をそのまま出す。
        if let cached, cached.key == key, cached.viewpointId == request.viewpointId, cached.refresh == request.refresh,
           cached.distanceKm == request.distanceKm, cached.online == request.online,
           GeoMath.distanceKm(cached.image.latitude, cached.image.longitude, lat, lon) * 1000 <= Self.reuseM {
            generation += 1
            progress = nil
            image = cached.image
            imageId += 1
            failed = false
            return
        }
        generation += 1
        let current = generation
        userCancelled = false
        var previewShown = false
        progress = 0
        // 時間のかかる端末でも早めに見られるよう、粗い下書きを先に作って出し、本番ができたら差し替える。
        // 下書きは地図を待たずに地表データの色で描き、そのあいだに本番の地面に貼る地図を取る。
        let map = request.online.map { online in
            PanoramaMap(client: onlineClient, surface: online, lat: lat, lon: lon,
                        reachKm: TerrainPanorama.ringsFor(distanceKm: request.distanceKm).map(\.halfKm).max() ?? 0)
        }
        defer { map?.cancel() }
        var built = await run {
            await builder.buildPreview(lat: lat, lon: lon, groundM: request.groundM, gps: request.gps,
                                distanceKm: request.distanceKm) { value in
                Task { @MainActor [weak self] in
                    if self?.generation == current, let now = self?.progress { self?.progress = max(now, value) }
                }
            }
        }
        guard current == generation else { return }
        if let preview = built, !Task.isCancelled, !userCancelled {
            image = preview
            progress = 1
            imageId += 1
            failed = false
            previewShown = true
            built = await run {
                await builder.buildFull(using: preview, map: map)
            }
            guard current == generation else { return }
        }
        progress = nil
        if userCancelled {
            // 下書きを取り消したら前の場所の眺望を消し、更新を待つ。
            userCancelled = false
            image = nil
            imageId += 1
            failed = false
            return
        }
        if Task.isCancelled {
            // 途中でやめたときは、次に呼ばれたときに作り直す。
            lastTrigger = []
            return
        }
        if let built {
            image = built
            imageId += 1
            failed = false
            cached = (key, request.viewpointId, request.refresh, request.distanceKm, request.online, built)
        } else if previewShown {
            // 下書きを出したあとに本番だけ作れなかったとき(細かい段のタイルが無いなど)は、下書きを残し、
            // 「地形データがありません」は出さない。Android と同じ。
            logger.warning("本番の眺望を作れなかったので、下書きを残します")
            failed = false
        } else {
            logger.warning("眺望を作れませんでした")
            failed = true
        }
    }

    private func clearDetail() {
        detailRequest = nil
        detailTask?.cancel()
        detailTask = nil
        prefetchTask?.cancel()
        prefetchTask = nil
        if detail != nil { detail = nil }
    }

    /// 描画中は取り消さず、完了するたびに最新の範囲だけを読み直す。
    func updateDetail(_ view: PanoramaView?) {
        guard let view, let image, let builder else {
            clearDetail()
            return
        }
        detailRequest = view
        prefetchTask?.cancel()
        prefetchTask = nil
        guard detailTask == nil, detail?.view != view else { return }
        detailTask = Task {
            // 取り消した場合は clearDetail がすでに片付けている。次の眺望の処理には触れない。
            defer { if !Task.isCancelled { detailTask = nil } }
            while !Task.isCancelled, let request = detailRequest, request != detail?.view {
                let old = detail?.view
                guard let built = await builder.renderDetail(image, view: request, previous: detail),
                      !Task.isCancelled else { return }
                detail = built
                guard detailRequest == request else { continue }
                let targets = PanoramaDetail.prefetch(image.view, old: old, current: request)
                guard !targets.isEmpty else { continue }
                prefetchTask = Task {
                    for target in targets {
                        if Task.isCancelled { return }
                        await builder.prefetch(image, target: target)
                    }
                }
            }
        }
    }

    #if PROMO_EXPORT
    /// 方位 `center` のまわり `spanDeg` を、360° の画像の `factor` 倍の細かさで描く。動画に書き出すとき(`PanoramaExport`)に使う。
    func exportDetail(center: Double, spanDeg: Double, factor: Int) async -> PanoramaDetailImage? {
        guard let image, let builder else { return nil }
        // 360° の画像と画素の境をそろえる(`PanoramaDetail.view` と同じ)。
        func snap(_ deg: Double) -> Double { (deg / image.view.degPerPx).rounded() * image.view.degPerPx }
        let view = PanoramaView(degPerPx: image.view.degPerPx / Double(factor), topDeg: image.view.topDeg, bottomDeg: image.view.bottomDeg,
                                leftDeg: Heading.normalize(snap(center - spanDeg / 2)), spanDeg: min(snap(spanDeg), 360))
        return await builder.renderDetail(image, view: view)
    }
    #endif

    /// 画像を作った場所から見て、地形に隠れていない山を選び直す。
    func updateVisible(_ mountains: [Mountain], headingDeg: Double? = nil) async {
        guard let image else {
            visible = []
            return
        }
        // 画面を描くスレッドとは別のところで計算する。山の一覧が変わって呼び直されたら、前の計算を途中でやめる。
        let firstHeading = visible.isEmpty ? headingDeg : nil
        let task = Task.detached(priority: .userInitiated) { [weak self] () async -> [PanoramaPeak] in
            let reach = image.grid.viewKm
            var front: [NearbyMountain] = []
            var rest: [NearbyMountain] = []
            for mountain in mountains {
                if Task.isCancelled { return [] }
                let seen = mountain.seen(fromLatitude: image.latitude, longitude: image.longitude)
                guard seen.distanceKm <= reach else { continue }
                // 横画面の最大視野 120° に左右 10° ずつ余裕を持たせる。
                if let firstHeading, abs(Heading.delta(firstHeading, seen.bearingDeg)) > 70 {
                    rest.append(seen)
                } else {
                    front.append(seen)
                }
            }
            func checkPeaks(_ peaks: [NearbyMountain]) -> [PanoramaPeak] {
                TerrainPanorama.visiblePeaks(image.grid, eyeM: image.eyeM, peaks: peaks, view: image.view) { Task.isCancelled }
            }
            let shown = checkPeaks(front)
            guard !rest.isEmpty, !Task.isCancelled else { return shown }
            await self?.publishVisible(shown, grid: image.grid)
            return (shown + checkPeaks(rest)).sorted { $0.priority > $1.priority }
        }
        let result = await withTaskCancellationHandler {
            await task.value
        } onCancel: {
            task.cancel()
        }
        publishVisible(result, grid: image.grid)
    }

    private func publishVisible(_ peaks: [PanoramaPeak], grid: PanoramaGrid) {
        guard !Task.isCancelled, image?.grid === grid else { return }
        visible = peaks
    }
}

/// 方位盤の状態(設定・地形データ・視点・「更新」の回数)を見て、眺望を作り直させる。画面には何も描かない。
/// 地形データを選んでいるかを `DialModel.setPanorama` にも伝え、手動位置モードをやめさせ、山を見える遠さまで読ませる。
struct PanoramaDriver: View {
    @ObservedObject var model: DialModel
    @ObservedObject var surface: SurfaceDataModel
    @ObservedObject var panorama: PanoramaModel
    let refresh: Int
    let headingDeg: Double
    let manualOrigin: MapCenter?
    let canvasHeight: Double

    /// 見えている山を選び直すきっかけ。地形の格子か山の一覧が変わったとき。
    private struct VisibleKey: Equatable {
        let grid: ObjectIdentifier?
        let mountains: [Mountain]
    }

    var body: some View {
        Color.clear
            .allowsHitTesting(false)
            .task(id: active) { model.setPanorama(active, manualOrigin: manualOrigin, canvasHeight: canvasHeight) }
            .task(id: request) { await panorama.update(request, onlineClient: model.onlineSurfaceClient) }
            .task(id: VisibleKey(grid: panorama.image.map { ObjectIdentifier($0.grid) }, mountains: model.mountains.map(\.mountain))) {
                await panorama.updateVisible(model.mountains.map(\.mountain), headingDeg: headingDeg)
            }
    }

    /// 眺望に使う地形データを取得済み。
    private var active: Bool { request.file != nil }

    /// 眺望に使う地形データ。選んでいるタイプで「眺望（3D）」をオンにしていればそのタイプの地形(カタログの terrain の
    /// 役割)、開発用のアプリで地形データ(gsi-terrain)を直接選んでいればその種類。
    private var dataset: SurfaceDataset? {
        let settings = model.settings
        guard settings.showSurface else { return nil }
        if let type = settings.surfaceType {
            return settings.showPanorama ? surface.types.first { $0.type == type }?.terrain : nil
        }
        return settings.surfaceDataset.kind == .terrain ? settings.surfaceDataset : nil
    }

    /// 眺望の地面を森林・水域で塗り分ける地表データ。タイプを選んでいればそのタイプの地表、地形を直接選んでいれば
    /// 取得済みのタイプの地表(細かい方)。無ければ標高だけで塗る。
    private var coverDataset: SurfaceDataset? {
        guard dataset != nil else { return nil }
        let current: SurfaceDataset?
        if let type = model.settings.surfaceType {
            current = surface.types.first { $0.type == type }?.current
        } else {
            current = surface.types.last { $0.current != nil }?.current
        }
        return current?.kind == .surface ? current : nil
    }

    private var request: PanoramaModel.Request {
        let dataset = self.dataset
        let installed = dataset.flatMap { surface.installedData[$0] }
        let cover = coverDataset
        let coverInstalled = cover.flatMap { surface.installedData[$0] }
        let observer = model.observer
        return PanoramaModel.Request(
            file: dataset.flatMap { d in installed.map { _ in surface.databaseFile(d) } },
            datasetId: installed?.datasetId,
            version: installed?.version,
            surfaceFile: cover.flatMap { d in coverInstalled.map { _ in surface.databaseFile(d) } },
            surfaceDatasetId: coverInstalled?.datasetId,
            surfaceVersion: coverInstalled?.version,
            latitude: observer?.latitude,
            longitude: observer?.longitude,
            groundM: model.viewpoint?.elevationM,
            gps: model.viewpoint == nil ? observer?.gpsAltitude : nil,
            viewpointId: model.viewpoint?.id,
            refresh: refresh,
            distanceKm: model.settings.panoramaDistanceKm,
            online: model.settings.onlineSurface
        )
    }
}
