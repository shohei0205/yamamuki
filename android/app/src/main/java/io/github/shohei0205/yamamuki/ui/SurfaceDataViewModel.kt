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
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.PeakData
import io.github.shohei0205.yamamuki.core.PeakDataCredits
import io.github.shohei0205.yamamuki.core.PeakDataCreditsReader
import io.github.shohei0205.yamamuki.core.SurfaceDataException
import io.github.shohei0205.yamamuki.core.SurfaceDataOffer
import io.github.shohei0205.yamamuki.core.SurfaceDataUpdater
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceManifest
import io.github.shohei0205.yamamuki.core.SurfaceType
import io.github.shohei0205.yamamuki.core.SurfaceTypeCheck
import io.github.shohei0205.yamamuki.core.SurfaceTypes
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

    /** ダウンロードしている。 */
    val busy: Boolean get() = updating != null
}

/** タイプの行。 */
data class SurfaceTypeEntry(
    val type: SurfaceType,
    /** タイプが今使っている種類。まだ取得していなければ null。 */
    val current: SurfaceDataset? = null,
    /** [current] の取得済みの版。 */
    val installed: InstalledSurfaceData? = null,
    /**
     * カタログにある、まだ取り込んでいない版(同じ種類の新しい版か、タイプが指す先の別の種類)。地表が最新で、取得済みの
     * 地形に新しい版があれば、その地形の版。
     */
    val available: SurfaceManifest? = null,
    /** 眺望(3D)に使う地形の種類(カタログの terrain の役割)。まだ取得していなければ null。 */
    val terrain: SurfaceDataset? = null,
    /** [terrain] の取得済みの版。 */
    val terrainInstalled: InstalledSurfaceData? = null,
    /** カタログにある、地形のまだ取り込んでいない版。 */
    val terrainAvailable: SurfaceManifest? = null,
    /** カタログでこのタイプに地形がある(方位盤に 2D/3D の切り替えを出す)。 */
    val terrainOffered: Boolean = false,
) {
    /** 取得済みで、新しいデータがある(地表か地形)。 */
    val updateFound: Boolean get() = installed != null && available != null

    val experimental: Boolean get() = available?.experimental ?: installed?.experimental ?: false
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

/** ダウンロードするかを聞いている版。タイプの行からなら [type] が付き、タイプの地形(眺望に使う)なら [terrain]。 */
data class SurfaceOffer(
    val type: SurfaceType?,
    val dataset: SurfaceDataset,
    val manifest: SurfaceManifest,
    val terrain: Boolean = false,
)

/**
 * 地表データ(方位盤の背景に描く森林・水域・陰影)の確認・ダウンロード・削除。山データの選択画面と設定画面から使う。
 * 山データ([DialViewModel])とは別に持ち、方位盤の動きに影響しないようにする。
 *
 * 利用者は地表データをタイプ(「低精細」「標準」)で選ぶ。タイプがどの種類を指すかはカタログ(surfaceTypes)で決まり、
 * 指す先が変わったら新しい種類をダウンロードして差し替え、使わなくなった種類を消す。開発用のアプリは、種類を直接選ぶ
 * こともできる。
 *
 * カタログでタイプに地形(terrain の役割)があれば、方位盤の 2D/3D の切り替えでその地形を取得し、方位盤の代わりに
 * 眺望を出す(試作)。地形も地表と同じく、指す先の変化と新しい版を確かめて差し替える。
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
            val terrainAvailable = terrainOffers[t]?.second?.manifest
            SurfaceTypeEntry(
                t, current, current?.let(installed::get),
                available = typeOffers[t]?.second?.manifest ?: terrainAvailable?.takeIf { current != null && terrain != null },
                terrain = terrain,
                terrainInstalled = terrain?.let(installed::get),
                terrainAvailable = terrainAvailable,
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
        _state.update { it.copy(checking = true) }
        checkJob = viewModelScope.launch {
            checkTypes(SurfaceType.entries)
            if (Features.SURFACE_DATASET_LIST) {
                for (d in (Features.SURFACE_DATASETS + installedMap().keys).distinct()) checkDataset(d)
            }
            _state.update { it.copy(checking = false) }
        }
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
            val check = try {
                SurfaceTypes.check(catalog[t], records.current(t), { store(it).load() }) { d, installed ->
                    app.surfaceDataUpdater(d).check(installed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表データのタイプ(${t.id})の確認に失敗\n${e.stackTraceToString()}")
                continue
            }
            currentCoroutineContext().ensureActive()
            applyCheck(t, check)
        }
        if (terrainCatalog != null) {
            for (t in types) {
                val check = try {
                    SurfaceTypes.check(terrainCatalog[t], records.terrain(t), { store(it).load() }) { d, installed ->
                        app.surfaceDataUpdater(d).check(installed)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "地表データのタイプ(${t.id})の地形の確認に失敗\n${e.stackTraceToString()}")
                    continue
                }
                currentCoroutineContext().ensureActive()
                applyTerrainCheck(t, check)
            }
        }
        saveUpdateFound()
        return true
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
        val found = SurfaceType.entries.any { t ->
            (t in typeOffers && records.current(t)?.let { store(it).load() } != null) ||
                (t in terrainOffers && records.terrain(t)?.let { store(it).load() } != null)
        }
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
        val types = records.all().keys.filter { records.current(it)?.let { d -> store(d).load() } != null }
        if (types.isEmpty()) return
        if (!PeakData.autoCheckDue(records.autoCheckedAtMillis(), System.currentTimeMillis())) return
        autoCheckJob = viewModelScope.launch {
            // どれも確かめられなかったとき(圏外など)は、次の機会に確かめ直す。
            if (checkTypes(types)) records.setAutoCheckedAt(System.currentTimeMillis())
        }
    }

    /** 選択画面で「表示しない」を選んだ。方位盤の背景に地表を描かない。 */
    fun chooseNone() {
        if (_state.value.busy) return
        app.settings.update { it.copy(showSurface = false) }
    }

    /** 選択画面でタイプ [t] を選んだ。取得済みならそのタイプを表示し、まだなら大きさを見せてダウンロードするかを聞く。 */
    fun chooseType(t: SurfaceType) {
        if (_state.value.busy) return
        val current = records.current(t)?.takeIf { store(it).load() != null }
        if (current != null) {
            app.settings.update { it.copy(showSurface = true, surfaceType = t, surfaceDataset = current, onlineSurface = null) }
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
            app.settings.update { it.copy(showSurface = true, surfaceType = null, surfaceDataset = d, onlineSurface = null) }
        } else {
            offerDownload(d)
        }
    }

    /** 選択画面で、通信して取る地図 [surface] を選んだ。ダウンロードはせず、方位盤が表示している周りのタイルだけを取る。 */
    fun chooseOnline(surface: OnlineSurface) {
        if (_state.value.busy) return
        app.settings.update { it.copy(showSurface = true, onlineSurface = surface) }
    }

    /** オフラインデータ(地表データ)に陰影を重ねるかを変える。 */
    fun setHillshade(show: Boolean) {
        app.settings.update { it.copy(showHillshade = show) }
    }

    /** 3D の眺望の画像を GPU で描くか(ハードウェアアクセラレーション)を変える。 */
    fun setHardwareAcceleration(on: Boolean) {
        app.settings.update { it.copy(hardwareAcceleration = on) }
    }

    /** 3D の眺望を描く最も遠い距離(km)を変える。 */
    fun setPanoramaDistance(km: Int) {
        app.settings.update { it.copy(panoramaDistanceKm = km) }
    }

    /**
     * タイプ [t] の新しいデータ(または、まだ取得していないデータ)の大きさを見せて、ダウンロードするかを聞く。
     * 地表が最新で、取得済みの地形に新しい版があれば、地形の版を聞く。
     */
    fun offerTypeDownload(t: SurfaceType) {
        if (_state.value.busy) return
        typeOffers[t]?.let { (d, offer) ->
            _state.update { it.copy(offer = SurfaceOffer(t, d, offer.manifest)) }
            return
        }
        if (records.terrain(t)?.let { store(it).load() } == null) return
        val (d, offer) = terrainOffers[t] ?: return
        _state.update { it.copy(offer = SurfaceOffer(t, d, offer.manifest, terrain = true)) }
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
        terrainOffers[t]?.let { (d, offer) ->
            _state.update { it.copy(offer = SurfaceOffer(t, d, offer.manifest, terrain = true)) }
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
                    if (!_state.value.busy && app.settings.settings.value.surfaceType == t) {
                        _state.update { it.copy(offer = SurfaceOffer(t, target, check.offer.manifest, terrain = true)) }
                    }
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
        if (_state.value.busy) return
        val offer = offers[d] ?: return
        _state.update { it.copy(offer = SurfaceOffer(null, d, offer.manifest)) }
    }

    fun answerOffer(download: Boolean) {
        val offer = _state.value.offer ?: return
        _state.update { it.copy(offer = null) }
        if (!download) return
        val t = offer.type
        if (t != null && offer.terrain) {
            terrainOffers[t]?.let { (d, o) -> install(t, d, o, terrain = true) }
        } else if (t != null) {
            typeOffers[t]?.let { (d, o) -> install(t, d, o) }
        } else {
            offers[offer.dataset]?.let { install(null, offer.dataset, it) }
        }
    }

    /**
     * 確認した版のデータ本体を取得して端末に置く。タイプ [t] からなら、取り込めたらタイプをその種類に切り替え、
     * 使わなくなった種類を消す。取得していなかったタイプなら、そのタイプを表示する。[terrain] ならタイプの地形を
     * 差し替え、初めて取得したときは眺望を出す。
     */
    private fun install(t: SurfaceType?, d: SurfaceDataset, offer: SurfaceDataOffer, terrain: Boolean = false) {
        if (_state.value.busy) return
        checkJob?.cancel()
        autoCheckJob?.cancel()
        _state.update { it.copy(updating = d, updatingType = t, progress = 0f, checking = false) }
        installJob = viewModelScope.launch {
            try {
                val installed = app.surfaceDataUpdater(d).install(offer) { p -> _state.update { it.copy(progress = p) } }
                store(d).save(installed)
                offers.remove(d)
                if (t != null && terrain) {
                    terrainOffers.remove(t)
                    val select = records.terrain(t)?.let { store(it).load() } == null
                    switchTerrain(t, d)
                    if (select) app.settings.update { it.copy(showPanorama = true) }
                    saveUpdateFound()
                } else if (t != null) {
                    typeOffers.remove(t)
                    // 初めて取得したタイプは表示する。取得済みのタイプの更新なら、選んでいるときだけ背景が切り替わる。
                    val select = records.current(t)?.let { store(it).load() } == null
                    switchType(t, d)
                    if (select) {
                        app.settings.update { it.copy(showSurface = true, surfaceType = t, surfaceDataset = d, onlineSurface = null) }
                    }
                    saveUpdateFound()
                } else {
                    app.settings.update { it.copy(showSurface = true, surfaceType = null, surfaceDataset = d, onlineSurface = null) }
                }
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

    /** タイプ [t] のデータ(地形も)を端末から消す。使っているタイプなら、方位盤の背景は地表なしに戻る。 */
    fun deleteType(t: SurfaceType) {
        if (_state.value.busy) return
        val current = records.current(t) ?: return
        viewModelScope.launch {
            val terrain = records.terrain(t)
            records.set(t, null)
            records.setTerrain(t, null)
            val settings = app.settings.settings.value
            if (settings.surfaceType == t && settings.onlineSurface == null) app.settings.update { it.copy(showSurface = false) }
            deleteUnused(listOfNotNull(current, terrain))
            // 行は「未取得」にしておき、カタログで指す先が分かっていれば選べるようにする。
            typeOffers.remove(t)
            terrainOffers.remove(t)
            refresh()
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
            val target = targets?.get(t) ?: return@launch
            try {
                val check = app.surfaceDataUpdater(target).check(null) as? SurfaceDataUpdater.Check.Available ?: return@launch
                typeOffers[t] = target to check.offer
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "地表データのタイプ(${t.id})の確認に失敗\n${e.stackTraceToString()}")
            }
            saveUpdateFound()
            refresh()
        }
    }

    /**
     * 種類 [d] の地表データを端末から消す(開発用のアプリの、種類を直接選ぶ行)。使っている種類なら、方位盤の背景は
     * 地表なしに戻る。その種類を使っていたタイプは、未取得に戻る。
     */
    fun delete(d: SurfaceDataset) {
        if (_state.value.busy) return
        viewModelScope.launch {
            store(d).clear()
            SurfaceType.entries.filter { records.current(it) == d }.forEach { records.set(it, null) }
            SurfaceType.entries.filter { records.terrain(it) == d }.forEach { records.setTerrain(it, null) }
            val settings = app.settings.settings.value
            if (settings.surfaceDataset == d && settings.onlineSurface == null) app.settings.update { it.copy(showSurface = false) }
            refresh()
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
