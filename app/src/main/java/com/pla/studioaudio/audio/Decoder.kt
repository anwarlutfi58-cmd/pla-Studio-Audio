package com.pla.studioaudio.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Dekode berkas musik ke PCM float stereo 48 kHz untuk pemutar. */
object Decoder {
    data class Result(val pcm: FloatArray, val sampleRate: Int, val seconds: Double)

    fun decode(context: Context, uri: Uri, targetRate: Int = 48000): Result {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) { trackIndex = i; format = f; break }
        }
        require(trackIndex >= 0 && format != null) { "Berkas tidak berisi audio" }
        val fmt = format!!
        extractor.selectTrack(trackIndex)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()

        val chunks = ArrayList<FloatArray>()
        var totalFrames = 0
        val maxFrames = targetRate * 60 * 12 // batas 12 menit
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        while (!outputDone && totalFrames < maxFrames) {
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(10000)
                if (inIndex >= 0) {
                    val inBuf = codec.getInputBuffer(inIndex)!!
                    val size = extractor.readSampleData(inBuf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size,
                            extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, 10000)
            if (outIndex >= 0) {
                val outBuf = codec.getOutputBuffer(outIndex)!!
                outBuf.order(ByteOrder.nativeOrder())
                val shorts = outBuf.asShortBuffer()
                val frames = info.size / 2 / channels.coerceAtLeast(1)
                val chunk = FloatArray(frames * 2)
                for (f in 0 until frames) {
                    val l = shorts.get(f * channels) / 32768f
                    val r = if (channels > 1) shorts.get(f * channels + 1) / 32768f else l
                    chunk[f * 2] = l; chunk[f * 2 + 1] = r
                }
                chunks.add(chunk)
                totalFrames += frames
                codec.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    outputDone = true
                }
            }
        }
        codec.stop(); codec.release(); extractor.release()

        val joined = FloatArray(totalFrames * 2)
        var pos = 0
        for (c in chunks) {
            System.arraycopy(c, 0, joined, pos, c.size)
            pos += c.size
        }
        val resampled = if (srcRate == targetRate) joined
                        else resample(joined, srcRate, targetRate)
        return Result(resampled, targetRate,
            resampled.size / 2.0 / targetRate)
    }

    private fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        val inFrames = input.size / 2
        val outFrames = (inFrames.toDouble() * to / from).toInt()
        val out = FloatArray(outFrames * 2)
        for (f in 0 until outFrames) {
            val srcPos = f.toDouble() * from / to
            val i0 = srcPos.toInt().coerceAtMost(inFrames - 1)
            val i1 = (i0 + 1).coerceAtMost(inFrames - 1)
            val frac = (srcPos - i0).toFloat()
            out[f * 2] = input[i0 * 2] * (1 - frac) + input[i1 * 2] * frac
            out[f * 2 + 1] = input[i0 * 2 + 1] * (1 - frac) + input[i1 * 2 + 1] * frac
        }
        return out
    }
}
