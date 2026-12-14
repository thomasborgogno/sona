package com.bortho.sona.processing.demucs

import android.content.Context
import android.util.Log
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.processing.codec.Resampler
import com.bortho.sona.processing.pcm.PcmRandomAccess
import com.bortho.sona.processing.pcm.PcmWriter
import com.bortho.sona.processing.pcm.StemMath
import com.bortho.sona.separation.SeparationEngine
import com.bortho.sona.separation.SeparationEngineType
import com.bortho.sona.separation.SeparationException
import com.bortho.sona.separation.SeparationProgress
import com.bortho.sona.separation.SeparationRequest
import com.bortho.sona.separation.SeparationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * On-device guitar separation with demucs.cpp (htdemucs_6s, guitar source).
 *
 * The mix is processed in chunks of [chunkSeconds] (+ [marginSeconds] each side, crossfaded) so that memory does
 * not grow with song length: each chunk is resampled 48 -> 44.1 kHz, separated, resampled back and streamed to
 * disk. Only the guitar stem is kept.
 *
 * Measured with the same native code (bench/demucs_bench.cpp), arm64, Xiaomi Pad 6 (Snapdragon 870):
 * - Upstream demucs.cpp: ~9.5 s of compute per second of audio, 4 threads no faster than 1, peak RSS ~2.2 GB.
 * - With the Sona patches (see cpp/third_party/README.md), 4 threads pinned to the big cores: ~1.0-1.2 s per
 *   second of audio (a 5-minute song in ~5-6 min), peak RSS ~0.85 GB with 30 s chunks; output equal to upstream
 *   within float rounding (SNR ~70 dB).
 */
class OnDeviceDemucsEngine(
    @Suppress("unused") private val context: Context,
    private val modelManager: DemucsModelManager,
    private val chunkSeconds: Int = 30,
    private val marginSeconds: Int = 2,
    private val threads: Int = defaultThreads(),
) : SeparationEngine {
    override val type = SeparationEngineType.ON_DEVICE

    override fun supports(layout: StemLayout): Boolean = layout == StemLayout.SINGLE_GUITAR

    override suspend fun separate(request: SeparationRequest, progress: SeparationProgress): SeparationResult =
        withContext(Dispatchers.IO) {
            if (!supports(request.layout)) {
                throw SeparationException("La separazione solista/ritmica non è disponibile on-device: usa MVSEP.")
            }
            request.workDir.mkdirs()
            val model = try {
                modelManager.ensureModel { p -> progress.report(0.05f * p, "Download del modello Demucs…") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SeparationException("Impossibile scaricare il modello Demucs. Controlla la connessione.", e)
            }

            var mix = request.mix
            if (mix.channels != 2) mix = StemMath.toStereo(mix, File(request.workDir, "demucs_mix_stereo.pcm"))
            val total = mix.frames
            if (total == 0L) throw SeparationException("Il brano è vuoto.")

            progress.report(0.05f, "Caricamento del modello Demucs…")
            DemucsNative.nativeSetThreads(threads)
            val handle = DemucsNative.nativeLoadModel(model.path)
            if (handle == 0L) {
                modelManager.deleteModel()
                throw SeparationException("Modello Demucs non valido: verrà riscaricato al prossimo tentativo.")
            }
            val out = File(request.workDir, "guitar_demucs.pcm")
            try {
                if (DemucsNative.nativeSourceCount(handle) != 6) throw SeparationException("Il modello Demucs non ha lo stem chitarra.")
                val plan = ChunkPlan(total, chunkSeconds * SAMPLE_RATE.toLong(), marginSeconds * SAMPLE_RATE.toLong())
                val n = plan.chunks.size
                val job = currentCoroutineContext()
                PcmWriter(out, 2).use { writer ->
                    val stitcher = ChunkStitcher(2) { data, from, frames -> writer.writeFloats(data, frames, from) }
                    for (chunk in plan.chunks) {
                        job.ensureActive()
                        val base = 0.07f + 0.93f * chunk.index / n
                        val msg = "Separazione della chitarra on-device (parte ${chunk.index + 1} di $n)…"
                        progress.report(base, msg)
                        val t0 = System.nanoTime()
                        val in48 = PcmRandomAccess.readFloats(mix.file, 2, chunk.start, chunk.frames)
                        val in44 = Resampler.resampleAll(in48, chunk.frames, SAMPLE_RATE, DemucsNative.SAMPLE_RATE, 2)
                        val frames44 = in44.size / 2
                        var lastReported = 0f
                        val guitar44 = DemucsNative.nativeSeparate(handle, in44, frames44, DemucsNative.SOURCE_GUITAR) { f ->
                            if (f - lastReported >= 0.02f) {
                                lastReported = f
                                progress.report(base + 0.93f * f.coerceIn(0f, 1f) / n, msg)
                            }
                            job.isActive
                        }
                        if (guitar44 == null) {
                            job.ensureActive()
                            throw SeparationException("Separazione interrotta.")
                        }
                        var guitar48 = Resampler.resampleAll(guitar44, frames44, DemucsNative.SAMPLE_RATE, SAMPLE_RATE, 2)
                        if (guitar48.size != chunk.frames * 2) guitar48 = guitar48.copyOf(chunk.frames * 2)
                        stitcher.add(chunk, plan.chunks.getOrNull(chunk.index + 1), guitar48)
                        Log.d(TAG, "chunk ${chunk.index + 1}/$n (${chunk.frames / SAMPLE_RATE} s) in ${(System.nanoTime() - t0) / 1_000_000} ms")
                    }
                }
                StemMath.fitToFrames(PcmFile(out, 2), request.mix.frames)
                progress.report(1f, "Separazione completata")
                SeparationResult(mapOf(Stem.GUITAR to PcmFile(out, 2)))
            } catch (e: Throwable) {
                out.delete()
                when (e) {
                    is CancellationException, is SeparationException -> throw e
                    is OutOfMemoryError -> throw SeparationException("Memoria insufficiente per la separazione on-device.", e)
                    else -> throw SeparationException("Errore durante la separazione on-device: ${e.message}", e)
                }
            } finally {
                DemucsNative.nativeFreeModel(handle)
            }
        }

    companion object {
        private const val TAG = "OnDeviceDemucs"

        /**
         * One thread per big core (CPUs faster than the slowest cluster), at most 4: memory bandwidth limits the
         * gain beyond that, and LITTLE cores would only slow down the statically split loops. On Snapdragon 870
         * (4 + 4 cores): 4 threads ~2x faster than 1; 8 unpinned threads ~25% slower than 4 pinned.
         */
        fun defaultThreads(): Int {
            val n = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val freqs = (0 until n).map { cpu ->
                runCatching {
                    File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                }.getOrDefault(0L)
            }
            val known = freqs.filter { it > 0 }
            val big = if (known.size == n && known.distinct().size > 1) known.count { it > known.min() } else n
            return big.coerceIn(1, 4)
        }

        /** Approximate peak native memory of one separation with 30 s chunks (measured, see class doc). */
        const val ESTIMATED_PEAK_BYTES = 1_000_000_000L
    }
}
