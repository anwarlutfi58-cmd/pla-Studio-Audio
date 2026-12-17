package com.pla.studioaudio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Analysis {

    /** FFT radix-2 in-place, mengembalikan magnitudo separuh spektrum. */
    fun magnitudeSpectrum(mono: FloatArray, offset: Int, size: Int): DoubleArray {
        val re = DoubleArray(size)
        val im = DoubleArray(size)
        for (i in 0 until size) {
            val w = 0.5 - 0.5 * cos(2.0 * PI * i / (size - 1))
            re[i] = (if (offset + i < mono.size) mono[offset + i].toDouble() else 0.0) * w
        }
        fft(re, im)
        return DoubleArray(size / 2) { sqrt(re[it] * re[it] + im[it] * im[it]) }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cwr = 1.0; var cwi = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cwr - im[i + k + len / 2] * cwi
                    val vi = re[i + k + len / 2] * cwi + im[i + k + len / 2] * cwr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nwr = cwr * wr - cwi * wi
                    cwi = cwr * wi + cwi * wr; cwr = nwr
                }
                i += len
            }
            len = len shl 1
        }
    }

    private val MAJOR_PROFILE = doubleArrayOf(
        6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR_PROFILE = doubleArrayOf(
        6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    data class KeyResult(val root: Int, val minor: Boolean, val confidence: Double)

    /** Deteksi nada dasar lagu dari kroma (profil Krumhansl-Schmuckler). */
    fun detectKey(mono: FloatArray, sampleRate: Int): KeyResult {
        val size = 4096
        val chroma = DoubleArray(12)
        var frames = 0
        var offset = 0
        while (offset + size <= mono.size && frames < 400) {
            val mag = magnitudeSpectrum(mono, offset, size)
            for (bin in 2 until mag.size) {
                val freq = bin.toDouble() * sampleRate / size
                if (freq < 50.0 || freq > 5000.0) continue
                val midi = 69.0 + 12.0 * kotlin.math.log2(freq / 440.0)
                val pc = ((kotlin.math.round(midi).toInt() % 12) + 12) % 12
                chroma[pc] += mag[bin]
            }
            offset += size
            frames++
        }
        var bestRoot = 0; var bestMinor = false; var bestScore = Double.NEGATIVE_INFINITY
        var secondScore = Double.NEGATIVE_INFINITY
        for (root in 0..11) {
            for (minor in booleanArrayOf(false, true)) {
                val profile = if (minor) MINOR_PROFILE else MAJOR_PROFILE
                var score = 0.0
                for (pc in 0..11) score += chroma[pc] * profile[(pc - root + 12) % 12]
                if (score > bestScore) {
                    secondScore = bestScore; bestScore = score
                    bestRoot = root; bestMinor = minor
                } else if (score > secondScore) secondScore = score
            }
        }
        val conf = if (bestScore > 0) (bestScore - secondScore) / bestScore else 0.0
        return KeyResult(bestRoot, bestMinor, conf.coerceIn(0.0, 1.0))
    }

    /** Deteksi tempo (BPM) dari selubung onset + autokorelasi. */
    fun detectTempoBpm(mono: FloatArray, sampleRate: Int): Double {
        val hop = 512
        val envSize = mono.size / hop
        if (envSize < 200) return 0.0
        val env = DoubleArray(envSize)
        var prev = 0.0
        for (i in 0 until envSize) {
            var e = 0.0
            for (k in 0 until hop) {
                val v = mono[i * hop + k].toDouble()
                e += v * v
            }
            e = sqrt(e / hop)
            env[i] = maxOf(0.0, e - prev)
            prev = e
        }
        val envRate = sampleRate.toDouble() / hop
        val minLag = (envRate * 60.0 / 200.0).toInt().coerceAtLeast(2)
        val maxLag = (envRate * 60.0 / 40.0).toInt().coerceAtMost(envSize / 2)
        var bestLag = 0; var best = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            var score = 0.0
            for (i in 0 until envSize - lag) score += env[i] * env[i + lag]
            // Kecenderungan ringan ke tempo tengah agar tidak melompat oktaf.
            val bpm = 60.0 * envRate / lag
            val weight = 1.0 - 0.15 * kotlin.math.abs(kotlin.math.log2(bpm / 110.0))
            score *= weight
            if (score > best) { best = score; bestLag = lag }
        }
        if (bestLag == 0) return 0.0
        return 60.0 * envRate / bestLag
    }

    val NOTE_NAMES = arrayOf(
        "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
}
