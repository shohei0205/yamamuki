// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * yamamuki-data の地形データ(国土地理院の標高から作った gsi-terrain)を読む。試作。
 *
 * 地形の SQLite(`datasets.kind = 'terrain'`)のタイル 1 枚は、制御点(位置と標高の点)を
 * `natural-controls-v1`(NTS1)で符号化したもの。点を戻したあと、Sibson の自然近傍補間
 * (レベルの設定によっては、点の勾配で滑らかにした `local-hermite-v1`)で任意の位置の標高を出す。
 * 形式は yamamuki-data の `terrain/formats/sqlite.md`(版 1)に従う。
 */
object TerrainData {
    /** 読める地形の形式の版(datasets の format_version)。 */
    const val TERRAIN_FORMAT_VERSION = 1

    /** 読めるタイルの符号化方式(terrain_levels.settings_json の encoding と terrain_tiles の encoding)。 */
    const val ENCODING = "natural-controls-v1"

    /** 座標の投影幅(m)。EPSG:3857 の東西の幅と同じ。 */
    const val WORLD_WIDTH_METRES = 40075016.68557849

    /** 制御点の X・Y の整数 1 つあたりの長さは 1/16 m、Z は 1/8 m。 */
    const val XY_UNITS_PER_METRE = 16.0
    const val Z_UNITS_PER_METRE = 8.0

    private const val EARTH_RADIUS_M = 6378137.0
    /** 点数の上限。仕様では u32 の範囲だが、X・Y・Z を 1 つの IntArray に入れられる数までにする。 */
    private const val MAX_POINTS = (Int.MAX_VALUE - 8) / 3
    private const val MAX_PARENTS = 4
    private const val MAX_CONTROLS_BYTES = 16_777_216
    private const val MAX_PARENT_INDEX = 1 shl 24
    private const val MAX_COORDINATE = 641_200_267

    /** 点の勾配で滑らかにする標高の戻し方(terrain_levels.settings_json の slopeMode)。 */
    const val LOCAL_HERMITE_SLOPE_MODE = "local-hermite-v1"

    /** Zstandard で圧縮した本文(NQZ1・NDZ1)の、ブロックの個数の log2 として許す値。 */
    private val ZSTD_BLOCK_LOG2 = setOf(7, 9, 10, 12)

    /** 親をたどる深さの上限と、1 枚の復元に使うタイルの数の上限(自身を含む)。 */
    const val MAX_PARENT_DEPTH = 2
    const val MAX_DEPENDENCIES = 16

    /** 国土地理院の地形データの、SQLite の中のデータセットの ID(datasets の id)。 */
    const val GSI_DATASET_ID = "gsi-terrain-japan"

    /** 地形のデータセットを探す SQL。引数はデータセットの ID。 */
    const val DATASET_SQL = "SELECT dataset_key FROM datasets WHERE id = ? AND kind = 'terrain' AND format_version = 1"

    /** 地形のレベルを読む SQL。引数は dataset_key。 */
    const val LEVELS_SQL = "SELECT level_key, z, settings_json FROM terrain_levels WHERE dataset_key = ? ORDER BY z"

    /** タイル 1 枚を読む SQL。引数は順に dataset_key・level_key・x・y。 */
    const val TILE_SQL = "SELECT encoding, payload FROM terrain_tiles WHERE dataset_key = ? AND level_key = ? AND x = ? AND y = ?"

    /**
     * 受け取った SQLite の PRAGMA application_id と user_version で、山むきの SQLite コンテナ(版 1)かを確かめる。
     * 地表データと同じ入れ物を使う。違えば [TerrainDataException] を投げる。
     */
    fun requireContainer(applicationId: Long, containerVersion: Long) {
        if (applicationId != SurfaceData.CONTAINER_APPLICATION_ID.toLong()) throw TerrainDataException("山むきの SQLite ではありません")
        if (containerVersion != SurfaceData.CONTAINER_VERSION.toLong()) {
            throw TerrainDataException("このアプリが読めない形式の地形データです(データの版 $containerVersion)")
        }
    }

    /** SQLite として開けない・読めないときの例外。 */
    fun unreadable(cause: Throwable) = TerrainDataException("地形データを SQLite として読めません", cause)

    /** [DATASET_SQL] で見つけた dataset_key。見つからなければ(null)例外にする。 */
    fun requireDataset(datasetKey: Long?, datasetId: String): Long =
        datasetKey ?: throw TerrainDataException("地形のデータセット $datasetId(形式の版 $TERRAIN_FORMAT_VERSION)がありません")

    /**
     * terrain_levels の 1 行を読む。符号化方式が [ENCODING] でない、補間が Sibson でない、
     * 座標と標高の刻みが仕様と違う、知らない slopeMode・errorReference のものは例外にする(推測で読まない)。
     */
    fun parseLevel(levelKey: Long, z: Int, settingsJson: String): TerrainLevel {
        val root = try {
            SimpleJson.parse(settingsJson)
        } catch (e: IllegalArgumentException) {
            throw TerrainDataException("地形のレベル z$z の設定を読めません", e)
        } as? Map<*, *> ?: throw TerrainDataException("地形のレベル z$z の設定がオブジェクトではありません")
        fun number(key: String) = (root[key] as? Number)?.toDouble()
            ?: throw TerrainDataException("地形のレベル z$z の設定に $key がありません")
        if (z !in 0..30) throw TerrainDataException("地形のレベル z$z のズームが不正です")
        if (root["encoding"] != ENCODING) throw TerrainDataException("地形のレベル z$z の符号化方式 ${root["encoding"]} は読めません")
        if (root["interpolation"] != "sibson") throw TerrainDataException("地形のレベル z$z の補間 ${root["interpolation"]} は読めません")
        if (number("xyStepMetres") != 0.0625 || number("heightStepMetres") != 0.125) {
            throw TerrainDataException("地形のレベル z$z の座標や標高の刻みが仕様と違います")
        }
        val slopeMode = when (val mode = root["slopeMode"]) {
            null -> TerrainSlopeMode.SIBSON
            LOCAL_HERMITE_SLOPE_MODE -> TerrainSlopeMode.LOCAL_HERMITE
            else -> throw TerrainDataException("地形のレベル z$z の標高の戻し方 $mode は読めません")
        }
        // 許容誤差の基準(元の DEM か、細かな起伏を除いた DEM か)。標高の戻し方は変わらない。
        when (val reference = root["errorReference"]) {
            null, "raw-dem", "smoothed-dem" -> Unit
            else -> throw TerrainDataException("地形のレベル z$z の許容誤差の基準 $reference は読めません")
        }
        val up = number("errorUpMetres")
        val down = number("errorDownMetres")
        if (up < 0 || down < 0) throw TerrainDataException("地形のレベル z$z の許容誤差が不正です")
        return TerrainLevel(levelKey, z, up, down, slopeMode)
    }

    /** 読んだレベルを確かめる。1 つも無い、同じズームが重なるときは例外にする。 */
    fun requireLevels(levels: List<TerrainLevel>): List<TerrainLevel> {
        if (levels.isEmpty()) throw TerrainDataException("地形のレベルがありません")
        if (levels.map { it.z }.toSet().size != levels.size) throw TerrainDataException("地形のレベルに同じズームが重なっています")
        return levels.sortedBy { it.z }
    }

    /** [levels] のうちズーム [z] のレベル。無ければ例外にする。 */
    fun requireLevel(levels: List<TerrainLevel>, z: Int): TerrainLevel =
        levels.firstOrNull { it.z == z } ?: throw TerrainDataException("地形のレベル z$z がありません")

    /** タイルの行の符号化方式がレベルと同じ [ENCODING] かを確かめる。 */
    fun requireTileEncoding(key: TerrainTileKey, encoding: String?) {
        if (encoding != ENCODING) throw TerrainDataException("地形タイル $key の符号化方式 $encoding は読めません")
    }

    /** 緯度経度を、地形の座標(XYZ タイルの北西が原点、X は東・Y は南へ増える。単位は m)にする。 */
    fun worldX(lon: Double): Double = Math.toRadians(lon) * EARTH_RADIUS_M + WORLD_WIDTH_METRES / 2

    fun worldY(lat: Double): Double =
        WORLD_WIDTH_METRES / 2 - ln(tan(PI / 4 + Math.toRadians(lat) / 2)) * EARTH_RADIUS_M

    /** ズーム [z] で、緯度経度を含むタイル。 */
    fun tileOf(z: Int, lat: Double, lon: Double): TerrainTileKey = tileAt(z, worldX(lon), worldY(lat))

    internal fun tileAt(z: Int, x: Double, y: Double): TerrainTileKey {
        val side = WORLD_WIDTH_METRES / (1L shl z)
        val n = (1 shl z) - 1
        return TerrainTileKey(
            z,
            (x / side).toInt().coerceIn(0, n),
            (y / side).toInt().coerceIn(0, n),
        )
    }

    /** タイル 1 枚の BLOB(NTS1)の見出しを読む。制御点本文はまだ戻さない。 */
    fun parseTile(key: TerrainTileKey, bytes: ByteArray): TerrainControlTile {
        if (bytes.size < 56 || bytes.size > MAX_CONTROLS_BYTES + 104 || !bytes.startsWith("NTS1")) {
            throw TerrainDataException("地形タイル $key の形式・長さが不正です")
        }
        val r = ByteReader(bytes, 4)
        val originX = r.i32()
        val originY = r.i32()
        val count = r.u32()
        val parentCount = r.u32()
        if (count !in 1..MAX_POINTS || parentCount !in 0..MAX_PARENTS || bytes.size < 56 + parentCount * 12) {
            throw TerrainDataException("地形タイル $key の点数・親数が不正です")
        }
        val hash = bytes.copyOfRange(20, 52)
        r.pos = 52
        val parents = List(parentCount.toInt()) {
            val parent = TerrainTileKey(r.u32().toInt(), r.u32().toInt(), r.u32().toInt())
            if (parent.z !in 0 until key.z || parent.x !in 0 until (1 shl parent.z) || parent.y !in 0 until (1 shl parent.z)) {
                throw TerrainDataException("地形タイル $key の親 $parent が不正です")
            }
            parent
        }
        val length = r.u32()
        if (length < 24 || length > MAX_CONTROLS_BYTES || r.pos + length != bytes.size.toLong()) {
            throw TerrainDataException("地形タイル $key の制御点本文の長さが不正です")
        }
        val controls = bytes.copyOfRange(r.pos, bytes.size)
        val independent = controls.startsWith("NQC1") || controls.startsWith("NQZ1")
        if (!independent && !controls.startsWith("NDC1") && !controls.startsWith("NDZ1")) {
            throw TerrainDataException("地形タイル $key の制御点形式が未対応です")
        }
        if (independent && parentCount != 0L) throw TerrainDataException("独立タイル $key に親参照があります")
        val inner = ByteReader(controls, 4)
        if (inner.u32() != count || inner.u32() != parentCount) {
            throw TerrainDataException("地形タイル $key の制御点の見出しが外側と合いません")
        }
        return TerrainControlTile(key, originX, originY, count.toInt(), parents, hash, controls)
    }

    /**
     * [tile] の制御点を戻す。[parents] は [TerrainControlTile.parents] と同じ順の、親の復元済みの点。
     * 点は X・Y・Z の順に並べた整数の配列(1 点に 3 つ)。点数と SHA-256 が見出しと合わなければ例外にする。
     */
    fun decodePoints(tile: TerrainControlTile, parents: List<IntArray>): IntArray {
        if (parents.size != tile.parents.size) throw TerrainDataException("地形タイル ${tile.key} の親の数が合いません")
        val points = try {
            decodeControls(tile.controls, tile.originX, tile.originY, parents)
        } catch (e: TerrainDataException) {
            throw TerrainDataException("地形タイル ${tile.key} の制御点を戻せません", e)
        }
        if (points.size != tile.count * 3 || !pointHash(points).contentEquals(tile.pointHash)) {
            throw TerrainDataException("地形タイル ${tile.key} の点数または SHA-256 が合いません")
        }
        return points
    }

    /** 点の X・Y・Z を順に i32 のリトルエンディアンで並べた列の SHA-256。 */
    fun pointHash(points: IntArray): ByteArray {
        val bytes = ByteArray(points.size * 4)
        for ((i, v) in points.withIndex()) {
            bytes[i * 4] = v.toByte()
            bytes[i * 4 + 1] = (v shr 8).toByte()
            bytes[i * 4 + 2] = (v shr 16).toByte()
            bytes[i * 4 + 3] = (v shr 24).toByte()
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    private fun decodeControls(compressed: ByteArray, originX: Int, originY: Int, parents: List<IntArray>): IntArray {
        if (compressed.size > MAX_CONTROLS_BYTES || parents.size > MAX_PARENTS) fail()
        // NQZ1・NDZ1 は、展開して NQC1・NDC1 と同じ並びに戻してから読む。整数列のブロックだけが大きい。
        val (bytes, block) = if (compressed.startsWith("NQZ1") || compressed.startsWith("NDZ1")) expandZstd(compressed) else compressed to 128
        val r = ByteReader(bytes, 0)
        val magic = String(bytes, 0, 4, Charsets.US_ASCII)
        r.pos = 4
        val n = r.u32()
        val pc = r.u32()
        val nf = r.u32()
        if (r.u32().toInt() != 0.0625f.toRawBits() || r.u32().toInt() != 0.125f.toRawBits() ||
            n !in 1..MAX_POINTS.toLong() || nf > n || pc != parents.size.toLong()
        ) {
            fail()
        }
        val columns = mutableListOf<LongArray>()
        while (!r.atEnd) {
            if (columns.size == 7) fail()
            val len = r.u32()
            columns += decodeStream(r.take(len), n.toInt(), block)
        }
        val count = n.toInt()
        val fresh = nf.toInt()
        val out = IntArray(count * 3)
        val origin = longArrayOf(originX.toLong(), originY.toLong(), 0)
        if (magic == "NQC1") {
            if (pc != 0L || fresh != count || columns.size != 3 || columns.any { it.size != count }) fail()
            val sum = LongArray(3)
            for (i in 0 until count) {
                for (k in 0..2) {
                    sum[k] = add(sum[k], columns[k][i])
                    out[i * 3 + k] = toInt(add(sum[k], origin[k]))
                }
            }
        } else if (magic == "NDC1") {
            if (columns.size != 7 || columns[0].size != count ||
                (1..3).any { columns[it].size != count - fresh } || (4..6).any { columns[it].size != fresh }
            ) {
                fail()
            }
            val last = LongArray(parents.size)
            val sum = LongArray(3)
            var f = 0
            var inherited = 0
            for (i in 0 until count) {
                when (columns[0][i]) {
                    1L -> {
                        if (f >= fresh) fail()
                        for (k in 0..2) {
                            sum[k] = add(sum[k], columns[k + 4][f])
                            out[i * 3 + k] = toInt(add(sum[k], origin[k]))
                        }
                        f++
                    }
                    0L -> {
                        if (inherited >= count - fresh) fail()
                        val slot = columns[1][inherited]
                        if (slot < 0 || slot >= parents.size) fail()
                        val s = slot.toInt()
                        last[s] = add(last[s], columns[2][inherited])
                        val index = last[s]
                        if (index < 0 || index >= parents[s].size / 3 || index >= MAX_PARENT_INDEX) fail()
                        val from = index.toInt() * 3
                        out[i * 3] = parents[s][from]
                        out[i * 3 + 1] = parents[s][from + 1]
                        out[i * 3 + 2] = toInt(add(parents[s][from + 2].toLong(), columns[3][inherited]))
                        inherited++
                    }
                    else -> fail()
                }
            }
            if (f != fresh || inherited != count - fresh) fail()
        } else {
            fail()
        }
        for (i in 0 until count) {
            if (out[i * 3] !in 0..MAX_COORDINATE || out[i * 3 + 1] !in 0..MAX_COORDINATE) fail()
        }
        return out
    }

    /**
     * NQZ1・NDZ1 の本文を展開し、NQC1・NDC1 と同じ並びのバイト列と、整数列のブロックの個数を返す。
     * 見出しの値、展開後の長さ(31N+64 まで)、フレームが 1 つだけで末尾まで読み切ることを確かめる。
     */
    private fun expandZstd(bytes: ByteArray): Pair<ByteArray, Int> {
        if (bytes.size < 33) fail()
        val r = ByteReader(bytes, 4)
        val n = r.u32()
        r.pos = 24
        val log2 = r.byte()
        if (log2 !in ZSTD_BLOCK_LOG2 || r.byte() != 0 || r.byte() != 0 || r.byte() != 0) fail()
        val length = r.u32()
        if (n == 0L || length > 31 * n + 64 || length > MAX_CONTROLS_BYTES) fail()
        val raw = TerrainZstd.decompress(bytes.copyOfRange(32, bytes.size), length.toInt())
        val legacy = ByteArray(24 + raw.size)
        val magic = if (bytes.startsWith("NQZ1")) "NQC1" else "NDC1"
        for (i in 0..3) legacy[i] = magic[i].code.toByte()
        bytes.copyInto(legacy, 4, 4, 24)
        raw.copyInto(legacy, 24)
        return legacy to (1 shl log2)
    }

    /**
     * 整数ストリームを戻す。最初に個数、続いて最大 [block] 個(NQC1・NDC1 は 128)ごとのブロック
     * (FOR・ゼロ連続・Rice のどれか)。個数が [limit] を超えるもの、未知の方式、余分なバイトは拒否する。
     */
    internal fun decodeStream(bytes: ByteArray, limit: Int, block: Int = 128): LongArray {
        val r = ByteReader(bytes, 0)
        val countRaw = r.leb128()
        if (countRaw < 0 || countRaw > limit) fail()
        val count = countRaw.toInt()
        val out = LongArray(count)
        var size = 0
        while (size < count) {
            val blockSize = r.leb128()
            if (blockSize < 0 || blockSize > bytes.size) fail()
            val b = ByteReader(r.take(blockSize), 0)
            val n = minOf(count - size, block)
            when (b.byte()) {
                0 -> {
                    val base = zigzag(b.leb128())
                    val width = b.byte()
                    if (width > 63) fail()
                    val bitLimit = n.toLong() * width
                    val data = b.take((bitLimit + 7) / 8)
                    if (!b.atEnd) fail()
                    val bits = BitReader(data, bitLimit)
                    repeat(n) { out[size++] = add(base, bits.read(width)) }
                }
                1 -> {
                    val end = size + n
                    while (size < end) {
                        val v = b.leb128()
                        if (v != 0L) {
                            out[size++] = zigzag(v - 1)
                        } else {
                            val run = b.leb128()
                            if (run <= 0 || run > end - size) fail()
                            size += run.toInt() // 0 のまま
                        }
                    }
                    if (!b.atEnd) fail()
                }
                2 -> {
                    val k = b.byte()
                    val bitLimit = b.leb128()
                    if (k > 32 || bitLimit < 0 || bitLimit > Long.MAX_VALUE - 7) fail()
                    val data = b.take((bitLimit + 7) / 8)
                    if (!b.atEnd) fail()
                    val bits = BitReader(data, bitLimit)
                    repeat(n) {
                        val q = bits.unary()
                        if (java.lang.Long.compareUnsigned(q, -1L ushr k) > 0) fail()
                        out[size++] = zigzag((q shl k) or bits.read(k))
                    }
                    if (bits.bit != bitLimit) fail()
                }
                else -> fail()
            }
        }
        if (!r.atEnd) fail()
        return out
    }

    private fun zigzag(v: Long): Long = (v ushr 1) xor -(v and 1)

    private fun add(a: Long, b: Long): Long = try {
        Math.addExact(a, b)
    } catch (e: ArithmeticException) {
        fail()
    }

    private fun toInt(v: Long): Int = if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else fail()

    private fun fail(): Nothing = throw TerrainDataException("制御点の整数列が不正です")

    private fun ByteArray.startsWith(magic: String) =
        size >= 4 && (0..3).all { this[it] == magic[it].code.toByte() }

    private class ByteReader(val bytes: ByteArray, var pos: Int) {
        val atEnd get() = pos == bytes.size

        fun byte(): Int {
            if (pos >= bytes.size) fail()
            return bytes[pos++].toInt() and 0xFF
        }

        fun take(n: Long): ByteArray {
            if (n < 0 || n > bytes.size - pos) fail()
            val out = bytes.copyOfRange(pos, pos + n.toInt())
            pos += n.toInt()
            return out
        }

        fun u32(): Long {
            var v = 0L
            for (i in 0..3) v = v or (byte().toLong() shl (8 * i))
            return v
        }

        fun i32(): Int = u32().toInt()

        /** 符号なし LEB128(最大 10 バイト)。64 bit を超えるものは拒否する。戻り値は符号なしとして扱う。 */
        fun leb128(): Long {
            var value = 0L
            for (i in 0 until 10) {
                val b = byte()
                if (i == 9 && b > 1) fail()
                value = value or ((b and 0x7F).toLong() shl (i * 7))
                if (b < 0x80) return value
            }
            fail()
        }
    }

    /** バイト内も整数内も最下位ビットから読む。 */
    private class BitReader(val bytes: ByteArray, val limit: Long) {
        var bit = 0L

        fun read(width: Int): Long {
            if (bit + width > limit) fail()
            if (width == 0) return 0
            // 小さい値が続くときは最大 3 バイトをまとめて読む。末尾や長い値は下で必要な分だけ読む。
            val start = (bit ushr 3).toInt()
            val offsetBits = (bit and 7).toInt()
            if (width <= 17 && start + 2 < bytes.size) {
                val word = (bytes[start].toInt() and 255) or
                    ((bytes[start + 1].toInt() and 255) shl 8) or (bytes[start + 2].toInt() shl 16)
                bit += width
                return ((word ushr offsetBits) and ((1 shl width) - 1)).toLong()
            }
            var value = 0L
            var shift = 0
            var left = width
            while (left > 0) {
                val offset = (bit and 7).toInt()
                val n = minOf(left, 8 - offset)
                val b = (bytes[(bit ushr 3).toInt()].toInt() and 0xFF) ushr offset
                value = value or ((b and ((1 shl n) - 1)).toLong() shl shift)
                bit += n
                shift += n
                left -= n
            }
            return value
        }

        /** 1 が出るまでの 0 の数。 */
        fun unary(): Long {
            var zeros = 0L
            while (true) {
                if (bit >= limit) fail()
                val offset = (bit and 7).toInt()
                val value = (bytes[(bit ushr 3).toInt()].toInt() and 255) ushr offset
                val count = if (value == 0) 8 - offset else value.countTrailingZeroBits()
                bit += count
                zeros += count
                if (value != 0) {
                    if (bit >= limit) fail()
                    bit++
                    return zeros
                }
            }
        }
    }
}

/**
 * 地形のレベル(terrain_levels の 1 行)。[levelKey] は SQLite の中のキー、[z] はタイルのズーム。
 * 許容誤差は元の DEM に対する上下の幅(m)。
 */
data class TerrainLevel(
    val levelKey: Long,
    val z: Int,
    val errorUpMetres: Double,
    val errorDownMetres: Double,
    val slopeMode: TerrainSlopeMode = TerrainSlopeMode.SIBSON,
)

/** 制御点から標高を戻す方法(terrain_levels.settings_json の slopeMode)。 */
enum class TerrainSlopeMode {
    /** Sibson の自然近傍補間そのもの(slopeMode が無いとき)。 */
    SIBSON,

    /** 各点の勾配を使って滑らかにする `local-hermite-v1`。 */
    LOCAL_HERMITE,
}

/** 地形のタイルの位置。 */
data class TerrainTileKey(val z: Int, val x: Int, val y: Int) {
    override fun toString() = "$z/$x/$y"
}

/** 地形タイル 1 枚の見出し([TerrainData.parseTile] で読む)。 */
class TerrainControlTile(
    val key: TerrainTileKey,
    val originX: Int,
    val originY: Int,
    val count: Int,
    /** 差分のもとになる親タイル。並び順が親の番号(slot)。 */
    val parents: List<TerrainTileKey>,
    val pointHash: ByteArray,
    val controls: ByteArray,
)

/** 地形データが壊れている、または読めない形式だった。 */
class TerrainDataException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * タイルの BLOB を読む [load] から、親をたどって制御点を戻す。戻した点は [cacheTiles] 枚まで覚えておく。
 * [load] はタイルが無ければ null を返す。
 */
class TerrainControlStore(
    private val cacheTiles: Int = 64,
    private val load: (TerrainTileKey) -> ByteArray?,
) {
    private class Cached(val points: IntArray, val parents: List<TerrainTileKey>)
    private val cache = object : LinkedHashMap<TerrainTileKey, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TerrainTileKey, Cached>?) = size > cacheTiles
    }

    /** [key] の制御点。タイルが無ければ null。 */
    @Synchronized
    fun points(key: TerrainTileKey): IntArray? {
        cache[key]?.let { return it.points }
        val tiles = HashMap<TerrainTileKey, TerrainControlTile>()
        // 復元中に別の親がキャッシュから押し出されても、今回使う制御点は残しておく。
        val ready = HashMap<TerrainTileKey, IntArray>()
        if (!collect(key, 0, tiles, ready, HashSet())) return null
        return restore(key, tiles, ready)
    }

    /** 依存するタイルを読み、深さと数の上限を確かめる。見つからない親があれば例外にする。 */
    private fun collect(
        key: TerrainTileKey,
        depth: Int,
        tiles: MutableMap<TerrainTileKey, TerrainControlTile>,
        ready: MutableMap<TerrainTileKey, IntArray>,
        deps: MutableSet<TerrainTileKey>,
    ): Boolean {
        if (depth > TerrainData.MAX_PARENT_DEPTH) throw TerrainDataException("地形タイル $key の親をたどる深さが上限を超えます")
        deps += key
        if (deps.size > TerrainData.MAX_DEPENDENCIES) throw TerrainDataException("地形タイル $key の依存するタイルが多すぎます")
        // 復元済みの親も依存関係だけはたどり、深さと枚数の制限を同じように確かめる。
        val cached = cache[key]
        val parents = if (cached != null) {
            ready[key] = cached.points
            cached.parents
        } else {
            val tile = tiles[key] ?: run {
                val bytes = load(key) ?: return false
                TerrainData.parseTile(key, bytes).also { tiles[key] = it }
            }
            tile.parents
        }
        for (parent in parents) {
            if (!collect(parent, depth + 1, tiles, ready, deps)) throw TerrainDataException("地形タイル $key の親 $parent がありません")
        }
        return true
    }

    private fun restore(
        key: TerrainTileKey, tiles: Map<TerrainTileKey, TerrainControlTile>, ready: MutableMap<TerrainTileKey, IntArray>,
    ): IntArray {
        ready[key]?.let { return it }
        val tile = tiles.getValue(key)
        val parents = tile.parents.map { restore(it, tiles, ready) }
        val points = TerrainData.decodePoints(tile, parents)
        ready[key] = points
        cache[key] = Cached(points, tile.parents)
        return points
    }
}

/**
 * 制御点から標高を戻す。[slopeMode] が [TerrainSlopeMode.SIBSON] なら Sibson 補間(自然近傍補間)、
 * [TerrainSlopeMode.LOCAL_HERMITE] なら、それを各点の勾配で滑らかにした `local-hermite-v1`。
 *
 * 最初に点の Delaunay 三角形分割([TerrainDelaunay])と各三角形の外接円を作っておき、1 か所の標高は次の手順で出す
 * (yamamuki-data の参照実装と同じ面積を、外心から直接求める)。
 * 1. 照会点を含む三角形を、隣の三角形へ歩いて探す。凸包の外なら null、凸包の辺の上なら辺の両端の線形補間。
 * 2. 外接円が照会点を含む三角形をつながりでたどり、その頂点を自然近傍とする。
 * 3. 元の三角形と照会点を加えたあとの三角形の外心から、各頂点の Voronoi 領域が減る面積を求める。
 * 4. 各面積を合計で割って重み(Sibson 座標)にする。面積が不安定な場合は、垂直二等分線で多角形を切って求め直す。
 *
 * `local-hermite-v1` は、重み w_i・点 p_i・標高 z_i・勾配 g_i・距離 r_i から、H0=Σw_i z_i、D=Σw_i/r_i、
 * α=(Σw_i r_i)/D、β=Σw_i r_i²、T=Σ(w_i/r_i)(z_i+g_i·(q−p_i)) として (αH0+βT/D)/(α+β) を返す。
 * 勾配は、Delaunay の隣から、距離の二乗の逆数を重みにした最小二乗法で求める。山頂・窪地(隣がすべて高い・低い)では 0。
 * Voronoi 領域の辺の長さが 0 の隣(同じ円の上の 4 点の対角)は使わない。
 *
 * 作業領域を使い回すので、1 つの [TerrainSurface] を同時に複数のスレッドから使わない。ほかのスレッドでは
 * 同じ [TerrainMesh](点から作る準備)から別の [TerrainSurface] を作る([TerrainSurfaceCache])。
 */
class TerrainSurface internal constructor(private val mesh: TerrainMesh) {
    constructor(points: IntArray, slopeMode: TerrainSlopeMode = TerrainSlopeMode.SIBSON) : this(TerrainMesh(points, slopeMode))

    private val count = mesh.count
    private val originX = mesh.originX
    private val originY = mesh.originY
    private val xs = mesh.xs
    private val ys = mesh.ys
    private val zs = mesh.zs
    private val spanX = mesh.spanX
    private val spanY = mesh.spanY
    private val triangles = mesh.triangles
    private val halfedges = mesh.halfedges
    private val faces = mesh.faces
    private val circleX = mesh.circleX
    private val circleY = mesh.circleY
    private val circleR2 = mesh.circleR2
    private val neighbourStart = mesh.neighbourStart
    private val neighbourList = mesh.neighbourList
    private val neighbourStable = mesh.neighbourStable
    private val gradients = mesh.gradients
    private val slopeMode = mesh.slopeMode

    // 作業領域
    private var hint = 0
    private var stamp = 0
    private val seenFace = IntArray(faces)
    private val seenVertex = IntArray(count)
    private var stack = IntArray(64)
    private var cavity = IntArray(32)
    private val areas = DoubleArray(count)
    private var vertices = IntArray(32)
    private var vertexCount = 0
    private var basisIds = IntArray(32)
    private var basisWeights = DoubleArray(32)
    private var basisCount = 0
    private val bary = DoubleArray(3)
    private var cell = Polygon()
    private var poly = Polygon()
    private var temporary = Polygon()

    /** 地形の座標([TerrainData.worldX] / [TerrainData.worldY]、m)での標高(m)。点の外側なら null。 */
    fun elevationAt(x: Double, y: Double): Double? {
        val qx = x - originX
        val qy = y - originY
        if (!(qx >= 0 && qx <= spanX && qy >= 0 && qy <= spanY) || faces == 0) return null
        if (!naturalCoordinates(qx, qy)) return null
        if (basisCount == 1 && basisWeights[0] == EXACT) return zs[basisIds[0]]
        return when (slopeMode) {
            TerrainSlopeMode.SIBSON -> {
                var value = 0.0
                for (k in 0 until basisCount) value += basisWeights[k] * zs[basisIds[k]]
                value
            }
            TerrainSlopeMode.LOCAL_HERMITE -> hermite(qx, qy)
        }
    }

    /**
     * 照会点 (qx, qy) の Sibson 座標を [basisIds]・[basisWeights] に入れる。凸包の外なら false。
     * 制御点そのものなら、その点だけを重み [EXACT] で入れる。
     */
    private fun naturalCoordinates(qx: Double, qy: Double): Boolean {
        basisCount = 0
        val start = locate(qx, qy)
        if (start < 0) return false
        // 凸包の辺の上では、Sibson 座標は辺の線形座標になる。
        for (k in 0 until 3) {
            if (abs(bary[k]) < 1e-11 && halfedges[start * 3 + (k + 1) % 3] == -1) {
                for (j in 0 until 3) addBasis(triangles[start * 3 + j], bary[j])
                return true
            }
        }

        // 外接円が照会点を含む三角形(点を加えたときに消える三角形)をたどり、その頂点を集める。
        if (stamp == Int.MAX_VALUE) {
            seenFace.fill(0)
            seenVertex.fill(0)
            stamp = 0
        }
        stamp++
        vertexCount = 0
        var top = 0
        var faceCount = 0
        stack[top++] = start
        while (top > 0) {
            val f = stack[--top]
            if (abs(seenFace[f]) == stamp) continue
            // 調べたが残る三角形は負、消える三角形は正の印にする。
            seenFace[f] = -stamp
            if (f != start) {
                val dx = circleX[f] - qx
                val dy = circleY[f] - qy
                if (dx * dx + dy * dy > circleR2[f] * (1 + 1e-12)) continue
            }
            seenFace[f] = stamp
            if (faceCount == cavity.size) cavity = cavity.copyOf(faceCount * 2)
            cavity[faceCount++] = f
            for (e in f * 3 until f * 3 + 3) {
                val v = triangles[e]
                if (seenVertex[v] != stamp) {
                    seenVertex[v] = stamp
                    areas[v] = 0.0
                    if (vertexCount == vertices.size) vertices = vertices.copyOf(vertexCount * 2)
                    vertices[vertexCount++] = v
                }
                val h = halfedges[e]
                if (h != -1) {
                    if (top == stack.size) stack = stack.copyOf(top * 2)
                    stack[top++] = h / 3
                }
            }
        }
        for (k in 0 until vertexCount) {
            val v = vertices[k]
            val dx = xs[v] - qx
            val dy = ys[v] - qy
            if (dx * dx + dy * dy < 1e-18) {
                addBasis(v, EXACT)
                return true
            }
        }

        if (areaWeights(qx, qy, faceCount)) return true

        // 退化した三角形や丸め誤差で面積が不安定なときは、従来どおり多角形を切る。
        // 照会点の新しい Voronoi 領域。閉じるまで外枠を広げる。
        var bound = 128000.0
        var closed = false
        for (attempt in 0 until 40) {
            cell.setSquare(bound)
            for (k in 0 until vertexCount) {
                val v = vertices[k]
                val dx = xs[v] - qx
                val dy = ys[v] - qy
                cell = clip(cell, dx, dy, (dx * dx + dy * dy) * 0.5)
            }
            if (cell.inside(bound * 0.999999)) {
                closed = true
                break
            }
            bound *= 2
        }
        if (!closed || cell.size == 0) return false

        // 自然近傍ごとに、新しい領域のうち元の点の領域に入る部分の面積。
        var total = 0.0
        for (k in 0 until vertexCount) {
            val v = vertices[k]
            val vx = xs[v] - qx
            val vy = ys[v] - qy
            poly.copyFrom(cell)
            for (m in neighbourStart[v] until neighbourStart[v + 1]) {
                val u = neighbourList[m]
                val ux = xs[u] - qx
                val uy = ys[u] - qy
                poly = clip(poly, ux - vx, uy - vy, (ux * ux + uy * uy - vx * vx - vy * vy) * 0.5)
                if (poly.size == 0) break
            }
            val area = poly.area()
            if (area > 0) {
                total += area
                addBasis(v, area)
            }
        }
        if (!(total > 1e-15)) {
            basisCount = 0
            return false
        }
        for (k in 0 until basisCount) basisWeights[k] /= total
        return true
    }

    /**
     * 消える三角形の外心を結ぶと、元の Voronoi 領域の辺になる。外周では照会点と辺の両端から
     * 作る三角形の外心までを使う。各頂点と照会点の中点を基準に外積を足すと、切り取られる面積の
     * 2 倍になる。新しくできる辺はこの中点を通るので足さなくてよい。三角形は時計回り。
     */
    private fun areaWeights(qx: Double, qy: Double, faceCount: Int): Boolean {
        if (faceCount + 2 != vertexCount) return false
        for (i in 0 until faceCount) {
            val f = cavity[i]
            if (!circleR2[f].isFinite()) return false
            val cx = circleX[f] - qx
            val cy = circleY[f] - qy
            for (e in f * 3 until f * 3 + 3) {
                val h = halfedges[e]
                val inner = h >= 0 && seenFace[h / 3] == stamp
                if (inner && h < e) continue
                val a = triangles[e]
                val b = triangles[if (e % 3 == 2) e - 2 else e + 1]
                val ax = xs[a] - qx
                val ay = ys[a] - qy
                val bx = xs[b] - qx
                val by = ys[b] - qy
                val dx: Double
                val dy: Double
                if (inner) {
                    dx = circleX[h / 3] - qx
                    dy = circleY[h / 3] - qy
                } else {
                    val aa = ax * ax + ay * ay
                    val bb = bx * bx + by * by
                    val det = 2 * (ax * by - ay * bx)
                    if (det >= -1e-10 * max(aa, bb)) return false
                    dx = (aa * by - bb * ay) / det
                    dy = (ax * bb - bx * aa) / det
                }
                areas[a] += (cx - ax * 0.5) * (dy - ay * 0.5) - (cy - ay * 0.5) * (dx - ax * 0.5)
                areas[b] -= (cx - bx * 0.5) * (dy - by * 0.5) - (cy - by * 0.5) * (dx - bx * 0.5)
            }
        }
        var total = 0.0
        for (k in 0 until vertexCount) {
            val area = areas[vertices[k]]
            if (area < 0.0) return false
            total += area
        }
        if (!total.isFinite() || total <= 2e-15) return false
        for (k in 0 until vertexCount) {
            val v = vertices[k]
            if (areas[v] > 0) addBasis(v, areas[v] / total)
        }
        return true
    }

    private fun addBasis(v: Int, w: Double) {
        if (basisCount == basisIds.size) {
            basisIds = basisIds.copyOf(basisCount * 2)
            basisWeights = basisWeights.copyOf(basisCount * 2)
        }
        basisIds[basisCount] = v
        basisWeights[basisCount++] = w
    }

    /**
     * 照会点を含む三角形を、前回の三角形から隣へ歩いて探す。見つかれば番号を返し、重心座標を [bary] に入れる。
     * 凸包の外なら -1。凸包は凸なので、凸包の辺の外側にあれば外。
     */
    private fun locate(qx: Double, qy: Double): Int {
        var t = hint.coerceIn(0, faces - 1)
        for (step in 0 until faces) {
            barycentric(t, qx, qy)
            val k = minIndex()
            if (bary[k] >= -WALK_TOLERANCE) {
                hint = t
                return t
            }
            val h = halfedges[t * 3 + (k + 1) % 3]
            if (h == -1) return -1
            t = h / 3
        }
        // 歩いて見つからないとき(通常は起きない)は全部の三角形を調べる。
        for (f in 0 until faces) {
            barycentric(f, qx, qy)
            if (bary[minIndex()] >= -WALK_TOLERANCE) {
                hint = f
                return f
            }
        }
        return -1
    }

    private fun barycentric(t: Int, qx: Double, qy: Double) {
        val a = triangles[t * 3]
        val b = triangles[t * 3 + 1]
        val c = triangles[t * 3 + 2]
        val abx = xs[b] - xs[a]
        val aby = ys[b] - ys[a]
        val acx = xs[c] - xs[a]
        val acy = ys[c] - ys[a]
        val aqx = qx - xs[a]
        val aqy = qy - ys[a]
        val d = abx * acy - aby * acx
        val v = (aqx * acy - aqy * acx) / d
        val w = (abx * aqy - aby * aqx) / d
        bary[0] = 1 - v - w
        bary[1] = v
        bary[2] = w
    }

    private fun minIndex(): Int = if (bary[0] <= bary[1]) (if (bary[0] <= bary[2]) 0 else 2) else (if (bary[1] <= bary[2]) 1 else 2)

    /** `local-hermite-v1` の標高。計算の誤差を抑えるため、最初の点の標高を引いてから足し合わせる。 */
    private fun hermite(qx: Double, qy: Double): Double? {
        val base = zs[basisIds[0]]
        var original = 0.0
        var tangent = 0.0
        var den = 0.0
        var alpha = 0.0
        var beta = 0.0
        for (k in 0 until basisCount) {
            val i = basisIds[k]
            val w = basisWeights[k]
            val dx = xs[i] - qx
            val dy = ys[i] - qy
            val r2 = dx * dx + dy * dy
            if (r2 < 1e-16) return zs[i]
            val r = sqrt(r2)
            val inverse = w / r
            original += w * (zs[i] - base)
            den += inverse
            tangent += inverse * (zs[i] - base - gradients[i * 2] * dx - gradients[i * 2 + 1] * dy)
            alpha += w * r
            beta += w * r2
        }
        if (den <= 0) return null
        alpha /= den
        val h = base + (alpha * original + beta * tangent / den) / (alpha + beta)
        return if (h.isFinite()) h else null
    }

    /** [source] を a·p ≦ c の側に切った多角形を作業領域に書いて返す(Sutherland–Hodgman)。[source] は次の作業領域になる。 */
    private fun clip(source: Polygon, a: Double, b: Double, c: Double): Polygon {
        val out = temporary
        out.size = 0
        val n = source.size
        if (n > 0) {
            var sx = source.xs[n - 1]
            var sy = source.ys[n - 1]
            var ds = a * sx + b * sy - c
            for (k in 0 until n) {
                val ex = source.xs[k]
                val ey = source.ys[k]
                val de = a * ex + b * ey - c
                if ((ds <= 0) != (de <= 0)) {
                    val t = ds / (ds - de)
                    out.add(sx + t * (ex - sx), sy + t * (ey - sy))
                }
                if (de <= 0) out.add(ex, ey)
                sx = ex
                sy = ey
                ds = de
            }
        }
        temporary = source
        return out
    }

    /** 作業用の多角形(頂点は照会点を原点にした座標)。 */
    private class Polygon {
        var xs = DoubleArray(16)
        var ys = DoubleArray(16)
        var size = 0

        fun add(x: Double, y: Double) {
            if (size == xs.size) {
                xs = xs.copyOf(size * 2)
                ys = ys.copyOf(size * 2)
            }
            xs[size] = x
            ys[size++] = y
        }

        fun setSquare(half: Double) {
            size = 0
            add(-half, -half)
            add(half, -half)
            add(half, half)
            add(-half, half)
        }

        fun copyFrom(other: Polygon) {
            size = 0
            for (k in 0 until other.size) add(other.xs[k], other.ys[k])
        }

        /** すべての頂点が、原点を中心にした一辺 2×[half] の正方形の内側か。 */
        fun inside(half: Double): Boolean {
            for (k in 0 until size) if (abs(xs[k]) >= half || abs(ys[k]) >= half) return false
            return true
        }

        fun area(): Double {
            if (size < 3) return 0.0
            var a = 0.0
            for (k in 1 until size - 1) {
                a += (xs[k] - xs[0]) * (ys[k + 1] - ys[0]) - (ys[k] - ys[0]) * (xs[k + 1] - xs[0])
            }
            return abs(a) * 0.5
        }
    }

    private companion object {
        /** 制御点そのものに当たったときの印の重み。 */
        const val EXACT = -1.0

        /** 三角形の内側とみなす重心座標の誤差の余裕。 */
        const val WALK_TOLERANCE = 1e-12

    }
}

/**
 * [TerrainSurface] の、点から作る準備(Delaunay 三角形分割・外接円・隣・勾配)。作ったあとは書き換えないので、
 * 複数のスレッドの [TerrainSurface] で共有できる([TerrainSurfaceCache])。
 */
internal class TerrainMesh(points: IntArray, val slopeMode: TerrainSlopeMode) {
    val count = points.size / 3

    // 座標は、いちばん小さい x・y を原点にした m 単位(整数の 1/16 なので、引き算に誤差は出ない)。
    val originUnitsX: Int
    val originUnitsY: Int
    val originX: Double
    val originY: Double
    val xs: DoubleArray
    val ys: DoubleArray
    val zs = DoubleArray(count) { points[it * 3 + 2] / TerrainData.Z_UNITS_PER_METRE }
    val spanX: Double
    val spanY: Double

    val triangles: IntArray
    val halfedges: IntArray
    val faces: Int
    val circleX: DoubleArray
    val circleY: DoubleArray
    val circleR2: DoubleArray

    /** 点ごとの Delaunay の隣([neighbourStart] から次の点の始まりまで)と、その辺を勾配に使うか。 */
    val neighbourStart: IntArray
    val neighbourList: IntArray
    val neighbourStable: BooleanArray

    /** 点ごとの勾配(x・y の順)。`local-hermite-v1` のときだけ求める(ほかは空)。 */
    val gradients: DoubleArray


    init {
        if (count < 3 || points.size % 3 != 0) throw TerrainDataException("制御点が少なすぎます")
        var minUx = Int.MAX_VALUE
        var minUy = Int.MAX_VALUE
        for (i in 0 until count) {
            minUx = min(minUx, points[i * 3])
            minUy = min(minUy, points[i * 3 + 1])
        }
        originUnitsX = minUx
        originUnitsY = minUy
        originX = minUx / TerrainData.XY_UNITS_PER_METRE
        originY = minUy / TerrainData.XY_UNITS_PER_METRE
        xs = DoubleArray(count) { (points[it * 3].toLong() - minUx) / TerrainData.XY_UNITS_PER_METRE }
        ys = DoubleArray(count) { (points[it * 3 + 1].toLong() - minUy) / TerrainData.XY_UNITS_PER_METRE }
        spanX = xs.max()
        spanY = ys.max()

        val delaunay = TerrainDelaunay(xs, ys)
        triangles = delaunay.triangles
        halfedges = delaunay.halfedges
        faces = triangles.size / 3
        circleX = DoubleArray(faces)
        circleY = DoubleArray(faces)
        circleR2 = DoubleArray(faces)
        for (f in 0 until faces) {
            val p = triangles[f * 3]
            val ax = xs[triangles[f * 3 + 1]] - xs[p]
            val ay = ys[triangles[f * 3 + 1]] - ys[p]
            val bx = xs[triangles[f * 3 + 2]] - xs[p]
            val by = ys[triangles[f * 3 + 2]] - ys[p]
            val det = 2 * (ax * by - ay * bx)
            val u = ax * ax + ay * ay
            val v = bx * bx + by * by
            val dx = (u * by - v * ay) / det
            val dy = (ax * v - bx * u) / det
            if (det != 0.0 && dx.isFinite() && dy.isFinite()) {
                circleX[f] = xs[p] + dx
                circleY[f] = ys[p] + dy
                circleR2[f] = dx * dx + dy * dy
            } else {
                // 面積 0 の三角形(通常はできない)。常に自然近傍の探索に含める。
                circleX[f] = xs[p]
                circleY[f] = ys[p]
                circleR2[f] = Double.POSITIVE_INFINITY
            }
        }

        // 辺ごとに 1 回だけ、両端の点の隣として登録する。
        neighbourStart = IntArray(count + 1)
        for (e in halfedges.indices) {
            val h = halfedges[e]
            if (h == -1 || e < h) {
                neighbourStart[triangles[e] + 1]++
                neighbourStart[triangles[next(e)] + 1]++
            }
        }
        for (i in 0 until count) neighbourStart[i + 1] += neighbourStart[i]
        neighbourList = IntArray(neighbourStart[count])
        neighbourStable = BooleanArray(neighbourStart[count])
        val fill = neighbourStart.copyOf(count)
        for (e in halfedges.indices) {
            val h = halfedges[e]
            if (h == -1 || e < h) {
                val a = triangles[e]
                val b = triangles[next(e)]
                val stable = stableEdge(e, h, a, b)
                neighbourList[fill[a]] = b
                neighbourStable[fill[a]++] = stable
                neighbourList[fill[b]] = a
                neighbourStable[fill[b]++] = stable
            }
        }
        // 番号の順に並べる(足し合わせる順を参照実装とそろえる)。
        for (i in 0 until count) {
            for (k in neighbourStart[i] + 1 until neighbourStart[i + 1]) {
                val id = neighbourList[k]
                val stable = neighbourStable[k]
                var j = k - 1
                while (j >= neighbourStart[i] && neighbourList[j] > id) {
                    neighbourList[j + 1] = neighbourList[j]
                    neighbourStable[j + 1] = neighbourStable[j]
                    j--
                }
                neighbourList[j + 1] = id
                neighbourStable[j + 1] = stable
            }
        }

        // 勾配は求める順によらないので、最初にすべて求めておく(共有しても書き換えない)。
        gradients = DoubleArray(if (slopeMode == TerrainSlopeMode.LOCAL_HERMITE) count * 2 else 0)
        if (slopeMode == TerrainSlopeMode.LOCAL_HERMITE) for (i in 0 until count) gradient(i)
    }

    /**
     * 辺 [e](点 [a]→[b]、反対向きの辺 [h])を勾配に使うか。辺の両側の三角形の外接円の中心(Voronoi 領域の辺の両端)が
     * 重なるなら、同じ円の上の 4 点の対角で、選び方が一意でないので使わない。凸包の辺は使う。
     */
    private fun stableEdge(e: Int, h: Int, a: Int, b: Int): Boolean {
        if (h == -1) return true
        val f = e / 3
        val g = h / 3
        val r2 = (xs[a] - xs[b]) * (xs[a] - xs[b]) + (ys[a] - ys[b]) * (ys[a] - ys[b])
        val dx = circleX[f] - circleX[g]
        val dy = circleY[f] - circleY[g]
        return !(dx * dx + dy * dy <= 1e-14 * max(r2, 1.0))
    }

    /** 点 [i] の勾配を求めて [gradients] に入れる。 */
    private fun gradient(i: Int) {
        var xx = 0.0
        var xy = 0.0
        var yy = 0.0
        var xz = 0.0
        var yz = 0.0
        var positive = false
        var negative = false
        for (m in neighbourStart[i] until neighbourStart[i + 1]) {
            if (!neighbourStable[m]) continue
            val j = neighbourList[m]
            val x = xs[j] - xs[i]
            val y = ys[j] - ys[i]
            val z = zs[j] - zs[i]
            val r2 = x * x + y * y
            if (r2 <= 0) continue
            val w = 1 / r2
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
        if (positive && negative) {
            val ridge = (xx + yy) * 1e-12
            xx += ridge
            yy += ridge
            val d = xx * yy - xy * xy
            if (d > 1e-20) {
                gx = (yy * xz - xy * yz) / d
                gy = (xx * yz - xy * xz) / d
            }
        }
        gradients[i * 2] = gx
        gradients[i * 2 + 1] = gy
    }

    private fun next(e: Int) = e / 3 * 3 + (e + 1) % 3
}


/**
 * 1 つのレベルの地形タイルから、緯度経度の標高を出す。タイルごとの補間の準備は [cacheTiles] 枚まで覚えておく。
 * 標高の戻し方はレベルの [TerrainLevel.slopeMode] に従う。
 * [shared] を渡すと、補間の準備(三角形分割など)をほかの [TerrainElevation](別のスレッドのものも)と共有し、
 * 同じタイルの準備を作り直さない。
 */
class TerrainElevation(
    private val store: TerrainControlStore,
    private val level: TerrainLevel,
    private val cacheTiles: Int = 16,
    private val shared: TerrainSurfaceCache? = null,
) {
    private val z = level.z
    private val side = TerrainData.WORLD_WIDTH_METRES / (1L shl z)
    private val lastIndex = (1 shl z) - 1
    private var lastKey: TerrainTileKey? = null
    private var lastSurface: TerrainSurface? = null

    private val surfaces = object : LinkedHashMap<TerrainTileKey, TerrainSurface?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TerrainTileKey, TerrainSurface?>?) = size > cacheTiles
    }

    /** 緯度経度の標高(m)。タイルが無い・点の外側なら null。 */
    @Synchronized
    fun elevationM(lat: Double, lon: Double): Double? {
        val x = TerrainData.worldX(lon)
        val y = TerrainData.worldY(lat)
        // 格子の隣の点も同じタイルなら、キーの生成と履歴の更新を省く。欠損も再利用する。
        val column = (x / side).toInt().coerceIn(0, lastIndex)
        val row = (y / side).toInt().coerceIn(0, lastIndex)
        val last = lastKey
        if (last != null && last.x == column && last.y == row) return lastSurface?.elevationAt(x, y)
        val key = TerrainTileKey(z, column, row)
        val surface = if (surfaces.containsKey(key)) {
            surfaces[key]
        } else {
            surfaceOf(key).also { surfaces[key] = it }
        }
        if (cacheTiles > 0) {
            lastKey = key
            lastSurface = surface
        }
        return surface?.elevationAt(x, y)
    }

    private fun surfaceOf(key: TerrainTileKey): TerrainSurface? {
        val cache = shared ?: return store.points(key)?.let { TerrainSurface(it, level.slopeMode) }
        return cache.mesh(key, level.slopeMode) { store.points(key)?.let { TerrainMesh(it, level.slopeMode) } }?.let { TerrainSurface(it) }
    }
}

/**
 * 地形タイルごとの補間の準備(三角形分割・外接円・隣・勾配)を、複数の [TerrainElevation] で共有する。
 * 最近使った [capacity] 枚まで覚えておく。複数のスレッドから同時に使える。同じタイルを同時に求められたときも、
 * 準備は 1 回だけ作る(ほかのスレッドはでき上がるのを待つ)。
 */
class TerrainSurfaceCache(private val capacity: Int = 64) {
    private class Entry(build: () -> TerrainMesh?) {
        val mesh: TerrainMesh? by lazy(LazyThreadSafetyMode.SYNCHRONIZED, build)
    }

    private val entries = object : LinkedHashMap<Pair<TerrainTileKey, TerrainSlopeMode>, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<TerrainTileKey, TerrainSlopeMode>, Entry>?) =
            size > capacity
    }

    /** 準備を作った回数(テスト用)。 */
    internal val builds = java.util.concurrent.atomic.AtomicInteger()

    /** タイル [key] の準備。覚えていなければ [build] で作る。タイルが無ければ null。作れなければ例外(次はまた作る)。 */
    internal fun mesh(key: TerrainTileKey, slopeMode: TerrainSlopeMode, build: () -> TerrainMesh?): TerrainMesh? {
        val entry = synchronized(entries) {
            entries.getOrPut(key to slopeMode) { Entry { builds.incrementAndGet(); build() } }
        }
        return entry.mesh
    }
}
