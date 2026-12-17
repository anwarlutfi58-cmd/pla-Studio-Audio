package com.pla.studioaudio.dsp

/**
 * Registri parameter tunggal aplikasi. Semua kontrol layar, mesin DSP,
 * dan preset membaca/menulis peta yang sama, jadi preset menyimpan
 * keadaan utuh persis seperti yang didengar.
 * Nilai boolean disimpan 0.0/1.0, pilihan disimpan sebagai indeks.
 */
class Params {
    private val values = HashMap<String, Double>()

    init {
        for ((id, def) in DEFAULTS) values[id] = def
    }

    fun get(id: String): Double = values[id] ?: DEFAULTS[id] ?: 0.0
    fun set(id: String, v: Double) { values[id] = v }
    fun on(id: String): Boolean = get(id) >= 0.5
    fun idx(id: String): Int = get(id).toInt()

    fun snapshot(): Map<String, Double> = HashMap(values)

    fun restore(map: Map<String, Double>) {
        values.clear()
        for ((id, def) in DEFAULTS) values[id] = map[id] ?: def
    }

    /** Preset setara .smix: teks sederhana, satu parameter per baris. */
    fun toPresetText(name: String): String {
        val sb = StringBuilder()
        sb.append("PLAMIX1\n")
        sb.append("nama=").append(name.replace("\n", " ")).append("\n")
        for (id in values.keys.sorted()) {
            sb.append(id).append("=").append(values[id].toString()).append("\n")
        }
        return sb.toString()
    }

    companion object {
        fun fromPresetText(text: String): Pair<String, Map<String, Double>>? {
            val lines = text.lines()
            if (lines.isEmpty() || lines[0].trim() != "PLAMIX1") return null
            var name = "Preset"
            val map = HashMap<String, Double>()
            for (line in lines.drop(1)) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                if (k == "nama") name = v else v.toDoubleOrNull()?.let { map[k] = it }
            }
            return name to map
        }

        val GEQ_FREQS = doubleArrayOf(
            20.0, 25.0, 31.5, 40.0, 50.0, 63.0, 80.0, 100.0, 125.0, 160.0,
            200.0, 250.0, 315.0, 400.0, 500.0, 630.0, 800.0, 1000.0, 1250.0, 1600.0,
            2000.0, 2500.0, 3150.0, 4000.0, 5000.0, 6300.0, 8000.0, 10000.0,
            12500.0, 16000.0, 20000.0
        )

        val DEFAULTS: Map<String, Double> = buildMap {
            put("master_gain", 0.0); put("master_mute", 0.0)
            put("routing_mode", 0.0) // 0 WIRE, 1 MATRIX, 2 ROUTES
            put("route_preset", 0.0)
            put("busA_gain", 0.0); put("busB_gain", 0.0)
            put("aux_gain", 0.0); put("aux_return", 0.0)
            put("fx_target", 0.0) // 0..3 saluran, 4 main
            // Saluran 1..4: sumber 0 mic, 1 musik, 2 nada uji, 3 senyap
            val srcDef = doubleArrayOf(0.0, 1.0, 2.0, 3.0)
            for (ch in 1..4) {
                put("ch${ch}_gain", 0.0); put("ch${ch}_pan", 0.0)
                put("ch${ch}_mute", 0.0); put("ch${ch}_solo", 0.0)
                put("ch${ch}_pfl", 0.0); put("ch${ch}_source", srcDef[ch - 1])
                put("ch${ch}_dest", 0.0) // 0 MAIN 1 BUS A 2 BUS B 3 AUX
                for (bus in 0..3) put("mtx_${ch}_$bus", if (bus == 0) 1.0 else 0.0)
            }
            // Crossover keluaran SUB/LOW/MID/HIGH
            put("xo_on", 0.0)
            for (b in listOf("sub", "low", "mid", "high")) {
                put("xo_${b}_gain", 0.0); put("xo_${b}_mute", 0.0)
            }
            // Graphic EQ 31 band
            put("geq_on", 0.0)
            for (i in 0..30) put("geq_$i", 0.0)
            // Parametric EQ 5 band
            put("peq_on", 0.0)
            val pf = doubleArrayOf(100.0, 300.0, 1000.0, 3000.0, 8000.0)
            for (i in 1..5) {
                put("peq${i}_freq", pf[i - 1]); put("peq${i}_gain", 0.0)
                put("peq${i}_q", 1.0)
            }
            // Compressor, De-Esser, Saturator
            put("comp_on", 0.0); put("comp_thr", -18.0); put("comp_ratio", 3.0)
            put("comp_attack", 10.0); put("comp_release", 150.0); put("comp_makeup", 0.0)
            put("de_on", 0.0); put("de_freq", 6500.0); put("de_thr", -20.0)
            put("de_amount", 70.0)
            put("sat_on", 0.0); put("sat_drive", 30.0); put("sat_mix", 50.0)
            // Reverb
            put("rev_on", 0.0); put("rev_size", 60.0); put("rev_damp", 50.0)
            put("rev_wet", 25.0)
            // Vocal Delay
            put("vd_on", 0.0); put("vd_time", 380.0); put("vd_feedback", 35.0)
            put("vd_echo", 40.0); put("vd_lowcut", 120.0); put("vd_highcut", 6000.0)
            put("vd_duck", 0.0); put("vd_pingpong", 1.0); put("vd_throw", 1.0)
            // Harmonice: harmoni/doubler berbasis nada dasar
            put("har_on", 0.0); put("har_mode", 0.0); put("har_voices", 3.0)
            put("har_key", 0.0); put("har_scale", 0.0); put("har_pitchtune", 0.0)
            put("har_color", 50.0); put("har_space", 30.0); put("har_wet", 45.0)
            put("har_gain", 0.0)
            // ImmerSIB: ruang konser imersif
            put("imm_on", 0.0); put("imm_scene", 0.0); put("imm_width", 60.0)
            put("imm_distance", 40.0); put("imm_early", 40.0); put("imm_late", 50.0)
            put("imm_spatial", 45.0); put("imm_gain", 0.0)
            // 8D
            put("d8_on", 0.0); put("d8_speed", 15.0); put("d8_depth", 70.0)
            put("d8_direction", 0.0); put("d8_mix", 80.0)
            // Guitar FX Rig
            put("gtr_on", 0.0); put("gtr_gate", -45.0); put("gtr_drive", 40.0)
            put("gtr_amp", 50.0); put("gtr_bass", 0.0); put("gtr_mid", 0.0)
            put("gtr_treble", 0.0); put("gtr_cabinet", 1.0); put("gtr_presence", 0.0)
            // Anti-feedback mic
            put("af_on", 0.0); put("af_sens", 60.0); put("af_shift", 0.0)
            // Pemutar musik: nada dan tempo terpisah
            put("pl_pitch", 0.0); put("pl_tempo", 100.0); put("pl_gain", 0.0)
            // Rak plugin PLA
            put("plg_on", 0.0); put("plg_mix", 50.0)
            put("plg_slot1", 0.0); put("plg_slot2", 0.0); put("plg_slot3", 0.0)
            // Latensi: ukuran buffer pilihan (frame)
            put("buf_frames", 256.0)
        }
    }
}
