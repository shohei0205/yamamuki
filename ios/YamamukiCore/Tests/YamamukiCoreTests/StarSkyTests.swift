// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest
@testable import YamamukiCore

final class StarSkyTests: XCTestCase {
    private func date(_ text: String) throws -> Date { try XCTUnwrap(ISO8601DateFormatter().date(from: text)) }

    /// 天文計算ライブラリ Skyfield 1.55 で求めた方位と仰角(大気差は 10 ℃・1010 hPa)と比べる。
    func testMatchesSkyfield() throws {
        let betelgeuse = (88.7929, 7.4071), rigel = (78.6345, -8.2016), polaris = (37.9545, 89.2641), vega = (279.2347, 38.7837)
        let kenashi = StarSky.Frame(date: try date("2026-11-09T21:50:00+09:00"), latitude: 35.4157, longitude: 138.5437)
        let asahidake = StarSky.Frame(date: try date("2035-08-12T02:00:00+09:00"), latitude: 43.6636, longitude: 142.8542)
        let expected: [(StarSky.Frame, (Double, Double), Double, Double)] = [
            (kenashi, betelgeuse, 95.964, 21.082), (kenashi, rigel, 115.712, 19.353),
            (kenashi, polaris, 0.355, 35.990), (kenashi, vega, 307.651, 14.520),
            (asahidake, betelgeuse, 83.653, 4.271), (asahidake, rigel, 101.956, 1.051),
            (asahidake, polaris, 0.663, 44.044), (asahidake, vega, 294.302, 33.189),
        ]
        for (frame, star, bearing, elevation) in expected {
            let record = StarSky.Record(rightAscensionDeg: star.0, declinationDeg: star.1, magnitude: 1, colorIndex: 0)
            let place = try XCTUnwrap(frame.place(record))
            XCTAssertEqual(place.bearingDeg, bearing, accuracy: 0.02)
            XCTAssertEqual(place.elevationDeg, elevation, accuracy: 0.02)
        }
    }

    /// 地平線の下の星と、限りより暗い星は出さない。明るい星ほど大きく濃い。
    func testChoosesVisibleStars() throws {
        // シリウス(まだ地平線の下)、リゲル、同じ所に置いた 5 等と 7 等の星。
        let csv = "# 見出し\n101.2872,-16.7161,-1.44,0.01\n78.6345,-8.2016,0.18,-0.03\n78.6345,-8.2016,5,1.5\n78.6345,-8.2016,7,0\n"
        let sky = try XCTUnwrap(StarSky(csv: csv))
        XCTAssertEqual(sky.records.count, 4)
        let stars = sky.stars(at: try date("2026-11-09T21:50:00+09:00"), latitude: 35.4157, longitude: 138.5437)
        XCTAssertEqual(stars.count, 2)
        XCTAssertGreaterThan(stars[0].radius, stars[1].radius)
        XCTAssertGreaterThan(stars[0].alpha, stars[1].alpha)
        // 時間が進むとシリウスも昇る。
        XCTAssertEqual(sky.stars(at: try date("2026-11-09T23:00:00+09:00"), latitude: 35.4157, longitude: 138.5437).count, 3)
    }

    func testRejectsBrokenTable() {
        XCTAssertNil(StarSky(csv: "# 見出しだけ\n"))
        XCTAssertNil(StarSky(csv: "1,2,3\n"))
        XCTAssertNil(StarSky(csv: "1,2,3,x\n"))
    }

    func testColorFollowsIndex() {
        XCTAssertEqual(StarSky.color(-1), 0xAAC3FF)
        XCTAssertEqual(StarSky.color(0), 0xD7E1FF)
        XCTAssertEqual(StarSky.color(1.8), 0xFFBE82)
        XCTAssertEqual(StarSky.color(9), 0xFFBE82)
    }
}
