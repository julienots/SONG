package com.francois.dualsound.beats

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.tanh

/** Fréquence d'échantillonnage interne du studio. */
const val SR = 44100

/** Durée maximale importée (mémoire du téléphone). */
const val MAX_SECONDS = 240

/** Un son stéréo en flottants (-1..1). */
class Stereo(val l: FloatArray, val r: FloatArray) {
    val frames: Int get() = l.size
    val seconds: Float get() = frames / SR.toFloat()

    fun copyRange(start: Int, end: Int): Stereo {
        val s = start.coerceIn(0, frames)
        val e = end.coerceIn(s, frames)
        return Stereo(l.copyOfRange(s, e), r.copyOfRange(s, e))
    }

    companion object {
        fun silent(frames: Int) = Stereo(FloatArray(frames), FloatArray(frames))
        fun mono(data: FloatArray) = Stereo(data, data.copyOf())
    }
}

/** Mixage mono (moyenne G/D) pour l'analyse. */
fun Stereo.toMono(): FloatArray = FloatArray(frames) { (l[it] + r[it]) * 0.5f }

/** Limiteur doux : évite la saturation quand on additionne beaucoup de sons. */
fun softClip(x: Float): Float = if (abs(x) < 0.8f) x else (tanh(x.toDouble() * 1.1) / 1.1).toFloat()

/** Ramène le niveau crête à [target] si le son dépasse. */
fun Stereo.normalizeIfLoud(target: Float = 0.95f): Stereo {
    var peak = 0f
    for (i in 0 until frames) peak = max(peak, max(abs(l[i]), abs(r[i])))
    if (peak > target) {
        val g = target / peak
        for (i in 0 until frames) { l[i] *= g; r[i] *= g }
    }
    return this
}

/** Ajoute [src] dans [dst] à partir de [offset] (avec bouclage si [wrap]). */
fun mixInto(dst: Stereo, src: Stereo, offset: Int, gainL: Float, gainR: Float = gainL, maxLen: Int = src.frames, wrap: Boolean = false) {
    val n = minOf(src.frames, maxLen)
    val total = dst.frames
    if (total == 0) return
    for (i in 0 until n) {
        var p = offset + i
        if (wrap) { p %= total; if (p < 0) p += total } else if (p < 0 || p >= total) continue
        dst.l[p] += src.l[i] * gainL
        dst.r[p] += src.r[i] * gainR
    }
}

/** Écrit un fichier WAV 16 bits stéréo. [frames] fournit les échantillons par blocs. */
object WavWriter {
    fun write(out: OutputStream, totalFrames: Int, block: (start: Int, l: FloatArray, r: FloatArray, n: Int) -> Unit) {
        val dataBytes = totalFrames * 4
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2)
            putInt(SR); putInt(SR * 4); putShort(4); putShort(16)
            put("data".toByteArray()); putInt(dataBytes)
        }
        out.write(header.array())
        val chunk = 8192
        val l = FloatArray(chunk)
        val r = FloatArray(chunk)
        val bytes = ByteBuffer.allocate(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 0
        while (pos < totalFrames) {
            val n = minOf(chunk, totalFrames - pos)
            java.util.Arrays.fill(l, 0f); java.util.Arrays.fill(r, 0f)
            block(pos, l, r, n)
            bytes.clear()
            for (i in 0 until n) {
                bytes.putShort((softClip(l[i]).coerceIn(-1f, 1f) * 32767).toInt().toShort())
                bytes.putShort((softClip(r[i]).coerceIn(-1f, 1f) * 32767).toInt().toShort())
            }
            out.write(bytes.array(), 0, n * 4)
            pos += n
        }
        out.flush()
    }

    fun write(out: OutputStream, s: Stereo) = write(out, s.frames) { start, l, r, n ->
        System.arraycopy(s.l, start, l, 0, n)
        System.arraycopy(s.r, start, r, 0, n)
    }
}
