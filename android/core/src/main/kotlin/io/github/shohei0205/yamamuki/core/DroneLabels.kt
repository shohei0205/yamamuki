// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 飛行ベンチマークでの、山名の札の出し入れ。眺望([PanoramaLabelTracker])と違い、見下ろすと地平線が画面の上に寄り、
 * 山頂も奥行きの方向に重なって動くので、どの山の名前か分かるよう、札は必ず山頂の真上に置く。
 * 置けない山の札は出さない。点滅しないよう、一度出した札は優先し、消した札はしばらく出し直さない。
 * iOS の DroneLabels と同じ(iOS では空撮の動画にも使う)。
 */
class DroneLabels(private val timing: Timing = Timing.VIDEO) {
    /** 出したい札。[x]・[y] は山頂の画面での位置。[priority] が大きいほど先に出す。[visible] は手前の地形に隠れずに見えているか。 */
    data class Candidate(
        val id: String, val x: Double, val y: Double, val width: Double, val height: Double, val priority: Double, val visible: Boolean = true,
    )

    /** 描く札。[index] は候補の番号、[bottom] は札の下端。 */
    data class Shown(val index: Int, val bottom: Double, val alpha: Double)

    /**
     * 札の出し入れにかける時間(秒)。[rest] は消した札を出し直すまでの時間。[hold] は、出した札を、後から見えてきた山に場所や数の枠を
     * 譲らずに残す時間([HOLD] 倍を超える目立つ山には譲る)。今の動きで [minShown] より早く画面から出る山は、新しく出さない。
     * 手前の尾根に見え隠れする遠くの山で点滅しないよう、[appear] だけ見え続けてから出し、隠れても [hidden] だけは残す。
     */
    class Timing(val fade: Double, val rest: Double, val hold: Double, val minShown: Double, val appear: Double, val hidden: Double) {
        companion object {
            /** 動画。落ち着いて読めるよう、ゆっくり出し入れする。 */
            val VIDEO = Timing(fade = 0.4, rest = 4.0, hold = 4.0, minShown = 1.5, appear = 1.0, hidden = 1.5)

            /** 指で回す画面。止めたらすぐに読めるよう、早く出し入れする。 */
            val LIVE = Timing(fade = 0.2, rest = 0.6, hold = 1.5, minShown = 0.3, appear = 0.15, hidden = 0.5)
        }
    }

    /**
     * [lift] は山頂から札の下端までの高さ、[glide] はそこへ滑っている途中のずれ、[since] は出した時刻。
     * [rests] は、消えたあと、しばらく出し直さないか。画面の端に出て消えた札は、戻ったらすぐに出し直す。
     */
    private class Entry(var lift: Double, var alpha: Double, val since: Double) {
        var glide = 0.0
        var leaving = false
        var rests = true
    }

    /** 見え始めた時刻と、最後に見えた時刻。 */
    private class Sight(val since: Double, val last: Double)

    private val entries = HashMap<String, Entry>()
    private val rested = HashMap<String, Double>()
    private val sight = HashMap<String, Sight>()
    private var last: Double? = null

    /** 前のコマでの山頂の位置。 */
    private var lastPoints = emptyMap<String, Candidate>()

    /** 札を出しているか(消えかけは含まない)。 */
    fun isShown(id: String): Boolean = entries[id]?.leaving == false

    /** 札を描いているか(消えかけも含む)。 */
    fun isDrawn(id: String): Boolean = id in entries

    /** 時刻 [time](秒)の札。[avoid] には、札も山頂も重ねない所を渡す。 */
    fun update(time: Double, candidates: List<Candidate>, width: Double, height: Double, maxCount: Int, avoid: List<PanoramaLabels.Area>): List<Shown> {
        val dt = last?.let { max(0.0, time - it) }
        last = time
        rested.values.removeAll { time - it >= timing.rest }
        // 画面の外へ出た山は、すぐに忘れる。
        val known = candidates.mapTo(HashSet()) { it.id }
        entries.keys.retainAll(known)
        for (c in candidates) {
            if (c.visible) sight[c.id] = Sight(if (dt == null) time - timing.appear else sight[c.id]?.since ?: time, time)
        }
        // 出していない山は、一度でも隠れたら数え直す。
        sight.entries.removeAll { (id, seen) -> id !in known || time - seen.last > if (isShown(id)) timing.hidden else 0.0 }

        fun rank(c: Candidate): Double {
            val entry = entries[c.id]
            if (entry == null || entry.leaving) return c.priority
            return c.priority * if (time - entry.since < timing.hold) HOLD else KEEP
        }
        val order = candidates.map { it to rank(it) }.sortedByDescending { it.second }.map { it.first }
        // 前のコマで描いた札の、今の位置。消えかけと、滑っている途中も含む。
        val drawn = candidates.mapNotNull { c -> entries[c.id]?.let { c.id to box(c, it.lift + it.glide) } }
        val taken = ArrayList(avoid)
        // 札で隠さない山頂。
        val summits = ArrayList<Candidate>()
        for (c in order) {
            val entry = entries[c.id]
            val stays = isShown(c.id)
            val point = PanoramaLabels.Area(c.x, c.y, c.x, c.y)

            /** 山頂が横に [dx]、縦に [dy] 動くと、ほかの札が無くても、画面に置く所が無いか。 */
            fun outside(dx: Double = 0.0, dy: Double = 0.0): Boolean {
                fun moved(a: PanoramaLabels.Area) = PanoramaLabels.Area(a.left + dx, a.top + dy, a.right + dx, a.bottom + dy)
                return avoid.any { meets(moved(point), it, 2.0) } || LIFTS.none { lift ->
                    val b = moved(box(c, lift))
                    b.left >= 0 && b.right <= width && b.top >= 0 && c.y + dy <= height && avoid.none { meets(b, it, 1.0) }
                }
            }

            fun leavingSoon(): Boolean {
                val old = lastPoints[c.id]
                if (dt == null || dt <= 0 || old == null) return false
                return outside((c.x - old.x) / dt * timing.minShown, (c.y - old.y) / dt * timing.minShown)
            }

            fun leave() {
                if (!stays || entry == null) return
                entry.leaving = true
                entry.rests = !outside()
            }
            val seen = sight[c.id]
            if (seen == null || !(stays || time - seen.since >= timing.appear - 1e-9) || summits.size >= maxCount ||
                (entry != null && !stays) || c.id in rested || taken.any { meets(point, it, 2.0) }
            ) {
                leave()
                continue
            }
            // 新しく出す札は、少し内側に入ってから出す。端での行き来で点滅しないようにするため。
            val margin = if (stays) 0.0 else EDGE
            fun fits(lift: Double): Boolean {
                val b = box(c, lift)
                return b.left >= margin && b.right <= width - margin && b.top >= margin && c.y <= height - margin &&
                    taken.none { meets(b, it, if (stays) 1.0 else GAP) } &&
                    summits.none { it.x > b.left - 2 && it.x < b.right + 2 && it.y > b.top - 2 && it.y < b.bottom + 2 }
            }
            val lift = (if (entry != null) listOf(entry.lift) + LIFTS else LIFTS).firstOrNull(::fits)
            if (lift == null) {
                leave()
                continue
            }
            if (entry != null) {
                entry.glide += entry.lift - lift
                entry.lift = lift
            } else if (leavingSoon()) {
                continue
            } else if (drawn.none { (id, b) -> id != c.id && meets(box(c, lift), b, 1.0) }) {
                // 最初のコマでは、はじめから出しておく。
                entries[c.id] = Entry(lift, if (dt == null) 1.0 else 0.0, time)
            }
            // 場所を譲る札が消えきるまでは、場所だけ取っておき、重ねて出さない。
            taken += box(c, lift)
            summits += c
        }
        lastPoints = candidates.associateBy { it.id }
        val step = (dt ?: 0.0) / timing.fade
        val all = entries.entries.iterator()
        while (all.hasNext()) {
            val (id, entry) = all.next()
            entry.alpha = if (entry.leaving) entry.alpha - step else min(1.0, entry.alpha + step)
            entry.glide *= exp(-(dt ?: 0.0) / GLIDE_SECONDS)
            if (entry.leaving && entry.alpha <= 0) {
                all.remove()
                if (entry.rests) rested[id] = time
            }
        }
        return candidates.mapIndexedNotNull { i, c -> entries[c.id]?.let { Shown(i, c.y - it.lift - it.glide, it.alpha) } }
    }

    private fun box(c: Candidate, lift: Double) = PanoramaLabels.Area(c.x - c.width / 2, c.y - lift - c.height, c.x + c.width / 2, c.y - lift)

    private fun meets(a: PanoramaLabels.Area, b: PanoramaLabels.Area, gap: Double) =
        a.left < b.right + gap && b.left < a.right + gap && a.top < b.bottom + gap && b.top < a.bottom + gap

    private companion object {
        const val HOLD = 6.0
        const val GLIDE_SECONDS = 0.2

        /** 札の下端を置く、山頂からの高さ。低い方から試す。 */
        val LIFTS = listOf(10.0, 32.0, 54.0, 76.0)

        /** 札の間と、画面の端からの間。 */
        const val GAP = 5.0
        const val EDGE = 8.0

        /** 出している札の順を、この倍率で先にする。 */
        const val KEEP = 1.5
    }
}
