package com.pla.studioaudio.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.pla.studioaudio.audio.AudioEngine
import com.pla.studioaudio.audio.Decoder
import com.pla.studioaudio.audio.PluginLoader
import com.pla.studioaudio.dsp.Analysis
import com.pla.studioaudio.dsp.Params
import com.pla.studioaudio.dsp.PitchTempo
import java.io.File

class MainActivity : Activity() {
    private val params = Params()
    private lateinit var engine: AudioEngine
    private lateinit var root: LinearLayout
    private lateinit var titleView: TextView
    private var screen = "beranda"
    private var originalPcm: FloatArray? = null
    private var renderThread: Thread? = null

    companion object {
        const val REQ_MUSIC = 11
        const val REQ_PRESET_IMPORT = 12
        const val REQ_PRESET_EXPORT = 13
        const val REQ_PLUGIN = 14
        const val REQ_MIC = 15
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = AudioEngine(params)
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 64)
        }
        scroll.addView(root)
        setContentView(scroll)
        loadLastPreset()
        show("beranda")
    }

    override fun onDestroy() {
        saveLastPreset()
        engine.stop()
        super.onDestroy()
    }

    // ---------- pembantu tampilan ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun header(text: String) {
        titleView = TextView(this).apply {
            this.text = text
            textSize = 24f
            setPadding(0, dp(8), 0, dp(12))
            contentDescription = text
        }
        root.addView(titleView)
    }

    private fun section(text: String) {
        root.addView(TextView(this).apply {
            this.text = text
            textSize = 19f
            setPadding(0, dp(18), 0, dp(6))
            contentDescription = "Bagian $text"
        })
    }

    private fun info(text: String): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 16f
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(tv)
        return tv
    }

    private fun menuButton(label: String, desc: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            textSize = 18f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            contentDescription = desc
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(60)).apply {
                bottomMargin = dp(8)
            }
        })
    }

    private fun backButton() {
        menuButton("Kembali ke Beranda", "Kembali ke Beranda") { show("beranda") }
    }

    private fun sliderRow(label: String, param: String, min: Double, max: Double,
                          step: Double, unit: String,
                          format: (Double) -> String = { v ->
                              if (v == v.toInt().toDouble()) v.toInt().toString()
                              else "%.1f".format(v)
                          }) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val valueView = TextView(this).apply { textSize = 16f }
        val bar = SeekBar(this)
        val steps = ((max - min) / step).toInt().coerceAtLeast(1)
        bar.max = steps
        fun refresh() {
            val v = params.get(param)
            bar.progress = ((v - min) / step).toInt().coerceIn(0, steps)
            valueView.text = "$label: ${format(v)} $unit"
            bar.contentDescription = "$label, ${format(v)} $unit"
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    params.set(param, min + progress * step)
                    val v = params.get(param)
                    valueView.text = "$label: ${format(v)} $unit"
                    bar.contentDescription = "$label, ${format(v)} $unit"
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) { onParamCommitted(param) }
        })
        row.addView(valueView)
        row.addView(bar)
        root.addView(row)
        refresh()
    }

    private fun switchRow(label: String, param: String) {
        root.addView(Switch(this).apply {
            text = label
            textSize = 17f
            isChecked = params.on(param)
            contentDescription = label
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, checked ->
                params.set(param, if (checked) 1.0 else 0.0)
                announce("$label ${if (checked) "nyala" else "mati"}")
            }
        })
    }

    private fun choiceRow(label: String, param: String, options: List<String>) {
        val btn = Button(this).apply {
            textSize = 17f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)).apply {
                bottomMargin = dp(8)
            }
        }
        fun refresh() {
            val idx = params.idx(param).coerceIn(0, options.size - 1)
            btn.text = "$label: ${options[idx]}"
            btn.contentDescription = "$label, ${options[idx]}. Ketuk untuk mengganti."
        }
        btn.setOnClickListener {
            val next = (params.idx(param) + 1) % options.size
            params.set(param, next.toDouble())
            refresh()
            announce("$label ${options[next]}")
            onParamCommitted(param)
        }
        root.addView(btn)
        refresh()
    }

    private fun announce(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun onParamCommitted(param: String) {
        if (param == "pl_pitch" || param == "pl_tempo") renderPlayer()
        saveLastPreset()
    }

    // ---------- navigasi ----------
    private fun show(name: String) {
        screen = name
        root.removeAllViews()
        when (name) {
            "beranda" -> screenHome()
            "pemutar" -> screenPlayer()
            "saluran" -> screenChannels()
            "routing" -> screenRouting()
            "vokal" -> screenVocal()
            "ruang" -> screenSpace()
            "eq" -> screenEq()
            "crossover" -> screenCrossover()
            "preset" -> screenPreset()
            "plugin" -> screenPlugin()
            "pengaturan" -> screenSettings()
        }
    }

    private fun screenHome() {
        header("PLA Studio Audio")
        info(engine.statusText)
        if (!engine.running) {
            menuButton("Nyalakan Mesin Audio",
                "Nyalakan mesin audio latensi rendah dengan mic") { startEngine() }
        } else {
            menuButton("Matikan Mesin Audio", "Matikan mesin audio") {
                engine.stop(); show("beranda")
            }
        }
        section("Menu Utama")
        menuButton("Pemutar Musik", "Pemutar musik dengan nada dan tempo terpisah") {
            show("pemutar") }
        menuButton("Saluran Mixer", "Empat saluran: sumber, gain, pan, mute, solo, PFL") {
            show("saluran") }
        menuButton("Routing dan Bus", "Routing WIRE, MATRIX, ROUTES, BUS A, BUS B, AUX") {
            show("routing") }
        menuButton("Efek Vokal", "Harmonice, Vocal Delay, dan 8D") { show("vokal") }
        menuButton("Ruang dan Gitar", "ImmerSIB, Reverb, dan Guitar FX Rig") {
            show("ruang") }
        menuButton("Equalizer dan Dinamika",
            "Graphic EQ 31 band, Parametric EQ, Compressor, De-Esser, Saturator") {
            show("eq") }
        menuButton("Crossover Keluaran", "Crossover SUB, LOW, MID, HIGH") {
            show("crossover") }
        menuButton("Preset dan Snapshot", "Simpan dan muat keadaan utuh mixer") {
            show("preset") }
        menuButton("Plugin Efek PLA", "Rak plugin efek dan muat plugin luar") {
            show("plugin") }
        menuButton("Pengaturan dan Anti-Feedback",
            "Latensi buffer, anti-feedback mic, sasaran rak FX") { show("pengaturan") }
        section("Master")
        sliderRow("Gain Master", "master_gain", -24.0, 12.0, 0.5, "desibel")
        switchRow("Mute Master", "master_mute")
        choiceRow("Sasaran Rak FX", "fx_target",
            listOf("Saluran 1", "Saluran 2", "Saluran 3", "Saluran 4", "Main"))
    }

    private fun startEngine() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        engine.start(withMic = true)
        announce(engine.statusText)
        show("beranda")
    }

    override fun onRequestPermissionsResult(requestCode: Int,
                                            permissions: Array<out String>,
                                            grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            engine.start(withMic = granted)
            announce(engine.statusText)
            show("beranda")
        }
    }

    private fun screenPlayer() {
        header("Pemutar Musik")
        backButton()
        info(if (engine.playerName.isEmpty()) "Belum ada lagu dipilih"
             else "Lagu: ${engine.playerName}")
        if (engine.playerKeyText.isNotEmpty()) info(engine.playerKeyText)
        if (engine.playerTempoText.isNotEmpty()) info(engine.playerTempoText)
        menuButton("Pilih Berkas Musik", "Pilih berkas musik dari penyimpanan") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "audio/*"
            }
            startActivityForResult(intent, REQ_MUSIC)
        }
        menuButton(if (engine.playerPlaying) "Jeda Musik" else "Putar Musik",
            "Putar atau jeda musik") {
            if (engine.playerBuffer == null) {
                announce("Pilih berkas musik dulu")
            } else {
                if (!engine.running) startEngine()
                engine.playerPlaying = !engine.playerPlaying
                show("pemutar")
            }
        }
        menuButton("Ulang dari Awal", "Ulang musik dari awal") {
            engine.playerPos = 0
            announce("Musik kembali ke awal")
        }
        section("Nada dan Tempo Terpisah")
        sliderRow("Naik Turun Nada", "pl_pitch", -12.0, 12.0, 0.5, "semitone")
        sliderRow("Tempo", "pl_tempo", 50.0, 150.0, 1.0, "persen")
        sliderRow("Gain Pemutar", "pl_gain", -24.0, 12.0, 0.5, "desibel")
        info("Nada mengubah tinggi suara tanpa mengubah tempo. " +
            "Tempo mengubah kecepatan tanpa mengubah nada.")
    }

    private fun screenChannels() {
        header("Saluran Mixer")
        backButton()
        val sources = listOf("Mic", "Pemutar Musik", "Nada Uji 440 Hz", "Senyap")
        val dests = listOf("MAIN", "BUS A", "BUS B", "AUX")
        for (ch in 1..4) {
            section("Saluran $ch")
            choiceRow("Sumber Saluran $ch", "ch${ch}_source", sources)
            sliderRow("Gain Saluran $ch", "ch${ch}_gain", -24.0, 12.0, 0.5, "desibel")
            sliderRow("Pan Saluran $ch", "ch${ch}_pan", -1.0, 1.0, 0.05, "",
                { v -> when {
                    v < -0.05 -> "kiri ${(-v * 100).toInt()} persen"
                    v > 0.05 -> "kanan ${(v * 100).toInt()} persen"
                    else -> "tengah"
                } })
            switchRow("Mute Saluran $ch", "ch${ch}_mute")
            switchRow("Solo Saluran $ch", "ch${ch}_solo")
            switchRow("PFL Saluran $ch, dengar sebelum fader", "ch${ch}_pfl")
            choiceRow("Tujuan WIRE Saluran $ch", "ch${ch}_dest", dests)
        }
    }

    private fun screenRouting() {
        header("Routing dan Bus")
        backButton()
        choiceRow("Mode Routing", "routing_mode",
            listOf("WIRE", "MATRIX", "ROUTES"))
        info("WIRE: satu kabel tujuan per saluran, diatur di Saluran Mixer. " +
            "MATRIX: tiap saluran bisa ke semua bus dengan level sendiri. " +
            "ROUTES: pola rute siap pakai.")
        section("Pola ROUTES")
        choiceRow("Pola Rute", "route_preset",
            listOf("Karaoke, semua ke MAIN",
                "Streaming, mic ke MAIN dan BUS A",
                "Band, vokal AUX, gitar BUS B",
                "Rekaman bersih, mic ke BUS A"))
        section("MATRIX: Level Saluran ke Bus")
        val busNames = listOf("MAIN", "BUS A", "BUS B", "AUX")
        for (ch in 1..4) {
            for (bus in 0..3) {
                sliderRow("Saluran $ch ke ${busNames[bus]}", "mtx_${ch}_$bus",
                    0.0, 1.0, 0.05, "", { v -> "${(v * 100).toInt()} persen" })
            }
        }
        section("Bus dan AUX")
        sliderRow("Gain BUS A", "busA_gain", -24.0, 12.0, 0.5, "desibel")
        sliderRow("Gain BUS B", "busB_gain", -24.0, 12.0, 0.5, "desibel")
        sliderRow("Gain AUX", "aux_gain", -24.0, 12.0, 0.5, "desibel")
        sliderRow("Kembalian AUX ke MAIN", "aux_return", -24.0, 12.0, 0.5, "desibel")
    }

    private fun screenVocal() {
        header("Efek Vokal")
        backButton()
        section("Harmonice, Harmoni Vokal")
        switchRow("Aktifkan Harmonice", "har_on")
        choiceRow("Mode Harmonice", "har_mode", listOf("Harmoni", "Doubler"))
        sliderRow("Jumlah Suara Harmoni", "har_voices", 2.0, 5.0, 1.0, "suara")
        choiceRow("Nada Dasar Harmoni", "har_key", Analysis.NOTE_NAMES.toList())
        choiceRow("Skala Harmoni", "har_scale", listOf("Mayor", "Minor"))
        switchRow("Pitch Tune, koreksi nada lead ke skala", "har_pitchtune")
        sliderRow("Color Harmonice", "har_color", 0.0, 100.0, 1.0, "persen")
        sliderRow("Space Harmonice", "har_space", 0.0, 100.0, 1.0, "persen")
        sliderRow("Wet Harmonice", "har_wet", 0.0, 100.0, 1.0, "persen")
        sliderRow("Gain Harmonice", "har_gain", -24.0, 12.0, 0.5, "desibel")

        section("Vocal Delay")
        switchRow("Aktifkan Vocal Delay", "vd_on")
        sliderRow("Waktu Delay", "vd_time", 20.0, 4000.0, 10.0, "milidetik")
        sliderRow("Feedback Delay", "vd_feedback", 0.0, 90.0, 1.0, "persen")
        sliderRow("Level Echo", "vd_echo", 0.0, 100.0, 1.0, "persen")
        sliderRow("Low Cut Gema", "vd_lowcut", 20.0, 1000.0, 10.0, "hertz")
        sliderRow("High Cut Gema", "vd_highcut", 1000.0, 16000.0, 100.0, "hertz")
        sliderRow("Ducking Gema", "vd_duck", 0.0, 100.0, 1.0, "persen")
        switchRow("Ping-Pong Kiri Kanan", "vd_pingpong")
        switchRow("Throw, kirim suara ke gema", "vd_throw")

        section("8D, Suara Berputar")
        switchRow("Aktifkan 8D", "d8_on")
        sliderRow("Kecepatan Putaran 8D", "d8_speed", 1.0, 100.0, 1.0, "",
            { v -> "%.2f hertz".format(v / 100.0) })
        sliderRow("Kedalaman 8D", "d8_depth", 0.0, 100.0, 1.0, "persen")
        choiceRow("Arah Putaran 8D", "d8_direction",
            listOf("Searah Jarum Jam", "Berlawanan Jarum Jam"))
        sliderRow("Mix 8D", "d8_mix", 0.0, 100.0, 1.0, "persen")
    }

    private fun screenSpace() {
        header("Ruang dan Gitar")
        backButton()
        section("ImmerSIB, Ruang Konser Imersif")
        switchRow("Aktifkan ImmerSIB", "imm_on")
        choiceRow("Scene ImmerSIB", "imm_scene", engine.mixer.immerSib.sceneNames)
        sliderRow("Lebar Panggung", "imm_width", 0.0, 100.0, 1.0, "persen")
        sliderRow("Jarak Dengar", "imm_distance", 0.0, 100.0, 1.0, "persen")
        sliderRow("Ruang Awal", "imm_early", 0.0, 100.0, 1.0, "persen")
        sliderRow("Ruang Akhir", "imm_late", 0.0, 100.0, 1.0, "persen")
        sliderRow("Mix Spasial", "imm_spatial", 0.0, 100.0, 1.0, "persen")
        sliderRow("Gain ImmerSIB", "imm_gain", -24.0, 12.0, 0.5, "desibel")

        section("Reverb")
        switchRow("Aktifkan Reverb", "rev_on")
        sliderRow("Ukuran Ruang Reverb", "rev_size", 0.0, 100.0, 1.0, "persen")
        sliderRow("Redaman Reverb", "rev_damp", 0.0, 100.0, 1.0, "persen")
        sliderRow("Wet Reverb", "rev_wet", 0.0, 100.0, 1.0, "persen")

        section("Guitar FX Rig")
        switchRow("Aktifkan Guitar FX Rig", "gtr_on")
        sliderRow("Ambang Noise Gate Gitar", "gtr_gate", -70.0, -10.0, 1.0, "desibel")
        sliderRow("Drive Overdrive Gitar", "gtr_drive", 0.0, 100.0, 1.0, "persen")
        sliderRow("Gain Ampli Gitar", "gtr_amp", 0.0, 100.0, 1.0, "persen")
        sliderRow("Bass Ampli", "gtr_bass", -12.0, 12.0, 0.5, "desibel")
        sliderRow("Mid Ampli", "gtr_mid", -12.0, 12.0, 0.5, "desibel")
        sliderRow("Treble Ampli", "gtr_treble", -12.0, 12.0, 0.5, "desibel")
        sliderRow("Presence Ampli", "gtr_presence", -12.0, 12.0, 0.5, "desibel")
        switchRow("Kabinet Speaker Gitar", "gtr_cabinet")
    }

    private fun screenEq() {
        header("Equalizer dan Dinamika")
        backButton()
        section("Graphic EQ 31 Band")
        switchRow("Aktifkan Graphic EQ 31 Band", "geq_on")
        for (i in 0..30) {
            val freq = Params.GEQ_FREQS[i]
            val label = if (freq >= 1000) "Band ${freq / 1000} kilohertz"
                        else "Band ${freq.toInt()} hertz"
            sliderRow(label, "geq_$i", -15.0, 15.0, 0.5, "desibel")
        }
        section("Parametric EQ")
        switchRow("Aktifkan Parametric EQ", "peq_on")
        for (i in 1..5) {
            sliderRow("Frekuensi Parametric $i", "peq${i}_freq",
                20.0, 16000.0, 10.0, "hertz")
            sliderRow("Gain Parametric $i", "peq${i}_gain", -15.0, 15.0, 0.5, "desibel")
            sliderRow("Lebar Q Parametric $i", "peq${i}_q", 0.3, 8.0, 0.1, "")
        }
        section("Compressor")
        switchRow("Aktifkan Compressor", "comp_on")
        sliderRow("Ambang Compressor", "comp_thr", -48.0, 0.0, 1.0, "desibel")
        sliderRow("Rasio Compressor", "comp_ratio", 1.0, 20.0, 0.5, "banding 1")
        sliderRow("Attack Compressor", "comp_attack", 0.1, 100.0, 0.1, "milidetik")
        sliderRow("Release Compressor", "comp_release", 10.0, 1000.0, 10.0, "milidetik")
        sliderRow("Makeup Gain Compressor", "comp_makeup", 0.0, 24.0, 0.5, "desibel")
        section("De-Esser")
        switchRow("Aktifkan De-Esser", "de_on")
        sliderRow("Frekuensi De-Esser", "de_freq", 3000.0, 12000.0, 100.0, "hertz")
        sliderRow("Ambang De-Esser", "de_thr", -48.0, 0.0, 1.0, "desibel")
        sliderRow("Kekuatan De-Esser", "de_amount", 0.0, 100.0, 1.0, "persen")
        section("Saturator")
        switchRow("Aktifkan Saturator", "sat_on")
        sliderRow("Drive Saturator", "sat_drive", 0.0, 100.0, 1.0, "persen")
        sliderRow("Mix Saturator", "sat_mix", 0.0, 100.0, 1.0, "persen")
    }

    private fun screenCrossover() {
        header("Crossover Keluaran")
        backButton()
        info("Membagi keluaran menjadi SUB di bawah 80 hertz, LOW 80 sampai " +
            "250 hertz, MID 250 sampai 4000 hertz, HIGH di atas 4000 hertz.")
        switchRow("Aktifkan Crossover", "xo_on")
        for ((id, label) in listOf("sub" to "SUB", "low" to "LOW",
                                   "mid" to "MID", "high" to "HIGH")) {
            section("Band $label")
            sliderRow("Gain $label", "xo_${id}_gain", -24.0, 12.0, 0.5, "desibel")
            switchRow("Mute $label", "xo_${id}_mute")
        }
    }

    private fun presetDir(): File = File(filesDir, "preset").apply { mkdirs() }

    private fun screenPreset() {
        header("Preset dan Snapshot")
        backButton()
        info("Preset menyimpan keadaan utuh mixer dan semua efek, " +
            "setara berkas sesi .smix di komputer.")
        val nameInput = EditText(this).apply {
            hint = "Nama preset"
            contentDescription = "Kolom nama preset"
            textSize = 17f
        }
        root.addView(nameInput)
        menuButton("Simpan Preset", "Simpan keadaan mixer sekarang sebagai preset") {
            val name = nameInput.text.toString().trim()
                .ifEmpty { "Preset ${System.currentTimeMillis() / 1000}" }
            val file = File(presetDir(), name.replace(Regex("[^A-Za-z0-9 _-]"), "_") +
                ".plamix")
            file.writeText(params.toPresetText(name))
            announce("Preset $name tersimpan")
            show("preset")
        }
        section("Preset Tersimpan")
        val files = presetDir().listFiles { f -> f.name.endsWith(".plamix") }
            ?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) info("Belum ada preset tersimpan")
        for (file in files) {
            val name = file.nameWithoutExtension
            menuButton("Muat Preset $name", "Muat preset $name") {
                val parsed = Params.fromPresetText(file.readText())
                if (parsed != null) {
                    params.restore(parsed.second)
                    renderPlayer()
                    announce("Preset ${parsed.first} dimuat")
                    show("beranda")
                } else announce("Berkas preset tidak dikenal")
            }
            menuButton("Hapus Preset $name", "Hapus preset $name") {
                file.delete()
                announce("Preset $name dihapus")
                show("preset")
            }
        }
        section("Berkas Preset")
        menuButton("Ekspor Preset ke Berkas", "Ekspor preset ke berkas .plamix") {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_TITLE, "preset.plamix")
            }
            startActivityForResult(intent, REQ_PRESET_EXPORT)
        }
        menuButton("Impor Preset dari Berkas", "Impor preset dari berkas .plamix") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_PRESET_IMPORT)
        }
    }

    private fun screenPlugin() {
        header("Plugin Efek PLA")
        backButton()
        info("Padanan host plugin VST3 di Android: rak efek dengan format " +
            "plugin PLA. Plugin bawaan dan plugin luar pilihan Anda dimuat " +
            "dinamis ke tiga slot.")
        switchRow("Aktifkan Rak Plugin", "plg_on")
        sliderRow("Mix Plugin", "plg_mix", 0.0, 100.0, 1.0, "persen")
        val names = engine.mixer.pluginHost.names()
        choiceRow("Slot Plugin 1", "plg_slot1", names)
        choiceRow("Slot Plugin 2", "plg_slot2", names)
        choiceRow("Slot Plugin 3", "plg_slot3", names)
        section("Plugin Luar")
        val classInput = EditText(this).apply {
            hint = "Nama kelas plugin, contoh com.contoh.EfekSaya"
            contentDescription = "Kolom nama kelas plugin luar"
            textSize = 16f
        }
        root.addView(classInput)
        menuButton("Muat Plugin Luar dari Berkas",
            "Pilih berkas plugin .dex atau .jar untuk dimuat") {
            pluginClassName = classInput.text.toString().trim()
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_PLUGIN)
        }
        info("Hanya muat plugin dari sumber yang Anda percaya. " +
            "Plugin berjalan di dalam aplikasi ini.")
    }

    private var pluginClassName = ""

    private fun screenSettings() {
        header("Pengaturan dan Anti-Feedback")
        backButton()
        section("Latensi Rendah")
        info("Padanan ASIO di Android: jalur AAudio latensi rendah. " +
            "Buffer kecil berarti latensi kecil, tetapi HP lemah bisa tersendat.")
        choiceRow("Ukuran Buffer", "buf_frames",
            listOf("128 frame", "256 frame", "512 frame", "1024 frame"))
        info("Perkiraan latensi sekarang " +
            "${"%.1f".format(engine.estimatedLatencyMs())} milidetik. " +
            "Perubahan buffer berlaku saat mesin dinyalakan ulang.")
        section("Anti-Feedback Mic")
        switchRow("Aktifkan Anti-Feedback", "af_on")
        sliderRow("Kepekaan Anti-Feedback", "af_sens", 0.0, 100.0, 1.0, "persen")
        switchRow("Geser Nada 5 Hertz Anti-Feedback", "af_shift")
        val notch = engine.mixer.antiFeedback.lastNotchHz
        info(if (notch > 0) "Notch terakhir dipasang di ${notch.toInt()} hertz"
             else "Belum ada dengungan feedback yang ditangani")
        section("Tentang")
        info("PLA Studio Audio: mixer digital mandiri untuk vokal, karaoke, " +
            "gitar, dan streaming. Semua efek ditulis sendiri untuk PLA.")
    }

    // ---------- pemutar ----------
    private fun renderPlayer() {
        val original = originalPcm ?: return
        renderThread?.interrupt()
        renderThread = Thread {
            val rendered = PitchTempo.render(
                original, params.get("pl_pitch"),
                params.get("pl_tempo") / 100.0, engine.sampleRate)
            if (!Thread.currentThread().isInterrupted) {
                val keepRatio = if (engine.playerBuffer != null &&
                    engine.playerBuffer!!.isNotEmpty())
                    engine.playerPos.toDouble() / engine.playerBuffer!!.size else 0.0
                engine.playerBuffer = rendered
                engine.playerPos = (keepRatio * rendered.size).toInt()
                    .coerceIn(0, maxOf(0, rendered.size - 2))
            }
        }.apply { start() }
    }

    private fun loadMusic(uri: Uri) {
        announce("Memuat musik")
        Thread {
            try {
                val result = Decoder.decode(this, uri, engine.sampleRate)
                originalPcm = result.pcm
                val mono = FloatArray(result.pcm.size / 2) {
                    (result.pcm[it * 2] + result.pcm[it * 2 + 1]) * 0.5f
                }
                val key = Analysis.detectKey(mono, engine.sampleRate)
                val bpm = Analysis.detectTempoBpm(mono, engine.sampleRate)
                runOnUiThread {
                    engine.playerName = uri.lastPathSegment ?: "Musik"
                    engine.playerKeyText = "Nada dasar terdeteksi: " +
                        "${Analysis.NOTE_NAMES[key.root]} " +
                        if (key.minor) "minor" else "mayor"
                    engine.playerTempoText = if (bpm > 0)
                        "Tempo terdeteksi: ${bpm.toInt()} BPM" else ""
                    engine.playerPos = 0
                    renderPlayer()
                    announce("Musik siap. ${engine.playerKeyText}. " +
                        engine.playerTempoText)
                    if (screen == "pemutar") show("pemutar")
                }
            } catch (e: Exception) {
                runOnUiThread { announce("Gagal memuat musik: ${e.message}") }
            }
        }.start()
    }

    // ---------- preset terakhir ----------
    private fun saveLastPreset() {
        try {
            File(filesDir, "terakhir.plamix")
                .writeText(params.toPresetText("Terakhir"))
        } catch (e: Exception) { }
    }

    private fun loadLastPreset() {
        try {
            val f = File(filesDir, "terakhir.plamix")
            if (f.exists()) {
                Params.fromPresetText(f.readText())?.let { params.restore(it.second) }
            }
        } catch (e: Exception) { }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_MUSIC -> loadMusic(uri)
            REQ_PRESET_IMPORT -> {
                try {
                    val text = contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                    val parsed = Params.fromPresetText(text)
                    if (parsed != null) {
                        params.restore(parsed.second)
                        renderPlayer()
                        announce("Preset ${parsed.first} dimuat")
                        show("beranda")
                    } else announce("Berkas preset tidak dikenal")
                } catch (e: Exception) {
                    announce("Gagal impor preset: ${e.message}")
                }
            }
            REQ_PRESET_EXPORT -> {
                try {
                    contentResolver.openOutputStream(uri)?.use {
                        it.write(params.toPresetText("Preset PLA Studio Audio")
                            .toByteArray())
                    }
                    announce("Preset diekspor")
                } catch (e: Exception) {
                    announce("Gagal ekspor preset: ${e.message}")
                }
            }
            REQ_PLUGIN -> {
                try {
                    require(pluginClassName.isNotEmpty()) {
                        "Isi nama kelas plugin dulu"
                    }
                    val file = File(filesDir, "plugin-luar.dex")
                    contentResolver.openInputStream(uri)?.use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    val plugin = PluginLoader.load(this, file, pluginClassName)
                    engine.mixer.pluginHost.plugins.add(plugin)
                    announce("Plugin ${plugin.name} dimuat")
                    show("plugin")
                } catch (e: Exception) {
                    announce("Gagal memuat plugin: ${e.message}")
                }
            }
        }
    }
}
