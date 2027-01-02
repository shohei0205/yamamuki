// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.shohei0205.yamamuki.core.GeoMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 2D に戻っても、最後に完成した眺望を 1 枚だけ残す。 */
internal class PanoramaCache {
    private var last: Entry? = null

    private class Entry(val key: String, val viewpointId: String?, val image: PanoramaImage)

    fun find(key: String, viewpointId: String?, observer: GeoPoint): PanoramaImage? {
        val entry = last ?: return null
        if (entry.key != key || entry.viewpointId != viewpointId) return null
        val image = entry.image
        val distance = GeoMath.distanceKm(image.latitude, image.longitude, observer.latitude, observer.longitude)
        return image.takeIf { distance * 1000 <= 30.0 }
    }

    fun save(key: String, viewpointId: String?, image: PanoramaImage) {
        last = Entry(key, viewpointId, image)
    }
}

/** 表示中の視点の状態。下書きが出るまでだけ中止を受け付け、本番が失敗しても下書きを残す。 */
internal class PanoramaModel(private val cache: PanoramaCache) {
    var image by mutableStateOf<PanoramaImage?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var draftJob by mutableStateOf<Job?>(null)
    val canCancel: Boolean get() = draftJob != null

    fun cancel() {
        val job = draftJob ?: return
        draftJob = null
        job.cancel()
        image = null
        failed = false
    }

    suspend fun update(
        key: String, viewpointId: String?, observer: GeoPoint, refresh: Boolean,
        build: suspend (onPreview: (PanoramaImage) -> Unit) -> PanoramaImage?,
    ) = coroutineScope {
        if (!refresh) {
            cache.find(key, viewpointId, observer)?.let {
                image = it
                failed = false
                return@coroutineScope
            }
        }
        var previewShown = false
        // 中止先を登録してから開始する。キャッシュ済みの下書きがすぐ返る場合も順序を保つ。
        val job = launch(start = CoroutineStart.LAZY) {
            try {
                val built = build { preview ->
                    ensureActive()
                    draftJob = null
                    previewShown = true
                    failed = false
                    image = preview
                }
                ensureActive()
                if (built != null) {
                    image = built
                    cache.save(key, viewpointId, built)
                } else if (previewShown) {
                    Log.w("PanoramaModel", "本番の眺望を作れなかったので、下書きを残します")
                }
                failed = built == null && !previewShown
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                Log.w("PanoramaModel", "眺望を作れませんでした", e)
                failed = !previewShown
            }
        }
        draftJob = job
        try {
            job.join()
        } finally {
            if (draftJob === job) draftJob = null
        }
    }
}
