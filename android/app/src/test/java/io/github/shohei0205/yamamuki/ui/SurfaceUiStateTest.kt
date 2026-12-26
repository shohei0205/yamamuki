// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceSetSummary
import io.github.shohei0205.yamamuki.core.SurfaceType
import io.github.shohei0205.yamamuki.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceUiStateTest {
    private val types = SurfaceType.entries.map { SurfaceTypeEntry(it) }

    @Test
    fun accelerationSwitchMatchesAvailableViews() {
        assertEquals(R.string.settings_hardware_acceleration_map_only_description, accelerationDescription(true, false))
        assertEquals(R.string.settings_hardware_acceleration_map_description, accelerationDescription(true, true))
        assertEquals(R.string.settings_hardware_acceleration_description, accelerationDescription(false, true))
        assertNull(accelerationDescription(false, false))
    }

    @Test
    fun panoramaIsNotOfferedWithoutTerrain() {
        val entries = listOf(SurfaceDataEntry(SurfaceDataset.ESA_WORLDCOVER_Z10, installed = null))

        assertFalse(SurfaceUiState().panoramaOffered)
        assertFalse(SurfaceUiState(types = types, entries = entries).panoramaOffered)
    }

    @Test
    fun panoramaIsOfferedWhenAnyTypeHasTerrain() {
        val offered = types.map { it.copy(terrainOffered = it.type == SurfaceType.STANDARD) }

        assertTrue(SurfaceUiState(types = offered).panoramaOffered)
    }

    @Test
    fun panoramaIsOfferedWhenTerrainCanBeChosenDirectly() {
        val entries = listOf(SurfaceDataEntry(SurfaceDataset.GSI_TERRAIN_Z9, installed = null))

        assertTrue(SurfaceUiState(types = types, entries = entries).panoramaOffered)
    }

    @Test
    fun forestWaterNeedsInstalledOrDownloadableData() {
        val selection = Settings().surfaceSelection
        val available = types.map { it.copy(available = SurfaceSetSummary(1, null, false)) }
        val installed = types.map { it.copy(current = SurfaceDataset.ESA_WORLDCOVER_Z9) }

        assertFalse(SurfaceUiState(types = types).forestWaterChoosable(selection))
        assertTrue(SurfaceUiState(types = available).forestWaterChoosable(selection))
        assertFalse(SurfaceUiState(types = available).forestWaterReady(selection))
        // 確かめているあいだはダウンロードを始められないが、取得済みのデータは選べる。
        assertFalse(SurfaceUiState(types = available, checking = true).forestWaterChoosable(selection))
        assertTrue(SurfaceUiState(types = installed, checking = true).forestWaterChoosable(selection))
    }
}
