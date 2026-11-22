package com.francois.dualsound.beats

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow

/** Réglages d'un morceau découpé. */
data class SliceParams(
    var gain: Float = 1f,
    var semitones: Int = 0,
    var reverse: Boolean = false,
    var fadeInMs: Int = 2,
    var fadeOutMs: Int = 15,
    /** 0..1 : 1 = filtre coupé (son d'origine), 0 = très étouffé. */
    var lowpass: Float = 1f,
    /** Répète le début du morceau 1, 2, 4 ou 8 fois (effet « stutter »). */
    var stutter: Int = 1,
    /** 0..1 : écho calé sur le tempo. */
    var echo: Float = 0f
)

enum class SliceMode(val label: String) {
    ONSETS("Attaques (coups)"),
    HALF_BEATS("Demi-temps"),
    BEATS("Chaque temps"),
    BARS("Chaque mesure"),
    EQUAL16("16 parts égales")
}

/** La liste des coupes d'une musique et les réglages de chaque morceau. */
class SliceSet(val total: Int) {
    /** Points de coupe triés, toujours avec 0 et la fin. */
    var cuts: IntArray = intArrayOf(0, total)
        private set
    var params: MutableList<SliceParams> = mutableListOf(SliceParams())
        private set

    val count: Int get() = cuts.size - 1
    fun start(i: Int) = cuts[i]
    fun end(i: Int) = cuts[i + 1]
    fun indexAt(frame: Int): Int {
        for (i in 0 until count) if (frame < cuts[i + 1]) return i
        return count - 1
    }

    fun setCuts(points: List<Int>) {
        val minLen = SR / 40 // 25 ms
        val sorted = (points + listOf(0, total)).filter { it in 0..total }.sorted()
        val clean = ArrayList<Int>()
        for (p in sorted) if (clean.isEmpty() || p - clean.last() >= minLen) clean.add(p)
        if (clean.last() != total) { if (total - clean.last() < minLen && clean.size > 1) clean[clean.size - 1] = total else clean.add(total) }
        cuts = clean.toIntArray()
        params = MutableList(count) { SliceParams() }
    }

    fun addCut(frame: Int): Boolean {
        if (frame <= SR / 40 || frame >= total - SR / 40 || cuts.any { kotlin.math.abs(it - frame) < SR / 40 }) return false
        val idx = indexAt(frame)
        val keep = params[idx].copy()
        cuts = (cuts.toList() + frame).sorted().toIntArray()
        params.add(idx + 1, keep)
        return true
    }

    fun removeCutNear(frame: Int): Boolean {
        if (cuts.size <= 2) return false
        var best = -1; var dist = Int.MAX_VALUE
        for (i in 1 until cuts.size - 1) {
            val d = kotlin.math.abs(cuts[i] - frame)
            if (d < dist) { dist = d; best = i }
        }
        if (best < 0) return false
        cuts = cuts.filterIndexed { i, _ -> i != best }.toIntArray()
        params.removeAt(best)
        return true
    }

    companion object {
        fun build(total: Int, mode: SliceMode, analysis: AnalysisResult?, mono: FloatArray?): SliceSet {
            val set = SliceSet(total)
            val pts = ArrayList<Int>()
            val beat = analysis?.beatFrames ?: (SR * 0.5)
            val offset = analysis?.beatOffset ?: 0
            fun grid(step: Double) {
                var t = offset.toDouble()
                while (t - step > 0) t -= step
                while (t < total) {
                    val p = t.toInt()
                    pts.add(if (mono != null) BeatAnalyzer.snapToZero(mono, p, 120) else p)
                    t += step
                }
            }
            when (mode) {
                SliceMode.ONSETS -> analysis?.onsets?.let { pts.addAll(it.toList()) } ?: grid(beat)
                SliceMode.HALF_BEATS -> grid(beat / 2)
                SliceMode.BEATS -> grid(beat)
                SliceMode.BARS -> grid(beat * 4)
                SliceMode.EQUAL16 -> for (i in 1 until 16) pts.add(total * i / 16)
            }
            set.setCuts(pts)
            return set
        }
    }
}

object SliceRenderer {
    fun render(song: Stereo, set: SliceSet, index: Int, bpm: Float, extraSemitones: Int = 0): Stereo {
        val p = set.params[index]
        var s = song.copyRange(set.start(index), set.end(index))
        if (p.stutter > 1 && s.frames > p.stutter * 64) {
            val seg = s.frames / p.stutter
            val part = s.copyRange(0, seg)
            fade(part, 1, 4)
            val out = Stereo.silent(seg * p.stutter)
            for (k in 0 until p.stutter) mixInto(out, part, k * seg, 1f)
            s = out
        }
        if (p.reverse) { s.l.reverse(); s.r.reverse() }
        val semi = p.semitones + extraSemitones
        if (semi != 0) s = AudioDecoder.resample(s, 2.0.pow(semi / 12.0))
        if (p.lowpass < 0.99f) lowpass(s, 150.0 * (20000.0 / 150.0).pow(p.lowpass.toDouble()))
        if (p.echo > 0.01f) s = echo(s, (SR * 60.0 / bpm * 0.75).toInt(), p.echo)
        for (i in 0 until s.frames) { s.l[i] *= p.gain; s.r[i] *= p.gain }
        fade(s, p.fadeInMs, p.fadeOutMs)
        return s
    }

    fun fade(s: Stereo, inMs: Int, outMs: Int) {
        val fi = minOf(s.frames / 2, inMs * SR / 1000)
        val fo = minOf(s.frames / 2, outMs * SR / 1000)
        for (i in 0 until fi) { val g = i / fi.toFloat(); s.l[i] *= g; s.r[i] *= g }
        for (i in 0 until fo) { val g = i / fo.toFloat(); val k = s.frames - 1 - i; s.l[k] *= g; s.r[k] *= g }
    }

    fun lowpass(s: Stereo, cutoffHz: Double) {
        val a = (1 - exp(-2 * PI * cutoffHz / SR)).toFloat()
        var yl = 0f; var yr = 0f; var yl2 = 0f; var yr2 = 0f
        for (i in 0 until s.frames) {
            yl += a * (s.l[i] - yl); yr += a * (s.r[i] - yr)
            yl2 += a * (yl - yl2); yr2 += a * (yr - yr2)
            s.l[i] = yl2; s.r[i] = yr2
        }
    }

    /** Écho ping-pong (gauche/droite), 4 répétitions. */
    fun echo(s: Stereo, delay: Int, amount: Float): Stereo {
        val repeats = 4
        val out = Stereo.silent(s.frames + delay * repeats)
        mixInto(out, s, 0, 1f)
        var g = amount * 0.7f
        for (k in 1..repeats) {
            if (k % 2 == 1) mixInto(out, s, k * delay, g * 0.4f, g) else mixInto(out, s, k * delay, g, g * 0.4f)
            g *= 0.55f
        }
        return out
    }
}
