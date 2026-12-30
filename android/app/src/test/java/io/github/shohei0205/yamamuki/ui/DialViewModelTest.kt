// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.os.Looper
import io.github.shohei0205.yamamuki.YamamukiApp
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.Tile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = YamamukiApp::class)
class DialViewModelTest {
    @Test
    fun restoresManualMapAfterPanoramaWithoutRewindingGps() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false) }
        val dial = DialViewModel(app)
        val gps = GeoPoint(36.0, 140.0)
        dial.onLocation(gps)
        dial.setPanorama(true, 600.0)
        dial.setPanorama(false, 600.0)
        assertFalse(dial.state.value.exploring)

        dial.enterManual(73.0)
        dial.onPan(80f, 40f, 600f, 73.0)
        val viewport = dial.state.value.location
        assertTrue(viewport != gps)
        dial.setPanorama(true, 600.0)
        assertEquals(gps, dial.state.value.location)
        val moved = GeoPoint(36.001, 140.0)
        dial.onLocation(moved)
        dial.setPanorama(false, 600.0)
        val restored = dial.state.value
        assertTrue(restored.exploring)
        assertEquals(viewport, restored.location)
        assertEquals(73.0, restored.lockedHeading)
        assertEquals(moved, restored.observer)
    }

    @Test
    fun centersSelectedSummitAfterEveryPanorama() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false) }
        val dial = DialViewModel(app)
        val summit = Mountain("test:1", "筑波山", 36.2253, 140.1067, 877.0)
        dial.onZoom(1.5f)
        dial.showFromMountain(summit, headingDeg = 73.0, canvasHeight = 600.0)
        val centered = dial.state.value

        // 山頂が画面内に残る移動と、画面外に出る移動のどちらでも、選択直後の中央に戻る。
        for (dx in listOf(80f, 360f)) {
            dial.onPan(dx, 0f, 600f, 73.0)
            assertTrue(centered.location != dial.state.value.location)
            dial.setPanorama(true, 600.0)
            dial.setPanorama(false, 600.0)
            val restored = dial.state.value
            assertEquals(summit, restored.viewpoint)
            assertEquals(centered.location, restored.location)
            assertEquals(73.0, restored.lockedHeading)
            assertEquals(centered.rangeKm, restored.rangeKm, 0.0)
        }
    }

    /** 地表データの画面は設定を直接書き換えるので、[DialViewModel.updateSettings] を通らない変更でも山を読み直すかを確かめる。 */
    @Test
    fun loadsFarMountainsWhenPanoramaDistanceIsExtended() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        // 起動時に通信しないようにする。
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false, minElevationM = 0, panoramaDistanceKm = 140) }
        val tsukuba = Mountain("test:1", "筑波山", 36.2253, 140.1067, 877.0)
        val takao = Mountain("test:2", "高尾山", 35.6251, 139.2437, 599.0)
        val fuji = Mountain("test:3", "富士山", 35.3606, 138.7274, 3776.0)
        val all = listOf(tsukuba, takao, fuji)
        runBlocking {
            app.mountainCache(app.settings.settings.value.peakDataset)
                .replaceTiles(all.map { Tile.of(it.latitude, it.longitude) }.distinct(), all, fetchedAtMillis = 1)
        }
        val dial = DialViewModel(app)
        fun names() = dial.state.value.mountains.map { it.mountain.name }

        dial.setPanorama(true, 600.0)
        dial.showFromMountain(tsukuba, headingDeg = 233.0, canvasHeight = 600.0)
        waitUntil { "高尾山" in names() }
        assertFalse("富士山" in names())

        SurfaceDataViewModel(app).setPanoramaDistance(200)
        waitUntil { "富士山" in names() }
    }

    /** DB は別のスレッドで読むので、画面のスレッドの処理を進めながら待つ。 */
    private fun waitUntil(condition: () -> Boolean) {
        val limit = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < limit) {
            // 読み込みの前の短い待ち時間も進める。
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(5)
        }
        assertTrue(condition())
    }
}
