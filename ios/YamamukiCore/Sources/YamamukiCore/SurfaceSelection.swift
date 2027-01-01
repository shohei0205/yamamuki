// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import Foundation

/// 端末にあるオフラインの地表データ。`types` はタイプと、それが今使っている種類(取得済みだけ)、`datasets` は取得済みの種類。
public struct InstalledSurfaces: Equatable, Sendable {
    public let types: [SurfaceType: SurfaceDataset]
    public let datasets: Set<SurfaceDataset>

    public init(types: [SurfaceType: SurfaceDataset], datasets: Set<SurfaceDataset>) {
        self.types = types
        self.datasets = datasets
    }
}

/// 地表データの選択画面で選ぶ「表示する地表」。
public enum SurfaceDisplay: Equatable, Sendable {
    /// 表示しない。眺望(3D)も出さない。
    case none
    /// オフラインデータの森林と水域。
    case forestWater
    /// 通信して取る地図。
    case online(OnlineSurface)
}

/// 地表の選択。「表示する地表」(`display`)と、使うオフラインデータ(`type` と `dataset`)を持つ。
/// 地図を選んでいても、オフラインデータがあれば `offline` をオンにして、眺望と、地図を読み込めないときの表示に使う。
public struct SurfaceSelection: Equatable, Sendable {
    /// オフラインデータを使う。
    public var offline: Bool
    /// 使うオフラインデータのタイプ。開発用のアプリで種類を直接選んだときは nil。
    public var type: SurfaceType?
    /// 使うオフラインデータの種類。
    public var dataset: SurfaceDataset
    /// 表示する地図。選んでいなければ nil。
    public var online: OnlineSurface?

    public init(offline: Bool, type: SurfaceType?, dataset: SurfaceDataset, online: OnlineSurface?) {
        self.offline = offline
        self.type = type
        self.dataset = dataset
        self.online = online
    }

    /// 表示する地表。取得していないオフラインデータは表示しない。
    public func display(_ installed: InstalledSurfaces) -> SurfaceDisplay {
        if let online { return .online(online) }
        return offline && dataInstalled(installed) ? .forestWater : .none
    }

    // タイルの読み込みや圏外への切り替えでボタンが動かないよう、出典の高さを先に確保する。
    public func usesWaterUnderlay(datasetInstalled: Bool) -> Bool {
        online != nil && offline && datasetInstalled && dataset.kind == .surface
    }

    /// 「表示しない」を選ぶ。使うオフラインデータは覚えておく。
    public func showNone() -> SurfaceSelection {
        SurfaceSelection(offline: false, type: type, dataset: dataset, online: nil)
    }

    /// 「森林と水域」を選ぶ。取得済みのオフラインデータが無ければ nil(先にダウンロードが要る)。
    public func showForestWater(_ installed: InstalledSurfaces) -> SurfaceSelection? {
        guard var next = leavingTerrain(installed).usable(installed) else { return nil }
        next.offline = true
        next.online = nil
        return next
    }

    /// 地図 `surface` を選ぶ。オフラインデータがあれば、眺望と、地図を読み込めないときの表示に使う。
    public func showOnline(_ surface: OnlineSurface, _ installed: InstalledSurfaces) -> SurfaceSelection {
        leavingTerrain(installed).withOnline(surface, installed)
    }

    private func withOnline(_ surface: OnlineSurface, _ installed: InstalledSurfaces) -> SurfaceSelection {
        let usable = usable(installed)
        var next = usable ?? self
        next.offline = usable != nil
        next.online = surface
        return next
    }

    /// 使うオフラインデータを、取得済みのタイプ `type` に替える。表示する地表は変えない。
    public func use(_ type: SurfaceType, _ dataset: SurfaceDataset) -> SurfaceSelection {
        SurfaceSelection(offline: offline || online != nil, type: type, dataset: dataset, online: online)
    }

    /// 端末にあるオフラインデータに合わせ直す。使っていたデータを消したら残りのタイプを使い、1 つも無ければ使わない。
    /// 地図を選んでいて、使っていないオフラインデータがあれば使う。
    public func settled(_ installed: InstalledSurfaces) -> SurfaceSelection {
        if let online { return withOnline(online, installed) }
        guard offline else { return self }
        return usable(installed) ?? showNone()
    }

    /// 地形を直接選んでいるとき(開発用のアプリ)は、森林と水域の入った取得済みのタイプに替える。地形のままだと、森林と水域を描けず、
    /// 地図を選んでも 2D/3D の切り替えが出ずに 3D のままになる。
    private func leavingTerrain(_ installed: InstalledSurfaces) -> SurfaceSelection {
        type == nil && dataset.kind == .terrain ? firstType(installed) ?? self : self
    }

    private func dataInstalled(_ installed: InstalledSurfaces) -> Bool {
        type.map { installed.types[$0] != nil } ?? installed.datasets.contains(dataset)
    }

    /// 取得済みのオフラインデータを使う選択。今のデータが無ければ、取得済みのタイプに替える。1 つも無ければ nil。
    private func usable(_ installed: InstalledSurfaces) -> SurfaceSelection? {
        if let type, let current = installed.types[type] {
            return SurfaceSelection(offline: offline, type: type, dataset: current, online: online)
        }
        if type == nil && installed.datasets.contains(dataset) { return self }
        return firstType(installed)
    }

    private func firstType(_ installed: InstalledSurfaces) -> SurfaceSelection? {
        for t in SurfaceType.allCases {
            if let d = installed.types[t] { return SurfaceSelection(offline: offline, type: t, dataset: d, online: online) }
        }
        return nil
    }
}
