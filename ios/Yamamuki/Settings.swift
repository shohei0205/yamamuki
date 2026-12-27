// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation
import YamamukiCore

/// 設定画面で変えられる値。
struct Settings: Codable, Equatable {
    /// この標高(m)以上の山だけ方位盤に出す。0 なら絞り込まない。
    var minElevationM = 0
    /// 方位盤を表示している間は画面を消さない。
    var keepScreenOn = false
    /// 眺望を GPU で描く(GPU を使えない端末では、オンでも CPU で描く)。
    var hardwareAcceleration = true
    /// 眺望を描く最も遠い距離(km、`TerrainPanorama.distanceChoicesKm` のどれか)。短いほど早く作れる。
    var panoramaDistanceKm = TerrainPanorama.defaultDistanceKm
    /// 眺望の空と山肌の色を、どの時間帯に合わせるか。
    var panoramaTime = PanoramaTime.auto
    /// 方位盤の 1 画面に出す山名の上限。山名を出さない山はアイコンだけで描く。
    var maxPeaks = 15
    /// 方位盤の文字の大きさ(標準 = 1.0 に対する倍率)。
    var textScale = 1.0
    /// 方位盤に引く補助線の種類。
    var gridStyle = GridStyle.rings
    /// 方位盤の現在地の描き方。
    var observerStyle = ObserverStyle.icon
    /// 手動位置モードで、二本指の拡大・縮小と回転を同時にするか、別々にするか。
    var pinchMode = PinchMode.together
    /// 起動時の表示範囲(現在地から画面上端までの距離)。
    var initialRangeKm = Int(DialGeometry.defaultRangeKm)
    /// 現在地と方位をどのくらいこまめに測るか。こまめなほど電池を使う。
    var sensorPrecision = SensorPrecision.standard
    /// 初回起動時の山データのダウンロードの確認を済ませた(答えたか、圏外などで出せなかった)。済ませるまでは
    /// 位置情報の許可を求めない(ダイアログを重ねない)。
    var peakDataAsked = false
    /// 方位盤に出す山のグループ(地点のタグ)。どれかを持つ山だけを出す。空なら絞り込まない。
    var peakGroups: Set<String> = []
    /// アプリを開いたときに、新しい山データがあるかを自動で確かめる(30 日に 1 回、取り込みはしない)。
    var autoCheckPeakData = false
    /// 方位盤・検索・出典に使う山データの種類。設定の「山データ」で選ぶ。
    var peakDataset = PeakDataset.default
    /// オフラインの地表データを使う(森林と水域を描き、眺望も出せる)。地表データを取得していないあいだは描かない。
    /// 地表の選択は `surfaceSelection` でまとめて読み書きする。
    var showSurface = false
    /// 森林と水域に、地形の起伏の陰影を重ねる。
    var showHillshade = false
    /// 方位盤の背景に使う地表データの種類。地表データのタイプ(`surfaceType`)を選んでいるときは、そのタイプが今使っている
    /// 種類。開発用のアプリで種類を直接選んだときは、その種類。
    var surfaceDataset = SurfaceDataset.allCases[0]
    /// 地表データの選択画面で選んだタイプ(「低精細」「標準」)。開発用のアプリで種類を直接選んだときは nil。
    var surfaceType: SurfaceType? {
        get { SurfaceType(rawValue: surfaceTypeId) }
        set { surfaceTypeId = newValue?.rawValue ?? "" }
    }
    /// 保存する形の `surfaceType`。nil(種類を直接選んだ)は空文字にして、1.0.0 までの保存内容(この項目が無い)と見分ける。
    private var surfaceTypeId = ""
    /// 方位盤の背景と眺望の地面に、地表データの代わりに使う通信して取る地図。nil なら地表データ(`surfaceDataset`)を使う。
    /// `showSurface` がオフでも、方位盤の背景には描く(眺望には地形データが要るので、オンのときだけ)。
    var onlineSurface: OnlineSurface?
    /// 地表の選択(表示する地表と、使うオフラインデータ)。
    var surfaceSelection: SurfaceSelection {
        get { SurfaceSelection(offline: showSurface, type: surfaceType, dataset: surfaceDataset, online: onlineSurface) }
        set {
            showSurface = newValue.offline
            surfaceType = newValue.type
            surfaceDataset = newValue.dataset
            onlineSurface = newValue.online
        }
    }
    /// `onlineSurface` のタイルを、Wi-Fi(か有線)で通信しているときだけ取る。モバイル通信では取らない。
    var onlineSurfaceWifiOnly = false
    /// `onlineSurface` を、オフラインデータと別々に選んだ記録がある。この項目が無い前の保存内容と見分けるため、いつも true で保存する。
    private var onlineSurfaceSeparate = true
    /// 地表データのタイプ(`surfaceType`)を選んでいるときに、方位盤の代わりに、そのタイプの地形データ(カタログの terrain の
    /// 役割)で眺望(3D)を出す。地形データを取得していないあいだは出さない(試作)。
    var showPanorama = false

    static let textScales = [0.85, 1.0, 1.2, 1.4]
    static let initialRangesKm = [5, 10, 15, 20, 30, 50]
    static let maxPeaksRange = 5...30

    init() {}

    /// 項目を足しても前の保存内容を読めるよう、無い項目は既定値にする。
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = Settings()
        minElevationM = try c.decodeIfPresent(Int.self, forKey: .minElevationM) ?? d.minElevationM
        keepScreenOn = try c.decodeIfPresent(Bool.self, forKey: .keepScreenOn) ?? d.keepScreenOn
        hardwareAcceleration = try c.decodeIfPresent(Bool.self, forKey: .hardwareAcceleration) ?? d.hardwareAcceleration
        let savedDistance = try c.decodeIfPresent(Int.self, forKey: .panoramaDistanceKm) ?? d.panoramaDistanceKm
        panoramaDistanceKm = TerrainPanorama.distanceChoicesKm.contains(savedDistance) ? savedDistance : d.panoramaDistanceKm
        panoramaTime = (try? c.decodeIfPresent(PanoramaTime.self, forKey: .panoramaTime)) ?? d.panoramaTime
        // 以前は山の数(10〜100)だった。山名の数に変えたので、今の範囲に収める。
        let savedMaxPeaks = try c.decodeIfPresent(Int.self, forKey: .maxPeaks) ?? d.maxPeaks
        maxPeaks = min(max(savedMaxPeaks, Settings.maxPeaksRange.lowerBound), Settings.maxPeaksRange.upperBound)
        textScale = try c.decodeIfPresent(Double.self, forKey: .textScale) ?? d.textScale
        gridStyle = (try? c.decodeIfPresent(GridStyle.self, forKey: .gridStyle)) ?? d.gridStyle
        observerStyle = (try? c.decodeIfPresent(ObserverStyle.self, forKey: .observerStyle)) ?? d.observerStyle
        pinchMode = (try? c.decodeIfPresent(PinchMode.self, forKey: .pinchMode)) ?? d.pinchMode
        initialRangeKm = try c.decodeIfPresent(Int.self, forKey: .initialRangeKm) ?? d.initialRangeKm
        sensorPrecision = (try? c.decodeIfPresent(SensorPrecision.self, forKey: .sensorPrecision)) ?? d.sensorPrecision
        peakDataAsked = try c.decodeIfPresent(Bool.self, forKey: .peakDataAsked) ?? d.peakDataAsked
        peakGroups = try c.decodeIfPresent(Set<String>.self, forKey: .peakGroups) ?? d.peakGroups
        autoCheckPeakData = try c.decodeIfPresent(Bool.self, forKey: .autoCheckPeakData) ?? d.autoCheckPeakData
        // 知らない種類(新しい版のアプリで選んだもの)なら、既定に戻す。
        peakDataset = (try? c.decodeIfPresent(PeakDataset.self, forKey: .peakDataset)) ?? d.peakDataset
        showSurface = try c.decodeIfPresent(Bool.self, forKey: .showSurface) ?? d.showSurface
        showHillshade = try c.decodeIfPresent(Bool.self, forKey: .showHillshade) ?? d.showHillshade
        surfaceDataset = (try? c.decodeIfPresent(SurfaceDataset.self, forKey: .surfaceDataset)) ?? d.surfaceDataset
        // 1.0.0 までは種類(z9・z10)を直接選んでいたので、タイプの記録がまだ無ければ、選んでいた種類に当たるタイプ
        // (z9 は「低精細」、z10 は「標準」)にする。
        if let id = try c.decodeIfPresent(String.self, forKey: .surfaceTypeId) {
            surfaceTypeId = id
        } else if let saved = try? c.decodeIfPresent(SurfaceDataset.self, forKey: .surfaceDataset) {
            surfaceType = SurfaceTypes.legacy.first { $0.value == saved }?.key
        }
        // 知らない種類なら、地表データを使う。オフラインデータと別々に選べるようになるまでは、「表示しない」を選んでも前の地図の
        // 記録が残っていたので、そのまま読むと急に地図が出る。別々に選んだ記録が無ければ、表示していたときだけ引き継ぐ。
        let separate = try c.decodeIfPresent(Bool.self, forKey: .onlineSurfaceSeparate) ?? false
        onlineSurface = separate || showSurface ? (try? c.decodeIfPresent(OnlineSurface.self, forKey: .onlineSurface)) ?? nil : nil
        onlineSurfaceWifiOnly = try c.decodeIfPresent(Bool.self, forKey: .onlineSurfaceWifiOnly) ?? d.onlineSurfaceWifiOnly
        showPanorama = try c.decodeIfPresent(Bool.self, forKey: .showPanorama) ?? d.showPanorama
    }
}

/// 現在地と方位を測る頻度の段階。設定画面のスライダーで左(省電力)から右(高精度)へ並ぶ。
enum SensorPrecision: Int, Codable, CaseIterable {
    case saver = 0
    case standard = 1
    case precise = 2

    var label: String {
        switch self {
        case .saver: return Strings.text("settings_sensor_precision_saver")
        case .standard: return Strings.text("settings_sensor_precision_standard")
        case .precise: return Strings.text("settings_sensor_precision_precise")
        }
    }
}

/// 方位盤に引く補助線の種類。設定画面ではこの順に並ぶ。
enum GridStyle: String, Codable, CaseIterable {
    /// 距離の円(同心円)と距離の数字。
    case rings
    /// 同心円に、45° ごとの方位線と、端末を向けている方向の線を足す。
    case bearingLines
    /// 同心円の内側に 10° ごとの刻みを入れる。
    case ringTicks
    /// 補助線を引かない(距離の帯の色分けだけ残す)。
    case off

    var label: String {
        switch self {
        case .rings: return Strings.text("settings_grid_style_rings")
        case .bearingLines: return Strings.text("settings_grid_style_bearing_lines")
        case .ringTicks: return Strings.text("settings_grid_style_ring_ticks")
        case .off: return Strings.text("settings_grid_style_none")
        }
    }
}

/// 方位盤の現在地の描き方。設定画面ではこの順に並ぶ。
enum ObserverStyle: String, Codable, CaseIterable {
    /// 双眼鏡(山頂にいるときは山頂アイコン)を白い丸の上に描く。
    case icon
    /// アプリアイコンと同じ、白い丸に濃い点の小さな印。近くの山の山名と重なりにくい。
    case point

    var label: String {
        switch self {
        case .icon: return Strings.text("settings_observer_style_icon")
        case .point: return Strings.text("settings_observer_style_point")
        }
    }
}

/// 眺望の見た目の時間帯。設定画面ではこの順に並ぶ。
enum PanoramaTime: String, Codable, CaseIterable {
    /// 端末の時刻に合わせる。
    case auto
    case morning, day, evening, night

    var label: String {
        switch self {
        case .auto: return Strings.text("settings_panorama_time_auto")
        case .morning: return Strings.text("settings_panorama_time_morning")
        case .day: return Strings.text("settings_panorama_time_day")
        case .evening: return Strings.text("settings_panorama_time_evening")
        case .night: return Strings.text("settings_panorama_time_night")
        }
    }

    /// 端末の時刻が `hour` 時のときに使う時間帯。
    func at(hour: Int) -> TimeOfDay {
        switch self {
        case .auto: return .at(hour: hour)
        case .morning: return .morning
        case .day: return .day
        case .evening: return .evening
        case .night: return .night
        }
    }
}

/// 手動位置モードでの、二本指の拡大・縮小と回転のしかた。設定画面ではこの順に並ぶ。
enum PinchMode: String, Codable, CaseIterable {
    /// 拡大・縮小と回転を同時にする。
    case together
    /// 拡大・縮小を始めたら、二本指を置き直すまで地図を回さない。回転を始めたときは、拡大・縮小もできる(core の PinchLock)。
    case separate

    var label: String {
        switch self {
        case .together: return Strings.text("settings_pinch_mode_together")
        case .separate: return Strings.text("settings_pinch_mode_separate")
        }
    }
}

/// [Settings] を端末内(UserDefaults)に保存する。
struct SettingsStore {
    private let defaults = UserDefaults.standard
    private let key = "settings"

    func load() -> Settings {
        guard let data = defaults.data(forKey: key),
              let settings = try? JSONDecoder().decode(Settings.self, from: data)
        else { return Settings() }
        return settings
    }

    func save(_ settings: Settings) {
        if let data = try? JSONEncoder().encode(settings) { defaults.set(data, forKey: key) }
    }
}
