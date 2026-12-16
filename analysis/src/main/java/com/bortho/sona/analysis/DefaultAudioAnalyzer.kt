package com.bortho.sona.analysis

import com.bortho.sona.analysis.dsp.readMonoDecimated
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Tempo map (DP beat tracking with drift), meter/downbeats, key (Krumhansl-Kessler) and sections
 * (bar-level self-similarity + Foote novelty) for a live mix. Pure Kotlin.
 */
class DefaultAudioAnalyzer : AudioAnalyzer {

    override suspend fun analyze(mix: PcmFile, onProgress: (Float) -> Unit): AnalysisResult =
        withContext(Dispatchers.Default) {
            val ctx = coroutineContext
            val check = { ctx.ensureActive() }
            onProgress(0f)
            val durationMs = mix.durationMs
            val x = readMonoDecimated(mix, DECIMATION, check) { onProgress(0.25f * it) }
            val sr = SAMPLE_RATE / DECIMATION
            val spec = computeSpectralFeatures(x, sr, check) { onProgress(0.25f + 0.35f * it) }
            val chromaF = computeChroma(x, sr, check) { onProgress(0.6f + 0.15f * it) }
            check()
            val beatsRes = BeatTracker.track(spec.onset, spec.frameRate, check)
            onProgress(0.85f)
            val beatTimes = DoubleArray(beatsRes.beatFrames.size) { spec.frameTime(beatsRes.beatFrames[it]) }
            val feats = beatFeatures(beatTimes, spec, chromaF)
            val beatInBar = DownbeatDetector.detect(feats)
            check()

            val beats = beatTimes.indices.map { Beat((beatTimes[it] * 1000).roundToLong().coerceAtLeast(0), beatInBar[it]) }
            val bpm = if (beatTimes.size >= 2) {
                val ibi = DoubleArray(beatTimes.size - 1) { beatTimes[it + 1] - beatTimes[it] }
                60.0 / median(ibi)
            } else 60.0 * spec.frameRate / beatsRes.globalPeriod

            val key = estimateKey(feats, chromaF)
            onProgress(0.9f)
            val sections = sections(feats, beatTimes, beatInBar, durationMs, check)
            onProgress(1f)
            AnalysisResult(beats, (bpm * 10).roundToInt() / 10.0, key, sections)
        }

    override suspend fun trackBeats(pcm: PcmFile, bpm: Double, onProgress: (Float) -> Unit): List<Long> =
        withContext(Dispatchers.Default) {
            val ctx = coroutineContext
            val check = { ctx.ensureActive() }
            onProgress(0f)
            val x = readMonoDecimated(pcm, DECIMATION, check) { onProgress(0.4f * it) }
            val spec = computeSpectralFeatures(x, SAMPLE_RATE / DECIMATION, check) { onProgress(0.4f + 0.5f * it) }
            val period = 60.0 / bpm.coerceIn(30.0, 300.0) * spec.frameRate
            val res = BeatTracker.track(spec.onset, spec.frameRate, check, periodHint = period)
            onProgress(1f)
            res.beatFrames.map { (spec.frameTime(it) * 1000).roundToLong().coerceAtLeast(0) }
        }

    private fun estimateKey(f: BeatFeatures, c: ChromaFeatures): String? {
        val g = DoubleArray(12)
        if (f.chroma.isNotEmpty()) {
            for (v in f.chroma) for (i in 0 until 12) g[i] += v[i]
        } else {
            // no beats: frame chroma, L1-normalized per frame
            for (t in 0 until c.frames) {
                var s = 0.0
                for (i in 0 until 12) s += c.chroma[t * 12 + i]
                if (s > 0) for (i in 0 until 12) g[i] += c.chroma[t * 12 + i] / s
            }
        }
        val k = KeyDetector.estimate(g) ?: return null
        return if (k.correlation < 0.5) null else k.name
    }

    private fun beatFeatures(beatTimes: DoubleArray, spec: SpectralFeatures, c: ChromaFeatures): BeatFeatures {
        val n = beatTimes.size
        val ibi = if (n >= 2) median(DoubleArray(n - 1) { beatTimes[it + 1] - beatTimes[it] }) else 0.5
        val bands = spec.melBands
        val chroma = Array(n) { DoubleArray(12) }
        val mel = Array(n) { DoubleArray(bands) }
        val low = DoubleArray(n)
        val energy = DoubleArray(n)
        val cent = DoubleArray(n)
        for (i in 0 until n) {
            val t0 = beatTimes[i]
            val t1 = if (i + 1 < n) beatTimes[i + 1] else t0 + ibi
            // short STFT frames in [t0, t1)
            val f0 = max(0, spec.timeToFrame(t0).roundToInt())
            val f1 = min(spec.frames, max(f0 + 1, spec.timeToFrame(t1).roundToInt()))
            var cnt = 0
            for (t in f0 until f1) {
                for (b in 0 until bands) mel[i][b] += spec.logMel[t * bands + b].toDouble()
                energy[i] += spec.energyDb[t]
                cent[i] += spec.centroid[t]
                cnt++
            }
            if (cnt > 0) {
                for (b in 0 until bands) mel[i][b] /= cnt
                energy[i] /= cnt; cent[i] /= cnt
            } else energy[i] = -100.0
            // low-band onset peak near the beat
            val bf = spec.timeToFrame(t0).roundToInt()
            var lo = 0.0
            for (t in max(0, bf - 2)..min(spec.frames - 1, bf + 2)) lo = max(lo, spec.lowOnset[t].toDouble())
            low[i] = lo
            // chroma frames whose centre lies in the beat
            var any = false
            for (t in 0 until c.frames) {
                val ct = c.frameCenterTime(t)
                if (ct < t0) continue
                if (ct >= t1) break
                for (q in 0 until 12) chroma[i][q] += c.chroma[t * 12 + q].toDouble()
                any = true
            }
            if (!any && c.frames > 0) {
                val t = ((t0 + t1) / 2 * c.sampleRate - c.winSize / 2.0).div(c.hop).roundToInt().coerceIn(0, c.frames - 1)
                for (q in 0 until 12) chroma[i][q] += c.chroma[t * 12 + q].toDouble()
            }
            var nrm = 0.0
            for (q in 0 until 12) nrm += chroma[i][q] * chroma[i][q]
            nrm = sqrt(nrm)
            if (nrm > 0) for (q in 0 until 12) chroma[i][q] /= nrm
        }
        return BeatFeatures(chroma, low, mel, energy, cent)
    }

    private fun sections(
        f: BeatFeatures,
        beatTimes: DoubleArray,
        beatInBar: IntArray,
        durationMs: Long,
        check: () -> Unit,
    ): List<DetectedSection> {
        val down = beatInBar.indices.filter { beatInBar[it] == 1 }
        if (down.size < 2) return listOf(DetectedSection(0, durationMs, "Brano"))
        val barBeats = down.toIntArray()
        val segs = SectionSegmenter.segment(f, barBeats, check)
        if (segs.isEmpty()) return listOf(DetectedSection(0, durationMs, "Brano"))
        val out = ArrayList<DetectedSection>()
        for ((i, s) in segs.withIndex()) {
            val start = if (i == 0) 0L else (beatTimes[barBeats[s.startBar]] * 1000).roundToLong()
            val end = if (i == segs.size - 1) durationMs else (beatTimes[barBeats[s.endBar]] * 1000).roundToLong()
            if (end > start) out.add(DetectedSection(start, end, s.name))
        }
        // keep contiguity if a degenerate section was dropped
        for (i in 1 until out.size) if (out[i].startMs != out[i - 1].endMs) out[i] = out[i].copy(startMs = out[i - 1].endMs)
        if (out.isEmpty()) return listOf(DetectedSection(0, durationMs, "Brano"))
        return out
    }

    private companion object {
        const val DECIMATION = 4 // 48 kHz -> 12 kHz
    }
}
