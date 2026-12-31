// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 広域表示で半透明の山が重ならないようにする。画面上の位置は dp で渡す。
 * 先に置いた山の位置を区画ごとに覚え、境界をまたいでも同じ間隔を保つ。
 */
class PeakIconSpacing private constructor(private val width: Double, private val height: Double, private val scale: Double) {
    private val dx = 22.0 * scale
    private val dy = 16.0 * scale
    // 底辺の中点が画面外でも一部が見えるアイコンのために、左右と下に余白を取る。
    private val padding = 32.0
    private val columns = ((width + 2 * padding) / dx).toInt() + 3
    private val points = arrayOfNulls<PlanOffset>(columns * (((height + padding) / dy).toInt() + 3))

    /** 画面内の山を優先順に渡す。同じ区画には最大 1 山しか入らない。 */
    fun place(x: Double, y: Double): Boolean {
        val index = ((y / dy).toInt() + 1) * columns + ((x + padding) / dx).toInt() + 1
        for (row in -1..1) for (col in -1..1) {
            val p = points[index + row * columns + col] ?: continue
            if (abs(p.x - x) < dx && abs(p.y - y) < dy) return false
        }
        points[index] = PlanOffset(x, y)
        return true
    }

    private var center: PlanOffset? = null
    private var forward = PlanOffset(0.0, 1.0)

    // 画面の中央を基準に北が上の座標へ戻し、間引きの縦横の間隔が地図と一緒に回るようにする。
    private fun point(x: Double, y: Double): PlanOffset {
        val c = center ?: return PlanOffset(x, y)
        val p = PlanOffset(x - c.x, y - c.y).rotatedTo(forward)
        return PlanOffset(p.x + width / 2, p.y + height / 2)
    }

    private val labels = ArrayList<PlanOffset>()
    private val candidates = LinkedHashMap<String, PlanOffset>()

    fun reserve(x: Double, y: Double) {
        val p = point(x, y)
        labels.add(p)
        place(p.x, p.y)
    }

    fun offer(id: String, x: Double, y: Double) {
        val p = point(x, y)
        if (place(p.x, p.y)) candidates[id] = p
    }

    /** 山名から離れた場所を先に埋め、空きがあれば山の多い場所にも追加する。 */
    fun select(limit: Int, previous: Set<String>): Set<String> {
        if (candidates.size <= limit) return candidates.keys.toSet()
        val chosen = LinkedHashSet<String>()
        for (factor in listOf(6.0, 3.0, 1.5, 1.0)) {
            val grid = PeakIconSpacing(width, height, scale * factor)
            for (p in labels) grid.place(p.x, p.y)
            for (id in chosen) {
                val p = candidates.getValue(id)
                grid.place(p.x, p.y)
            }
            // 同じ間隔で置けるなら、スクロール前から見えている山を残す。
            for (keep in listOf(true, false)) for ((id, p) in candidates) {
                if ((id in previous) != keep || id in chosen) continue
                if (grid.place(p.x, p.y)) chosen.add(id)
                if (chosen.size >= limit) return chosen
            }
        }
        return chosen
    }

    companion object {
        /** 山名のないアイコンだけを数える。縮小中に一斉に消えないよう、上限を区間ごとに少しずつ下げる。 */
        fun iconLimit(rangeKm: Double): Int = when {
            rangeKm <= 40 -> Int.MAX_VALUE
            rangeKm <= 80 -> (150 + (80 - rangeKm) * 150 / 40).roundToInt()
            rangeKm <= 160 -> (80 + (160 - rangeKm) * 70 / 80).roundToInt()
            else -> (40 + (320 - rangeKm).coerceAtLeast(0.0) * 40 / 160).roundToInt()
        }

        fun forMap(rangeKm: Double, width: Double, height: Double, forward: PlanOffset): PeakIconSpacing? {
            // どの角度でも画面端のアイコンまで収まる正方形。
            val side = kotlin.math.hypot(width + 64, height + 64)
            return forRange(rangeKm, side, side)?.also {
                it.center = PlanOffset(width / 2, height / 2)
                it.forward = forward
            }
        }

        fun forRange(rangeKm: Double, width: Double, height: Double): PeakIconSpacing? =
            if (rangeKm <= 40.0) null else PeakIconSpacing(width, height, (rangeKm / 80.0).coerceAtMost(1.0))
    }
}

/** 広域の平行移動中は、最後に山名を配置した地点から短い距離だけ同じ配置を使う。 */
class PeakPan {
    private var anchor = PlanOffset(0.0, 0.0)
    private var last = anchor
    private var until = 0.0
    var moving = false
        private set

    private var anchorHeading = 0.0
    private var lastHeading = 0.0
    private var sine = 0.0
    private var cosine = 1.0

    // 札は水平のまま、山頂だけを前回の観測点の周りで回してから平行移動する。
    fun displacement(shift: PlanOffset, x: Double, y: Double): PlanOffset {
        if (sine == 0.0 && cosine == 1.0) return shift
        val rx = x - anchor.x
        val ry = y - anchor.y
        return PlanOffset(shift.x + (cosine - 1) * rx + sine * ry, shift.y + (cosine - 1) * ry - sine * rx)
    }

    fun shift(point: PlanOffset, time: Double, limit: Double, canReuse: Boolean,
              heading: Double = 0.0, view: Box? = null): PlanOffset? {
        if (point != last || heading != lastHeading) until = time + 0.08
        last = point
        lastHeading = heading
        val dx = point.x - anchor.x
        val dy = point.y - anchor.y
        val angle = Math.toRadians(heading - anchorHeading)
        sine = kotlin.math.sin(angle)
        cosine = kotlin.math.cos(angle)
        // 今の表示範囲の四隅を元の向きに戻し、画面外に用意した余白に収まるか確かめる。
        fun inside(x: Float, y: Float): Boolean {
            val rx = x - point.x
            val ry = y - point.y
            return abs((cosine - 1) * rx - sine * ry - dx) <= limit &&
                abs((cosine - 1) * ry + sine * rx - dy) <= limit
        }
        val same = point == anchor && heading == anchorHeading
        moving = canReuse && !same && time < until && if (angle == 0.0) dx * dx + dy * dy <= limit * limit
            else view != null && inside(view.left, view.top) && inside(view.right, view.top) &&
                inside(view.left, view.bottom) && inside(view.right, view.bottom)
        if (moving || (canReuse && same)) return PlanOffset(dx, dy)
        anchor = point
        anchorHeading = heading
        return null
    }
}

/** 画面上の矩形(px)。 */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun intersects(other: Box): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom
}

/**
 * 表示の優先度のスコア。現在地から山を見上げる角度(仰角、°)。
 * 近くの低い山も、遠くの高い山も、見かけの高さで比べる。地平線の下に沈む遠くの山は低くなる。
 * 標高が分からない山は、いちばん後ろに回す。
 * [observerAltitudeM] は現在地の標高(海抜)。分からなければ 0m とみなす。
 */
fun NearbyMountain.displayScore(observerAltitudeM: Double?): Double {
    val ele = mountain.elevationM ?: return Double.NEGATIVE_INFINITY
    return GeoMath.elevationAngleDeg(observerAltitudeM ?: 0.0, ele, distanceKm)
}

/**
 * 山の持つタグ(「日本百名山」などの分類ラベル)の数。同じタグの重なりは 1 つと数える。
 * 方位盤では、タグの多い山ほど山名を出しやすくする([PeakLayout.TAG_BONUS_DEG])。タグの無い山データでは、どの山も 0。
 */
val Mountain.tagCount: Int get() = if (tags.isEmpty()) 0 else tags.filter { it.isNotEmpty() }.toSet().size

/** 画面に描く山 1 件([peak])と、その山に重なるので山名を省き、アイコンだけを描く山([members]、優先順)。 */
data class PeakGroup<T>(val peak: T, val members: List<T>)

/** 「周辺の山」はタップした一覧をそのまま開く。山データや現在地が変わったときだけ距離などを更新する。 */
class PeakGroupList private constructor(private val ids: List<String>, val peaks: List<NearbyMountain>) {
    constructor(peaks: List<NearbyMountain>) : this(peaks.map { it.mountain.id }, peaks)

    fun updated(mountains: List<NearbyMountain>): PeakGroupList? {
        val wanted = ids.toHashSet()
        val found = HashMap<String, NearbyMountain>(ids.size)
        for (peak in mountains) {
            val id = peak.mountain.id
            if (wanted.remove(id)) found[id] = peak
            if (wanted.isEmpty()) break
        }
        return if (found.isEmpty()) null else PeakGroupList(ids, ids.mapNotNull(found::get))
    }
}


/**
 * 方位盤に出す山の選び方。2 段階で決める。
 *
 * 1. 候補を選ぶ([candidates])。画面より一回り大きい、画面の周りの円から仰角の大きい順に選ぶ。
 *    現在地の周り全体から選ぶと、ほかの方角の山に候補の枠を取られ、向けた先に山が出ないことがある。
 *    山の一覧・表示範囲・文字の大きさなどが変わったときと、向きを変えたり地図を動かしたりして画面が円からはみ出したときだけ選び直す。
 *    前回描いた山は、円の中にある限り候補に残す。
 *    タグ([tagCount])の付いた山は、タグの数だけ優先する([TAG_BONUS_DEG])。
 *    ヘディングアップでは、正面に近い山ほど優先する([forwardBonus])。表示範囲を広げるほど、高い山を優先する([heightBonus])。
 * 2. 画面に描く山を決める([placeVisible])。描くたびに、画面に入る候補を今の向きで重ならないように並べる。
 *    重なる山は山名を省いてアイコンだけを残し、代表の山にまとめる。タグの多い山を代表にし、タグの数が同じなら、
 *    すぐそばの山どうしは標高の高いほうを代表にする。
 *    タグの数が同じなら前回描いた山を先に置くので、向きを変えても、描いている山が後から入ってきた山に押し出されない。
 *    新しく出す山は少し余白をとって判定し、境目で出たり消えたりしないようにする。
 */
object PeakLayout {
    // 表示範囲が前の円に収まる間は候補を使い回す。大きく拡大したら候補を絞り直す。
    fun searchRadius(required: Double, padding: Double, previous: Double, moved: Double): Double? {
        val next = required + max(padding, required * 0.15)
        if (moved + required <= previous && previous <= next * 1.5) return null
        return next
    }

    // 回転中の指の間隔のぶれを吸収する。直前のフレームではなく、配置を決めた縮尺からの変化を測る。
    fun groupScale(scale: Double, previous: Double?): Double =
        if (previous != null && previous > 0 && abs(scale - previous) <= previous * 0.04) previous else scale

    enum class IconOverlap { NONE, NAME, COUNT }

    fun iconOverlap(icon: Box, names: List<Box>, counts: List<Box>): IconOverlap = when {
        names.any { it.intersects(icon) } -> IconOverlap.NAME
        counts.any { it.intersects(icon) } -> IconOverlap.COUNT
        else -> IconOverlap.NONE
    }

    /** 全色とも仰角 0〜3° で濃くする。山名と重なるときだけ薄くする。 */
    fun iconAlpha(scoreDeg: Double, overlap: IconOverlap = IconOverlap.NONE): Float {
        if (overlap == IconOverlap.NAME) return 0.15f
        val t = (scoreDeg / 3.0).coerceIn(0.0, 1.0)
        return (0.32 + 0.40 * t).toFloat()
    }

    /** 下部のボタンや出典までの最後の 24 dp だけ山名と件数を薄くする。 */
    fun bottomAlpha(
        left: Double, right: Double, sideWidth: Double, aboveSide: Double, aboveCenter: Double,
    ): Double {
        val horizontal = minOf(left, right)
        val bottom = minOf(maxOf(horizontal - sideWidth, aboveSide), aboveCenter)
        val t = (bottom / 24).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    // アイコンが枠外でも山名や件数が残る範囲。下側の文字はボタンの手前で消える。
    fun labelBounds(view: Box, halfWidth: Float, height: Float) =
        Box(view.left - halfWidth, view.top - height, view.right + halfWidth, view.bottom)

    fun labelTarget(view: Box, box: Box, alpha: Float): Boolean =
        alpha * 255 >= 0.5f && box.intersects(view)

    /** 次の配置更新までに画面に入り得る山名を準備する範囲。 */
    fun panBounds(view: Box, step: Float) = Box(view.left - step, view.top - step, view.right + step, view.bottom + step)

    /** 山の位置は底辺の中点。アイコンの一部でも地図にかかれば描く。 */
    fun iconIntersects(view: Box, x: Float, y: Float, halfWidth: Float, height: Float): Boolean =
        x + halfWidth > view.left && x - halfWidth < view.right && y > view.top && y - height < view.bottom

    /** 縮小の限界を超えている間は、代表の山とその仲間を選び直さず、画面に残る山の位置だけを更新する。 */
    fun <T : Any> followGroups(previous: List<PeakGroup<T>>, current: Map<String, T>, id: (T) -> String): List<PeakGroup<T>> {
        return previous.mapNotNull { group ->
            val peak = current[id(group.peak)] ?: return@mapNotNull null
            PeakGroup(peak, group.members.mapNotNull { current[id(it)] })
        }
    }

    /** 前回選んだ山の仰角に上乗せする値(°)。GPS の標高の揺れで、順位が入れ替わって点滅しないようにする。 */
    const val KEPT_BONUS_DEG = 0.3

    /**
     * 同じ山塊の主峰と肩・前衛峰とみなす、山どうしの距離(km)。
     * 奥穂高岳とジャンダルム(約 0.4km)、奥穂高岳と前穂高岳(約 1.5km)、槍ヶ岳と中岳(約 1km)が入り、
     * 尾根続きでも別の山として数えたい隣の峰(数 km 先)は入りにくい長さにする。
     */
    const val NEIGHBOR_KM = 3.0

    /**
     * ヘディングアップで、正面にある山の仰角に上乗せする値(°)。正面から離れるほど減らし、
     * 視野の扇の端([FORWARD_SPAN_DEG])で 0 にする。向けた先の山が、横の山に押し出されにくくする。
     */
    const val FORWARD_BONUS_DEG = 1.0

    /** [FORWARD_BONUS_DEG] を上乗せする、正面からの角度の範囲(°)。視野の扇の片側の幅。 */
    const val FORWARD_SPAN_DEG = DialGeometry.TAPE_SPAN_DEG / 2

    /** 正面([headingDeg])からのずれに応じた上乗せ(°)。正面で [FORWARD_BONUS_DEG]、[FORWARD_SPAN_DEG] より外で 0。 */
    fun forwardBonus(bearingDeg: Double, headingDeg: Double): Double =
        FORWARD_BONUS_DEG * max(0.0, 1 - abs(Heading.delta(headingDeg, bearingDeg)) / FORWARD_SPAN_DEG)

    /**
     * ヘディングアップで表示範囲を広げたときに、標高 1000m あたり仰角に上乗せする値の最大(°)。
     * 遠くまで表示しているときは、近くの低い山より遠くの高い山の名前を知りたいことが多いため。
     */
    const val HEIGHT_BONUS_DEG_PER_KM = 2.0

    /** 標高の上乗せを始める表示範囲(km)。これより狭いときは上乗せしない。 */
    const val HEIGHT_BONUS_START_KM = 20.0

    /** 標高の上乗せを最大にする表示範囲(km)。[HEIGHT_BONUS_START_KM] からここまで、だんだん増やす。 */
    const val HEIGHT_BONUS_FULL_KM = 60.0

    /** 表示範囲([rangeKm])に応じた、標高([elevationM])の上乗せ(°)。標高が分からない山は 0。 */
    fun heightBonus(elevationM: Double?, rangeKm: Double): Double {
        val elevation = elevationM ?: return 0.0
        val weight = ((rangeKm - HEIGHT_BONUS_START_KM) / (HEIGHT_BONUS_FULL_KM - HEIGHT_BONUS_START_KM)).coerceIn(0.0, 1.0)
        return weight * HEIGHT_BONUS_DEG_PER_KM * max(0.0, elevation) / 1000
    }

    /**
     * タグ(「日本百名山」など)1 つあたり、仰角に上乗せする値(°)。タグの付いた山の山名を出しやすくする。
     * 一律に先にはせず、すぐ近くの大きく見える山や正面の山とは見かけの高さで比べる。
     */
    const val TAG_BONUS_DEG = 3.0

    /**
     * 選ぶ順。見上げる角度([displayScore])の大きい順で、同じなら近い順。角度には、タグの数([tagCount])× [TAG_BONUS_DEG] を上乗せし、
     * 前回選んだ山([keptIds]、地点の ID)は [KEPT_BONUS_DEG] だけ上乗せする。
     * ヘディングアップでは向いている方角([headingDeg])と表示範囲([rangeKm])を渡し、
     * 正面に近い山に [forwardBonus] を、表示範囲が広いときは高い山に [heightBonus] を上乗せする。
     */
    fun priorityOrder(
        mountains: List<NearbyMountain>,
        observerAltitudeM: Double?,
        keptIds: Set<String> = emptySet(),
        headingDeg: Double? = null,
        rangeKm: Double? = null,
    ): List<NearbyMountain> {
        fun score(m: NearbyMountain) =
            m.displayScore(observerAltitudeM) + (if (m.mountain.id in keptIds) KEPT_BONUS_DEG else 0.0) +
                TAG_BONUS_DEG * m.mountain.tagCount +
                (headingDeg?.let { forwardBonus(m.bearingDeg, it) } ?: 0.0) +
                (rangeKm?.let { heightBonus(m.mountain.elevationM, it) } ?: 0.0)
        return mountains.map { it to score(it) }
            .sortedWith(compareByDescending<Pair<NearbyMountain, Double>> { it.second }.thenBy { it.first.distanceKm })
            .map { it.first }
    }

    // 地球を北極側から見た平面に投影する。投影後の距離は地表の距離を超えないので、
    // 3 km 以内の山は必ず同じ区画か隣の区画に入る。1 行の幅は地球の直径を区画の一辺で割った値より大きく取る。
    private const val ROW = 8192
    private fun cell(m: Mountain): Int {
        val radius = GeoMath.EARTH_RADIUS_KM * cos(Math.toRadians(m.latitude)) / NEIGHBOR_KM
        val lon = Math.toRadians(m.longitude)
        return floor(radius * cos(lon)).toInt() + ROW * floor(radius * sin(lon)).toInt()
    }

    /** [a] と [b] が [NEIGHBOR_KM] 以内にある、同じ山塊の山か。 */
    fun areNeighbors(a: NearbyMountain, b: NearbyMountain): Boolean =
        GeoMath.distanceKm(a.mountain.latitude, a.mountain.longitude, b.mountain.latitude, b.mountain.longitude) <= NEIGHBOR_KM

    /**
     * 候補の山。[priorityOrder] の順で、円の中心から [reachKm] 以内(画面に入りうる距離)の山を最大 [limit] 件。
     * 円の中心は、現在地から [centerBearingDeg] の方角へ [centerKm] 離れた点。0 なら現在地。
     * 前回描いた山([drawnIds])は、円の中にあれば上限によらず残す(選び直したときに、描いている山が消えないようにする)。
     * [headingDeg] は [priorityOrder] に渡す(ヘディングアップのときだけ)。
     */
    fun candidates(
        mountains: List<NearbyMountain>,
        observerAltitudeM: Double?,
        keptIds: Set<String>,
        reachKm: Double,
        limit: Int,
        centerKm: Double = 0.0,
        centerBearingDeg: Double = 0.0,
        drawnIds: Set<String> = emptySet(),
        headingDeg: Double? = null,
    ): List<NearbyMountain> {
        val inReach = priorityOrder(mountains, observerAltitudeM, keptIds, headingDeg)
            .filter { planeDistanceKm(it.distanceKm, it.bearingDeg, centerKm, centerBearingDeg) <= reachKm }
        var room = limit.coerceAtLeast(0) - inReach.count { it.mountain.id in drawnIds }
        return inReach.filter { it.mountain.id in drawnIds || room-- > 0 }
    }

    /** 現在地から見た 2 点(距離 km と方角)の、方位盤の平面上での距離(km)。 */
    fun planeDistanceKm(aKm: Double, aBearingDeg: Double, bKm: Double, bBearingDeg: Double): Double {
        val delta = Math.toRadians(Heading.delta(aBearingDeg, bBearingDeg))
        return sqrt(max(0.0, aKm * aKm + bKm * bKm - 2 * aKm * bKm * cos(delta)))
    }

    /** 山名の札は両端が半円。アイコンの左右の空白は重なりに含めない。 */
    data class LabelShape(val radius: Float, val iconHalfWidth: Float)

    // 山名の下端中央は山頂から一定の距離にある。回転しても変わらない 2 点間の距離で判定する。
    private fun rotatingOverlap(
        a: Box, b: Box, margin: Float, shape: LabelShape? = null,
    ): Boolean {
        val dx = (a.left + a.right - b.left - b.right) / 2
        val dy = a.bottom - b.bottom
        val distance = dx * dx + dy * dy
        if (shape != null) {
            val halfA = (a.right - a.left) / 2
            val halfB = (b.right - b.left) / 2
            val heightA = a.bottom - a.top
            val heightB = b.bottom - b.top
            val r = minOf(shape.radius, halfA, halfB)
            val iconA = minOf(shape.iconHalfWidth, halfA)
            val iconB = minOf(shape.iconHalfWidth, halfB)
            // 札同士は真横が最も近い。札とアイコンは半円の中心から相手の上隅までを測る。
            val labels = halfA + halfB + margin
            if (distance < labels * labels) return true
            val reach = sqrt(distance) - margin
            val clear = (reach - r) * (reach - r)
            val xA = halfA - r + iconB
            val xB = halfB - r + iconA
            val yA = heightA - r
            val yB = heightB - r
            if (clear < xA * xA + yB * yB || clear < xB * xB + yA * yA) return true
            val width = iconA + iconB
            val height = max(heightA, heightB) - 2 * r
            return reach * reach < width * width + height * height
        }
        val width = (a.right - a.left + b.right - b.left) / 2 + margin
        val height = max(a.bottom - a.top, b.bottom - b.top) + margin
        return distance < width * width + height * height
    }

    /** 広域のヘディングアップで、描画前に選んだ山とタップ時に開く一覧。座標の単位は dp。 */
    class HeadingLayout(
        mountains: List<NearbyMountain>, north: List<PlanOffset>, heading: Double, rangeKm: Double,
        width: Double, height: Double, bottom: Double, altitude: Double?, limit: Int,
        previous: HeadingLayout?, margin: Float,
        icon: (NearbyMountain) -> Box, label: (NearbyMountain) -> Box,
    ) {
        val representatives: Map<String, NearbyMountain>
        val members: Map<String, List<NearbyMountain>>
        val owners: Map<String, String>
        val icons: Set<String>
        val ordered: List<NearbyMountain>

        init {
            val forward = DialGeometry.project(1.0, heading, 0.0)
            val scale = (bottom - DialGeometry.CHART_TOP_DP) / rangeKm
            val view = Box(0f, (DialGeometry.HEADER_HEIGHT_DP + DialGeometry.TAPE_HEIGHT_DP).toFloat(), width.toFloat(), bottom.toFloat())
            val points = HashMap<String, PlanOffset>()
            val visible = ArrayList<NearbyMountain>()
            for (i in mountains.indices) {
                val o = north[i].rotatedTo(forward)
                val x = width / 2 + o.x * scale
                val y = bottom - o.y * scale
                val m = mountains[i]
                val b = icon(m)
                if (!iconIntersects(view, x.toFloat(), y.toFloat(), b.right, -b.top)) continue
                visible.add(m)
                points[m.mountain.id] = PlanOffset(x, y)
            }
            val kept = previous?.representatives?.keys.orEmpty()
            val sorted = priorityOrder(visible, altitude, kept, heading, rangeKm)
            val groups = placeVisible(sorted, limit, box = { m ->
                val p = points.getValue(m.mountain.id)
                val x = p.x.toFloat()
                val y = p.y.toFloat()
                val b = label(m)
                Box(x + b.left, y + b.top, x + b.right, y + b.bottom)
            }, drawnBefore = { it.mountain.id in kept }, neighbors = ::areNeighbors,
                elevationM = { it.mountain.elevationM }, margin = margin,
                tagCount = { it.mountain.tagCount }, mountain = { it.mountain })
            representatives = groups.associate { it.peak.mountain.id to it.peak }
            members = groups.associate { it.peak.mountain.id to it.members }
            owners = buildMap {
                for ((id, others) in members) for (other in others) put(other.mountain.id, id)
            }
            val spacing = requireNotNull(PeakIconSpacing.forRange(rangeKm, width, height))
            for (id in representatives.keys) {
                val p = points.getValue(id)
                spacing.reserve(p.x, p.y)
            }
            for (m in sorted) {
                val id = m.mountain.id
                if (m.mountain.elevationM == null || id in representatives) continue
                if (id !in owners && abs(Heading.delta(heading, m.bearingDeg)) >= FORWARD_SPAN_DEG) continue
                val p = points.getValue(id)
                spacing.offer(id, p.x, p.y)
            }
            icons = spacing.select(PeakIconSpacing.iconLimit(rangeKm), previous?.icons.orEmpty())
            // 直前の山も残し、消えかけの山名とアイコンを描けるようにする。
            ordered = sorted.filter {
                val id = it.mountain.id
                id in representatives || id in icons || id in kept || previous?.icons?.contains(id) == true
            }
        }
    }

    /** 縮尺に依存しない山の優先順・近隣の山・北を上にした位置・山頂から見た札の範囲。 */
    class MapLabels(mountains: List<NearbyMountain>, measure: (NearbyMountain) -> Box) {
        val ordered = priorityPeaks(mountains)
        val north = ordered.map { DialGeometry.project(it.distanceKm, it.bearingDeg, 0.0) }
        private val sizes = ordered.map(measure)
        val maxLabelHalfWidth = sizes.maxOfOrNull { it.right } ?: 0f
        val maxLabelBottom = sizes.maxOfOrNull { it.bottom } ?: 0f
        internal val nearby = dominators(
            ordered, IntArray(ordered.size) { ordered[it].mountain.tagCount }, { it.mountain.elevationM },
            { it.mountain }, ::areNeighbors, sorted = true,
        ) { _, _ -> true }

        internal fun boxes(scale: Double) = sizes.mapIndexed { i, b ->
            val x = (north[i].x * scale).toFloat()
            val y = (-north[i].y * scale).toFloat()
            Box(x + b.left, y + b.top, x + b.right, y + b.bottom)
        }
    }

    private fun priorityPeaks(mountains: List<NearbyMountain>): List<NearbyMountain> {
        val tags = IntArray(mountains.size) { mountains[it].mountain.tagCount }
        return mountains.indices.sortedWith(compareByDescending<Int> { tags[it] }
            .thenByDescending { mountains[it].mountain.elevationM }.thenBy { mountains[it].mountain.id }).map(mountains::get)
    }

    /** 全範囲で決めた所属先と一覧。画面の移動では代表の表示範囲だけを切り替える。 */
    class WideGroups private constructor(
        mountains: List<NearbyMountain>, private val margin: Float, private val scale: Double,
        rotatable: Boolean, private val shape: LabelShape?,
        val mapLabels: MapLabels?,
        iconScale: Double?,
        measure: (List<NearbyMountain>) -> List<Box>,
    ) {
        constructor(
            mountains: List<NearbyMountain>, margin: Float, scale: Double = 0.0,
            rotatable: Boolean = false, shape: LabelShape? = null,
            box: (NearbyMountain) -> Box,
        ) : this(mountains, margin, scale, rotatable, shape, null, null, { it.map(box) })

        constructor(
            labels: MapLabels, margin: Float, scale: Double, shape: LabelShape, iconScale: Double? = null,
        ) : this(labels.ordered, margin, scale, true, shape, labels, iconScale, { labels.boxes(scale) })

        val drawing: List<NearbyMountain>
        val drawingNorth: List<PlanOffset>?
        val ordered = mapLabels?.ordered ?: priorityPeaks(mountains)
        val representatives: Map<String, NearbyMountain>
        val members: Map<String, List<NearbyMountain>>
        val owners: Map<String, String>

        fun otherCount(id: String): Int = members[id]?.size ?: 0

        private val labels: Map<String, Box>

        fun shrinking(current: Double) = groupScale(current, scale) < scale

        // 全国分を計算中だけ、元の代表のうち縮小後も重ならない山を残す。
        // 山の所属は変えず、半透明アイコンの候補は通常の間引きに渡す。
        fun duringZoom(visible: List<NearbyMountain>, current: Double): List<NearbyMountain> {
            if (!shrinking(current)) return visible
            val ratio = (current / scale).toFloat()
            val candidates = visible.filter { it.mountain.id in labels }
            val kept = placeVisible(
                candidates, candidates.size, { m ->
                    val b = labels.getValue(m.mountain.id)
                    val dx = (b.left + b.right) / 2 * (ratio - 1)
                    val dy = b.bottom * (ratio - 1)
                    Box(b.left + dx, b.top + dy, b.right + dx, b.bottom + dy)
                }, { false }, ::areNeighbors, { it.mountain.elevationM },
                margin, { it.mountain.tagCount }, emptyMap(), { it.mountain }, true, shape,
            ).mapTo(HashSet()) { it.peak.mountain.id }
            return visible.filter { it.mountain.id !in labels || it.mountain.id in kept }
        }

        init {
            val bounds = measure(ordered)
            val groups = placeMeasured(
                ordered, ordered.size, bounds, { false }, ::areNeighbors, { it.mountain.elevationM },
                margin, { it.mountain.tagCount }, if (mapLabels == null) nearbyOwners(ordered) else null,
                { it.mountain }, rotatable, shape, mapLabels?.nearby, prioritySorted = true,
            )
            representatives = groups.associate { it.peak.mountain.id to it.peak }
            members = groups.associate { it.peak.mountain.id to it.members }
            owners = buildMap {
                for ((id, others) in members) for (other in others) put(other.mountain.id, id)
            }
            // 回転のたびに密集した山を全件調べず、北を上にした小区画ごとにアイコン候補を残す。
            // 山名と件数は全件から決めたままにする。区画の幅と高さは通常のアイコン間隔の半分。
            if (mapLabels != null && iconScale != null && ordered.size >= 300) {
                val cells = HashSet<Long>()
                val indices = ordered.indices.filter { i ->
                    val m = ordered[i].mountain
                    val p = mapLabels.north[i]
                    val x = kotlin.math.floor(p.x * iconScale / 11).toInt()
                    val y = kotlin.math.floor(p.y * iconScale / 8).toInt()
                    m.id in representatives || (m.elevationM != null &&
                        cells.add((x.toLong() shl 32) or (y.toLong() and 0xffffffffL)))
                }
                drawing = indices.map(ordered::get)
                drawingNorth = indices.map(mapLabels.north::get)
            } else {
                drawing = ordered
                drawingNorth = mapLabels?.north
            }
            labels = buildMap(groups.size) {
                for (i in ordered.indices) {
                    val id = ordered[i].mountain.id
                    if (id in representatives) put(id, bounds[i])
                }
            }
        }

        // 画面の端から優先度の高い山が入っても、ほかの代表を押し出さない。
        fun visibleIds(visible: (String) -> Boolean): List<String> = representatives.keys.filter(visible)
    }

    /** 手動位置モードでは、読み込んだ全範囲で 3 km 以内の山の代表を先に求める。 */
    fun nearbyOwners(mountains: List<NearbyMountain>): Map<String, String> {
        val tags = IntArray(mountains.size) { mountains[it].mountain.tagCount }
        val owners = dominators(mountains, tags, { it.mountain.elevationM }, { it.mountain }, ::areNeighbors) { _, _ -> true }
        return buildMap {
            for (i in owners.indices) if (owners[i] >= 0) {
                put(mountains[i].mountain.id, mountains[owners[i]].mountain.id)
            }
        }
    }

    private fun <T> dominators(
        visible: List<T>, tags: IntArray, elevationM: (T) -> Double?, mountain: ((T) -> Mountain)?,
        neighbors: (T, T) -> Boolean, sorted: Boolean = false, overlaps: (Int, Int) -> Boolean,
    ): IntArray {
        val heights = DoubleArray(visible.size) { elevationM(visible[it]) ?: Double.NEGATIVE_INFINITY }
        // タグの多い山が先、タグの数が同じなら標高の高い山が先。
        fun before(j: Int, i: Int) = tags[j] > tags[i] || (tags[j] == tags[i] && heights[j] > heights[i])
        // タグの多い順、標高の高い順に、すでに残した山と重なる山を省く。
        val dominator = IntArray(visible.size) { -1 }
        // 各区画には残した山だけをつなぐ。隣の 8 区画に同じ山を複製しない。
        val order = if (sorted) visible.indices.toList() else visible.indices.sortedWith { a, b ->
            if (tags[a] != tags[b]) tags[b].compareTo(tags[a]) else heights[b].compareTo(heights[a])
        }
        val reach = if (mountain == null) 0 else 1
        val first = HashMap<Int, Int>(visible.size)
        val next = IntArray(visible.size)
        for ((rank, i) in order.withIndex()) {
            val key = if (mountain == null) 0 else cell(mountain(visible[i]))
            // 区画を調べる順によらず、重なる山のうち最も優先順位が高いものを選ぶ。
            var best = rank
            for (y in -reach..reach) for (x in -reach..reach) {
                var r = first[key + y * ROW + x] ?: continue
                while (r >= 0) {
                    val j = order[r]
                    if (r < best && before(j, i) && overlaps(i, j) && neighbors(visible[i], visible[j])) best = r
                    r = next[r]
                }
            }
            if (best < rank) dominator[i] = order[best] else next[rank] = first.put(key, rank) ?: -1
        }
        return dominator
    }

    /**
     * 画面に描く山を決める。画面に入る山([visible]、優先順)を、今の向きの範囲([box]、画面上の位置)で重ならないように置く。
     *
     * - すぐそばの山どうし([neighbors])が今重なるときは、タグ([tagCount])の多い順、タグの数が同じなら標高([elevationM])の高い順に決め、
     *   先の山を残してあとの山を省く。どの順で山が来ても同じ結果になる。
     * - 残りはタグの多い順に、タグの数が同じなら前回描いた山([drawnBefore])を先に、それぞれ優先順に置き、置いた山と重なる山を省く。最大 [limit] 件。
     *   優先度の高い山が画面の端から入ってきたり、向きが変わったりしても、描いている山は、タグの多い山と重なるか、実際に重なるまで消えない。
     * - 新しく出す山は、範囲を [margin] だけ広げて判定する(境目で出たり消えたりしないようにする)。
     * - 省いた山は、重なっている置いた山(すぐそばの高い山があればその山)の [PeakGroup.members] に入れる。
     *   上限で省いた山など、どの山とも重ならない山は入れない。
     *
     * 返す順は優先順のまま。
     */
    fun <T> placeVisible(
        visible: List<T>,
        limit: Int,
        box: (T) -> Box,
        drawnBefore: (T) -> Boolean,
        neighbors: (T, T) -> Boolean,
        elevationM: (T) -> Double?,
        margin: Float = 0f,
        tagCount: (T) -> Int = { 0 },
        nearbyOwners: Map<String, String>? = null,
        mountain: ((T) -> Mountain)? = null,
        rotatable: Boolean = false,
        shape: LabelShape? = null,
    ): List<PeakGroup<T>> = placeMeasured(
        visible, limit, visible.map(box), drawnBefore, neighbors, elevationM, margin, tagCount, nearbyOwners,
        mountain, rotatable, shape, null,
    )

    private fun <T> placeMeasured(
        visible: List<T>, limit: Int, boxes: List<Box>, drawnBefore: (T) -> Boolean,
        neighbors: (T, T) -> Boolean, elevationM: (T) -> Double?, margin: Float,
        tagCount: (T) -> Int, nearbyOwners: Map<String, String>?, mountain: ((T) -> Mountain)?,
        rotatable: Boolean, shape: LabelShape?, priorityOwners: IntArray?, prioritySorted: Boolean = false,
    ): List<PeakGroup<T>> {
        val drawn = BooleanArray(visible.size) { drawnBefore(visible[it]) }
        val tags = if (priorityOwners == null) IntArray(visible.size) { tagCount(visible[it]) } else IntArray(0)
        fun testBox(i: Int): Box = boxes[i].let { b ->
            if (drawn[i]) b else Box(b.left - margin, b.top - margin, b.right + margin, b.bottom + margin)
        }

        fun overlaps(i: Int, j: Int): Boolean = if (rotatable) rotatingOverlap(boxes[i], boxes[j], margin, shape = shape)
            else boxes[j].intersects(testBox(i))

        val dominator = if (priorityOwners != null) {
            IntArray(visible.size) { i ->
                val owner = priorityOwners[i]
                if (owner >= 0 && overlaps(i, owner)) owner else -1
            }
        } else if (nearbyOwners != null && mountain != null) {
            // 代表が画面外にあるか、山名が重ならなくなった山は、単独で表示できる。
            val indices = visible.indices.associateBy { mountain(visible[it]).id }
            IntArray(visible.size) { i ->
                val owner = nearbyOwners[mountain(visible[i]).id]?.let { indices[it] }
                if (owner != null && overlaps(i, owner)) owner else -1
            }
        } else {
            dominators(visible, tags, elevationM, mountain, neighbors, overlaps = ::overlaps)
        }

        val placed = mutableListOf<Int>()
        // 全国分は優先順なので、譲り先の採否が必ず先に決まる。
        // 画面内だけで選ぶときは、譲り先の候補を先に処理する。
        val placementOrder = if (prioritySorted) visible.indices else visible.indices.sortedWith { a, b ->
            when {
                dominator[a] < 0 && dominator[b] >= 0 -> -1
                dominator[b] < 0 && dominator[a] >= 0 -> 1
                tags[a] != tags[b] -> tags[b].compareTo(tags[a])
                else -> drawn[b].compareTo(drawn[a])
            }
        }
        // 全国分を配置するときは左上の位置を区画に分ける。最大幅・高さに余白を足せば、
        // 重なり得る相手は同じ区画か隣の 8 区画に限られる。区画をまたいでも優先順を保つ。
        val indexed = (priorityOwners != null || nearbyOwners != null) && boxes.isNotEmpty()
        val dx = if (indexed) (boxes.maxOf { it.right - it.left } + margin).coerceAtLeast(1f) else 1f
        val dy = if (indexed) (boxes.maxOf { it.bottom - it.top } + margin).coerceAtLeast(1f) else 1f
        val span = sqrt(dx * dx + dy * dy)
        // 全国分では各山の周りを 9 回引く。区画の座標や一覧を毎回生成せず、配置順に番号をつなぐ。
        val buckets = if (indexed) Integer.highestOneBit(boxes.size) * 2 else 1
        val heads = IntArray(buckets) { -1 }
        val tails = IntArray(buckets)
        val next = IntArray(boxes.size) { -1 }
        fun bucket(x: Int, y: Int) = ((x * 73856093) xor (y * 19349663)) and (buckets - 1)
        val rank = IntArray(boxes.size)
        fun cellX(b: Box) = floor(if (rotatable) (b.left + b.right) / (2 * span) else b.left / dx).toInt()
        fun cellY(b: Box) = floor(if (rotatable) b.bottom / span else b.top / dy).toInt()
        fun overlap(i: Int): Int? {
            if (!indexed) return placed.firstOrNull { overlaps(i, it) }
            val x = cellX(boxes[i])
            val y = cellY(boxes[i])
            var best = -1
            for (row in y - 1..y + 1) for (col in x - 1..x + 1) {
                // 同じ番号に別の区画が入っても、実際の重なりで判定する。
                var j = heads[bucket(col, row)]
                while (j >= 0) {
                    if (best >= 0 && rank[j] >= rank[best]) break
                    if (overlaps(i, j)) { best = j; break }
                    j = next[j]
                }
            }
            return best.takeIf { it >= 0 }
        }
        val isPlaced = BooleanArray(visible.size)
        for (i in placementOrder) {
            if (placed.size >= limit) break
            // 近隣の優先候補が別の山に隠れたら、この山も通常どおり配置を試す。
            if (dominator[i] >= 0 && isPlaced[dominator[i]]) continue
            // 後から置く山の優先順位は必ず低いので、見つけた所属先をそのまま使える。
            val owner = overlap(i)
            if (owner != null) {
                dominator[i] = owner
                continue
            }
            if (indexed) {
                rank[i] = placed.size
                val key = bucket(cellX(boxes[i]), cellY(boxes[i]))
                if (heads[key] < 0) heads[key] = i else next[tails[key]] = i
                tails[key] = i
            }
            isPlaced[i] = true
            placed += i
        }

        val members = HashMap<Int, MutableList<Int>>()
        for (i in visible.indices) {
            if (isPlaced[i]) continue
            val owner = dominator[i].takeIf { it >= 0 && isPlaced[it] } ?: overlap(i)
            if (owner != null) members.getOrPut(owner) { mutableListOf() } += i
        }
        return placed.sorted().map { i ->
            PeakGroup(visible[i], members[i].orEmpty().map { visible[it] })
        }
    }
}
