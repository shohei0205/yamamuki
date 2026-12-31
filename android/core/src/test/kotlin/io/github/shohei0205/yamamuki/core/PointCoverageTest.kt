// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.test.*

// 国境付近の区画の取り込みと警告、スクロールのテストで共用する架空の提供範囲。
internal val sampleCoverage = PointCoverage.decode("""{"type":"Polygon","coordinates":[[
    [122,20],[154,20],[154,46],[144,46],[144,45.4],[141.99,45.4],[141.99,46],[139.2,46],
    [139.2,41.8],[131,41.8],[131,34.9],[129.1,34.9],[129.1,33.9],[127.2,33.9],[127.2,32.9],[122,32.9],[122,20]
]]}""")

class PointCoverageTest {
    @Test fun holesIslandsAndSlopingEdges() {
        val area = PointCoverage.decode("""{"type":"MultiPolygon","coordinates":[
    [[[0,0],[8,0],[0,8],[0,0]],[[1,1],[3,1],[3,3],[1,3],[1,1]]],
    [[[10,1],[10.1,1],[10,1.1],[10,1]]]
]}""")
        assertTrue(area.contains(MapCenter(2.0, 2.0), scroll = true))
        assertTrue(area.contains(MapCenter(1.0, 8.5), scroll = true))
        assertFalse(area.contains(MapCenter(1.0, 8.5)))
        assertTrue(area.contains(MapCenter(-0.1, -0.1), scroll = true))
        assertFalse(area.contains(MapCenter(-0.16, -0.16), scroll = true))
        assertFalse(area.contains(MapCenter(2.0, 2.0)))
        assertTrue(area.contains(MapCenter(2.0, 1.0)))
        assertTrue(area.contains(MapCenter(1.01, 10.01)))
        assertFalse(area.contains(MapCenter(1.2, 10.2)))
        assertTrue(Tile.of(1.01, 10.01) in area.tiles)
        assertFalse(Tile.of(2.0, 2.0) in area.tiles)
        assertTrue(Tile.of(3.0, 2.0) in area.tiles)
        assertFalse(area.ignoresMissing(1.2, 10.2)(Tile.of(2.0, 2.0)))
        assertTrue(area.ignoresMissing(1.01, 10.01)(Tile.of(2.0, 2.0)))
        val edge = area.bounded(MapCenter(3.0, 4.0), MapCenter(5.0, 5.0))
        assertEquals(8.0, edge.latitude + edge.longitude, 1e-8)
        assertTrue(area.contains(edge))
        assertEquals(area.tiles, PointCoverage.decode(area.encode()).tiles)
    }

    @Test fun absentOrInvalidGeometry() {
        assertNull(PointCoverage.read(SimpleJson.parse("""{"metadata":{"coverage":{"regions":["JP"]}}}""")))
        assertFailsWith<PeakDataException> { PointCoverage.decode("""{"type":"Polygon","coordinates":[]}""") }
        assertFailsWith<PeakDataException> { PointCoverage.decode("""{"type":"Polygon","coordinates":[[[1,1],[2,1],[1,2],[3,2]]]}""") }
        val target = MapCenter(60.0, 0.0)
        assertEquals(target to MapPull(), MapPull(20.0).constrain(target, target, target, 1.0, 0.0, null))
    }
}
