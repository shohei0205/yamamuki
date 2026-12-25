// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import io.github.shohei0205.yamamuki.core.PeakDataset
import io.github.shohei0205.yamamuki.core.Tile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** キャッシュの消去で、行だけでなく DB のファイルも縮むかを確かめる。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CacheManagerTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: MountainDatabase
    private lateinit var cacheManager: CacheManager

    @Before
    fun setUp() {
        context.deleteDatabase(MountainDatabase.FILE_NAME)
        // 端末と同じく WAL で書く(消した行の分が -wal に残るかどうかを確かめるため)。
        database = Room.databaseBuilder(context, MountainDatabase::class.java, MountainDatabase.FILE_NAME)
            .addMigrations(*MOUNTAIN_MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
        cacheManager = CacheManager(database)
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(MountainDatabase.FILE_NAME)
    }

    @Test
    fun clearShrinksDatabaseFile() = runBlocking {
        insertMountains(tile = Tile(35, 138), count = 20_000)
        // ほかの種類の山は消さない。
        insertMountains(tile = Tile(35, 138), count = 10, dataset = PeakDataset.GSI_PEAKS)
        val before = databaseFileBytes()

        cacheManager.clear(PeakDataset.OSM_PEAKS)

        val after = databaseFileBytes()
        val dao = database.mountainDao()
        assertEquals(10, dao.countMountains(PeakDataset.GSI_PEAKS.id))
        assertEquals(0, dao.countMountains(PeakDataset.OSM_PEAKS.id))
        assertEquals(0, dao.countTiles(PeakDataset.OSM_PEAKS.id))
        assertTrue("消去のあとも DB のファイルが縮んでいない(前 $before バイト、後 $after バイト)", after < before / 10)
    }

    /** DB のファイル(WAL などの付随ファイルを含む)の合計。 */
    private fun databaseFileBytes(): Long =
        listOf("", "-wal", "-shm", "-journal").sumOf { File(context.getDatabasePath(MountainDatabase.FILE_NAME).path + it).length() }

    private suspend fun insertMountains(tile: Tile, count: Int, dataset: PeakDataset = PeakDataset.OSM_PEAKS) {
        val dao = database.mountainDao()
        dao.insertMountains(
            (0 until count).map { i ->
                MountainEntity(
                    dataset = dataset.id,
                    pointId = "osm:${i + 1}",
                    name = "山$i", // 文言チェック対象外
                    latitude = tile.latIndex + i % 100 / 100.0,
                    longitude = tile.lonIndex + i / 100 % 100 / 100.0,
                    elevationM = 1000.0,
                    tileLat = tile.latIndex,
                    tileLon = tile.lonIndex,
                )
            },
        )
        dao.insertTiles(listOf(FetchedTileEntity(dataset.id, tile.latIndex, tile.lonIndex, fetchedAtMillis = 0)))
    }
}
