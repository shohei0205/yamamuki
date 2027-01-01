// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import io.github.shohei0205.yamamuki.core.PanoramaDetail
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaSequence
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TimeOfDay
import java.io.File
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PanoramaBuilderTest {
    @Test
    fun panoramaReadsLatestDirectionAndTiltWithoutRecomposition() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val root = ComposeView(activity)
            // 状態の通知を介さず、描画のたびに最新の方位と傾きを読むことを確かめる。
            val paused = mutableStateOf(false)
            var direction = 359.0
            var lastRead: Double? = null
            var tilt = 0.0
            var lastTilt: Double? = null
            root.setContent {
                PanoramaScene(
                    null, PanoramaTone.of(TimeOfDay.DAY), { direction.also { lastRead = it } },
                    30.0, { tilt.also { lastTilt = it } }, 1.0, 1.0, null,
                    emptyList(), 10, 1f, {}, { _, _, _ -> null },
                    chrome = PanoramaChrome.portrait(80.dp), modifier = Modifier.fillMaxSize(),
                    paused = paused.value,
                )
            }
            activity.setContentView(root)
            val spec = MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY)
            root.measure(spec, spec)
            root.layout(0, 0, 480, 480)
            val canvas = Canvas(Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888))
            root.draw(canvas)
            assertEquals(359.0, lastRead)
            assertEquals(0.0, lastTilt)
            direction = 1.0
            tilt = -0.25
            root.draw(canvas)
            assertEquals(1.0, lastRead)
            assertEquals(-0.25, lastTilt)

            // 検索中は描画時の方位と傾きを読まず、閉じた最初の描画から再開する。
            fun drawPaused(value: Boolean) {
                paused.value = value
                Snapshot.sendApplyNotifications()
                org.robolectric.Shadows.shadowOf(activity.mainLooper).idleFor(java.time.Duration.ofMillis(50))
                root.measure(spec, spec)
                root.layout(0, 0, 480, 480)
                lastRead = null
                lastTilt = null
                root.draw(canvas)
            }
            drawPaused(true)
            assertEquals(null, lastRead)
            assertEquals(null, lastTilt)
            drawPaused(false)
            assertEquals(1.0, lastRead)
            assertEquals(-0.25, lastTilt)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun smallVerticalDriftReusesRowsWhileScrollingAcrossNorth() {
        val base = PanoramaView(degPerPx = 0.1)
        val screen = PanoramaScreen(1000.0, 359.0, 50.0, 500.0)
        val first = requireNotNull(detailForScreen(base, screen, 1000.0, null))
        val drift = screen.copy(headingDeg = 1.0, horizonY = 525.0)
        assertEquals(first, detailForScreen(base, drift, 1000.0, first))
        val next = requireNotNull(detailForScreen(base, drift.copy(headingDeg = 12.0), 1000.0, first))
        assertEquals(first.topDeg, next.topDeg, 0.0)
        assertEquals(first.bottomDeg, next.bottomDeg, 0.0)
        org.junit.Assert.assertNotEquals(first.leftDeg, next.leftDeg, 0.0)
    }

    @Test
    fun scrollingFinishesCurrentRenderAndSkipsIntermediateViews() = runBlocking {
        val first = PanoramaView(spanDeg = 30.0)
        val last = first.copy(leftDeg = 12.0)
        val request = mutableStateOf(first)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val shown = CompletableDeferred<Unit>()
        val frames = mutableListOf<PanoramaView>()
        var previous: PanoramaDetailImage? = null
        val worker = launch {
            renderDetailRequests(PanoramaView(), { request.value }, { previous }, { view, old ->
                assertEquals(frames.lastOrNull(), old?.view)
                if (view == first) {
                    started.complete(Unit)
                    finish.await()
                }
                PanoramaDetailImage(emptyList(), view)
            }, {
                previous = it
                frames += it.view
                if (it.view == last) shown.complete(Unit)
            })
        }
        withTimeout(5000) {
            started.await()
            for (view in listOf(first.copy(leftDeg = 6.0), last)) {
                request.value = view
                Snapshot.sendApplyNotifications()
                kotlinx.coroutines.yield()
            }
            finish.complete(Unit)
            shown.await()
        }
        worker.cancelAndJoin()
        assertEquals(listOf(first, last), frames)
    }

    @Test
    fun prefetchStopsWhenTheNextViewIsRequested() = runBlocking {
        val first = PanoramaView(0.125, 4.0, -4.0, 356.0, 8.0)
        val request = mutableStateOf(first)
        var previous: PanoramaDetailImage? = null
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val moved = CompletableDeferred<Unit>()
        val worker = launch {
            renderDetailRequests(PanoramaView(), { request.value }, { previous },
                { view, _ -> PanoramaDetailImage(emptyList(), view) },
                { previous = it; if (it.view != first) moved.complete(Unit) },
                {
                    started.complete(Unit)
                    try { kotlinx.coroutines.awaitCancellation() } finally { cancelled.complete(Unit) }
                })
        }
        withTimeout(5000) {
            started.await()
            request.value = first.copy(leftDeg = 358.0)
            Snapshot.sendApplyNotifications()
            moved.await()
            cancelled.await()
        }
        worker.cancelAndJoin()
    }

    @Test
    fun stopButtonDisappearsWhenPreviewIsShown() {
        assertEquals(0f, panoramaStopProgress(0f))
        assertEquals(0.99f, panoramaStopProgress(0.99f))
        assertEquals(null, panoramaStopProgress(1f))
        assertEquals(null, panoramaStopProgress(null))
    }

    @Test
    fun showProgressMessageOnlyUntilFirstImage() {
        assertEquals(0f, panoramaMessageProgress(0f, hasImage = false))
        assertEquals(0.4f, panoramaMessageProgress(0.4f, hasImage = false))
        assertEquals(null, panoramaMessageProgress(0.6f, hasImage = true))
        assertEquals(null, panoramaMessageProgress(null, hasImage = true))
        assertEquals(null, panoramaMessageProgress(null, hasImage = false))
    }

    @Test
    fun onlyCompletedPanoramasAreReusedAtTheSameViewpoint() = runBlocking {
        val cache = PanoramaCache()
        val model = PanoramaModel(cache)
        val observer = GeoPoint(36.0, 138.0)
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(FloatArray(81 * 81) { 600f }))
        fun image(draft: Boolean) = PanoramaImage(
            emptyList(), PanoramaView(), grid, 603.6, 36.0, 138.0, 0.0, 0.0, 0, null, null, preview = draft,
        )
        val draft = image(true)
        val full = image(false)
        model.update("terrain", "a", observer, false) { preview ->
            assertEquals(true, model.canCancel)
            preview(draft)
            assertEquals(false, model.canCancel)
            model.cancel()
            null
        }
        assertSame(draft, model.image)
        assertEquals(false, model.failed)
        assertEquals(null, cache.find("terrain", "a", observer))
        model.update("terrain", "a", observer, false) { full }
        val reopened = PanoramaModel(cache)
        reopened.update("terrain", "a", observer, false) { error("作成済みの眺望を再利用する") }
        assertSame(full, reopened.image)
        assertEquals(null, cache.find("terrain", "b", observer))
        assertEquals(null, cache.find("other", "a", observer))
        assertEquals(null, cache.find("terrain", "a", GeoPoint(36.001, 138.0)))
    }

    @Test
    fun cancellingBeforePreviewClearsTheImageAndAllowsRetry() = runBlocking {
        val model = PanoramaModel(PanoramaCache())
        val observer = GeoPoint(36.0, 138.0)
        val started = CompletableDeferred<Unit>()
        val job = launch {
            model.update("terrain", null, observer, true) {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        withTimeout(5000) {
            started.await()
            model.cancel()
            job.join()
        }
        assertEquals(null, model.image)
        assertEquals(false, model.failed)
        assertEquals(false, model.canCancel)
        model.update("terrain", null, observer, true) { null }
        assertEquals(true, model.failed)
    }

    @Test
    fun fullRenderKeepsPixelsAndRidgesInOrderAcrossChunks() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val heights = FloatArray(81 * 81) { (500 + 80 * sin(it % 81 * 0.2) + it / 81).toFloat() }
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(heights))
        val view = PanoramaView(topDeg = 3.0, bottomDeg = -4.0)
        val draft = PanoramaImage(emptyList(), view, grid, 610.0, 36.0, 138.0, 0.0, 0.0, 0, null, null, preview = true)
        try {
            val frame = PanoramaSequence.prepared(grid, draft.eyeM, null, null).colors(view)
            val lines = PanoramaSequence.Lines(view.width, view.height)
            val pixels = IntArray(view.width * view.height)
            lines.terrain(frame, pixels, 0, view.width)
            val expected = Bitmap.createBitmap(pixels, view.width, view.height, Bitmap.Config.ARGB_8888)
            expected.getPixels(pixels, 0, view.width, 0, 0, view.width, view.height)

            val full = builder.renderFull(draft, loadedMap = null)
            val actual = IntArray(pixels.size)
            var left = 0
            for (chunk in full.chunks) {
                chunk.asAndroidBitmap().getPixels(actual, left, view.width, 0, 0, chunk.width, view.height)
                left += chunk.width
            }
            assertEquals(view.width, left)
            assertArrayEquals(pixels, actual)
            val strokes = checkNotNull(full.strokes)
            for (x in 0 until view.width) assertArrayEquals(lines.rows(x), strokes.lines.rows(x))
        } finally {
            builder.close()
        }
    }

    @Test
    fun fullRenderKeepsTheDraftTerrainAndCamera() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 321)), listOf(FloatArray(321 * 321) { 600f }))
        val view = PanoramaView(0.08, 3.0, -4.0, leftDeg = 312.0)
        val draft = PanoramaImage(emptyList(), view, grid, 603.6, 36.0, 138.0, -0.2, 1.0, 0, null, null, preview = true)
        try {
            val full = builder.renderFull(draft, loadedMap = null)
            assertSame(draft.grid, full.grid)
            assertEquals(draft.eyeM, full.eyeM, 0.0)
            assertEquals(draft.skylineDeg, full.skylineDeg, 0.0)
            assertEquals(draft.highestDeg, full.highestDeg, 0.0)
            assertEquals(PanoramaView(topDeg = 3.0, bottomDeg = -4.0), full.view)
            assertEquals(false, full.preview)
        } finally {
            builder.close()
        }
    }

    @Test
    fun changingPanoramaInvalidatesTilesAndRejectsOldPrefetch() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(FloatArray(81 * 81) { 600f }))
        val view = PanoramaView(0.125, 5.0, -5.0, leftDeg = 30.0, spanDeg = 10.0)
        fun image(height: Double) = PanoramaImage(
            emptyList(), PanoramaView(topDeg = 10.0, bottomDeg = -10.0), grid, height,
            36.0, 138.0, 0.0, 0.0, 0, null, null,
        )
        val first = image(603.6)
        val second = image(610.0)
        val targets = PanoramaDetail.prefetch(first.view, null, view)
        try {
            builder.renderDetail(first, view, null)
            assertEquals(true, builder.prefetch(first, targets.first()))
            builder.renderDetail(second, view, null)
            assertEquals(false, builder.prefetch(first, targets.last()))
            assertEquals(true, builder.prefetch(second, targets.first()))
        } finally {
            builder.close()
        }
    }

    @Test
    fun wideViewKeepsColumnOrderAcrossUnevenBatches() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(FloatArray(81 * 81) { 100f + it % 37 }))
        val view = PanoramaView(0.02, 1.0, -1.0, leftDeg = 355.02, spanDeg = 10.1)
        val image = PanoramaImage(emptyList(), view, grid, 135.0, 36.0, 138.0, 0.0, 0.0, 0, null, null)
        try {
            val frame = PanoramaSequence.prepared(grid, image.eyeM, null, null).colors(view)
            val lines = PanoramaSequence.Lines(view.width, view.height)
            val expected = IntArray(view.width * view.height)
            lines.terrain(frame, expected, 0, view.width)
            val actual = builder.renderDetail(image, view, null)
            val pixels = IntArray(expected.size)
            actual.chunks.single().bitmap.asAndroidBitmap().getPixels(pixels, 0, view.width, 0, 0, view.width, view.height)
            assertArrayEquals(expected, pixels)
            val strokes = checkNotNull(actual.strokes)
            for (x in 0 until view.width) assertArrayEquals(lines.rows(x), strokes.lines.rows(x))
        } finally {
            builder.close()
        }
    }

    @Test
    fun movingAcrossChunksMatchesFullRender() = runBlocking {
        val builder = PanoramaBuilder(File("."), "test")
        val heights = FloatArray(81 * 81) { (500 + 100 * sin(it % 81 * 0.2) + it / 81).toFloat() }
        val grid = PanoramaGrid(listOf(PanoramaRing(4.0, 81)), listOf(heights))
        val view = PanoramaView(0.125, 5.0, -5.0, leftDeg = 30.0, spanDeg = 270.0)
        val image = PanoramaImage(emptyList(), view.copy(topDeg = 10.0, bottomDeg = -10.0), grid, 610.0, 36.0, 138.0, 0.0, 0.0, 0, null, null)
        fun pixels(detail: PanoramaDetailImage): IntArray {
            val width = detail.view.width
            val result = IntArray(width * detail.view.height)
            var x = 0
            for (chunk in detail.chunks) {
                chunk.bitmap.asAndroidBitmap().getPixels(result, x, width, chunk.left, 0, chunk.width, chunk.bitmap.height)
                x += chunk.width
            }
            assertEquals(width, x)
            return result
        }
        try {
            var previous = builder.renderDetail(image, view, null)
            val target = PanoramaDetail.prefetch(image.view, null, view).first()
            assertEquals(true, builder.prefetch(image, target))
            assertEquals(false, builder.prefetch(image, target))
            val cached = builder.renderDetail(image, target, null)
            val direct = PanoramaBuilder(File("."), "test")
            try {
                assertArrayEquals(pixels(direct.renderDetail(image, target, null)), pixels(cached))
            } finally {
                direct.close()
            }
            // 横移動を続けても同じ画像を参照し、左端の位置だけを進める。
            val original = previous.chunks.first().bitmap
            val first = builder.renderDetail(image, view.copy(leftDeg = 30.125), previous)
            val second = builder.renderDetail(image, view.copy(leftDeg = 30.25), first)
            assertSame(original, first.chunks.first().bitmap)
            assertSame(original, second.chunks.first().bitmap)
            assertEquals(2, second.chunks.first().left)
            val moves = listOf(
                view.copy(leftDeg = 60.0), view, view.copy(leftDeg = 30.125), view,
                view.copy(leftDeg = 60.0, topDeg = 10.0, bottomDeg = 2.0), view,
                view.copy(leftDeg = 29.875, topDeg = 5.125, bottomDeg = -4.875), view,
                view.copy(leftDeg = 60.0, topDeg = -1.0, bottomDeg = -10.0), view,
                view.copy(topDeg = 5.125, bottomDeg = -4.875),
                view.copy(topDeg = 8.0, bottomDeg = -2.0),
                view.copy(topDeg = 10.0, bottomDeg = 2.0),
                view, view.copy(topDeg = -1.0, bottomDeg = -10.0), view,
            )
            for ((i, next) in moves.withIndex()) {
                // スクロール中も、通常の全体描画と画素が一致する。
                builder.panning = i % 2 == 0
                previous = builder.renderDetail(image, next, previous)
                // 比較先はタイルを持っていない別の描画処理を使う。
                val reference = PanoramaBuilder(File("."), "test")
                val full = try {
                    reference.renderDetail(image, next, null)
                } finally {
                    reference.close()
                }
                assertArrayEquals(pixels(full), pixels(previous))
            }
        } finally {
            builder.close()
        }
    }
}
