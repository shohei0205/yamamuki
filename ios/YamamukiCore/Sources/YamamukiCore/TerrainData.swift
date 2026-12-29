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
        tileAt(z: z, x: worldX(lon: lon), y: worldY(lat: lat))
    }

    fileprivate static func tileAt(z: Int, x: Double, y: Double) -> TerrainTileKey {
        let side = worldWidthMetres / Double(1 << z)
        let n = (1 << z) - 1
        return TerrainTileKey(
            z: z,
            x: min(max(Int(x / side), 0), n),
            y: min(max(Int(y / side), 0), n)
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
            if width == 0 { return 0 }
            // 小さい値が続くときは最大 3 バイトをまとめて読む。末尾や長い値は下で必要な分だけ読む。
            let start = bit >> 3
            let offsetBits = bit & 7
            if width <= 17 && start + 2 < bytes.count {
                let word = UInt32(bytes[start]) | (UInt32(bytes[start + 1]) << 8) | (UInt32(bytes[start + 2]) << 16)
                bit += width
                return UInt64((word >> offsetBits) & ((UInt32(1) << width) - 1))
            }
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
                let offset = bit & 7
                let value = bytes[bit >> 3] >> offset
                let count = value == 0 ? 8 - offset : value.trailingZeroBitCount
                bit += count
                zeros += UInt64(count)
                if value != 0 {
                    guard bit < limit else { throw TerrainData.fail() }
                    bit += 1
                    return zeros
                }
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
    private struct Cached {
        let points: [Int32]
        let parents: [TerrainTileKey]
    }
    private var cache: [TerrainTileKey: Cached] = [:]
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
        if let cached = cache[key] {
            touchRecent(key, in: &order)
            return cached.points
        }
        var tiles: [TerrainTileKey: TerrainControlTile] = [:]
        // 復元中に別の親がキャッシュから押し出されても、今回使う制御点は残しておく。
        var ready: [TerrainTileKey: [Int32]] = [:]
        var deps = Set<TerrainTileKey>()
        guard try collect(key, depth: 0, tiles: &tiles, ready: &ready, deps: &deps) else { return nil }
        return try restore(key, tiles, &ready)
    }

    /// 依存するタイルを読み、深さと数の上限を確かめる。見つからない親があればエラーにする。
    private func collect(
        _ key: TerrainTileKey, depth: Int,
        tiles: inout [TerrainTileKey: TerrainControlTile], ready: inout [TerrainTileKey: [Int32]], deps: inout Set<TerrainTileKey>
    ) throws -> Bool {
        guard depth <= TerrainData.maxParentDepth else { throw TerrainDataError("地形タイル \(key) の親をたどる深さが上限を超えます") }
        deps.insert(key)
        guard deps.count <= TerrainData.maxDependencies else { throw TerrainDataError("地形タイル \(key) の依存するタイルが多すぎます") }
        // 復元済みの親についても依存関係をたどり、深さと枚数の制限を確かめる。
        let parents: [TerrainTileKey]
        if let cached = cache[key] {
            touchRecent(key, in: &order)
            ready[key] = cached.points
            parents = cached.parents
        } else if let known = tiles[key] {
            parents = known.parents
        } else {
            guard let data = try load(key) else { return false }
            let tile = try TerrainData.parseTile(key, data)
            tiles[key] = tile
            parents = tile.parents
        }
        for parent in parents {
            guard try collect(parent, depth: depth + 1, tiles: &tiles, ready: &ready, deps: &deps) else {
                throw TerrainDataError("地形タイル \(key) の親 \(parent) がありません")
            }
        }
        return true
    }

    private func restore(
        _ key: TerrainTileKey, _ tiles: [TerrainTileKey: TerrainControlTile], _ ready: inout [TerrainTileKey: [Int32]]
    ) throws -> [Int32] {
        if let points = ready[key] { return points }
        guard let tile = tiles[key] else { throw TerrainDataError("地形タイル \(key) がありません") }
        let parents = try tile.parents.map { try restore($0, tiles, &ready) }
        let points = try TerrainData.decodePoints(tile, parents: parents)
        ready[key] = points
        cache[key] = Cached(points: points, parents: tile.parents)
        order.append(key)
        if order.count > cacheTiles { cache[order.removeFirst()] = nil }
        return points
    }
}

/// 制御点から標高を戻す。`slopeMode` が `.sibson` なら Sibson 補間(自然近傍補間)、
/// `.localHermite` なら、それを各点の勾配で滑らかにした `local-hermite-v1`。
///
/// 最初に点の Delaunay 三角形分割(`TerrainDelaunay`)と各三角形の外接円を作っておき、1 か所の標高は次の手順で出す
/// (yamamuki-data の参照実装と同じ面積を、外心から直接求める)。
/// 1. 照会点を含む三角形を、隣の三角形へ歩いて探す。凸包の外なら nil、凸包の辺の上なら辺の両端の線形補間。
/// 2. 外接円が照会点を含む三角形をつながりでたどり、その頂点を自然近傍とする。
/// 3. 元の三角形と照会点を加えたあとの三角形の外心から、各頂点の Voronoi 領域が減る面積を求める。
/// 4. 各面積を合計で割って重み(Sibson 座標)にする。面積が不安定な場合は、垂直二等分線で多角形を切って求め直す。
///
/// `local-hermite-v1` は、重み w_i・点 p_i・標高 z_i・勾配 g_i・距離 r_i から、H0=Σw_i z_i、D=Σw_i/r_i、
/// α=(Σw_i r_i)/D、β=Σw_i r_i²、T=Σ(w_i/r_i)(z_i+g_i·(q−p_i)) として (αH0+βT/D)/(α+β) を返す。
/// 勾配は、Delaunay の隣から、距離の二乗の逆数を重みにした最小二乗法で求める。山頂・窪地(隣がすべて高い・低い)では 0。
/// Voronoi 領域の辺の長さが 0 の隣(同じ円の上の 4 点の対角)は使わない。
///
/// 作業領域を使い回すので、1 つの `TerrainSurface` を同時に複数のスレッドから使わない。ほかのスレッドでは
/// 同じ `TerrainMesh`(点から作る準備)から別の `TerrainSurface` を作る(`TerrainSurfaceCache`)。
/// Android 版の core の TerrainSurface と同じ処理。
public final class TerrainSurface {
    private let mesh: TerrainMesh
    private let slopeMode: TerrainSlopeMode
    private let count: Int
    private let originX: Double
    private let originY: Double
    private let xs: [Double]
    private let ys: [Double]
    private let zs: [Double]
    private let spanX: Double
    private let spanY: Double
    private let triangles: [Int]
    private let halfedges: [Int]
    private let faces: Int
    private let circleX: [Double]
    private let circleY: [Double]
    private let circleR2: [Double]
    private let neighbourStart: [Int]
    private let neighbourList: [Int]
    private let neighbourStable: [Bool]
    private let gradients: [Double]

    // 作業領域
    private var hint = 0
    private var stamp = 0
    private var seenFace: [Int]
    private var seenVertex: [Int]
    private var stack: [Int] = []
    private var cavity: [Int] = []
    private var areas: [Double]
    private var vertices: [Int] = []
    private var basisIds: [Int] = []
    private var basisWeights: [Double] = []
    private var bary = (0.0, 0.0, 0.0)
    private var cell = Polygon()
    private var poly = Polygon()
    private var temporary = Polygon()

    init(mesh: TerrainMesh) {
        self.mesh = mesh
        slopeMode = mesh.slopeMode
        count = mesh.count
        originX = mesh.originX
        originY = mesh.originY
        xs = mesh.xs
        ys = mesh.ys
        zs = mesh.zs
        spanX = mesh.spanX
        spanY = mesh.spanY
        triangles = mesh.triangles
        halfedges = mesh.halfedges
        faces = mesh.faces
        circleX = mesh.circleX
        circleY = mesh.circleY
        circleR2 = mesh.circleR2
        neighbourStart = mesh.neighbourStart
        neighbourList = mesh.neighbourList
        neighbourStable = mesh.neighbourStable
        gradients = mesh.gradients
        areas = [Double](repeating: 0, count: mesh.count)
        seenFace = [Int](repeating: 0, count: mesh.faces)
        seenVertex = [Int](repeating: 0, count: mesh.count)
    }

    public convenience init(points: [Int32], slopeMode: TerrainSlopeMode = .sibson) throws {
        self.init(mesh: try TerrainMesh(points: points, slopeMode: slopeMode))
    }

    /// 地形の座標(`TerrainData.worldX` / `worldY`、m)での標高(m)。点の外側なら nil。
    public func elevationAt(x: Double, y: Double) -> Double? {
        let qx = x - originX
        let qy = y - originY
        guard qx >= 0, qx <= spanX, qy >= 0, qy <= spanY, faces > 0 else { return nil }
        guard naturalCoordinates(qx, qy) else { return nil }
        if basisIds.count == 1 && basisWeights[0] == Self.exact { return zs[basisIds[0]] }
        switch slopeMode {
        case .sibson:
            var value = 0.0
            for k in 0..<basisIds.count { value += basisWeights[k] * zs[basisIds[k]] }
            return value
        case .localHermite:
            return hermite(qx, qy)
        }
    }

    /// 照会点 (qx, qy) の Sibson 座標を `basisIds`・`basisWeights` に入れる。凸包の外なら false。
    /// 制御点そのものなら、その点だけを重み `exact` で入れる。
    private func naturalCoordinates(_ qx: Double, _ qy: Double) -> Bool {
        basisIds.removeAll(keepingCapacity: true)
        basisWeights.removeAll(keepingCapacity: true)
        let start = locate(qx, qy)
        guard start >= 0 else { return false }
        // 凸包の辺の上では、Sibson 座標は辺の線形座標になる。
        let weights = [bary.0, bary.1, bary.2]
        for k in 0..<3 where abs(weights[k]) < 1e-11 && halfedges[start * 3 + (k + 1) % 3] == -1 {
            for j in 0..<3 {
                basisIds.append(triangles[start * 3 + j])
                basisWeights.append(weights[j])
            }
            return true
        }

        // 外接円が照会点を含む三角形(点を加えたときに消える三角形)をたどり、その頂点を集める。
        if stamp == Int.max {
            for i in 0..<seenFace.count { seenFace[i] = 0 }
            for i in 0..<seenVertex.count { seenVertex[i] = 0 }
            stamp = 0
        }
        stamp += 1
        vertices.removeAll(keepingCapacity: true)
        stack.removeAll(keepingCapacity: true)
        cavity.removeAll(keepingCapacity: true)
        stack.append(start)
        while let f = stack.popLast() {
            if abs(seenFace[f]) == stamp { continue }
            // 調べたが残る三角形は負、消える三角形は正の印にする。
            seenFace[f] = -stamp
            if f != start {
                let dx = circleX[f] - qx
                let dy = circleY[f] - qy
                if dx * dx + dy * dy > circleR2[f] * (1 + 1e-12) { continue }
            }
            seenFace[f] = stamp
            cavity.append(f)
            for e in (f * 3)..<(f * 3 + 3) {
                let v = triangles[e]
                if seenVertex[v] != stamp {
                    seenVertex[v] = stamp
                    areas[v] = 0
                    vertices.append(v)
                }
                let h = halfedges[e]
                if h != -1 { stack.append(h / 3) }
            }
        }
        for v in vertices {
            let dx = xs[v] - qx
            let dy = ys[v] - qy
            if dx * dx + dy * dy < 1e-18 {
                basisIds.append(v)
                basisWeights.append(Self.exact)
                return true
            }
        }

        if areaWeights(qx, qy) { return true }

        // 退化した三角形や丸め誤差で面積が不安定なときは、従来どおり多角形を切る。
        // 照会点の新しい Voronoi 領域。閉じるまで外枠を広げる。
        var bound = 128000.0
        var closed = false
        for _ in 0..<40 {
            cell.setSquare(bound)
            for v in vertices {
                let dx = xs[v] - qx
                let dy = ys[v] - qy
                cell = clip(cell, dx, dy, (dx * dx + dy * dy) * 0.5)
            }
            if cell.inside(bound * 0.999999) {
                closed = true
                break
            }
            bound *= 2
        }
        guard closed, cell.size > 0 else { return false }

        // 自然近傍ごとに、新しい領域のうち元の点の領域に入る部分の面積。
        var total = 0.0
        for v in vertices {
            let vx = xs[v] - qx
            let vy = ys[v] - qy
            poly.copy(from: cell)
            for m in neighbourStart[v]..<neighbourStart[v + 1] {
                let u = neighbourList[m]
                let ux = xs[u] - qx
                let uy = ys[u] - qy
                poly = clip(poly, ux - vx, uy - vy, (ux * ux + uy * uy - vx * vx - vy * vy) * 0.5)
                if poly.size == 0 { break }
            }
            let area = poly.area()
            if area > 0 {
                total += area
                basisIds.append(v)
                basisWeights.append(area)
            }
        }
        guard total > 1e-15 else {
            basisIds.removeAll(keepingCapacity: true)
            basisWeights.removeAll(keepingCapacity: true)
            return false
        }
        for k in 0..<basisWeights.count { basisWeights[k] /= total }
        return true
    }

    /// 消える三角形の外心を結ぶと、元の Voronoi 領域の辺になる。外周では照会点と辺の両端から
    /// 作る三角形の外心までを使う。各頂点と照会点の中点を基準に外積を足すと、切り取られる面積の
    /// 2 倍になる。新しくできる辺はこの中点を通るので足さなくてよい。三角形は時計回り。
    private func areaWeights(_ qx: Double, _ qy: Double) -> Bool {
        guard cavity.count + 2 == vertices.count else { return false }
        for f in cavity {
            guard circleR2[f].isFinite else { return false }
            let cx = circleX[f] - qx
            let cy = circleY[f] - qy
            for e in (f * 3)..<(f * 3 + 3) {
                let h = halfedges[e]
                let inner = h >= 0 && seenFace[h / 3] == stamp
                if inner && h < e { continue }
                let a = triangles[e]
                let b = triangles[e % 3 == 2 ? e - 2 : e + 1]
                let ax = xs[a] - qx
                let ay = ys[a] - qy
                let bx = xs[b] - qx
                let by = ys[b] - qy
                let dx: Double
                let dy: Double
                if inner {
                    dx = circleX[h / 3] - qx
                    dy = circleY[h / 3] - qy
                } else {
                    let aa = ax * ax + ay * ay
                    let bb = bx * bx + by * by
                    let det = 2 * (ax * by - ay * bx)
                    if det >= -1e-10 * max(aa, bb) { return false }
                    dx = (aa * by - bb * ay) / det
                    dy = (ax * bb - bx * aa) / det
                }
                areas[a] += (cx - ax * 0.5) * (dy - ay * 0.5) - (cy - ay * 0.5) * (dx - ax * 0.5)
                areas[b] -= (cx - bx * 0.5) * (dy - by * 0.5) - (cy - by * 0.5) * (dx - bx * 0.5)
            }
        }
        var total = 0.0
        for v in vertices {
            if areas[v] < 0 { return false }
            total += areas[v]
        }
        guard total.isFinite, total > 2e-15 else { return false }
        for v in vertices where areas[v] > 0 {
            basisIds.append(v)
            basisWeights.append(areas[v] / total)
        }
        return true
    }

    /// 照会点を含む三角形を、前回の三角形から隣へ歩いて探す。見つかれば番号を返し、重心座標を `bary` に入れる。
    /// 凸包の外なら -1。凸包は凸なので、凸包の辺の外側にあれば外。
    private func locate(_ qx: Double, _ qy: Double) -> Int {
        var t = min(max(hint, 0), faces - 1)
        for _ in 0..<faces {
            barycentric(t, qx, qy)
            let k = minIndex()
            if weight(k) >= -Self.walkTolerance {
                hint = t
                return t
            }
            let h = halfedges[t * 3 + (k + 1) % 3]
            if h == -1 { return -1 }
            t = h / 3
        }
        // 歩いて見つからないとき(通常は起きない)は全部の三角形を調べる。
        for f in 0..<faces {
            barycentric(f, qx, qy)
            if weight(minIndex()) >= -Self.walkTolerance {
                hint = f
                return f
            }
        }
        return -1
    }

    private func barycentric(_ t: Int, _ qx: Double, _ qy: Double) {
        let a = triangles[t * 3]
        let b = triangles[t * 3 + 1]
        let c = triangles[t * 3 + 2]
        let abx = xs[b] - xs[a]
        let aby = ys[b] - ys[a]
        let acx = xs[c] - xs[a]
        let acy = ys[c] - ys[a]
        let aqx = qx - xs[a]
        let aqy = qy - ys[a]
        let d = abx * acy - aby * acx
        let v = (aqx * acy - aqy * acx) / d
        let w = (abx * aqy - aby * aqx) / d
        bary = (1 - v - w, v, w)
    }

    private func weight(_ k: Int) -> Double {
        switch k {
        case 0: return bary.0
        case 1: return bary.1
        default: return bary.2
        }
    }

    private func minIndex() -> Int {
        bary.0 <= bary.1 ? (bary.0 <= bary.2 ? 0 : 2) : (bary.1 <= bary.2 ? 1 : 2)
    }

    /// `local-hermite-v1` の標高。計算の誤差を抑えるため、最初の点の標高を引いてから足し合わせる。
    private func hermite(_ qx: Double, _ qy: Double) -> Double? {
        let base = zs[basisIds[0]]
        var original = 0.0
        var tangent = 0.0
        var den = 0.0
        var alpha = 0.0
        var beta = 0.0
        for k in 0..<basisIds.count {
            let i = basisIds[k]
            let w = basisWeights[k]
            let dx = xs[i] - qx
            let dy = ys[i] - qy
            let r2 = dx * dx + dy * dy
            if r2 < 1e-16 { return zs[i] }
            let r = r2.squareRoot()
            let inverse = w / r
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

    /// `source` を a·p ≦ c の側に切った多角形を作業領域に書いて返す(Sutherland–Hodgman)。`source` は次の作業領域になる。
    private func clip(_ source: Polygon, _ a: Double, _ b: Double, _ c: Double) -> Polygon {
        let out = temporary
        out.size = 0
        let n = source.size
        if n > 0 {
            var sx = source.xs[n - 1]
            var sy = source.ys[n - 1]
            var ds = a * sx + b * sy - c
            for k in 0..<n {
                let ex = source.xs[k]
                let ey = source.ys[k]
                let de = a * ex + b * ey - c
                if (ds <= 0) != (de <= 0) {
                    let t = ds / (ds - de)
                    out.add(sx + t * (ex - sx), sy + t * (ey - sy))
                }
                if de <= 0 { out.add(ex, ey) }
                sx = ex
                sy = ey
                ds = de
            }
        }
        temporary = source
        return out
    }

    /// 作業用の多角形(頂点は照会点を原点にした座標)。
    private final class Polygon {
        var xs = [Double](repeating: 0, count: 16)
        var ys = [Double](repeating: 0, count: 16)
        var size = 0

        func add(_ x: Double, _ y: Double) {
            if size == xs.count {
                xs.append(contentsOf: [Double](repeating: 0, count: size))
                ys.append(contentsOf: [Double](repeating: 0, count: size))
            }
            xs[size] = x
            ys[size] = y
            size += 1
        }

        func setSquare(_ half: Double) {
            size = 0
            add(-half, -half)
            add(half, -half)
            add(half, half)
            add(-half, half)
        }

        func copy(from other: Polygon) {
            size = 0
            for k in 0..<other.size { add(other.xs[k], other.ys[k]) }
        }

        /// すべての頂点が、原点を中心にした一辺 2×`half` の正方形の内側か。
        func inside(_ half: Double) -> Bool {
            for k in 0..<size where abs(xs[k]) >= half || abs(ys[k]) >= half { return false }
            return true
        }

        func area() -> Double {
            guard size >= 3 else { return 0 }
            var a = 0.0
            for k in 1..<(size - 1) {
                a += (xs[k] - xs[0]) * (ys[k + 1] - ys[0]) - (ys[k] - ys[0]) * (xs[k + 1] - xs[0])
            }
            return abs(a) * 0.5
        }
    }

    /// 制御点そのものに当たったときの印の重み。
    private static let exact = -1.0

    /// 三角形の内側とみなす重心座標の誤差の余裕。
    private static let walkTolerance = 1e-12
}

/// `TerrainSurface` の、点から作る準備(Delaunay 三角形分割・外接円・隣・勾配)。作ったあとは書き換えないので、
/// 複数のスレッドの `TerrainSurface` で共有できる(`TerrainSurfaceCache`)。Android 版の core の TerrainMesh と同じ。
final class TerrainMesh: @unchecked Sendable {
    let slopeMode: TerrainSlopeMode
    let count: Int

    // 座標は、いちばん小さい x・y を原点にした m 単位(整数の 1/16 なので、引き算に誤差は出ない)。
    let originX: Double
    let originY: Double
    let xs: [Double]
    let ys: [Double]
    let zs: [Double]
    let spanX: Double
    let spanY: Double

    let triangles: [Int]
    let halfedges: [Int]
    let faces: Int
    let circleX: [Double]
    let circleY: [Double]
    let circleR2: [Double]

    /// 点ごとの Delaunay の隣(`neighbourStart` から次の点の始まりまで)と、その辺を勾配に使うか。
    let neighbourStart: [Int]
    let neighbourList: [Int]
    let neighbourStable: [Bool]

    /// 点ごとの勾配(x・y の順)。`local-hermite-v1` のときだけ求める(ほかは空)。
    let gradients: [Double]


    init(points: [Int32], slopeMode: TerrainSlopeMode) throws {
        let count = points.count / 3
        guard count >= 3, points.count % 3 == 0 else { throw TerrainDataError("制御点が少なすぎます") }
        var minUx = Int32.max
        var minUy = Int32.max
        for i in 0..<count {
            minUx = min(minUx, points[i * 3])
            minUy = min(minUy, points[i * 3 + 1])
        }
        let xs = (0..<count).map { Double(Int64(points[$0 * 3]) - Int64(minUx)) / TerrainData.xyUnitsPerMetre }
        let ys = (0..<count).map { Double(Int64(points[$0 * 3 + 1]) - Int64(minUy)) / TerrainData.xyUnitsPerMetre }
        self.count = count
        self.slopeMode = slopeMode
        originX = Double(minUx) / TerrainData.xyUnitsPerMetre
        originY = Double(minUy) / TerrainData.xyUnitsPerMetre
        self.xs = xs
        self.ys = ys
        zs = (0..<count).map { Double(points[$0 * 3 + 2]) / TerrainData.zUnitsPerMetre }
        spanX = xs.max()!
        spanY = ys.max()!

        let delaunay = TerrainDelaunay(xs: xs, ys: ys)
        let triangles = delaunay.triangles
        let halfedges = delaunay.halfedges
        let faces = triangles.count / 3
        var circleX = [Double](repeating: 0, count: faces)
        var circleY = [Double](repeating: 0, count: faces)
        var circleR2 = [Double](repeating: 0, count: faces)
        for f in 0..<faces {
            let p = triangles[f * 3]
            let ax = xs[triangles[f * 3 + 1]] - xs[p]
            let ay = ys[triangles[f * 3 + 1]] - ys[p]
            let bx = xs[triangles[f * 3 + 2]] - xs[p]
            let by = ys[triangles[f * 3 + 2]] - ys[p]
            let det = 2 * (ax * by - ay * bx)
            let u = ax * ax + ay * ay
            let v = bx * bx + by * by
            let dx = (u * by - v * ay) / det
            let dy = (ax * v - bx * u) / det
            if det != 0, dx.isFinite, dy.isFinite {
                circleX[f] = xs[p] + dx
                circleY[f] = ys[p] + dy
                circleR2[f] = dx * dx + dy * dy
            } else {
                // 面積 0 の三角形(通常はできない)。常に自然近傍の探索に含める。
                circleX[f] = xs[p]
                circleY[f] = ys[p]
                circleR2[f] = .infinity
            }
        }

        // 辺ごとに 1 回だけ、両端の点の隣として登録する。
        func next(_ e: Int) -> Int { e / 3 * 3 + (e + 1) % 3 }
        var start = [Int](repeating: 0, count: count + 1)
        for e in 0..<halfedges.count {
            let h = halfedges[e]
            if h == -1 || e < h {
                start[triangles[e] + 1] += 1
                start[triangles[next(e)] + 1] += 1
            }
        }
        for i in 0..<count { start[i + 1] += start[i] }
        var list = [Int](repeating: 0, count: start[count])
        var stable = [Bool](repeating: false, count: start[count])
        var fill = Array(start[0..<count])
        for e in 0..<halfedges.count {
            let h = halfedges[e]
            if h == -1 || e < h {
                let a = triangles[e]
                let b = triangles[next(e)]
                // 辺の両側の三角形の外接円の中心(Voronoi 領域の辺の両端)が重なるなら、同じ円の上の 4 点の対角で、
                // 選び方が一意でないので勾配に使わない。凸包の辺は使う。
                var keep = true
                if h != -1 {
                    let r2 = (xs[a] - xs[b]) * (xs[a] - xs[b]) + (ys[a] - ys[b]) * (ys[a] - ys[b])
                    let dx = circleX[e / 3] - circleX[h / 3]
                    let dy = circleY[e / 3] - circleY[h / 3]
                    keep = !(dx * dx + dy * dy <= 1e-14 * max(r2, 1))
                }
                list[fill[a]] = b
                stable[fill[a]] = keep
                fill[a] += 1
                list[fill[b]] = a
                stable[fill[b]] = keep
                fill[b] += 1
            }
        }
        // 番号の順に並べる(足し合わせる順を参照実装とそろえる)。
        for i in 0..<count where start[i] + 1 < start[i + 1] {
            for k in (start[i] + 1)..<start[i + 1] {
                let id = list[k]
                let keep = stable[k]
                var j = k - 1
                while j >= start[i] && list[j] > id {
                    list[j + 1] = list[j]
                    stable[j + 1] = stable[j]
                    j -= 1
                }
                list[j + 1] = id
                stable[j + 1] = keep
            }
        }

        self.triangles = triangles
        self.halfedges = halfedges
        self.faces = faces
        self.circleX = circleX
        self.circleY = circleY
        self.circleR2 = circleR2
        neighbourStart = start
        neighbourList = list
        neighbourStable = stable
        // 勾配は求める順によらないので、最初にすべて求めておく(共有しても書き換えない)。
        gradients = slopeMode == .localHermite
            ? Self.gradients(xs: xs, ys: ys, zs: zs, start: start, list: list, stable: stable) : []
    }


    /// 点ごとの勾配(x・y の順)を求める。
    private static func gradients(
        xs: [Double], ys: [Double], zs: [Double], start neighbourStart: [Int], list neighbourList: [Int], stable neighbourStable: [Bool]
    ) -> [Double] {
        var gradients = [Double](repeating: 0, count: xs.count * 2)
        for i in 0..<xs.count {
            var xx = 0.0
            var xy = 0.0
            var yy = 0.0
            var xz = 0.0
            var yz = 0.0
            var positive = false
            var negative = false
            for m in neighbourStart[i]..<neighbourStart[i + 1] where neighbourStable[m] {
                let j = neighbourList[m]
                let x = xs[j] - xs[i]
                let y = ys[j] - ys[i]
                let z = zs[j] - zs[i]
                let r2 = x * x + y * y
                if r2 <= 0 { continue }
                let w = 1 / r2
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
        return gradients
    }
}


/// 1 つのレベルの地形タイルから、緯度経度の標高を出す。タイルごとの補間の準備は `cacheTiles` 枚まで覚えておく。
/// 標高の戻し方はレベルの `TerrainLevel.slopeMode` に従う。
/// `shared` を渡すと、補間の準備(三角形分割など)をほかの `TerrainElevation`(別のスレッドのものも)と共有し、
/// 同じタイルの準備を作り直さない。Android 版と同じ。
public final class TerrainElevation {
    private let store: TerrainControlStore
    private let level: TerrainLevel
    private var z: Int { level.z }
    private let side: Double
    private let lastIndex: Int
    private var lastKey: TerrainTileKey?
    private var lastSurface: TerrainSurface?
    private let cacheTiles: Int
    private let shared: TerrainSurfaceCache?
    private var surfaces: [TerrainTileKey: TerrainSurface?] = [:]
    private var order: [TerrainTileKey] = []
    private let lock = NSLock()

    public init(store: TerrainControlStore, level: TerrainLevel, cacheTiles: Int = 16, shared: TerrainSurfaceCache? = nil) {
        self.store = store
        self.level = level
        self.side = TerrainData.worldWidthMetres / Double(1 << level.z)
        self.lastIndex = (1 << level.z) - 1
        self.cacheTiles = cacheTiles
        self.shared = shared
    }

    /// 緯度経度の標高(m)。タイルが無い・点の外側なら nil。
    public func elevationM(lat: Double, lon: Double) throws -> Double? {
        lock.lock()
        defer { lock.unlock() }
        let x = TerrainData.worldX(lon: lon)
        let y = TerrainData.worldY(lat: lat)
        // 格子の隣の点も同じタイルなら、キーの生成と履歴の更新を省く。欠損も再利用する。
        let column = min(max(Int(x / side), 0), lastIndex)
        let row = min(max(Int(y / side), 0), lastIndex)
        if let lastKey, lastKey.x == column, lastKey.y == row { return lastSurface?.elevationAt(x: x, y: y) }
        let key = TerrainTileKey(z: z, x: column, y: row)
        let surface: TerrainSurface?
        if let known = surfaces[key] {
            surface = known
            touchRecent(key, in: &order)
        } else {
            surface = try surfaceOf(key)
            surfaces[key] = .some(surface)
            order.append(key)
            if order.count > cacheTiles { surfaces[order.removeFirst()] = nil }
        }
        if cacheTiles > 0 {
            lastKey = key
            lastSurface = surface
        }
        return surface?.elevationAt(x: x, y: y)
    }

    private func surfaceOf(_ key: TerrainTileKey) throws -> TerrainSurface? {
        let mode = level.slopeMode
        guard let shared else { return try store.points(key).map { try TerrainSurface(points: $0, slopeMode: mode) } }
        let store = store
        return try shared.mesh(key, slopeMode: mode) { try store.points(key).map { try TerrainMesh(points: $0, slopeMode: mode) } }
            .map { TerrainSurface(mesh: $0) }
    }
}

/// 地形タイルごとの補間の準備(三角形分割・外接円・隣・勾配)を、複数の `TerrainElevation` で共有する。
/// 最近使った `capacity` 枚まで覚えておく。複数のスレッドから同時に使える。同じタイルを同時に求められたときも、
/// 準備は 1 回だけ作る(ほかのスレッドはでき上がるのを待つ)。Android 版と同じ。
public final class TerrainSurfaceCache: @unchecked Sendable {
    private struct Key: Hashable {
        let tile: TerrainTileKey
        let slopeMode: TerrainSlopeMode
    }

    /// 1 枚分の準備。作るあいだは `lock` で、同じタイルを求めたほかのスレッドを待たせる。
    private final class Entry {
        let lock = NSLock()
        var done = false
        var mesh: TerrainMesh?
    }

    private let capacity: Int
    private var entries: [Key: Entry] = [:]
    private var order: [Key] = []
    private let lock = NSLock()
    private var buildCount = 0

    public init(capacity: Int = 64) {
        self.capacity = capacity
    }

    /// 準備を作った回数(テスト用)。
    var builds: Int {
        lock.lock()
        defer { lock.unlock() }
        return buildCount
    }

    /// タイル `key` の準備。覚えていなければ `build` で作る。タイルが無ければ nil。作れなければエラー(次はまた作る)。
    func mesh(_ key: TerrainTileKey, slopeMode: TerrainSlopeMode, build: () throws -> TerrainMesh?) throws -> TerrainMesh? {
        let k = Key(tile: key, slopeMode: slopeMode)
        lock.lock()
        let entry: Entry
        if let known = entries[k] {
            entry = known
            if let i = order.lastIndex(of: k), i != order.count - 1 {
                order.remove(at: i)
                order.append(k)
            }
        } else {
            entry = Entry()
            entries[k] = entry
            order.append(k)
            if order.count > capacity { entries[order.removeFirst()] = nil }
        }
        lock.unlock()
        entry.lock.lock()
        defer { entry.lock.unlock() }
        if entry.done { return entry.mesh }
        lock.lock()
        buildCount += 1
        lock.unlock()
        entry.mesh = try build()
        entry.done = true
        return entry.mesh
    }
}

/// キャッシュの `order`(古い順)で、使った `key` をいちばん新しくする。最近使っていない順に捨てる(Android の
/// LinkedHashMap のアクセス順と同じ)。
fileprivate func touchRecent(_ key: TerrainTileKey, in order: inout [TerrainTileKey]) {
    guard let i = order.lastIndex(of: key), i != order.count - 1 else { return }
    order.remove(at: i)
    order.append(key)
}
