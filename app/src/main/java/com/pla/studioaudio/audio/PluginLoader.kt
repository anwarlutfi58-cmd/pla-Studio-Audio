package com.pla.studioaudio.audio

import android.content.Context
import com.pla.studioaudio.dsp.PlaFxPlugin
import dalvik.system.DexClassLoader
import java.io.File

/**
 * Host plugin PLA: memuat plugin efek luar (.dex/.jar) pilihan pengguna
 * secara dinamis. Kelas plugin wajib menerapkan PlaFxPlugin dan punya
 * konstruktor tanpa argumen. Nama kelas dibaca dari berkas pendamping
 * "<nama>.txt" berisi nama kelas lengkap, atau dicoba dari nama berkas.
 */
object PluginLoader {
    fun load(context: Context, file: File, className: String): PlaFxPlugin {
        val optimized = File(context.codeCacheDir, "pla-plugins")
        optimized.mkdirs()
        val loader = DexClassLoader(
            file.absolutePath, optimized.absolutePath, null,
            context.classLoader)
        val clazz = loader.loadClass(className)
        val instance = clazz.getDeclaredConstructor().newInstance()
        require(instance is PlaFxPlugin) {
            "Kelas $className tidak menerapkan antarmuka plugin PLA"
        }
        return instance
    }
}
