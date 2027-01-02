// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.Test
import kotlin.test.assertEquals

class MapCoverageTest {
    private val frame = SurfaceFrame(0.0, 0.0, 50.0)
    private val center = MapCenter(0.0, 0.0)

    private fun visible(tiles: List<SurfaceTile>, x: Double, heading: Double = 0.0) =
        MapCoverage(tiles.associateWith { SurfaceRaster.TileMesh(frame, it) })
            .visible(frame, center, center, heading, 10.0, 10.0, x, 5.0, 1.0)

    @Test fun sourcesShareOneLine() {
        assertEquals(MapCoverage.Sources.NONE, MapCoverage.Visible.NONE.sources(false))
        assertEquals(MapCoverage.Sources.SURFACE, MapCoverage.Visible.NONE.sources(true))
        assertEquals(MapCoverage.Sources.MAP, MapCoverage.Visible.PARTIAL.sources(false))
        assertEquals(MapCoverage.Sources.BOTH, MapCoverage.Visible.PARTIAL.sources(true))
        // 地図が画面を覆った直後と、1 秒たった後。
        assertEquals(MapCoverage.Sources.BOTH, MapCoverage.Visible.FULL.sources(true))
        assertEquals(MapCoverage.Sources.MAP, MapCoverage.Visible.FULL.sources(false))
    }

    @Test fun onlineTilesFollowTheirProjectionCenter() {
        val moved = frame.copy(centerLon = 2.0, onlineOrigin = center)
        val tiles = (1022..1025).flatMap { x -> (1022..1025).map { y -> SurfaceTile(11, x, y) } }
        val coverage = MapCoverage(tiles.associateWith { SurfaceRaster.TileMesh(moved, it) })
        assertEquals(MapCoverage.Visible.FULL, coverage.visible(moved, center, center, 45.0, 10.0, 10.0, 5.0, 5.0, 1.0))
    }

    @Test fun visibleArea() {
        val tiles = (1022..1025).flatMap { x -> (1022..1025).map { y -> SurfaceTile(11, x, y) } }
        assertEquals(MapCoverage.Visible.NONE, visible(emptyList(), 5.0))
        assertEquals(MapCoverage.Visible.NONE, visible(tiles, 60.0))
        assertEquals(MapCoverage.Visible.FULL, visible(tiles, 5.0, 45.0))
        assertEquals(MapCoverage.Visible.PARTIAL, visible(tiles, 40.0))
        assertEquals(MapCoverage.Visible.PARTIAL, visible(tiles - SurfaceTile(11, 1024, 1024), 5.0))
        assertEquals(MapCoverage.Visible.FULL, visible(tiles - SurfaceTile(11, 1022, 1022), 5.0))
    }
}
