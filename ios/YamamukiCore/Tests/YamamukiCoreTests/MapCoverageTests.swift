// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class MapCoverageTests: XCTestCase {
    func testSourcesShareOneLine() {
        XCTAssertEqual(MapCoverage.Visible.none.sources(includeSurface: false), .none)
        XCTAssertEqual(MapCoverage.Visible.none.sources(includeSurface: true), .surface)
        XCTAssertEqual(MapCoverage.Visible.partial.sources(includeSurface: false), .map)
        XCTAssertEqual(MapCoverage.Visible.partial.sources(includeSurface: true), .both)
        // 地図が画面を覆った直後と、1 秒たった後。
        XCTAssertEqual(MapCoverage.Visible.full.sources(includeSurface: true), .both)
        XCTAssertEqual(MapCoverage.Visible.full.sources(includeSurface: false), .map)
    }

    func testOnlineTilesFollowTheirProjectionCenter() {
        let center = MapCenter(0, 0)
        var frame = SurfaceFrame(centerLat: 0, centerLon: 2, radiusKm: 50)
        frame.onlineOrigin = center
        let tiles = (1022...1025).flatMap { x in (1022...1025).map { SurfaceTile(z: 11, x: x, y: $0) } }
        let meshes = Dictionary(uniqueKeysWithValues: tiles.map { ($0, SurfaceRaster.TileMesh(frame, tile: $0)) })
        XCTAssertEqual(MapCoverage(meshes).visible(frame, observer: center, center: center, heading: 45,
            width: 10, height: 10, originX: 5, originY: 5, pixelsPerKm: 1), .full)
    }

    func testVisibleArea() {
        let frame = SurfaceFrame(centerLat: 0, centerLon: 0, radiusKm: 50)
        let center = MapCenter(0, 0)
        func visible(_ tiles: [SurfaceTile], _ x: Double, _ heading: Double = 0) -> MapCoverage.Visible {
            let meshes = Dictionary(uniqueKeysWithValues: tiles.map { ($0, SurfaceRaster.TileMesh(frame, tile: $0)) })
            return MapCoverage(meshes).visible(frame, observer: center, center: center, heading: heading,
                width: 10, height: 10, originX: x, originY: 5, pixelsPerKm: 1)
        }
        let tiles = (1022...1025).flatMap { x in (1022...1025).map { SurfaceTile(z: 11, x: x, y: $0) } }
        XCTAssertEqual(visible([], 5), .none)
        XCTAssertEqual(visible(tiles, 60), .none)
        XCTAssertEqual(visible(tiles, 5, 45), .full)
        XCTAssertEqual(visible(tiles, 40), .partial)
        XCTAssertEqual(visible(tiles.filter { $0 != SurfaceTile(z: 11, x: 1024, y: 1024) }, 5), .partial)
        XCTAssertEqual(visible(tiles.filter { $0 != SurfaceTile(z: 11, x: 1022, y: 1022) }, 5), .full)
    }
}
