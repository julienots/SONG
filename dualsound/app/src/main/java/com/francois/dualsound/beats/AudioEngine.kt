package com.francois.dualsound.beats

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * Petit moteur temps réel : une boucle (séquenceur), une « musique » longue et des sons ponctuels
 * (pads) mixés ensemble dans un seul AudioTrack.
 */
class AudioEngine {
    private class Voice(val sound: Stereo, val gain: Float, val tag: String?, var pos: Int = 0)

    private val lock = Object()
    private val voices = ArrayList<Voice>()
    private var loop: Stereo? = null
    private var loopGain = 1f
    @Volatile private var loopPos = 0
    @Volatile private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    /** Position actuelle de la boucle (échantillons) ou -1. */
    val loopPosition: Int get() = if (loop != null) loopPos else -1

    fun start() {
        if (running) return
        running = true
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(maxOf(minBuf, 4096 * 8))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        t.play()
        thread = Thread({ runLoop(t) }, "beats-audio").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun release() {
        running = false
        synchronized(lock) { lock.notifyAll() }
        thread?.join(500)
        thread = null
        track?.runCatching { stop(); release() }
        track = null
    }

    fun play(sound: Stereo, gain: Float = 1f, tag: String? = null, startPos: Int = 0) {
        synchronized(lock) {
            if (tag != null) voices.removeAll { it.tag == tag }
            voices.add(Voice(sound, gain, tag, startPos.coerceIn(0, sound.frames)))
            lock.notifyAll()
        }
    }

    fun stopTag(tag: String) = synchronized(lock) { voices.removeAll { it.tag == tag } }

    /** Position (en échantillons) de la voix [tag] en cours, ou -1. */
    fun positionOf(tag: String): Int = synchronized(lock) { voices.firstOrNull { it.tag == tag }?.pos ?: -1 }

    /** Lance une boucle. [startPos] permet de l'aligner sur une musique. */
    fun setLoop(sound: Stereo?, gain: Float = 1f, startPos: Int = -1) {
        synchronized(lock) {
            val old = loop
            loop = sound
            loopGain = gain
            if (sound != null) {
                loopPos = when {
                    startPos >= 0 -> startPos % sound.frames
                    old != null && old.frames > 0 -> ((loopPos.toLong() * sound.frames) / old.frames).toInt() % sound.frames
                    else -> 0
                }
            }
            lock.notifyAll()
        }
    }

    /** Lance une musique et une boucle parfaitement synchronisées. */
    fun playSongWithLoop(song: Stereo, songGain: Float, loopSound: Stereo, loopGain: Float, loopStart: Int, tag: String) {
        synchronized(lock) {
            voices.removeAll { it.tag == tag }
            voices.add(Voice(song, songGain, tag))
            loop = loopSound
            this.loopGain = loopGain
            loopPos = Math.floorMod(loopStart, loopSound.frames)
            lock.notifyAll()
        }
    }

    fun stopAll() = synchronized(lock) { voices.clear(); loop = null }

    private fun runLoop(t: AudioTrack) {
        val block = 512
        val buf = FloatArray(block * 2)
        while (running) {
            synchronized(lock) {
                while (running && voices.isEmpty() && loop == null) {
                    t.pause(); t.flush()
                    lock.wait(1000)
                    if (running && (voices.isNotEmpty() || loop != null)) t.play()
                }
                java.util.Arrays.fill(buf, 0f)
                loop?.let { lp ->
                    var p = loopPos
                    for (i in 0 until block) {
                        buf[2 * i] += lp.l[p] * loopGain; buf[2 * i + 1] += lp.r[p] * loopGain
                        p++; if (p >= lp.frames) p = 0
                    }
                    loopPos = p
                }
                val it = voices.iterator()
                while (it.hasNext()) {
                    val v = it.next()
                    val n = minOf(block, v.sound.frames - v.pos)
                    for (i in 0 until n) {
                        buf[2 * i] += v.sound.l[v.pos + i] * v.gain
                        buf[2 * i + 1] += v.sound.r[v.pos + i] * v.gain
                    }
                    v.pos += n
                    if (v.pos >= v.sound.frames) it.remove()
                }
            }
            if (!running) break
            for (i in buf.indices) buf[i] = softClip(buf[i])
            t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
        }
    }
}
