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

    func replaceAll(_ tiles: [Tile], mountains: [Mountain], fetchedAt: Date) async throws {
        self.tiles.removeAll()
        self.mountains.removeAll()
        try await replaceTiles(tiles, mountains: mountains, fetchedAt: fetchedAt)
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
        try await cache.replaceTiles(PeakData.tiles(of: mountains, coverage: sampleCoverage), mountains: mountains, fetchedAt: Date(timeIntervalSince1970: 1_000))
    }

    private func temporaryDirectory() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("yamamuki-test-\(UUID().uuidString)")
    }

    func testChecksMissingTilesSeparatelyFromTheMountainList() async throws {
        let cache = InMemoryCache()
        let repository = MountainRepository(cache: cache)
        let box = BoundingBox.around(lat, lon, radiusKm: 50)
        let missing = try await repository.isIncomplete(box) { _ in false }
        let ignored = try await repository.isIncomplete(box) { _ in true }
        XCTAssertTrue(missing)
        XCTAssertFalse(ignored)
        try await cache.replaceTiles(Tile.covering(box), mountains: [near], fetchedAt: Date(timeIntervalSince1970: 1_000))
        let complete = try await repository.isIncomplete(box) { _ in false }
        XCTAssertFalse(complete)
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

    func testShrunkCoverageDropsOldTiles() async throws {
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = FileMountainCache(directory: dir)
        let old = Tile.of(near.latitude, near.longitude)
        try await cache.replaceAll([old], mountains: [near], fetchedAt: Date())
        try await cache.replaceAll([Tile.of(far.latitude, far.longitude)], mountains: [far], fetchedAt: Date())
        let dates = try await cache.fetchedAt([old])
        XCTAssertTrue(dates.isEmpty)
        let remaining = await FileMountainCache(directory: dir).allMountains()
        XCTAssertEqual(remaining, [far])
    }

    func testCoverageDatesAfterLoadingAllMountains() async throws {
        let dir = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let tile = Tile.of(near.latitude, near.longitude)
        let old = Date(timeIntervalSince1970: 1000)
        let new = Date(timeIntervalSince1970: 2000)
        try await FileMountainCache(directory: dir).replaceTiles([tile], mountains: [near], fetchedAt: old)
        let cache = FileMountainCache(directory: dir)
        let all = await cache.allMountains()
        XCTAssertEqual(all, [near])
        let first = try await cache.fetchedAt([tile])
        XCTAssertEqual(first[tile], old)
        try await cache.replaceTiles([tile], mountains: [], fetchedAt: new)
        let updated = try await cache.fetchedAt([tile])
        XCTAssertEqual(updated[tile], new)
        await cache.clear()
        let cleared = try await cache.fetchedAt([tile])
        XCTAssertTrue(cleared.isEmpty)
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

    func testForeignLandWarningsFollowTheVisibleMapNotTheFetchRadius() {
        let tsushima = MapCenter(34.4, 129.3)
        func visible(_ heading: Double, _ range: Double, _ width: Double = 360) -> Bool {
            PeakCoverage.showsUnservedLand(observer: tsushima, viewport: tsushima, heading: heading,
                rangeKm: range, width: width, height: 800, originBottom: 100)
        }
        XCTAssertTrue(visible(340, 120)) // 釜山が見える
        XCTAssertFalse(visible(160, 120)) // 同じ位置から反対向き
        XCTAssertFalse(visible(340, 30)) // 海峡だけが見える
        XCTAssertFalse(visible(90, 100))
        XCTAssertTrue(visible(90, 100, 1100)) // 横に広げると朝鮮半島が入る
        let alps = MapCenter(36.3, 137.65)
        XCTAssertFalse(PeakCoverage.showsUnservedLand(observer: alps, viewport: alps, heading: 0,
            rangeKm: 160, width: 360, height: 800, originBottom: 100))
    }

    func testWidestMapChecksOnlyDistributedTilesWhenCenteredInJapan() async throws {
        let range = DialGeometry.maxRangeKm
        let radius = DialGeometry.fetchRadiusKm(range) + DialGeometry.panMarginKm(range)
        let box = BoundingBox.around(37.5, 138, radiusKm: radius)
        let ignore = sampleCoverage.ignoresMissing(latitude: 37.5, longitude: 138)
        let cache = InMemoryCache()
        try await install([fuji], in: cache)
        let repo = MountainRepository(cache: cache)
        let unfiltered = try await repo.isIncomplete(box, ignoreMissing: { _ in false })
        let complete = try await repo.isIncomplete(box, ignoreMissing: ignore)
        XCTAssertTrue(unfiltered)
        XCTAssertFalse(complete)
        XCTAssertFalse(ignore(Tile.of(46, 140)))
        XCTAssertTrue(ignore(Tile.of(46.5, 140)))
        XCTAssertFalse(sampleCoverage.ignoresMissing(latitude: 47, longitude: 140)(Tile.of(47, 140)))

        cache.tiles[Tile.of(37.5, 138)] = nil
        let partial = try await repo.isIncomplete(box, ignoreMissing: ignore)
        XCTAssertTrue(partial)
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
            ignoreMissing: sampleCoverage.ignoresMissing(latitude: 34.4, longitude: 129.3)
        )
        XCTAssertFalse(fromTsushima.incomplete)
        let counted = try await repo.mountainsAround(latitude: 34.4, longitude: 129.3, radiusKm: 50)
        XCTAssertTrue(counted.incomplete)

        // 釜山にいるときは「データがありません」と知らせる。
        let fromBusan = try await repo.mountainsAround(
            latitude: 35.1, longitude: 129.05, radiusKm: 20,
            ignoreMissing: sampleCoverage.ignoresMissing(latitude: 35.1, longitude: 129.05)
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
