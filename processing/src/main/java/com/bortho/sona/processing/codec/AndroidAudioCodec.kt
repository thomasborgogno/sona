package com.bortho.sona.processing.codec

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.bortho.sona.audio.PcmFile
import com.bortho.sona.audio.SAMPLE_RATE
import com.bortho.sona.audio.codec.AudioCodec
import android.util.Log
import com.bortho.sona.processing.pcm.PcmWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * [AudioCodec] on MediaExtractor / MediaCodec / MediaMuxer.
 *
 * Decoding streams to disk (bounded memory) through [Resampler] to 48 kHz.
 *
 * Opus priming: the encoder writes its lookahead (312 frames) as OpusHead pre-skip, and the platform decoder
 * drops pre-skip frames at the start. Measured on Android 16 (Xiaomi Pad 6) the round trip nevertheless comes
 * out 312 frames EARLY (the delay is compensated twice), so the first time it encodes, the codec measures the net
 * round-trip offset with a short click (encode -> Ogg -> MediaExtractor/MediaCodec decode) and compensates by
 * prepending silence (or skipping input) when encoding. Result: decoding our .ogg starts sample-aligned with the
 * original PCM. The end is padded to whole 20 ms Opus frames, so a decoded file is up to ~20 ms longer than the
 * source: callers that know the exact length (e.g. the song's frame count) should trim with StemMath.fitToFrames.
 */
class AndroidAudioCodec(private val context: Context) : AudioCodec {

    override suspend fun decodeToPcm(source: Uri, out: File, forceStereo: Boolean, onProgress: (Float) -> Unit): PcmFile =
        withContext(Dispatchers.IO) {
            // Our own stems (.ogg Opus): libopus in-process, much faster than the platform decoder on some devices.
            val path = source.path
            if ((source.scheme == null || source.scheme == "file") && path != null && path.endsWith(".ogg", ignoreCase = true)) {
                MediaDecoding.decodeOggFast(File(path), out, forceStereo)?.let {
                    onProgress(1f)
                    return@withContext it
                }
            }
            val extractor = MediaExtractor()
            try {
                when (source.scheme) {
                    null, "file" -> extractor.setDataSource(requireNotNull(source.path))
                    else -> context.contentResolver.openAssetFileDescriptor(source, "r").use { afd ->
                        requireNotNull(afd) { "Cannot open $source" }
                        extractor.setDataSource(afd)
                    }
                }
                MediaDecoding.decode(extractor, out, forceStereo, onProgress)
            } finally {
                extractor.release()
            }
        }

    override suspend fun encodeOpus(pcm: PcmFile, out: File, bitrateBps: Int, onProgress: (Float) -> Unit) =
        withContext(Dispatchers.IO) { MediaDecoding.encodeOpus(pcm, out, bitrateBps, onProgress) }
}

/** Context-free core of [AndroidAudioCodec] (also usable from instrumentation / shell tests). */
object MediaDecoding {
    private const val TIMEOUT_US = 10_000L
    private const val OPUS_FRAME = 960 // 20 ms at 48 kHz

    suspend fun decode(extractor: MediaExtractor, out: File, forceStereo: Boolean, onProgress: (Float) -> Unit): PcmFile {
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("Nessuna traccia audio nel file")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
        val srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val outChannels = if (forceStereo || srcChannels >= 2) 2 else 1

        val codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw IOException("Formato audio non supportato: $mime", e)
        }
        var writer: PcmWriter? = null
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            writer = PcmWriter(out, outChannels)
            val w = writer
            val sink = Resampler.Sink { data, frames -> w.writeFloats(data, frames) }
            var converter: SampleConverter? = null
            var resampler: Resampler? = null
            var floatBuf = FloatArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var lastProgress = -1f

            fun applyFormat(f: MediaFormat) {
                val ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val enc = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else PcmEncoding.PCM_16BIT
                converter = SampleConverter(enc, ch, outChannels)
                if (resampler?.inRate != rate) {
                    resampler?.flush(sink)
                    resampler = Resampler(rate, SAMPLE_RATE, outChannels)
                }
            }

            var outputDone = false
            var progressed = true
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    // Wait for an input slot only when the previous round made no progress.
                    val idx = codec.dequeueInputBuffer(if (progressed) 0 else TIMEOUT_US)
                    progressed = false
                    if (idx >= 0) {
                        progressed = true
                        val buf = codec.getInputBuffer(idx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(idx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                } else {
                    progressed = false
                }
                val o = codec.dequeueOutputBuffer(info, if (progressed) 0 else TIMEOUT_US)
                if (o != MediaCodec.INFO_TRY_AGAIN_LATER) progressed = true
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> applyFormat(codec.outputFormat)
                    o >= 0 -> {
                        if (converter == null) applyFormat(codec.outputFormat)
                        val conv = converter!!
                        if (info.size > 0) {
                            val buf = codec.getOutputBuffer(o)!!
                            buf.position(info.offset).limit(info.offset + info.size)
                            val frames = conv.framesIn(info.size)
                            if (floatBuf.size < frames * outChannels) floatBuf = FloatArray(frames * outChannels)
                            val got = conv.convert(buf, floatBuf)
                            resampler!!.process(floatBuf, got, sink)
                            if (durationUs > 0) {
                                val p = (info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f)
                                if (p - lastProgress >= 0.01f) { lastProgress = p; onProgress(p) }
                            }
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            resampler?.flush(sink)
            onProgress(1f)
        } catch (e: Throwable) {
            writer?.close(); writer = null
            out.delete()
            throw e
        } finally {
            writer?.close()
            runCatching { codec.stop() }
            codec.release()
        }
        return PcmFile(out, outChannels)
    }

    /** Frames libopus output must move to match the platform decoder; null = not measured yet, [NO_FAST] = unusable. */
    @Volatile private var libopusShift: Int? = null
    private val shiftLock = Mutex()
    private const val NO_FAST = Int.MIN_VALUE

    /**
     * Decodes one of our Ogg Opus files with libopus, sample-aligned with the platform decoder (the encoder's
     * calibration and every file already stored assume its timing). Null when the fast path can't be used: the
     * caller then decodes with MediaCodec.
     */
    suspend fun decodeOggFast(ogg: File, out: File, forceStereo: Boolean): PcmFile? {
        if (!OpusNative.isAvailable) return null
        val dir = out.absoluteFile.parentFile ?: File(".")
        val shift = libopusShift ?: shiftLock.withLock { libopusShift ?: measureLibopusShift(dir).also { libopusShift = it } }
        if (shift == NO_FAST) return null
        val (_, channels) = OpusNative.decode(ogg, out, forceStereo, shift) ?: return null
        return PcmFile(out, channels)
    }

    /** Encodes a click once and decodes it both ways: the difference of where the click lands is the shift. */
    private suspend fun measureLibopusShift(dir: File): Int {
        val clickAt = 9_600
        val frames = 24_000
        val src = File(dir, ".opusfast.pcm"); val ogg = File(dir, ".opusfast.ogg")
        val viaPlatform = File(dir, ".opusfast_p.pcm"); val viaLibopus = File(dir, ".opusfast_l.pcm")
        return try {
            val click = calibrationClick()
            PcmWriter(src, 1).use { w ->
                val buf = FloatArray(frames)
                click.copyInto(buf, clickAt)
                w.writeFloats(buf, frames)
            }
            encodeOpusRaw(PcmFile(src, 1), ogg, 64_000, 0, 0) {}
            val ex = MediaExtractor()
            val platform = try {
                ex.setDataSource(ogg.path)
                decode(ex, viaPlatform, false) {}
            } finally {
                ex.release()
            }
            val (libFrames, _) = OpusNative.decode(ogg, viaLibopus, false, 0) ?: return NO_FAST
            val p = clickPosition(platform, click)
            val l = clickPosition(PcmFile(viaLibopus, 1), click, libFrames.toInt())
            val shift = l - p
            Log.i(TAG, "libopus vs platform decoder: $shift frames")
            if (p < 0 || l < 0 || kotlin.math.abs(shift) > 4_000) NO_FAST else shift
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "libopus alignment check failed: using MediaCodec", e)
            NO_FAST
        } finally {
            src.delete(); ogg.delete(); viaPlatform.delete(); viaLibopus.delete()
        }
    }

    private fun calibrationClick() = FloatArray(48) { (0.8 * Math.sin(Math.PI * it / 47)).toFloat() }

    /** Frame where [click] best matches the mono [pcm] (-1 if none). */
    private fun clickPosition(pcm: PcmFile, click: FloatArray, frames: Int = pcm.frames.toInt()): Int {
        val y = com.bortho.sona.processing.pcm.PcmRandomAccess.readFloats(pcm.file, 1, 0, frames)
        var best = Double.NEGATIVE_INFINITY; var bestPos = -1
        for (p in 0 until y.size - click.size) {
            var s = 0.0
            for (i in click.indices) s += click[i] * y[p + i]
            if (s > best) { best = s; bestPos = p }
        }
        return bestPos
    }

    /**
     * Net start offset (frames) of an Opus encode -> Ogg -> decode round trip on this device, measured once:
     * positive = decoded audio comes out early (e.g. pre-skip dropped twice), negative = late.
     */
    @Volatile private var opusRoundTripOffset: Int? = null

    suspend fun encodeOpus(pcm: PcmFile, out: File, bitrateBps: Int, onProgress: (Float) -> Unit) {
        val offset = opusRoundTripOffset ?: calibrateOpus(out.absoluteFile.parentFile ?: File(".")).also { opusRoundTripOffset = it }
        // Early output -> prepend silence; late output -> skip leading input frames.
        encodeOpusRaw(pcm, out, bitrateBps, leadSilence = maxOf(0, offset).toLong(), skip = maxOf(0, -offset).toLong(), onProgress)
    }

    /** Encodes and decodes a click, returning the measured offset (0 if inconclusive). */
    internal suspend fun calibrateOpus(dir: File): Int {
        val clickAt = 9_600
        val frames = 24_000
        val src = File(dir, ".opuscal.pcm"); val ogg = File(dir, ".opuscal.ogg"); val dec = File(dir, ".opuscal_dec.pcm")
        return try {
            val click = FloatArray(48) { (0.8 * Math.sin(Math.PI * it / 47)).toFloat() }
            PcmWriter(src, 1).use { w ->
                val buf = FloatArray(frames)
                click.copyInto(buf, clickAt)
                w.writeFloats(buf, frames)
            }
            encodeOpusRaw(PcmFile(src, 1), ogg, 64_000, 0, 0) {}
            val ex = MediaExtractor()
            val decoded = try {
                ex.setDataSource(ogg.path)
                decode(ex, dec, false) {}
            } finally {
                ex.release()
            }
            val y = com.bortho.sona.processing.pcm.PcmRandomAccess.readFloats(decoded.file, 1, 0, decoded.frames.toInt())
            var best = Double.NEGATIVE_INFINITY; var bestPos = -1
            for (p in 0 until y.size - click.size) {
                var s = 0.0
                for (i in click.indices) s += click[i] * y[p + i]
                if (s > best) { best = s; bestPos = p }
            }
            val d = clickAt - bestPos
            Log.i(TAG, "Opus round-trip offset: $d frames")
            if (bestPos < 0 || kotlin.math.abs(d) > 4_000) 0 else d
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Opus calibration failed", e)
            0
        } finally {
            src.delete(); ogg.delete(); dec.delete()
        }
    }

    private suspend fun encodeOpusRaw(
        pcm: PcmFile, out: File, bitrateBps: Int, leadSilence: Long, skip: Long, onProgress: (Float) -> Unit,
    ) {
        require(pcm.channels == 1 || pcm.channels == 2)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, pcm.channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, OPUS_FRAME * 8 * pcm.channels * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val tmp = File(out.path + ".tmp")
        tmp.delete()
        var muxer: MediaMuxer? = null
        val frameBytes = 2 * pcm.channels
        val fileFrames = maxOf(0L, pcm.frames - skip)
        val totalFrames = leadSilence + fileFrames
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            var muxTrack = -1
            val info = MediaCodec.BufferInfo()
            var framesQueued = 0L
            var inputDone = false
            var outputDone = false
            var lastProgress = -1f
            RandomAccessFile(pcm.file, "r").use { raf ->
                val channel = raf.channel
                channel.position(minOf(skip, pcm.frames) * frameBytes)
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()
                    var progressed = false
                    while (!inputDone) {
                        val idx = codec.dequeueInputBuffer(0)
                        if (idx < 0) break
                        progressed = true
                        val buf = codec.getInputBuffer(idx)!!
                        buf.clear()
                        val cap = buf.capacity() / frameBytes
                        // Whole Opus frames per buffer when possible.
                        val perBuf = if (cap >= OPUS_FRAME) cap / OPUS_FRAME * OPUS_FRAME else cap
                        val n = minOf(perBuf.toLong(), totalFrames - framesQueued).toInt()
                        val pts = framesQueued * 1_000_000L / SAMPLE_RATE
                        if (n <= 0) {
                            codec.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val silent = minOf(n.toLong(), maxOf(0L, leadSilence - framesQueued)).toInt()
                            repeat(silent * frameBytes) { buf.put(0.toByte()) }
                            buf.limit(n * frameBytes)
                            while (buf.hasRemaining()) {
                                if (channel.read(buf) < 0) throw IOException("PCM file truncated")
                            }
                            buf.flip()
                            codec.queueInputBuffer(idx, 0, n * frameBytes, pts, 0)
                            framesQueued += n
                        }
                    }
                    // Drain everything available; wait briefly only when nothing happened.
                    while (true) {
                        val o = codec.dequeueOutputBuffer(info, if (progressed) 0 else 2_000)
                        if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        progressed = true
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            check(muxTrack < 0) { "Opus encoder format changed twice" }
                            muxTrack = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                        } else if (o >= 0) {
                            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (!isConfig && info.size > 0) {
                                if (muxTrack < 0) { // some encoders skip INFO_OUTPUT_FORMAT_CHANGED
                                    muxTrack = muxer.addTrack(codec.outputFormat)
                                    muxer.start()
                                }
                                val buf = codec.getOutputBuffer(o)!!
                                buf.position(info.offset).limit(info.offset + info.size)
                                muxer.writeSampleData(muxTrack, buf, info)
                                if (totalFrames > 0) {
                                    val p = (info.presentationTimeUs * SAMPLE_RATE / 1_000_000f / totalFrames).coerceIn(0f, 1f)
                                    if (p - lastProgress >= 0.01f) { lastProgress = p; onProgress(p) }
                                }
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { outputDone = true; break }
                        }
                    }
                }
            }
            if (muxTrack < 0) throw IOException("Encoder Opus: nessun dato prodotto")
            muxer.stop()
            muxer.release(); muxer = null
            if (!tmp.renameTo(out)) {
                out.delete()
                if (!tmp.renameTo(out)) throw IOException("Cannot rename ${tmp.name}")
            }
            onProgress(1f)
        } finally {
            runCatching { muxer?.release() }
            runCatching { codec.stop() }
            codec.release()
            tmp.delete()
        }
    }

    private const val TAG = "AndroidAudioCodec"
}
