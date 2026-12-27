// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import os
import YamamukiCore

/// 選択画面の、地表データのタイプ(「低精細」「標準」)の行。
struct SurfaceTypeEntry: Equatable {
    let type: SurfaceType
    /// タイプが今使っている種類。まだ取得していなければ nil。
    var current: SurfaceDataset?
    /// `current` の取得済みの版。
    var installed: InstalledSurfaceData?
    /// 眺望(3D)に使う地形の種類(カタログの terrain の役割)。まだ取得していなければ nil。
    var terrain: SurfaceDataset?
    /// `terrain` の取得済みの版。
    var terrainInstalled: InstalledSurfaceData?
    /// 取得済みの地表と地形の、大きさの合計と新しい方のリリース日。地表をまだ取得していなければ nil。
    var installedSummary: SurfaceSetSummary?
    /// カタログにある、まだ取り込んでいない地表と地形(同じ種類の新しい版か、タイプが指す先の別の種類)の、大きさの合計と
    /// 新しい方のリリース日。どちらか片方だけが新しければ、その片方の分。無ければ nil。
    var available: SurfaceSetSummary?
    /// カタログでこのタイプに地形がある(方位盤に 2D/3D の切り替えを出す)。
    var terrainOffered = false

    /// 取得済みで、地表か地形に、端末のものと違うデータがある。
    var updateFound: Bool { installed != nil && available != nil }

    var experimental: Bool { (available ?? installedSummary)?.experimental ?? false }
}

/// 選択画面の、種類を直接選ぶ行(開発用のアプリだけ)。
struct SurfaceDataEntry: Equatable {
    let dataset: SurfaceDataset
    /// 取得済みの版。まだなら nil。
    var installed: InstalledSurfaceData?
    /// カタログにある、まだ取り込んでいない版。
    var available: SurfaceManifest?

    /// 取得済みで、新しい版がある。
    var updateFound: Bool { installed != nil && available != nil }

    var experimental: Bool { available?.experimental ?? installed?.experimental ?? false }
}

/// ダウンロードするかを聞いている版。タイプからなら `type` が付き、`parts` はそのタイプの地表と地形のうち取り込むもの。
/// 種類を直接選んだときは、その種類だけ。`panorama` なら、取り込めたら眺望(3D)を出す。`forestWater` なら、取り込めたら
/// 地図をやめて、森林と水域を表示する。`parts` は空にしない。
struct SurfaceOffer {
    let type: SurfaceType?
    let parts: [SurfaceDownload]
    var panorama = false
    var forestWater = false
}

/// 地表データ(方位盤の背景に描く森林・水域・陰影)の確認・ダウンロード・削除。山データの選択画面と設定画面から使う。
/// 山データ(`DialModel`)とは別に持ち、方位盤の動きに影響しないようにする。
///
/// 利用者は地表データをタイプ(「低精細」「標準」)で選ぶ。タイプがどの種類を指すかはカタログ(surfaceTypes)で決まり、
/// 指す先が変わったら新しい種類をダウンロードして差し替え、使わなくなった種類を消す。開発用のアプリは、種類を直接選ぶ
/// こともできる。
///
/// カタログでタイプに地形(terrain の役割)があれば、地表と 1 組にしてダウンロードし、方位盤の 2D/3D の切り替えで
/// 方位盤の代わりに眺望を出す(試作)。地表か地形のどちらかに端末と違うデータがあれば、そのタイプに更新があるとする。
@MainActor
final class SurfaceDataModel: ObservableObject {
    /// タイプの行。並びは `SurfaceType` の順。
    @Published private(set) var types: [SurfaceTypeEntry] = SurfaceType.allCases.map { SurfaceTypeEntry(type: $0) }
    /// 種類を直接選ぶ行(開発用のアプリだけ)。取得済みの種類と、カタログにある種類。並びは `SurfaceDataset.order` の順。
    @Published private(set) var entries: [SurfaceDataEntry] = []
    /// 端末にある地表データ。方位盤はここから、選んでいる種類の版を読む。
    @Published private(set) var installedData: [SurfaceDataset: InstalledSurfaceData] = [:]
    /// カタログで取得できる版を確かめている。
    @Published private(set) var checking = false
    /// 取得できる版を確かめ終えていない(通信できなかった・中止した)。取得できるデータが無いとは言い切れない。
    @Published private(set) var checkIncomplete = false
    /// ダウンロードしている種類。していなければ nil。
    @Published private(set) var updating: SurfaceDataset?
    /// データを変える操作(ダウンロード・更新・削除)を受け付けない。ダウンロード中のほか、取得できる版を確かめているあいだも
    /// 受け付けない。地表だけ確かめた時点でダウンロードを始めると地形が抜け、確認の途中で消すと古い結果で記録が戻るため。
    /// 取得済みのデータの表示の切り替えは、確かめているあいだもできる。
    var dataLocked: Bool { updating != nil || checking }
    /// 眺望(3D)に使う地形を、取得済みかカタログで取得できる。どれも無ければ、選択画面に眺望の設定と説明を出さない
    /// (配布用のアプリが読む stable に地形が無いあいだは、眺望を出せないため)。
    var panoramaOffered: Bool { types.contains { $0.terrainOffered } || entries.contains { $0.dataset.kind == .terrain } }
    /// タイプの行からダウンロードしているときの、そのタイプ。種類を直接選んでダウンロードしているときは nil。
    @Published private(set) var updatingType: SurfaceType?
    /// ダウンロードの進み具合(0〜1)。
    @Published private(set) var progress = 0.0
    /// 大きさを見せて、ダウンロードするかを聞いている版。
    @Published var offer: SurfaceOffer?
    /// 取得に失敗したときの知らせ。
    @Published var errorMessage: String?
    /// 取得済みのタイプに、ダウンロードの要る更新がある。方位盤の地表のボタンに印を出す。
    @Published private(set) var updateFound = false

    private var stores: [SurfaceDataset: SurfaceDataStore] = [:]
    /// 種類のキーが同じでも中身(地表か地形か)が違えば読み方が違うので、中身ごとに分けて持つ。
    private var updaters: [String: SurfaceDataUpdater] = [:]
    private let records = SurfaceTypeRecords()
    private let typesSource: CatalogSurfaceTypesSource
    private let useDev: Bool
    private let userAgent: String
    private let catalogCache: PeakCatalogCache
    /// 今の設定(使っている種類は surfaceType・surfaceDataset と onlineSurface)。
    private let settings: () -> Settings
    /// 設定を書き換える(`DialModel.updateSettings`)。
    private let updateSettings: ((inout Settings) -> Void) -> Void
    /// カタログでタイプが指す種類。確かめるまでは nil。
    private var targets: [SurfaceType: SurfaceDataset]?
    /// 確かめて見つけた、タイプのまだ取り込んでいない版(指す先の種類と、その版)。
    private var typeOffers: [SurfaceType: (dataset: SurfaceDataset, offer: SurfaceDataOffer)] = [:]
    /// カタログでタイプの地形(terrain の役割)が指す種類。確かめるまでは nil。
    private var terrainTargets: [SurfaceType: SurfaceDataset]?
    /// 確かめて見つけた、タイプの地形のまだ取り込んでいない版。
    private var terrainOffers: [SurfaceType: (dataset: SurfaceDataset, offer: SurfaceDataOffer)] = [:]
    /// 確かめて見つけた、種類を直接選ぶ行のまだ取り込んでいない版。
    private var offers: [SurfaceDataset: SurfaceDataOffer] = [:]
    private var checkTask: Task<Void, Never>?
    private var autoCheckTask: Task<Void, Never>?
    private var installTask: Task<Void, Never>?
    private var terrainTask: Task<Void, Never>?
    private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "SurfaceDataModel")

    init(useDev: Bool, userAgent: String, catalogCache: PeakCatalogCache,
         settings: @escaping () -> Settings, updateSettings: @escaping ((inout Settings) -> Void) -> Void) {
        self.useDev = useDev
        self.userAgent = userAgent
        self.catalogCache = catalogCache
        typesSource = CatalogSurfaceTypesSource(useDev: useDev, userAgent: userAgent, catalogCache: catalogCache)
        self.settings = settings
        self.updateSettings = updateSettings
        // 1.0.0 から上げて初めて使うときに、取得済みの z9・z10 をタイプの記録に移す(通信しない)。
        records.migrateFromLegacy()
        updateFound = records.updateFound
        refresh()
    }

    /// `dataset` の記録とファイル。カタログのタイプが指す知らない種類も、使うときに作る。
    private func store(_ dataset: SurfaceDataset) -> SurfaceDataStore {
        if let store = stores[dataset] { return store }
        let store = SurfaceDataStore(dataset: dataset)
        stores[dataset] = store
        return store
    }

    /// `dataset` の取得元。
    private func updater(_ dataset: SurfaceDataset) -> SurfaceDataUpdater {
        let key = "\(dataset.kind.id):\(dataset.id)"
        if let updater = updaters[key] { return updater }
        let updater = SurfaceDataUpdater(
            source: CatalogSurfaceDataSource(dataset: dataset, useDev: useDev, userAgent: userAgent, catalogCache: catalogCache),
            files: store(dataset).files,
            dataset: dataset,
            validate: { file, manifest in try SurfaceDatabaseValidator.validate(file, manifest: manifest) }
        )
        updaters[key] = updater
        return updater
    }

    /// `dataset` のデータ本体(SQLite)の場所。
    func databaseFile(_ dataset: SurfaceDataset) -> URL { store(dataset).files.database }

    /// `dataset` を取得済みか。
    func installed(_ dataset: SurfaceDataset) -> Bool { installedData[dataset] != nil }

    /// タイプ `t` を最新にするのにダウンロードする、地表と地形の版。`surfaceInstalled` は、地表を取得済みか。
    private func downloads(_ t: SurfaceType, surfaceInstalled: Bool) -> [SurfaceDownload] {
        SurfaceTypes.downloads(
            surfaceInstalled: surfaceInstalled,
            surface: typeOffers[t].map { SurfaceDownload(dataset: $0.dataset, offer: $0.offer) },
            terrain: terrainOffers[t].map { SurfaceDownload(dataset: $0.dataset, offer: $0.offer, terrain: true) }
        )
    }

    /// タイプ `t` の地表を取得済みか。
    private func typeInstalled(_ t: SurfaceType) -> Bool { records.current(t).flatMap { store($0).load() } != nil }

    /// 通信せずに分かる状態(取得済みの種類とタイプ)に、確かめて見つけた版を重ねる。
    private func refresh() {
        var installed: [SurfaceDataset: InstalledSurfaceData] = [:]
        for d in SurfaceDataStore.present() { installed[d] = store(d).load() }
        installedData = installed
        types = SurfaceType.allCases.map { t in
            let current = records.current(t).flatMap { installed[$0] != nil ? $0 : nil }
            let terrain = records.terrain(t).flatMap { installed[$0] != nil ? $0 : nil }
            let surfaceInstalled = current.flatMap { installed[$0] }
            let terrainInstalled = terrain.flatMap { installed[$0] }
            return SurfaceTypeEntry(
                type: t, current: current, installed: surfaceInstalled,
                terrain: terrain,
                terrainInstalled: terrainInstalled,
                installedSummary: surfaceInstalled.flatMap { SurfaceSetSummary(installed: [$0, terrainInstalled].compactMap { $0 }) },
                available: SurfaceSetSummary(downloads: downloads(t, surfaceInstalled: surfaceInstalled != nil)),
                terrainOffered: terrain != nil || terrainTargets?[t] != nil
            )
        }
        guard Features.surfaceDatasetList else {
            entries = []
            return
        }
        var seen = Set<SurfaceDataset>()
        entries = (Features.surfaceDatasets + Array(installed.keys) + Array(offers.keys))
            .filter { seen.insert($0).inserted }
            .sorted { ($0.order, $0.id) < ($1.order, $1.id) }
            .compactMap { d in
                let available = offers[d]?.manifest
                guard installed[d] != nil || available != nil else { return nil }
                return SurfaceDataEntry(dataset: d, installed: installed[d], available: available)
            }
    }

    /// 選択画面を開いた。取得済みのタイプ・種類はすぐ出し、通信できればカタログで取り込める版を確かめて足す。
    /// データ本体は取らない。タイプが指す先の種類を取得済みなら、ダウンロードせずに切り替える。
    /// 利用者が頼んだ通信ではないので、確かめられなくても知らせない(取得済みのデータはそのまま使える)。
    func open() {
        checkTask?.cancel()
        offers = [:]
        refresh()
        guard updating == nil else { return }
        checking = true
        checkIncomplete = false
        checkTask = Task { [weak self] in
            guard let self else { return }
            let checked = await self.checkTypes(SurfaceType.allCases)
            // 取り消されたあとに、開き直した画面の確認の状態を変えない。
            if Task.isCancelled { return }
            if !checked { self.checkIncomplete = true }
            if Features.surfaceDatasetList {
                var seen = Set<SurfaceDataset>()
                for d in (Features.surfaceDatasets + Array(self.installedData.keys)).filter({ seen.insert($0).inserted }) {
                    if Task.isCancelled { return }
                    await self.checkDataset(d)
                }
            }
            if !Task.isCancelled { self.checking = false }
        }
    }

    /// 選択画面を開いたときの確認を中止する。確かめ終えたタイプの結果は残し、残りは次に画面を開いたときに確かめる。
    func cancelCheck() {
        checkTask?.cancel()
        checkTask = nil
        checking = false
        checkIncomplete = true
    }

    /// `types` の更新を確かめる。カタログを読めなければ何もせず false を返す。確かめられたら、更新の有無を記録し
    /// (方位盤の印)、true を返す。
    private func checkTypes(_ types: [SurfaceType]) async -> Bool {
        let catalog: [SurfaceType: SurfaceDataset]
        do {
            catalog = try await typesSource.fetch()
        } catch {
            logger.warning("地表データのタイプの確認に失敗: \(String(describing: error), privacy: .public)")
            return false
        }
        // 地形の役割は同じカタログから読む(通信は 1 回)。読めなくても地表の確認は続ける。
        let terrainCatalog: [SurfaceType: SurfaceDataset]?
        do {
            terrainCatalog = try await typesSource.fetch(role: SurfaceTypes.roleTerrain)
        } catch {
            logger.warning("地表データのタイプの地形の確認に失敗: \(String(describing: error), privacy: .public)")
            terrainCatalog = nil
        }
        if Task.isCancelled { return false }
        targets = catalog
        if let terrainCatalog { terrainTargets = terrainCatalog }
        for t in types {
            // 地表と地形を両方確かめてから反映する。途中で中止したときや、地形だけ確かめられなかったときに、地表だけを
            // ダウンロードできる状態にしないため(カタログに地形が無いタイプは、確かめられたものとして扱う)。
            let surface = await checkRole(t, target: catalog[t], current: records.current(t), role: "surface")
            var terrain: SurfaceTypeCheck?
            if let terrainCatalog {
                terrain = await checkRole(t, target: terrainCatalog[t], current: records.terrain(t), role: SurfaceTypes.roleTerrain)
            }
            // 中止したか、利用者が頼んだ取得や消去が始まっていたら、古い結果で記録を上書きしない。
            if Task.isCancelled { return false }
            let terrainFailed = terrainCatalog != nil && terrain == nil
            if surface == nil || terrainFailed { checkIncomplete = true }
            if let surface, !terrainFailed { applyCheck(t, surface) }
            if let terrain { applyTerrainCheck(t, terrain) }
        }
        saveUpdateFound()
        return true
    }

    /// タイプ `t` の地表か地形(`role`)を、カタログの指す種類 `target` と比べて確かめる。確かめられなければ nil。
    private func checkRole(_ t: SurfaceType, target: SurfaceDataset?, current: SurfaceDataset?, role: String) async -> SurfaceTypeCheck? {
        // 記録は先に読んでおき、確かめる処理(画面の外で動く)からはこのクラスに触れない。
        var loaded: [SurfaceDataset: InstalledSurfaceData] = [:]
        for d in [current, target].compactMap({ $0 }) { loaded[d] = store(d).load() }
        let targetUpdater = target.map { updater($0) }
        do {
            return try await SurfaceTypes.check(target: target, current: current, load: { [loaded] in loaded[$0] }) { _, installed in
                guard let targetUpdater else { return .unavailable }
                return try await targetUpdater.check(installed: installed)
            }
        } catch {
            logger.warning("地表データのタイプ(\(t.id, privacy: .public)、\(role, privacy: .public))の確認に失敗: \(String(describing: error), privacy: .public)")
            return nil
        }
    }

    /// タイプ `t` の地形を確かめた結果を、記録と行に反映する。
    private func applyTerrainCheck(_ t: SurfaceType, _ check: SurfaceTypeCheck) {
        if let target = check.target, let latest = check.targetInstalled { store(target).save(latest) }
        if let target = check.target, let offer = check.offer {
            terrainOffers[t] = (target, offer)
        } else {
            terrainOffers[t] = nil
        }
        if check.switchable, let target = check.target { switchTerrain(t, to: target) }
        refresh()
    }

    /// タイプ `t` を確かめた結果を、記録と行に反映する。
    private func applyCheck(_ t: SurfaceType, _ check: SurfaceTypeCheck) {
        if let target = check.target, let latest = check.targetInstalled { store(target).save(latest) }
        if let target = check.target, let offer = check.offer {
            typeOffers[t] = (target, offer)
        } else {
            typeOffers[t] = nil
        }
        // 指す先の種類を取得済みなら(開発用のアプリで直接取ったときなど)、ダウンロードせずに切り替える。
        if check.switchable, let target = check.target { switchType(t, to: target) }
        refresh()
    }

    /// 確かめて見つけた更新の有無を記録し、方位盤の印に出す。
    private func saveUpdateFound() {
        let found = SurfaceType.allCases.contains { t in
            typeInstalled(t) && !downloads(t, surfaceInstalled: true).isEmpty
        }
        records.updateFound = found
        updateFound = found
    }

    /// 種類を直接選ぶ行の `d` の版を確かめる(開発用のアプリだけ)。
    private func checkDataset(_ d: SurfaceDataset) async {
        let installed = store(d).load()
        do {
            let check = try await updater(d).check(installed: installed)
            if Task.isCancelled { return }
            switch check {
            case .upToDate(let latest):
                store(d).save(latest)
                offers[d] = nil
            case .available(let offer):
                offers[d] = offer
            case .unavailable:
                offers[d] = nil
            }
        } catch {
            logger.warning("地表データ(\(d.id, privacy: .public))の確認に失敗: \(String(describing: error), privacy: .public)")
        }
        refresh()
    }

    /// アプリが前面に出たときに、設定で山データの自動の確認を選んでいれば、取得済みのタイプに更新があるかを確かめる
    /// (前回から 30 日たっていなければ何もしない)。更新があれば方位盤の地表のボタンに印を出す。ダウンロードはしない。
    func autoCheck() {
        guard settings().autoCheckPeakData, updating == nil, autoCheckTask == nil, !checking else { return }
        let types = SurfaceType.allCases.filter { typeInstalled($0) }
        guard !types.isEmpty, PeakData.autoCheckDue(lastCheckedAt: records.autoCheckedAt, now: Date()) else { return }
        autoCheckTask = Task { [weak self] in
            guard let self else { return }
            defer { self.autoCheckTask = nil }
            // どれも確かめられなかったとき(圏外など)は、次の機会に確かめ直す。
            if await self.checkTypes(types) { self.records.setAutoCheckedAt(Date()) }
        }
    }

    /// 端末にあるオフラインデータ。選択の決まり(`SurfaceSelection`)に渡す。
    var installedSurfaces: InstalledSurfaces {
        InstalledSurfaces(
            types: Dictionary(uniqueKeysWithValues: types.compactMap { e in e.current.map { (e.type, $0) } }),
            datasets: Set(installedData.keys)
        )
    }

    /// 選択を、端末にあるオフラインデータに合わせ直す。アプリが前面に出たときに呼ぶ。
    func settleSelection() {
        guard updating == nil else { return }
        let selection = settings().surfaceSelection
        // 表示していたデータを読めなかっただけで「表示しない」に変えないよう、地図を選んでいるときだけにする。
        if selection.online != nil { apply(selection.settled(installedSurfaces)) }
    }

    private func apply(_ selection: SurfaceSelection) {
        guard settings().surfaceSelection != selection else { return }
        updateSettings { $0.surfaceSelection = selection }
    }

    /// 選択画面で「表示しない」を選んだ。地表を描かず、眺望も出さない。
    func chooseNone() {
        guard updating == nil else { return }
        apply(settings().surfaceSelection.showNone())
    }

    /// 「森林と水域」に使えるオフラインデータを取得済み。
    var forestWaterReady: Bool { settings().surfaceSelection.showForestWater(installedSurfaces) != nil }

    /// 「森林と水域」を選べる。オフラインデータを取得済みか、ダウンロードするかを聞ける。
    var forestWaterChoosable: Bool {
        updating == nil && (forestWaterReady || (!dataLocked && types.contains { $0.available != nil }))
    }

    /// 選択画面で「森林と水域」を選んだ。オフラインデータが無ければ、いちばん小さいタイプをダウンロードするかを聞く。
    func chooseForestWater() {
        guard updating == nil else { return }
        if let next = settings().surfaceSelection.showForestWater(installedSurfaces) {
            apply(next)
        } else if !dataLocked, let t = types.first(where: { $0.available != nil })?.type {
            offerType(t, panorama: false, forestWater: true)
        }
    }

    /// 選択画面のオフラインデータで、タイプ `t` を選んだ。取得済みなら使うデータを替え(表示する地表は変えない)、
    /// まだなら大きさを見せてダウンロードするかを聞く。
    func chooseType(_ t: SurfaceType) {
        guard updating == nil else { return }
        if let current = records.current(t), store(current).load() != nil {
            apply(settings().surfaceSelection.use(t, current))
        } else {
            offerTypeDownload(t)
        }
    }

    /// 選択画面で種類 `d` を直接選んだ(開発用のアプリだけ)。取得済みならその種類を表示し、まだなら大きさを見せて
    /// ダウンロードするかを聞く。
    func choose(_ d: SurfaceDataset) {
        guard updating == nil else { return }
        if store(d).load() != nil {
            updateSettings {
                $0.showSurface = true
                $0.surfaceType = nil
                $0.surfaceDataset = d
            }
        } else {
            offerDownload(d)
        }
    }

    /// 選択画面で、通信して取る地図 `surface` を選んだ。ダウンロードはせず、表示に要るタイルだけを取る。
    /// 取得済みのオフラインデータがあれば、眺望と、地図を読み込めないときの表示に使う。
    func chooseOnline(_ surface: OnlineSurface) {
        guard updating == nil else { return }
        apply(settings().surfaceSelection.showOnline(surface, installedSurfaces))
    }

    /// 通信して取る地図を、Wi-Fi 接続時だけ取るかを変える。
    func setOnlineSurfaceWifiOnly(_ on: Bool) {
        updateSettings { $0.onlineSurfaceWifiOnly = on }
    }

    /// オフラインデータ(地表データ)に陰影を重ねるかを変える。
    func setHillshade(_ show: Bool) {
        updateSettings { $0.showHillshade = show }
    }

    /// 3D の眺望の画像を GPU で描くか(ハードウェアアクセラレーション)を変える。
    func setHardwareAcceleration(_ on: Bool) {
        updateSettings { $0.hardwareAcceleration = on }
    }

    /// 3D の眺望を描く最も遠い距離(km)を変える。
    func setPanoramaDistance(_ km: Int) {
        updateSettings { $0.panoramaDistanceKm = km }
    }

    /// 眺望の空と山肌の色を合わせる時間帯。眺望は作り直さない。
    func setPanoramaTime(_ time: PanoramaTime) {
        updateSettings { $0.panoramaTime = time }
    }

    /// タイプ `t` の新しいデータ(または、まだ取得していないデータ)の大きさを見せて、ダウンロードするかを聞く。
    /// 地表と地形は 1 組にし、大きさは合計を見せる。片方だけが新しければ、その片方だけを取る。
    func offerTypeDownload(_ t: SurfaceType) {
        guard !dataLocked else { return }
        offerType(t, panorama: false)
    }

    private func offerType(_ t: SurfaceType, panorama: Bool, forestWater: Bool = false) {
        guard updating == nil else { return }
        let parts = downloads(t, surfaceInstalled: typeInstalled(t))
        if !parts.isEmpty { offer = SurfaceOffer(type: t, parts: parts, panorama: panorama, forestWater: forestWater) }
    }

    /// 方位盤の 2D/3D の切り替えを出すかを決めるため、選んでいるタイプの地形がカタログにあるかを、まだ分からなければ
    /// 一度だけ確かめる(地形を取得済みなら確かめない)。利用者が頼んだ通信ではないので、確かめられなくても知らせない。
    func checkTerrainOffered() {
        guard terrainTargets == nil, !checking, terrainTask == nil else { return }
        guard let t = settings().surfaceType, records.terrain(t).flatMap({ store($0).load() }) == nil else { return }
        terrainTask = Task { [weak self] in
            guard let self else { return }
            defer { self.terrainTask = nil }
            do {
                self.terrainTargets = try await self.typesSource.fetch(role: SurfaceTypes.roleTerrain)
                self.refresh()
            } catch {
                self.logger.warning("地表データのタイプの地形の確認に失敗: \(String(describing: error), privacy: .public)")
            }
        }
    }

    /// 方位盤の 2D/3D の切り替えを押した。3D にしたときは、選んでいるタイプの地形を取得済みなら眺望を出し、
    /// まだなら大きさを見せてダウンロードするかを聞く(取り込めたら眺望を出す)。まだ確かめていなければ確かめてから聞き、
    /// 通信できない・取得できる地形が無いときは、その理由を知らせる(2D のまま)。
    func setPanorama(_ show: Bool) {
        guard updating == nil else { return }
        guard show else {
            updateSettings { $0.showPanorama = false }
            return
        }
        guard let t = settings().surfaceType else { return }
        if records.terrain(t).flatMap({ store($0).load() }) != nil {
            updateSettings { $0.showPanorama = true }
            return
        }
        if terrainOffers[t] != nil {
            offerType(t, panorama: true)
            return
        }
        // まだ確かめていない(選択画面を開いた直後・圏外だった)ときは、ここで確かめる。確かめられなければ理由を知らせる。
        guard terrainTask == nil else { return }
        let known = terrainTargets?[t]
        let needsCatalog = terrainTargets == nil
        terrainTask = Task { [weak self] in
            guard let self else { return }
            defer { self.terrainTask = nil }
            do {
                var target = known
                if needsCatalog {
                    let catalog = try await self.typesSource.fetch(role: SurfaceTypes.roleTerrain)
                    self.terrainTargets = catalog
                    target = catalog[t]
                }
                guard let target else {
                    self.errorMessage = Strings.text("panorama_terrain_unavailable")
                    return
                }
                let targetUpdater = self.updater(target)
                guard case .available(let found) = try await targetUpdater.check(installed: nil) else {
                    self.errorMessage = Strings.text("panorama_terrain_unavailable")
                    return
                }
                self.terrainOffers[t] = (target, found)
                self.refresh()
                if self.settings().surfaceType == t { self.offerType(t, panorama: true) }
            } catch {
                self.logger.warning("地表データのタイプ(\(t.id, privacy: .public))の地形の確認に失敗: \(String(describing: error), privacy: .public)")
                self.errorMessage = Strings.text("surface_data_error_network")
            }
        }
    }

    /// 種類 `d` の新しい版(または、まだ取得していない版)の大きさを見せて、ダウンロードするかを聞く。
    func offerDownload(_ d: SurfaceDataset) {
        guard !dataLocked, let found = offers[d] else { return }
        offer = SurfaceOffer(type: nil, parts: [SurfaceDownload(dataset: d, offer: found)])
    }

    func answerOffer(download: Bool) {
        guard let asked = offer else { return }
        offer = nil
        if download { install(asked) }
    }

    /// 確認した版のデータ本体を順に取得して端末に置く。進み具合は、大きさの合計に対する割合で出す。
    /// タイプからなら、地表と地形を取り込めたものから順にタイプをその種類に切り替え、使わなくなった種類を消す。
    /// 途中で失敗・中止しても、取り込み終えた分は残す(残りは「更新」から取れる)。取得していなかったタイプは、
    /// 地表を取り込めた時点で表示する(続く地形だけ失敗しても、地表は使えるように)。`panorama` なら、
    /// 最後まで取り込めたら眺望を出す。
    private func install(_ asked: SurfaceOffer) {
        guard updating == nil, let first = asked.parts.first?.dataset else { return }
        checkTask?.cancel()
        autoCheckTask?.cancel()
        checking = false
        let t = asked.type
        let sizes = asked.parts.map(\.offer.manifest.sizeBytes)
        updating = first
        updatingType = t
        progress = 0
        installTask = Task { [weak self] in
            guard let self else { return }
            var d = first
            // 初めて取得したタイプは表示する。取得済みのタイプの更新なら、選んでいるときだけ背景が切り替わる。
            let select = t.map { !self.typeInstalled($0) } ?? true
            do {
                for (i, part) in asked.parts.enumerated() {
                    d = part.dataset
                    self.updating = d
                    let installed = try await self.updater(d).install(part.offer) { p in
                        let overall = SurfaceTypes.overallProgress(sizes: sizes, index: i, progress: p)
                        Task { @MainActor [weak self] in
                            // 進み具合は順不同で届くことがあるので、戻さない。
                            if let self, self.updating == part.dataset, overall > self.progress { self.progress = overall }
                        }
                    }
                    self.store(d).save(installed)
                    self.offers[d] = nil
                    if let t, part.terrain {
                        self.terrainOffers[t] = nil
                        self.switchTerrain(t, to: d)
                    } else if let t {
                        self.typeOffers[t] = nil
                        self.switchType(t, to: d)
                    }
                    if select && !part.terrain {
                        self.updateSettings {
                            $0.showSurface = true
                            $0.surfaceType = t
                            $0.surfaceDataset = part.dataset
                            if asked.forestWater { $0.onlineSurface = nil }
                        }
                        // 続く地形を待たずに、取り込んだ地表を方位盤と行に出す。
                        self.refresh()
                    }
                }
                if asked.panorama { self.updateSettings { $0.showPanorama = true } }
            } catch {
                self.logger.warning("地表データ(\(d.id, privacy: .public))の取得に失敗: \(String(describing: error), privacy: .public)")
                if Task.isCancelled {
                    // 利用者が中止した。失敗の知らせは出さない。
                } else if let error = error as? SurfaceDataError {
                    self.errorMessage = Strings.format("surface_data_error_invalid", error.message)
                } else {
                    self.errorMessage = Strings.text("surface_data_error_network")
                }
            }
            self.updating = nil
            self.updatingType = nil
            if t != nil { self.saveUpdateFound() }
            self.refresh()
        }
    }

    /// タイプ `t` を種類 `d` に切り替える。選んでいるタイプなら方位盤の背景も切り替える。前に使っていた種類は、
    /// どのタイプにも使われず、直接選んで表示してもいなければ消す。
    private func switchType(_ t: SurfaceType, to d: SurfaceDataset) {
        let previous = records.current(t)
        records.set(t, d)
        if settings().surfaceType == t { updateSettings { $0.surfaceDataset = d } }
        if let previous, previous != d { deleteUnused([previous]) }
    }

    /// タイプ `t` の地形を種類 `d` に切り替える。前に使っていた地形は、ほかで使っていなければ消す。
    private func switchTerrain(_ t: SurfaceType, to d: SurfaceDataset) {
        let previous = records.terrain(t)
        records.setTerrain(t, d)
        if let previous, previous != d { deleteUnused([previous]) }
    }

    /// `candidates` のうち、どのタイプにも(地形としても)使われず、直接選んで表示してもいない種類を消す。
    private func deleteUnused(_ candidates: [SurfaceDataset]) {
        let current = settings()
        let inUse = Array(records.all().values) + Array(records.allTerrain().values)
            + (current.surfaceType == nil ? [current.surfaceDataset] : [])
        for d in SurfaceTypes.unused(candidates, inUse: inUse) {
            logger.info("使わなくなった地表データ(\(d.id, privacy: .public))を消す")
            store(d).clear()
            offers[d] = nil
        }
    }

    /// ダウンロードを中止する。途中まで受け取ったファイルは消え、前の版(取得済みなら)はそのまま残る。
    func cancelDownload() {
        installTask?.cancel()
        installTask = nil
    }

    /// タイプ `t` のデータ(地形も)を端末から消す。使っているタイプなら、残りのタイプを使う。1 つも無ければ、森林と水域は
    /// 「表示しない」に戻り、地図は 2D だけになる。
    func deleteType(_ t: SurfaceType) {
        guard !dataLocked, let current = records.current(t) else { return }
        let terrain = records.terrain(t)
        records.set(t, nil)
        records.setTerrain(t, nil)
        deleteUnused([current] + (terrain.map { [$0] } ?? []))
        // 行は「未取得」にしておき、カタログで指す先が分かっていれば選べるようにする。
        typeOffers[t] = nil
        terrainOffers[t] = nil
        refresh()
        apply(settings().surfaceSelection.settled(installedSurfaces))
        let target = targets?[t]
        let terrainTarget = terrainTargets?[t]
        guard target != nil || terrainTarget != nil else {
            saveUpdateFound()
            return
        }
        let targetUpdater = target.map { updater($0) }
        let terrainUpdater = terrainTarget.map { updater($0) }
        Task { [weak self] in
            guard let self else { return }
            // 地形を確かめられなくても、地表は確かめる(Android と同じ)。
            do {
                if let terrainTarget, let terrainUpdater,
                   case .available(let offer) = try await terrainUpdater.check(installed: nil) {
                    self.terrainOffers[t] = (terrainTarget, offer)
                }
            } catch {
                self.logger.warning("地表データのタイプ(\(t.id, privacy: .public))の地形の確認に失敗: \(String(describing: error), privacy: .public)")
            }
            self.refresh()
            do {
                if let target, let targetUpdater,
                   case .available(let offer) = try await targetUpdater.check(installed: nil) {
                    self.typeOffers[t] = (target, offer)
                }
            } catch {
                self.logger.warning("地表データのタイプ(\(t.id, privacy: .public))の確認に失敗: \(String(describing: error), privacy: .public)")
            }
            self.saveUpdateFound()
            self.refresh()
        }
    }

    /// 種類 `d` の地表データを端末から消す(開発用のアプリの、種類を直接選ぶ行)。使っている種類なら、
    /// 残りのタイプを使う(1 つも無ければ使わない)。その種類を使っていたタイプは、未取得に戻る。
    func delete(_ d: SurfaceDataset) {
        guard !dataLocked else { return }
        store(d).clear()
        for t in SurfaceType.allCases where records.current(t) == d { records.set(t, nil) }
        for t in SurfaceType.allCases where records.terrain(t) == d { records.setTerrain(t, nil) }
        refresh()
        apply(settings().surfaceSelection.settled(installedSurfaces))
        Task { [weak self] in
            guard let self else { return }
            // 開いたときの確認で最新だった種類は版を覚えていないので、ダウンロードし直せるように確かめ直す。
            if self.offers[d] == nil {
                do {
                    if case .available(let offer) = try await self.updater(d).check(installed: nil) { self.offers[d] = offer }
                } catch {
                    self.logger.warning("地表データ(\(d.id, privacy: .public))の確認に失敗: \(String(describing: error), privacy: .public)")
                }
            }
            // その種類を使っていたタイプも、ダウンロードし直せるようにする。
            for t in SurfaceType.allCases where self.targets?[t] == d && self.typeOffers[t] == nil {
                if let offer = self.offers[d] { self.typeOffers[t] = (d, offer) }
            }
            for t in SurfaceType.allCases where self.terrainTargets?[t] == d && self.terrainOffers[t] == nil {
                if let offer = self.offers[d], let terrain = self.terrainTargets?[t] { self.terrainOffers[t] = (terrain, offer) }
            }
            self.saveUpdateFound()
            self.refresh()
        }
    }

    /// 使っている種類の地表データの出典。取り込んだときに端末へ残した manifest から読む。取得していなければ nil。
    func credits() -> PeakDataCredits? {
        let used = store(settings().surfaceDataset)
        guard used.load() != nil, let manifest = used.files.readManifest() else { return nil }
        return PeakDataCreditsReader.parse(manifest)
    }
}
