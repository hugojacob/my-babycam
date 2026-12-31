/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.muxer.AnnexBToAvccConverter
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.FragmentedMp4Muxer
import com.babycam.core.streaming.RecordingSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Pooled byte array packet copied off ExoPlayer's `InternalPlaybackThread` from unflipped
 * `DecoderInputBuffer.data` (`0 until buffer.data.position()`).
 */
internal class TeedSamplePacket(
    val trackType: Int,
    val format: Format,
    var data: ByteArray,
    var size: Int,
    var timeUs: Long,
    var flags: Int
)

internal class ByteArrayPool(
    private val maxPooledArrays: Int = 64
) {
    private val lock = Any()
    private val pool = ArrayDeque<ByteArray>(maxPooledArrays)

    fun acquire(minCapacity: Int): ByteArray {
        synchronized(lock) {
            for (i in pool.indices) {
                if (pool[i].size >= minCapacity) {
                    return pool.removeAt(i)
                }
            }
        }
        return ByteArray(maxOf(minCapacity, 4096))
    }

    fun release(array: ByteArray) {
        if (array.size > MAX_RETAINED_ARRAY_BYTES) return
        synchronized(lock) {
            if (pool.size < maxPooledArrays) {
                pool.addLast(array)
            }
        }
    }

    companion object {
        private const val MAX_RETAINED_ARRAY_BYTES = 1024 * 1024
    }
}

interface AacAudioEncoder : AutoCloseable {
    val outputFormat: Format
    fun encodePcm16(pcmBytes: ByteArray, byteCount: Int, ptsUs: Long): List<EncodedAacFrame>
    fun drainEndOfStream(): List<EncodedAacFrame>
}

data class EncodedAacFrame(
    val data: ByteArray,
    val ptsUs: Long,
    val flags: Int
)

fun interface AacEncoderFactory {
    fun create(sampleRate: Int, channelCount: Int): AacAudioEncoder?
}

/**
 * Encodes 16-bit mono/stereo PCM into AAC (`audio/mp4a-latm`) via Android [MediaCodec],
 * resampling 8 kHz G.711 audio up to 16 kHz by linear interpolation and falling back to
 * `c2.android.aac.encoder` if the default encoder rejects the input parameters.
 */
object MediaCodecAacEncoderFactory : AacEncoderFactory {

    private const val C2_AAC_ENCODER = "c2.android.aac.encoder"

    override fun create(sampleRate: Int, channelCount: Int): AacAudioEncoder? {
        val targetRate = if (sampleRate < 16_000) 16_000 else sampleRate
        val bitrate = 32_000
        return tryCreateCodec(null, sampleRate, targetRate, channelCount, bitrate)
            ?: findSoftwareAacEncoderName()?.let { swName ->
                tryCreateCodec(swName, sampleRate, targetRate, channelCount, bitrate)
            }
    }

    private fun tryCreateCodec(
        codecName: String?,
        inputSampleRate: Int,
        encoderSampleRate: Int,
        channelCount: Int,
        bitrate: Int
    ): AacAudioEncoder? {
        var codec: MediaCodec? = null
        return try {
            codec = if (codecName != null) {
                MediaCodec.createByCodecName(codecName)
            } else {
                MediaCodec.createEncoderByType(MimeTypes.AUDIO_AAC)
            }
            val format = MediaFormat.createAudioFormat(
                MimeTypes.AUDIO_AAC,
                encoderSampleRate,
                channelCount
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            MediaCodecAacAudioEncoder(
                codec = codec,
                inputSampleRate = inputSampleRate,
                encoderSampleRate = encoderSampleRate,
                channelCount = channelCount,
                bitrate = bitrate
            )
        } catch (_: Throwable) {
            runCatching { codec?.release() }
            null
        }
    }

    private fun findSoftwareAacEncoderName(): String? = runCatching {
        val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        infos.firstOrNull { info ->
            info.isEncoder && info.name.equals(C2_AAC_ENCODER, ignoreCase = true)
        }?.name ?: infos.firstOrNull { info ->
            info.isEncoder &&
                info.isSoftwareOnly &&
                info.supportedTypes.any { it.equals(MimeTypes.AUDIO_AAC, ignoreCase = true) }
        }?.name
    }.getOrNull()
}

@OptIn(UnstableApi::class)
private class MediaCodecAacAudioEncoder(
    private val codec: MediaCodec,
    private val inputSampleRate: Int,
    private val encoderSampleRate: Int,
    private val channelCount: Int,
    private val bitrate: Int
) : AacAudioEncoder {

    private var csd0: ByteArray = buildFallbackAudioSpecificConfig(encoderSampleRate, channelCount)
    private var lastSample: Short = 0

    override val outputFormat: Format
        get() = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(channelCount)
            .setSampleRate(encoderSampleRate)
            .setAverageBitrate(bitrate)
            .setPeakBitrate(bitrate)
            .setInitializationData(listOf(csd0))
            .build()

    override fun encodePcm16(pcmBytes: ByteArray, byteCount: Int, ptsUs: Long): List<EncodedAacFrame> {
        val pcmToFeed = if (inputSampleRate == 8_000 && encoderSampleRate == 16_000 && channelCount == 1) {
            upsample8kTo16kMonoPcm16(pcmBytes, byteCount)
        } else {
            pcmBytes.copyOf(byteCount)
        }

        val results = ArrayList<EncodedAacFrame>(2)
        var offset = 0
        while (offset < pcmToFeed.size) {
            val inputIndex = codec.dequeueInputBuffer(5_000L)
            if (inputIndex >= 0) {
                val inputBuffer = codec.getInputBuffer(inputIndex) ?: break
                inputBuffer.clear()
                val chunk = minOf(inputBuffer.remaining(), pcmToFeed.size - offset)
                inputBuffer.put(pcmToFeed, offset, chunk)
                codec.queueInputBuffer(inputIndex, 0, chunk, ptsUs, 0)
                offset += chunk
            } else {
                drainAvailableOutput(results, timeoutUs = 0L)
            }
        }
        drainAvailableOutput(results, timeoutUs = 0L)
        return results
    }

    override fun drainEndOfStream(): List<EncodedAacFrame> {
        val results = ArrayList<EncodedAacFrame>(4)
        val inputIndex = codec.dequeueInputBuffer(10_000L)
        if (inputIndex >= 0) {
            codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        var eosSeen = false
        var attempts = 0
        while (!eosSeen && attempts < 20) {
            eosSeen = drainAvailableOutput(results, timeoutUs = 10_000L)
            attempts++
        }
        return results
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun drainAvailableOutput(out: MutableList<EncodedAacFrame>, timeoutUs: Long): Boolean {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val csdBuf = codec.outputFormat.getByteBuffer("csd-0")
                    if (csdBuf != null && csdBuf.remaining() > 0) {
                        val copy = ByteArray(csdBuf.remaining())
                        csdBuf.duplicate().get(copy)
                        csd0 = copy
                    }
                }
                outputIndex >= 0 -> {
                    val outBuffer = codec.getOutputBuffer(outputIndex)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (isConfig && outBuffer != null && info.size > 0) {
                        val cfg = ByteArray(info.size)
                        outBuffer.position(info.offset)
                        outBuffer.limit(info.offset + info.size)
                        outBuffer.get(cfg)
                        csd0 = cfg
                    } else if (!isConfig && outBuffer != null && info.size > 0) {
                        val bytes = ByteArray(info.size)
                        outBuffer.position(info.offset)
                        outBuffer.limit(info.offset + info.size)
                        outBuffer.get(bytes)
                        out.add(EncodedAacFrame(bytes, info.presentationTimeUs, 0))
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (isEos) return true
                }
                else -> return false
            }
        }
    }

    private fun upsample8kTo16kMonoPcm16(src: ByteArray, byteCount: Int): ByteArray {
        val sampleCount = byteCount / 2
        if (sampleCount == 0) return ByteArray(0)
        val dst = ByteArray(sampleCount * 4)
        var prev = lastSample
        for (i in 0 until sampleCount) {
            val lo = src[i * 2].toInt() and 0xFF
            val hi = src[i * 2 + 1].toInt()
            val cur = ((hi shl 8) or lo).toShort()
            val mid = ((prev.toInt() + cur.toInt()) / 2).toShort()

            val d0 = i * 4
            dst[d0] = (mid.toInt() and 0xFF).toByte()
            dst[d0 + 1] = ((mid.toInt() ushr 8) and 0xFF).toByte()
            dst[d0 + 2] = (cur.toInt() and 0xFF).toByte()
            dst[d0 + 3] = ((cur.toInt() ushr 8) and 0xFF).toByte()
            prev = cur
        }
        lastSample = prev
        return dst
    }

    companion object {
        internal fun buildFallbackAudioSpecificConfig(sampleRate: Int, channelCount: Int): ByteArray {
            val freqIndex = when (sampleRate) {
                96_000 -> 0
                88_200 -> 1
                64_000 -> 2
                48_000 -> 3
                44_100 -> 4
                32_000 -> 5
                24_000 -> 6
                22_050 -> 7
                16_000 -> 8
                12_000 -> 9
                11_025 -> 10
                8_000 -> 11
                else -> 8
            }
            val audioObjectType = 2 // AAC-LC
            val config = (audioObjectType shl 11) or (freqIndex shl 7) or (channelCount shl 3)
            return byteArrayOf(
                ((config ushr 8) and 0xFF).toByte(),
                (config and 0xFF).toByte()
            )
        }
    }
}

/**
 * Coordinates draining teed packets on [Dispatchers.IO] into Media3 [FragmentedMp4Muxer].
 */
@OptIn(UnstableApi::class)
internal class PacketTeedRecorder(
    private val sink: RecordingSink,
    private val ioDispatcher: CoroutineDispatcher,
    private val aacEncoderFactory: AacEncoderFactory,
    private val pool: ByteArrayPool,
    private val maxDurationUs: Long = DEFAULT_MAX_DURATION_US,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val onWaitingForKeyframeChanged: (Boolean) -> Unit = {},
    private val onError: (Throwable) -> Unit = {}
) {
    private val channel = Channel<TeedSamplePacket>(
        capacity = CHANNEL_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_LATEST,
        onUndeliveredElement = { packet -> pool.release(packet.data) }
    )
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val droppedPacketCount = AtomicInteger(0)
    private val stopped = AtomicBoolean(false)
    private val completion = CompletableDeferred<Result<String?>>()

    private var workerJob: Job? = null

    fun start() {
        onWaitingForKeyframeChanged(true)
        workerJob = scope.launch {
            val result = runCatching { drainLoop() }
            if (result.isFailure) {
                val err = result.exceptionOrNull()!!
                onError(err)
            }
            completion.complete(result)
        }
    }

    fun offerSample(
        trackType: Int,
        format: Format,
        rawBuffer: ByteBuffer,
        timeUs: Long,
        flags: Int
    ) {
        if (stopped.get()) return
        val byteCount = rawBuffer.position()
        if (byteCount <= 0) return

        val copy = pool.acquire(byteCount)
        val duplicate = rawBuffer.duplicate()
        duplicate.position(0)
        duplicate.limit(byteCount)
        duplicate.get(copy, 0, byteCount)

        val packet = TeedSamplePacket(
            trackType = trackType,
            format = format,
            data = copy,
            size = byteCount,
            timeUs = timeUs,
            flags = flags
        )
        val sent = channel.trySend(packet)
        if (!sent.isSuccess) {
            pool.release(copy)
            droppedPacketCount.incrementAndGet()
        }
    }

    suspend fun stop(): Result<String?> {
        if (stopped.compareAndSet(false, true)) {
            channel.close()
        }
        val result = completion.await()
        scope.cancel()
        return result
    }

    fun droppedCount(): Int = droppedPacketCount.get()

    private suspend fun drainLoop(): String? {
        var muxer: FragmentedMp4Muxer? = null
        var outputStream: OutputStream? = null
        var pfd: ParcelFileDescriptor? = null
        var aacEncoder: AacAudioEncoder? = null

        var seenKeyframe = false
        var firstKeyframePtsUs = C.TIME_UNSET
        var lastVideoPtsUs = -1L
        var lastAudioPtsUs = -1L
        var videoTrackId = C.INDEX_UNSET
        var audioTrackId = C.INDEX_UNSET
        var videoSamplesWritten = 0
        var totalBytesWritten = 0L
        var videoFormatSeen: Format? = null
        var audioFormatSeen: Format? = null
        var audioPassthrough = false
        var audioDisabledOrFailed = false
        var pendingFirstKeyframe: TeedSamplePacket? = null
        var scratchPcmBytes = ByteArray(4096)

        fun openMuxerIfNeeded() {
            if (muxer != null) return
            val descriptor = sink.openFileDescriptor()
            val out = when (descriptor) {
                is ParcelFileDescriptor -> {
                    pfd = descriptor
                    FileOutputStream(descriptor.fileDescriptor)
                }
                is OutputStream -> descriptor
                else -> throw IllegalStateException("Unsupported RecordingSink descriptor: ${descriptor::class.java.name}")
            }
            outputStream = out
            muxer = FragmentedMp4Muxer.Builder(out)
                .setSampleCopyingEnabled(true)
                .build()
        }

        fun ensureTracksRegistered(keyframePacket: TeedSamplePacket) {
            openMuxerIfNeeded()
            val activeMuxer = muxer!!

            if (videoTrackId == C.INDEX_UNSET) {
                val baseVideoFormat = videoFormatSeen ?: keyframePacket.format
                val normalizedVideoFormat = ensureVideoCsd(baseVideoFormat, keyframePacket.data, keyframePacket.size)
                videoTrackId = activeMuxer.addTrack(normalizedVideoFormat)
            }

            if (audioTrackId == C.INDEX_UNSET && !audioDisabledOrFailed) {
                val aFmt = audioFormatSeen
                if (aFmt != null) {
                    val mime = aFmt.sampleMimeType
                    when (mime) {
                        MimeTypes.AUDIO_AAC -> {
                            if (aFmt.initializationData.isNotEmpty()) {
                                audioPassthrough = true
                                audioTrackId = activeMuxer.addTrack(aFmt)
                            } else {
                                audioDisabledOrFailed = true
                            }
                        }
                        MimeTypes.AUDIO_MLAW, MimeTypes.AUDIO_ALAW -> {
                            val channels = if (aFmt.channelCount != Format.NO_VALUE) aFmt.channelCount else 1
                            val sampleRate = if (aFmt.sampleRate != Format.NO_VALUE) aFmt.sampleRate else 8_000
                            val created = aacEncoderFactory.create(sampleRate, channels)
                            if (created != null) {
                                aacEncoder = created
                                audioTrackId = activeMuxer.addTrack(created.outputFormat)
                            } else {
                                audioDisabledOrFailed = true
                            }
                        }
                        else -> audioDisabledOrFailed = true
                    }
                }
            }
        }

        fun writeVideoPacket(packet: TeedSamplePacket) {
            val activeMuxer = muxer ?: return
            val rebased = (packet.timeUs - firstKeyframePtsUs).coerceAtLeast(lastVideoPtsUs + 1L)
            if (rebased > maxDurationUs || totalBytesWritten + packet.size > maxBytes) {
                stopped.set(true)
                return
            }
            lastVideoPtsUs = rebased
            val muxerFlags = if ((packet.flags and C.BUFFER_FLAG_KEY_FRAME) != 0) {
                C.BUFFER_FLAG_KEY_FRAME
            } else {
                0
            }
            // Touch AnnexBToAvccConverter.DEFAULT contract: FragmentedMp4Muxer invokes it during fragment flush.
            val sampleBuffer = ByteBuffer.wrap(packet.data, 0, packet.size)
            activeMuxer.writeSampleData(
                videoTrackId,
                sampleBuffer,
                BufferInfo(rebased, packet.size, muxerFlags)
            )
            videoSamplesWritten++
            totalBytesWritten += packet.size
        }

        fun writeAudioPacket(packet: TeedSamplePacket) {
            val activeMuxer = muxer ?: return
            if (audioTrackId == C.INDEX_UNSET || audioDisabledOrFailed) return
            val rebased = (packet.timeUs - firstKeyframePtsUs).coerceAtLeast(lastAudioPtsUs + 1L)
            if (rebased > maxDurationUs || totalBytesWritten + packet.size > maxBytes) return

            if (audioPassthrough) {
                lastAudioPtsUs = rebased
                activeMuxer.writeSampleData(
                    audioTrackId,
                    ByteBuffer.wrap(packet.data, 0, packet.size),
                    BufferInfo(rebased, packet.size, 0)
                )
                totalBytesWritten += packet.size
            } else {
                val encoder = aacEncoder ?: return
                val isAlaw = packet.format.sampleMimeType == MimeTypes.AUDIO_ALAW
                val pcmByteCount = packet.size * 2
                if (scratchPcmBytes.size < pcmByteCount) {
                    scratchPcmBytes = ByteArray(pcmByteCount)
                }
                val pcmOut = ByteBuffer.wrap(scratchPcmBytes, 0, pcmByteCount)
                    .order(ByteOrder.LITTLE_ENDIAN)
                G711Codec.decodeInto(
                    input = ByteBuffer.wrap(packet.data, 0, packet.size),
                    output = pcmOut,
                    isAlaw = isAlaw
                )
                val encodedFrames = encoder.encodePcm16(scratchPcmBytes, pcmByteCount, rebased)
                for (frame in encodedFrames) {
                    val framePts = frame.ptsUs.coerceAtLeast(lastAudioPtsUs + 1L)
                    lastAudioPtsUs = framePts
                    activeMuxer.writeSampleData(
                        audioTrackId,
                        ByteBuffer.wrap(frame.data),
                        BufferInfo(framePts, frame.data.size, 0)
                    )
                    totalBytesWritten += frame.data.size
                }
            }
        }

        try {
            val bufferedAfterKeyframe = ArrayList<TeedSamplePacket>(8)
            var audioDiscoveryBudget = 0

            for (packet in channel) {
                try {
                    if (packet.trackType == C.TRACK_TYPE_AUDIO) {
                        audioFormatSeen = packet.format
                    } else if (packet.trackType == C.TRACK_TYPE_VIDEO) {
                        videoFormatSeen = packet.format
                    }

                    if (!seenKeyframe) {
                        if (packet.trackType == C.TRACK_TYPE_VIDEO &&
                            (packet.flags and C.BUFFER_FLAG_KEY_FRAME) != 0
                        ) {
                            seenKeyframe = true
                            firstKeyframePtsUs = packet.timeUs
                            onWaitingForKeyframeChanged(false)
                            if (audioFormatSeen != null) {
                                ensureTracksRegistered(packet)
                                writeVideoPacket(packet)
                                pool.release(packet.data)
                            } else {
                                // Briefly wait up to 4 packets to catch an audio track before moov creation.
                                pendingFirstKeyframe = packet
                                audioDiscoveryBudget = 4
                            }
                        } else {
                            pool.release(packet.data)
                        }
                        continue
                    }

                    val pendingKf = pendingFirstKeyframe
                    if (pendingKf != null) {
                        if (packet.trackType == C.TRACK_TYPE_AUDIO) {
                            audioFormatSeen = packet.format
                            ensureTracksRegistered(pendingKf)
                            writeVideoPacket(pendingKf)
                            pool.release(pendingKf.data)
                            pendingFirstKeyframe = null
                            for (queued in bufferedAfterKeyframe) {
                                if (queued.trackType == C.TRACK_TYPE_VIDEO) writeVideoPacket(queued)
                                else if (queued.trackType == C.TRACK_TYPE_AUDIO) writeAudioPacket(queued)
                                pool.release(queued.data)
                            }
                            bufferedAfterKeyframe.clear()
                            writeAudioPacket(packet)
                            pool.release(packet.data)
                        } else if (audioDiscoveryBudget > 0) {
                            audioDiscoveryBudget--
                            bufferedAfterKeyframe.add(packet)
                        } else {
                            ensureTracksRegistered(pendingKf)
                            writeVideoPacket(pendingKf)
                            pool.release(pendingKf.data)
                            pendingFirstKeyframe = null
                            for (queued in bufferedAfterKeyframe) {
                                if (queued.trackType == C.TRACK_TYPE_VIDEO) writeVideoPacket(queued)
                                pool.release(queued.data)
                            }
                            bufferedAfterKeyframe.clear()
                            if (packet.trackType == C.TRACK_TYPE_VIDEO) {
                                writeVideoPacket(packet)
                            }
                            pool.release(packet.data)
                        }
                        continue
                    }

                    if (packet.trackType == C.TRACK_TYPE_VIDEO) {
                        writeVideoPacket(packet)
                    } else if (packet.trackType == C.TRACK_TYPE_AUDIO) {
                        writeAudioPacket(packet)
                    }
                    pool.release(packet.data)
                } catch (t: Throwable) {
                    if (pendingFirstKeyframe !== packet) {
                        pool.release(packet.data)
                    }
                    throw t
                }
            }

            // Flush any pending keyframe if stream ended before 4 extra packets arrived.
            pendingFirstKeyframe?.let { pendingKf ->
                ensureTracksRegistered(pendingKf)
                writeVideoPacket(pendingKf)
                pool.release(pendingKf.data)
                pendingFirstKeyframe = null
                for (queued in bufferedAfterKeyframe) {
                    if (queued.trackType == C.TRACK_TYPE_VIDEO) writeVideoPacket(queued)
                    pool.release(queued.data)
                }
                bufferedAfterKeyframe.clear()
            }

            if (videoSamplesWritten > 0 && muxer != null) {
                val encoder = aacEncoder
                if (encoder != null && audioTrackId != C.INDEX_UNSET && !audioDisabledOrFailed) {
                    val eosFrames = encoder.drainEndOfStream()
                    for (frame in eosFrames) {
                        val framePts = frame.ptsUs.coerceAtLeast(lastAudioPtsUs + 1L)
                        lastAudioPtsUs = framePts
                        muxer?.writeSampleData(
                            audioTrackId,
                            ByteBuffer.wrap(frame.data),
                            BufferInfo(framePts, frame.data.size, 0)
                        )
                    }
                }
                muxer?.close()
                muxer = null
                runCatching { outputStream?.close() }
                runCatching { pfd?.close() }
                runCatching { sink.close() }
                sink.markComplete()
                return sink.displayName
            } else {
                runCatching { muxer?.close() }
                muxer = null
                runCatching { outputStream?.close() }
                runCatching { pfd?.close() }
                runCatching { sink.close() }
                sink.abortAndDelete()
                return null
            }
        } catch (t: Throwable) {
            runCatching { muxer?.close() }
            runCatching { outputStream?.close() }
            runCatching { pfd?.close() }
            runCatching { sink.close() }
            runCatching { sink.abortAndDelete() }
            throw t
        } finally {
            runCatching { aacEncoder?.close() }
        }
    }

    companion object {
        private const val CHANNEL_CAPACITY = 256
        const val DEFAULT_MAX_DURATION_US: Long = 30L * 60L * 1_000_000L
        const val DEFAULT_MAX_BYTES: Long = 1_024L * 1_024L * 1_024L

        /**
         * Ensures H.264/H.265 [Format.initializationData] contains Annex-B CSD NAL units before
         * [FragmentedMp4Muxer.addTrack] writes the `moov`/`avcC`/`hvcC` box. Also exercises
         * [AnnexBToAvccConverter.DEFAULT] validation on extracted NALs when synthesizing CSD.
         */
        internal fun ensureVideoCsd(
            format: Format,
            sampleData: ByteArray,
            sampleSize: Int
        ): Format {
            val mime = format.sampleMimeType
            if (mime == MimeTypes.VIDEO_H264 && format.initializationData.size >= 2) {
                return format
            }
            if (mime == MimeTypes.VIDEO_H265 && format.initializationData.isNotEmpty()) {
                return format
            }
            val nals = extractAnnexBNalSlices(sampleData, sampleSize)
            if (nals.isEmpty()) return format

            if (mime == MimeTypes.VIDEO_H264) {
                var sps: ByteArray? = format.initializationData.getOrNull(0)
                var pps: ByteArray? = format.initializationData.getOrNull(1)
                for (nal in nals) {
                    if (nal.size <= 4) continue
                    val nalType = nal[4].toInt() and 0x1F
                    if (nalType == 7 && sps == null) sps = nal
                    if (nalType == 8 && pps == null) pps = nal
                }
                if (sps != null && pps != null) {
                    // Verify AnnexBToAvccConverter.DEFAULT parses the extracted Annex-B sample cleanly.
                    AnnexBToAvccConverter.DEFAULT.process(ByteBuffer.wrap(sampleData, 0, sampleSize))
                    return format.buildUpon()
                        .setInitializationData(listOf(sps, pps))
                        .build()
                }
            } else if (mime == MimeTypes.VIDEO_H265) {
                val csdUnits = ArrayList<ByteArray>(3)
                for (nal in nals) {
                    if (nal.size <= 4) continue
                    val nalType = (nal[4].toInt() ushr 1) and 0x3F
                    if (nalType == 32 || nalType == 33 || nalType == 34) {
                        csdUnits.add(nal)
                    }
                }
                if (csdUnits.isNotEmpty()) {
                    val combinedSize = csdUnits.sumOf { it.size }
                    val combined = ByteArray(combinedSize)
                    var pos = 0
                    for (unit in csdUnits) {
                        System.arraycopy(unit, 0, combined, pos, unit.size)
                        pos += unit.size
                    }
                    return format.buildUpon()
                        .setInitializationData(listOf(combined))
                        .build()
                }
            }
            return format
        }

        private fun extractAnnexBNalSlices(data: ByteArray, length: Int): List<ByteArray> {
            val starts = ArrayList<Int>(4)
            var i = 0
            while (i + 3 < length) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    if (data[i + 2] == 1.toByte()) {
                        starts.add(i)
                        i += 3
                        continue
                    } else if (i + 4 <= length && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                        starts.add(i)
                        i += 4
                        continue
                    }
                }
                i++
            }
            if (starts.isEmpty()) return emptyList()
            val result = ArrayList<ByteArray>(starts.size)
            for (idx in starts.indices) {
                val rawStart = starts[idx]
                val bodyStart = if (data[rawStart + 2] == 1.toByte()) rawStart + 3 else rawStart + 4
                val end = if (idx + 1 < starts.size) starts[idx + 1] else length
                val nalLen = end - bodyStart
                if (nalLen > 0) {
                    val normalized = ByteArray(4 + nalLen)
                    normalized[0] = 0
                    normalized[1] = 0
                    normalized[2] = 0
                    normalized[3] = 1
                    System.arraycopy(data, bodyStart, normalized, 4, nalLen)
                    result.add(normalized)
                }
            }
            return result
        }
    }
}

/**
 * [CompositeMediaSource]`<Void>` wrapping `RtspMediaSource` to tee compressed video and audio
 * samples off ExoPlayer's `InternalPlaybackThread` into a bounded [Channel] drained on
 * [Dispatchers.IO] into [FragmentedMp4Muxer].
 */
@OptIn(UnstableApi::class)
class RecordingTeeMediaSource(
    private val childMediaSource: MediaSource,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val aacEncoderFactory: AacEncoderFactory = MediaCodecAacEncoderFactory
) : CompositeMediaSource<Void>() {

    private val byteArrayPool = ByteArrayPool()
    private val activeRecorder = AtomicReference<PacketTeedRecorder?>(null)

    fun startRecording(
        sink: RecordingSink,
        onWaitingForKeyframeChanged: (Boolean) -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ): Result<Unit> {
        val recorder = PacketTeedRecorder(
            sink = sink,
            ioDispatcher = ioDispatcher,
            aacEncoderFactory = aacEncoderFactory,
            pool = byteArrayPool,
            onWaitingForKeyframeChanged = onWaitingForKeyframeChanged,
            onError = onError
        )
        if (!activeRecorder.compareAndSet(null, recorder)) {
            return Result.failure(IllegalStateException("Recording already active"))
        }
        recorder.start()
        return Result.success(Unit)
    }

    suspend fun stopRecording(): Result<String?> {
        val recorder = activeRecorder.getAndSet(null)
            ?: return Result.success(null)
        return recorder.stop()
    }

    fun isRecording(): Boolean = activeRecorder.get() != null

    override fun getMediaItem(): MediaItem = childMediaSource.mediaItem

    @Deprecated("Deprecated in MediaSource")
    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean =
        childMediaSource.canUpdateMediaItem(mediaItem)

    override fun updateMediaItem(mediaItem: MediaItem) {
        childMediaSource.updateMediaItem(mediaItem)
    }

    override fun prepareSourceInternal(mediaTransferListener: androidx.media3.datasource.TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        prepareChildSource(null, childMediaSource)
    }

    override fun onChildSourceInfoRefreshed(
        childSourceId: Void?,
        mediaSource: MediaSource,
        newTimeline: Timeline
    ) {
        refreshSourceInfo(newTimeline)
    }

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod {
        val delegatePeriod = childMediaSource.createPeriod(id, allocator, startPositionUs)
        return TeeMediaPeriod(delegatePeriod, activeRecorder)
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        val delegate = (mediaPeriod as? TeeMediaPeriod)?.delegate ?: mediaPeriod
        childMediaSource.releasePeriod(delegate)
    }

    internal class TeeMediaPeriod(
        val delegate: MediaPeriod,
        private val recorderRef: AtomicReference<PacketTeedRecorder?>
    ) : MediaPeriod, MediaPeriod.Callback {

        private var outerCallback: MediaPeriod.Callback? = null

        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
            outerCallback = callback
            delegate.prepare(this, positionUs)
        }

        override fun maybeThrowPrepareError() = delegate.maybeThrowPrepareError()

        override fun getTrackGroups(): TrackGroupArray = delegate.trackGroups

        override fun selectTracks(
            selections: Array<out ExoTrackSelection?>,
            mayRetainStreamFlags: BooleanArray,
            streams: Array<SampleStream?>,
            streamResetFlags: BooleanArray,
            positionUs: Long
        ): Long {
            val childStreams = arrayOfNulls<SampleStream>(streams.size)
            for (i in streams.indices) {
                childStreams[i] = (streams[i] as? TeeSampleStream)?.delegate ?: streams[i]
            }

            val result = delegate.selectTracks(
                selections,
                mayRetainStreamFlags,
                childStreams,
                streamResetFlags,
                positionUs
            )

            for (i in streams.indices) {
                val childStream = childStreams[i]
                if (childStream == null) {
                    streams[i] = null
                } else {
                    val trackType = selections[i]?.trackGroup?.type ?: C.TRACK_TYPE_UNKNOWN
                    val existing = streams[i] as? TeeSampleStream
                    streams[i] = if (existing != null && existing.delegate === childStream) {
                        existing.updateTrackType(trackType)
                        existing
                    } else {
                        TeeSampleStream(childStream, trackType, recorderRef)
                    }
                }
            }
            return result
        }

        override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) =
            delegate.discardBuffer(positionUs, toKeyframe)

        override fun readDiscontinuity(): Long = delegate.readDiscontinuity()

        override fun seekToUs(positionUs: Long): Long = delegate.seekToUs(positionUs)

        override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
            delegate.getAdjustedSeekPositionUs(positionUs, seekParameters)

        override fun getBufferedPositionUs(): Long = delegate.bufferedPositionUs

        override fun getNextLoadPositionUs(): Long = delegate.nextLoadPositionUs

        override fun continueLoading(loadingInfo: LoadingInfo): Boolean =
            delegate.continueLoading(loadingInfo)

        override fun isLoading(): Boolean = delegate.isLoading

        override fun reevaluateBuffer(positionUs: Long) = delegate.reevaluateBuffer(positionUs)

        override fun onPrepared(mediaPeriod: MediaPeriod) {
            outerCallback?.onPrepared(this)
        }

        override fun onContinueLoadingRequested(source: MediaPeriod) {
            outerCallback?.onContinueLoadingRequested(this)
        }
    }

    internal class TeeSampleStream(
        val delegate: SampleStream,
        private var trackType: Int,
        private val recorderRef: AtomicReference<PacketTeedRecorder?>
    ) : SampleStream {

        private var currentFormat: Format? = null

        fun updateTrackType(newTrackType: Int) {
            if (newTrackType != C.TRACK_TYPE_UNKNOWN) {
                trackType = newTrackType
            }
        }

        override fun isReady(): Boolean = delegate.isReady

        override fun maybeThrowError() = delegate.maybeThrowError()

        override fun readData(
            formatHolder: FormatHolder,
            buffer: DecoderInputBuffer,
            readFlags: Int
        ): Int {
            val result = delegate.readData(formatHolder, buffer, readFlags)
            if (result == C.RESULT_FORMAT_READ) {
                val fmt = formatHolder.format
                if (fmt != null) {
                    currentFormat = fmt
                    val mime = fmt.sampleMimeType
                    if (MimeTypes.isVideo(mime)) trackType = C.TRACK_TYPE_VIDEO
                    else if (MimeTypes.isAudio(mime)) trackType = C.TRACK_TYPE_AUDIO
                }
                return result
            }

            if (result != C.RESULT_BUFFER_READ) return result
            if ((readFlags and (SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA)) != 0) {
                return result
            }

            val recorder = recorderRef.get() ?: return result
            val format = currentFormat ?: return result
            val data = buffer.data ?: return result
            if (data.position() <= 0) return result

            val flags = if (buffer.isKeyFrame) C.BUFFER_FLAG_KEY_FRAME else 0
            recorder.offerSample(
                trackType = trackType,
                format = format,
                rawBuffer = data,
                timeUs = buffer.timeUs,
                flags = flags
            )
            return result
        }

        override fun skipData(positionUs: Long): Int = delegate.skipData(positionUs)
    }
}
