// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreLocation
import UIKit

/// 画面の向き。ふだんは縦に固定し、眺望の横画面プレビューのあいだだけ横向き(左右どちらでも)にする。
/// Info.plist は縦だけのままにして、横に持って起動しても縦で始まるようにする。プレビュー中の向きは `AppDelegate` が答える。
@MainActor
enum ScreenOrientation {
    fileprivate static var allowed: UIInterfaceOrientationMask = .portrait

    static func setLandscape(_ landscape: Bool) {
        let mask: UIInterfaceOrientationMask = landscape ? .landscape : .portrait
        guard allowed != mask else { return }
        allowed = mask
        guard let scene else { return }
        if #available(iOS 16.0, *) {
            for window in scene.windows { window.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations() }
            scene.requestGeometryUpdate(.iOS(interfaceOrientations: mask))
        } else {
            let device: UIDeviceOrientation = landscape ? .landscapeLeft : .portrait
            UIDevice.current.setValue(device.rawValue, forKey: "orientation")
            UIViewController.attemptRotationToDeviceOrientation()
        }
    }

    /// 方位を測る基準にする、画面の上に当たる端末の辺。画面の向きと端末の向きは、横のとき左右の呼び名が逆になる。
    static var headingOrientation: CLDeviceOrientation {
        switch scene?.interfaceOrientation {
        case .landscapeLeft: return .landscapeRight
        case .landscapeRight: return .landscapeLeft
        default: return .portrait
        }
    }

    /// 画面の回転の角度(`Heading.azimuthFromRotationMatrix` に渡す)。90 は端末の右の辺が上に来た状態。
    static var rotationDeg: Int {
        switch headingOrientation {
        case .landscapeLeft: return 90
        case .landscapeRight: return 270
        default: return 0
        }
    }

    private static var scene: UIWindowScene? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
    }
}

/// 許す画面の向きを答える。
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        ScreenOrientation.allowed
    }
}
