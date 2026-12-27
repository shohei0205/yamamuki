// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaToneTests: XCTestCase {
    private func brightness(_ color: UInt32) -> Int { Int((color >> 16) & 0xFF) + Int((color >> 8) & 0xFF) + Int(color & 0xFF) }

    func testHourChoosesTimeOfDay() {
        let expected: [(Int, TimeOfDay)] = [
            (0, .night), (4, .night), (5, .morning), (8, .morning), (9, .day), (15, .day), (16, .evening), (18, .evening), (19, .night), (23, .night),
        ]
        for (hour, time) in expected { XCTAssertEqual(TimeOfDay.at(hour: hour), time, "\(hour) 時") }
    }

    func testDayKeepsOriginalColors() {
        let day = PanoramaTone.of(.day)
        XCTAssertEqual(day.ground(0xFF7A_9A6A), 0xFF7A_9A6A)
        XCTAssertEqual(day.sky(-3), 0xFFD8_E6F2)
        XCTAssertEqual(day.sky(12.5), 0xFFB3_CEEA)
        XCTAssertEqual(day.sky(40), 0xFF8D_B6E2)
    }

    func testNightIsDarkButKeepsRidges() {
        let night = PanoramaTone.of(.night)
        let light = night.ground(0xFFC4_C1BC)
        let dark = night.ground(0xFF4A_6C40)
        XCTAssertLessThan(brightness(light), brightness(0xC4C1BC) * 2 / 3)
        XCTAssertGreaterThan(brightness(light) - brightness(dark), 60, "明るい斜面と暗い斜面を見分けられる")
        XCTAssertEqual(TimeOfDay.allCases.filter { PanoramaTone.of($0).dark }, [.night])
    }

    func testStarsAreSpreadOverTheSky() {
        let stars = PanoramaStars.all
        XCTAssertTrue(stars.allSatisfy { (0...360).contains($0.bearingDeg) && (0...90).contains($0.elevationDeg) && (0...1).contains($0.alpha) })
        // 8 方位のどこを向いても、低い空に星がある。
        for k in 0..<8 {
            let count = stars.filter { $0.bearingDeg >= Double(k * 45) && $0.bearingDeg < Double((k + 1) * 45) && $0.elevationDeg < 30 }.count
            XCTAssertTrue((120...260).contains(count), "方位 \(k * 45)° から: \(count)")
        }
        // Android 版と同じ並びになる。
        XCTAssertEqual(stars[0].bearingDeg, 32.60291576385498, accuracy: 1e-9)
    }
}
