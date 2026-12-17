package com.pla.studioaudio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

fun dbToLin(db: Double): Double = 10.0.pow(db / 20.0)
fun linToDb(lin: Double): Double =
    if (lin <= 1e-9) -180.0 else 20.0 * kotlin.math.log10(lin)

/** Biquad RBJ satu kanal. Koefisien dihitung ulang hanya saat berubah. */
class Biquad(private val sampleRate: Int) {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0
    private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0
    private var y1 = 0.0; private var y2 = 0.0

    fun setPeaking(freq: Double, gainDb: Double, q: Double) {
        val a = dbToLin(gainDb / 2.0)
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q.coerceAtLeast(0.1))
        val cw = cos(w)
        norm(1 + alpha * a, -2 * cw, 1 - alpha * a, 1 + alpha / a, -2 * cw, 1 - alpha / a)
    }

    fun setLowShelf(freq: Double, gainDb: Double, q: Double = 0.707) {
        val a = dbToLin(gainDb / 2.0)
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q)
        val cw = cos(w); val sq = 2.0 * sqrt(a) * alpha
        norm(
            a * ((a + 1) - (a - 1) * cw + sq), 2 * a * ((a - 1) - (a + 1) * cw),
            a * ((a + 1) - (a - 1) * cw - sq), (a + 1) + (a - 1) * cw + sq,
            -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - sq
        )
    }

    fun setHighShelf(freq: Double, gainDb: Double, q: Double = 0.707) {
        val a = dbToLin(gainDb / 2.0)
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q)
        val cw = cos(w); val sq = 2.0 * sqrt(a) * alpha
        norm(
            a * ((a + 1) + (a - 1) * cw + sq), -2 * a * ((a - 1) + (a + 1) * cw),
            a * ((a + 1) + (a - 1) * cw - sq), (a + 1) - (a - 1) * cw + sq,
            2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - sq
        )
    }

    fun setLowPass(freq: Double, q: Double = 0.707) {
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q); val cw = cos(w)
        norm((1 - cw) / 2, 1 - cw, (1 - cw) / 2, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun setHighPass(freq: Double, q: Double = 0.707) {
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q); val cw = cos(w)
        norm((1 + cw) / 2, -(1 + cw), (1 + cw) / 2, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun setBandPass(freq: Double, q: Double) {
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q); val cw = cos(w)
        norm(alpha, 0.0, -alpha, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun setNotch(freq: Double, q: Double = 18.0) {
        val w = 2.0 * PI * freq.coerceIn(10.0, sampleRate / 2.0 - 10.0) / sampleRate
        val alpha = sin(w) / (2.0 * q); val cw = cos(w)
        norm(1.0, -2 * cw, 1.0, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun setIdentity() { b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0 }

    private fun norm(nb0: Double, nb1: Double, nb2: Double,
                     na0: Double, na1: Double, na2: Double) {
        b0 = nb0 / na0; b1 = nb1 / na0; b2 = nb2 / na0
        a1 = na1 / na0; a2 = na2 / na0
    }

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }
}

/** Pasangan biquad stereo dengan koefisien sama. */
class StereoBiquad(sampleRate: Int) {
    val left = Biquad(sampleRate)
    val right = Biquad(sampleRate)
    fun both(block: (Biquad) -> Unit) { block(left); block(right) }
}

/** Satu kutub lowpass sederhana untuk peredaman/karakter. */
class OnePole(private val sampleRate: Int) {
    private var z = 0.0
    private var coeff = 0.0
    fun setCutoff(freq: Double) {
        coeff = 1.0 - kotlin.math.exp(-2.0 * PI * freq.coerceIn(10.0, 20000.0) / sampleRate)
    }
    fun process(x: Double): Double { z += coeff * (x - z); return z }
    fun reset() { z = 0.0 }
}
