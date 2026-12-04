// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import java.util.Base64
import kotlin.math.abs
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
 * 期待値は yamamuki-data の参照実装(Rust、コミット bf20994 の terrain/common)で計算した値。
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

    // region 実データ(国土地理院の標高から作った gsi-terrain、版 20261118T102140Z の z9 の 1 枚)

    /** 富士山を含むタイル 9/453/202。独立タイルで 2,154 点。 */
    private val fujiTile: ByteArray by lazy {
        val text = TerrainDataTest::class.java.getResource("/terrain/gsi-terrain-9-453-202.b64")!!.readText()
        Base64.getMimeDecoder().decode(text)
    }

    @Test
    fun decodesRealTile() {
        val tile = TerrainData.parseTile(parentKey, fujiTile)
        val points = TerrainData.decodePoints(tile, emptyList())
        assertEquals(2154, points.size / 3)
        assertContentEquals(intArrayOf(568081294, 252986919, 10400), points.copyOfRange(7 * 3, 8 * 3))
    }

    @Test
    fun interpolatesLikeReference() {
        val surface = TerrainSurface(TerrainData.decodePoints(TerrainData.parseTile(parentKey, fujiTile), emptyList()))
        val expected = listOf(
            Triple(35496132.943183, 15849982.185214, 268.474632),
            Triple(35464824.336398, 15881290.792000, 6.022684),
            Triple(35514135.392085, 15827283.445295, 588.485612),
            Triple(35457779.899871, 15812411.857071, 767.130226),
            Triple(35534485.986496, 15849982.185214, 23.945764),
            Triple(35480571.869864, 15824514.478267, 3772.501048), // 富士山頂
        )
        for ((x, y, z) in expected) {
            val h = assertNotNull(surface.elevationAt(x, y))
            assertTrue(abs(h - z) < 1e-3, "($x, $y) は $z m のはずが $h m")
        }
        // 制御点の上では、その点の標高そのもの
        assertEquals(10400 / 8.0, surface.elevationAt(568081294 / 16.0, 252986919 / 16.0))
        // 点の外側は null
        assertNull(surface.elevationAt(0.0, 0.0))
    }

    @Test
    fun elevationByLatLon() {
        val elevation = TerrainElevation(TerrainControlStore { if (it == parentKey) fujiTile else null }, z = 9)
        val fuji = assertNotNull(elevation.elevationM(35.3606, 138.7274))
        assertTrue(abs(fuji - 3772.501048) < 1e-3, "富士山頂 $fuji m")
        assertNull(elevation.elevationM(43.0, 141.0), "タイルが無い場所は null")
    }

    // endregion

    // region SQLite の値の確認

    /** yamamuki-data の Draft(版 20261118T102140Z)の terrain_levels の z9 の設定。 */
    private val z9Settings =
        """{"anchor":true,"errorDownMetres":156.25,"errorUpMetres":156.25,"heightStepMetres":0.125,"interpolation":"sibson",""" +
            """"maxDependencies":16,"maxParentDepth":2,"xyStepMetres":0.0625,"encoding":"natural-controls-v1"}"""

    @Test
    fun parsesLevelSettings() {
        assertEquals(TerrainLevel(9, 9, 156.25, 156.25), TerrainData.parseLevel(9, 9, z9Settings))
        // 推測で読まないもの
        for (broken in listOf(
            z9Settings.replace("natural-controls-v1", "heightmap-u16-zstd-v1"),
            z9Settings.replace("sibson", "bilinear"),
            z9Settings.replace("\"xyStepMetres\":0.0625", "\"xyStepMetres\":0.125"),
            z9Settings.replace(",\"errorUpMetres\":156.25", ""),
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
        val surface = TerrainSurface(points)
        for (k in 0 until 50) {
            val x = 500_000_000 + random.nextInt(30_000, 130_000)
            val y = 250_000_000 + random.nextInt(30_000, 130_000)
            val h = assertNotNull(surface.elevationAt(x / 16.0, y / 16.0))
            val plane = (8000 + (x - 500_000_000) / 4.0 - (y - 250_000_000) / 8.0) / 8.0
            // 整数に丸めた分(最大 1/8 m)だけずれる
            assertTrue(abs(h - plane) < 0.2, "平面 $plane m のはずが $h m")
        }
    }
}
