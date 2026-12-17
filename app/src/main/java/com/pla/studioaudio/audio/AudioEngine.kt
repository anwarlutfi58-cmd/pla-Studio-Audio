package com.pla.studioaudio.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.pla.studioaudio.dsp.Mixer
import com.pla.studioaudio.dsp.Params
import kotlin.math.PI
import kotlin.math.sin

/**
 * Mesin audio latensi rendah: padanan ASIO di Android memakai jalur
 * AAudio lewat AudioTrack/AudioRecord mode PERFORMANCE_MODE_LOW_LATENCY
 * dengan buffer kecil pilihan pengguna.
 */
class AudioEngine(val params: Params) {
    val sampleRate = 48000
    val mixer = Mixer(sampleRate, params)

    @Volatile var running = false
        private set
    @Volatile var micActive = false
        private set
    var statusText = "Mesin mati"
        private set

    // Pemutar musik: buffer hasil render nada/tempo.
    @Volatile var playerBuffer: FloatArray? = null
    @Volatile var playerPlaying = false
    @Volatile var playerLoop = true
    @Volatile var playerPos = 0
    var playerName = ""
    var playerKeyText = ""
    var playerTempoText = ""

    private var track: AudioTrack? = null
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var micThread: Thread? = null

    // Ring buffer mic mono.
    private val micRing = FloatArray(sampleRate)
    @Volatile private var micWrite = 0
    @Volatile private var micRead = 0
    private var tonePhase = 0.0

    fun bufferFrames(): Int {
        val v = params.get("buf_frames")
        // Pilihan layar menyimpan indeks 0..3; nilai lama menyimpan frame.
        return if (v < 64) listOf(128, 256, 512, 1024)[v.toInt().coerceIn(0, 3)]
               else v.toInt().coerceIn(64, 2048)
    }

    fun estimatedLatencyMs(): Double {
        return (bufferFrames() * 2.0) / sampleRate * 1000.0
    }

    @SuppressLint("MissingPermission")
    fun start(withMic: Boolean): Boolean {
        if (running) return true
        val blockFrames = bufferFrames()
        val trackBufBytes = blockFrames * 2 * 4 * 2
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build())
            .setBufferSizeInBytes(trackBufBytes)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track?.state != AudioTrack.STATE_INITIALIZED) {
            statusText = "Keluaran audio gagal dimulai"
            return false
        }
        if (withMic) startMic(blockFrames)
        running = true
        track?.play()
        thread = Thread({ renderLoop(blockFrames) }, "pla-studio-audio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        statusText = "Mesin jalan, buffer $blockFrames frame, " +
            "perkiraan latensi ${"%.1f".format(estimatedLatencyMs())} milidetik" +
            if (micActive) ", mic aktif" else ", mic mati"
        return true
    }

    @SuppressLint("MissingPermission")
    private fun startMic(blockFrames: Int) {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT)
                val rec = AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(maxOf(minBuf, blockFrames * 4 * 4))
                    .build()
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    record = rec
                    rec.startRecording()
                    micActive = true
                    micThread = Thread({
                        val buf = FloatArray(blockFrames)
                        while (micActive) {
                            val n = rec.read(buf, 0, blockFrames,
                                AudioRecord.READ_BLOCKING)
                            if (n > 0) {
                                for (i in 0 until n) {
                                    micRing[micWrite] = buf[i]
                                    micWrite = (micWrite + 1) % micRing.size
                                }
                            }
                        }
                    }, "pla-studio-mic").apply { start() }
                    return
                }
                rec.release()
            } catch (e: Exception) {
                // Coba sumber berikutnya.
            }
        }
        micActive = false
    }

    fun stop() {
        running = false
        micActive = false
        try { thread?.join(500) } catch (e: Exception) { }
        try { micThread?.join(300) } catch (e: Exception) { }
        try { track?.stop() } catch (e: Exception) { }
        track?.release(); track = null
        try { record?.stop() } catch (e: Exception) { }
        record?.release(); record = null
        statusText = "Mesin mati"
    }

    private fun renderLoop(blockFrames: Int) {
        val sources = Array(4) { FloatArray(blockFrames * 2) }
        val out = FloatArray(blockFrames * 2)
        while (running) {
            for (ch in 1..4) {
                fillSource(sources[ch - 1], blockFrames,
                    params.idx("ch${ch}_source"), ch)
            }
            mixer.process(sources, blockFrames, out)
            track?.write(out, 0, blockFrames * 2, AudioTrack.WRITE_BLOCKING)
        }
    }

    private fun fillSource(dst: FloatArray, frames: Int, source: Int, ch: Int) {
        when (source) {
            0 -> { // Mic
                for (f in 0 until frames) {
                    val v = if (micActive && micRead != micWrite) {
                        val s = micRing[micRead]
                        micRead = (micRead + 1) % micRing.size
                        s
                    } else 0f
                    dst[f * 2] = v; dst[f * 2 + 1] = v
                }
            }
            1 -> { // Pemutar musik (hanya saluran pertama yang memilihnya maju)
                val buf = playerBuffer
                val gain = com.pla.studioaudio.dsp.dbToLin(params.get("pl_gain")).toFloat()
                for (f in 0 until frames) {
                    var l = 0f; var r = 0f
                    if (buf != null && playerPlaying && buf.isNotEmpty()) {
                        if (playerPos >= buf.size) {
                            if (playerLoop) playerPos = 0 else playerPlaying = false
                        }
                        if (playerPlaying && playerPos + 1 < buf.size) {
                            l = buf[playerPos] * gain
                            r = buf[playerPos + 1] * gain
                            playerPos += 2
                        }
                    }
                    dst[f * 2] = l; dst[f * 2 + 1] = r
                }
            }
            2 -> { // Nada uji 440 Hz
                for (f in 0 until frames) {
                    tonePhase += 2.0 * PI * 440.0 / sampleRate
                    val v = (sin(tonePhase) * 0.25).toFloat()
                    dst[f * 2] = v; dst[f * 2 + 1] = v
                }
            }
            else -> dst.fill(0f)
        }
    }
}
