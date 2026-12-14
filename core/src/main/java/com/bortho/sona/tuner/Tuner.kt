package com.bortho.sona.tuner

import kotlinx.coroutines.flow.Flow

/** [noteName] in Italian solfège with octave, e.g. "Mi2"; [cents] deviation from the nearest equal-tempered note. */
data class TunerReading(val frequencyHz: Float, val noteName: String, val cents: Float, val level: Float)

interface Tuner {
    /** Microphone readings while collected (requires RECORD_AUDIO). Emits null when no stable pitch. */
    fun readings(referenceA4Hz: Float = 440f): Flow<TunerReading?>
}
