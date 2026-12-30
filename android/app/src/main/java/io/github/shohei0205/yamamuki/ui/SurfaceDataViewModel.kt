// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.shohei0205.yamamuki.Features
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.YamamukiApp
import io.github.shohei0205.yamamuki.core.InstalledSurfaceData
import io.github.shohei0205.yamamuki.core.InstalledSurfaces
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.PeakData
import io.github.shohei0205.yamamuki.core.PeakDataCredits
import io.github.shohei0205.yamamuki.core.PeakDataCreditsReader
import io.github.shohei0205.yamamuki.core.SurfaceDataException
import io.github.shohei0205.yamamuki.core.SurfaceDataOffer
import io.github.shohei0205.yamamuki.core.SurfaceDataUpdater
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceDownload
import io.github.shohei0205.yamamuki.core.SurfaceKind
import io.github.shohei0205.yamamuki.core.SurfaceManifest
import io.github.shohei0205.yamamuki.core.SurfaceSelection
import io.github.shohei0205.yamamuki.core.SurfaceSetSummary
import io.github.shohei0205.yamamuki.core.SurfaceType
import io.github.shohei0205.yamamuki.core.SurfaceTypeCheck
import io.github.shohei0205.yamamuki.core.SurfaceTypes
import io.github.shohei0205.yamamuki.settings.PanoramaTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 山データの選択画面の「地表データ」の状態。 */
data class SurfaceUiState(
    /** 地表データのタイプ(「低精細」「標準」)の行。並びは [SurfaceType] の順。 */
    val types: List<SurfaceTypeEntry> = SurfaceType.entries.map { SurfaceTypeEntry(it) },
    /**
     * 種類を直接選ぶ行(開発用のアプリだけ。z11・z12 などを試すため)。取得済みの種類と、カタログにある種類。
     * 並びは [SurfaceDataset.order] の順。
     */
    val entries: List<SurfaceDataEntry> = emptyList(),
    /** 端末にある地表データ。方位盤はここから、選んでいる種類の版を読む。 */
    val installed: Map<SurfaceDataset, InstalledSurfaceData> = emptyMap(),
    /** カタログで取得できる版を確かめている。 */
    val checking: Boolean = false,
    /** 取得できる版を確かめ終えていない(通信できなかった・中止した)。取得できるデータが無いとは言い切れない。 */
    val checkIncomplete: Boolean = false,
    /** ダウンロードしている種類。していなければ null。 */
    val updating: SurfaceDataset? = null,
    /** タイプの行からダウンロードしているときの、そのタイプ。種類を直接選んでダウンロードしているときは null。 */
    val updatingType: SurfaceType? = null,
    /** ダウンロードの進み具合(0〜1)。 */
    val progress: Float = 0f,
    /** 大きさを見せて、ダウンロードするかを聞いている版。 */
    val offer: SurfaceOffer? = null,
    /** 取得に失敗したときの知らせ。 */
    val errorMessage: String? = null,
    /** 取得済みのタイプに、ダウンロードの要る更新がある。方位盤の地表のボタンに印を出す。 */
    val updateFound: Boolean = false,
) {
    /** [dataset] を取得済みか。 */
    fun installed(dataset: SurfaceDataset): Boolean = dataset in installed

    /** 端末にあるオフラインデータ。選択の決まり([SurfaceSelection])に渡す。 */
    val installedSurfaces: InstalledSurfaces
        get() = InstalledSurfaces(types.mapNotNull { e -> e.current?.let { e.type to it } }.toMap(), installed.keys)

    /** [selection] から「森林と水域」に使えるオフラインデータを取得済み。 */
    fun forestWaterReady(selection: SurfaceSelection): Boolean = selection.showForestWater(installedSurfaces) != null

    /** 「森林と水域」を選べる。オフラインデータを取得済みか、ダウンロードするかを聞ける。 */
    fun forestWaterChoosable(selection: SurfaceSelection): Boolean =
        !busy && (forestWaterReady(selection) || (!dataLocked && types.any { it.available != null }))

    /** ダウンロードしている。 */
    val busy: Boolean get() = updating != null

    /**
     * データを変える操作(ダウンロード・更新・削除)を受け付けない。ダウンロード中のほか、取得できる版を確かめているあいだも
     * 受け付けない。地表だけ確かめた時点でダウンロードを始めると地形が抜け、確認の途中で消すと古い結果で記録が戻るため。
     * 取得済みのデータの表示の切り替えは、確かめているあいだもできる。
     */
    val dataLocked: Boolean get() = busy || checking

    /**
     * 眺望(3D)に使う地形を、取得済みかカタログで取得できる。どれも無ければ、選択画面に眺望の設定と説明を出さない
     * (配布用のアプリが読む stable に地形が無いあいだは、眺望を出せないため)。
     */
    val panoramaOffered: Boolean get() = types.any { it.terrainOffered } || entries.any { it.dataset.kind == SurfaceKind.TERRAIN }
}

/** タイプの行。 */
data class SurfaceTypeEntry(
    val type: SurfaceType,
    /** タイプが今使っている種類。まだ取得していなければ null。 */
    val current: SurfaceDataset? = null,
    /** [current] の取得済みの版。 */
    val installed: InstalledSurfaceData? = null,
    /** 眺望(3D)に使う地形の種類(カタログの terrain の役割)。まだ取得していなければ null。 */
    val terrain: SurfaceDataset? = null,
    /** [terrain] の取得済みの版。 */
    val terrainInstalled: InstalledSurfaceData? = null,
    /** 取得済みの地表と地形の、大きさの合計と新しい方のリリース日。地表をまだ取得していなければ null。 */
    val installedSummary: SurfaceSetSummary? = null,
    /**
     * カタログにある、まだ取り込んでいない地表と地形(同じ種類の新しい版か、タイプが指す先の別の種類)の、大きさの合計と
     * 新しい方のリリース日。どちらか片方だけが新しければ、その片方の分。無ければ null。
     */
    val available: SurfaceSetSummary? = null,
    /** カタログでこのタイプに地形がある(方位盤に 2D/3D の切り替えを出す)。 */
    val terrainOffered: Boolean = false,
) {
    /** 取得済みで、地表か地形に、端末のものと違うデータがある。 */
    val updateFound: Boolean get() = installed != null && available != null

    val experimental: Boolean get() = (available ?: installedSummary)?.experimental ?: false
}

/** 種類を直接選ぶ行(開発用のアプリだけ)。 */
data class SurfaceDataEntry(
    val dataset: SurfaceDataset,
    /** 取得済みの版。まだなら null。 */
    val installed: InstalledSurfaceData?,
    /** カタログにある、まだ取り込んでいない版。 */
    val available: SurfaceManifest? = null,
) {
    /** 取得済みで、新しい版がある。 */
    val updateFound: Boolean get() = installed != null && available != null

    val experimental: Boolean get() = available?.experimental ?: installed?.experimental ?: false
}

/**
 * ダウンロードするかを聞いている版。タイプからなら [type] が付き、[parts] はそのタイプの地表と地形のうち取り込むもの。
 * 種類を直接選んだときは、その種類だけ。[panorama] なら、取り込めたら眺望(3D)を出す。
 * [forestWater] なら、取り込めたら地図をやめて、森林と水域を表示する。
 */
data class SurfaceOffer(
    val type: SurfaceType?,
    val parts: List<SurfaceDownload>,
    val panorama: Boolean = false,
    val forestWater: Boolean = false,
) {
    /** 大きさの合計と新しい方のリリース日。 */
    val summary: SurfaceSetSummary get() = checkNotNull(SurfaceSetSummary.ofDownloads(parts))
}

/**
 * 地表データ(方位盤の背景に描く森林・水域・陰影)の確認・ダウンロード・削除。山データの選択画面と設定画面から使う。
 * 山データ([DialViewModel])とは別に持ち、方位盤の動きに影響しないようにする。
 *
 * 利用者は地表データをタイプ(「低精細」「標準」)で選ぶ。タイプがどの種類を指すかはカタログ(surfaceTypes)で決まり、
 * 指す先が変わったら新しい種類をダウンロードして差し替え、使わなくなった種類を消す。開発用のアプリは、種類を直接選ぶ
 * こともできる。
 *
 * カタログでタイプに地形(terrain の役割)があれば、地表と 1 組にしてダウンロードし、方位盤の 2D/3D の切り替えで
 * 方位盤の代わりに眺望を出す(試作)。地表か地形のどちらかに端末と違うデータがあれば、そのタイプに更新があるとする。
 */
class SurfaceDataViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as YamamukiApp
    private val records = app.surfaceTypeRecords

    /** カタログでタイプが指す種類。確かめるまでは null。 */
    private var targets: Map<SurfaceType, SurfaceDataset>? = null

    /** 確かめて見つけた、タイプのまだ取り込んでいない版(指す先の種類と、その版)。 */
    private val typeOffers = mutableMapOf<SurfaceType, Pair<SurfaceDataset, SurfaceDataOffer>>()

    /** カタログでタイプの地形(terrain の役割)が指す種類。確かめるまでは null。 */
    private var terrainTargets: Map<SurfaceType, SurfaceDataset>? = null

    /** 確かめて見つけた、タイプの地形のまだ取り込んでいない版。 */
    private val terrainOffers = mutableMapOf<SurfaceType, Pair<SurfaceDataset, SurfaceDataOffer>>()

    /** 確かめて見つけた、種類を直接選ぶ行のまだ取り込んでいない版。 */
    private val offers = mutableMapOf<SurfaceDataset, SurfaceDataOffer>()

    private val _state = MutableStateFlow(localState(SurfaceUiState(updateFound = records.updateFound)))
    val state: StateFlow<SurfaceUiState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var autoCheckJob: Job? = null
    private var installJob: Job? = null
    private var terrainJob: Job? = null

    init {
        // 選択を、端末にあるオフラインデータに合わせ直す。起動したときに、表示していたデータを読めなかっただけで
        // 「表示しない」に変えないよう、地図を選んでいるときだけにする。
        if (app.settings.settings.value.onlineSurface != null) settleSelection()
    }

    /** 地表の選択を書き換える。[change] が null を返したら何もしない。 */
    private fun select(change: (SurfaceSelection) -> SurfaceSelection?): Boolean {
        val next = change(app.settings.settings.value.surfaceSelection) ?: return false
        app.settings.update { it.withSurfaceSelection(next) }
        return true
    }

    private fun settleSelection() {
        select { it.settled(_state.value.installedSurfaces) }
    }

    private fun store(dataset: SurfaceDataset) = app.surfaceDataStores.of(dataset)

    /** 端末にある地表データ。 */
    private fun installedMap(): Map<SurfaceDataset, InstalledSurfaceData> =
        app.surfaceDataStores.present().mapNotNull { d -> store(d).load()?.let { d to it } }.toMap()

    /** 通信せずに分かる状態(取得済みの種類とタイプ)に、確かめて見つけた版を重ねる。 */
    private fun localState(s: SurfaceUiState): SurfaceUiState {
        val installed = installedMap()
        val types = SurfaceType.entries.map { t ->
            val current = records.current(t)?.takeIf { it in installed }
            val terrain = records.terrain(t)?.takeIf { it in installed }
            val surfaceInstalled = current?.let(installed::get)
            val terrainInstalled = terrain?.let(installed::get)
            SurfaceTypeEntry(
                t, current, surfaceInstalled,
                terrain = terrain,
                terrainInstalled = terrainInstalled,
                installedSummary = surfaceInstalled?.let { SurfaceSetSummary.ofInstalled(listOfNotNull(it, terrainInstalled)) },
                available = SurfaceSetSummary.ofDownloads(downloads(t, surfaceInstalled != null)),
                terrainOffered = terrain != null || terrainTargets?.get(t) != null,
            )
        }
        val entries = if (Features.SURFACE_DATASET_LIST) {
            (Features.SURFACE_DATASETS + installed.keys + offers.keys).distinct()
                .sortedWith(compareBy({ it.order }, { it.id }))
                .mapNotNull { d ->
                    val available = offers[d]?.manifest
                    if (installed[d] == null && available == null) null else SurfaceDataEntry(d, installed[d], available)
                }
        } else {
            emptyList()
        }
        return s.copy(types = types, entries = entries, installed = installed)
    }

    /** タイプ [t] を最新にするのにダウンロードする、地表と地形の版。[surfaceInstalled] は、地表を取得済みか。 */
    private fun downloads(t: SurfaceType, surfaceInstalled: Boolean): List<SurfaceDownload> = SurfaceTypes.downloads(
        surfaceInstalled,
        surface = typeOffers[t]?.let { (d, offer) -> SurfaceDownload(d, offer) },
        terrain = terrainOffers[t]?.let { (d, offer) -> SurfaceDownload(d, offer, terrain = true) },
    )

    /** タイプ [t] の地表を取得済みか。 */
    private fun typeInstalled(t: SurfaceType): Boolean = records.current(t)?.let { store(it).load() } != null

    private fun refresh() {
        _state.update(::localState)
    }

    /**
     * 選択画面を開いた。取得済みのタイプ・種類はすぐ出し、通信できればカタログで取り込める版を確かめて足す。
     * データ本体は取らない。タイプが指す先の種類を取得済みなら、ダウンロードせずに切り替える。
     * 利用者が頼んだ通信ではないので、確かめられなくても知らせない(取得済みのデータはそのまま使える)。
     */
    fun open() {
        checkJob?.cancel()
        offers.clear()
        refresh()
        if (_state.value.busy) return
        _state.update { it.copy(checking = true, checkIncomplete = false) }
        checkJob = viewModelScope.launch {
            if (!checkTypes(SurfaceType.entries)) _state.update { it.copy(checkIncomplete = true) }
            if (Features.SURFACE_DATASET_LIST) {
                for (d in (Features.SURFACE_DATASETS + installedMap().keys).distinct()) checkDataset(d)
            }
            _state.update { it.copy(checking = false) }
        }
    }

    /**
     * 選択画面を開いたときの確認を中止する。確かめ終えたタイプの結果は残し、残りは次に画面を開いたときに確かめる。
     */
    fun cancelCheck() {
        checkJob?.cancel()
        checkJob = null
        _state.update { it.copy(checking = false, checkIncomplete = true) }
    }

    /**
     * [types] の更新を確かめる。カタログを読めなければ何もせず false を返す。確かめられたら、更新の有無を記録し
     * (方位盤の印)、true を返す。
     */
    private suspend fun checkTypes(types: List<SurfaceType>): Boolean {
        val catalog = try {
            app.surfaceTypesSource.fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表データのタイプの確認に失敗\n${e.stackTraceToString()}")
            return false
        }
        // 利用者が頼んだ取得や消去が始まっていたら(確認が取り消されたら)、古い結果で記録を上書きしない。
        // 地形の役割は同じカタログから読む(通信は 1 回)。読めなくても地表の確認は続ける。
        val terrainCatalog = try {
            app.surfaceTypesSource.fetch(SurfaceTypes.ROLE_TERRAIN)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "地表データのタイプの地形の確認に失敗\n${e.stackTraceToString()}")
            null
        }
        currentCoroutineContext().ensureActive()
        targets = catalog
        if (terrainCatalog != null) terrainTargets = terrainCatalog
        for (t in types) {
            // 地表と地形を両方確かめてから反映する。途中で中止したときや、地形だけ確かめられなかったときに、地表だけを
            // ダウンロードできる状態にしないため(カタログに地形が無いタイプは、確かめられたものとして扱う)。
            val surface = checkRole(t, catalog[t], records.current(t), "surface")
            val terrain = terrainCatalog?.let { checkRole(t, it[t], records.terrain(t), SurfaceTypes.ROLE_TERRAIN) }
            currentCoroutineContext().ensureActive()
            val terrainFailed = terrainCatalog != null && terrain == null
            if (surface == null || terrainFailed) _state.update { it.copy(checkIncomplete = true) }
            if (surface != null && !terrainFailed) applyCheck(t, surface)
            if (terrain != null) applyTerrainCheck(t, terrain)
        }
        saveUpdateFound()
        return true
    }

    /** タイプ [t] の地表か地形([role])を、カタログの指す種類 [target] と比べて確かめる。確かめられなければ null。 */
    private suspend fun checkRole(t: SurfaceType, target: SurfaceDataset?, current: SurfaceDataset?, role: String): SurfaceTypeCheck? = try {
        SurfaceTypes.check(target, current, { store(it).load() }) { d, installed -> app.surfaceDataUpdater(d).check(installed) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "地表データのタイプ(${t.id}、$role)の確認に失敗\n${e.stackTraceToString()}")
        null
    }

    /** タイプ [t] の地形を確かめた結果を、記録と行に反映する。 */
    private suspend fun applyTerrainCheck(t: SurfaceType, check: SurfaceTypeCheck) {
        val target = check.target
        val offer = check.offer
        check.targetInstalled?.let { if (target != null) store(target).save(it) }
        if (target != null && offer != null) terrainOffers[t] = target to offer else terrainOffers.remove(t)
        if (check.switchable && target != null) switchTerrain(t, target)
        refresh()
    }

    /** タイプ [t] を確かめた結果を、記録と行に反映する。 */
    private suspend fun applyCheck(t: SurfaceType, check: SurfaceTypeCheck) {
        val target = check.target
        val offer = check.offer
        check.targetInstalled?.let { if (target != null) store(target).save(it) }
        if (target != null && offer != null) typeOffers[t] = target to offer else typeOffers.remove(t)
        // 指す先の種類を取得済みなら(開発用のアプリで直接取ったときなど)、ダウンロードせずに切り替える。
        if (check.switchable && target != null) switchType(t, target)
        refresh()
    }

    /** 確かめて見つけた更新の有無を記録し、方位盤の印に出す。 */
    private fun saveUpdateFound() {
        val found = SurfaceType.entries.any { t -> typeInstalled(t) && downloads(t, surfaceInstalled = true).isNotEmpty() }
        records.updateFound = found
        _state.update { it.copy(updateFound = found) }
    }

    /** 種類を直接選ぶ行の [d] の版を確かめる(開発用のアプリだけ)。 */
    private suspend fun checkDataset(d: SurfaceDataset) {
        val installed = store(d).load()
        try {
            val check = app.surfaceDataUpdater(d).check(installed)
            currentCoroutineContext().ensureActive()
            when (check) {
                is SurfaceDataUpdater.Check.UpToDate -> {
                    store(d).save(check.installed)
                    offers.remove(d)
                }
                is SurfaceDataUpdater.Check.Available -> offers[d] = check.offer
                SurfaceDataUpdater.Check.Unavailable -> offers.remove(d)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Log.w(tag, msg, tr) は UnknownHostException を含むと何も出さないので文字列にして渡す。
            Log.w(TAG, "地表データ(${d.id})の確認に失敗\n${e.stackTraceToString()}")
        }
        refresh()
    }

    /**
     * アプリが前面に出たときに、設定で山データの自動の確認を選んでいれば、取得済みのタイプに更新があるかを確かめる
     * (前回から 30 日たっていなければ何もしない)。更新があれば方位盤の地表のボタンに印を出す。ダウンロードはしない。
     */
    fun autoCheck() {
        if (!app.settings.settings.value.autoCheckPeakData || _state.value.busy || autoCheckJob?.isActive == true) return
        if (checkJob?.isActive == true) return
        val types = records.all().keys.filter(::typeInstalled)
        if (types.isEmpty()) return
        if (!PeakData.autoCheckDue(records.autoCheckedAtMillis(), System.currentTimeMillis())) return
        autoCheckJob = viewModelScope.launch {
            // どれも確かめられなかったとき(圏外など)は、次の機会に確かめ直す。
            if (checkTypes(types)) records.setAutoCheckedAt(System.currentTimeMillis())
        }
    }

    /** 選択画面で「表示しない」を選んだ。地表を描かず、眺望も出さない。 */
    fun chooseNone() {
        if (_state.value.busy) return
        select { it.showNone() }
    }

    /** 選択画面で「森林と水域」を選んだ。オフラインデータが無ければ、いちばん小さいタイプをダウンロードするかを聞く。 */
    fun chooseForestWater() {
        val s = _state.value
        if (s.busy || select { it.showForestWater(s.installedSurfaces) } || s.dataLocked) return
        s.types.firstOrNull { it.available != null }?.let { offerType(it.type, panorama = false, forestWater = true) }
    }

    /**
     * 選択画面のオフラインデータで、タイプ [t] を選んだ。取得済みなら使うデータを替え(表示する地表は変えない)、
     * まだなら大きさを見せてダウンロードするかを聞く。
     */
    fun chooseType(t: SurfaceType) {
        if (_state.value.busy) return
        val current = records.current(t)?.takeIf { store(it).load() != null }
        if (current != null) {
            select { it.use(t, current) }
        } else {
            offerTypeDownload(t)
        }
    }

    /**
     * 選択画面で種類 [d] を直接選んだ(開発用のアプリだけ)。取得済みならその種類を表示し、まだなら大きさを見せて
     * ダウンロードするかを聞く。
     */
    fun choose(d: SurfaceDataset) {
        if (_state.value.busy) return
        if (store(d).load() != null) {
            app.settings.update { it.copy(showSurface = true, surfaceType = null, surfaceDataset = d) }
        } else {
            offerDownload(d)
        }
    }

    /**
     * 選択画面で、通信して取る地図 [surface] を選んだ。ダウンロードはせず、表示に要るタイルだけを取る。
     * 取得済みのオフラインデータがあれば、眺望と、地図を読み込めないときの表示に使う。
     */
    fun chooseOnline(surface: OnlineSurface) {
        if (_state.value.busy) return
        select { it.showOnline(surface, _state.value.installedSurfaces) }
    }

    /** 通信して取る地図を、Wi-Fi 接続時だけ取るかを変える。 */
    fun setOnlineSurfaceWifiOnly(on: Boolean) {
        app.settings.update { it.copy(onlineSurfaceWifiOnly = on) }
    }

    /** オフラインデータ(地表データ)に陰影を重ねるかを変える。 */
    fun setHillshade(show: Boolean) {
        app.settings.update { it.copy(showHillshade = show) }
    }

    /** 3D の眺望を描く最も遠い距離(km)を変える。 */
    fun setPanoramaDistance(km: Int) {
        app.settings.update { it.copy(panoramaDistanceKm = km) }
    }

    /** 眺望の空と山肌の色を合わせる時間帯。眺望は作り直さない。 */
    fun setPanoramaTime(time: PanoramaTime) {
        app.settings.update { it.copy(panoramaTime = time) }
    }

    fun setPanoramaPerspective(enabled: Boolean) {
        app.settings.update { it.copy(panoramaPerspective = enabled) }
    }

    fun setPanoramaGpu(enabled: Boolean) {
        app.settings.update { it.copy(panoramaGpu = enabled) }
    }

    /**
     * タイプ [t] の新しいデータ(または、まだ取得していないデータ)の大きさを見せて、ダウンロードするかを聞く。
     * 地表と地形は 1 組にし、大きさは合計を見せる。片方だけが新しければ、その片方だけを取る。
     */
    fun offerTypeDownload(t: SurfaceType) {
        if (_state.value.dataLocked) return
        offerType(t, panorama = false)
    }

    private fun offerType(t: SurfaceType, panorama: Boolean, forestWater: Boolean = false) {
        if (_state.value.busy) return
        val parts = downloads(t, typeInstalled(t))
        if (parts.isNotEmpty()) _state.update { it.copy(offer = SurfaceOffer(t, parts, panorama, forestWater)) }
    }

    /**
     * 方位盤の 2D/3D の切り替えを出すかを決めるため、選んでいるタイプの地形がカタログにあるかを、まだ分からなければ
     * 一度だけ確かめる(地形を取得済みなら確かめない)。利用者が頼んだ通信ではないので、確かめられなくても知らせない。
     */
    fun checkTerrainOffered() {
        if (terrainTargets != null || checkJob?.isActive == true || terrainJob?.isActive == true) return
        val t = app.settings.settings.value.surfaceType ?: return
        if (records.terrain(t)?.let { store(it).load() } != null) return
        terrainJob = viewModelScope.launch {
            try {
                terrainTargets = app.surfaceTypesSource.fetch(SurfaceTypes.ROLE_TERRAIN)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表データのタイプの地形の確認に失敗\n${e.stackTraceToString()}")
            }
        }
    }

    /**
     * 方位盤の 2D/3D の切り替えを押した。3D にしたときは、選んでいるタイプの地形を取得済みなら眺望を出し、
     * まだなら大きさを見せてダウンロードするかを聞く(取り込めたら眺望を出す)。まだ確かめていなければ確かめてから聞き、
     * 通信できない・取得できる地形が無いときは、その理由を知らせる(2D のまま)。
     */
    fun setPanorama(show: Boolean) {
        if (_state.value.busy) return
        if (!show) {
            app.settings.update { it.copy(showPanorama = false) }
            return
        }
        val t = app.settings.settings.value.surfaceType ?: return
        if (records.terrain(t)?.let { store(it).load() } != null) {
            app.settings.update { it.copy(showPanorama = true) }
            return
        }
        if (t in terrainOffers) {
            offerType(t, panorama = true)
            return
        }
        // まだ確かめていない(選択画面を開いた直後・圏外だった)ときは、ここで確かめる。確かめられなければ理由を知らせる。
        if (terrainJob?.isActive == true) return
        terrainJob = viewModelScope.launch {
            val message = try {
                val target = terrainTargets?.get(t)
                    ?: app.surfaceTypesSource.fetch(SurfaceTypes.ROLE_TERRAIN).also { terrainTargets = it }[t]
                val check = target?.let { app.surfaceDataUpdater(it).check(null) }
                if (target != null && check is SurfaceDataUpdater.Check.Available) {
                    terrainOffers[t] = target to check.offer
                    refresh()
                    if (app.settings.settings.value.surfaceType == t) offerType(t, panorama = true)
                    null
                } else {
                    app.getString(R.string.panorama_terrain_unavailable)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表データのタイプ(${t.id})の地形の確認に失敗\n${e.stackTraceToString()}")
                app.getString(R.string.surface_data_error_network)
            }
            message?.let { m -> _state.update { it.copy(errorMessage = m) } }
        }
    }

    /** 種類 [d] の新しい版(または、まだ取得していない版)の大きさを見せて、ダウンロードするかを聞く。 */
    fun offerDownload(d: SurfaceDataset) {
        if (_state.value.dataLocked) return
        val offer = offers[d] ?: return
        _state.update { it.copy(offer = SurfaceOffer(null, listOf(SurfaceDownload(d, offer)))) }
    }

    fun answerOffer(download: Boolean) {
        val offer = _state.value.offer ?: return
        _state.update { it.copy(offer = null) }
        if (download) install(offer)
    }

    /**
     * 確認した版のデータ本体を順に取得して端末に置く。進み具合は、大きさの合計に対する割合で出す。
     * タイプからなら、地表と地形を取り込めたものから順にタイプをその種類に切り替え、使わなくなった種類を消す。
     * 途中で失敗・中止しても、取り込み終えた分は残す(残りは「更新」から取れる)。取得していなかったタイプは、
     * 地表を取り込めた時点で表示する(続く地形だけ失敗しても、地表は使えるように)。[SurfaceOffer.panorama] なら、
     * 最後まで取り込めたら眺望を出す。
     */
    private fun install(offer: SurfaceOffer) {
        if (_state.value.busy) return
        checkJob?.cancel()
        autoCheckJob?.cancel()
        val t = offer.type
        val sizes = offer.parts.map { it.offer.manifest.sizeBytes }
        var d = offer.parts.first().dataset
        _state.update { it.copy(updating = d, updatingType = t, progress = 0f, checking = false) }
        installJob = viewModelScope.launch {
            try {
                // 初めて取得したタイプは表示する。取得済みのタイプの更新なら、選んでいるときだけ背景が切り替わる。
                val select = t == null || !typeInstalled(t)
                offer.parts.forEachIndexed { i, part ->
                    d = part.dataset
                    _state.update { it.copy(updating = part.dataset) }
                    val installed = app.surfaceDataUpdater(part.dataset).install(part.offer) { p ->
                        _state.update { it.copy(progress = SurfaceTypes.overallProgress(sizes, i, p)) }
                    }
                    store(part.dataset).save(installed)
                    offers.remove(part.dataset)
                    if (t != null && part.terrain) {
                        terrainOffers.remove(t)
                        switchTerrain(t, part.dataset)
                    } else if (t != null) {
                        typeOffers.remove(t)
                        switchType(t, part.dataset)
                    }
                    if (select && !part.terrain) {
                        app.settings.update {
                            it.copy(
                                showSurface = true,
                                surfaceType = t,
                                surfaceDataset = part.dataset,
                                onlineSurface = it.onlineSurface.takeUnless { offer.forestWater },
                            )
                        }
                        // 続く地形を待たずに、取り込んだ地表を方位盤と行に出す。
                        refresh()
                    }
                }
                if (offer.panorama) app.settings.update { it.copy(showPanorama = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表データ(${d.id})の取得に失敗\n${e.stackTraceToString()}")
                val message = if (e is SurfaceDataException) {
                    app.getString(R.string.surface_data_error_invalid, e.message.orEmpty())
                } else {
                    app.getString(R.string.surface_data_error_network)
                }
                _state.update { it.copy(errorMessage = message) }
            } finally {
                _state.update { it.copy(updating = null, updatingType = null) }
                if (t != null) saveUpdateFound()
                refresh()
            }
        }
    }

    /**
     * タイプ [t] を種類 [d] に切り替える。選んでいるタイプなら方位盤の背景も切り替える。前に使っていた種類は、
     * どのタイプにも使われず、直接選んで表示してもいなければ消す。
     */
    private suspend fun switchType(t: SurfaceType, d: SurfaceDataset) {
        val previous = records.current(t)
        records.set(t, d)
        if (app.settings.settings.value.surfaceType == t) app.settings.update { it.copy(surfaceDataset = d) }
        if (previous != null && previous != d) deleteUnused(listOf(previous))
    }

    /** タイプ [t] の地形を種類 [d] に切り替える。前に使っていた地形は、ほかで使っていなければ消す。 */
    private suspend fun switchTerrain(t: SurfaceType, d: SurfaceDataset) {
        val previous = records.terrain(t)
        records.setTerrain(t, d)
        if (previous != null && previous != d) deleteUnused(listOf(previous))
    }

    /** [candidates] のうち、どのタイプにも(地形としても)使われず、直接選んで表示してもいない種類を消す。 */
    private suspend fun deleteUnused(candidates: List<SurfaceDataset>) {
        val settings = app.settings.settings.value
        val inUse = records.all().values + records.allTerrain().values +
            listOfNotNull(settings.surfaceDataset.takeIf { settings.surfaceType == null })
        for (d in SurfaceTypes.unused(candidates, inUse)) {
            Log.i(TAG, "使わなくなった地表データ(${d.id})を消す")
            store(d).clear()
            offers.remove(d)
        }
    }

    /**
     * ダウンロードを中止する。途中まで受け取ったファイルは消え、前の版(取得済みなら)はそのまま残る。
     * 利用者が頼んだ中止なので、失敗の知らせは出さない。
     */
    fun cancelDownload() {
        installJob?.cancel()
        installJob = null
    }

    fun dismissError() {
        _state.update { it.copy(errorMessage = null) }
    }

    /**
     * タイプ [t] のデータ(地形も)を端末から消す。使っているタイプなら、残りのタイプを使う。1 つも無ければ、森林と水域は
     * 「表示しない」に戻り、地図は 2D だけになる。
     */
    fun deleteType(t: SurfaceType) {
        if (_state.value.dataLocked) return
        val current = records.current(t) ?: return
        viewModelScope.launch {
            val terrain = records.terrain(t)
            records.set(t, null)
            records.setTerrain(t, null)
            deleteUnused(listOfNotNull(current, terrain))
            // 行は「未取得」にしておき、カタログで指す先が分かっていれば選べるようにする。
            typeOffers.remove(t)
            terrainOffers.remove(t)
            refresh()
            settleSelection()
            terrainTargets?.get(t)?.let { target ->
                try {
                    (app.surfaceDataUpdater(target).check(null) as? SurfaceDataUpdater.Check.Available)?.let { terrainOffers[t] = target to it.offer }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "地表データのタイプ(${t.id})の地形の確認に失敗\n${e.stackTraceToString()}")
                }
                refresh()
            }
            targets?.get(t)?.let { target ->
                try {
                    (app.surfaceDataUpdater(target).check(null) as? SurfaceDataUpdater.Check.Available)?.let { typeOffers[t] = target to it.offer }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "地表データのタイプ(${t.id})の確認に失敗\n${e.stackTraceToString()}")
                }
            }
            // 圏外などで確かめられなくても、消したタイプの更新の印は残さない。
            saveUpdateFound()
            refresh()
        }
    }

    /**
     * 種類 [d] の地表データを端末から消す(開発用のアプリの、種類を直接選ぶ行)。使っている種類なら、
     * 残りのタイプを使う(1 つも無ければ使わない)。その種類を使っていたタイプは、未取得に戻る。
     */
    fun delete(d: SurfaceDataset) {
        if (_state.value.dataLocked) return
        viewModelScope.launch {
            store(d).clear()
            SurfaceType.entries.filter { records.current(it) == d }.forEach { records.set(it, null) }
            SurfaceType.entries.filter { records.terrain(it) == d }.forEach { records.setTerrain(it, null) }
            refresh()
            settleSelection()
            // 開いたときの確認で最新だった種類は版を覚えていないので、ダウンロードし直せるように確かめ直す。
            if (d !in offers) {
                try {
                    (app.surfaceDataUpdater(d).check(null) as? SurfaceDataUpdater.Check.Available)?.let { offers[d] = it.offer }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "地表データ(${d.id})の確認に失敗\n${e.stackTraceToString()}")
                }
            }
            // その種類を使っていたタイプも、ダウンロードし直せるようにする。
            for (t in SurfaceType.entries) {
                val target = targets?.get(t)
                if (target == d && t !in typeOffers) offers[d]?.let { typeOffers[t] = d to it }
                val terrain = terrainTargets?.get(t)
                if (terrain == d && t !in terrainOffers) offers[d]?.let { terrainOffers[t] = terrain to it }
            }
            saveUpdateFound()
            refresh()
        }
    }

    /** 使っている種類の地表データの出典。取り込んだときに端末へ残した manifest から読む。取得していなければ null。 */
    suspend fun credits(): PeakDataCredits? {
        val store = store(app.settings.settings.value.surfaceDataset)
        if (store.load() == null) return null
        return store.files.readManifest()?.let { PeakDataCreditsReader.parse(it.toString(Charsets.UTF_8)) }
    }

    private companion object {
        const val TAG = "SurfaceDataViewModel"
    }
}
