package com.edipro.videoeditor.model

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** What the export dialog produces. */
enum class ExportFormat(val label: String) {
    MP4("Vídeo MP4"),
    GIF("GIF animado"),
    AUDIO("Só o áudio")
}

enum class AudioExportFormat(val label: String, val fileExtension: String, val detail: String) {
    MP3("MP3", "mp3", "320 kbps"),
    WAV("WAV", "wav", "sem perdas, 16 bits")
}

/** Which part of the timeline goes out. */
enum class ExportRangeMode(val label: String) {
    FULL("Projeto inteiro"),
    SELECTION("Clipe selecionado"),
    MARKS("Entrada e saída")
}

data class ExportTimeRange(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Session-only state of the export dialog. Only the frame rate is a project decision and lives in
 * [ProjectState.exportFps]; in/out marks and GIF/audio choices are reset when the app restarts.
 */
data class ExportOptionsUiState(
    val isDialogOpen: Boolean = false,
    val format: ExportFormat = ExportFormat.MP4,
    val audioFormat: AudioExportFormat = AudioExportFormat.MP3,
    val gifWidthPx: Int = ExportOptionsMath.DEFAULT_GIF_WIDTH,
    val gifFps: Int = ExportOptionsMath.DEFAULT_GIF_FPS,
    val rangeMode: ExportRangeMode = ExportRangeMode.FULL,
    val markInMs: Long? = null,
    val markOutMs: Long? = null,
    /** Format of the export currently running (or last finished), for the progress dialog texts. */
    val runningFormat: ExportFormat = ExportFormat.MP4,
    /**
     * True while [format] is the editor's automatic pick (MP4, or "Só o áudio" for an audio-only
     * project) rather than a format the user chose. An explicit choice is never overridden.
     */
    val formatAutomatic: Boolean = true
)

data class GifExportPlan(
    val startMs: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val fps: Int,
    val frameCount: Int,
    /** True when the requested range was longer than [ExportOptionsMath.GIF_MAX_DURATION_MS]. */
    val wasTruncated: Boolean
)

object ExportOptionsMath {
    /**
     * Options to show when the export dialog opens for [state]: while the format is still automatic it
     * follows the project (audio-only projects open on "Só o áudio", anything with video, photo or text
     * on MP4); a format the user picked stays as it is.
     */
    fun prepareDialog(opts: ExportOptionsUiState, state: ProjectState): ExportOptionsUiState {
        if (!opts.formatAutomatic) return opts.copy(isDialogOpen = true)
        val hasVisual = state.mainClips.isNotEmpty() || state.overlayTracks.any { it.items.isNotEmpty() }
        val auto = if (!hasVisual && state.audioClips.isNotEmpty()) ExportFormat.AUDIO else ExportFormat.MP4
        return opts.copy(isDialogOpen = true, format = auto)
    }

    /** Frame rates offered in the export dialog; 0 in [ProjectState.exportFps] means automatic. */
    val FPS_CHOICES: List<Int> = listOf(24, 25, 30, 50, 60)
    val GIF_WIDTH_CHOICES: List<Int> = listOf(320, 480, 720)
    val GIF_FPS_CHOICES: List<Int> = listOf(10, 12, 15)
    const val DEFAULT_GIF_WIDTH = 480
    const val DEFAULT_GIF_FPS = 12
    const val GIF_MIN_FPS = 10
    const val GIF_MAX_FPS = 15
    const val GIF_MIN_WIDTH = 160
    const val GIF_MAX_WIDTH = 1080
    const val GIF_MAX_DURATION_MS = 15_000L
    const val MIN_RANGE_MS = 100L

    /** Anything outside [FPS_CHOICES] (old projects, hand-edited JSON) falls back to automatic. */
    fun sanitizeExportFps(raw: Int): Int = if (raw in FPS_CHOICES) raw else 0

    /** The historical behaviour: 30 fps, or the highest RIFE output rate, kept within 24..60. */
    fun autoExportFps(state: ProjectState): Int {
        val rifeMax = state.mainClips.mapNotNull { it.rifeFrames?.outputFps }.maxOrNull() ?: 30
        return rifeMax.coerceIn(24, 60)
    }

    fun resolveExportFps(state: ProjectState): Int {
        val chosen = sanitizeExportFps(state.exportFps)
        return if (chosen > 0) chosen else autoExportFps(state)
    }

    fun frameCount(durationMs: Long, fps: Int): Int =
        ceil((durationMs.coerceAtLeast(0L) / 1000.0) * fps.coerceAtLeast(1)).toInt().coerceAtLeast(1)

    fun clampRange(range: ExportTimeRange?, totalDurationMs: Long): ExportTimeRange {
        val total = totalDurationMs.coerceAtLeast(0L)
        if (range == null) return ExportTimeRange(0L, total)
        val s = range.startMs.coerceIn(0L, total)
        val e = range.endMs.coerceIn(s, total)
        return ExportTimeRange(s, e)
    }

    /** Time span of the selected main clip, audio clip or layer item, or null when nothing usable is selected. */
    fun selectionRange(state: ProjectState): ExportTimeRange? {
        val raw = when (val sel = state.selection) {
            is SelectionTarget.MainClipTarget -> {
                val clip = state.mainClips.firstOrNull { it.id == sel.clipId } ?: return null
                val start = state.mainClipStartMs(clip.id)
                ExportTimeRange(start, start + state.effectiveDurationMs(clip, start))
            }
            is SelectionTarget.AudioClipTarget -> {
                val clip = state.audioClips.firstOrNull { it.id == sel.clipId } ?: return null
                ExportTimeRange(clip.startMs, clip.endMs)
            }
            is SelectionTarget.OverlayItemTarget -> {
                val (_, item) = state.selectedOverlayItem() ?: return null
                ExportTimeRange(item.startMs, state.effectiveEndMs(item))
            }
            else -> return null
        }
        return clampRange(raw, state.totalDurationMs()).takeIf { it.durationMs >= MIN_RANGE_MS }
    }

    /**
     * In/out marks: a missing in means "from the start", a missing out means "to the end",
     * and swapped marks are accepted. Null when no mark is set or the span is too short.
     */
    fun marksRange(markInMs: Long?, markOutMs: Long?, totalDurationMs: Long): ExportTimeRange? {
        if (markInMs == null && markOutMs == null) return null
        val total = totalDurationMs.coerceAtLeast(0L)
        val a = markInMs ?: 0L
        val b = markOutMs ?: total
        return clampRange(ExportTimeRange(min(a, b), max(a, b)), total).takeIf { it.durationMs >= MIN_RANGE_MS }
    }

    /** Null means the chosen mode has no usable range right now (nothing selected, no marks). */
    fun resolveRange(mode: ExportRangeMode, state: ProjectState, markInMs: Long?, markOutMs: Long?): ExportTimeRange? =
        when (mode) {
            ExportRangeMode.FULL -> clampRange(null, state.totalDurationMs())
            ExportRangeMode.SELECTION -> selectionRange(state)
            ExportRangeMode.MARKS -> marksRange(markInMs, markOutMs, state.totalDurationMs())
        }

    fun gifOutputSize(aspectW: Int, aspectH: Int, requestedWidth: Int): Pair<Int, Int> {
        val w = requestedWidth.coerceIn(GIF_MIN_WIDTH, GIF_MAX_WIDTH) and 1.inv()
        val safeAw = aspectW.coerceAtLeast(1)
        val safeAh = aspectH.coerceAtLeast(1)
        // Nearest even height (encoders and palettes want even sizes): 480 px at 9:16 gives 854, not 852.
        val h = (((w.toLong() * safeAh + safeAw) / (2L * safeAw)).toInt() * 2).coerceAtLeast(16)
        return w to h
    }

    fun planGif(range: ExportTimeRange, aspectW: Int, aspectH: Int, requestedWidth: Int, requestedFps: Int): GifExportPlan {
        val fps = requestedFps.coerceIn(GIF_MIN_FPS, GIF_MAX_FPS)
        val duration = range.durationMs.coerceAtMost(GIF_MAX_DURATION_MS)
        val (w, h) = gifOutputSize(aspectW, aspectH, requestedWidth)
        return GifExportPlan(
            startMs = range.startMs,
            durationMs = duration,
            width = w,
            height = h,
            fps = fps,
            frameCount = frameCount(duration, fps),
            wasTruncated = range.durationMs > GIF_MAX_DURATION_MS
        )
    }

    /** Same sanitising the MP4 export always used for suggested file names. */
    fun safeFileBase(projectName: String): String =
        projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "EdiPRO_Video" }

    /** e.g. `Meu_Projeto_quadro_01m05s120.png` for 65.12 s. */
    fun frameFileName(projectName: String, timeMs: Long): String {
        val t = timeMs.coerceAtLeast(0L)
        val min = t / 60_000L
        val sec = (t / 1000L) % 60L
        val ms = t % 1000L
        return "${safeFileBase(projectName)}_quadro_${pad(min, 2)}m${pad(sec, 2)}s${pad(ms, 3)}.png"
    }

    /** Appends `_2`, `_3`... before the extension until [exists] says the name is free. */
    fun uniqueFileName(fileName: String, exists: (String) -> Boolean): String {
        if (!exists(fileName)) return fileName
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var n = 2
        while (exists("${stem}_$n$ext")) n++
        return "${stem}_$n$ext"
    }

    private fun pad(v: Long, digits: Int): String = v.toString().padStart(digits, '0')
}
