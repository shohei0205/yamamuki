// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceUiStateTest {
    private val types = SurfaceType.entries.map { SurfaceTypeEntry(it) }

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
}
