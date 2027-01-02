package com.edipro.desktop

import ai.onnxruntime.OrtEnvironment
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.edipro.desktop.ai.DesktopAiWorkerMain
import com.edipro.desktop.fonts.DesktopFontCatalog
import com.edipro.desktop.media.DesktopMediaEngine
import com.edipro.desktop.platform.DesktopPaths
import com.edipro.desktop.platform.SystemMemoryInspector
import com.edipro.desktop.state.DesktopEditorController
import com.edipro.desktop.state.DesktopScreenMode
import com.edipro.desktop.ui.DesktopProjectsHomeScreen
import com.edipro.desktop.ui.DesktopStudioScreen
import com.edipro.desktop.ui.DesktopTextInputFocus
import com.edipro.desktop.ui.ZorinStudioTheme
import com.edipro.desktop.ui.handlePlaybackSpace
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import java.net.URI
import javax.imageio.ImageIO
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // 1. Isolated ONNX AI Worker subprocess mode (reclaims 100% native RAM on exit!)
    val workerFlagIdx = args.indexOf("--ai-worker")
    if (workerFlagIdx >= 0 && workerFlagIdx + 1 < args.size) {
        val exitCode = DesktopAiWorkerMain.runFromCli(args[workerFlagIdx + 1])
        exitProcess(exitCode)
    }

    // 2. Headless runtime self-check (validates fonts, ONNX Runtime Linux x64, FFmpeg, /proc/meminfo)
    if (args.contains("--self-check")) {
        runSelfCheck()
        exitProcess(0)
    }

    // 3. Normal Zorin OS Desktop Studio GUI launch
    val initialFilesToOpen = args.filterNot { it.startsWith("--") }.map(::File).filter { it.exists() && it.isFile }
    val controller = DesktopEditorController()

    application {
        val windowState = rememberWindowState(
            placement = WindowPlacement.Maximized,
            width = 1280.dp,
            height = 760.dp
        )

        val screenMode by controller.screenMode.collectAsState()
        val projectState by controller.projectState.collectAsState()
        val windowTitle = if (screenMode == DesktopScreenMode.EDITOR) {
            "EdiPRO Studio — ${projectState.projectName}"
        } else {
            "EdiPRO Studio — Zorin OS"
        }

        LaunchedEffect(Unit) {
            if (initialFilesToOpen.isNotEmpty()) {
                val zip = initialFilesToOpen.firstOrNull { it.name.endsWith(".edipro.zip", ignoreCase = true) }
                if (zip != null) {
                    controller.importPortableBundleFile(zip)
                } else {
                    controller.createNewProject("Projeto Importado")
                    controller.importLocalFiles(initialFilesToOpen, asLayer = false)
                }
            }
        }

        Window(
            onCloseRequest = {
                controller.shutdown()
                exitApplication()
            },
            title = windowTitle,
            state = windowState,
            onPreviewKeyEvent = { event ->
                handlePlaybackSpace(
                    event,
                    editorActive = screenMode == DesktopScreenMode.EDITOR,
                    textInputFocused = DesktopTextInputFocus.isTextInputFocused
                ) { controller.togglePlayback() }
            },
            onKeyEvent = { event ->
                if (screenMode != DesktopScreenMode.EDITOR || event.type != KeyEventType.KeyDown) {
                    false
                } else if (event.key == Key.Escape && controller.particlePick.value.active) {
                    // Esc leaves "Travar em mão ou objeto" wherever the focus is.
                    controller.cancelParticleTargetPick(); true
                } else if (DesktopTextInputFocus.isTextInputFocused && !event.isCtrlPressed && !event.isAltPressed) {
                    // Typing in a text field: letters, Espaço, Delete and arrows belong to the field.
                    false
                } else {
                    when {
                        // Espaço: handlePlaybackSpace (preview), before a focused button can take it.
                        event.key == Key.S && !event.isCtrlPressed -> {
                            controller.splitAtPlayhead(); true
                        }
                        event.key == Key.I && !event.isCtrlPressed -> {
                            controller.markExportIn(); true
                        }
                        event.key == Key.O && !event.isCtrlPressed -> {
                            controller.markExportOut(); true
                        }
                        event.key == Key.Z && event.isCtrlPressed && event.isShiftPressed -> {
                            controller.redo(); true
                        }
                        event.key == Key.Z && event.isCtrlPressed -> {
                            controller.undo(); true
                        }
                        event.key == Key.E && event.isCtrlPressed -> {
                            controller.startExportDialog(); true
                        }
                        event.key == Key.Delete || event.key == Key.Backspace -> {
                            controller.deleteSelected(); true
                        }
                        event.key == Key.DirectionLeft -> {
                            controller.stepFrame(-1); true
                        }
                        event.key == Key.DirectionRight -> {
                            controller.stepFrame(1); true
                        }
                        (event.key == Key.Equals || event.key == Key.NumPadAdd) && event.isCtrlPressed -> {
                            controller.zoomTimeline(1.25f); true
                        }
                        (event.key == Key.Minus || event.key == Key.NumPadSubtract) && event.isCtrlPressed -> {
                            controller.zoomTimeline(0.80f); true
                        }
                        (event.key == Key.Zero || event.key == Key.NumPad0) && event.isCtrlPressed -> {
                            controller.resetPreviewZoom(); true
                        }
                        else -> false
                    }
                }
            }
        ) {
            // Configure window icon & Linux Nautilus Drag-and-Drop onto ComposeWindow
            LaunchedEffect(window) {
                window.minimumSize = java.awt.Dimension(1024, 660)
                runCatching {
                    val iconStream = object {}.javaClass.classLoader.getResourceAsStream("edipro_icon.png")
                    if (iconStream != null) {
                        window.iconImage = ImageIO.read(iconStream)
                    }
                }
                window.dropTarget = DropTarget(window, DnDConstants.ACTION_COPY, object : DropTargetAdapter() {
                    override fun drop(dtde: DropTargetDropEvent) {
                        runCatching {
                            dtde.acceptDrop(DnDConstants.ACTION_COPY)
                            val dropped = mutableListOf<File>()
                            val tr = dtde.transferable
                            when {
                                tr.isDataFlavorSupported(DataFlavor.javaFileListFlavor) -> {
                                    @Suppress("UNCHECKED_CAST")
                                    val list = tr.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                    if (list != null) dropped.addAll(list)
                                }
                                tr.isDataFlavorSupported(DataFlavor.stringFlavor) -> {
                                    val raw = tr.getTransferData(DataFlavor.stringFlavor) as? String ?: ""
                                    raw.lineSequence().map { it.trim() }.filter { it.startsWith("file://") }.forEach { uriStr ->
                                        runCatching { File(URI(uriStr)) }.getOrNull()?.let(dropped::add)
                                    }
                                }
                            }
                            if (dropped.isNotEmpty()) {
                                val zip = dropped.firstOrNull { it.name.endsWith(".edipro.zip", ignoreCase = true) }
                                if (zip != null) {
                                    controller.importPortableBundleFile(zip)
                                } else {
                                    if (controller.screenMode.value != DesktopScreenMode.EDITOR) {
                                        controller.createNewProject("Novo Projeto")
                                    }
                                    controller.addFilesToMediaBin(dropped, alsoAddToTimeline = false)
                                }
                            }
                            dtde.dropComplete(true)
                        }.onFailure {
                            dtde.dropComplete(false)
                        }
                    }
                }, true)
            }

            ZorinStudioTheme {
                when (screenMode) {
                    DesktopScreenMode.PROJECTS_HOME -> DesktopProjectsHomeScreen(controller)
                    DesktopScreenMode.EDITOR -> DesktopStudioScreen(controller)
                }
            }
        }
    }
}

private fun runSelfCheck() {
    println("=== EdiPRO Desktop Zorin OS Self-Check ===")
    val mem = SystemMemoryInspector.inspect()
    println("RAM: ${mem.availableMb} MB livre / ${mem.totalMb} MB total")
    println("Data dir: ${DesktopPaths.dataDir.absolutePath}")
    println("FFmpeg disponível: ${DesktopMediaEngine.isFfmpegAvailable}")
    println("Intel VA-API funcional: ${DesktopMediaEngine.isIntelVaapiFunctional}")

    val fonts = DesktopFontCatalog.allFonts
    val loadedFirst = DesktopFontCatalog.getAwtFont(fonts.first().id, 24f, isBold = false, isItalic = false)
    println("Fontes Google carregadas: ${fonts.size} (exemplo: ${loadedFirst.fontName})")

    val ortEnv = OrtEnvironment.getEnvironment()
    println("ONNX Runtime JVM versão: ${ortEnv.version}")

    check(fonts.size >= 85) { "Expected >= 85 Google Fonts, found ${fonts.size}" }
    check(ortEnv.version.isNotBlank()) { "ONNX Runtime native library failed to initialize" }
    println("SELF-CHECK OK!")
}
