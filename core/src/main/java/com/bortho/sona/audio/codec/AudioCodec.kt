package com.bortho.sona.audio.codec

import android.net.Uri
import com.bortho.sona.audio.PcmFile
import java.io.File

/** Decoding/encoding between compressed files and [PcmFile]. Implemented with MediaExtractor/MediaCodec/MediaMuxer. */
interface AudioCodec {
    /**
     * Decodes any file Android can read (mp3, wav, flac, m4a/aac, ogg/opus...) from a content:// or file:// [source]
     * to 48 kHz 16-bit PCM at [out]. Resamples when needed. Mono stays mono unless [forceStereo];
     * more than 2 channels are downmixed to stereo.
     */
    suspend fun decodeToPcm(source: Uri, out: File, forceStereo: Boolean = false, onProgress: (Float) -> Unit = {}): PcmFile

    /** Encodes [pcm] to Ogg/Opus at [out] with the given bitrate (bits per second). */
    suspend fun encodeOpus(pcm: PcmFile, out: File, bitrateBps: Int, onProgress: (Float) -> Unit = {})
}
