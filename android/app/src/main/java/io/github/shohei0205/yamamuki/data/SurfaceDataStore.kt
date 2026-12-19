// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import io.github.shohei0205.yamamuki.core.InstalledSurfaceData
import io.github.shohei0205.yamamuki.core.SurfaceContainerInfo
import io.github.shohei0205.yamamuki.core.SurfaceData
import io.github.shohei0205.yamamuki.core.SurfaceDataFiles
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceKind
import io.github.shohei0205.yamamuki.core.SurfaceManifest
import io.github.shohei0205.yamamuki.core.SurfaceType
import io.github.shohei0205.yamamuki.core.SurfaceTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 取り込み済みの地表データ([dataset])の版を、端末内(SharedPreferences)に覚えておく。
 * データ本体(SQLite)と取り込んだ manifest は surface-data/<種類>/ に置く([files])。山データの DB とは別のファイルで、
 * Room には入れない。取り直せるので、山データと同じく自動バックアップには入れない。
 * アプリが名前を知っている種類は種類ごとの記録(surface_data_<種類>)に、知らない種類(カタログのタイプが指す新しい種類)は
 * まとめた記録([OTHERS_PREFS_NAME])に、種類の ID を頭に付けたキーで置く(自動バックアップから外す記録を決めておくため)。
 */
class SurfaceDataStore(context: Context, val dataset: SurfaceDataset) {
    private val prefs = context.getSharedPreferences(prefsName(dataset), Context.MODE_PRIVATE)
    private val prefix = if (dataset.known) "" else "${dataset.id}/"
    val files = SurfaceDataFiles(File(context.noBackupFilesDir, "surface-data/${dataset.id}"), dataset)

    /** 取り込み済みの記録。記録があってもデータ本体が無ければ(消去の途中でアプリが終わったときなど)、null。 */
    fun load(): InstalledSurfaceData? {
        val version = prefs.getString(prefix + KEY_VERSION, null) ?: return null
        if (!files.database.isFile) return null
        return InstalledSurfaceData(
            version = version,
            sizeBytes = prefs.getLong(prefix + KEY_SIZE_BYTES, 0),
            datasetId = prefs.getString(prefix + KEY_DATASET_ID, null).orEmpty(),
            manifestEtag = prefs.getString(prefix + KEY_ETAG, null),
            installedAtMillis = prefs.getLong(prefix + KEY_INSTALLED_AT, 0),
            manifestSha256 = prefs.getString(prefix + KEY_MANIFEST_SHA256, null).orEmpty(),
            experimental = prefs.getBoolean(prefix + KEY_EXPERIMENTAL, false),
        )
    }

    fun save(data: InstalledSurfaceData) {
        prefs.edit()
            .putString(prefix + KEY_VERSION, data.version)
            .putLong(prefix + KEY_SIZE_BYTES, data.sizeBytes)
            .putString(prefix + KEY_DATASET_ID, data.datasetId)
            .putString(prefix + KEY_ETAG, data.manifestEtag)
            .putLong(prefix + KEY_INSTALLED_AT, data.installedAtMillis)
            .putString(prefix + KEY_MANIFEST_SHA256, data.manifestSha256)
            .putBoolean(prefix + KEY_EXPERIMENTAL, data.experimental)
            .apply()
    }

    /** 記録を先に消してから、データ本体と manifest を消す。途中でアプリが終わっても、記録だけが残らないように。 */
    suspend fun clear() {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith(prefix) }.forEach(::remove) }.commit()
        files.delete()
    }

    companion object {
        /** 知らない種類の記録をまとめて置く SharedPreferences の名前。自動バックアップから外す。 */
        const val OTHERS_PREFS_NAME = "surface_data_others"

        /** [dataset] の記録を置く SharedPreferences の名前。 */
        fun prefsName(dataset: SurfaceDataset): String = if (dataset.known) "surface_data_${dataset.id}" else OTHERS_PREFS_NAME

        private const val KEY_VERSION = "version"
        private const val KEY_SIZE_BYTES = "size_bytes"
        private const val KEY_DATASET_ID = "dataset_id"
        private const val KEY_ETAG = "manifest_etag"
        private const val KEY_INSTALLED_AT = "installed_at"
        private const val KEY_MANIFEST_SHA256 = "manifest_sha256"
        private const val KEY_EXPERIMENTAL = "experimental"
    }
}

/** 種類ごとの [SurfaceDataStore]。カタログのタイプが指す知らない種類も、使うときに作る。 */
class SurfaceDataStores(private val context: Context) {
    private val stores = ConcurrentHashMap<SurfaceDataset, SurfaceDataStore>()

    fun of(dataset: SurfaceDataset): SurfaceDataStore = stores.getOrPut(dataset) { SurfaceDataStore(context, dataset) }

    /**
     * 端末にデータ本体を置いてある種類(surface-data/<種類>/<種類>.sqlite3 があるもの)。知らない種類も含む。
     * 削除した種類はフォルダだけが残るので、数えない。
     */
    fun present(): List<SurfaceDataset> =
        File(context.noBackupFilesDir, "surface-data").listFiles().orEmpty()
            .mapNotNull { dir -> SurfaceDataset.of(dir.name)?.takeIf { File(dir, it.fileName).isFile } }
            .sortedWith(compareBy({ it.order }, { it.id }))
}

/**
 * 地表データのタイプ([SurfaceType])ごとに、今使っている種類を覚えておく。版や SHA-256 は種類ごとの記録
 * ([SurfaceDataStore])にだけ置き、ここには種類の ID だけを置く。データ本体と同じく自動バックアップには入れない。
 * 自動の確認の日時と、見つけた更新の有無(方位盤の印)もここに置く。
 */
class SurfaceTypeRecords(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** [type] が今使っている種類。まだ取得していなければ null。 */
    fun current(type: SurfaceType): SurfaceDataset? = SurfaceDataset.of(prefs.getString(type.id, null))

    /** タイプごとに今使っている種類。 */
    fun all(): Map<SurfaceType, SurfaceDataset> = SurfaceType.entries.mapNotNull { t -> current(t)?.let { t to it } }.toMap()

    fun set(type: SurfaceType, dataset: SurfaceDataset?) {
        prefs.edit().apply { if (dataset == null) remove(type.id) else putString(type.id, dataset.id) }.commit()
    }

    /** [type] の眺望に使っている地形の種類(カタログの terrain の役割)。まだ取得していなければ null。 */
    fun terrain(type: SurfaceType): SurfaceDataset? =
        SurfaceDataset.of(prefs.getString(terrainKey(type), null), SurfaceKind.TERRAIN)?.takeIf { it.kind == SurfaceKind.TERRAIN }

    /** タイプごとに眺望に使っている地形の種類。 */
    fun allTerrain(): Map<SurfaceType, SurfaceDataset> =
        SurfaceType.entries.mapNotNull { t -> terrain(t)?.let { t to it } }.toMap()

    fun setTerrain(type: SurfaceType, dataset: SurfaceDataset?) {
        prefs.edit().apply { if (dataset == null) remove(terrainKey(type)) else putString(terrainKey(type), dataset.id) }.commit()
    }

    private fun terrainKey(type: SurfaceType) = "${type.id}.terrain"

    /**
     * 1.0.0 から上げて初めて開いたときに、取得済みの z9・z10 をそれぞれ「低精細」「標準」の記録にする。通信はしない。
     * 一度移したら、もう移さない(タイプを削除したあとに、また移さないように)。
     */
    fun migrateFromLegacy(stores: SurfaceDataStores) {
        if (prefs.getBoolean(KEY_MIGRATED, false)) return
        prefs.edit().apply {
            SurfaceTypes.LEGACY.forEach { (type, dataset) ->
                if (!prefs.contains(type.id) && stores.of(dataset).load() != null) putString(type.id, dataset.id)
            }
            putBoolean(KEY_MIGRATED, true)
        }.commit()
    }

    /** 最後に自動で更新を確かめた日時。まだなら null。 */
    fun autoCheckedAtMillis(): Long? = prefs.getLong(KEY_AUTO_CHECKED_AT, -1).takeIf { it >= 0 }

    fun setAutoCheckedAt(millis: Long) {
        prefs.edit().putLong(KEY_AUTO_CHECKED_AT, millis).apply()
    }

    /** 確かめて見つけた、取得済みのタイプの更新があるか。方位盤の地表のボタンに印を出す。 */
    var updateFound: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_FOUND, false)
        set(value) {
            prefs.edit().putBoolean(KEY_UPDATE_FOUND, value).apply()
        }

    companion object {
        /** 自動バックアップから外す。 */
        const val PREFS_NAME = "surface_types"
        private const val KEY_MIGRATED = "migrated_from_legacy"
        private const val KEY_AUTO_CHECKED_AT = "auto_checked_at"
        private const val KEY_UPDATE_FOUND = "update_found"
    }
}

/** ダウンロードした地表データの SQLite を、置き換える前に開いて確かめる。 */
object SurfaceDatabaseValidator {
    /**
     * [file] が山むきの SQLite コンテナで、[manifest] に書かれた地表のデータセットとタイルを収録しているかを確かめる。
     * 違えば [SurfaceDataException] を投げる。
     */
    suspend fun validate(file: File, manifest: SurfaceManifest) = withContext(Dispatchers.IO) {
        val container = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val applicationId = db.longOf("PRAGMA application_id")
                val containerVersion = db.longOf("PRAGMA user_version")
                // 山むきの SQLite でなければ、地表の表があるとは限らないので数えない。
                val levels = if (applicationId == SurfaceData.CONTAINER_APPLICATION_ID.toLong()) {
                    db.longOf(
                        manifest.kind.levelCountSql,
                        manifest.datasetId, manifest.kind.id,
                    )
                } else {
                    0L
                }
                SurfaceContainerInfo(applicationId, containerVersion, levels)
            }
        } catch (e: SQLiteException) {
            null
        }
        SurfaceData.requireContainer(container, manifest)
    }

    private fun SQLiteDatabase.longOf(sql: String, vararg args: String): Long =
        rawQuery(sql, args).use { if (it.moveToFirst()) it.getLong(0) else 0L }
}
