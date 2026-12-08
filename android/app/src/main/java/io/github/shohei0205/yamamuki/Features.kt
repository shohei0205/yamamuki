// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki

import io.github.shohei0205.yamamuki.core.SurfaceDataset

/**
 * 版によって出し入れする機能。
 */
object Features {
    /**
     * 目的地の山データを、都道府県単位で Overpass から前もってダウンロードする(方位盤の左下のボタンと、その画面)。
     * 全国の山データを yamamuki-data からまとめて取得するようにしたので、止めている。
     */
    const val AREA_DOWNLOAD = false

    /**
     * 方位盤の背景に地表データ(森林・水域・陰影)を描く(山データの選択画面の「地表データ」、設定の「地表を表示」、出典)。
     * yamamuki-data が地表データの z9・z10 を正式に公開したので、配布用のビルドでも出す(国土地理院の地図も)。
     */
    const val SURFACE = true

    /**
     * 選べる地表データの種類。配布用のビルドは、カタログに正式版(stable)がある z9・z10 だけ。
     * 開発用のビルドは、試用版(dev)だけの z11・z12 と、地形データ(gsi-terrain、試作)も選べる。
     */
    val SURFACE_DATASETS: List<SurfaceDataset> =
        if (BuildConfig.DEBUG) SurfaceDataset.entries else listOf(SurfaceDataset.ESA_WORLDCOVER_Z9, SurfaceDataset.ESA_WORLDCOVER_Z10)

    /** 地表データの「オフラインデータ」の見出しに「試験版」の印を付ける。試用版の z11・z12 も選べる開発用のビルドだけ。 */
    val SURFACE_EXPERIMENTAL_BADGE = BuildConfig.DEBUG
}
