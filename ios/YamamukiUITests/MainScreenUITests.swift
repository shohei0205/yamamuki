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

    /// 山データは設定画面から取得する(事前ダウンロードのボタンは Features.areaDownload で隠している)。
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
