package com.edipro.videoeditor.data

import android.content.Context
import com.edipro.videoeditor.model.AspectRatioPreset
import com.edipro.videoeditor.model.AudioClip
import com.edipro.videoeditor.model.BackgroundCutoutData
import com.edipro.videoeditor.model.BgRemovalModelVariant
import com.edipro.videoeditor.model.CutoutBackgroundMode
import com.edipro.videoeditor.model.ExportResolution
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayTrack
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ProjectState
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
import com.edipro.videoeditor.model.TextAlignOption
import com.edipro.videoeditor.model.TextStyleConfig
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.ColorGradePreset
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import com.edipro.videoeditor.model.SuperResModelVariant
import com.edipro.videoeditor.model.VideoEnhanceData
import com.edipro.videoeditor.model.VirtualLight3D
import com.edipro.videoeditor.model.VoiceEffectType
import com.edipro.videoeditor.model.VolumeAutomation
import com.edipro.videoeditor.model.VolumeKeyframe
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Pure JSON serializer/deserializer for full [ProjectState] snapshots (clips, tracks, text styles,
 * volume/speed keyframes, voice FX, SCNet 4-stem data, AI cutouts, and RIFE interpolation cache).
 */
object ProjectSerializer {

    fun toJsonString(state: ProjectState): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("projectId", state.projectId)
        root.put("projectName", state.projectName)
        root.put("createdAtMs", state.createdAtMs)
        root.put("updatedAtMs", state.updatedAtMs)
        root.put("aspectRatio", state.aspectRatio.name)
        root.put("exportResolution", state.exportResolution.name)
        root.put("playheadMs", state.playheadMs)
        root.put("zoomPxPerSec", state.zoomPxPerSec.toDouble())

        root.put("masterVolume", encodeVolume(state.masterVolume))
        root.put("mainTrackVolume", encodeVolume(state.mainTrackVolume))
        root.put("audioTrackVolume", encodeVolume(state.audioTrackVolume))
        root.put("projectSpeed", encodeSpeed(state.projectSpeed))

        root.put("mainClips", JSONArray().apply {
            state.mainClips.forEach { put(encodeMainClip(it)) }
        })
        root.put("audioClips", JSONArray().apply {
            state.audioClips.forEach { put(encodeAudioClip(it)) }
        })
        root.put("overlayTracks", JSONArray().apply {
            state.overlayTracks.forEach { put(encodeOverlayTrack(it)) }
        })
        root.put("beatMarkersMs", JSONArray().apply {
            state.beatMarkersMs.forEach { put(it) }
        })
        return root.toString(2)
    }

    fun fromJsonString(json: String): ProjectState {
        val root = JSONObject(json)
        val projectId = root.optString("projectId").ifBlank { UUID.randomUUID().toString() }
        val projectName = root.optString("projectName", "Projeto").ifBlank { "Projeto" }
        val now = System.currentTimeMillis()
        val createdAtMs = root.optLong("createdAtMs", now)
        val updatedAtMs = root.optLong("updatedAtMs", now)
        val aspectRatio = enumOrDefault(root.optString("aspectRatio"), AspectRatioPreset.PORTRAIT_9_16)
        val exportResolution = enumOrDefault(root.optString("exportResolution"), ExportResolution.FHD_1080)
        val playheadMs = root.optLong("playheadMs", 0L).coerceAtLeast(0L)
        val zoomPxPerSec = root.optDouble("zoomPxPerSec", 68.0).toFloat().coerceIn(28f, 180f)

        val mainClips = mutableListOf<MainClip>()
        val mainArr = root.optJSONArray("mainClips")
        if (mainArr != null) {
            for (i in 0 until mainArr.length()) {
                mainClips.add(decodeMainClip(mainArr.getJSONObject(i)))
            }
        }

        val audioClips = mutableListOf<AudioClip>()
        val audioArr = root.optJSONArray("audioClips")
        if (audioArr != null) {
            for (i in 0 until audioArr.length()) {
                audioClips.add(decodeAudioClip(audioArr.getJSONObject(i)))
            }
        }

        val overlayTracks = mutableListOf<OverlayTrack>()
        val tracksArr = root.optJSONArray("overlayTracks")
        if (tracksArr != null) {
            for (i in 0 until tracksArr.length()) {
                overlayTracks.add(decodeOverlayTrack(tracksArr.getJSONObject(i)))
            }
        }
        if (overlayTracks.isEmpty()) {
            overlayTracks.add(OverlayTrack(id = "layer-default-1", name = "Camada 1"))
        }

        val beatMarkers = mutableListOf<Long>()
        val beatsArr = root.optJSONArray("beatMarkersMs")
        if (beatsArr != null) {
            for (i in 0 until beatsArr.length()) {
                beatMarkers.add(beatsArr.optLong(i, 0L).coerceAtLeast(0L))
            }
        }

        return ProjectState(
            projectId = projectId,
            projectName = projectName,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            aspectRatio = aspectRatio,
            exportResolution = exportResolution,
            mainClips = mainClips,
            audioClips = audioClips,
            overlayTracks = overlayTracks,
            masterVolume = root.optJSONObject("masterVolume")?.let(::decodeVolume) ?: VolumeAutomation(),
            mainTrackVolume = root.optJSONObject("mainTrackVolume")?.let(::decodeVolume) ?: VolumeAutomation(),
            audioTrackVolume = root.optJSONObject("audioTrackVolume")?.let(::decodeVolume) ?: VolumeAutomation(),
            projectSpeed = root.optJSONObject("projectSpeed")?.let(::decodeSpeed) ?: SpeedAutomation(),
            beatMarkersMs = beatMarkers.distinct().sorted(),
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

    private fun encodeVolume(vol: VolumeAutomation): JSONObject = JSONObject().apply {
        put("baseGain", vol.baseGain.toDouble())
        put("isMuted", vol.isMuted)
        put("keyframes", JSONArray().apply {
            vol.keyframes.forEach { kf ->
                put(JSONObject().apply {
                    put("timeMs", kf.timeMs)
                    put("gain", kf.gain.toDouble())
                })
            }
        })
    }

    private fun decodeVolume(obj: JSONObject): VolumeAutomation {
        val kfs = mutableListOf<VolumeKeyframe>()
        val arr = obj.optJSONArray("keyframes")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val k = arr.getJSONObject(i)
                kfs.add(VolumeKeyframe(k.optLong("timeMs", 0L), k.optDouble("gain", 1.0).toFloat()))
            }
        }
        return VolumeAutomation(
            baseGain = obj.optDouble("baseGain", 1.0).toFloat(),
            isMuted = obj.optBoolean("isMuted", false),
            keyframes = kfs.sortedBy { it.timeMs }
        )
    }

    private fun encodeSpeed(speed: SpeedAutomation): JSONObject = JSONObject().apply {
        put("baseSpeed", speed.baseSpeed.toDouble())
        put("keyframes", JSONArray().apply {
            speed.keyframes.forEach { kf ->
                put(JSONObject().apply {
                    put("sourceTimeMs", kf.sourceTimeMs)
                    put("speed", kf.speed.toDouble())
                })
            }
        })
    }

    private fun decodeSpeed(obj: JSONObject): SpeedAutomation {
        val kfs = mutableListOf<SpeedKeyframe>()
        val arr = obj.optJSONArray("keyframes")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val k = arr.getJSONObject(i)
                kfs.add(SpeedKeyframe(k.optLong("sourceTimeMs", 0L), k.optDouble("speed", 1.0).toFloat()))
            }
        }
        return SpeedAutomation(
            baseSpeed = obj.optDouble("baseSpeed", 1.0).toFloat(),
            keyframes = kfs.sortedBy { it.sourceTimeMs }
        )
    }

    private fun encodeTextStyle(style: TextStyleConfig): JSONObject = JSONObject().apply {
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
    }

    private fun decodeTextStyle(obj: JSONObject): TextStyleConfig = TextStyleConfig(
        text = obj.optString("text", "Seu texto aqui"),
        fontId = obj.optString("fontId", "montserrat"),
        textColorArgb = obj.optLong("textColorArgb", 0xFFFFFFFFL),
        strokeColorArgb = obj.optLong("strokeColorArgb", 0xFF000000L),
        strokeWidthDp = obj.optDouble("strokeWidthDp", 2.5).toFloat(),
        backgroundColorArgb = obj.optLong("backgroundColorArgb", 0x00000000L),
        fontSizeSp = obj.optDouble("fontSizeSp", 28.0).toFloat(),
        alignment = enumOrDefault(obj.optString("alignment"), TextAlignOption.CENTER),
        letterSpacingSp = obj.optDouble("letterSpacingSp", 0.5).toFloat(),
        isBold = obj.optBoolean("isBold", false),
        isItalic = obj.optBoolean("isItalic", false),
        shadowEnabled = obj.optBoolean("shadowEnabled", true)
    )

    private fun encodeStem(stem: SeparatedStem): JSONObject = JSONObject().apply {
        put("kind", stem.kind.name)
        put("wavPath", stem.wavPath)
        put("volumeAutomation", encodeVolume(stem.volumeAutomation))
        put("isSolo", stem.isSolo)
    }

    private fun decodeStem(obj: JSONObject, fallbackKind: StemKind): SeparatedStem = SeparatedStem(
        kind = enumOrDefault(obj.optString("kind"), fallbackKind),
        wavPath = obj.optString("wavPath", ""),
        volumeAutomation = obj.optJSONObject("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
        isSolo = obj.optBoolean("isSolo", false)
    )

    private fun encodeStems(stems: StemSeparationData): JSONObject = JSONObject().apply {
        put("modelVariant", stems.modelVariant.name)
        put("keepOriginalAudio", stems.keepOriginalAudio)
        put("vocals", encodeStem(stems.vocals))
        put("drums", encodeStem(stems.drums))
        put("bass", encodeStem(stems.bass))
        put("other", encodeStem(stems.other))
    }

    private fun decodeStems(obj: JSONObject): StemSeparationData = StemSeparationData(
        modelVariant = enumOrDefault(obj.optString("modelVariant"), ScNetModelVariant.SCNET_MOBILE_2_75S),
        keepOriginalAudio = obj.optBoolean("keepOriginalAudio", false),
        vocals = decodeStem(obj.getJSONObject("vocals"), StemKind.VOCALS),
        drums = decodeStem(obj.getJSONObject("drums"), StemKind.DRUMS),
        bass = decodeStem(obj.getJSONObject("bass"), StemKind.BASS),
        other = decodeStem(obj.getJSONObject("other"), StemKind.OTHER)
    )

    private fun encodeCutout(cutout: BackgroundCutoutData): JSONObject = JSONObject().apply {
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
    }

    private fun decodeCutout(obj: JSONObject): BackgroundCutoutData = BackgroundCutoutData(
        modelVariant = enumOrDefault(obj.optString("modelVariant"), BgRemovalModelVariant.RMBG_1_4),
        isVideoSequence = obj.optBoolean("isVideoSequence", false),
        cutoutImagePath = obj.optStringOrNull("cutoutImagePath"),
        blurredImagePath = obj.optStringOrNull("blurredImagePath"),
        frameDir = obj.optStringOrNull("frameDir"),
        frameFps = obj.optInt("frameFps", 12),
        frameCount = obj.optInt("frameCount", 0),
        sourceTrimStartMs = obj.optLong("sourceTrimStartMs", 0L),
        bgMode = enumOrDefault(obj.optString("bgMode"), CutoutBackgroundMode.TRANSPARENT),
        bgColorArgb = obj.optLong("bgColorArgb", 0xFF00D148L),
        bgImageUriString = obj.optStringOrNull("bgImageUriString"),
        edgeSoftness = obj.optDouble("edgeSoftness", 0.25).toFloat()
    )

    private fun encodeRife(rife: RifeInterpolationData): JSONObject = JSONObject().apply {
        put("modelVariant", rife.modelVariant.name)
        put("frameDir", rife.frameDir)
        put("outputFps", rife.outputFps)
        put("frameCount", rife.frameCount)
        put("outputDurationMs", rife.outputDurationMs)
        put("startFrameIndex", rife.startFrameIndex)
    }

    private fun decodeRife(obj: JSONObject): RifeInterpolationData = RifeInterpolationData(
        modelVariant = enumOrDefault(obj.optString("modelVariant"), RifeModelVariant.RIFE_V417_LITE),
        frameDir = obj.optString("frameDir", ""),
        outputFps = obj.optInt("outputFps", 30),
        frameCount = obj.optInt("frameCount", 0),
        outputDurationMs = obj.optLong("outputDurationMs", 0L),
        startFrameIndex = obj.optInt("startFrameIndex", 0).coerceAtLeast(0)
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

    private fun encodeRelight(r: RelightData): JSONObject = JSONObject().apply {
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
        put("lights", JSONArray().apply {
            r.lights.forEach { light ->
                put(JSONObject().apply {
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
                    put("keyframes", JSONArray().apply {
                        light.keyframes.forEach { kf ->
                            put(JSONObject().apply {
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

    private fun decodeRelight(obj: JSONObject): RelightData {
        val lights = mutableListOf<VirtualLight3D>()
        val lArr = obj.optJSONArray("lights")
        if (lArr != null) {
            for (i in 0 until lArr.length()) {
                val lo = lArr.optJSONObject(i) ?: continue
                val kfs = mutableListOf<RelightLightKeyframe>()
                val kArr = lo.optJSONArray("keyframes")
                if (kArr != null) {
                    for (j in 0 until kArr.length()) {
                        val ko = kArr.optJSONObject(j) ?: continue
                        kfs.add(
                            RelightLightKeyframe(
                                timeMs = ko.optLong("timeMs", 0L).coerceAtLeast(0L),
                                x = ko.optDouble("x", 0.35).toFloat().coerceIn(0f, 1f),
                                y = ko.optDouble("y", 0.30).toFloat().coerceIn(0f, 1f),
                                z = ko.optDouble("z", 0.80).toFloat().coerceIn(0.05f, 1.45f),
                                intensity = ko.optDouble("intensity", 1.2).toFloat().coerceIn(0f, 2.5f),
                                radius = ko.optDouble("radius", 0.75).toFloat().coerceIn(0.12f, 1.6f)
                            )
                        )
                    }
                }
                lights.add(
                    VirtualLight3D(
                        id = lo.optString("id").ifBlank { UUID.randomUUID().toString() },
                        name = lo.optString("name", "Luz ${i + 1}"),
                        type = enumOrDefault(lo.optString("type"), RelightLightType.POINT_3D),
                        targetZone = enumOrDefault(lo.optString("targetZone"), RelightTargetZone.FULL_SCENE),
                        colorArgb = lo.optLong("colorArgb", 0xFFFFDFB8L),
                        x = lo.optDouble("x", 0.35).toFloat().coerceIn(0f, 1f),
                        y = lo.optDouble("y", 0.30).toFloat().coerceIn(0f, 1f),
                        z = lo.optDouble("z", 0.80).toFloat().coerceIn(0.05f, 1.45f),
                        intensity = lo.optDouble("intensity", 1.2).toFloat().coerceIn(0f, 2.5f),
                        radius = lo.optDouble("radius", 0.75).toFloat().coerceIn(0.12f, 1.6f),
                        softness = lo.optDouble("softness", 0.48).toFloat().coerceIn(0.05f, 1.0f),
                        enabled = lo.optBoolean("enabled", true),
                        keyframes = kfs.sortedBy { it.timeMs }
                    )
                )
            }
        }
        return RelightData(
            enabled = obj.optBoolean("enabled", true),
            hasAiDepthMap = obj.optBoolean("hasAiDepthMap", false),
            modelVariant = enumOrDefault(obj.optString("modelVariant"), RelightDepthModelVariant.DEPTH_ANYTHING_V2_SMALL_INT8),
            isVideoSequence = obj.optBoolean("isVideoSequence", false),
            depthImagePath = obj.optStringOrNull("depthImagePath"),
            frameDir = obj.optStringOrNull("frameDir"),
            frameFps = obj.optInt("frameFps", 20).coerceIn(12, 30),
            frameCount = obj.optInt("frameCount", 0).coerceAtLeast(0),
            startFrameIndex = obj.optInt("startFrameIndex", 0).coerceAtLeast(0),
            sourceTrimStartMs = obj.optLong("sourceTrimStartMs", 0L).coerceAtLeast(0L),
            ambientLevel = obj.optDouble("ambientLevel", 0.72).toFloat().coerceIn(0.15f, 1.45f),
            depthSplit = obj.optDouble("depthSplit", 0.46).toFloat().coerceIn(0.10f, 0.90f),
            reliefStrength = obj.optDouble("reliefStrength", 1.05).toFloat().coerceIn(0.15f, 3.0f),
            portraitBlur = obj.optDouble("portraitBlur", 0.0).toFloat().coerceIn(0f, 1f),
            lights = lights.ifEmpty { listOf(VirtualLight3D()) }
        )
    }

    private fun encodeMainClip(c: MainClip): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("uriString", c.uriString)
        put("displayName", c.displayName)
        put("kind", c.kind.name)
        put("sourceDurationMs", c.sourceDurationMs)
        put("trimStartMs", c.trimStartMs)
        put("trimEndMs", c.trimEndMs)
        put("volumeAutomation", encodeVolume(c.volumeAutomation))
        put("speedAutomation", encodeSpeed(c.speedAutomation))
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
        put("thumbnailPaths", JSONArray(c.thumbnailPaths))
    }

    private fun decodeMainClip(obj: JSONObject): MainClip {
        val thumbs = mutableListOf<String>()
        val tArr = obj.optJSONArray("thumbnailPaths")
        if (tArr != null) {
            for (i in 0 until tArr.length()) {
                val p = tArr.optString(i)
                if (p.isNotBlank()) thumbs.add(p)
            }
        }
        val kind = enumOrDefault(obj.optString("kind"), MediaKind.VIDEO)
        val sourceDur = obj.optLong("sourceDurationMs", 4000L).coerceAtLeast(100L)
        val maxAllowed = if (kind == MediaKind.IMAGE) maxOf(sourceDur, 60_000L) else sourceDur
        val (safeStart, safeEnd) = sanitizeTrimBounds(
            rawStart = obj.optLong("trimStartMs", 0L),
            rawEnd = obj.optLong("trimEndMs", sourceDur),
            maxDur = maxAllowed
        )
        return MainClip(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            uriString = obj.optString("uriString", ""),
            displayName = obj.optString("displayName", "Clipe"),
            kind = kind,
            sourceDurationMs = sourceDur,
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            volumeAutomation = obj.optJSONObject("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            speedAutomation = obj.optJSONObject("speedAutomation")?.let(::decodeSpeed) ?: SpeedAutomation(),
            rifeFrames = obj.optJSONObject("rifeFrames")?.let(::decodeRife),
            enhancedAudioPath = obj.optStringOrNull("enhancedAudioPath"),
            aiMixAmount = obj.optDouble("aiMixAmount", 1.0).toFloat(),
            aiSpeechBoost = obj.optBoolean("aiSpeechBoost", true),
            voiceEffect = enumOrDefault(obj.optString("voiceEffect"), VoiceEffectType.NONE),
            voiceEffectIntensity = obj.optDouble("voiceEffectIntensity", 0.85).toFloat(),
            voiceEffectAudioPath = obj.optStringOrNull("voiceEffectAudioPath"),
            stems = obj.optJSONObject("stems")?.let(::decodeStems),
            cutout = obj.optJSONObject("cutout")?.let(::decodeCutout),
            relight = obj.optJSONObject("relight")?.let(::decodeRelight),
            enhance = obj.optJSONObject("enhance")?.let(::decodeEnhance),
            reframe = obj.optJSONObject("reframe")?.let(::decodeReframe),
            thumbnailPaths = thumbs
        )
    }

    private fun encodeAudioClip(c: AudioClip): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("uriString", c.uriString)
        put("displayName", c.displayName)
        put("startMs", c.startMs)
        put("sourceDurationMs", c.sourceDurationMs)
        put("trimStartMs", c.trimStartMs)
        put("trimEndMs", c.trimEndMs)
        put("volumeAutomation", encodeVolume(c.volumeAutomation))
        c.enhancedAudioPath?.let { put("enhancedAudioPath", it) }
        put("aiMixAmount", c.aiMixAmount.toDouble())
        put("aiSpeechBoost", c.aiSpeechBoost)
        put("voiceEffect", c.voiceEffect.name)
        put("voiceEffectIntensity", c.voiceEffectIntensity.toDouble())
        c.voiceEffectAudioPath?.let { put("voiceEffectAudioPath", it) }
        c.stems?.let { put("stems", encodeStems(it)) }
        put("waveformPeaks", JSONArray().apply { c.waveformPeaks.forEach { put(it.toDouble()) } })
    }

    private fun decodeAudioClip(obj: JSONObject): AudioClip {
        val peaks = mutableListOf<Float>()
        val pArr = obj.optJSONArray("waveformPeaks")
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                peaks.add(pArr.optDouble(i, 0.2).toFloat())
            }
        }
        val sourceDur = obj.optLong("sourceDurationMs", 4000L).coerceAtLeast(100L)
        val (safeStart, safeEnd) = sanitizeTrimBounds(
            rawStart = obj.optLong("trimStartMs", 0L),
            rawEnd = obj.optLong("trimEndMs", sourceDur),
            maxDur = sourceDur
        )
        return AudioClip(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            uriString = obj.optString("uriString", ""),
            displayName = obj.optString("displayName", "Áudio"),
            startMs = obj.optLong("startMs", 0L).coerceAtLeast(0L),
            sourceDurationMs = sourceDur,
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            volumeAutomation = obj.optJSONObject("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            enhancedAudioPath = obj.optStringOrNull("enhancedAudioPath"),
            aiMixAmount = obj.optDouble("aiMixAmount", 1.0).toFloat(),
            aiSpeechBoost = obj.optBoolean("aiSpeechBoost", true),
            voiceEffect = enumOrDefault(obj.optString("voiceEffect"), VoiceEffectType.NONE),
            voiceEffectIntensity = obj.optDouble("voiceEffectIntensity", 0.85).toFloat(),
            voiceEffectAudioPath = obj.optStringOrNull("voiceEffectAudioPath"),
            stems = obj.optJSONObject("stems")?.let(::decodeStems),
            waveformPeaks = peaks
        )
    }

    private fun encodeOverlayTrack(t: OverlayTrack): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("name", t.name)
        put("isVisible", t.isVisible)
        put("volumeAutomation", encodeVolume(t.volumeAutomation))
        put("items", JSONArray().apply { t.items.forEach { put(encodeOverlayItem(it)) } })
    }

    private fun decodeOverlayTrack(obj: JSONObject): OverlayTrack {
        val items = mutableListOf<OverlayItem>()
        val iArr = obj.optJSONArray("items")
        if (iArr != null) {
            for (i in 0 until iArr.length()) {
                items.add(decodeOverlayItem(iArr.getJSONObject(i)))
            }
        }
        return OverlayTrack(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = obj.optString("name", "Camada"),
            items = items,
            volumeAutomation = obj.optJSONObject("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            isVisible = obj.optBoolean("isVisible", true)
        )
    }

    private fun encodeOverlayItem(item: OverlayItem): JSONObject = JSONObject().apply {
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
    }

    private fun decodeOverlayItem(obj: JSONObject): OverlayItem {
        val type = enumOrDefault(obj.optString("type"), OverlayType.TEXT)
        val sourceDur = obj.optLong("sourceDurationMs", 4000L).coerceAtLeast(100L)
        val maxAllowed = if (type == OverlayType.VIDEO) sourceDur else maxOf(sourceDur, 60_000L)
        val (safeStart, safeEnd) = sanitizeTrimBounds(
            rawStart = obj.optLong("trimStartMs", 0L),
            rawEnd = obj.optLong("trimEndMs", sourceDur),
            maxDur = maxAllowed
        )
        return OverlayItem(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            type = type,
            uriString = obj.optStringOrNull("uriString"),
            displayName = obj.optString("displayName", "Camada"),
            startMs = obj.optLong("startMs", 0L).coerceAtLeast(0L),
            sourceDurationMs = sourceDur,
            trimStartMs = safeStart,
            trimEndMs = safeEnd,
            offsetX = obj.optDouble("offsetX", 0.0).toFloat(),
            offsetY = obj.optDouble("offsetY", 0.0).toFloat(),
            scale = obj.optDouble("scale", 1.0).toFloat(),
            rotationDeg = obj.optDouble("rotationDeg", 0.0).toFloat(),
            opacity = obj.optDouble("opacity", 1.0).toFloat(),
            textStyle = obj.optJSONObject("textStyle")?.let(::decodeTextStyle),
            volumeAutomation = obj.optJSONObject("volumeAutomation")?.let(::decodeVolume) ?: VolumeAutomation(),
            speedAutomation = obj.optJSONObject("speedAutomation")?.let(::decodeSpeed) ?: SpeedAutomation(),
            rifeFrames = obj.optJSONObject("rifeFrames")?.let(::decodeRife),
            enhancedAudioPath = obj.optStringOrNull("enhancedAudioPath"),
            aiMixAmount = obj.optDouble("aiMixAmount", 1.0).toFloat(),
            aiSpeechBoost = obj.optBoolean("aiSpeechBoost", true),
            voiceEffect = enumOrDefault(obj.optString("voiceEffect"), VoiceEffectType.NONE),
            voiceEffectIntensity = obj.optDouble("voiceEffectIntensity", 0.85).toFloat(),
            voiceEffectAudioPath = obj.optStringOrNull("voiceEffectAudioPath"),
            stems = obj.optJSONObject("stems")?.let(::decodeStems),
            cutout = obj.optJSONObject("cutout")?.let(::decodeCutout),
            relight = obj.optJSONObject("relight")?.let(::decodeRelight),
            enhance = obj.optJSONObject("enhance")?.let(::decodeEnhance)
        )
    }

    private fun encodeEnhance(e: VideoEnhanceData): JSONObject = JSONObject().apply {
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
    }

    private fun decodeEnhance(obj: JSONObject): VideoEnhanceData {
        val variantName = obj.optStringOrNull("upscaleVariant")
        val variant = variantName?.let { runCatching { SuperResModelVariant.valueOf(it) }.getOrNull() }
        return VideoEnhanceData(
            enabled = obj.optBoolean("enabled", true),
            preset = enumOrDefault(obj.optString("preset"), ColorGradePreset.ORIGINAL),
            brightness = obj.optDouble("brightness", 0.0).toFloat().coerceIn(-1f, 1f),
            contrast = obj.optDouble("contrast", 0.0).toFloat().coerceIn(-1f, 1f),
            saturation = obj.optDouble("saturation", 0.0).toFloat().coerceIn(-1f, 1f),
            temperature = obj.optDouble("temperature", 0.0).toFloat().coerceIn(-1f, 1f),
            sharpness = obj.optDouble("sharpness", 0.0).toFloat().coerceIn(0f, 1f),
            vignette = obj.optDouble("vignette", 0.0).toFloat().coerceIn(0f, 1f),
            upscaleVariant = variant,
            isVideoSequence = obj.optBoolean("isVideoSequence", false),
            upscaledImagePath = obj.optStringOrNull("upscaledImagePath"),
            frameDir = obj.optStringOrNull("frameDir"),
            frameFps = obj.optInt("frameFps", 12).coerceIn(6, 24),
            frameCount = obj.optInt("frameCount", 0).coerceAtLeast(0),
            sourceTrimStartMs = obj.optLong("sourceTrimStartMs", 0L).coerceAtLeast(0L)
        )
    }

    private fun encodeReframe(r: AutoReframeData): JSONObject = JSONObject().apply {
        put("enabled", r.enabled)
        put("smoothness", r.smoothness.name)
        put("framingMode", r.framingMode.name)
        put("manualZoomBoost", r.manualZoomBoost.toDouble())
        put("facesDetectedFrames", r.facesDetectedFrames)
        put("totalAnalyzedFrames", r.totalAnalyzedFrames)
        put("keyframes", JSONArray().apply {
            r.keyframes.forEach { kf ->
                put(JSONObject().apply {
                    put("t", kf.localOutputTimeMs)
                    put("x", kf.focusX.toDouble())
                    put("y", kf.focusY.toDouble())
                    put("z", kf.zoom.toDouble())
                    put("c", kf.faceConfidence.toDouble())
                })
            }
        })
    }

    private fun decodeReframe(obj: JSONObject): AutoReframeData {
        val kfs = mutableListOf<ReframeKeyframe>()
        val kArr = obj.optJSONArray("keyframes")
        if (kArr != null) {
            for (i in 0 until kArr.length()) {
                val ko = kArr.optJSONObject(i) ?: continue
                kfs.add(
                    ReframeKeyframe(
                        localOutputTimeMs = ko.optLong("t", 0L).coerceAtLeast(0L),
                        focusX = ko.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f),
                        focusY = ko.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f),
                        zoom = ko.optDouble("z", 1.0).toFloat().coerceIn(1f, 2.5f),
                        faceConfidence = ko.optDouble("c", 0.0).toFloat().coerceIn(0f, 1f)
                    )
                )
            }
        }
        return AutoReframeData(
            enabled = obj.optBoolean("enabled", true),
            smoothness = enumOrDefault(obj.optString("smoothness"), ReframeSmoothness.BALANCED),
            framingMode = enumOrDefault(obj.optString("framingMode"), ReframeFramingMode.FOLLOW_FACE),
            manualZoomBoost = obj.optDouble("manualZoomBoost", 1.0).toFloat().coerceIn(1f, 2.2f),
            keyframes = kfs.sortedBy { it.localOutputTimeMs },
            facesDetectedFrames = obj.optInt("facesDetectedFrames", 0).coerceAtLeast(0),
            totalAnalyzedFrames = obj.optInt("totalAnalyzedFrames", 0).coerceAtLeast(0)
        )
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val s = optString(key, "")
        return s.ifBlank { null }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T {
        return runCatching { enumValueOf<T>(name) }.getOrDefault(default)
    }
}

/**
 * Local persistent storage for EdiPRO projects under `filesDir/projects/<projectId>.json`.
 */
class ProjectRepository(context: Context) {

    private val projectsDir: File = File(context.filesDir, "projects").apply { if (!exists()) mkdirs() }

    private fun fileFor(projectId: String): File = File(projectsDir, "${projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.json")

    fun saveProject(state: ProjectState): SavedProjectSummary {
        val stamped = state.copy(updatedAtMs = System.currentTimeMillis())
        val json = ProjectSerializer.toJsonString(stamped)
        val target = fileFor(stamped.projectId)
        val tmp = File(projectsDir, "${target.name}.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return ProjectSerializer.summarize(stamped)
    }

    fun listProjects(): List<SavedProjectSummary> {
        val files = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                val state = ProjectSerializer.fromJsonString(file.readText(Charsets.UTF_8))
                ProjectSerializer.summarize(state)
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    fun loadProject(projectId: String): ProjectState? {
        val file = fileFor(projectId)
        if (!file.exists()) return null
        return runCatching {
            ProjectSerializer.fromJsonString(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun deleteProject(projectId: String) {
        val file = fileFor(projectId)
        if (file.exists()) file.delete()
    }

    fun renameProject(projectId: String, newName: String): SavedProjectSummary? {
        val loaded = loadProject(projectId) ?: return null
        val cleaned = newName.trim().ifBlank { loaded.projectName }
        return saveProject(loaded.copy(projectName = cleaned))
    }

    fun duplicateProject(projectId: String): SavedProjectSummary? {
        val loaded = loadProject(projectId) ?: return null
        val now = System.currentTimeMillis()
        val copy = loaded.copy(
            projectId = UUID.randomUUID().toString(),
            projectName = "${loaded.projectName} (Cópia)",
            createdAtMs = now,
            updatedAtMs = now
        )
        return saveProject(copy)
    }
}

/**
 * Pure timeline insertion helpers for the "Congelar" (Freeze Frame) button on both Main Track
 * and Layer Tracks, enabling deterministic unit testing.
 */
object FreezeFrameHelper {

    const val DEFAULT_FREEZE_DURATION_MS = 3_000L

    /**
     * Inserts a frozen-frame image clip into the Main Track at the exact playhead moment.
     * If the playhead is strictly inside the video clip, splits the video into `[before, freeze, after]`
     * so playback pauses seamlessly on that exact frame and resumes right after.
     */
    fun insertMainTrackFreeze(
        state: ProjectState,
        clipId: String,
        playheadMs: Long,
        exactSourceMs: Long,
        freezeUriString: String,
        freezeThumbPath: String,
        freezeDurationMs: Long = DEFAULT_FREEZE_DURATION_MS
    ): ProjectState {
        val idx = state.mainClips.indexOfFirst { it.id == clipId }
        if (idx < 0) return state
        val clip = state.mainClips[idx]
        val clipStart = state.mainClipStartMs(clip.id)
        val effDur = state.effectiveDurationMs(clip, clipStart)
        val localOutOffset = (playheadMs - clipStart).coerceIn(0L, effDur)
        val safeStart = minOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(clip.trimStartMs, clip.trimEndMs).coerceAtLeast(safeStart)
        val clampedSourceSplit = exactSourceMs.coerceIn(safeStart, safeEnd)

        val freezeClip = MainClip(
            uriString = freezeUriString,
            displayName = "Congelado (${clip.displayName.take(14)})",
            kind = MediaKind.IMAGE,
            sourceDurationMs = freezeDurationMs,
            trimStartMs = 0L,
            trimEndMs = freezeDurationMs,
            thumbnailPaths = listOf(freezeThumbPath)
        )

        val mutable = state.mainClips.toMutableList()
        val canSplit = clampedSourceSplit > safeStart + 80L && clampedSourceSplit < safeEnd - 80L

        if (canSplit) {
            val firstSourceDur = clampedSourceSplit - safeStart
            val secondSourceDur = safeEnd - clampedSourceSplit
            val firstPart = clip.copy(
                trimStartMs = safeStart,
                trimEndMs = clampedSourceSplit,
                speedAutomation = clip.speedAutomation.sliceForSourceRange(0L, firstSourceDur),
                volumeAutomation = clip.volumeAutomation.sliceForClip(0L, localOutOffset),
                stems = clip.stems?.sliceForClip(0L, localOutOffset),
                rifeFrames = clip.rifeFrames?.sliceForOutputRange(0L, localOutOffset),
                relight = clip.relight?.sliceForClip(0L, localOutOffset)
            )
            val secondDuration = (effDur - localOutOffset).coerceAtLeast(40L)
            val secondPart = clip.copy(
                id = UUID.randomUUID().toString(),
                trimStartMs = clampedSourceSplit,
                trimEndMs = safeEnd,
                speedAutomation = clip.speedAutomation.sliceForSourceRange(firstSourceDur, secondSourceDur),
                volumeAutomation = clip.volumeAutomation.sliceForClip(localOutOffset, secondDuration),
                stems = clip.stems?.sliceForClip(localOutOffset, secondDuration),
                rifeFrames = clip.rifeFrames?.sliceForOutputRange(localOutOffset, secondDuration),
                relight = clip.relight?.sliceForClip(localOutOffset, secondDuration)
            )
            mutable[idx] = firstPart
            mutable.add(idx + 1, freezeClip)
            mutable.add(idx + 2, secondPart)
        } else if (clampedSourceSplit <= safeStart + 80L) {
            mutable.add(idx, freezeClip)
        } else {
            mutable.add(idx + 1, freezeClip)
        }

        return state.copy(
            mainClips = mutable,
            selection = SelectionTarget.MainClipTarget(freezeClip.id)
        )
    }

    /**
     * Inserts a frozen-frame image overlay onto the SAME Layer Track where the video item lives,
     * preserving the video's exact on-screen transform (offsetX, offsetY, scale, rotation, opacity).
     */
    fun insertOverlayTrackFreeze(
        state: ProjectState,
        trackId: String,
        itemId: String,
        playheadMs: Long,
        exactSourceMs: Long,
        freezeUriString: String,
        freezeDurationMs: Long = DEFAULT_FREEZE_DURATION_MS
    ): ProjectState {
        val track = state.overlayTracks.firstOrNull { it.id == trackId } ?: return state
        val idx = track.items.indexOfFirst { it.id == itemId }
        if (idx < 0) return state
        val item = track.items[idx]
        val effDur = state.effectiveDurationMs(item)
        val effEnd = item.startMs + effDur
        val localOutOffset = (playheadMs - item.startMs).coerceIn(0L, effDur)
        val safeStart = minOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(0L)
        val safeEnd = maxOf(item.trimStartMs, item.trimEndMs).coerceAtLeast(safeStart)
        val clampedSourceSplit = exactSourceMs.coerceIn(safeStart, safeEnd)
        val canSplit = clampedSourceSplit > safeStart + 80L && clampedSourceSplit < safeEnd - 80L

        val insertStartMs = if (canSplit) {
            playheadMs.coerceIn(item.startMs, effEnd)
        } else if (clampedSourceSplit <= safeStart + 80L) {
            item.startMs
        } else {
            effEnd
        }

        val freezeItem = OverlayItem(
            type = OverlayType.IMAGE,
            uriString = freezeUriString,
            displayName = "Congelado (${item.displayName.take(14)})",
            startMs = insertStartMs,
            sourceDurationMs = freezeDurationMs,
            trimStartMs = 0L,
            trimEndMs = freezeDurationMs,
            offsetX = item.offsetX,
            offsetY = item.offsetY,
            scale = item.scale,
            rotationDeg = item.rotationDeg,
            opacity = item.opacity
        )

        val updatedTracks = state.overlayTracks.map { t ->
            if (t.id != trackId) {
                t
            } else {
                val items = t.items.toMutableList()
                if (canSplit) {
                    val firstSourceDur = clampedSourceSplit - safeStart
                    val secondSourceDur = safeEnd - clampedSourceSplit
                    val firstPart = item.copy(
                        trimStartMs = safeStart,
                        trimEndMs = clampedSourceSplit,
                        speedAutomation = item.speedAutomation.sliceForSourceRange(0L, firstSourceDur),
                        volumeAutomation = item.volumeAutomation.sliceForClip(0L, localOutOffset),
                        stems = item.stems?.sliceForClip(0L, localOutOffset),
                        rifeFrames = item.rifeFrames?.sliceForOutputRange(0L, localOutOffset),
                        relight = item.relight?.sliceForClip(0L, localOutOffset)
                    )
                    val secondDuration = (effDur - localOutOffset).coerceAtLeast(40L)
                    val secondPart = item.copy(
                        id = UUID.randomUUID().toString(),
                        startMs = insertStartMs + freezeDurationMs,
                        trimStartMs = clampedSourceSplit,
                        trimEndMs = safeEnd,
                        speedAutomation = item.speedAutomation.sliceForSourceRange(firstSourceDur, secondSourceDur),
                        volumeAutomation = item.volumeAutomation.sliceForClip(localOutOffset, secondDuration),
                        stems = item.stems?.sliceForClip(localOutOffset, secondDuration),
                        rifeFrames = item.rifeFrames?.sliceForOutputRange(localOutOffset, secondDuration),
                        relight = item.relight?.sliceForClip(localOutOffset, secondDuration)
                    )
                    items[idx] = firstPart
                    items.add(idx + 1, freezeItem)
                    items.add(idx + 2, secondPart)
                } else if (clampedSourceSplit <= safeStart + 80L) {
                    items[idx] = item.copy(startMs = item.startMs + freezeDurationMs)
                    items.add(idx, freezeItem)
                } else {
                    items.add(idx + 1, freezeItem)
                }
                t.copy(items = items)
            }
        }

        return state.copy(
            overlayTracks = updatedTracks,
            selection = SelectionTarget.OverlayItemTarget(trackId, freezeItem.id)
        )
    }
}
