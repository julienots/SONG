package com.francois.dualsound.beats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.random.Random

class BeatsEngineTest {

    /** Fausse musique : kick sur chaque temps, charley sur les contretemps, une basse en La. */
    private fun fakeSong(bpm: Double, seconds: Int, offsetSec: Double = 0.2): Stereo {
        val song = Stereo.silent(SR * seconds)
        val beat = SR * 60.0 / bpm
        var t = offsetSec * SR
        var k = 0
        while (t < song.frames) {
            mixInto(song, DrumSynth.sound(SynthType.KICK), t.toInt(), 0.8f)
            mixInto(song, DrumSynth.sound(SynthType.HAT), (t + beat / 2).toInt(), 0.6f)
            if (k % 2 == 1) mixInto(song, DrumSynth.sound(SynthType.SNARE), t.toInt(), 0.6f)
            mixInto(song, DrumSynth.sound(SynthType.PLUCK, listOf(57, 60, 64, 57)[k % 4]), t.toInt(), 0.4f)
            t += beat; k++
        }
        return song
    }

    @Test
    fun detectsTempo() {
        for (bpm in listOf(90.0, 128.0, 140.0)) {
            val a = BeatAnalyzer.analyze(fakeSong(bpm, 20))
            println("attendu $bpm -> ${a.bpm} BPM, offset ${a.beatOffset / SR.toFloat()} s, ${a.onsets.size} attaques, ${a.keyName}")
            assertTrue("tempo $bpm détecté ${a.bpm}", abs(a.bpm - bpm) < 1.5)
            val beat = SR * 60.0 / bpm
            val phase = Math.floorMod((a.beatOffset - 0.2 * SR).toInt(), beat.toInt())
            assertTrue("phase $phase", phase < 0.06 * SR || beat - phase < 0.06 * SR)
            assertTrue(a.onsets.size > 20)
            assertEquals("La mineur", a.keyName)
        }
    }

    @Test
    fun slicesAndRenders() {
        val song = fakeSong(120.0, 10)
        val a = BeatAnalyzer.analyze(song)
        for (mode in SliceMode.values()) {
            val set = SliceSet.build(song.frames, mode, a, song.toMono())
            assertTrue("$mode : ${set.count}", set.count >= 2)
            assertEquals(0, set.cuts.first()); assertEquals(song.frames, set.cuts.last())
        }
        val set = SliceSet.build(song.frames, SliceMode.BEATS, a, song.toMono())
        assertTrue("environ 20 temps : ${set.count}", set.count in 18..22)
        val before = set.count
        assertTrue(set.addCut(set.start(3) + SR / 8))
        assertEquals(before + 1, set.count)
        assertTrue(set.removeCutNear(set.start(4)))
        assertEquals(before, set.count)

        set.params[2].apply { semitones = 12; reverse = true; stutter = 4; lowpass = 0.4f; echo = 0.5f }
        val plain = set.end(2) - set.start(2)
        val r = SliceRenderer.render(song, set, 2, a.bpm)
        assertTrue(r.frames > 0)
        assertTrue(r.l.all { it.isFinite() })
        set.params[2] = SliceParams(semitones = 12)
        assertEquals(plain / 2.0, SliceRenderer.render(song, set, 2, a.bpm).frames.toDouble(), 2.0)
    }

    @Test
    fun generatesAndExports() {
        val song = fakeSong(120.0, 8)
        val a = BeatAnalyzer.analyze(song)
        val set = SliceSet.build(song.frames, SliceMode.ONSETS, a, song.toMono())
        val p = Pattern().apply { bpm = a.bpm }
        val rnd = Random(1)
        for (style in BeatStyle.values()) {
            Generator.drums(p, style, rnd)
            Generator.remix(p, set, rnd)
            Generator.bass(p, a.keyRoot, a.keyMinor, rnd)
            Generator.melody(p, a.keyRoot, a.keyMinor, rnd)
            Generator.pad(p, a.keyRoot, a.keyMinor)
            val loop = SequencerRenderer.render(p, song, set)
            assertEquals((SR * 60.0 / a.bpm / 4 * STEPS).toInt(), loop.frames)
            var peak = 0f
            for (i in 0 until loop.frames) peak = maxOf(peak, abs(loop.l[i]))
            assertTrue("$style audible", peak > 0.05f)
            assertTrue(loop.l.all { it.isFinite() })
        }
        val out = ByteArrayOutputStream()
        WavWriter.write(out, Stereo.silent(1000))
        val bytes = out.toByteArray()
        assertEquals(44 + 4000, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4)); assertEquals("WAVE", String(bytes, 8, 4))
    }
}
