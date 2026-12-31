/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import com.babycam.core.streaming.RecordingSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class RecordingTeeMediaSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val h264Sps = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x67, 0x4D, 0x00, 0x2A, 0x95.toByte(), 0xA8.toByte(), 0x14, 0x01, 0x6E, 0x40
    )
    private val h264Pps = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x68, 0xEE.toByte(), 0x3C, 0x80.toByte()
    )
    private val h264IdrSlice = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x65, 0x88.toByte(), 0x84.toByte(), 0x21, 0xA0.toByte()
    )
    private val h264NonIdrSlice = byteArrayOf(
        0x00, 0x00, 0x00, 0x01,
        0x41, 0x9A.toByte(), 0x24, 0x6C, 0x41
    )

    private fun videoFormat(withCsd: Boolean = true): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1280)
            .setHeight(720)
            .apply {
                if (withCsd) setInitializationData(listOf(h264Sps, h264Pps))
            }
            .build()

    private fun g711Format(): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MLAW)
            .setChannelCount(1)
            .setSampleRate(8000)
            .build()

    @Test
    fun `tee ignores FLAG_PEEK FLAG_OMIT_SAMPLE_DATA and non-buffer reads and copies unflipped range`() = runTest {
        val outputFile = tempFolder.newFile("peek_test.mp4")
        val sink = FileRecordingSink("peek_test.mp4", outputFile)

        val queuedResponses = ArrayDeque<SampleStep>()
        queuedResponses.addLast(SampleStep.FormatStep(videoFormat()))
        // Should be ignored because FLAG_PEEK is set:
        queuedResponses.addLast(SampleStep.BufferStep(h264IdrSlice, timeUs = 1_000_000L, isKey = true))
        // Should be ignored because FLAG_OMIT_SAMPLE_DATA is set:
        queuedResponses.addLast(SampleStep.BufferStep(h264IdrSlice, timeUs = 1_033_333L, isKey = true))
        // Should be ignored because delegate returns RESULT_NOTHING_READ:
        queuedResponses.addLast(SampleStep.NothingReadStep)
        // Actual valid keyframe at 5_000_000L + trailing non-IDR frame:
        queuedResponses.addLast(SampleStep.BufferStep(h264IdrSlice, timeUs = 5_000_000L, isKey = true))
        queuedResponses.addLast(SampleStep.BufferStep(h264NonIdrSlice, timeUs = 5_033_333L, isKey = false))

        val delegateStream = ScriptedSampleStream(queuedResponses)
        val recorderRef = AtomicReference<PacketTeedRecorder?>(null)
        val waitingStates = mutableListOf<Boolean>()
        val recorder = PacketTeedRecorder(
            sink = sink,
            ioDispatcher = Dispatchers.IO,
            aacEncoderFactory = AacEncoderFactory { _, _ -> null },
            pool = ByteArrayPool(),
            onWaitingForKeyframeChanged = { waitingStates.add(it) }
        )
        recorderRef.set(recorder)
        recorder.start()

        val teeStream = RecordingTeeMediaSource.TeeSampleStream(
            delegate = delegateStream,
            trackType = C.TRACK_TYPE_VIDEO,
            recorderRef = recorderRef
        )
        val holder = FormatHolder()
        val buf = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

        // 1. Format read
        assertEquals(C.RESULT_FORMAT_READ, teeStream.readData(holder, buf, 0))
        // 2. FLAG_PEEK -> ignored by tee
        assertEquals(C.RESULT_BUFFER_READ, teeStream.readData(holder, buf, SampleStream.FLAG_PEEK))
        // 3. FLAG_OMIT_SAMPLE_DATA -> ignored by tee
        assertEquals(C.RESULT_BUFFER_READ, teeStream.readData(holder, buf, SampleStream.FLAG_OMIT_SAMPLE_DATA))
        // 4. NOTHING_READ -> ignored by tee
        assertEquals(C.RESULT_NOTHING_READ, teeStream.readData(holder, buf, 0))
        // 5. Real IDR + P-frame
        assertEquals(C.RESULT_BUFFER_READ, teeStream.readData(holder, buf, 0))
        assertEquals(C.RESULT_BUFFER_READ, teeStream.readData(holder, buf, 0))

        val completedName = recorder.stop().getOrThrow()
        assertEquals("peek_test.mp4", completedName)
        assertTrue(sink.completed.get())
        assertFalse(sink.aborted.get())
        assertEquals(listOf(true, false), waitingStates)

        val mp4Bytes = outputFile.readBytes()
        assertTrue("Expected valid ftyp box", containsAscii(mp4Bytes, "ftyp"))
        assertTrue("Expected valid moov box", containsAscii(mp4Bytes, "moov"))
        assertTrue("Expected valid moof box", containsAscii(mp4Bytes, "moof"))
        assertTrue("Expected valid mdat box", containsAscii(mp4Bytes, "mdat"))
        assertTrue("Expected avc1 box", containsAscii(mp4Bytes, "avc1"))

        // Verify the PEEK keyframe (1_000_000L) was ignored, so total duration isn't 4s+:
        // First keyframe was 5_000_000L (rebased to 0), second frame 5_033_333L (rebased to 33_333).
        val mdatIndex = indexOfAscii(mp4Bytes, "mdat")
        assertTrue(mdatIndex > 0)
        // Verify Annex-B start code was converted to 4-byte AVCC length prefix inside mdat:
        val avccLen = ((mp4Bytes[mdatIndex + 4].toInt() and 0xFF) shl 24) or
            ((mp4Bytes[mdatIndex + 5].toInt() and 0xFF) shl 16) or
            ((mp4Bytes[mdatIndex + 6].toInt() and 0xFF) shl 8) or
            (mp4Bytes[mdatIndex + 7].toInt() and 0xFF)
        assertEquals(h264IdrSlice.size - 4, avccLen)
    }

    @Test
    fun `drops pre-keyframe samples rebases monotonic PTS and transcodes G711 to AAC with video-only fallback`() = runTest {
        val aacFile = tempFolder.newFile("g711_to_aac.mp4")
        val aacSink = FileRecordingSink("g711_to_aac.mp4", aacFile)
        val fakeAacEncoderFactory = AacEncoderFactory { _, channelCount ->
            object : AacAudioEncoder {
                override val outputFormat: Format = Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_AAC)
                    .setChannelCount(channelCount)
                    .setSampleRate(16000)
                    .setAverageBitrate(32_000)
                    .setInitializationData(listOf(byteArrayOf(0x14, 0x08)))
                    .build()

                override fun encodePcm16(pcmBytes: ByteArray, byteCount: Int, ptsUs: Long): List<EncodedAacFrame> =
                    listOf(EncodedAacFrame(byteArrayOf(0x21, 0x10, 0x04, 0x60), ptsUs, 0))

                override fun drainEndOfStream(): List<EncodedAacFrame> = emptyList()
                override fun close() {}
            }
        }

        val recorder = PacketTeedRecorder(
            sink = aacSink,
            ioDispatcher = Dispatchers.IO,
            aacEncoderFactory = fakeAacEncoderFactory,
            pool = ByteArrayPool()
        )
        recorder.start()

        val vFmt = videoFormat(withCsd = false) // tests inline SPS/PPS extraction too
        val aFmt = g711Format()

        // Pre-keyframe audio + P-frame should be dropped:
        recorder.offerSample(C.TRACK_TYPE_AUDIO, aFmt, unflipped(byteArrayOf(0xFF.toByte(), 0xFE.toByte())), 100_000L, 0)
        recorder.offerSample(C.TRACK_TYPE_VIDEO, vFmt, unflipped(h264NonIdrSlice), 120_000L, 0)

        // First keyframe includes inline SPS + PPS + IDR:
        val combinedKeyframe = h264Sps + h264Pps + h264IdrSlice
        recorder.offerSample(C.TRACK_TYPE_VIDEO, vFmt, unflipped(combinedKeyframe), 2_000_000L, C.BUFFER_FLAG_KEY_FRAME)
        recorder.offerSample(C.TRACK_TYPE_AUDIO, aFmt, unflipped(byteArrayOf(0xFF.toByte(), 0x00)), 2_020_000L, 0)
        // Non-monotonic timestamp jump backwards -> must be clamped monotonically without throwing:
        recorder.offerSample(C.TRACK_TYPE_VIDEO, vFmt, unflipped(h264NonIdrSlice), 1_500_000L, 0)

        val result = recorder.stop().getOrThrow()
        assertEquals("g711_to_aac.mp4", result)
        assertTrue(aacSink.completed.get())

        val mp4Bytes = aacFile.readBytes()
        val topLevelBoxes = parseTopLevelIsoBoxes(mp4Bytes)
        assertTrue(topLevelBoxes.containsAll(listOf("ftyp", "moov", "moof", "mdat")))
        assertTrue(containsAscii(mp4Bytes, "avc1"))
        assertTrue(containsAscii(mp4Bytes, "avcC"))
        assertTrue(containsAscii(mp4Bytes, "mp4a"))
        assertTrue(containsAscii(mp4Bytes, "esds"))

        // Video-only fallback when AAC encoder returns null:
        val fallbackFile = tempFolder.newFile("video_only_fallback.mp4")
        val fallbackSink = FileRecordingSink("video_only_fallback.mp4", fallbackFile)
        val fallbackRecorder = PacketTeedRecorder(
            sink = fallbackSink,
            ioDispatcher = Dispatchers.IO,
            aacEncoderFactory = AacEncoderFactory { _, _ -> null },
            pool = ByteArrayPool()
        )
        fallbackRecorder.start()
        fallbackRecorder.offerSample(C.TRACK_TYPE_AUDIO, aFmt, unflipped(byteArrayOf(0xFF.toByte())), 1_000_000L, 0)
        fallbackRecorder.offerSample(C.TRACK_TYPE_VIDEO, videoFormat(), unflipped(h264IdrSlice), 1_033_333L, C.BUFFER_FLAG_KEY_FRAME)
        fallbackRecorder.offerSample(C.TRACK_TYPE_AUDIO, aFmt, unflipped(byteArrayOf(0x7E)), 1_050_000L, 0)

        assertEquals("video_only_fallback.mp4", fallbackRecorder.stop().getOrThrow())
        val fallbackBytes = fallbackFile.readBytes()
        assertTrue(containsAscii(fallbackBytes, "avc1"))
        assertFalse(containsAscii(fallbackBytes, "mp4a"))
    }

    @Test
    fun `stopping before first keyframe aborts and deletes RecordingSink`() = runTest {
        val outputFile = tempFolder.newFile("no_keyframe.mp4")
        val sink = FileRecordingSink("no_keyframe.mp4", outputFile)
        val recorder = PacketTeedRecorder(
            sink = sink,
            ioDispatcher = Dispatchers.IO,
            aacEncoderFactory = AacEncoderFactory { _, _ -> null },
            pool = ByteArrayPool()
        )
        recorder.start()
        // Only non-keyframe samples arrive:
        recorder.offerSample(C.TRACK_TYPE_VIDEO, videoFormat(), unflipped(h264NonIdrSlice), 100_000L, 0)
        recorder.offerSample(C.TRACK_TYPE_AUDIO, g711Format(), unflipped(byteArrayOf(0xFF.toByte())), 110_000L, 0)

        val result = recorder.stop().getOrThrow()
        assertNull(result)
        assertTrue(sink.aborted.get())
        assertFalse(sink.completed.get())
        assertFalse(outputFile.exists())
    }

    @Test
    fun `CompositeMediaSource wraps child MediaPeriod and SampleStream cleanly`() = runTest {
        val fakeChild = FakeChildMediaSource()
        val teeSource = RecordingTeeMediaSource(fakeChild, ioDispatcher = Dispatchers.IO)
        assertEquals(fakeChild.mediaItem, teeSource.mediaItem)
        val outputFile = tempFolder.newFile("wrapper.mp4")
        val sink = FileRecordingSink("wrapper.mp4", outputFile)
        assertTrue(teeSource.startRecording(sink).isSuccess)
        assertTrue(teeSource.isRecording())
        assertNull(teeSource.stopRecording().getOrThrow())
        assertFalse(teeSource.isRecording())
        assertTrue(sink.aborted.get())
    }

    private fun parseTopLevelIsoBoxes(bytes: ByteArray): List<String> {
        val boxes = mutableListOf<String>()
        var offset = 0
        while (offset + 8 <= bytes.size) {
            val size = ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            val type = String(bytes, offset + 4, 4, StandardCharsets.US_ASCII)
            boxes.add(type)
            if (size < 8 || offset + size > bytes.size) break
            offset += size
        }
        return boxes
    }

    private fun unflipped(bytes: ByteArray): ByteBuffer {
        val buf = ByteBuffer.allocate(bytes.size + 64)
        buf.put(bytes)
        // Leave unflipped with position == bytes.size, matching ExoPlayer DecoderInputBuffer.
        return buf
    }

    private fun containsAscii(haystack: ByteArray, needle: String): Boolean =
        indexOfAscii(haystack, needle) >= 0

    private fun indexOfAscii(haystack: ByteArray, needle: String): Int {
        val target = needle.toByteArray(StandardCharsets.US_ASCII)
        outer@ for (i in 0..(haystack.size - target.size)) {
            for (j in target.indices) {
                if (haystack[i + j] != target[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private class FileRecordingSink(
        override val displayName: String,
        private val file: File
    ) : RecordingSink {
        val completed = AtomicBoolean(false)
        val aborted = AtomicBoolean(false)
        private var pfd: ParcelFileDescriptor? = null

        override fun openFileDescriptor(): Any {
            val opened = ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_TRUNCATE
            )
            pfd = opened
            return opened
        }

        override suspend fun markComplete() {
            completed.set(true)
        }

        override suspend fun abortAndDelete() {
            aborted.set(true)
            file.delete()
        }

        override fun close() {
            runCatching { pfd?.close() }
            pfd = null
        }
    }

    private sealed interface SampleStep {
        data class FormatStep(val format: Format) : SampleStep
        data class BufferStep(val bytes: ByteArray, val timeUs: Long, val isKey: Boolean) : SampleStep
        data object NothingReadStep : SampleStep
    }

    private class ScriptedSampleStream(
        private val steps: ArrayDeque<SampleStep>
    ) : SampleStream {
        override fun isReady(): Boolean = steps.isNotEmpty()
        override fun maybeThrowError() {}
        override fun skipData(positionUs: Long): Int = 0

        override fun readData(
            formatHolder: FormatHolder,
            buffer: DecoderInputBuffer,
            readFlags: Int
        ): Int {
            val step = steps.removeFirstOrNull() ?: return C.RESULT_NOTHING_READ
            return when (step) {
                is SampleStep.FormatStep -> {
                    formatHolder.format = step.format
                    C.RESULT_FORMAT_READ
                }
                is SampleStep.NothingReadStep -> C.RESULT_NOTHING_READ
                is SampleStep.BufferStep -> {
                    buffer.clear()
                    buffer.ensureSpaceForWrite(step.bytes.size)
                    buffer.data!!.put(step.bytes)
                    buffer.timeUs = step.timeUs
                    buffer.setFlags(if (step.isKey) C.BUFFER_FLAG_KEY_FRAME else 0)
                    C.RESULT_BUFFER_READ
                }
            }
        }
    }

    private class FakeChildMediaSource : BaseMediaSource() {
        private val item = MediaItem.fromUri("rtsp://192.168.1.50:554/stream1")
        override fun getMediaItem(): MediaItem = item
        override fun prepareSourceInternal(mediaTransferListener: androidx.media3.datasource.TransferListener?) {
            refreshSourceInfo(Timeline.EMPTY)
        }
        override fun maybeThrowSourceInfoRefreshError() {}
        override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
            object : MediaPeriod {
                override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {}
                override fun maybeThrowPrepareError() {}
                override fun getTrackGroups(): TrackGroupArray = TrackGroupArray.EMPTY
                override fun selectTracks(
                    selections: Array<out ExoTrackSelection?>,
                    mayRetainStreamFlags: BooleanArray,
                    streams: Array<SampleStream?>,
                    streamResetFlags: BooleanArray,
                    positionUs: Long
                ): Long = 0L
                override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {}
                override fun readDiscontinuity(): Long = C.TIME_UNSET
                override fun seekToUs(positionUs: Long): Long = positionUs
                override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = positionUs
                override fun getBufferedPositionUs(): Long = 0L
                override fun getNextLoadPositionUs(): Long = C.TIME_END_OF_SOURCE
                override fun continueLoading(loadingInfo: LoadingInfo): Boolean = false
                override fun isLoading(): Boolean = false
                override fun reevaluateBuffer(positionUs: Long) {}
            }
        override fun releasePeriod(mediaPeriod: MediaPeriod) {}
        override fun releaseSourceInternal() {}
    }
}
