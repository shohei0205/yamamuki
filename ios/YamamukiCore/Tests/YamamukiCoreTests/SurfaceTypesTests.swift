// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import YamamukiCore

/// カタログだけを返す、テスト用の通信。
private final class TypesStubProtocol: URLProtocol {
    static var status = 200
    static var body = Data()
    static var requests: [URL] = []

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        let url = request.url!
        Self.requests.append(url)
        let response = HTTPURLResponse(url: url, statusCode: Self.status, httpVersion: "HTTP/1.1", headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Self.body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

/// 地表データのタイプ(カタログの surfaceTypes)の読み込みと、タイプの更新の判定。Android の SurfaceTypesTest と同じ確認。
final class SurfaceTypesTests: XCTestCase {
    private let z9 = SurfaceDataset.esaWorldcoverZ9
    private let z10 = SurfaceDataset.esaWorldcoverZ10

    private func catalog(_ types: String?) -> Data {
        Data((#"{"schemaVersion":1,"datasets":{"osm-peaks":{"stable":{"manifestUrl":"x","manifestSha256":"y"}}}"#
            + (types.map { #","surfaceTypes":"# + $0 } ?? "") + "}").utf8)
    }

    func testTypesAreParsedFromStableOrDev() throws {
        let body = catalog("""
            {"low":{"stable":{"surface":"esa-worldcover-z9"},"dev":{"surface":"esa-worldcover-z11","terrain":"gsi-terrain-z9"}},
             "standard":{"stable":{"surface":"esa-worldcover-z10"}}}
            """)
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: false), [.low: z9, .standard: z10])
        // 開発用のアプリは dev を読み、無ければ stable を読む。
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: true), [.low: .esaWorldcoverZ11, .standard: z10])
    }

    func testTerrainRoleIsParsedFromTheSameChannel() throws {
        let body = catalog("""
            {"low":{"stable":{"surface":"esa-worldcover-z9"},"dev":{"surface":"esa-worldcover-z9","terrain":"gsi-terrain-z9"}},
             "standard":{"stable":{"surface":"esa-worldcover-z10"},"dev":{"surface":"esa-worldcover-z10","terrain":"gsi-terrain-v2-z10"}}}
            """)
        // 配布用のアプリが読む stable には地形が無い。
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: false, role: SurfaceTypes.roleTerrain), [:])
        let terrain = try SurfaceTypes.parse(body, useDev: true, role: SurfaceTypes.roleTerrain)
        XCTAssertEqual(terrain[.low], .gsiTerrainZ9)
        XCTAssertEqual(terrain[.low]?.kind, .terrain)
        // 名前を知らない種類は、役割から地形として扱う。
        let unknown = try XCTUnwrap(terrain[.standard])
        XCTAssertEqual(unknown.id, "gsi-terrain-v2-z10")
        XCTAssertEqual(unknown.kind, .terrain)
        XCTAssertFalse(SurfaceDataset.allCases.contains(unknown))
        // 地表の役割は今までどおり。
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: true), [.low: z9, .standard: z10])
    }

    func testRolePointingToTheWrongKindIsSkipped() throws {
        let body = catalog(#"{"low":{"stable":{"surface":"gsi-terrain-z9","terrain":"esa-worldcover-z9"}}}"#)
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: false), [:])
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: false, role: SurfaceTypes.roleTerrain), [:])
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: false, role: "photo"), [:])
    }

    func testTypesMayPointToDatasetsThisAppDoesNotKnow() throws {
        let types = try SurfaceTypes.parse(catalog(#"{"low":{"stable":{"surface":"esa-worldcover-v2-z9"}}}"#), useDev: false)
        let dataset = try XCTUnwrap(types[.low])
        XCTAssertEqual(dataset.id, "esa-worldcover-v2-z9")
        XCTAssertFalse(SurfaceDataset.allCases.contains(dataset))
    }

    func testUnknownOrBrokenEntriesAreSkipped() throws {
        // 1.0.0 のカタログには surfaceTypes が無い。
        XCTAssertEqual(try SurfaceTypes.parse(catalog(nil), useDev: false), [:])
        let body = catalog("""
            {"high":{"stable":{"surface":"esa-worldcover-z12"}},
             "low":{"stable":{"terrain":"gsi-terrain-z9"}},
             "standard":{"stable":{"surface":"../esa"}}}
            """)
        XCTAssertEqual(try SurfaceTypes.parse(body, useDev: false), [:])
        XCTAssertEqual(try SurfaceTypes.parse(catalog("[]"), useDev: false), [:])
        // カタログそのものが読めない、形式の版が違うときは知らせる。
        XCTAssertThrowsError(try SurfaceTypes.parse(Data("こわれた".utf8), useDev: false)) { XCTAssertTrue($0 is SurfaceDataError) }
        XCTAssertThrowsError(try SurfaceTypes.parse(Data(#"{"schemaVersion":2,"datasets":{}}"#.utf8), useDev: false)) {
            XCTAssertTrue($0 is SurfaceDataError)
        }
    }

    func testLegacyTypesAreTheDatasetsOfVersion100() {
        XCTAssertEqual(SurfaceTypes.legacy, [.low: z9, .standard: z10])
        XCTAssertEqual(SurfaceType(rawValue: "standard"), .standard)
        XCTAssertNil(SurfaceType(rawValue: "high"))
    }

    // MARK: 更新の判定

    private func installed(_ version: String) -> InstalledSurfaceData {
        InstalledSurfaceData(version: version, sizeBytes: 100, datasetId: "esa-worldcover-japan", manifestEtag: "etag-\(version)",
                             installedAt: Date(timeIntervalSince1970: 0), manifestSha256: "sha-\(version)")
    }

    private func offer(_ dataset: SurfaceDataset, _ version: String) -> SurfaceDataUpdater.Check {
        let manifest = SurfaceManifest(version: version, downloadUrl: URL(string: "https://example.com/\(dataset.fileName)")!,
                                       sha256: String(repeating: "0", count: 64), sizeBytes: 100, datasetId: "esa-worldcover-japan")
        return .available(SurfaceDataOffer(manifest: manifest, manifestBody: Data("{}".utf8), etag: "etag"))
    }

    private func check(
        _ target: SurfaceDataset?, _ current: SurfaceDataset?, _ installed: [SurfaceDataset: InstalledSurfaceData],
        _ result: (SurfaceDataset) -> SurfaceDataUpdater.Check
    ) async throws -> SurfaceTypeCheck {
        var checked: [SurfaceDataset] = []
        let c = try await SurfaceTypes.check(target: target, current: current, load: { installed[$0] }) { d, i in
            XCTAssertEqual(installed[d], i)
            checked.append(d)
            return result(d)
        }
        if target == nil { XCTAssertTrue(checked.isEmpty) }
        return c
    }

    func testSameDatasetWithNewVersionIsAnUpdate() async throws {
        let old = installed("1")
        let c = try await check(z9, z9, [z9: old]) { offer($0, "2") }
        XCTAssertTrue(c.updateFound)
        XCTAssertFalse(c.switchable)
        XCTAssertEqual(c.installed, old)
        XCTAssertEqual(c.offer?.manifest.version, "2")
    }

    func testSameDatasetUpToDateIsNotAnUpdate() async throws {
        let old = installed("1")
        var renewed = old
        renewed.manifestEtag = "new"
        let c = try await check(z9, z9, [z9: old]) { _ in .upToDate(renewed) }
        XCTAssertFalse(c.updateFound)
        XCTAssertFalse(c.switchable)
        XCTAssertEqual(c.targetInstalled?.manifestEtag, "new")
    }

    func testAnotherDatasetIsAnUpdateThatNeedsADownload() async throws {
        let c = try await check(z10, z9, [z9: installed("1")]) { offer($0, "1") }
        XCTAssertTrue(c.updateFound)
        XCTAssertEqual(c.target, z10)
        XCTAssertEqual(c.offer?.manifest.downloadUrl.lastPathComponent, z10.fileName)
    }

    func testAnotherDatasetAlreadyInstalledIsSwitchedWithoutDownload() async throws {
        let newer = installed("2")
        let c = try await check(z10, z9, [z9: installed("1"), z10: newer]) { _ in .upToDate(newer) }
        XCTAssertFalse(c.updateFound)
        XCTAssertTrue(c.switchable)
        // 1.0.0 から上げたあとなど、タイプの記録が無くても、指す先を取得済みならそのまま使う。
        let fresh = try await check(z10, nil, [z10: newer]) { _ in .upToDate(newer) }
        XCTAssertTrue(fresh.switchable)
    }

    func testTypeNotYetInstalledOffersTheDownload() async throws {
        let c = try await check(z9, nil, [:]) { offer($0, "1") }
        XCTAssertFalse(c.updateFound)
        XCTAssertNil(c.installed)
        XCTAssertEqual(c.offer?.manifest.version, "1")
    }

    func testTypeMissingFromCatalogKeepsTheInstalledData() async throws {
        let old = installed("1")
        let missing = try await check(nil, z9, [z9: old]) { _ in
            XCTFail("確かめない")
            return .unavailable
        }
        let unavailable = try await check(z10, z9, [z9: old]) { _ in .unavailable }
        for c in [missing, unavailable] {
            XCTAssertNil(c.target)
            XCTAssertEqual(c.installed, old)
            XCTAssertFalse(c.updateFound)
            XCTAssertFalse(c.switchable)
        }
    }

    func testUnusedDatasetsAreTheOnesNoTypeUses() {
        XCTAssertEqual(SurfaceTypes.unused([z9, z10, z9], inUse: [z10]), [z9])
        XCTAssertEqual(SurfaceTypes.unused([z9], inUse: [z9, z10]), [])
    }

    // MARK: 地表と地形の 1 組

    private let v1 = "20261001T000000Z-1-1"
    private let v2 = "20261204T232102Z-2-1"

    private func download(_ dataset: SurfaceDataset, _ version: String, _ size: Int, terrain: Bool = false) -> SurfaceDownload {
        let manifest = SurfaceManifest(version: version, downloadUrl: URL(string: "https://example.com/\(dataset.fileName)")!,
                                       sha256: String(repeating: "0", count: 64), sizeBytes: size, datasetId: "test",
                                       experimental: terrain)
        return SurfaceDownload(dataset: dataset, offer: SurfaceDataOffer(manifest: manifest, manifestBody: Data("{}".utf8), etag: "etag"),
                               terrain: terrain)
    }

    func testSetSummaryHasTheTotalSizeAndTheNewerReleaseDate() {
        let surface = download(z10, v1, 42)
        let terrain = download(.gsiTerrainZ10, v2, 20, terrain: true)
        let expected = SurfaceSetSummary(sizeBytes: 62, releaseDate: "2026/12/04", experimental: true)
        XCTAssertEqual(SurfaceSetSummary(downloads: [surface, terrain]), expected)
        XCTAssertEqual(SurfaceSetSummary(downloads: [terrain, surface]), expected)
        XCTAssertEqual(SurfaceSetSummary(installed: [installed(v2), installed(v1)]),
                       SurfaceSetSummary(sizeBytes: 200, releaseDate: "2026/12/04", experimental: false))
        // 日付を読めない版が混ざっても、読めた方の日付を出す。
        XCTAssertEqual(SurfaceSetSummary(installed: [installed("x"), installed(v1)])?.releaseDate, "2026/10/01")
        XCTAssertNil(SurfaceSetSummary(installed: [installed("x")])?.releaseDate)
        XCTAssertNil(SurfaceSetSummary(installed: []))
        XCTAssertNil(SurfaceSetSummary(downloads: []))
    }

    func testDownloadsAreTheMissingPartsOfTheSet() {
        let surface = download(z10, v1, 42)
        let terrain = download(.gsiTerrainZ10, v2, 20, terrain: true)
        func ids(_ surfaceInstalled: Bool, _ s: SurfaceDownload?, _ t: SurfaceDownload?) -> [String] {
            SurfaceTypes.downloads(surfaceInstalled: surfaceInstalled, surface: s, terrain: t).map(\.dataset.id)
        }
        XCTAssertEqual(ids(false, surface, terrain), [z10.id, SurfaceDataset.gsiTerrainZ10.id])
        XCTAssertEqual(ids(true, surface, terrain), [z10.id, SurfaceDataset.gsiTerrainZ10.id])
        // どちらか片方だけが新しければ、その片方だけを取る。
        XCTAssertEqual(ids(true, nil, terrain), [SurfaceDataset.gsiTerrainZ10.id])
        XCTAssertEqual(ids(true, surface, nil), [z10.id])
        XCTAssertEqual(ids(true, nil, nil), [])
        // 地表が無いのに、地形だけを取らない。
        XCTAssertEqual(ids(false, nil, terrain), [])
    }

    func testOverallProgressIsWeightedBySize() {
        let sizes = [300, 100]
        XCTAssertEqual(SurfaceTypes.overallProgress(sizes: sizes, index: 0, progress: 0), 0)
        XCTAssertEqual(SurfaceTypes.overallProgress(sizes: sizes, index: 0, progress: 0.5), 0.375)
        XCTAssertEqual(SurfaceTypes.overallProgress(sizes: sizes, index: 0, progress: 1), 0.75)
        XCTAssertEqual(SurfaceTypes.overallProgress(sizes: sizes, index: 1, progress: 0), 0.75)
        XCTAssertEqual(SurfaceTypes.overallProgress(sizes: sizes, index: 1, progress: 1), 1)
        XCTAssertEqual(SurfaceTypes.overallProgress(sizes: [0], index: 0, progress: 1), 0)
    }

    // MARK: 取得元

    func testSourceReadsTheCatalogOnce() async throws {
        TypesStubProtocol.requests = []
        TypesStubProtocol.status = 200
        TypesStubProtocol.body = catalog(#"{"low":{"stable":{"surface":"esa-worldcover-z9"}},"standard":{"stable":{"surface":"esa-worldcover-z10"}}}"#)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [TypesStubProtocol.self]
        let session = URLSession(configuration: configuration)
        let source = CatalogSurfaceTypesSource(session: session, useDev: false, catalogCache: PeakCatalogCache())
        let low = try await source.fetch()[.low]
        let standard = try await source.fetch()[.standard]
        let terrain = try await source.fetch(role: SurfaceTypes.roleTerrain)
        XCTAssertEqual(terrain, [:])
        XCTAssertEqual(low, z9)
        XCTAssertEqual(standard, z10)
        XCTAssertEqual(TypesStubProtocol.requests, [PeakData.catalogUrl])

        TypesStubProtocol.status = 404
        do {
            _ = try await CatalogSurfaceTypesSource(session: session, useDev: false).fetch()
            XCTFail("HTTP 404 のカタログを読みました")
        } catch {
            XCTAssertTrue(error is SurfaceDataError)
        }
    }
}
