// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Combine
import CoreLocation
import Foundation
import os
import YamamukiCore

struct GeoPoint: Equatable {
    let latitude: Double
    let longitude: Double
    /// 標高(海抜)。求められないときは nil。現在地では、高さの無い位置が届いたときに前の標高を引き継ぐので、表示だけに使う。
    let mslAltitudeM: Double?
    /// この位置と一緒に測った標高。3D の視点の高さに使う。前の位置からは引き継がない。
    var gpsAltitude: GpsAltitude?
}

/// 山の検索画面の状態。
struct SearchState {
    /// 端末に保存している山を読み込んでいる。
    var loading = true
    /// 端末に山データが 1 件も無い(まだ取得していない)。
    var noData = false
    /// 入力した文字を含む山。先頭が一致した山と途中に含む山に分け、それぞれ現在地から近い順(現在地が分からなければ標高の高い順)。
    var results = MountainSearch.Results.empty
    /// 設定の「フィルター」で絞り込んでいるときの、探す対象のグループ(名前順)。空ならすべての山から探す。
    var groups: [String] = []
}

/// 山データの選択画面の状態。
struct PeakDataListState: Equatable {
    /// 取得済みの種類と、カタログにある種類。並びは `PeakDataset.allCases` の順。
    var entries: [PeakDataEntry]
    /// カタログで、取得できる版を確かめている。
    var checking = false
    /// 圏外のため、カタログを確かめられなかった。取得済みの種類だけを出す。
    var offline = false
}

/// 山データの選択画面の 1 行。
struct PeakDataEntry: Equatable {
    let dataset: PeakDataset
    /// 取り込み済みの版。まだ取得していなければ nil。
    var installed: InstalledPeakData?
    /// カタログで確かめた、取り込める版。確かめていない・取り込み済みが最新・確かめられなかったときは nil。
    var available: PeakManifest?
    /// 取り込み済みの版より新しい版がある(自動の確認か、この画面を開いたときの確認で見つかった)。
    var updateFound = false

    /// 試験版のデータ。取り込み済みならその版の、まだなら取り込める版の印を見る。
    var experimental: Bool { installed?.experimental ?? available?.experimental ?? false }
}

/// 現在地と表示範囲に応じて保存済みの山データを読み、方位盤に出す山の一覧を保つ。全国の山データの取得も受け持つ
/// (Android 版の DialViewModel に相当)。
final class DialModel: ObservableObject {
    /// 表示範囲の基準の地点。ヘディングアップ中は現在地、手動位置モードでは利用者が動かした地点。
    @Published private(set) var location: GeoPoint?
    /// 現在地。双眼鏡の位置と、山までの距離の基準。手動位置モードでも GPS に付いていく。
    @Published private(set) var gpsLocation: GeoPoint?
    /// 検索位置モードで選んだ山。nil でなければ、現在地の代わりにこの山頂を距離と方位の基準にする([observer])。
    /// 検索位置モードの間は [exploring] も true にする。
    @Published private(set) var viewpoint: Mountain?
    /// 双眼鏡の位置で、山までの距離と方位の基準。検索位置モードでは選んだ山頂(高さは山頂の標高)、それ以外は現在地。
    var observer: GeoPoint? {
        viewpoint.map { GeoPoint(latitude: $0.latitude, longitude: $0.longitude, mslAltitudeM: $0.elevationM) } ?? gpsLocation
    }
    @Published private(set) var exploring = false
    /// 右下のボタンで現在地へ戻っている途中。[exploring] は戻り終わるまで true のまま。
    @Published private(set) var returning = false
    @Published private(set) var lockedHeading: Double?
    /// 地形データ(gsi-terrain)を選んでいて、方位盤の代わりに眺望を出している。手動位置モードは使わず、
    /// 表示範囲の基準の地点([location])は双眼鏡の位置([observer])に置く。山は眺望で見える遠さまで読み込む。
    @Published private(set) var panorama = false
    var displayHeading: Double { lockedHeading ?? heading ?? 0 }

    /// 現在地から見た山。最低標高で絞り込んだもの。表示する山の選び方と順は方位盤で決める。現在地が変わるたびに計算し直す。
    @Published private(set) var mountains: [NearbyMountain] = []
    /// 現在地がほぼ山頂([summitRadiusKm] 以内)のとき、その山。
    /// 最低標高の絞り込みとは関係なく探し、[mountains] からは除く(現在地の位置に別のアイコンで出す)。
    @Published private(set) var summit: NearbyMountain?
    /// 端末を向けている方位(真北基準)。センサーの値が届くまでは nil。
    @Published private(set) var heading: Double?
    /// 方位センサーの精度が低く、方位がずれているかもしれない。
    @Published private(set) var headingAccuracyLow = false
    /// 正確な位置が許可されている。おおよその位置だけだと、位置が数 km ずれて近くの山の名前を取り違える。
    @Published private(set) var preciseLocation = true
    /// 正確な位置の許可を断られた。iOS は同じ起動の間は許可の画面を出し直さないことがあるので、次のボタンでは設定アプリを開く。
    /// 起動し直すとまた許可の画面を出せるので、端末には覚えない。
    @Published private(set) var preciseLocationDeclined = false
    /// 現在地から画面上端までの距離。
    @Published private(set) var rangeKm: Double
    /// 保存済みのデータから山を読み込んでいる。
    @Published private(set) var loading = false
    /// 端末が通信できる状態か。圏外や機内モードでは false になり、山データの取得を試さない。
    @Published private(set) var isConnected = true
    /// Wi-Fi(か有線)で通信している。回線の状態が届くまでは false。
    @Published private(set) var isOnWifi = false
    /// 取り込み済みの全国の山データ(設定で選んだ種類の)。まだ取得していなければ nil。
    @Published private(set) var peakData: InstalledPeakData?
    /// 全国の山データを取得している。
    @Published private(set) var peakDataUpdating = false
    /// 新しい山データがあり、ダウンロードするかを聞いているときの、確認した版。聞いていなければ nil。
    @Published private(set) var peakDataOffer: PeakDataOffer?
    /// `peakDataOffer` の種類。
    private var peakDataOfferDataset = PeakDataset.default
    /// `peakDataOffer` が、まだ取得していない種類を初めて取得するものなら、その種類。更新なら nil。
    @Published private(set) var peakDataOfferFirst: PeakDataset?
    /// ダウンロードすると答えたのに取り込めなかった版と、その種類。「もう一度取得」では確認を飛ばして、この版を取り直す。
    private var failedOffer: (dataset: PeakDataset, offer: PeakDataOffer)?
    /// 山データの選択画面の状態。開いていなければ nil。
    @Published private(set) var peakDataList: PeakDataListState?
    /// 山データの選択画面を開いたときに確かめた、種類ごとの取り込める版。
    private var listOffers: [PeakDataset: PeakDataOffer] = [:]
    private var listTask: Task<Void, Never>?
    /// 設定画面に出す、山データの取得の結果(「山データは最新です」など)。
    @Published private(set) var peakDataNotice: String?
    /// 自動の確認で新しい山データが見つかり、まだ取り込んでいない。設定で自動の確認をオンにしているときだけ方位盤に出す。
    @Published private(set) var peakDataUpdateFound = false
    /// 自動の確認。利用者が頼んだ取得を始めたら取り消す(古い記録で上書きしないように)。
    private var autoCheckTask: Task<Void, Never>?
    /// 山データの取得に失敗したときに画面中央で知らせる文言。閉じるまで保つ。
    @Published private(set) var fetchErrorMessage: String?
    /// 範囲内に一度も取得できていない地域がある。
    @Published private(set) var incomplete = false
    @Published private(set) var settings: Settings {
        didSet { onlineSurfaceGate.set(wifiOnly: settings.onlineSurfaceWifiOnly) }
    }
    /// Wi-Fi 接続時だけ地図を取る設定で、Wi-Fi につながっていない。
    var mapBlocked: Bool { settings.onlineSurfaceWifiOnly && !isOnWifi }
    @Published private(set) var authorization: CLAuthorizationStatus = .notDetermined
    /// 山の検索画面の状態。開いていなければ nil。
    @Published private(set) var search: SearchState?
    /// 保存している山データにある山のグループ(名前順)。読み込むまでは nil。
    @Published private(set) var peakGroups: [TagGroup]?

    var hasLocationPermission: Bool {
        authorization == .authorizedWhenInUse || authorization == .authorizedAlways
    }

    /// 山データの取り直しが要る。保存データの読み込み処理の版がアプリより古く、起動時の作り直しもできなかったとき
    /// (gz を残す前の版のアプリで取り込んだときなど)。取得中は出さない。
    var peakDataRefreshNeeded: Bool {
        guard let peakData, !peakDataUpdating else { return false }
        return peakData.readerVersion < PeakData.readerVersion
    }

    /// 自動の確認で見つかった新しい山データを、方位盤のラベルで知らせる。取り直しが要るとき(`peakDataRefreshNeeded`)は
    /// そちらのラベルを出すので出さない。設定で自動の確認をオフにしたときと、取得中も出さない。
    var peakDataUpdateLabelShown: Bool {
        settings.autoCheckPeakData && peakDataUpdateFound && !peakDataUpdating && !peakDataRefreshNeeded
    }

    /// 設定で選んだ種類の山データを、まだ取り込んでいない。方位盤に知らせて、ダウンロードのボタンを出す。
    /// 初回のダウンロードの確認に答える前と、取得中・確認中は出さない。
    var peakDataMissing: Bool {
        settings.peakDataAsked && peakData == nil && !peakDataUpdating && peakDataOffer == nil
    }

    /// 種類ごとの、保存している山データ。
    private let caches: [PeakDataset: FileMountainCache]
    private let repositories: [PeakDataset: MountainRepository]
    /// yamamuki-data が配る種類ごとの全国の山データを取得して、キャッシュに取り込む。
    private let peakDataUpdaters: [PeakDataset: PeakDataUpdater]
    private let peakDataStores: [PeakDataset: PeakDataStore]
    /// 設定で選んだ山データの種類。
    var dataset: PeakDataset { settings.peakDataset }
    private var cache: FileMountainCache { caches[dataset]! }
    private var repository: MountainRepository { repositories[dataset]! }
    private func store(_ d: PeakDataset? = nil) -> PeakDataStore { peakDataStores[d ?? dataset]! }
    private let settingsStore = SettingsStore()
    private let surfaceUserAgent: String
    private let surfaceCatalogCache: PeakCatalogCache
    /// 方位盤の背景に描く、通信して取る地図(地理院タイル)のタイルを取る。取ったタイルはメモリにだけ覚える。
    let onlineSurfaceClient: OnlineSurfaceClient
    private let onlineSurfaceGate: OnlineSurfaceGate

    /// 地表データ(方位盤の背景)の確認・ダウンロード・削除。使うとき(方位盤の背景・更新の自動確認・選択画面)に作る。
    @MainActor private(set) lazy var surface = SurfaceDataModel(
        useDev: Self.peakDataChannel == .dev,
        userAgent: surfaceUserAgent,
        catalogCache: surfaceCatalogCache,
        settings: { [weak self] in self?.settings ?? Settings() },
        updateSettings: { [weak self] transform in self?.updateSettings(transform) }
    )
    private let locationService = LocationService()
    private let networkMonitor = NetworkMonitor()
    private var useNationwide: Bool { !panorama && (exploring || DialGeometry.prepareManualMap(rangeKm)) }
    private var requestedNationwide = false
    private var loadedNationwide = false
    private var peaks: [Mountain] = [] {
        didSet { loadedNationwide = false }
    }
    /// 現在地へ戻る動きの通し番号。取り消された古い動きが、新しく始めた動きの [returning] を消さないようにする。
    private var returnGeneration = 0
    private var fetchedCenter: GeoPoint?
    private var fetchedRadiusKm = 0.0
    private var fetchTask: Task<Void, Never>?
    private var northUpTask: Task<Void, Never>?

    /// 指を離したあとの慣性(2D の地図の移動・拡縮・回転と、3D の手動モードの向き・拡縮)。
    let fling = FlingRunner()

    /// 地図を動かしている途中の動き(北を上にする・現在地へ戻る・慣性)を止める。
    private func stopMoving() {
        northUpTask?.cancel()
        fling.stop()
    }

    /// 方位盤の描画原点(双眼鏡)の画面下端からの高さ(pt)。下部中央の 2D/3D の切り替えの上に載るよう、画面が
    /// ボタンの位置から決めて伝える。山頂を中央に置く計算やコンパスで回す計算に使う。描き直しは要らないので公開しない。
    var originBottom = DialGeometry.originBottom
    // 地図と検索で全国分の読み込みを共有する。保持するのは選択中の山データ 1 種類だけ。
    private var nationwideList: Task<[Mountain], Never>?
    private struct SearchIndex: Sendable {
        let selected: Set<String>
        let groups: [String]
        let index: MountainSearch
    }
    private var searchIndex: SearchIndex?

    private func nationwideMountains() -> Task<[Mountain], Never> {
        if let nationwideList { return nationwideList }
        let cache = cache
        let task = Task { await cache.allMountains() }
        nationwideList = task
        return task
    }

    private func discardMountainList() {
        nationwideList?.cancel()
        nationwideList = nil
        searchIndex = nil
    }

    private var searchQuery = ""
    private var searchTask: Task<Void, Never>?
    private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "DialModel")

    /// 山データの読み先。Release はカタログの stable、Debug はカタログの dev(無ければ stable)。
    #if DEBUG
    private static let peakDataChannel = PeakDataChannel.dev
    #else
    private static let peakDataChannel = PeakDataChannel.stable
    #endif

    init() {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let userAgent = "yamamuki-ios/0.1 (+https://github.com/shohei0205/yamamuki)"
        // 種類ごとの取得元で、取ったカタログを使い回す(選択画面で種類の数だけ取り直さないように)。
        let catalogCache = PeakCatalogCache()
        var caches: [PeakDataset: FileMountainCache] = [:]
        var repositories: [PeakDataset: MountainRepository] = [:]
        var updaters: [PeakDataset: PeakDataUpdater] = [:]
        var stores: [PeakDataset: PeakDataStore] = [:]
        for d in PeakDataset.allCases {
            // osm-peaks は 0.7.0 までと同じ置き場所のまま。
            let directory = support.appendingPathComponent(d == .osmPeaks ? "mountains" : "mountains-\(d.id)", isDirectory: true)
            let cache = FileMountainCache(directory: directory)
            let store = PeakDataStore(dataset: d)
            caches[d] = cache
            stores[d] = store
            repositories[d] = MountainRepository(cache: cache)
            updaters[d] = PeakDataUpdater(
                source: PeakData.source(Self.peakDataChannel, dataset: d, userAgent: userAgent, catalogCache: catalogCache),
                cache: cache,
                archive: store.archive,
                dataset: d
            )
        }
        self.caches = caches
        self.repositories = repositories
        peakDataUpdaters = updaters
        peakDataStores = stores
        let saved = SettingsStore().load()
        peakData = stores[saved.peakDataset]!.load()
        peakDataUpdateFound = stores[saved.peakDataset]!.updateFound
        settings = saved
        rangeKm = Double(saved.initialRangeKm)
        surfaceUserAgent = userAgent
        surfaceCatalogCache = catalogCache
        let gate = OnlineSurfaceGate()
        gate.set(wifiOnly: saved.onlineSurfaceWifiOnly)
        onlineSurfaceGate = gate
        onlineSurfaceClient = OnlineSurfaceClient(userAgent: userAgent, allowed: { gate.allowed })
        authorization = locationService.authorization
        preciseLocation = locationService.isPreciseLocation
        locationService.apply(saved.sensorPrecision)

        locationService.onLocation = { [weak self] in self?.onLocation($0) }
        locationService.onHeading = { [weak self] in self?.heading = $0 }
        locationService.onHeadingAccuracyLow = { [weak self] in self?.headingAccuracyLow = $0 }
        networkMonitor.onChange = { [weak self] in self?.onConnectivity($0) }
        networkMonitor.onWifiChange = { [weak self] onWifi in
            guard let self, onWifi != isOnWifi else { return }
            onlineSurfaceGate.set(onWifi: onWifi)
            isOnWifi = onWifi
        }
        locationService.onAuthorizationChange = { [weak self] status in
            guard let self else { return }
            authorization = status
            preciseLocation = locationService.isPreciseLocation
            if preciseLocation { preciseLocationDeclined = false }
            if hasLocationPermission { locationService.start() }
        }
        rebuildPeakData()
        refreshPeakGroups()
    }

    /// 画面が前面に出たとき。初回は山データをダウンロードするかに答えてから位置情報の許可を求める(ダイアログを重ねない)。
    func start() {
        if !settings.peakDataAsked {
            checkPeakDataOnFirstLaunch()
        } else if authorization == .notDetermined {
            locationService.requestAuthorization()
        }
        locationService.start()
        // 設定で選んでいれば、新しい山データがあるかを確かめる(前回から 30 日たっていなければ何もしない)。
        autoCheckPeakData()
    }

    func stop() {
        // 北向き・現在地への復帰のアニメーションは止めない。コントロールセンターを引き出すなど
        // 非アクティブになっただけで途中の位置と方角に取り残されないよう、戻ったら最後まで進める。
        locationService.stop()
    }

    /// 画面の向きが変わったときに、方位を測る基準の辺を合わせる。
    @MainActor func updateHeadingOrientation() {
        locationService.updateHeadingOrientation()
    }

    func requestLocationPermission() {
        locationService.requestAuthorization()
    }

    func requestPreciseLocation() {
        locationService.requestPreciseLocation { [weak self] precise in
            guard let self else { return }
            preciseLocation = precise
            preciseLocationDeclined = !precise
        }
    }

    private func onLocation(_ loc: CLLocation) {
        // 高さを持たない位置(verticalAccuracy が負)では、標高の表示が消えないよう直前の標高を引き継ぐ(表示だけ。gpsAltitude は引き継がない)。
        let gps = loc.verticalAccuracy >= 0 ? GpsAltitude(altitudeM: loc.altitude, accuracyM: loc.verticalAccuracy) : nil
        let msl = gps?.altitudeM ?? gpsLocation?.mslAltitudeM
        let point = GeoPoint(latitude: loc.coordinate.latitude, longitude: loc.coordinate.longitude, mslAltitudeM: msl,
                             gpsAltitude: gps)
        let moved = gpsLocation?.latitude != point.latitude || gpsLocation?.longitude != point.longitude
        gpsLocation = point
        // 手動位置モードでは表示範囲を動かさず、双眼鏡と山までの距離だけを現在地に合わせる。
        // 検索位置モードでは双眼鏡は山頂に置いたままなので、現在地を覚えるだけにする。
        if viewpoint == nil && moved { updatePeaks(at: point) }
        guard !exploring else { return }
        location = point
        if movedFromFetched(point) { fetch() }
    }

    private func onConnectivity(_ connected: Bool) {
        guard connected != isConnected else { return }
        isConnected = connected
        // 圏外で確かめられなかった分を、つながったときに確かめる(前回から 30 日たっていなければ何もしない)。
        if connected { autoCheckPeakData() }
    }

    /// ピンチの倍率(前回からの変化分)。
    func onZoom(_ zoom: Double) {
        guard !panorama else { return }
        // 慣性からも呼ぶので、慣性は止めない(指が触れたときに止めてある)。
        northUpTask?.cancel()
        rangeKm = DialGeometry.zoomedRange(rangeKm, zoom: zoom)
        if useNationwide { fetchForViewport() } else if requestedNationwide || fetchRadiusKm > fetchedRadiusKm { fetch() }
    }

    /// 一本指のドラッグ。モードは右下のボタンだけで切り替えるので、ヘディングアップ中は何もしない。
    func onPan(dx: Double, dy: Double, chartHeight: Double) {
        guard exploring, !panorama else { return }
        northUpTask?.cancel()
        guard let here = location else { return }
        let base = observer ?? here
        let origin = MapCenter(base.latitude, base.longitude)
        let from = MapCenter(here.latitude, here.longitude)
        let target = PanGeometry.pan(origin, viewport: from, dx: dx, dy: dy,
            scale: chartHeight / rangeKm, heading: displayHeading)
        let (next, pull) = fling.mapPull.constrain(origin, from: from, target: target,
            scale: chartHeight / rangeKm, heading: displayHeading, coverage: peakData?.coverage)
        if pull != fling.mapPull { fling.mapPull = pull }
        guard next != MapCenter(here.latitude, here.longitude) else { return }
        beginExploring()
        location = GeoPoint(latitude: next.latitude, longitude: next.longitude, mslAltitudeM: nil)
        fetchForViewport()
    }

    /// 右下のボタンで手動位置モードにする。地図の向きは今の方位のまま止め、双眼鏡が上を向いたまま切り替わるようにする。
    func enterManual() {
        stopMoving()
        guard location != nil, !panorama else { return }
        beginExploring()
        if useNationwide != requestedNationwide { fetch() }
    }

    private func beginExploring() {
        lockedHeading = displayHeading
        exploring = true
    }

    /// 双眼鏡が画面内なら双眼鏡、画面外なら画面中央を軸に、約0.5秒で北へ回す。
    func faceNorth(canvasWidth: Double, canvasHeight: Double) {
        turnMap(from: displayHeading, facingDevice: false, canvasWidth: canvasWidth, canvasHeight: canvasHeight)
    }

    /// 手動位置モードのまま、約0.5秒で地図を端末の向きに合わせる。合わせたあとは端末の向きに付いていかない。
    func faceDevice(canvasWidth: Double, canvasHeight: Double) {
        guard exploring, let startHeading = lockedHeading else { return }
        turnMap(from: startHeading, facingDevice: true, canvasWidth: canvasWidth, canvasHeight: canvasHeight)
    }

    /// 双眼鏡が画面内なら双眼鏡、画面外なら画面中央を軸に、約0.5秒で地図を北(facingDevice なら端末の向き)へ回す。
    /// 回している間も端末は動くので、端末の向きは毎回読み直す。
    private func turnMap(from startHeading: Double, facingDevice: Bool, canvasWidth: Double, canvasHeight: Double) {
        guard let viewport = location, canvasHeight.isFinite, canvasHeight > DialGeometry.chartInsetFor(originBottom: originBottom) else { return }
        stopMoving()
        let observer = self.observer ?? viewport
        let aroundCenter = !PanGeometry.isObserverVisible(MapCenter(observer.latitude, observer.longitude),
            viewport: MapCenter(viewport.latitude, viewport.longitude), heading: startHeading,
            rangeKm: rangeKm, canvasWidth: canvasWidth, canvasHeight: canvasHeight, originBottom: originBottom)
        let range = rangeKm
        let originBottom = self.originBottom
        beginExploring()
        northUpTask = Task { @MainActor [weak self] in
            var turn = HeadingTurn(start: startHeading, target: facingDevice ? self?.heading ?? startHeading : 0)
            let finished = await Self.animateTurn { progress in
                guard let self else { return false }
                let nextHeading = turn.heading(target: facingDevice ? self.heading ?? startHeading : 0, progress: progress)
                let next = PanGeometry.rotateViewport(MapCenter(observer.latitude, observer.longitude),
                    viewport: MapCenter(viewport.latitude, viewport.longitude), heading: startHeading,
                    nextHeading: nextHeading, rangeKm: range, canvasHeight: canvasHeight, aroundCenter: aroundCenter,
                    originBottom: originBottom)
                self.location = next == MapCenter(viewport.latitude, viewport.longitude) ? viewport
                    : GeoPoint(latitude: next.latitude, longitude: next.longitude, mslAltitudeM: nil)
                self.lockedHeading = nextHeading
                return true
            }
            if finished { self?.fetchForViewport() }
        }
    }

    /// 地図や眺望の向きを動かす約0.5秒の間、約16ミリ秒ごとに `step` へ進み具合(0〜1)を渡す。最後は 1 を渡す。
    /// `step` が false を返すか取り消されたら途中でやめて false を、最後まで動かしたら true を返す。
    @MainActor static func animateTurn(_ step: @MainActor (Double) -> Bool) async -> Bool {
        let started = ProcessInfo.processInfo.systemUptime
        while !Task.isCancelled {
            let progress = min(1, (ProcessInfo.processInfo.systemUptime - started) / 0.5)
            guard step(progress) else { return false }
            if progress >= 1 { return !Task.isCancelled }
            do { try await Task.sleep(nanoseconds: 16_000_000) } catch { return false }
        }
        return false
    }

    func onTransform(zoom: Double, rotation: Double, previous: PlanOffset, midpoint: PlanOffset, chartHeight: Double) {
        guard !panorama else { return }
        northUpTask?.cancel()
        guard exploring, let oldHeading = lockedHeading else { onZoom(zoom); return }
        guard let observer, let viewport = location,
              rotation.isFinite, chartHeight.isFinite, chartHeight > 0 else { return }
        let range = DialGeometry.zoomedRange(rangeKm, zoom: zoom)
        let nextHeading = Heading.normalize(oldHeading - rotation)
        let origin = MapCenter(observer.latitude, observer.longitude)
        let from = MapCenter(viewport.latitude, viewport.longitude)
        let target = PanGeometry.transformViewport(origin, viewport: from, previous: previous, midpoint: midpoint,
            oldScale: chartHeight / rangeKm, newScale: chartHeight / range,
            oldHeading: oldHeading, newHeading: nextHeading)
        let (next, pull) = fling.mapPull.constrain(origin, from: from, target: target,
            scale: chartHeight / range, heading: nextHeading, coverage: peakData?.coverage)
        if pull != fling.mapPull { fling.mapPull = pull }
        location = GeoPoint(latitude: next.latitude, longitude: next.longitude, mslAltitudeM: nil)
        rangeKm = range
        lockedHeading = nextHeading
        fetchForViewport()
    }

    func resetCenter() {
        stopMoving()
        guard let startLocation = location, let startObserver = gpsLocation else { return }
        let startHeading = displayHeading
        // 双眼鏡は現在地に付いているので、表示範囲と方角だけを戻す。途中で止めても双眼鏡は現在地に残る。
        let initialOffset = PanGeometry.observerOffset(MapCenter(startObserver.latitude, startObserver.longitude),
            viewport: MapCenter(startLocation.latitude, startLocation.longitude), heading: startHeading)
        returnGeneration += 1
        let generation = returnGeneration
        returning = true
        northUpTask = Task { @MainActor [weak self] in
            defer { if self?.returnGeneration == generation { self?.returning = false } }
            // 回している間に端末の向きが戻り先の真後ろをまたいでも、途中で逆回りしないようにする。
            var turn = HeadingTurn(start: startHeading, target: self?.heading ?? startHeading)
            let finished = await Self.animateTurn { t in
                guard let self, let target = self.gpsLocation else { return false }
                let fraction = t * t * (3 - 2 * t)
                let nextHeading = turn.heading(target: self.heading ?? startHeading, progress: t)
                let viewport = PanGeometry.returnViewport(MapCenter(target.latitude, target.longitude),
                    initialOffset: initialOffset, heading: nextHeading, fraction: fraction)
                self.location = GeoPoint(latitude: viewport.latitude, longitude: viewport.longitude, mslAltitudeM: target.mslAltitudeM)
                self.lockedHeading = t < 1 ? nextHeading : nil
                self.exploring = t < 1
                return true
            }
            if finished { self?.fetch() }
        }
    }

    /// 検索で選んだ山を、検索位置モードで表示する。双眼鏡の代わりにその山頂を距離と方位の基準にし、画面の中央に置く。
    /// 向きは今の向きのまま止める(手動位置モードに入るときと同じ)。canvasHeight は pt。
    func showFromMountain(_ mountain: Mountain, canvasHeight: Double) {
        stopMoving()
        manualBeforePanorama = nil
        closeSearch()
        let heading = displayHeading
        // 眺望では山頂から見渡すので、表示範囲の基準も山頂に置く。
        let viewport = panorama ? MapCenter(mountain.latitude, mountain.longitude)
            : PanGeometry.centeredViewport(MapCenter(mountain.latitude, mountain.longitude),
                heading: heading, rangeKm: rangeKm, canvasHeight: canvasHeight, originBottom: originBottom)
        viewpoint = mountain
        location = GeoPoint(latitude: viewport.latitude, longitude: viewport.longitude, mslAltitudeM: nil)
        lockedHeading = heading
        exploring = true
        returning = false
        // 読み込みが終わるまでは、前の場所の山を残さず、選んだ山頂だけを出す。
        mapPeaks = nil
        peaks = [mountain]
        updatePeaks(at: GeoPoint(latitude: mountain.latitude, longitude: mountain.longitude, mslAltitudeM: mountain.elevationM))
        fetchedCenter = nil
        fetch()
    }

    /// 検索位置モードをやめ、現在地のヘディングアップに戻す。
    /// 画面が急に切り替わらないよう、手動位置モードから戻るときと同じく、約0.5秒で地図を現在地へ滑らせて端末の向きに回す。
    /// 現在地がまだ分からないときは、動かす先が無いのでそのままヘディングアップにする。
    func leaveViewpoint() {
        stopMoving()
        viewpoint = nil
        returning = false
        guard let gps = gpsLocation else {
            location = nil
            lockedHeading = nil
            exploring = false
            mapPeaks = nil
            peaks = []
            mountains = []
            summit = nil
            fetchedCenter = nil
            return
        }
        // 眺望では地図を滑らせないので、すぐに現在地へ戻す。
        if panorama {
            location = gps
            lockedHeading = nil
            exploring = false
            updatePeaks(at: gps)
            fetchedCenter = nil
            fetch()
            return
        }
        // 双眼鏡を現在地に戻してから、手動位置モードと同じ動きで現在地へ戻す。山は戻り終えたときに読み直す。
        exploring = true
        updatePeaks(at: gps)
        resetCenter()
    }

    // 3D で周辺の山だけを読み込んでも、2D に戻る瞬間に全国分を復元する。
    private struct MapPeaks {
        let raw: [Mountain]
        let mountains: [NearbyMountain]
        let summit: NearbyMountain?
        let observer: GeoPoint?
        let settings: Settings
        let groups: [TagGroup]?
        let incomplete: Bool
    }
    private var mapPeaks: MapPeaks?
    private var manualBeforePanorama: (location: GeoPoint, heading: Double)?

    /// 3D では双眼鏡の位置を基準に山を読み込み、2D では選択した山頂を中央に置くか、手動で動かした地図を復元する。
    func setPanorama(_ on: Bool, canvasHeight: Double) {
        guard on != panorama else { return }
        stopMoving()
        if on && exploring && useNationwide && loadedNationwide && !returning {
            mapPeaks = MapPeaks(raw: peaks, mountains: mountains, summit: summit, observer: observer,
                settings: settings, groups: peakGroups, incomplete: incomplete)
        }
        panorama = on
        if on {
            if viewpoint == nil, !returning, let location, let lockedHeading {
                manualBeforePanorama = (location, lockedHeading)
            }
            returning = false
            if let viewpoint {
                location = GeoPoint(latitude: viewpoint.latitude, longitude: viewpoint.longitude, mslAltitudeM: viewpoint.elevationM)
            } else {
                exploring = false
                lockedHeading = nil
                location = gpsLocation ?? location
            }
        } else if let viewpoint {
            let center = PanGeometry.centeredViewport(MapCenter(viewpoint.latitude, viewpoint.longitude),
                heading: displayHeading, rangeKm: rangeKm, canvasHeight: canvasHeight, originBottom: originBottom)
            location = GeoPoint(latitude: center.latitude, longitude: center.longitude, mslAltitudeM: nil)
        } else if let saved = manualBeforePanorama {
            location = saved.location
            lockedHeading = saved.heading
            exploring = true
            manualBeforePanorama = nil
        }
        if !on {
            if exploring && useNationwide {
                if let saved = mapPeaks, saved.observer?.latitude == observer?.latitude,
                   saved.observer?.longitude == observer?.longitude, saved.settings.peakDataset == settings.peakDataset,
                   saved.settings.minElevationM == settings.minElevationM, saved.settings.peakGroups == settings.peakGroups,
                   saved.groups == peakGroups {
                    peaks = saved.raw
                    loadedNationwide = true
                    mountains = saved.mountains
                    summit = saved.summit
                    incomplete = saved.incomplete
                } else {
                    peaks = []
                    mountains = []
                    summit = nil
                    incomplete = false
                }
            }
            mapPeaks = nil
        }
        fetch()
    }

    /// 山の検索画面を開き、端末に保存している山を読み込む。
    func openSearch() {
        searchTask?.cancel()
        if search == nil { searchQuery = "" }
        let selected = settings.peakGroups
        search = SearchState()
        if let searchIndex, searchIndex.selected == selected {
            search?.groups = searchIndex.groups
            search?.loading = false
            if !searchQuery.isEmpty { runSearch() }
            return
        }
        searchIndex = nil
        searchTask = Task { @MainActor [weak self] in
            guard let self else { return }
            let list = nationwideMountains()
            let all = await list.value
            guard !Task.isCancelled, !list.isCancelled else { return }
            let prepared = await Task.detached {
                let groups = selected.isEmpty ? [] : TagGroups.effective(selected: selected, groups: TagGroups.of(all.map(\.tags)))
                let targets = groups.isEmpty ? all : all.filter { $0.inTagGroups(groups) }
                return SearchIndex(selected: selected, groups: groups, index: MountainSearch(targets))
            }.value
            guard !Task.isCancelled, !list.isCancelled, search != nil else { return }
            if !all.isEmpty { searchIndex = prepared }
            search?.loading = false
            search?.noData = all.isEmpty
            search?.groups = prepared.groups
            runSearch()
        }
    }

    #if PROMO_EXPORT
    /// 動画に書き出す山(`PanoramaExport`)。同じ名前の山が複数あれば、`near` に最も近い山か、無ければタグの多い山・高い山を選ぶ。
    /// `near` から 1km 以内に無ければ、その地点を山として扱う。
    @available(iOS 16, *)
    func exportMountain(named name: String, near: (latitude: Double, longitude: Double)?) async throws -> Mountain {
        let found = await cache.allMountains().filter { $0.name == name }
        if let near {
            func km(_ m: Mountain) -> Double { GeoMath.distanceKm(near.latitude, near.longitude, m.latitude, m.longitude) }
            if let nearest = found.min(by: { km($0) < km($1) }), km(nearest) <= 1 { return nearest }
            return Mountain(id: "export:\(name)", name: name, latitude: near.latitude, longitude: near.longitude, elevationM: nil)
        }
        guard let best = found.max(by: { ($0.tags.count, $0.elevationM ?? 0) < ($1.tags.count, $1.elevationM ?? 0) }) else {
            throw PanoramaExport.Failure(description: "この名前の山がありません") // 文言チェック対象外
        }
        return best
    }

    /// 空撮の動画(`DroneExport`)で山名を出す山。設定の標高とグループで絞り込む。
    func exportMountains() async -> [Mountain] {
        let all = await cache.allMountains()
        let groups = TagGroups.effective(selected: settings.peakGroups, groups: TagGroups.of(all.map(\.tags)))
        return all.filter { $0.meetsMinElevation(settings.minElevationM) && $0.inTagGroups(groups) }
    }
    #endif

    /// 検索画面の入力が変わった。
    func onSearchQuery(_ query: String) {
        searchQuery = query
        runSearch()
    }

    /// 検索画面を閉じる。次回のために検索用の索引だけ残す。
    func closeSearch() {
        searchTask?.cancel()
        searchQuery = ""
        search = nil
    }

    private func runSearch() {
        guard let searchIndex, search != nil else { return }
        // 並びは実際の現在地から近い順(検索位置モードでも山頂からではなく現在地から)。
        search?.results = searchIndex.index.search(searchQuery, latitude: gpsLocation?.latitude, longitude: gpsLocation?.longitude)
    }

    private func fetchForViewport() {
        guard let here = location else { return }
        // 読み込み中の全国分は、移動しても取り消さない。
        if useNationwide && requestedNationwide && !loadedNationwide && loading { return }
        if useNationwide != requestedNationwide || movedFromFetched(here) || fetchRadiusKm > fetchedRadiusKm { fetch() }
    }

    /// 手動の広域表示だけ、先読みした範囲で移動をまとめる。
    private func movedFromFetched(_ p: GeoPoint) -> Bool {
        guard let center = fetchedCenter else { return true }
        // 広域の先読み幅より短い移動でも、配信地域の境を越えたら警告を判定し直す。
        if useNationwide, let coverage = peakData?.coverage,
           coverage.contains(MapCenter(center.latitude, center.longitude)) !=
            coverage.contains(MapCenter(p.latitude, p.longitude)) { return true }
        let step = exploring && !panorama ? DialGeometry.panRefetchKm(rangeKm, loadedKm: fetchedRadiusKm) : 1
        return GeoMath.distanceKm(center.latitude, center.longitude, p.latitude, p.longitude) > step
    }

    /// 通信エラーの知らせを閉じる。
    func dismissFetchError() { fetchErrorMessage = nil }

    /// 通信エラーの知らせから、山データを取り直す。
    /// ダウンロードに失敗したあとなら、もう答えをもらっているので、大きさを聞き直さずに同じ版を取り直す。
    func retryAfterFetchError() {
        fetchErrorMessage = nil
        if let failedOffer {
            installPeakData(failedOffer.offer, dataset: failedOffer.dataset)
        } else {
            updatePeakData()
        }
    }

    func updateSettings(_ transform: (inout Settings) -> Void) {
        let before = settings
        var after = settings
        transform(&after)
        settings = after
        // 動画の素材を作るときの設定は、ふだんの開発版に残さない。
        #if !PROMO_EXPORT
        settingsStore.save(after)
        #endif

        if after.sensorPrecision != before.sensorPrecision {
            locationService.apply(after.sensorPrecision)
        }
        if after.minElevationM != before.minElevationM || after.peakGroups != before.peakGroups, let here = observer {
            updatePeaks(at: here)
        }
        // 起動時の範囲を変えたら、試しやすいよう今の表示にもすぐ反映する。
        if after.initialRangeKm != before.initialRangeKm {
            rangeKm = Double(after.initialRangeKm)
            if useNationwide != requestedNationwide || fetchRadiusKm > fetchedRadiusKm { fetch() }
        }
        // 「眺望の距離」を延ばしたら、遠くの山も読み込む。
        if after.panoramaDistanceKm != before.panoramaDistanceKm, fetchRadiusKm > fetchedRadiusKm { fetch() }
        // 自動の確認をオンにしたら、次にアプリを開くのを待たずに確かめる(前回から 30 日たっていなければ何もしない)。
        if after.autoCheckPeakData && !before.autoCheckPeakData { autoCheckPeakData() }
        if after.peakDataset != before.peakDataset { onDatasetChanged() }
    }

    /// 使う山データを切り替えたら、その種類の山を読み直す。前の種類の山を選んでいた検索位置モード・検索画面はやめ、
    /// 方位盤の絞り込みのグループも作り直す(種類に無いグループは、選んでいないものとして扱う)。
    private func onDatasetChanged() {
        fetchTask?.cancel()
        closeSearch()
        discardMountainList()
        mapPeaks = nil
        peaks = []
        fetchedCenter = nil
        viewpoint = nil
        mountains = []
        summit = nil
        peakGroups = nil
        peakData = store().load()
        peakDataUpdateFound = store().updateFound
        peakDataNotice = nil
        refreshPeakGroups()
        fetch()
    }

    /// 設定画面を開いたとき。
    func refreshPeakData() {
        peakData = store().load()
        refreshPeakGroups()
    }

    /// 取り込み済みの山データ(使っている種類の)の出典を、端末に残した manifest から読む(通信はしない)。
    func peakDataCredits() async -> PeakDataCredits? {
        let store = store()
        let manifest = await store.archive.readManifest()
        return PeakDataCreditsReader.read(installed: store.load(), manifest: manifest)
    }

    /// 保存している山データから山のグループの一覧を作り直し、方位盤の絞り込みにも反映する。
    private func refreshPeakGroups() {
        let dataset = dataset
        let list = nationwideMountains()
        Task { @MainActor [weak self] in
            let groups = await Task.detached { TagGroups.of(await list.value.map(\.tags)) }.value
            guard let self, !list.isCancelled, dataset == self.dataset else { return }
            peakGroups = groups
            if let here = observer { updatePeaks(at: here) }
        }
    }

    /// 山データの選択画面を開く。取得済みの種類はすぐ出し、通信できればカタログで取り込める版を確かめて、
    /// 取得していない種類(カタログにあるもの)と、取得済みの種類の更新を足す。データ本体は取らない。
    func openPeakDataList() {
        listTask?.cancel()
        listOffers = [:]
        let connected = isConnected
        peakDataList = PeakDataListState(entries: installedEntries(), checking: connected, offline: !connected)
        guard connected else { return }
        listTask = Task { @MainActor [weak self] in
            for d in PeakDataset.allCases {
                guard let self, !Task.isCancelled else { return }
                let store = store(d)
                let installed = await installedWithMountains(d)
                var entry: PeakDataEntry?
                do {
                    switch try await peakDataUpdaters[d]!.check(installed: installed) {
                    case .upToDate(let latest):
                        store.save(latest)
                        store.saveUpdateFound(false)
                        entry = PeakDataEntry(dataset: d, installed: latest)
                    case .available(let offer):
                        listOffers[d] = offer
                        if installed != nil { store.saveUpdateFound(true) }
                        entry = PeakDataEntry(dataset: d, installed: installed, available: offer.manifest, updateFound: installed != nil)
                    }
                } catch {
                    if Task.isCancelled { return }
                    // カタログに無い種類(配布版で stable が無いなど)と、通信の失敗。取得済みなら、そのまま使える。
                    logger.warning("山データ(\(d.id, privacy: .public))の確認に失敗: \(String(describing: error), privacy: .public)")
                    entry = store.load().map { PeakDataEntry(dataset: d, installed: $0, updateFound: store.updateFound) }
                }
                guard !Task.isCancelled else { return }
                updateListEntry(d, entry)
                if d == dataset {
                    peakData = store.load()
                    peakDataUpdateFound = store.updateFound
                }
            }
            self?.peakDataList?.checking = false
        }
    }

    func closePeakDataList() {
        listTask?.cancel()
        listOffers = [:]
        peakDataList = nil
    }

    /// 選択画面で消した `d` の取り込める版を確かめ直す。開いたときの確認で最新だった種類は版を覚えていないので、
    /// そのままでは行が消えてダウンロードし直せない。カタログは使い回すので、取り直すのは manifest だけ。
    /// 選択画面を閉じているときと圏外のとき、確かめられなかったときは nil。
    @MainActor private func recheckForList(_ d: PeakDataset) async -> PeakDataOffer? {
        guard peakDataList != nil, isConnected else { return nil }
        do {
            guard case .available(let offer) = try await peakDataUpdaters[d]!.check(installed: nil) else { return nil }
            listOffers[d] = offer
            return offer
        } catch {
            logger.warning("山データ(\(d.id, privacy: .public))の確認に失敗: \(String(describing: error), privacy: .public)")
            return nil
        }
    }

    /// `d` の取り込み済みの記録。記録があっても保存している山が 0 件なら(消去の途中でアプリが終わったときなど)、
    /// まだ取得していないものとして nil を返す。
    @MainActor private func installedWithMountains(_ d: PeakDataset) async -> InstalledPeakData? {
        guard let installed = store(d).load(), await caches[d]!.hasMountains() else { return nil }
        return installed
    }

    /// 取得済みの種類の行。
    private func installedEntries() -> [PeakDataEntry] {
        PeakDataset.allCases.compactMap { d in
            store(d).load().map { PeakDataEntry(dataset: d, installed: $0, updateFound: store(d).updateFound) }
        }
    }

    /// 選択画面の `d` の行を `entry` にする。nil なら行を消す。
    private func updateListEntry(_ d: PeakDataset, _ entry: PeakDataEntry?) {
        guard var list = peakDataList else { return }
        list.entries = (list.entries.filter { $0.dataset != d } + [entry].compactMap { $0 })
            .sorted { PeakDataset.allCases.firstIndex(of: $0.dataset)! < PeakDataset.allCases.firstIndex(of: $1.dataset)! }
        peakDataList = list
    }

    /// 選択画面で `d` を選んだ。取得済みならすぐ切り替え、まだなら大きさを見せてダウンロードするかを聞き、
    /// 取り込めたら切り替える。記録があっても保存している山が 0 件なら(削除の途中でアプリが終わったときなど)、
    /// 空のデータに切り替えず、まだ取得していないものとして扱う。
    func choosePeakData(_ d: PeakDataset) {
        Task { @MainActor in
            if await installedWithMountains(d) != nil {
                updateSettings { $0.peakDataset = d }
                return
            }
            guard let offer = listOffers[d] else { return }
            failedOffer = nil
            peakDataOfferDataset = d
            peakDataOfferFirst = d
            peakDataOffer = offer
        }
    }

    /// `d` の山データを消す(記録・端末に残した gz・保存した山)。使っている種類なら、方位盤は「山データ未取得」の状態になる。
    func deletePeakData(_ d: PeakDataset) {
        if d == dataset { fetchTask?.cancel() }
        autoCheckTask?.cancel()
        Task { @MainActor in
            // 記録を先に消す。消している途中でアプリが終わっても、記録だけが残って「最新です」となり、
            // 取り直せなくなることがないように。
            store(d).clear()
            await caches[d]!.clear()
            // 行は「未取得」にしておき、取り込める版が分かったら選べるようにする。
            updateListEntry(d, PeakDataEntry(dataset: d, installed: nil, available: listOffers[d]?.manifest))
            if d == dataset {
                peakData = nil
                peakDataNotice = nil
                peakDataUpdateFound = false
                discardMountainList()
                mapPeaks = nil
                peaks = []
                mountains = []
                summit = nil
                refreshPeakGroups()
                fetch()
            }
            // 確かめ直しの通信は、方位盤を更新したあとで行う(通信が遅くても方位盤を待たせない)。
            guard listOffers[d] == nil else { return }
            let offer = await recheckForList(d)
            // 確かめている間に取り込み直していたら、行はそのまま。
            if store(d).load() == nil {
                updateListEntry(d, offer.map { PeakDataEntry(dataset: d, installed: nil, available: $0.manifest) })
            }
        }
    }

    /// 通信せず、保存済みのデータだけで今の周辺を読み直す。
    /// 取得中の通信や、出ている知らせには触れない。
    private func reloadFromCache() {
        discardMountainList()
        if search != nil { openSearch() }
        mapPeaks = nil
        guard let here = location else { return }
        let radius = readRadiusKm
        Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                incomplete = try await loadPeaks(around: here, radiusKm: radius)
            } catch {
                logger.error("山データの読み直しに失敗: \(String(describing: error), privacy: .public)")
            }
        }
    }

    /// 今の表示範囲の山を、保存済みのデータから読み込む。方位盤からは通信しない
    /// (山データは初回の問い合わせか設定画面で、yamamuki-data から全国分をまとめて取得する)。
    private func fetch() {
        guard let here = location else { return }
        let radius = readRadiusKm
        requestedNationwide = useNationwide
        fetchedCenter = here
        fetchedRadiusKm = radius
        fetchTask?.cancel()
        fetchTask = Task { @MainActor [weak self] in
            guard let self else { return }
            let checking = useNationwide && loadedNationwide
            loading = !checking
            do {
                // 全国分の初回読み込みは地図の中心に依存しないので、スクロールの停止を待たない。
                if exploring && (!useNationwide || checking) { try await Task.sleep(nanoseconds: 250_000_000) }
                incomplete = try await loadPeaks(around: here, radiusKm: radius, reuseNationwide: true)
                loading = false
                if useNationwide && !checking && loadedNationwide { fetchForViewport() }
            } catch {
                guard !Task.isCancelled else { return }
                logger.error("山データの読み込みに失敗: \(String(describing: error), privacy: .public)")
                loading = false
            }
        }
    }

    /// `here` から `radius` の範囲の山を保存済みのデータから読み、方位盤に出す候補にする(通信はしない)。
    /// 範囲内に一度も取得できていない地域があれば true を返す。
    /// 新しい読み込みに置き換わって取り消されていたら、古い結果で上書きせずに CancellationError を投げる。
    @MainActor private func loadPeaks(around here: GeoPoint, radiusKm radius: Double, reuseNationwide: Bool = false) async throws -> Bool {
        let source = dataset
        let nationwide = useNationwide
        // 提供範囲のない旧版では、山のない区画を未取得と区別できない。
        let installed = peakData != nil
        let outside = peakData?.coverage?.contains(MapCenter(here.latitude, here.longitude)) == false
        let ignoreMissing: @Sendable (Tile) -> Bool = peakData?.coverage?.ignoresMissing(
            latitude: here.latitude, longitude: here.longitude) ?? { _ in installed }
        let missing: Bool
        let nearby: [NearbyMountain]?
        let loaded: [Mountain]
        if nationwide {
            // 移動で変わるのは未取得区画の有無だけ。保存データの更新時は全国分も読み直す。
            let box = BoundingBox.around(here.latitude, here.longitude, radiusKm: radius)
            missing = try await repository.isIncomplete(box, ignoreMissing: ignoreMissing)
            try Task.checkCancellation()
            if reuseNationwide && loadedNationwide { return outside || missing }
            let list = nationwideMountains()
            loaded = await list.value
            if list.isCancelled { throw CancellationError() }
            nearby = nil
        } else {
            let result = try await repository.mountainsAround(latitude: here.latitude, longitude: here.longitude,
                radiusKm: radius, ignoreMissing: ignoreMissing)
            missing = result.incomplete
            nearby = result.mountains
            loaded = result.mountains.map(\.mountain)
        }
        try Task.checkCancellation()
        let eye = observer ?? here
        let elevation = settings.minElevationM
        let groups = TagGroups.effective(selected: settings.peakGroups, groups: peakGroups)
        let (top, filtered) = await Task.detached {
            let all: [NearbyMountain]
            if let nearby, eye.latitude == here.latitude && eye.longitude == here.longitude {
                all = nearby
            } else {
                all = loaded.map { $0.seen(fromLatitude: eye.latitude, longitude: eye.longitude) }
            }
            return Self.selectPeaks(all, minElevation: elevation, groups: groups)
        }.value
        try Task.checkCancellation()
        guard dataset == source && nationwide == useNationwide else { throw CancellationError() }
        peaks = loaded
        loadedNationwide = nationwide
        let point = observer ?? here
        if point.latitude == eye.latitude && point.longitude == eye.longitude && settings.minElevationM == elevation
            && TagGroups.effective(selected: settings.peakGroups, groups: peakGroups) == groups {
            mountains = filtered
            summit = top
        } else {
            updatePeaks(at: point)
        }
        return outside || missing
    }

    /// アプリの更新で山データの読み込み処理が新しくなっていたら、残した gz から通信せずに保存データを作り直す。
    /// 作り直せなければ何もしない(次に更新を確かめたときに取り直す)。
    private func rebuildPeakData() {
        let targets: [(PeakDataset, InstalledPeakData)] = PeakDataset.allCases.compactMap { d in
            guard let installed = store(d).load(), installed.readerVersion < PeakData.readerVersion else { return nil }
            return (d, installed)
        }
        guard !targets.isEmpty, !peakDataUpdating else { return }
        peakDataUpdating = true
        Task { @MainActor [weak self] in
            guard let self else { return }
            defer { peakDataUpdating = false }
            for (d, installed) in targets {
                do {
                    guard let rebuilt = try await peakDataUpdaters[d]!.rebuild(installed: installed) else { continue }
                    store(d).save(rebuilt)
                    if d == dataset {
                        peakData = rebuilt
                        reloadFromCache()
                        refreshPeakGroups()
                    }
                } catch {
                    logger.warning("山データ(\(d.id, privacy: .public))の作り直しに失敗: \(String(describing: error), privacy: .public)")
                }
            }
        }
    }

    /// 設定で自動の確認をオンにしているとき、前回の確認から 30 日たっていれば、新しい山データがあるかを確かめる。
    /// アプリが前面に出たとき、通信できるようになったとき、設定をオンにしたときに呼ぶ。
    /// 確かめるだけで取り込まず、新しい版が見つかったら方位盤にラベルを出す(タップで「更新を確認」と同じ流れ)。
    /// 利用者が頼んだ通信ではないので、失敗しても知らせず、次の機会に確かめ直す。
    /// まだ山データを取得していないときと、取り直しが要るとき(そのラベルが出ている)は確かめない。
    func autoCheckPeakData() {
        // 取得済みの種類をすべて確かめる(使っていない種類の更新は、選択画面に出す)。
        let targets: [(PeakDataset, InstalledPeakData)] = PeakDataset.allCases.compactMap { d in
            guard let installed = store(d).load(), installed.readerVersion >= PeakData.readerVersion else { return nil }
            return (d, installed)
        }
        guard settings.autoCheckPeakData, isConnected, !peakDataUpdating, autoCheckTask == nil, !targets.isEmpty,
              PeakData.autoCheckDue(lastCheckedAt: PeakDataStore.autoCheckedAt, now: Date())
        else { return }
        autoCheckTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { autoCheckTask = nil }
            var checked = false
            for (d, installed) in targets {
                do {
                    let found: Bool
                    let check = try await peakDataUpdaters[d]!.check(installed: installed)
                    // 利用者が頼んだ取得や消去が始まっていたら、古い記録で上書きしない。
                    guard !Task.isCancelled else { return }
                    switch check {
                    case .upToDate(let latest):
                        store(d).save(latest)
                        if d == dataset { peakData = latest }
                        found = false
                    case .available:
                        found = true
                    }
                    store(d).saveUpdateFound(found)
                    if d == dataset { peakDataUpdateFound = found }
                    checked = true
                } catch {
                    if Task.isCancelled { return }
                    logger.warning("山データ(\(d.id, privacy: .public))の自動の確認に失敗: \(String(describing: error), privacy: .public)")
                }
            }
            // どれも確かめられなかったとき(圏外になったなど)は、次の機会に確かめ直す。
            if checked { PeakDataStore.saveAutoCheckedAt(Date()) }
        }
    }

    /// 全国の山データの最新版を確かめる。初回の問い合わせと設定画面のボタンから呼ぶ。
    /// manifest だけを取り、新しい版があれば大きさを見せて、ダウンロードするかを聞く(`answerPeakDataOffer`)。
    /// 圏外と分かっていれば通信を試さずに知らせる。失敗しても、取り込み済みのデータはそのまま残る。
    func updatePeakData() {
        failedOffer = nil
        let d = dataset
        runPeakDataTask { [self] in
            let installed = await installedWithMountains(d)
            switch try await peakDataUpdaters[d]!.check(installed: installed) {
            case .upToDate(let latest):
                store(d).save(latest)
                store(d).saveUpdateFound(false)
                peakData = latest
                peakDataNotice = Strings.text("peak_data_up_to_date")
                peakDataUpdateFound = false
            case .available(let offer):
                peakDataOfferDataset = d
                peakDataOfferFirst = installed == nil ? d : nil
                peakDataOffer = offer
            }
        }
    }

    /// 「山データをダウンロードしますか」への答え。はいなら、確認した版のデータ本体を取得して取り込む。
    func answerPeakDataOffer(download: Bool) {
        guard let offer = peakDataOffer else { return }
        peakDataOffer = nil
        peakDataOfferFirst = nil
        if download { installPeakData(offer, dataset: peakDataOfferDataset) }
        finishFirstLaunch()
    }

    /// 初回起動では、利用者に聞く前に山データの manifest を取り、作った日と大きさを見せてダウンロードするかを聞く
    /// (`answerPeakDataOffer`)。manifest は小さく、配布版では広告でも通信するので、取る前には聞かない。
    private func checkPeakDataOnFirstLaunch() {
        guard !peakDataUpdating, peakDataOffer == nil else { return }
        updatePeakData()
    }

    /// 初回のダウンロードの確認を済ませたことにして、位置情報の許可を求める。確認に答えたときのほか、圏外や通信の失敗で
    /// 確認を出せなかったときも呼ぶ(そのときは方位盤のボタンから取得できる)。
    private func finishFirstLaunch() {
        guard !settings.peakDataAsked else { return }
        updateSettings { $0.peakDataAsked = true }
        if authorization == .notDetermined { locationService.requestAuthorization() }
    }

    /// 確認した版のデータ本体を取得して取り込む。取り込めなければ、「もう一度取得」で取り直せるように残す。
    /// 使っていない種類(選択画面で選んだもの)なら、取り込めたらその種類に切り替える。
    private func installPeakData(_ offer: PeakDataOffer, dataset d: PeakDataset) {
        failedOffer = (d, offer)
        runPeakDataTask { [self] in
            let installed = try await peakDataUpdaters[d]!.install(offer)
            failedOffer = nil
            store(d).save(installed)
            store(d).saveUpdateFound(false)
            listOffers[d] = nil
            updateListEntry(d, PeakDataEntry(dataset: d, installed: installed))
            if d != dataset {
                updateSettings { $0.peakDataset = d }
            } else {
                peakData = installed
                peakDataUpdateFound = false
                reloadFromCache()
                refreshPeakGroups()
            }
            peakDataNotice = Strings.text("peak_data_updated")
        }
    }

    /// 山データの通信を、取得中の表示を出して行う。圏外なら通信せずに知らせ、失敗したら画面中央で知らせる。
    private func runPeakDataTask(_ task: @escaping @MainActor () async throws -> Void) {
        guard !peakDataUpdating else { return }
        guard isConnected else {
            fetchErrorMessage = Self.offlineNotice(hasCache: !peaks.isEmpty)
            peakDataNotice = nil
            finishFirstLaunch()
            return
        }
        // 自動の確認が古い記録を保存して、これから取り込む版の記録を上書きしないよう取り消す。
        autoCheckTask?.cancel()
        peakDataUpdating = true
        peakDataNotice = nil
        Task { @MainActor [weak self] in
            guard let self else { return }
            defer {
                peakDataUpdating = false
                // 初回の確認を出せないまま終わったとき(失敗したときなど)は、待たせずに位置情報の許可へ進む。
                if peakDataOffer == nil { finishFirstLaunch() }
            }
            do {
                try await task()
            } catch {
                logger.warning("山データの取得に失敗: \(String(describing: error), privacy: .public)")
                fetchErrorMessage = Self.errorNotice(for: error, hasCache: !peaks.isEmpty)
            }
        }
    }

    /// 通信エラーの知らせの文言。端末がつながっていないのか、サーバー側の問題かで案内を変える。
    private static func errorNotice(for error: Error, hasCache: Bool) -> String {
        if isOffline(error) { return offlineNotice(hasCache: hasCache) }
        let cause = (error as? PeakDataError).map { Strings.format("peak_data_error_invalid", $0.message) }
            ?? Strings.text("peak_data_error_no_response")
        return withCacheNote(cause, hasCache: hasCache)
    }

    private static func offlineNotice(hasCache: Bool) -> String {
        withCacheNote(Strings.text("peak_data_error_offline"), hasCache: hasCache)
    }

    private static func withCacheNote(_ cause: String, hasCache: Bool) -> String {
        hasCache ? Strings.format("peak_data_error_with_cache", cause) : cause
    }

    /// 端末が通信できない状態で失敗したか。
    private static func isOffline(_ error: Error) -> Bool {
        guard let e = error as? URLError else { return false }
        return [.notConnectedToInternet, .networkConnectionLost, .dataNotAllowed, .internationalRoamingOff].contains(e.code)
    }

    private var readRadiusKm: Double {
        fetchRadiusKm + (exploring && !panorama ? DialGeometry.panMarginKm(rangeKm) : 0)
    }

    /// 山を読み込む半径。眺望では「眺望の距離」まで、方位盤では表示範囲に応じて。
    private var fetchRadiusKm: Double {
        panorama ? Double(settings.panoramaDistanceKm) : DialGeometry.fetchRadiusKm(rangeKm)
    }

    /// [p] から見た山の一覧と、山頂にいるならその山を入れ直す。
    private func updatePeaks(at p: GeoPoint) {
        let all = peaks.map { $0.seen(fromLatitude: p.latitude, longitude: p.longitude) }
        let groups = TagGroups.effective(selected: settings.peakGroups, groups: peakGroups)
        (summit, mountains) = Self.selectPeaks(all, minElevation: settings.minElevationM, groups: groups)
    }

    private static func selectPeaks(_ all: [NearbyMountain], minElevation: Int, groups: [String])
        -> (NearbyMountain?, [NearbyMountain]) {
        let top = summitAt(all)
        let filtered = all.filter {
            $0.mountain.id != top?.mountain.id
                && $0.mountain.meetsMinElevation(minElevation)
                && $0.mountain.inTagGroups(groups)
        }
        return (top, filtered)
    }
}
