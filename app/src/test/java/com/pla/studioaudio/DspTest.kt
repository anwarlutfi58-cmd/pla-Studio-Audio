package com.pla.studioaudio

import com.pla.studioaudio.dsp.Analysis
import com.pla.studioaudio.dsp.AntiFeedback
import com.pla.studioaudio.dsp.Compressor
import com.pla.studioaudio.dsp.DeEsser
import com.pla.studioaudio.dsp.EightD
import com.pla.studioaudio.dsp.GraphicEq31
import com.pla.studioaudio.dsp.GuitarRig
import com.pla.studioaudio.dsp.Harmonice
import com.pla.studioaudio.dsp.ImmerSib
import com.pla.studioaudio.dsp.Mixer
import com.pla.studioaudio.dsp.ParametricEq
import com.pla.studioaudio.dsp.Params
import com.pla.studioaudio.dsp.PitchTempo
import com.pla.studioaudio.dsp.PluginHost
import com.pla.studioaudio.dsp.Reverb
import com.pla.studioaudio.dsp.Saturator
import com.pla.studioaudio.dsp.VocalDelay
import com.pla.studioaudio.dsp.detectPitchHz
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Uji terukur tiap fitur: kontrol diubah, respons/level harus berubah. */
class DspTest {
    private val sr = 48000

    private fun sine(freq: Double, seconds: Double, amp: Double = 0.5): FloatArray {
        val frames = (sr * seconds).toInt()
        val out = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val v = (sin(2 * PI * freq * f / sr) * amp).toFloat()
            out[f * 2] = v; out[f * 2 + 1] = v
        }
        return out
    }

    private fun rms(buf: FloatArray, fromFrame: Int = 0, toFrame: Int = buf.size / 2): Double {
        var sum = 0.0; var n = 0
        for (f in fromFrame until minOf(toFrame, buf.size / 2)) {
            sum += buf[f * 2] * buf[f * 2] + buf[f * 2 + 1] * buf[f * 2 + 1]
            n += 2
        }
        return sqrt(sum / maxOf(1, n))
    }

    /** Magnitudo Goertzel satu frekuensi pada kanal kiri. */
    private fun magAt(buf: FloatArray, freq: Double,
                      fromFrame: Int = 0, toFrame: Int = buf.size / 2): Double {
        val w = 2 * PI * freq / sr
        val coeff = 2 * cos(w)
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
        for (f in fromFrame until minOf(toFrame, buf.size / 2)) {
            s0 = buf[f * 2] + coeff * s1 - s2
            s2 = s1; s1 = s0
        }
        val power = s1 * s1 + s2 * s2 - coeff * s1 * s2
        val n = (minOf(toFrame, buf.size / 2) - fromFrame).toDouble()
        return sqrt(maxOf(0.0, power)) / (n / 2)
    }

    private fun processInBlocks(fx: (FloatArray, Int) -> Unit,
                                buf: FloatArray, block: Int = 1024) {
        var pos = 0
        while (pos < buf.size / 2) {
            val frames = minOf(block, buf.size / 2 - pos)
            val chunk = buf.copyOfRange(pos * 2, (pos + frames) * 2)
            fx(chunk, frames)
            System.arraycopy(chunk, 0, buf, pos * 2, frames * 2)
            pos += frames
        }
    }

    @Test fun graphicEq31BoostsChosenBand() {
        val p = Params(); p.set("geq_on", 1.0)
        val idx1k = Params.GEQ_FREQS.indexOfFirst { it == 1000.0 }
        p.set("geq_$idx1k", 15.0)
        val buf = sine(1000.0, 0.5)
        val before = rms(buf)
        processInBlocks({ b, f -> GraphicEq31(sr).also { }.process(b, f, p) }, buf)
        // Catatan: instance baru tiap blok menguji koefisien; pakai satu instance:
        val buf2 = sine(1000.0, 0.5)
        val geq = GraphicEq31(sr)
        processInBlocks({ b, f -> geq.process(b, f, p) }, buf2)
        assertTrue("GEQ 1kHz +15dB harus menaikkan level: ${rms(buf2)} vs $before",
            rms(buf2, sr / 4) > before * 2.0)
        val bufLow = sine(60.0, 0.5)
        val geq2 = GraphicEq31(sr)
        processInBlocks({ b, f -> geq2.process(b, f, p) }, bufLow)
        assertTrue("Band 60Hz tidak ikut naik banyak",
            rms(bufLow, sr / 4) < before * 1.6)
    }

    @Test fun parametricEqCutsBand() {
        val p = Params(); p.set("peq_on", 1.0)
        p.set("peq3_freq", 1000.0); p.set("peq3_gain", -15.0); p.set("peq3_q", 2.0)
        val buf = sine(1000.0, 0.5)
        val peq = ParametricEq(sr)
        processInBlocks({ b, f -> peq.process(b, f, p) }, buf)
        assertTrue(rms(buf, sr / 4) < 0.35 * 0.5)
    }

    @Test fun compressorReducesLoudSignal() {
        val p = Params(); p.set("comp_on", 1.0)
        p.set("comp_thr", -20.0); p.set("comp_ratio", 8.0)
        val buf = sine(440.0, 1.0, 0.9)
        val comp = Compressor(sr)
        processInBlocks({ b, f -> comp.process(b, f, p) }, buf)
        assertTrue("kompresor menurunkan level keras", rms(buf, sr / 2) < 0.35)
        assertTrue(comp.lastGainReductionDb < -3.0)
    }

    @Test fun deEsserReducesSibilance() {
        val p = Params(); p.set("de_on", 1.0)
        p.set("de_freq", 6500.0); p.set("de_thr", -30.0); p.set("de_amount", 90.0)
        val buf = sine(6500.0, 0.5, 0.6)
        val de = DeEsser(sr)
        processInBlocks({ b, f -> de.process(b, f, p) }, buf)
        assertTrue(rms(buf, sr / 4) < 0.6 * 0.707 * 0.75)
    }

    @Test fun saturatorAddsHarmonics() {
        val p = Params(); p.set("sat_on", 1.0)
        p.set("sat_drive", 80.0); p.set("sat_mix", 100.0)
        val clean = sine(200.0, 0.5, 0.5)
        val buf = clean.copyOf()
        processInBlocks({ b, f -> Saturator(sr).process(b, f, p) }, buf)
        val h3Clean = magAt(clean, 600.0, sr / 4)
        val h3Sat = magAt(buf, 600.0, sr / 4)
        assertTrue("harmonik ke-3 naik: $h3Sat vs $h3Clean", h3Sat > h3Clean * 5 + 0.01)
    }

    @Test fun reverbProducesTail() {
        val p = Params(); p.set("rev_on", 1.0)
        p.set("rev_size", 80.0); p.set("rev_wet", 80.0)
        val buf = FloatArray(sr * 2) // 1 detik
        buf[0] = 0.9f; buf[1] = 0.9f
        val rev = Reverb(sr)
        processInBlocks({ b, f -> rev.process(b, f, p) }, buf)
        val tail = rms(buf, sr / 5, sr / 2)
        assertTrue("ekor reverb terdengar sesudah impuls: $tail", tail > 0.001)
    }

    @Test fun vocalDelayEchoesAtSetTime() {
        val p = Params(); p.set("vd_on", 1.0)
        p.set("vd_time", 300.0); p.set("vd_feedback", 40.0)
        p.set("vd_echo", 90.0); p.set("vd_pingpong", 0.0)
        val buf = FloatArray(sr * 2)
        for (f in 0 until 480) { buf[f * 2] = 0.8f; buf[f * 2 + 1] = 0.8f }
        val vd = VocalDelay(sr)
        processInBlocks({ b, f -> vd.process(b, f, p) }, buf)
        val echoWindow = rms(buf, (sr * 0.29).toInt(), (sr * 0.33).toInt())
        val silentWindow = rms(buf, (sr * 0.10).toInt(), (sr * 0.20).toInt())
        assertTrue("gema muncul di 300ms: $echoWindow vs $silentWindow",
            echoWindow > silentWindow * 3 + 0.01)
    }

    @Test fun harmoniceAddsHarmonyVoice() {
        val p = Params(); p.set("har_on", 1.0)
        p.set("har_mode", 0.0); p.set("har_voices", 3.0)
        p.set("har_key", 0.0); p.set("har_scale", 0.0) // C mayor, tierce +4
        p.set("har_wet", 100.0)
        val buf = sine(220.0, 1.0, 0.5)
        val har = Harmonice(sr)
        processInBlocks({ b, f -> har.process(b, f, p) }, buf)
        val third = magAt(buf, 220.0 * Math.pow(2.0, 4.0 / 12.0), sr / 2)
        val fifth = magAt(buf, 220.0 * Math.pow(2.0, 7.0 / 12.0), sr / 2)
        assertTrue("suara tierce hadir: $third", third > 0.03)
        assertTrue("suara kwint hadir: $fifth", fifth > 0.03)
    }

    @Test fun harmoniceDoublerWidens() {
        val p = Params(); p.set("har_on", 1.0)
        p.set("har_mode", 1.0); p.set("har_wet", 100.0)
        val buf = sine(330.0, 0.5, 0.5)
        val har = Harmonice(sr)
        processInBlocks({ b, f -> har.process(b, f, p) }, buf)
        var diff = 0.0
        for (f in sr / 4 until sr / 2) diff += abs(buf[f * 2] - buf[f * 2 + 1])
        assertTrue("doubler membuat kiri-kanan berbeda", diff > 10.0)
    }

    @Test fun pitchTuneHelpers() {
        val mono = FloatArray(4096) { (sin(2 * PI * 445.0 * it / sr) * 0.5).toFloat() }
        val hz = detectPitchHz(mono, sr)
        assertTrue("deteksi nada ~445Hz: $hz", abs(hz - 445.0) < 12.0)
        val ratio = com.pla.studioaudio.dsp.nearestScaleRatio(445.0, 9, false) // A mayor
        assertTrue("koreksi menurunkan ke A 440", ratio < 1.0 && ratio > 0.97)
    }

    @Test fun immerSibWidensAndAddsRoom() {
        val p = Params(); p.set("imm_on", 1.0)
        p.set("imm_scene", 0.0); p.set("imm_width", 100.0)
        p.set("imm_spatial", 90.0); p.set("imm_late", 90.0)
        val frames = sr / 2
        val buf = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val v = (sin(2 * PI * 440.0 * f / sr) * 0.4).toFloat()
            buf[f * 2] = v; buf[f * 2 + 1] = (v * 0.6f)
        }
        val imm = ImmerSib(sr)
        processInBlocks({ b, f -> imm.process(b, f, p) }, buf)
        var side = 0.0
        for (f in frames / 2 until frames)
            side += abs(buf[f * 2] - buf[f * 2 + 1])
        assertTrue("ImmerSIB melebarkan panggung", side > 100.0)
        assertTrue("ImmerSIB tetap berbunyi", rms(buf, frames / 2) > 0.05)
    }

    @Test fun eightDRotatesBalance() {
        val p = Params(); p.set("d8_on", 1.0)
        p.set("d8_speed", 50.0); p.set("d8_depth", 100.0); p.set("d8_mix", 100.0)
        val buf = sine(440.0, 4.0, 0.5)
        val fx = EightD(sr)
        processInBlocks({ b, f -> fx.process(b, f, p) }, buf)
        var maxDiff = 0.0
        val win = sr / 4
        var start = 0
        while (start + win < sr * 4) {
            var l = 0.0; var r = 0.0
            for (f in start until start + win) {
                l += abs(buf[f * 2]); r += abs(buf[f * 2 + 1])
            }
            maxDiff = maxOf(maxDiff, abs(l - r) / maxOf(l, r))
            start += win
        }
        assertTrue("8D memutar keseimbangan kiri-kanan: $maxDiff", maxDiff > 0.35)
    }

    @Test fun guitarGateAndDrive() {
        val p = Params(); p.set("gtr_on", 1.0)
        p.set("gtr_gate", -30.0); p.set("gtr_drive", 80.0)
        val quiet = sine(220.0, 0.5, 0.005)
        val rig1 = GuitarRig(sr)
        processInBlocks({ b, f -> rig1.process(b, f, p) }, quiet)
        assertTrue("gate menutup sinyal pelan", rms(quiet, sr / 4) < 0.004)
        val loud = sine(220.0, 0.5, 0.5)
        val rig2 = GuitarRig(sr)
        processInBlocks({ b, f -> rig2.process(b, f, p) }, loud)
        val h3 = magAt(loud, 660.0, sr / 4)
        assertTrue("overdrive menambah harmonik: $h3", h3 > 0.02)
    }

    @Test fun routingWireMatrixRoutesAndBus() {
        val frames = 4096
        fun runMixer(configure: (Params) -> Unit): FloatArray {
            val p = Params()
            p.set("ch2_mute", 1.0); p.set("ch3_mute", 1.0); p.set("ch4_mute", 1.0)
            configure(p)
            val mixer = Mixer(sr, p)
            val src = sine(440.0, frames.toDouble() / sr, 0.5)
            val sources = arrayOf(src, FloatArray(frames * 2),
                FloatArray(frames * 2), FloatArray(frames * 2))
            val out = FloatArray(frames * 2)
            mixer.process(sources, frames, out)
            return out
        }
        // WIRE ke BUS A: tetap sampai MAIN lewat kembalian bus.
        val wire = runMixer { it.set("routing_mode", 0.0); it.set("ch1_dest", 1.0) }
        assertTrue("WIRE BUS A terdengar", rms(wire) > 0.1)
        // MATRIX semua nol: senyap.
        val matrixSilent = runMixer {
            it.set("routing_mode", 1.0)
            for (bus in 0..3) it.set("mtx_1_$bus", 0.0)
        }
        assertTrue("MATRIX nol senyap", rms(matrixSilent) < 0.001)
        // MATRIX ke AUX saja: terdengar lewat kembalian AUX.
        val matrixAux = runMixer {
            it.set("routing_mode", 1.0)
            for (bus in 0..3) it.set("mtx_1_$bus", if (bus == 3) 1.0 else 0.0)
        }
        assertTrue("MATRIX AUX terdengar", rms(matrixAux) > 0.1)
        // ROUTES rekaman bersih: mic ke BUS A.
        val routes = runMixer {
            it.set("routing_mode", 2.0); it.set("route_preset", 3.0)
        }
        assertTrue("ROUTES terdengar", rms(routes) > 0.1)
        // Gain BUS A diturunkan habis: WIRE ke BUS A jadi pelan.
        val busDown = runMixer {
            it.set("routing_mode", 0.0); it.set("ch1_dest", 1.0)
            it.set("busA_gain", -24.0)
        }
        assertTrue("gain bus bekerja", rms(busDown) < rms(wire) * 0.3)
    }

    @Test fun crossoverMutesBands() {
        fun run(freq: Double, muteId: String): Double {
            val p = Params()
            p.set("ch2_mute", 1.0); p.set("ch3_mute", 1.0); p.set("ch4_mute", 1.0)
            p.set("xo_on", 1.0); p.set(muteId, 1.0)
            val mixer = Mixer(sr, p)
            val frames = sr / 2
            val src = sine(freq, 0.5, 0.5)
            val out = FloatArray(frames * 2)
            var pos = 0
            while (pos < frames) {
                val n = minOf(1024, frames - pos)
                val chunk = src.copyOfRange(pos * 2, (pos + n) * 2)
                val o = FloatArray(n * 2)
                mixer.process(arrayOf(chunk, FloatArray(n * 2),
                    FloatArray(n * 2), FloatArray(n * 2)), n, o)
                System.arraycopy(o, 0, out, pos * 2, n * 2)
                pos += n
            }
            return rms(out, sr / 4)
        }
        assertTrue("mute SUB meredam 40Hz", run(40.0, "xo_sub_mute") < 0.12)
        assertTrue("mute HIGH meredam 8kHz", run(8000.0, "xo_high_mute") < 0.12)
        assertTrue("mute SUB tidak meredam 8kHz", run(8000.0, "xo_sub_mute") > 0.15)
    }

    @Test fun pflHearsPreFader() {
        val p = Params()
        p.set("ch1_gain", -24.0); p.set("ch1_mute", 1.0); p.set("ch1_pfl", 1.0)
        p.set("ch2_mute", 1.0); p.set("ch3_mute", 1.0); p.set("ch4_mute", 1.0)
        val mixer = Mixer(sr, p)
        val frames = 4096
        val src = sine(440.0, frames.toDouble() / sr, 0.5)
        val out = FloatArray(frames * 2)
        mixer.process(arrayOf(src, FloatArray(frames * 2),
            FloatArray(frames * 2), FloatArray(frames * 2)), frames, out)
        assertTrue("PFL terdengar walau fader turun dan mute", rms(out) > 0.15)
    }

    @Test fun presetRoundTrip() {
        val p = Params()
        p.set("geq_17", 7.5); p.set("har_on", 1.0); p.set("vd_time", 512.0)
        p.set("routing_mode", 1.0); p.set("mtx_2_3", 0.35)
        val text = p.toPresetText("Karaoke Saya")
        val parsed = Params.fromPresetText(text)!!
        assertEquals("Karaoke Saya", parsed.first)
        val q = Params(); q.restore(parsed.second)
        assertEquals(7.5, q.get("geq_17"), 0.001)
        assertEquals(512.0, q.get("vd_time"), 0.001)
        assertEquals(0.35, q.get("mtx_2_3"), 0.001)
        assertTrue(q.on("har_on"))
    }

    @Test fun pitchAndTempoSeparate() {
        val input = sine(440.0, 2.0, 0.5)
        val pitched = PitchTempo.render(input, 12.0, 1.0, sr)
        assertEquals(input.size, pitched.size)
        val fUp = magAt(pitched, 880.0, sr / 2)
        val fOrig = magAt(pitched, 440.0, sr / 2)
        assertTrue("nada naik oktaf: 880=$fUp 440=$fOrig", fUp > fOrig)
        val faster = PitchTempo.render(input, 0.0, 1.25, sr)
        assertTrue("tempo 125% lebih pendek",
            faster.size < input.size * 0.88)
        val fFast = magAt(faster, 440.0, sr / 4, sr / 2)
        assertTrue("tempo tidak mengubah nada", fFast > 0.1)
        val slower = PitchTempo.render(input, 0.0, 0.75, sr)
        assertTrue("tempo 75% lebih panjang", slower.size > input.size * 1.15)
    }

    @Test fun keyAndTempoDetection() {
        // Progresi C mayor: C E G C berulang.
        val notes = doubleArrayOf(261.63, 329.63, 392.0, 523.25)
        val mono = FloatArray(sr * 4)
        for (i in mono.indices) {
            val note = notes[(i / sr) % 4]
            mono[i] = (sin(2 * PI * note * i / sr) * 0.5).toFloat()
        }
        val key = Analysis.detectKey(mono, sr)
        assertEquals("nada dasar C", 0, key.root)
        assertTrue("mayor", !key.minor)
        // Klik tiap 0,5 detik = 120 BPM.
        val clicks = FloatArray(sr * 8)
        var t = 0
        while (t < clicks.size) {
            for (k in 0 until 2000) if (t + k < clicks.size)
                clicks[t + k] = (0.9 * (1.0 - k / 2000.0)).toFloat()
            t += sr / 2
        }
        val bpm = Analysis.detectTempoBpm(clicks, sr)
        assertTrue("tempo ~120 BPM: $bpm", abs(bpm - 120.0) < 8.0)
    }

    @Test fun antiFeedbackNotchesHowl() {
        val p = Params(); p.set("af_on", 1.0); p.set("af_sens", 90.0)
        val buf = sine(1000.0, 2.0, 0.8)
        val af = AntiFeedback(sr)
        processInBlocks({ b, f -> af.process(b, f, p) }, buf, 512)
        assertTrue("notch dipasang di sekitar 1000Hz: ${af.lastNotchHz}",
            abs(af.lastNotchHz - 1000.0) < 60.0)
        val tail = rms(buf, sr * 3 / 2)
        assertTrue("dengungan diredam: $tail", tail < 0.25)
    }

    @Test fun pluginHostSlots() {
        val p = Params(); p.set("plg_on", 1.0); p.set("plg_mix", 100.0)
        val host = PluginHost(sr)
        assertEquals("Kosong", host.names()[0])
        p.set("plg_slot1", 1.0) // Tremolo
        val buf = sine(440.0, 1.0, 0.5)
        processInBlocks({ b, f -> host.process(b, f, p) }, buf)
        var minWin = Double.MAX_VALUE; var maxWin = 0.0
        var start = 0
        while (start + sr / 10 < sr) {
            val r = rms(buf, start, start + sr / 10)
            minWin = minOf(minWin, r); maxWin = maxOf(maxWin, r)
            start += sr / 10
        }
        assertTrue("tremolo memodulasi level", minWin < maxWin * 0.6)
    }
}
