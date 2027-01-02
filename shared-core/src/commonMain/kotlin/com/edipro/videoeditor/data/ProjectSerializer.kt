package com.edipro.videoeditor.data

import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.CanvasBackgroundConfig
import com.edipro.videoeditor.model.CanvasBackgroundMode
import com.edipro.videoeditor.model.CanvasGradientPreset
import com.edipro.videoeditor.model.ChromaKeyConfig
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.ColorManagementConfig
import com.edipro.videoeditor.model.LogProfile
import com.edipro.videoeditor.model.ClipTransformData
import com.edipro.videoeditor.model.ClipTransition
import com.edipro.videoeditor.model.ClipTransitionType
import com.edipro.videoeditor.model.ColorGradePreset
import com.edipro.videoeditor.model.CropAspectPreset
import com.edipro.videoeditor.model.CropRectConfig
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.ExportOptionsMath
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MainClipFitMode
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MaskShapeType
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayAnimationConfig
import com.edipro.videoeditor.model.OverlayInOutAnimType
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayLoopAnimType
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleAnchor
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleLightConfig
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ParticleTrackMode
import com.edipro.videoeditor.model.ParticleTrackPoint
import com.edipro.videoeditor.model.ParticleType
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import com.edipro.videoeditor.model.RelightData
import com.edipro.videoeditor.model.RelightDepthModelVariant
import com.edipro.videoeditor.model.RelightLightKeyframe
import com.edipro.videoeditor.model.RelightLightType
import com.edipro.videoeditor.model.RelightTargetZone
import com.edipro.videoeditor.model.RifeInterpolationData
import com.edipro.videoeditor.model.RifeModelVariant
import com.edipro.videoeditor.model.SavedProjectSummary
import com.edipro.videoeditor.model.ScNetModelVariant
import com.edipro.videoeditor.model.SelectionTarget
import com.edipro.videoeditor.model.SeparatedStem
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.SpeedKeyframe
import com.edipro.videoeditor.model.StemKind
import com.edipro.videoeditor.model.StemSeparationData
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.TransformEasing
import com.edipro.videoeditor.model.TransformKeyframe
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.model.VirtualLight3D
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.model.VolumeKeyframe
import com.edipro.videoeditor.platform.currentEpochMs
import com.edipro.videoeditor.platform.newEdiId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToLong

/**
 * Pure Kotlin Multiplatform (`commonMain`) JSON serializer/deserializer for full [ProjectState] snapshots.
 * Maintains 100% schema compatibility across Android, Zorin OS Linux, macOS, and future iOS builds.
 */
object ProjectSerializer {

    private val prettyJson = Json { prettyPrint = true }

    /** A track is at most a few hours of samples; anything bigger is a corrupt file. */
    private const val MAX_PARTICLE_TRACK_POINTS = 500_000
    private const val MAX_PARTICLE_TIME_OFFSET_MS = 86_400_000L

    fun toJsonString(state: ProjectState): String {
        val root = buildJsonObject {
            put("version", 1)
            put("projectId", state.projectId)
            put("projectName", state.projectName)
            put("createdAtMs", state.createdAtMs)
            put("updatedAtMs", state.updatedAtMs)
            put("aspectRatio", state.aspectRatio.name)
            put("exportResolution", state.exportResolution.name)
            if (state.exportFps != 0) put("exportFps", state.exportFps)
            put("playheadMs", state.playheadMs)
            put("zoomPxPerSec", state.zoomPxPerSec.toDouble())

            put("masterVolume", encodeVolume(state.masterVolume))
            put("mainTrackVolume", encodeVolume(state.mainTrackVolume))
            put("audioTrackVolume", encodeVolume(state.audioTrackVolume))
            put("projectSpeed", encodeSpeed(state.projectSpeed))
            if (!state.canvasBackground.isDefault()) {
                put("canvasBackground", encodeCanvasBackground(state.canvasBackground))
            }

            put("mainClips", buildJsonArray { state.mainClips.forEach { add(encodeMainClip(it)) } })
            put("audioClips", buildJsonArray { state.audioClips.forEach { add(encodeAudioClip(it)) } })
            put("overlayTracks", buildJsonArray { state.overlayTracks.forEach { add(encodeOverlayTrack(it)) } })
            put("beatMarkersMs", buildJsonArray { state.beatMarkersMs.forEach { add(JsonPrimitive(it)) } })
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    fun fromJsonString(json: String): ProjectState {
        val root = Json.parseToJsonElement(json).jsonObject
        val projectId = root.str("projectId").ifBlank { newEdiId() }
        val projectName = root.str("projectName", "Projeto").ifBlank { "Projeto" }
        val now = currentEpochMs()
        val createdAtMs = root.long("createdAtMs", now)
        val updatedAtMs = root.long("updatedAtMs", now)
        val aspectRatio = enumOrDefault(root.str("aspectRatio"), AspectRatioPreset.PORTRAIT_9_16)
        val exportResolution = enumOrDefault(root.str("exportResolution"), ExportResolution.FHD_1080)
        val playheadMs = root.long("playheadMs", 0L).coerceAtLeast(0L)
        val zoomPxPerSec = root.dbl("zoomPxPerSec", 68.0).toFloat().coerceIn(28f, 180f)

        val mainClips = root.arr("mainClips")?.mapNotNull { it.asObjOrNull()?.let(::decodeMainClip) } ?: emptyList()
        val audioClips = root.arr("audioClips")?.mapNotNull { it.asObjOrNull()?.let(::decodeAudioClip) } ?: emptyList()
        val overlayTracks = root.arr("overlayTracks")
            ?.mapNotNull { it.asObjOrNull()?.let(::decodeOverlayTrack) }
            ?.ifEmpty { listOf(OverlayTrack(id = "layer-default-1", name = "Camada 1")) }
            ?: listOf(OverlayTrack(id = "layer-default-1", name = "Camada 1"))
        val beatMarkers = root.arr("beatMarkersMs")
            ?.mapNotNull { (it as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0L) }
            ?.distinct()
            ?.sorted()
            ?: emptyList()

        return ProjectState(
            projectId = projectId,
            projectName = projectName,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            aspectRatio = aspectRatio,
            exportResolution = exportResolution,
            exportFps = ExportOptionsMath.sanitizeExportFps(root.int("exportFps", 0).coerceIn(0, 240)),
            mainClips = mainClips,
            audioClips = audioClips,
            overlayTracks = overlayTracks,
            masterVolume = root.obj("masterVolume")?.let(::decodeVolume) ?: VolumeAutomation(),
            mainTrackVolume = root.obj("mainTrackVolume")?.let(::decodeVolume) ?: VolumeAutomation(),
            audioTrackVolume = root.obj("audioTrackVolume")?.let(::decodeVolume) ?: VolumeAutomation(),
            projectSpeed = root.obj("projectSpeed")?.let(::decodeSpeed) ?: SpeedAutomation(),
            canvasBackground = root.obj("canvasBackground")?.let(::decodeCanvasBackground) ?: CanvasBackgroundConfig(),
            beatMarkersMs = beatMarkers,
            playheadMs = playheadMs,
            isPlaying = false,
            zoomPxPerSec = zoomPxPerSec,
            selection = SelectionTarget.None
        )
    }

    fun summarize(state: ProjectState): SavedProjectSummary {
        val cover = state.mainClips.firstOrNull()?.let { c ->
            c.thumbnailPaths.firstOrNull { it.isNotBlank() } ?: c.uriString
        } ?: state.overlayTracks
            .flatMap { it.items }
            .firstOrNull { it.type != OverlayType.TEXT && !it.uriString.isNullOrBlank() }
            ?.uriString

        val totalClips = state.mainClips.size +
            state.audioClips.size +
            state.overlayTracks.sumOf { it.items.size }

        return SavedProjectSummary(
            projectId = state.projectId,
            projectName = state.projectName,
            aspectRatio = state.aspectRatio,
            exportResolution = state.exportResolution,
            durationMs = state.totalDurationMs(),
            clipCount = totalClips,
            layerCount = state.overlayTracks.size,
            coverThumbPath = cover,
            createdAtMs = state.createdAtMs,
            updatedAtMs = state.updatedAtMs
        )
    }

    private fun encodeVolume(vol: VolumeAutomation): JsonObject = buildJsonObject {
        put("baseGain", vol.baseGain.toDouble())
        put("isMuted", vol.isMuted)
        put("keyframes", buildJsonArray {
            vol.keyframes.forEach { kf ->
                add(buildJsonObject {
                    put("timeMs", kf.timeMs)
                    put("gain", kf.gain.toDouble())
                })
            }
        })
    }

    private fun decodeVolume(obj: JsonObject): VolumeAutomation {
        val kfs = obj.arr("keyframes")?.mapNotNull { el ->
            val k = el.asObjOrNull() ?: return@mapNotNull null
            VolumeKeyframe(k.long("timeMs", 0L), k.dbl("gain", 1.0).toFloat())
        } ?: emptyList()
        return VolumeAutomation(
            baseGain = obj.dbl("baseGain", 1.0).toFloat(),
            isMuted = obj.bool("isMuted", false),
            keyframes = kfs.sortedBy { it.timeMs }
        )
    }

    private fun encodeSpeed(speed: SpeedAutomation): JsonObject = buildJsonObject {
        put("baseSpeed", speed.baseSpeed.toDouble())
        put("keyframes", buildJsonArray {
            speed.keyframes.forEach { kf ->
                add(buildJsonObject {
                    put("sourceTimeMs", kf.sourceTimeMs)
                    put("speed", kf.speed.toDouble())
                })
            }
        })
    }

    private fun decodeSpeed(obj: JsonObject): SpeedAutomation {
        val kfs = obj.arr("keyframes")?.mapNotNull { el ->
            val k = el.asObjOrNull() ?: return@mapNotNull null
            SpeedKeyframe(k.long("sourceTimeMs", 0L), k.dbl("speed", 1.0).toFloat())
        } ?: emptyList()
        return SpeedAutomation(
            baseSpeed = obj.dbl("baseSpeed", 1.0).toFloat(),
            keyframes = kfs.sortedBy { it.sourceTimeMs }
        )
    }

    private fun encodeTextStyle(style: TextStyleConfig): JsonObject = buildJsonObject {
        put("text", style.text)
        put("fontId", style.fontId)
        put("textColorArgb", style.textColorArgb)
        put("strokeColorArgb", style.strokeColorArgb)
        put("strokeWidthDp", style.strokeWidthDp.toDouble())
        put("backgroundColorArgb", style.backgroundColorArgb)
        put("fontSizeSp", style.fontSizeSp.toDouble())
        put("alignment", style.alignment.name)
        put("letterSpacingSp", style.letterSpacingSp.toDouble())
        put("isBold", style.isBold)
        put("isItalic", style.isItalic)
        put("shadowEnabled", style.shadowEnabled)
        if (style.glowColorArgb != 0L) put("glowColorArgb", style.glowColorArgb)
    }

    private fun decodeTextStyle(obj: JsonObject): TextStyleConfig = TextStyleConfig(
        text = obj.str("text", "Seu texto aqui"),
        fontId = obj.str("fontId", "montserrat"),
        textColorArgb = obj.long("textColorArgb", 0xFFFFFFFFL),
        strokeColorArgb = obj.long("strokeColorArgb", 0xFF000000L),
        strokeWidthDp = obj.dbl("strokeWidthDp", 2.5).toFloat(),
        backgroundColorArgb = obj.long("backgroundColorArgb", 0x00000000L),
        fontSizeSp = obj.dbl("fontSizeSp", 28.0).toFloat(),
        alignment = enumOrDefault(obj.str("alignment"), TextAlignOption.CENTER),
        letterSpacingSp = obj.dbl("letterSpacingSp", 0.5).toFloat(),
        isBold = obj.bool("isBold", false),
        isItalic = obj.bool("isItalic", false),
        shadowEnabled = obj.bool("shadowEnabled", true),
        glowColorArgb = obj.long("glowColorArgb", 0L).coerceIn(0L, 0xFFFFFFFFL)
    )

    private fun encodeStem(stem: SeparatedStem): JsonObject = buildJsonObject {
        put("kind", stem.kind.name)
        put("wavPath", stem.wavPath)
        put("volumeAutomation", encodeVolume(stem.volumeAutomation))
        put("isSolo", stem.isSolo)
    }

    private fun decodeStem(obj: JsonObject?, fallbackKind: StemKind): SeparatedStem {
        if (obj == null) return SeparatedStem(kind = fallbackKind, wavPath = "")
        return SeparatedStem(
            kind = enumOrDefault(obj.str("kind"), fallbackKind),
            wavPath = obj.str("wavPath", ""),
            volumeAutomation = obj.obj("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            isSolo = obj.bool("isSolo", false)
        )
    }

    private fun encodeStems(stems: StemSeparationData): JsonObject = buildJsonObject {
        put("modelVariant", stems.modelVariant.name)
        put("keepOriginalAudio", stems.keepOriginalAudio)
        put("vocals", encodeStem(stems.vocals))
        put("drums", encodeStem(stems.drums))
        put("bass", encodeStem(stems.bass))
        put("other", encodeStem(stems.other))
    }

    private fun decodeStems(obj: JsonObject): StemSeparationData = StemSeparationData(
        modelVariant = enumOrDefault(obj.str("modelVariant"), ScNetModelVariant.SCNET_MOBILE_2_75S),
        keepOriginalAudio = obj.bool("keepOriginalAudio", false),
        vocals = decodeStem(obj.obj("vocals"), StemKind.VOCALS),
        drums = decodeStem(obj.obj("drums"), StemKind.DRUMS),
        bass = decodeStem(obj.obj("bass"), StemKind.BASS),
        other = decodeStem(obj.obj("other"), StemKind.OTHER)
    )

    private fun encodeCutout(cutout: BackgroundCutoutData): JsonObject = buildJsonObject {
        put("modelVariant", cutout.modelVariant.name)
        put("isVideoSequence", cutout.isVideoSequence)
        cutout.cutoutImagePath?.let { put("cutoutImagePath", it) }
        cutout.blurredImagePath?.let { put("blurredImagePath", it) }
        cutout.frameDir?.let { put("frameDir", it) }
        put("frameFps", cutout.frameFps)
        put("frameCount", cutout.frameCount)
        put("sourceTrimStartMs", cutout.sourceTrimStartMs)
        put("bgMode", cutout.bgMode.name)
        put("bgColorArgb", cutout.bgColorArgb)
        cutout.bgImageUriString?.let { put("bgImageUriString", it) }
        put("edgeSoftness", cutout.edgeSoftness.toDouble())
        put("frameExt", cutout.frameExt)
    }

    private fun decodeCutout(obj: JsonObject): BackgroundCutoutData = BackgroundCutoutData(
        modelVariant = enumOrDefault(obj.str("modelVariant"), BgRemovalModelVariant.RMBG_1_4),
        isVideoSequence = obj.bool("isVideoSequence", false),
        cutoutImagePath = obj.strOrNull("cutoutImagePath"),
        blurredImagePath = obj.strOrNull("blurredImagePath"),
        frameDir = obj.strOrNull("frameDir"),
        frameFps = obj.int("frameFps", 12),
        frameCount = obj.int("frameCount", 0),
        sourceTrimStartMs = obj.long("sourceTrimStartMs", 0L),
        bgMode = enumOrDefault(obj.str("bgMode"), CutoutBackgroundMode.TRANSPARENT),
        bgColorArgb = obj.long("bgColorArgb", 0xFF00D148L),
        bgImageUriString = obj.strOrNull("bgImageUriString"),
        edgeSoftness = obj.dbl("edgeSoftness", 0.25).toFloat(),
        frameExt = obj.str("frameExt", "webp").ifBlank { "webp" }
    )

    private fun encodeRife(rife: RifeInterpolationData): JsonObject = buildJsonObject {
        put("modelVariant", rife.modelVariant.name)
        put("frameDir", rife.frameDir)
        put("outputFps", rife.outputFps)
        put("frameCount", rife.frameCount)
        put("outputDurationMs", rife.outputDurationMs)
        put("startFrameIndex", rife.startFrameIndex)
        if (rife.mirroredForReverse) put("mirroredForReverse", true)
    }

    private fun decodeRife(obj: JsonObject): RifeInterpolationData = RifeInterpolationData(
        modelVariant = enumOrDefault(obj.str("modelVariant"), RifeModelVariant.RIFE_V417_LITE),
        frameDir = obj.str("frameDir", ""),
        outputFps = obj.int("outputFps", 30),
        frameCount = obj.int("frameCount", 0),
        outputDurationMs = obj.long("outputDurationMs", 0L),
        startFrameIndex = obj.int("startFrameIndex", 0).coerceAtLeast(0),
        mirroredForReverse = obj.bool("mirroredForReverse", false)
    )

    private fun sanitizeTrimBounds(rawStart: Long, rawEnd: Long, maxDur: Long): Pair<Long, Long> {
        val safeMax = maxDur.coerceAtLeast(100L)
        var s = rawStart.coerceIn(0L, safeMax)
        var e = rawEnd.coerceIn(0L, safeMax)
        if (s > e) {
            val tmp = s
            s = e
            e = tmp
        }
        if (e - s < 40L) {
            e = (s + 40L).coerceAtMost(safeMax)
            s = (e - 40L).coerceAtLeast(0L)
        }
        return s to e
    }

    private fun encodeRelight(r: RelightData): JsonObject = buildJsonObject {
        put("enabled", r.enabled)
        put("hasAiDepthMap", r.hasAiDepthMap)
        put("modelVariant", r.modelVariant.name)
        put("isVideoSequence", r.isVideoSequence)
        r.depthImagePath?.let { put("depthImagePath", it) }
        r.frameDir?.let { put("frameDir", it) }
        put("frameFps", r.frameFps)
        put("frameCount", r.frameCount)
        put("startFrameIndex", r.startFrameIndex)
        put("sourceTrimStartMs", r.sourceTrimStartMs)
        put("ambientLevel", r.ambientLevel.toDouble())
        put("depthSplit", r.depthSplit.toDouble())
        put("reliefStrength", r.reliefStrength.toDouble())
        put("portraitBlur", r.portraitBlur.toDouble())
        put("lights", buildJsonArray {
            r.lights.forEach { light ->
                add(buildJsonObject {
                    put("id", light.id)
                    put("name", light.name)
                    put("type", light.type.name)
                    put("targetZone", light.targetZone.name)
                    put("colorArgb", light.colorArgb)
                    put("x", light.x.toDouble())
                    put("y", light.y.toDouble())
                    put("z", light.z.toDouble())
                    put("intensity", light.intensity.toDouble())
                    put("radius", light.radius.toDouble())
                    put("softness", light.softness.toDouble())
                    put("enabled", light.enabled)
                    put("keyframes", buildJsonArray {
                        light.keyframes.forEach { kf ->
                            add(buildJsonObject {
                                put("timeMs", kf.timeMs)
                                put("x", kf.x.toDouble())
                                put("y", kf.y.toDouble())
                                put("z", kf.z.toDouble())
                                put("intensity", kf.intensity.toDouble())
                                put("radius", kf.radius.toDouble())
                            })
                        }
                    })
                })
            }
        })
    }

    private fun decodeRelight(obj: JsonObject): RelightData {
        val lights = obj.arr("lights")?.mapIndexedNotNull { i, el ->
            val lo = el.asObjOrNull() ?: return@mapIndexedNotNull null
            val kfs = lo.arr("keyframes")?.mapNotNull { ke ->
                val ko = ke.asObjOrNull() ?: return@mapNotNull null
                RelightLightKeyframe(
                    timeMs = ko.long("timeMs", 0L).coerceAtLeast(0L),
                    x = ko.dbl("x", 0.35).toFloat().coerceIn(0f, 1f),
                    y = ko.dbl("y", 0.30).toFloat().coerceIn(0f, 1f),
                    z = ko.dbl("z", 0.80).toFloat().coerceIn(0.05f, 1.45f),
                    intensity = ko.dbl("intensity", 1.2).toFloat().coerceIn(0f, 2.5f),
                    radius = ko.dbl("radius", 0.75).toFloat().coerceIn(0.12f, 1.6f)
                )
            } ?: emptyList()
            VirtualLight3D(
                id = lo.str("id").ifBlank { newEdiId() },
                name = lo.str("name", "Luz ${i + 1}"),
                type = enumOrDefault(lo.str("type"), RelightLightType.POINT_3D),
                targetZone = enumOrDefault(lo.str("targetZone"), RelightTargetZone.FULL_SCENE),
                colorArgb = lo.long("colorArgb", 0xFFFFDFB8L),
                x = lo.dbl("x", 0.35).toFloat().coerceIn(0f, 1f),
                y = lo.dbl("y", 0.30).toFloat().coerceIn(0f, 1f),
                z = lo.dbl("z", 0.80).toFloat().coerceIn(0.05f, 1.45f),
                intensity = lo.dbl("intensity", 1.2).toFloat().coerceIn(0f, 2.5f),
                radius = lo.dbl("radius", 0.75).toFloat().coerceIn(0.12f, 1.6f),
                softness = lo.dbl("softness", 0.48).toFloat().coerceIn(0.05f, 1.0f),
                enabled = lo.bool("enabled", true),
                keyframes = kfs.sortedBy { it.timeMs }
            )
        } ?: emptyList()

        return RelightData(
            enabled = obj.bool("enabled", true),
            hasAiDepthMap = obj.bool("hasAiDepthMap", false),
            modelVariant = enumOrDefault(obj.str("modelVariant"), RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8),
            isVideoSequence = obj.bool("isVideoSequence", false),
            depthImagePath = obj.strOrNull("depthImagePath"),
            frameDir = obj.strOrNull("frameDir"),
            frameFps = obj.int("frameFps", 20).coerceIn(12, 30),
            frameCount = obj.int("frameCount", 0).coerceAtLeast(0),
            startFrameIndex = obj.int("startFrameIndex", 0).coerceAtLeast(0),
            sourceTrimStartMs = obj.long("sourceTrimStartMs", 0L).coerceAtLeast(0L),
            ambientLevel = obj.dbl("ambientLevel", 0.72).toFloat().coerceIn(0.15f, 1.45f),
            depthSplit = obj.dbl("depthSplit", 0.46).toFloat().coerceIn(0.10f, 0.90f),
            reliefStrength = obj.dbl("reliefStrength", 1.05).toFloat().coerceIn(0.15f, 3.0f),
            portraitBlur = obj.dbl("portraitBlur", 0.0).toFloat().coerceIn(0f, 1f),
            lights = lights.ifEmpty { listOf(VirtualLight3D()) }
        )
    }

    private fun encodeEnhance(e: VideoEnhanceData): JsonObject = buildJsonObject {
        put("enabled", e.enabled)
        put("preset", e.preset.name)
        put("brightness", e.brightness.toDouble())
        put("contrast", e.contrast.toDouble())
        put("saturation", e.saturation.toDouble())
        put("temperature", e.temperature.toDouble())
        put("sharpness", e.sharpness.toDouble())
        put("vignette", e.vignette.toDouble())
        e.upscaleVariant?.let { put("upscaleVariant", it.name) }
        put("isVideoSequence", e.isVideoSequence)
        e.upscaledImagePath?.let { put("upscaledImagePath", it) }
        e.frameDir?.let { put("frameDir", it) }
        put("frameFps", e.frameFps)
        put("frameCount", e.frameCount)
        put("sourceTrimStartMs", e.sourceTrimStartMs)
        put("frameExt", e.frameExt)
    }

    private fun decodeEnhance(obj: JsonObject): VideoEnhanceData {
        val variantName = obj.strOrNull("upscaleVariant")
        val variant = variantName?.let { runCatching { SuperResModelVariant.valueOf(it) }.getOrNull() }
        return VideoEnhanceData(
            enabled = obj.bool("enabled", true),
            preset = enumOrDefault(obj.str("preset"), ColorGradePreset.ORIGINAL),
            brightness = obj.dbl("brightness", 0.0).toFloat().coerceIn(-1f, 1f),
            contrast = obj.dbl("contrast", 0.0).toFloat().coerceIn(-1f, 1f),
            saturation = obj.dbl("saturation", 0.0).toFloat().coerceIn(-1f, 1f),
            temperature = obj.dbl("temperature", 0.0).toFloat().coerceIn(-1f, 1f),
            sharpness = obj.dbl("sharpness", 0.0).toFloat().coerceIn(0f, 1f),
            vignette = obj.dbl("vignette", 0.0).toFloat().coerceIn(0f, 1f),
            upscaleVariant = variant,
            isVideoSequence = obj.bool("isVideoSequence", false),
            upscaledImagePath = obj.strOrNull("upscaledImagePath"),
            frameDir = obj.strOrNull("frameDir"),
            frameFps = obj.int("frameFps", 12).coerceIn(6, 24),
            frameCount = obj.int("frameCount", 0).coerceAtLeast(0),
            sourceTrimStartMs = obj.long("sourceTrimStartMs", 0L).coerceAtLeast(0L),
            frameExt = obj.str("frameExt", "webp").ifBlank { "webp" }
        )
    }

    private fun encodeReframe(r: AutoReframeData): JsonObject = buildJsonObject {
        put("enabled", r.enabled)
        put("smoothness", r.smoothness.name)
        put("framingMode", r.framingMode.name)
        put("manualZoomBoost", r.manualZoomBoost.toDouble())
        put("facesDetectedFrames", r.facesDetectedFrames)
        put("totalAnalyzedFrames", r.totalAnalyzedFrames)
        put("keyframes", buildJsonArray {
            r.keyframes.forEach { kf ->
                add(buildJsonObject {
                    put("t", kf.localOutputTimeMs)
                    put("x", kf.focusX.toDouble())
                    put("y", kf.focusY.toDouble())
                    put("z", kf.zoom.toDouble())
                    put("c", kf.faceConfidence.toDouble())
                })
            }
        })
    }

    private fun decodeReframe(obj: JsonObject): AutoReframeData {
        val kfs = obj.arr("keyframes")?.mapNotNull { el ->
            val ko = el.asObjOrNull() ?: return@mapNotNull null
            ReframeKeyframe(
                localOutputTimeMs = ko.long("t", 0L).coerceAtLeast(0L),
                focusX = ko.dbl("x", 0.5).toFloat().coerceIn(0f, 1f),
                focusY = ko.dbl("y", 0.5).toFloat().coerceIn(0f, 1f),
                zoom = ko.dbl("z", 1.0).toFloat().coerceIn(1f, 2.5f),
                faceConfidence = ko.dbl("c", 0.0).toFloat().coerceIn(0f, 1f)
            )
        } ?: emptyList()
        return AutoReframeData(
            enabled = obj.bool("enabled", true),
            smoothness = enumOrDefault(obj.str("smoothness"), ReframeSmoothness.BALANCED),
            framingMode = enumOrDefault(obj.str("framingMode"), ReframeFramingMode.FOLLOW_FACE),
            manualZoomBoost = obj.dbl("manualZoomBoost", 1.0).toFloat().coerceIn(1f, 2.2f),
            keyframes = kfs.sortedBy { it.localOutputTimeMs },
            facesDetectedFrames = obj.int("facesDetectedFrames", 0).coerceAtLeast(0),
            totalAnalyzedFrames = obj.int("totalAnalyzedFrames", 0).coerceAtLeast(0)
        )
    }

    private fun encodeMainClip(c: MainClip): JsonObject = buildJsonObject {
        put("id", c.id)
        put("uriString", c.uriString)
        put("displayName", c.displayName)
        put("kind", c.kind.name)
        put("sourceDurationMs", c.sourceDurationMs)
        put("trimStartMs", c.trimStartMs)
        put("trimEndMs", c.trimEndMs)
        put("volumeAutomation", encodeVolume(c.volumeAutomation))
        put("speedAutomation", encodeSpeed(c.speedAutomation))
        if (c.reversed) put("reversed", true)
        if (c.audioFadeInMs > 0L) put("audioFadeInMs", c.audioFadeInMs)
        if (c.audioFadeOutMs > 0L) put("audioFadeOutMs", c.audioFadeOutMs)
        if (c.videoFadeInMs > 0L) put("videoFadeInMs", c.videoFadeInMs)
        if (c.videoFadeOutMs > 0L) put("videoFadeOutMs", c.videoFadeOutMs)
        c.rifeFrames?.let { put("rifeFrames", encodeRife(it)) }
        c.enhancedAudioPath?.let { put("enhancedAudioPath", it) }
        put("aiMixAmount", c.aiMixAmount.toDouble())
        put("aiSpeechBoost", c.aiSpeechBoost)
        put("voiceEffect", c.voiceEffect.name)
        put("voiceEffectIntensity", c.voiceEffectIntensity.toDouble())
        c.voiceEffectAudioPath?.let { put("voiceEffectAudioPath", it) }
        c.stems?.let { put("stems", encodeStems(it)) }
        c.cutout?.let { put("cutout", encodeCutout(it)) }
        c.relight?.let { put("relight", encodeRelight(it)) }
        c.enhance?.let { put("enhance", encodeEnhance(it)) }
        c.reframe?.let { put("reframe", encodeReframe(it)) }
        c.transitionOut?.takeIf { it.isActive() }?.let { put("transitionOut", encodeTransition(it)) }
        if (c.videoEffect.isActive()) put("videoEffect", encodeVideoEffect(c.videoEffect))
        if (c.mask.isActive()) put("mask", encodeMask(c.mask))
        if (c.chromaKey.isActive()) put("chromaKey", encodeChromaKey(c.chromaKey))
        if (c.transform.isActive()) put("transform", encodeTransform(c.transform))
        if (c.colorManagement != ColorManagementConfig.DEFAULT) put("colorManagement", encodeColorManagement(c.colorManagement))
        put("thumbnailPaths", buildJsonArray { c.thumbnailPaths.forEach { add(JsonPrimitive(it)) } })
    }

    private fun decodeMainClip(obj: JsonObject): MainClip {
        val thumbs = obj.arr("thumbnailPaths")
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
            ?: emptyList()
        val kind = enumOrDefault(obj.str("kind"), MediaKind.VIDEO)
        val sourceDur = obj.long("sourceDurationMs", 4000L).coerceAtLeast(100L)
        val maxAllowed = if (kind == MediaKind.IMAGE) maxOf(sourceDur, 60_000L) else sourceDur
        val (safeStart, safeEnd) = sanitizeTrimBounds(
            rawStart = obj.long("trimStartMs", 0L),
            rawEnd = obj.long("trimEndMs", sourceDur),
            maxDur = maxAllowed
        )
        return MainClip(
            id = obj.str("id").ifBlank { newEdiId() },
            uriString = obj.str("uriString", ""),
            displayName = obj.str("displayName", "Clipe"),
            kind = kind,
            sourceDurationMs = sourceDur,
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            volumeAutomation = obj.obj("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            speedAutomation = obj.obj("speedAutomation")?.let(::decodeSpeed) ?: SpeedAutomation(),
            reversed = obj.bool("reversed", false),
            audioFadeInMs = obj.long("audioFadeInMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            audioFadeOutMs = obj.long("audioFadeOutMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            videoFadeInMs = obj.long("videoFadeInMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            videoFadeOutMs = obj.long("videoFadeOutMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            rifeFrames = obj.obj("rifeFrames")?.let(::decodeRife),
            enhancedAudioPath = obj.strOrNull("enhancedAudioPath"),
            aiMixAmount = obj.dbl("aiMixAmount", 1.0).toFloat(),
            aiSpeechBoost = obj.bool("aiSpeechBoost", true),
            voiceEffect = enumOrDefault(obj.str("voiceEffect"), VoiceEffectType.NONE),
            voiceEffectIntensity = obj.dbl("voiceEffectIntensity", 0.85).toFloat(),
            voiceEffectAudioPath = obj.strOrNull("voiceEffectAudioPath"),
            stems = obj.obj("stems")?.let(::decodeStems),
            cutout = obj.obj("cutout")?.let(::decodeCutout),
            relight = obj.obj("relight")?.let(::decodeRelight),
            enhance = obj.obj("enhance")?.let(::decodeEnhance),
            reframe = obj.obj("reframe")?.let(::decodeReframe),
            transitionOut = obj.obj("transitionOut")?.let(::decodeTransition),
            videoEffect = obj.obj("videoEffect")?.let(::decodeVideoEffect) ?: VideoEffectConfig(),
            mask = obj.obj("mask")?.let(::decodeMask) ?: MaskConfig(),
            chromaKey = obj.obj("chromaKey")?.let(::decodeChromaKey) ?: ChromaKeyConfig(),
            transform = obj.obj("transform")?.let(::decodeTransform) ?: ClipTransformData(),
            colorManagement = obj.obj("colorManagement")?.let(::decodeColorManagement) ?: ColorManagementConfig(),
            thumbnailPaths = thumbs
        )
    }

    private fun encodeAudioClip(c: AudioClip): JsonObject = buildJsonObject {
        put("id", c.id)
        put("uriString", c.uriString)
        put("displayName", c.displayName)
        put("startMs", c.startMs)
        put("sourceDurationMs", c.sourceDurationMs)
        put("trimStartMs", c.trimStartMs)
        put("trimEndMs", c.trimEndMs)
        put("volumeAutomation", encodeVolume(c.volumeAutomation))
        if (c.audioFadeInMs > 0L) put("audioFadeInMs", c.audioFadeInMs)
        if (c.audioFadeOutMs > 0L) put("audioFadeOutMs", c.audioFadeOutMs)
        c.enhancedAudioPath?.let { put("enhancedAudioPath", it) }
        put("aiMixAmount", c.aiMixAmount.toDouble())
        put("aiSpeechBoost", c.aiSpeechBoost)
        put("voiceEffect", c.voiceEffect.name)
        put("voiceEffectIntensity", c.voiceEffectIntensity.toDouble())
        c.voiceEffectAudioPath?.let { put("voiceEffectAudioPath", it) }
        c.stems?.let { put("stems", encodeStems(it)) }
        put("waveformPeaks", buildJsonArray { c.waveformPeaks.forEach { add(JsonPrimitive(it.toDouble())) } })
    }

    private fun decodeAudioClip(obj: JsonObject): AudioClip {
        val peaks = obj.arr("waveformPeaks")
            ?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toFloat() }
            ?: emptyList()
        val sourceDur = obj.long("sourceDurationMs", 4000L).coerceAtLeast(100L)
        val (safeStart, safeEnd) = sanitizeTrimBounds(
            rawStart = obj.long("trimStartMs", 0L),
            rawEnd = obj.long("trimEndMs", sourceDur),
            maxDur = sourceDur
        )
        return AudioClip(
            id = obj.str("id").ifBlank { newEdiId() },
            uriString = obj.str("uriString", ""),
            displayName = obj.str("displayName", "Áudio"),
            startMs = obj.long("startMs", 0L).coerceAtLeast(0L),
            sourceDurationMs = sourceDur,
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            volumeAutomation = obj.obj("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            audioFadeInMs = obj.long("audioFadeInMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            audioFadeOutMs = obj.long("audioFadeOutMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            enhancedAudioPath = obj.strOrNull("enhancedAudioPath"),
            aiMixAmount = obj.dbl("aiMixAmount", 1.0).toFloat(),
            aiSpeechBoost = obj.bool("aiSpeechBoost", true),
            voiceEffect = enumOrDefault(obj.str("voiceEffect"), VoiceEffectType.NONE),
            voiceEffectIntensity = obj.dbl("voiceEffectIntensity", 0.85).toFloat(),
            voiceEffectAudioPath = obj.strOrNull("voiceEffectAudioPath"),
            stems = obj.obj("stems")?.let(::decodeStems),
            waveformPeaks = peaks
        )
    }

    private fun encodeOverlayTrack(t: OverlayTrack): JsonObject = buildJsonObject {
        put("id", t.id)
        put("name", t.name)
        put("isVisible", t.isVisible)
        put("volumeAutomation", encodeVolume(t.volumeAutomation))
        put("items", buildJsonArray { t.items.forEach { add(encodeOverlayItem(it)) } })
    }

    private fun decodeOverlayTrack(obj: JsonObject): OverlayTrack {
        val items = obj.arr("items")?.mapNotNull { it.asObjOrNull()?.let(::decodeOverlayItem) } ?: emptyList()
        return OverlayTrack(
            id = obj.str("id").ifBlank { newEdiId() },
            name = obj.str("name", "Camada"),
            items = items,
            volumeAutomation = obj.obj("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            isVisible = obj.bool("isVisible", true)
        )
    }

    private fun encodeOverlayItem(item: OverlayItem): JsonObject = buildJsonObject {
        put("id", item.id)
        put("type", item.type.name)
        item.uriString?.let { put("uriString", it) }
        put("displayName", item.displayName)
        put("startMs", item.startMs)
        put("sourceDurationMs", item.sourceDurationMs)
        put("trimStartMs", item.trimStartMs)
        put("trimEndMs", item.trimEndMs)
        put("offsetX", item.offsetX.toDouble())
        put("offsetY", item.offsetY.toDouble())
        put("scale", item.scale.toDouble())
        put("rotationDeg", item.rotationDeg.toDouble())
        put("opacity", item.opacity.toDouble())
        item.textStyle?.let { put("textStyle", encodeTextStyle(it)) }
        put("volumeAutomation", encodeVolume(item.volumeAutomation))
        put("speedAutomation", encodeSpeed(item.speedAutomation))
        if (item.reversed) put("reversed", true)
        if (item.audioFadeInMs > 0L) put("audioFadeInMs", item.audioFadeInMs)
        if (item.audioFadeOutMs > 0L) put("audioFadeOutMs", item.audioFadeOutMs)
        if (item.videoFadeInMs > 0L) put("videoFadeInMs", item.videoFadeInMs)
        if (item.videoFadeOutMs > 0L) put("videoFadeOutMs", item.videoFadeOutMs)
        item.rifeFrames?.let { put("rifeFrames", encodeRife(it)) }
        item.enhancedAudioPath?.let { put("enhancedAudioPath", it) }
        put("aiMixAmount", item.aiMixAmount.toDouble())
        put("aiSpeechBoost", item.aiSpeechBoost)
        put("voiceEffect", item.voiceEffect.name)
        put("voiceEffectIntensity", item.voiceEffectIntensity.toDouble())
        item.voiceEffectAudioPath?.let { put("voiceEffectAudioPath", it) }
        item.stems?.let { put("stems", encodeStems(it)) }
        item.cutout?.let { put("cutout", encodeCutout(it)) }
        item.relight?.let { put("relight", encodeRelight(it)) }
        item.enhance?.let { put("enhance", encodeEnhance(it)) }
        if (item.animation.isActive()) {
            put("animation", encodeOverlayAnimation(item.animation))
        }
        if (item.videoEffect.isActive()) put("videoEffect", encodeVideoEffect(item.videoEffect))
        if (item.mask.isActive()) put("mask", encodeMask(item.mask))
        if (item.blendMode != BlendModeType.NORMAL) put("blendMode", item.blendMode.name)
        if (item.chromaKey.isActive()) put("chromaKey", encodeChromaKey(item.chromaKey))
        if (item.transform.isActive()) put("transform", encodeTransform(item.transform))
        if (item.colorManagement != ColorManagementConfig.DEFAULT) put("colorManagement", encodeColorManagement(item.colorManagement))
        item.particles?.let { put("particles", encodeParticles(it)) }
    }

    private fun decodeOverlayItem(obj: JsonObject): OverlayItem {
        val type = enumOrDefault(obj.str("type"), OverlayType.TEXT)
        val sourceDur = obj.long("sourceDurationMs", 4000L).coerceAtLeast(100L)
        val maxAllowed = if (type == OverlayType.VIDEO) sourceDur else maxOf(sourceDur, 60_000L)
        val (safeStart, safeEnd) = sanitizeTrimBounds(
            rawStart = obj.long("trimStartMs", 0L),
            rawEnd = obj.long("trimEndMs", sourceDur),
            maxDur = maxAllowed
        )
        val ox = obj.dbl("offsetX", 0.0).toFloat()
        val oy = obj.dbl("offsetY", 0.0).toFloat()
        val sc = obj.dbl("scale", 1.0).toFloat()
        val rot = obj.dbl("rotationDeg", 0.0).toFloat()
        val op = obj.dbl("opacity", 1.0).toFloat()
        val decodedTransform = obj.obj("transform")?.let(::decodeTransform) ?: ClipTransformData(
            baseOffsetX = ox,
            baseOffsetY = oy,
            baseScale = sc,
            baseRotationDeg = rot,
            baseOpacity = op
        )
        return OverlayItem(
            id = obj.str("id").ifBlank { newEdiId() },
            type = type,
            uriString = obj.strOrNull("uriString"),
            displayName = obj.str("displayName", "Camada"),
            startMs = obj.long("startMs", 0L).coerceAtLeast(0L),
            sourceDurationMs = sourceDur,
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            offsetX = ox,
            offsetY = oy,
            scale = sc,
            rotationDeg = rot,
            opacity = op,
            textStyle = obj.obj("textStyle")?.let(::decodeTextStyle),
            volumeAutomation = obj.obj("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            speedAutomation = obj.obj("speedAutomation")?.let(::decodeSpeed) ?: SpeedAutomation(),
            reversed = obj.bool("reversed", false),
            audioFadeInMs = obj.long("audioFadeInMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            audioFadeOutMs = obj.long("audioFadeOutMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            videoFadeInMs = obj.long("videoFadeInMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            videoFadeOutMs = obj.long("videoFadeOutMs", 0L).coerceIn(0L, ClipFadeMath.MAX_FADE_MS),
            rifeFrames = obj.obj("rifeFrames")?.let(::decodeRife),
            enhancedAudioPath = obj.strOrNull("enhancedAudioPath"),
            aiMixAmount = obj.dbl("aiMixAmount", 1.0).toFloat(),
            aiSpeechBoost = obj.bool("aiSpeechBoost", true),
            voiceEffect = enumOrDefault(obj.str("voiceEffect"), VoiceEffectType.NONE),
            voiceEffectIntensity = obj.dbl("voiceEffectIntensity", 0.85).toFloat(),
            voiceEffectAudioPath = obj.strOrNull("voiceEffectAudioPath"),
            stems = obj.obj("stems")?.let(::decodeStems),
            cutout = obj.obj("cutout")?.let(::decodeCutout),
            relight = obj.obj("relight")?.let(::decodeRelight),
            enhance = obj.obj("enhance")?.let(::decodeEnhance),
            animation = obj.obj("animation")?.let(::decodeOverlayAnimation) ?: OverlayAnimationConfig(),
            videoEffect = obj.obj("videoEffect")?.let(::decodeVideoEffect) ?: VideoEffectConfig(),
            mask = obj.obj("mask")?.let(::decodeMask) ?: MaskConfig(),
            blendMode = enumOrDefault(obj.str("blendMode"), BlendModeType.NORMAL),
            chromaKey = obj.obj("chromaKey")?.let(::decodeChromaKey) ?: ChromaKeyConfig(),
            transform = decodedTransform,
            colorManagement = obj.obj("colorManagement")?.let(::decodeColorManagement) ?: ColorManagementConfig(),
            particles = obj.obj("particles")?.let(::decodeParticles)
                ?: if (type == OverlayType.PARTICLES) ParticleEmitterConfig() else null
        )
    }

    private fun encodeParticles(p: ParticleEmitterConfig): JsonObject = buildJsonObject {
        put("type", p.type.name)
        put("seed", p.seed)
        put("colorArgb", p.colorArgb)
        put("secondaryColorArgb", p.secondaryColorArgb)
        put("amount", finiteOr(p.amount, 1f).toDouble())
        put("size", finiteOr(p.size, 1f).toDouble())
        put("speed", finiteOr(p.speed, 1f).toDouble())
        put("directionDeg", finiteOr(p.directionDeg, p.type.defaultDirectionDeg).toDouble())
        put("spreadDeg", finiteOr(p.spreadDeg, p.type.defaultSpreadDeg).toDouble())
        put("gravity", finiteOr(p.gravity, 1f).toDouble())
        put("turbulence", finiteOr(p.turbulence, 1f).toDouble())
        put("lifetime", finiteOr(p.lifetime, 1f).toDouble())
        put("emitterRadius", finiteOr(p.emitterRadius, p.type.defaultEmitterRadius).toDouble())
        put("intensity", finiteOr(p.intensity, 1f).toDouble())
        if (p.timeOffsetMs != 0L) put("timeOffsetMs", p.timeOffsetMs)
        put("prewarm", p.prewarm)
        put("light", buildJsonObject {
            put("enabled", p.light.enabled)
            put("intensity", finiteOr(p.light.intensity, 1.2f).toDouble())
            put("radius", finiteOr(p.light.radius, 0.6f).toDouble())
            p.light.colorArgb?.let { put("colorArgb", it) }
            put("flicker", finiteOr(p.light.flicker, 1f).toDouble())
        })
        p.tracking?.let { put("tracking", encodeParticleTracking(it)) }
    }

    /**
     * Tracking samples are stored as parallel arrays ("t", "x", "y", "s", optional "a"/"c") instead of one
     * object per sample: a hand tracked for a minute at 30 fps is ~1800 samples, so this keeps projects small.
     */
    private fun encodeParticleTracking(t: ParticleTrackData): JsonObject = buildJsonObject {
        put("targetClipId", t.targetClipId)
        if (t.targetIsOverlay) put("targetIsOverlay", true)
        t.targetUri?.let { put("targetUri", it) }
        if (t.frameWidth > 0) put("frameWidth", t.frameWidth)
        if (t.frameHeight > 0) put("frameHeight", t.frameHeight)
        put("mode", t.mode.name)
        put("anchor", t.anchor.name)
        put("referenceSize", roundTo(finiteOr(t.referenceSize, 0.1f), 1e5))
        put("followScale", t.followScale)
        put("followRotation", t.followRotation)
        put("enabled", t.enabled)
        if (t.sourceFrameMs.isFinite() && t.sourceFrameMs > 0f) put("sourceFrameMs", roundTo(t.sourceFrameMs, 1e4))
        val pts = t.points
        put("t", buildJsonArray { pts.forEach { add(JsonPrimitive(it.sourceTimeMs)) } })
        put("x", buildJsonArray { pts.forEach { add(JsonPrimitive(roundTo(finiteOr(it.x, 0.5f), 1e5))) } })
        put("y", buildJsonArray { pts.forEach { add(JsonPrimitive(roundTo(finiteOr(it.y, 0.5f), 1e5))) } })
        put("s", buildJsonArray { pts.forEach { add(JsonPrimitive(roundTo(finiteOr(it.size, 0.1f), 1e5))) } })
        if (pts.any { it.angleDeg != 0f }) {
            put("a", buildJsonArray { pts.forEach { add(JsonPrimitive(roundTo(finiteOr(it.angleDeg, 0f), 1e2))) } })
        }
        if (pts.any { it.confidence != 1f }) {
            put("c", buildJsonArray { pts.forEach { add(JsonPrimitive(roundTo(finiteOr(it.confidence, 1f), 1e3))) } })
        }
    }

    private fun decodeParticles(obj: JsonObject): ParticleEmitterConfig {
        val type = enumOrDefault(obj.str("type"), ParticleType.ENERGY)
        val defaults = ParticleEmitterConfig(type = type)
        val lightObj = obj.obj("light")
        val light = if (lightObj == null) {
            defaults.light
        } else {
            ParticleLightConfig(
                enabled = lightObj.bool("enabled", defaults.light.enabled),
                intensity = lightObj.finiteFloat("intensity", defaults.light.intensity),
                radius = lightObj.finiteFloat("radius", defaults.light.radius),
                colorArgb = (lightObj["colorArgb"] as? JsonPrimitive)?.longOrNull,
                flicker = lightObj.finiteFloat("flicker", defaults.light.flicker)
            )
        }
        return ParticleEmitterConfig(
            type = type,
            seed = obj.int("seed", 1),
            colorArgb = obj.long("colorArgb", type.defaultColorArgb),
            secondaryColorArgb = obj.long("secondaryColorArgb", type.defaultSecondaryArgb),
            amount = obj.finiteFloat("amount", 1f),
            size = obj.finiteFloat("size", 1f),
            speed = obj.finiteFloat("speed", 1f),
            directionDeg = wrapDegrees(obj.finiteFloat("directionDeg", type.defaultDirectionDeg)),
            spreadDeg = obj.finiteFloat("spreadDeg", type.defaultSpreadDeg),
            gravity = obj.finiteFloat("gravity", 1f),
            turbulence = obj.finiteFloat("turbulence", 1f),
            lifetime = obj.finiteFloat("lifetime", 1f),
            emitterRadius = obj.finiteFloat("emitterRadius", type.defaultEmitterRadius),
            intensity = obj.finiteFloat("intensity", 1f),
            timeOffsetMs = obj.long("timeOffsetMs", 0L).coerceIn(-MAX_PARTICLE_TIME_OFFSET_MS, MAX_PARTICLE_TIME_OFFSET_MS),
            prewarm = obj.bool("prewarm", true),
            light = light,
            tracking = obj.obj("tracking")?.let(::decodeParticleTracking)
        ).sanitized()
    }

    private fun decodeParticleTracking(obj: JsonObject): ParticleTrackData? {
        val clipId = obj.str("targetClipId")
        val uri = obj.strOrNull("targetUri")
        if (clipId.isBlank() && uri == null) return null
        val ts = obj.arr("t") ?: JsonArray(emptyList())
        val xs = obj.arr("x")
        val ys = obj.arr("y")
        val ss = obj.arr("s")
        val angles = obj.arr("a")
        val confs = obj.arr("c")
        val n = minOf(ts.size, xs?.size ?: 0, ys?.size ?: 0, MAX_PARTICLE_TRACK_POINTS)
        val points = ArrayList<ParticleTrackPoint>(n)
        for (i in 0 until n) {
            val time = (ts[i] as? JsonPrimitive)?.longOrNull ?: continue
            val x = xs?.finiteAt(i) ?: continue
            val y = ys?.finiteAt(i) ?: continue
            points.add(
                ParticleTrackPoint(
                    sourceTimeMs = time.coerceAtLeast(0L),
                    x = x.coerceIn(-0.5f, 1.5f),
                    y = y.coerceIn(-0.5f, 1.5f),
                    size = (ss?.finiteAt(i) ?: 0.1f).coerceIn(1e-4f, 4f),
                    angleDeg = wrapDegrees(angles?.finiteAt(i) ?: 0f),
                    confidence = (confs?.finiteAt(i) ?: 1f).coerceIn(0f, 1f)
                )
            )
        }
        return ParticleTrackData(
            targetClipId = clipId,
            targetIsOverlay = obj.bool("targetIsOverlay", false),
            targetUri = uri,
            frameWidth = obj.int("frameWidth", 0).coerceIn(0, 65_536),
            frameHeight = obj.int("frameHeight", 0).coerceIn(0, 65_536),
            mode = enumOrDefault(obj.str("mode"), ParticleTrackMode.OBJECT),
            anchor = enumOrDefault(obj.str("anchor"), ParticleAnchor.POINT),
            referenceSize = obj.finiteFloat("referenceSize", 0.1f).coerceIn(1e-4f, 4f),
            points = points.sortedBy { it.sourceTimeMs },
            followScale = obj.bool("followScale", true),
            followRotation = obj.bool("followRotation", false),
            enabled = obj.bool("enabled", true),
            sourceFrameMs = obj.finiteFloat("sourceFrameMs", 0f).coerceIn(0f, 10_000f)
        )
    }

    private fun finiteOr(v: Float, fallback: Float): Float = if (v.isFinite()) v else fallback

    private fun roundTo(v: Float, scale: Double): Double = (v.toDouble() * scale).roundToLong() / scale

    private fun wrapDegrees(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    private fun JsonObject.finiteFloat(key: String, default: Float): Float {
        val v = (this[key] as? JsonPrimitive)?.doubleOrNull ?: return default
        return if (v.isFinite()) v.toFloat() else default
    }

    private fun JsonArray.finiteAt(i: Int): Float? {
        val v = (getOrNull(i) as? JsonPrimitive)?.doubleOrNull ?: return null
        return if (v.isFinite()) v.toFloat() else null
    }

    private fun encodeColorManagement(cm: ColorManagementConfig): JsonObject = buildJsonObject {
        put("inputProfile", cm.inputProfile.name)
        put("autoDetected", cm.autoDetected)
        put("builtInConversion", cm.builtInConversion)
        put("exposureStops", cm.exposureStops.toDouble())
        cm.lutPath?.let { put("lutPath", it) }
        cm.lutName?.let { put("lutName", it) }
        put("lutIntensity", cm.lutIntensity.toDouble())
    }

    private fun decodeColorManagement(obj: JsonObject): ColorManagementConfig = ColorManagementConfig(
        inputProfile = enumOrDefault(obj.str("inputProfile"), LogProfile.REC709),
        autoDetected = obj.bool("autoDetected", false),
        builtInConversion = obj.bool("builtInConversion", true),
        exposureStops = obj.dbl("exposureStops", 0.0).toFloat().coerceIn(-2f, 2f),
        lutPath = obj.strOrNull("lutPath"),
        lutName = obj.strOrNull("lutName"),
        lutIntensity = obj.dbl("lutIntensity", 1.0).toFloat().coerceIn(0f, 1f)
    )

    private fun encodeTransition(tr: ClipTransition): JsonObject = buildJsonObject {
        put("type", tr.type.name)
        put("durationMs", tr.durationMs)
    }

    private fun decodeTransition(obj: JsonObject): ClipTransition? {
        val type = enumOrDefault(obj.str("type"), ClipTransitionType.NONE)
        if (type == ClipTransitionType.NONE) return null
        val dur = obj.long("durationMs", 600L).coerceIn(ClipTransition.MIN_DURATION_MS, ClipTransition.MAX_DURATION_MS)
        return ClipTransition(type = type, durationMs = dur)
    }

    private fun encodeOverlayAnimation(anim: OverlayAnimationConfig): JsonObject = buildJsonObject {
        put("inType", anim.inType.name)
        put("inDurationMs", anim.inDurationMs)
        put("outType", anim.outType.name)
        put("outDurationMs", anim.outDurationMs)
        put("loopType", anim.loopType.name)
        put("loopSpeed", anim.loopSpeed.toDouble())
    }

    private fun decodeOverlayAnimation(obj: JsonObject): OverlayAnimationConfig = OverlayAnimationConfig(
        inType = enumOrDefault(obj.str("inType"), OverlayInOutAnimType.NONE),
        inDurationMs = obj.long("inDurationMs", 500L).coerceIn(100L, 4000L),
        outType = enumOrDefault(obj.str("outType"), OverlayInOutAnimType.NONE),
        outDurationMs = obj.long("outDurationMs", 500L).coerceIn(100L, 4000L),
        loopType = enumOrDefault(obj.str("loopType"), OverlayLoopAnimType.NONE),
        loopSpeed = obj.dbl("loopSpeed", 1.0).toFloat().coerceIn(0.25f, 3.0f)
    )

    private fun encodeVideoEffect(fx: VideoEffectConfig): JsonObject = buildJsonObject {
        put("type", fx.type.name)
        put("intensity", fx.intensity.toDouble())
        put("speed", fx.speed.toDouble())
    }

    private fun decodeVideoEffect(obj: JsonObject): VideoEffectConfig = VideoEffectConfig(
        type = enumOrDefault(obj.str("type"), VideoEffectType.NONE),
        intensity = obj.dbl("intensity", 0.65).toFloat().coerceIn(0f, 1f),
        speed = obj.dbl("speed", 1.0).toFloat().coerceIn(0.25f, 3.0f)
    )

    private fun encodeMask(mask: MaskConfig): JsonObject = buildJsonObject {
        put("shape", mask.shape.name)
        put("centerX", mask.centerX.toDouble())
        put("centerY", mask.centerY.toDouble())
        put("scaleX", mask.scaleX.toDouble())
        put("scaleY", mask.scaleY.toDouble())
        put("rotationDeg", mask.rotationDeg.toDouble())
        put("feather", mask.feather.toDouble())
        put("cornerRadius", mask.cornerRadius.toDouble())
        put("invert", mask.invert)
    }

    private fun decodeMask(obj: JsonObject): MaskConfig = MaskConfig(
        shape = enumOrDefault(obj.str("shape"), MaskShapeType.NONE),
        centerX = obj.dbl("centerX", 0.5).toFloat().coerceIn(-0.2f, 1.2f),
        centerY = obj.dbl("centerY", 0.5).toFloat().coerceIn(-0.2f, 1.2f),
        scaleX = obj.dbl("scaleX", 0.65).toFloat().coerceIn(0.08f, 2.5f),
        scaleY = obj.dbl("scaleY", 0.65).toFloat().coerceIn(0.08f, 2.5f),
        rotationDeg = obj.dbl("rotationDeg", 0.0).toFloat().coerceIn(-180f, 180f),
        feather = obj.dbl("feather", 0.06).toFloat().coerceIn(0f, 0.45f),
        cornerRadius = obj.dbl("cornerRadius", 0.12).toFloat().coerceIn(0f, 0.5f),
        invert = obj.bool("invert", false)
    )

    private fun encodeChromaKey(ck: ChromaKeyConfig): JsonObject = buildJsonObject {
        put("enabled", ck.enabled)
        put("keyColorArgb", ck.keyColorArgb)
        put("intensity", ck.intensity.toDouble())
        put("smoothness", ck.smoothness.toDouble())
        put("spillSuppression", ck.spillSuppression.toDouble())
        put("shadowProtection", ck.shadowProtection.toDouble())
    }

    private fun decodeChromaKey(obj: JsonObject): ChromaKeyConfig = ChromaKeyConfig(
        enabled = obj.bool("enabled", false),
        keyColorArgb = obj.long("keyColorArgb", 0xFF00D148L),
        intensity = obj.dbl("intensity", 0.32).toFloat().coerceIn(0.01f, 1f),
        smoothness = obj.dbl("smoothness", 0.14).toFloat().coerceIn(0f, 1f),
        spillSuppression = obj.dbl("spillSuppression", 0.45).toFloat().coerceIn(0f, 1f),
        shadowProtection = obj.dbl("shadowProtection", 0.20).toFloat().coerceIn(0f, 1f)
    )

    private fun encodeTransform(t: ClipTransformData): JsonObject = buildJsonObject {
        put("baseOffsetX", t.baseOffsetX.toDouble())
        put("baseOffsetY", t.baseOffsetY.toDouble())
        put("baseScale", t.baseScale.toDouble())
        put("baseRotationDeg", t.baseRotationDeg.toDouble())
        put("baseOpacity", t.baseOpacity.toDouble())
        if (t.flipHorizontal) put("flipHorizontal", true)
        if (t.flipVertical) put("flipVertical", true)
        val turns = t.normalizedQuarterTurns()
        if (turns != 0) put("rotateQuarterTurns", turns)
        val safeCrop = t.crop.sanitized()
        if (safeCrop.isCropped() || safeCrop.aspectPreset != CropAspectPreset.ORIGINAL) {
            put("crop", buildJsonObject {
                put("left", safeCrop.left.toDouble())
                put("top", safeCrop.top.toDouble())
                put("right", safeCrop.right.toDouble())
                put("bottom", safeCrop.bottom.toDouble())
                put("aspectPreset", safeCrop.aspectPreset.name)
            })
        }
        if (t.keyframes.isNotEmpty()) {
            put("keyframes", buildJsonArray {
                t.keyframes.sortedBy { it.timeMs }.forEach { kf ->
                    add(buildJsonObject {
                        put("t", kf.timeMs)
                        put("ox", kf.offsetX.toDouble())
                        put("oy", kf.offsetY.toDouble())
                        put("s", kf.scale.toDouble())
                        put("r", kf.rotationDeg.toDouble())
                        put("op", kf.opacity.toDouble())
                        put("e", kf.easing.name)
                    })
                }
            })
        }
    }

    private fun decodeTransform(obj: JsonObject): ClipTransformData {
        val cropObj = obj.obj("crop")
        val crop = if (cropObj == null) {
            CropRectConfig()
        } else {
            CropRectConfig(
                left = cropObj.dbl("left", 0.0).toFloat(),
                top = cropObj.dbl("top", 0.0).toFloat(),
                right = cropObj.dbl("right", 1.0).toFloat(),
                bottom = cropObj.dbl("bottom", 1.0).toFloat(),
                aspectPreset = enumOrDefault(cropObj.str("aspectPreset"), CropAspectPreset.ORIGINAL)
            ).sanitized()
        }
        val kfs = obj.arr("keyframes")?.mapNotNull { el ->
            val ko = el.asObjOrNull() ?: return@mapNotNull null
            TransformKeyframe(
                timeMs = ko.long("t", 0L).coerceAtLeast(0L),
                offsetX = ko.dbl("ox", 0.0).toFloat().coerceIn(-2f, 2f),
                offsetY = ko.dbl("oy", 0.0).toFloat().coerceIn(-2f, 2f),
                scale = ko.dbl("s", 1.0).toFloat().coerceIn(0.05f, 6f),
                rotationDeg = ko.dbl("r", 0.0).toFloat(),
                opacity = ko.dbl("op", 1.0).toFloat().coerceIn(0f, 1f),
                easing = enumOrDefault(ko.str("e"), TransformEasing.EASE_IN_OUT)
            )
        }?.sortedBy { it.timeMs } ?: emptyList()
        return ClipTransformData(
            baseOffsetX = obj.dbl("baseOffsetX", 0.0).toFloat().coerceIn(-2f, 2f),
            baseOffsetY = obj.dbl("baseOffsetY", 0.0).toFloat().coerceIn(-2f, 2f),
            baseScale = obj.dbl("baseScale", 1.0).toFloat().coerceIn(0.05f, 6f),
            baseRotationDeg = obj.dbl("baseRotationDeg", 0.0).toFloat(),
            baseOpacity = obj.dbl("baseOpacity", 1.0).toFloat().coerceIn(0f, 1f),
            flipHorizontal = obj.bool("flipHorizontal", false),
            flipVertical = obj.bool("flipVertical", false),
            rotateQuarterTurns = obj.int("rotateQuarterTurns", 0),
            crop = crop,
            keyframes = kfs
        )
    }

    private fun encodeCanvasBackground(bg: CanvasBackgroundConfig): JsonObject = buildJsonObject {
        put("mode", bg.mode.name)
        put("fitMode", bg.fitMode.name)
        put("solidColorArgb", bg.solidColorArgb)
        put("gradientStartArgb", bg.gradientStartArgb)
        put("gradientEndArgb", bg.gradientEndArgb)
        put("gradientAngleDeg", bg.gradientAngleDeg.toDouble())
        put("blurIntensity", bg.blurIntensity.toDouble())
        put("fitPaddingFraction", bg.fitPaddingFraction.toDouble())
    }

    private fun decodeCanvasBackground(obj: JsonObject): CanvasBackgroundConfig = CanvasBackgroundConfig(
        mode = enumOrDefault(obj.str("mode"), CanvasBackgroundMode.BLACK),
        fitMode = enumOrDefault(obj.str("fitMode"), MainClipFitMode.FILL),
        solidColorArgb = obj.long("solidColorArgb", 0xFF121622L),
        gradientStartArgb = obj.long("gradientStartArgb", CanvasGradientPreset.OCEAN_DEEP.startColorArgb),
        gradientEndArgb = obj.long("gradientEndArgb", CanvasGradientPreset.OCEAN_DEEP.endColorArgb),
        gradientAngleDeg = obj.dbl("gradientAngleDeg", 135.0).toFloat(),
        blurIntensity = obj.dbl("blurIntensity", 0.68).toFloat().coerceIn(0f, 1f),
        fitPaddingFraction = obj.dbl("fitPaddingFraction", 0.0).toFloat().coerceIn(0f, 0.25f)
    )

    private fun kotlinx.serialization.json.JsonElement.asObjOrNull(): JsonObject? = this as? JsonObject

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.str(key: String, default: String = ""): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull ?: default
    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.long(key: String, default: Long): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: default
    private fun JsonObject.int(key: String, default: Int): Int =
        (this[key] as? JsonPrimitive)?.intOrNull ?: default
    private fun JsonObject.dbl(key: String, default: Double): Double =
        (this[key] as? JsonPrimitive)?.doubleOrNull ?: default
    private fun JsonObject.bool(key: String, default: Boolean): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(default)
}
