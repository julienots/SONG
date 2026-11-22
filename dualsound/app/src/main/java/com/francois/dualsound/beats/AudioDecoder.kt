package com.francois.dualsound.beats

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * Décode un fichier audio du téléphone (mp3, m4a, ogg, wav, flac…) en PCM stéréo 44,1 kHz.
 * Les morceaux trop longs sont tronqués à [MAX_SECONDS].
 */
object AudioDecoder {

    fun decode(context: Context, uri: Uri, onProgress: (Float) -> Unit = {}): Stereo {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                trackIndex = i; format = f; break
            }
        }
        require(trackIndex >= 0 && format != null) { "Aucune piste audio dans ce fichier" }
        extractor.selectTrack(trackIndex)

        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val maxFrames = srcRate.toLong() * MAX_SECONDS

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        var capacity = ((durationUs / 1_000_000.0 + 1) * srcRate).toLong().coerceIn(srcRate.toLong(), maxFrames).toInt()
        var outL = FloatArray(capacity)
        var outR = FloatArray(capacity)
        var count = 0
        var pcmFloat = false

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0 || count >= maxFrames) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIdx >= 0 -> {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        val bytesPerSample = if (pcmFloat) 4 else 2
                        val frames = info.size / (bytesPerSample * channels)
                        if (count + frames > capacity) {
                            capacity = minOf(maxFrames.toInt(), maxOf(capacity * 2, count + frames))
                            outL = outL.copyOf(capacity); outR = outR.copyOf(capacity)
                        }
                        val fb = if (pcmFloat) buf.asFloatBuffer() else null
                        val sb = if (!pcmFloat) buf.asShortBuffer() else null
                        for (f in 0 until frames) {
                            if (count >= capacity) break
                            var l: Float; var r: Float
                            if (fb != null) {
                                l = fb.get(f * channels); r = if (channels > 1) fb.get(f * channels + 1) else l
                            } else {
                                l = sb!!.get(f * channels) / 32768f
                                r = if (channels > 1) sb.get(f * channels + 1) / 32768f else l
                            }
                            outL[count] = l; outR[count] = r; count++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (durationUs > 0) onProgress((count.toFloat() / srcRate * 1_000_000f / durationUs).coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || count >= capacity && count >= maxFrames) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
        require(count > 0) { "Impossible de décoder ce fichier" }
        val raw = Stereo(outL.copyOf(count), outR.copyOf(count))
        return if (srcRate == SR) raw else resample(raw, srcRate.toDouble() / SR)
    }

    /** Ré-échantillonnage linéaire : ratio = vitesse de lecture (2.0 = une octave plus haut, deux fois plus court). */
    fun resample(s: Stereo, ratio: Double): Stereo {
        if (ratio == 1.0 || s.frames < 2) return Stereo(s.l.copyOf(), s.r.copyOf())
        val n = maxOf(1, (s.frames / ratio).toInt())
        val l = FloatArray(n); val r = FloatArray(n)
        for (i in 0 until n) {
            val pos = i * ratio
            val i0 = pos.toInt().coerceAtMost(s.frames - 1)
            val i1 = (i0 + 1).coerceAtMost(s.frames - 1)
            val t = (pos - i0).toFloat()
            l[i] = s.l[i0] + (s.l[i1] - s.l[i0]) * t
            r[i] = s.r[i0] + (s.r[i1] - s.r[i0]) * t
        }
        return Stereo(l, r)
    }
}
