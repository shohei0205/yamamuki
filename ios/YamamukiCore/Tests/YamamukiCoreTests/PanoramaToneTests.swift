// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class PanoramaToneTests: XCTestCase {
    private func brightness(_ color: UInt32) -> Int { Int((color >> 16) & 0xFF) + Int((color >> 8) & 0xFF) + Int(color & 0xFF) }

    /// 季節ごとに、朝・昼・夕・夜が始まる時刻と、その 1 分前を日本時間で確かめる。
    func testSeasonChoosesTimeOfDay() throws {
        let expected: [(dates: [String], starts: [String])] = [
            (["03-01", "05-31"], ["05:00", "08:00", "17:00", "19:00"]),
            (["06-01", "08-31"], ["04:30", "07:00", "17:30", "19:30"]),
            (["09-01", "09-30"], ["05:30", "08:00", "16:00", "18:30"]),
            (["10-01", "11-30"], ["05:30", "08:00", "16:00", "18:00"]),
            (["12-01", "01-31"], ["06:30", "09:00", "15:30", "17:30"]),
            (["02-01", "02-28"], ["06:30", "09:00", "15:30", "18:00"]),
        ]
        let order: [TimeOfDay] = [.night, .morning, .day, .evening, .night]
        let parser = ISO8601DateFormatter()
        for (dates, starts) in expected {
            for date in dates {
                func japan(_ time: String) throws -> Date { try XCTUnwrap(parser.date(from: "2026-\(date)T\(time):00+09:00")) }
                for (i, start) in starts.enumerated() {
                    let at = try japan(start)
                    XCTAssertEqual(TimeOfDay.at(at.addingTimeInterval(-60)), order[i], "\(date) \(start) の 1 分前")
                    XCTAssertEqual(TimeOfDay.at(at), order[i + 1], "\(date) \(start)")
                }
                XCTAssertEqual(TimeOfDay.at(try japan("00:00")), .night, "\(date) 0 時")
                XCTAssertEqual(TimeOfDay.at(try japan("23:59")), .night, "\(date) 23 時 59 分")
            }
        }
    }

    /// 端末のタイムゾーンが日本でなくても、月と時刻は日本時間で見る。
    func testTimeOfDayUsesJapanTime() throws {
        let saved = NSTimeZone.default
        defer { NSTimeZone.default = saved }
        NSTimeZone.default = try XCTUnwrap(TimeZone(identifier: "America/Los_Angeles"))
        // 日本では 6 月 1 日 4 時 45 分(夏の朝)。UTC ではまだ 5 月 31 日。
        let date = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-05-31T19:45:00Z"))
        XCTAssertEqual(TimeOfDay.at(date), .morning)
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
