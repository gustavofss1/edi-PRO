package com.edipro.videoeditor.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.util.LruCache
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
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.edipro.videoeditor.ai.EnhanceImageMath
import com.edipro.videoeditor.ai.Relight3DEngine
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.ActiveToolTab
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.ui.theme.EdiColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private val previewFrameCache = object : LruCache<String, ImageBitmap>(20) {}
private val relightSourceBitmapCache = object : LruCache<String, Bitmap>(10) {}
private val relightLitFrameCache = object : LruCache<String, ImageBitmap>(18) {}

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
    onClearSelection: () -> Unit,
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
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(aspectFloat, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF0E0E12))
                .border(0.5.dp, EdiColors.BorderSubtle, RoundedCornerShape(4.dp))
        ) {
            val canvasWidthPx = with(LocalDensity.current) { maxWidth.toPx() }.coerceAtLeast(1f)
            val canvasHeightPx = with(LocalDensity.current) { maxHeight.toPx() }.coerceAtLeast(1f)

            // 1. Main Track layer (bottom z-order) with optional live AI Auto-Reframe virtual gimbal
            val activeMainRelight = activeMain?.relight?.takeIf { it.enabled }
            val activeMainEnhance = if (!compareOriginalEnhance) activeMain?.enhance?.takeIf { it.enabled } else null
            val activeMainReframe = activeMain?.reframe?.takeIf { it.isMeaningful() }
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
                        if (reframeTransform != null) {
                            scaleX = reframeTransform.first
                            scaleY = reframeTransform.first
                            translationX = reframeTransform.second
                            translationY = reframeTransform.third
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
                                else -> Unit
                            }
                        }
                    }
            ) {
            val activeMainCutout = activeMain?.cutout
            val activeMainRife = activeMain?.rifeFrames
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
                            CheckerboardBackdrop(modifier = Modifier.fillMaxSize())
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

                    // Cutout foreground (optionally relit in 3D & color graded!) — flicker-free!
                    if (!cutoutPath.isNullOrBlank()) {
                        if (activeMainRelight != null) {
                            val depthLookupMs = if (activeMain.kind == MediaKind.VIDEO && activeMainRelight.isVideoSequence) {
                                val srcOff = state.mapOutputToSourceOffsetMs(
                                    clipSpeed = activeMain.speedAutomation,
                                    rawSourceDurationMs = activeMain.rawTrimDurationMs,
                                    clipStartMs = activeMainPair.second,
                                    localOutputMs = activeMainLocalMs
                                )
                                (activeMain.trimStartMs + srcOff - activeMainRelight.sourceTrimStartMs).coerceAtLeast(0L)
                            } else 0L
                            RelitPreviewImage(
                                sourcePath = cutoutPath,
                                sourceUriString = null,
                                depthPath = activeMainRelight.resolveDepthFramePath(depthLookupMs),
                                relight = activeMainRelight,
                                localOutputTimeMs = activeMainLocalMs,
                                contentDescription = activeMain.displayName,
                                contentScale = ContentScale.Crop,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            SmoothFrameSequenceImage(
                                framePath = cutoutPath,
                                contentDescription = activeMain.displayName,
                                contentScale = ContentScale.Crop,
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
                        activeMainRife?.resolveFramePath(activeMainLocalMs)
                            ?: activeMainRelight.resolveSourceFramePath(relightLookupMs)
                    } else null
                    val depthPath = activeMainRelight.resolveDepthFramePath(relightLookupMs)
                    RelitPreviewImage(
                        sourcePath = srcFramePath,
                        sourceUriString = if (srcFramePath == null) activeMain.uriString else null,
                        depthPath = depthPath,
                        relight = activeMainRelight,
                        localOutputTimeMs = activeMainLocalMs,
                        contentDescription = activeMain.displayName,
                        contentScale = ContentScale.Crop,
                        colorFilter = activeMainColorFilter,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                !activeMainUpscalePath.isNullOrBlank() -> {
                    SmoothFrameSequenceImage(
                        framePath = activeMainUpscalePath,
                        contentDescription = activeMain.displayName,
                        contentScale = ContentScale.Crop,
                        colorFilter = activeMainColorFilter,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (activeMainRelight != null) {
                        InstantVideoRelightGlowOverlay(
                            relight = activeMainRelight,
                            localOutputTimeMs = activeMainLocalMs,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                activeMainRife != null -> {
                    val rifePath = activeMainRife.resolveFramePath(activeMainLocalMs)
                    if (!rifePath.isNullOrBlank()) {
                        if (activeMainRelight != null) {
                            RelitPreviewImage(
                                sourcePath = rifePath,
                                sourceUriString = null,
                                depthPath = null,
                                relight = activeMainRelight,
                                localOutputTimeMs = activeMainLocalMs,
                                contentDescription = activeMain.displayName,
                                contentScale = ContentScale.Crop,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            SmoothFrameSequenceImage(
                                framePath = rifePath,
                                contentDescription = activeMain.displayName,
                                contentScale = ContentScale.Crop,
                                colorFilter = activeMainColorFilter,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                activeMain.kind == MediaKind.VIDEO -> {
                    mainUsedExoPlayer = true
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                player = exoPlayer
                            }
                        },
                        update = { view ->
                            if (view.player != exoPlayer) view.player = exoPlayer
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (activeMainRelight != null) {
                        InstantVideoRelightGlowOverlay(
                            relight = activeMainRelight,
                            localOutputTimeMs = activeMainLocalMs,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                activeMain.kind == MediaKind.IMAGE -> {
                    AsyncImage(
                        model = activeMain.uriString,
                        contentDescription = activeMain.displayName,
                        contentScale = ContentScale.Crop,
                        colorFilter = activeMainColorFilter,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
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
                        else -> Unit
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

                OverlayCanvasItem(
                    track = track,
                    item = item,
                    itemLocalMs = itemLocalMs,
                    itemEffectiveDurationMs = itemEffDurMs,
                    itemCutoutLookupMs = itemCutoutLookupMs,
                    itemRelightLookupMs = itemRelightLookupMs,
                    itemEnhanceLookupMs = itemEnhanceLookupMs,
                    compareOriginalEnhance = compareOriginalEnhance,
                    isSelected = isSelected,
                    canvasWidthPx = canvasWidthPx,
                    canvasHeightPx = canvasHeightPx,
                    onSelect = { onSelectOverlay(track.id, item.id) },
                    onTransform = { dx, dy, zoom, rot ->
                        onTransformOverlay(track.id, item.id, dx, dy, zoom, rot)
                    }
                )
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
    compareOriginalEnhance: Boolean,
    isSelected: Boolean,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    onSelect: () -> Unit,
    onTransform: (dx: Float, dy: Float, zoom: Float, rot: Float) -> Unit
) {
    val anim = MotionMath.evaluateOverlayAnimation(item.animation, itemLocalMs, itemEffectiveDurationMs)
    val transX = (item.offsetX + anim.offsetXDelta) * (canvasWidthPx * 0.5f)
    val transY = (item.offsetY + anim.offsetYDelta) * (canvasHeightPx * 0.5f)
    val effScale = (item.scale * anim.scaleMul).coerceIn(0.02f, 6f)
    val effAlpha = (item.opacity * anim.alphaMul).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .wrapContentSize(Alignment.Center)
            .graphicsLayer(
                translationX = transX,
                translationY = transY,
                scaleX = effScale,
                scaleY = effScale,
                rotationZ = item.rotationDeg + anim.rotationDeltaDeg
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

        when (item.type) {
            OverlayType.TEXT -> {
                val rawStyle = item.textStyle ?: TextStyleConfig()
                val effStyle = rawStyle.copy(
                    text = MotionMath.applyTypewriterText(rawStyle.text, anim.textVisibleRatio)
                )
                StyledOverlayText(style = effStyle)
            }
            OverlayType.IMAGE -> {
                val chosenPath = cutoutPath ?: upscalePath
                if (activeRelight != null) {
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
                val rifePath = item.rifeFrames?.resolveFramePath(itemLocalMs)
                val relightSrcPath = activeRelight?.resolveSourceFramePath(itemRelightLookupMs)
                val relightDepthPath = activeRelight?.resolveDepthFramePath(itemRelightLookupMs)
                if (!cutoutPath.isNullOrBlank()) {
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
                shadow = if (style.shadowEnabled) {
                    Shadow(color = Color.Black.copy(alpha = 0.75f), offset = Offset(2f, 2f), blurRadius = 4f)
                } else null
            )
        )
    }
}
