// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import YamamukiCore

/// 地形データ(natural-controls-v1)の読み込みと標高の補間。Android 版の TerrainDataTest と同じ内容。
/// 期待値は yamamuki-data の参照実装(Rust、コミット bf20994 の terrain/common)で計算した値。
final class TerrainDataTests: XCTestCase {
    private func hex(_ s: String) -> [UInt8] {
        let chars = Array(s)
        return stride(from: 0, to: chars.count, by: 2).map { UInt8(String(chars[$0...$0 + 1]), radix: 16)! }
    }

    // MARK: - 整数ストリーム

    /// 参照実装の符号化器が出したバイト列と、その元の値。FOR・ゼロ連続・Rice のブロックを含む。
    private let streams: [([Int64], String)] = [
        ([0, 0, 0], "0303000000"),
        ([5, -3, 7, 100, -100], "0508010b060fc901c801"),
        ([0, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 0, 0], "0e06010008070005"),
        ((0..<130).map { $0 % 9 == 0 ? 2000 : Int64($0 % 3) },
         "8201ac0101a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305"
             + "a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305"
             + "a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305"
             + "a11f03050001030500010305a11f03050001030500010305a11f030400000202"),
        ((0..<300).map { Int64(($0 * 37) % 23) - 11 },
         "ac0253001505c095a9c2337409782a1b11d9466402ae4c159ea14bc053d988c83622137065aaf00c5d029eca4644b6119980"
             + "2b538567e812f0543622b28dc8045c992a3c439780a7b211916d4426e0ca54e119ba043c53001505958d886c23320157a60a"
             + "cfd025e0a96c44641b9109b8325578862e014f652322db884cc095a9c2337409782a1b11d9466402ae4c159ea14bc053d988"
             + "c83622137065aaf00c5d029eca4644b61199802b1f001505538567e812f0543622b28dc8045c992a3c439780a7b211916d442600"),
    ]

    func testDecodesStreamsOfReferenceEncoder() throws {
        for (values, bytes) in streams {
            XCTAssertEqual(try TerrainData.decodeStream(hex(bytes), limit: 1000), values, bytes)
        }
    }

    func testRejectsBrokenStreams() {
        for (_, s) in streams {
            let bytes = hex(s)
            // 途中で切れたもの・余分なバイトが付いたもの
            for n in 0..<bytes.count {
                XCTAssertThrowsError(try TerrainData.decodeStream(Array(bytes[..<n]), limit: 1000))
            }
            XCTAssertThrowsError(try TerrainData.decodeStream(bytes + [0], limit: 1000))
        }
        // 個数が上限を超える
        XCTAssertThrowsError(try TerrainData.decodeStream(hex("0303000000"), limit: 2))
        // 未知の方式
        XCTAssertThrowsError(try TerrainData.decodeStream(hex("0303030000"), limit: 10))
    }

    // MARK: - タイルと親

    /// 独立タイル(NQC1、12 点)と、それを親にする差分タイル(NDC1、継承 8 点・新規 4 点)。参照実装で作った。
    private let parentKey = TerrainTileKey(z: 9, x: 453, y: 202)
    private let childKey = TerrainTileKey(z: 10, x: 906, y: 404)
    private var parentBlob: Data {
        Data(hex(
            "4e545331c0bbcb214079140f0c00000000000000ef582157b1ac91bdb5246496d49688188f06d237d883c2e57d635aea4b2ecea8"
                + "670000004e5143310c000000000000000c0000000000803d0000003e180000000c1600ef2e0c8c0afaa00ffa0000faa00ffa00"
                + "00faa00ffa120000000c100100010f0f0fb7140f0f0fb7140f0f0f190000000c1700700d081f000003c000240006f000244005c0001bc003"
        ))
    }
    private var childBlob: Data {
        Data(hex(
            "4e545331b4bdcb21d07a140f0c00000001000000463e7f7089a23eec6f41fc6d2b1a241b24b7029d747e20b408a1f91e7d252327"
                + "09000000c5010000ca000000700000004e4443310c00000001000000040000000000803d0000003e070000000c050000012409"
                + "05000000080300000009000000080700090428ba010c0a00000008080009056098c49eac0a000000040800f4030800fafafa0a"
                + "000000040800e702075a00000009000000040701d38c01050505"
        ))
    }
    private let childPoints: [Int32] = [
        567002700, 253000021, 8739, 566999700, 253000000, 7998, 567000750, 253000310, 9001,
        567000700, 253001335, 10201, 567002700, 253002677, 19180, 567001250, 253000130, 9003,
        567002700, 253001349, 12431, 567001700, 253000014, 8314, 567001750, 252999950, 9005,
        567000700, 253002663, 15429, 566999700, 253001328, 9392, 567002250, 252999770, 9007,
    ]

    func testRestoresDeltaTileFromParent() throws {
        var loaded: [TerrainTileKey] = []
        let tiles = [parentKey: parentBlob, childKey: childBlob]
        let store = TerrainControlStore { key in
            loaded.append(key)
            return tiles[key]
        }
        let child = try TerrainData.parseTile(childKey, childBlob)
        XCTAssertEqual(child.parents, [parentKey])
        XCTAssertEqual(child.count, 12)
        XCTAssertEqual(try store.points(childKey), childPoints)
        XCTAssertEqual(try store.points(parentKey)?.count, 12 * 3)
        XCTAssertEqual(loaded, [childKey, parentKey], "戻した点は覚えておき、読み直さない")
        XCTAssertNil(try store.points(TerrainTileKey(z: 10, x: 0, y: 0)), "無いタイルは nil")
    }

    func testRejectsMissingParentAndBrokenHash() {
        let childKey = self.childKey
        let childBlob = self.childBlob
        let parentKey = self.parentKey
        let parentBlob = self.parentBlob
        XCTAssertThrowsError(try TerrainControlStore { $0 == childKey ? childBlob : nil }.points(childKey))
        var broken = childBlob
        broken[20] = broken[20] &+ 1 // 点の SHA-256 を変える
        let brokenTiles = [parentKey: parentBlob, childKey: broken]
        XCTAssertThrowsError(try TerrainControlStore { brokenTiles[$0] }.points(childKey))
        XCTAssertThrowsError(try TerrainData.parseTile(childKey, childBlob.dropLast()))
        // 親は自身より粗いズームでなければならない
        XCTAssertThrowsError(try TerrainData.parseTile(TerrainTileKey(z: 9, x: 453, y: 202), childBlob))
    }

    // MARK: - 実データ(国土地理院の標高から作った gsi-terrain、版 20261118T102140Z の z9 の 1 枚)

    /// 富士山を含むタイル 9/453/202。独立タイルで 2,154 点。
    private var fujiTile: Data {
        Data(base64Encoded: TerrainFixture.fujiTileBase64, options: .ignoreUnknownCharacters)!
    }

    func testDecodesRealTile() throws {
        let tile = try TerrainData.parseTile(parentKey, fujiTile)
        let points = try TerrainData.decodePoints(tile, parents: [])
        XCTAssertEqual(points.count / 3, 2154)
        XCTAssertEqual(Array(points[(7 * 3)..<(8 * 3)]), [568081294, 252986919, 10400])
    }

    func testInterpolatesLikeReference() throws {
        let surface = try TerrainSurface(points: TerrainData.decodePoints(TerrainData.parseTile(parentKey, fujiTile), parents: []))
        let expected: [(Double, Double, Double)] = [
            (35496132.943183, 15849982.185214, 268.474632),
            (35464824.336398, 15881290.792000, 6.022684),
            (35514135.392085, 15827283.445295, 588.485612),
            (35457779.899871, 15812411.857071, 767.130226),
            (35534485.986496, 15849982.185214, 23.945764),
            (35480571.869864, 15824514.478267, 3772.501048), // 富士山頂
        ]
        for (x, y, z) in expected {
            let h = try XCTUnwrap(surface.elevationAt(x: x, y: y))
            XCTAssertEqual(h, z, accuracy: 1e-3, "(\(x), \(y))")
        }
        // 制御点の上では、その点の標高そのもの
        XCTAssertEqual(surface.elevationAt(x: 568081294 / 16.0, y: 252986919 / 16.0), 10400 / 8.0)
        // 点の外側は nil
        XCTAssertNil(surface.elevationAt(x: 0, y: 0))
    }

    func testElevationByLatLon() throws {
        let parentKey = self.parentKey
        let fujiTile = self.fujiTile
        let elevation = TerrainElevation(store: TerrainControlStore { $0 == parentKey ? fujiTile : nil }, z: 9)
        let fuji = try XCTUnwrap(try elevation.elevationM(lat: 35.3606, lon: 138.7274))
        XCTAssertEqual(fuji, 3772.501048, accuracy: 1e-3, "富士山頂")
        XCTAssertNil(try elevation.elevationM(lat: 43.0, lon: 141.0), "タイルが無い場所は nil")
    }

    // MARK: - SQLite の値の確認

    /// yamamuki-data の Draft(版 20261118T102140Z)の terrain_levels の z9 の設定。
    private let z9Settings =
        #"{"anchor":true,"errorDownMetres":156.25,"errorUpMetres":156.25,"heightStepMetres":0.125,"interpolation":"sibson","#
            + #""maxDependencies":16,"maxParentDepth":2,"xyStepMetres":0.0625,"encoding":"natural-controls-v1"}"#

    func testParsesLevelSettings() throws {
        XCTAssertEqual(
            try TerrainData.parseLevel(levelKey: 9, z: 9, settingsJson: z9Settings),
            TerrainLevel(levelKey: 9, z: 9, errorUpMetres: 156.25, errorDownMetres: 156.25)
        )
        // 推測で読まないもの
        for broken in [
            z9Settings.replacingOccurrences(of: "natural-controls-v1", with: "heightmap-u16-zstd-v1"),
            z9Settings.replacingOccurrences(of: "sibson", with: "bilinear"),
            z9Settings.replacingOccurrences(of: #""xyStepMetres":0.0625"#, with: #""xyStepMetres":0.125"#),
            z9Settings.replacingOccurrences(of: #","errorUpMetres":156.25"#, with: ""),
            "[]",
            "{",
        ] {
            XCTAssertThrowsError(try TerrainData.parseLevel(levelKey: 9, z: 9, settingsJson: broken), broken)
        }
        XCTAssertThrowsError(try TerrainData.parseLevel(levelKey: 9, z: 31, settingsJson: z9Settings))
    }

    func testChecksContainerDatasetAndLevels() throws {
        XCTAssertNoThrow(try TerrainData.requireContainer(applicationId: 0x594D4442, containerVersion: 1))
        XCTAssertThrowsError(try TerrainData.requireContainer(applicationId: 1, containerVersion: 1))
        XCTAssertThrowsError(try TerrainData.requireContainer(applicationId: 0x594D4442, containerVersion: 2))
        XCTAssertEqual(try TerrainData.requireDataset(3, datasetId: TerrainData.gsiDatasetId), 3)
        XCTAssertThrowsError(try TerrainData.requireDataset(nil, datasetId: TerrainData.gsiDatasetId))
        let z9 = TerrainLevel(levelKey: 1, z: 9, errorUpMetres: 1, errorDownMetres: 1)
        let z10 = TerrainLevel(levelKey: 2, z: 10, errorUpMetres: 1, errorDownMetres: 1)
        XCTAssertEqual(try TerrainData.requireLevels([z10, z9]), [z9, z10])
        XCTAssertThrowsError(try TerrainData.requireLevels([]))
        XCTAssertThrowsError(try TerrainData.requireLevels([z9, TerrainLevel(levelKey: 5, z: 9, errorUpMetres: 1, errorDownMetres: 1)]))
        XCTAssertNoThrow(try TerrainData.requireTileEncoding(parentKey, "natural-controls-v1"))
        XCTAssertThrowsError(try TerrainData.requireTileEncoding(parentKey, "heightmap-u8-webp-v1"))
        XCTAssertThrowsError(try TerrainData.requireTileEncoding(parentKey, nil))
    }

    func testReproducesPlaneExactly() throws {
        // Sibson 補間は平面をそのまま再現する。乱数は端末によらず同じ列になるよう自前で作る。
        var seed: UInt64 = 1
        func next(_ range: Range<Int>) -> Int {
            seed = seed &* 6364136223846793005 &+ 1442695040888963407
            return range.lowerBound + Int((seed >> 33) % UInt64(range.count))
        }
        var points: [Int32] = []
        for _ in 0..<400 {
            let x = next(0..<160_000)
            let y = next(0..<160_000)
            points += [Int32(500_000_000 + x), Int32(250_000_000 + y), Int32(8000 + x / 4 - y / 8)]
        }
        let surface = try TerrainSurface(points: points)
        for _ in 0..<50 {
            let x = 500_000_000 + next(30_000..<130_000)
            let y = 250_000_000 + next(30_000..<130_000)
            let h = try XCTUnwrap(surface.elevationAt(x: Double(x) / 16, y: Double(y) / 16))
            let plane = (8000 + Double(x - 500_000_000) / 4 - Double(y - 250_000_000) / 8) / 8
            // 整数に丸めた分(最大 1/8 m)だけずれる
            XCTAssertEqual(h, plane, accuracy: 0.2)
        }
    }
}
