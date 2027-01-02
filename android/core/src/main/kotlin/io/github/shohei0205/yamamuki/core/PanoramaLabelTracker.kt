// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 眺望の山名の札が、向きを変えている途中で点滅したり位置が跳んだりしないよう、前に出した札を覚えておき、出す・残す・消すを決める。
 *
 * - 出すときと消すときは、[FADE_MS] かけて濃さを変える。
 * - 一度出した札は、向きを変えても段を変えない。新しく入る山の札を、今ある札を避けて置く。
 * - 数の上限からあふれた札は、[HOLD_MS] のあいだ残してから消す。そのあいだは上限より多く出る。
 * - 画面の横の端にかかった札は、すぐに消し始める。端での行き来で点滅しないよう、出すのは端から少し内側に入ってから。
 * - 今ある札に場所をふさがれて出せない山は、通常は [HOLD_MS] 待ってから、じゃまをしている後の順の札をほかの段へ
 *   滑らせて出す。空いている段が無ければ、じゃまをしている札を消す。
 * - 新しく入る山の山頂を今ある札が隠すときは、その札を隠さない段へ滑らせる。空いている段が無ければ動かさない。
 * - 拡大・縮小のときは全体を並べ直し、札を新しい位置まで滑らせる。
 *
 * 時計は読まず、時刻は [update] の引数で受け取る。
 */
class PanoramaLabelTracker(private var showFirstImmediately: Boolean = false) {
    /**
     * 描く札。[index] は候補の番号、[bottom] は札の下端(画素)、[pointer] は線と山頂の点を描くか([PanoramaLabels.Placed])、
     * [alpha] は濃さ(0〜1)。
     */
    data class Shown(val index: Int, val bottom: Double, val pointer: Boolean, val alpha: Double) {
        /** タップを受けるか。ほとんど見えない札を押したことにならないよう、半分より薄い札では受けない。 */
        val tappable: Boolean get() = alpha >= 0.5
    }

    /** 出している札。[offset] は 0 段目からの縦のずれ、[glide] は滑らせている途中の残りのずれ(画素)。 */
    private class Entry(var offset: Double, var pointer: Boolean) {
        var alpha = 0.0
        var glide = 0.0
        var leaving = false

        /** 先の順の山に場所を空けるために消しているか。消しきるまで出し直さない。 */
        var evicted = false

        /** 待っていた山に場所を空けて動いたか。ほかの山頂を隠しても戻さない。戻すと、また場所を空けることを繰り返すため。 */
        var yielded = false

        /** 上限からあふれた時刻。 */
        var overSince: Long? = null
    }

    private val entries = HashMap<String, Entry>()

    /** 今ある札に場所をふさがれて出せない山と、その時刻。 */
    private var blocked: Map<String, Long> = emptyMap()
    private var lastMs: Long? = null
    private var lastLayoutKey: Any? = null

    /** 場所や上限のために消した山と、消えた時刻。すぐに出し直すと点滅に見えるので、[HOLD_MS] のあいだ出さない。 */
    private val rested = HashMap<String, Long>()

    /** 前回の山頂の横の位置と、そこから求めた札の動く速さ(画素/ミリ秒。右が正)。 */
    private var lastX: Map<String, Double> = emptyMap()
    private var speed = 0.0

    /** 時間がたつと見た目が変わるか。true のあいだは、向きが変わらなくても描き直す。 */
    var animating = false
        private set

    /** 山の札を出しているか(消しかけのものは除く)。 */
    fun isShown(id: String): Boolean = entries[id]?.leaving == false

    /**
     * 時刻 [nowMs](ミリ秒。起点は問わない)に出す札を、出す順に返す。[ids] は [candidates](出す順)の山の ID。
     * [layoutKey] は拡大の倍率や画面の大きさなど、変わったら札を並べ直すもの。[edgeMargin] は、札を出し始める端からの距離(画素)。
     * ほかの引数は [PanoramaLabels.place] と同じ。
     */
    fun update(
        nowMs: Long,
        ids: List<String>,
        candidates: List<PanoramaLabels.Candidate>,
        widthPx: Double,
        maxCount: Int,
        layoutKey: Any,
        edgeMargin: Double,
        gap: Double = 4.0,
        minTop: Double = Double.NEGATIVE_INFINITY,
        maxBottom: Double = Double.POSITIVE_INFINITY,
        avoid: List<PanoramaLabels.Area> = emptyList(),
        visibleTop: Double = Double.NEGATIVE_INFINITY,
        fovDeg: Double = PanoramaScreen.DEFAULT_FOV_DEG,
    ): List<Shown> {
        val dt = lastMs?.let { max(0L, nowMs - it) } ?: 0L
        lastMs = nowMs
        advance(nowMs, dt)
        // 拡大・縮小の限界を超えても、始まっていた濃さの変化と移動は続ける。札は並べ直さない。
        if (fovDeg !in PanoramaScreen.MIN_FOV_DEG..PanoramaScreen.MAX_FOV_DEG) {
            animating = entries.values.any { it.leaving || it.alpha < 1 || it.glide != 0.0 }
            return currentLabels(ids, candidates)
        }

        // 画面から離れた山と、一覧から無くなった山は、位置が分からないのですぐに忘れる。
        entries.keys.retainAll(ids.toSet())
        // 札が横へ動く速さ。同じ向きで続けて描いたり、方位が細かく揺れたりしても変わりすぎないよう、ならす。
        if (dt > 0) {
            val moves = candidates.indices.mapNotNull { i -> lastX[ids[i]]?.let { candidates[i].x - it } }
            val now = if (moves.isEmpty()) 0.0 else moves.average() / dt
            speed += (now - speed) * (1 - exp(-dt / SPEED_MS))
        }
        lastX = candidates.indices.associate { ids[it] to candidates[it].x }

        fun insideBy(c: PanoramaLabels.Candidate, margin: Double): Boolean {
            val m = min(margin, max(0.0, (widthPx - c.width) / 2))
            return c.x - c.width / 2 >= m && c.x + c.width / 2 <= widthPx - m
        }
        // 今の速さで動くと、まもなく端にかかるか。
        fun leavingSoon(i: Int): Boolean {
            val c = candidates[i]
            val room = if (speed > 0) widthPx - c.x - c.width / 2 else c.x - c.width / 2
            return room < abs(speed) * MIN_SHOWN_MS
        }
        rested.values.removeAll { nowMs - it >= HOLD_MS }
        val eligible = candidates.indices.filter { i ->
            val entry = entries[ids[i]]
            if (entry == null || entry.leaving) insideBy(candidates[i], edgeMargin)
            else insideBy(candidates[i], 0.0).also { if (!it) entry.leaving = true }
        }

        // 札でなるべく隠さない山頂。今ある札と、これから出す札の山。
        var summits = emptyList<PanoramaLabels.Summit>()
        fun summitOf(index: Int) = PanoramaLabels.Summit(candidates[index].x, candidates[index].peakY)
        fun place(indices: List<Int>, count: Int, areas: List<PanoramaLabels.Area>): Map<Int, PanoramaLabels.Placed> =
            PanoramaLabels.place(
                indices.map { candidates[it] }, widthPx, count, gap = gap, minTop = minTop, maxBottom = maxBottom, avoid = areas, visibleTop = visibleTop,
                summits = summits,
            ).associateBy { indices[it.index] }

        fun box(index: Int, bottom: Double): PanoramaLabels.Area {
            val c = candidates[index]
            return PanoramaLabels.Area(c.x - c.width / 2, bottom - c.height, c.x + c.width / 2, bottom)
        }
        fun boxOf(index: Int) = box(index, candidates[index].bottom + entries.getValue(ids[index]).offset)
        fun free(area: PanoramaLabels.Area, others: List<PanoramaLabels.Area>): Boolean = others.none {
            it.left < area.right + gap && area.left - gap < it.right &&
                it.top < area.bottom + gap - SLACK && area.top - gap + SLACK < it.bottom
        }

        // どの山の札が出るかを先に調べ、その山の山頂を隠さないように並べ直す。
        val coming = place(eligible, maxCount, avoid).keys
        summits = eligible.filter { it in coming }.map { summitOf(it) }
        // 前の札が無いとしたときに出す札。消しかけの札も、ここに入れば出し直す。
        // 今ある札によって変わると、消すと出す側に入り、出すと外れることを繰り返すので、山頂も今ある札の分は入れない。
        val ideal = place(eligible, maxCount, avoid)
        for (i in ideal.keys) entries[ids[i]]?.let { if (!it.evicted) it.leaving = false }
        // ここからは、今ある札の山の山頂も隠さないようにする。
        summits = eligible.filter { it in coming || entries[ids[it]]?.leaving == false }.map { summitOf(it) }
        val relayout = layoutKey != lastLayoutKey
        lastLayoutKey = layoutKey

        val active = eligible.filter { i -> entries[ids[i]]?.leaving == false }
        val taken = avoid.toMutableList()
        // これから出す札のために空けておく場所。
        val reserved = HashMap<Int, PanoramaLabels.Area>()
        fun move(index: Int, placed: PanoramaLabels.Placed) {
            val entry = entries.getValue(ids[index])
            val offset = placed.bottom - candidates[index].bottom
            entry.glide += entry.offset - offset
            entry.offset = offset
            entry.pointer = placed.pointer
        }
        if (relayout) {
            for ((i, placed) in ideal) {
                if (entries.containsKey(ids[i])) {
                    move(i, placed)
                    entries.getValue(ids[i]).yielded = false
                    taken += box(i, placed.bottom)
                } else {
                    reserved[i] = box(i, placed.bottom)
                }
            }
        }
        // 消しかけの札と、滑っている途中の札の、今の位置。
        fun unsettled(except: Int? = null): List<PanoramaLabels.Area> = candidates.indices.mapNotNull { i ->
            entries[ids[i]]?.takeIf { i != except && (it.leaving || it.glide != 0.0) }?.let { box(i, candidates[i].bottom + it.offset + it.glide) }
        }

        fun hidesSummit(index: Int, area: PanoramaLabels.Area) =
            PanoramaLabels.others(summits, candidates[index]).any { PanoramaLabels.covers(area, it) }
        for (i in active) {
            if (relayout && i in ideal) continue
            val area = boxOf(i)
            // 山頂の下へずらした札は、山頂が見えなくなったら残さない(新しく出すときと同じ)。
            val lost = entries.getValue(ids[i]).offset > SLACK && candidates[i].peakY < visibleTop
            if (lost || area.top < minTop - SLACK || area.bottom > maxBottom + SLACK || !free(area, taken + reserved.values)) {
                // ボタンなどに当たったら、空いている所へ移す。無ければ消す。
                val placed = place(listOf(i), 1, taken + reserved.values)[i]
                if (placed == null) {
                    entries.getValue(ids[i]).leaving = true
                    continue
                }
                move(i, placed)
            } else if (!entries.getValue(ids[i]).yielded && hidesSummit(i, area)) {
                // ほかの山の山頂を隠していたら、ほかの札に当たらずに隠さない所があるときだけ移す。
                val rest = active.filter { it != i && !entries.getValue(ids[it]).leaving }.map { boxOf(it) }
                place(listOf(i), 1, taken + reserved.values + rest + unsettled(except = i))[i]
                    ?.takeIf { !hidesSummit(i, box(i, it.bottom)) }
                    ?.let { move(i, it) }
            }
            taken += boxOf(i)
        }

        val (passing, fresh) = ideal.keys.filter { !entries.containsKey(ids[it]) && ids[it] !in rested }.partition { leavingSoon(it) }
        // 2 秒たつ前にタグのある山に場所を譲るのは、山頂の点が札の高さの半分以内にある、
        // 順が後でタグのない札だけ。滑っている途中の札は止まるまで待つ。
        for (i in fresh) {
            val c = candidates[i]
            val waitingForSpace = nowMs - (blocked[ids[i]] ?: nowMs) < HOLD_MS
            if (waitingForSpace && !c.tagged) continue
            val lower = active.filter { j ->
                val entry = entries.getValue(ids[j])
                val other = candidates[j]
                j > i && !entry.leaving && entry.glide == 0.0 && abs(other.x - c.x) < (other.width + c.width) / 2 + gap &&
                    (!waitingForSpace || (!other.tagged && hypot(c.x - other.x, c.peakY - other.peakY) <= c.height / 2))
            }
            // 前衛の札が消えかけると候補から外れる。移動対象がなくても、空けた場所は主峰のために確保する。
            for (count in 0..lower.size) {
                val removed = lower.takeLast(count)
                val removedBoxes = removed.map { boxOf(it) }
                val areas = taken - removedBoxes.toSet()
                // ほかの待っている山のために空けた場所も避ける。同じ場所を取り合うと、どちらも出せなくなる。
                val placed = place(listOf(i), 1, areas + (reserved - i).values)[i] ?: continue
                // 消えきるまでのあいだ、空けた場所をほかの新しい札に取られないようにする。
                val spot = box(i, placed.bottom)
                reserved[i] = spot
                taken.clear()
                taken += areas
                // 外して試した札のうち、決まった場所に重ならないものは、そのまま残す。
                val (blocking, clear) = removed.partition { !free(spot, listOf(boxOf(it))) }
                taken += clear.map { boxOf(it) }
                for (j in blocking) {
                    val other = place(listOf(j), 1, taken + reserved.values + removedBoxes + unsettled())[j]
                    if (other != null) {
                        move(j, other)
                        entries.getValue(ids[j]).yielded = true
                        taken += boxOf(j)
                    } else {
                        entries.getValue(ids[j]).run { leaving = true; evicted = true }
                    }
                }
                break
            }
        }

        // 新しい札は、消しかけの札と、滑っている途中の札も避けて置く。
        val fading = unsettled()
        for (i in fresh) {
            val placed = place(listOf(i), 1, taken + fading + (reserved - i).values)[i] ?: continue
            entries[ids[i]] = Entry(placed.bottom - candidates[i].bottom, placed.pointer).apply {
                if (showFirstImmediately) alpha = 1.0
            }
            taken += box(i, placed.bottom)
        }
        if (entries.isNotEmpty()) showFirstImmediately = false
        blocked = fresh.filter { !entries.containsKey(ids[it]) }.associate { ids[it] to (blocked[ids[it]] ?: nowMs) }

        // 上限からあふれた分は、出す順が後の札から、しばらく残して消す。
        val extra = active.filter { it !in ideal && !entries.getValue(ids[it]).leaving }
        val excess = max(0, ideal.size + extra.size - maxCount)
        val over = extra.takeLast(excess).toSet()
        for (i in active) {
            val entry = entries.getValue(ids[i])
            val since = if (i in over) entry.overSince ?: nowMs else null
            entry.overSince = since
            if (since != null && nowMs - since >= HOLD_MS) entry.leaving = true
        }

        // 待っても場所が空かない山だけが残っているときは、描き直しを止める。
        animating = rested.isNotEmpty() || passing.isNotEmpty() || blocked.values.any { nowMs - it < HOLD_MS } || entries.values.any {
            it.leaving || it.alpha < 1 || it.glide != 0.0 || it.overSince != null
        }
        return currentLabels(ids, candidates)
    }

    private fun currentLabels(ids: List<String>, candidates: List<PanoramaLabels.Candidate>): List<Shown> {
        return candidates.indices.mapNotNull { i ->
            entries[ids[i]]?.let { Shown(i, candidates[i].bottom + it.offset + it.glide, it.pointer, it.alpha) }
        }
    }

    /** 前回から [dtMs] たって [nowMs] になった分だけ、濃さと滑らせている位置を進める。 */
    private fun advance(nowMs: Long, dtMs: Long) {
        val step = dtMs.toDouble() / FADE_MS
        for (entry in entries.values) {
            entry.alpha = if (entry.leaving) entry.alpha - step else min(1.0, entry.alpha + step)
            entry.glide *= exp(-dtMs / GLIDE_MS)
            if (abs(entry.glide) < 0.5) entry.glide = 0.0
        }
        val gone = entries.filterValues { it.leaving && it.alpha <= SLACK }
        for ((id, entry) in gone) {
            entries -= id
            if (entry.evicted || entry.overSince != null) rested[id] = nowMs
        }
    }

    companion object {
        /** 札が出きる・消えきるまでの時間(ミリ秒)。 */
        const val FADE_MS = 300L

        /** 上限からあふれた札を残す時間、場所をふさがれた山を待たせる時間、消した山を出し直さない時間(ミリ秒)。 */
        const val HOLD_MS = 2000L

        /** 今の速さで動くと、これより早く(ミリ秒)画面から出る山は、新しく出さない。 */
        const val MIN_SHOWN_MS = 600.0

        /** 札を滑らせる速さ。この時間(ミリ秒)で残りのずれが約 1/3 になる。 */
        private const val GLIDE_MS = 80.0

        /** 札の動く速さをならす時間(ミリ秒)。 */
        private const val SPEED_MS = 100.0

        /** 計算の誤差で、ちょうど gap だけ離れた札を重なっている、消えきった札をまだ見えているとみなさないための余裕。 */
        private const val SLACK = 1e-6
    }
}
