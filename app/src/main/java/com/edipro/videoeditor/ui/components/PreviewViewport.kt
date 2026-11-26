package com.edipro.videoeditor.ui.components

import android.graphics.Typeface
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.edipro.videoeditor.fonts.FontCatalog
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.ui.theme.EdiColors

@OptIn(UnstableApi::class)
@Composable
fun PreviewViewport(
    state: ProjectState,
    exoPlayer: ExoPlayer,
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

            // 1. Main Track layer (bottom z-order)
            when {
                activeMain == null -> {
                    EmptyPreviewPlaceholder(onAddMainMediaClick = onAddMainMediaClick)
                }
                activeMain.cutout != null -> {
                    val cutout = activeMain.cutout
                    val cutoutPath = cutout.resolveCutoutFramePath(activeMainLocalMs)
                    val blurPath = cutout.resolveBlurredFramePath(activeMainLocalMs)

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
                                AsyncImage(
                                    model = java.io.File(blurPath),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Box(modifier = Modifier.fillMaxSize().background(Color(0xFF14161D)))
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

                    // Cutout foreground (person + held object)
                    if (!cutoutPath.isNullOrBlank()) {
                        AsyncImage(
                            model = java.io.File(cutoutPath),
                            contentDescription = activeMain.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                activeMain.rifeFrames != null -> {
                    val rifePath = activeMain.rifeFrames.resolveFramePath(activeMainLocalMs)
                    if (!rifePath.isNullOrBlank()) {
                        AsyncImage(
                            model = java.io.File(rifePath),
                            contentDescription = activeMain.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                activeMain.kind == MediaKind.VIDEO -> {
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
                }
                activeMain.kind == MediaKind.IMAGE -> {
                    AsyncImage(
                        model = activeMain.uriString,
                        contentDescription = activeMain.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // 2. Dynamic Layer Tracks (composited ABOVE main video in z-order)
            for ((track, item) in activeOverlays) {
                val isSelected = (state.selection as? SelectionTarget.OverlayItemTarget)
                    ?.let { it.trackId == track.id && it.itemId == item.id } == true
                val itemLocalMs = (state.playheadMs - item.startMs).coerceAtLeast(0L)

                OverlayCanvasItem(
                    track = track,
                    item = item,
                    itemLocalMs = itemLocalMs,
                    isSelected = isSelected,
                    canvasWidthPx = canvasWidthPx,
                    canvasHeightPx = canvasHeightPx,
                    onSelect = { onSelectOverlay(track.id, item.id) },
                    onTransform = { dx, dy, zoom, rot ->
                        onTransformOverlay(track.id, item.id, dx, dy, zoom, rot)
                    }
                )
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
    isSelected: Boolean,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    onSelect: () -> Unit,
    onTransform: (dx: Float, dy: Float, zoom: Float, rot: Float) -> Unit
) {
    val transX = item.offsetX * (canvasWidthPx * 0.5f)
    val transY = item.offsetY * (canvasHeightPx * 0.5f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .wrapContentSize(Alignment.Center)
            .graphicsLayer(
                translationX = transX,
                translationY = transY,
                scaleX = item.scale,
                scaleY = item.scale,
                rotationZ = item.rotationDeg
            )
            .alpha(item.opacity)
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
        val cutoutPath = item.cutout?.resolveCutoutFramePath(itemLocalMs)
        when (item.type) {
            OverlayType.TEXT -> {
                StyledOverlayText(style = item.textStyle ?: TextStyleConfig())
            }
            OverlayType.IMAGE -> {
                val model: Any? = if (!cutoutPath.isNullOrBlank()) java.io.File(cutoutPath) else item.uriString
                AsyncImage(
                    model = model,
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(6.dp))
                )
            }
            OverlayType.VIDEO -> {
                if (!cutoutPath.isNullOrBlank()) {
                    // Transparent AI cutout floating cleanly over the main video!
                    AsyncImage(
                        model = java.io.File(cutoutPath),
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(width = 148.dp, height = 180.dp)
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
