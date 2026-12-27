// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import YamamukiCore

/// 版によって出し入れする機能。
enum Features {
    /// 2D の ESA 地表データの描画と設定画面の両方で、この条件を使う。
    #if DEBUG
    static let surfaceGpu = true
    #else
    static let surfaceGpu = false
    #endif

    /// 地表データの選択画面に、タイプ(「低精細」「標準」)とは別に、種類を直接選ぶ一覧を出す。開発用のビルドだけ。
    /// 試用版(dev)だけの z11・z12 や、カタログに足した新しい種類を試すため。
    #if DEBUG
    static let surfaceDatasetList = true
    #else
    static let surfaceDatasetList = false
    #endif

    /// 種類を直接選ぶ一覧(`surfaceDatasetList`)に、取得していなくても並べる種類。カタログに無い種類は出ない。
    static let surfaceDatasets: [SurfaceDataset] = SurfaceDataset.allCases

    /// 地表データの「オフラインデータ」の見出しに「試験版」の印を付ける。種類を直接選べる開発用のビルドだけ。
    #if DEBUG
    static let surfaceExperimentalBadge = true
    #else
    static let surfaceExperimentalBadge = false
    #endif
}
