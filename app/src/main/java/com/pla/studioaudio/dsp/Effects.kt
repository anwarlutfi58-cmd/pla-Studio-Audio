package com.pla.studioaudio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/** Semua efek bekerja pada buffer stereo interleaved, di tempat. */
abstract class StereoFx(protected val sampleRate: Int) {
    abstract fun process(buf: FloatArray, frames: Int, p: Params)
    open fun reset() {}
}

class GraphicEq31(sr: Int) : StereoFx(sr) {
    private val bands = Array(31) { StereoBiquad(sr) }
    private var lastSig = Double.NaN
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        var sig = 0.0
        for (i in 0..30) sig += p.get("geq_$i") * (i + 1)
        if (sig != lastSig) {
            lastSig = sig
            for (i in 0..30) {
                val g = p.get("geq_$i")
                bands[i].both { it.setPeaking(Params.GEQ_FREQS[i], g, 4.32) }
            }
        }
        for (f in 0 until frames) {
            var l = buf[f * 2].toDouble(); var r = buf[f * 2 + 1].toDouble()
            for (b in bands) { l = b.left.process(l); r = b.right.process(r) }
            buf[f * 2] = l.toFloat(); buf[f * 2 + 1] = r.toFloat()
        }
    }
}

class ParametricEq(sr: Int) : StereoFx(sr) {
    private val bands = Array(5) { StereoBiquad(sr) }
    private var lastSig = Double.NaN
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        var sig = 0.0
        for (i in 1..5) sig += p.get("peq${i}_freq") + p.get("peq${i}_gain") * 7 +
            p.get("peq${i}_q") * 13
        if (sig != lastSig) {
            lastSig = sig
            for (i in 1..5) {
                val freq = p.get("peq${i}_freq"); val g = p.get("peq${i}_gain")
                val q = p.get("peq${i}_q")
                bands[i - 1].both {
                    when (i) {
                        1 -> it.setLowShelf(freq, g)
                        5 -> it.setHighShelf(freq, g)
                        else -> it.setPeaking(freq, g, q)
                    }
                }
            }
        }
        for (f in 0 until frames) {
            var l = buf[f * 2].toDouble(); var r = buf[f * 2 + 1].toDouble()
            for (b in bands) { l = b.left.process(l); r = b.right.process(r) }
            buf[f * 2] = l.toFloat(); buf[f * 2 + 1] = r.toFloat()
        }
    }
}

class Compressor(sr: Int) : StereoFx(sr) {
    private var env = 0.0
    var lastGainReductionDb = 0.0
        private set
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val thr = p.get("comp_thr"); val ratio = p.get("comp_ratio").coerceAtLeast(1.0)
        val attack = exp(-1.0 / (sampleRate * p.get("comp_attack").coerceAtLeast(0.1) / 1000.0))
        val release = exp(-1.0 / (sampleRate * p.get("comp_release").coerceAtLeast(1.0) / 1000.0))
        val makeup = dbToLin(p.get("comp_makeup"))
        for (f in 0 until frames) {
            val l = buf[f * 2].toDouble(); val r = buf[f * 2 + 1].toDouble()
            val level = maxOf(abs(l), abs(r))
            val coeff = if (level > env) attack else release
            env = coeff * env + (1 - coeff) * level
            val envDb = linToDb(env)
            val over = envDb - thr
            val grDb = if (over > 0) -over * (1.0 - 1.0 / ratio) else 0.0
            lastGainReductionDb = grDb
            val g = dbToLin(grDb) * makeup
            buf[f * 2] = (l * g).toFloat(); buf[f * 2 + 1] = (r * g).toFloat()
        }
    }
    override fun reset() { env = 0.0 }
}

class DeEsser(sr: Int) : StereoFx(sr) {
    private val bpL = Biquad(sr); private val bpR = Biquad(sr)
    private var env = 0.0
    private var lastFreq = Double.NaN
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val freq = p.get("de_freq")
        if (freq != lastFreq) {
            lastFreq = freq
            bpL.setBandPass(freq, 1.2); bpR.setBandPass(freq, 1.2)
        }
        val thr = dbToLin(p.get("de_thr"))
        val amount = p.get("de_amount") / 100.0
        val release = exp(-1.0 / (sampleRate * 0.06))
        for (f in 0 until frames) {
            val l = buf[f * 2].toDouble(); val r = buf[f * 2 + 1].toDouble()
            val sibilant = maxOf(abs(bpL.process(l)), abs(bpR.process(r)))
            env = if (sibilant > env) sibilant else release * env + (1 - release) * sibilant
            val over = if (env > thr) (env - thr) / (env + 1e-9) else 0.0
            val g = 1.0 - amount * over.coerceIn(0.0, 0.9)
            buf[f * 2] = (l * g).toFloat(); buf[f * 2 + 1] = (r * g).toFloat()
        }
    }
}

class Saturator(sr: Int) : StereoFx(sr) {
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val drive = 1.0 + p.get("sat_drive") / 100.0 * 9.0
        val mix = p.get("sat_mix") / 100.0
        val norm = 1.0 / tanh(drive * 0.7)
        for (i in 0 until frames * 2) {
            val x = buf[i].toDouble()
            val wet = tanh(x * drive) * norm * 0.8
            buf[i] = (x * (1 - mix) + wet * mix).toFloat()
        }
    }
}

/** Reverb Schroeder: 8 comb paralel + 4 allpass seri, stereo. */
class ReverbCore(private val sampleRate: Int) {
    private class Comb(size: Int) {
        val buf = FloatArray(size); var pos = 0; var store = 0.0
        fun process(x: Double, feedback: Double, damp: Double): Double {
            val y = buf[pos].toDouble()
            store = y * (1 - damp) + store * damp
            buf[pos] = (x + store * feedback).toFloat()
            pos = (pos + 1) % buf.size
            return y
        }
    }
    private class AllPass(size: Int) {
        val buf = FloatArray(size); var pos = 0
        fun process(x: Double): Double {
            val buffered = buf[pos].toDouble()
            val y = -x + buffered
            buf[pos] = (x + buffered * 0.5).toFloat()
            pos = (pos + 1) % buf.size
            return y
        }
    }
    private val combTunings = intArrayOf(1557, 1617, 1491, 1422, 1277, 1356, 1188, 1116)
    private val allpassTunings = intArrayOf(556, 441, 341, 225)
    private val scale = sampleRate / 44100.0
    private val combsL = combTunings.map { Comb((it * scale).toInt().coerceAtLeast(64)) }
    private val combsR = combTunings.map { Comb(((it + 23) * scale).toInt().coerceAtLeast(64)) }
    private val apsL = allpassTunings.map { AllPass((it * scale).toInt().coerceAtLeast(32)) }
    private val apsR = allpassTunings.map { AllPass(((it + 23) * scale).toInt().coerceAtLeast(32)) }

    /** Menghasilkan sinyal basah saja ke out (stereo interleaved). */
    fun processWet(buf: FloatArray, frames: Int, size01: Double, damp01: Double,
                   out: FloatArray) {
        val feedback = 0.70 + size01.coerceIn(0.0, 1.0) * 0.28
        val damp = damp01.coerceIn(0.0, 1.0) * 0.7
        for (f in 0 until frames) {
            val mono = (buf[f * 2] + buf[f * 2 + 1]) * 0.5 * 0.35
            var l = 0.0; var r = 0.0
            for (c in combsL) l += c.process(mono.toDouble(), feedback, damp)
            for (c in combsR) r += c.process(mono.toDouble(), feedback, damp)
            l /= combsL.size; r /= combsR.size
            for (a in apsL) l = a.process(l)
            for (a in apsR) r = a.process(r)
            out[f * 2] = l.toFloat(); out[f * 2 + 1] = r.toFloat()
        }
    }
}

class Reverb(sr: Int) : StereoFx(sr) {
    private val core = ReverbCore(sr)
    private var wetBuf = FloatArray(0)
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        if (wetBuf.size < frames * 2) wetBuf = FloatArray(frames * 2)
        core.processWet(buf, frames, p.get("rev_size") / 100.0,
            p.get("rev_damp") / 100.0, wetBuf)
        val wet = p.get("rev_wet") / 100.0
        for (i in 0 until frames * 2) buf[i] += (wetBuf[i] * wet).toFloat()
    }
}

class VocalDelay(sr: Int) : StereoFx(sr) {
    private val maxDelay = sr * 4
    private val lineL = FloatArray(maxDelay)
    private val lineR = FloatArray(maxDelay)
    private var pos = 0
    private val lpL = OnePole(sr); private val lpR = OnePole(sr)
    private val hpL = Biquad(sr); private val hpR = Biquad(sr)
    private var duckEnv = 0.0
    private var lastSig = Double.NaN

    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val timeMs = p.get("vd_time").coerceIn(20.0, 4000.0)
        val delayFrames = (sampleRate * timeMs / 1000.0).toInt().coerceIn(1, maxDelay - 1)
        val feedback = p.get("vd_feedback").coerceIn(0.0, 90.0) / 100.0
        val echo = p.get("vd_echo") / 100.0
        val duckAmt = p.get("vd_duck") / 100.0
        val pingpong = p.on("vd_pingpong")
        val send = if (p.on("vd_throw")) 1.0 else 0.0
        val sig = p.get("vd_lowcut") + p.get("vd_highcut") * 3
        if (sig != lastSig) {
            lastSig = sig
            hpL.setHighPass(p.get("vd_lowcut").coerceAtLeast(20.0))
            hpR.setHighPass(p.get("vd_lowcut").coerceAtLeast(20.0))
            lpL.setCutoff(p.get("vd_highcut")); lpR.setCutoff(p.get("vd_highcut"))
        }
        val duckRelease = exp(-1.0 / (sampleRate * 0.25))
        for (f in 0 until frames) {
            val inL = buf[f * 2].toDouble(); val inR = buf[f * 2 + 1].toDouble()
            val readPos = ((pos - delayFrames) % maxDelay + maxDelay) % maxDelay
            var wetL = lineL[readPos].toDouble()
            var wetR = lineR[readPos].toDouble()
            wetL = lpL.process(hpL.process(wetL))
            wetR = lpR.process(hpR.process(wetR))
            val level = maxOf(abs(inL), abs(inR))
            duckEnv = if (level > duckEnv) level
                      else duckRelease * duckEnv + (1 - duckRelease) * level
            val duckGain = 1.0 - duckAmt * (duckEnv * 2.0).coerceIn(0.0, 0.85)
            buf[f * 2] = (inL + wetL * echo * duckGain).toFloat()
            buf[f * 2 + 1] = (inR + wetR * echo * duckGain).toFloat()
            if (pingpong) {
                lineL[pos] = (inR * send + wetR * feedback).toFloat()
                lineR[pos] = (inL * send + wetL * feedback).toFloat()
            } else {
                lineL[pos] = (inL * send + wetL * feedback).toFloat()
                lineR[pos] = (inR * send + wetR * feedback).toFloat()
            }
            pos = (pos + 1) % maxDelay
        }
    }
    override fun reset() { lineL.fill(0f); lineR.fill(0f) }
}

class Harmonice(sr: Int) : StereoFx(sr) {
    private val shifters = Array(4) { GranularPitchShifter(sr) }
    private val leadShifter = GranularPitchShifter(sr)
    private val colorL = OnePole(sr); private val colorR = OnePole(sr)
    private var tuneRatio = 1.0
    private var blockCount = 0
    private val monoScratch = FloatArray(8192)

    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val wet = p.get("har_wet") / 100.0
        val gain = dbToLin(p.get("har_gain"))
        val doubler = p.idx("har_mode") == 1
        val voices = p.get("har_voices").toInt().coerceIn(2, 5)
        val minor = p.idx("har_scale") == 1
        val intervals = harmonyIntervals(voices, minor)
        val space = p.get("har_space") / 100.0
        colorL.setCutoff(800.0 + p.get("har_color") / 100.0 * 9000.0)
        colorR.setCutoff(800.0 + p.get("har_color") / 100.0 * 9000.0)

        // Pitch-tune: deteksi nada lead tiap beberapa blok, koreksi ke skala.
        if (p.on("har_pitchtune")) {
            blockCount++
            if (blockCount % 8 == 0 && frames <= monoScratch.size) {
                for (f in 0 until frames)
                    monoScratch[f] = (buf[f * 2] + buf[f * 2 + 1]) * 0.5f
                val hz = detectPitchHz(monoScratch.copyOf(frames), sampleRate)
                if (hz > 0) tuneRatio = nearestScaleRatio(hz, p.idx("har_key"), minor)
            }
        } else tuneRatio = 1.0

        for (f in 0 until frames) {
            var inL = buf[f * 2].toDouble(); var inR = buf[f * 2 + 1].toDouble()
            val mono = ((inL + inR) * 0.5).toFloat()
            if (p.on("har_pitchtune") && abs(tuneRatio - 1.0) > 0.001) {
                val corrected = leadShifter.process(mono, tuneRatio).toDouble()
                inL = corrected; inR = corrected
            } else {
                leadShifter.process(mono, 1.0)
            }
            var harmL = 0.0; var harmR = 0.0
            if (doubler) {
                // Doubler: dua suara unisono detune berlawanan, pan lebar.
                val up = shifters[0].process(mono, 2.0.pow(8.0 / 1200.0)).toDouble()
                val down = shifters[1].process(mono, 2.0.pow(-8.0 / 1200.0)).toDouble()
                harmL = up; harmR = down
            } else {
                val count = intervals.size
                for (v in 0 until count) {
                    val ratio = 2.0.pow(intervals[v] / 12.0)
                    val voice = shifters[v].process(mono, ratio).toDouble()
                    val pan = if (count == 1) 0.0
                              else -space + 2.0 * space * v / (count - 1)
                    harmL += voice * cos((pan + 1) * PI / 4)
                    harmR += voice * sin((pan + 1) * PI / 4)
                }
                val norm = 1.0 / kotlin.math.sqrt(count.toDouble())
                harmL *= norm; harmR *= norm
            }
            harmL = colorL.process(harmL); harmR = colorR.process(harmR)
            buf[f * 2] = ((inL + harmL * wet) * gain).toFloat()
            buf[f * 2 + 1] = ((inR + harmR * wet) * gain).toFloat()
        }
    }
}

class ImmerSib(sr: Int) : StereoFx(sr) {
    private val core = ReverbCore(sr)
    private var wetBuf = FloatArray(0)
    private val distL = OnePole(sr); private val distR = OnePole(sr)

    // Scene: ukuran ruang, redaman, lebar dasar, pantulan awal dasar.
    private val scenes = arrayOf(
        doubleArrayOf(0.85, 0.35, 0.9, 0.6),  // Concert Front Row XL
        doubleArrayOf(0.95, 0.45, 0.8, 0.5),  // Symphonic Palace
        doubleArrayOf(1.00, 0.55, 1.0, 0.35), // Arena
        doubleArrayOf(0.70, 0.50, 0.95, 0.45),// Cinema
        doubleArrayOf(0.60, 0.40, 0.7, 0.55), // Concert Hall
        doubleArrayOf(0.35, 0.60, 0.6, 0.7),  // Club
        doubleArrayOf(0.50, 0.45, 0.75, 0.5)  // Theater
    )
    val sceneNames = listOf(
        "Concert Front Row XL", "Symphonic Palace", "Arena", "Cinema",
        "Concert Hall", "Club", "Theater")

    override fun process(buf: FloatArray, frames: Int, p: Params) {
        if (wetBuf.size < frames * 2) wetBuf = FloatArray(frames * 2)
        val scene = scenes[p.idx("imm_scene").coerceIn(0, scenes.size - 1)]
        val width = p.get("imm_width") / 100.0 * scene[2]
        val distance = p.get("imm_distance") / 100.0
        val early = p.get("imm_early") / 100.0 * scene[3]
        val late = p.get("imm_late") / 100.0
        val spatial = p.get("imm_spatial") / 100.0
        val gain = dbToLin(p.get("imm_gain"))
        // Makin jauh: makin redup nada tinggi dan makin kecil sinyal kering.
        val cutoff = 16000.0 - distance * 11000.0
        distL.setCutoff(cutoff); distR.setCutoff(cutoff)
        core.processWet(buf, frames, scene[0], scene[1], wetBuf)
        for (f in 0 until frames) {
            var l = distL.process(buf[f * 2].toDouble())
            var r = distR.process(buf[f * 2 + 1].toDouble())
            // Lebar panggung lewat matriks Mid/Side.
            val mid = (l + r) * 0.5; val side = (l - r) * 0.5
            l = mid + side * (0.4 + width * 1.4)
            r = mid - side * (0.4 + width * 1.4)
            val dryGain = 1.0 - distance * 0.35
            val wetL = wetBuf[f * 2].toDouble(); val wetR = wetBuf[f * 2 + 1].toDouble()
            val roomGain = spatial * (early * 0.5 + late)
            buf[f * 2] = ((l * dryGain + wetL * roomGain) * gain).toFloat()
            buf[f * 2 + 1] = ((r * dryGain + wetR * roomGain) * gain).toFloat()
        }
    }
}

class EightD(sr: Int) : StereoFx(sr) {
    private var phase = 0.0
    private val lpL = OnePole(sr); private val lpR = OnePole(sr)
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val speedHz = p.get("d8_speed") / 100.0 // 0.01..1.00 Hz
        val depth = p.get("d8_depth") / 100.0
        val direction = if (p.idx("d8_direction") == 1) -1.0 else 1.0
        val mix = p.get("d8_mix") / 100.0
        for (f in 0 until frames) {
            phase += 2.0 * PI * speedHz * direction / sampleRate
            if (phase > 2 * PI) phase -= 2 * PI
            if (phase < -2 * PI) phase += 2 * PI
            val pan = sin(phase) * depth          // kiri-kanan berputar
            val behind = (cos(phase) * 0.5 + 0.5) // 1 = depan, 0 = belakang
            val cutoff = 2500.0 + behind * 13500.0
            lpL.setCutoff(cutoff); lpR.setCutoff(cutoff)
            val mono = (buf[f * 2] + buf[f * 2 + 1]) * 0.5
            val filtered = lpL.process(mono.toDouble())
            lpR.process(mono.toDouble())
            val gl = cos((pan + 1) * PI / 4) * (0.55 + behind * 0.45)
            val gr = sin((pan + 1) * PI / 4) * (0.55 + behind * 0.45)
            val wetL = filtered * gl * 1.414
            val wetR = filtered * gr * 1.414
            buf[f * 2] = (buf[f * 2] * (1 - mix) + wetL * mix).toFloat()
            buf[f * 2 + 1] = (buf[f * 2 + 1] * (1 - mix) + wetR * mix).toFloat()
        }
    }
}

class GuitarRig(sr: Int) : StereoFx(sr) {
    private var gateEnv = 0.0
    private val bass = StereoBiquad(sr); private val mid = StereoBiquad(sr)
    private val treble = StereoBiquad(sr); private val cab = StereoBiquad(sr)
    private val presence = StereoBiquad(sr)
    private var lastSig = Double.NaN
    override fun process(buf: FloatArray, frames: Int, p: Params) {
        val sig = p.get("gtr_bass") + p.get("gtr_mid") * 3 + p.get("gtr_treble") * 7 +
            p.get("gtr_presence") * 11 + p.get("gtr_cabinet") * 101
        if (sig != lastSig) {
            lastSig = sig
            bass.both { it.setLowShelf(120.0, p.get("gtr_bass")) }
            mid.both { it.setPeaking(650.0, p.get("gtr_mid"), 0.8) }
            treble.both { it.setHighShelf(3200.0, p.get("gtr_treble")) }
            presence.both { it.setPeaking(4500.0, p.get("gtr_presence"), 1.0) }
            cab.both {
                if (p.on("gtr_cabinet")) it.setLowPass(5200.0, 0.9) else it.setIdentity()
            }
        }
        val gateThr = dbToLin(p.get("gtr_gate"))
        val drive = 1.0 + p.get("gtr_drive") / 100.0 * 24.0
        val amp = 0.3 + p.get("gtr_amp") / 100.0 * 1.4
        val gateRelease = exp(-1.0 / (sampleRate * 0.08))
        for (f in 0 until frames) {
            var l = buf[f * 2].toDouble(); var r = buf[f * 2 + 1].toDouble()
            val level = maxOf(abs(l), abs(r))
            gateEnv = if (level > gateEnv) level
                      else gateRelease * gateEnv + (1 - gateRelease) * level
            val gateRatio = (gateEnv / (gateThr + 1e-9)).coerceIn(0.0, 1.0)
            val gateGain = if (gateEnv > gateThr) 1.0 else gateRatio * gateRatio
            l *= gateGain; r *= gateGain
            // Overdrive asimetris khas ampli tabung.
            l = tanh(l * drive) + 0.18 * tanh(l * drive * 2.0)
            r = tanh(r * drive) + 0.18 * tanh(r * drive * 2.0)
            l = bass.left.process(l); r = bass.right.process(r)
            l = mid.left.process(l); r = mid.right.process(r)
            l = treble.left.process(l); r = treble.right.process(r)
            l = presence.left.process(l); r = presence.right.process(r)
            l = cab.left.process(l); r = cab.right.process(r)
            buf[f * 2] = (l * amp * 0.7).toFloat()
            buf[f * 2 + 1] = (r * amp * 0.7).toFloat()
        }
    }
}

/**
 * Anti-feedback mic: FFT berkala mencari puncak sempit yang bertahan
 * (dengungan feedback), lalu memasang notch sempit di frekuensi itu.
 * Opsi geser nada 5 Hz memutus lingkaran feedback.
 */
class AntiFeedback(sr: Int) : StereoFx(sr) {
    private val notches = Array(4) { StereoBiquad(sr) }
    private val notchFreqs = DoubleArray(4)
    private var notchCount = 0
    private val shifterL = GranularPitchShifter(sr)
    private val shifterR = GranularPitchShifter(sr)
    private val accum = FloatArray(4096)
    private var accumPos = 0
    var lastNotchHz = 0.0
        private set

    override fun process(buf: FloatArray, frames: Int, p: Params) {
        for (f in 0 until frames) {
            var l = buf[f * 2].toDouble(); var r = buf[f * 2 + 1].toDouble()
            for (i in 0 until notchCount) {
                l = notches[i].left.process(l); r = notches[i].right.process(r)
            }
            if (p.on("af_shift")) {
                val ratio = (440.0 + 5.0) / 440.0
                l = shifterL.process(l.toFloat(), ratio).toDouble()
                r = shifterR.process(r.toFloat(), ratio).toDouble()
            }
            buf[f * 2] = l.toFloat(); buf[f * 2 + 1] = r.toFloat()
            if (accumPos < accum.size) accum[accumPos++] = ((l + r) * 0.5).toFloat()
        }
        if (accumPos >= accum.size) {
            accumPos = 0
            analyze(p.get("af_sens") / 100.0)
        }
    }

    private fun analyze(sens: Double) {
        val mag = Analysis.magnitudeSpectrum(accum, 0, accum.size)
        var peakBin = -1; var peak = 0.0
        var sum = 0.0
        for (bin in 4 until mag.size) {
            sum += mag[bin]
            if (mag[bin] > peak) { peak = mag[bin]; peakBin = bin }
        }
        if (peakBin < 0) return
        val mean = sum / (mag.size - 4)
        val prominence = peak / (mean + 1e-9)
        val threshold = 40.0 - sens * 30.0 // sens tinggi = lebih peka
        if (prominence < threshold) return
        val freq = peakBin.toDouble() * sampleRate / accum.size
        if (freq < 80.0 || freq > 12000.0) return
        for (i in 0 until notchCount) {
            if (abs(notchFreqs[i] - freq) < freq * 0.03) return // sudah ditangani
        }
        val slot = if (notchCount < 4) notchCount++ else 0
        notchFreqs[slot] = freq
        lastNotchHz = freq
        notches[slot].both { it.setNotch(freq, 22.0) }
    }

    override fun reset() {
        notchCount = 0; lastNotchHz = 0.0; accumPos = 0
        for (n in notches) n.both { it.reset() }
    }
}

/** Antarmuka plugin efek PLA (padanan host VST3 di Android). */
interface PlaFxPlugin {
    val name: String
    fun process(buf: FloatArray, frames: Int, sampleRate: Int, mix01: Double)
}

class TremoloPlugin : PlaFxPlugin {
    override val name = "Tremolo PLA"
    private var phase = 0.0
    override fun process(buf: FloatArray, frames: Int, sampleRate: Int, mix01: Double) {
        for (f in 0 until frames) {
            phase += 2.0 * PI * 5.0 / sampleRate
            val g = 1.0 - mix01 * 0.8 * (0.5 + 0.5 * sin(phase))
            buf[f * 2] = (buf[f * 2] * g).toFloat()
            buf[f * 2 + 1] = (buf[f * 2 + 1] * g).toFloat()
        }
    }
}

class ChorusPlugin(private val sampleRate: Int) : PlaFxPlugin {
    override val name = "Chorus PLA"
    private val size = sampleRate / 10
    private val lineL = FloatArray(size); private val lineR = FloatArray(size)
    private var pos = 0; private var phase = 0.0
    override fun process(buf: FloatArray, frames: Int, sampleRate: Int, mix01: Double) {
        for (f in 0 until frames) {
            phase += 2.0 * PI * 0.6 / sampleRate
            val delay = (sampleRate * 0.012 + sin(phase) * sampleRate * 0.004).toInt()
            val read = ((pos - delay) % size + size) % size
            val wetL = lineL[read]; val wetR = lineR[read]
            lineL[pos] = buf[f * 2]; lineR[pos] = buf[f * 2 + 1]
            buf[f * 2] = (buf[f * 2] * (1 - mix01 * 0.5) + wetL * mix01 * 0.5).toFloat()
            buf[f * 2 + 1] = (buf[f * 2 + 1] * (1 - mix01 * 0.5) + wetR * mix01 * 0.5).toFloat()
            pos = (pos + 1) % size
        }
    }
}

class WidenerPlugin : PlaFxPlugin {
    override val name = "Pelebar Stereo PLA"
    override fun process(buf: FloatArray, frames: Int, sampleRate: Int, mix01: Double) {
        val width = 1.0 + mix01 * 1.5
        for (f in 0 until frames) {
            val l = buf[f * 2].toDouble(); val r = buf[f * 2 + 1].toDouble()
            val mid = (l + r) * 0.5; val side = (l - r) * 0.5
            buf[f * 2] = (mid + side * width).toFloat()
            buf[f * 2 + 1] = (mid - side * width).toFloat()
        }
    }
}

/**
 * Host plugin PLA: rak 3 slot. Plugin bawaan terdaftar lewat antarmuka
 * yang sama; plugin luar (.dex/.jar pilihan pengguna) dimuat dinamis
 * oleh lapisan Android dan didaftarkan ke sini.
 */
class PluginHost(private val sampleRate: Int) {
    val plugins = mutableListOf<PlaFxPlugin>(
        TremoloPlugin(), ChorusPlugin(sampleRate), WidenerPlugin())
    fun names(): List<String> = listOf("Kosong") + plugins.map { it.name }
    fun process(buf: FloatArray, frames: Int, p: Params) {
        val mix = p.get("plg_mix") / 100.0
        for (slot in 1..3) {
            val idx = p.idx("plg_slot$slot")
            if (idx in 1..plugins.size) plugins[idx - 1].process(buf, frames, sampleRate, mix)
        }
    }
}
