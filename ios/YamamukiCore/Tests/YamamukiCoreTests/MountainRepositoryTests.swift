// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import YamamukiCore

private final class InMemoryCache: MountainCache, @unchecked Sendable {
    var tiles: [Tile: Date] = [:]
    var mountains: [String: Mountain] = [:]

    func fetchedAt(_ tiles: [Tile]) async throws -> [Tile: Date] {
        self.tiles.filter { tiles.contains($0.key) }
    }

    func mountains(in box: BoundingBox) async throws -> [Mountain] {
        mountains.values.filter { box.contains($0.latitude, $0.longitude) }
    }

    func replaceTiles(_ tiles: [Tile], mountains: [Mountain], fetchedAt: Date) async throws {
        let targets = Set(tiles)
        self.mountains = self.mountains.filter { !targets.contains(Tile.of($0.value.latitude, $0.value.longitude)) }
        for m in mountains { self.mountains[m.id] = m }
        for t in tiles { self.tiles[t] = fetchedAt }
    }
}

final class MountainRepositoryTests: XCTestCase {
    private let lat = 35.61
    private let lon = 138.94 // 大月駅付近
    private let fuji = Mountain(id: "osm:1", name: "富士山", latitude: 35.3606, longitude: 138.7274, elevationM: 3776) // 約 34km
    private let near = Mountain(id: "osm:2", name: "岩殿山", latitude: 35.62, longitude: 138.96, elevationM: 634)
    private let far = Mountain(id: "osm:3", name: "遠い山", latitude: 36.4, longitude: 138.94, elevationM: 2000) // 範囲外

    /// 全国の山データとして `mountains` を取り込んだ状態にする。
    private func install(_ mountains: [Mountain], in cache: MountainCache) async throws {
        try await cache.replaceTiles(PeakData.tiles(of: mountains), mountains: mountains, fetchedAt: Date(timeIntervalSince1970: 1_000))
    }

    private func temporaryDirectory() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("yamamuki-test-\(UUID().uuidString)")
    }

    func testReturnsMountainsInRangeNearestFirst() async throws {
        let cache = InMemoryCache()
        try await install([fuji, near, far], in: cache)
        let result = try await MountainRepository(cache: cache).mountainsAround(latitude: lat, longitude: lon, radiusKm: 50)
        XCTAssertEqual(result.mountains.map(\.mountain.name), ["岩殿山", "富士山"])
        XCTAssertFalse(result.incomplete)
    }

    func testNearbyHasDistanceAndBearing() async throws {
        let cache = InMemoryCache()
        try await install([fuji], in: cache)
        let result = try await MountainRepository(cache: cache).mountainsAround(latitude: lat, longitude: lon, radiusKm: 50)
        let m = try XCTUnwrap(result.mountains.first)
        XCTAssertEqual(m.distanceKm, 33.8, accuracy: 1.0)
        XCTAssertTrue((200.0...240.0).contains(m.bearingDeg), "富士山は南西方向: \(m.bearingDeg)")
    }

    func testWithoutDataIsIncomplete() async throws {
        let result = try await MountainRepository(cache: InMemoryCache()).mountainsAround(latitude: lat, longitude: lon, radiusKm: 50)
        XCTAssertTrue(result.mountains.isEmpty)
        XCTAssertTrue(result.incomplete)
    }

    func testPartlyFetchedAreaIsIncompleteButShowsMountains() async throws {
        let cache = InMemoryCache()
        try await cache.replaceTiles([Tile.of(near.latitude, near.longitude)], mountains: [near], fetchedAt: Date())
        let result = try await MountainRepository(cache: cache).mountainsAround(latitude: lat, longitude: lon, radiusKm: 50)
        XCTAssertEqual(result.mountains.map(\.mountain.name), ["岩殿山"])
        XCTAssertTrue(result.incomplete)
    }

    func testFileCacheRoundTrip() async throws {
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        try await install([fuji, near], in: FileMountainCache(directory: dir))

        // 新しいインスタンス(アプリの再起動)でもファイルから読める。
        let reopened = FileMountainCache(directory: dir)
        let result = try await MountainRepository(cache: reopened).mountainsAround(latitude: lat, longitude: lon, radiusKm: 50)
        XCTAssertEqual(result.mountains.map(\.mountain.name), ["岩殿山", "富士山"])
        XCTAssertFalse(result.incomplete)
        let hasMountains = await reopened.hasMountains()
        XCTAssertTrue(hasMountains)

        await reopened.clear()
        let hasMountainsAfterClear = await reopened.hasMountains()
        XCTAssertFalse(hasMountainsAfterClear)
        let tile = Tile.of(fuji.latitude, fuji.longitude)
        let fetched = try await FileMountainCache(directory: dir).fetchedAt([tile])
        XCTAssertTrue(fetched.isEmpty, "ファイルからも消えている")
        let empty = try await reopened.mountains(in: BoundingBox.around(lat, lon, radiusKm: 50))
        XCTAssertTrue(empty.isEmpty)
    }

    func testFileCacheWithOnlyEmptyTilesHasNoMountains() async throws {
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = FileMountainCache(directory: dir)
        try await cache.replaceTiles([Tile.of(lat, lon)], mountains: [], fetchedAt: Date())
        let hasMountains = await cache.hasMountains()
        XCTAssertFalse(hasMountains)
    }

    func testFileCacheKeepsPointDataV5Fields() async throws {
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let full = Mountain(id: "osm:1", name: "富士山", latitude: 35.3606, longitude: 138.7274, elevationM: 3776.0,
                            nameReading: "ふじさん", aliases: ["不二山", "芙蓉峰"],
                            wikipediaUrl: "https://ja.wikipedia.org/wiki/%E5%AF%8C%E5%A3%AB%E5%B1%B1",
                            wikidataUrl: "https://www.wikidata.org/wiki/Q39231", tags: ["日本百名山"],
                            graphic: PointGraphic(svg: #"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"/>"#, scale: 1.5))
        let plain = Mountain(id: "osm:2", name: "名無し", latitude: 35.4, longitude: 138.8, elevationM: nil)
        let tile = Tile.of(full.latitude, full.longitude)
        try await FileMountainCache(directory: dir).replaceTiles([tile], mountains: [full, plain], fetchedAt: Date())

        let box = BoundingBox(south: 35.0, west: 138.5, north: 35.5, east: 139.0)
        let read = try await FileMountainCache(directory: dir).mountains(in: box)
        XCTAssertEqual(read.sorted { $0.id < $1.id }, [full, plain])
    }

    func testFileCacheReadsFilesWithoutPointDataV5Fields() async throws {
        // 版 5 の項目を足す前のアプリが書いたタイルのファイルも読める。
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let tile = Tile.of(35.3606, 138.7274)
        try Data(#"{"fetchedAt":0,"mountains":[{"osmId":1,"name":"富士山","latitude":35.3606,"longitude":138.7274,"elevationM":3776}]}"#.utf8)
            .write(to: dir.appendingPathComponent("tile_\(tile.latIndex)_\(tile.lonIndex).json"))

        let read = try await FileMountainCache(directory: dir).mountains(in: tile.bounds)
        XCTAssertEqual(read, [Mountain(id: "osm:1", name: "富士山", latitude: 35.3606, longitude: 138.7274, elevationM: 3776.0)])
    }

    func testForeignTilesAreNotMissingNearTheBorder() async throws {
        // 全国の山データを取り込んだ状態。対馬の山だけを持ち、朝鮮半島のタイルは取得済みにならない。
        let tsushima = Mountain(id: "osm:4", name: "白嶽", latitude: 34.42, longitude: 129.31, elevationM: 519)
        let cache = InMemoryCache()
        try await install([tsushima], in: cache)
        let repo = MountainRepository(cache: cache)

        // 対馬から 50km の範囲には釜山の周りも入る。外国のタイルは欠けたものとして数えない。
        let fromTsushima = try await repo.mountainsAround(
            latitude: 34.4, longitude: 129.3, radiusKm: 50,
            ignoreMissing: PeakData.ignoresMissing(latitude: 34.4, longitude: 129.3)
        )
        XCTAssertFalse(fromTsushima.incomplete)
        let counted = try await repo.mountainsAround(latitude: 34.4, longitude: 129.3, radiusKm: 50)
        XCTAssertTrue(counted.incomplete)

        // 釜山にいるときは「データがありません」と知らせる。
        let fromBusan = try await repo.mountainsAround(
            latitude: 35.1, longitude: 129.05, radiusKm: 20,
            ignoreMissing: PeakData.ignoresMissing(latitude: 35.1, longitude: 129.05)
        )
        XCTAssertTrue(fromBusan.incomplete)
    }

    func testFileCacheIsExcludedFromBackup() async throws {
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        try await install([fuji], in: FileMountainCache(directory: dir))

        let values = try dir.resourceValues(forKeys: [.isExcludedFromBackupKey])
        XCTAssertEqual(values.isExcludedFromBackup, true)
    }
}
