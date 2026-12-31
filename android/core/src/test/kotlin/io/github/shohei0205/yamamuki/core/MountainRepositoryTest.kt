// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MountainRepositoryTest {
    private val lat = 35.61
    private val lon = 138.94 // 大月駅付近
    private val fuji = Mountain("osm:1", "富士山", 35.3606, 138.7274, 3776.0) // 約 34km
    private val near = Mountain("osm:2", "岩殿山", 35.62, 138.96, 634.0)
    private val far = Mountain("osm:3", "遠い山", 36.4, 138.94, 2000.0) // 範囲外

    /** 全国の山データとして [mountains] を取り込んだ状態。 */
    private suspend fun installed(vararg mountains: Mountain): InMemoryMountainCache = InMemoryMountainCache().apply {
        replaceTiles(PeakData.tilesOf(mountains.toList(), sampleCoverage), mountains.toList(), fetchedAtMillis = 1)
    }

    @Test
    fun checksMissingTilesSeparatelyFromTheMountainList() = runTest {
        val cache = InMemoryMountainCache()
        val repository = MountainRepository(cache)
        val box = BoundingBox.around(lat, lon, 50.0)
        assertTrue(repository.isIncomplete(box) { false })
        assertFalse(repository.isIncomplete(box) { true })
        cache.replaceTiles(Tile.covering(box), listOf(near), fetchedAtMillis = 1)
        assertFalse(repository.isIncomplete(box) { false })
    }

    @Test
    fun returnsMountainsInRangeNearestFirst() = runTest {
        val result = MountainRepository(installed(fuji, near, far)).mountainsAround(lat, lon, radiusKm = 50.0)
        assertEquals(listOf("岩殿山", "富士山"), result.mountains.map { it.mountain.name })
        assertFalse(result.incomplete)
    }

    @Test
    fun nearbyHasDistanceAndBearing() = runTest {
        val m = MountainRepository(installed(fuji)).mountainsAround(lat, lon, 50.0).mountains.single()
        assertEquals(33.8, m.distanceKm, 1.0)
        assertTrue(m.bearingDeg in 200.0..240.0, "富士山は南西方向: ${m.bearingDeg}")
    }

    @Test
    fun withoutDataIsIncomplete() = runTest {
        val result = MountainRepository(InMemoryMountainCache()).mountainsAround(lat, lon, 50.0)
        assertTrue(result.mountains.isEmpty())
        assertTrue(result.incomplete)
    }

    @Test
    fun partlyFetchedAreaIsIncompleteButShowsMountains() = runTest {
        val cache = InMemoryMountainCache()
        cache.replaceTiles(listOf(Tile.of(near.latitude, near.longitude)), listOf(near), fetchedAtMillis = 1)
        val result = MountainRepository(cache).mountainsAround(lat, lon, 50.0)
        assertEquals(listOf("岩殿山"), result.mountains.map { it.mountain.name })
        assertTrue(result.incomplete)
    }

    @Test
    fun foreignLandWarningsFollowTheVisibleMapNotTheFetchRadius() {
        val tsushima = MapCenter(34.4, 129.3)
        fun visible(heading: Double, range: Double, width: Double = 360.0) =
            PeakCoverage.showsUnservedLand(tsushima, tsushima, heading, range, width, 800.0, 100.0)

        assertTrue(visible(340.0, 120.0)) // 釜山が見える
        assertFalse(visible(160.0, 120.0)) // 同じ位置から反対向き
        assertFalse(visible(340.0, 30.0)) // 海峡だけが見える
        assertFalse(visible(90.0, 100.0))
        assertTrue(visible(90.0, 100.0, 1100.0)) // 横に広げると朝鮮半島が入る
        val alps = MapCenter(36.3, 137.65)
        assertFalse(PeakCoverage.showsUnservedLand(alps, alps, 0.0, 160.0, 360.0, 800.0, 100.0))
    }

    @Test
    fun widestMapChecksOnlyDistributedTilesWhenCenteredInJapan() = runTest {
        val range = DialGeometry.MAX_RANGE_KM
        val radius = DialGeometry.fetchRadiusKm(range) + DialGeometry.panMarginKm(range)
        val box = BoundingBox.around(37.5, 138.0, radius)
        val ignore = sampleCoverage.ignoresMissing(37.5, 138.0)
        val repo = MountainRepository(installed(fuji))
        assertTrue(repo.isIncomplete(box) { false })
        assertFalse(repo.isIncomplete(box, ignore))
        assertFalse(ignore(Tile.of(46.0, 140.0)))
        assertTrue(ignore(Tile.of(46.5, 140.0)))
        assertFalse(sampleCoverage.ignoresMissing(47.0, 140.0)(Tile.of(47.0, 140.0)))

        val partial = InMemoryMountainCache()
        val tiles = PeakData.tilesOf(listOf(fuji), sampleCoverage) - Tile.of(37.5, 138.0)
        partial.replaceTiles(tiles, listOf(fuji), fetchedAtMillis = 1)
        assertTrue(MountainRepository(partial).isIncomplete(box, ignore))
    }

    @Test
    fun foreignTilesAreNotMissingNearTheBorder() = runTest {
        // 全国の山データを取り込んだ状態。対馬の山だけを持ち、朝鮮半島のタイルは取得済みにならない。
        val tsushima = Mountain("osm:4", "白嶽", 34.42, 129.31, 519.0)
        val repo = MountainRepository(installed(tsushima))

        // 対馬から 50km の範囲には釜山の周りも入る。外国のタイルは欠けたものとして数えない。
        val fromTsushima = repo.mountainsAround(
            34.4, 129.3, 50.0,
            ignoreMissing = sampleCoverage.ignoresMissing(34.4, 129.3),
        )
        assertFalse(fromTsushima.incomplete)
        assertTrue(repo.mountainsAround(34.4, 129.3, 50.0).incomplete)

        // 釜山にいるときは「データがありません」と知らせる。
        val fromBusan = repo.mountainsAround(
            35.1, 129.05, 20.0,
            ignoreMissing = sampleCoverage.ignoresMissing(35.1, 129.05),
        )
        assertTrue(fromBusan.incomplete)
    }
}
