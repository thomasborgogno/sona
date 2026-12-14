package com.bortho.sona.work

import com.bortho.sona.audio.PcmFile
import com.bortho.sona.separation.SeparationEngine
import com.bortho.sona.separation.SeparationEngineType
import java.io.File

/** Engines available to the worker, chosen per band. */
class SeparationEngines(private val engines: Map<SeparationEngineType, SeparationEngine>) {
    fun get(type: SeparationEngineType): SeparationEngine = engines[type] ?: error("Motore di separazione non disponibile: $type")
}

/** Stem arithmetic, backed by the :processing module. */
fun interface StemOps {
    fun subtractToRest(mix: PcmFile, guitars: List<PcmFile>, out: File): PcmFile
}
