// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.os.SystemClock
import android.util.Log
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.OnlineSurfaceClient
import io.github.shohei0205.yamamuki.core.PanoramaTexture
import io.github.shohei0205.yamamuki.core.SurfaceFrame
import io.github.shohei0205.yamamuki.core.SurfaceRaster
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** 眺望の地面に貼る、通信して取る地図([surface])。タイルは方位盤と同じ [client] で取り、端末には保存しない。 */
class PanoramaMap(private val client: OnlineSurfaceClient, private val surface: OnlineSurface) {
    /** 取れた地図([surface])。[complete] が false なら、通信に失敗したか間に合わずに欠けた所がある(下の地表データの色が見える)。 */
    class Loaded(val surface: OnlineSurface, val texture: PanoramaTexture, val complete: Boolean)

    private class LoadedLayer(val layer: PanoramaTexture.Layer, val complete: Boolean)

    /**
     * 緯度 [lat]・経度 [lon] から [reachKm] km 先までの地図を、[scope] で取り始める。返した処理は、眺望の本番を描く直前に呼び、
     * 地図がそろうまで [WAIT_MS] だけ待つ。間に合わない範囲は待つのをやめ、取れた範囲だけを使う。1 つも取れなければ null。
     */
    fun start(scope: CoroutineScope, lat: Double, lon: Double, reachKm: Double): suspend () -> Loaded? {
        val layers = PanoramaTexture.halfKms(reachKm).map { halfKm -> scope.async { load(SurfaceFrame(lat, lon, halfKm)) } }
        return {
            val started = SystemClock.elapsedRealtime()
            val deadline = started + WAIT_MS
            val loaded = layers.map { layer ->
                withTimeoutOrNull((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)) { layer.await() }.also { layer.cancel() }
            }
            Log.d(TAG, "眺望の地図を ${loaded.count { it != null }}/${loaded.size} 枚用意しました: ${SystemClock.elapsedRealtime() - started} ms 待ち")
            loaded.filterNotNull().takeIf { it.isNotEmpty() }?.let { ready ->
                Loaded(
                    surface,
                    PanoramaTexture(ready.map { it.layer }, PanoramaTexture.shadeStrength(surface), PanoramaTexture.ridgeShade(surface)),
                    complete = loaded.all { it?.complete == true },
                )
            }
        }
    }

    /** [frame] の範囲の画像を作る。1 枚も取れない、作れないときは null(眺望は地表データの色で描く)。 */
    private suspend fun load(frame: SurfaceFrame): LoadedLayer? {
        try {
            val size = PanoramaTexture.SIZE
            val level = PanoramaTexture.level(surface.levels, frame) ?: return null
            val fetched = client.fetch(surface, SurfaceRaster.imageTiles(frame, level, size))
            if (fetched.tiles.isEmpty()) return null
            val pixels = SurfaceRaster.renderImage(frame, level, size) { tile -> fetched.tiles[tile]?.let(::decodeOnlineTile) }
            return LoadedLayer(PanoramaTexture.Layer(frame.radiusKm, size, pixels), complete = fetched.failed == 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "眺望に貼る地図を作れませんでした\n${e.stackTraceToString()}")
            return null
        }
    }

    private companion object {
        const val TAG = "PanoramaMap"

        /** 地形の計算が終わってから、地図がそろうのを待つ時間の上限。 */
        const val WAIT_MS = 15_000L
    }
}
