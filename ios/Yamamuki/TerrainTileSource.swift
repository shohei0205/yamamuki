// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import SQLite3
import YamamukiCore

/// 端末に置いた地形データ(gsi-terrain)の SQLite から、タイルの BLOB を読む(試作)。方位盤の背景の画像作りに使う。
/// 制御点を戻す処理と標高の補間は core の `TerrainControlStore` と `TerrainElevation` に任せる。
/// SQLite は読み取り専用で開く。開いたときに入れ物の版・データセット・レベルの設定を確かめ、
/// 読めない形式なら `TerrainDataError` を投げる。Android 版の TerrainTileSource と同じ処理。
final class TerrainTileSource {
    private var db: OpaquePointer?
    private let datasetKey: Int

    /// 収録されたレベル。ズームの小さい順。
    let levels: [TerrainLevel]

    /// 親をたどって制御点を戻す。戻した点は覚えておく。
    private(set) var store: TerrainControlStore!

    /// - Parameter datasetId: SQLite の中の、地形のデータセットの ID(datasets の id)。
    init(file: URL, datasetId: String = TerrainData.gsiDatasetId) throws {
        var handle: OpaquePointer?
        guard sqlite3_open_v2(file.path, &handle, SQLITE_OPEN_READONLY, nil) == SQLITE_OK else {
            sqlite3_close(handle)
            throw TerrainData.unreadable()
        }
        do {
            guard let applicationId = Self.integer(handle, "PRAGMA application_id", []),
                  let containerVersion = Self.integer(handle, "PRAGMA user_version", []) else {
                throw TerrainData.unreadable()
            }
            try TerrainData.requireContainer(applicationId: applicationId, containerVersion: containerVersion)
            let key = try TerrainData.requireDataset(Self.integer(handle, TerrainData.datasetSQL, [datasetId]), datasetId: datasetId)
            var found: [TerrainLevel] = []
            var parseError: Error?
            let ok = Self.query(handle, TerrainData.levelsSQL, [String(key)]) { statement in
                do {
                    found.append(try TerrainData.parseLevel(
                        levelKey: Int(sqlite3_column_int64(statement, 0)),
                        z: Int(sqlite3_column_int64(statement, 1)),
                        settingsJson: Self.text(statement, 2) ?? ""
                    ))
                } catch {
                    parseError = parseError ?? error
                }
            }
            guard ok else { throw TerrainData.unreadable() }
            if let parseError { throw parseError }
            datasetKey = key
            levels = try TerrainData.requireLevels(found)
        } catch {
            sqlite3_close(handle)
            throw error
        }
        db = handle
        store = TerrainControlStore { [weak self] key in try self?.tile(key) }
    }

    deinit {
        sqlite3_close(db)
    }

    /// `key` のタイルの BLOB。そのズームのレベルが無い・タイルが無いときは nil。
    func tile(_ key: TerrainTileKey) throws -> Data? {
        guard let level = levels.first(where: { $0.z == key.z }) else { return nil }
        var row: (String?, Data?)?
        Self.query(db, TerrainData.tileSQL, [String(datasetKey), String(level.levelKey), String(key.x), String(key.y)]) { statement in
            var payload: Data?
            if let bytes = sqlite3_column_blob(statement, 1) {
                payload = Data(bytes: bytes, count: Int(sqlite3_column_bytes(statement, 1)))
            }
            row = (Self.text(statement, 0), payload)
        }
        guard let row else { return nil }
        try TerrainData.requireTileEncoding(key, row.0)
        return row.1
    }

    /// ズーム `z` のタイルから緯度経度の標高を出す。既定は収録されたいちばん細かいレベル。
    /// 標高の戻し方はそのレベルの設定(slopeMode)に従う。そのズームのレベルが無ければエラーにする。
    func elevation(z: Int? = nil) throws -> TerrainElevation {
        TerrainElevation(store: store, level: try TerrainData.requireLevel(levels, z: z ?? levels.last!.z))
    }

    private static func text(_ statement: OpaquePointer?, _ column: Int32) -> String? {
        sqlite3_column_text(statement, column).map { String(cString: $0) }
    }

    private static func integer(_ db: OpaquePointer?, _ sql: String, _ arguments: [String]) -> Int? {
        var value: Int?
        guard query(db, sql, arguments, row: { value = Int(sqlite3_column_int64($0, 0)) }) else { return nil }
        return value
    }

    /// `sql` を実行し、行ごとに `row` を呼ぶ。SQL を準備できなかったときは false。
    @discardableResult
    private static func query(_ db: OpaquePointer?, _ sql: String, _ arguments: [String], row: (OpaquePointer?) -> Void) -> Bool {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else { return false }
        // SQLite が文字列を写して持つようにする(呼び出しのあとで文字列が消えてもよいように)。
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        for (index, argument) in arguments.enumerated() {
            sqlite3_bind_text(statement, Int32(index + 1), argument, -1, transient)
        }
        while sqlite3_step(statement) == SQLITE_ROW { row(statement) }
        return true
    }
}
