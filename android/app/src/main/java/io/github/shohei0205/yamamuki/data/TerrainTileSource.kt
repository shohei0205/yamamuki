// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import io.github.shohei0205.yamamuki.core.TerrainControlStore
import io.github.shohei0205.yamamuki.core.TerrainData
import io.github.shohei0205.yamamuki.core.TerrainDataException
import io.github.shohei0205.yamamuki.core.TerrainElevation
import io.github.shohei0205.yamamuki.core.TerrainLevel
import io.github.shohei0205.yamamuki.core.TerrainTileKey
import java.io.Closeable
import java.io.File

/**
 * 端末に置いた地形データ(gsi-terrain)の SQLite から、タイルの BLOB を読む(試作)。方位盤の背景の画像作りに使う。
 * 制御点を戻す処理と標高の補間は core の [TerrainControlStore] と [TerrainElevation] に任せる。
 * SQLite は読み取り専用で開く。開いたときに入れ物の版・データセット・レベルの設定を確かめ、
 * 読めない形式なら [TerrainDataException] を投げる。
 *
 * @param datasetId SQLite の中の、地形のデータセットの ID(datasets の id)。
 */
class TerrainTileSource(file: File, datasetId: String = TerrainData.GSI_DATASET_ID) : Closeable {
    private val db = try {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
    } catch (e: SQLiteException) {
        throw TerrainData.unreadable(e)
    }
    private val datasetKey: Long

    /** 収録されたレベル。ズームの小さい順。 */
    val levels: List<TerrainLevel>

    /** 親をたどって制御点を戻す。戻した点は覚えておく。 */
    val store: TerrainControlStore

    init {
        try {
            TerrainData.requireContainer(db.longOf("PRAGMA application_id"), db.longOf("PRAGMA user_version"))
            datasetKey = TerrainData.requireDataset(
                db.rawQuery(TerrainData.DATASET_SQL, arrayOf(datasetId)).use { if (it.moveToFirst()) it.getLong(0) else null },
                datasetId,
            )
            levels = TerrainData.requireLevels(
                db.rawQuery(TerrainData.LEVELS_SQL, arrayOf(datasetKey.toString())).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(TerrainData.parseLevel(cursor.getLong(0), cursor.getInt(1), cursor.getString(2).orEmpty()))
                        }
                    }
                },
            )
        } catch (e: Exception) {
            db.close()
            throw if (e is TerrainDataException) e else TerrainData.unreadable(e)
        }
        store = TerrainControlStore { tile(it) }
    }

    /** [key] のタイルの BLOB。そのズームのレベルが無い・タイルが無いときは null。 */
    fun tile(key: TerrainTileKey): ByteArray? {
        val level = levels.firstOrNull { it.z == key.z } ?: return null
        return db.rawQuery(
            TerrainData.TILE_SQL,
            arrayOf(datasetKey.toString(), level.levelKey.toString(), key.x.toString(), key.y.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            TerrainData.requireTileEncoding(key, cursor.getString(0))
            cursor.getBlob(1)
        }
    }

    /**
     * ズーム [z] のタイルから緯度経度の標高を出す。既定は収録されたいちばん細かいレベル。
     * 標高の戻し方はそのレベルの設定(slopeMode)に従う。そのズームのレベルが無ければ例外にする。
     */
    fun elevation(z: Int = levels.last().z): TerrainElevation =
        TerrainElevation(store, TerrainData.requireLevel(levels, z))

    override fun close() = db.close()

    private fun SQLiteDatabase.longOf(sql: String): Long = rawQuery(sql, null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
}
