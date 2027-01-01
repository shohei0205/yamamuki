// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

/** 端末にあるオフラインの地表データ。[types] はタイプと、それが今使っている種類(取得済みだけ)、[datasets] は取得済みの種類。 */
data class InstalledSurfaces(val types: Map<SurfaceType, SurfaceDataset>, val datasets: Set<SurfaceDataset>)

/** 地表データの選択画面で選ぶ「表示する地表」。 */
sealed interface SurfaceDisplay {
    /** 表示しない。眺望(3D)も出さない。 */
    data object None : SurfaceDisplay

    /** オフラインデータの森林と水域。 */
    data object ForestWater : SurfaceDisplay

    /** 通信して取る地図。 */
    data class Online(val surface: OnlineSurface) : SurfaceDisplay
}

/**
 * 地表の選択。「表示する地表」([display])と、使うオフラインデータ([type] と [dataset])を持つ。
 * 地図を選んでいても、オフラインデータがあれば [offline] をオンにして、眺望と、地図を読み込めないときの表示に使う。
 */
data class SurfaceSelection(
    /** オフラインデータを使う。 */
    val offline: Boolean,
    /** 使うオフラインデータのタイプ。開発用のアプリで種類を直接選んだときは null。 */
    val type: SurfaceType?,
    /** 使うオフラインデータの種類。 */
    val dataset: SurfaceDataset,
    /** 表示する地図。選んでいなければ null。 */
    val online: OnlineSurface?,
) {
    /** 表示する地表。取得していないオフラインデータは表示しない。 */
    fun display(installed: InstalledSurfaces): SurfaceDisplay = when {
        online != null -> SurfaceDisplay.Online(online)
        offline && dataInstalled(installed) -> SurfaceDisplay.ForestWater
        else -> SurfaceDisplay.None
    }

    // タイルの読み込みや圏外への切り替えでボタンが動かないよう、出典の高さを先に確保する。
    fun usesWaterUnderlay(datasetInstalled: Boolean): Boolean =
        online != null && offline && datasetInstalled && dataset.kind == SurfaceKind.SURFACE

    /** 「表示しない」を選ぶ。使うオフラインデータは覚えておく。 */
    fun showNone(): SurfaceSelection = copy(offline = false, online = null)

    /** 「森林と水域」を選ぶ。取得済みのオフラインデータが無ければ null(先にダウンロードが要る)。 */
    fun showForestWater(installed: InstalledSurfaces): SurfaceSelection? =
        leavingTerrain(installed).usable(installed)?.copy(offline = true, online = null)

    /** 地図 [surface] を選ぶ。オフラインデータがあれば、眺望と、地図を読み込めないときの表示に使う。 */
    fun showOnline(surface: OnlineSurface, installed: InstalledSurfaces): SurfaceSelection =
        leavingTerrain(installed).withOnline(surface, installed)

    private fun withOnline(surface: OnlineSurface, installed: InstalledSurfaces): SurfaceSelection =
        (usable(installed)?.copy(offline = true) ?: copy(offline = false)).copy(online = surface)

    /** 使うオフラインデータを、取得済みのタイプ [type] に替える。表示する地表は変えない。 */
    fun use(type: SurfaceType, dataset: SurfaceDataset): SurfaceSelection =
        copy(type = type, dataset = dataset, offline = offline || online != null)

    /**
     * 端末にあるオフラインデータに合わせ直す。使っていたデータを消したら残りのタイプを使い、1 つも無ければ使わない。
     * 地図を選んでいて、使っていないオフラインデータがあれば使う。
     */
    fun settled(installed: InstalledSurfaces): SurfaceSelection = when {
        online != null -> withOnline(online, installed)
        offline -> usable(installed) ?: copy(offline = false)
        else -> this
    }

    /**
     * 地形を直接選んでいるとき(開発用のアプリ)は、森林と水域の入った取得済みのタイプに替える。地形のままだと、森林と水域を描けず、
     * 地図を選んでも 2D/3D の切り替えが出ずに 3D のままになる。
     */
    private fun leavingTerrain(installed: InstalledSurfaces): SurfaceSelection =
        if (type == null && dataset.kind == SurfaceKind.TERRAIN) firstType(installed) ?: this else this

    private fun dataInstalled(installed: InstalledSurfaces): Boolean =
        if (type != null) type in installed.types else dataset in installed.datasets

    /** 取得済みのオフラインデータを使う選択。今のデータが無ければ、取得済みのタイプに替える。1 つも無ければ null。 */
    private fun usable(installed: InstalledSurfaces): SurfaceSelection? = when {
        type != null && type in installed.types -> copy(dataset = installed.types.getValue(type))
        type == null && dataset in installed.datasets -> this
        else -> firstType(installed)
    }

    private fun firstType(installed: InstalledSurfaces): SurfaceSelection? =
        SurfaceType.entries.firstNotNullOfOrNull { t -> installed.types[t]?.let { copy(type = t, dataset = it) } }
}
