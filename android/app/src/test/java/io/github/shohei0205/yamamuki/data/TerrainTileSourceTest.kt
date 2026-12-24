// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import io.github.shohei0205.yamamuki.core.TerrainDataException
import io.github.shohei0205.yamamuki.core.TerrainTileKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TerrainTileSourceTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** core の TerrainDataTest と同じ、参照実装で作った独立タイル(12 点)と差分タイル(継承 8 点・新規 4 点)。 */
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

    private fun settings(encoding: String = "natural-controls-v1", error: Double = 156.25) =
        """{"anchor":true,"errorDownMetres":$error,"errorUpMetres":$error,"heightStepMetres":0.125,"interpolation":"sibson",""" +
            """"maxDependencies":16,"maxParentDepth":2,"xyStepMetres":0.0625,"encoding":"$encoding"}"""

    /** 山むきの SQLite コンテナの形をした、小さな地形データ。表の形は yamamuki-data の地形 SQLite と同じ。 */
    private fun container(
        name: String,
        applicationId: Int = 0x594D4442,
        userVersion: Int = 1,
        kind: String = "terrain",
        formatVersion: Int = 1,
        levelEncoding: String = "natural-controls-v1",
        tileEncoding: String = "natural-controls-v1",
        withParent: Boolean = true,
    ): File {
        val file = File(context.cacheDir, name)
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA application_id = $applicationId")
            db.version = userVersion
            db.execSQL("CREATE TABLE datasets (dataset_key INTEGER PRIMARY KEY, id TEXT, kind TEXT, title TEXT, data_version TEXT, format_version INTEGER, metadata_json TEXT)")
            db.execSQL("CREATE TABLE terrain_levels (dataset_key INTEGER, level_key INTEGER, z INTEGER, settings_json TEXT, PRIMARY KEY(dataset_key, level_key))")
            db.execSQL("CREATE TABLE terrain_tiles (dataset_key INTEGER, level_key INTEGER, x INTEGER, y INTEGER, encoding TEXT, payload BLOB, PRIMARY KEY(dataset_key, level_key, x, y))")
            db.execSQL("INSERT INTO datasets VALUES (1, 'gsi-terrain-japan', ?, '地形', '20261118T102140Z', ?, '{}')", arrayOf<Any>(kind, formatVersion))
            db.execSQL("INSERT INTO terrain_levels VALUES (1, 9, 9, ?)", arrayOf<Any>(settings(levelEncoding)))
            db.execSQL("INSERT INTO terrain_levels VALUES (1, 10, 10, ?)", arrayOf<Any>(settings(levelEncoding, 125.0)))
            if (withParent) {
                db.execSQL("INSERT INTO terrain_tiles VALUES (1, 9, 453, 202, ?, ?)", arrayOf<Any>(tileEncoding, parentBlob))
            }
            db.execSQL("INSERT INTO terrain_tiles VALUES (1, 10, 906, 404, ?, ?)", arrayOf<Any>(tileEncoding, childBlob))
        }
        return file
    }

    @Test
    fun readsLevelsAndRestoresTilesThroughParents() {
        TerrainTileSource(container("ok.sqlite3")).use { source ->
            assertEquals(listOf(9, 10), source.levels.map { it.z })
            assertEquals(125.0, source.levels[1].errorUpMetres, 0.0)
            assertArrayEquals(childPoints, source.store.points(childKey))
            assertEquals(12 * 3, source.store.points(parentKey)!!.size)
            assertNull("無いタイルは null", source.tile(TerrainTileKey(10, 0, 0)))
            assertNull("収録していないズームは null", source.tile(TerrainTileKey(12, 0, 0)))
            assertEquals(10, source.levels.last().z)
        }
    }

    @Test
    fun rejectsOtherFiles() {
        fun rejects(file: File) {
            assertThrows(TerrainDataException::class.java) { TerrainTileSource(file).close() }
        }
        rejects(container("app-id.sqlite3", applicationId = 1))
        rejects(container("version.sqlite3", userVersion = 2))
        rejects(container("surface.sqlite3", kind = "surface"))
        rejects(container("format.sqlite3", formatVersion = 2))
        rejects(container("level-encoding.sqlite3", levelEncoding = "heightmap-u16-zstd-v1"))
        rejects(File(context.cacheDir, "not-sqlite.sqlite3").apply { writeText("not sqlite") })
    }

    @Test
    fun rejectsBrokenTiles() {
        TerrainTileSource(container("tile-encoding.sqlite3", tileEncoding = "heightmap-u16-zstd-v1")).use { source ->
            assertThrows(TerrainDataException::class.java) { source.store.points(parentKey) }
        }
        TerrainTileSource(container("no-parent.sqlite3", withParent = false)).use { source ->
            assertThrows(TerrainDataException::class.java) { source.store.points(childKey) }
        }
    }
}
