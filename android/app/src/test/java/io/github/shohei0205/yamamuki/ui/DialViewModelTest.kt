// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.os.Looper
import io.github.shohei0205.yamamuki.YamamukiApp
import io.github.shohei0205.yamamuki.core.MapCenter
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.PanGeometry
import io.github.shohei0205.yamamuki.core.Tile
import kotlinx.coroutines.runBlocking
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
    fun manualPanoramaReturnsToNorthUpMapCenteredOnSummit() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false) }
        val dial = DialViewModel(app)
        val summit = Mountain("test:1", "筑波山", 36.2253, 140.1067, 877.0)
        dial.setPanorama(true)
        dial.showFromMountain(summit, headingDeg = 233.0, canvasHeight = 600.0)
        val origin = MapCenter(summit.latitude, summit.longitude)
        dial.setPanorama(false, origin, 600.0)
        val state = dial.state.value
        assertFalse(state.panorama)
        assertTrue(state.exploring && state.lockedHeading == 0.0 && state.viewpoint == summit)
        val expected = PanGeometry.centeredViewport(origin, 0.0, state.rangeKm, 600.0)
        assertTrue(state.location?.let { it.latitude == expected.latitude && it.longitude == expected.longitude } == true)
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

        dial.setPanorama(true)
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
