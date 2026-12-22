// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI

@main
struct YamamukiApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var model = DialModel()

    init() {
        UsageAnalytics.start()
    }

    var body: some Scene {
        WindowGroup {
            DialView(model: model)
        }
    }
}
