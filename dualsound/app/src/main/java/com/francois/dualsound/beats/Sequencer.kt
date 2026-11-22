package com.francois.dualsound.beats

import kotlin.random.Random

const val STEPS = 16
const val OFF = -1

sealed class SoundSource {
    data class Synth(val type: SynthType) : SoundSource()
    data class Slice(val index: Int) : SoundSource()

    val melodic: Boolean get() = this is Synth && type.melodic
}

class Track(
    var name: String,
    var source: SoundSource,
    /** OFF = silence ; sinon note MIDI (60 = hauteur d'origine pour un morceau découpé). */
    val steps: IntArray = IntArray(STEPS) { OFF },
    var volume: Float = 0.8f,
    var pan: Float = 0f
) {
    fun clear() = steps.fill(OFF)
    /** Un morceau ou une basse s'arrête quand le coup suivant de la même piste arrive. */
    val choke: Boolean get() = source is SoundSource.Slice || (source as? SoundSource.Synth)?.type == SynthType.BASS
}

class Pattern {
    val tracks = mutableListOf(
        Track("Kick", SoundSource.Synth(SynthType.KICK)),
        Track("Caisse", SoundSource.Synth(SynthType.SNARE)),
        Track("Clap", SoundSource.Synth(SynthType.CLAP), volume = 0.6f),
        Track("Charley", SoundSource.Synth(SynthType.HAT), volume = 0.6f)
    )
    var bpm = 120f
    /** 0..0.6 : décalage des contretemps. */
    var swing = 0f

    val stepFrames: Double get() = SR * 60.0 / bpm / 4
    val loopFrames: Int get() = (stepFrames * STEPS).toInt()

    fun clearAll() = tracks.forEach { it.clear() }

    /** Copie indépendante, pour rendre l'audio en arrière-plan pendant qu'on modifie la grille. */
    fun snapshot(): Pattern = Pattern().also { c ->
        c.tracks.clear()
        tracks.forEach { t -> c.tracks.add(Track(t.name, t.source, t.steps.copyOf(), t.volume, t.pan)) }
        c.bpm = bpm; c.swing = swing
    }
}

object SequencerRenderer {
    /** Rend une mesure de [pattern] en boucle parfaite (les queues reviennent au début). */
    fun render(pattern: Pattern, song: Stereo?, slices: SliceSet?, bpm: Float = pattern.bpm): Stereo {
        val stepFrames = SR * 60.0 / bpm / 4
        val loopFrames = (stepFrames * STEPS).toInt()
        val out = Stereo.silent(loopFrames)
        val sliceCache = HashMap<Pair<Int, Int>, Stereo>()
        for (track in pattern.tracks) {
            val hits = (0 until STEPS).filter { track.steps[it] != OFF }
            if (hits.isEmpty()) continue
            val gl = track.volume * minOf(1f, 1f - track.pan)
            val gr = track.volume * minOf(1f, 1f + track.pan)
            for ((k, step) in hits.withIndex()) {
                val note = track.steps[step]
                val sound: Stereo = when (val src = track.source) {
                    is SoundSource.Synth -> DrumSynth.sound(src.type, note)
                    is SoundSource.Slice -> {
                        if (song == null || slices == null || src.index >= slices.count) continue
                        sliceCache.getOrPut(src.index to note) {
                            SliceRenderer.render(song, slices, src.index, bpm, note - 60)
                        }
                    }
                }
                val start = stepStart(pattern.swing, stepFrames, step)
                var len = sound.frames
                if (track.choke) {
                    val nextStep = hits[(k + 1) % hits.size]
                    var dist = stepStart(pattern.swing, stepFrames, nextStep) - start
                    if (dist <= 0) dist += loopFrames
                    len = minOf(len, dist)
                }
                val piece = if (len < sound.frames) sound.copyRange(0, len).also { SliceRenderer.fade(it, 0, 6) } else sound
                mixInto(out, piece, start, gl, gr, wrap = true)
            }
        }
        return out
    }

    fun stepStart(swing: Float, stepFrames: Double, step: Int): Int {
        val swingShift = if (step % 2 == 1) swing * stepFrames * 0.5 else 0.0
        return (step * stepFrames + swingShift).toInt()
    }
}

enum class BeatStyle(val label: String, val bpm: Float) {
    TRAP("Trap", 140f), HOUSE("House", 124f), BOOMBAP("Boom bap", 90f),
    REGGAETON("Reggaeton", 95f), DRILL("Drill", 142f), RANDOM("Surprise", 0f)
}

/** Génération automatique : batterie, remix des morceaux, basse et mélodie dans la tonalité. */
object Generator {
    private val MINOR_PENTA = intArrayOf(0, 3, 5, 7, 10)
    private val MAJOR_PENTA = intArrayOf(0, 2, 4, 7, 9)

    private fun steps(s: String): IntArray = IntArray(STEPS) { if (it < s.length && s[it] == 'x') 60 else OFF }

    private fun track(p: Pattern, type: SynthType, name: String, vol: Float = 0.8f): Track =
        p.tracks.firstOrNull { (it.source as? SoundSource.Synth)?.type == type }
            ?: Track(name, SoundSource.Synth(type), volume = vol).also { p.tracks.add(it) }

    fun drums(p: Pattern, style: BeatStyle, rnd: Random = Random.Default) {
        val st = if (style == BeatStyle.RANDOM) BeatStyle.values().filter { it != BeatStyle.RANDOM }.random(rnd) else style
        val kick = track(p, SynthType.KICK, "Kick")
        val snare = track(p, SynthType.SNARE, "Caisse")
        val clap = track(p, SynthType.CLAP, "Clap", 0.6f)
        val hat = track(p, SynthType.HAT, "Charley", 0.6f)
        listOf(kick, snare, clap, hat).forEach { it.clear() }
        fun put(t: Track, s: String) = steps(s).copyInto(t.steps)
        fun sprinkle(t: Track, prob: Double) { for (i in 0 until STEPS) if (t.steps[i] == OFF && rnd.nextDouble() < prob) t.steps[i] = 60 }
        when (st) {
            BeatStyle.TRAP -> {
                put(kick, listOf("x......x..x.....", "x.....x...x..x..", "x..x......x.....").random(rnd))
                put(snare, "........x.......")
                put(clap, "........x.......")
                put(hat, "x.x.x.x.x.x.x.x."); sprinkle(hat, 0.3)
            }
            BeatStyle.HOUSE -> {
                put(kick, "x...x...x...x...")
                put(clap, "....x.......x...")
                put(hat, "..x...x...x...x."); sprinkle(hat, 0.1)
                val oh = track(p, SynthType.OPEN_HAT, "Ch. ouvert", 0.5f); oh.clear()
                if (rnd.nextBoolean()) put(oh, "..............x.")
            }
            BeatStyle.BOOMBAP -> {
                put(kick, listOf("x.....x...x.....", "x......xx.....x.", "x.x.......x..x..").random(rnd))
                put(snare, "....x.......x...")
                put(hat, "x.x.x.x.x.x.x.x.")
                p.swing = 0.35f
            }
            BeatStyle.REGGAETON -> {
                put(kick, "x...x...x...x...")
                put(snare, "...x..x....x..x.")
                val rim = track(p, SynthType.RIM, "Rim", 0.6f); rim.clear(); put(rim, "...x..x....x..x.")
                put(hat, "x.x.x.x.x.x.x.x.")
            }
            BeatStyle.DRILL -> {
                put(kick, listOf("x......x...x....", "x.........x..x..").random(rnd))
                put(snare, "......x.......x.")
                put(hat, "x..x..x.x..x..x."); sprinkle(hat, 0.12)
            }
            BeatStyle.RANDOM -> {}
        }
        // petite variation pour que chaque génération soit différente
        if (rnd.nextDouble() < 0.5) kick.steps[listOf(3, 7, 11, 13, 15).random(rnd)] = 60
        if (st != BeatStyle.BOOMBAP) p.swing = if (rnd.nextDouble() < 0.3) 0.15f else 0f
    }

    /** Remet des morceaux de la musique en rythme (chop). */
    fun remix(p: Pattern, slices: SliceSet?, rnd: Random = Random.Default) {
        p.tracks.removeAll { it.source is SoundSource.Slice }
        if (slices == null || slices.count == 0) return
        val chosen = (0 until slices.count).shuffled(rnd).take(minOf(3, slices.count))
        val used = BooleanArray(STEPS)
        for ((n, idx) in chosen.withIndex()) {
            val t = Track("Morceau ${idx + 1}", SoundSource.Slice(idx), volume = 0.9f, pan = listOf(0f, -0.3f, 0.3f)[n])
            val hitsWanted = 2 + rnd.nextInt(3)
            var placed = 0; var guard = 0
            while (placed < hitsWanted && guard++ < 50) {
                val s = if (n == 0 && placed == 0) 0 else rnd.nextInt(8) * 2 + if (rnd.nextDouble() < 0.2) 1 else 0
                if (!used[s]) { used[s] = true; t.steps[s] = 60 + if (rnd.nextDouble() < 0.15) listOf(-12, -5, 7, 12).random(rnd) else 0; placed++ }
            }
            p.tracks.add(t)
        }
    }

    fun bass(p: Pattern, root: Int, minor: Boolean, rnd: Random = Random.Default) {
        val t = track(p, SynthType.BASS, "Basse 808", 0.85f); t.clear()
        val scale = if (minor) MINOR_PENTA else MAJOR_PENTA
        val base = 36 + root // octave grave
        val kick = p.tracks.firstOrNull { (it.source as? SoundSource.Synth)?.type == SynthType.KICK }
        for (i in 0 until STEPS) {
            val onKick = kick?.steps?.get(i)?.let { it != OFF } ?: (i % 4 == 0)
            if (onKick || (i % 2 == 0 && rnd.nextDouble() < 0.12)) {
                val deg = if (i == 0) 0 else listOf(0, 0, 0, scale[3], scale[1], scale[4]).random(rnd)
                t.steps[i] = base + deg
            }
        }
        if (t.steps[0] == OFF) t.steps[0] = base
    }

    fun melody(p: Pattern, root: Int, minor: Boolean, rnd: Random = Random.Default) {
        val t = track(p, SynthType.PLUCK, "Mélodie", 0.55f); t.clear()
        val scale = if (minor) MINOR_PENTA else MAJOR_PENTA
        val base = 60 + root
        val motif = IntArray(8) { OFF }
        var deg = 0
        for (i in 0 until 8) if (i == 0 || rnd.nextDouble() < 0.45) {
            deg = (deg + listOf(-1, 1, 1, 2, -2, 0).random(rnd)).coerceIn(-2, 6)
            val oct = Math.floorDiv(deg, scale.size); val d = Math.floorMod(deg, scale.size)
            motif[i] = base + oct * 12 + scale[d]
        }
        for (i in 0 until 8) { t.steps[i] = motif[i]; t.steps[i + 8] = motif[i] }
        // variation sur la fin de la 2e moitié
        for (i in 12 until 16) if (t.steps[i] != OFF && rnd.nextDouble() < 0.5) {
            t.steps[i] = base + scale[rnd.nextInt(scale.size)] + if (rnd.nextBoolean()) 12 else 0
        }
    }

    fun pad(p: Pattern, root: Int, minor: Boolean) {
        val t = track(p, SynthType.PAD, "Nappe", 0.4f); t.clear()
        t.steps[0] = 48 + root
        t.steps[8] = 48 + root + if (minor) 3 else 4
    }
}
