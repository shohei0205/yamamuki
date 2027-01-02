// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.YamamukiApp
import io.github.shohei0205.yamamuki.core.BoundingBox
import io.github.shohei0205.yamamuki.core.DialGeometry
import io.github.shohei0205.yamamuki.core.GeoMath
import io.github.shohei0205.yamamuki.core.GpsAltitude
import io.github.shohei0205.yamamuki.core.Heading
import io.github.shohei0205.yamamuki.core.HeadingTurn
import io.github.shohei0205.yamamuki.core.InstalledPeakData
import io.github.shohei0205.yamamuki.core.MapCenter
import io.github.shohei0205.yamamuki.core.PanGeometry
import io.github.shohei0205.yamamuki.core.PlanOffset
import io.github.shohei0205.yamamuki.core.Mountain
import io.github.shohei0205.yamamuki.core.MountainSearch
import io.github.shohei0205.yamamuki.core.TagGroup
import io.github.shohei0205.yamamuki.core.TagGroups
import io.github.shohei0205.yamamuki.core.Tile
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.inTagGroups
import io.github.shohei0205.yamamuki.core.NearbyMountain
import io.github.shohei0205.yamamuki.core.PeakData
import io.github.shohei0205.yamamuki.core.PeakDataCredits
import io.github.shohei0205.yamamuki.core.PeakDataCreditsReader
import io.github.shohei0205.yamamuki.core.PeakDataException
import io.github.shohei0205.yamamuki.core.PeakDataOffer
import io.github.shohei0205.yamamuki.core.PeakDataUpdater
import io.github.shohei0205.yamamuki.core.PeakDataset
import io.github.shohei0205.yamamuki.core.PeakManifest
import io.github.shohei0205.yamamuki.core.meetsMinElevation
import io.github.shohei0205.yamamuki.core.seenFrom
import io.github.shohei0205.yamamuki.core.summitAt
import io.github.shohei0205.yamamuki.data.PeakDataStore
import io.github.shohei0205.yamamuki.sensor.connectivityUpdates
import io.github.shohei0205.yamamuki.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
    /** GPS の高さ(楕円体高)。磁気偏角の計算に使う。 */
    val altitudeM: Double = 0.0,
    /** 標高(海抜)。求められないときは null。現在地では、高さの無い位置が届いたときに前の標高を引き継ぐので、表示だけに使う。 */
    val mslAltitudeM: Double? = null,
    /** この位置と一緒に測った標高。3D の視点の高さに使う。前の位置からは引き継がない。 */
    val gpsAltitude: GpsAltitude? = null,
)

enum class SettingsPage { GENERAL, SURFACE_DATA }

data class DialUiState(
    /** 表示範囲の基準の地点。ヘディングアップ中は現在地、手動位置モードでは利用者が動かした地点。 */
    val location: GeoPoint? = null,
    /** 現在地。双眼鏡の位置と、山までの距離の基準。手動位置モードでも GPS に付いていく。 */
    val gpsLocation: GeoPoint? = null,
    /**
     * 検索位置モードで選んだ山。null でなければ、現在地の代わりにこの山頂を距離と方位の基準にする([observer])。
     * 検索位置モードの間は [exploring] も true にする。
     */
    val viewpoint: Mountain? = null,
    val exploring: Boolean = false,
    /** 右下のボタンで現在地へ戻っている途中。[exploring] は戻り終わるまで true のまま。 */
    val returning: Boolean = false,
    val lockedHeading: Double? = null,
    /**
     * 地形データ(gsi-terrain)を選んでいて、方位盤の代わりに眺望を出している。手動位置モードは使わず、
     * 表示範囲の基準の地点([location])は双眼鏡の位置([observer])に置く。山は眺望で見える遠さまで読み込む。
     */
    val panorama: Boolean = false,
    /** 現在地から見た山。最低標高で絞り込んだもの。表示する山の選び方と順は方位盤で決める。現在地が変わるたびに計算し直す。 */
    val mountains: List<NearbyMountain> = emptyList(),
    /**
     * 現在地がほぼ山頂([io.github.shohei0205.yamamuki.core.SUMMIT_RADIUS_KM] 以内)のとき、その山。
     * 最低標高の絞り込みとは関係なく探し、[mountains] からは除く(現在地の位置に別のアイコンで出す)。
     */
    val summit: NearbyMountain? = null,
    /** 現在地から画面上端までの距離。 */
    val rangeKm: Double = DialGeometry.DEFAULT_RANGE_KM,
    /** 保存済みのデータから山を読み込んでいる。 */
    val loading: Boolean = false,
    /** 全国分を読み込み済みで、未取得区画の有無だけを確認している。 */
    val checkingCoverage: Boolean = false,
    /** 端末が通信できる状態か。圏外や機内モードでは false になり、山データの取得を試さない。 */
    val connected: Boolean = true,
    /** 取り込み済みの全国の山データ(設定で選んだ種類の)。まだ取得していなければ null。 */
    val peakData: InstalledPeakData? = null,
    /** 全国の山データを取得している。 */
    val peakDataUpdating: Boolean = false,
    /** 新しい山データがあり、ダウンロードするかを聞いているときの、その版の manifest(作った日と大きさを出す)。聞いていなければ null。 */
    val peakDataOffer: PeakManifest? = null,
    /** [peakDataOffer] が、まだ取得していない種類を初めて取得するものなら、その種類。更新なら null。 */
    val peakDataOfferFirst: PeakDataset? = null,
    /** 設定画面に出す、山データの取得の結果(「山データは最新です」など)。 */
    val peakDataNotice: String? = null,
    /** 自動の確認で新しい山データが見つかり、まだ取り込んでいない。設定で自動の確認をオンにしているときだけ方位盤に出す。 */
    val peakDataUpdateFound: Boolean = false,
    /** 山データの取得に失敗したときに画面中央で知らせる文言。閉じるまで保つ。 */
    val fetchErrorMessage: String? = null,
    /** 範囲内に一度も取得できていない地域がある。 */
    val incomplete: Boolean = false,
    val settings: Settings = Settings(),
    /** 山データの選択画面の状態。開いていなければ null。 */
    val peakDataList: PeakDataListUiState? = null,
    /** 山の検索画面の状態。開いていなければ null。 */
    val search: SearchUiState? = null,
    val settingsPage: SettingsPage? = null,
    /** 地図を隠している間の最新の現在地。検索結果の距離にはすぐ使う。 */
    val pendingLocation: GeoPoint? = null,
    /** 保存している山データにある山のグループ(名前順)。読み込むまでは null。 */
    val peakGroups: List<TagGroup>? = null,
) {
    val mapPaused: Boolean get() = settingsPage != null || search != null

    /** 双眼鏡の位置で、山までの距離と方位の基準。検索位置モードでは選んだ山頂(高さは山頂の標高)、それ以外は現在地。 */
    val observer: GeoPoint?
        get() = viewpoint?.let { GeoPoint(it.latitude, it.longitude, it.elevationM ?: 0.0, it.elevationM) } ?: gpsLocation
}

/** 山の検索画面の状態。 */
data class SearchUiState(
    /** 端末に保存している山を読み込んでいる。 */
    val loading: Boolean = true,
    /** 端末に山データが 1 件も無い(まだ取得していない)。 */
    val noData: Boolean = false,
    /** 入力した文字を含む山。先頭が一致した山と途中に含む山に分け、それぞれ現在地から近い順(現在地が分からなければ標高の高い順)。 */
    val results: MountainSearch.Results = MountainSearch.Results.EMPTY,
    /** 設定の「フィルター」で絞り込んでいるときの、探す対象のグループ(名前順)。空ならすべての山から探す。 */
    val groups: List<String> = emptyList(),
)

/** 山データの選択画面の状態。 */
data class PeakDataListUiState(
    /** 取得済みの種類と、カタログにある種類。並びは [PeakDataset] の順。 */
    val entries: List<PeakDataEntry>,
    /** カタログで、取得できる版を確かめている。 */
    val checking: Boolean = false,
    /** 圏外のため、カタログを確かめられなかった。取得済みの種類だけを出す。 */
    val offline: Boolean = false,
)

/** 山データの選択画面の 1 行。 */
data class PeakDataEntry(
    val dataset: PeakDataset,
    /** 取り込み済みの版。まだ取得していなければ null。 */
    val installed: InstalledPeakData?,
    /** カタログで確かめた、取り込める版。確かめていない・取り込み済みが最新・確かめられなかったときは null。 */
    val available: PeakManifest? = null,
    /** 取り込み済みの版より新しい版がある(自動の確認か、この画面を開いたときの確認で見つかった)。 */
    val updateFound: Boolean = false,
) {
    /** 試験版のデータ。取り込み済みならその版の、まだなら取り込める版の印を見る。 */
    val experimental: Boolean get() = installed?.experimental ?: available?.experimental ?: false
}

/**
 * 山データの取り直しが要る。保存データの読み込み処理の版がアプリより古く、起動時の作り直しもできなかったとき
 * (gz を残す前の版のアプリで取り込んだときなど)。取得中は出さない。
 */
val DialUiState.peakDataRefreshNeeded: Boolean
    get() = !peakDataUpdating && peakData != null && peakData.readerVersion < PeakData.READER_VERSION

/**
 * 自動の確認で見つかった新しい山データを、方位盤のラベルで知らせる。取り直しが要るとき([peakDataRefreshNeeded])は
 * そちらのラベルを出すので出さない。設定で自動の確認をオフにしたときと、取得中も出さない。
 */
val DialUiState.peakDataUpdateLabelShown: Boolean
    get() = settings.autoCheckPeakData && peakDataUpdateFound && !peakDataUpdating && !peakDataRefreshNeeded

/**
 * 設定で選んだ種類の山データを、まだ取り込んでいない。方位盤に知らせて、ダウンロードのボタンを出す。
 * 初回のダウンロードの確認に答える前と、取得中・確認中は出さない。
 */
val DialUiState.peakDataMissing: Boolean
    get() = settings.peakDataAsked && peakData == null && !peakDataUpdating && peakDataOffer == null

/** 現在地と表示範囲に応じて保存済みの山データを読み、方位盤に出す山の一覧を保つ。全国の山データの取得も受け持つ。 */
class DialViewModel(
    application: Application,
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : AndroidViewModel(application) {
    private val app = application as YamamukiApp
    private val appSettings = app.settings
    private val cacheManager = app.cacheManager

    private val _state = MutableStateFlow(
        appSettings.settings.value.let {
            val store = app.peakDataStores.of(it.peakDataset)
            DialUiState(
                settings = it,
                settingsPage = savedState["settingsPage"],
                rangeKm = it.initialRangeKm.toDouble(),
                peakData = store.load(),
                peakDataUpdateFound = store.updateFound(),
            )
        },
    )

    /** 設定で選んだ山データの種類。 */
    private val dataset: PeakDataset get() = _state.value.settings.peakDataset

    private val repository get() = app.mountainRepository(dataset)

    private fun store(dataset: PeakDataset = this.dataset): PeakDataStore = app.peakDataStores.of(dataset)
    val state: StateFlow<DialUiState> = _state.asStateFlow()
    private var northUpJob: Job? = null

    /**
     * 方位盤の描画原点(双眼鏡)の画面下端からの高さ(dp)。下部中央の 2D/3D の切り替えの上に載るよう、画面が
     * ボタンの高さから決めて伝える。山頂を中央に置く計算やコンパスで回す計算に使う。
     */
    var originBottomDp: Double = DialGeometry.ORIGIN_BOTTOM_DP
    /** 現在地へ戻る動きの通し番号。取り消された古い動きが、新しく始めた動きの [DialUiState.returning] を消さないようにする。 */
    private var returnGeneration = 0

    private val useNationwide get() = _state.value.run { !panorama && (exploring || DialGeometry.prepareManualMap(rangeKm)) }
    private var requestedNationwide = false
    private var loadedNationwide = false
    private var peaks: List<Mountain> = emptyList()
        set(value) {
            field = value
            loadedNationwide = false
        }
    private var fetchedCenter: GeoPoint? = null
    private var fetchedRadiusKm = 0.0
    private var fetchJob: Job? = null
    /** 確認した、まだ取り込んでいない山データの版。ダウンロードするかの答えを待っている間だけ持つ。 */
    private var peakDataOffer: PendingOffer? = null
    /** ダウンロードすると答えたのに取り込めなかった版。「もう一度取得」では確認を飛ばして、この版を取り直す。 */
    private var failedOffer: PendingOffer? = null
    /** 山データの選択画面を開いたときに確かめた、種類ごとの取り込める版。 */
    private val listOffers = mutableMapOf<PeakDataset, PeakDataOffer>()
    private var listJob: Job? = null
    /** 自動の確認。利用者が頼んだ取得を始めたら取り消す(古い記録で上書きしないように)。 */
    private var autoCheckJob: Job? = null

    // 地図と検索で全国分の読み込みを共有する。保持するのは選択中の山データ 1 種類だけ。
    private var nationwideList: Deferred<List<Mountain>>? = null
    private data class SearchIndex(val selected: Set<String>, val groups: List<String>, val index: MountainSearch)
    private var searchIndex: SearchIndex? = null

    private fun nationwideMountains(): Deferred<List<Mountain>> {
        nationwideList?.let { return it }
        val cache = app.mountainCache(dataset)
        return viewModelScope.async(Dispatchers.Default) { cache.allMountains() }.also { nationwideList = it }
    }

    private fun discardMountainList() {
        nationwideList?.cancel()
        nationwideList = null
        searchIndex = null
    }

    private var searchQuery = ""
    private var searchJob: Job? = null

    init {
        viewModelScope.launch { connectivityUpdates(application).collect(::onConnectivity) }
        // 地表データの設定は、この ViewModel を通さずに変わる([SurfaceDataViewModel])。画面に出す設定をそろえる。
        viewModelScope.launch {
            appSettings.settings.collect { s ->
                _state.update { it.copy(settings = s) }
                // 眺望を出したまま「眺望の距離」を延ばしたら、遠くの山も読み込む。
                if (!state.value.mapPaused && state.value.panorama && fetchRadiusKm() > fetchedRadiusKm) fetch()
            }
        }
        refreshPeakGroups()
        rebuildPeakData()
        if (!_state.value.settings.peakDataAsked) checkPeakDataOnFirstLaunch()
    }

    /**
     * アプリの更新で山データの読み込み処理が新しくなっていたら、残した gz から通信せずに保存データを作り直す。
     * 作り直せなければ何もしない(次に更新を確かめたときに取り直す)。
     */
    private fun rebuildPeakData() {
        val targets = PeakDataset.entries.filter { d -> store(d).load().let { it != null && it.readerVersion < PeakData.READER_VERSION } }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(peakDataUpdating = true) }
            try {
                for (d in targets) {
                    try {
                        val rebuilt = app.peakDataUpdater(d).rebuild(store(d).load()) ?: continue
                        store(d).save(rebuilt)
                        if (d == dataset) {
                            _state.update { it.copy(peakData = rebuilt) }
                            reloadFromCache()
                            refreshPeakGroups()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "山データ(${d.id})の作り直しに失敗\n${e.stackTraceToString()}")
                    }
                }
            } finally {
                _state.update { it.copy(peakDataUpdating = false) }
            }
        }
    }

    private fun onConnectivity(connected: Boolean) {
        if (connected == _state.value.connected) return
        _state.update { it.copy(connected = connected) }
        // 圏外で確かめられなかった分を、つながったときに確かめる(前回から 30 日たっていなければ何もしない)。
        if (connected) autoCheckPeakData()
    }

    fun onLocation(newPoint: GeoPoint) {
        // GPS とネットワーク位置が交互に届くと、高さを持たない位置で標高の表示が消えたり出たりする。
        // 高さが無い位置では直前の標高を引き継ぐ(表示だけ。gpsAltitude は引き継がない)。
        val point = if (newPoint.mslAltitudeM == null) {
            newPoint.copy(mslAltitudeM = (_state.value.pendingLocation ?: _state.value.gpsLocation)?.mslAltitudeM)
        } else {
            newPoint
        }
        if (state.value.mapPaused) {
            _state.update { it.copy(pendingLocation = point) }
            return
        }
        _state.update {
            // 手動位置モードでは表示範囲を動かさず、双眼鏡と山までの距離だけを現在地に合わせる。
            // 検索位置モードでは双眼鏡は山頂に置いたままなので、現在地を覚えるだけにする。
            val next = it.copy(gpsLocation = point, location = if (it.exploring) it.location else point)
            val gps = it.gpsLocation
            if (it.viewpoint != null || (gps?.latitude == point.latitude && gps.longitude == point.longitude)) next
            else next.withPeaksAt(point)
        }
        if (_state.value.exploring) return
        if (movedFromFetched(point)) fetch()
    }

    fun onZoom(zoom: Float) {
        if (state.value.panorama) return
        northUpJob?.cancel()
        _state.update { it.copy(rangeKm = DialGeometry.zoomedRange(it.rangeKm, zoom)) }
        if (useNationwide) fetchForViewport() else if (requestedNationwide || fetchRadiusKm() > fetchedRadiusKm) fetch()
    }

    /** 一本指のドラッグ。モードは右下のボタンだけで切り替えるので、ヘディングアップ中は何もしない。 */
    fun onPan(dxPx: Float, dyPx: Float, chartHeightPx: Float, headingDeg: Double) {
        if (!state.value.exploring || state.value.panorama) return
        northUpJob?.cancel()
        val here = state.value.location ?: return
        val observer = state.value.observer ?: here
        val next = PanGeometry.pan(MapCenter(observer.latitude, observer.longitude),
            MapCenter(here.latitude, here.longitude), dxPx.toDouble(), dyPx.toDouble(),
            chartHeightPx / state.value.rangeKm, state.value.lockedHeading ?: headingDeg)
        if (next.latitude == here.latitude && next.longitude == here.longitude) return
        val point = GeoPoint(next.latitude, next.longitude)
        _state.update { it.copy(location = point, exploring = true, lockedHeading = it.lockedHeading ?: headingDeg) }
        fetchForViewport()
    }

    /** 右下のボタンで手動位置モードにする。地図の向きは今の方位のまま止め、双眼鏡が上を向いたまま切り替わるようにする。 */
    fun enterManual(headingDeg: Double) {
        northUpJob?.cancel()
        if (state.value.location == null || state.value.panorama) return
        _state.update { it.copy(exploring = true, lockedHeading = headingDeg) }
        if (useNationwide != requestedNationwide) fetch()
    }

    fun resetCenter(compassHeading: () -> Double) {
        northUpJob?.cancel()
        val initial = state.value
        val startLocation = initial.location ?: return
        val startObserver = initial.gpsLocation ?: return
        val startHeading = initial.lockedHeading ?: compassHeading()
        // 双眼鏡は現在地に付いているので、表示範囲と方角だけを戻す。途中で止めても双眼鏡は現在地に残る。
        val initialOffset = PanGeometry.observerOffset(MapCenter(startObserver.latitude, startObserver.longitude),
            MapCenter(startLocation.latitude, startLocation.longitude), startHeading)
        val generation = ++returnGeneration
        // 回している間に端末の向きが戻り先の真後ろをまたいでも、途中で逆回りしないようにする。
        val turn = HeadingTurn(startHeading, compassHeading())
        _state.update { it.copy(returning = true) }
        northUpJob = viewModelScope.launch {
            try {
                animateTurn { t ->
                    val fraction = t * t * (3 - 2 * t)
                    val target = state.value.gpsLocation ?: return@launch
                    val heading = turn.headingAt(compassHeading(), t)
                    val viewport = PanGeometry.returnViewport(MapCenter(target.latitude, target.longitude), initialOffset, heading, fraction)
                    _state.update { it.copy(
                        location = target.copy(latitude = viewport.latitude, longitude = viewport.longitude),
                        exploring = t < 1.0, lockedHeading = if (t < 1.0) heading else null,
                    ) }
                }
            } finally {
                if (generation == returnGeneration) _state.update { it.copy(returning = false) }
            }
            fetch()
        }
    }

    /**
     * 検索で選んだ山を、検索位置モードで表示する。双眼鏡の代わりにその山頂を距離と方位の基準にし、画面の中央に置く。
     * 向きは今の向きのまま止める(手動位置モードに入るときと同じ)。[canvasHeight] は dp。
     */
    fun showFromMountain(mountain: Mountain, headingDeg: Double, canvasHeight: Double) {
        northUpJob?.cancel()
        manualBeforePanorama = null
        clearSearch()
        val heading = state.value.lockedHeading ?: headingDeg
        // 眺望では山頂から見渡すので、表示範囲の基準も山頂に置く。
        val viewport = if (state.value.panorama) MapCenter(mountain.latitude, mountain.longitude) else PanGeometry.centeredViewport(
            MapCenter(mountain.latitude, mountain.longitude), heading, state.value.rangeKm, canvasHeight, originBottomDp,
        )
        // 読み込みが終わるまでは、前の場所の山を残さず、選んだ山頂だけを出す。
        mapPeaks = null
        peaks = listOf(mountain)
        fetchedCenter = null
        _state.update {
            it.copy(
                search = null, gpsLocation = it.pendingLocation ?: it.gpsLocation, pendingLocation = null,
                viewpoint = mountain, location = GeoPoint(viewport.latitude, viewport.longitude),
                exploring = true, returning = false, lockedHeading = heading,
            ).withPeaksAt(GeoPoint(mountain.latitude, mountain.longitude))
        }
        fetch()
    }

    /**
     * 検索位置モードをやめ、現在地のヘディングアップに戻す。
     * 画面が急に切り替わらないよう、手動位置モードから戻るときと同じく、約0.5秒で地図を現在地へ滑らせて端末の向きに回す。
     * 現在地がまだ分からないときは、動かす先が無いのでそのままヘディングアップにする。
     */
    fun leaveViewpoint(compassHeading: () -> Double) {
        northUpJob?.cancel()
        val gps = state.value.gpsLocation
        // 眺望では地図を滑らせないので、すぐに現在地へ戻す。
        if (gps != null && state.value.panorama) {
            fetchedCenter = null
            _state.update {
                it.copy(viewpoint = null, location = gps, exploring = false, returning = false, lockedHeading = null).withPeaksAt(gps)
            }
            fetch()
            return
        }
        if (gps == null) {
            mapPeaks = null
            peaks = emptyList()
            fetchedCenter = null
            _state.update {
                it.copy(viewpoint = null, location = null, exploring = false, returning = false,
                    lockedHeading = null, mountains = emptyList(), summit = null)
            }
            return
        }
        // 双眼鏡を現在地に戻してから、手動位置モードと同じ動きで現在地へ戻す。山は戻り終えたときに読み直す。
        _state.update { it.copy(viewpoint = null, exploring = true, returning = false).withPeaksAt(gps) }
        resetCenter(compassHeading)
    }

    private var settingsAtPause = state.value.settings
    private var groupsAtPause = state.value.peakGroups

    private fun pauseMap() {
        settingsAtPause = state.value.settings
        groupsAtPause = state.value.peakGroups
        northUpJob?.cancel()
        if (fetchJob?.isActive == true) {
            fetchJob?.cancel()
            fetchedCenter = null
        }
    }

    private fun resumeMap() {
        _state.update { s ->
            val gps = s.pendingLocation ?: s.gpsLocation
            // 設定を変えずに戻ったときは、手動で拡大した範囲も山の一覧も使い回す。
            val rangeChanged = settingsAtPause.initialRangeKm != s.settings.initialRangeKm
            val filterChanged = settingsAtPause.minElevationM != s.settings.minElevationM ||
                settingsAtPause.peakGroups != s.settings.peakGroups || groupsAtPause != s.peakGroups
            val resumed = s.copy(
                rangeKm = if (rangeChanged) s.settings.initialRangeKm.toDouble() else s.rangeKm,
                settingsPage = null, search = null, pendingLocation = null, gpsLocation = gps,
                location = if (s.exploring) s.location else gps ?: s.location,
            )
            val observer = resumed.observer
            if (observer != null && (filterChanged || observer != s.observer)) resumed.withPeaksAt(observer) else resumed
        }
        fetchForViewport()
    }

    fun openSettings(page: SettingsPage = SettingsPage.GENERAL) {
        pauseMap()
        savedState["settingsPage"] = page
        _state.update { it.copy(settingsPage = page, loading = false, checkingCoverage = false) }
    }

    fun closeSettings() {
        if (state.value.settingsPage == SettingsPage.GENERAL) closePeakDataList()
        savedState.remove<SettingsPage>("settingsPage")
        resumeMap()
    }

    /** 山の検索画面を開き、端末に保存している山を読み込む。 */
    fun openSearch() {
        if (state.value.search == null) pauseMap()
        searchJob?.cancel()
        if (state.value.search == null) searchQuery = ""
        val selected = state.value.settings.peakGroups
        val ready = searchIndex?.takeIf { it.selected == selected }
        if (ready != null) {
            _state.update { it.copy(loading = false, checkingCoverage = false, search = SearchUiState(loading = false, groups = ready.groups)) }
            if (searchQuery.isNotEmpty()) runSearch()
            return
        }
        searchIndex = null
        _state.update { it.copy(loading = false, checkingCoverage = false, search = SearchUiState()) }
        searchJob = viewModelScope.launch {
            val list = nationwideMountains()
            val all = list.await()
            val prepared = withContext(Dispatchers.Default) {
                val groups = if (selected.isEmpty()) emptyList() else TagGroups.effective(selected, TagGroups.of(all.map { it.tags }))
                val targets = if (groups.isEmpty()) all else all.filter { it.inTagGroups(groups) }
                SearchIndex(selected, groups, MountainSearch(targets))
            }
            if (list !== nationwideList) return@launch
            if (all.isNotEmpty()) searchIndex = prepared
            _state.update { s ->
                s.search?.let { s.copy(search = it.copy(loading = false, noData = all.isEmpty(), groups = prepared.groups)) } ?: s
            }
            runSearch()
        }
    }

    /** 検索画面の入力が変わった。 */
    fun onSearchQuery(query: String) {
        searchQuery = query
        runSearch()
    }

    /** 検索画面を閉じる。次回のために検索用の索引だけ残す。 */
    fun closeSearch() {
        if (state.value.search == null) return
        clearSearch()
        resumeMap()
    }

    // 山を選んだ場合は、元の場所の山を読み直さず選んだ山頂へ移る。
    private fun clearSearch() {
        searchJob?.cancel()
        searchQuery = ""
    }

    private fun runSearch() {
        val index = searchIndex?.index ?: return
        // 並びは実際の現在地から近い順(検索位置モードでも山頂からではなく現在地から)。
        val here = _state.value.pendingLocation ?: _state.value.gpsLocation
        val results = index.search(searchQuery, here?.latitude, here?.longitude)
        _state.update { s -> s.search?.let { s.copy(search = it.copy(results = results)) } ?: s }
    }

    /** 双眼鏡が画面内なら双眼鏡、画面外なら画面中央を軸に、約0.5秒で北へ回す。 */
    fun faceNorth(headingDeg: Double, canvasWidth: Double, canvasHeight: Double) =
        turnMap(state.value.lockedHeading ?: headingDeg, { 0.0 }, canvasWidth, canvasHeight)

    /** 手動位置モードのまま、約0.5秒で地図を端末の向きに合わせる。合わせたあとは端末の向きに付いていかない。 */
    fun faceDevice(compassHeading: () -> Double, canvasWidth: Double, canvasHeight: Double) {
        val startHeading = state.value.takeIf { it.exploring }?.lockedHeading ?: return
        turnMap(startHeading, compassHeading, canvasWidth, canvasHeight)
    }

    /**
     * 双眼鏡が画面内なら双眼鏡、画面外なら画面中央を軸に、約0.5秒で地図を [target] の向きへ回す。
     * 回している間も端末は動くので、行き先の向きは毎回読み直す。
     */
    private fun turnMap(startHeading: Double, target: () -> Double, canvasWidth: Double, canvasHeight: Double) {
        if (!canvasHeight.isFinite() || canvasHeight <= DialGeometry.chartInsetFor(originBottomDp)) return
        northUpJob?.cancel()
        val initial = state.value
        val here = initial.location ?: return
        val observer = initial.observer ?: here
        val aroundCenter = !PanGeometry.isObserverVisible(
            MapCenter(observer.latitude, observer.longitude), MapCenter(here.latitude, here.longitude),
            startHeading, initial.rangeKm, canvasWidth, canvasHeight, originBottomDp,
        )
        val turn = HeadingTurn(startHeading, target())
        northUpJob = viewModelScope.launch {
            animateTurn { progress ->
                val heading = turn.headingAt(target(), progress)
                val next = PanGeometry.rotateViewport(
                    MapCenter(observer.latitude, observer.longitude), MapCenter(here.latitude, here.longitude),
                    startHeading, heading, initial.rangeKm, canvasHeight, aroundCenter, originBottomDp,
                )
                _state.update { it.copy(
                    location = if (next.latitude == here.latitude && next.longitude == here.longitude) here
                        else GeoPoint(next.latitude, next.longitude),
                    exploring = true,
                    lockedHeading = heading,
                ) }
            }
            fetchForViewport()
        }
    }

    /** 地図を動かす約0.5秒の間、約16ミリ秒ごとに [step] へ進み具合(0〜1)を渡す。最後は必ず 1 を渡す。 */
    private suspend inline fun animateTurn(step: (Double) -> Unit) {
        val started = System.nanoTime()
        do {
            val progress = ((System.nanoTime() - started) / 500_000_000.0).coerceAtMost(1.0)
            step(progress)
            if (progress >= 1.0) break
            delay(16)
        } while (true)
    }

    private data class ManualView(val location: GeoPoint, val heading: Double)
    // 3D で周辺の山だけを読み込んでも、2D に戻る瞬間に全国分を復元する。
    private data class MapPeaks(
        val raw: List<Mountain>,
        val mountains: List<NearbyMountain>,
        val summit: NearbyMountain?,
        val observer: GeoPoint?,
        val settings: Settings,
        val groups: List<TagGroup>?,
        val incomplete: Boolean,
    )
    private var mapPeaks: MapPeaks? = null
    private var manualBeforePanorama: ManualView? = null

    /** 3D では双眼鏡の位置を基準に山を読み込み、2D では選択した山頂を中央に置くか、手動で動かした地図を復元する。 */
    fun setPanorama(on: Boolean, canvasHeight: Double) {
        val current = state.value
        if (on == current.panorama) return
        northUpJob?.cancel()
        val restore = manualBeforePanorama
        val saved = mapPeaks?.takeIf {
            it.observer?.latitude == current.observer?.latitude && it.observer?.longitude == current.observer?.longitude &&
                it.settings.peakDataset == current.settings.peakDataset &&
                it.settings.minElevationM == current.settings.minElevationM &&
                it.settings.peakGroups == current.settings.peakGroups && it.groups == current.peakGroups
        }
        mapPeaks = if (on && current.exploring && useNationwide && loadedNationwide && !current.returning) {
            MapPeaks(peaks, current.mountains, current.summit, current.observer, current.settings, current.peakGroups, current.incomplete)
        } else null
        val restoreMap = !on && (current.viewpoint != null || restore != null)
        if (restoreMap) {
            peaks = saved?.raw.orEmpty()
            loadedNationwide = saved != null
        }
        val viewport = current.location
        val heading = current.lockedHeading
        manualBeforePanorama = if (on && current.viewpoint == null && !current.returning &&
            viewport != null && heading != null
        ) ManualView(viewport, heading) else null
        _state.update {
            val next = when {
                !on && it.viewpoint != null -> {
                    val center = PanGeometry.centeredViewport(
                        MapCenter(it.viewpoint.latitude, it.viewpoint.longitude),
                        it.lockedHeading ?: 0.0, it.rangeKm, canvasHeight, originBottomDp,
                    )
                    it.copy(panorama = false, location = GeoPoint(center.latitude, center.longitude))
                }
                !on && restore != null -> it.copy(
                    panorama = false, exploring = true, location = restore.location, lockedHeading = restore.heading,
                )
                !on -> it.copy(panorama = false)
                it.viewpoint != null -> it.copy(
                    panorama = true, returning = false,
                    location = GeoPoint(it.viewpoint.latitude, it.viewpoint.longitude),
                )
                else -> it.copy(panorama = true, exploring = false, returning = false, lockedHeading = null, location = it.gpsLocation ?: it.location)
            }
            if (restoreMap) next.copy(mountains = saved?.mountains.orEmpty(), summit = saved?.summit,
                incomplete = saved?.incomplete ?: false) else next
        }
        fetch()
    }

    fun onTransform(zoom: Float, rotationDeg: Float, previousMidpoint: PlanOffset,
        midpoint: PlanOffset, chartHeightPx: Float) {
        northUpJob?.cancel()
        val current = state.value
        if (current.panorama) return
        val heading = current.lockedHeading
        if (!current.exploring || heading == null) { onZoom(zoom); return }
        val observer = current.observer ?: return
        val viewport = current.location ?: return
        if (!rotationDeg.isFinite() || chartHeightPx <= 0) return
        val range = DialGeometry.zoomedRange(current.rangeKm, zoom)
        val nextHeading = Heading.normalize(heading - rotationDeg)
        val next = PanGeometry.transformViewport(MapCenter(observer.latitude, observer.longitude),
            MapCenter(viewport.latitude, viewport.longitude), previousMidpoint, midpoint,
            chartHeightPx / current.rangeKm, chartHeightPx / range, heading, nextHeading)
        val point = GeoPoint(next.latitude, next.longitude)
        _state.update { it.copy(location = point, rangeKm = range, lockedHeading = nextHeading) }
        fetchForViewport()
    }

    private fun fetchForViewport() {
        val here = _state.value.location ?: return
        // 読み込み中の全国分は、移動しても取り消さない。
        if (useNationwide && requestedNationwide && !loadedNationwide && fetchJob?.isActive == true) return
        if (useNationwide != requestedNationwide || movedFromFetched(here) || fetchRadiusKm() > fetchedRadiusKm) fetch()
    }

    /** 手動の広域表示だけ、先読みした範囲で移動をまとめる。 */
    private fun movedFromFetched(p: GeoPoint): Boolean {
        val center = fetchedCenter ?: return true
        val s = _state.value
        // 広域の先読み幅より短い移動でも、配信地域の境を越えたら警告を判定し直す。
        if (useNationwide && PeakData.outsideCoverage(Tile.of(center.latitude, center.longitude)) !=
            PeakData.outsideCoverage(Tile.of(p.latitude, p.longitude))) return true
        val step = if (s.exploring && !s.panorama) DialGeometry.panRefetchKm(s.rangeKm, fetchedRadiusKm) else 1.0
        return GeoMath.distanceKm(center.latitude, center.longitude, p.latitude, p.longitude) > step
    }

    /** 通信エラーの知らせを閉じる。 */
    fun dismissFetchError() = _state.update { it.copy(fetchErrorMessage = null) }

    /**
     * 通信エラーの知らせから取り直す。利用者が求めたので通信する。
     * ダウンロードに失敗したあとなら、もう答えをもらっているので、大きさを聞き直さずに同じ版を取り直す。
     */
    fun retryAfterFetchError() {
        dismissFetchError()
        failedOffer?.let(::installPeakData) ?: updatePeakData()
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        val before = _state.value.settings
        appSettings.update(transform)
        val after = appSettings.settings.value
        _state.update { it.copy(settings = after) }

        if (after.minElevationM != before.minElevationM || after.peakGroups != before.peakGroups) {
            _state.value.observer?.let { here -> _state.update { it.withPeaksAt(here) } }
        }
        // 設定画面を開いている間は、閉じたときに最後に選んだ範囲を反映する。
        if (!state.value.mapPaused && after.initialRangeKm != before.initialRangeKm) {
            _state.update { it.copy(rangeKm = after.initialRangeKm.toDouble()) }
            if (useNationwide != requestedNationwide || fetchRadiusKm() > fetchedRadiusKm) fetch()
        }
        // 自動の確認をオンにしたら、次にアプリを開くのを待たずに確かめる(前回から 30 日たっていなければ何もしない)。
        if (after.autoCheckPeakData && !before.autoCheckPeakData) autoCheckPeakData()
        if (after.peakDataset != before.peakDataset) onDatasetChanged()
    }

    /**
     * 使う山データを切り替えたら、その種類の山を読み直す。前の種類の山を選んでいた検索位置モード・検索画面はやめ、
     * 方位盤の絞り込みのグループも作り直す(種類に無いグループは、選んでいないものとして扱う)。
     */
    private fun onDatasetChanged() {
        fetchJob?.cancel()
        clearSearch()
        discardMountainList()
        mapPeaks = null
        peaks = emptyList()
        fetchedCenter = null
        val store = store()
        _state.update {
            it.copy(
                search = null, peakData = store.load(), peakDataUpdateFound = store.updateFound(), peakDataNotice = null,
                viewpoint = null, mountains = emptyList(), summit = null, peakGroups = null,
            )
        }
        refreshPeakGroups()
        fetch()
    }

    /** 設定画面を開いたとき。DB を開いたときにキャッシュが作り直されていたら、取り込み済みの記録も消えているので読み直す。 */
    fun refreshPeakData() {
        _state.update { it.copy(peakData = store().load()) }
        refreshPeakGroups()
    }

    /** 取り込み済みの山データ(使っている種類の)の出典を、端末に残した manifest から読む(通信はしない)。 */
    suspend fun peakDataCredits(): PeakDataCredits? = store().let { PeakDataCreditsReader.read(it.load(), it.archive.readManifest()) }

    /** 保存している山データから山のグループの一覧を作り直し、方位盤の絞り込みにも反映する。 */
    private fun refreshPeakGroups() {
        val dataset = dataset
        viewModelScope.launch {
            val groups = withContext(Dispatchers.Default) { app.mountainCache(dataset).peakGroups() }
            // 手動位置モードに切り替える前に、設定中の山データだけ裏で読み始める。
            if (dataset != this@DialViewModel.dataset) return@launch
            if (state.value.peakData != null) nationwideMountains()
            _state.update { s -> s.copy(peakGroups = groups).let { n -> n.observer?.let { n.withPeaksAt(it) } ?: n } }
        }
    }

    /**
     * 山データの選択画面を開く。取得済みの種類はすぐ出し、通信できればカタログで取り込める版を確かめて、
     * 取得していない種類(カタログにあるもの)と、取得済みの種類の更新を足す。データ本体は取らない。
     */
    fun openPeakDataList() {
        listJob?.cancel()
        listOffers.clear()
        val connected = _state.value.connected
        _state.update { it.copy(peakDataList = PeakDataListUiState(installedEntries(), checking = connected, offline = !connected)) }
        if (!connected) return
        listJob = viewModelScope.launch {
            for (d in PeakDataset.entries) {
                val installed = installedWithMountains(d)
                val entry = try {
                    when (val check = app.peakDataUpdater(d).check(installed)) {
                        is PeakDataUpdater.Check.UpToDate -> {
                            store(d).save(check.installed)
                            store(d).saveUpdateFound(false)
                            PeakDataEntry(d, check.installed)
                        }
                        is PeakDataUpdater.Check.Available -> {
                            listOffers[d] = check.offer
                            if (installed != null) store(d).saveUpdateFound(true)
                            PeakDataEntry(d, installed, check.offer.manifest, updateFound = installed != null)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // カタログに無い種類(配布版で stable が無いなど)と、通信の失敗。取得済みなら、そのまま使える。
                    Log.w(TAG, "山データ(${d.id})の確認に失敗\n${e.stackTraceToString()}")
                    store(d).load()?.let { PeakDataEntry(d, it, updateFound = store(d).updateFound()) }
                }
                updateListEntry(d, entry)
                if (d == dataset) _state.update { it.copy(peakData = store(d).load(), peakDataUpdateFound = store(d).updateFound()) }
            }
            _state.update { s -> s.copy(peakDataList = s.peakDataList?.copy(checking = false)) }
        }
    }

    fun closePeakDataList() {
        listJob?.cancel()
        listOffers.clear()
        _state.update { it.copy(peakDataList = null) }
    }

    /**
     * 選択画面で消した [d] の取り込める版を確かめ直す。開いたときの確認で最新だった種類は版を覚えていないので、
     * そのままでは行が消えてダウンロードし直せない。カタログは使い回すので、取り直すのは manifest だけ。
     * 選択画面を閉じているときと圏外のとき、確かめられなかったときは null。
     */
    private suspend fun recheckForList(d: PeakDataset): PeakDataOffer? {
        if (_state.value.peakDataList == null || !_state.value.connected) return null
        return try {
            (app.peakDataUpdater(d).check(null) as? PeakDataUpdater.Check.Available)?.offer?.also { listOffers[d] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "山データ(${d.id})の確認に失敗\n${e.stackTraceToString()}")
            null
        }
    }

    /**
     * [d] の取り込み済みの記録。記録があっても保存している山が 0 件なら(消去の途中でアプリが終わったときなど)、
     * まだ取得していないものとして null を返す。
     */
    private suspend fun installedWithMountains(d: PeakDataset): InstalledPeakData? =
        store(d).load()?.takeIf { app.mountainCache(d).count() > 0 }

    /** 取得済みの種類の行。 */
    private fun installedEntries(): List<PeakDataEntry> = PeakDataset.entries.mapNotNull { d ->
        store(d).load()?.let { PeakDataEntry(d, it, updateFound = store(d).updateFound()) }
    }

    /** 選択画面の [d] の行を [entry] にする。null なら行を消す。 */
    private fun updateListEntry(d: PeakDataset, entry: PeakDataEntry?) {
        _state.update { s ->
            val list = s.peakDataList ?: return@update s
            val others = list.entries.filter { it.dataset != d }
            s.copy(peakDataList = list.copy(entries = (others + listOfNotNull(entry)).sortedBy { it.dataset.ordinal }))
        }
    }

    /**
     * 選択画面で [d] を選んだ。取得済みならすぐ切り替え、まだなら大きさを見せてダウンロードするかを聞き、
     * 取り込めたら切り替える。記録があっても保存している山が 0 件なら(削除の途中でアプリが終わったときなど)、
     * 空のデータに切り替えず、まだ取得していないものとして扱う。
     */
    fun choosePeakData(d: PeakDataset) {
        viewModelScope.launch {
            if (installedWithMountains(d) != null) {
                updateSettings { it.copy(peakDataset = d) }
                return@launch
            }
            val offer = listOffers[d] ?: return@launch
            failedOffer = null
            peakDataOffer = PendingOffer(d, offer)
            _state.update { it.copy(peakDataOffer = offer.manifest, peakDataOfferFirst = d) }
        }
    }

    /** [d] の山データを消す(記録・端末に残した gz・DB の山)。使っている種類なら、方位盤は「山データ未取得」の状態になる。 */
    fun deletePeakData(d: PeakDataset) {
        if (d == dataset) fetchJob?.cancel()
        autoCheckJob?.cancel()
        viewModelScope.launch {
            // 記録を先に消す。消している途中でアプリが終わっても、記録だけが残って「最新です」となり、
            // 取り直せなくなることがないように。
            store(d).clear()
            cacheManager.clear(d)
            // 行は「未取得」にしておき、取り込める版が分かったら選べるようにする。
            updateListEntry(d, PeakDataEntry(d, null, listOffers[d]?.manifest))
            if (d == dataset) {
                discardMountainList()
                mapPeaks = null
                peaks = emptyList()
                _state.update {
                    it.copy(mountains = emptyList(), summit = null, peakData = null, peakDataNotice = null, peakDataUpdateFound = false)
                }
                refreshPeakGroups()
                fetch()
            }
            // 確かめ直しの通信は、方位盤を更新したあとで行う(通信が遅くても方位盤を待たせない)。
            if (listOffers[d] != null) return@launch
            val offer = recheckForList(d)
            // 確かめている間に取り込み直していたら、行はそのまま。
            if (store(d).load() == null) updateListEntry(d, offer?.let { PeakDataEntry(d, null, it.manifest) })
        }
    }

    /**
     * 設定で自動の確認をオンにしているとき、前回の確認から 30 日たっていれば、新しい山データがあるかを確かめる。
     * アプリが前面に出たとき、通信できるようになったとき、設定をオンにしたときに呼ぶ。
     * 確かめるだけで取り込まず、新しい版が見つかったら方位盤にラベルを出す(タップで「更新を確認」と同じ流れ)。
     * 利用者が頼んだ通信ではないので、失敗しても知らせず、次の機会に確かめ直す。
     * まだ山データを取得していないときと、取り直しが要るとき(そのラベルが出ている)は確かめない。
     */
    fun autoCheckPeakData() {
        val s = _state.value
        if (!s.settings.autoCheckPeakData || !s.connected || s.peakDataUpdating || autoCheckJob?.isActive == true) return
        // 取得済みの種類をすべて確かめる(使っていない種類の更新は、選択画面に出す)。
        val targets = PeakDataset.entries.mapNotNull { d ->
            store(d).load()?.takeIf { it.readerVersion >= PeakData.READER_VERSION }?.let { d to it }
        }
        if (targets.isEmpty()) return
        if (!PeakData.autoCheckDue(app.peakDataStores.autoCheckedAtMillis(), System.currentTimeMillis())) return
        autoCheckJob = viewModelScope.launch {
            var checked = false
            for ((d, installed) in targets) {
                try {
                    val found = when (val check = app.peakDataUpdater(d).check(installed)) {
                        is PeakDataUpdater.Check.UpToDate -> {
                            store(d).save(check.installed)
                            if (d == dataset) _state.update { it.copy(peakData = check.installed) }
                            false
                        }
                        is PeakDataUpdater.Check.Available -> true
                    }
                    store(d).saveUpdateFound(found)
                    if (d == dataset) _state.update { it.copy(peakDataUpdateFound = found) }
                    checked = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "山データ(${d.id})の自動の確認に失敗\n${e.stackTraceToString()}")
                }
            }
            // どれも確かめられなかったとき(圏外になったなど)は、次の機会に確かめ直す。
            if (checked) app.peakDataStores.saveAutoCheckedAt(System.currentTimeMillis())
        }
    }

    /**
     * 通信せず、保存済みのデータだけで今の周辺を読み直す。取得中の通信や、出ている知らせには触れない。
     */
    private fun reloadFromCache() {
        discardMountainList()
        if (state.value.search != null) openSearch()
        loadedNationwide = false
        mapPeaks = null
        fetch(background = true)
    }

    /**
     * 今の表示範囲の山を、保存済みのデータから読み込む。方位盤からは通信しない
     * (山データは初回の問い合わせか設定画面で、yamamuki-data から全国分をまとめて取得する)。
     */
    private fun fetch(background: Boolean = false) {
        if (state.value.mapPaused) {
            fetchedCenter = null
            return
        }
        val here = _state.value.location ?: return
        val radius = readRadiusKm()
        requestedNationwide = useNationwide
        fetchedCenter = here
        fetchedRadiusKm = radius
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            val checking = useNationwide && loadedNationwide
            _state.update { it.copy(loading = !background && !checking, checkingCoverage = !background && checking) }
            // 全国分の初回読み込みは地図の中心に依存しないので、スクロールの停止を待たない。
            if (!background && _state.value.exploring && (!useNationwide || checking)) delay(250)
            loadPeaks(here, radius)
            if (useNationwide && !checking && loadedNationwide) fetchForViewport()
        }
    }

    /**
     * [here] から [radius] の範囲の山を保存済みのデータから読み、方位盤に出す候補にする(通信はしない)。
     * DB からの変換と、地図の中心・双眼鏡からの距離や方位の計算は画面のスレッドから外す。
     */
    private suspend fun loadPeaks(here: GeoPoint, radius: Double) {
        val source = repository
        val before = _state.value
        val eye = before.observer ?: here
        val nationwide = useNationwide
        val ignoreMissing = PeakData.ignoresMissing(here.latitude, here.longitude)
        val box = BoundingBox.around(here.latitude, here.longitude, radius)
        // 移動で変わるのは未取得区画の有無だけ。保存データの更新時は全国分も読み直す。
        if (nationwide && loadedNationwide) {
            val missing = withContext(Dispatchers.Default) { source.isIncomplete(box, ignoreMissing) }
            _state.update { it.copy(incomplete = missing, loading = false, checkingCoverage = false) }
            return
        }
        val list = if (nationwide) nationwideMountains() else null
        val (loaded, prepared) = withContext(Dispatchers.Default) {
            // 全国一覧の読み込みや座標の計算と並行して、未取得区画を確認する。
            val coverage = if (nationwide) async { source.isIncomplete(box, ignoreMissing) } else null
            val result = if (nationwide) null else source.mountainsAround(
                here.latitude, here.longitude, radius, ignoreMissing = ignoreMissing,
            )
            val mountains = result?.mountains?.map { it.mountain } ?: checkNotNull(list).await()
            val all = if (result != null && eye.latitude == here.latitude && eye.longitude == here.longitude) result.mountains
                else mountains.map { it.seenFrom(eye.latitude, eye.longitude) }
            val missing = result?.incomplete ?: checkNotNull(coverage).await()
            mountains to before.withNearby(all).copy(incomplete = missing)
        }
        if (before.settings.peakDataset != dataset || nationwide != useNationwide || (nationwide && list !== nationwideList)) return
        peaks = loaded
        loadedNationwide = nationwide
        _state.update { current ->
            // 読み込み中に現在地や絞り込みが変わった場合だけ、最新の条件で選び直す。
            val point = current.observer ?: here
            val same = point.latitude == eye.latitude && point.longitude == eye.longitude &&
                current.settings.minElevationM == before.settings.minElevationM &&
                current.settings.peakGroups == before.settings.peakGroups && current.peakGroups == before.peakGroups
            val ready = if (same) prepared else current.withPeaksAt(point)
            current.copy(mountains = ready.mountains, summit = ready.summit, incomplete = prepared.incomplete,
                loading = false, checkingCoverage = false)
        }
    }

    /**
     * 全国の山データの最新版を確かめる。初回の問い合わせと設定画面のボタンから呼ぶ。
     * manifest だけを取り、新しい版があれば大きさを見せて、ダウンロードするかを聞く([answerPeakDataOffer])。
     * 圏外と分かっていれば通信を試さずに知らせる。失敗しても、取り込み済みのデータはそのまま残る。
     */
    fun updatePeakData() {
        failedOffer = null
        runPeakDataTask {
            // 画面の状態ではなく保存した記録を使う(キャッシュが作り直されて記録が消えていることがある)。
            val d = dataset
            val installed = installedWithMountains(d)
            when (val check = app.peakDataUpdater(d).check(installed)) {
                is PeakDataUpdater.Check.UpToDate -> {
                    store(d).save(check.installed)
                    store(d).saveUpdateFound(false)
                    _state.update {
                        it.copy(
                            peakData = check.installed,
                            peakDataNotice = app.getString(R.string.peak_data_up_to_date),
                            peakDataUpdateFound = false,
                        )
                    }
                }
                is PeakDataUpdater.Check.Available -> {
                    peakDataOffer = PendingOffer(d, check.offer)
                    _state.update { it.copy(peakDataOffer = check.offer.manifest, peakDataOfferFirst = d.takeIf { installed == null }) }
                }
            }
        }
    }

    /** 「山データをダウンロードしますか」への答え。はいなら、確認した版のデータ本体を取得して取り込む。 */
    fun answerPeakDataOffer(download: Boolean) {
        val offer = peakDataOffer ?: return
        peakDataOffer = null
        _state.update { it.copy(peakDataOffer = null, peakDataOfferFirst = null) }
        if (download) installPeakData(offer)
        finishFirstLaunch()
    }

    /**
     * 初回起動では、利用者に聞く前に山データの manifest を取り、作った日と大きさを見せてダウンロードするかを聞く
     * ([answerPeakDataOffer])。manifest は小さく、配布版では広告でも通信するので、取る前には聞かない。
     */
    private fun checkPeakDataOnFirstLaunch() {
        updatePeakData()
    }

    /**
     * 初回のダウンロードの確認を済ませたことにする。画面はこれを見て位置情報の許可を求める。確認に答えたときのほか、
     * 圏外や通信の失敗で確認を出せなかったときも呼ぶ(そのときは方位盤のボタンから取得できる)。
     */
    private fun finishFirstLaunch() {
        if (_state.value.settings.peakDataAsked) return
        updateSettings { it.copy(peakDataAsked = true) }
    }

    /**
     * 確認した版のデータ本体を取得して取り込む。取り込めなければ、「もう一度取得」で取り直せるように残す。
     * 使っていない種類(選択画面で選んだもの)なら、取り込めたらその種類に切り替える。
     */
    private fun installPeakData(pending: PendingOffer) {
        failedOffer = pending
        val d = pending.dataset
        runPeakDataTask {
            val installed = app.peakDataUpdater(d).install(pending.offer)
            failedOffer = null
            store(d).save(installed)
            store(d).saveUpdateFound(false)
            listOffers.remove(d)
            updateListEntry(d, PeakDataEntry(d, installed))
            if (d != dataset) {
                updateSettings { it.copy(peakDataset = d) }
            } else {
                _state.update { it.copy(peakData = installed, peakDataUpdateFound = false) }
                reloadFromCache()
                refreshPeakGroups()
            }
            _state.update { it.copy(peakDataNotice = app.getString(R.string.peak_data_updated)) }
        }
    }

    /** 山データの通信を、取得中の表示を出して行う。圏外なら通信せずに知らせ、失敗したら画面中央で知らせる。 */
    private fun runPeakDataTask(task: suspend () -> Unit) {
        if (_state.value.peakDataUpdating) return
        if (!_state.value.connected) {
            _state.update { it.copy(fetchErrorMessage = offlineNotice(peaks.isNotEmpty()), peakDataNotice = null) }
            finishFirstLaunch()
            return
        }
        // 自動の確認が古い記録を保存して、これから取り込む版の記録を上書きしないよう取り消す。
        autoCheckJob?.cancel()
        viewModelScope.launch {
            _state.update { it.copy(peakDataUpdating = true, peakDataNotice = null) }
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Log.w(tag, msg, tr) は UnknownHostException を含むと何も出さないので文字列にして渡す。
                Log.w(TAG, "山データの取得に失敗\n${e.stackTraceToString()}")
                _state.update { it.copy(fetchErrorMessage = errorNotice(e, peaks.isNotEmpty())) }
            } finally {
                _state.update { it.copy(peakDataUpdating = false) }
                // 初回の確認を出せないまま終わったとき(失敗したときなど)は、待たせずに位置情報の許可へ進む。
                if (peakDataOffer == null) finishFirstLaunch()
            }
        }
    }

    private fun readRadiusKm(): Double {
        val s = _state.value
        return fetchRadiusKm() + if (s.exploring && !s.panorama) DialGeometry.panMarginKm(s.rangeKm) else 0.0
    }

    /** 山を読み込む半径。眺望では「眺望の距離」まで、方位盤では表示範囲に応じて。 */
    private fun fetchRadiusKm(): Double =
        if (_state.value.panorama) _state.value.settings.panoramaDistanceKm.toDouble() else DialGeometry.fetchRadiusKm(_state.value.rangeKm)

    /** [p] から見た山の一覧と、山頂にいるならその山を入れた状態。 */
    private fun DialUiState.withPeaksAt(p: GeoPoint): DialUiState =
        if (mapPaused) this else withNearby(peaks.map { it.seenFrom(p.latitude, p.longitude) })

    private fun DialUiState.withNearby(all: List<NearbyMountain>): DialUiState {
        val summit = summitAt(all)
        val minElevation = settings.minElevationM
        val groups = TagGroups.effective(settings.peakGroups, peakGroups)
        return copy(
            mountains = all.filter {
                it.mountain.id != summit?.mountain?.id &&
                    it.mountain.meetsMinElevation(minElevation) &&
                    it.mountain.inTagGroups(groups)
            },
            summit = summit,
        )
    }

    /** 通信エラーの知らせの文言。端末がつながっていないのか、サーバー側の問題かで案内を変える。 */
    private fun errorNotice(error: Throwable, hasCache: Boolean): String {
        if (isOffline(error)) return offlineNotice(hasCache)
        if (error is PeakDataException) {
            return withCacheNote(app.getString(R.string.peak_data_error_invalid, error.message.orEmpty()), hasCache)
        }
        return withCacheNote(app.getString(R.string.peak_data_error_no_response), hasCache)
    }

    private fun offlineNotice(hasCache: Boolean): String =
        withCacheNote(app.getString(R.string.peak_data_error_offline), hasCache)

    private fun withCacheNote(cause: String, hasCache: Boolean): String =
        if (hasCache) app.getString(R.string.peak_data_error_with_cache, cause) else cause

    private companion object {
        /** 端末が通信できない状態で失敗したか。HTTP クライアントが包んだ例外も、原因をたどって見る。 */
        fun isOffline(error: Throwable): Boolean = when (error) {
            is UnknownHostException, is ConnectException, is NoRouteToHostException -> true
            else -> error.cause?.let(::isOffline) ?: false
        }

        /** 確認した、まだ取り込んでいない [dataset] の版。 */
        class PendingOffer(val dataset: PeakDataset, val offer: PeakDataOffer)

        const val TAG = "DialViewModel"
    }
}
