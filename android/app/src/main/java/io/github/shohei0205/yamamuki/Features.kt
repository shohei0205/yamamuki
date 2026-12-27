// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki

import io.github.shohei0205.yamamuki.core.SurfaceDataset

/**
 * 版によって出し入れする機能。
 */
object Features {
    /**
     * 地表データの選択画面に、タイプ(「低精細」「標準」)とは別に、種類を直接選ぶ一覧を出す。開発用のビルドだけ。
     * 試用版(dev)だけの z11・z12 や、カタログに足した新しい種類を試すため。
     */
    val SURFACE_DATASET_LIST = BuildConfig.DEBUG

    /** 種類を直接選ぶ一覧([SURFACE_DATASET_LIST])に、取得していなくても並べる種類。カタログに無い種類は出ない。 */
    val SURFACE_DATASETS: List<SurfaceDataset> = SurfaceDataset.entries

    /** 地表データの「オフラインデータ」の見出しに「試験版」の印を付ける。種類を直接選べる開発用のビルドだけ。 */
    val SURFACE_EXPERIMENTAL_BADGE = BuildConfig.DEBUG

    /** ハードウェアアクセラレーションの対象に 2D の ESA 地表データも含める。 */
    val SURFACE_GPU = BuildConfig.DEBUG && android.os.Build.VERSION.SDK_INT >= 29
}
