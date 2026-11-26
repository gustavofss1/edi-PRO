package com.edipro.videoeditor.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sin

data class InspectedMedia(
    val displayName: String,
    val durationMs: Long,
    val isVideo: Boolean,
    val isAudio: Boolean,
    val isImage: Boolean,
    val thumbnailPaths: List<String> = emptyList(),
    val waveformPeaks: List<Float> = emptyList()
)

object MediaMetadataHelper {

    suspend fun inspectMedia(
        context: Context,
        uri: Uri,
        forceImageDurationMs: Long = 4000L
    ): InspectedMedia = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri).orEmpty().lowercase()
        val displayName = queryDisplayName(context, uri) ?: "Mídia"

        val isImage = mime.startsWith("image/")
        val isAudio = mime.startsWith("audio/")
        val isVideo = mime.startsWith("video/") || (!isImage && !isAudio)

        if (isImage) {
            return@withContext InspectedMedia(
                displayName = displayName,
                durationMs = forceImageDurationMs,
                isVideo = false,
                isAudio = false,
                isImage = true,
                thumbnailPaths = listOf(uri.toString())
            )
        }

        val retriever = MediaMetadataRetriever()
        var durationMs = if (isAudio) 15_000L else 5_000L
        val thumbs = mutableListOf<String>()

        try {
            retriever.setDataSource(context, uri)
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durationMs = (durStr?.toLongOrNull() ?: durationMs).coerceAtLeast(500L)

            if (isVideo) {
                val thumbDir = File(context.cacheDir, "thumbs").apply { if (!exists()) mkdirs() }
                val count = 6
                val idPrefix = abs(uri.toString().hashCode())
                for (i in 0 until count) {
                    val timeUs = ((durationMs * 1000L) * i / count).coerceAtLeast(0L)
                    val bmp = runCatching {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            160,
                            160
                        )
                    }.getOrNull() ?: runCatching {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }.getOrNull()

                    if (bmp != null) {
                        val outFile = File(thumbDir, "thumb_${idPrefix}_${i}.jpg")
                        FileOutputStream(outFile).use { fos ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 78, fos)
                        }
                        bmp.recycle()
                        thumbs.add(outFile.absolutePath)
                    }
                }
            }
        } catch (_: Exception) {
            // Keep safe defaults
        } finally {
            runCatching { retriever.release() }
        }

        val waveform = if (isAudio) generateWaveformPreview(uri, 48) else emptyList()

        InspectedMedia(
            displayName = displayName,
            durationMs = durationMs,
            isVideo = isVideo,
            isAudio = isAudio,
            isImage = false,
            thumbnailPaths = thumbs,
            waveformPeaks = waveform
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun generateWaveformPreview(uri: Uri, bars: Int): List<Float> {
        val seed = abs(uri.toString().hashCode()).toDouble()
        return List(bars) { idx ->
            val t = idx / bars.toDouble()
            val v = 0.25 + 0.55 * abs(sin(t * 14.0 + seed * 0.01) * sin(t * 5.3 + seed * 0.03))
            v.toFloat().coerceIn(0.12f, 0.98f)
        }
    }

    /**
     * Extracts the exact video frame at [timeMs] (using OPTION_CLOSEST with OPTION_CLOSEST_SYNC fallback)
     * and persists it as a high-quality JPEG inside `filesDir/freeze_frames/` so saved projects keep it.
     */
    suspend fun extractExactFrameToFile(
        context: Context,
        uri: Uri,
        timeMs: Long
    ): File? = withContext(Dispatchers.IO) {
        val outDir = File(context.filesDir, "freeze_frames").apply { if (!exists()) mkdirs() }
        val outFile = File(outDir, "freeze_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg")
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val timeUs = timeMs.coerceAtLeast(0L) * 1000L
            val bitmap = runCatching {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
            }.getOrNull() ?: runCatching {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }.getOrNull() ?: return@withContext null

            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 94, fos)
                fos.flush()
            }
            bitmap.recycle()
            outFile
        } catch (_: Exception) {
            if (outFile.exists()) outFile.delete()
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Persists an already-rendered frame (e.g. a RIFE interpolated frame) into `filesDir/freeze_frames/`.
     */
    suspend fun copyFrameToFreezeStorage(context: Context, sourcePath: String): File? = withContext(Dispatchers.IO) {
        val src = File(sourcePath)
        if (!src.exists()) return@withContext null
        val outDir = File(context.filesDir, "freeze_frames").apply { if (!exists()) mkdirs() }
        val outFile = File(outDir, "freeze_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.jpg")
        runCatching {
            src.copyTo(outFile, overwrite = true)
            outFile
        }.getOrNull()
    }
}
