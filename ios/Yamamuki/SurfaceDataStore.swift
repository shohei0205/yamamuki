// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import SQLite3
import YamamukiCore

/// 取り込み済みの地表データの版を、種類ごとに端末内(UserDefaults)に覚えておく。カタログのタイプが指した、アプリが
/// 名前を知らない種類も、同じ形(キーは種類の ID)で置く。
/// データ本体(SQLite)と取り込んだ manifest は Application Support の surface-data/<種類>/ に置く(`files`)。
/// 取り直せるので、山データと同じくバックアップには入れない。
struct SurfaceDataStore {
    let dataset: SurfaceDataset
    let files: SurfaceDataFiles
    private let defaults = UserDefaults.standard
    private let key: String

    init(dataset: SurfaceDataset) {
        self.dataset = dataset
        key = "surfaceData.\(dataset.id)"
        var directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("surface-data", isDirectory: true)
            .appendingPathComponent(dataset.id, isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? directory.setResourceValues(values)
        files = SurfaceDataFiles(directory: directory, dataset: dataset)
    }

    /// 取り込み済みの記録。記録があってもデータ本体が無ければ(消去の途中でアプリが終わったときなど)、nil。
    func load() -> InstalledSurfaceData? {
        guard FileManager.default.fileExists(atPath: files.database.path) else { return nil }
        return defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(InstalledSurfaceData.self, from: $0) }
    }

    func save(_ data: InstalledSurfaceData) {
        if let encoded = try? JSONEncoder().encode(data) { defaults.set(encoded, forKey: key) }
    }

    /// 記録を先に消してから、データ本体と manifest を消す。途中でアプリが終わっても、記録だけが残らないように。
    func clear() {
        defaults.removeObject(forKey: key)
        files.delete()
    }
}

extension SurfaceDataStore {
    /// 端末にデータ本体を置いてある種類(surface-data/<種類>/<種類>.sqlite3 があるもの)。カタログのタイプが指した、
    /// アプリが名前を知らない種類も含む。削除した種類や、記録を作っただけの種類はフォルダだけがあるので、数えない。
    static func present() -> [SurfaceDataset] {
        let root = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("surface-data", isDirectory: true)
        let names = (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []
        return names
            .compactMap { SurfaceDataset.of($0) }
            .filter { FileManager.default.fileExists(atPath: root.appendingPathComponent($0.id).appendingPathComponent($0.fileName).path) }
            .sorted { ($0.order, $0.id) < ($1.order, $1.id) }
    }
}

/// 地表データのタイプ(`SurfaceType`)ごとに、今使っている種類を覚えておく。版や SHA-256 は種類ごとの記録
/// (`SurfaceDataStore`)にだけ置き、ここには種類の ID だけを置く。
/// 自動の確認の日時と、見つけた更新の有無(方位盤の印)もここに置く。
struct SurfaceTypeRecords {
    private let defaults = UserDefaults.standard

    private func key(_ type: SurfaceType) -> String { "surfaceType.\(type.id)" }

    /// `type` が今使っている種類。まだ取得していなければ nil。
    func current(_ type: SurfaceType) -> SurfaceDataset? { SurfaceDataset.of(defaults.string(forKey: key(type))) }

    /// タイプごとに今使っている種類。
    func all() -> [SurfaceType: SurfaceDataset] {
        var result: [SurfaceType: SurfaceDataset] = [:]
        for t in SurfaceType.allCases { result[t] = current(t) }
        return result
    }

    func set(_ type: SurfaceType, _ dataset: SurfaceDataset?) {
        if let dataset { defaults.set(dataset.id, forKey: key(type)) } else { defaults.removeObject(forKey: key(type)) }
    }

    private func terrainKey(_ type: SurfaceType) -> String { "surfaceType.\(type.id).terrain" }

    /// `type` の眺望に使っている地形の種類(カタログの terrain の役割)。まだ取得していなければ nil。
    func terrain(_ type: SurfaceType) -> SurfaceDataset? {
        SurfaceDataset.of(defaults.string(forKey: terrainKey(type)), kind: .terrain).flatMap { $0.kind == .terrain ? $0 : nil }
    }

    /// タイプごとに眺望に使っている地形の種類。
    func allTerrain() -> [SurfaceType: SurfaceDataset] {
        var result: [SurfaceType: SurfaceDataset] = [:]
        for t in SurfaceType.allCases { result[t] = terrain(t) }
        return result
    }

    func setTerrain(_ type: SurfaceType, _ dataset: SurfaceDataset?) {
        if let dataset { defaults.set(dataset.id, forKey: terrainKey(type)) } else { defaults.removeObject(forKey: terrainKey(type)) }
    }

    /// 1.0.0 から上げて初めて開いたときに、取得済みの z9・z10 をそれぞれ「低精細」「標準」の記録にする。通信はしない。
    /// 一度移したら、もう移さない(タイプを削除したあとに、また移さないように)。
    func migrateFromLegacy() {
        guard !defaults.bool(forKey: Self.migratedKey) else { return }
        for (type, dataset) in SurfaceTypes.legacy where defaults.string(forKey: key(type)) == nil {
            if SurfaceDataStore(dataset: dataset).load() != nil { set(type, dataset) }
        }
        defaults.set(true, forKey: Self.migratedKey)
    }

    /// 最後に自動で更新を確かめた日時。まだなら nil。
    var autoCheckedAt: Date? { defaults.object(forKey: Self.autoCheckedAtKey) as? Date }

    func setAutoCheckedAt(_ date: Date) { defaults.set(date, forKey: Self.autoCheckedAtKey) }

    /// 確かめて見つけた、取得済みのタイプの更新があるか。方位盤の地表のボタンに印を出す。
    var updateFound: Bool {
        get { defaults.bool(forKey: Self.updateFoundKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.updateFoundKey) }
    }

    private static let migratedKey = "surfaceTypes.migratedFromLegacy"
    private static let autoCheckedAtKey = "surfaceTypes.autoCheckedAt"
    private static let updateFoundKey = "surfaceTypes.updateFound"
}

/// ダウンロードした地表データの SQLite を、置き換える前に開いて確かめる。
enum SurfaceDatabaseValidator {
    /// `file` が山むきの SQLite コンテナで、`manifest` に書かれた地表のデータセットとタイルを収録しているかを確かめる。
    /// 違えば `SurfaceDataError` を投げる。
    static func validate(_ file: URL, manifest: SurfaceManifest) throws {
        try SurfaceData.requireContainer(read(file, manifest: manifest), manifest: manifest)
    }

    /// コンテナの目印と収録内容。SQLite として読めなければ nil。
    private static func read(_ file: URL, manifest: SurfaceManifest) -> SurfaceContainerInfo? {
        var db: OpaquePointer?
        defer { sqlite3_close(db) }
        guard sqlite3_open_v2(file.path, &db, SQLITE_OPEN_READONLY, nil) == SQLITE_OK,
              let applicationId = integer(db, "PRAGMA application_id"),
              let containerVersion = integer(db, "PRAGMA user_version")
        else { return nil }
        // 山むきの SQLite でなければ、地表の表があるとは限らないので数えない。
        guard applicationId == SurfaceData.containerApplicationId else {
            return SurfaceContainerInfo(applicationId: applicationId, containerVersion: containerVersion, levelCount: 0)
        }
        let arguments = [manifest.datasetId, manifest.kind.id]
        guard let levels = integer(db, manifest.kind.levelCountSql, arguments) else { return nil }
        return SurfaceContainerInfo(applicationId: applicationId, containerVersion: containerVersion, levelCount: levels)
    }

    /// `sql` の 1 行目の 1 列目の整数。読めなければ nil。
    private static func integer(_ db: OpaquePointer?, _ sql: String, _ arguments: [String] = []) -> Int? {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else { return nil }
        // SQLite が文字列を写して持つようにする(呼び出しのあとで文字列が消えてもよいように)。
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        for (index, argument) in arguments.enumerated() {
            sqlite3_bind_text(statement, Int32(index + 1), argument, -1, transient)
        }
        switch sqlite3_step(statement) {
        case SQLITE_ROW: return Int(sqlite3_column_int64(statement, 0))
        case SQLITE_DONE: return 0
        default: return nil
        }
    }
}
