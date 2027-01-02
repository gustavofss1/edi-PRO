package com.edipro.videoeditor.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.edipro.videoeditor.ai.OverlayFxPixels
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.VideoEffectConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.IntBuffer
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

data class ExportOutput(
    val filePath: String,
    val galleryUriString: String?
)

/**
 * Hardware-accelerated MP4 exporter powered by AndroidX Media3 Transformer.
 * Composites:
 *  - Main Track video & photo sequence (trimmed + scaled to chosen AspectRatio & Resolution)
 *  - All Layer Tracks (Text with bundled Google Fonts, Photo overlays, Video overlays)
 *  - Audio Track clips & MossFormer2 AI-enhanced audio replacements
 *  - 3-level Keyframe Volume Automation (Master x Track x Clip)
 */
@OptIn(UnstableApi::class)
class VideoExportEngine(private val context: Context) {

    suspend fun exportProject(
        state: ProjectState,
        onProgress: (progress: Float, status: String) -> Unit
    ): Result<ExportOutput> {
        if (state.mainClips.isEmpty()) {
            return Result.failure(IllegalStateException("Adicione pelo menos um vídeo ou foto na faixa principal."))
        }

        val (outWidth, outHeight) = state.exportResolution.dimensionsFor(state.aspectRatio)
        val tempOutputFile = File(
            context.cacheDir,
            "EdiPRO_export_${System.currentTimeMillis()}.mp4"
        )

        var compositedOverlay = TimelineCompositeBitmapOverlay(
            context = context,
            state = state,
            canvasWidth = outWidth,
            canvasHeight = outHeight
        )
        val hasParticles = state.overlayTracks.any { track ->
            track.items.any { it.type == OverlayType.PARTICLES && it.particles != null }
        }

        /**
         * The export as a Composition, with the layers in [overlay]. [premultipliedMix]: they are mixed by
         * [PremultipliedOverlayEffect] (particle light adds to the video); otherwise by Media3's overlay mix.
         */
        fun buildComposition(overlay: TimelineCompositeBitmapOverlay, premultipliedMix: Boolean): Composition {
            val sequences = mutableListOf<EditedMediaItemSequence>()

            // Helper to schedule SCNet 4 stems for any clip
            fun addStemSequences(
                stems: com.edipro.videoeditor.model.StemSeparationData,
                clipStartMs: Long,
                trimStartMs: Long,
                trimEndMs: Long,
                trackVol: com.edipro.videoeditor.model.VolumeAutomation,
                clipVol: com.edipro.videoeditor.model.VolumeAutomation
            ) {
                val anySolo = stems.allStems().any { it.isSolo }
                for (stem in stems.allStems()) {
                    val f = File(stem.wavPath)
                    if (!f.exists()) continue
                    val mutedBySolo = anySolo && !stem.isSolo
                    if (mutedBySolo || stem.volumeAutomation.isMuted) continue
                    val stemMedia = MediaItem.Builder()
                        .setUri(Uri.fromFile(f))
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(trimStartMs)
                                .setEndPositionMs(trimEndMs)
                                .build()
                        )
                        .build()
                    val stemProc = KeyframeVolumeAudioProcessor(
                        masterVolume = state.masterVolume,
                        trackVolume = trackVol,
                        clipVolume = clipVol,
                        clipProjectStartMs = clipStartMs,
                        stemVolume = stem.volumeAutomation,
                        stemMutedBySolo = mutedBySolo
                    )
                    val editedStem = EditedMediaItem.Builder(stemMedia)
                        .setRemoveVideo(true)
                        .setEffects(Effects(listOf(stemProc), emptyList()))
                        .build()
                    val seq = EditedMediaItemSequence.Builder()
                    if (clipStartMs > 0L) seq.addGap(clipStartMs * 1000L)
                    seq.addItem(editedStem)
                    sequences.add(seq.build())
                }
            }

            fun resolveCustomAudioPath(voiceFxPath: String?, enhancedPath: String?): String? {
                if (!voiceFxPath.isNullOrBlank() && File(voiceFxPath).exists()) return voiceFxPath
                if (!enhancedPath.isNullOrBlank() && File(enhancedPath).exists()) return enhancedPath
                return null
            }

            // 1. Main Track video/photo sequence
            var mainCursorMs = 0L
            val mainEditedItems = mutableListOf<EditedMediaItem>()
            val extraAudioItems = mutableListOf<Pair<Long, EditedMediaItem>>()
            val deferredStems = mutableListOf<() -> Unit>()

            for (clip in state.mainClips) {
                val clipStems = clip.stems
                val customAudioPath = resolveCustomAudioPath(clip.voiceEffectAudioPath, clip.enhancedAudioPath)
                val replaceOriginalWithStems = clipStems != null && !clipStems.keepOriginalAudio
                val useInlineMainAudio = clip.kind == MediaKind.VIDEO && customAudioPath == null && !replaceOriginalWithStems

                val firstRifeFile = clip.rifeFrames?.resolveFramePath(0L)?.let { File(it) }?.takeIf { it.exists() }
                val useHighFpsRifeDriver = clip.kind == MediaKind.VIDEO && clip.rifeFrames != null && firstRifeFile != null

                val videoEffects = mutableListOf<Effect>(
                    Presentation.createForWidthAndHeight(
                        outWidth,
                        outHeight,
                        Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                    ),
                    // Particle light must add to the video, which Media3's overlay mix cannot do.
                    if (premultipliedMix) {
                        PremultipliedOverlayEffect(overlay)
                    } else {
                        OverlayEffect(listOf<TextureOverlay>(overlay))
                    }
                )

                // Speed provider helper (used both for video speed and detached audio speed when RIFE drives FPS)
                val needsSpeedEffect = clip.kind == MediaKind.VIDEO &&
                    (!clip.speedAutomation.isIdentity() || !state.projectSpeed.isIdentity())
                val speedPair = if (needsSpeedEffect) {
                    val clipSpeedEnv = clip.speedAutomation
                    val projSpeedEnv = state.projectSpeed
                    val clipStartSnapshot = mainCursorMs
                    val speedProvider = object : androidx.media3.common.audio.SpeedProvider {
                        override fun getSpeed(timeUs: Long): Float {
                            val srcMs = (timeUs / 1000L).coerceAtLeast(0L)
                            val cSpeed = clipSpeedEnv.evaluateSpeedAtSource(srcMs)
                            val pSpeed = projSpeedEnv.evaluateSpeedAtSource(clipStartSnapshot + srcMs)
                            return (cSpeed * pSpeed).coerceIn(0.1f, 4.0f)
                        }

                        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
                            return if (clipSpeedEnv.keyframes.isEmpty() && projSpeedEnv.keyframes.isEmpty()) {
                                androidx.media3.common.C.TIME_UNSET
                            } else {
                                timeUs + 50_000L
                            }
                        }
                    }
                    Effects.createExperimentalSpeedChangingEffect(speedProvider)
                } else null

                val safeClipStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
                val safeClipEnd = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeClipStart + 40L)
                val effClipDurationMs = state.effectiveDurationMs(clip, mainCursorMs)

                if (useHighFpsRifeDriver) {
                    // Drive Media3 Transformer at true 30 / 60 / 120 fps so every RIFE frame is encoded!
                    val targetFps = clip.rifeFrames!!.outputFps.coerceIn(24, 120)
                    val rifeMediaItem = MediaItem.Builder()
                        .setUri(Uri.fromFile(firstRifeFile))
                        .setImageDurationMs(effClipDurationMs)
                        .build()
                    val editedItem = EditedMediaItem.Builder(rifeMediaItem)
                        .setRemoveAudio(true)
                        .setDurationUs(effClipDurationMs * 1000L)
                        .setFrameRate(targetFps)
                        .setEffects(Effects(emptyList(), videoEffects))
                        .build()
                    mainEditedItems.add(editedItem)

                    // Keep original video's audio cleanly synchronized (with volume keyframes + speed)
                    if (useInlineMainAudio) {
                        val audioOnlyMedia = MediaItem.Builder()
                            .setUri(clip.uriString.toUri())
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionMs(safeClipStart)
                                    .setEndPositionMs(safeClipEnd)
                                    .build()
                            )
                            .build()
                        val detachedAudioProcs = mutableListOf<androidx.media3.common.audio.AudioProcessor>(
                            KeyframeVolumeAudioProcessor(
                                masterVolume = state.masterVolume,
                                trackVolume = state.mainTrackVolume,
                                clipVolume = clip.volumeAutomation,
                                clipProjectStartMs = mainCursorMs
                            )
                        )
                        if (speedPair != null) detachedAudioProcs.add(speedPair.first)
                        val detachedAudio = EditedMediaItem.Builder(audioOnlyMedia)
                            .setRemoveVideo(true)
                            .setEffects(Effects(detachedAudioProcs, emptyList()))
                            .build()
                        extraAudioItems.add(mainCursorMs to detachedAudio)
                    }
                } else {
                    val mediaItemBuilder = MediaItem.Builder()
                        .setUri(clip.uriString.toUri())

                    if (clip.kind == MediaKind.VIDEO) {
                        mediaItemBuilder.setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(safeClipStart)
                                .setEndPositionMs(safeClipEnd)
                                .build()
                        )
                    } else {
                        mediaItemBuilder.setImageDurationMs(effClipDurationMs)
                    }

                    val audioProcessors = mutableListOf<androidx.media3.common.audio.AudioProcessor>()
                    if (useInlineMainAudio) {
                        audioProcessors.add(
                            KeyframeVolumeAudioProcessor(
                                masterVolume = state.masterVolume,
                                trackVolume = state.mainTrackVolume,
                                clipVolume = clip.volumeAutomation,
                                clipProjectStartMs = mainCursorMs
                            )
                        )
                    }

                    if (speedPair != null) {
                        if (useInlineMainAudio) audioProcessors.add(speedPair.first)
                        videoEffects.add(0, speedPair.second)
                    }

                    val clipFps = (clip.cutout?.frameFps ?: 30).coerceIn(24, 30)
                    val editedItem = EditedMediaItem.Builder(mediaItemBuilder.build())
                        .setRemoveAudio(!useInlineMainAudio)
                        .setDurationUs(effClipDurationMs * 1000L)
                        .setFrameRate(clipFps)
                        .setEffects(Effects(audioProcessors, videoEffects))
                        .build()

                    mainEditedItems.add(editedItem)
                }

                // If voice FX or AI-enhanced WAV exists and original audio is kept, schedule it synced
                if (customAudioPath != null && !replaceOriginalWithStems) {
                    val wavUri = Uri.fromFile(File(customAudioPath))
                    val wavMedia = MediaItem.Builder()
                        .setUri(wavUri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(safeClipStart)
                                .setEndPositionMs(safeClipEnd)
                                .build()
                        )
                        .build()
                    val wavProcessor = KeyframeVolumeAudioProcessor(
                        masterVolume = state.masterVolume,
                        trackVolume = state.mainTrackVolume,
                        clipVolume = clip.volumeAutomation,
                        clipProjectStartMs = mainCursorMs
                    )
                    val wavEdited = EditedMediaItem.Builder(wavMedia)
                        .setRemoveVideo(true)
                        .setEffects(Effects(listOf(wavProcessor), emptyList()))
                        .build()
                    extraAudioItems.add(mainCursorMs to wavEdited)
                }

                // If SCNet 4 stems exist, schedule them synced to mainCursorMs
                if (clipStems != null) {
                    val startSnapshot = mainCursorMs
                    deferredStems.add {
                        addStemSequences(
                            stems = clipStems,
                            clipStartMs = startSnapshot,
                            trimStartMs = safeClipStart,
                            trimEndMs = safeClipEnd,
                            trackVol = state.mainTrackVolume,
                            clipVol = clip.volumeAutomation
                        )
                    }
                }

                mainCursorMs += effClipDurationMs
            }

            sequences.add(EditedMediaItemSequence.Builder(mainEditedItems).build())

            // 2. Synchronized AI-enhanced / Voice FX main clip audio tracks
            for ((startMs, editedAudio) in extraAudioItems) {
                val builder = EditedMediaItemSequence.Builder()
                if (startMs > 0L) builder.addGap(startMs * 1000L)
                builder.addItem(editedAudio)
                sequences.add(builder.build())
            }
            deferredStems.forEach { it() }

            // 3. Audio Track clips (Master x AudioTrack x AudioClip + VoiceFX/AI + SCNet 4 stems)
            for (audioClip in state.audioClips) {
                val audioStems = audioClip.stems
                val customPath = resolveCustomAudioPath(audioClip.voiceEffectAudioPath, audioClip.enhancedAudioPath)
                val replaceWithStems = audioStems != null && !audioStems.keepOriginalAudio
                if (!replaceWithStems) {
                    val uri = if (customPath != null) Uri.fromFile(File(customPath)) else audioClip.uriString.toUri()
                    val item = MediaItem.Builder()
                        .setUri(uri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(audioClip.trimStartMs)
                                .setEndPositionMs(audioClip.trimEndMs)
                                .build()
                        )
                        .build()
                    val processor = KeyframeVolumeAudioProcessor(
                        masterVolume = state.masterVolume,
                        trackVolume = state.audioTrackVolume,
                        clipVolume = audioClip.volumeAutomation,
                        clipProjectStartMs = audioClip.startMs
                    )
                    val edited = EditedMediaItem.Builder(item)
                        .setRemoveVideo(true)
                        .setEffects(Effects(listOf(processor), emptyList()))
                        .build()
                    val seqBuilder = EditedMediaItemSequence.Builder()
                    if (audioClip.startMs > 0L) seqBuilder.addGap(audioClip.startMs * 1000L)
                    seqBuilder.addItem(edited)
                    sequences.add(seqBuilder.build())
                }
                if (audioStems != null) {
                    addStemSequences(
                        stems = audioStems,
                        clipStartMs = audioClip.startMs,
                        trimStartMs = audioClip.trimStartMs,
                        trimEndMs = audioClip.trimEndMs,
                        trackVol = state.audioTrackVolume,
                        clipVol = audioClip.volumeAutomation
                    )
                }
            }

            // 4. Overlay Layer Video audio tracks (Master x LayerTrack x OverlayItem + VoiceFX/AI + SCNet 4 stems)
            for (track in state.overlayTracks) {
                if (!track.isVisible) continue
                for (overlay in track.items) {
                    val overlayUriStr = overlay.uriString
                    if (overlay.type != OverlayType.VIDEO || overlayUriStr == null) continue
                    val overlayStems = overlay.stems
                    val customPath = resolveCustomAudioPath(overlay.voiceEffectAudioPath, overlay.enhancedAudioPath)
                    val replaceWithStems = overlayStems != null && !overlayStems.keepOriginalAudio
                    if (!replaceWithStems) {
                        val uri = if (customPath != null) Uri.fromFile(File(customPath)) else overlayUriStr.toUri()
                        val item = MediaItem.Builder()
                            .setUri(uri)
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionMs(overlay.trimStartMs)
                                    .setEndPositionMs(overlay.trimEndMs)
                                    .build()
                            )
                            .build()
                        val processor = KeyframeVolumeAudioProcessor(
                            masterVolume = state.masterVolume,
                            trackVolume = track.volumeAutomation,
                            clipVolume = overlay.volumeAutomation,
                            clipProjectStartMs = overlay.startMs
                        )
                        val edited = EditedMediaItem.Builder(item)
                            .setRemoveVideo(true)
                            .setEffects(Effects(listOf(processor), emptyList()))
                            .build()
                        val seqBuilder = EditedMediaItemSequence.Builder()
                        if (overlay.startMs > 0L) seqBuilder.addGap(overlay.startMs * 1000L)
                        seqBuilder.addItem(edited)
                        sequences.add(seqBuilder.build())
                    }
                    if (overlayStems != null) {
                        addStemSequences(
                            stems = overlayStems,
                            clipStartMs = overlay.startMs,
                            trimStartMs = overlay.trimStartMs,
                            trimEndMs = overlay.trimEndMs,
                            trackVol = track.volumeAutomation,
                            clipVol = overlay.volumeAutomation
                        )
                    }
                }
            }

            return Composition.Builder(sequences).build()
        }

        return try {
            onProgress(0.02f, "Preparando faixas e camadas...")
            // Particle light needs the premultiplied mix. If that mix fails on this device, the export is redone
            // once with Media3's own mix (particle light then partly covers the video instead of adding to it).
            PremultipliedMixFallback.runWithStockMixRetry(
                premultipliedFirst = hasParticles,
                attempt = { premultipliedMix ->
                    runTransformerOnMainThread(
                        composition = buildComposition(compositedOverlay, premultipliedMix),
                        outputFile = tempOutputFile,
                        onProgress = onProgress,
                        renderLabel = if (hasParticles && !premultipliedMix) {
                            "Renderizando em modo compatível"
                        } else {
                            "Renderizando vídeo"
                        }
                    )
                },
                shouldRetry = { error ->
                    PremultipliedMixFallback.shouldRetryWithStockMix(compositedOverlay, error) {
                        it is ExportException &&
                            it.errorCode == ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED
                    }
                },
                beforeRetry = { error ->
                    Log.w(LOG_TAG, "Premultiplied overlay mix failed; exporting again with Media3's overlay mix", error)
                    compositedOverlay.releaseResources()
                    compositedOverlay = TimelineCompositeBitmapOverlay(context, state, outWidth, outHeight)
                    if (tempOutputFile.exists()) tempOutputFile.delete()
                }
            )

            onProgress(0.96f, "Salvando vídeo na galeria...")
            val galleryUri = saveMp4ToGallery(tempOutputFile)
            onProgress(1.0f, "Exportação concluída!")

            Result.success(
                ExportOutput(
                    filePath = tempOutputFile.absolutePath,
                    galleryUriString = galleryUri?.toString()
                )
            )
        } catch (e: Exception) {
            if (tempOutputFile.exists()) tempOutputFile.delete()
            Result.failure(e)
        } finally {
            compositedOverlay.releaseResources()
        }
    }

    private suspend fun runTransformerOnMainThread(
        composition: Composition,
        outputFile: File,
        onProgress: (progress: Float, status: String) -> Unit,
        renderLabel: String = "Renderizando vídeo"
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { cont ->
            val handler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            var finished = false

            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        finished = true
                        handler.removeCallbacksAndMessages(null)
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        finished = true
                        handler.removeCallbacksAndMessages(null)
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(exportException))
                        }
                    }
                })
                .build()

            val poller = object : Runnable {
                override fun run() {
                    if (finished) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        val p = (progressHolder.progress / 100f).coerceIn(0.05f, 0.95f)
                        onProgress(p, "$renderLabel (${progressHolder.progress}%)...")
                    }
                    handler.postDelayed(this, 180L)
                }
            }

            cont.invokeOnCancellation {
                finished = true
                handler.removeCallbacksAndMessages(null)
                transformer.cancel()
            }

            onProgress(0.05f, "$renderLabel...")
            transformer.start(composition, outputFile.absolutePath)
            handler.postDelayed(poller, 180L)
        }
    }

    private suspend fun saveMp4ToGallery(sourceFile: File): Uri? = withContext(Dispatchers.IO) {
        val fileName = "EdiPRO_${System.currentTimeMillis()}.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/EdiPRO")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            val moviesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "EdiPRO"
            ).apply { if (!exists()) mkdirs() }
            val dest = File(moviesDir, fileName)
            sourceFile.copyTo(dest, overwrite = true)
            Uri.fromFile(dest)
        }
    }

    private companion object {
        const val LOG_TAG = "VideoExportEngine"
    }
}

/**
 * Dynamic full-frame BitmapOverlay that composites all active Layer Track items
 * (Text with bundled TTF fonts, Photos, and Video PIP overlays) in exact z-order
 * for every presentation timestamp during Media3 Transformer export.
 */
@OptIn(UnstableApi::class)
private class TimelineCompositeBitmapOverlay(
    private val context: Context,
    private val state: ProjectState,
    private val canvasWidth: Int,
    private val canvasHeight: Int
) : BitmapOverlay(), PremultipliedOverlaySource {

    /**
     * True when [PremultipliedOverlayEffect] mixes this overlay: the bitmap then goes out premultiplied, with
     * particle light above alpha. False: straight alpha for Media3's own overlay mix.
     */
    @Volatile
    override var premultipliedOutput: Boolean = false

    @Volatile
    override var premultipliedMixFailed: Boolean = false

    /** Whether the frame being drawn has an opaque picture under the layers (set in [getBitmap]). */
    private var canvasIsOpaque = false

    private val imageCache = mutableMapOf<String, Bitmap>()
    private val videoRetrievers = mutableMapOf<String, MediaMetadataRetriever>()
    private val reusableBitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
    private val reusableCanvas = Canvas(reusableBitmap)
    private val extendedTransitions by lazy { AndroidTransitionRenderer(canvasWidth, canvasHeight) }
    private val particleDrawerLazy = lazy { ParticleOverlayDrawer(canvasWidth, canvasHeight) }
    private val particleDrawer by particleDrawerLazy

    /**
     * What Media3's own overlay mix receives when the overlay has transparency: the same pixels in straight
     * (non-premultiplied) alpha. Media3 1.5.1 uploads the bitmap's raw pixels and its overlay shader mixes
     * `overlay.rgb * overlay.a + video * (1 - overlay.a)`, i.e. it expects straight alpha; a premultiplied
     * bitmap gets multiplied by alpha twice (dark fringes on text edges, semi-transparent layers too dark).
     * Never drawn with a Canvas (Android refuses non-premultiplied bitmaps there).
     */
    private var straightBitmap: Bitmap? = null
    private var straightStrip: IntArray? = null

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val timeMs = presentationTimeUs / 1000L
        reusableBitmap.eraseColor(Color.TRANSPARENT)
        if (particleDrawerLazy.isInitialized()) particleDrawer.startFrame()
        // True once the whole canvas is covered by an opaque picture (the overlay then replaces the video).
        var opaqueBase = false

        val activeOverlays = state.activeOverlaysAt(timeMs)
        // Particle emitters bring their own blending: they never need the software main path.
        val hasBlendedOverlay = activeOverlays.any { (_, it) ->
            it.type != OverlayType.PARTICLES && it.blendMode != BlendModeType.NORMAL
        }

        // 1. Check active cut Transition between adjacent Main Track clips first
        val activeTrans = state.activeTransitionAt(timeMs)
        if (activeTrans != null) {
            val localA = (timeMs - activeTrans.fromClipStartMs)
                .coerceIn(0L, (activeTrans.fromClipDurationMs - 1L).coerceAtLeast(0L))
            val localB = (timeMs - activeTrans.toClipStartMs)
                .coerceIn(0L, (activeTrans.toClipDurationMs - 1L).coerceAtLeast(0L))
            val bmpA = renderMainClipFrameBitmap(activeTrans.fromClip, activeTrans.fromClipStartMs, localA)
            val bmpB = renderMainClipFrameBitmap(activeTrans.toClip, activeTrans.toClipStartMs, localB)
            drawAndroidTransition(
                canvas = reusableCanvas,
                frameA = bmpA,
                frameB = bmpB,
                type = activeTrans.transition.type,
                progress = activeTrans.progress
            )
            bmpA.recycle()
            bmpB.recycle()
            opaqueBase = true
        } else {
            val activeMain = state.activeMainClipAt(timeMs)
            if (activeMain != null) {
                val clip = activeMain.first
                val localMs = (timeMs - activeMain.second).coerceAtLeast(0L)
                val needsSoftwareMain = clip.cutout != null ||
                    clip.rifeFrames != null ||
                    clip.relight?.enabled == true ||
                    clip.enhance?.isIdentity() == false ||
                    clip.reframe?.isMeaningful() == true ||
                    clip.videoEffect.isActive() ||
                    clip.mask.isActive() ||
                    clip.chromaKey.isActive() ||
                    clip.transform.isActive() ||
                    !state.canvasBackground.isDefault() ||
                    hasBlendedOverlay

                if (needsSoftwareMain) {
                    val clipBmp = renderMainClipFrameBitmap(clip, activeMain.second, localMs)
                    reusableCanvas.drawColor(Color.BLACK)
                    reusableCanvas.drawBitmap(clipBmp, 0f, 0f, null)
                    clipBmp.recycle()
                    opaqueBase = true
                }
            } else if (!state.canvasBackground.isDefault()) {
                AndroidVisualFxHelper.drawCanvasBackground(
                    canvas = reusableCanvas,
                    w = canvasWidth,
                    h = canvasHeight,
                    bg = state.canvasBackground,
                    sourceFrameForBlur = null
                )
            }
        }

        // 2. Active Layer Track items (cutout, 3D relit, AI enhanced, Chroma Key, FX, Mask, Blend Modes & Animations)
        canvasIsOpaque = opaqueBase
        for ((_, item) in activeOverlays) {
            drawOverlayItem(reusableCanvas, item, timeMs)
        }
        if (premultipliedOutput) return reusableBitmap
        // Opaque pixels read the same in both alpha conventions, and an untouched canvas is all transparent.
        val drewOnTransparency = !opaqueBase && (activeOverlays.isNotEmpty() || !state.canvasBackground.isDefault())
        return if (drewOnTransparency) straightAlphaCopy() else reusableBitmap
    }

    /** Copies [reusableBitmap] into [straightBitmap] as straight alpha, in strips (getPixels un-premultiplies). */
    private fun straightAlphaCopy(): Bitmap {
        val out = straightBitmap?.takeIf { !it.isRecycled }
            ?: Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888).also {
                it.setPremultiplied(false)
                straightBitmap = it
            }
        val rows = STRAIGHT_STRIP_ROWS.coerceAtMost(canvasHeight)
        val strip = straightStrip ?: IntArray(canvasWidth * rows).also { straightStrip = it }
        var y = 0
        while (y < canvasHeight) {
            val n = minOf(rows, canvasHeight - y)
            reusableBitmap.getPixels(strip, 0, canvasWidth, 0, y, canvasWidth, n)
            out.setPixels(strip, 0, canvasWidth, 0, y, canvasWidth, n)
            y += n
        }
        return out
    }

    private fun renderMainClipFrameBitmap(clip: MainClip, clipStartMs: Long, localMs: Long): Bitmap {
        val out = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)

        val pose = clip.evaluateTransformAt(localMs)
        val mainCutout = clip.cutout
        val mainRife = clip.rifeFrames
        val mainRelight = clip.relight?.takeIf { it.enabled }
        val mainEnhance = clip.enhance?.takeIf { !it.isIdentity() }
        val reframePose = clip.reframe?.takeIf { it.isMeaningful() }?.evaluateAt(localMs)

        val srcOffsetMs = if (clip.kind == MediaKind.VIDEO) {
            state.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs)
        } else 0L

        val relightLookupMs = if (mainRelight != null && clip.kind == MediaKind.VIDEO && mainRelight.isVideoSequence) {
            (clip.trimStartMs + srcOffsetMs - mainRelight.sourceTrimStartMs).coerceAtLeast(0L)
        } else 0L
        // Set when the picture itself is an analysed source frame: its depth is then that exact frame (no blend).
        var relightPictureIsSourceFrame = false

        val upscalePath = if (mainEnhance?.hasUpscaledMedia() == true) {
            val lookup = if (clip.kind == MediaKind.VIDEO && mainEnhance.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - mainEnhance.sourceTrimStartMs).coerceAtLeast(0L)
            } else 0L
            mainEnhance.resolveUpscaledFramePath(lookup)
        } else null

        var ownRaw = true
        val rawMainBmp: Bitmap? = if (mainCutout != null) {
            val cLookup = if (clip.kind == MediaKind.VIDEO && mainCutout.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - mainCutout.sourceTrimStartMs).coerceAtLeast(0L)
            } else localMs
            mainCutout.resolveCutoutFramePath(cLookup)?.let { BitmapFactory.decodeFile(it) }
        } else {
            when {
                !upscalePath.isNullOrBlank() -> BitmapFactory.decodeFile(upscalePath)
                mainRife != null -> mainRife.resolveFramePath(
                    // Plays forwards on the phone; frames a PC made for a reversed clip are looked up by source.
                    com.edipro.videoeditor.model.ReversePlaybackMath.rifeLookupMs(state, mainRife, clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs, false)
                )?.let { BitmapFactory.decodeFile(it) }
                clip.kind == MediaKind.IMAGE -> {
                    ownRaw = false
                    loadImageBitmap(clip.uriString)
                }
                mainRelight != null && mainRelight.isVideoSequence && mainRelight.frameCount > 0 -> {
                    mainRelight.resolveSourceFramePath(relightLookupMs)?.let { BitmapFactory.decodeFile(it) }
                        ?.also { relightPictureIsSourceFrame = true }
                }
                else -> {
                    val safeMin = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
                    val safeMax = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeMin)
                    val exactMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)
                    extractVideoOverlayFrame(clip.uriString, exactMs)
                }
            }
        }

        if (state.canvasBackground.mode != CanvasBackgroundMode.BLACK) {
            AndroidVisualFxHelper.drawCanvasBackground(
                canvas = c,
                w = canvasWidth,
                h = canvasHeight,
                bg = state.canvasBackground,
                sourceFrameForBlur = rawMainBmp
            )
        } else {
            c.drawColor(Color.BLACK)
        }

        if (pose.opacity <= 0.005f || pose.scale <= 0.01f) {
            if (ownRaw) rawMainBmp?.recycle()
            return out
        }

        val drawTargetBmp: Bitmap
        val drawCanvas: Canvas
        if (clip.mask.isActive()) {
            drawTargetBmp = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
            drawCanvas = Canvas(drawTargetBmp)
        } else {
            drawTargetBmp = out
            drawCanvas = c
        }

        val fullDest = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (pose.opacity * 255f).roundToInt().coerceIn(0, 255)
        }

        fun drawTransformedMedia(sourceBmp: Bitmap, recycleSource: Boolean) {
            val sourceW = sourceBmp.width
            val sourceH = sourceBmp.height
            val orientedBmp = AndroidVisualFxHelper.applyCropFlipRotateBitmap(
                src = sourceBmp,
                crop = pose.crop,
                flipH = pose.flipHorizontal,
                flipV = pose.flipVertical,
                rotateQuarterTurns = pose.rotateQuarterTurns,
                recycleInput = recycleSource
            )
            val ownsOriented = orientedBmp !== sourceBmp || recycleSource
            val hasFx = clip.chromaKey.isActive() ||
                mainRelight != null ||
                mainEnhance?.hasColorAdjustments() == true ||
                clip.videoEffect.isActive()
            val finalBmp = if (hasFx) {
                // Depth of the frame on screen (pair-blended for real video frames), oriented like the picture.
                val depthRequest = mainRelight?.let { rl ->
                    val base = if (relightPictureIsSourceFrame) {
                        rl.resolveDepthFramePath(relightLookupMs)?.let { RelightDepthRequest(pathA = it) }
                    } else {
                        rl.resolveDepthRequest(relightLookupMs)
                    }
                    base?.oriented(
                        crop = pose.crop,
                        flipHorizontal = pose.flipHorizontal,
                        flipVertical = pose.flipVertical,
                        rotateQuarterTurns = pose.rotateQuarterTurns,
                        sourceWidth = sourceW,
                        sourceHeight = sourceH
                    )
                }
                AndroidVisualFxHelper.applyClipVisualFx(
                    src = orientedBmp,
                    chromaKey = clip.chromaKey,
                    relight = mainRelight,
                    enhance = mainEnhance,
                    videoEffect = clip.videoEffect,
                    mask = MaskConfig(),
                    localTimeMs = localMs,
                    recycleInput = ownsOriented,
                    relightDepthRequest = depthRequest
                )
            } else orientedBmp
            val ownsFinal = finalBmp !== orientedBmp || ownsOriented

            drawCanvas.save()
            val cx = canvasWidth * 0.5f + pose.offsetX * canvasWidth * 0.5f
            val cy = canvasHeight * 0.5f + pose.offsetY * canvasHeight * 0.5f
            drawCanvas.translate(cx, cy)
            if (kotlin.math.abs(pose.rotationDeg) > 0.01f) drawCanvas.rotate(pose.rotationDeg)
            if (kotlin.math.abs(pose.scale - 1f) > 0.001f) drawCanvas.scale(pose.scale, pose.scale)
            drawCanvas.translate(-canvasWidth * 0.5f, -canvasHeight * 0.5f)
            drawCenterCropBitmap(
                canvas = drawCanvas,
                bitmap = finalBmp,
                dest = fullDest,
                paint = paint,
                reframePose = reframePose,
                fitMode = state.canvasBackground.fitMode,
                fitPaddingFraction = state.canvasBackground.fitPaddingFraction
            )
            drawCanvas.restore()
            if (ownsFinal) finalBmp.recycle()
        }

        if (mainCutout != null) {
            val cLookup = if (clip.kind == MediaKind.VIDEO && mainCutout.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - mainCutout.sourceTrimStartMs).coerceAtLeast(0L)
            } else localMs
            // Cutout background if customized
            val cutoutPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            when (mainCutout.bgMode) {
                com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT -> {
                    if (state.canvasBackground.mode == CanvasBackgroundMode.BLACK) drawCanvas.drawColor(Color.BLACK)
                }
                com.edipro.videoeditor.model.CutoutBackgroundMode.SOLID_COLOR -> drawCanvas.drawColor(mainCutout.bgColorArgb.toInt())
                com.edipro.videoeditor.model.CutoutBackgroundMode.BLUR -> {
                    mainCutout.resolveBlurredFramePath(cLookup)?.let { BitmapFactory.decodeFile(it) }?.let { blurBmp ->
                        drawCenterCropBitmap(drawCanvas, blurBmp, fullDest, cutoutPaint, reframePose)
                        blurBmp.recycle()
                    }
                }
                com.edipro.videoeditor.model.CutoutBackgroundMode.CUSTOM_IMAGE -> {
                    mainCutout.bgImageUriString?.let { loadImageBitmap(it) }?.let { bgBmp ->
                        drawCenterCropBitmap(drawCanvas, bgBmp, fullDest, cutoutPaint)
                    }
                }
            }
            if (rawMainBmp != null) {
                drawTransformedMedia(rawMainBmp, ownRaw)
            }
        } else if (rawMainBmp != null) {
            drawTransformedMedia(rawMainBmp, ownRaw)
        }

        if (clip.mask.isActive()) {
            val masked = AndroidVisualFxHelper.applyMaskToBitmap(drawTargetBmp, clip.mask, recycleInput = true)
            c.drawBitmap(masked, 0f, 0f, null)
            masked.recycle()
        }
        return out
    }

    private fun drawAndroidTransition(
        canvas: Canvas,
        frameA: Bitmap,
        frameB: Bitmap,
        type: ClipTransitionType,
        progress: Float
    ) {
        val w = canvasWidth.toFloat()
        val h = canvasHeight.toFloat()
        val p = progress.coerceIn(0f, 1f)
        val e = MotionMath.easeInOutCubic(p)
        val dest = RectF(0f, 0f, w, h)
        canvas.drawColor(Color.BLACK)

        fun drawTransformed(bmp: Bitmap, alpha: Float = 1f, dx: Float = 0f, dy: Float = 0f, scale: Float = 1f, rotDeg: Float = 0f) {
            val aInt = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
            if (aInt <= 1) return
            val pt = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = aInt }
            canvas.save()
            canvas.translate(w * 0.5f + dx, h * 0.5f + dy)
            if (rotDeg != 0f) canvas.rotate(rotDeg)
            if (scale != 1f) canvas.scale(scale, scale)
            canvas.drawBitmap(bmp, null, RectF(-w * 0.5f, -h * 0.5f, w * 0.5f, h * 0.5f), pt)
            canvas.restore()
        }

        when (type) {
            ClipTransitionType.NONE -> drawTransformed(if (p < 0.5f) frameA else frameB)
            ClipTransitionType.DISSOLVE -> {
                drawTransformed(frameA, alpha = 1f)
                drawTransformed(frameB, alpha = e)
            }
            ClipTransitionType.FADE_BLACK -> {
                canvas.drawColor(Color.BLACK)
                if (p < 0.5f) drawTransformed(frameA, alpha = 1f - p * 2f)
                else drawTransformed(frameB, alpha = (p - 0.5f) * 2f)
            }
            ClipTransitionType.FADE_WHITE -> {
                canvas.drawColor(Color.WHITE)
                if (p < 0.5f) drawTransformed(frameA, alpha = 1f - p * 2f)
                else drawTransformed(frameB, alpha = (p - 0.5f) * 2f)
            }
            ClipTransitionType.SLIDE_LEFT -> {
                drawTransformed(frameA)
                drawTransformed(frameB, dx = w * (1f - e))
            }
            ClipTransitionType.SLIDE_RIGHT -> {
                drawTransformed(frameA)
                drawTransformed(frameB, dx = -w * (1f - e))
            }
            ClipTransitionType.SLIDE_UP -> {
                drawTransformed(frameA)
                drawTransformed(frameB, dy = h * (1f - e))
            }
            ClipTransitionType.SLIDE_DOWN -> {
                drawTransformed(frameA)
                drawTransformed(frameB, dy = -h * (1f - e))
            }
            ClipTransitionType.PUSH_LEFT -> {
                drawTransformed(frameA, dx = -w * e)
                drawTransformed(frameB, dx = w * (1f - e))
            }
            ClipTransitionType.ZOOM_IN -> {
                if (p < 0.5f) {
                    val t = p * 2f
                    drawTransformed(frameA, alpha = 1f - t * 0.4f, scale = 1f + t * 0.55f)
                } else {
                    val t = (p - 0.5f) * 2f
                    drawTransformed(frameB, alpha = 0.6f + t * 0.4f, scale = 0.72f + 0.28f * MotionMath.easeOutCubic(t))
                }
            }
            ClipTransitionType.ZOOM_OUT -> {
                if (p < 0.5f) {
                    val t = p * 2f
                    drawTransformed(frameA, alpha = 1f - t * 0.4f, scale = (1f - t * 0.32f).coerceAtLeast(0.2f))
                } else {
                    val t = (p - 0.5f) * 2f
                    drawTransformed(frameB, alpha = 0.6f + t * 0.4f, scale = 1.45f - 0.45f * MotionMath.easeOutCubic(t))
                }
            }
            ClipTransitionType.SPIN -> {
                if (p < 0.5f) {
                    val t = MotionMath.easeInOutCubic(p * 2f)
                    drawTransformed(frameA, alpha = 1f - t, scale = 1f + t * 0.4f, rotDeg = t * 90f)
                } else {
                    val t = MotionMath.easeOutCubic((p - 0.5f) * 2f)
                    drawTransformed(frameB, alpha = t, scale = 0.75f + t * 0.25f, rotDeg = -90f * (1f - t))
                }
            }
            ClipTransitionType.FLASH -> {
                drawTransformed(if (p < 0.5f) frameA else frameB)
                val intensity = (sin(p * PI).toFloat() * 235f).roundToInt().coerceIn(0, 240)
                if (intensity > 2) {
                    canvas.drawColor(Color.argb(intensity, 255, 255, 255))
                }
            }
            ClipTransitionType.GLITCH_RGB -> {
                val base = if (p < 0.5f) frameA else frameB
                val other = if (p < 0.5f) frameB else frameA
                val amp = sin(p * PI).toFloat().coerceIn(0f, 1f)
                drawTransformed(base)
                if (amp > 0.08f) {
                    val shiftPx = w * 0.035f * amp
                    val bandH = (h / 5f).coerceAtLeast(8f)
                    for (s in 0 until 5) {
                        val dir = if (s % 2 == 0) 1f else -1f
                        val sx = dir * shiftPx * ((s % 3) + 1) * 0.5f
                        val sy = s * bandH
                        canvas.save()
                        canvas.clipRect(0f, sy, w, sy + bandH)
                        drawTransformed(if ((s + (p * 10).toInt()) % 2 == 0) other else base, alpha = 0.85f, dx = sx)
                        canvas.restore()
                    }
                    val accent = if (p < 0.5f) Color.argb((amp * 70f).roundToInt(), 0, 255, 240) else Color.argb((amp * 70f).roundToInt(), 255, 0, 128)
                    val bandPaint = Paint().apply { color = accent }
                    canvas.drawRect(0f, 0f, w, bandH * 0.5f, bandPaint)
                    canvas.drawRect(0f, h - bandH, w, h - bandH * 0.5f, bandPaint)
                }
            }
            ClipTransitionType.WIPE_LEFT -> {
                drawTransformed(frameA)
                val revealW = (w * e).coerceIn(0f, w)
                if (revealW > 1f) {
                    canvas.save()
                    canvas.clipRect(0f, 0f, revealW, h)
                    canvas.drawBitmap(frameB, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    canvas.restore()
                }
            }
            ClipTransitionType.WIPE_CIRCLE -> {
                drawTransformed(frameA)
                val r = hypot(w * 0.5f, h * 0.5f) * e
                if (r > 1f) {
                    val path = Path().apply { addCircle(w * 0.5f, h * 0.5f, r, Path.Direction.CW) }
                    canvas.save()
                    canvas.clipPath(path)
                    canvas.drawBitmap(frameB, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    canvas.restore()
                }
            }
            ClipTransitionType.LUMA_DISSOLVE,
            ClipTransitionType.CROSS_ZOOM,
            ClipTransitionType.WHIP_LEFT,
            ClipTransitionType.WHIP_RIGHT,
            ClipTransitionType.FLIP_3D,
            ClipTransitionType.WIPE_DIAGONAL,
            ClipTransitionType.CLOCK_WIPE,
            ClipTransitionType.BLINDS,
            ClipTransitionType.HEART_IRIS,
            ClipTransitionType.SPLIT_REVEAL,
            ClipTransitionType.FILM_BURN,
            ClipTransitionType.LIGHT_LEAK,
            ClipTransitionType.PIXELATE,
            ClipTransitionType.BLUR_DISSOLVE,
            ClipTransitionType.SHAKE_CUT -> extendedTransitions.draw(canvas, frameA, frameB, type, p)
        }
    }

    private fun drawMainClipCutout(
        canvas: Canvas,
        cutout: com.edipro.videoeditor.model.BackgroundCutoutData,
        localMs: Long,
        relight: com.edipro.videoeditor.model.RelightData? = null,
        relightDepthPath: String? = null,
        clipLocalOutputMs: Long = localMs,
        enhance: com.edipro.videoeditor.model.VideoEnhanceData? = null,
        reframePose: com.edipro.videoeditor.model.ReframeCameraPose? = null,
        chromaKey: com.edipro.videoeditor.model.ChromaKeyConfig = com.edipro.videoeditor.model.ChromaKeyConfig(),
        videoEffect: VideoEffectConfig = VideoEffectConfig()
    ) {
        val fullDest = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Draw replacement backdrop first
        when (cutout.bgMode) {
            com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT -> {
                canvas.drawColor(Color.BLACK)
            }
            com.edipro.videoeditor.model.CutoutBackgroundMode.SOLID_COLOR -> {
                canvas.drawColor(cutout.bgColorArgb.toInt())
            }
            com.edipro.videoeditor.model.CutoutBackgroundMode.BLUR -> {
                val blurPath = cutout.resolveBlurredFramePath(localMs)
                val blurBmp = blurPath?.let { BitmapFactory.decodeFile(it) }
                if (blurBmp != null) {
                    drawCenterCropBitmap(canvas, blurBmp, fullDest, paint, reframePose)
                    blurBmp.recycle()
                } else {
                    canvas.drawColor(Color.BLACK)
                }
            }
            com.edipro.videoeditor.model.CutoutBackgroundMode.CUSTOM_IMAGE -> {
                val bgBmp = cutout.bgImageUriString?.let { loadImageBitmap(it) }
                if (bgBmp != null) {
                    drawCenterCropBitmap(canvas, bgBmp, fullDest, paint)
                } else {
                    canvas.drawColor(Color.BLACK)
                }
            }
        }

        // Draw crisp cutout person + held object on top (with optional Chroma Key, 3D Relight, Color Studio, FX & Auto-Reframe!)
        val cutoutPath = cutout.resolveCutoutFramePath(localMs)
        val fgBmp = cutoutPath?.let { BitmapFactory.decodeFile(it) }
        if (fgBmp != null) {
            val finalBmp = AndroidVisualFxHelper.applyClipVisualFx(
                src = fgBmp,
                chromaKey = chromaKey,
                relight = relight,
                relightDepthPath = relightDepthPath,
                enhance = enhance,
                videoEffect = videoEffect,
                mask = MaskConfig(),
                localTimeMs = clipLocalOutputMs,
                recycleInput = true
            )
            drawCenterCropBitmap(canvas, finalBmp, fullDest, paint, reframePose)
            finalBmp.recycle()
        }
    }

    private fun drawCenterCropBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        dest: RectF,
        paint: Paint,
        reframePose: com.edipro.videoeditor.model.ReframeCameraPose? = null,
        fitMode: MainClipFitMode = MainClipFitMode.FILL,
        fitPaddingFraction: Float = 0f
    ) {
        val bw = bitmap.width.coerceAtLeast(1).toFloat()
        val bh = bitmap.height.coerceAtLeast(1).toFloat()
        if (reframePose != null) {
            val b = com.edipro.videoeditor.ai.AutoReframeMath.computeFocusDrawBounds(
                srcW = bw,
                srcH = bh,
                dstW = dest.width(),
                dstH = dest.height(),
                focusX = reframePose.focusX,
                focusY = reframePose.focusY,
                zoom = reframePose.zoom
            )
            canvas.drawBitmap(
                bitmap,
                null,
                RectF(dest.left + b.left, dest.top + b.top, dest.left + b.right, dest.top + b.bottom),
                paint
            )
        } else if (fitMode == MainClipFitMode.FIT) {
            val pad = fitPaddingFraction.coerceIn(0f, 0.25f)
            val availW = (dest.width() * (1f - pad * 2f)).coerceAtLeast(8f)
            val availH = (dest.height() * (1f - pad * 2f)).coerceAtLeast(8f)
            val scale = minOf(availW / bw, availH / bh)
            val drawW = bw * scale
            val drawH = bh * scale
            val left = dest.centerX() - drawW / 2f
            val top = dest.centerY() - drawH / 2f
            canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawW, top + drawH), paint)
        } else {
            val scale = maxOf(dest.width() / bw, dest.height() / bh)
            val drawW = bw * scale
            val drawH = bh * scale
            val left = dest.centerX() - drawW / 2f
            val top = dest.centerY() - drawH / 2f
            canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawW, top + drawH), paint)
        }
    }

    private fun drawOverlayItem(canvas: Canvas, item: OverlayItem, projectTimeMs: Long) {
        val itemLocalTimelineMs = (projectTimeMs - item.startMs).coerceAtLeast(0L)
        if (item.type == OverlayType.PARTICLES) {
            // Emitter pose, opacity (pose, animation alpha, fades) and light come from the shared particle code;
            // the overlay animation's motion and scale do not move an emitter (see ParticleOverlayDrawer).
            particleDrawer.draw(
                canvas = canvas,
                target = reusableBitmap,
                project = state,
                item = item,
                localMs = itemLocalTimelineMs,
                lightAboveAlpha = premultipliedOutput && !canvasIsOpaque && canvas === reusableCanvas
            )
            return
        }
        val effDurMs = state.effectiveDurationMs(item)
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, itemLocalTimelineMs, effDurMs)
        val pose = item.evaluateTransformAt(itemLocalTimelineMs)
        val effAlpha = (pose.opacity * anim.alphaMul).coerceIn(0f, 1f)
        val alphaInt = (effAlpha * 255f).roundToInt()
        val effScale = (pose.scale * anim.scaleMul).coerceIn(0.01f, 8f)
        if (alphaInt <= 1 || effScale <= 0.015f) return

        val srcOffsetMs = if (item.type == OverlayType.VIDEO) {
            state.mapOutputToSourceOffsetMs(
                clipSpeed = item.speedAutomation,
                rawSourceDurationMs = item.rawTrimDurationMs,
                clipStartMs = item.startMs,
                localOutputMs = itemLocalTimelineMs
            )
        } else {
            itemLocalTimelineMs
        }

        // Preload + process photo/video pixels BEFORE transforming or blending onto canvas
        var processedMedia: Bitmap? = null
        var ownsProcessedMedia = false
        if (item.type == OverlayType.IMAGE || item.type == OverlayType.VIDEO) {
            val itemCutout = item.cutout
            val cutoutLookupMs = if (item.type == OverlayType.VIDEO && itemCutout?.isVideoSequence == true) {
                (item.trimStartMs + srcOffsetMs - itemCutout.sourceTrimStartMs).coerceAtLeast(0L)
            } else {
                itemLocalTimelineMs
            }
            val cutoutPath = itemCutout?.resolveCutoutFramePath(cutoutLookupMs)
            val itemRelight = item.relight?.takeIf { it.enabled }
            val itemRelightLookupMs = if (item.type == OverlayType.VIDEO && itemRelight?.isVideoSequence == true) {
                (item.trimStartMs + srcOffsetMs - itemRelight.sourceTrimStartMs).coerceAtLeast(0L)
            } else 0L
            // Set when the picture is an analysed source frame: its depth is then that exact frame (no blend).
            var itemPictureIsRelightSourceFrame = false
            val itemEnhance = item.enhance?.takeIf { !it.isIdentity() }
            val itemUpscalePath = if (itemEnhance?.hasUpscaledMedia() == true) {
                val upLookupMs = if (item.type == OverlayType.VIDEO && itemEnhance.isVideoSequence) {
                    (item.trimStartMs + srcOffsetMs - itemEnhance.sourceTrimStartMs).coerceAtLeast(0L)
                } else 0L
                itemEnhance.resolveUpscaledFramePath(upLookupMs)
            } else null

            var ownSrc = true
            val rawBmp: Bitmap? = when (item.type) {
                OverlayType.IMAGE -> {
                    val path = cutoutPath ?: itemUpscalePath
                    if (!path.isNullOrBlank()) {
                        BitmapFactory.decodeFile(path)
                    } else {
                        ownSrc = false
                        item.uriString?.let { loadImageBitmap(it) }
                    }
                }
                OverlayType.VIDEO -> {
                    val rifePath = item.rifeFrames?.let {
                        it.resolveFramePath(
                            com.edipro.videoeditor.model.ReversePlaybackMath.rifeLookupMs(state, it, item.speedAutomation, item.rawTrimDurationMs, item.startMs, itemLocalTimelineMs, false)
                        )
                    }
                    val relightSrcPath = itemRelight?.resolveSourceFramePath(itemRelightLookupMs)
                    when {
                        !cutoutPath.isNullOrBlank() -> BitmapFactory.decodeFile(cutoutPath)
                        !itemUpscalePath.isNullOrBlank() -> BitmapFactory.decodeFile(itemUpscalePath)
                        !rifePath.isNullOrBlank() -> BitmapFactory.decodeFile(rifePath)
                        !relightSrcPath.isNullOrBlank() -> BitmapFactory.decodeFile(relightSrcPath)
                            ?.also { itemPictureIsRelightSourceFrame = true }
                        else -> item.uriString?.let { uriStr ->
                            val safeMin = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
                            val safeMax = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeMin)
                            val localMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)
                            extractVideoOverlayFrame(uriStr, localMs)
                        }
                    }
                }
                else -> null
            }

            if (rawBmp != null) {
                val rawW = rawBmp.width
                val rawH = rawBmp.height
                val oriented = AndroidVisualFxHelper.applyCropFlipRotateBitmap(
                    src = rawBmp,
                    crop = pose.crop,
                    flipH = pose.flipHorizontal,
                    flipV = pose.flipVertical,
                    rotateQuarterTurns = pose.rotateQuarterTurns,
                    recycleInput = ownSrc
                )
                val ownsOriented = oriented !== rawBmp || ownSrc
                val needsFx = item.chromaKey.isActive() ||
                    itemRelight != null ||
                    itemEnhance?.hasColorAdjustments() == true ||
                    item.videoEffect.isActive() ||
                    item.mask.isActive()
                if (needsFx) {
                    val itemDepthRequest = itemRelight?.let { rl ->
                        val base = if (itemPictureIsRelightSourceFrame) {
                            rl.resolveDepthFramePath(itemRelightLookupMs)?.let { RelightDepthRequest(pathA = it) }
                        } else {
                            rl.resolveDepthRequest(itemRelightLookupMs)
                        }
                        base?.oriented(
                            crop = pose.crop,
                            flipHorizontal = pose.flipHorizontal,
                            flipVertical = pose.flipVertical,
                            rotateQuarterTurns = pose.rotateQuarterTurns,
                            sourceWidth = rawW,
                            sourceHeight = rawH
                        )
                    }
                    processedMedia = AndroidVisualFxHelper.applyClipVisualFx(
                        src = oriented,
                        chromaKey = item.chromaKey,
                        relight = itemRelight,
                        enhance = itemEnhance,
                        videoEffect = item.videoEffect,
                        mask = item.mask,
                        localTimeMs = itemLocalTimelineMs,
                        recycleInput = ownsOriented,
                        relightDepthRequest = itemDepthRequest
                    )
                    ownsProcessedMedia = true
                } else {
                    processedMedia = oriented
                    ownsProcessedMedia = ownsOriented
                }
            }
        }

        val cx = canvasWidth * (0.5f + (pose.offsetX + anim.offsetXDelta) * 0.5f)
        val cy = canvasHeight * (0.5f + (pose.offsetY + anim.offsetYDelta) * 0.5f)
        val totalRot = if (item.type == OverlayType.TEXT) pose.totalRotationDeg() else pose.rotationDeg
        val rot = totalRot + anim.rotationDeltaDeg
        val sx = if (item.type == OverlayType.TEXT && pose.flipHorizontal) -effScale else effScale
        val sy = if (item.type == OverlayType.TEXT && pose.flipVertical) -effScale else effScale

        fun drawTransformedInto(targetCanvas: Canvas, drawAlphaInt: Int) {
            targetCanvas.save()
            targetCanvas.translate(cx, cy)
            targetCanvas.rotate(rot)
            targetCanvas.scale(sx * anim.scaleXMul, sy * anim.scaleYMul)
            when (item.type) {
                OverlayType.TEXT -> {
                    val rawStyle = item.textStyle ?: TextStyleConfig()
                    // "Arco-íris" loop: same colour cycle as the desktop renderer (text + neon glow).
                    val huedStyle = if (anim.hueShiftDeg != 0f) {
                        rawStyle.copy(
                            textColorArgb = OverlayFxPixels.rainbowizeArgb(rawStyle.textColorArgb, anim.hueShiftDeg),
                            glowColorArgb = if (((rawStyle.glowColorArgb ushr 24) and 0xFFL) > 0L) {
                                OverlayFxPixels.rainbowizeArgb(rawStyle.glowColorArgb, anim.hueShiftDeg)
                            } else rawStyle.glowColorArgb
                        )
                    } else rawStyle
                    val effStyle = huedStyle.copy(
                        text = MotionMath.applyTypewriterText(rawStyle.text, minOf(anim.textVisibleRatio, anim.letterPopRatio))
                    )
                    drawStyledText(targetCanvas, effStyle, drawAlphaInt, anim.revealFraction)
                }
                OverlayType.IMAGE, OverlayType.VIDEO -> {
                    processedMedia?.let { bmp ->
                        drawFittedBitmap(targetCanvas, bmp, drawAlphaInt, anim.hueShiftDeg, anim.revealFraction)
                    }
                }
                // Particle emitters are not drawn through the transformed-content path.
                OverlayType.PARTICLES -> Unit
            }
            targetCanvas.restore()
        }

        // "Desfoque" in/out (and the soft blur of "Subir Suave"): same radius rule as the desktop renderer.
        val blurRadiusPx = if (anim.blurAmount > 0.003f) {
            val basePx = if (item.type == OverlayType.TEXT) {
                (item.textStyle ?: TextStyleConfig()).fontSizeSp * (canvasWidth / 360f) * 0.3f
            } else {
                processedMedia?.let { bmp ->
                    val fit = minOf(
                        canvasWidth * 0.45f / bmp.width.coerceAtLeast(1),
                        canvasHeight * 0.45f / bmp.height.coerceAtLeast(1)
                    )
                    maxOf(bmp.width, bmp.height) * fit * 0.05f
                } ?: 0f
            }
            anim.blurAmount * basePx * effScale
        } else 0f

        try {
            val needsOffscreen = (item.blendMode != BlendModeType.NORMAL ||
                (item.type == OverlayType.TEXT && (item.videoEffect.isActive() || item.mask.isActive()))) &&
                canvas === reusableCanvas
            if (needsOffscreen) {
                val blendIntoCanvas = {
                    AndroidVisualFxHelper.compositeBlendedFullCanvas(
                        dstBitmap = reusableBitmap,
                        mode = item.blendMode,
                        opacity = effAlpha,
                        videoEffect = if (item.type == OverlayType.TEXT) item.videoEffect else VideoEffectConfig(),
                        mask = if (item.type == OverlayType.TEXT) item.mask else MaskConfig(),
                        localTimeMs = itemLocalTimelineMs
                    ) { layerCanvas ->
                        // Same order as the desktop: blur the layer first, then effect/mask, then blend.
                        if (blurRadiusPx >= 0.75f) {
                            drawBlurredLayer(layerCanvas, 255, blurRadiusPx) { blurCanvas ->
                                drawTransformedInto(blurCanvas, 255)
                            }
                        } else {
                            drawTransformedInto(layerCanvas, 255)
                        }
                    }
                }
                // That blend goes through straight-alpha pixels: keep particle light stored above alpha.
                if (particleDrawerLazy.isInitialized()) {
                    particleDrawer.keepingLightAboveAlpha(reusableBitmap, blendIntoCanvas)
                } else {
                    blendIntoCanvas()
                }
            } else if (blurRadiusPx >= 0.75f) {
                drawBlurredLayer(canvas, alphaInt, blurRadiusPx) { layerCanvas ->
                    drawTransformedInto(layerCanvas, 255)
                }
            } else {
                drawTransformedInto(canvas, alphaInt)
            }
        } finally {
            if (ownsProcessedMedia) {
                processedMedia?.recycle()
            }
        }
    }

    /**
     * Draws one layer into an offscreen bitmap (half resolution for big radii), box-blurs it with the
     * same premultiplied blur the desktop uses and composites it with the layer opacity.
     */
    private fun drawBlurredLayer(canvas: Canvas, alphaInt: Int, radiusPx: Float, drawLayer: (Canvas) -> Unit) {
        val downscale = if (radiusPx > 8f) 0.5f else 1f
        val layerW = (canvasWidth * downscale).roundToInt().coerceAtLeast(1)
        val layerH = (canvasHeight * downscale).roundToInt().coerceAtLeast(1)
        val layer = Bitmap.createBitmap(layerW, layerH, Bitmap.Config.ARGB_8888)
        try {
            val layerCanvas = Canvas(layer)
            layerCanvas.scale(downscale, downscale)
            drawLayer(layerCanvas)
            // Raw ARGB_8888 memory is premultiplied; the blur treats the four byte lanes alike.
            val buffer = IntBuffer.allocate(layerW * layerH)
            layer.copyPixelsToBuffer(buffer)
            OverlayFxPixels.boxBlurPremultiplied(
                buffer.array(), layerW, layerH, (radiusPx * downscale).roundToInt().coerceAtLeast(1)
            )
            buffer.rewind()
            layer.copyPixelsFromBuffer(buffer)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = alphaInt }
            canvas.drawBitmap(layer, null, RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat()), paint)
        } finally {
            layer.recycle()
        }
    }

    private fun drawFittedBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        alphaInt: Int,
        hueShiftDeg: Float = 0f,
        revealFraction: Float = 1f
    ) {
        val targetMaxW = canvasWidth * 0.45f
        val targetMaxH = canvasHeight * 0.45f
        val ratio = minOf(targetMaxW / bitmap.width.coerceAtLeast(1), targetMaxH / bitmap.height.coerceAtLeast(1))
        val drawW = bitmap.width * ratio
        val drawH = bitmap.height * ratio
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = alphaInt
            if (hueShiftDeg != 0f) {
                colorFilter = ColorMatrixColorFilter(ColorMatrix(OverlayFxPixels.hueRotationColorMatrix(hueShiftDeg)))
            }
        }
        val dest = RectF(-drawW / 2f, -drawH / 2f, drawW / 2f, drawH / 2f)
        if (revealFraction < 0.999f) {
            // "Revelar →": uncover the layer from the left edge.
            canvas.save()
            canvas.clipRect(dest.left, dest.top, dest.left + dest.width() * revealFraction.coerceIn(0f, 1f), dest.bottom)
            canvas.drawBitmap(bitmap, null, dest, paint)
            canvas.restore()
        } else {
            canvas.drawBitmap(bitmap, null, dest, paint)
        }
    }

    private fun drawStyledText(canvas: Canvas, style: TextStyleConfig, alphaInt: Int, revealFraction: Float = 1f) {
        val baseTypeface = FontCatalog.getTypeface(context, style.fontId)
        val tfStyle = when {
            style.isBold && style.isItalic -> Typeface.BOLD_ITALIC
            style.isBold -> Typeface.BOLD
            style.isItalic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val typeface = Typeface.create(baseTypeface, tfStyle)
        val scaleFactor = canvasWidth / 360f
        val textSizePx = style.fontSizeSp * scaleFactor

        val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            this.textSize = textSizePx
            this.color = style.textColorArgb.toInt()
            this.alpha = ((Color.alpha(style.textColorArgb.toInt()) * alphaInt) / 255)
            this.letterSpacing = style.letterSpacingSp * 0.04f
            // A translucent shadow colour keeps its own alpha (it ignores the paint's), so scale it by the
            // layer opacity here or the glow would stay at full strength while the letters fade.
            if (Color.alpha(style.glowColorArgb.toInt()) > 0) {
                val glow = style.glowColorArgb.toInt()
                val glowA = Color.alpha(glow) * alphaInt / 255
                setShadowLayer(textSizePx * 0.22f, 0f, 0f, (glow and 0x00FFFFFF) or (glowA shl 24))
            } else if (style.shadowEnabled) {
                setShadowLayer(4f * scaleFactor, 2f * scaleFactor, 2f * scaleFactor, Color.argb(180 * alphaInt / 255, 0, 0, 0))
            }
        }

        val maxLayoutW = (canvasWidth * 0.85f).roundToInt().coerceAtLeast(100)
        val layoutAlign = when (style.alignment) {
            TextAlignOption.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlignOption.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignOption.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }

        val fillLayout = StaticLayout.Builder
            .obtain(style.text, 0, style.text.length, fillPaint, maxLayoutW)
            .setAlignment(layoutAlign)
            .setIncludePad(true)
            .build()

        var maxLineW = 0f
        for (i in 0 until fillLayout.lineCount) {
            maxLineW = maxOf(maxLineW, fillLayout.getLineWidth(i))
        }
        val boxW = (maxLineW + 32f * scaleFactor).coerceAtMost(maxLayoutW.toFloat())
        val boxH = fillLayout.height + 18f * scaleFactor

        // "Revelar →": uncover from the left edge of what is actually drawn (the lines sit inside a
        // maxLayoutW-wide layout, so LEFT/RIGHT-aligned text is off-centre), glow on the left stays visible.
        val revealing = revealFraction < 0.999f
        if (revealing) {
            var inkLeft = Float.MAX_VALUE
            var inkRight = -Float.MAX_VALUE
            for (i in 0 until fillLayout.lineCount) {
                inkLeft = minOf(inkLeft, fillLayout.getLineLeft(i))
                inkRight = maxOf(inkRight, fillLayout.getLineRight(i))
            }
            var revealLeft = if (inkLeft <= inkRight) -maxLayoutW / 2f + inkLeft else -boxW / 2f
            var revealRight = if (inkLeft <= inkRight) -maxLayoutW / 2f + inkRight else boxW / 2f
            if (Color.alpha(style.backgroundColorArgb.toInt()) > 0) {
                revealLeft = minOf(revealLeft, -boxW / 2f)
                revealRight = maxOf(revealRight, boxW / 2f)
            }
            val far = canvasWidth.toFloat() * 4f + canvasHeight.toFloat() * 4f
            canvas.save()
            canvas.clipRect(-far, -far, revealLeft + (revealRight - revealLeft) * revealFraction.coerceIn(0f, 1f), far)
        }

        // Optional background pill
        val bgAlpha = Color.alpha(style.backgroundColorArgb.toInt())
        if (bgAlpha > 0) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.backgroundColorArgb.toInt()
                alpha = (bgAlpha * alphaInt) / 255
            }
            val rect = RectF(-boxW / 2f, -boxH / 2f, boxW / 2f, boxH / 2f)
            canvas.drawRoundRect(rect, 12f * scaleFactor, 12f * scaleFactor, bgPaint)
        }

        canvas.save()
        canvas.translate(-maxLayoutW / 2f, -fillLayout.height / 2f)

        // Optional stroke pass
        if (style.strokeWidthDp > 0.1f && Color.alpha(style.strokeColorArgb.toInt()) > 0) {
            val strokePaint = TextPaint(fillPaint).apply {
                this.style = Paint.Style.STROKE
                this.strokeWidth = style.strokeWidthDp * scaleFactor * 1.4f
                this.strokeJoin = Paint.Join.ROUND
                this.color = style.strokeColorArgb.toInt()
                this.alpha = ((Color.alpha(style.strokeColorArgb.toInt()) * alphaInt) / 255)
                clearShadowLayer()
            }
            val strokeLayout = StaticLayout.Builder
                .obtain(style.text, 0, style.text.length, strokePaint, maxLayoutW)
                .setAlignment(layoutAlign)
                .setIncludePad(true)
                .build()
            strokeLayout.draw(canvas)
        }

        fillLayout.draw(canvas)
        canvas.restore()
        if (revealing) canvas.restore()
    }

    private fun loadImageBitmap(uriString: String): Bitmap? {
        return imageCache.getOrPut(uriString) {
            runCatching {
                context.contentResolver.openInputStream(uriString.toUri())?.use { input ->
                    BitmapFactory.decodeStream(input)
                }
            }.getOrNull() ?: return null
        }
    }

    private fun extractVideoOverlayFrame(uriString: String, localTimeMs: Long): Bitmap? {
        val retriever = videoRetrievers.getOrPut(uriString) {
            MediaMetadataRetriever().apply {
                runCatching { setDataSource(context, uriString.toUri()) }
            }
        }
        return runCatching {
            retriever.getFrameAtTime(localTimeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
    }

    fun releaseResources() {
        imageCache.values.forEach { runCatching { it.recycle() } }
        imageCache.clear()
        videoRetrievers.values.forEach { runCatching { it.release() } }
        videoRetrievers.clear()
        runCatching { reusableBitmap.recycle() }
        runCatching { straightBitmap?.recycle() }
        straightBitmap = null
        straightStrip = null
        if (particleDrawerLazy.isInitialized()) runCatching { particleDrawer.release() }
    }

    private companion object {
        /** Rows per getPixels/setPixels strip of the straight-alpha copy (keeps the buffer small at 4K). */
        const val STRAIGHT_STRIP_ROWS = 96
    }
}
