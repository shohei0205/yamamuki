// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.os.Looper
import io.github.shohei0205.yamamuki.YamamukiApp
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.PeakDataset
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
    fun searchKeepsMapStillUntilClosed() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false) }
        val dial = DialViewModel(app)
        val first = GeoPoint(36.0, 140.0)
        val moved = GeoPoint(36.01, 140.0)
        dial.onLocation(first)
        dial.openSearch()
        dial.onLocation(moved)
        assertEquals(moved, dial.state.value.pendingLocation)
        assertEquals(first, dial.state.value.location)
        assertEquals(first, dial.state.value.observer)
        dial.closeSearch()
        assertEquals(moved, dial.state.value.location)

        dial.enterManual(73.0)
        dial.onPan(80f, 40f, 600f, 73.0)
        val before = dial.state.value
        dial.openSearch()
        dial.onLocation(first)
        dial.closeSearch()
        val after = dial.state.value
        assertEquals(before.location, after.location)
        assertEquals(before.lockedHeading, after.lockedHeading)
        assertEquals(before.rangeKm, after.rangeKm, 0.0)
        assertEquals(first, after.observer)
    }

    @Test
    fun settingsPauseMapUntilClosedAndApplyOnlyChangedRange() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false, initialRangeKm = 15) }
        val dial = DialViewModel(app)
        val first = GeoPoint(36.0, 140.0)
        val moved = GeoPoint(36.01, 140.0)
        dial.onLocation(first)
        dial.onZoom(1.5f)
        val zoomed = dial.state.value.rangeKm
        dial.openSettings()
        dial.onLocation(moved)
        assertTrue(dial.state.value.mapPaused)
        assertEquals(first, dial.state.value.location)
        dial.closeSettings()
        assertFalse(dial.state.value.mapPaused)
        assertEquals(moved, dial.state.value.location)
        assertEquals(zoomed, dial.state.value.rangeKm, 0.0)

        dial.enterManual(73.0)
        dial.onPan(80f, 40f, 600f, 73.0)
        val center = dial.state.value.location
        dial.openSettings()
        dial.updateSettings { it.copy(initialRangeKm = 30) }
        dial.onLocation(first)
        assertEquals(zoomed, dial.state.value.rangeKm, 0.0)
        assertEquals(moved, dial.state.value.observer)
        dial.closeSettings()
        assertEquals(30.0, dial.state.value.rangeKm, 0.0)
        assertEquals(center, dial.state.value.location)
        assertEquals(73.0, dial.state.value.lockedHeading)
        assertEquals(first, dial.state.value.observer)
    }

    @Test
    fun surfaceDataKeepsManualViewAndDefersLocationUntilClosed() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false) }
        val dial = DialViewModel(app)
        dial.onLocation(GeoPoint(36.0, 140.0))
        dial.enterManual(73.0)
        dial.onPan(80f, 40f, 600f, 73.0)
        val before = dial.state.value
        dial.openSettings(SettingsPage.SURFACE_DATA)
        val moved = GeoPoint(36.01, 140.0)
        dial.onLocation(moved)
        assertTrue(dial.state.value.mapPaused)
        assertEquals(before.observer, dial.state.value.observer)
        dial.closeSettings()
        val after = dial.state.value
        assertFalse(after.mapPaused)
        assertEquals(moved, after.observer)
        assertEquals(before.location, after.location)
        assertEquals(before.lockedHeading, after.lockedHeading)
        assertEquals(before.rangeKm, after.rangeKm, 0.0)
    }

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
        dial.openSearch()
        val moved = GeoPoint(36.01, 140.0)
        dial.onLocation(moved)
        dial.showFromMountain(summit, headingDeg = 73.0, canvasHeight = 600.0)
        val centered = dial.state.value
        assertEquals(null, centered.search)
        assertEquals(summit, centered.viewpoint)
        assertEquals(moved, centered.gpsLocation)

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
        checkPanoramaDistanceChange(surfaceDataOpen = false)
    }

    @Test
    fun defersFarMountainsUntilSurfaceDataCloses() {
        checkPanoramaDistanceChange(surfaceDataOpen = true)
    }

    private fun checkPanoramaDistanceChange(surfaceDataOpen: Boolean) {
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

        if (surfaceDataOpen) dial.openSettings(SettingsPage.SURFACE_DATA)
        SurfaceDataViewModel(app).setPanoramaDistance(200)
        if (surfaceDataOpen) {
            waitUntil { dial.state.value.settings.panoramaDistanceKm == 200 }
            assertFalse(dial.state.value.loading)
            assertFalse("富士山" in names())
            dial.closeSettings()
        }
        waitUntil { "富士山" in names() }
    }

    @Test
    fun reopensSearchImmediatelyAndRebuildsWhenFilterChanges() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false, peakGroups = emptySet()) }
        val high = Mountain("test:high", "北山", 36.0, 137.0, 2200.0, tags = listOf("百名山"))
        val low = Mountain("test:low", "南山", 36.01, 137.01, 10.0)
        runBlocking {
            app.mountainCache(app.settings.settings.value.peakDataset)
                .replaceTiles(listOf(Tile.of(36.0, 137.0)), listOf(high, low), fetchedAtMillis = 1)
        }
        val dial = DialViewModel(app)
        dial.openSearch()
        dial.onSearchQuery("山")
        waitUntil { dial.state.value.search?.loading == false }
        assertEquals(listOf(high, low), dial.state.value.search?.results?.all)
        dial.closeSearch()
        dial.openSearch()
        assertFalse(dial.state.value.search!!.loading)
        assertTrue(dial.state.value.search!!.results.isEmpty())
        dial.closeSearch()
        app.settings.update { it.copy(peakGroups = setOf("百名山")) }
        waitUntil { dial.state.value.settings.peakGroups == setOf("百名山") }
        dial.openSearch()
        dial.onSearchQuery("山")
        waitUntil { dial.state.value.search?.loading == false }
        assertEquals(listOf(high), dial.state.value.search?.results?.all)
        dial.closeSearch()
        val other = PeakDataset.entries.first { it != dial.state.value.settings.peakDataset }
        dial.updateSettings { it.copy(peakDataset = other) }
        dial.openSearch()
        waitUntil { dial.state.value.search?.loading == false }
        assertTrue(dial.state.value.search!!.noData)
    }

    @Test
    fun manualPanKeepsNationalListAcrossFetchBoundaryAtAllScales() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false, minElevationM = 0) }
        val mountains = listOf(
            Mountain("test:near", "奥穂高岳", 36.2892, 137.648, 3190.0),
            Mountain("test:far", "羊蹄山", 42.826, 140.811, 1898.0),
        )
        runBlocking {
            app.mountainCache(app.settings.settings.value.peakDataset)
                .replaceTiles(mountains.map { Tile.of(it.latitude, it.longitude) }, mountains, fetchedAtMillis = 1)
        }
        val dial = DialViewModel(app)
        dial.onLocation(GeoPoint(36.0, 137.65))
        dial.onZoom((dial.state.value.rangeKm / 160).toFloat())
        waitUntil { !dial.state.value.loading && dial.state.value.mountains.isNotEmpty() }
        assertFalse(dial.state.value.mountains.any { it.mountain.id == "test:far" })
        dial.enterManual(0.0)
        waitUntil { !dial.state.value.loading && dial.state.value.mountains.any { it.mountain.id == "test:far" } }
        val original = dial.state.value.mountains
        for (dx in listOf(160f, -160f)) {
            dial.onPan(dx, 0f, 640f, 0.0)
            waitUntil { dial.state.value.checkingCoverage }
            assertFalse(dial.state.value.loading)
            waitUntil { !dial.state.value.checkingCoverage }
            assertTrue(original === dial.state.value.mountains)
        }
        // 以前は 40 km 以下にすると周辺だけを読み直していた。
        for (range in listOf(40.0, 20.0, 2.0, 640.0, 40.0)) {
            dial.onZoom((dial.state.value.rangeKm / range).toFloat())
            waitUntil { !dial.state.value.loading && !dial.state.value.checkingCoverage }
            assertEquals(range, dial.state.value.rangeKm, 0.001)
            assertTrue(original === dial.state.value.mountains)
        }
        // 眺望は引き続き周辺だけを使う。
        dial.setPanorama(true, 600.0)
        waitUntil { !dial.state.value.loading && dial.state.value.mountains.none { it.mountain.id == "test:far" } }
        // 復帰直後から全国分を使い、区画の確認が終わっても一覧を差し替えない。
        dial.setPanorama(false, 600.0)
        assertTrue(original === dial.state.value.mountains)
        assertFalse(dial.state.value.loading)
        waitUntil { !dial.state.value.checkingCoverage }
        assertTrue(original === dial.state.value.mountains)
    }

    @Test
    fun widePanReusesLoadedMountainsAndKeepsObserver() {
        val app = RuntimeEnvironment.getApplication() as YamamukiApp
        app.settings.update { it.copy(peakDataAsked = true, autoCheckPeakData = false, minElevationM = 0) }
        val peak = Mountain("test:alps", "奥穂高岳", 36.2892, 137.648, 3190.0)
        runBlocking {
            app.mountainCache(app.settings.settings.value.peakDataset)
                .replaceTiles(listOf(Tile.of(peak.latitude, peak.longitude)), listOf(peak), fetchedAtMillis = 1)
        }
        val dial = DialViewModel(app)
        val eye = GeoPoint(35.0, 137.65)
        dial.onLocation(eye)
        dial.enterManual(0.0)
        dial.onZoom(0.01f)
        fun target() = dial.state.value.mountains.firstOrNull { it.mountain.id == peak.id }
        waitUntil { !dial.state.value.loading && !dial.state.value.checkingCoverage && target() != null }
        val original = target()
        // 640 px で 640 km。80 km の移動では読み直さず、計 160 km で読み直す。
        dial.onPan(80f, 0f, 640f, 0.0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        assertFalse(dial.state.value.loading)
        assertFalse(dial.state.value.checkingCoverage)
        dial.onPan(80f, 0f, 640f, 0.0)
        waitUntil { dial.state.value.checkingCoverage }
        assertFalse(dial.state.value.loading)
        waitUntil { !dial.state.value.checkingCoverage }
        assertTrue(dial.state.value.observer == eye)
        assertTrue(target() == original)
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
