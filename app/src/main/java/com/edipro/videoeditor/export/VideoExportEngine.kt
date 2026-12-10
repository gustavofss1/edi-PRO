package com.edipro.videoeditor.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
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
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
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

        val compositedOverlay = TimelineCompositeBitmapOverlay(
            context = context,
            state = state,
            canvasWidth = outWidth,
            canvasHeight = outHeight
        )

        return try {
            onProgress(0.02f, "Preparando faixas e camadas...")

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
                    OverlayEffect(listOf<TextureOverlay>(compositedOverlay))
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

            val composition = Composition.Builder(sequences).build()

            runTransformerOnMainThread(
                composition = composition,
                outputFile = tempOutputFile,
                onProgress = onProgress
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
        onProgress: (progress: Float, status: String) -> Unit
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
                        onProgress(p, "Renderizando vídeo (${progressHolder.progress}%)...")
                    }
                    handler.postDelayed(this, 180L)
                }
            }

            cont.invokeOnCancellation {
                finished = true
                handler.removeCallbacksAndMessages(null)
                transformer.cancel()
            }

            onProgress(0.05f, "Renderizando vídeo...")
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
) : BitmapOverlay() {

    private val imageCache = mutableMapOf<String, Bitmap>()
    private val videoRetrievers = mutableMapOf<String, MediaMetadataRetriever>()
    private val reusableBitmap = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
    private val reusableCanvas = Canvas(reusableBitmap)

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val timeMs = presentationTimeUs / 1000L
        reusableBitmap.eraseColor(Color.TRANSPARENT)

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
        } else {
            // 1B. If active Main Track clip has AI Background Cutout, RIFE interpolated frames, or AI 3D Relight
            val activeMain = state.activeMainClipAt(timeMs)
            if (activeMain != null) {
                val clip = activeMain.first
                val localMs = (timeMs - activeMain.second).coerceAtLeast(0L)
                val mainCutout = clip.cutout
                val mainRife = clip.rifeFrames
                val mainRelight = clip.relight?.takeIf { it.enabled }
                val mainEnhance = clip.enhance?.takeIf { !it.isIdentity() }
                val mainReframe = clip.reframe?.takeIf { it.isMeaningful() }
                val reframePose = mainReframe?.evaluateAt(localMs)

                val srcOffsetMs = if (clip.kind == MediaKind.VIDEO) {
                    state.mapOutputToSourceOffsetMs(
                        clipSpeed = clip.speedAutomation,
                        rawSourceDurationMs = clip.rawTrimDurationMs,
                        clipStartMs = activeMain.second,
                        localOutputMs = localMs
                    )
                } else 0L

                val relightDepthPath = if (mainRelight != null) {
                    val relightLookupMs = if (clip.kind == MediaKind.VIDEO && mainRelight.isVideoSequence) {
                        (clip.trimStartMs + srcOffsetMs - mainRelight.sourceTrimStartMs).coerceAtLeast(0L)
                    } else 0L
                    mainRelight.resolveDepthFramePath(relightLookupMs)
                } else null

                val upscaleFramePath = if (mainEnhance?.hasUpscaledMedia() == true) {
                    val upLookupMs = if (clip.kind == MediaKind.VIDEO && mainEnhance.isVideoSequence) {
                        (clip.trimStartMs + srcOffsetMs - mainEnhance.sourceTrimStartMs).coerceAtLeast(0L)
                    } else 0L
                    mainEnhance.resolveUpscaledFramePath(upLookupMs)
                } else null

                fun applyOptionalEnhance(bmp: Bitmap, recycleInput: Boolean): Bitmap {
                    if (mainEnhance == null || !mainEnhance.hasColorAdjustments()) {
                        return if (recycleInput) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
                    }
                    val graded = com.edipro.videoeditor.ai.SuperResolutionEngine.renderEnhancedBitmap(bmp, mainEnhance)
                    if (recycleInput) bmp.recycle()
                    return graded
                }

                if (mainCutout != null) {
                    val cutoutLookupMs = if (clip.kind == MediaKind.VIDEO && mainCutout.isVideoSequence) {
                        (clip.trimStartMs + srcOffsetMs - mainCutout.sourceTrimStartMs).coerceAtLeast(0L)
                    } else {
                        localMs
                    }
                    drawMainClipCutout(reusableCanvas, mainCutout, cutoutLookupMs, mainRelight, relightDepthPath, localMs, mainEnhance, reframePose)
                } else if (!upscaleFramePath.isNullOrBlank()) {
                    val srBmp = BitmapFactory.decodeFile(upscaleFramePath)
                    if (srBmp != null) {
                        val litBmp = if (mainRelight != null) {
                            val lit = com.edipro.videoeditor.ai.Relight3DEngine.renderRelitBitmap(
                                sourceBitmap = srBmp,
                                depthPngPath = relightDepthPath,
                                config = mainRelight,
                                localOutputTimeMs = localMs
                            )
                            srBmp.recycle()
                            lit
                        } else srBmp
                        val finalBmp = applyOptionalEnhance(litBmp, recycleInput = true)
                        val fullDest = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        drawCenterCropBitmap(reusableCanvas, finalBmp, fullDest, paint, reframePose)
                        finalBmp.recycle()
                    }
                } else if (mainRife != null) {
                    val rifePath = mainRife.resolveFramePath(localMs)
                    val rifeBmp = rifePath?.let { BitmapFactory.decodeFile(it) }
                    if (rifeBmp != null) {
                        val litBmp = if (mainRelight != null) {
                            val lit = com.edipro.videoeditor.ai.Relight3DEngine.renderRelitBitmap(
                                sourceBitmap = rifeBmp,
                                depthPngPath = relightDepthPath,
                                config = mainRelight,
                                localOutputTimeMs = localMs
                            )
                            rifeBmp.recycle()
                            lit
                        } else rifeBmp
                        val finalBmp = applyOptionalEnhance(litBmp, recycleInput = true)
                        val fullDest = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        drawCenterCropBitmap(reusableCanvas, finalBmp, fullDest, paint, reframePose)
                        finalBmp.recycle()
                    }
                } else if (mainRelight != null || mainEnhance?.hasColorAdjustments() == true || reframePose != null) {
                    val fullDest = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    val srcBmp: Bitmap?
                    var shouldRecycleSrc = true
                    if (clip.kind == MediaKind.IMAGE) {
                        srcBmp = loadImageBitmap(clip.uriString)
                        shouldRecycleSrc = false
                    } else if (mainRelight != null && mainRelight.isVideoSequence && mainRelight.frameCount > 0) {
                        val lookupMs = (clip.trimStartMs + srcOffsetMs - mainRelight.sourceTrimStartMs).coerceAtLeast(0L)
                        srcBmp = mainRelight.resolveSourceFramePath(lookupMs)?.let { BitmapFactory.decodeFile(it) }
                    } else {
                        val safeMin = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
                        val safeMax = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeMin)
                        val exactMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)
                        srcBmp = extractVideoOverlayFrame(clip.uriString, exactMs)
                    }
                    if (srcBmp != null) {
                        val lit = if (mainRelight != null) {
                            val res = com.edipro.videoeditor.ai.Relight3DEngine.renderRelitBitmap(
                                sourceBitmap = srcBmp,
                                depthPngPath = relightDepthPath,
                                config = mainRelight,
                                localOutputTimeMs = localMs
                            )
                            if (shouldRecycleSrc) srcBmp.recycle()
                            res
                        } else {
                            if (shouldRecycleSrc) srcBmp else srcBmp.copy(Bitmap.Config.ARGB_8888, false)
                        }
                        val finalBmp = applyOptionalEnhance(lit, recycleInput = true)
                        drawCenterCropBitmap(reusableCanvas, finalBmp, fullDest, paint, reframePose)
                        finalBmp.recycle()
                    }
                }
            }
        }

        // 2. Active Layer Track items (including transparent cutout, 3D relit, AI enhanced & animated overlays)
        val activeOverlays = state.activeOverlaysAt(timeMs)
        for ((_, item) in activeOverlays) {
            drawOverlayItem(reusableCanvas, item, timeMs)
        }
        return reusableBitmap
    }

    private fun renderMainClipFrameBitmap(clip: MainClip, clipStartMs: Long, localMs: Long): Bitmap {
        val out = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.BLACK)

        val mainCutout = clip.cutout
        val mainRife = clip.rifeFrames
        val mainRelight = clip.relight?.takeIf { it.enabled }
        val mainEnhance = clip.enhance?.takeIf { !it.isIdentity() }
        val reframePose = clip.reframe?.takeIf { it.isMeaningful() }?.evaluateAt(localMs)

        val srcOffsetMs = if (clip.kind == MediaKind.VIDEO) {
            state.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs)
        } else 0L

        val relightDepthPath = if (mainRelight != null) {
            val lookup = if (clip.kind == MediaKind.VIDEO && mainRelight.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - mainRelight.sourceTrimStartMs).coerceAtLeast(0L)
            } else 0L
            mainRelight.resolveDepthFramePath(lookup)
        } else null

        val upscalePath = if (mainEnhance?.hasUpscaledMedia() == true) {
            val lookup = if (clip.kind == MediaKind.VIDEO && mainEnhance.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - mainEnhance.sourceTrimStartMs).coerceAtLeast(0L)
            } else 0L
            mainEnhance.resolveUpscaledFramePath(lookup)
        } else null

        if (mainCutout != null) {
            val cLookup = if (clip.kind == MediaKind.VIDEO && mainCutout.isVideoSequence) {
                (clip.trimStartMs + srcOffsetMs - mainCutout.sourceTrimStartMs).coerceAtLeast(0L)
            } else localMs
            drawMainClipCutout(c, mainCutout, cLookup, mainRelight, relightDepthPath, localMs, mainEnhance, reframePose)
            return out
        }

        val fullDest = RectF(0f, 0f, canvasWidth.toFloat(), canvasHeight.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var ownSrc = true
        val rawSrc: Bitmap? = when {
            !upscalePath.isNullOrBlank() -> BitmapFactory.decodeFile(upscalePath)
            mainRife != null -> mainRife.resolveFramePath(localMs)?.let { BitmapFactory.decodeFile(it) }
            clip.kind == MediaKind.IMAGE -> {
                ownSrc = false
                loadImageBitmap(clip.uriString)
            }
            mainRelight != null && mainRelight.isVideoSequence && mainRelight.frameCount > 0 -> {
                val l = (clip.trimStartMs + srcOffsetMs - mainRelight.sourceTrimStartMs).coerceAtLeast(0L)
                mainRelight.resolveSourceFramePath(l)?.let { BitmapFactory.decodeFile(it) }
            }
            else -> {
                val safeMin = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
                val safeMax = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeMin)
                val exactMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)
                extractVideoOverlayFrame(clip.uriString, exactMs)
            }
        }

        if (rawSrc != null) {
            val lit = if (mainRelight != null) {
                val res = com.edipro.videoeditor.ai.Relight3DEngine.renderRelitBitmap(
                    sourceBitmap = rawSrc,
                    depthPngPath = relightDepthPath,
                    config = mainRelight,
                    localOutputTimeMs = localMs
                )
                if (ownSrc) rawSrc.recycle()
                ownSrc = true
                res
            } else rawSrc

            val graded = if (mainEnhance != null && mainEnhance.hasColorAdjustments()) {
                val g = com.edipro.videoeditor.ai.SuperResolutionEngine.renderEnhancedBitmap(lit, mainEnhance)
                if (ownSrc) lit.recycle()
                ownSrc = true
                g
            } else lit

            drawCenterCropBitmap(c, graded, fullDest, paint, reframePose)
            if (ownSrc) graded.recycle()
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
        reframePose: com.edipro.videoeditor.model.ReframeCameraPose? = null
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

        // Draw crisp cutout person + held object on top (with optional 3D Relight, Color Studio, & Auto-Reframe!)
        val cutoutPath = cutout.resolveCutoutFramePath(localMs)
        val fgBmp = cutoutPath?.let { BitmapFactory.decodeFile(it) }
        if (fgBmp != null) {
            val litBmp = if (relight != null) {
                val lit = com.edipro.videoeditor.ai.Relight3DEngine.renderRelitBitmap(
                    sourceBitmap = fgBmp,
                    depthPngPath = relightDepthPath,
                    config = relight,
                    localOutputTimeMs = clipLocalOutputMs
                )
                fgBmp.recycle()
                lit
            } else fgBmp
            val finalBmp = if (enhance != null && enhance.hasColorAdjustments()) {
                val graded = com.edipro.videoeditor.ai.SuperResolutionEngine.renderEnhancedBitmap(litBmp, enhance)
                litBmp.recycle()
                graded
            } else litBmp
            drawCenterCropBitmap(canvas, finalBmp, fullDest, paint, reframePose)
            finalBmp.recycle()
        }
    }

    private fun drawCenterCropBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        dest: RectF,
        paint: Paint,
        reframePose: com.edipro.videoeditor.model.ReframeCameraPose? = null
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
        val effDurMs = state.effectiveDurationMs(item)
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, itemLocalTimelineMs, effDurMs)
        val alphaInt = ((item.opacity * anim.alphaMul).coerceIn(0f, 1f) * 255f).roundToInt()
        val effScale = (item.scale * anim.scaleMul).coerceIn(0.01f, 8f)
        if (alphaInt <= 1 || effScale <= 0.015f) return

        val cx = canvasWidth * (0.5f + (item.offsetX + anim.offsetXDelta) * 0.5f)
        val cy = canvasHeight * (0.5f + (item.offsetY + anim.offsetYDelta) * 0.5f)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(item.rotationDeg + anim.rotationDeltaDeg)
        canvas.scale(effScale, effScale)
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
        val itemRelightDepthPath = itemRelight?.resolveDepthFramePath(itemRelightLookupMs)
        val itemEnhance = item.enhance?.takeIf { !it.isIdentity() }
        val itemUpscalePath = if (itemEnhance?.hasUpscaledMedia() == true) {
            val upLookupMs = if (item.type == OverlayType.VIDEO && itemEnhance.isVideoSequence) {
                (item.trimStartMs + srcOffsetMs - itemEnhance.sourceTrimStartMs).coerceAtLeast(0L)
            } else 0L
            itemEnhance.resolveUpscaledFramePath(upLookupMs)
        } else null

        fun drawWithOptionalRelightAndEnhance(bmp: Bitmap, recycleInput: Boolean) {
            var working = bmp
            var ownWorking = recycleInput
            if (itemRelight != null) {
                val lit = com.edipro.videoeditor.ai.Relight3DEngine.renderRelitBitmap(
                    sourceBitmap = working,
                    depthPngPath = itemRelightDepthPath,
                    config = itemRelight,
                    localOutputTimeMs = itemLocalTimelineMs
                )
                if (ownWorking) working.recycle()
                working = lit
                ownWorking = true
            }
            if (itemEnhance != null && itemEnhance.hasColorAdjustments()) {
                val graded = com.edipro.videoeditor.ai.SuperResolutionEngine.renderEnhancedBitmap(working, itemEnhance)
                if (ownWorking) working.recycle()
                working = graded
                ownWorking = true
            }
            drawFittedBitmap(canvas, working, alphaInt)
            if (ownWorking) working.recycle()
        }

        when (item.type) {
            OverlayType.TEXT -> {
                val rawStyle = item.textStyle ?: TextStyleConfig()
                val effStyle = rawStyle.copy(
                    text = MotionMath.applyTypewriterText(rawStyle.text, anim.textVisibleRatio)
                )
                drawStyledText(canvas, effStyle, alphaInt)
            }
            OverlayType.IMAGE -> {
                val path = cutoutPath ?: itemUpscalePath
                if (!path.isNullOrBlank()) {
                    val fgBmp = BitmapFactory.decodeFile(path)
                    if (fgBmp != null) drawWithOptionalRelightAndEnhance(fgBmp, recycleInput = true)
                } else {
                    val bmp = item.uriString?.let { loadImageBitmap(it) }
                    if (bmp != null) drawWithOptionalRelightAndEnhance(bmp, recycleInput = false)
                }
            }
            OverlayType.VIDEO -> {
                val rifePath = item.rifeFrames?.resolveFramePath(itemLocalTimelineMs)
                val relightSrcPath = itemRelight?.resolveSourceFramePath(itemRelightLookupMs)
                if (!cutoutPath.isNullOrBlank()) {
                    val fgBmp = BitmapFactory.decodeFile(cutoutPath)
                    if (fgBmp != null) drawWithOptionalRelightAndEnhance(fgBmp, recycleInput = true)
                } else if (!itemUpscalePath.isNullOrBlank()) {
                    val srBmp = BitmapFactory.decodeFile(itemUpscalePath)
                    if (srBmp != null) drawWithOptionalRelightAndEnhance(srBmp, recycleInput = true)
                } else if (!rifePath.isNullOrBlank()) {
                    val rifeBmp = BitmapFactory.decodeFile(rifePath)
                    if (rifeBmp != null) drawWithOptionalRelightAndEnhance(rifeBmp, recycleInput = true)
                } else if (!relightSrcPath.isNullOrBlank()) {
                    val srcBmp = BitmapFactory.decodeFile(relightSrcPath)
                    if (srcBmp != null) drawWithOptionalRelightAndEnhance(srcBmp, recycleInput = true)
                } else {
                    val uriStr = item.uriString
                    if (uriStr != null) {
                        val safeMin = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
                        val safeMax = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeMin)
                        val localMs = (safeMin + srcOffsetMs).coerceIn(safeMin, safeMax)
                        val frame = extractVideoOverlayFrame(uriStr, localMs)
                        if (frame != null) drawWithOptionalRelightAndEnhance(frame, recycleInput = true)
                    }
                }
            }
        }
        canvas.restore()
    }

    private fun drawFittedBitmap(canvas: Canvas, bitmap: Bitmap, alphaInt: Int) {
        val targetMaxW = canvasWidth * 0.45f
        val targetMaxH = canvasHeight * 0.45f
        val ratio = minOf(targetMaxW / bitmap.width.coerceAtLeast(1), targetMaxH / bitmap.height.coerceAtLeast(1))
        val drawW = bitmap.width * ratio
        val drawH = bitmap.height * ratio
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = alphaInt
        }
        val dest = RectF(-drawW / 2f, -drawH / 2f, drawW / 2f, drawH / 2f)
        canvas.drawBitmap(bitmap, null, dest, paint)
    }

    private fun drawStyledText(canvas: Canvas, style: TextStyleConfig, alphaInt: Int) {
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
            if (style.shadowEnabled) {
                setShadowLayer(4f * scaleFactor, 2f * scaleFactor, 2f * scaleFactor, Color.argb(180, 0, 0, 0))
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
    }
}
