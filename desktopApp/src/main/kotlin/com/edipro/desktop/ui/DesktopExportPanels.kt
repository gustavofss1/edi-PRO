package com.edipro.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.media.DesktopVideoExportEngine
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.model.AudioExportFormat
import com.edipro.videoeditor.model.ExportFormat
import com.edipro.videoeditor.model.ExportOptionsMath
import com.edipro.videoeditor.model.ExportRangeMode
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.ExportOptionsUiState
import com.edipro.videoeditor.model.ExportTimeRange
import com.edipro.videoeditor.model.ExportUiState
import com.edipro.videoeditor.model.ProjectState

/**
 * Export dialog: MP4 / GIF / audio only, frame rate, range (whole project, selected clip or
 * in/out marks) and a PNG still of the current frame. The file chooser opens after "Exportar".
 */
@Composable
fun DesktopExportOptionsDialog(controller: DesktopEditorController) {
    val opts by controller.exportOptions.collectAsState()
    if (!opts.isDialogOpen) return
    val state by controller.projectState.collectAsState()
    val engine = remember { DesktopVideoExportEngine() }
    val range = controller.resolveExportRange(state, opts)

    AlertDialog(
        onDismissRequest = { controller.closeExportOptions() },
        containerColor = ZorinColors.BgPanel,
        title = { Text("Exportar", color = ZorinColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            // Options scroll on short windows; the summary line below them always stays visible.
            Column(modifier = Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ExportOptionSections(controller, state, opts, range)
                }
                if (range != null) ExportSummaryRow(engine, state, opts, range)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { controller.saveCurrentFrameAsPng() }) {
                    Icon(Icons.Default.PhotoCamera, null, tint = ZorinColors.TextSecondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Salvar quadro (PNG)", color = ZorinColors.TextPrimary, fontSize = 12.sp)
                }
                TextButton(onClick = { controller.closeExportOptions() }) {
                    Text("Cancelar", color = ZorinColors.TextSecondary)
                }
                Button(
                    onClick = { controller.confirmExportOptions() },
                    enabled = range != null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ZorinColors.Signal,
                        disabledContainerColor = ZorinColors.BgElevated
                    )
                ) {
                    Text(
                        "Exportar",
                        color = if (range != null) ZorinColors.OnSignal else ZorinColors.TextMuted,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    )
}

@Composable
private fun ExportOptionSections(
    controller: DesktopEditorController,
    state: ProjectState,
    opts: ExportOptionsUiState,
    range: ExportTimeRange?
) {
    val total = state.totalDurationMs()
    StudioSectionCard("Formato") {
        ChipFlow {
            ExportFormat.entries.forEach { f ->
                StudioChip(label = f.label, selected = opts.format == f, onClick = { controller.setExportFormat(f) })
            }
        }
        Hint(
            when (opts.format) {
                ExportFormat.MP4 -> "H.264 com áudio AAC, pronto para redes sociais e celulares."
                ExportFormat.GIF -> "Animação sem som com paleta de 256 cores calculada para o seu vídeo. Limite de 15 segundos."
                ExportFormat.AUDIO -> "Só a mixagem final em 48 kHz estéreo, com volumes, efeitos de voz e faixas separadas."
            }
        )
    }

    when (opts.format) {
        ExportFormat.MP4 -> StudioSectionCard("Vídeo") {
            CapsLabel("Resolução", color = ZorinColors.TextMuted)
            ChipFlow {
                ExportResolution.entries.forEach { r ->
                    StudioChip(label = r.label, selected = state.exportResolution == r, onClick = { controller.setExportResolution(r) })
                }
            }
            CapsLabel("Taxa de quadros", color = ZorinColors.TextMuted)
            val autoFps = ExportOptionsMath.autoExportFps(state)
            ChipFlow {
                StudioChip(
                    label = "Automático ($autoFps)",
                    selected = state.exportFps == 0,
                    onClick = { controller.setExportFps(0) }
                )
                ExportOptionsMath.FPS_CHOICES.forEach { fps ->
                    StudioChip(label = "$fps fps", selected = state.exportFps == fps, onClick = { controller.setExportFps(fps) })
                }
            }
            Hint(fpsHint(state.exportFps))
        }
        ExportFormat.GIF -> StudioSectionCard("GIF animado") {
            CapsLabel("Largura", color = ZorinColors.TextMuted)
            ChipFlow {
                ExportOptionsMath.GIF_WIDTH_CHOICES.forEach { w ->
                    StudioChip(label = "$w px", selected = opts.gifWidthPx == w, onClick = { controller.setGifExportWidth(w) })
                }
            }
            CapsLabel("Quadros por segundo", color = ZorinColors.TextMuted)
            ChipFlow {
                ExportOptionsMath.GIF_FPS_CHOICES.forEach { fps ->
                    StudioChip(label = "$fps fps", selected = opts.gifFps == fps, onClick = { controller.setGifExportFps(fps) })
                }
            }
            Hint("Menos quadros e largura menor deixam o arquivo mais leve para mensagens.")
        }
        ExportFormat.AUDIO -> StudioSectionCard("Áudio") {
            ChipFlow {
                AudioExportFormat.entries.forEach { f ->
                    StudioChip(
                        label = "${f.label} · ${f.detail}",
                        selected = opts.audioFormat == f,
                        onClick = { controller.setAudioExportFormat(f) }
                    )
                }
            }
            Hint(
                if (opts.audioFormat == AudioExportFormat.MP3) "MP3 toca em qualquer lugar e ocupa pouco espaço."
                else "WAV guarda o som sem compressão, ideal para continuar editando em outro programa."
            )
        }
    }

    StudioSectionCard("Trecho") {
        ChipFlow {
            ExportRangeMode.entries.forEach { m ->
                StudioChip(label = m.label, selected = opts.rangeMode == m, onClick = { controller.setExportRangeMode(m) })
            }
        }
        val rangeText = when (opts.rangeMode) {
            ExportRangeMode.FULL -> "A linha do tempo inteira, de 00:00.00 a ${formatTimecode(total)}."
            ExportRangeMode.SELECTION ->
                if (range != null) "Só o clipe selecionado: de ${formatTimecode(range.startMs)} a ${formatTimecode(range.endMs)}."
                else "Nenhum clipe selecionado. Feche esta janela, clique num clipe da linha do tempo e volte aqui."
            ExportRangeMode.MARKS ->
                if (range != null) "De ${formatTimecode(range.startMs)} a ${formatTimecode(range.endMs)}. Remarque com as teclas I (entrada) e O (saída)."
                else "Posicione o cursor e marque com as teclas I (entrada) e O (saída), ou pelos botões ao lado do play."
        }
        Text(
            rangeText,
            color = if (range == null) ZorinColors.AccentAmber else ZorinColors.TextMuted,
            fontSize = 11.sp
        )
        if (opts.rangeMode == ExportRangeMode.MARKS && (opts.markInMs != null || opts.markOutMs != null)) {
            Text(
                "Limpar marcas",
                color = ZorinColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { controller.clearExportMarks() }
                    .padding(vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun ExportSummaryRow(engine: DesktopVideoExportEngine, state: ProjectState, opts: ExportOptionsUiState, range: ExportTimeRange) {
    val (summary, durationMs) = when (opts.format) {
        ExportFormat.MP4 -> {
            val (w, h) = engine.computeExportDimensions(state)
            "$w × $h · ${ExportOptionsMath.resolveExportFps(state)} fps · MP4" to range.durationMs
        }
        ExportFormat.GIF -> {
            val plan = ExportOptionsMath.planGif(
                range, state.aspectRatio.widthRatio, state.aspectRatio.heightRatio, opts.gifWidthPx, opts.gifFps
            )
            val cut = if (plan.wasTruncated) " · primeiros 15 s" else ""
            "${plan.width} × ${plan.height} · ${plan.fps} fps · ${plan.frameCount} quadros$cut" to plan.durationMs
        }
        ExportFormat.AUDIO -> "${opts.audioFormat.label} · ${opts.audioFormat.detail} · 48 kHz estéreo" to range.durationMs
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ZorinColors.BgElevated)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            summary,
            color = ZorinColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        Text(formatTimecode(durationMs), color = ZorinColors.Signal, fontSize = 12.sp, fontFamily = TimecodeFamily)
    }
}

/** In/out marks and the "save frame" camera, shown at the right end of the preview transport bar. */
@Composable
fun ExportTransportExtras(controller: DesktopEditorController, compact: Boolean = false) {
    val opts by controller.exportOptions.collectAsState()
    val hasMarks = opts.markInMs != null || opts.markOutMs != null
    if (compact) {
        var menuOpen by remember { mutableStateOf(false) }
        Box {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (hasMarks) ZorinColors.Signal.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { menuOpen = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    "Entrada, saída e salvar quadro",
                    tint = if (hasMarks) ZorinColors.Signal else ZorinColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(if (opts.markInMs != null) "Remarcar entrada (I)" else "Marcar entrada (I)", fontSize = 12.sp) },
                    onClick = { menuOpen = false; controller.markExportIn() }
                )
                DropdownMenuItem(
                    text = { Text(if (opts.markOutMs != null) "Remarcar saída (O)" else "Marcar saída (O)", fontSize = 12.sp) },
                    onClick = { menuOpen = false; controller.markExportOut() }
                )
                if (hasMarks) {
                    DropdownMenuItem(
                        text = { Text("Limpar entrada e saída", fontSize = 12.sp) },
                        onClick = { menuOpen = false; controller.clearExportMarks() }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Salvar quadro (PNG)", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.PhotoCamera, null, modifier = Modifier.size(16.dp)) },
                    onClick = { menuOpen = false; controller.saveCurrentFrameAsPng() }
                )
            }
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        MarkPill("Entrada", opts.markInMs != null) { controller.markExportIn() }
        MarkPill("Saída", opts.markOutMs != null) { controller.markExportOut() }
        if (hasMarks) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { controller.clearExportMarks() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Close, "Limpar entrada e saída", tint = ZorinColors.TextMuted, modifier = Modifier.size(14.dp))
            }
        }
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { controller.saveCurrentFrameAsPng() },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PhotoCamera, "Salvar quadro atual em PNG", tint = ZorinColors.TextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * In/out band on the timeline ruler (26 dp tall) plus thin full-height lines at each mark.
 * Draws nothing when no mark is set. Has no pointer input, so ruler scrubbing still works under it.
 */
@Composable
fun ExportRangeTimelineBand(controller: DesktopEditorController, msToDp: (Long) -> Dp) {
    val opts by controller.exportOptions.collectAsState()
    val state by controller.projectState.collectAsState()
    val marks = ExportOptionsMath.marksRange(opts.markInMs, opts.markOutMs, state.totalDurationMs()) ?: return
    val startDp = msToDp(marks.startMs)
    val widthDp = (msToDp(marks.endMs) - startDp).coerceAtLeast(2.dp)
    Box(
        modifier = Modifier
            .offset(x = startDp)
            .width(widthDp)
            .height(26.dp)
            .background(ZorinColors.Signal.copy(alpha = 0.22f))
    )
    listOf(marks.startMs, marks.endMs).forEach { ms ->
        Box(
            modifier = Modifier
                .offset(x = msToDp(ms) - 1.dp)
                .width(2.dp)
                .fillMaxHeight()
                .background(ZorinColors.Signal.copy(alpha = 0.7f))
        )
    }
}

/** Title of the progress/result dialog, worded for the format that is (or was) exporting. */
@Composable
fun exportProgressTitle(controller: DesktopEditorController, exportState: ExportUiState): String {
    val opts by controller.exportOptions.collectAsState()
    return when {
        exportState.isExporting -> when (opts.runningFormat) {
            ExportFormat.MP4 -> "Exportando Vídeo MP4..."
            ExportFormat.GIF -> "Criando GIF animado..."
            ExportFormat.AUDIO -> "Exportando áudio..."
        }
        exportState.errorMessage != null -> "Erro na Exportação"
        else -> when (opts.runningFormat) {
            ExportFormat.MP4 -> "Vídeo Exportado!"
            ExportFormat.GIF -> "GIF Criado!"
            ExportFormat.AUDIO -> "Áudio Exportado!"
        }
    }
}

/** Extra line under the result for GIF/audio (e.g. a GIF trimmed to 15 s). MP4 keeps its old layout. */
@Composable
fun ExportResultNote(controller: DesktopEditorController, exportState: ExportUiState) {
    val opts by controller.exportOptions.collectAsState()
    if (opts.runningFormat == ExportFormat.MP4 || exportState.statusText.isBlank()) return
    Text(exportState.statusText, color = ZorinColors.TextPrimary, fontSize = 12.sp)
}

private fun fpsHint(exportFps: Int): String = when (exportFps) {
    0 -> "Automático usa 30 fps, ou a taxa da interpolação RIFE quando algum clipe tiver câmera lenta suave."
    24 -> "24 fps dá o visual de cinema."
    25 -> "25 fps é o padrão PAL de TV (Europa)."
    30 -> "30 fps é o padrão de celulares e redes sociais."
    50 -> "50 fps deixa movimentos rápidos mais suaves (PAL)."
    else -> "60 fps deixa esportes, jogos e movimentos rápidos bem fluidos."
}

@Composable
private fun Hint(text: String) {
    Text(text, color = ZorinColors.TextMuted, fontSize = 11.sp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        content()
    }
}

@Composable
private fun MarkPill(label: String, isSet: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSet) ZorinColors.Signal.copy(alpha = 0.16f) else ZorinColors.BgElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        CapsLabel(label, color = if (isSet) ZorinColors.Signal else ZorinColors.TextSecondary, fontSize = 11.sp)
    }
}
