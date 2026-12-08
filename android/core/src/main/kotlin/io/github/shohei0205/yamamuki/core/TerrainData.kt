// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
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
    /** 地形のデータセットの種類(datasets の kind)。 */
    const val DATASET_KIND = "terrain"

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
    fun tileOf(z: Int, lat: Double, lon: Double): TerrainTileKey {
        val side = WORLD_WIDTH_METRES / (1L shl z)
        val n = (1 shl z) - 1
        return TerrainTileKey(
            z,
            (worldX(lon) / side).toInt().coerceIn(0, n),
            (worldY(lat) / side).toInt().coerceIn(0, n),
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
                val one = ((bytes[(bit ushr 3).toInt()].toInt() ushr (bit and 7).toInt()) and 1) == 1
                bit++
                if (one) return zeros
                zeros++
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
    private val cache = object : LinkedHashMap<TerrainTileKey, IntArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TerrainTileKey, IntArray>?) = size > cacheTiles
    }

    /** [key] の制御点。タイルが無ければ null。 */
    @Synchronized
    fun points(key: TerrainTileKey): IntArray? {
        cache[key]?.let { return it }
        val tiles = HashMap<TerrainTileKey, TerrainControlTile>()
        if (!collect(key, 0, tiles, HashSet())) return null
        return restore(key, tiles)
    }

    /** 依存するタイルを読み、深さと数の上限を確かめる。見つからない親があれば例外にする。 */
    private fun collect(
        key: TerrainTileKey,
        depth: Int,
        tiles: MutableMap<TerrainTileKey, TerrainControlTile>,
        deps: MutableSet<TerrainTileKey>,
    ): Boolean {
        if (depth > TerrainData.MAX_PARENT_DEPTH) throw TerrainDataException("地形タイル $key の親をたどる深さが上限を超えます")
        deps += key
        if (deps.size > TerrainData.MAX_DEPENDENCIES) throw TerrainDataException("地形タイル $key の依存するタイルが多すぎます")
        val tile = tiles[key] ?: run {
            val bytes = load(key) ?: return false
            TerrainData.parseTile(key, bytes).also { tiles[key] = it }
        }
        for (parent in tile.parents) {
            if (!collect(parent, depth + 1, tiles, deps)) throw TerrainDataException("地形タイル $key の親 $parent がありません")
        }
        return true
    }

    private fun restore(key: TerrainTileKey, tiles: Map<TerrainTileKey, TerrainControlTile>): IntArray {
        cache[key]?.let { return it }
        val tile = tiles.getValue(key)
        val parents = tile.parents.map { restore(it, tiles) }
        return TerrainData.decodePoints(tile, parents).also { cache[key] = it }
    }
}

/**
 * 制御点から標高を戻す。[slopeMode] が [TerrainSlopeMode.SIBSON] なら Sibson 補間(自然近傍補間)、
 * [TerrainSlopeMode.LOCAL_HERMITE] なら、それを各点の勾配で滑らかにした `local-hermite-v1`。
 *
 * Sibson 補間は、点を加えたときにできる新しい Voronoi 領域が、元の各点の領域から奪う面積の割合を重みにして
 * 標高を平均する。新しい領域は、近い点から順に半平面で切って作る。領域の頂点までの最大距離を R とすると、
 * 2R より遠い点は領域にも重みにも影響しないので、2R までの点を集めた時点で正確な値になる。
 *
 * `local-hermite-v1` は、重み w_i・点 p_i・標高 z_i・勾配 g_i・距離 r_i から、H0=Σw_i z_i、D=Σw_i/r_i、
 * α=(Σw_i r_i)/D、β=Σw_i r_i²、T=Σ(w_i/r_i)(z_i+g_i·(q−p_i)) として (αH0+βT/D)/(α+β) を返す。
 * 勾配は、その点の Voronoi 領域と辺を共有する点(Delaunay の隣)から、距離の二乗の逆数を重みにした
 * 最小二乗法で求める。山頂・窪地(隣がすべて高い・低い)では 0。長さ 0 の辺(同じ円の上の 4 点の対角)は使わない。
 */
class TerrainSurface(points: IntArray, private val slopeMode: TerrainSlopeMode = TerrainSlopeMode.SIBSON) {
    private val count = points.size / 3
    private val xs = DoubleArray(count) { points[it * 3] / TerrainData.XY_UNITS_PER_METRE }
    private val ys = DoubleArray(count) { points[it * 3 + 1] / TerrainData.XY_UNITS_PER_METRE }
    private val zs = DoubleArray(count) { points[it * 3 + 2] / TerrainData.Z_UNITS_PER_METRE }
    private val minX = xs.minOrNull() ?: 0.0
    private val minY = ys.minOrNull() ?: 0.0
    private val maxX = xs.maxOrNull() ?: 0.0
    private val maxY = ys.maxOrNull() ?: 0.0
    private val cell: Double
    private val columns: Int
    private val rows: Int
    private val cellStart: IntArray
    private val cellPoints: IntArray

    /** 点ごとの勾配(x・y の順)。求めていない点は NaN。 */
    private val gradients = DoubleArray(count * 2) { Double.NaN }

    init {
        if (count < 3 || points.size % 3 != 0) throw TerrainDataException("制御点が少なすぎます")
        val area = max((maxX - minX) * (maxY - minY), 1.0)
        cell = max(sqrt(area / count) * 2, 1.0)
        columns = ((maxX - minX) / cell).toInt() + 1
        rows = ((maxY - minY) / cell).toInt() + 1
        val counts = IntArray(columns * rows + 1)
        val cellOf = IntArray(count) { cellIndex(xs[it], ys[it]) }
        for (c in cellOf) counts[c + 1]++
        for (i in 1 until counts.size) counts[i] += counts[i - 1]
        cellStart = counts.copyOf()
        cellPoints = IntArray(count)
        val next = counts.copyOf()
        for (i in 0 until count) cellPoints[next[cellOf[i]]++] = i
    }

    private fun cellIndex(x: Double, y: Double): Int {
        val c = ((x - minX) / cell).toInt().coerceIn(0, columns - 1)
        val r = ((y - minY) / cell).toInt().coerceIn(0, rows - 1)
        return r * columns + c
    }

    /** 地形の座標([TerrainData.worldX] / [TerrainData.worldY]、m)での標高(m)。点の外側なら null。 */
    fun elevationAt(x: Double, y: Double): Double? {
        if (x < minX || x > maxX || y < minY || y > maxY) return null
        var radius = cell * 1.5
        val maxRadius = abs(maxX - minX) + abs(maxY - minY) + cell
        while (true) {
            val near = nearPoints(x, y, radius)
            for (i in near) if (xs[i] == x && ys[i] == y) return zs[i]
            // 新しい点の Voronoi 領域。最初は十分大きな正方形にしておく。全部の点を見ても閉じないときは、
            // 外周がほぼ一直線で領域が遠くまで伸びている場合があるので、外枠を十分に遠くして確かめる。
            val box = if (radius > maxRadius) maxRadius * 1e6 else radius * 4
            var poly = square(box)
            for (i in near) {
                val px = xs[i] - x
                val py = ys[i] - y
                poly = clip(poly, px, py, (px * px + py * py) / 2)
            }
            val reach = reach(poly)
            val touchesBox = reach >= box * 0.999
            val basis = when {
                !touchesBox && reach * 2 <= radius -> weights(x, y, poly, naturalNeighbours(x, y, poly, near.filter { dist(it, x, y) <= reach * 2 + 1e-9 }))
                radius > maxRadius -> if (touchesBox) return null else weights(x, y, poly, naturalNeighbours(x, y, poly, near))
                else -> {
                    radius *= 2
                    continue
                }
            }
            if (basis.isEmpty()) return null
            return when (slopeMode) {
                TerrainSlopeMode.SIBSON -> basis.sumOf { (i, w) -> w * zs[i] }
                TerrainSlopeMode.LOCAL_HERMITE -> hermite(x, y, basis)
            }
        }
    }

    /**
     * [near] のうち、新しい点の Voronoi 領域 [cellPoly] の辺を作る点(自然近傍)。領域の頂点が垂直二等分線の上にある点を残す。
     * 新しい領域の中で最も近い元の点は自然近傍のどれかなので、重みは自然近傍だけで求めても変わらない。
     * 余分に残しても重みが 0 になるだけなので、判定は誤差に余裕を持たせる。
     */
    private fun naturalNeighbours(x: Double, y: Double, cellPoly: List<DoubleArray>, near: List<Int>): List<Int> = near.filter { i ->
        val px = xs[i] - x
        val py = ys[i] - y
        val c = (px * px + py * py) / 2
        val tolerance = NEIGHBOUR_TOLERANCE * (c + 1.0)
        cellPoly.any { v -> abs(px * v[0] + py * v[1] - c) <= tolerance }
    }

    private fun dist(i: Int, x: Double, y: Double) = sqrt((xs[i] - x) * (xs[i] - x) + (ys[i] - y) * (ys[i] - y))

    /** Sibson の重み(合計 1)。重みが 0 の点は入れない。 */
    private fun weights(x: Double, y: Double, cellPoly: List<DoubleArray>, near: List<Int>): List<Pair<Int, Double>> {
        var total = 0.0
        val areas = ArrayList<Pair<Int, Double>>()
        for (v in near) {
            val vx = xs[v] - x
            val vy = ys[v] - y
            var poly = cellPoly
            for (u in near) {
                if (u == v || poly.isEmpty()) continue
                val ux = xs[u] - x
                val uy = ys[u] - y
                // v の方が u より近い側だけを残す。
                poly = clip(poly, ux - vx, uy - vy, (ux * ux + uy * uy - vx * vx - vy * vy) / 2)
            }
            val area = area(poly)
            if (area > 0) {
                total += area
                areas += v to area
            }
        }
        return if (total > 0) areas.map { (v, a) -> v to a / total } else emptyList()
    }

    /** `local-hermite-v1` の標高。計算の誤差を抑えるため、最初の点の標高を引いてから足し合わせる。 */
    private fun hermite(x: Double, y: Double, basis: List<Pair<Int, Double>>): Double? {
        val base = zs[basis[0].first]
        var original = 0.0
        var tangent = 0.0
        var den = 0.0
        var alpha = 0.0
        var beta = 0.0
        for ((i, w) in basis) {
            val dx = xs[i] - x
            val dy = ys[i] - y
            val r2 = dx * dx + dy * dy
            if (r2 < 1e-16) return zs[i]
            val r = sqrt(r2)
            val inverse = w / r
            gradient(i)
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

    /** 点 [i] の勾配を求めて [gradients] に入れる。 */
    private fun gradient(i: Int) {
        if (!gradients[i * 2].isNaN()) return
        var xx = 0.0
        var xy = 0.0
        var yy = 0.0
        var xz = 0.0
        var yz = 0.0
        var positive = false
        var negative = false
        for (j in neighbours(i)) {
            val x = xs[j] - xs[i]
            val y = ys[j] - ys[i]
            val z = zs[j] - zs[i]
            val w = 1 / (x * x + y * y)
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

    /** 点 [i] の Voronoi 領域と、長さのある辺を共有する点(Delaunay の隣)。 */
    private fun neighbours(i: Int): List<Int> {
        val px = xs[i]
        val py = ys[i]
        var radius = cell * 1.5
        val maxRadius = abs(maxX - minX) + abs(maxY - minY) + cell
        while (true) {
            val near = nearPoints(px, py, radius).filter { it != i && (xs[it] != px || ys[it] != py) }
            val (poly, sites) = cellOf(px, py, near, radius * 4)
            val reach = reach(poly)
            // 領域が閉じていて、2R までの点を見たら決まる。
            if (reach < radius * 4 * 0.999 && reach * 2 <= radius) return edgeSites(poly, sites, px, py)
            if (radius > maxRadius) {
                // 外周の点は領域が閉じない。並びがほぼ一直線の外周では、隣との辺がはるか遠くにあるので、
                // 全部の点を見たうえで、外枠を十分に遠くして辺を拾う。
                val (far, farSites) = cellOf(px, py, near, maxRadius * 1e6)
                return edgeSites(far, farSites, px, py)
            }
            radius *= 2
        }
    }

    /**
     * 点 (px, py) の Voronoi 領域を、一辺 2×[half] の正方形から [near] の各点との垂直二等分線で切って作る。
     * 頂点(px, py を原点とする座標)と、その頂点から出る辺を作った点(外枠は -1)を返す。
     */
    private fun cellOf(px: Double, py: Double, near: List<Int>, half: Double): Pair<List<DoubleArray>, IntArray> {
        var poly = square(half)
        var sites = IntArray(4) { -1 }
        for (j in near) {
            val dx = xs[j] - px
            val dy = ys[j] - py
            val c = (dx * dx + dy * dy) / 2
            val nextPoly = ArrayList<DoubleArray>(poly.size + 1)
            val nextSites = ArrayList<Int>(poly.size + 1)
            for (k in poly.indices) {
                val s = poly[k]
                val e = poly[(k + 1) % poly.size]
                val ds = dx * s[0] + dy * s[1] - c
                val de = dx * e[0] + dy * e[1] - c
                if (ds <= 0) {
                    nextPoly += s
                    nextSites += sites[k]
                }
                if ((ds <= 0) != (de <= 0)) {
                    val t = ds / (ds - de)
                    nextPoly += doubleArrayOf(s[0] + t * (e[0] - s[0]), s[1] + t * (e[1] - s[1]))
                    // 外へ出るところからは切った線(点 j との二等分線)、入るところからは元の辺が続く。
                    nextSites += if (ds <= 0) j else sites[k]
                }
            }
            poly = nextPoly
            sites = nextSites.toIntArray()
        }
        return poly to sites
    }

    /** 領域の辺のうち、長さのあるものを作った点。長さ 0 の辺(同じ円の上の 4 点の対角)と外枠は除く。 */
    private fun edgeSites(poly: List<DoubleArray>, sites: IntArray, px: Double, py: Double): List<Int> {
        val out = LinkedHashSet<Int>()
        for (k in poly.indices) {
            val j = sites[k]
            if (j < 0) continue
            val a = poly[k]
            val b = poly[(k + 1) % poly.size]
            val r2 = (xs[j] - px) * (xs[j] - px) + (ys[j] - py) * (ys[j] - py)
            val ex = b[0] - a[0]
            val ey = b[1] - a[1]
            if (ex * ex + ey * ey > 1e-14 * max(r2, 1.0)) out += j
        }
        return out.toList()
    }

    private fun nearPoints(x: Double, y: Double, radius: Double): List<Int> {
        val c0 = ((x - radius - minX) / cell).toInt().coerceIn(0, columns - 1)
        val c1 = ((x + radius - minX) / cell).toInt().coerceIn(0, columns - 1)
        val r0 = ((y - radius - minY) / cell).toInt().coerceIn(0, rows - 1)
        val r1 = ((y + radius - minY) / cell).toInt().coerceIn(0, rows - 1)
        val out = ArrayList<Int>()
        for (r in r0..r1) for (c in c0..c1) {
            val index = r * columns + c
            for (k in cellStart[index] until cellStart[index + 1]) {
                val i = cellPoints[k]
                if (dist(i, x, y) <= radius) out += i
            }
        }
        out.sortBy { dist(it, x, y) }
        return out
    }

    private companion object {
        /** 自然近傍の判定の誤差の余裕(垂直二等分線の式の値に対する比)。 */
        const val NEIGHBOUR_TOLERANCE = 1e-7

        fun square(half: Double) =
            listOf(doubleArrayOf(-half, -half), doubleArrayOf(half, -half), doubleArrayOf(half, half), doubleArrayOf(-half, half))

        /** 原点から多角形の頂点までの最大距離。 */
        fun reach(poly: List<DoubleArray>): Double {
            var reach = 0.0
            for (v in poly) reach = max(reach, v[0] * v[0] + v[1] * v[1])
            return sqrt(reach)
        }

        /** a·p ≦ c の側を残す(Sutherland–Hodgman)。 */
        fun clip(poly: List<DoubleArray>, a: Double, b: Double, c: Double): List<DoubleArray> {
            if (poly.isEmpty()) return poly
            val out = ArrayList<DoubleArray>(poly.size + 1)
            var s = poly.last()
            var ds = a * s[0] + b * s[1] - c
            for (e in poly) {
                val de = a * e[0] + b * e[1] - c
                if ((ds <= 0) != (de <= 0)) {
                    val t = ds / (ds - de)
                    out += doubleArrayOf(s[0] + t * (e[0] - s[0]), s[1] + t * (e[1] - s[1]))
                }
                if (de <= 0) out += e
                s = e
                ds = de
            }
            return out
        }

        fun area(poly: List<DoubleArray>): Double {
            var a = 0.0
            for (i in poly.indices) {
                val p = poly[i]
                val q = poly[(i + 1) % poly.size]
                a += p[0] * q[1] - q[0] * p[1]
            }
            return abs(a) / 2
        }
    }
}

/**
 * 1 つのレベルの地形タイルから、緯度経度の標高を出す。タイルごとの補間の準備は [cacheTiles] 枚まで覚えておく。
 * 標高の戻し方はレベルの [TerrainLevel.slopeMode] に従う。
 */
class TerrainElevation(
    private val store: TerrainControlStore,
    private val level: TerrainLevel,
    private val cacheTiles: Int = 16,
) {
    private val z = level.z

    private val surfaces = object : LinkedHashMap<TerrainTileKey, TerrainSurface?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TerrainTileKey, TerrainSurface?>?) = size > cacheTiles
    }

    /** 緯度経度の標高(m)。タイルが無い・点の外側なら null。 */
    @Synchronized
    fun elevationM(lat: Double, lon: Double): Double? {
        val key = TerrainData.tileOf(z, lat, lon)
        val surface = if (surfaces.containsKey(key)) {
            surfaces[key]
        } else {
            store.points(key)?.let { TerrainSurface(it, level.slopeMode) }.also { surfaces[key] = it }
        }
        return surface?.elevationAt(TerrainData.worldX(lon), TerrainData.worldY(lat))
    }
}
