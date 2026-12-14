package com.bortho.sona.processing.demucs

import android.content.Context
import com.bortho.sona.processing.net.await
import com.bortho.sona.processing.net.streamTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Downloads and locates the demucs.cpp htdemucs_6s weights (~55 MB) under filesDir/models/.
 * Downloads go to a `.part` file and are renamed atomically after size and magic checks.
 */
class DemucsModelManager(context: Context, private val okHttp: OkHttpClient) {
    val modelFile: File = File(File(context.filesDir, "models"), MODEL_NAME)
    private val mutex = Mutex()

    /** True when the model file exists and passes the sanity checks (cheap: size + 4-byte magic). */
    fun isModelReady(): Boolean = isValidModel(modelFile)

    /** Ensures the model is on disk, downloading it if needed. [progress] receives 0..1. Returns the model file. */
    suspend fun ensureModel(progress: (Float) -> Unit = {}): File = mutex.withLock {
        if (isModelReady()) return@withLock modelFile
        withContext(Dispatchers.IO) {
            modelFile.parentFile?.mkdirs()
            val part = File(modelFile.path + ".part")
            part.delete()
            try {
                val response = okHttp.newCall(Request.Builder().url(MODEL_URL).build()).await()
                response.use {
                    if (!it.isSuccessful) throw IOException("Download del modello non riuscito (HTTP ${it.code})")
                    val body = it.body
                    val declared = body.contentLength()
                    var last = -1f
                    body.streamTo(part) { read, total ->
                        val len = if (total > 0) total else EXPECTED_BYTES
                        val p = (read.toFloat() / len).coerceIn(0f, 1f)
                        if (p - last >= 0.01f) { last = p; progress(p) }
                    }
                    if (declared > 0 && part.length() != declared) {
                        throw IOException("Download del modello incompleto (${part.length()} di $declared byte)")
                    }
                }
                if (!isValidModel(part)) throw IOException("Il file del modello scaricato non è valido")
                modelFile.delete()
                if (!part.renameTo(modelFile)) throw IOException("Impossibile salvare il modello")
                progress(1f)
                modelFile
            } finally {
                part.delete()
            }
        }
    }

    fun deleteModel() {
        modelFile.delete()
    }

    companion object {
        const val MODEL_NAME = "ggml-model-htdemucs-6s-f16.bin"
        const val MODEL_URL = "https://huggingface.co/datasets/Retrobear/demucs.cpp/resolve/main/$MODEL_NAME"
        /** Size of the file published at [MODEL_URL] (checked 2026-12). */
        const val EXPECTED_BYTES = 54_855_129L
        private const val MAGIC_6S = 0x646d6336 // "dmc6", little-endian on disk

        internal fun isValidModel(f: File): Boolean {
            if (!f.isFile) return false
            val len = f.length()
            // Exact size expected; tolerate a re-upload of similar size as long as the magic is right.
            if (len < 40_000_000L || len > 80_000_000L) return false
            return runCatching {
                RandomAccessFile(f, "r").use { raf ->
                    val b = ByteArray(4)
                    raf.readFully(b)
                    val magic = (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or
                        ((b[2].toInt() and 0xFF) shl 16) or ((b[3].toInt() and 0xFF) shl 24)
                    magic == MAGIC_6S
                }
            }.getOrDefault(false)
        }
    }
}
