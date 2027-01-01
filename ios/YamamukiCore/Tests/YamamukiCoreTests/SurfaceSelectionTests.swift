// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class SurfaceSelectionTests: XCTestCase {
    private let z9 = SurfaceDataset.esaWorldcoverZ9
    private let z10 = SurfaceDataset.esaWorldcoverZ10
    private let none = InstalledSurfaces(types: [:], datasets: [])
    private var low: InstalledSurfaces { InstalledSurfaces(types: [.low: z9], datasets: [z9]) }
    private var both: InstalledSurfaces { InstalledSurfaces(types: [.low: z9, .standard: z10], datasets: [z9, z10]) }

    private func selection(_ offline: Bool, _ type: SurfaceType?, _ dataset: SurfaceDataset, _ online: OnlineSurface? = nil) -> SurfaceSelection {
        SurfaceSelection(offline: offline, type: type, dataset: dataset, online: online)
    }

    func testWaterUnderlayDependsOnSelectedMapAndInstalledSurface() {
        let surface = selection(true, .standard, z10)
        let map = surface.showOnline(.gsiStd, both)
        XCTAssertTrue(map.usesWaterUnderlay(datasetInstalled: true))
        XCTAssertFalse(map.usesWaterUnderlay(datasetInstalled: false))
        XCTAssertFalse(selection(false, .standard, z10, .gsiStd).usesWaterUnderlay(datasetInstalled: true))
        XCTAssertFalse(selection(true, nil, .gsiTerrainZ11, .gsiStd).usesWaterUnderlay(datasetInstalled: true))
        XCTAssertFalse(surface.usesWaterUnderlay(datasetInstalled: true))
    }

    func testShowsNothingAtFirst() {
        let initial = selection(false, nil, z9)
        XCTAssertEqual(initial.display(none), .none)
        XCTAssertNil(initial.showForestWater(none))
    }

    func testForestWaterUsesInstalledData() {
        let shown = selection(false, .standard, z9, .gsiStd).showForestWater(low)
        XCTAssertEqual(shown, selection(true, .low, z9))
        XCTAssertEqual(shown?.display(low), .forestWater)
        XCTAssertEqual(selection(false, .standard, z10).showForestWater(both)?.type, .standard)
    }

    func testMapWithoutDataDoesNotUseOfflineData() {
        let map = selection(false, nil, z9).showOnline(.gsiPale, none)
        XCTAssertFalse(map.offline)
        XCTAssertEqual(map.display(none), .online(.gsiPale))
    }

    func testMapUsesInstalledDataForPanorama() {
        let map = selection(false, .standard, z10).showOnline(.gsiPale, both)
        XCTAssertEqual(map, selection(true, .standard, z10, .gsiPale))
        XCTAssertEqual(map.display(both), .online(.gsiPale))
    }

    func testNoneTurnsOffMapAndDataButRemembersType() {
        let hidden = selection(true, .standard, z10, .gsiStd).showNone()
        XCTAssertEqual(hidden, selection(false, .standard, z10))
        XCTAssertEqual(hidden.display(both), .none)
    }

    func testUsingAnotherTypeKeepsDisplay() {
        let hidden = selection(false, .standard, z10).use(.low, z9)
        XCTAssertEqual(hidden.display(both), .none)
        XCTAssertEqual(hidden.type, .low)
        let map = selection(false, nil, z9).showOnline(.gsiStd, none).use(.low, z9)
        XCTAssertEqual(map, selection(true, .low, z9, .gsiStd))
    }

    func testDeletingDataFallsBackToTheRest() {
        let standard = selection(true, .standard, z10)
        XCTAssertEqual(standard.settled(low), selection(true, .low, z9))
        XCTAssertEqual(standard.settled(none).display(none), .none)
        let map = selection(true, .standard, z10, .gsiStd).settled(none)
        XCTAssertFalse(map.offline)
        XCTAssertEqual(map.online, .gsiStd)
        XCTAssertEqual(standard.showNone().settled(low), standard.showNone())
    }

    func testMapChosenWithoutDataStartsUsingInstalledData() {
        // オフラインを「使用しない」にして地図だけを選んでいた、前の作りの設定。
        XCTAssertEqual(selection(false, .standard, z10, .gsiStd).settled(both), selection(true, .standard, z10, .gsiStd))
    }

    func testDirectDatasetIsKeptAndTerrainIsReplacedForForestWater() {
        let installed = InstalledSurfaces(types: [.low: z9], datasets: [z9, .esaWorldcoverZ11, .gsiTerrainZ11])
        let direct = selection(true, nil, .esaWorldcoverZ11)
        XCTAssertEqual(direct.showForestWater(installed), direct)
        XCTAssertEqual(selection(true, nil, .gsiTerrainZ11).showForestWater(installed)?.type, .low)
    }

    func testChoosingMapLeavesDirectTerrain() {
        let installed = InstalledSurfaces(types: [.low: z9], datasets: [z9, .gsiTerrainZ11])
        let direct = selection(true, nil, .gsiTerrainZ11)
        // 「表示しない」にしてから地図を選んでも、地形(3D だけ)には戻さない。
        XCTAssertEqual(direct.showNone().showOnline(.gsiStd, installed), selection(true, .low, z9, .gsiStd))
        // 地図を選んだまま地形を直接選んだときは、起動時に合わせ直しても地形のままにする。
        let both = selection(true, nil, .gsiTerrainZ11, .gsiStd)
        XCTAssertEqual(both.settled(installed), both)
        // 地形しか無ければ、地形を使う。
        let only = InstalledSurfaces(types: [:], datasets: [.gsiTerrainZ11])
        XCTAssertEqual(direct.showOnline(.gsiStd, only), both)
    }
}
