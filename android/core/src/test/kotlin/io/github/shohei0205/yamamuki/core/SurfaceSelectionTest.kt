// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SurfaceSelectionTest {
    private val z9 = SurfaceDataset.ESA_WORLDCOVER_Z9
    private val z10 = SurfaceDataset.ESA_WORLDCOVER_Z10
    private val none = InstalledSurfaces(emptyMap(), emptySet())
    private val low = InstalledSurfaces(mapOf(SurfaceType.LOW to z9), setOf(z9))
    private val both = InstalledSurfaces(mapOf(SurfaceType.LOW to z9, SurfaceType.STANDARD to z10), setOf(z9, z10))
    private val initial = SurfaceSelection(offline = false, type = null, dataset = z9, online = null)
    private val standard = SurfaceSelection(offline = true, type = SurfaceType.STANDARD, dataset = z10, online = null)

    @Test
    fun waterUnderlayDependsOnSelectedMapAndInstalledSurface() {
        val map = standard.showOnline(OnlineSurface.GSI_STD, both)
        assertEquals(true, map.usesWaterUnderlay(true))
        assertEquals(false, map.usesWaterUnderlay(false))
        assertEquals(false, map.copy(offline = false).usesWaterUnderlay(true))
        assertEquals(false, map.copy(type = null, dataset = SurfaceDataset.GSI_TERRAIN_Z11).usesWaterUnderlay(true))
        assertEquals(false, standard.usesWaterUnderlay(true))
    }

    @Test
    fun showsNothingAtFirst() {
        assertEquals(SurfaceDisplay.None, initial.display(none))
        assertNull(initial.showForestWater(none))
    }

    @Test
    fun forestWaterUsesInstalledData() {
        val shown = initial.copy(type = SurfaceType.STANDARD, online = OnlineSurface.GSI_STD).showForestWater(low)
        assertEquals(SurfaceSelection(true, SurfaceType.LOW, z9, null), shown)
        assertEquals(SurfaceDisplay.ForestWater, shown?.display(low))
        assertEquals(SurfaceType.STANDARD, standard.showNone().showForestWater(both)?.type)
    }

    @Test
    fun mapWithoutDataDoesNotUseOfflineData() {
        val map = initial.showOnline(OnlineSurface.GSI_PALE, none)
        assertEquals(false, map.offline)
        assertEquals(SurfaceDisplay.Online(OnlineSurface.GSI_PALE), map.display(none))
    }

    @Test
    fun mapUsesInstalledDataForPanorama() {
        val map = standard.showNone().showOnline(OnlineSurface.GSI_PALE, both)
        assertEquals(standard.copy(online = OnlineSurface.GSI_PALE), map)
        assertEquals(SurfaceDisplay.Online(OnlineSurface.GSI_PALE), map.display(both))
    }

    @Test
    fun noneTurnsOffMapAndDataButRemembersType() {
        val hidden = standard.copy(online = OnlineSurface.GSI_STD).showNone()
        assertEquals(standard.copy(offline = false), hidden)
        assertEquals(SurfaceDisplay.None, hidden.display(both))
    }

    @Test
    fun usingAnotherTypeKeepsDisplay() {
        val hidden = standard.showNone().use(SurfaceType.LOW, z9)
        assertEquals(SurfaceDisplay.None, hidden.display(both))
        assertEquals(SurfaceType.LOW, hidden.type)
        val map = initial.showOnline(OnlineSurface.GSI_STD, none).use(SurfaceType.LOW, z9)
        assertEquals(SurfaceSelection(true, SurfaceType.LOW, z9, OnlineSurface.GSI_STD), map)
    }

    @Test
    fun deletingDataFallsBackToTheRest() {
        assertEquals(SurfaceSelection(true, SurfaceType.LOW, z9, null), standard.settled(low))
        assertEquals(SurfaceDisplay.None, standard.settled(none).display(none))
        val map = standard.copy(online = OnlineSurface.GSI_STD).settled(none)
        assertEquals(false, map.offline)
        assertEquals(OnlineSurface.GSI_STD, map.online)
        assertEquals(standard.showNone(), standard.showNone().settled(low))
    }

    @Test
    fun mapChosenWithoutDataStartsUsingInstalledData() {
        // オフラインを「使用しない」にして地図だけを選んでいた、前の作りの設定。
        val before = SurfaceSelection(offline = false, type = SurfaceType.STANDARD, dataset = z10, online = OnlineSurface.GSI_STD)
        assertEquals(before.copy(offline = true), before.settled(both))
    }

    @Test
    fun directDatasetIsKeptAndTerrainIsReplacedForForestWater() {
        val z11 = SurfaceDataset.ESA_WORLDCOVER_Z11
        val terrain = SurfaceDataset.GSI_TERRAIN_Z11
        val installed = low.copy(datasets = setOf(z9, z11, terrain))
        val direct = SurfaceSelection(true, null, z11, null)
        assertEquals(direct, direct.showForestWater(installed))
        assertEquals(SurfaceType.LOW, direct.copy(dataset = terrain).showForestWater(installed)?.type)
    }

    @Test
    fun choosingMapLeavesDirectTerrain() {
        val terrain = SurfaceDataset.GSI_TERRAIN_Z11
        val installed = low.copy(datasets = setOf(z9, terrain))
        val direct = SurfaceSelection(true, null, terrain, null)
        // 「表示しない」にしてから地図を選んでも、地形(3D だけ)には戻さない。
        val map = SurfaceSelection(true, SurfaceType.LOW, z9, OnlineSurface.GSI_STD)
        assertEquals(map, direct.showNone().showOnline(OnlineSurface.GSI_STD, installed))
        // 地図を選んだまま地形を直接選んだときは、起動時に合わせ直しても地形のままにする。
        val both = direct.copy(online = OnlineSurface.GSI_STD)
        assertEquals(both, both.settled(installed))
        // 地形しか無ければ、地形を使う。
        val only = InstalledSurfaces(emptyMap(), setOf(terrain))
        assertEquals(both, direct.showOnline(OnlineSurface.GSI_STD, only))
    }
}
