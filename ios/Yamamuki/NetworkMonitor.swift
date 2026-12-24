// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import Network

/// 端末が通信できる状態か(圏外・機内モードでないか)を流す。
/// 圏外なら通信を試す前に分かるので、取得を控えてオフラインとして動かすのに使う。
/// つながっていると判定されても、電波が弱いなどで実際の通信は失敗することがある。
final class NetworkMonitor {
    var onChange: ((Bool) -> Void)?
    /// Wi-Fi(か有線)で通信しているかが届く。地図(地理院タイル)を Wi-Fi 接続時だけ取る設定に使う。
    var onWifiChange: ((Bool) -> Void)?

    private let monitor = NWPathMonitor()

    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            self?.onChange?(path.status == .satisfied)
            self?.onWifiChange?(path.status == .satisfied && (path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)))
        }
        monitor.start(queue: .main)
    }

    deinit {
        monitor.cancel()
    }
}

/// 地図(地理院タイル)を今取ってよいか。設定と回線の状態は画面の側で変わり、タイルを取る側は別のところで 1 枚ごとに読むので、鍵を掛けて持つ。
final class OnlineSurfaceGate: @unchecked Sendable {
    private let lock = NSLock()
    private var wifiOnly = false
    /// 回線の状態が届くまでは、Wi-Fi ではないとみなす(モバイル通信で取ってしまわないように)。
    private var onWifi = false

    var allowed: Bool { lock.withLock { !wifiOnly || onWifi } }

    func set(wifiOnly: Bool) { lock.withLock { self.wifiOnly = wifiOnly } }

    func set(onWifi: Bool) { lock.withLock { self.onWifi = onWifi } }
}
