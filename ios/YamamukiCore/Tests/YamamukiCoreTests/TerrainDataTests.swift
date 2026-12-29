// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import YamamukiCore

/// 地形データ(natural-controls-v1)の読み込みと標高の補間。Android 版の TerrainDataTest と同じ内容。
/// 期待値は yamamuki-data の参照実装(Rust の terrain/common)で計算した値。整数ストリームと小さなタイルはコミット bf20994、
/// 実データと標高の補間は 19b8b1c(#121)。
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

    func testReadsPackedValuesAcrossByteBoundaries() throws {
        // 17 ビットの値を開始位置 0〜7 で読み、最後はちょうど 3 バイトを使う。
        let packed = hex("081400001100000200fcff07007800007d400e8cffff")
        XCTAssertEqual(try TerrainData.decodeStream(packed, limit: 8), [0, 1, 131071, 65536, 7, 1000, 12345, 131071])
        // 0 が 9 個続く。最後の 1 が有効範囲の外なら受け付けない。
        XCTAssertEqual(try TerrainData.decodeStream(hex("010502000a0002"), limit: 1), [-5])
        XCTAssertThrowsError(try TerrainData.decodeStream(hex("01050200090002"), limit: 1))
    }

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

    func testCachedParentIsNotReadAgain() throws {
        var loaded: [TerrainTileKey] = []
        let tiles = [parentKey: parentBlob, childKey: childBlob]
        let store = TerrainControlStore(cacheTiles: 1) { key in
            loaded.append(key)
            return tiles[key]
        }
        XCTAssertNotNil(try store.points(parentKey))
        XCTAssertEqual(try store.points(childKey), childPoints)
        XCTAssertEqual(loaded, [parentKey, childKey])
        XCTAssertNotNil(try store.points(parentKey))
        XCTAssertEqual(loaded, [parentKey, childKey, parentKey])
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

    // MARK: - 実データ(国土地理院の標高から作った gsi-terrain、Pre-release gsi-terrain-20261204T232102Z-47445993359-1)

    /// 富士山を含むタイル 9/453/202(独立・Zstandard の NQZ1、4,407 点)と、差分タイル 10/878/429
    /// (NDZ1、446 点)とその親 4 枚(NQC1 と NQZ1)。
    private static let realTiles: [TerrainTileKey: Data] = Dictionary(uniqueKeysWithValues: TerrainFixture.tiles.map { key, blob in
        let p = key.split(separator: "/").map { Int($0)! }
        return (TerrainTileKey(z: p[0], x: p[1], y: p[2]), Data(base64Encoded: blob, options: .ignoreUnknownCharacters)!)
    })
    private let fujiKey = TerrainTileKey(z: 9, x: 453, y: 202)
    private let childKey10 = TerrainTileKey(z: 10, x: 878, y: 429)
    private var fujiTile: Data { Self.realTiles[fujiKey]! }
    private func fujiPoints() throws -> [Int32] { try TerrainData.decodePoints(TerrainData.parseTile(fujiKey, fujiTile), parents: []) }
    private func realStore() -> TerrainControlStore { TerrainControlStore { Self.realTiles[$0] } }

    func testDecodesRealTiles() throws {
        let points = try fujiPoints()
        XCTAssertEqual(points.count / 3, 4407)
        XCTAssertEqual(Array(points[0..<3]), [567303929, 252969033, 2538])
        // 親 4 枚をたどる差分タイル
        let child = try XCTUnwrap(try realStore().points(childKey10))
        XCTAssertEqual(child.count / 3, 446)
        XCTAssertEqual(Array(child[0..<3]), [550393913, 269275077, 27])
    }

    func testRejectsBrokenZstdBodies() {
        // 本文は 56 バイト目から。24 バイト目がブロックの log2、25〜27 が予約、28〜31 が展開後の長さ、32 からがフレーム。
        let original = [UInt8](fujiTile)
        func broken(_ at: Int, _ value: UInt8) -> Data {
            var bytes = original
            bytes[56 + at] = value
            return Data(bytes)
        }
        for data in [broken(24, 8), broken(25, 1), broken(28, original[56 + 28] &+ 1), broken(40, original[56 + 40] &+ 1)] {
            XCTAssertThrowsError(try TerrainData.decodePoints(TerrainData.parseTile(fujiKey, data), parents: []))
        }
    }

    /// 参照実装(コミット 19b8b1c の natural_regional_surface・local_slope)で出した、位置と Sibson・local-hermite-v1 の値。
    private let fujiExpected: [(Double, Double, Double, Double)] = [
        (35497521.6375, 15880762.95, 381.040506447, 354.821091685),
        (35517145.3, 15900369.0125, 152.141723416, 142.652165276),
        (35536768.9625, 15919975.075, -88.264377426, -95.124492488),
        (35496132.943183, 15849982.185214, 224.060213227, 198.864231528),
        (35480571.869864024, 15824514.478267122, 3772.894317060, 3773.996931162), // 富士山頂
    ]

    func testMatchesClippedAreasOnFujiSlope() throws {
        // 富士山頂付近から斜面に沿って、従来の多角形を切る方法で求めた標高。
        let points = try fujiPoints()
        let sibson = try TerrainSurface(points: points)
        let hermite = try TerrainSurface(points: points, slopeMode: .localHermite)
        let s = [3772.889169284, 3228.724026030, 2711.134017688, 2266.573915002, 1931.631982983, 1650.612402257]
        let h = [3773.996928753, 3321.918325457, 2724.990881405, 2328.636456017, 1935.108871475, 1678.060260211]
        for k in s.indices {
            let x = 35480571.875 + 1234.5 * Double(k)
            let y = 15824514.5 + 876.25 * Double(k)
            XCTAssertEqual(try XCTUnwrap(sibson.elevationAt(x: x, y: y)), s[k], accuracy: 1e-6)
            XCTAssertEqual(try XCTUnwrap(hermite.elevationAt(x: x, y: y)), h[k], accuracy: 1e-6)
        }
    }

    func testSquareWithSharedCircumcenter() throws {
        // 4 点が同じ円周上にあり、対角線の両側の外心が一致する。右上の点だけが 100 m。
        let surface = try TerrainSurface(points: [0, 0, 0, 160, 0, 0, 160, 160, 800, 0, 160, 0])
        for x in [0.0, 1e-9, 1.0, 5.0, 9.0, 10.0] {
            for y in [0.0, 2.0, 5.0, 10.0] {
                XCTAssertEqual(try XCTUnwrap(surface.elevationAt(x: x, y: y)), x * y, accuracy: 1e-6)
            }
        }
    }

    func testInterpolatesLikeReference() throws {
        let points = try fujiPoints()
        let sibson = try TerrainSurface(points: points)
        let hermite = try TerrainSurface(points: points, slopeMode: .localHermite)
        for (x, y, s, h) in fujiExpected {
            XCTAssertEqual(try XCTUnwrap(sibson.elevationAt(x: x, y: y)), s, accuracy: 1e-5, "Sibson で (\(x), \(y))")
            XCTAssertEqual(try XCTUnwrap(hermite.elevationAt(x: x, y: y)), h, accuracy: 1e-5, "local-hermite-v1 で (\(x), \(y))")
        }
        // 制御点の上では、その点の標高そのもの
        XCTAssertEqual(hermite.elevationAt(x: 567303929 / 16.0, y: 252969033 / 16.0), 2538 / 8.0)
        // 点の外側は nil
        XCTAssertNil(hermite.elevationAt(x: 0, y: 0))
        // 差分タイルでも同じ
        let child = try TerrainSurface(points: XCTUnwrap(try realStore().points(childKey10)), slopeMode: .localHermite)
        XCTAssertEqual(try XCTUnwrap(child.elevationAt(x: 34267197.675, y: 16700057.45)), -1607.635070648, accuracy: 1e-5)
    }

    func testElevationByLatLon() throws {
        let fujiKey = self.fujiKey
        let fujiTile = self.fujiTile
        let level = TerrainLevel(levelKey: 9, z: 9, errorUpMetres: 156.25, errorDownMetres: 156.25, slopeMode: .localHermite)
        let elevation = TerrainElevation(store: TerrainControlStore { $0 == fujiKey ? fujiTile : nil }, level: level)
        let fuji = try XCTUnwrap(try elevation.elevationM(lat: 35.3606, lon: 138.7274))
        XCTAssertEqual(fuji, 3773.996931162, accuracy: 1e-5, "富士山頂")
        XCTAssertEqual(try elevation.elevationM(lat: 35.3606, lon: 138.7274), fuji)
        XCTAssertNil(try elevation.elevationM(lat: 43.0, lon: 141.0), "タイルが無い場所は nil")
        XCTAssertNil(try elevation.elevationM(lat: 43.001, lon: 141.001))
        XCTAssertEqual(try elevation.elevationM(lat: 35.3606, lon: 138.7274), fuji)
    }

    func testSharedSurfacesGiveTheSameElevations() throws {
        let fujiKey = self.fujiKey
        let fujiTile = self.fujiTile
        let level = TerrainLevel(levelKey: 9, z: 9, errorUpMetres: 156.25, errorDownMetres: 156.25, slopeMode: .localHermite)
        let store = TerrainControlStore { $0 == fujiKey ? fujiTile : nil }
        let alone = TerrainElevation(store: store, level: level)
        let shared = TerrainSurfaceCache()
        // 富士山のまわりの格子の点を、4 つのスレッドで分けて求める。
        var points: [(Double, Double)] = []
        for i in 0..<40 {
            for j in 0..<40 {
                let lat: Double = 35.30 + Double(i) * 0.003
                let lon: Double = 138.66 + Double(j) * 0.003
                points.append((lat, lon))
            }
        }
        let expected = try points.map { try alone.elevationM(lat: $0.0, lon: $0.1) }
        var results = [Double?](repeating: nil, count: points.count)
        results.withUnsafeMutableBufferPointer { out in
            let out = out
            DispatchQueue.concurrentPerform(iterations: 4) { w in
                let elevation = TerrainElevation(store: store, level: level, shared: shared)
                for k in stride(from: w, to: points.count, by: 4) {
                    out[k] = try? elevation.elevationM(lat: points[k].0, lon: points[k].1)
                }
            }
        }
        XCTAssertEqual(results, expected, "準備を共有しても、同じ標高になる")
        XCTAssertEqual(shared.builds, 1, "同じタイルの準備は 1 回だけ作る")
    }

    // MARK: - SQLite の値の確認

    /// Pre-release(gsi-terrain-20261204T232102Z-47445993359-1)の terrain_levels の z9 の設定。
    private let z9Settings =
        #"{"anchor":true,"encoding":"natural-controls-v1","errorDownMetres":156.25,"errorReference":"smoothed-dem","#
            + #""errorUpMetres":156.25,"heightStepMetres":0.125,"interpolation":"sibson","maxDependencies":16,"maxParentDepth":2,"#
            + #""slopeMode":"local-hermite-v1","xyStepMetres":0.0625}"#

    func testParsesLevelSettings() throws {
        XCTAssertEqual(
            try TerrainData.parseLevel(levelKey: 9, z: 9, settingsJson: z9Settings),
            TerrainLevel(levelKey: 9, z: 9, errorUpMetres: 156.25, errorDownMetres: 156.25, slopeMode: .localHermite)
        )
        // slopeMode・errorReference の無い、以前の Draft の設定は Sibson のまま
        let older = z9Settings.replacingOccurrences(of: #""errorReference":"smoothed-dem","#, with: "")
            .replacingOccurrences(of: #""slopeMode":"local-hermite-v1","#, with: "")
        XCTAssertEqual(
            try TerrainData.parseLevel(levelKey: 9, z: 9, settingsJson: older),
            TerrainLevel(levelKey: 9, z: 9, errorUpMetres: 156.25, errorDownMetres: 156.25)
        )
        // 推測で読まないもの
        for broken in [
            z9Settings.replacingOccurrences(of: "natural-controls-v1", with: "heightmap-u16-zstd-v1"),
            z9Settings.replacingOccurrences(of: "sibson", with: "bilinear"),
            z9Settings.replacingOccurrences(of: #""xyStepMetres":0.0625"#, with: #""xyStepMetres":0.125"#),
            z9Settings.replacingOccurrences(of: #","errorUpMetres":156.25"#, with: ""),
            z9Settings.replacingOccurrences(of: "local-hermite-v1", with: "local-hermite-v2"),
            z9Settings.replacingOccurrences(of: "smoothed-dem", with: "other-dem"),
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
        XCTAssertEqual(try TerrainData.requireLevel([z9, z10], z: 10), z10)
        XCTAssertThrowsError(try TerrainData.requireLevel([z9, z10], z: 11))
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
        // local-hermite-v1 も、勾配が平面の傾きになるので平面を再現する
        for mode in TerrainSlopeMode.allCases {
            let surface = try TerrainSurface(points: points, slopeMode: mode)
            for _ in 0..<50 {
                let x = 500_000_000 + next(30_000..<130_000)
                let y = 250_000_000 + next(30_000..<130_000)
                let h = try XCTUnwrap(surface.elevationAt(x: Double(x) / 16, y: Double(y) / 16))
                let plane = (8000 + Double(x - 500_000_000) / 4 - Double(y - 250_000_000) / 8) / 8
                // 整数に丸めた分(最大 1/8 m)だけずれる
                XCTAssertEqual(h, plane, accuracy: 0.2, "\(mode)")
            }
        }
    }

    func testTriangulatesWithEmptyCircles() {
        // 格子(同じ円の上に 4 点ずつ並ぶ)と、まばらな点を混ぜる。
        var xs: [Double] = []
        var ys: [Double] = []
        for i in 0..<20 {
            for j in 0..<20 {
                xs.append(Double(i) * 10)
                ys.append(Double(j) * 10)
            }
        }
        var seed: Int64 = 12345
        func next() -> Double {
            seed = (seed * 1103515245 + 12345) % 2147483648
            return Double(seed) / 2147483648.0
        }
        for _ in 0..<300 {
            xs.append(next() * 400 - 100)
            ys.append(next() * 400 - 100)
        }
        let d = TerrainDelaunay(xs: xs, ys: ys)
        var hull = 0
        for e in 0..<d.halfedges.count {
            let h = d.halfedges[e]
            if h == -1 {
                hull += 1
                continue
            }
            XCTAssertEqual(d.halfedges[h], e)
            // 辺の向こうの点は、こちらの三角形の外接円の中に入らない。
            let f = e / 3 * 3
            let p = d.triangles[h / 3 * 3 + (h % 3 + 2) % 3]
            let (a, b, c) = (d.triangles[f], d.triangles[f + 1], d.triangles[f + 2])
            let ax = xs[a] - xs[p]
            let ay = ys[a] - ys[p]
            let bx = xs[b] - xs[p]
            let by = ys[b] - ys[p]
            let cx = xs[c] - xs[p]
            let cy = ys[c] - ys[p]
            let det = (ax * ax + ay * ay) * (bx * cy - cx * by) - (bx * bx + by * by) * (ax * cy - cx * ay)
                + (cx * cx + cy * cy) * (ax * by - bx * ay)
            let orient = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
            let scale = pow(ax * ax + ay * ay + bx * bx + by * by + cx * cx + cy * cy, 2)
            XCTAssertLessThanOrEqual(orient > 0 ? det : -det, 1e-9 * scale, "辺 \(e) の向こうの点 \(p) が外接円の中")
        }
        // 三角形の数は 2n - 2 - (凸包の点の数)
        XCTAssertEqual(d.triangles.count / 3, 2 * xs.count - 2 - hull)
        // 一直線なら三角形は無い
        XCTAssertEqual(TerrainDelaunay(xs: [0, 1, 2], ys: [0, 1, 2]).triangles.count, 0)
    }

    func testInterpolatesContinuously() throws {
        // 少しずつ動かしたとき、標高が飛ばない(以前の近傍の選び方では、まれに 2 m ほど飛ぶ所があった)。
        let points = try fujiPoints()
        for mode in TerrainSlopeMode.allCases {
            let surface = try TerrainSurface(points: points, slopeMode: mode)
            for (x0, y0, _, _) in fujiExpected {
                var previous = try XCTUnwrap(surface.elevationAt(x: x0, y: y0))
                for k in 1...200 {
                    let h = try XCTUnwrap(surface.elevationAt(x: x0 + Double(k) * 0.05, y: y0 + Double(k) * 0.03))
                    XCTAssertLessThan(abs(h - previous), 0.5, "\(mode) で (\(x0), \(y0)) から \(Double(k) * 0.05) m の所")
                    previous = h
                }
            }
        }
    }
}
