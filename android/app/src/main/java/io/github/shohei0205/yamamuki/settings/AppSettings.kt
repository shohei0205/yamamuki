// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import io.github.shohei0205.yamamuki.Features
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.data.PeakDataStore
import io.github.shohei0205.yamamuki.core.DialGeometry
import io.github.shohei0205.yamamuki.core.PeakDataset
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceSelection
import io.github.shohei0205.yamamuki.core.SurfaceType
import io.github.shohei0205.yamamuki.core.SurfaceTypes
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.TimeOfDay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 設定画面で変えられる値。 */
data class Settings(
    /** この標高(m)以上の山だけ方位盤に出す。0 なら絞り込まない。 */
    val minElevationM: Int = 0,
    /** 方位盤を表示している間は画面を消さない。 */
    val keepScreenOn: Boolean = false,
    /** 眺望を描く最も遠い距離(km、[TerrainPanorama.DISTANCE_CHOICES_KM] のどれか)。短いほど早く作れる。 */
    val panoramaDistanceKm: Int = TerrainPanorama.DEFAULT_DISTANCE_KM,
    /** 眺望の空と山肌の色を、どの時間帯に合わせるか。 */
    val panoramaTime: PanoramaTime = PanoramaTime.AUTO,
    val panoramaGpu: Boolean = true,
    val panoramaPerspective: Boolean = true,
    /** 方位盤の 1 画面に出す山名の上限。山名を出さない山はアイコンだけで描く。 */
    val maxPeaks: Int = 15,
    /** 方位盤の文字の大きさ(標準 = 1.0 に対する倍率)。 */
    val textScale: Float = 1.0f,
    /** 方位盤に引く補助線の種類。 */
    val gridStyle: GridStyle = GridStyle.RINGS,
    /** 方位盤の現在地の描き方。 */
    val observerStyle: ObserverStyle = ObserverStyle.ICON,
    /** 手動位置モードで、二本指の拡大・縮小と回転を同時にするか、別々にするか。 */
    val pinchMode: PinchMode = PinchMode.TOGETHER,
    /** 起動時の表示範囲(現在地から画面上端までの距離)。 */
    val initialRangeKm: Int = DialGeometry.DEFAULT_RANGE_KM.toInt(),
    /** 現在地と方位をどのくらいこまめに測るか。こまめなほど電池を使う。 */
    val sensorPrecision: SensorPrecision = SensorPrecision.STANDARD,
    /**
     * 初回起動時の山データのダウンロードの確認を済ませた(答えたか、圏外などで出せなかった)。済ませるまでは
     * 位置情報の許可を求めない(ダイアログを重ねない)。
     * ほかの設定と違い、自動バックアップに入れない([AppSettings])。入れ直したときは山データも戻らないので、もう一度聞く。
     */
    val peakDataAsked: Boolean = false,
    /** 方位盤に出す山のグループ(地点のタグ)。どれかを持つ山だけを出す。空なら絞り込まない。 */
    val peakGroups: Set<String> = emptySet(),
    /** アプリを開いたときに、新しい山データがあるかを自動で確かめる(30 日に 1 回、取り込みはしない)。 */
    val autoCheckPeakData: Boolean = false,
    /** 方位盤・検索・出典に使う山データの種類。設定の「山データ」で選ぶ。 */
    val peakDataset: PeakDataset = PeakDataset.DEFAULT,
    /**
     * オフラインの地表データを使う(森林と水域を描き、眺望も出せる)。地表データを取得していないあいだは描かない。
     * 地表の選択は [surfaceSelection] と [withSurfaceSelection] でまとめて読み書きする。
     */
    val showSurface: Boolean = false,
    /** 森林と水域に、地形の起伏の陰影を重ねる。 */
    val showHillshade: Boolean = false,
    /**
     * 方位盤の背景に使う地表データの種類。地表データのタイプ([surfaceType])を選んでいるときは、そのタイプが今使っている種類。
     * 開発用のアプリで種類を直接選んだときは、その種類。
     */
    val surfaceDataset: SurfaceDataset = SurfaceDataset.entries.first(),
    /** 地表データの選択画面で選んだタイプ(「低精細」「標準」)。開発用のアプリで種類を直接選んだときは null。 */
    val surfaceType: SurfaceType? = null,
    /**
     * 方位盤の背景と眺望の地面に、地表データの代わりに使う通信して取る地図。null なら地表データ([surfaceDataset])を使う。
     * [showSurface] がオフでも、方位盤の背景には描く(眺望には地形データが要るので、オンのときだけ)。
     */
    val onlineSurface: OnlineSurface? = null,
    /** [onlineSurface] のタイルを、Wi-Fi(か有線)で通信しているときだけ取る。モバイル通信では取らない。 */
    val onlineSurfaceWifiOnly: Boolean = false,
    /**
     * 地表データのタイプ([surfaceType])を選んでいるときに、方位盤の代わりに、そのタイプの地形データ(カタログの terrain の
     * 役割)で眺望(3D)を出す。地形データを取得していないあいだは出さない(試作)。
     */
    val showPanorama: Boolean = false,
) {
    /** 正距円筒表示の間も、透視投影に戻したときの GPU 描画の選択は残す。 */
    val usePanoramaGpu: Boolean get() = panoramaPerspective && panoramaGpu

    /** 地表の選択(表示する地表と、使うオフラインデータ)。 */
    val surfaceSelection: SurfaceSelection get() = SurfaceSelection(showSurface, surfaceType, surfaceDataset, onlineSurface)

    fun withSurfaceSelection(next: SurfaceSelection): Settings =
        copy(showSurface = next.offline, surfaceType = next.type, surfaceDataset = next.dataset, onlineSurface = next.online)

    companion object {
        val TEXT_SCALES = listOf(0.85f, 1.0f, 1.2f, 1.4f)
        val INITIAL_RANGES_KM = listOf(5, 10, 15, 20, 30, 50)
        val MAX_PEAKS_RANGE = 5..30
    }
}

/**
 * 現在地と方位を測る頻度の段階。設定画面のスライダーで左(省電力)から右(高精度)へ並ぶ。
 * [locationIntervalMs] は位置の更新を頼む間隔、[headingPeriodMs] は方位センサーの値を受け取る間隔。
 */
enum class SensorPrecision(@StringRes val label: Int, val locationIntervalMs: Long, val headingPeriodMs: Int) {
    SAVER(R.string.settings_sensor_precision_saver, 30_000L, 100),
    STANDARD(R.string.settings_sensor_precision_standard, 10_000L, 60),
    PRECISE(R.string.settings_sensor_precision_precise, 5_000L, 20),
}

/** 方位盤に引く補助線の種類。設定画面ではこの順に並ぶ。 */
enum class GridStyle(@StringRes val label: Int) {
    /** 距離の円(同心円)と距離の数字。 */
    RINGS(R.string.settings_grid_style_rings),
    /** 同心円に、45° ごとの方位線と、端末を向けている方向の線を足す。 */
    BEARING_LINES(R.string.settings_grid_style_bearing_lines),
    /** 同心円の内側に 10° ごとの刻みを入れる。 */
    RING_TICKS(R.string.settings_grid_style_ring_ticks),
    /** 補助線を引かない(距離の帯の色分けだけ残す)。 */
    NONE(R.string.settings_grid_style_none),
}

/** 方位盤の現在地の描き方。設定画面ではこの順に並ぶ。 */
enum class ObserverStyle(@StringRes val label: Int) {
    /** 双眼鏡(山頂にいるときは山頂アイコン)を白い丸の上に描く。 */
    ICON(R.string.settings_observer_style_icon),
    /** アプリアイコンと同じ、白い丸に濃い点の小さな印。近くの山の山名と重なりにくい。 */
    POINT(R.string.settings_observer_style_point),
}

/** 眺望の見た目の時間帯。設定画面ではこの順に並ぶ。[time] は決まった時間帯で、日本時間の今の時間帯に合わせるなら null。 */
enum class PanoramaTime(@StringRes val label: Int, private val time: TimeOfDay?) {
    AUTO(R.string.settings_panorama_time_auto, null),
    MORNING(R.string.settings_panorama_time_morning, TimeOfDay.MORNING),
    DAY(R.string.settings_panorama_time_day, TimeOfDay.DAY),
    EVENING(R.string.settings_panorama_time_evening, TimeOfDay.EVENING),
    NIGHT(R.string.settings_panorama_time_night, TimeOfDay.NIGHT);

    /** 今の時間帯が [now] のときに使う時間帯。 */
    fun at(now: TimeOfDay): TimeOfDay = time ?: now
}

/** 手動位置モードでの、二本指の拡大・縮小と回転のしかた。設定画面ではこの順に並ぶ。 */
enum class PinchMode(@StringRes val label: Int) {
    /** 拡大・縮小と回転を同時にする。 */
    TOGETHER(R.string.settings_pinch_mode_together),
    /** 拡大・縮小を始めたら、二本指を置き直すまで地図を回さない。回転を始めたときは、拡大・縮小もできる(core の PinchLock)。 */
    SEPARATE(R.string.settings_pinch_mode_separate),
}

/**
 * [Settings] を端末内(SharedPreferences)に保存する。
 * [Settings.peakDataAsked] だけは、自動バックアップに入れない first_launch に置く。settings と一緒に戻ると、入れ直したあと
 * 山データが無いのに初回の確認を出さず、位置情報の許可だけを求めてしまうため(山データの記録はバックアップに入れていない)。
 */
class AppSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val firstLaunchPrefs = context.getSharedPreferences(FIRST_LAUNCH_PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit()
            .putInt(KEY_MIN_ELEVATION, next.minElevationM)
            .putBoolean(KEY_KEEP_SCREEN_ON, next.keepScreenOn)
            .putInt(KEY_PANORAMA_DISTANCE, next.panoramaDistanceKm)
            .putString(KEY_PANORAMA_TIME, next.panoramaTime.name)
            .apply {
                if (Features.PANORAMA_RENDER_SWITCHES) {
                    putBoolean(KEY_PANORAMA_GPU, next.panoramaGpu)
                    putBoolean(KEY_PANORAMA_PERSPECTIVE, next.panoramaPerspective)
                }
            }
            .putInt(KEY_MAX_PEAKS, next.maxPeaks)
            .putFloat(KEY_TEXT_SCALE, next.textScale)
            .putString(KEY_GRID_STYLE, next.gridStyle.name)
            .putString(KEY_OBSERVER_STYLE, next.observerStyle.name)
            .putString(KEY_PINCH_MODE, next.pinchMode.name)
            .putInt(KEY_INITIAL_RANGE, next.initialRangeKm)
            .putInt(KEY_SENSOR_PRECISION, next.sensorPrecision.ordinal)
            .putStringSet(KEY_PEAK_GROUPS, next.peakGroups)
            .putBoolean(KEY_AUTO_CHECK_PEAK_DATA, next.autoCheckPeakData)
            .putString(KEY_PEAK_DATASET, next.peakDataset.id)
            .putBoolean(KEY_SHOW_SURFACE, next.showSurface)
            .putBoolean(KEY_SHOW_HILLSHADE, next.showHillshade)
            .putString(KEY_SURFACE_DATASET, next.surfaceDataset.id)
            .putString(KEY_SURFACE_TYPE, next.surfaceType?.id.orEmpty())
            .putString(KEY_ONLINE_SURFACE, next.onlineSurface?.id)
            .putBoolean(KEY_ONLINE_SURFACE_SEPARATE, true)
            .putBoolean(KEY_ONLINE_SURFACE_WIFI_ONLY, next.onlineSurfaceWifiOnly)
            .putBoolean(KEY_SHOW_PANORAMA, next.showPanorama)
            .apply()
        firstLaunchPrefs.edit().putBoolean(KEY_PEAK_DATA_ASKED, next.peakDataAsked).apply()
    }

    /**
     * 0.10.0 までは settings に置いていた。first_launch にまだ無ければ、settings の値を移す。ただし、バックアップから戻った値と
     * 見分けるため、バックアップから戻らないもの(取り込み済みの山データの記録か、位置情報の許可)があるときだけ引き継ぐ。
     */
    private fun loadPeakDataAsked(): Boolean {
        if (firstLaunchPrefs.contains(KEY_PEAK_DATA_ASKED)) return firstLaunchPrefs.getBoolean(KEY_PEAK_DATA_ASKED, false)
        val asked = prefs.getBoolean(KEY_PEAK_DATA_ASKED, false) && usedOnThisDevice()
        firstLaunchPrefs.edit().putBoolean(KEY_PEAK_DATA_ASKED, asked).apply()
        prefs.edit().remove(KEY_PEAK_DATA_ASKED).apply()
        return asked
    }

    /**
     * 選んでいる地表データのタイプ。1.0.0 までは種類(z9・z10)を直接選んでいたので、タイプの記録がまだ無ければ、
     * 選んでいた種類に当たるタイプ(z9 は「低精細」、z10 は「標準」)にする。
     */
    private fun loadSurfaceType(): SurfaceType? {
        if (prefs.contains(KEY_SURFACE_TYPE)) return SurfaceType.of(prefs.getString(KEY_SURFACE_TYPE, null))
        val dataset = SurfaceDataset.of(prefs.getString(KEY_SURFACE_DATASET, null)) ?: return null
        return SurfaceTypes.LEGACY.entries.firstOrNull { it.value == dataset }?.key
    }

    /**
     * 選んでいる通信して取る地図。知らない種類なら null。オフラインデータと別々に選べるようになるまでは、「表示しない」を選んでも
     * 前の地図の記録が残っていたので、そのまま読むと急に地図が出る。別々に選んだ記録が無ければ、表示していたときだけ引き継ぐ。
     */
    private fun loadOnlineSurface(): OnlineSurface? {
        val separate = prefs.getBoolean(KEY_ONLINE_SURFACE_SEPARATE, false)
        if (!separate && !prefs.getBoolean(KEY_SHOW_SURFACE, false)) return null
        return OnlineSurface.of(prefs.getString(KEY_ONLINE_SURFACE, null))
    }

    /** この端末で使っていた跡がある(山データを取り込んだか、位置情報の許可に答えて許した)。 */
    private fun usedOnThisDevice(): Boolean =
        PeakDataset.entries.any { PeakDataStore(context, it).load() != null } ||
            LOCATION_PERMISSIONS.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    private fun load(): Settings {
        val d = Settings()
        return Settings(
            minElevationM = prefs.getInt(KEY_MIN_ELEVATION, d.minElevationM),
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, d.keepScreenOn),
            panoramaDistanceKm = prefs.getInt(KEY_PANORAMA_DISTANCE, d.panoramaDistanceKm)
                .takeIf { it in TerrainPanorama.DISTANCE_CHOICES_KM } ?: d.panoramaDistanceKm,
            panoramaPerspective = !Features.PANORAMA_RENDER_SWITCHES ||
                prefs.getBoolean(KEY_PANORAMA_PERSPECTIVE, d.panoramaPerspective),
            panoramaGpu = !Features.PANORAMA_RENDER_SWITCHES || prefs.getBoolean(KEY_PANORAMA_GPU, d.panoramaGpu),
            panoramaTime = PanoramaTime.entries.firstOrNull { it.name == prefs.getString(KEY_PANORAMA_TIME, null) } ?: d.panoramaTime,
            // 以前は山の数(10〜100)だった。山名の数に変えたので、今の範囲に収める。
            maxPeaks = prefs.getInt(KEY_MAX_PEAKS, d.maxPeaks).coerceIn(Settings.MAX_PEAKS_RANGE),
            textScale = prefs.getFloat(KEY_TEXT_SCALE, d.textScale),
            gridStyle = GridStyle.entries.firstOrNull { it.name == prefs.getString(KEY_GRID_STYLE, null) } ?: d.gridStyle,
            observerStyle = ObserverStyle.entries.firstOrNull { it.name == prefs.getString(KEY_OBSERVER_STYLE, null) }
                ?: d.observerStyle,
            pinchMode = PinchMode.entries.firstOrNull { it.name == prefs.getString(KEY_PINCH_MODE, null) } ?: d.pinchMode,
            initialRangeKm = prefs.getInt(KEY_INITIAL_RANGE, d.initialRangeKm),
            sensorPrecision = SensorPrecision.entries.getOrNull(prefs.getInt(KEY_SENSOR_PRECISION, -1))
                ?: d.sensorPrecision,
            peakDataAsked = loadPeakDataAsked(),
            // getStringSet が返す集合は書き換えてはいけないので写す。
            peakGroups = prefs.getStringSet(KEY_PEAK_GROUPS, null)?.toSet() ?: d.peakGroups,
            autoCheckPeakData = prefs.getBoolean(KEY_AUTO_CHECK_PEAK_DATA, d.autoCheckPeakData),
            // 知らない種類(新しい版のアプリで選んだもの)なら、既定に戻す。
            peakDataset = PeakDataset.of(prefs.getString(KEY_PEAK_DATASET, null)) ?: d.peakDataset,
            showSurface = prefs.getBoolean(KEY_SHOW_SURFACE, d.showSurface),
            showHillshade = prefs.getBoolean(KEY_SHOW_HILLSHADE, d.showHillshade),
            surfaceDataset = SurfaceDataset.of(prefs.getString(KEY_SURFACE_DATASET, null)) ?: d.surfaceDataset,
            surfaceType = loadSurfaceType(),
            onlineSurface = loadOnlineSurface(),
            onlineSurfaceWifiOnly = prefs.getBoolean(KEY_ONLINE_SURFACE_WIFI_ONLY, d.onlineSurfaceWifiOnly),
            showPanorama = prefs.getBoolean(KEY_SHOW_PANORAMA, d.showPanorama),
        )
    }

    companion object {
        /** 自動バックアップに入れる設定。 */
        const val PREFS_NAME = "settings"
        /** 自動バックアップに入れない、初回起動の確認を済ませたかの記録。方位盤の、正確な位置で端末の設定を開くかの記録も置く。 */
        const val FIRST_LAUNCH_PREFS_NAME = "first_launch"
        private val LOCATION_PERMISSIONS = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        private const val KEY_MIN_ELEVATION = "min_elevation_m"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_PANORAMA_DISTANCE = "panorama_distance_km"
        private const val KEY_PANORAMA_PERSPECTIVE = "panorama_perspective"
        private const val KEY_PANORAMA_GPU = "panorama_gpu"
        private const val KEY_PANORAMA_TIME = "panorama_time"
        private const val KEY_MAX_PEAKS = "max_peaks"
        private const val KEY_TEXT_SCALE = "text_scale"
        private const val KEY_GRID_STYLE = "grid_style"
        private const val KEY_OBSERVER_STYLE = "observer_style"
        private const val KEY_PINCH_MODE = "pinch_mode"
        private const val KEY_INITIAL_RANGE = "initial_range_km"
        private const val KEY_SENSOR_PRECISION = "sensor_precision"
        private const val KEY_PEAK_DATA_ASKED = "peak_data_asked"
        private const val KEY_PEAK_GROUPS = "peak_groups"
        private const val KEY_AUTO_CHECK_PEAK_DATA = "auto_check_peak_data"
        private const val KEY_PEAK_DATASET = "peak_dataset"
        private const val KEY_SHOW_SURFACE = "show_surface"
        private const val KEY_SHOW_HILLSHADE = "show_hillshade"
        private const val KEY_SURFACE_DATASET = "surface_dataset"
        private const val KEY_SURFACE_TYPE = "surface_type"
        private const val KEY_ONLINE_SURFACE = "online_surface"
        private const val KEY_ONLINE_SURFACE_SEPARATE = "online_surface_separate"
        private const val KEY_ONLINE_SURFACE_WIFI_ONLY = "online_surface_wifi_only"
        private const val KEY_SHOW_PANORAMA = "show_panorama"
    }
}
