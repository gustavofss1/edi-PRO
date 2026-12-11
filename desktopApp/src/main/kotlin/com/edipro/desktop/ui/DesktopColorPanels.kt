package com.edipro.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.videoeditor.model.ColorManagementConfig
import com.edipro.videoeditor.model.LogProfile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Cor & LOG": camera input profile (Apple Log, HLG, S-Log3, generic LOG) with a built-in
 * conversion to Rec.709, plus `.cube` LUTs with intensity and a reusable LUT library.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorLogInspector(controller: DesktopEditorController) {
    val state by controller.projectState.collectAsState()
    val library by controller.lutLibrary.collectAsState()
    val target = controller.resolveColorTarget(state)

    if (target == null) {
        StudioSectionCard("Cor & LOG") {
            Text(
                "Importe um vídeo ou foto para converter LOG (Apple Log do iPhone, S-Log3, HLG) e aplicar LUTs .cube.",
                color = ZorinColors.TextSecondary,
                fontSize = 12.sp
            )
        }
        return
    }
    val cm = target.config
    fun set(next: ColorManagementConfig, undo: Boolean = true) = controller.setSelectedColorManagement(next, undo)

    StudioSectionCard("Entrada da câmera") {
        Text(
            target.label,
            color = ZorinColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LogProfile.entries.forEach { profile ->
                StudioChip(
                    label = profile.label,
                    selected = cm.inputProfile == profile,
                    onClick = { set(cm.copy(inputProfile = profile, autoDetected = false)) }
                )
            }
        }
        Text(cm.inputProfile.description, color = ZorinColors.TextMuted, fontSize = 11.sp)
        if (cm.autoDetected && cm.inputProfile.isLog) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AutoAwesome, null, tint = ZorinColors.Signal, modifier = Modifier.size(14.dp))
                Text("Detectado automaticamente no arquivo", color = ZorinColors.Signal, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (cm.inputProfile.isLog) {
            CapsLabel("Conversão para Rec.709")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StudioChip(
                    label = "Integrada",
                    selected = cm.builtInConversion,
                    onClick = { set(cm.copy(builtInConversion = true)) }
                )
                StudioChip(
                    label = "Pela LUT",
                    selected = !cm.builtInConversion,
                    onClick = { set(cm.copy(builtInConversion = false)) }
                )
            }
            Text(
                if (cm.builtInConversion) {
                    "O EdiPRO decodifica o LOG, ajusta o gamut e suaviza os realces. Use LUTs criativas por cima."
                } else if (cm.hasLut) {
                    "O sinal LOG vai direto para a LUT. Use uma LUT técnica (ex.: Apple Log to Rec-709 da Apple)."
                } else {
                    "Importe a LUT técnica da câmera abaixo — sem ela o vídeo fica lavado."
                },
                color = if (!cm.builtInConversion && !cm.hasLut) ZorinColors.AccentAmber else ZorinColors.TextMuted,
                fontSize = 11.sp
            )
            if (cm.builtInConversion) {
                StudioSliderRow(
                    label = "Exposição",
                    valueText = String.format(Locale.US, "%+.1f EV", cm.exposureStops),
                    value = cm.exposureStops,
                    range = -2f..2f,
                    onValueChange = { v ->
                        val snapped = if (abs(v) < 0.08f) 0f else (v * 10f).roundToInt() / 10f
                        set(cm.copy(exposureStops = snapped), undo = false)
                    }
                )
            }
        }
    }

    StudioSectionCard("LUT") {
        if (cm.lutPath != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ZorinColors.BgElevated)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Palette, null, tint = ZorinColors.Signal, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    cm.lutName ?: "LUT",
                    color = ZorinColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { set(cm.copy(lutPath = null, lutName = null)) },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(Icons.Default.Close, "Remover LUT", tint = ZorinColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
            }
            StudioSliderRow(
                label = "Intensidade",
                valueText = "${(cm.lutIntensity * 100).roundToInt()}%",
                value = cm.lutIntensity,
                range = 0f..1f,
                onValueChange = { set(cm.copy(lutIntensity = it), undo = false) }
            )
        } else {
            Text("Nenhuma LUT neste clipe.", color = ZorinColors.TextMuted, fontSize = 11.sp)
        }

        OutlinedButton(
            onClick = { controller.openImportLutDialog() },
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = ZorinColors.TextPrimary),
            border = androidx.compose.foundation.BorderStroke(1.dp, ZorinColors.Border),
            modifier = Modifier.fillMaxWidth().height(36.dp)
        ) {
            Icon(Icons.Default.FileOpen, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Importar LUT .cube", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        if (library.isNotEmpty()) {
            CapsLabel("Suas LUTs")
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                library.forEach { entry ->
                    val selected = entry.path == cm.lutPath
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) ZorinColors.Signal.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { set(cm.copy(lutPath = entry.path, lutName = entry.name)) }
                            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            entry.name,
                            color = if (selected) ZorinColors.Signal else ZorinColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                if (selected) set(cm.copy(lutPath = null, lutName = null))
                                controller.removeLutFromLibrary(entry.path)
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(Icons.Default.DeleteOutline, "Apagar LUT", tint = ZorinColors.TextMuted, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        }
    }

    StudioSectionCard("Aplicar em lote") {
        Text(
            "Copia perfil, exposição e LUT deste clipe para os outros.",
            color = ZorinColors.TextMuted,
            fontSize = 11.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            StudioChip(
                label = "Mesmo perfil",
                selected = false,
                onClick = { controller.applyColorManagementToAll(cm, sameProfileOnly = true) },
                modifier = Modifier.weight(1f)
            )
            StudioChip(
                label = "Todos os clipes",
                selected = false,
                onClick = { controller.applyColorManagementToAll(cm, sameProfileOnly = false) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}
