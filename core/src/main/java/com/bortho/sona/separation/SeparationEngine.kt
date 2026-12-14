package com.bortho.sona.separation

import android.net.Uri
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import java.io.File

enum class SeparationEngineType { ON_DEVICE, MVSEP }

data class SeparationRequest(
    /** Original imported file (some engines upload it as-is). */
    val source: Uri,
    /** The same audio decoded to stereo 48 kHz PCM. */
    val mix: PcmFile,
    val layout: StemLayout,
    /** Scratch directory owned by this request; the engine may write anything here. */
    val workDir: File,
)

/**
 * Guitar stems, stereo 48 kHz, exactly mix.frames long:
 * [Stem.GUITAR] for [StemLayout.SINGLE_GUITAR], [Stem.LEAD] + [Stem.RHYTHM] for [StemLayout.LEAD_RHYTHM].
 * [Stem.REST] is not produced by engines: it is computed as mix minus guitars.
 */
data class SeparationResult(val stems: Map<Stem, PcmFile>)

fun interface SeparationProgress {
    fun report(fraction: Float, message: String)
}

class SeparationException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface SeparationEngine {
    val type: SeparationEngineType
    fun supports(layout: StemLayout): Boolean
    suspend fun separate(request: SeparationRequest, progress: SeparationProgress): SeparationResult
}
