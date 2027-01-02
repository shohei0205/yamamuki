// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import XCTest

/// 方位盤の画面を実際に起動して操作する UI テスト。実機でもシミュレータでも動く。
/// 実機で動かすと、端末に入っている山むきの設定をそのまま使い、位置情報の許可には「使用中は許可」で答える。
final class MainScreenUITests: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    override func setUpWithError() throws {
        continueAfterFailure = false
        app.launch()
        answerFirstLaunchPrompts()
    }

    func testMainScreenShowsButtons() {
        XCTAssertTrue(app.buttons["設定"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["© OpenStreetMap contributors"].exists)
        attachScreenshot("方位盤")
    }

    func testSettingsOpensAndCloses() {
        openSheet(button: "設定", title: "設定")
    }

    /// 右下の検索ボタンで山の検索画面を開いて閉じる。
    func testSearchOpensAndCloses() {
        openSheet(button: "山を検索", title: "山の検索")
    }

    /// 山データは設定画面から取得する。
    func testSettingsShowsPeakDataButton() {
        let opener = app.buttons["設定"]
        XCTAssertTrue(opener.waitForExistence(timeout: 10))
        dismissFetchErrorIfShown()
        opener.tap()
        XCTAssertTrue(app.navigationBars["設定"].waitForExistence(timeout: 5))
        // 設定の一覧は画面に入った行だけが作られるので、見つかるまで上へめくる。
        let update = app.buttons.matching(NSPredicate(format: "label == '山データを更新' OR label == '更新を確認'")).firstMatch
        // 画面の中央をなぞるとスライダーに当たってめくれないことがあるので、一覧の右の余白をなぞる。
        let bottom = app.coordinate(withNormalizedOffset: CGVector(dx: 0.98, dy: 0.8))
        let top = app.coordinate(withNormalizedOffset: CGVector(dx: 0.98, dy: 0.3))
        for _ in 0..<8 where !update.exists {
            bottom.press(forDuration: 0.05, thenDragTo: top)
        }
        XCTAssertTrue(update.exists)
        attachScreenshot("設定の山データ")
        app.navigationBars["設定"].buttons["閉じる"].tap()
    }

    func testManualModeSurvivesPanorama() throws {
        dismissFetchErrorIfShown()
        let to3D = app.buttons["眺望（3D）を表示"]
        let to2D = app.buttons["方位盤（2D）を表示"]
        let startedIn3D = to2D.exists
        if startedIn3D { to2D.tap() }
        guard to3D.waitForExistence(timeout: 5) else { throw XCTSkip("地形データが無い") }
        defer { if startedIn3D && to3D.exists { to3D.tap() } }

        let manual = app.buttons["地図を手動で操作します"]
        guard waitUntil({ manual.exists && manual.isEnabled }) else { throw XCTSkip("現在地を取得できない") }
        manual.tap()
        let back = app.buttons["現在地へ戻ります（進行方向が上になります）"]
        XCTAssertTrue(back.waitForExistence(timeout: 5))
        to3D.tap()
        XCTAssertTrue(to2D.waitForExistence(timeout: 5))
        to2D.tap()
        XCTAssertTrue(back.waitForExistence(timeout: 5))
        XCTAssertEqual(back.value as? String, "手動位置モード")
    }

    /// 3D の下部中央のバーの左端のアイコンで横画面プレビューを開き、縦画面に戻す。地形データをダウンロードしていない端末では飛ばす。
    func testLandscapePreview() throws {
        let open = app.buttons["横画面で表示"]
        var switched = false
        if !open.waitForExistence(timeout: 10) {
            let to3D = app.buttons["眺望（3D）を表示"]
            guard to3D.exists else { throw XCTSkip("2D/3D の切り替えが無い") }
            to3D.tap()
            guard open.waitForExistence(timeout: 5) else { throw XCTSkip("地形データが無い") }
            switched = true
        }
        open.tap()
        let back = app.buttons["縦画面に戻る"]
        XCTAssertTrue(waitUntil { self.app.frame.width > self.app.frame.height }, "横向きにならない")
        XCTAssertFalse(app.buttons["設定"].exists)
        XCTAssertFalse(app.buttons["山を検索"].exists)
        // 眺望を作り終えると、左下に地点の札が出る。
        let origin = app.staticTexts["panoramaPreviewOrigin"]
        XCTAssertTrue(origin.waitForExistence(timeout: 30))
        // 切り替えた直後はバーを出さず、画面に触れると出し、しばらく触れないと隠す。
        XCTAssertFalse(back.exists)
        attachScreenshot("横画面プレビュー")
        let sky = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
        sky.tap()
        XCTAssertTrue(back.waitForExistence(timeout: 2))
        attachScreenshot("横画面プレビューのバー")
        XCTAssertTrue(back.waitForNonExistence(timeout: 8))
        sky.tap()
        XCTAssertTrue(back.waitForExistence(timeout: 2))
        app.buttons["左右のスワイプで向きを変えます"].tap()
        app.swipeLeft()
        attachScreenshot("横画面プレビューの手動モード")
        app.buttons["端末の向きに合わせます"].tap()
        // 地点の札をタップしても、詳細は開かない。
        origin.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        XCTAssertFalse(app.buttons["閉じる"].waitForExistence(timeout: 2))
        // バーが隠れていたら、触れて出す。
        if !back.exists { sky.tap() }
        XCTAssertTrue(back.waitForExistence(timeout: 2))
        back.tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        XCTAssertTrue(waitUntil { self.app.frame.width < self.app.frame.height }, "縦向きに戻らない")
        attachScreenshot("縦画面に戻した眺望")
        if switched { app.buttons["方位盤（2D）を表示"].tap() }
    }

    /// 3D の右上のボタンで飛行ベンチマークを始め、計測が出てから閉じて、元の 3D に戻る。地形データをダウンロードしていない端末では飛ばす。
    func testFlightBenchmark() throws {
        let to2D = app.buttons["方位盤（2D）を表示"]
        var switched = false
        if !to2D.waitForExistence(timeout: 10) {
            let to3D = app.buttons["眺望（3D）を表示"]
            guard to3D.exists else { throw XCTSkip("2D/3D の切り替えが無い") }
            to3D.tap()
            guard to2D.waitForExistence(timeout: 5) else { throw XCTSkip("地形データが無い") }
            switched = true
        }
        // 眺望を作り終えるとボタンが出る。
        let start = app.buttons["benchmarkStart"]
        XCTAssertTrue(start.waitForExistence(timeout: 60))
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["benchmarkPanel"].waitForExistence(timeout: 20))
        attachScreenshot("飛行ベンチマーク")
        // スワイプで地点のまわりを回る。
        app.swipeLeft()
        attachScreenshot("飛行ベンチマーク スワイプ後")
        app.buttons["benchmarkClose"].tap()
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertTrue(to2D.exists)
        if switched { to2D.tap() }
    }

    private func waitUntil(_ condition: @escaping () -> Bool) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in condition() }, object: nil)
        return XCTWaiter.wait(for: [expectation], timeout: 5) == .completed
    }

    /// 下のボタンでシートを開き、画面を撮ってから「閉じる」で閉じる。
    private func openSheet(button: String, title: String) {
        let opener = app.buttons[button]
        XCTAssertTrue(opener.waitForExistence(timeout: 10))
        dismissFetchErrorIfShown()
        opener.tap()

        let bar = app.navigationBars[title]
        XCTAssertTrue(bar.waitForExistence(timeout: 5))
        attachScreenshot(title)

        bar.buttons["閉じる"].tap()
        XCTAssertTrue(waitForDisappearance(of: bar))
    }

    /// 初回起動の確認に答える。山データのダウンロードと位置情報の許可は 1 度答えると出なくなる。
    /// ダウンロードの確認はアプリが manifest を取ってから出るので少し長めに待ち、「あとで」で答えてデータ本体は取らない。
    private func answerFirstLaunchPrompts() {
        let peakData = app.alerts["山データのダウンロード"]
        if peakData.waitForExistence(timeout: 5) {
            peakData.buttons["あとで"].tap()
        }
        let allow = app.buttons["許可"]
        if allow.waitForExistence(timeout: 2) {
            allow.tap()
            // 位置情報の許可は OS のダイアログなので、ホーム画面のアプリから探す。文言は OS の版と言語で変わる。
            let systemAlert = springboard.alerts.firstMatch
            if systemAlert.waitForExistence(timeout: 5) {
                let whileUsing = NSPredicate(format: "label CONTAINS '使用中は許可' OR label CONTAINS 'While Using'")
                systemAlert.buttons.matching(whileUsing).firstMatch.tap()
            }
        }
    }

    /// 通信に失敗したときのアラートが出ていると、下のボタンを押せないので閉じる。
    private func dismissFetchErrorIfShown() {
        let error = app.alerts["山データをダウンロードできませんでした"]
        if error.exists {
            error.buttons["閉じる"].tap()
        }
    }

    private func waitForDisappearance(of element: XCUIElement) -> Bool {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        return XCTWaiter.wait(for: [gone], timeout: 5) == .completed
    }

    /// 撮った画面はテスト結果(.xcresult)に残り、Xcode の Report ナビゲータで見られる。
    private func attachScreenshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
