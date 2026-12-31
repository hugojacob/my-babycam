/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.media.MediaCodecList
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin ITU-T G.711 mu-law (PCMU) and A-law (PCMA) 256-entry lookup-table decoder.
 * Reference: ITU-T Recommendation G.711 (1988) Table 1 (A-law) & Table 2 (mu-law).
 */
object G711Codec {

    val MULAW_TO_PCM16: ShortArray = ShortArray(256) { index ->
        val u = index xor 0xFF
        val sign = u and 0x80
        val exponent = (u ushr 4) and 0x07
        val mantissa = u and 0x0F
        val magnitude = (((mantissa shl 3) + 0x84) shl exponent) - 0x84
        (if (sign != 0) -magnitude else magnitude).toShort()
    }

    val ALAW_TO_PCM16: ShortArray = ShortArray(256) { index ->
        val a = index xor 0x55
        val sign = a and 0x80
        val segment = (a and 0x70) ushr 4
        var magnitude = (a and 0x0F) shl 4
        magnitude = when (segment) {
            0 -> magnitude + 8
            1 -> magnitude + 0x108
            else -> (magnitude + 0x108) shl (segment - 1)
        }
        (if (sign != 0) magnitude else -magnitude).toShort()
    }

    /**
     * Decodes G.711 samples from [input] (`position..limit`) into [output] as 16-bit signed PCM.
     * Performs zero heap allocations.
     */
    fun decodeInto(input: ByteBuffer, output: ByteBuffer, isAlaw: Boolean): Int {
        val table = if (isAlaw) ALAW_TO_PCM16 else MULAW_TO_PCM16
        val sampleCount = input.remaining()
        val startPos = input.position()
        val order = output.order()
        val littleEndian = order == ByteOrder.LITTLE_ENDIAN
        for (i in 0 until sampleCount) {
            val code = input.get(startPos + i).toInt() and 0xFF
            val pcm = table[code].toInt()
            if (littleEndian) {
                output.put((pcm and 0xFF).toByte())
                output.put(((pcm ushr 8) and 0xFF).toByte())
            } else {
                output.put(((pcm ushr 8) and 0xFF).toByte())
                output.put((pcm and 0xFF).toByte())
            }
        }
        return sampleCount * 2
    }

    fun decodeToShortArray(encoded: ByteArray, isAlaw: Boolean): ShortArray {
        val table = if (isAlaw) ALAW_TO_PCM16 else MULAW_TO_PCM16
        return ShortArray(encoded.size) { i ->
            table[encoded[i].toInt() and 0xFF]
        }
    }
}

data class G711CodecAvailability(
    val hasPlatformMlawDecoder: Boolean,
    val hasPlatformAlawDecoder: Boolean
) {
    val needsAnyFallback: Boolean
        get() = !hasPlatformMlawDecoder || !hasPlatformAlawDecoder

    fun needsFallbackFor(mimeType: String?): Boolean = when (mimeType) {
        MimeTypes.AUDIO_MLAW -> !hasPlatformMlawDecoder
        MimeTypes.AUDIO_ALAW -> !hasPlatformAlawDecoder
        else -> false
    }
}

data class CodecDescriptor(
    val name: String,
    val isEncoder: Boolean,
    val supportedTypes: List<String>
)

object G711SupportDetector {

    private const val C2_MLAW_DECODER = "c2.android.g711.mlaw.decoder"
    private const val C2_ALAW_DECODER = "c2.android.g711.alaw.decoder"
    private const val OMX_MLAW_DECODER = "OMX.google.g711.mlaw.decoder"
    private const val OMX_ALAW_DECODER = "OMX.google.g711.alaw.decoder"

    private val lock = Any()

    @Volatile
    private var cachedAvailability: G711CodecAvailability? = null

    @Volatile
    private var codecLoader: () -> List<CodecDescriptor> = ::loadPlatformCodecDescriptors

    fun cachedOrNull(): G711CodecAvailability? = cachedAvailability

    suspend fun prewarm(dispatcher: CoroutineDispatcher = Dispatchers.Default): G711CodecAvailability {
        cachedAvailability?.let { return it }
        return withContext(dispatcher) {
            inspectPlatformCodecs()
        }
    }

    fun inspectPlatformCodecs(): G711CodecAvailability {
        cachedAvailability?.let { return it }
        return synchronized(lock) {
            cachedAvailability?.let { return@synchronized it }
            val descriptors = runCatching { codecLoader() }.getOrElse { emptyList() }
            inspect(descriptors).also { cachedAvailability = it }
        }
    }

    internal fun resetCacheForTesting(customLoader: (() -> List<CodecDescriptor>)? = null) {
        synchronized(lock) {
            cachedAvailability = null
            codecLoader = customLoader ?: ::loadPlatformCodecDescriptors
        }
    }

    private fun loadPlatformCodecDescriptors(): List<CodecDescriptor> =
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.map { info ->
            CodecDescriptor(
                name = info.name,
                isEncoder = info.isEncoder,
                supportedTypes = info.supportedTypes.toList()
            )
        }

    fun inspect(codecs: List<CodecDescriptor>): G711CodecAvailability {
        var hasMlaw = false
        var hasAlaw = false
        for (codec in codecs) {
            if (codec.isEncoder) continue
            val nameLower = codec.name.lowercase()
            if (
                nameLower == C2_MLAW_DECODER ||
                nameLower == OMX_MLAW_DECODER.lowercase() ||
                codec.supportedTypes.any { it.equals(MimeTypes.AUDIO_MLAW, ignoreCase = true) }
            ) {
                hasMlaw = true
            }
            if (
                nameLower == C2_ALAW_DECODER ||
                nameLower == OMX_ALAW_DECODER.lowercase() ||
                codec.supportedTypes.any { it.equals(MimeTypes.AUDIO_ALAW, ignoreCase = true) }
            ) {
                hasAlaw = true
            }
        }
        return G711CodecAvailability(
            hasPlatformMlawDecoder = hasMlaw,
            hasPlatformAlawDecoder = hasAlaw
        )
    }
}

@OptIn(UnstableApi::class)
class G711DecoderException(
    message: String,
    cause: Throwable? = null
) : DecoderException(message, cause)

@OptIn(UnstableApi::class)
class G711FallbackDecoder(
    private val isAlaw: Boolean,
    val channelCount: Int,
    val sampleRate: Int,
    numInputBuffers: Int = DEFAULT_BUFFER_COUNT,
    numOutputBuffers: Int = DEFAULT_BUFFER_COUNT,
    initialInputBufferSize: Int = DEFAULT_INPUT_BUFFER_SIZE
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, G711DecoderException>(
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(numInputBuffers) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<SimpleDecoderOutputBuffer>(numOutputBuffers) as Array<SimpleDecoderOutputBuffer>)
) {
    init {
        setInitialInputBufferSize(initialInputBufferSize)
    }

    override fun getName(): String =
        if (isAlaw) "babycam-g711-alaw-lut" else "babycam-g711-mlaw-lut"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer { buffer -> releaseOutputBuffer(buffer) }

    override fun createUnexpectedDecodeException(error: Throwable): G711DecoderException =
        G711DecoderException("Unexpected G.711 decode failure", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean
    ): G711DecoderException? {
        val inputData = inputBuffer.data ?: return G711DecoderException("Null G.711 input buffer")
        val inputBytes = inputData.remaining()
        val outputBytes = inputBytes * 2
        val outData = outputBuffer.init(inputBuffer.timeUs, outputBytes)
        G711Codec.decodeInto(inputData, outData, isAlaw = isAlaw)
        outData.position(0)
        outData.limit(outputBytes)
        return null
    }

    companion object {
        private const val DEFAULT_BUFFER_COUNT = 8
        private const val DEFAULT_INPUT_BUFFER_SIZE = 4096
    }
}

/**
 * Pure-Kotlin ITU-T G.711 lookup-table fallback [DecoderAudioRenderer].
 * Instantiated ONLY when [G711SupportDetector] reports the platform lacks `c2.android.g711.*`.
 * Uses pooled [SimpleDecoderOutputBuffer] instances (zero per-packet heap allocations) and
 * respects ExoPlayer track enable/disable state (`TRACK_TYPE_AUDIO`).
 */
@OptIn(UnstableApi::class)
class G711FallbackAudioRenderer(
    private val availability: G711CodecAvailability,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink
) : DecoderAudioRenderer<G711FallbackDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = "G711FallbackAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        val mime = format.sampleMimeType ?: return C.FORMAT_UNSUPPORTED_TYPE
        if (mime != MimeTypes.AUDIO_MLAW && mime != MimeTypes.AUDIO_ALAW) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (!availability.needsFallbackFor(mime)) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        val channels = if (format.channelCount != Format.NO_VALUE) format.channelCount else 1
        val sampleRate = if (format.sampleRate != Format.NO_VALUE) format.sampleRate else 8000
        val pcmFormat = Util.getPcmFormat(C.ENCODING_PCM_16BIT, channels, sampleRate)
        return if (sinkSupportsFormat(pcmFormat)) {
            C.FORMAT_HANDLED
        } else {
            C.FORMAT_UNSUPPORTED_SUBTYPE
        }
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): G711FallbackDecoder {
        val isAlaw = format.sampleMimeType == MimeTypes.AUDIO_ALAW
        val channels = if (format.channelCount != Format.NO_VALUE) format.channelCount else 1
        val sampleRate = if (format.sampleRate != Format.NO_VALUE) format.sampleRate else 8000
        return G711FallbackDecoder(
            isAlaw = isAlaw,
            channelCount = channels,
            sampleRate = sampleRate
        )
    }

    override fun getOutputFormat(decoder: G711FallbackDecoder): Format =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, decoder.channelCount, decoder.sampleRate)
}
