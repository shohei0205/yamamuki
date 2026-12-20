// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 地表データのタイプ(カタログの surfaceTypes のキー)。配布用のアプリは、地表データをこのタイプで選ばせる。
/// タイプがどの種類(`SurfaceDataset`)を指すかはカタログで決まるので、アプリを更新しなくても、指す先を新しいデータに
/// 切り替えられる。並びは選択画面の並び。
public enum SurfaceType: String, CaseIterable, Codable, Sendable {
    /// 低精細。今は ESA WorldCover のズーム 9 まで(esa-worldcover-z9)。
    case low

    /// 標準。今は ESA WorldCover のズーム 10 まで(esa-worldcover-z10)。
    case standard

    /// カタログでの名前(surfaceTypes のキー)。
    public var id: String { rawValue }
}

/// タイプの更新を確かめた結果。タイプが今使っている種類(`current`)と、カタログでタイプが指す種類(`target`)を比べる。
/// 指す先が同じなら、その種類に新しい版があるか。違えば、指す先の種類に切り替える。
public struct SurfaceTypeCheck: Sendable {
    /// タイプが今使っている種類。まだ取得していなければ nil。
    public let current: SurfaceDataset?
    /// `current` の取得済みの版。
    public let installed: InstalledSurfaceData?
    /// カタログでタイプが指す種類。カタログにタイプが無ければ nil(取得済みの版はそのまま使える)。
    public let target: SurfaceDataset?
    /// `target` を取り込める版。ダウンロードが要る。
    public let offer: SurfaceDataOffer?
    /// `target` を取得済みで、最新だった。確かめた結果を記録に残す(manifest の目印を書き直す)のに使う。
    public let targetInstalled: InstalledSurfaceData?

    public init(current: SurfaceDataset?, installed: InstalledSurfaceData?, target: SurfaceDataset?,
                offer: SurfaceDataOffer?, targetInstalled: InstalledSurfaceData?) {
        self.current = current
        self.installed = installed
        self.target = target
        self.offer = offer
        self.targetInstalled = targetInstalled
    }

    /// 取得済みのタイプに、ダウンロードの要る新しいデータがある(同じ種類の新しい版か、別の種類への切り替え)。
    public var updateFound: Bool { installed != nil && offer != nil }

    /// 指す先の種類を取得済みで最新なので、ダウンロードせずにタイプをその種類に切り替えられる。
    public var switchable: Bool { target != nil && target != current && targetInstalled != nil && offer == nil }
}

/// タイプの地表か地形の、これからダウンロードする版。`terrain` なら眺望(3D)に使う地形。
public struct SurfaceDownload: Sendable {
    public let dataset: SurfaceDataset
    public let offer: SurfaceDataOffer
    public let terrain: Bool

    public init(dataset: SurfaceDataset, offer: SurfaceDataOffer, terrain: Bool = false) {
        self.dataset = dataset
        self.offer = offer
        self.terrain = terrain
    }
}

/// 地表と地形を 1 組として見せるときの、大きさの合計とリリース日(新しい方)。
public struct SurfaceSetSummary: Equatable, Sendable {
    public let sizeBytes: Int
    /// 「2026/10/07」の形。どの版からも読めなければ nil。
    public let releaseDate: String?
    /// 試験版のデータを含む。
    public let experimental: Bool

    public init(sizeBytes: Int, releaseDate: String?, experimental: Bool) {
        self.sizeBytes = sizeBytes
        self.releaseDate = releaseDate
        self.experimental = experimental
    }

    /// 取得済みの版をまとめる。1 つも無ければ nil。
    public init?(installed: [InstalledSurfaceData]) {
        self.init(parts: installed.map { .init(sizeBytes: $0.sizeBytes, releaseDate: $0.releaseDate, experimental: $0.experimental) })
    }

    /// ダウンロードする版をまとめる。1 つも無ければ nil。
    public init?(downloads: [SurfaceDownload]) {
        self.init(parts: downloads.map(\.offer.manifest).map {
            .init(sizeBytes: $0.sizeBytes, releaseDate: $0.releaseDate, experimental: $0.experimental)
        })
    }

    private init?(parts: [SurfaceSetSummary]) {
        guard !parts.isEmpty else { return nil }
        // 日付は「年/月/日」で桁がそろっているので、文字列のまま比べられる。
        self.init(sizeBytes: parts.reduce(0) { $0 + $1.sizeBytes }, releaseDate: parts.compactMap(\.releaseDate).max(),
                  experimental: parts.contains(where: \.experimental))
    }
}

public enum SurfaceTypes {
    /// カタログの最上位の、地表データのタイプの項目。
    public static let catalogKey = "surfaceTypes"

    /// タイプの中の、方位盤の背景に使う地表データの役割。
    public static let roleSurface = "surface"

    /// タイプの中の、眺望(3D)に使う地形データの役割。
    public static let roleTerrain = "terrain"

    /// 役割 `role` が指すデータの中身。知らない役割なら nil。
    public static func kind(ofRole role: String) -> SurfaceKind? {
        switch role {
        case roleSurface: return .surface
        case roleTerrain: return .terrain
        default: return nil
        }
    }

    /// 1.0.0 で「低精細」「標準」として選べた種類。1.0.0 から上げたときに、取得済みのデータをタイプに移すのに使う。
    /// 通信せずに移すので、カタログは読まない。
    public static let legacy: [SurfaceType: SurfaceDataset] = [
        .low: .esaWorldcoverZ9,
        .standard: .esaWorldcoverZ10,
    ]

    /// カタログ(`body`)の surfaceTypes を読み、タイプごとに役割 `role` に使う種類を返す。既定は方位盤の背景(surface)、
    /// 眺望に使う地形は `roleTerrain`。`useDev` なら dev を(無ければ stable を)読む。カタログに無いタイプ、
    /// 知らないタイプ・役割、形の違う値、役割と中身の合わない種類(地形の役割に地表の種類など)は読み飛ばす。
    /// カタログそのものを読めないときは `SurfaceDataError` を投げる。
    public static func parse(_ body: Data, useDev: Bool, role: String = roleSurface) throws -> [SurfaceType: SurfaceDataset] {
        let root: [String: Any]
        do {
            root = try PeakData.catalogRoot(body)
        } catch let error as PeakDataError {
            throw SurfaceDataError(error.message)
        }
        guard let types = root[catalogKey] as? [String: Any] else { return [:] }
        var result: [SurfaceType: SurfaceDataset] = [:]
        for type in SurfaceType.allCases {
            guard let channels = types[type.id] as? [String: Any] else { continue }
            let roles = (useDev ? channels["dev"] as? [String: Any] : nil) ?? channels["stable"] as? [String: Any]
            // アプリが名前を知らない種類は、役割から中身を決める。
            guard let kind = kind(ofRole: role),
                  let dataset = SurfaceDataset.of(roles?[role] as? String, kind: kind), dataset.kind == kind
            else { continue }
            result[type] = dataset
        }
        return result
    }

    /// タイプの更新を確かめる。`target` はカタログでタイプが指す種類、`current` はタイプが今使っている種類。
    /// `load` は種類ごとの取得済みの版、`check` はその種類の新しい版の確認(`SurfaceDataUpdater.check`)。
    /// データ本体は取らない。
    public static func check(
        target: SurfaceDataset?,
        current: SurfaceDataset?,
        load: (SurfaceDataset) -> InstalledSurfaceData?,
        check: (SurfaceDataset, InstalledSurfaceData?) async throws -> SurfaceDataUpdater.Check
    ) async throws -> SurfaceTypeCheck {
        let installed = current.flatMap(load)
        guard let target else {
            return SurfaceTypeCheck(current: current, installed: installed, target: nil, offer: nil, targetInstalled: nil)
        }
        switch try await check(target, load(target)) {
        case let .upToDate(targetInstalled):
            return SurfaceTypeCheck(current: current, installed: installed, target: target, offer: nil, targetInstalled: targetInstalled)
        case let .available(offer):
            return SurfaceTypeCheck(current: current, installed: installed, target: target, offer: offer, targetInstalled: nil)
        case .unavailable:
            // カタログに指す先の種類が無い(カタログの確認で防いでいる)。今のまま使う。
            return SurfaceTypeCheck(current: current, installed: installed, target: nil, offer: nil, targetInstalled: nil)
        }
    }

    /// タイプを最新にするのにダウンロードする版。地表(`surface`)と地形(`terrain`)のうち、まだ取り込んでいないものを
    /// 1 組にする(地表が先)。地表を取得しておらず(`surfaceInstalled` が false)、地表の版も分からないときは、地形だけを
    /// 取っても使えないので空にする。
    public static func downloads(surfaceInstalled: Bool, surface: SurfaceDownload?, terrain: SurfaceDownload?) -> [SurfaceDownload] {
        surface == nil && !surfaceInstalled ? [] : [surface, terrain].compactMap { $0 }
    }

    /// 続けてダウンロードするデータ(`sizes` バイトずつ)の、`index` 番目が `progress`(0〜1)まで進んだときの全体の進み具合。
    public static func overallProgress(sizes: [Int], index: Int, progress: Double) -> Double {
        let total = sizes.reduce(0, +)
        guard total > 0 else { return 0 }
        let done = Double(sizes.prefix(index).reduce(0, +)) + Double(sizes[index]) * progress
        return min(max(done / Double(total), 0), 1)
    }

    /// 差し替えや削除のあとに消してよい種類。`candidates` のうち、どのタイプにも使われず(`inUse` に無い)もの。
    /// 開発用のアプリで種類を直接選んで表示しているものは、`inUse` に入れて渡す。
    public static func unused(_ candidates: [SurfaceDataset], inUse: [SurfaceDataset]) -> [SurfaceDataset] {
        var seen = Set<SurfaceDataset>()
        return candidates.filter { seen.insert($0).inserted && !inUse.contains($0) }
    }
}

/// yamamuki のカタログ(catalog.json)から、地表データのタイプが指す種類を読む。
/// 山データ・地表データの取得元と同じカタログを使い回す(`catalogCache`)。
public struct CatalogSurfaceTypesSource: Sendable {
    private let session: URLSession
    private let useDev: Bool
    private let catalogUrl: URL
    private let userAgent: String
    private let catalogCache: PeakCatalogCache?

    public init(session: URLSession = .shared, useDev: Bool, catalogUrl: URL = PeakData.catalogUrl,
                userAgent: String = "yamamuki-ios", catalogCache: PeakCatalogCache? = nil) {
        self.session = session
        self.useDev = useDev
        self.catalogUrl = catalogUrl
        self.userAgent = userAgent
        self.catalogCache = catalogCache
    }

    /// タイプごとに役割 `role` に使う種類(既定は方位盤の背景)。通信できなければ例外を投げる。
    public func fetch(role: String = SurfaceTypes.roleSurface) async throws -> [SurfaceType: SurfaceDataset] {
        let body: Data
        do {
            if let catalogCache {
                body = try await catalogCache.get(catalogUrl) { try await get() }
            } else {
                body = try await get()
            }
        } catch let error as PeakDataError {
            throw SurfaceDataError(error.message)
        }
        return try SurfaceTypes.parse(body, useDev: useDev, role: role)
    }

    private func get() async throws -> Data {
        var request = URLRequest(url: catalogUrl)
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        // 差し替えたばかりのカタログを古いまま読まないよう、端末の HTTP キャッシュは使わない。
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, response) = try await session.data(for: request)
        try PeakData.requireSuccess(response as? HTTPURLResponse, catalogUrl)
        return data
    }
}
