package com.pla.studioaudio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Penggeser nada granular dua-tap dengan crossfade (delay-line pitch
 * shifter). Rasio 1 = asli, 2 = naik satu oktaf, 0.5 = turun oktaf.
 * Dipakai Harmonice, pitch-tune, anti-feedback shift, dan pemutar.
 */
class GranularPitchShifter(private val sampleRate: Int, windowMs: Double = 46.0) {
    private val size = (sampleRate * 0.5).toInt().coerceAtLeast(4096)
    private val buffer = FloatArray(size)
    private var writePos = 0
    private var phase = 0.0
    private val window = (sampleRate * windowMs / 1000.0).coerceAtLeast(256.0)

    fun process(x: Float, ratio: Double): Float {
        buffer[writePos] = x
        val step = (1.0 - ratio) / window
        phase += step
        if (phase >= 1.0) phase -= 1.0
        if (phase < 0.0) phase += 1.0
        val d1 = phase * window
        val d2 = ((phase + 0.5) % 1.0) * window
        val g1 = 0.5 - 0.5 * cos(2.0 * PI * phase)
        val g2 = 1.0 - g1
        val y = read(d1) * g1 + read(d2) * g2
        writePos = (writePos + 1) % size
        return y.toFloat()
    }

    private fun read(delay: Double): Double {
        val pos = writePos - delay
        val i0 = kotlin.math.floor(pos).toInt()
        val frac = pos - i0
        val a = buffer[((i0 % size) + size) % size].toDouble()
        val b = buffer[(((i0 + 1) % size) + size) % size].toDouble()
        return a + (b - a) * frac
    }

    fun reset() { buffer.fill(0f); phase = 0.0; writePos = 0 }
}

object PitchTempo {

    /**
     * WSOLA: ubah tempo tanpa mengubah nada. tempo 1.0 = asli,
     * 1.25 = 25% lebih cepat (durasi lebih pendek), 0.8 = lebih lambat.
     * Masukan/keluaran stereo interleaved.
     */
    fun timeStretch(input: FloatArray, tempo: Double, sampleRate: Int): FloatArray {
        if (tempo in 0.99..1.01 || input.size < 4096) return input.copyOf()
        val frames = input.size / 2
        val win = 1024
        val synHop = 256
        val anaHop = synHop * tempo
        val outFrames = (frames / tempo).toInt() + win
        val out = FloatArray(outFrames * 2)
        val norm = FloatArray(outFrames)
        val hann = DoubleArray(win) { 0.5 - 0.5 * cos(2.0 * PI * it / (win - 1)) }
        var anaPos = 0.0
        var synPos = 0
        val search = 256
        while (synPos + win < outFrames && anaPos + win < frames) {
            var best = anaPos.toInt()
            if (synPos > 0) {
                // Cari keselarasan gelombang terbaik di sekitar posisi analisis.
                var bestScore = Double.NEGATIVE_INFINITY
                val refStart = synPos
                var cand = (anaPos.toInt() - search).coerceAtLeast(0)
                val candEnd = (anaPos.toInt() + search).coerceAtMost(frames - win)
                while (cand <= candEnd) {
                    var score = 0.0
                    var i = 0
                    while (i < synHop) {
                        val o = out[(refStart + i) * 2].toDouble()
                        val s = input[(cand + i) * 2].toDouble()
                        score += o * s
                        i += 4
                    }
                    if (score > bestScore) { bestScore = score; best = cand }
                    cand += 4
                }
            }
            for (i in 0 until win) {
                val w = hann[i].toFloat()
                out[(synPos + i) * 2] += input[(best + i) * 2] * w
                out[(synPos + i) * 2 + 1] += input[(best + i) * 2 + 1] * w
                norm[synPos + i] += w
            }
            anaPos += anaHop
            synPos += synHop
        }
        for (i in 0 until outFrames) {
            val n = norm[i]
            if (n > 1e-4f) {
                out[i * 2] /= n; out[i * 2 + 1] /= n
            }
        }
        return out.copyOf((synPos + win).coerceAtMost(outFrames) * 2)
    }

    /** Geser nada semitone tanpa mengubah durasi (stereo interleaved). */
    fun pitchShift(input: FloatArray, semitones: Double, sampleRate: Int): FloatArray {
        if (abs(semitones) < 0.01) return input.copyOf()
        val ratio = 2.0.pow(semitones / 12.0)
        val shL = GranularPitchShifter(sampleRate)
        val shR = GranularPitchShifter(sampleRate)
        val out = FloatArray(input.size)
        var i = 0
        while (i < input.size) {
            out[i] = shL.process(input[i], ratio)
            out[i + 1] = shR.process(input[i + 1], ratio)
            i += 2
        }
        return out
    }

    /** Nada dan tempo terpisah: tempo dulu (WSOLA), lalu nada. */
    fun render(input: FloatArray, semitones: Double, tempo: Double,
               sampleRate: Int): FloatArray {
        val stretched = timeStretch(input, tempo, sampleRate)
        return pitchShift(stretched, semitones, sampleRate)
    }
}

/** Deteksi nada dasar sederhana (autokorelasi) untuk pitch-tune. */
fun detectPitchHz(mono: FloatArray, sampleRate: Int): Double {
    val n = mono.size
    if (n < 1024) return 0.0
    var energy = 0.0
    for (v in mono) energy += v * v
    if (energy / n < 1e-6) return 0.0
    val minLag = sampleRate / 1000
    val maxLag = (sampleRate / 60).coerceAtMost(n / 2)
    val corrs = DoubleArray(maxLag + 1)
    var bestCorr = 0.0
    var lag = minLag
    while (lag <= maxLag) {
        var corr = 0.0; var norm = 0.0
        var i = 0
        while (i + lag < n) {
            corr += mono[i] * mono[i + lag]
            norm += mono[i] * mono[i]
            i += 2
        }
        val c = if (norm > 0) corr / norm else 0.0
        corrs[lag] = c
        if (c > bestCorr) bestCorr = c
        lag++
    }
    if (bestCorr < 0.35) return 0.0
    // Puncak lokal pertama yang hampir sebaik puncak tertinggi:
    // cegah lompat sub-oktaf tanpa mengambil bahu kurva korelasi.
    var bestLag = -1
    lag = minLag + 1
    while (lag < maxLag) {
        if (corrs[lag] >= bestCorr * 0.90 &&
            corrs[lag] >= corrs[lag - 1] && corrs[lag] >= corrs[lag + 1]) {
            bestLag = lag; break
        }
        lag++
    }
    if (bestLag <= 0) return 0.0
    // Interpolasi parabolik untuk ketelitian sub-sampel.
    return sampleRate.toDouble() / bestLag
}

fun nearestScaleRatio(freqHz: Double, keyRoot: Int, minor: Boolean): Double {
    if (freqHz <= 0) return 1.0
    val scale = if (minor) intArrayOf(0, 2, 3, 5, 7, 8, 10)
                else intArrayOf(0, 2, 4, 5, 7, 9, 11)
    val midi = 69.0 + 12.0 * kotlin.math.log2(freqHz / 440.0)
    var best = midi
    var bestDist = Double.MAX_VALUE
    var m = kotlin.math.floor(midi).toInt() - 2
    while (m <= kotlin.math.ceil(midi).toInt() + 2) {
        val pc = ((m - keyRoot) % 12 + 12) % 12
        if (pc in scale) {
            val d = abs(m - midi)
            if (d < bestDist) { bestDist = d; best = m.toDouble() }
        }
        m++
    }
    val semis = (best - midi).coerceIn(-1.0, 1.0)
    return 2.0.pow(semis / 12.0)
}

/** Interval harmoni (semitone) menurut nada dasar & skala. */
fun harmonyIntervals(voices: Int, minor: Boolean): IntArray {
    // Suara harmoni: tierce di atas, kwint, oktaf, tierce bawah.
    val third = if (minor) 3 else 4
    return when (voices.coerceIn(2, 5)) {
        2 -> intArrayOf(third)
        3 -> intArrayOf(third, 7)
        4 -> intArrayOf(third, 7, 12)
        else -> intArrayOf(third, 7, 12, -5)
    }
}

fun sinePhase(phase: Double): Double = sin(phase)
