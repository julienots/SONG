package com.francois.dualsound.beats

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/** Sons générés par synthèse (aucun échantillon externe). */
enum class SynthType(val label: String, val melodic: Boolean) {
    KICK("Kick", false),
    SNARE("Caisse claire", false),
    CLAP("Clap", false),
    HAT("Charley", false),
    OPEN_HAT("Charley ouvert", false),
    RIM("Rim", false),
    BASS("Basse 808", true),
    PLUCK("Mélodie pluck", true),
    PAD("Nappe", true)
}

object DrumSynth {
    private val cache = HashMap<Pair<SynthType, Int>, Stereo>()

    @Synchronized
    fun sound(type: SynthType, midi: Int = 60): Stereo =
        cache.getOrPut(type to (if (type.melodic) midi else 0)) { render(type, midi) }

    private fun freqOf(midi: Int) = 440.0 * 2.0.pow((midi - 69) / 12.0)

    private fun render(type: SynthType, midi: Int): Stereo {
        val rnd = Random(type.ordinal * 1000 + midi)
        return when (type) {
            SynthType.KICK -> gen(0.5) { t ->
                val ph = 2 * PI * (45 * t + 110 * (1 - exp(-t * 28)) / 28)
                (tanh(1.6 * sin(ph) * exp(-t * 6.5)) + 0.3 * exp(-t * 400) * (rnd.nextDouble() * 2 - 1)) * 0.9
            }
            SynthType.SNARE -> {
                var lp = 0.0
                gen(0.25) { t ->
                    val n = rnd.nextDouble() * 2 - 1
                    lp += 0.4 * (n - lp)
                    (n - lp) * exp(-t * 18) * 0.6 + sin(2 * PI * 185 * t) * exp(-t * 30) * 0.5
                }
            }
            SynthType.CLAP -> gen(0.3) { t ->
                val n = rnd.nextDouble() * 2 - 1
                val bursts = listOf(0.0, 0.011, 0.022).sumOf { b -> if (t >= b) exp(-(t - b) * 180) else 0.0 }
                n * (bursts * 0.5 + exp(-t * 14) * 0.35) * (if (t < 0.03) 1.0 else 0.8)
            }
            SynthType.HAT -> hat(rnd, 0.06, 60.0)
            SynthType.OPEN_HAT -> hat(rnd, 0.35, 9.0)
            SynthType.RIM -> gen(0.08) { t ->
                (sin(2 * PI * 820 * t) * 0.6 + sin(2 * PI * 1650 * t) * 0.3) * exp(-t * 70)
            }
            SynthType.BASS -> {
                val f = freqOf(midi)
                gen(0.9) { t ->
                    val ph = 2 * PI * (f * t + f * 0.6 * (1 - exp(-t * 40)) / 40)
                    tanh(2.2 * sin(ph)) * 0.55 * exp(-t * 2.2) * minOf(1.0, t * 400)
                }
            }
            SynthType.PLUCK -> karplus(freqOf(midi), 0.8, rnd)
            SynthType.PAD -> {
                val f = freqOf(midi)
                val detune = doubleArrayOf(-0.08, 0.0, 0.07)
                gen(1.6, stereo = true) { t ->
                    var s = 0.0
                    for (d in detune) { val ff = f * 2.0.pow(d / 12); s += ((ff * t) % 1.0) * 2 - 1 }
                    val env = minOf(1.0, t * 4) * exp(-t * 1.2)
                    s * 0.12 * env
                }.also { SliceRenderer.lowpass(it, 1800.0) }
            }
        }
    }

    private fun hat(rnd: Random, len: Double, decay: Double): Stereo {
        var prev = 0.0
        return gen(len) { t ->
            val n = rnd.nextDouble() * 2 - 1
            val hp = n - prev; prev = n
            hp * 0.28 * exp(-t * decay)
        }
    }

    private fun karplus(freq: Double, len: Double, rnd: Random): Stereo {
        val n = (len * SR).toInt()
        val period = maxOf(2, (SR / freq).toInt())
        val buf = DoubleArray(period) { rnd.nextDouble() * 2 - 1 }
        val out = FloatArray(n)
        var idx = 0
        for (i in 0 until n) {
            val next = (idx + 1) % period
            val v = 0.5 * (buf[idx] + buf[next]) * 0.996
            out[i] = (buf[idx] * 0.45).toFloat()
            buf[idx] = v
            idx = next
        }
        val s = Stereo.mono(out)
        SliceRenderer.fade(s, 1, 60)
        return s
    }

    private inline fun gen(seconds: Double, stereo: Boolean = false, f: (Double) -> Double): Stereo {
        val n = (seconds * SR).toInt()
        val l = FloatArray(n)
        for (i in 0 until n) l[i] = f(i.toDouble() / SR).toFloat()
        val s = Stereo.mono(l)
        if (stereo) {
            // léger élargissement : on décale le canal droit de 12 ms
            val d = SR * 12 / 1000
            for (i in n - 1 downTo 0) s.r[i] = if (i >= d) l[i - d] else 0f
        }
        SliceRenderer.fade(s, 0, 8)
        return s
    }
}
