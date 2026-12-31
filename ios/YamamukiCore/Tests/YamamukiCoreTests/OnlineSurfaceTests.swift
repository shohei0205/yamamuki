// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import YamamukiCore

/// URL の末尾で応答を決める、テスト用の通信。
private final class OnlineStubProtocol: URLProtocol {
    static var requests: [URL] = []
    private static let lock = NSLock()

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        let url = request.url!
        Self.lock.lock()
        Self.requests.append(url)
        Self.lock.unlock()
        let (status, body): (Int, Data) = switch url.lastPathComponent {
        case _ where (6...8).contains(where: { url.path.hasPrefix("/xyz/pale/\($0)/") }):
            (200, Data([1, 2, 3]))
        case "5.png": (200, Data(repeating: 0, count: 5))
        case "7.png": (200, Data(repeating: 0, count: 7))
        case "1.png": (200, Data([1, 2, 3]))
        case "2.png": (404, Data())
        default: (500, Data())
        }
        let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

final class OnlineSurfaceTests: XCTestCase {
    private let fujiLat = 35.3606
    private let fujiLon = 138.7274

    func testPaleStandardAndHillshadeMapsAreWhitish() {
        XCTAssertEqual(OnlineSurface.allCases.filter(\.whitish), [.gsiPale, .gsiStd, .gsiHillshade])
    }

    func testUrlAndLevelsFollowTheGsiTiles() {
        XCTAssertEqual(OnlineSurface.gsiPale.url(SurfaceTile(z: 15, x: 29099, y: 12902)).absoluteString,
                       "https://cyberjapandata.gsi.go.jp/xyz/pale/15/29099/12902.png")
        XCTAssertEqual(OnlineSurface.gsiPhoto.url(SurfaceTile(z: 18, x: 1, y: 2)).absoluteString,
                       "https://cyberjapandata.gsi.go.jp/xyz/seamlessphoto/18/1/2.jpg")
        XCTAssertEqual(OnlineSurface.gsiRelief.levels.last?.z, 15)
        XCTAssertTrue(OnlineSurface.allCases.flatMap(\.levels).allSatisfy { $0.tilePixels == 256 })
        XCTAssertEqual(OnlineSurface(rawValue: "gsi-hillshade"), .gsiHillshade)
        XCTAssertNil(OnlineSurface(rawValue: "esa-worldcover-z9"))
        // 地表データの種類と ID がかぶらない(設定に並べて覚えるため)。
        XCTAssertTrue(OnlineSurface.allCases.allSatisfy { o in !SurfaceDataset.allCases.contains { $0.id == o.id } })
    }

    func testImageTilesCoverEveryTileTheImageReads() throws {
        for radiusKm in [2.0, 8.0, 45.0] {
            let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: radiusKm)
            let level = try XCTUnwrap(SurfaceRaster.chooseLevel(OnlineSurface.gsiPale.levels, frame: frame, size: 256))
            let planned = Set(SurfaceRaster.imageTiles(frame, level: level, size: 256))
            var read = Set<SurfaceTile>()
            _ = try SurfaceRaster.renderImage(frame, level: level, size: 256) { tile in
                read.insert(tile)
                return nil
            }
            XCTAssertTrue(read.isSubset(of: planned), "半径 \(radiusKm) km で読むタイルが足りません")
            // 画像の範囲より大きくは取らない(周りに 1 枚ずつまで)。
            let side = Double(read.count).squareRoot() + 2
            XCTAssertLessThanOrEqual(Double(planned.count), side * side, "半径 \(radiusKm) km で \(planned.count) 枚")
        }
    }

    func testRenderImageCopiesOpaqueTilesAndLeavesMissingTilesTransparent() throws {
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 2)
        let level = SurfaceLevel(z: 15, tilePixels: 256)
        let color: UInt32 = 0xFF33_6699
        let opaque = try SurfaceRaster.renderImage(frame, level: level, size: 64) { _ in [UInt32](repeating: color, count: 256 * 256) }
        XCTAssertTrue(opaque.allSatisfy { $0 == color })
        let missing = try SurfaceRaster.renderImage(frame, level: level, size: 64) { _ in nil }
        XCTAssertTrue(missing.allSatisfy { $0 == 0 })
    }

    func testRenderImageDoesNotDarkenEdgesOfTransparentPixels() throws {
        // 左半分が透明な黒、右半分が不透明な白のタイル。境目の半透明な画素も白のまま(黒が混ざらない)。
        let frame = SurfaceFrame(centerLat: fujiLat, centerLon: fujiLon, radiusKm: 2)
        let level = SurfaceLevel(z: 12, tilePixels: 256)
        let tile = (0..<(256 * 256)).map { $0 % 256 < 128 ? UInt32(0) : 0xFFFF_FFFF }
        let out = try SurfaceRaster.renderImage(frame, level: level, size: 256) { _ in tile }
        let visible = out.filter { $0 >> 24 > 0 }
        XCTAssertFalse(visible.isEmpty)
        XCTAssertTrue(visible.allSatisfy { $0 & 0xFF_FFFF == 0xFF_FFFF })
        XCTAssertTrue(out.contains { (1...254).contains($0 >> 24) }, "境目の半透明な画素がありません")
    }

    func testClientKeepsFetchedTilesInMemoryAndCountsFailures() async throws {
        OnlineStubProtocol.requests = []
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [OnlineStubProtocol.self]
        let client = OnlineSurfaceClient(session: URLSession(configuration: config), userAgent: "test")
        let tiles = [SurfaceTile(z: 15, x: 0, y: 1), SurfaceTile(z: 15, x: 0, y: 2), SurfaceTile(z: 15, x: 0, y: 3)]
        let before = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertTrue(before.isEmpty)
        let first = try await client.fetch(.gsiPale, tiles: tiles)
        let after = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertEqual(after, first.tiles)
        let missing = await client.cachedDetail(.gsiPale, tiles: tiles)
        let complete = await client.cachedDetail(.gsiPale, tiles: Array(tiles.prefix(2)))
        XCTAssertNil(missing)
        XCTAssertEqual(complete?.tiles, first.tiles)
        XCTAssertEqual(Set(first.tiles.keys), [SurfaceTile(z: 15, x: 0, y: 1)])
        XCTAssertEqual(first.tiles[SurfaceTile(z: 15, x: 0, y: 1)], Data([1, 2, 3]))
        // 404 はタイルが無いだけなので失敗に数えない。
        XCTAssertEqual(first.failed, 1)
        XCTAssertEqual(OnlineStubProtocol.requests.count, 3)

        // 取れたタイルと 404 だったタイルは取り直さない。失敗したタイルだけ取り直す。
        let second = try await client.fetch(.gsiPale, tiles: tiles)
        XCTAssertEqual(Set(second.tiles.keys), Set(first.tiles.keys))
        XCTAssertEqual(OnlineStubProtocol.requests.dropFirst(3).map(\.path), ["/xyz/pale/15/0/3.png"])
    }

    func testCacheHoldsJapanWithoutFetchingTilesAgain() async throws {
        OnlineStubProtocol.requests = []
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [OnlineStubProtocol.self]
        let client = OnlineSurfaceClient(session: URLSession(configuration: config), userAgent: "test")
        let japan = [6, 8].flatMap { SurfaceTiles.covering(PeakData.coverage, z: $0) }
        XCTAssertEqual(japan.count, 601)
        _ = try await client.fetch(.gsiPale, tiles: japan)
        _ = try await client.fetch(.gsiPale, tiles: [SurfaceTile(z: 15, x: 0, y: 1)])
        let all = await client.cachedDetail(.gsiPale, tiles: japan)
        let other = await client.cachedTiles(.gsiStd, tiles: japan)
        XCTAssertEqual(all?.tiles.count, japan.count)
        XCTAssertTrue(other.isEmpty)
        _ = try await client.fetch(.gsiPale, tiles: japan)
        XCTAssertEqual(OnlineStubProtocol.requests.count, japan.count + 1)
    }

    func testReturningFromKyushuFindsCachedHokkaidoTilesWithMissingEdges() async throws {
        OnlineStubProtocol.requests = []
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [OnlineStubProtocol.self]
        let client = OnlineSurfaceClient(session: URLSession(configuration: config), userAgent: "test")
        let north = SurfaceRaster.onlineFrame(.gsiPale, lat: 43.06, lon: 141.35, rangeKm: 640, chartPixels: 1800)
        let south = SurfaceRaster.onlineFrame(.gsiPale, lat: 32.8, lon: 130.7, rangeKm: 640, chartPixels: 1800)
        func keys(_ frame: SurfaceFrame, x: Double) -> [SurfaceTile] {
            let view = SurfaceRaster.Viewport(width: 1200, height: 2400, originX: x, originY: 2100,
                                              pixelsPerKm: 1800.0 / 640, heading: 0)
            return SurfaceRaster.screenTiles(frame, view: view)
        }
        let known = keys(north, x: 600)
        let first = try await client.fetch(.gsiPale, tiles: known)
        let second = try await client.fetch(.gsiPale, tiles: keys(south, x: 600))
        XCTAssertEqual(first.failed, 0)
        XCTAssertEqual(second.failed, 0)
        let before = OnlineStubProtocol.requests.count
        let wanted = keys(north, x: -300)
        let missing = await client.cachedDetail(.gsiPale, tiles: wanted)
        XCTAssertNil(missing)
        let partial = await client.cachedTiles(.gsiPale, tiles: wanted)
        XCTAssertFalse(partial.isEmpty)
        XCTAssertEqual(Set(partial.keys), Set(known).intersection(wanted))
        let restored = await client.cachedDetail(.gsiPale, tiles: known)
        XCTAssertEqual(restored?.tiles.count, known.count)
        XCTAssertEqual(OnlineStubProtocol.requests.count, before)
    }

    func testCacheBoundsCompressedBytesAndSkipsOversizedTiles() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [OnlineStubProtocol.self]
        let client = OnlineSurfaceClient(session: URLSession(configuration: config), maxCachedBytes: 6)
        let a = SurfaceTile(z: 15, x: 0, y: 1)
        let b = SurfaceTile(z: 15, x: 1, y: 1)
        let large = SurfaceTile(z: 15, x: 2, y: 5)
        let oversized = SurfaceTile(z: 15, x: 3, y: 7)
        let tiles = [a, b, large, oversized]
        _ = try await client.fetch(.gsiPale, tiles: [a, b])
        let full = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertEqual(Set(full.keys), [a, b])
        _ = try await client.fetch(.gsiPale, tiles: [large])
        let reduced = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertEqual(Set(reduced.keys), [large])
        let result = try await client.fetch(.gsiPale, tiles: [oversized])
        XCTAssertEqual(result.tiles[oversized]?.count, 7)
        let finalTiles = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertEqual(Set(finalTiles.keys), [large])
    }

    func testCacheEvictsByLastUseRegardlessOfZoom() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [OnlineStubProtocol.self]
        let client = OnlineSurfaceClient(session: URLSession(configuration: config), userAgent: "test", maxCachedTiles: 2)
        let wide = SurfaceTiles.tileAt(36.3, 137.65, z: 8)
        let close = SurfaceTile(z: 15, x: 0, y: 1)
        let next = SurfaceTile(z: 15, x: 1, y: 1)
        let tiles = [wide, close, next]
        _ = try await client.fetch(.gsiPale, tiles: [close])
        _ = try await client.fetch(.gsiPale, tiles: [wide])
        _ = await client.cachedDetail(.gsiPale, tiles: [close])
        _ = await client.cachedTiles(.gsiPale, tiles: [wide])
        _ = try await client.fetch(.gsiPale, tiles: [next])
        let first = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertEqual(Set(first.keys), [close, next])
        _ = try await client.fetch(.gsiPale, tiles: [wide])
        let second = await client.cachedTiles(.gsiPale, tiles: tiles)
        XCTAssertEqual(Set(second.keys), [next, wide])
    }

    func testClientUsesOnlyKnownTilesWhileNotAllowed() async throws {
        final class Flag: @unchecked Sendable { var value = true }
        let flag = Flag()
        OnlineStubProtocol.requests = []
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [OnlineStubProtocol.self]
        let client = OnlineSurfaceClient(session: URLSession(configuration: config), userAgent: "test", allowed: { flag.value })
        let known = SurfaceTile(z: 15, x: 0, y: 1)
        // 通信すれば 404(失敗に数えない)になるタイル。
        let unknown = SurfaceTile(z: 15, x: 0, y: 2)
        _ = try await client.fetch(.gsiPale, tiles: [known])

        flag.value = false
        let blocked = try await client.fetch(.gsiPale, tiles: [known, unknown])
        XCTAssertEqual(Set(blocked.tiles.keys), [known])
        XCTAssertEqual(blocked.failed, 1)
        XCTAssertEqual(OnlineStubProtocol.requests.count, 1)

        // 通信してよくなったら、足りないタイルを取る。
        flag.value = true
        let resumed = try await client.fetch(.gsiPale, tiles: [known, unknown])
        XCTAssertEqual(resumed.failed, 0)
        XCTAssertEqual(OnlineStubProtocol.requests.count, 2)
    }
}
