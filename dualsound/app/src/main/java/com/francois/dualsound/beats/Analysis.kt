package com.francois.dualsound.beats

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AnalysisResult(
    val bpm: Float,
    /** Position (en échantillons) du premier temps détecté. */
    val beatOffset: Int,
    /** Débuts des attaques (coups de batterie, notes…) en échantillons. */
    val onsets: IntArray,
    val keyRoot: Int,   // 0 = Do … 11 = Si
    val keyMinor: Boolean
) {
    val beatFrames: Double get() = SR * 60.0 / bpm
    val keyName: String get() = NOTE_NAMES_FR[keyRoot] + if (keyMinor) " mineur" else " majeur"
}

val NOTE_NAMES_FR = arrayOf("Do", "Do#", "Ré", "Mib", "Mi", "Fa", "Fa#", "Sol", "Lab", "La", "Sib", "Si")

object BeatAnalyzer {
    private const val HOP = 512

    fun analyze(song: Stereo): AnalysisResult {
        val mono = song.toMono()
        val env = onsetEnvelope(mono)
        val (bpm, phaseHops) = estimateTempo(env)
        val onsets = pickOnsets(env, mono)
        val (root, minor) = KeyDetector.detect(mono)
        return AnalysisResult(bpm, (phaseHops * HOP).roundToInt(), onsets, root, minor)
    }

    /** Courbe « nouveauté » : hausse d'énergie (pondérée vers les aigus) d'une fenêtre à l'autre. */
    private fun onsetEnvelope(x: FloatArray): FloatArray {
        val n = x.size / HOP
        val env = FloatArray(n)
        var prevLow = 0.0; var prevHigh = 0.0
        var lp = 0f
        for (h in 0 until n) {
            var low = 0.0; var high = 0.0
            val base = h * HOP
            for (i in 0 until HOP) {
                val s = x[base + i]
                lp += 0.05f * (s - lp)          // passe-bas ~350 Hz
                val hp = s - lp
                low += lp * lp; high += hp * hp
            }
            val el = ln(1.0 + 1000.0 * low / HOP)
            val eh = ln(1.0 + 1000.0 * high / HOP)
            env[h] = (maxOf(0.0, el - prevLow) + 1.5 * maxOf(0.0, eh - prevHigh)).toFloat()
            prevLow = el; prevHigh = eh
        }
        return env
    }

    /** Autocorrélation + peigne pour trouver le tempo (70–180 BPM) et la phase du premier temps. */
    private fun estimateTempo(env: FloatArray): Pair<Float, Double> {
        if (env.size < 64) return 120f to 0.0
        val mean = env.average().toFloat()
        val e = FloatArray(env.size) { env[it] - mean }
        val hopsPerSec = SR.toDouble() / HOP
        val minLag = (hopsPerSec * 60 / 180).toInt()
        val maxLag = (hopsPerSec * 60 / 70).toInt() + 1
        var bestLag = minLag; var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            var s = 0.0
            for (i in 0 until e.size - lag) s += e[i] * e[i + lag]
            val bpm = 60 * hopsPerSec / lag
            val w = exp(-0.5 * (log2(bpm / 120.0) / 0.9).pow(2)) // préférence douce autour de 120
            val score = s * w
            if (score > bestScore) { bestScore = score; bestLag = lag }
        }
        val coarse = 60 * hopsPerSec / bestLag
        var best = coarse to 0.0
        var bestComb = Double.NEGATIVE_INFINITY
        var b = coarse - 3
        while (b <= coarse + 3) {
            val period = 60 * hopsPerSec / b
            val phases = (period * 2).toInt()
            for (p in 0 until phases) {
                val phase = p / 2.0
                var s = 0.0; var t = phase
                while (t < env.size - 1) {
                    val i = t.toInt(); val f = t - i
                    s += env[i] * (1 - f) + env[i + 1] * f
                    t += period
                }
                s /= (env.size / period)
                if (s > bestComb) { bestComb = s; best = b to phase }
            }
            b += 0.05
        }
        val bpm = (best.first * 10).roundToInt() / 10f
        return bpm to best.second
    }

    /** Détection des attaques par seuil adaptatif + recalage sur un passage par zéro. */
    private fun pickOnsets(env: FloatArray, mono: FloatArray): IntArray {
        val out = ArrayList<Int>()
        val win = (SR / HOP) / 2 // ~0,5 s de chaque côté
        val minGap = (0.09 * SR / HOP).toInt().coerceAtLeast(1)
        var last = -minGap
        for (i in 1 until env.size - 1) {
            if (env[i] < env[i - 1] || env[i] < env[i + 1]) continue
            val a = maxOf(0, i - win); val b = minOf(env.size, i + win)
            var sum = 0.0; var sq = 0.0
            for (k in a until b) { sum += env[k]; sq += env[k] * env[k] }
            val m = sum / (b - a); val sd = sqrt(maxOf(0.0, sq / (b - a) - m * m))
            if (env[i] > m + 1.2 * sd && env[i] > 0.05 && i - last >= minGap) {
                out.add(snapToZero(mono, maxOf(0, i * HOP - HOP / 2)))
                last = i
            }
        }
        return out.toIntArray()
    }

    fun snapToZero(x: FloatArray, pos: Int, radius: Int = 300): Int {
        var best = pos; var bestV = Float.MAX_VALUE
        for (p in maxOf(1, pos - radius) until minOf(x.size, pos + radius)) {
            if ((x[p - 1] <= 0f && x[p] >= 0f) || (x[p - 1] >= 0f && x[p] <= 0f)) {
                val v = abs(x[p]) + abs(p - pos) * 1e-5f
                if (v < bestV) { bestV = v; best = p }
            }
        }
        return best
    }
}

/** Tonalité : chromagramme (Goertzel) comparé aux profils de Krumhansl. */
object KeyDetector {
    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    fun detect(mono: FloatArray): Pair<Int, Boolean> {
        val ds = 4
        val rate = SR / ds.toDouble()
        val n = mono.size / ds
        if (n < 8192) return 0 to true
        val x = FloatArray(n) { i -> var s = 0f; for (k in 0 until ds) s += mono[i * ds + k]; s / ds }
        val win = 4096
        val windows = minOf(48, n / win)
        val step = (n - win) / maxOf(1, windows)
        val chroma = DoubleArray(12)
        val local = DoubleArray(12)
        for (w in 0 until windows) {
            val base = w * step
            local.fill(0.0)
            // à partir de Do3 (130 Hz) : en dessous, le kick et la sub-basse faussent le résultat
            for (midi in 48..95) {
                val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
                val coeff = 2 * cos(2 * PI * freq / rate)
                var s1 = 0.0; var s2 = 0.0
                for (i in 0 until win) {
                    val hann = 0.5 - 0.5 * cos(2 * PI * i / win)
                    val s0 = x[base + i] * hann + coeff * s1 - s2
                    s2 = s1; s1 = s0
                }
                val mag = s1 * s1 + s2 * s2 - coeff * s1 * s2
                local[midi % 12] += sqrt(maxOf(0.0, mag))
            }
            val total = local.sum()
            if (total > 1e-9) for (k in 0 until 12) chroma[k] += local[k] / total
        }
        var bestRoot = 0; var bestMinor = true; var best = Double.NEGATIVE_INFINITY
        for (root in 0 until 12) for (minor in listOf(false, true)) {
            val prof = if (minor) MINOR else MAJOR
            val c = correlation(DoubleArray(12) { chroma[(it + root) % 12] }, prof)
            if (c > best) { best = c; bestRoot = root; bestMinor = minor }
        }
        return bestRoot to bestMinor
    }

    private fun correlation(a: DoubleArray, b: DoubleArray): Double {
        val ma = a.average(); val mb = b.average()
        var num = 0.0; var da = 0.0; var db = 0.0
        for (i in a.indices) { num += (a[i] - ma) * (b[i] - mb); da += (a[i] - ma).pow(2); db += (b[i] - mb).pow(2) }
        return num / sqrt(da * db + 1e-12)
    }
}
