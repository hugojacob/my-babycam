/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class G711FallbackAudioRendererTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun loadHexVectors(): List<Triple<String, ByteArray, ShortArray>> {
        val stream = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("fixtures/g711_reference_vectors.hex")
        ) { "Missing fixture: fixtures/g711_reference_vectors.hex" }
        return stream.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
            lines.map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { line ->
                    val parts = line.split(Regex("\\s+"))
                    require(parts.size == 3) { "Malformed vector line: $line" }
                    val codec = parts[0]
                    val bytes = parts[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                    val expected = parts[2].split(",").map { it.toShort() }.toShortArray()
                    Triple(codec, bytes, expected)
                }
                .toList()
        }
    }

    @Test
    fun `pure Kotlin ITU-T G711 decoder matches all reference mu-law and A-law hex vectors`() {
        val vectors = loadHexVectors()
        assertTrue(vectors.isNotEmpty())

        for ((codec, inputBytes, expectedPcm) in vectors) {
            val isAlaw = codec == "ALAW"
            val actual = G711Codec.decodeToShortArray(inputBytes, isAlaw = isAlaw)
            assertArrayEquals("Mismatch for $codec vector", expectedPcm, actual)
        }
    }

    @Test
    fun `MediaCodecList gating omits fallback when platform c2 g711 decoders exist and enables when missing`() {
        val present = G711SupportDetector.inspect(
            listOf(
                CodecDescriptor("c2.android.g711.mlaw.decoder", isEncoder = false, listOf(MimeTypes.AUDIO_MLAW)),
                CodecDescriptor("c2.android.g711.alaw.decoder", isEncoder = false, listOf(MimeTypes.AUDIO_ALAW))
            )
        )
        assertTrue(present.hasPlatformMlawDecoder)
        assertTrue(present.hasPlatformAlawDecoder)
        assertFalse(present.needsAnyFallback)

        val missing = G711SupportDetector.inspect(
            listOf(
                CodecDescriptor("c2.android.aac.decoder", isEncoder = false, listOf(MimeTypes.AUDIO_AAC))
            )
        )
        assertFalse(missing.hasPlatformMlawDecoder)
        assertFalse(missing.hasPlatformAlawDecoder)
        assertTrue(missing.needsAnyFallback)

        val renderersWithPlatform = BabyCamRenderersFactory(
            context = context,
            useSoftwareOnlySelector = false,
            g711Availability = present
        ).createRenderers(
            android.os.Handler(android.os.Looper.getMainLooper()),
            object : androidx.media3.exoplayer.video.VideoRendererEventListener {},
            object : androidx.media3.exoplayer.audio.AudioRendererEventListener {},
            androidx.media3.exoplayer.text.TextOutput {},
            androidx.media3.exoplayer.metadata.MetadataOutput {}
        )
        assertFalse(renderersWithPlatform.any { it is G711FallbackAudioRenderer })

        val renderersWithoutPlatform = BabyCamRenderersFactory(
            context = context,
            useSoftwareOnlySelector = false,
            g711Availability = missing
        ).createRenderers(
            android.os.Handler(android.os.Looper.getMainLooper()),
            object : androidx.media3.exoplayer.video.VideoRendererEventListener {},
            object : androidx.media3.exoplayer.audio.AudioRendererEventListener {},
            androidx.media3.exoplayer.text.TextOutput {},
            androidx.media3.exoplayer.metadata.MetadataOutput {}
        )
        assertTrue(renderersWithoutPlatform.any { it is G711FallbackAudioRenderer })
    }

    @Test
    fun `decoder reuses pooled output buffers with zero per-packet buffer reallocations`() {
        val decoder = G711FallbackDecoder(
            isAlaw = false,
            channelCount = 1,
            sampleRate = 8000,
            numInputBuffers = 2,
            numOutputBuffers = 1
        )
        try {
            val packet1 = byteArrayOf(0xFF.toByte(), 0x00, 0x80.toByte(), 0xFE.toByte())
            val in1 = decoder.dequeueInputBuffer()!!
            in1.ensureSpaceForWrite(packet1.size)
            in1.data!!.put(packet1)
            in1.data!!.flip()
            in1.timeUs = 1_000L
            decoder.queueInputBuffer(in1)

            val out1 = awaitOutputBuffer(decoder)
            val firstDataRef = out1.data
            assertNotNull(firstDataRef)
            assertEquals(8, firstDataRef!!.remaining())
            firstDataRef.order(ByteOrder.nativeOrder())
            assertEquals(0.toShort(), firstDataRef.getShort(0))
            assertEquals((-32124).toShort(), firstDataRef.getShort(2))
            assertEquals(32124.toShort(), firstDataRef.getShort(4))
            assertEquals(8.toShort(), firstDataRef.getShort(6))
            out1.release()

            val packet2 = byteArrayOf(0x7E, 0x7F)
            val in2 = decoder.dequeueInputBuffer()!!
            in2.ensureSpaceForWrite(packet2.size)
            in2.data!!.put(packet2)
            in2.data!!.flip()
            in2.timeUs = 2_000L
            decoder.queueInputBuffer(in2)

            val out2 = awaitOutputBuffer(decoder)
            // Same pooled SimpleDecoderOutputBuffer and same underlying DirectByteBuffer reused!
            assertSame(out1, out2)
            assertSame(firstDataRef, out2.data)
            assertEquals(4, out2.data!!.remaining())
            out2.data!!.order(ByteOrder.nativeOrder())
            assertEquals((-8).toShort(), out2.data!!.getShort(0))
            assertEquals(0.toShort(), out2.data!!.getShort(2))
            out2.release()
        } finally {
            decoder.release()
        }
    }

    private fun awaitOutputBuffer(decoder: G711FallbackDecoder): androidx.media3.decoder.SimpleDecoderOutputBuffer {
        repeat(200) {
            decoder.dequeueOutputBuffer()?.let { return it }
            Thread.sleep(2)
        }
        error("Timed out waiting for G711FallbackDecoder output buffer")
    }

    @Test
    fun `renderer honors gating availability and audio track disablement`() {
        val fakeSink = FakePcmAudioSink()
        val mlawMissingOnly = G711CodecAvailability(
            hasPlatformMlawDecoder = false,
            hasPlatformAlawDecoder = true
        )
        val renderer = G711FallbackAudioRenderer(
            availability = mlawMissingOnly,
            eventHandler = null,
            eventListener = null,
            audioSink = fakeSink
        )

        val mlawFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MLAW)
            .setChannelCount(1)
            .setSampleRate(8000)
            .build()
        val alawFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_ALAW)
            .setChannelCount(1)
            .setSampleRate(8000)
            .build()
        val aacFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(1)
            .setSampleRate(16000)
            .build()

        assertEquals(C.FORMAT_HANDLED, RendererCapabilities.getFormatSupport(renderer.supportsFormat(mlawFormat)))
        assertEquals(C.FORMAT_UNSUPPORTED_SUBTYPE, RendererCapabilities.getFormatSupport(renderer.supportsFormat(alawFormat)))
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, RendererCapabilities.getFormatSupport(renderer.supportsFormat(aacFormat)))
    }

    @Test
    fun `G711SupportDetector caches MediaCodecList inspection across repeated prewarm and inspect calls`() = runTest {
        val loaderInvocations = AtomicInteger(0)
        G711SupportDetector.resetCacheForTesting {
            loaderInvocations.incrementAndGet()
            listOf(
                CodecDescriptor("c2.android.g711.mlaw.decoder", isEncoder = false, listOf(MimeTypes.AUDIO_MLAW))
            )
        }

        try {
            assertNull(G711SupportDetector.cachedOrNull())

            val first = G711SupportDetector.prewarm(Dispatchers.Default)
            val second = G711SupportDetector.inspectPlatformCodecs()
            val third = G711SupportDetector.prewarm(Dispatchers.Default)

            assertEquals(1, loaderInvocations.get())
            assertSame(first, second)
            assertSame(first, third)
            assertNotNull(G711SupportDetector.cachedOrNull())
            assertTrue(first.hasPlatformMlawDecoder)
            assertFalse(first.hasPlatformAlawDecoder)
            assertTrue(first.needsAnyFallback)
        } finally {
            G711SupportDetector.resetCacheForTesting()
        }
    }

    private class FakePcmAudioSink : AudioSink {
        override fun setListener(listener: AudioSink.Listener) {}
        override fun supportsFormat(format: Format): Boolean =
            format.sampleMimeType == MimeTypes.AUDIO_RAW && format.pcmEncoding == C.ENCODING_PCM_16BIT
        override fun getFormatSupport(format: Format): Int =
            if (supportsFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {}
        override fun play() {}
        override fun handleDiscontinuity() {}
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean = true
        override fun playToEndOfStream() {}
        override fun isEnded(): Boolean = false
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: androidx.media3.common.PlaybackParameters) {}
        override fun getPlaybackParameters() = androidx.media3.common.PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: androidx.media3.common.AudioAttributes) {}
        override fun getAudioAttributes() = androidx.media3.common.AudioAttributes.DEFAULT
        override fun setAudioSessionId(audioSessionId: Int) {}
        override fun setAuxEffectInfo(auxEffectInfo: androidx.media3.common.AuxEffectInfo) {}
        override fun getAudioTrackBufferSizeUs(): Long = 0L
        override fun enableTunnelingV21() {}
        override fun disableTunneling() {}
        override fun setVolume(volume: Float) {}
        override fun pause() {}
        override fun flush() {}
        override fun reset() {}
    }
}
