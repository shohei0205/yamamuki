// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreLocation
import CoreMotion
import YamamukiCore

/// 現在地と、端末を向けている方位角(真北基準)を流す。
/// 方位は、Core Motion の端末の姿勢(磁北基準)から、Android 版と同じ式で背面の向きを求める。Core Location の heading は
/// 画面の上端を基準にするので、縦画面のまま端末を横に倒すと、背面を向けた方向から 90° ずれるため。
/// heading は、偏角(真方位と磁方位の差)と精度の判定に使う。姿勢が使えないときは heading をそのまま方位にする。
/// 姿勢も heading もすでに平滑化されているので、アプリ側では平滑化せず、[headingStepDeg] 以上変わったときだけ流す
/// (間引いた値を平滑化すると、端末を止めたときに追いつく前に値が来なくなり、ずれたまま止まる)。
final class LocationService: NSObject, CLLocationManagerDelegate {
    var onLocation: ((CLLocation) -> Void)?
    var onHeading: ((Double) -> Void)?
    /// 方位の精度が低い(ずれているかもしれない)か。変わったときに呼ぶ。
    var onHeadingAccuracyLow: ((Bool) -> Void)?
    var onAuthorizationChange: ((CLAuthorizationStatus) -> Void)?

    private let manager = CLLocationManager()
    private let motion = CMMotionManager()
    private var headingAccuracyLow = false
    /// 磁方位に足して真方位にする角度。使える heading が届くまでは nil で、そのあいだは方位を流さない。
    private var declinationDeg: Double?
    /// 姿勢から求めた方位を流しているか。false のあいだは heading をそのまま流す。
    private var usesMotionHeading = false
    /// 最後に流した、姿勢から求めた方位。
    private var lastHeading: Double?
    /// 姿勢から求めた方位を流す、変化の大きさ(度)。
    private var headingStepDeg = 1.0
    /// 精度が直前よりはっきり悪い位置で現在地が飛ばないよう、使う位置を選ぶ(Android 版と同じ判定)。
    private let filter = LocationFilter()

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 20
        manager.headingFilter = 1
        manager.headingOrientation = .portrait
        motion.deviceMotionUpdateInterval = Self.motionInterval
    }

    /// 測る精度を変える。精度を下げると GPS を使う時間が減り、方位も細かな変化では届かなくなる。
    func apply(_ precision: SensorPrecision) {
        switch precision {
        case .saver:
            manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
            manager.headingFilter = 2
        case .standard:
            manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
            manager.headingFilter = 1
        case .precise:
            manager.desiredAccuracy = kCLLocationAccuracyBest
            manager.headingFilter = 1
        }
        headingStepDeg = manager.headingFilter
        motion.deviceMotionUpdateInterval = precision == .saver ? Self.saverMotionInterval : Self.motionInterval
    }

    var authorization: CLAuthorizationStatus { manager.authorizationStatus }

    var isAuthorized: Bool {
        authorization == .authorizedWhenInUse || authorization == .authorizedAlways
    }

    func requestAuthorization() {
        manager.requestWhenInUseAuthorization()
    }

    /// 正確な位置が許可されているか。「正確な位置情報」をオフにされると、位置はおおよそ(数 km 単位)になる。
    var isPreciseLocation: Bool { manager.accuracyAuthorization == .fullAccuracy }

    /// アプリを使っている間だけ、正確な位置の許可を求める。理由の文は Info.plist の
    /// NSLocationTemporaryUsageDescriptionDictionary の `PeakDirection` に書く。
    /// 許可が変わったときは locationManagerDidChangeAuthorization でも届く。[completion] には、答えたあとに
    /// 正確な位置が許可されているかをメインスレッドで渡す(断られたときや、許可の画面が出なかったときは false)。
    func requestPreciseLocation(completion: @escaping (Bool) -> Void) {
        manager.requestTemporaryFullAccuracyAuthorization(withPurposeKey: "PeakDirection") { [weak self] _ in
            DispatchQueue.main.async { completion(self?.isPreciseLocation ?? false) }
        }
    }

    func start() {
        if isAuthorized {
            // 最初に端末が持っている直近の位置を流し、以降は更新を流す。
            if let last = manager.location { send(last) }
            manager.startUpdatingLocation()
        }
        #if DEBUG
        // シミュレータにはコンパスが無いので、ストア用のスクリーンショットを撮るときは起動時の引数で方位を固定する
        // (例: xcrun simctl launch <端末> <アプリ ID> -fixedHeading 30)。開発版だけで効く。
        if let fixed = UserDefaults.standard.string(forKey: "fixedHeading").flatMap(Double.init) {
            onHeading?(fixed)
            return
        }
        #endif
        if CLLocationManager.headingAvailable() { manager.startUpdatingHeading() }
        startMotion()
    }

    func stop() {
        manager.stopUpdatingLocation()
        manager.stopUpdatingHeading()
        motion.stopDeviceMotionUpdates()
        // 次に測り始めたとき、止めていたあいだに変わった値を使わないよう、heading が届くところからやり直す。
        usesMotionHeading = false
        declinationDeg = nil
        lastHeading = nil
    }

    /// 端末の姿勢を受け取り始める。磁北を基準にできない端末では何もせず、heading をそのまま使う。
    private func startMotion() {
        let frame = CMAttitudeReferenceFrame.xMagneticNorthZVertical
        guard motion.isDeviceMotionAvailable, !motion.isDeviceMotionActive,
              CMMotionManager.availableAttitudeReferenceFrames().contains(frame) else { return }
        motion.startDeviceMotionUpdates(using: frame, to: .main) { [weak self] data, _ in
            guard let self else { return }
            guard let data else {
                // 途中でエラーになったら heading に戻す。戻さないと、方位が最後の値で止まる。
                usesMotionHeading = false
                return
            }
            // メインの OperationQueue で受け取るので、画面の向きをそのまま読める。
            MainActor.assumeIsolated { self.onMotion(data) }
        }
    }

    @MainActor private func onMotion(_ data: CMDeviceMotion) {
        // 磁気の補正が済むまで、姿勢の方位は当てにならない。
        guard let declinationDeg, data.magneticField.accuracy != .uncalibrated else {
            usesMotionHeading = false
            return
        }
        // Core Motion の行は端末の右・上端・手前の軸で、列は北・西・上。[東, 北, 上] × 端末の軸に並べ替える。
        let m = data.attitude.rotationMatrix
        let r = [-m.m12, -m.m22, -m.m32, m.m11, m.m21, m.m31, m.m13, m.m23, m.m33]
        guard let magnetic = Heading.azimuthFromRotationMatrix(r, screenRotationDeg: ScreenOrientation.rotationDeg) else { return }
        let heading = Heading.normalize(magnetic + declinationDeg)
        if usesMotionHeading, let lastHeading, abs(Heading.delta(lastHeading, heading)) < headingStepDeg { return }
        usesMotionHeading = true
        lastHeading = heading
        onHeading?(heading)
    }

    /// 横画面で表示しているときは、画面の上に当たる端末の辺を基準に方位を測る。基準が変わったら true。
    /// 端末が動いていないと新しい方位が届かないので、測り始めからやり直す。
    @MainActor @discardableResult func updateHeadingOrientation() -> Bool {
        let orientation = ScreenOrientation.headingOrientation
        guard manager.headingOrientation != orientation else { return false }
        manager.headingOrientation = orientation
        manager.stopUpdatingHeading()
        if CLLocationManager.headingAvailable() { manager.startUpdatingHeading() }
        return true
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        if let last = locations.last { send(last) }
    }

    private func send(_ location: CLLocation) {
        // horizontalAccuracy が負の位置は無効なので、精度が分からないものとして捨てる。
        let accuracy = location.horizontalAccuracy >= 0 ? location.horizontalAccuracy : nil
        let timeMs = Int64(location.timestamp.timeIntervalSince1970 * 1000)
        if filter.accept(timeMs: timeMs, accuracyM: accuracy) { onLocation?(location) }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateHeading newHeading: CLHeading) {
        // headingAccuracy は方位の誤差の見積もり(度)。負の値は方位が無効(補正が要る)という意味。
        let low = newHeading.headingAccuracy < 0 || newHeading.headingAccuracy > Self.lowHeadingAccuracyDeg
        if low != headingAccuracyLow {
            headingAccuracyLow = low
            onHeadingAccuracyLow?(low)
        }
        guard newHeading.headingAccuracy >= 0 else {
            // 方位が無効のあいだは、姿勢から求めた方位も流さない。
            declinationDeg = nil
            return
        }
        // 左右の横画面を入れ替えたときなど、基準の辺が変わっていたら、前の基準で測った値なので捨てる。
        // (位置情報の管理はメインスレッドで作るので、この通知もメインスレッドに届く。)
        if MainActor.assumeIsolated({ updateHeadingOrientation() }) { return }
        // trueHeading は現在地が分かるまで負の値になる。その間は磁北基準で代用する。
        let heading = newHeading.trueHeading >= 0 ? newHeading.trueHeading : newHeading.magneticHeading
        declinationDeg = Heading.delta(newHeading.magneticHeading, heading)
        if !usesMotionHeading { onHeading?(heading) }
    }

    /// 方位の誤差がこれを超えたら、精度が低いとして知らせる。
    private static let lowHeadingAccuracyDeg = 30.0
    /// 端末の姿勢を受け取る間隔(秒)。省電力では長くする。
    private static let motionInterval = 1.0 / 30
    private static let saverMotionInterval = 0.1

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        onAuthorizationChange?(manager.authorizationStatus)
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        // 一時的に測位できないだけのことが多いので、次の更新を待つ。
    }
}
