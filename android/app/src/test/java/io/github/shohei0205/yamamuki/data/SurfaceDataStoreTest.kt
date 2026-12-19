// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import io.github.shohei0205.yamamuki.core.InstalledSurfaceData
import io.github.shohei0205.yamamuki.core.SurfaceDataException
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceKind
import io.github.shohei0205.yamamuki.core.SurfaceManifest
import io.github.shohei0205.yamamuki.core.SurfaceType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SurfaceDataStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val dataset = SurfaceDataset.ESA_WORLDCOVER_Z9
    private val manifest = SurfaceManifest(
        version = "20261112T164326Z-43261736372-1",
        downloadUrl = "https://example.com/esa-worldcover-z9.sqlite3",
        sha256 = "0".repeat(64),
        sizeBytes = 1,
        datasetId = "esa-worldcover-japan",
    )
    private val installed = InstalledSurfaceData(
        version = manifest.version,
        sizeBytes = 17_572_352,
        datasetId = manifest.datasetId,
        manifestEtag = "etag",
        installedAtMillis = 1_000,
        manifestSha256 = "a".repeat(64),
        experimental = true,
    )

    /** 山むきの SQLite コンテナの形をした、小さな地表データ。 */
    private fun container(
        name: String,
        applicationId: Int = 0x594D4442,
        userVersion: Int = 1,
        datasetId: String = "esa-worldcover-japan",
        kind: String = "surface",
        formatVersion: Int = 1,
        levels: Int = 2,
    ): File {
        val file = File(context.cacheDir, name)
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA application_id = $applicationId")
            db.version = userVersion
            db.execSQL("CREATE TABLE datasets (dataset_key INTEGER PRIMARY KEY, id TEXT, kind TEXT, title TEXT, data_version TEXT, format_version INTEGER, metadata_json TEXT)")
            db.execSQL("CREATE TABLE surface_levels (dataset_key INTEGER, layer_key INTEGER, z INTEGER, lod TEXT, tile_pixels INTEGER)")
            db.execSQL("INSERT INTO datasets VALUES (1, ?, ?, '地表', '1', ?, '{}')", arrayOf<Any>(datasetId, kind, formatVersion))
            repeat(levels) { db.execSQL("INSERT INTO surface_levels VALUES (1, 1, ?, ?, 512)", arrayOf<Any>(5 + it, "z${5 + it}")) }
        }
        return file
    }

    private fun validate(file: File) = runBlocking { SurfaceDatabaseValidator.validate(file, manifest) }

    @Test
    fun validatorAcceptsTheContainerWithTheSurfaceDataset() {
        validate(container("ok.sqlite3"))
    }

    @Test
    fun validatorAcceptsSurfaceFormatVersion2() {
        // 版 2 は標高のレイヤーが加わった形で、版 1 のレイヤーはそのまま読める。
        validate(container("v2.sqlite3", formatVersion = 2))
    }

    @Test
    fun validatorRejectsOtherFiles() {
        fun rejects(file: File) {
            assertThrows(SurfaceDataException::class.java) { validate(file) }
        }
        rejects(File(context.cacheDir, "text.sqlite3").apply { writeText("SQLite ではないファイル".repeat(100)) })
        rejects(container("other-app.sqlite3", applicationId = 1))
        rejects(container("new-container.sqlite3", userVersion = 2))
        rejects(container("other-dataset.sqlite3", datasetId = "another"))
        rejects(container("points.sqlite3", kind = "points"))
        rejects(container("new-format.sqlite3", formatVersion = 3))
        rejects(container("no-levels.sqlite3", levels = 0))
    }

    @Test
    fun storeKeepsTheRecordWhileTheDatabaseExists() = runBlocking {
        val store = SurfaceDataStore(context, dataset)
        assertNull(store.load())
        store.save(installed)
        // 記録があっても、データ本体が無ければ取得していないものとして扱う。
        assertNull(store.load())

        store.files.directory.mkdirs()
        store.files.database.writeText("data")
        store.files.manifest.writeText("{}")
        assertEquals(installed, SurfaceDataStore(context, dataset).load())
        assertTrue(store.files.database.path.contains("no_backup"))

        store.clear()
        assertNull(store.load())
        assertFalse(store.files.database.exists())
        assertFalse(store.files.manifest.exists())
        // データ本体だけが戻っても、記録が無ければ取得していない。
        store.files.database.writeText("data")
        assertNull(store.load())
    }

    @Test
    fun unknownDatasetsShareOneRecordFileWithoutMixing() = runBlocking {
        val a = SurfaceDataStore(context, SurfaceDataset.of("esa-worldcover-v2-z9")!!)
        val b = SurfaceDataStore(context, SurfaceDataset.of("esa-worldcover-v2-z10")!!)
        for (store in listOf(a, b)) {
            store.files.directory.mkdirs()
            store.files.database.writeText("data")
        }
        a.save(installed)
        b.save(installed.copy(version = "other"))
        assertEquals(installed, a.load())
        assertEquals("other", b.load()?.version)
        a.clear()
        assertNull(a.load())
        // 同じ記録のファイルにある、ほかの種類の記録は残す。
        assertEquals("other", b.load()?.version)
        assertEquals(listOf("esa-worldcover-v2-z10"), SurfaceDataStores(context).present().map { it.id })
        b.clear()
    }

    @Test
    fun legacyDatasetsBecomeTypesOnce() = runBlocking {
        val stores = SurfaceDataStores(context)
        val z10 = stores.of(SurfaceDataset.ESA_WORLDCOVER_Z10)
        z10.files.directory.mkdirs()
        z10.files.database.writeText("data")
        z10.save(installed)
        val records = SurfaceTypeRecords(context)
        records.migrateFromLegacy(stores)
        // 1.0.0 で取得済みの z10 だけを「標準」にする。z9 は取得していないので「低精細」は空のまま。
        assertEquals(mapOf(SurfaceType.STANDARD to SurfaceDataset.ESA_WORLDCOVER_Z10), records.all())
        // 一度移したら、タイプを外したあとでも、もう移さない。
        records.set(SurfaceType.STANDARD, null)
        records.migrateFromLegacy(stores)
        assertEquals(emptyMap<SurfaceType, SurfaceDataset>(), records.all())
        z10.clear()
    }

    @Test
    fun terrainIsRecordedPerTypeApartFromTheSurface() {
        val records = SurfaceTypeRecords(context)
        records.set(SurfaceType.LOW, SurfaceDataset.ESA_WORLDCOVER_Z9)
        records.setTerrain(SurfaceType.LOW, SurfaceDataset.GSI_TERRAIN_Z9)
        // 名前を知らない地形も、地形として読み戻す。
        records.setTerrain(SurfaceType.STANDARD, SurfaceDataset.of("gsi-terrain-v2-z10", SurfaceKind.TERRAIN))
        assertEquals(mapOf(SurfaceType.LOW to SurfaceDataset.ESA_WORLDCOVER_Z9), records.all())
        assertEquals(SurfaceDataset.GSI_TERRAIN_Z9, records.terrain(SurfaceType.LOW))
        assertEquals(SurfaceKind.TERRAIN, records.terrain(SurfaceType.STANDARD)?.kind)
        assertEquals(setOf(SurfaceType.LOW, SurfaceType.STANDARD), records.allTerrain().keys)
        records.setTerrain(SurfaceType.LOW, null)
        records.setTerrain(SurfaceType.STANDARD, null)
        records.set(SurfaceType.LOW, null)
        assertEquals(emptyMap<SurfaceType, SurfaceDataset>(), records.allTerrain())
    }
}
