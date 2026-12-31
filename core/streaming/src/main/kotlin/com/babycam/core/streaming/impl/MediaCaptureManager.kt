/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.streaming.impl

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.view.TextureView
import com.babycam.core.model.ClockProvider
import com.babycam.core.model.MonotonicClock
import com.babycam.core.streaming.RecordingSink
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

fun interface StorageSpaceChecker {
    fun availableBytes(): Long
}

class StatFsStorageSpaceChecker(private val context: Context) : StorageSpaceChecker {
    override fun availableBytes(): Long {
        val path = runCatching { Environment.getExternalStorageDirectory().path }
            .getOrNull()
            ?: context.filesDir.path
        return runCatching { StatFs(path).availableBytes }
            .recoverCatching { StatFs(context.filesDir.path).availableBytes }
            .getOrDefault(0L)
    }
}

interface MediaStoreBridge {
    fun insertPendingImage(displayName: String, relativePath: String): Uri?
    fun openOutputStream(uri: Uri): OutputStream?
    fun markNotPending(uri: Uri)
    fun delete(uri: Uri)
    fun createRecordingSink(displayName: String, relativePath: String): RecordingSink?
    fun sweepOrphanedPending(olderThanEpochSeconds: Long): Int
}

class AndroidMediaStoreBridge(private val context: Context) : MediaStoreBridge {

    private val resolver = context.contentResolver

    override fun insertPendingImage(displayName: String, relativePath: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        return runCatching {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull()
    }

    override fun openOutputStream(uri: Uri): OutputStream? =
        runCatching { resolver.openOutputStream(uri) }.getOrNull()

    override fun markNotPending(uri: Uri) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        runCatching { resolver.update(uri, values, null, null) }
    }

    override fun delete(uri: Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }

    override fun createRecordingSink(displayName: String, relativePath: String): RecordingSink? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null

        return MediaStoreVideoRecordingSink(
            context = context,
            uri = uri,
            displayName = displayName
        )
    }

    override fun sweepOrphanedPending(olderThanEpochSeconds: Long): Int {
        var deletedCount = 0
        val collections = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
        val selection =
            "${MediaStore.MediaColumns.IS_PENDING} = 1 AND " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND " +
                "${MediaStore.MediaColumns.DATE_ADDED} < ?"
        val selectionArgs = arrayOf("BabyCam_%", olderThanEpochSeconds.toString())

        for (collection in collections) {
            deletedCount += runCatching {
                resolver.delete(collection, selection, selectionArgs)
            }.getOrDefault(0)
        }
        return deletedCount
    }
}

internal class MediaStoreVideoRecordingSink(
    context: Context,
    private val uri: Uri,
    override val displayName: String
) : RecordingSink {

    private val resolver = context.contentResolver
    private var openPfd: ParcelFileDescriptor? = null

    override fun openFileDescriptor(): Any {
        val pfd = resolver.openFileDescriptor(uri, "rw")
            ?: throw IOException("Unable to open ParcelFileDescriptor for $uri")
        openPfd = pfd
        return pfd
    }

    override suspend fun markComplete() {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.IS_PENDING, 0)
        }
        runCatching { resolver.update(uri, values, null, null) }
    }

    override suspend fun abortAndDelete() {
        runCatching { resolver.delete(uri, null, null) }
    }

    override fun close() {
        runCatching { openPfd?.close() }
        openPfd = null
    }
}

/**
 * Manages manual JPEG snapshots (`Pictures/BabyCam`) and non-disruptive packet-teed MP4 recordings
 * (`Movies/BabyCam`) with `StatFs >= 100 MB` guard, `30 min` / `1 GB` cap, startup orphan
 * `IS_PENDING = 1` (> 5 min) sweep, and bounded `1_500 ms` [NonCancellable] finalization.
 */
class MediaCaptureManager(
    private val context: Context,
    private val streamManager: RtspStreamManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockProvider: ClockProvider = SystemCaptureClockProvider,
    private val monotonicClock: MonotonicClock = SystemCaptureMonotonicClock,
    private val storageSpaceChecker: StorageSpaceChecker = StatFsStorageSpaceChecker(context),
    private val mediaStoreBridge: MediaStoreBridge = AndroidMediaStoreBridge(context)
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val recordingMutex = Mutex()
    private val tickerJobs = ConcurrentHashMap<String, Job>()

    private val _activeRecordingCameraIds = MutableStateFlow<Set<String>>(emptySet())
    val activeRecordingCameraIds: StateFlow<Set<String>> = _activeRecordingCameraIds.asStateFlow()

    private val _recordingElapsedSecByCamera = MutableStateFlow<Map<String, Long>>(emptyMap())
    val recordingElapsedSecByCamera: StateFlow<Map<String, Long>> = _recordingElapsedSecByCamera.asStateFlow()

    suspend fun sweepOrphanedPendingMedia() {
        withContext(ioDispatcher) {
            val cutoffEpochSec = clockProvider.now().epochSecond - ORPHAN_AGE_SECONDS
            mediaStoreBridge.sweepOrphanedPending(cutoffEpochSec)
        }
    }

    suspend fun captureSnapshot(
        cameraId: String,
        cameraName: String,
        textureViewHandle: Any,
        videoWidth: Int,
        videoHeight: Int
    ): Result<String> {
        val available = withContext(ioDispatcher) { storageSpaceChecker.availableBytes() }
        if (available < MIN_FREE_STORAGE_BYTES) {
            return Result.failure(
                IllegalStateException("Insufficient storage space (< 100 MB free)")
            )
        }

        val targetWidth = (if (videoWidth > 0) videoWidth else DEFAULT_SNAPSHOT_WIDTH)
            .coerceAtMost(MAX_SNAPSHOT_WIDTH)
        val targetHeight = (if (videoHeight > 0) videoHeight else DEFAULT_SNAPSHOT_HEIGHT)
            .coerceAtMost(MAX_SNAPSHOT_HEIGHT)

        var bitmapOwned = false
        val bitmap: Bitmap = when (textureViewHandle) {
            is TextureView -> {
                if (!textureViewHandle.isAvailable) {
                    return Result.failure(IllegalStateException("Video surface for $cameraId is not available"))
                }
                bitmapOwned = true
                textureViewHandle.getBitmap(targetWidth, targetHeight)
                    ?: return Result.failure(IllegalStateException("Unable to capture video frame"))
            }
            is Bitmap -> textureViewHandle
            else -> return Result.failure(
                IllegalArgumentException("Unsupported snapshot surface handle: ${textureViewHandle::class.java.name}")
            )
        }

        val fileName = buildCaptureFilename(
            cameraName = cameraName,
            extension = "jpg",
            now = clockProvider.now(),
            zoneId = clockProvider.zoneId()
        )

        return withContext(ioDispatcher) {
            var pendingUri: Uri? = null
            try {
                pendingUri = mediaStoreBridge.insertPendingImage(fileName, PICTURES_RELATIVE_PATH)
                    ?: return@withContext Result.failure(IOException("Failed to create MediaStore image entry"))

                val out = mediaStoreBridge.openOutputStream(pendingUri)
                    ?: throw IOException("Failed to open output stream for $fileName")
                out.use { stream ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                        throw IOException("Bitmap JPEG compression failed")
                    }
                    stream.flush()
                }
                mediaStoreBridge.markNotPending(pendingUri)
                Result.success(fileName)
            } catch (t: Throwable) {
                pendingUri?.let { mediaStoreBridge.delete(it) }
                Result.failure(t)
            } finally {
                if (bitmapOwned && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    suspend fun startRecording(cameraId: String, cameraName: String): Result<Unit> {
        return recordingMutex.withLock {
            if (cameraId in _activeRecordingCameraIds.value) {
                return@withLock Result.failure(IllegalStateException("Recording already active for $cameraId"))
            }

            val available = withContext(ioDispatcher) { storageSpaceChecker.availableBytes() }
            if (available < MIN_FREE_STORAGE_BYTES) {
                return@withLock Result.failure(
                    IllegalStateException("Insufficient storage space (< 100 MB free)")
                )
            }

            val fileName = buildCaptureFilename(
                cameraName = cameraName,
                extension = "mp4",
                now = clockProvider.now(),
                zoneId = clockProvider.zoneId()
            )
            val sink = withContext(ioDispatcher) {
                mediaStoreBridge.createRecordingSink(fileName, MOVIES_RELATIVE_PATH)
            } ?: return@withLock Result.failure(IOException("Failed to create MediaStore video entry"))

            val startResult = streamManager.startRecording(cameraId, sink)
            if (startResult.isFailure) {
                withContext(ioDispatcher) {
                    runCatching { sink.abortAndDelete() }
                    runCatching { sink.close() }
                }
                return@withLock startResult
            }

            val startElapsedMs = monotonicClock.elapsedRealtimeMs()
            _activeRecordingCameraIds.update { it + cameraId }
            _recordingElapsedSecByCamera.update { it + (cameraId to 0L) }

            tickerJobs[cameraId]?.cancel()
            tickerJobs[cameraId] = scope.launch {
                while (isActive) {
                    delay(1_000L)
                    val elapsedSec = ((monotonicClock.elapsedRealtimeMs() - startElapsedMs) / 1_000L)
                        .coerceAtLeast(0L)
                    _recordingElapsedSecByCamera.update { it + (cameraId to elapsedSec) }
                    if (elapsedSec >= MAX_RECORDING_DURATION_SECONDS) {
                        scope.launch { stopRecording(cameraId) }
                        break
                    }
                }
            }
            Result.success(Unit)
        }
    }

    suspend fun stopRecording(cameraId: String): Result<String?> {
        return recordingMutex.withLock {
            stopRecordingLocked(cameraId)
        }
    }

    suspend fun finalizeActiveRecordings() {
        withContext(NonCancellable) {
            withTimeoutOrNull(FINALIZE_TIMEOUT_MS) {
                recordingMutex.withLock {
                    val activeIds = _activeRecordingCameraIds.value.toList()
                    if (activeIds.isEmpty()) return@withLock
                    coroutineScope {
                        activeIds.map { cameraId ->
                            async { runCatching { stopRecordingLocked(cameraId) } }
                        }.awaitAll()
                    }
                }
            }
        }
    }

    private suspend fun stopRecordingLocked(cameraId: String): Result<String?> {
        tickerJobs.remove(cameraId)?.cancel()
        return try {
            streamManager.stopRecording(cameraId)
        } finally {
            withContext(NonCancellable) {
                _activeRecordingCameraIds.update { it - cameraId }
                _recordingElapsedSecByCamera.update { it - cameraId }
            }
        }
    }

    companion object {
        const val MIN_FREE_STORAGE_BYTES: Long = 100L * 1024L * 1024L
        const val MAX_RECORDING_DURATION_SECONDS: Long = 30L * 60L
        const val MAX_RECORDING_BYTES: Long = 1_024L * 1024L * 1024L
        const val ORPHAN_AGE_SECONDS: Long = 5L * 60L
        const val FINALIZE_TIMEOUT_MS: Long = 1_500L
        const val MAX_SNAPSHOT_WIDTH = 1920
        const val MAX_SNAPSHOT_HEIGHT = 1080
        const val DEFAULT_SNAPSHOT_WIDTH = 1280
        const val DEFAULT_SNAPSHOT_HEIGHT = 720
        const val JPEG_QUALITY = 95
        const val PICTURES_RELATIVE_PATH = "Pictures/BabyCam"
        const val MOVIES_RELATIVE_PATH = "Movies/BabyCam"

        private val filenameTimestampFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

        fun sanitizeCameraNameForFilename(cameraName: String): String {
            val replaced = cameraName.trim()
                .replace(Regex("[^A-Za-z0-9_-]+"), "_")
                .replace(Regex("_+"), "_")
                .trim('_')
            return replaced.ifEmpty { "Camera" }.take(40)
        }

        fun buildCaptureFilename(
            cameraName: String,
            extension: String,
            now: Instant,
            zoneId: ZoneId
        ): String {
            val sanitized = sanitizeCameraNameForFilename(cameraName)
            val stamp = filenameTimestampFormatter.format(now.atZone(zoneId))
            return "BabyCam_${sanitized}_$stamp.$extension"
        }
    }
}

private object SystemCaptureClockProvider : ClockProvider {
    override fun now(): Instant = Instant.now()
    override fun zoneId(): ZoneId = ZoneId.systemDefault()
}

private object SystemCaptureMonotonicClock : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}
