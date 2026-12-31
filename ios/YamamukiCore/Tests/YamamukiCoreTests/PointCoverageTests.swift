// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import XCTest
@testable import YamamukiCore

// 国境付近の区画の取り込みと警告、スクロールのテストで共用する架空の提供範囲。
let sampleCoverage = try! PointCoverage(JSONSerialization.jsonObject(with: Data("""
{"type":"Polygon","coordinates":[[
    [122,20],[154,20],[154,46],[144,46],[144,45.4],[141.99,45.4],[141.99,46],[139.2,46],
    [139.2,41.8],[131,41.8],[131,34.9],[129.1,34.9],[129.1,33.9],[127.2,33.9],[127.2,32.9],[122,32.9],[122,20]
]]}
""".utf8)))

final class PointCoverageTests: XCTestCase {
    func testHolesIslandsAndSlopingEdges() throws {
        let area = try PointCoverage(JSONSerialization.jsonObject(with: Data("""
{"type":"MultiPolygon","coordinates":[
    [[[0,0],[8,0],[0,8],[0,0]],[[1,1],[3,1],[3,3],[1,3],[1,1]]],
    [[[10,1],[10.1,1],[10,1.1],[10,1]]]
]}
""".utf8)))
        XCTAssertTrue(area.contains(MapCenter(2, 2), scroll: true))
        XCTAssertTrue(area.contains(MapCenter(1, 8.5), scroll: true))
        XCTAssertFalse(area.contains(MapCenter(1, 8.5)))
        XCTAssertTrue(area.contains(MapCenter(-0.1, -0.1), scroll: true))
        XCTAssertFalse(area.contains(MapCenter(-0.16, -0.16), scroll: true))
        XCTAssertFalse(area.contains(MapCenter(2, 2)))
        XCTAssertTrue(area.contains(MapCenter(2, 1)))
        XCTAssertTrue(area.contains(MapCenter(1.01, 10.01)))
        XCTAssertFalse(area.contains(MapCenter(1.2, 10.2)))
        XCTAssertTrue(area.tiles.contains(Tile.of(1.01, 10.01)))
        XCTAssertFalse(area.tiles.contains(Tile.of(2, 2)))
        XCTAssertTrue(area.tiles.contains(Tile.of(3, 2)))
        XCTAssertFalse(area.ignoresMissing(latitude: 1.2, longitude: 10.2)(Tile.of(2, 2)))
        XCTAssertTrue(area.ignoresMissing(latitude: 1.01, longitude: 10.01)(Tile.of(2, 2)))
        let edge = area.bounded(MapCenter(3, 4), MapCenter(5, 5))
        XCTAssertEqual(8, edge.latitude + edge.longitude, accuracy: 1e-8)
        XCTAssertTrue(area.contains(edge))
        XCTAssertEqual(area, try JSONDecoder().decode(PointCoverage.self, from: JSONEncoder().encode(area)))
    }

    func testAbsentOrInvalidGeometry() throws {
        XCTAssertNil(try PointCoverage.read(["metadata": ["coverage": ["regions": ["JP"]]]]))
        XCTAssertThrowsError(try PointCoverage(["type": "Polygon", "coordinates": []] as [String: Any]))
        XCTAssertThrowsError(try PointCoverage(["type": "Polygon", "coordinates": [[[1,1],[2,1],[1,2],[3,2]]]] as [String: Any]))
        let target = MapCenter(60, 0)
        let (center, pull) = MapPull(20).constrain(target, from: target, target: target, scale: 1, heading: 0, coverage: nil)
        XCTAssertEqual(target, center)
        XCTAssertEqual(MapPull(), pull)
    }
}
