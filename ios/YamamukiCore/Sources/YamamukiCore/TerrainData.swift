// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CZstd
import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/// yamamuki-data の地形データ(国土地理院の標高から作った gsi-terrain)を読む。試作。
///
/// 地形の SQLite(`datasets.kind = 'terrain'`)のタイル 1 枚は、制御点(位置と標高の点)を
/// `natural-controls-v1`(NTS1)で符号化したもの。点を戻したあと、Sibson の自然近傍補間
/// (レベルの設定によっては、点の勾配で滑らかにした `local-hermite-v1`)で任意の位置の標高を出す。
/// 形式は yamamuki-data の `terrain/formats/sqlite.md`(版 1)に従う。
/// Android 版の core の TerrainData.kt と同じ処理。
public enum TerrainData {
    /// 地形のデータセットの種類(datasets の kind)。
    public static let datasetKind = "terrain"

    /// 読める地形の形式の版(datasets の format_version)。
    public static let terrainFormatVersion = 1

    /// 読めるタイルの符号化方式(terrain_levels.settings_json の encoding と terrain_tiles の encoding)。
    public static let encoding = "natural-controls-v1"

    /// 座標の投影幅(m)。EPSG:3857 の東西の幅と同じ。
    public static let worldWidthMetres = 40075016.68557849

    /// 制御点の X・Y の整数 1 つあたりの長さは 1/16 m、Z は 1/8 m。
    public static let xyUnitsPerMetre = 16.0
    public static let zUnitsPerMetre = 8.0

    /// 親をたどる深さの上限と、1 枚の復元に使うタイルの数の上限(自身を含む)。
    public static let maxParentDepth = 2
    public static let maxDependencies = 16

    private static let earthRadius = 6378137.0
    /// 点数の上限。仕様では u32 の範囲だが、X・Y・Z を 1 つの配列に入れられる数までにする。
    private static let maxPoints = (Int(Int32.max) - 8) / 3
    private static let maxParents = 4
    private static let maxControlsBytes = 16_777_216
    private static let maxParentIndex = 1 << 24
    private static let maxCoordinate: Int32 = 641_200_267

    /// 点の勾配で滑らかにする標高の戻し方(terrain_levels.settings_json の slopeMode)。
    public static let localHermiteSlopeMode = "local-hermite-v1"

    /// Zstandard で圧縮した本文(NQZ1・NDZ1)の、ブロックの個数の log2 として許す値。
    private static let zstdBlockLog2: Set<UInt8> = [7, 9, 10, 12]

    /// 国土地理院の地形データの、SQLite の中のデータセットの ID(datasets の id)。
    public static let gsiDatasetId = "gsi-terrain-japan"

    /// 地形のデータセットを探す SQL。引数はデータセットの ID。
    public static let datasetSQL = "SELECT dataset_key FROM datasets WHERE id = ? AND kind = 'terrain' AND format_version = 1"

    /// 地形のレベルを読む SQL。引数は dataset_key。
    public static let levelsSQL = "SELECT level_key, z, settings_json FROM terrain_levels WHERE dataset_key = ? ORDER BY z"

    /// タイル 1 枚を読む SQL。引数は順に dataset_key・level_key・x・y。
    public static let tileSQL = "SELECT encoding, payload FROM terrain_tiles WHERE dataset_key = ? AND level_key = ? AND x = ? AND y = ?"

    /// 受け取った SQLite の PRAGMA application_id と user_version で、山むきの SQLite コンテナ(版 1)かを確かめる。
    /// 地表データと同じ入れ物を使う。違えば `TerrainDataError` を投げる。
    public static func requireContainer(applicationId: Int, containerVersion: Int) throws {
        guard applicationId == SurfaceData.containerApplicationId else { throw TerrainDataError("山むきの SQLite ではありません") }
        guard containerVersion == SurfaceData.containerVersion else {
            throw TerrainDataError("このアプリが読めない形式の地形データです(データの版 \(containerVersion))")
        }
    }

    /// SQLite として開けない・読めないときのエラー。
    public static func unreadable() -> TerrainDataError { TerrainDataError("地形データを SQLite として読めません") }

    /// `datasetSQL` で見つけた dataset_key。見つからなければ(nil)エラーにする。
    public static func requireDataset(_ datasetKey: Int?, datasetId: String) throws -> Int {
        guard let datasetKey else {
            throw TerrainDataError("地形のデータセット \(datasetId)(形式の版 \(terrainFormatVersion))がありません")
        }
        return datasetKey
    }

    /// terrain_levels の 1 行を読む。符号化方式が `encoding` でない、補間が Sibson でない、
    /// 座標と標高の刻みが仕様と違う、知らない slopeMode・errorReference のものはエラーにする(推測で読まない)。
    public static func parseLevel(levelKey: Int, z: Int, settingsJson: String) throws -> TerrainLevel {
        guard let root = (try? JSONSerialization.jsonObject(with: Data(settingsJson.utf8))) as? [String: Any] else {
            throw TerrainDataError("地形のレベル z\(z) の設定を読めません")
        }
        func number(_ key: String) throws -> Double {
            guard let value = root[key] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID() else {
                throw TerrainDataError("地形のレベル z\(z) の設定に \(key) がありません")
            }
            return value.doubleValue
        }
        guard (0...30).contains(z) else { throw TerrainDataError("地形のレベル z\(z) のズームが不正です") }
        guard root["encoding"] as? String == encoding else {
            throw TerrainDataError("地形のレベル z\(z) の符号化方式 \(String(describing: root["encoding"] ?? "なし")) は読めません")
        }
        guard root["interpolation"] as? String == "sibson" else {
            throw TerrainDataError("地形のレベル z\(z) の補間 \(String(describing: root["interpolation"] ?? "なし")) は読めません")
        }
        guard try number("xyStepMetres") == 0.0625, try number("heightStepMetres") == 0.125 else {
            throw TerrainDataError("地形のレベル z\(z) の座標や標高の刻みが仕様と違います")
        }
        let slopeMode: TerrainSlopeMode
        switch root["slopeMode"] {
        case nil:
            slopeMode = .sibson
        case let mode as String where mode == localHermiteSlopeMode:
            slopeMode = .localHermite
        case let mode:
            throw TerrainDataError("地形のレベル z\(z) の標高の戻し方 \(String(describing: mode ?? "なし")) は読めません")
        }
        // 許容誤差の基準(元の DEM か、細かな起伏を除いた DEM か)。標高の戻し方は変わらない。
        if let reference = root["errorReference"] {
            guard let text = reference as? String, ["raw-dem", "smoothed-dem"].contains(text) else {
                throw TerrainDataError("地形のレベル z\(z) の許容誤差の基準 \(String(describing: reference)) は読めません")
            }
        }
        let up = try number("errorUpMetres")
        let down = try number("errorDownMetres")
        guard up >= 0, down >= 0 else { throw TerrainDataError("地形のレベル z\(z) の許容誤差が不正です") }
        return TerrainLevel(levelKey: levelKey, z: z, errorUpMetres: up, errorDownMetres: down, slopeMode: slopeMode)
    }

    /// 読んだレベルを確かめる。1 つも無い、同じズームが重なるときはエラーにする。
    public static func requireLevels(_ levels: [TerrainLevel]) throws -> [TerrainLevel] {
        guard !levels.isEmpty else { throw TerrainDataError("地形のレベルがありません") }
        guard Set(levels.map(\.z)).count == levels.count else { throw TerrainDataError("地形のレベルに同じズームが重なっています") }
        return levels.sorted { $0.z < $1.z }
    }

    /// `levels` のうちズーム `z` のレベル。無ければエラーにする。
    public static func requireLevel(_ levels: [TerrainLevel], z: Int) throws -> TerrainLevel {
        guard let level = levels.first(where: { $0.z == z }) else { throw TerrainDataError("地形のレベル z\(z) がありません") }
        return level
    }

    /// タイルの行の符号化方式がレベルと同じ `encoding` かを確かめる。
    public static func requireTileEncoding(_ key: TerrainTileKey, _ tileEncoding: String?) throws {
        guard tileEncoding == encoding else {
            throw TerrainDataError("地形タイル \(key) の符号化方式 \(tileEncoding ?? "なし") は読めません")
        }
    }

    /// 緯度経度を、地形の座標(XYZ タイルの北西が原点、X は東・Y は南へ増える。単位は m)にする。
    public static func worldX(lon: Double) -> Double { lon * .pi / 180 * earthRadius + worldWidthMetres / 2 }

    public static func worldY(lat: Double) -> Double {
        worldWidthMetres / 2 - log(tan(.pi / 4 + lat * .pi / 180 / 2)) * earthRadius
    }

    /// ズーム `z` で、緯度経度を含むタイル。
    public static func tileOf(z: Int, lat: Double, lon: Double) -> TerrainTileKey {
        let side = worldWidthMetres / Double(1 << z)
        let n = (1 << z) - 1
        return TerrainTileKey(
            z: z,
            x: min(max(Int(worldX(lon: lon) / side), 0), n),
            y: min(max(Int(worldY(lat: lat) / side), 0), n)
        )
    }

    /// タイル 1 枚の BLOB(NTS1)の見出しを読む。制御点本文はまだ戻さない。
    public static func parseTile(_ key: TerrainTileKey, _ data: Data) throws -> TerrainControlTile {
        let bytes = [UInt8](data)
        guard bytes.count >= 56, bytes.count <= maxControlsBytes + 104, bytes.starts(with: Array("NTS1".utf8)) else {
            throw TerrainDataError("地形タイル \(key) の形式・長さが不正です")
        }
        var r = ByteReader(bytes, 4)
        let originX = try r.i32()
        let originY = try r.i32()
        let count = try r.u32()
        let parentCount = try r.u32()
        guard (1...UInt32(maxPoints)).contains(count), parentCount <= UInt32(maxParents),
              bytes.count >= 56 + Int(parentCount) * 12 else {
            throw TerrainDataError("地形タイル \(key) の点数・親数が不正です")
        }
        let hash = Array(bytes[20..<52])
        r.pos = 52
        var parents: [TerrainTileKey] = []
        for _ in 0..<Int(parentCount) {
            let pz = try r.u32()
            let px = try r.u32()
            let py = try r.u32()
            let parent = TerrainTileKey(z: Int(pz), x: Int(px), y: Int(py))
            guard parent.z >= 0, parent.z < key.z, parent.x >= 0, parent.x < (1 << parent.z),
                  parent.y >= 0, parent.y < (1 << parent.z) else {
                throw TerrainDataError("地形タイル \(key) の親 \(parent) が不正です")
            }
            parents.append(parent)
        }
        let length = Int(try r.u32())
        guard length >= 24, length <= maxControlsBytes, r.pos + length == bytes.count else {
            throw TerrainDataError("地形タイル \(key) の制御点本文の長さが不正です")
        }
        let controls = Array(bytes[r.pos...])
        let independent = controls.starts(with: Array("NQC1".utf8)) || controls.starts(with: Array("NQZ1".utf8))
        guard independent || controls.starts(with: Array("NDC1".utf8)) || controls.starts(with: Array("NDZ1".utf8)) else {
            throw TerrainDataError("地形タイル \(key) の制御点形式が未対応です")
        }
        if independent && parentCount != 0 { throw TerrainDataError("独立タイル \(key) に親参照があります") }
        var inner = ByteReader(controls, 4)
        guard try inner.u32() == count, try inner.u32() == parentCount else {
            throw TerrainDataError("地形タイル \(key) の制御点の見出しが外側と合いません")
        }
        return TerrainControlTile(
            key: key, originX: originX, originY: originY, count: Int(count),
            parents: parents, pointHash: hash, controls: controls
        )
    }

    /// `tile` の制御点を戻す。`parents` は `TerrainControlTile.parents` と同じ順の、親の復元済みの点。
    /// 点は X・Y・Z の順に並べた整数の配列(1 点に 3 つ)。点数と SHA-256 が見出しと合わなければエラーにする。
    public static func decodePoints(_ tile: TerrainControlTile, parents: [[Int32]]) throws -> [Int32] {
        guard parents.count == tile.parents.count else {
            throw TerrainDataError("地形タイル \(tile.key) の親の数が合いません")
        }
        let points: [Int32]
        do {
            points = try decodeControls(tile.controls, originX: tile.originX, originY: tile.originY, parents: parents)
        } catch {
            throw TerrainDataError("地形タイル \(tile.key) の制御点を戻せません")
        }
        guard points.count == tile.count * 3, pointHash(points) == tile.pointHash else {
            throw TerrainDataError("地形タイル \(tile.key) の点数または SHA-256 が合いません")
        }
        return points
    }

    /// 点の X・Y・Z を順に i32 のリトルエンディアンで並べた列の SHA-256。
    public static func pointHash(_ points: [Int32]) -> [UInt8] {
        var bytes = [UInt8]()
        bytes.reserveCapacity(points.count * 4)
        for v in points {
            let u = UInt32(bitPattern: v)
            bytes.append(UInt8(truncatingIfNeeded: u))
            bytes.append(UInt8(truncatingIfNeeded: u >> 8))
            bytes.append(UInt8(truncatingIfNeeded: u >> 16))
            bytes.append(UInt8(truncatingIfNeeded: u >> 24))
        }
        #if canImport(CryptoKit)
        return Array(SHA256.hash(data: Data(bytes)))
        #else
        fatalError("SHA-256 の計算には CryptoKit が必要です")
        #endif
    }

    private static func decodeControls(_ compressed: [UInt8], originX: Int32, originY: Int32, parents: [[Int32]]) throws -> [Int32] {
        guard compressed.count <= maxControlsBytes, parents.count <= maxParents else { throw fail() }
        // NQZ1・NDZ1 は、展開して NQC1・NDC1 と同じ並びに戻してから読む。整数列のブロックだけが大きい。
        let zstd = compressed.starts(with: Array("NQZ1".utf8)) || compressed.starts(with: Array("NDZ1".utf8))
        let (bytes, block) = zstd ? try expandZstd(compressed) : (compressed, 128)
        var r = ByteReader(bytes, 0)
        let magic = Array(try r.take(4))
        let n = Int(try r.u32())
        let pc = Int(try r.u32())
        let nf = Int(try r.u32())
        guard try r.u32() == Float(0.0625).bitPattern, try r.u32() == Float(0.125).bitPattern,
              n >= 1, n <= maxPoints, nf <= n, pc == parents.count else { throw fail() }
        var columns: [[Int64]] = []
        while !r.atEnd {
            guard columns.count < 7 else { throw fail() }
            let len = Int(try r.u32())
            columns.append(try decodeStream(try r.take(len), limit: n, block: block))
        }
        var out = [Int32](repeating: 0, count: n * 3)
        let origin: [Int64] = [Int64(originX), Int64(originY), 0]
        if magic == Array("NQC1".utf8) {
            guard pc == 0, nf == n, columns.count == 3, columns.allSatisfy({ $0.count == n }) else { throw fail() }
            var sum: [Int64] = [0, 0, 0]
            for i in 0..<n {
                for k in 0..<3 {
                    sum[k] = try add(sum[k], columns[k][i])
                    out[i * 3 + k] = try toInt32(add(sum[k], origin[k]))
                }
            }
        } else if magic == Array("NDC1".utf8) {
            guard columns.count == 7, columns[0].count == n,
                  columns[1...3].allSatisfy({ $0.count == n - nf }), columns[4...6].allSatisfy({ $0.count == nf }) else {
                throw fail()
            }
            var last = [Int64](repeating: 0, count: pc)
            var sum: [Int64] = [0, 0, 0]
            var fresh = 0
            var inherited = 0
            for i in 0..<n {
                switch columns[0][i] {
                case 1:
                    guard fresh < nf else { throw fail() }
                    for k in 0..<3 {
                        sum[k] = try add(sum[k], columns[k + 4][fresh])
                        out[i * 3 + k] = try toInt32(add(sum[k], origin[k]))
                    }
                    fresh += 1
                case 0:
                    guard inherited < n - nf else { throw fail() }
                    let slot = columns[1][inherited]
                    guard slot >= 0, slot < Int64(pc) else { throw fail() }
                    let s = Int(slot)
                    last[s] = try add(last[s], columns[2][inherited])
                    let index = last[s]
                    guard index >= 0, index < Int64(parents[s].count / 3), index < Int64(maxParentIndex) else { throw fail() }
                    let from = Int(index) * 3
                    out[i * 3] = parents[s][from]
                    out[i * 3 + 1] = parents[s][from + 1]
                    out[i * 3 + 2] = try toInt32(add(Int64(parents[s][from + 2]), columns[3][inherited]))
                    inherited += 1
                default:
                    throw fail()
                }
            }
            guard fresh == nf, inherited == n - nf else { throw fail() }
        } else {
            throw fail()
        }
        for i in 0..<n {
            guard (0...maxCoordinate).contains(out[i * 3]), (0...maxCoordinate).contains(out[i * 3 + 1]) else { throw fail() }
        }
        return out
    }

    /// NQZ1・NDZ1 の本文を展開し、NQC1・NDC1 と同じ並びのバイト列と、整数列のブロックの個数を返す。
    /// 見出しの値、展開後の長さ(31N+64 まで)、フレームが 1 つだけで末尾まで読み切ることを確かめる。
    private static func expandZstd(_ bytes: [UInt8]) throws -> ([UInt8], Int) {
        guard bytes.count >= 33 else { throw fail() }
        var r = ByteReader(bytes, 4)
        let n = UInt64(try r.u32())
        r.pos = 24
        let log2 = try r.byte()
        guard zstdBlockLog2.contains(log2), try r.byte() == 0, try r.byte() == 0, try r.byte() == 0 else { throw fail() }
        let length = UInt64(try r.u32())
        guard n > 0, length <= 31 * n + 64, length <= UInt64(maxControlsBytes) else { throw fail() }
        let raw = try TerrainZstd.decompress(Array(bytes[32...]), length: Int(length))
        var legacy = Array((bytes.starts(with: Array("NQZ1".utf8)) ? "NQC1" : "NDC1").utf8)
        legacy.append(contentsOf: bytes[4..<24])
        legacy.append(contentsOf: raw)
        return (legacy, 1 << Int(log2))
    }

    /// 整数ストリームを戻す。最初に個数、続いて最大 `block` 個(NQC1・NDC1 は 128)ごとのブロック
    /// (FOR・ゼロ連続・Rice のどれか)。個数が `limit` を超えるもの、未知の方式、余分なバイトは拒否する。
    static func decodeStream(_ bytes: [UInt8], limit: Int, block: Int = 128) throws -> [Int64] {
        var r = ByteReader(bytes, 0)
        let countRaw = try r.leb128()
        guard countRaw <= UInt64(limit) else { throw fail() }
        let count = Int(countRaw)
        var out = [Int64](repeating: 0, count: count)
        var size = 0
        while size < count {
            let blockSize = try r.leb128()
            guard blockSize <= UInt64(bytes.count) else { throw fail() }
            var b = ByteReader(try r.take(Int(blockSize)), 0)
            let n = min(count - size, block)
            switch try b.byte() {
            case 0:
                let base = zigzag(try b.leb128())
                let width = Int(try b.byte())
                guard width <= 63 else { throw fail() }
                let bitLimit = n * width
                let data = try b.take((bitLimit + 7) / 8)
                guard b.atEnd else { throw fail() }
                var bits = BitReader(data, limit: bitLimit)
                for _ in 0..<n {
                    let offset = try bits.read(width)
                    out[size] = try add(base, Int64(offset))
                    size += 1
                }
            case 1:
                let end = size + n
                while size < end {
                    let v = try b.leb128()
                    if v != 0 {
                        out[size] = zigzag(v - 1)
                        size += 1
                    } else {
                        let run = try b.leb128()
                        guard run > 0, run <= UInt64(end - size) else { throw fail() }
                        size += Int(run) // 0 のまま
                    }
                }
                guard b.atEnd else { throw fail() }
            case 2:
                let k = Int(try b.byte())
                let bitLimitRaw = try b.leb128()
                guard k <= 32, bitLimitRaw <= UInt64(Int.max - 7) else { throw fail() }
                let bitLimit = Int(bitLimitRaw)
                let data = try b.take((bitLimit + 7) / 8)
                guard b.atEnd else { throw fail() }
                var bits = BitReader(data, limit: bitLimit)
                for _ in 0..<n {
                    let q = try bits.unary()
                    guard q <= (UInt64.max >> UInt64(k)) else { throw fail() }
                    let remainder = try bits.read(k)
                    out[size] = zigzag((q << UInt64(k)) | remainder)
                    size += 1
                }
                guard bits.bit == bitLimit else { throw fail() }
            default:
                throw fail()
            }
        }
        guard r.atEnd else { throw fail() }
        return out
    }

    private static func zigzag(_ v: UInt64) -> Int64 { Int64(bitPattern: v >> 1) ^ -Int64(bitPattern: v & 1) }

    private static func add(_ a: Int64, _ b: Int64) throws -> Int64 {
        let (v, overflow) = a.addingReportingOverflow(b)
        guard !overflow else { throw fail() }
        return v
    }

    private static func toInt32(_ v: Int64) throws -> Int32 {
        guard let i = Int32(exactly: v) else { throw fail() }
        return i
    }

    fileprivate static func fail() -> TerrainDataError { TerrainDataError("制御点の整数列が不正です") }

    private struct ByteReader {
        let bytes: [UInt8]
        var pos: Int

        init(_ bytes: [UInt8], _ pos: Int) {
            self.bytes = bytes
            self.pos = pos
        }

        var atEnd: Bool { pos == bytes.count }

        mutating func byte() throws -> UInt8 {
            guard pos < bytes.count else { throw TerrainData.fail() }
            defer { pos += 1 }
            return bytes[pos]
        }

        mutating func take(_ n: Int) throws -> [UInt8] {
            guard n >= 0, n <= bytes.count - pos else { throw TerrainData.fail() }
            defer { pos += n }
            return Array(bytes[pos..<(pos + n)])
        }

        mutating func u32() throws -> UInt32 {
            var v: UInt32 = 0
            for i in 0..<4 {
                let b = try byte()
                v |= UInt32(b) << UInt32(8 * i)
            }
            return v
        }

        mutating func i32() throws -> Int32 { Int32(bitPattern: try u32()) }

        /// 符号なし LEB128(最大 10 バイト)。64 bit を超えるものは拒否する。
        mutating func leb128() throws -> UInt64 {
            var value: UInt64 = 0
            for i in 0..<10 {
                let b = try byte()
                if i == 9 && b > 1 { throw TerrainData.fail() }
                value |= UInt64(b & 0x7F) << UInt64(i * 7)
                if b < 0x80 { return value }
            }
            throw TerrainData.fail()
        }
    }

    /// バイト内も整数内も最下位ビットから読む。
    private struct BitReader {
        let bytes: [UInt8]
        let limit: Int
        var bit = 0

        init(_ bytes: [UInt8], limit: Int) {
            self.bytes = bytes
            self.limit = limit
        }

        mutating func read(_ width: Int) throws -> UInt64 {
            guard bit + width <= limit else { throw TerrainData.fail() }
            var value: UInt64 = 0
            var shift = 0
            var left = width
            while left > 0 {
                let offset = bit & 7
                let n = min(left, 8 - offset)
                let b = UInt64(bytes[bit >> 3] >> UInt8(offset)) & ((1 << UInt64(n)) - 1)
                value |= b << UInt64(shift)
                bit += n
                shift += n
                left -= n
            }
            return value
        }

        /// 1 が出るまでの 0 の数。
        mutating func unary() throws -> UInt64 {
            var zeros: UInt64 = 0
            while true {
                guard bit < limit else { throw TerrainData.fail() }
                let one = (bytes[bit >> 3] >> UInt8(bit & 7)) & 1 == 1
                bit += 1
                if one { return zeros }
                zeros += 1
            }
        }
    }
}

/// 地形のレベル(terrain_levels の 1 行)。`levelKey` は SQLite の中のキー、`z` はタイルのズーム。
/// 許容誤差は元の DEM に対する上下の幅(m)。
public struct TerrainLevel: Equatable, Sendable {
    public let levelKey: Int
    public let z: Int
    public let errorUpMetres: Double
    public let errorDownMetres: Double
    public let slopeMode: TerrainSlopeMode

    public init(levelKey: Int, z: Int, errorUpMetres: Double, errorDownMetres: Double, slopeMode: TerrainSlopeMode = .sibson) {
        self.levelKey = levelKey
        self.z = z
        self.errorUpMetres = errorUpMetres
        self.errorDownMetres = errorDownMetres
        self.slopeMode = slopeMode
    }
}

/// 制御点から標高を戻す方法(terrain_levels.settings_json の slopeMode)。
public enum TerrainSlopeMode: Sendable, CaseIterable {
    /// Sibson の自然近傍補間そのもの(slopeMode が無いとき)。
    case sibson
    /// 各点の勾配を使って滑らかにする `local-hermite-v1`。
    case localHermite
}

/// 地形タイルの本文(NQZ1・NDZ1)の Zstandard を展開する。zstd の展開部分の C ソース(CZstd)を使う。
enum TerrainZstd {
    /// フレームがちょうど 1 つで、展開後の長さが `length` のときだけ中身を返す。ほかはエラーにする。
    static func decompress(_ frame: [UInt8], length: Int) throws -> [UInt8] {
        let frameSize = frame.withUnsafeBytes { ZSTD_findFrameCompressedSize($0.baseAddress, $0.count) }
        guard ZSTD_isError(frameSize) == 0, frameSize == frame.count else {
            throw TerrainDataError("Zstandard のフレームが 1 つではありません")
        }
        var out = [UInt8](repeating: 0, count: length)
        let written = out.withUnsafeMutableBytes { dst in
            frame.withUnsafeBytes { src in ZSTD_decompress(dst.baseAddress, dst.count, src.baseAddress, src.count) }
        }
        guard ZSTD_isError(written) == 0 else { throw TerrainDataError("Zstandard の本文を展開できません") }
        guard written == length else { throw TerrainDataError("Zstandard を展開した長さが合いません") }
        return out
    }
}

/// 地形のタイルの位置。
public struct TerrainTileKey: Hashable, Sendable, CustomStringConvertible {
    public let z: Int
    public let x: Int
    public let y: Int

    public init(z: Int, x: Int, y: Int) {
        self.z = z
        self.x = x
        self.y = y
    }

    public var description: String { "\(z)/\(x)/\(y)" }
}

/// 地形タイル 1 枚の見出し(`TerrainData.parseTile` で読む)。
public struct TerrainControlTile: Sendable {
    public let key: TerrainTileKey
    public let originX: Int32
    public let originY: Int32
    public let count: Int
    /// 差分のもとになる親タイル。並び順が親の番号(slot)。
    public let parents: [TerrainTileKey]
    public let pointHash: [UInt8]
    public let controls: [UInt8]
}

/// 地形データが壊れている、または読めない形式だった。
public struct TerrainDataError: Error, CustomStringConvertible {
    public let message: String

    public init(_ message: String) { self.message = message }

    public var description: String { message }
}

/// タイルの BLOB を読む `load` から、親をたどって制御点を戻す。戻した点は `cacheTiles` 枚まで覚えておく。
/// `load` はタイルが無ければ nil を返す。
public final class TerrainControlStore {
    private let cacheTiles: Int
    private let load: (TerrainTileKey) throws -> Data?
    private var cache: [TerrainTileKey: [Int32]] = [:]
    private var order: [TerrainTileKey] = []
    private let lock = NSLock()

    public init(cacheTiles: Int = 64, load: @escaping (TerrainTileKey) throws -> Data?) {
        self.cacheTiles = cacheTiles
        self.load = load
    }

    /// `key` の制御点。タイルが無ければ nil。
    public func points(_ key: TerrainTileKey) throws -> [Int32]? {
        lock.lock()
        defer { lock.unlock() }
        if let cached = cache[key] { return cached }
        var tiles: [TerrainTileKey: TerrainControlTile] = [:]
        var deps = Set<TerrainTileKey>()
        guard try collect(key, depth: 0, tiles: &tiles, deps: &deps) else { return nil }
        return try restore(key, tiles)
    }

    /// 依存するタイルを読み、深さと数の上限を確かめる。見つからない親があればエラーにする。
    private func collect(
        _ key: TerrainTileKey, depth: Int,
        tiles: inout [TerrainTileKey: TerrainControlTile], deps: inout Set<TerrainTileKey>
    ) throws -> Bool {
        guard depth <= TerrainData.maxParentDepth else { throw TerrainDataError("地形タイル \(key) の親をたどる深さが上限を超えます") }
        deps.insert(key)
        guard deps.count <= TerrainData.maxDependencies else { throw TerrainDataError("地形タイル \(key) の依存するタイルが多すぎます") }
        let tile: TerrainControlTile
        if let known = tiles[key] {
            tile = known
        } else {
            guard let data = try load(key) else { return false }
            tile = try TerrainData.parseTile(key, data)
            tiles[key] = tile
        }
        for parent in tile.parents {
            guard try collect(parent, depth: depth + 1, tiles: &tiles, deps: &deps) else {
                throw TerrainDataError("地形タイル \(key) の親 \(parent) がありません")
            }
        }
        return true
    }

    private func restore(_ key: TerrainTileKey, _ tiles: [TerrainTileKey: TerrainControlTile]) throws -> [Int32] {
        if let cached = cache[key] { return cached }
        guard let tile = tiles[key] else { throw TerrainDataError("地形タイル \(key) がありません") }
        let parents = try tile.parents.map { try restore($0, tiles) }
        let points = try TerrainData.decodePoints(tile, parents: parents)
        cache[key] = points
        order.append(key)
        if order.count > cacheTiles { cache[order.removeFirst()] = nil }
        return points
    }
}

/// 制御点から標高を戻す。`slopeMode` が `.sibson` なら Sibson 補間(自然近傍補間)、
/// `.localHermite` なら、それを各点の勾配で滑らかにした `local-hermite-v1`。
///
/// Sibson 補間は、点を加えたときにできる新しい Voronoi 領域が、元の各点の領域から奪う面積の割合を重みにして
/// 標高を平均する。新しい領域は、近い点から順に半平面で切って作る。領域の頂点までの最大距離を R とすると、
/// 2R より遠い点は領域にも重みにも影響しないので、2R までの点を集めた時点で正確な値になる。
///
/// `local-hermite-v1` は、重み w_i・点 p_i・標高 z_i・勾配 g_i・距離 r_i から、H0=Σw_i z_i、D=Σw_i/r_i、
/// α=(Σw_i r_i)/D、β=Σw_i r_i²、T=Σ(w_i/r_i)(z_i+g_i·(q−p_i)) として (αH0+βT/D)/(α+β) を返す。
/// 勾配は、その点の Voronoi 領域と辺を共有する点(Delaunay の隣)から、距離の二乗の逆数を重みにした
/// 最小二乗法で求める。山頂・窪地(隣がすべて高い・低い)では 0。長さ 0 の辺(同じ円の上の 4 点の対角)は使わない。
/// Android 版の core の TerrainSurface と同じ処理。
public final class TerrainSurface {
    private let slopeMode: TerrainSlopeMode
    private let xs: [Double]
    private let ys: [Double]
    private let zs: [Double]
    private let minX: Double
    private let minY: Double
    private let maxX: Double
    private let maxY: Double
    private let cell: Double
    private let columns: Int
    private let rows: Int
    private let cellStart: [Int]
    private let cellPoints: [Int]
    /// 点ごとの勾配(x・y の順)。求めていない点は NaN。
    private var gradients: [Double]

    public init(points: [Int32], slopeMode: TerrainSlopeMode = .sibson) throws {
        let count = points.count / 3
        guard count >= 3, points.count % 3 == 0 else { throw TerrainDataError("制御点が少なすぎます") }
        let xs = (0..<count).map { Double(points[$0 * 3]) / TerrainData.xyUnitsPerMetre }
        let ys = (0..<count).map { Double(points[$0 * 3 + 1]) / TerrainData.xyUnitsPerMetre }
        let minX = xs.min()!
        let minY = ys.min()!
        let maxX = xs.max()!
        let maxY = ys.max()!
        let area = max((maxX - minX) * (maxY - minY), 1)
        let cell = max((area / Double(count)).squareRoot() * 2, 1)
        let columns = Int((maxX - minX) / cell) + 1
        let rows = Int((maxY - minY) / cell) + 1
        var counts = [Int](repeating: 0, count: columns * rows + 1)
        var cellOf = [Int](repeating: 0, count: count)
        for i in 0..<count {
            let c = min(max(Int((xs[i] - minX) / cell), 0), columns - 1)
            let r = min(max(Int((ys[i] - minY) / cell), 0), rows - 1)
            cellOf[i] = r * columns + c
            counts[cellOf[i] + 1] += 1
        }
        for i in 1..<counts.count { counts[i] += counts[i - 1] }
        var next = counts
        var sorted = [Int](repeating: 0, count: count)
        for i in 0..<count {
            sorted[next[cellOf[i]]] = i
            next[cellOf[i]] += 1
        }
        self.xs = xs
        self.ys = ys
        zs = (0..<count).map { Double(points[$0 * 3 + 2]) / TerrainData.zUnitsPerMetre }
        self.minX = minX
        self.minY = minY
        self.maxX = maxX
        self.maxY = maxY
        self.cell = cell
        self.columns = columns
        self.rows = rows
        cellStart = counts
        cellPoints = sorted
        self.slopeMode = slopeMode
        gradients = [Double](repeating: .nan, count: count * 2)
    }

    /// 地形の座標(`TerrainData.worldX` / `worldY`、m)での標高(m)。点の外側なら nil。
    public func elevationAt(x: Double, y: Double) -> Double? {
        guard x >= minX, x <= maxX, y >= minY, y <= maxY else { return nil }
        var radius = cell * 1.5
        let maxRadius = abs(maxX - minX) + abs(maxY - minY) + cell
        while true {
            let near = nearPoints(x, y, radius)
            for i in near where xs[i] == x && ys[i] == y { return zs[i] }
            // 新しい点の Voronoi 領域。最初は十分大きな正方形にしておく。全部の点を見ても閉じないときは、
            // 外周がほぼ一直線で領域が遠くまで伸びている場合があるので、外枠を十分に遠くして確かめる。
            let box = radius > maxRadius ? maxRadius * 1e6 : radius * 4
            var poly = Self.square(box)
            for i in near {
                let px = xs[i] - x
                let py = ys[i] - y
                poly = Self.clip(poly, px, py, (px * px + py * py) / 2)
            }
            let reach = Self.reach(poly)
            let touchesBox = reach >= box * 0.999
            let basis: [(Int, Double)]
            if !touchesBox && reach * 2 <= radius {
                basis = weights(x, y, poly, naturalNeighbours(x, y, poly, near.filter { dist($0, x, y) <= reach * 2 + 1e-9 }))
            } else if radius > maxRadius {
                if touchesBox { return nil }
                basis = weights(x, y, poly, naturalNeighbours(x, y, poly, near))
            } else {
                radius *= 2
                continue
            }
            guard !basis.isEmpty else { return nil }
            switch slopeMode {
            case .sibson: return basis.reduce(0) { $0 + $1.1 * zs[$1.0] }
            case .localHermite: return hermite(x, y, basis)
            }
        }
    }

    /// 自然近傍の判定の誤差の余裕(垂直二等分線の式の値に対する比)。
    private static let neighbourTolerance = 1e-7

    /// `near` のうち、新しい点の Voronoi 領域 `cellPoly` の辺を作る点(自然近傍)。領域の頂点が垂直二等分線の上にある点を残す。
    /// 新しい領域の中で最も近い元の点は自然近傍のどれかなので、重みは自然近傍だけで求めても変わらない。
    /// 余分に残しても重みが 0 になるだけなので、判定は誤差に余裕を持たせる。
    private func naturalNeighbours(_ x: Double, _ y: Double, _ cellPoly: [(Double, Double)], _ near: [Int]) -> [Int] {
        near.filter { i in
            let px = xs[i] - x
            let py = ys[i] - y
            let c = (px * px + py * py) / 2
            let tolerance = Self.neighbourTolerance * (c + 1)
            return cellPoly.contains { abs(px * $0.0 + py * $0.1 - c) <= tolerance }
        }
    }

    private func dist(_ i: Int, _ x: Double, _ y: Double) -> Double {
        ((xs[i] - x) * (xs[i] - x) + (ys[i] - y) * (ys[i] - y)).squareRoot()
    }

    /// Sibson の重み(合計 1)。重みが 0 の点は入れない。
    private func weights(_ x: Double, _ y: Double, _ cellPoly: [(Double, Double)], _ near: [Int]) -> [(Int, Double)] {
        var total = 0.0
        var areas: [(Int, Double)] = []
        for v in near {
            let vx = xs[v] - x
            let vy = ys[v] - y
            var poly = cellPoly
            for u in near where u != v && !poly.isEmpty {
                let ux = xs[u] - x
                let uy = ys[u] - y
                // v の方が u より近い側だけを残す。
                poly = Self.clip(poly, ux - vx, uy - vy, (ux * ux + uy * uy - vx * vx - vy * vy) / 2)
            }
            let area = Self.area(poly)
            if area > 0 {
                total += area
                areas.append((v, area))
            }
        }
        return total > 0 ? areas.map { ($0.0, $0.1 / total) } : []
    }

    /// `local-hermite-v1` の標高。計算の誤差を抑えるため、最初の点の標高を引いてから足し合わせる。
    private func hermite(_ x: Double, _ y: Double, _ basis: [(Int, Double)]) -> Double? {
        let base = zs[basis[0].0]
        var original = 0.0
        var tangent = 0.0
        var den = 0.0
        var alpha = 0.0
        var beta = 0.0
        for (i, w) in basis {
            let dx = xs[i] - x
            let dy = ys[i] - y
            let r2 = dx * dx + dy * dy
            if r2 < 1e-16 { return zs[i] }
            let r = r2.squareRoot()
            let inverse = w / r
            gradient(i)
            original += w * (zs[i] - base)
            den += inverse
            tangent += inverse * (zs[i] - base - gradients[i * 2] * dx - gradients[i * 2 + 1] * dy)
            alpha += w * r
            beta += w * r2
        }
        guard den > 0 else { return nil }
        alpha /= den
        let h = base + (alpha * original + beta * tangent / den) / (alpha + beta)
        return h.isFinite ? h : nil
    }

    /// 点 `i` の勾配を求めて `gradients` に入れる。
    private func gradient(_ i: Int) {
        guard gradients[i * 2].isNaN else { return }
        var xx = 0.0, xy = 0.0, yy = 0.0, xz = 0.0, yz = 0.0
        var positive = false
        var negative = false
        for j in neighbours(i) {
            let x = xs[j] - xs[i]
            let y = ys[j] - ys[i]
            let z = zs[j] - zs[i]
            let w = 1 / (x * x + y * y)
            xx += w * x * x
            xy += w * x * y
            yy += w * y * y
            xz += w * x * z
            yz += w * y * z
            positive = positive || z > 1e-8
            negative = negative || z < -1e-8
        }
        var gx = 0.0
        var gy = 0.0
        // 山頂・窪地には傾きを与えない(尖らせない)。ほかは正規化した 2×2 の最小二乗。
        if positive && negative {
            let ridge = (xx + yy) * 1e-12
            xx += ridge
            yy += ridge
            let d = xx * yy - xy * xy
            if d > 1e-20 {
                gx = (yy * xz - xy * yz) / d
                gy = (xx * yz - xy * xz) / d
            }
        }
        gradients[i * 2] = gx
        gradients[i * 2 + 1] = gy
    }

    /// 点 `i` の Voronoi 領域と、長さのある辺を共有する点(Delaunay の隣)。
    private func neighbours(_ i: Int) -> [Int] {
        let px = xs[i]
        let py = ys[i]
        var radius = cell * 1.5
        let maxRadius = abs(maxX - minX) + abs(maxY - minY) + cell
        while true {
            let near = nearPoints(px, py, radius).filter { $0 != i && (xs[$0] != px || ys[$0] != py) }
            let (poly, sites) = cellOf(px, py, near, radius * 4)
            let reach = Self.reach(poly)
            // 領域が閉じていて、2R までの点を見たら決まる。
            if reach < radius * 4 * 0.999 && reach * 2 <= radius { return edgeSites(poly, sites, px, py) }
            if radius > maxRadius {
                // 外周の点は領域が閉じない。並びがほぼ一直線の外周では、隣との辺がはるか遠くにあるので、
                // 全部の点を見たうえで、外枠を十分に遠くして辺を拾う。
                let (far, farSites) = cellOf(px, py, near, maxRadius * 1e6)
                return edgeSites(far, farSites, px, py)
            }
            radius *= 2
        }
    }

    /// 点 (px, py) の Voronoi 領域を、一辺 2×`half` の正方形から `near` の各点との垂直二等分線で切って作る。
    /// 頂点(px, py を原点とする座標)と、その頂点から出る辺を作った点(外枠は -1)を返す。
    private func cellOf(_ px: Double, _ py: Double, _ near: [Int], _ half: Double) -> ([(Double, Double)], [Int]) {
        var poly = Self.square(half)
        var sites = [-1, -1, -1, -1]
        for j in near {
            let dx = xs[j] - px
            let dy = ys[j] - py
            let c = (dx * dx + dy * dy) / 2
            var nextPoly: [(Double, Double)] = []
            var nextSites: [Int] = []
            nextPoly.reserveCapacity(poly.count + 1)
            nextSites.reserveCapacity(poly.count + 1)
            for k in poly.indices {
                let s = poly[k]
                let e = poly[(k + 1) % poly.count]
                let ds = dx * s.0 + dy * s.1 - c
                let de = dx * e.0 + dy * e.1 - c
                if ds <= 0 {
                    nextPoly.append(s)
                    nextSites.append(sites[k])
                }
                if (ds <= 0) != (de <= 0) {
                    let t = ds / (ds - de)
                    nextPoly.append((s.0 + t * (e.0 - s.0), s.1 + t * (e.1 - s.1)))
                    // 外へ出るところからは切った線(点 j との二等分線)、入るところからは元の辺が続く。
                    nextSites.append(ds <= 0 ? j : sites[k])
                }
            }
            poly = nextPoly
            sites = nextSites
        }
        return (poly, sites)
    }

    /// 領域の辺のうち、長さのあるものを作った点。長さ 0 の辺(同じ円の上の 4 点の対角)と外枠は除く。
    private func edgeSites(_ poly: [(Double, Double)], _ sites: [Int], _ px: Double, _ py: Double) -> [Int] {
        var out: [Int] = []
        for k in poly.indices {
            let j = sites[k]
            guard j >= 0 else { continue }
            let a = poly[k]
            let b = poly[(k + 1) % poly.count]
            let r2 = (xs[j] - px) * (xs[j] - px) + (ys[j] - py) * (ys[j] - py)
            let ex = b.0 - a.0
            let ey = b.1 - a.1
            if ex * ex + ey * ey > 1e-14 * max(r2, 1), !out.contains(j) { out.append(j) }
        }
        return out
    }

    private func nearPoints(_ x: Double, _ y: Double, _ radius: Double) -> [Int] {
        let c0 = min(max(Int((x - radius - minX) / cell), 0), columns - 1)
        let c1 = min(max(Int((x + radius - minX) / cell), 0), columns - 1)
        let r0 = min(max(Int((y - radius - minY) / cell), 0), rows - 1)
        let r1 = min(max(Int((y + radius - minY) / cell), 0), rows - 1)
        var out: [(Int, Double)] = []
        for r in r0...r1 {
            for c in c0...c1 {
                let index = r * columns + c
                for k in cellStart[index]..<cellStart[index + 1] {
                    let i = cellPoints[k]
                    let d = dist(i, x, y)
                    if d <= radius { out.append((i, d)) }
                }
            }
        }
        return out.sorted { $0.1 < $1.1 }.map { $0.0 }
    }

    private static func square(_ half: Double) -> [(Double, Double)] {
        [(-half, -half), (half, -half), (half, half), (-half, half)]
    }

    /// 原点から多角形の頂点までの最大距離。
    private static func reach(_ poly: [(Double, Double)]) -> Double {
        poly.map { ($0.0 * $0.0 + $0.1 * $0.1).squareRoot() }.max() ?? 0
    }

    /// a·p ≦ c の側を残す(Sutherland–Hodgman)。
    private static func clip(_ poly: [(Double, Double)], _ a: Double, _ b: Double, _ c: Double) -> [(Double, Double)] {
        guard var s = poly.last else { return poly }
        var out: [(Double, Double)] = []
        out.reserveCapacity(poly.count + 1)
        var ds = a * s.0 + b * s.1 - c
        for e in poly {
            let de = a * e.0 + b * e.1 - c
            if (ds <= 0) != (de <= 0) {
                let t = ds / (ds - de)
                out.append((s.0 + t * (e.0 - s.0), s.1 + t * (e.1 - s.1)))
            }
            if de <= 0 { out.append(e) }
            s = e
            ds = de
        }
        return out
    }

    private static func area(_ poly: [(Double, Double)]) -> Double {
        var a = 0.0
        for i in poly.indices {
            let p = poly[i]
            let q = poly[(i + 1) % poly.count]
            a += p.0 * q.1 - q.0 * p.1
        }
        return abs(a) / 2
    }
}

/// 1 つのレベルの地形タイルから、緯度経度の標高を出す。タイルごとの補間の準備は `cacheTiles` 枚まで覚えておく。
/// 標高の戻し方はレベルの `TerrainLevel.slopeMode` に従う。
public final class TerrainElevation {
    private let store: TerrainControlStore
    private let level: TerrainLevel
    private var z: Int { level.z }
    private let cacheTiles: Int
    private var surfaces: [TerrainTileKey: TerrainSurface?] = [:]
    private var order: [TerrainTileKey] = []
    private let lock = NSLock()

    public init(store: TerrainControlStore, level: TerrainLevel, cacheTiles: Int = 16) {
        self.store = store
        self.level = level
        self.cacheTiles = cacheTiles
    }

    /// 緯度経度の標高(m)。タイルが無い・点の外側なら nil。
    public func elevationM(lat: Double, lon: Double) throws -> Double? {
        lock.lock()
        defer { lock.unlock() }
        let key = TerrainData.tileOf(z: z, lat: lat, lon: lon)
        let surface: TerrainSurface?
        if let known = surfaces[key] {
            surface = known
        } else {
            surface = try store.points(key).map { try TerrainSurface(points: $0, slopeMode: level.slopeMode) }
            surfaces[key] = .some(surface)
            order.append(key)
            if order.count > cacheTiles { surfaces[order.removeFirst()] = nil }
        }
        return surface?.elevationAt(x: TerrainData.worldX(lon: lon), y: TerrainData.worldY(lat: lat))
    }
}
