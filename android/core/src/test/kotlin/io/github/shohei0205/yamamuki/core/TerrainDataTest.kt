// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import java.util.Base64
import kotlin.math.abs
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 地形データ(natural-controls-v1)の読み込みと標高の補間。
 * 期待値は yamamuki-data の参照実装(Rust の terrain/common)で計算した値。整数ストリームと小さなタイルはコミット bf20994、
 * 実データと標高の補間は 19b8b1c(#121)。
 */
class TerrainDataTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // region 整数ストリーム

    /** 参照実装の符号化器が出したバイト列と、その元の値。FOR・ゼロ連続・Rice のブロックを含む。 */
    private val streams = listOf(
        listOf(0L, 0, 0) to "0303000000",
        listOf(5L, -3, 7, 100, -100) to "0508010b060fc901c801",
        listOf(0L, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 0, 0) to "0e06010008070005",
        List(130) { i -> if (i % 9 == 0) 2000L else (i % 3).toLong() } to
            "8201ac0101a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305" +
            "a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305" +
            "a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305a11f03050001030500010305" +
            "a11f03050001030500010305a11f03050001030500010305a11f030400000202",
        List(300) { i -> ((i * 37) % 23).toLong() - 11 } to
            "ac0253001505c095a9c2337409782a1b11d9466402ae4c159ea14bc053d988c83622137065aaf00c5d029eca4644b6119980" +
            "2b538567e812f0543622b28dc8045c992a3c439780a7b211916d4426e0ca54e119ba043c53001505958d886c23320157a60a" +
            "cfd025e0a96c44641b9109b8325578862e014f652322db884cc095a9c2337409782a1b11d9466402ae4c159ea14bc053d988" +
            "c83622137065aaf00c5d029eca4644b61199802b1f001505538567e812f0543622b28dc8045c992a3c439780a7b211916d442600",
    )

    @Test
    fun readsPackedValuesAcrossByteBoundaries() {
        // 17 ビットの値を開始位置 0〜7 で読み、最後はちょうど 3 バイトを使う。
        val packed = hex("081400001100000200fcff07007800007d400e8cffff")
        assertContentEquals(longArrayOf(0, 1, 131071, 65536, 7, 1000, 12345, 131071), TerrainData.decodeStream(packed, 8))
        // 0 が 9 個続く。最後の 1 が有効範囲の外なら受け付けない。
        assertContentEquals(longArrayOf(-5), TerrainData.decodeStream(hex("010502000a0002"), 1))
        assertFailsWith<TerrainDataException> { TerrainData.decodeStream(hex("01050200090002"), 1) }
    }

    @Test
    fun decodesStreamsOfReferenceEncoder() {
        for ((values, bytes) in streams) {
            assertContentEquals(values.toLongArray(), TerrainData.decodeStream(hex(bytes), 1000), bytes)
        }
    }

    @Test
    fun rejectsBrokenStreams() {
        for ((_, s) in streams) {
            val bytes = hex(s)
            // 途中で切れたもの・余分なバイトが付いたもの
            for (n in 0 until bytes.size) assertFailsWith<TerrainDataException> { TerrainData.decodeStream(bytes.copyOf(n), 1000) }
            assertFailsWith<TerrainDataException> { TerrainData.decodeStream(bytes + 0, 1000) }
        }
        // 個数が上限を超える
        assertFailsWith<TerrainDataException> { TerrainData.decodeStream(hex("0303000000"), 2) }
        // 未知の方式
        assertFailsWith<TerrainDataException> { TerrainData.decodeStream(hex("0303030000"), 10) }
    }

    // endregion

    // region タイルと親

    /** 独立タイル(NQC1、12 点)と、それを親にする差分タイル(NDC1、継承 8 点・新規 4 点)。参照実装で作った。 */
    private val parentKey = TerrainTileKey(9, 453, 202)
    private val childKey = TerrainTileKey(10, 906, 404)
    private val parentBlob = hex(
        "4e545331c0bbcb214079140f0c00000000000000ef582157b1ac91bdb5246496d49688188f06d237d883c2e57d635aea4b2ecea8" +
            "670000004e5143310c000000000000000c0000000000803d0000003e180000000c1600ef2e0c8c0afaa00ffa0000faa00ffa00" +
            "00faa00ffa120000000c100100010f0f0fb7140f0f0fb7140f0f0f190000000c1700700d081f000003c000240006f000244005c0001bc003",
    )
    private val childBlob = hex(
        "4e545331b4bdcb21d07a140f0c00000001000000463e7f7089a23eec6f41fc6d2b1a241b24b7029d747e20b408a1f91e7d252327" +
            "09000000c5010000ca000000700000004e4443310c00000001000000040000000000803d0000003e070000000c050000012409" +
            "05000000080300000009000000080700090428ba010c0a00000008080009056098c49eac0a000000040800f4030800fafafa0a" +
            "000000040800e702075a00000009000000040701d38c01050505",
    )
    private val childPoints = intArrayOf(
        567002700, 253000021, 8739, 566999700, 253000000, 7998, 567000750, 253000310, 9001,
        567000700, 253001335, 10201, 567002700, 253002677, 19180, 567001250, 253000130, 9003,
        567002700, 253001349, 12431, 567001700, 253000014, 8314, 567001750, 252999950, 9005,
        567000700, 253002663, 15429, 566999700, 253001328, 9392, 567002250, 252999770, 9007,
    )

    @Test
    fun restoresDeltaTileFromParent() {
        val loaded = mutableListOf<TerrainTileKey>()
        val store = TerrainControlStore { key ->
            loaded += key
            mapOf(parentKey to parentBlob, childKey to childBlob)[key]
        }
        val child = TerrainData.parseTile(childKey, childBlob)
        assertEquals(listOf(parentKey), child.parents)
        assertEquals(12, child.count)
        assertContentEquals(childPoints, store.points(childKey))
        assertEquals(12 * 3, store.points(parentKey)!!.size)
        assertEquals(listOf(childKey, parentKey), loaded, "戻した点は覚えておき、読み直さない")
        assertNull(store.points(TerrainTileKey(10, 0, 0)), "無いタイルは null")
    }

    @Test
    fun cachedParentIsNotReadAgain() {
        val loaded = mutableListOf<TerrainTileKey>()
        val store = TerrainControlStore(cacheTiles = 1) { key ->
            loaded += key
            mapOf(parentKey to parentBlob, childKey to childBlob)[key]
        }
        assertNotNull(store.points(parentKey))
        assertContentEquals(childPoints, store.points(childKey))
        assertEquals(listOf(parentKey, childKey), loaded)
        assertNotNull(store.points(parentKey))
        assertEquals(listOf(parentKey, childKey, parentKey), loaded)
    }

    @Test
    fun rejectsMissingParentAndBrokenHash() {
        assertFailsWith<TerrainDataException> { TerrainControlStore { if (it == childKey) childBlob else null }.points(childKey) }
        val broken = childBlob.copyOf().also { it[20] = (it[20] + 1).toByte() } // 点の SHA-256 を変える
        assertFailsWith<TerrainDataException> {
            TerrainControlStore { mapOf(parentKey to parentBlob, childKey to broken)[it] }.points(childKey)
        }
        val truncated = childBlob.copyOf(childBlob.size - 1)
        assertFailsWith<TerrainDataException> { TerrainData.parseTile(childKey, truncated) }
        // 親は自身より粗いズームでなければならない
        assertFailsWith<TerrainDataException> { TerrainData.parseTile(TerrainTileKey(9, 453, 202), childBlob) }
    }

    // endregion

    // region 実データ(国土地理院の標高から作った gsi-terrain、Pre-release gsi-terrain-20261204T232102Z-47445993359-1)

    /**
     * 富士山を含むタイル 9/453/202(独立・Zstandard の NQZ1、4,407 点)と、差分タイル 10/878/429
     * (NDZ1、446 点)とその親 4 枚(NQC1 と NQZ1)。1 行に「z/x/y BLOB の Base64」。
     */
    private val realTiles: Map<TerrainTileKey, ByteArray> by lazy {
        val text = TerrainDataTest::class.java.getResource("/terrain/gsi-terrain-20261204.txt")!!.readText()
        text.lines().filter { it.isNotBlank() }.associate {
            val (key, blob) = it.split(" ")
            val (z, x, y) = key.split("/").map(String::toInt)
            TerrainTileKey(z, x, y) to Base64.getDecoder().decode(blob)
        }
    }
    private val fujiKey = TerrainTileKey(9, 453, 202)
    private val fujiTile get() = realTiles.getValue(fujiKey)
    private val fujiPoints by lazy { TerrainData.decodePoints(TerrainData.parseTile(fujiKey, fujiTile), emptyList()) }
    private val childKey10 = TerrainTileKey(10, 878, 429)

    @Test
    fun decodesRealTiles() {
        assertEquals(4407, fujiPoints.size / 3)
        assertContentEquals(intArrayOf(567303929, 252969033, 2538), fujiPoints.copyOfRange(0, 3))
        // 親 4 枚をたどる差分タイル
        val child = assertNotNull(TerrainControlStore { realTiles[it] }.points(childKey10))
        assertEquals(446, child.size / 3)
        assertContentEquals(intArrayOf(550393913, 269275077, 27), child.copyOfRange(0, 3))
    }

    @Test
    fun rejectsBrokenZstdBodies() {
        // 本文は 56 バイト目から。24 バイト目がブロックの log2、25〜27 が予約、28〜31 が展開後の長さ、32 からがフレーム。
        fun broken(at: Int, value: Int) = fujiTile.copyOf().also { it[56 + at] = value.toByte() }
        val cases = listOf(broken(24, 8), broken(25, 1), broken(28, fujiTile[56 + 28] + 1), broken(40, fujiTile[56 + 40] + 1))
        for (bytes in cases) {
            assertFailsWith<TerrainDataException> { TerrainData.decodePoints(TerrainData.parseTile(fujiKey, bytes), emptyList()) }
        }
    }

    /** 参照実装(コミット 19b8b1c の natural_regional_surface・local_slope)で出した、位置と Sibson・local-hermite-v1 の値。 */
    private val fujiExpected = listOf(
        listOf(35497521.6375, 15880762.95, 381.040506447, 354.821091685),
        listOf(35517145.3, 15900369.0125, 152.141723416, 142.652165276),
        listOf(35536768.9625, 15919975.075, -88.264377426, -95.124492488),
        listOf(35496132.943183, 15849982.185214, 224.060213227, 198.864231528),
        listOf(35480571.869864024, 15824514.478267122, 3772.894317060, 3773.996931162), // 富士山頂
    )

    @Test
    fun matchesClippedAreasOnFujiSlope() {
        // 富士山頂付近から斜面に沿って、従来の多角形を切る方法で求めた標高。
        val sibson = TerrainSurface(fujiPoints)
        val hermite = TerrainSurface(fujiPoints, TerrainSlopeMode.LOCAL_HERMITE)
        val s = listOf(3772.889169284, 3228.724026030, 2711.134017688, 2266.573915002, 1931.631982983, 1650.612402257)
        val h = listOf(3773.996928753, 3321.918325457, 2724.990881405, 2328.636456017, 1935.108871475, 1678.060260211)
        for (k in s.indices) {
            val x = 35480571.875 + 1234.5 * k
            val y = 15824514.5 + 876.25 * k
            assertEquals(s[k], assertNotNull(sibson.elevationAt(x, y)), 1e-6)
            assertEquals(h[k], assertNotNull(hermite.elevationAt(x, y)), 1e-6)
        }
    }

    @Test
    fun squareWithSharedCircumcenter() {
        // 4 点が同じ円周上にあり、対角線の両側の外心が一致する。右上の点だけが 100 m。
        val surface = TerrainSurface(intArrayOf(0, 0, 0, 160, 0, 0, 160, 160, 800, 0, 160, 0))
        for (x in listOf(0.0, 1e-9, 1.0, 5.0, 9.0, 10.0)) {
            for (y in listOf(0.0, 2.0, 5.0, 10.0)) {
                assertEquals(x * y, assertNotNull(surface.elevationAt(x, y)), 1e-6)
            }
        }
    }

    @Test
    fun interpolatesLikeReference() {
        val sibson = TerrainSurface(fujiPoints)
        val hermite = TerrainSurface(fujiPoints, TerrainSlopeMode.LOCAL_HERMITE)
        for ((x, y, s, h) in fujiExpected) {
            val a = assertNotNull(sibson.elevationAt(x, y))
            assertTrue(abs(a - s) < 1e-5, "Sibson で ($x, $y) は $s m のはずが $a m")
            val b = assertNotNull(hermite.elevationAt(x, y))
            assertTrue(abs(b - h) < 1e-5, "local-hermite-v1 で ($x, $y) は $h m のはずが $b m")
        }
        // 制御点の上では、その点の標高そのもの
        assertEquals(2538 / 8.0, hermite.elevationAt(567303929 / 16.0, 252969033 / 16.0))
        // 点の外側は null
        assertNull(hermite.elevationAt(0.0, 0.0))
        // 差分タイルでも同じ
        val child = TerrainSurface(TerrainControlStore { realTiles[it] }.points(childKey10)!!, TerrainSlopeMode.LOCAL_HERMITE)
        val c = assertNotNull(child.elevationAt(34267197.675, 16700057.45))
        assertTrue(abs(c - -1607.635070648) < 1e-5, "差分タイルの値 $c m")
    }

    @Test
    fun elevationByLatLon() {
        val level = TerrainLevel(9, 9, 156.25, 156.25, TerrainSlopeMode.LOCAL_HERMITE)
        val elevation = TerrainElevation(TerrainControlStore { if (it == fujiKey) fujiTile else null }, level)
        val fuji = assertNotNull(elevation.elevationM(35.3606, 138.7274))
        assertTrue(abs(fuji - 3773.996931162) < 1e-5, "富士山頂 $fuji m")
        assertEquals(fuji, elevation.elevationM(35.3606, 138.7274))
        assertNull(elevation.elevationM(43.0, 141.0), "タイルが無い場所は null")
        assertNull(elevation.elevationM(43.001, 141.001))
        assertEquals(fuji, elevation.elevationM(35.3606, 138.7274))
    }

    @Test
    fun sharedSurfacesGiveTheSameElevations() {
        val level = TerrainLevel(9, 9, 156.25, 156.25, TerrainSlopeMode.LOCAL_HERMITE)
        val store = TerrainControlStore { if (it == fujiKey) fujiTile else null }
        val alone = TerrainElevation(store, level)
        val shared = TerrainSurfaceCache()
        // 富士山のまわりの格子の点を、4 つのスレッドで分けて求める。
        val points = (0 until 40).flatMap { i -> (0 until 40).map { j -> (35.30 + i * 0.003) to (138.66 + j * 0.003) } }
        val expected = points.map { (lat, lon) -> alone.elevationM(lat, lon) }
        val results = arrayOfNulls<Double>(points.size)
        val threads = (0 until 4).map { w ->
            Thread {
                val elevation = TerrainElevation(store, level, shared = shared)
                for (k in w until points.size step 4) results[k] = elevation.elevationM(points[k].first, points[k].second)
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        assertEquals(expected, results.toList(), "準備を共有しても、同じ標高になる")
        assertEquals(1, shared.builds.get(), "同じタイルの準備は 1 回だけ作る")
    }

    // endregion

    // region SQLite の値の確認

    /** Pre-release(gsi-terrain-20261204T232102Z-47445993359-1)の terrain_levels の z9 の設定。 */
    private val z9Settings =
        """{"anchor":true,"encoding":"natural-controls-v1","errorDownMetres":156.25,"errorReference":"smoothed-dem",""" +
            """"errorUpMetres":156.25,"heightStepMetres":0.125,"interpolation":"sibson","maxDependencies":16,"maxParentDepth":2,""" +
            """"slopeMode":"local-hermite-v1","xyStepMetres":0.0625}"""

    @Test
    fun parsesLevelSettings() {
        assertEquals(TerrainLevel(9, 9, 156.25, 156.25, TerrainSlopeMode.LOCAL_HERMITE), TerrainData.parseLevel(9, 9, z9Settings))
        // slopeMode・errorReference の無い、以前の Draft の設定は Sibson のまま
        val older = z9Settings.replace(""""errorReference":"smoothed-dem",""", "").replace(""""slopeMode":"local-hermite-v1",""", "")
        assertEquals(TerrainLevel(9, 9, 156.25, 156.25), TerrainData.parseLevel(9, 9, older))
        // 推測で読まないもの
        for (broken in listOf(
            z9Settings.replace("natural-controls-v1", "heightmap-u16-zstd-v1"),
            z9Settings.replace("sibson", "bilinear"),
            z9Settings.replace("\"xyStepMetres\":0.0625", "\"xyStepMetres\":0.125"),
            z9Settings.replace(",\"errorUpMetres\":156.25", ""),
            z9Settings.replace("local-hermite-v1", "local-hermite-v2"),
            z9Settings.replace("smoothed-dem", "other-dem"),
            "[]",
            "{",
        )) {
            assertFailsWith<TerrainDataException>(broken) { TerrainData.parseLevel(9, 9, broken) }
        }
        assertFailsWith<TerrainDataException> { TerrainData.parseLevel(9, 31, z9Settings) }
    }

    @Test
    fun checksContainerDatasetAndLevels() {
        TerrainData.requireContainer(0x594D4442, 1)
        assertFailsWith<TerrainDataException> { TerrainData.requireContainer(1, 1) }
        assertFailsWith<TerrainDataException> { TerrainData.requireContainer(0x594D4442, 2) }
        assertEquals(3L, TerrainData.requireDataset(3, TerrainData.GSI_DATASET_ID))
        assertFailsWith<TerrainDataException> { TerrainData.requireDataset(null, TerrainData.GSI_DATASET_ID) }
        val z9 = TerrainLevel(1, 9, 1.0, 1.0)
        val z10 = TerrainLevel(2, 10, 1.0, 1.0)
        assertEquals(listOf(z9, z10), TerrainData.requireLevels(listOf(z10, z9)))
        assertFailsWith<TerrainDataException> { TerrainData.requireLevels(emptyList()) }
        assertEquals(z10, TerrainData.requireLevel(listOf(z9, z10), 10))
        assertFailsWith<TerrainDataException> { TerrainData.requireLevel(listOf(z9, z10), 11) }
        assertFailsWith<TerrainDataException> { TerrainData.requireLevels(listOf(z9, z9.copy(levelKey = 5))) }
        TerrainData.requireTileEncoding(parentKey, "natural-controls-v1")
        assertFailsWith<TerrainDataException> { TerrainData.requireTileEncoding(parentKey, "heightmap-u8-webp-v1") }
        assertFailsWith<TerrainDataException> { TerrainData.requireTileEncoding(parentKey, null) }
    }

    // endregion

    @Test
    fun reproducesPlaneExactly() {
        // Sibson 補間は平面をそのまま再現する
        val random = Random(1)
        val points = IntArray(400 * 3)
        for (i in 0 until 400) {
            val x = random.nextInt(0, 160_000)
            val y = random.nextInt(0, 160_000)
            points[i * 3] = 500_000_000 + x
            points[i * 3 + 1] = 250_000_000 + y
            points[i * 3 + 2] = 8000 + x / 4 - y / 8
        }
        // local-hermite-v1 も、勾配が平面の傾きになるので平面を再現する
        for (mode in TerrainSlopeMode.entries) {
            val surface = TerrainSurface(points, mode)
            for (k in 0 until 50) {
                val x = 500_000_000 + random.nextInt(30_000, 130_000)
                val y = 250_000_000 + random.nextInt(30_000, 130_000)
                val h = assertNotNull(surface.elevationAt(x / 16.0, y / 16.0))
                val plane = (8000 + (x - 500_000_000) / 4.0 - (y - 250_000_000) / 8.0) / 8.0
                // 整数に丸めた分(最大 1/8 m)だけずれる
                assertTrue(abs(h - plane) < 0.2, "$mode で平面 $plane m のはずが $h m")
            }
        }
    }

    @Test
    fun triangulatesWithEmptyCircles() {
        // 格子(同じ円の上に 4 点ずつ並ぶ)と、まばらな点を混ぜる。
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        for (i in 0 until 20) for (j in 0 until 20) {
            xs += i * 10.0
            ys += j * 10.0
        }
        var seed = 12345L
        fun next(): Double {
            seed = (seed * 1103515245 + 12345) % 2147483648
            return seed / 2147483648.0
        }
        for (k in 0 until 300) {
            xs += next() * 400 - 100
            ys += next() * 400 - 100
        }
        val x = xs.toDoubleArray()
        val y = ys.toDoubleArray()
        val d = TerrainDelaunay(x, y)
        var hull = 0
        for (e in d.halfedges.indices) {
            val h = d.halfedges[e]
            if (h == -1) {
                hull++
                continue
            }
            assertEquals(e, d.halfedges[h])
            // 辺の向こうの点は、こちらの三角形の外接円の中に入らない。
            val f = e / 3 * 3
            val p = d.triangles[h / 3 * 3 + (h % 3 + 2) % 3]
            val a = d.triangles[f]
            val b = d.triangles[f + 1]
            val c = d.triangles[f + 2]
            val ax = x[a] - x[p]
            val ay = y[a] - y[p]
            val bx = x[b] - x[p]
            val by = y[b] - y[p]
            val cx = x[c] - x[p]
            val cy = y[c] - y[p]
            val det = (ax * ax + ay * ay) * (bx * cy - cx * by) - (bx * bx + by * by) * (ax * cy - cx * ay) +
                (cx * cx + cy * cy) * (ax * by - bx * ay)
            val orient = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
            val scale = (ax * ax + ay * ay + bx * bx + by * by + cx * cx + cy * cy).let { it * it }
            assertTrue(det * sign(orient) <= 1e-9 * scale, "辺 $e の向こうの点 $p が外接円の中")
        }
        // 三角形の数は 2n - 2 - (凸包の点の数)
        assertEquals(2 * x.size - 2 - hull, d.triangles.size / 3)
        // 一直線なら三角形は無い
        assertEquals(0, TerrainDelaunay(doubleArrayOf(0.0, 1.0, 2.0), doubleArrayOf(0.0, 1.0, 2.0)).triangles.size)
    }

    @Test
    fun interpolatesContinuously() {
        // 少しずつ動かしたとき、標高が飛ばない(以前の近傍の選び方では、まれに 2 m ほど飛ぶ所があった)。
        for (mode in TerrainSlopeMode.entries) {
            val surface = TerrainSurface(fujiPoints, mode)
            for ((x0, y0) in fujiExpected) {
                var previous = assertNotNull(surface.elevationAt(x0, y0))
                for (k in 1..200) {
                    val h = assertNotNull(surface.elevationAt(x0 + k * 0.05, y0 + k * 0.03))
                    assertTrue(abs(h - previous) < 0.5, "$mode で ($x0, $y0) から ${k * 0.05} m の所で ${h - previous} m 飛ぶ")
                    previous = h
                }
            }
        }
    }
}
