package com.bortho.sona.tuner

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** Microphone tuner: AudioRecord 48 kHz mono + YIN, median-smoothed. Requires RECORD_AUDIO (SecurityException closes the flow). */
class MicTuner(context: Context) : Tuner {
    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission")
    override fun readings(referenceA4Hz: Float): Flow<TunerReading?> = flow {
        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = if (supportsUnprocessed()) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val record = AudioRecord(source, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, HOP * 8))
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
            record.startRecording()
            val detector = YinPitchDetector(SR, WINDOW)
            val smoother = PitchSmoother()
            val window = FloatArray(WINDOW)
            val shorts = ShortArray(HOP)
            var filled = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                var got = 0
                while (got < HOP) {
                    val r = record.read(shorts, got, HOP - got)
                    if (r < 0) error("AudioRecord read error $r")
                    got += r
                }
                System.arraycopy(window, HOP, window, 0, WINDOW - HOP)
                for (i in 0 until HOP) window[WINDOW - HOP + i] = shorts[i] / 32768f
                filled = minOf(WINDOW, filled + HOP)
                if (filled < WINDOW) continue
                var e = 0.0
                for (v in window) e += v * v
                val rms = sqrt(e / WINDOW).toFloat()
                val level = (rms * 4f).coerceIn(0f, 1f)
                val hz = if (rms > MIN_RMS) detector.detect(window) else null
                val smoothed = smoother.push(hz)
                emit(
                    smoothed?.let {
                        val (name, cents) = NoteNames.fromFrequency(it, referenceA4Hz)
                        TunerReading(it, name, cents, level)
                    },
                )
            }
        } finally {
            runCatching { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() }
            record.release()
        }
    }.flowOn(Dispatchers.IO)

    private fun supportsUnprocessed(): Boolean {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }

    private companion object {
        const val SR = 48_000
        const val WINDOW = 4096
        const val HOP = 1024
        const val MIN_RMS = 0.003f
    }
}

/** Median over the last few voiced frames; resets after a few unvoiced frames or a large jump. */
internal class PitchSmoother(private val size: Int = 5, private val maxMisses: Int = 3) {
    private val hist = ArrayDeque<Double>()
    private var misses = 0

    fun push(hz: Float?): Float? {
        if (hz == null) {
            if (++misses >= maxMisses) hist.clear()
            return if (hist.size >= 2 && misses < maxMisses) median() else null
        }
        misses = 0
        val semis = 12 * ln(hz / 440.0) / ln(2.0)
        // a new note (> 1 semitone away from current median): restart history
        if (hist.size >= 2 && abs(semis - medianSemis()) > 1.0) {
            hist.clear()
        }
        hist.addLast(semis)
        if (hist.size > size) hist.removeFirst()
        return if (hist.size >= 2) median() else null
    }

    private fun medianSemis(): Double {
        val s = hist.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun median(): Float = (440.0 * 2.0.pow(medianSemis() / 12)).toFloat()
}
