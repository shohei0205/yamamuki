// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.settings

import android.Manifest
import android.app.Application
import android.content.Context
import io.github.shohei0205.yamamuki.core.InstalledPeakData
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.PeakDataset
import io.github.shohei0205.yamamuki.core.TimeOfDay
import io.github.shohei0205.yamamuki.data.PeakDataStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 初回起動の確認を済ませたかの記録が、自動バックアップから戻った設定に引きずられないかを確かめる。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppSettingsTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        listOf(AppSettings.PREFS_NAME, AppSettings.FIRST_LAUNCH_PREFS_NAME).forEach { prefs(it).edit().clear().commit() }
        PeakDataset.entries.forEach { PeakDataStore(context, it).clear() }
    }

    @Test
    fun gpuChoicePersistsButOnlyAppliesToPerspective() {
        val settings = AppSettings(context)
        assertTrue(settings.settings.value.panoramaPerspective)
        for (gpu in listOf(false, true)) for (perspective in listOf(false, true)) {
            settings.update { it.copy(panoramaGpu = gpu, panoramaPerspective = perspective) }
            val saved = AppSettings(context).settings.value
            assertEquals(gpu, saved.panoramaGpu)
            assertEquals(perspective, saved.panoramaPerspective)
            assertEquals(gpu && perspective, saved.usePanoramaGpu)
            assertEquals(gpu, saved.copy(panoramaPerspective = true).usePanoramaGpu)
        }
    }

    @Test
    fun panoramaGpuDefaultsOnAndSurvivesRestart() {
        val settings = AppSettings(context)
        assertTrue(settings.settings.value.panoramaGpu)
        settings.update { it.copy(panoramaGpu = false) }
        val reopened = AppSettings(context)
        assertFalse(reopened.settings.value.panoramaGpu)
        reopened.update { it.copy(panoramaGpu = true) }
        assertTrue(AppSettings(context).settings.value.panoramaGpu)
    }

    @Test
    fun firstLaunchIsNotAsked() {
        assertFalse(AppSettings(context).settings.value.peakDataAsked)
    }

    @Test
    fun answerIsKeptOutsideBackedUpSettings() {
        AppSettings(context).update { it.copy(peakDataAsked = true) }

        assertFalse(prefs(AppSettings.PREFS_NAME).contains(KEY))
        assertTrue(AppSettings(context).settings.value.peakDataAsked)
    }

    @Test
    fun restoredAnswerWithoutPeakDataIsAskedAgain() {
        // 0.10.0 までのバックアップから settings だけが戻った状態(山データの記録と位置情報の許可は戻らない)。
        prefs(AppSettings.PREFS_NAME).edit().putBoolean(KEY, true).commit()

        assertFalse(AppSettings(context).settings.value.peakDataAsked)
        assertFalse(prefs(AppSettings.PREFS_NAME).contains(KEY))
    }

    @Test
    fun answerIsCarriedOverWhenPeakDataIsInstalled() {
        prefs(AppSettings.PREFS_NAME).edit().putBoolean(KEY, true).commit()
        PeakDataStore(context, PeakDataset.OSM_PEAKS).save(installed())

        assertTrue(AppSettings(context).settings.value.peakDataAsked)
    }

    @Test
    fun answerIsCarriedOverWhenLocationIsGranted() {
        // 「あとで」を選んでから位置情報を許した利用者は、山データが無くても答え済みのまま。
        prefs(AppSettings.PREFS_NAME).edit().putBoolean(KEY, true).commit()
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)

        assertTrue(AppSettings(context).settings.value.peakDataAsked)
    }

    @Test
    fun onlineSurfaceIsKeptWithoutOfflineSurface() {
        // オフラインデータを「使用しない」にしても、オンラインデータの選択は残る。
        AppSettings(context).update { it.copy(showSurface = false, onlineSurface = OnlineSurface.GSI_STD) }

        assertEquals(OnlineSurface.GSI_STD, AppSettings(context).settings.value.onlineSurface)
    }

    @Test
    fun hiddenOnlineSurfaceIsNotCarriedOver() {
        // 別々に選べるようになる前の、「表示しない」を選んだ設定。前に選んだ地図の記録が残っている。
        prefs(AppSettings.PREFS_NAME).edit().putBoolean("show_surface", false).putString("online_surface", "gsi-pale").commit()
        assertNull(AppSettings(context).settings.value.onlineSurface)

        // 地図を表示していた設定は、そのまま引き継ぐ。
        prefs(AppSettings.PREFS_NAME).edit().putBoolean("show_surface", true).commit()
        assertEquals(OnlineSurface.GSI_PALE, AppSettings(context).settings.value.onlineSurface)
    }

    @Test
    fun pinchModeIsTogetherUntilChosen() {
        assertEquals(PinchMode.TOGETHER, AppSettings(context).settings.value.pinchMode)

        AppSettings(context).update { it.copy(pinchMode = PinchMode.SEPARATE) }
        assertEquals(PinchMode.SEPARATE, AppSettings(context).settings.value.pinchMode)
    }

    @Test
    fun panoramaTimeIsAutoUntilChosen() {
        assertEquals(PanoramaTime.AUTO, AppSettings(context).settings.value.panoramaTime)

        AppSettings(context).update { it.copy(panoramaTime = PanoramaTime.EVENING) }
        assertEquals(PanoramaTime.EVENING, AppSettings(context).settings.value.panoramaTime)
        assertEquals(TimeOfDay.NIGHT, PanoramaTime.AUTO.at(TimeOfDay.NIGHT))
        assertEquals(TimeOfDay.MORNING, PanoramaTime.MORNING.at(TimeOfDay.NIGHT))
    }

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun installed() = InstalledPeakData(
        version = "2026-10-07",
        sourceTimestamp = "",
        mountainCount = 1,
        manifestEtag = null,
        installedAtMillis = 0,
        readerVersion = 1,
        dataSha256 = null,
        manifestSha256 = null,
        experimental = false,
    )

    private companion object {
        const val KEY = "peak_data_asked"
    }
}
