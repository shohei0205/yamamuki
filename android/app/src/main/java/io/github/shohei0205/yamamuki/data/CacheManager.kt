// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import io.github.shohei0205.yamamuki.core.PeakDataset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 山データのキャッシュ(Room)の消去。山データの種類を 1 つ選んで行う。 */
class CacheManager(private val database: MountainDatabase) {
    private val dao = database.mountainDao()

    /** [dataset] の山と取得済みタイルをすべて消す。 */
    suspend fun clear(dataset: PeakDataset) {
        dao.clearAll(dataset.id)
        compact()
    }

    private suspend fun compact() {
        // 行を消しただけではファイルは縮まないので、VACUUM で詰める。WAL では詰めた結果も WAL に書かれ、
        // 書き戻すまで本体は大きいままなので、VACUUM のあとに書き戻して WAL も空にする。
        // query() はカーソルを読み進めるまで実行されないので、moveToFirst() で実行させる。
        withContext(Dispatchers.IO) {
            val db = database.openHelper.writableDatabase
            db.execSQL("VACUUM")
            db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        }
    }
}
