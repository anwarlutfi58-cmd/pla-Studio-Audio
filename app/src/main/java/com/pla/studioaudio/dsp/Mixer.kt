package com.pla.studioaudio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Mesin mixer: 4 saluran, rak FX sisipan, routing WIRE/MATRIX/ROUTES,
 * BUS A/B + AUX, crossover keluaran SUB/LOW/MID/HIGH, PFL/solo/mute.
 * Semua buffer stereo interleaved.
 */
class Mixer(val sampleRate: Int, val params: Params) {
    val geq = GraphicEq31(sampleRate)
    val peq = ParametricEq(sampleRate)
    val comp = Compressor(sampleRate)
    val deesser = DeEsser(sampleRate)
    val saturator = Saturator(sampleRate)
    val reverb = Reverb(sampleRate)
    val vocalDelay = VocalDelay(sampleRate)
    val harmonice = Harmonice(sampleRate)
    val immerSib = ImmerSib(sampleRate)
    val eightD = EightD(sampleRate)
    val guitar = GuitarRig(sampleRate)
    val antiFeedback = AntiFeedback(sampleRate)
    val pluginHost = PluginHost(sampleRate)

    // Crossover: pasangan biquad Butterworth (Linkwitz-Riley 24 dB/oktaf
    // didekati dua tingkat) di 80 / 250 / 4000 Hz.
    private val xoSubLp = Array(2) { StereoBiquad(sampleRate) }
    private val xoLowHp = Array(2) { StereoBiquad(sampleRate) }
    private val xoLowLp = Array(2) { StereoBiquad(sampleRate) }
    private val xoMidHp = Array(2) { StereoBiquad(sampleRate) }
    private val xoMidLp = Array(2) { StereoBiquad(sampleRate) }
    private val xoHighHp = Array(2) { StereoBiquad(sampleRate) }

    init {
        for (s in xoSubLp) s.both { it.setLowPass(80.0, 0.707) }
        for (s in xoLowHp) s.both { it.setHighPass(80.0, 0.707) }
        for (s in xoLowLp) s.both { it.setLowPass(250.0, 0.707) }
        for (s in xoMidHp) s.both { it.setHighPass(250.0, 0.707) }
        for (s in xoMidLp) s.both { it.setLowPass(4000.0, 0.707) }
        for (s in xoHighHp) s.both { it.setHighPass(4000.0, 0.707) }
    }

    /** Level puncak terakhir per saluran dan main (untuk meter). */
    val channelPeak = DoubleArray(4)
    var mainPeak = 0.0
        private set

    private fun applyFxChain(buf: FloatArray, frames: Int) {
        val p = params
        if (p.on("af_on")) antiFeedback.process(buf, frames, p)
        if (p.on("gtr_on")) guitar.process(buf, frames, p)
        if (p.on("geq_on")) geq.process(buf, frames, p)
        if (p.on("peq_on")) peq.process(buf, frames, p)
        if (p.on("de_on")) deesser.process(buf, frames, p)
        if (p.on("comp_on")) comp.process(buf, frames, p)
        if (p.on("sat_on")) saturator.process(buf, frames, p)
        if (p.on("har_on")) harmonice.process(buf, frames, p)
        if (p.on("vd_on")) vocalDelay.process(buf, frames, p)
        if (p.on("rev_on")) reverb.process(buf, frames, p)
        if (p.on("imm_on")) immerSib.process(buf, frames, p)
        if (p.on("d8_on")) eightD.process(buf, frames, p)
        if (p.on("plg_on")) pluginHost.process(buf, frames, p)
    }

    /**
     * Proses satu blok. sources[ch] = buffer stereo saluran itu.
     * Keluaran ditulis ke out (stereo interleaved, frames frame).
     */
    fun process(sources: Array<FloatArray>, frames: Int, out: FloatArray) {
        val p = params
        val anySolo = (1..4).any { p.on("ch${it}_solo") }
        val anyPfl = (1..4).any { p.on("ch${it}_pfl") }
        // Bus: 0 MAIN, 1 BUS A, 2 BUS B, 3 AUX
        val buses = Array(4) { FloatArray(frames * 2) }
        val pflOut = FloatArray(frames * 2)
        val fxTarget = p.idx("fx_target") // 0..3 saluran, 4 main

        for (ch in 1..4) {
            val src = sources[ch - 1]
            val work = FloatArray(frames * 2)
            System.arraycopy(src, 0, work, 0, minOf(src.size, frames * 2))
            if (fxTarget == ch - 1) applyFxChain(work, frames)

            var peak = 0.0
            for (i in 0 until frames * 2) {
                val a = kotlin.math.abs(work[i].toDouble())
                if (a > peak) peak = a
            }
            channelPeak[ch - 1] = peak

            // PFL: dengar saluran sebelum fader (sesudah sisipan FX).
            if (p.on("ch${ch}_pfl")) {
                for (i in 0 until frames * 2) pflOut[i] += work[i]
            }

            val muted = p.on("ch${ch}_mute") || (anySolo && !p.on("ch${ch}_solo"))
            if (muted) continue
            val gain = dbToLin(p.get("ch${ch}_gain"))
            val pan = p.get("ch${ch}_pan").coerceIn(-1.0, 1.0)
            val gl = gain * cos((pan + 1) * PI / 4) * 1.414
            val gr = gain * sin((pan + 1) * PI / 4) * 1.414

            when (p.idx("routing_mode")) {
                0 -> { // WIRE: satu kabel tujuan per saluran
                    val dest = p.idx("ch${ch}_dest").coerceIn(0, 3)
                    addToBus(buses[dest], work, frames, gl, gr, 1.0)
                }
                1 -> { // MATRIX: tiap saluran ke semua bus dengan level sendiri
                    for (bus in 0..3) {
                        val m = p.get("mtx_${ch}_$bus")
                        if (m > 0.001) addToBus(buses[bus], work, frames, gl, gr, m)
                    }
                }
                else -> { // ROUTES: pola rute siap pakai
                    val dests = routePresetDests(p.idx("route_preset"), ch)
                    for ((dest, level) in dests) {
                        addToBus(buses[dest], work, frames, gl, gr, level)
                    }
                }
            }
        }

        // BUS A/B dan AUX kembali ke MAIN dengan gain masing-masing.
        val main = buses[0]
        mixBusInto(main, buses[1], frames, dbToLin(p.get("busA_gain")))
        mixBusInto(main, buses[2], frames, dbToLin(p.get("busB_gain")))
        mixBusInto(main, buses[3], frames,
            dbToLin(p.get("aux_gain")) * dbToLin(p.get("aux_return")))

        if (fxTarget == 4) applyFxChain(main, frames)

        if (anyPfl) {
            // Monitor PFL menggantikan main di keluaran dengar.
            System.arraycopy(pflOut, 0, out, 0, frames * 2)
        } else {
            System.arraycopy(main, 0, out, 0, frames * 2)
        }

        if (p.on("xo_on") && !anyPfl) applyCrossover(out, frames)

        val masterGain = if (p.on("master_mute")) 0.0 else dbToLin(p.get("master_gain"))
        var peak = 0.0
        for (i in 0 until frames * 2) {
            var v = out[i] * masterGain
            // Pembatas lunak pengaman telinga/speaker.
            v = kotlin.math.tanh(v * 1.2) / kotlin.math.tanh(1.2)
            out[i] = v.toFloat()
            val a = kotlin.math.abs(v)
            if (a > peak) peak = a
        }
        mainPeak = peak
    }

    private fun addToBus(bus: FloatArray, work: FloatArray, frames: Int,
                         gl: Double, gr: Double, level: Double) {
        for (f in 0 until frames) {
            bus[f * 2] += (work[f * 2] * gl * level).toFloat()
            bus[f * 2 + 1] += (work[f * 2 + 1] * gr * level).toFloat()
        }
    }

    private fun mixBusInto(main: FloatArray, bus: FloatArray, frames: Int,
                           gain: Double) {
        for (i in 0 until frames * 2) main[i] += (bus[i] * gain).toFloat()
    }

    /** Pola ROUTES: 0 Karaoke, 1 Streaming, 2 Band, 3 Rekaman bersih. */
    fun routePresetDests(preset: Int, ch: Int): List<Pair<Int, Double>> {
        return when (preset) {
            0 -> listOf(0 to 1.0) // semua ke MAIN
            1 -> if (ch == 1) listOf(0 to 1.0, 1 to 0.8) // mic ke MAIN+BUS A
                 else listOf(0 to 1.0)
            2 -> when (ch) {
                1 -> listOf(0 to 1.0, 3 to 0.5) // vokal + AUX monitor
                2 -> listOf(0 to 1.0)
                3 -> listOf(2 to 1.0)           // gitar lewat BUS B
                else -> listOf(0 to 0.8, 1 to 0.5)
            }
            else -> if (ch == 1) listOf(1 to 1.0) else listOf(0 to 1.0)
        }
    }

    private fun applyCrossover(buf: FloatArray, frames: Int) {
        val p = params
        val gSub = if (p.on("xo_sub_mute")) 0.0 else dbToLin(p.get("xo_sub_gain"))
        val gLow = if (p.on("xo_low_mute")) 0.0 else dbToLin(p.get("xo_low_gain"))
        val gMid = if (p.on("xo_mid_mute")) 0.0 else dbToLin(p.get("xo_mid_gain"))
        val gHigh = if (p.on("xo_high_mute")) 0.0 else dbToLin(p.get("xo_high_gain"))
        for (f in 0 until frames) {
            val inL = buf[f * 2].toDouble(); val inR = buf[f * 2 + 1].toDouble()
            var subL = inL; var subR = inR
            for (s in xoSubLp) { subL = s.left.process(subL); subR = s.right.process(subR) }
            var lowL = inL; var lowR = inR
            for (s in xoLowHp) { lowL = s.left.process(lowL); lowR = s.right.process(lowR) }
            for (s in xoLowLp) { lowL = s.left.process(lowL); lowR = s.right.process(lowR) }
            var midL = inL; var midR = inR
            for (s in xoMidHp) { midL = s.left.process(midL); midR = s.right.process(midR) }
            for (s in xoMidLp) { midL = s.left.process(midL); midR = s.right.process(midR) }
            var highL = inL; var highR = inR
            for (s in xoHighHp) { highL = s.left.process(highL); highR = s.right.process(highR) }
            buf[f * 2] = (subL * gSub + lowL * gLow + midL * gMid + highL * gHigh).toFloat()
            buf[f * 2 + 1] = (subR * gSub + lowR * gLow + midR * gMid + highR * gHigh).toFloat()
        }
    }
}
