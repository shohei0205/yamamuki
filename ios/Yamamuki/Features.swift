// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import YamamukiCore

/// 版によって出し入れする機能。
enum Features {
    /// 目的地の山データを、都道府県単位で Overpass から前もってダウンロードする(方位盤の左下のボタンと、その画面)。
    /// 全国の山データを yamamuki-data からまとめて取得するようにしたので、止めている。
    static let areaDownload = false

    /// 方位盤の背景に地表データ(森林・水域・陰影)を描く(山データの選択画面の「地表データ」、設定の「地表を表示」、出典)。
    /// yamamuki-data が地表データの z9・z10 を正式に公開したので、配布用のビルドでも出す(国土地理院の地図も)。
    static let surface = true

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
