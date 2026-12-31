// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 山データをタイルごとの JSON ファイルに保存するキャッシュ。
/// Android 版は Room(SQLite) を使うが、1 タイルが数百件程度なので、ファイル単位で読み書きしても十分速い。
/// 山が 0 件のタイルもファイルを作り、オフライン時に再取得しない。
public actor FileMountainCache: MountainCache {
    private struct TileFile: Codable {
        var fetchedAt: Date
        var mountains: [Mountain]
    }

    private let directory: URL
    /// 読み込んだタイルの内容。ファイルの無いタイルは nil を入れて、何度も探さないようにする。
    private var loaded: [Tile: TileFile?] = [:]
    /// 全国一覧を作った直後の未取得区画の確認で、同じファイルを読み直さない。
    private var fetchedDates: [Tile: Date] = [:]

    public init(directory: URL) {
        self.directory = directory
    }

    public func fetchedAt(_ tiles: [Tile]) async throws -> [Tile: Date] {
        var result: [Tile: Date] = [:]
        for tile in tiles {
            if let date = fetchedDates[tile] {
                result[tile] = date
            } else if let file = load(tile) {
                result[tile] = file.fetchedAt
            }
        }
        return result
    }

    public func mountains(in box: BoundingBox) async throws -> [Mountain] {
        Tile.covering(box).flatMap { tile in
            (load(tile)?.mountains ?? []).filter { box.contains($0.latitude, $0.longitude) }
        }
    }

    public func replaceAll(_ tiles: [Tile], mountains: [Mountain], fetchedAt: Date) async throws {
        try await replaceTiles(tiles, mountains: mountains, fetchedAt: fetchedAt)
        // 新しい区画をすべて書き終えてから、前の版だけにあった区画を消す。
        let retained = Set(tiles)
        for url in tileFiles() {
            guard let tile = tileIndex(of: url), !retained.contains(tile) else { continue }
            try FileManager.default.removeItem(at: url)
            fetchedDates.removeValue(forKey: tile)
            loaded.removeValue(forKey: tile)
        }
    }

    public func replaceTiles(_ tiles: [Tile], mountains: [Mountain], fetchedAt: Date) async throws {
        let byTile = Dictionary(grouping: mountains) { Tile.of($0.latitude, $0.longitude) }
        try createDirectory()
        let encoder = JSONEncoder()
        for tile in tiles {
            let file = TileFile(fetchedAt: fetchedAt, mountains: byTile[tile] ?? [])
            try encoder.encode(file).write(to: url(of: tile), options: .atomic)
            fetchedDates[tile] = fetchedAt
            loaded[tile] = file
        }
    }

    /// 地図と検索で使う全国一覧。新しく読んだファイルは取得日だけを覚える。
    public func allMountains() -> [Mountain] {
        let decoder = JSONDecoder()
        return tileFiles().compactMap { tileIndex(of: $0) }.flatMap { tile -> [Mountain] in
            if let cached = loaded[tile] { return cached?.mountains ?? [] }
            let file = (try? Data(contentsOf: url(of: tile))).flatMap { try? decoder.decode(TileFile.self, from: $0) }
            fetchedDates[tile] = file?.fetchedAt
            return file?.mountains ?? []
        }
    }

    /// 山を 1 件でも保存しているか。見つかったところで読むのをやめる(全国分のファイルをすべて読まないため)。
    public func hasMountains() -> Bool {
        tileFiles().contains { url in tileIndex(of: url).flatMap(load)?.mountains.isEmpty == false }
    }

    /// 山と取得済みタイルをすべて消す。
    public func clear() {
        for url in tileFiles() { try? FileManager.default.removeItem(at: url) }
        fetchedDates = [:]
        loaded = [:]
    }

    /// 保存先を作る。山データは取り直せるので iCloud バックアップから外す
    /// (Caches に置くと OS に消されてオフラインで使えなくなるため、置き場所はそのままにする)。
    private func createDirectory() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var url = directory
        try url.setResourceValues(values)
    }

    private func load(_ tile: Tile) -> TileFile? {
        if let cached = loaded[tile] { return cached }
        let file = (try? Data(contentsOf: url(of: tile))).flatMap { try? JSONDecoder().decode(TileFile.self, from: $0) }
        loaded[tile] = .some(file)
        return file
    }

    private func url(of tile: Tile) -> URL {
        directory.appendingPathComponent("tile_\(tile.latIndex)_\(tile.lonIndex).json")
    }

    private func tileIndex(of url: URL) -> Tile? {
        let parts = url.deletingPathExtension().lastPathComponent.split(separator: "_")
        guard parts.count == 3, parts[0] == "tile", let la = Int(parts[1]), let lo = Int(parts[2]) else { return nil }
        return Tile(latIndex: la, lonIndex: lo)
    }

    private func tileFiles() -> [URL] {
        let urls = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        return urls.filter { $0.pathExtension == "json" && $0.lastPathComponent.hasPrefix("tile_") }
    }
}
