// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders

/**
 * 地表データのタイプ(カタログの surfaceTypes のキー)。配布用のアプリは、地表データをこのタイプで選ばせる。
 * タイプがどの種類([SurfaceDataset])を指すかはカタログで決まるので、アプリを更新しなくても、指す先を新しいデータに
 * 切り替えられる。並びは選択画面の並び。
 */
enum class SurfaceType(val id: String) {
    /** 低精細。今は ESA WorldCover のズーム 9 まで(esa-worldcover-z9)。 */
    LOW("low"),

    /** 標準。今は ESA WorldCover のズーム 10 まで(esa-worldcover-z10)。 */
    STANDARD("standard"),
    ;

    companion object {
        /** [id] のタイプ。知らない ID なら null。 */
        fun of(id: String?): SurfaceType? = entries.firstOrNull { it.id == id }
    }
}

/**
 * タイプの更新を確かめた結果。タイプが今使っている種類([current])と、カタログでタイプが指す種類([target])を比べる。
 * 指す先が同じなら、その種類に新しい版があるか。違えば、指す先の種類に切り替える。
 */
data class SurfaceTypeCheck(
    /** タイプが今使っている種類。まだ取得していなければ null。 */
    val current: SurfaceDataset?,
    /** [current] の取得済みの版。 */
    val installed: InstalledSurfaceData?,
    /** カタログでタイプが指す種類。カタログにタイプが無ければ null(取得済みの版はそのまま使える)。 */
    val target: SurfaceDataset?,
    /** [target] を取り込める版。ダウンロードが要る。 */
    val offer: SurfaceDataOffer?,
    /** [target] を取得済みで、最新だった。確かめた結果を記録に残す(manifest の目印を書き直す)のに使う。 */
    val targetInstalled: InstalledSurfaceData?,
) {
    /** 取得済みのタイプに、ダウンロードの要る新しいデータがある(同じ種類の新しい版か、別の種類への切り替え)。 */
    val updateFound: Boolean get() = installed != null && offer != null

    /** 指す先の種類を取得済みで最新なので、ダウンロードせずにタイプをその種類に切り替えられる。 */
    val switchable: Boolean get() = target != null && target != current && targetInstalled != null && offer == null
}

/** タイプの地表か地形の、これからダウンロードする版。[terrain] なら眺望(3D)に使う地形。 */
data class SurfaceDownload(val dataset: SurfaceDataset, val offer: SurfaceDataOffer, val terrain: Boolean = false)

/** 地表と地形を 1 組として見せるときの、大きさの合計とリリース日(新しい方)。 */
data class SurfaceSetSummary(
    val sizeBytes: Long,
    /** 「2026/10/07」の形。どの版からも読めなければ null。 */
    val releaseDate: String?,
    /** 試験版のデータを含む。 */
    val experimental: Boolean,
) {
    companion object {
        /** 取得済みの版をまとめる。1 つも無ければ null。 */
        fun ofInstalled(parts: List<InstalledSurfaceData>): SurfaceSetSummary? =
            of(parts.map { SurfaceSetSummary(it.sizeBytes, it.releaseDate, it.experimental) })

        /** ダウンロードする版をまとめる。1 つも無ければ null。 */
        fun ofDownloads(parts: List<SurfaceDownload>): SurfaceSetSummary? =
            of(parts.map { it.offer.manifest }.map { SurfaceSetSummary(it.sizeBytes, it.releaseDate, it.experimental) })

        private fun of(parts: List<SurfaceSetSummary>): SurfaceSetSummary? = if (parts.isEmpty()) {
            null
        } else {
            // 日付は「年/月/日」で桁がそろっているので、文字列のまま比べられる。
            SurfaceSetSummary(parts.sumOf { it.sizeBytes }, parts.mapNotNull { it.releaseDate }.maxOrNull(), parts.any { it.experimental })
        }
    }
}

object SurfaceTypes {
    /** カタログの最上位の、地表データのタイプの項目。 */
    const val CATALOG_KEY = "surfaceTypes"

    /** タイプの中の、方位盤の背景に使う地表データの役割。 */
    const val ROLE_SURFACE = "surface"

    /** タイプの中の、眺望(3D)に使う地形データの役割。 */
    const val ROLE_TERRAIN = "terrain"

    /** 役割 [role] が指すデータの中身。知らない役割なら null。 */
    fun kindOf(role: String): SurfaceKind? = when (role) {
        ROLE_SURFACE -> SurfaceKind.SURFACE
        ROLE_TERRAIN -> SurfaceKind.TERRAIN
        else -> null
    }

    /**
     * 1.0.0 で「低精細」「標準」として選べた種類。1.0.0 から上げたときに、取得済みのデータをタイプに移すのに使う。
     * 通信せずに移すので、カタログは読まない。
     */
    val LEGACY: Map<SurfaceType, SurfaceDataset> = mapOf(
        SurfaceType.LOW to SurfaceDataset.ESA_WORLDCOVER_Z9,
        SurfaceType.STANDARD to SurfaceDataset.ESA_WORLDCOVER_Z10,
    )

    /**
     * カタログ([body])の surfaceTypes を読み、タイプごとに役割 [role] に使う種類を返す。既定は方位盤の背景(surface)、
     * 眺望に使う地形は [ROLE_TERRAIN]。[useDev] なら dev を(無ければ stable を)読む。カタログに無いタイプ、
     * 知らないタイプ・役割、形の違う値、役割と中身の合わない種類(地形の役割に地表の種類など)は読み飛ばす。
     * カタログそのものを読めないときは [SurfaceDataException] を投げる。
     */
    fun parse(body: String, useDev: Boolean, role: String = ROLE_SURFACE): Map<SurfaceType, SurfaceDataset> {
        val kind = kindOf(role) ?: return emptyMap()
        val root = try {
            PeakData.catalogRoot(body)
        } catch (e: PeakDataException) {
            throw SurfaceDataException(e.message ?: "カタログを読めません", e)
        }
        val types = root[CATALOG_KEY] as? Map<*, *> ?: return emptyMap()
        return SurfaceType.entries.mapNotNull { type ->
            val channels = types[type.id] as? Map<*, *> ?: return@mapNotNull null
            val roles = (if (useDev) channels["dev"] as? Map<*, *> else null) ?: channels["stable"] as? Map<*, *>
            // アプリが名前を知らない種類は、役割から中身を決める。
            val dataset = SurfaceDataset.of(roles?.get(role) as? String, kind)?.takeIf { it.kind == kind } ?: return@mapNotNull null
            type to dataset
        }.toMap()
    }

    /**
     * タイプの更新を確かめる。[target] はカタログでタイプが指す種類、[current] はタイプが今使っている種類。
     * [load] は種類ごとの取得済みの版、[check] はその種類の新しい版の確認([SurfaceDataUpdater.check])。
     * データ本体は取らない。
     */
    suspend fun check(
        target: SurfaceDataset?,
        current: SurfaceDataset?,
        load: (SurfaceDataset) -> InstalledSurfaceData?,
        check: suspend (SurfaceDataset, InstalledSurfaceData?) -> SurfaceDataUpdater.Check,
    ): SurfaceTypeCheck {
        val installed = current?.let(load)
        if (target == null) return SurfaceTypeCheck(current, installed, null, null, null)
        return when (val result = check(target, load(target))) {
            is SurfaceDataUpdater.Check.UpToDate -> SurfaceTypeCheck(current, installed, target, null, result.installed)
            is SurfaceDataUpdater.Check.Available -> SurfaceTypeCheck(current, installed, target, result.offer, null)
            // カタログに指す先の種類が無い(カタログの確認で防いでいる)。今のまま使う。
            SurfaceDataUpdater.Check.Unavailable -> SurfaceTypeCheck(current, installed, null, null, null)
        }
    }

    /**
     * タイプを最新にするのにダウンロードする版。地表([surface])と地形([terrain])のうち、まだ取り込んでいないものを
     * 1 組にする(地表が先)。地表を取得しておらず([surfaceInstalled] が false)、地表の版も分からないときは、地形だけを
     * 取っても使えないので空にする。
     */
    fun downloads(surfaceInstalled: Boolean, surface: SurfaceDownload?, terrain: SurfaceDownload?): List<SurfaceDownload> =
        if (surface == null && !surfaceInstalled) emptyList() else listOfNotNull(surface, terrain)

    /** 続けてダウンロードするデータ([sizes] バイトずつ)の、[index] 番目が [progress](0〜1)まで進んだときの全体の進み具合。 */
    fun overallProgress(sizes: List<Long>, index: Int, progress: Float): Float {
        val total = sizes.sum()
        if (total <= 0) return 0f
        return ((sizes.take(index).sum() + sizes[index] * progress.toDouble()) / total).toFloat().coerceIn(0f, 1f)
    }

    /**
     * 差し替えや削除のあとに消してよい種類。[candidates] のうち、どのタイプにも使われず([inUse] に無い)、
     * 取得済みのもの。開発用のアプリで種類を直接選んで表示しているものは、[inUse] に入れて渡す。
     */
    fun unused(candidates: Collection<SurfaceDataset>, inUse: Collection<SurfaceDataset>): List<SurfaceDataset> =
        candidates.distinct().filter { it !in inUse }
}

/**
 * yamamuki のカタログ(catalog.json)から、地表データのタイプが指す種類を読む。
 * 山データ・地表データの取得元と同じカタログを使い回す([catalogCache])。
 */
class CatalogSurfaceTypesSource(
    private val httpClient: HttpClient,
    private val useDev: Boolean,
    private val catalogUrl: String = PeakData.CATALOG_URL,
    private val userAgent: String = "yamamuki-android",
    private val catalogCache: PeakCatalogCache? = null,
) {
    /** タイプごとに役割 [role] に使う種類(既定は方位盤の背景)。通信できなければ例外を投げる。 */
    suspend fun fetch(role: String = SurfaceTypes.ROLE_SURFACE): Map<SurfaceType, SurfaceDataset> {
        val body = catalogCache?.get(catalogUrl) { get() } ?: get()
        return SurfaceTypes.parse(body, useDev, role)
    }

    private suspend fun get(): String = try {
        httpClient.get(catalogUrl) { header(HttpHeaders.UserAgent, userAgent) }.requireSuccess(catalogUrl).bodyAsText()
    } catch (e: PeakDataException) {
        throw SurfaceDataException(e.message ?: "サーバーがエラーを返しました", e)
    }
}
