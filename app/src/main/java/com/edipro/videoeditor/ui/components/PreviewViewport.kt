package com.edipro.videoeditor.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.edipro.videoeditor.R
import com.edipro.videoeditor.ai.EnhanceImageMath
import com.edipro.videoeditor.ai.OverlayFxPixels
import com.edipro.videoeditor.ai.Relight3DEngine
import com.edipro.videoeditor.ai.VisualFxProcessor
import com.edipro.videoeditor.export.AndroidVisualFxHelper
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MaskShapeType
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthRequest
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.ui.theme.EdiColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private val previewFrameCache = object : LruCache<String, ImageBitmap>(20) {}
private val relightSourceBitmapCache = object : LruCache<String, Bitmap>(10) {}
private val relightLitFrameCache = object : LruCache<String, ImageBitmap>(18) {}
private val visualFxFrameCache = object : LruCache<String, ImageBitmap>(20) {}

private fun toComposeBlendMode(mode: BlendModeType): BlendMode = when (mode) {
    BlendModeType.NORMAL -> BlendMode.SrcOver
    BlendModeType.SCREEN -> BlendMode.Screen
    BlendModeType.MULTIPLY -> BlendMode.Multiply
    BlendModeType.OVERLAY -> BlendMode.Overlay
    BlendModeType.ADD -> BlendMode.Plus
    BlendModeType.DARKEN -> BlendMode.Darken
    BlendModeType.LIGHTEN -> BlendMode.Lighten
    BlendModeType.SOFT_LIGHT -> BlendMode.Softlight
}

/**
 * Flicker-free frame-sequence renderer for RIFE (30/60/120fps), AI cutouts, and AI Super-Resolution frames.
 * Unlike Coil's AsyncImage (which clears to empty/black on every model path change),
 * this composable keeps the last decoded [ImageBitmap] visible on screen until the
 * next frame finishes decoding off the main thread, then swaps atomically.
 */
@Composable
private fun SmoothFrameSequenceImage(
    framePath: String,
    contentDescription: String?,
    contentScale: ContentScale,
    colorFilter: ColorFilter? = null,
    modifier: Modifier = Modifier
) {
    var displayed by remember { mutableStateOf<ImageBitmap?>(previewFrameCache.get(framePath)) }

    LaunchedEffect(framePath) {
        val cached = previewFrameCache.get(framePath)
        if (cached != null) {
            displayed = cached
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = BitmapFactory.decodeFile(framePath)
                bmp?.asImageBitmap()
            }.getOrNull()
        }
        if (decoded != null) {
            previewFrameCache.put(framePath, decoded)
            displayed = decoded
        }
    }

    val img = displayed
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = contentDescription,
            contentScale = contentScale,
            colorFilter = colorFilter,
            modifier = modifier
        )
    }
}

/**
 * Flicker-free live 3D Relighting preview renderer.
 * Caches decoded source frames (~540px max dim) in memory so dragging 3D light bulbs on screen
 * updates lighting in ~15ms with zero disk reload and zero black flashes.
 */
@Composable
private fun RelitPreviewImage(
    sourcePath: String?,
    sourceUriString: String?,
    depthPath: String?,
    relight: RelightData,
    localOutputTimeMs: Long,
    contentDescription: String?,
    contentScale: ContentScale,
    colorFilter: ColorFilter? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val srcKey = sourcePath ?: sourceUriString ?: return
    val sig = relight.visualSignature(localOutputTimeMs)
    val cacheKey = "$srcKey|${depthPath ?: "proxy"}|$sig"

    var displayed by remember { mutableStateOf<ImageBitmap?>(relightLitFrameCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        val cached = relightLitFrameCache.get(cacheKey)
        if (cached != null) {
            displayed = cached
            return@LaunchedEffect
        }
        val rendered = withContext(Dispatchers.Default) {
            runCatching {
                val srcBmp = relightSourceBitmapCache.get(srcKey)?.takeIf { !it.isRecycled } ?: run {
                    val loaded = if (!sourcePath.isNullOrBlank()) {
                        decodePreviewFileBitmap(sourcePath, maxDim = 540)
                    } else if (!sourceUriString.isNullOrBlank()) {
                        decodePreviewUriBitmap(context, sourceUriString.toUri(), maxDim = 540)
                    } else null
                    if (loaded != null) {
                        relightSourceBitmapCache.put(srcKey, loaded)
                    }
                    loaded
                } ?: return@runCatching null

                val litBmp = Relight3DEngine.renderRelitBitmap(
                    sourceBitmap = srcBmp,
                    depthPngPath = depthPath,
                    config = relight,
                    localOutputTimeMs = localOutputTimeMs
                )
                litBmp.asImageBitmap()
            }.getOrNull()
        }
        if (rendered != null) {
            relightLitFrameCache.put(cacheKey, rendered)
            displayed = rendered
        }
    }

    val img = displayed
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = contentDescription,
            contentScale = contentScale,
            colorFilter = colorFilter,
            modifier = modifier
        )
    }
}

private fun buildComposeColorFilter(enhance: VideoEnhanceData?): ColorFilter? {
    if (enhance == null || !enhance.hasColorAdjustments()) return null
    return ColorFilter.colorMatrix(ColorMatrix(EnhanceImageMath.buildColorMatrix4x5(enhance)))
}

@Composable
private fun EnhanceLiveOverlay(
    enhance: VideoEnhanceData,
    isExoPlayerSurface: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (isExoPlayerSurface) {
            val b = enhance.brightness.coerceIn(-1f, 1f)
            if (b > 0.02f) {
                drawRect(color = Color.White.copy(alpha = (b * 0.24f).coerceIn(0f, 0.28f)))
            } else if (b < -0.02f) {
                drawRect(color = Color.Black.copy(alpha = (-b * 0.42f).coerceIn(0f, 0.50f)))
            }
            val temp = enhance.temperature.coerceIn(-1f, 1f)
            if (temp > 0.03f) {
                drawRect(color = Color(0xFFFFA538).copy(alpha = (temp * 0.16f).coerceIn(0f, 0.20f)))
            } else if (temp < -0.03f) {
                drawRect(color = Color(0xFF38A0FF).copy(alpha = (-temp * 0.16f).coerceIn(0f, 0.20f)))
            }
            if (enhance.saturation <= -0.8f) {
                drawRect(color = Color(0xFF606060).copy(alpha = 0.30f), blendMode = BlendMode.Saturation)
            }
        }
        val vig = enhance.vignette.coerceIn(0f, 1f)
        if (vig > 0.01f) {
            val radius = max(size.width, size.height) * 0.72f
            drawRect(
                brush = Brush.radialGradient(
                    0.38f to Color.Transparent,
                    1.0f to Color.Black.copy(alpha = (vig * 0.78f).coerceIn(0f, 0.85f)),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = radius.coerceAtLeast(1f)
                )
            )
        }
    }
}

private fun decodePreviewFileBitmap(path: String, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bmp = BitmapFactory.decodeFile(path, opts) ?: return null
    val m = max(bmp.width, bmp.height)
    if (m <= maxDim) return bmp
    val s = maxDim.toFloat() / m.toFloat()
    val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt().coerceAtLeast(16), (bmp.height * s).roundToInt().coerceAtLeast(16), true)
    bmp.recycle()
    return scaled
}

private fun decodePreviewUriBitmap(context: android.content.Context, uri: Uri, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
    val m = max(bmp.width, bmp.height)
    if (m <= maxDim) return bmp
    val s = maxDim.toFloat() / m.toFloat()
    val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt().coerceAtLeast(16), (bmp.height * s).roundToInt().coerceAtLeast(16), true)
    bmp.recycle()
    return scaled
}

private fun decodePreviewVideoFrame(
    context: android.content.Context,
    uri: Uri,
    timeMs: Long,
    maxDim: Int
): Bitmap? {
    val retriever = MediaMetadataRetriever()
    val raw = try {
        retriever.setDataSource(context, uri)
        retriever.getFrameAtTime(timeMs.coerceAtLeast(0L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { retriever.release() }
    } ?: return null
    val m = max(raw.width, raw.height)
    if (m <= maxDim) return raw
    val s = maxDim.toFloat() / m.toFloat()
    val scaled = Bitmap.createScaledBitmap(
        raw,
        (raw.width * s).roundToInt().coerceAtLeast(16),
        (raw.height * s).roundToInt().coerceAtLeast(16),
        true
    )
    raw.recycle()
    return scaled
}

@Composable
private fun VisualFxPreviewImage(
    sourcePath: String? = null,
    sourceUriString: String? = null,
    sourceVideoFrameMs: Long? = null,
    chromaKey: ChromaKeyConfig = ChromaKeyConfig(),
    relight: RelightData? = null,
    depthPath: String? = null,
    enhance: VideoEnhanceData? = null,
    videoEffect: VideoEffectConfig = VideoEffectConfig(),
    mask: MaskConfig = MaskConfig(),
    crop: CropRectConfig = CropRectConfig(),
    localOutputTimeMs: Long = 0L,
    contentDescription: String?,
    contentScale: ContentScale,
    colorFilter: ColorFilter? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val srcKey = sourcePath ?: sourceUriString ?: return
    val frameBucket = sourceVideoFrameMs?.div(40L) ?: -1L
    val timeBucket = localOutputTimeMs / 40L
    val relightSig = relight?.takeIf { it.enabled }?.visualSignature(localOutputTimeMs) ?: "rl0"
    val safeCrop = crop.sanitized()
    val cropSig = if (safeCrop.isCropped()) "${safeCrop.left}:${safeCrop.top}:${safeCrop.right}:${safeCrop.bottom}" else "c0"
    val cacheKey = buildString {
        append(srcKey).append('|').append(frameBucket)
        append('|').append(cropSig)
        append('|').append(chromaKey.visualSignature())
        append('|').append(relightSig)
        append('|').append(depthPath ?: "nd")
        append('|').append(videoEffect.visualSignature(timeBucket))
        append('|').append(mask.visualSignature())
    }

    var displayed by remember { mutableStateOf<ImageBitmap?>(visualFxFrameCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        val cached = visualFxFrameCache.get(cacheKey)
        if (cached != null) {
            displayed = cached
            return@LaunchedEffect
        }
        val rendered = withContext(Dispatchers.Default) {
            runCatching {
                var ownSrc = false
                val srcBmp = if (sourceVideoFrameMs != null && !sourceUriString.isNullOrBlank()) {
                    ownSrc = true
                    decodePreviewVideoFrame(context, sourceUriString.toUri(), sourceVideoFrameMs, maxDim = 460)
                } else {
                    relightSourceBitmapCache.get(srcKey)?.takeIf { !it.isRecycled } ?: run {
                        val loaded = if (!sourcePath.isNullOrBlank()) {
                            decodePreviewFileBitmap(sourcePath, maxDim = 540)
                        } else if (!sourceUriString.isNullOrBlank()) {
                            decodePreviewUriBitmap(context, sourceUriString.toUri(), maxDim = 540)
                        } else null
                        if (loaded != null) relightSourceBitmapCache.put(srcKey, loaded)
                        loaded
                    }
                } ?: return@runCatching null

                // The depth gets the same crop as the picture so the relief stays on the person.
                val relightDepthRequest = depthPath?.let {
                    RelightDepthRequest(pathA = it).oriented(
                        crop = safeCrop,
                        flipHorizontal = false,
                        flipVertical = false,
                        rotateQuarterTurns = 0,
                        sourceWidth = srcBmp.width,
                        sourceHeight = srcBmp.height
                    )
                }
                // Crop ONLY here; Compose graphicsLayer applies flip & 90° rotate so orientation is never double-applied
                val croppedBmp = AndroidVisualFxHelper.applyCropFlipRotateBitmap(
                    src = srcBmp,
                    crop = safeCrop,
                    flipH = false,
                    flipV = false,
                    rotateQuarterTurns = 0,
                    recycleInput = ownSrc
                )
                val ownsCropped = croppedBmp !== srcBmp || ownSrc

                val outBmp = AndroidVisualFxHelper.applyClipVisualFx(
                    src = croppedBmp,
                    chromaKey = chromaKey,
                    relight = relight?.takeIf { it.enabled },
                    relightDepthPath = depthPath,
                    enhance = enhance?.takeIf { it.hasColorAdjustments() },
                    videoEffect = videoEffect,
                    mask = mask,
                    localTimeMs = localOutputTimeMs,
                    recycleInput = ownsCropped,
                    relightDepthRequest = relightDepthRequest
                )
                outBmp.asImageBitmap()
            }.getOrNull()
        }
        if (rendered != null) {
            visualFxFrameCache.put(cacheKey, rendered)
            displayed = rendered
        }
    }

    val img = displayed
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = contentDescription,
            contentScale = contentScale,
            colorFilter = colorFilter,
            modifier = modifier
        )
    }
}

@Composable
private fun CanvasBackgroundPreviewLayer(
    bg: CanvasBackgroundConfig,
    activeMain: MainClip?,
    activeMainStartMs: Long,
    activeMainLocalMs: Long,
    state: ProjectState,
    modifier: Modifier = Modifier
) {
    when (bg.mode) {
        CanvasBackgroundMode.BLACK -> {
            Box(modifier = modifier.background(Color.Black))
        }
        CanvasBackgroundMode.COLOR -> {
            Box(modifier = modifier.background(Color(bg.solidColorArgb or 0xFF000000L)))
        }
        CanvasBackgroundMode.GRADIENT -> {
            val gradBmp = remember(bg.gradientStartArgb, bg.gradientEndArgb, bg.gradientAngleDeg) {
                val px = VisualFxProcessor.renderGradientBackgroundPixels(
                    width = 96,
                    height = 96,
                    startColorArgb = bg.gradientStartArgb,
                    endColorArgb = bg.gradientEndArgb,
                    angleDeg = bg.gradientAngleDeg
                )
                Bitmap.createBitmap(px, 96, 96, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            Image(
                bitmap = gradBmp,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = modifier
            )
        }
        CanvasBackgroundMode.BLUR -> {
            val context = LocalContext.current
            if (activeMain == null) {
                Box(modifier = modifier.background(Color(0xFF141923)))
                return
            }
            val bucketMs = if (activeMain.kind == MediaKind.IMAGE) {
                0L
            } else {
                val srcOff = state.mapOutputToSourceOffsetMs(
                    clipSpeed = activeMain.speedAutomation,
                    rawSourceDurationMs = activeMain.rawTrimDurationMs,
                    clipStartMs = activeMainStartMs,
                    localOutputMs = activeMainLocalMs
                )
                val step = if (state.isPlaying) 200L else 40L
                ((activeMain.trimStartMs + srcOff) / step) * step
            }
            val cacheKey = "canvas_blur|${activeMain.id}|${activeMain.uriString}|$bucketMs|${bg.blurIntensity}|${state.aspectRatio.name}"
            var blurImg by remember { mutableStateOf<ImageBitmap?>(visualFxFrameCache.get(cacheKey)) }
            LaunchedEffect(cacheKey) {
                val cached = visualFxFrameCache.get(cacheKey)
                if (cached != null) {
                    blurImg = cached
                    return@LaunchedEffect
                }
                val computed = withContext(Dispatchers.Default) {
                    runCatching {
                        val bmp = if (activeMain.kind == MediaKind.IMAGE) {
                            decodePreviewUriBitmap(context, activeMain.uriString.toUri(), maxDim = 220)
                        } else {
                            decodePreviewVideoFrame(context, activeMain.uriString.toUri(), bucketMs, maxDim = 200)
                        } ?: return@runCatching null
                        try {
                            val argb = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
                            val w = argb.width.coerceAtLeast(1)
                            val h = argb.height.coerceAtLeast(1)
                            val px = IntArray(w * h)
                            argb.getPixels(px, 0, w, 0, 0, w, h)
                            if (argb !== bmp) argb.recycle()
                            val blurBuf = VisualFxProcessor.renderSoftBlurSmall(
                                srcArgb = px,
                                srcW = w,
                                srcH = h,
                                targetW = state.aspectRatio.widthRatio * 100,
                                targetH = state.aspectRatio.heightRatio * 100,
                                blurIntensity = bg.blurIntensity
                            )
                            Bitmap.createBitmap(blurBuf.pixels, blurBuf.width, blurBuf.height, Bitmap.Config.ARGB_8888).asImageBitmap()
                        } finally {
                            bmp.recycle()
                        }
                    }.getOrNull()
                }
                if (computed != null) {
                    visualFxFrameCache.put(cacheKey, computed)
                    blurImg = computed
                }
            }
            if (blurImg != null) {
                Image(
                    bitmap = blurImg!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = modifier
                )
            } else {
                Box(modifier = modifier.background(Color(0xFF141923)))
            }
        }
    }
}

@Composable
private fun LiveVideoFxOverlay(
    effect: VideoEffectConfig,
    localTimeMs: Long,
    modifier: Modifier = Modifier
) {
    if (!effect.isActive()) return
    Canvas(modifier = modifier) {
        val amp = effect.intensity.coerceIn(0f, 1f)
        val tSec = (localTimeMs.coerceAtLeast(0L) / 1000.0) * effect.speed.coerceIn(0.25f, 3.0f)
        when (effect.type) {
            VideoEffectType.GLITCH_RGB -> {
                val bandH = size.height / 7f
                val step = ((localTimeMs * effect.speed) / 60f).toInt()
                for (i in 0 until 7) {
                    if ((i + step) % 2 == 0) {
                        val c = if (i % 3 == 0) Color(0xFF00FFF0) else Color(0xFFFF0080)
                        drawRect(
                            color = c.copy(alpha = 0.20f * amp),
                            topLeft = Offset(0f, i * bandH),
                            size = androidx.compose.ui.geometry.Size(size.width, bandH * 0.38f)
                        )
                    }
                }
            }
            VideoEffectType.VHS_RETRO -> {
                val rowStep = (size.height / 36f).coerceAtLeast(4f)
                var y = 0f
                while (y < size.height) {
                    drawRect(
                        color = Color.Black.copy(alpha = 0.16f * amp),
                        topLeft = Offset(0f, y),
                        size = androidx.compose.ui.geometry.Size(size.width, rowStep * 0.35f)
                    )
                    y += rowStep
                }
                val rollY = (((tSec * 0.35) % 1.0).toFloat()) * size.height
                drawRect(
                    color = Color.White.copy(alpha = 0.12f * amp),
                    topLeft = Offset(0f, rollY),
                    size = androidx.compose.ui.geometry.Size(size.width, size.height * 0.07f)
                )
            }
            VideoEffectType.CHROMATIC -> {
                val edge = size.width * 0.025f * amp
                drawRect(
                    color = Color(0xFFFF2244).copy(alpha = 0.14f * amp),
                    topLeft = Offset(0f, 0f),
                    size = androidx.compose.ui.geometry.Size(edge, size.height)
                )
                drawRect(
                    color = Color(0xFF2288FF).copy(alpha = 0.14f * amp),
                    topLeft = Offset(size.width - edge, 0f),
                    size = androidx.compose.ui.geometry.Size(edge, size.height)
                )
            }
            VideoEffectType.FLASH_STROBE -> {
                val pulse = abs(sin(tSec * PI * 1.6)).pow(3.0).toFloat() * amp
                if (pulse > 0.02f) {
                    drawRect(color = Color.White.copy(alpha = (pulse * 0.75f).coerceIn(0f, 0.85f)))
                }
            }
            VideoEffectType.HALATION_GLOW -> {
                drawRect(
                    brush = Brush.radialGradient(
                        0.0f to Color(0xFFFFF4DC).copy(alpha = 0.24f * amp),
                        1.0f to Color.Transparent,
                        center = Offset(size.width * 0.5f, size.height * 0.45f),
                        radius = max(size.width, size.height) * 0.72f
                    ),
                    blendMode = BlendMode.Screen
                )
            }
            VideoEffectType.FILM_GRAIN -> {
                drawRect(color = Color(0xFF3A2E1E).copy(alpha = 0.12f * amp))
            }
            VideoEffectType.RADIAL_FOCUS -> {
                drawRect(
                    brush = Brush.radialGradient(
                        0.45f to Color.Transparent,
                        1.0f to Color.Black.copy(alpha = 0.35f * amp),
                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                        radius = max(size.width, size.height) * 0.70f
                    )
                )
            }
            VideoEffectType.SPLIT_MIRROR -> {
                drawLine(Color.White.copy(alpha = 0.35f), Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), strokeWidth = 1.5f)
                if (amp >= 0.5f) {
                    drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), strokeWidth = 1.5f)
                }
            }
            else -> Unit
        }
    }
}

private fun buildMaskComposePath(w: Float, h: Float, mask: MaskConfig): Path {
    val ap = AndroidPath()
    val cx = mask.centerX * w
    val cy = mask.centerY * h
    val sx = mask.scaleX.coerceIn(0.08f, 2.5f)
    val sy = mask.scaleY.coerceIn(0.08f, 2.5f)
    val maxD = max(w, h) * 2.5f
    val rx = h * sx * 0.5f
    val ry = h * sy * 0.5f

    when (mask.shape) {
        MaskShapeType.NONE -> ap.addRect(0f, 0f, w, h, AndroidPath.Direction.CW)
        MaskShapeType.SPLIT -> ap.addRect(cx - maxD, cy - maxD, cx, cy + maxD, AndroidPath.Direction.CW)
        MaskShapeType.CIRCLE -> ap.addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), AndroidPath.Direction.CW)
        MaskShapeType.RECTANGLE -> {
            val cr = (mask.cornerRadius.coerceIn(0f, 0.5f) * min(h * sx, h * sy)).coerceIn(0f, min(rx, ry) * 0.95f)
            ap.addRoundRect(RectF(cx - rx, cy - ry, cx + rx, cy + ry), cr, cr, AndroidPath.Direction.CW)
        }
        MaskShapeType.MIRROR -> {
            val halfH = (h * sy * 0.35f).coerceAtLeast(4f)
            ap.addRect(cx - maxD, cy - halfH, cx + maxD, cy + halfH, AndroidPath.Direction.CW)
        }
        MaskShapeType.STAR -> {
            val outerR = 0.52f
            val innerR = 0.21f
            for (i in 0 until 10) {
                val r = if (i % 2 == 0) outerR else innerR
                val theta = (i * PI / 5.0)
                val px = cx + (sin(theta) * r * sx * h).toFloat()
                val py = cy + (-cos(theta) * r * sy * h).toFloat()
                if (i == 0) ap.moveTo(px, py) else ap.lineTo(px, py)
            }
            ap.close()
        }
        MaskShapeType.HEART -> {
            val steps = 72
            for (i in 0..steps) {
                val t = (i.toFloat() / steps.toFloat()) * (2.0 * PI)
                val hx = (16.0 * sin(t).pow(3.0)) / 32.0
                val hy = -(13.0 * cos(t) - 5.0 * cos(2.0 * t) - 2.0 * cos(3.0 * t) - cos(4.0 * t)) / 32.0
                val px = cx + (hx * sx * h * 0.92).toFloat()
                val py = cy + ((hy + 0.06) * sy * h * 0.92).toFloat()
                if (i == 0) ap.moveTo(px, py) else ap.lineTo(px, py)
            }
            ap.close()
        }
    }

    if (abs(mask.rotationDeg) > 0.1f) {
        val m = Matrix()
        m.setRotate(mask.rotationDeg, cx, cy)
        ap.transform(m)
    }
    return ap.asComposePath()
}

@Composable
private fun LiveMaskPreviewOverlay(
    mask: MaskConfig,
    showGuide: Boolean,
    drawCurtain: Boolean,
    modifier: Modifier = Modifier
) {
    if (!mask.isActive()) return
    Canvas(modifier = modifier) {
        val shapePath = buildMaskComposePath(size.width, size.height, mask)
        if (drawCurtain) {
            val curtainPath = if (!mask.invert) {
                val full = Path().apply { addRect(Rect(0f, 0f, size.width, size.height)) }
                Path.combine(PathOperation.Difference, full, shapePath)
            } else {
                shapePath
            }
            drawPath(path = curtainPath, color = Color(0xFF07070B))
        }
        if (showGuide) {
            drawPath(
                path = shapePath,
                color = EdiColors.AccentCyan.copy(alpha = 0.85f),
                style = Stroke(width = 2.2f)
            )
        }
    }
}

/**
 * Instant translucent lighting preview drawn over live ExoPlayer video BEFORE running the 3D AI depth pass,
 * so the user immediately sees lights, colors, and ambient mood react as they drag bulbs.
 */
@Composable
private fun InstantVideoRelightGlowOverlay(
    relight: RelightData,
    localOutputTimeMs: Long,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        // Dim unlit scene when ambient < 1.0
        val dimAlpha = (1f - relight.ambientLevel).coerceIn(0f, 0.72f)
        if (dimAlpha > 0.01f) {
            drawRect(color = Color.Black.copy(alpha = dimAlpha))
        }
        val liftAlpha = (relight.ambientLevel - 1f).coerceIn(0f, 0.35f)
        if (liftAlpha > 0.01f) {
            drawRect(color = Color.White.copy(alpha = liftAlpha * 0.45f), blendMode = BlendMode.Screen)
        }
        for (light in relight.lights) {
            if (!light.enabled || light.intensity <= 0.02f) continue
            val pose = light.evaluateAt(localOutputTimeMs)
            val center = Offset(pose.x * size.width, pose.y * size.height)
            val radiusPx = (pose.radius * max(size.width, size.height) * 0.72f).coerceAtLeast(40f)
            val baseColor = Color(light.colorArgb)
            val peakAlpha = (pose.intensity * 0.34f).coerceIn(0.05f, 0.75f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        baseColor.copy(alpha = peakAlpha),
                        baseColor.copy(alpha = peakAlpha * 0.38f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = radiusPx
                ),
                radius = radiusPx,
                center = center,
                blendMode = BlendMode.Screen
            )
        }
    }
}

/**
 * Interactive draggable 3D Light Bulb handles floating directly over the preview canvas
 * when the user has the "Luz 3D IA" panel open (CapCut Relight experience!).
 */
@Composable
private fun RelightHandlesCanvasOverlay(
    relight: RelightData,
    localOutputTimeMs: Long,
    selectedLightId: String?,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    onSelectLight: (String) -> Unit,
    onMoveLight: (lightId: String, newX: Float, newY: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSelectedId = relight.lights.firstOrNull { it.id == selectedLightId }?.id
        ?: relight.lights.firstOrNull()?.id

    Box(modifier = modifier) {
        // Draw subtle dashed radius circle for the selected light
        val selLight = relight.lights.firstOrNull { it.id == activeSelectedId }
        if (selLight != null && selLight.enabled) {
            val pose = selLight.evaluateAt(localOutputTimeMs)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(pose.x * size.width, pose.y * size.height)
                val r = (pose.radius * max(size.width, size.height) * 0.42f).coerceIn(28f, max(size.width, size.height) * 0.75f)
                drawCircle(
                    color = Color(selLight.colorArgb).copy(alpha = 0.55f),
                    radius = r,
                    center = center,
                    style = Stroke(width = 2.2f)
                )
            }
        }

        val handleSizePx = with(LocalDensity.current) { 36.dp.toPx() }
        relight.lights.forEachIndexed { idx, light ->
            val pose = light.evaluateAt(localOutputTimeMs)
            val isSel = light.id == activeSelectedId
            val cxPx = (pose.x * canvasWidthPx - handleSizePx * 0.5f).roundToInt()
            val cyPx = (pose.y * canvasHeightPx - handleSizePx * 0.5f).roundToInt()
            val bulbColor = if (light.enabled) Color(light.colorArgb) else EdiColors.TextMuted

            Box(
                modifier = Modifier
                    .offset { IntOffset(cxPx, cyPx) }
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(bulbColor.copy(alpha = if (isSel) 0.92f else 0.72f))
                    .border(
                        width = if (isSel) 2.5.dp else 1.2.dp,
                        color = if (isSel) Color.White else Color.Black.copy(alpha = 0.7f),
                        shape = CircleShape
                    )
                    .clickable { onSelectLight(light.id) }
                    .pointerInput(light.id, canvasWidthPx, canvasHeightPx, localOutputTimeMs) {
                        var curX = pose.x
                        var curY = pose.y
                        detectDragGestures(
                            onDragStart = {
                                onSelectLight(light.id)
                                curX = pose.x
                                curY = pose.y
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                curX = (curX + dragAmount.x / canvasWidthPx).coerceIn(0.02f, 0.98f)
                                curY = (curY + dragAmount.y / canvasHeightPx).coerceIn(0.02f, 0.98f)
                                onMoveLight(light.id, curX, curY)
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.LightMode,
                    contentDescription = light.name,
                    tint = Color.Black,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${idx + 1}",
                    color = Color.Black,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 5.dp, bottom = 2.dp)
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun PreviewViewport(
    state: ProjectState,
    exoPlayer: ExoPlayer,
    selectedRelightLightId: String? = null,
    showRelightHandles: Boolean = true,
    compareOriginalEnhance: Boolean = false,
    onSelectRelightLight: (String) -> Unit = {},
    onMoveRelightHandle: (lightId: String, newX: Float, newY: Float) -> Unit = { _, _, _ -> },
    onAddMainMediaClick: () -> Unit,
    onSelectOverlay: (trackId: String, itemId: String) -> Unit,
    onTransformOverlay: (trackId: String, itemId: String, dx: Float, dy: Float, zoom: Float, rot: Float) -> Unit,
    onDeleteOverlay: (trackId: String, itemId: String) -> Unit = { _, _ -> },
    onClearSelection: () -> Unit,
    onParticleEmitterDragStart: (trackId: String, itemId: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val aspectFloat = state.aspectRatio.widthRatio.toFloat() / state.aspectRatio.heightRatio.toFloat()
    val activeMainPair = state.activeMainClipAt(state.playheadMs)
    val activeMain = activeMainPair?.first
    val activeMainLocalMs = activeMainPair?.let { (state.playheadMs - it.second).coerceAtLeast(0L) } ?: 0L
    val activeOverlays = state.activeOverlaysAt(state.playheadMs)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(onClick = onClearSelection),
        contentAlignment = Alignment.Center
    ) {
        // Particle layers add light (Plus) to what is below them, so they need the offscreen layer too.
        val hasBlendedOverlay = activeOverlays.any { (_, it) ->
            it.type == OverlayType.PARTICLES || it.blendMode != BlendModeType.NORMAL
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(aspectFloat, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF0E0E12))
                .border(0.5.dp, EdiColors.BorderSubtle, RoundedCornerShape(4.dp))
                .graphicsLayer {
                    if (hasBlendedOverlay) {
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
        ) {
            val canvasWidthPx = with(LocalDensity.current) { maxWidth.toPx() }.coerceAtLeast(1f)
            val canvasHeightPx = with(LocalDensity.current) { maxHeight.toPx() }.coerceAtLeast(1f)

            // 0. Canvas Backdrop (Black, Blur, Solid Color, Gradient)
            if (activeMain != null || !state.canvasBackground.isDefault()) {
                CanvasBackgroundPreviewLayer(
                    bg = state.canvasBackground,
                    activeMain = activeMain,
                    activeMainStartMs = activeMainPair?.second ?: 0L,
                    activeMainLocalMs = activeMainLocalMs,
                    state = state,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 1. Main Track layer (bottom z-order) with Phase 3 Transform/Crop/Fit + Auto-Reframe + Phase 2 FX
            val activeMainRelight = activeMain?.relight?.takeIf { it.enabled }
            val activeMainEnhance = if (!compareOriginalEnhance) activeMain?.enhance?.takeIf { it.enabled } else null
            val activeMainReframe = activeMain?.reframe?.takeIf { it.isMeaningful() }
            val activeMainFx = activeMain?.videoEffect ?: VideoEffectConfig()
            val activeMainMask = activeMain?.mask ?: MaskConfig()
            val activeMainChroma = activeMain?.chromaKey ?: ChromaKeyConfig()
            val activeMainPose = activeMain?.evaluateTransformAt(activeMainLocalMs)
            val activeMainCrop = activeMainPose?.crop ?: CropRectConfig()
            val activeMainNeedsPixelFx = activeMainFx.isActive() || activeMainChroma.isActive() || activeMainCrop.isCropped()
            val mainContentScale = if (state.canvasBackground.fitMode == MainClipFitMode.FIT) ContentScale.Fit else ContentScale.Crop
            val mainFitPad = if (state.canvasBackground.fitMode == MainClipFitMode.FIT) state.canvasBackground.fitPaddingFraction.coerceIn(0f, 0.25f) else 0f

            val reframeTransform = activeMainReframe?.let { rf ->
                val pose = rf.evaluateAt(activeMainLocalMs)
                com.edipro.videoeditor.ai.AutoReframeMath.computePreviewPanTranslation(
                    viewportW = canvasWidthPx,
                    viewportH = canvasHeightPx,
                    focusX = pose.focusX,
                    focusY = pose.focusY,
                    zoom = pose.zoom
                )
            }
            val shakeTransform = if (activeMainFx.type == VideoEffectType.CAMERA_SHAKE && activeMain?.kind == MediaKind.VIDEO && state.isPlaying) {
                VisualFxProcessor.evaluateCameraShake(activeMainFx, activeMainLocalMs)
            } else null

            val activeMainColorFilter = buildComposeColorFilter(activeMainEnhance)
            val activeMainUpscalePath = if (activeMain != null && activeMainEnhance?.hasUpscaledMedia() == true) {
                val upLookupMs = if (activeMain.kind == MediaKind.VIDEO && activeMainEnhance.isVideoSequence) {
                    val srcOff = state.mapOutputToSourceOffsetMs(
                        clipSpeed = activeMain.speedAutomation,
                        rawSourceDurationMs = activeMain.rawTrimDurationMs,
                        clipStartMs = activeMainPair.second,
                        localOutputMs = activeMainLocalMs
                    )
                    (activeMain.trimStartMs + srcOff - activeMainEnhance.sourceTrimStartMs).coerceAtLeast(0L)
                } else 0L
                activeMainEnhance.resolveUpscaledFramePath(upLookupMs)
            } else null

            var mainUsedExoPlayer = false
            val activeTrans = state.activeTransitionAt(state.playheadMs)
            val transP = activeTrans?.progress ?: 0f
            val transEase = MotionMath.easeInOutCubic(transP)
            val transOnOutgoing = activeTrans != null && state.playheadMs < activeTrans.toClipStartMs

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (mainFitPad > 0f) {
                            val padFactor = (1f - mainFitPad * 2f).coerceIn(0.4f, 1f)
                            scaleX *= padFactor
                            scaleY *= padFactor
                        }
                        if (reframeTransform != null) {
                            scaleX *= reframeTransform.first
                            scaleY *= reframeTransform.first
                            translationX = reframeTransform.second
                            translationY = reframeTransform.third
                        }
                        if (activeMainPose != null) {
                            val flipSX = if (activeMainPose.flipHorizontal) -1f else 1f
                            val flipSY = if (activeMainPose.flipVertical) -1f else 1f
                            scaleX *= activeMainPose.scale * flipSX
                            scaleY *= activeMainPose.scale * flipSY
                            translationX += activeMainPose.offsetX * canvasWidthPx * 0.5f
                            translationY += activeMainPose.offsetY * canvasHeightPx * 0.5f
                            rotationZ += activeMainPose.totalRotationDeg()
                            alpha *= activeMainPose.opacity.coerceIn(0f, 1f)
                        }
                        if (shakeTransform != null) {
                            scaleX *= shakeTransform.third
                            scaleY *= shakeTransform.third
                            translationX += shakeTransform.first * canvasWidthPx
                            translationY += shakeTransform.second * canvasHeightPx
                        }
                        if (activeTrans != null) {
                            when (activeTrans.transition.type) {
                                ClipTransitionType.FADE_BLACK, ClipTransitionType.FADE_WHITE -> {
                                    alpha = if (transP < 0.5f) (1f - transP * 2f) else ((transP - 0.5f) * 2f)
                                }
                                ClipTransitionType.DISSOLVE -> {
                                    alpha = if (transOnOutgoing) (1f - transEase * 0.65f) else (0.35f + transEase * 0.65f)
                                }
                                ClipTransitionType.SLIDE_LEFT, ClipTransitionType.PUSH_LEFT -> {
                                    if (!transOnOutgoing) translationX += (1f - transEase) * canvasWidthPx
                                    else if (activeTrans.transition.type == ClipTransitionType.PUSH_LEFT) translationX -= transEase * canvasWidthPx
                                }
                                ClipTransitionType.SLIDE_RIGHT -> {
                                    if (!transOnOutgoing) translationX -= (1f - transEase) * canvasWidthPx
                                }
                                ClipTransitionType.SLIDE_UP -> {
                                    if (!transOnOutgoing) translationY += (1f - transEase) * canvasHeightPx
                                }
                                ClipTransitionType.SLIDE_DOWN -> {
                                    if (!transOnOutgoing) translationY -= (1f - transEase) * canvasHeightPx
                                }
                                ClipTransitionType.ZOOM_IN -> {
                                    val sc = if (transP < 0.5f) 1f + (transP * 2f) * 0.5f else 0.72f + 0.28f * MotionMath.easeOutCubic((transP - 0.5f) * 2f)
                                    scaleX *= sc
                                    scaleY *= sc
                                }
                                ClipTransitionType.ZOOM_OUT -> {
                                    val sc = if (transP < 0.5f) (1f - (transP * 2f) * 0.3f).coerceAtLeast(0.25f) else 1.4f - 0.4f * MotionMath.easeOutCubic((transP - 0.5f) * 2f)
                                    scaleX *= sc
                                    scaleY *= sc
                                }
                                ClipTransitionType.SPIN -> {
                                    if (transP < 0.5f) {
                                        val t = MotionMath.easeInOutCubic(transP * 2f)
                                        rotationZ = t * 90f
                                        scaleX *= (1f + t * 0.35f)
                                        scaleY *= (1f + t * 0.35f)
                                        alpha = (1f - t).coerceIn(0f, 1f)
                                    } else {
                                        val t = MotionMath.easeOutCubic((transP - 0.5f) * 2f)
                                        rotationZ = -90f * (1f - t)
                                        scaleX *= (0.75f + t * 0.25f)
                                        scaleY *= (0.75f + t * 0.25f)
                                        alpha = t.coerceIn(0f, 1f)
                                    }
                                }
                                else -> applyExtendedTransitionLayer(
                                    activeTrans.transition.type, transP, transEase, transOnOutgoing, canvasWidthPx, canvasHeightPx
                                )
                            }
                        }
                    }
            ) {
            val activeMainCutout = activeMain?.cutout
            val activeMainRife = activeMain?.rifeFrames
            // The phone plays every clip forwards; frames a PC made for a reversed clip are looked up by source.
            val activeMainRifeLookupMs = activeMainPair?.let { (clip, start) ->
                activeMainRife?.let {
                    com.edipro.videoeditor.model.ReversePlaybackMath.rifeLookupMs(state, it, clip.speedAutomation, clip.rawTrimDurationMs, start, activeMainLocalMs, false)
                }
            } ?: activeMainLocalMs
            when {
                activeMain == null -> {
                    EmptyPreviewPlaceholder(onAddMainMediaClick = onAddMainMediaClick)
                }
                activeMainCutout != null -> {
                    val cutout = activeMainCutout
                    val cutoutLookupMs = if (activeMain.kind == MediaKind.VIDEO && cutout.isVideoSequence) {
                        val srcOff = state.mapOutputToSourceOffsetMs(
                            clipSpeed = activeMain.speedAutomation,
                            rawSourceDurationMs = activeMain.rawTrimDurationMs,
                            clipStartMs = activeMainPair.second,
                            localOutputMs = activeMainLocalMs
                        )
                        (activeMain.trimStartMs + srcOff - cutout.sourceTrimStartMs).coerceAtLeast(0L)
                    } else {
                        activeMainLocalMs
                    }
                    val cutoutPath = cutout.resolveCutoutFramePath(cutoutLookupMs)
                    val blurPath = cutout.resolveBlurredFramePath(cutoutLookupMs)

                    // Background behind the cutout person + held object
                    when (cutout.bgMode) {
                        com.edipro.videoeditor.model.CutoutBackgroundMode.TRANSPARENT -> {
                            if (state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                                CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                            }
                        }
                        com.edipro.videoeditor.model.CutoutBackgroundMode.SOLID_COLOR -> {
                            Box(modifier = Modifier.fillMaxSize().background(Color(cutout.bgColorArgb)))
                        }
                        com.edipro.videoeditor.model.CutoutBackgroundMode.BLUR -> {
                            if (!blurPath.isNullOrBlank()) {
                                SmoothFrameSequenceImage(
                                    framePath = blurPath,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    colorFilter = activeMainColorFilter,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                            }
                        }
                        com.edipro.videoeditor.model.CutoutBackgroundMode.CUSTOM_IMAGE -> {
                            if (!cutout.bgImageUriString.isNullOrBlank()) {
                                AsyncImage(
                                    model = cutout.bgImageUriString,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                            }
                        }
                    }

                    // Cutout foreground (optionally crop, chroma-keyed, 3D relit, FX, & color graded!)
                    if (!cutoutPath.isNullOrBlank()) {
                        val depthPath = activeMainRelight?.let { rl ->
                            val depthLookupMs = if (activeMain.kind == MediaKind.VIDEO && rl.isVideoSequence) {
                                val srcOff = state.mapOutputToSourceOffsetMs(
                                    clipSpeed = activeMain.speedAutomation,
                                    rawSourceDurationMs = activeMain.rawTrimDurationMs,
                                    clipStartMs = activeMainPair.second,
                                    localOutputMs = activeMainLocalMs
                                )
                                (activeMain.trimStartMs + srcOff - rl.sourceTrimStartMs).coerceAtLeast(0L)
                            } else 0L
                            rl.resolveDepthFramePath(depthLookupMs)
                        }
                        if (activeMainNeedsPixelFx) {
                            VisualFxPreviewImage(
                                sourcePath = cutoutPath,
                                chromaKey = activeMainChroma,
                                relight = activeMainRelight,
                                depthPath = depthPath,
                                videoEffect = activeMainFx,
                                crop = activeMainCrop,
                                localOutputTimeMs = activeMainLocalMs,
                                contentDescription = activeMain.displayName,
                                contentScale = mainContentScale,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (activeMainRelight != null) {
                            RelitPreviewImage(
                                sourcePath = cutoutPath,
                                sourceUriString = null,
                                depthPath = depthPath,
                                relight = activeMainRelight,
                                localOutputTimeMs = activeMainLocalMs,
                                contentDescription = activeMain.displayName,
                                contentScale = mainContentScale,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            SmoothFrameSequenceImage(
                                framePath = cutoutPath,
                                contentDescription = activeMain.displayName,
                                contentScale = mainContentScale,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                activeMainRelight != null && (activeMain.kind == MediaKind.IMAGE || (activeMainRelight.isVideoSequence && activeMainRelight.frameCount > 0)) -> {
                    val relightLookupMs = if (activeMain.kind == MediaKind.VIDEO && activeMainRelight.isVideoSequence) {
                        val srcOff = state.mapOutputToSourceOffsetMs(
                            clipSpeed = activeMain.speedAutomation,
                            rawSourceDurationMs = activeMain.rawTrimDurationMs,
                            clipStartMs = activeMainPair.second,
                            localOutputMs = activeMainLocalMs
                        )
                        (activeMain.trimStartMs + srcOff - activeMainRelight.sourceTrimStartMs).coerceAtLeast(0L)
                    } else 0L
                    val srcFramePath = activeMainUpscalePath ?: if (activeMain.kind == MediaKind.VIDEO) {
                        activeMainRife?.resolveFramePath(activeMainRifeLookupMs)
                            ?: activeMainRelight.resolveSourceFramePath(relightLookupMs)
                    } else null
                    val depthPath = activeMainRelight.resolveDepthFramePath(relightLookupMs)
                    if (activeMainChroma.isActive() && state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                        CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                    }
                    if (activeMainNeedsPixelFx) {
                        VisualFxPreviewImage(
                            sourcePath = srcFramePath,
                            sourceUriString = if (srcFramePath == null) activeMain.uriString else null,
                            chromaKey = activeMainChroma,
                            relight = activeMainRelight,
                            depthPath = depthPath,
                            videoEffect = activeMainFx,
                            crop = activeMainCrop,
                            localOutputTimeMs = activeMainLocalMs,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        RelitPreviewImage(
                            sourcePath = srcFramePath,
                            sourceUriString = if (srcFramePath == null) activeMain.uriString else null,
                            depthPath = depthPath,
                            relight = activeMainRelight,
                            localOutputTimeMs = activeMainLocalMs,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                !activeMainUpscalePath.isNullOrBlank() -> {
                    if (activeMainChroma.isActive() && state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                        CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                    }
                    if (activeMainNeedsPixelFx) {
                        VisualFxPreviewImage(
                            sourcePath = activeMainUpscalePath,
                            chromaKey = activeMainChroma,
                            videoEffect = activeMainFx,
                            crop = activeMainCrop,
                            localOutputTimeMs = activeMainLocalMs,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        SmoothFrameSequenceImage(
                            framePath = activeMainUpscalePath,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (activeMainRelight != null) {
                        InstantVideoRelightGlowOverlay(
                            relight = activeMainRelight,
                            localOutputTimeMs = activeMainLocalMs,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                activeMainRife != null -> {
                    val rifePath = activeMainRife.resolveFramePath(activeMainRifeLookupMs)
                    if (!rifePath.isNullOrBlank()) {
                        if (activeMainChroma.isActive() && state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                            CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                        }
                        if (activeMainNeedsPixelFx) {
                            VisualFxPreviewImage(
                                sourcePath = rifePath,
                                chromaKey = activeMainChroma,
                                relight = activeMainRelight,
                                videoEffect = activeMainFx,
                                crop = activeMainCrop,
                                localOutputTimeMs = activeMainLocalMs,
                                contentDescription = activeMain.displayName,
                                contentScale = mainContentScale,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (activeMainRelight != null) {
                            RelitPreviewImage(
                                sourcePath = rifePath,
                                sourceUriString = null,
                                depthPath = null,
                                relight = activeMainRelight,
                                localOutputTimeMs = activeMainLocalMs,
                                contentDescription = activeMain.displayName,
                                contentScale = mainContentScale,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            SmoothFrameSequenceImage(
                                framePath = rifePath,
                                contentDescription = activeMain.displayName,
                                contentScale = mainContentScale,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                activeMain.kind == MediaKind.VIDEO -> {
                    if (activeMainNeedsPixelFx && !state.isPlaying) {
                        val srcOff = state.mapOutputToSourceOffsetMs(
                            clipSpeed = activeMain.speedAutomation,
                            rawSourceDurationMs = activeMain.rawTrimDurationMs,
                            clipStartMs = activeMainPair.second,
                            localOutputMs = activeMainLocalMs
                        )
                        val safeMin = minOf(activeMain.trimStartMs, activeMain.trimEndMs).coerceAtLeast(0L)
                        val safeMax = maxOf(activeMain.trimStartMs, activeMain.trimEndMs).coerceAtLeast(safeMin)
                        val frameMs = (safeMin + srcOff).coerceIn(safeMin, safeMax)
                        if (activeMainChroma.isActive() && state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                            CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                        }
                        VisualFxPreviewImage(
                            sourceUriString = activeMain.uriString,
                            sourceVideoFrameMs = frameMs,
                            chromaKey = activeMainChroma,
                            relight = activeMainRelight,
                            videoEffect = activeMainFx,
                            crop = activeMainCrop,
                            localOutputTimeMs = activeMainLocalMs,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        mainUsedExoPlayer = true
                        val desiredResizeMode = if (state.canvasBackground.fitMode == MainClipFitMode.FIT) {
                            AspectRatioFrameLayout.RESIZE_MODE_FIT
                        } else {
                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        }
                        AndroidView(
                            factory = { ctx ->
                                (LayoutInflater.from(ctx).inflate(R.layout.view_edipro_player, null) as PlayerView).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    resizeMode = desiredResizeMode
                                    player = exoPlayer
                                }
                            },
                            update = { view ->
                                if (view.player != exoPlayer) view.player = exoPlayer
                                if (view.resizeMode != desiredResizeMode) view.resizeMode = desiredResizeMode
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                        if (activeMainFx.isActive()) {
                            LiveVideoFxOverlay(
                                effect = activeMainFx,
                                localTimeMs = activeMainLocalMs,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (activeMainRelight != null) {
                            InstantVideoRelightGlowOverlay(
                                relight = activeMainRelight,
                                localOutputTimeMs = activeMainLocalMs,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                activeMain.kind == MediaKind.IMAGE -> {
                    if (activeMainChroma.isActive() && state.canvasBackground.mode == CanvasBackgroundMode.BLACK) {
                        CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
                    }
                    if (activeMainNeedsPixelFx) {
                        VisualFxPreviewImage(
                            sourceUriString = activeMain.uriString,
                            chromaKey = activeMainChroma,
                            videoEffect = activeMainFx,
                            crop = activeMainCrop,
                            localOutputTimeMs = activeMainLocalMs,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        AsyncImage(
                            model = activeMain.uriString,
                            contentDescription = activeMain.displayName,
                            contentScale = mainContentScale,
                            colorFilter = activeMainColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
            }

            // Live Mask Curtain & Outline Guide over Main Clip (aligned with final aspect ratio)
            if (activeMainMask.isActive()) {
                LiveMaskPreviewOverlay(
                    mask = activeMainMask,
                    showGuide = state.activeTool == ActiveToolTab.MASK,
                    drawCurtain = true,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 1B. Transition Visual Effect Overlay (White/Black fade backdrop, Flash, Glitch RGB bands, Wipe curtains)
            if (activeTrans != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val tType = activeTrans.transition.type
                    val p = transP
                    val e = transEase
                    when (tType) {
                        ClipTransitionType.FADE_WHITE -> {
                            val whiteAlpha = (1f - kotlin.math.abs(p - 0.5f) * 2f).coerceIn(0f, 1f)
                            drawRect(color = Color.White.copy(alpha = whiteAlpha * 0.92f))
                        }
                        ClipTransitionType.FLASH -> {
                            val flashAlpha = sin(p * PI).toFloat().coerceIn(0f, 1f)
                            drawRect(color = Color.White.copy(alpha = flashAlpha * 0.92f))
                        }
                        ClipTransitionType.GLITCH_RGB -> {
                            val amp = sin(p * PI).toFloat().coerceIn(0f, 1f)
                            if (amp > 0.05f) {
                                val bandH = size.height / 5f
                                for (s in 0 until 5) {
                                    val c = if (s % 2 == 0) Color(0xFF00FFF0) else Color(0xFFFF0080)
                                    drawRect(
                                        color = c.copy(alpha = amp * 0.28f),
                                        topLeft = Offset(0f, s * bandH),
                                        size = androidx.compose.ui.geometry.Size(size.width, bandH * 0.45f)
                                    )
                                }
                            }
                        }
                        ClipTransitionType.WIPE_LEFT -> {
                            if (transOnOutgoing) {
                                val revealW = size.width * e
                                drawRect(
                                    color = Color(0xFF0A0F18).copy(alpha = 0.72f),
                                    topLeft = Offset(0f, 0f),
                                    size = androidx.compose.ui.geometry.Size(revealW, size.height)
                                )
                            } else {
                                val remainingX = size.width * e
                                drawRect(
                                    color = Color(0xFF0A0F18).copy(alpha = 0.72f),
                                    topLeft = Offset(remainingX, 0f),
                                    size = androidx.compose.ui.geometry.Size(size.width - remainingX, size.height)
                                )
                            }
                        }
                        ClipTransitionType.WIPE_CIRCLE -> {
                            val maxR = hypot(size.width * 0.5f, size.height * 0.5f)
                            val radius = (maxR * e).coerceAtLeast(1f)
                            drawCircle(
                                color = EdiColors.AccentCyan.copy(alpha = 0.55f),
                                radius = radius,
                                center = Offset(size.width * 0.5f, size.height * 0.5f),
                                style = Stroke(width = 4f)
                            )
                        }
                        else -> drawExtendedTransitionOverlay(tType, p, transOnOutgoing)
                    }
                }
            }

            // Live Color Studio vignette (and live ExoPlayer color mood preview)
            if (activeMainEnhance != null && activeMainEnhance.hasColorAdjustments()) {
                EnhanceLiveOverlay(
                    enhance = activeMainEnhance,
                    isExoPlayerSurface = mainUsedExoPlayer,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 2. Dynamic Layer Tracks (composited ABOVE main video in z-order)
            for ((track, item) in activeOverlays) {
                val isSelected = (state.selection as? SelectionTarget.OverlayItemTarget)
                    ?.let { it.trackId == track.id && it.itemId == item.id } == true
                val itemLocalMs = (state.playheadMs - item.startMs).coerceAtLeast(0L)
                if (item.type == OverlayType.PARTICLES) {
                    // Full-canvas particle layer without touch input (its handle is drawn above every layer).
                    key(item.id) {
                        ParticleLayerPreview(
                            state = state,
                            item = item,
                            itemLocalMs = itemLocalMs,
                            canvasWidthPx = canvasWidthPx,
                            canvasHeightPx = canvasHeightPx,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    continue
                }
                val itemEffDurMs = state.effectiveDurationMs(item)
                val itemSrcOff = if (item.type == OverlayType.VIDEO) {
                    state.mapOutputToSourceOffsetMs(
                        clipSpeed = item.speedAutomation,
                        rawSourceDurationMs = item.rawTrimDurationMs,
                        clipStartMs = item.startMs,
                        localOutputMs = itemLocalMs
                    )
                } else {
                    itemLocalMs
                }
                val itemCutout = item.cutout
                val itemCutoutLookupMs = if (item.type == OverlayType.VIDEO && itemCutout?.isVideoSequence == true) {
                    (item.trimStartMs + itemSrcOff - itemCutout.sourceTrimStartMs).coerceAtLeast(0L)
                } else {
                    itemLocalMs
                }
                val itemRelight = item.relight
                val itemRelightLookupMs = if (item.type == OverlayType.VIDEO && itemRelight?.isVideoSequence == true) {
                    (item.trimStartMs + itemSrcOff - itemRelight.sourceTrimStartMs).coerceAtLeast(0L)
                } else {
                    0L
                }
                val itemEnhance = item.enhance
                val itemEnhanceLookupMs = if (item.type == OverlayType.VIDEO && itemEnhance?.isVideoSequence == true) {
                    (item.trimStartMs + itemSrcOff - itemEnhance.sourceTrimStartMs).coerceAtLeast(0L)
                } else {
                    0L
                }
                val itemRifeLookupMs = item.rifeFrames?.let {
                    com.edipro.videoeditor.model.ReversePlaybackMath.rifeLookupMs(state, it, item.speedAutomation, item.rawTrimDurationMs, item.startMs, itemLocalMs, false)
                } ?: itemLocalMs
                val itemVideoFrameMs = if (item.type == OverlayType.VIDEO) {
                    val safeMin = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
                    val safeMax = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeMin)
                    (safeMin + itemSrcOff).coerceIn(safeMin, safeMax)
                } else null

                OverlayCanvasItem(
                    track = track,
                    item = item,
                    itemLocalMs = itemLocalMs,
                    itemEffectiveDurationMs = itemEffDurMs,
                    itemCutoutLookupMs = itemCutoutLookupMs,
                    itemRelightLookupMs = itemRelightLookupMs,
                    itemEnhanceLookupMs = itemEnhanceLookupMs,
                    itemRifeLookupMs = itemRifeLookupMs,
                    itemVideoFrameMs = itemVideoFrameMs,
                    compareOriginalEnhance = compareOriginalEnhance,
                    isSelected = isSelected,
                    canvasWidthPx = canvasWidthPx,
                    canvasHeightPx = canvasHeightPx,
                    onSelect = { onSelectOverlay(track.id, item.id) },
                    onTransform = { dx, dy, zoom, rot ->
                        onTransformOverlay(track.id, item.id, dx, dy, zoom, rot)
                    },
                    onDelete = { onDeleteOverlay(track.id, item.id) }
                )
            }

            // Drag handle of the selected particle emitter (while paused), above every layer so it stays reachable.
            val selectedEmitter = activeOverlays.firstOrNull { (track, item) ->
                item.type == OverlayType.PARTICLES &&
                    (state.selection as? SelectionTarget.OverlayItemTarget)
                        ?.let { it.trackId == track.id && it.itemId == item.id } == true
            }
            if (selectedEmitter != null && !state.isPlaying) {
                val (emitterTrack, emitterItem) = selectedEmitter
                key(emitterItem.id) {
                    ParticleEmitterHandle(
                        state = state,
                        item = emitterItem,
                        itemLocalMs = (state.playheadMs - emitterItem.startMs).coerceAtLeast(0L),
                        canvasWidthPx = canvasWidthPx,
                        canvasHeightPx = canvasHeightPx,
                        onSelect = { onSelectOverlay(emitterTrack.id, emitterItem.id) },
                        onDragStart = { onParticleEmitterDragStart(emitterTrack.id, emitterItem.id) },
                        onDrag = { dx, dy -> onTransformOverlay(emitterTrack.id, emitterItem.id, dx, dy, 1f, 0f) }
                    )
                }
            }

            // 3. Interactive Draggable 3D Light Bulb Handles (CapCut Relight on-canvas controls!)
            if (state.activeTool == ActiveToolTab.RELIGHT && showRelightHandles) {
                val selOverlayPair = (state.selection as? SelectionTarget.OverlayItemTarget)
                    ?.let { state.selectedOverlayItem() }
                val handleTargetRelight: Pair<RelightData, Long>? = when {
                    selOverlayPair?.second?.relight?.enabled == true -> {
                        val ov = selOverlayPair.second
                        ov.relight!! to (state.playheadMs - ov.startMs).coerceAtLeast(0L)
                    }
                    activeMainRelight != null -> activeMainRelight to activeMainLocalMs
                    else -> null
                }
                if (handleTargetRelight != null) {
                    RelightHandlesCanvasOverlay(
                        relight = handleTargetRelight.first,
                        localOutputTimeMs = handleTargetRelight.second,
                        selectedLightId = selectedRelightLightId,
                        canvasWidthPx = canvasWidthPx,
                        canvasHeightPx = canvasHeightPx,
                        onSelectLight = onSelectRelightLight,
                        onMoveLight = onMoveRelightHandle,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckerboardBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cell = 14.dp.toPx()
        val cols = (size.width / cell).toInt() + 1
        val rows = (size.height / cell).toInt() + 1
        val dark = Color(0xFF1A1B22)
        val light = Color(0xFF282A34)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                drawRect(
                    color = if ((r + c) % 2 == 0) dark else light,
                    topLeft = Offset(c * cell, r * cell),
                    size = androidx.compose.ui.geometry.Size(cell, cell)
                )
            }
        }
    }
}

@Composable
private fun EmptyPreviewPlaceholder(onAddMainMediaClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onAddMainMediaClick)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(EdiColors.AccentCyan.copy(alpha = 0.16f))
                .border(1.5.dp, EdiColors.AccentCyan, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = "Adicionar mídia",
                tint = EdiColors.AccentCyan,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Adicionar vídeo ou foto",
            color = EdiColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Toque aqui ou no + da faixa principal",
            color = EdiColors.TextSecondary,
            fontSize = 11.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun OverlayCanvasItem(
    track: OverlayTrack,
    item: OverlayItem,
    itemLocalMs: Long,
    itemEffectiveDurationMs: Long,
    itemCutoutLookupMs: Long,
    itemRelightLookupMs: Long,
    itemEnhanceLookupMs: Long,
    itemRifeLookupMs: Long,
    itemVideoFrameMs: Long?,
    compareOriginalEnhance: Boolean,
    isSelected: Boolean,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    onSelect: () -> Unit,
    onTransform: (dx: Float, dy: Float, zoom: Float, rot: Float) -> Unit,
    onDelete: () -> Unit = {}
) {
    val anim = MotionMath.evaluateOverlayAnimation(item.animation, itemLocalMs, itemEffectiveDurationMs)
    val pose = item.evaluateTransformAt(itemLocalMs)
    val transX = (pose.offsetX + anim.offsetXDelta) * (canvasWidthPx * 0.5f)
    val transY = (pose.offsetY + anim.offsetYDelta) * (canvasHeightPx * 0.5f)
    val effScale = (pose.scale * anim.scaleMul).coerceIn(0.02f, 6f)
    val effAlpha = (pose.opacity * anim.alphaMul).coerceIn(0f, 1f)
    val flipSX = if (pose.flipHorizontal) -1f else 1f
    val flipSY = if (pose.flipVertical) -1f else 1f
    val blendPaint = remember(item.blendMode) {
        if (item.blendMode != BlendModeType.NORMAL) {
            Paint().apply { blendMode = toComposeBlendMode(item.blendMode) }
        } else null
    }
    // "Arco-íris" on photo/video layers: hue rotation on a layer (text gets rainbow colours instead).
    val huePaint = if (anim.hueShiftDeg != 0f && item.type != OverlayType.TEXT) {
        Paint().apply {
            colorFilter = ColorFilter.colorMatrix(ColorMatrix(OverlayFxPixels.hueRotationColorMatrix(anim.hueShiftDeg)))
        }
    } else null
    val revealFraction = anim.revealFraction.coerceIn(0f, 1f)
    // Which local edge "Revelar →" starts from so it reads left → right on screen, like the export. The
    // export bakes flips and quarter turns into photo/video pixels before drawing, but here they come from
    // graphicsLayer, so undo them: local direction = flip · rotate(-quarterTurns) · (1, 0).
    // Text is mirrored and rotated as a whole in both exports too, so it always reveals along its own +x
    // (a mirrored title uncovers from the screen right, exactly as exported).
    val revealDir = if (item.type == OverlayType.TEXT) 0 else (((pose.rotateQuarterTurns % 4) + 4) % 4)
    val revealAlongX = revealDir % 2 == 0
    val revealPositive = if (item.type == OverlayType.TEXT) true else when (revealDir) {
        0 -> flipSX > 0f      // local +x
        1 -> flipSY < 0f      // local -y (flipped: +y)
        2 -> flipSX < 0f      // local -x (flipped: +x)
        else -> flipSY > 0f   // local +y
    }
    // Hue, reveal and blur apply to the layer content only, not to the selection frame or the delete button.
    val contentFxModifier = Modifier
        .then(
            if (huePaint != null) {
                Modifier.drawWithContent {
                    drawContext.canvas.saveLayer(Rect(Offset.Zero, size), huePaint)
                    drawContent()
                    drawContext.canvas.restore()
                }
            } else Modifier
        )
        .then(
            if (revealFraction < 0.999f) {
                Modifier.drawWithContent {
                    val w = size.width
                    val h = size.height
                    val f = revealFraction
                    when {
                        revealAlongX && revealPositive -> clipRect(right = w * f) { this@drawWithContent.drawContent() }
                        revealAlongX -> clipRect(left = w * (1f - f)) { this@drawWithContent.drawContent() }
                        revealPositive -> clipRect(bottom = h * f) { this@drawWithContent.drawContent() }
                        else -> clipRect(top = h * (1f - f)) { this@drawWithContent.drawContent() }
                    }
                }
            } else Modifier
        )
        .then(
            // "Desfoque" in/out (Android 12+; older devices simply skip the blur).
            if (anim.blurAmount > 0.01f) {
                Modifier.blur((anim.blurAmount * 10f).dp, BlurredEdgeTreatment.Unbounded)
            } else Modifier
        )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .wrapContentSize(Alignment.Center)
            .graphicsLayer(
                translationX = transX,
                translationY = transY,
                scaleX = effScale * flipSX * anim.scaleXMul,
                scaleY = effScale * flipSY * anim.scaleYMul,
                rotationZ = pose.totalRotationDeg() + anim.rotationDeltaDeg
            )
            .then(
                if (blendPaint != null) {
                    Modifier.drawWithContent {
                        drawContext.canvas.saveLayer(Rect(Offset.Zero, size), blendPaint)
                        drawContent()
                        drawContext.canvas.restore()
                    }
                } else Modifier
            )
            .alpha(effAlpha)
            .pointerInput(track.id, item.id) {
                detectTransformGestures { _, pan, zoom, rotation ->
                    onSelect()
                    val normDx = (pan.x / (canvasWidthPx * 0.5f))
                    val normDy = (pan.y / (canvasHeightPx * 0.5f))
                    onTransform(normDx, normDy, zoom, rotation)
                }
            }
            .clickable(onClick = onSelect)
            .then(
                if (isSelected) {
                    Modifier.border(1.5.dp, EdiColors.AccentCyan, RoundedCornerShape(6.dp))
                } else {
                    Modifier
                }
            )
            .padding(4.dp)
    ) {
        val cutoutPath = item.cutout?.resolveCutoutFramePath(itemCutoutLookupMs)
        val activeRelight = item.relight?.takeIf { it.enabled }
        val activeEnhance = if (!compareOriginalEnhance) item.enhance?.takeIf { it.enabled } else null
        val itemColorFilter = buildComposeColorFilter(activeEnhance)
        val upscalePath = activeEnhance?.resolveUpscaledFramePath(itemEnhanceLookupMs)
        val hasPhase2PixelFx = item.chromaKey.isActive() || item.videoEffect.isActive() || item.mask.isActive() || pose.crop.isCropped()

        Box(modifier = contentFxModifier) {
        when (item.type) {
            OverlayType.TEXT -> {
                val rawStyle = item.textStyle ?: TextStyleConfig()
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
                StyledOverlayText(style = effStyle)
            }
            OverlayType.IMAGE -> {
                val chosenPath = cutoutPath ?: upscalePath
                if (hasPhase2PixelFx) {
                    VisualFxPreviewImage(
                        sourcePath = chosenPath,
                        sourceUriString = if (chosenPath.isNullOrBlank()) item.uriString else null,
                        chromaKey = item.chromaKey,
                        relight = activeRelight,
                        depthPath = activeRelight?.resolveDepthFramePath(0L),
                        videoEffect = item.videoEffect,
                        mask = item.mask,
                        crop = pose.crop,
                        localOutputTimeMs = itemLocalMs,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Fit,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(148.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                } else if (activeRelight != null) {
                    RelitPreviewImage(
                        sourcePath = chosenPath,
                        sourceUriString = if (chosenPath.isNullOrBlank()) item.uriString else null,
                        depthPath = activeRelight.resolveDepthFramePath(0L),
                        relight = activeRelight,
                        localOutputTimeMs = itemLocalMs,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Fit,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(148.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                } else {
                    val model: Any? = if (!chosenPath.isNullOrBlank()) java.io.File(chosenPath) else item.uriString
                    AsyncImage(
                        model = model,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Fit,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(148.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                }
            }
            OverlayType.VIDEO -> {
                val rifePath = item.rifeFrames?.resolveFramePath(itemRifeLookupMs)
                val relightSrcPath = activeRelight?.resolveSourceFramePath(itemRelightLookupMs)
                val relightDepthPath = activeRelight?.resolveDepthFramePath(itemRelightLookupMs)
                val directSeqPath = cutoutPath ?: upscalePath ?: rifePath ?: relightSrcPath
                if (hasPhase2PixelFx) {
                    VisualFxPreviewImage(
                        sourcePath = directSeqPath,
                        sourceUriString = if (directSeqPath.isNullOrBlank()) item.uriString else null,
                        sourceVideoFrameMs = if (directSeqPath.isNullOrBlank()) itemVideoFrameMs else null,
                        chromaKey = item.chromaKey,
                        relight = activeRelight,
                        depthPath = relightDepthPath,
                        videoEffect = item.videoEffect,
                        mask = item.mask,
                        crop = pose.crop,
                        localOutputTimeMs = itemLocalMs,
                        contentDescription = item.displayName,
                        contentScale = if (!cutoutPath.isNullOrBlank()) ContentScale.Fit else ContentScale.Crop,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(width = if (!cutoutPath.isNullOrBlank()) 148.dp else 128.dp, height = if (!cutoutPath.isNullOrBlank()) 180.dp else 160.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                } else if (!cutoutPath.isNullOrBlank()) {
                    if (activeRelight != null) {
                        RelitPreviewImage(
                            sourcePath = cutoutPath,
                            sourceUriString = null,
                            depthPath = relightDepthPath,
                            relight = activeRelight,
                            localOutputTimeMs = itemLocalMs,
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Fit,
                            colorFilter = itemColorFilter,
                            modifier = Modifier.size(width = 148.dp, height = 180.dp)
                        )
                    } else {
                        SmoothFrameSequenceImage(
                            framePath = cutoutPath,
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Fit,
                            colorFilter = itemColorFilter,
                            modifier = Modifier.size(width = 148.dp, height = 180.dp)
                        )
                    }
                } else if (activeRelight != null && (!upscalePath.isNullOrBlank() || !relightSrcPath.isNullOrBlank() || !rifePath.isNullOrBlank())) {
                    RelitPreviewImage(
                        sourcePath = upscalePath ?: rifePath ?: relightSrcPath,
                        sourceUriString = null,
                        depthPath = relightDepthPath,
                        relight = activeRelight,
                        localOutputTimeMs = itemLocalMs,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(width = 128.dp, height = 160.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                } else if (!upscalePath.isNullOrBlank()) {
                    SmoothFrameSequenceImage(
                        framePath = upscalePath,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(width = 128.dp, height = 160.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                } else if (!rifePath.isNullOrBlank()) {
                    SmoothFrameSequenceImage(
                        framePath = rifePath,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        colorFilter = itemColorFilter,
                        modifier = Modifier
                            .size(width = 128.dp, height = 160.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(width = 128.dp, height = 160.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1E222D))
                            .border(1.dp, EdiColors.AccentBlue.copy(alpha = 0.7f), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = item.uriString,
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Crop,
                            colorFilter = itemColorFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.65f))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Videocam,
                                contentDescription = null,
                                tint = EdiColors.AccentBlue,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }
            // Particle emitters have no media content to place in this box.
            OverlayType.PARTICLES -> Unit
        }
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(EdiColors.AccentRed)
                    .border(1.dp, Color.White, CircleShape)
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Excluir camada",
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

@Composable
private fun StyledOverlayText(style: TextStyleConfig) {
    val context = LocalContext.current
    val fontFamily = FontCatalog.getFontFamily(context, style.fontId)
    val textAlign = when (style.alignment) {
        TextAlignOption.LEFT -> TextAlign.Start
        TextAlignOption.CENTER -> TextAlign.Center
        TextAlignOption.RIGHT -> TextAlign.End
    }
    val bgColor = Color(style.backgroundColorArgb)
    val fillColor = Color(style.textColorArgb)
    val strokeColor = Color(style.strokeColorArgb)
    val glowColor = Color(style.glowColorArgb)
    val fontWeight = if (style.isBold) FontWeight.Bold else FontWeight.Normal
    val fontStyle = if (style.isItalic) FontStyle.Italic else FontStyle.Normal

    val baseTextStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = (style.fontSizeSp * 0.72f).sp,
        fontWeight = fontWeight,
        fontStyle = fontStyle,
        letterSpacing = style.letterSpacingSp.sp,
        textAlign = textAlign
    )

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        // Crisp 8-direction outline approximation for live Compose preview
        if (style.strokeWidthDp > 0.2f && strokeColor.alpha > 0.05f) {
            val d = (style.strokeWidthDp * 0.55f).coerceAtMost(3.5f)
            val offsets = listOf(
                Offset(-d, 0f), Offset(d, 0f), Offset(0f, -d), Offset(0f, d),
                Offset(-d, -d), Offset(d, -d), Offset(-d, d), Offset(d, d)
            )
            offsets.forEach { off ->
                Text(
                    text = style.text.ifEmpty { " " },
                    style = baseTextStyle.copy(color = strokeColor),
                    modifier = Modifier.graphicsLayer(translationX = off.x, translationY = off.y)
                )
            }
        }
        Text(
            text = style.text.ifEmpty { " " },
            style = baseTextStyle.copy(
                color = fillColor,
                shadow = if (glowColor.alpha > 0.01f) {
                    Shadow(color = glowColor, offset = Offset.Zero, blurRadius = 16f)
                } else if (style.shadowEnabled) {
                    Shadow(color = Color.Black.copy(alpha = 0.75f), offset = Offset(2f, 2f), blurRadius = 4f)
                } else null
            )
        )
    }
}
