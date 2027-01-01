package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.Affine2D
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.ClipPlacement
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.EvaluatedTransform
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MaskConfig
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.MotionMath
import com.edipro.videoeditor.model.OverlayItem
import com.edipro.videoeditor.model.OverlayType
import com.edipro.videoeditor.model.ParticleEmitterConfig
import com.edipro.videoeditor.model.ParticleEmitterPose
import com.edipro.videoeditor.model.ParticleTrackData
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReversePlaybackMath
import kotlin.math.abs

/** Tracked object on the canvas at one instant: centre in canvas px, size factor, on-screen angle, confidence. */
data class TrackedAnchor(val x: Float, val y: Float, val scale: Float, val angleDeg: Float, val confidence: Float)

/** Result of the click-to-track pick: the clip under the click and the clicked spot in its media. */
data class PickedTarget(
    val clipId: String,
    val isOverlay: Boolean,
    val uri: String,
    /** Raw auto-rotated source frame, 0..1 (edge convention). */
    val sourceU: Float,
    val sourceV: Float,
    /** Absolute media time shown at the pick instant. */
    val sourceTimeMs: Long,
    /** Source range the clip uses (the range to track). */
    val trimStartMs: Long,
    val trimEndMs: Long
)

/**
 * Puts a tracked particle emitter on the canvas, and does the inverse pick for "Travar em mão/objeto".
 *
 * Timing is the desktop compositor's (`DesktopVideoExportEngine.renderCompositeFrame`, `renderMainClipBufferedImage`,
 * `drawOverlay`): the media time shown by a clip comes from its speed automation (with project speed), reverse and
 * trims; during a transition both clips use their clamped local times; Auto-Reframe is looked up at
 * [ReversePlaybackMath.reframeLookupMs]. Placement is [ClipPlacementMath] (crop/flip/turns → FILL/FIT/reframe → pose,
 * or the overlay 45 % box and animation), including the "Tremor Câmera" content motion.
 *
 * Everything here is pure and thread-safe; a call costs a few microseconds.
 */
object ParticleTrackResolver {

    /** A clip of the same media found by uri is used only if it shows a time inside the tracked range ± this. */
    const val URI_FALLBACK_TOLERANCE_MS = 500L

    /** A masked-out spot (coverage below this) is not pickable: the click goes to what is visible there. */
    const val PICK_MIN_MASK_COVERAGE = 0.5f

    // ------------------------------------------------------------------------------------------------
    // Timing and placement of the clips on screen (public so renderers and the tracking job share them)
    // ------------------------------------------------------------------------------------------------

    /** Media time (ms in the file) a main clip shows at [localMs] after its start, exactly as the desktop decodes it. */
    fun mainClipSourceTimeMs(project: ProjectState, clip: MainClip, clipStartMs: Long, localMs: Long): Long {
        if (clip.kind != MediaKind.VIDEO) return clip.trimStartMs
        val srcOff = ReversePlaybackMath.sourceOffsetMs(
            project.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs),
            clip.rawTrimDurationMs,
            clip.reversed
        )
        return ReversePlaybackMath.frameSampleTimeMs(clip.trimStartMs, clip.trimEndMs, srcOff, clip.reversed)
    }

    /** Media time an overlay video shows at [localMs] after the item start (an image returns its trim start). */
    fun overlaySourceTimeMs(project: ProjectState, item: OverlayItem, localMs: Long): Long {
        if (item.type != OverlayType.VIDEO) return item.trimStartMs
        val srcOff = ReversePlaybackMath.sourceOffsetMs(
            project.mapOutputToSourceOffsetMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs, localMs),
            item.rawTrimDurationMs,
            item.reversed
        )
        return ReversePlaybackMath.frameSampleTimeMs(item.trimStartMs, item.trimEndMs, srcOff, item.reversed)
    }

    /** Placement of a main clip at [localMs] (pose, Auto-Reframe at its lookup time, canvas fit, camera shake). */
    fun mainClipPlacement(
        project: ProjectState,
        clip: MainClip,
        clipStartMs: Long,
        localMs: Long,
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean
    ): ClipPlacement {
        val pose = clip.evaluateTransformAt(localMs)
        val reframe = clip.reframe?.takeIf { it.isMeaningful() }?.evaluateAt(
            ReversePlaybackMath.reframeLookupMs(project, clip, clipStartMs, localMs)
        )
        return ClipPlacementMath.mainClip(
            sourceW = sourceW,
            sourceH = sourceH,
            canvasW = canvasW,
            canvasH = canvasH,
            pose = pose,
            reframe = reframe,
            fitMode = project.canvasBackground.fitMode,
            fitPaddingFraction = project.canvasBackground.fitPaddingFraction,
            pixelSnap = pixelSnap,
            contentTransform = ClipPlacementMath.cameraShakeTransform(clip.videoEffect, localMs)
        )
    }

    /** Placement of overlay media (IMAGE/VIDEO) at [localMs] (pose, animation, video fade, camera shake). */
    fun overlayPlacement(
        project: ProjectState,
        item: OverlayItem,
        localMs: Long,
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean
    ): ClipPlacement {
        val effDur = project.effectiveDurationMs(item)
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, effDur)
        val pose = item.evaluateTransformAt(localMs)
        val fade = ClipFadeMath.videoFadeAlpha(localMs, effDur, item.videoFadeInMs, item.videoFadeOutMs)
        return ClipPlacementMath.overlayMedia(
            sourceW = sourceW,
            sourceH = sourceH,
            canvasW = canvasW,
            canvasH = canvasH,
            pose = pose,
            anim = anim,
            pixelSnap = pixelSnap,
            fadeAlpha = fade,
            contentTransform = ClipPlacementMath.cameraShakeTransform(item.videoEffect, localMs)
        )
    }

    /** One video/image clip on screen at a project time. */
    private class ActiveMedia(
        val clipId: String,
        val isOverlay: Boolean,
        val uri: String?,
        val isVideo: Boolean,
        val localMs: Long,
        val sourceTimeMs: Long,
        val trimStartMs: Long,
        val trimEndMs: Long,
        val mask: MaskConfig,
        val contentTransform: Affine2D?,
        private val mainClip: MainClip?,
        private val clipStartMs: Long,
        private val overlay: OverlayItem?
    ) {
        fun placement(project: ProjectState, sourceW: Int, sourceH: Int, canvasW: Int, canvasH: Int, pixelSnap: Boolean): ClipPlacement =
            if (overlay != null) {
                overlayPlacement(project, overlay, localMs, sourceW, sourceH, canvasW, canvasH, pixelSnap)
            } else {
                mainClipPlacement(project, mainClip!!, clipStartMs, localMs, sourceW, sourceH, canvasW, canvasH, pixelSnap)
            }

        /**
         * Whether the clip counts as on screen for tracking. A main clip: the renderer draws it (its pose neither
         * hides nor shrinks it away). An overlay: its own pose neither hides nor shrinks it away. Its in/out
         * animation and video fade only reveal or hide it for a moment (alpha or scale near 0 on its first and last
         * frames, which the renderer skips), so the emitter keeps following the layer through them instead of
         * jumping to its static pose for those frames.
         */
        fun onScreenForTracking(placement: ClipPlacement): Boolean {
            val item = overlay ?: return placement.visible
            val pose = item.evaluateTransformAt(localMs)
            return pose.opacity > 0.005f && pose.scale > 0.015f
        }
    }

    private fun mainMedia(project: ProjectState, clip: MainClip, clipStartMs: Long, localMs: Long): ActiveMedia =
        ActiveMedia(
            clipId = clip.id,
            isOverlay = false,
            uri = clip.uriString,
            isVideo = clip.kind == MediaKind.VIDEO,
            localMs = localMs,
            sourceTimeMs = mainClipSourceTimeMs(project, clip, clipStartMs, localMs),
            trimStartMs = clip.trimStartMs,
            trimEndMs = clip.trimEndMs,
            mask = clip.mask,
            contentTransform = ClipPlacementMath.cameraShakeTransform(clip.videoEffect, localMs),
            mainClip = clip,
            clipStartMs = clipStartMs,
            overlay = null
        )

    /** Main clips on screen at [timeMs]: the dominant one first (during a transition, the other one second). */
    private fun activeMainMedia(project: ProjectState, timeMs: Long): List<ActiveMedia> {
        val tr = project.activeTransitionAt(timeMs)
        if (tr != null) {
            val localA = (timeMs - tr.fromClipStartMs).coerceIn(0L, (tr.fromClipDurationMs - 1L).coerceAtLeast(0L))
            val localB = (timeMs - tr.toClipStartMs).coerceIn(0L, (tr.toClipDurationMs - 1L).coerceAtLeast(0L))
            val a = mainMedia(project, tr.fromClip, tr.fromClipStartMs, localA)
            val b = mainMedia(project, tr.toClip, tr.toClipStartMs, localB)
            return if (tr.progress < 0.5f) listOf(a, b) else listOf(b, a)
        }
        val active = project.activeMainClipAt(timeMs) ?: return emptyList()
        val localMs = (timeMs - active.second).coerceAtLeast(0L)
        return listOf(mainMedia(project, active.first, active.second, localMs))
    }

    /** Overlay media (IMAGE/VIDEO with a uri) on screen at [timeMs], topmost first. */
    private fun activeOverlayMedia(project: ProjectState, timeMs: Long, excludeId: String?): List<ActiveMedia> {
        val out = ArrayList<ActiveMedia>()
        val active = project.activeOverlaysAt(timeMs)
        for (i in active.indices.reversed()) {
            val item = active[i].second
            if (item.id == excludeId) continue
            if (item.type != OverlayType.IMAGE && item.type != OverlayType.VIDEO) continue
            val uri = item.uriString?.takeIf { it.isNotBlank() } ?: continue
            val localMs = (timeMs - item.startMs).coerceAtLeast(0L)
            out.add(
                ActiveMedia(
                    clipId = item.id,
                    isOverlay = true,
                    uri = uri,
                    isVideo = item.type == OverlayType.VIDEO,
                    localMs = localMs,
                    sourceTimeMs = overlaySourceTimeMs(project, item, localMs),
                    trimStartMs = item.trimStartMs,
                    trimEndMs = item.trimEndMs,
                    mask = item.mask,
                    contentTransform = ClipPlacementMath.cameraShakeTransform(item.videoEffect, localMs),
                    mainClip = null,
                    clipStartMs = item.startMs,
                    overlay = item
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------------------------------------
    // Resolve
    // ------------------------------------------------------------------------------------------------

    private class Resolved(val anchor: TrackedAnchor, val placement: ClipPlacement)

    /**
     * Canvas position of the object tracked by [tracking] for emitter [item] at [projectTimeMs]; null when the
     * track is unusable or its target is not on screen (not found, or hidden by its own pose at that instant; an
     * overlay that is just fading or animating in or out still counts as on screen, see `onScreenForTracking`).
     *
     * The target is the clip with id [ParticleTrackData.targetClipId] among the clips on screen (main clip or
     * overlay media, per [ParticleTrackData.targetIsOverlay]); failing that, a clip of the same kind showing
     * [ParticleTrackData.targetUri] at a media time inside the tracked range (±[URI_FALLBACK_TOLERANCE_MS]).
     */
    fun resolve(
        project: ProjectState,
        item: OverlayItem,
        tracking: ParticleTrackData,
        projectTimeMs: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean
    ): TrackedAnchor? = resolveDetailed(project, item, tracking, projectTimeMs, canvasW, canvasH, pixelSnap)?.anchor

    private fun resolveDetailed(
        project: ProjectState,
        item: OverlayItem,
        tracking: ParticleTrackData,
        projectTimeMs: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean
    ): Resolved? {
        if (!tracking.isUsable() || canvasW <= 0 || canvasH <= 0) return null
        val t = projectTimeMs.coerceAtLeast(0L)
        val candidates = if (tracking.targetIsOverlay) {
            activeOverlayMedia(project, t, excludeId = item.id)
        } else {
            activeMainMedia(project, t)
        }
        if (candidates.isEmpty()) return null
        val target = candidates.firstOrNull { it.clipId == tracking.targetClipId }
            ?: tracking.targetUri?.takeIf { it.isNotBlank() }?.let { uri ->
                candidates.firstOrNull { it.uri == uri && coversTime(tracking, it) }
            }
            ?: return null
        val sw = if (tracking.frameWidth > 0 && tracking.frameHeight > 0) tracking.frameWidth else canvasW
        val sh = if (tracking.frameWidth > 0 && tracking.frameHeight > 0) tracking.frameHeight else canvasH
        val placement = target.placement(project, sw, sh, canvasW, canvasH, pixelSnap)
        if (!target.onScreenForTracking(placement)) return null
        val sample = tracking.sampleAt(target.sourceTimeMs) ?: return null
        val (x, y) = placement.canvasPxOfSourceUv(sample.x.toDouble(), sample.y.toDouble())
        if (!x.isFinite() || !y.isFinite()) return null
        val angle = placement.canvasAngleDegOfSourceAngle(sample.angleDeg.toDouble())
        val anchor = TrackedAnchor(
            x = x.toFloat(),
            y = y.toFloat(),
            scale = tracking.scaleAt(target.sourceTimeMs),
            angleDeg = angle.toFloat(),
            confidence = sample.confidence
        )
        return Resolved(anchor, placement)
    }

    private fun coversTime(tracking: ParticleTrackData, media: ActiveMedia): Boolean {
        if (!media.isVideo) return true
        val first = tracking.points.first().sourceTimeMs
        val last = tracking.points.last().sourceTimeMs
        return media.sourceTimeMs >= first - URI_FALLBACK_TOLERANCE_MS && media.sourceTimeMs <= last + URI_FALLBACK_TOLERANCE_MS
    }

    // ------------------------------------------------------------------------------------------------
    // Emitter pose
    // ------------------------------------------------------------------------------------------------

    /**
     * Emitter pose at item-local [localMs] (the callback the renderers pass to the particle simulation).
     *
     * - Not tracked (or target off screen): the item's own pose, centre `(W*(0.5+0.5*offsetX), H*(0.5+0.5*offsetY))`.
     * - Tracked: the tracked object's canvas position plus the pose offset as a nudge (`offset*0.5*W|H`, offset 0 =
     *   exactly on the object); scale = pose scale × tracked size factor; rotation = pose rotation plus, with
     *   [ParticleTrackData.followRotation], how much the object turned since the reference (click) sample.
     *
     * Negative [localMs] (prewarm) follows the object where it was before the item started; when the target is not
     * on screen then, the pose at the item start is used.
     */
    fun emitterPoseAt(
        project: ProjectState,
        item: OverlayItem,
        config: ParticleEmitterConfig,
        localMs: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean
    ): ParticleEmitterPose {
        val w = canvasW.coerceAtLeast(1)
        val h = canvasH.coerceAtLeast(1)
        val pose = item.evaluateTransformAt(localMs.coerceAtLeast(0L))
        val tracking = config.tracking
        if (tracking != null && tracking.isUsable()) {
            var r = resolveDetailed(project, item, tracking, item.startMs + localMs, w, h, pixelSnap)
            if (r == null && localMs < 0L) {
                r = resolveDetailed(project, item, tracking, item.startMs, w, h, pixelSnap)
            }
            if (r != null) {
                val a = r.anchor
                val turn = if (tracking.followRotation) {
                    val refCanvas = r.placement.canvasAngleDegOfSourceAngle(referenceAngleDeg(tracking).toDouble())
                    wrapDeg(a.angleDeg - refCanvas.toFloat())
                } else 0f
                return ParticleEmitterPose(
                    x = a.x + pose.offsetX * 0.5f * w,
                    y = a.y + pose.offsetY * 0.5f * h,
                    scale = pose.scale * a.scale,
                    rotationDeg = pose.rotationDeg + turn,
                    opacity = pose.opacity
                )
            }
        }
        return staticPose(pose, w, h)
    }

    /** The untracked emitter pose for an evaluated item transform. */
    fun staticPose(pose: EvaluatedTransform, canvasW: Int, canvasH: Int): ParticleEmitterPose =
        ParticleEmitterPose(
            x = canvasW * (0.5f + 0.5f * pose.offsetX),
            y = canvasH * (0.5f + 0.5f * pose.offsetY),
            scale = pose.scale,
            rotationDeg = pose.rotationDeg,
            opacity = pose.opacity
        )

    /**
     * Index of the reference (click) sample: the one whose size is closest to [ParticleTrackData.referenceSize]
     * (the tracking job stores the clicked sample's size there), preferring higher confidence, then the earliest.
     * -1 when there are no points.
     */
    fun referenceSampleIndex(tracking: ParticleTrackData): Int {
        val pts = tracking.points
        if (pts.isEmpty()) return -1
        var best = 0
        var bestDiff = abs(pts[0].size - tracking.referenceSize)
        for (i in 1 until pts.size) {
            val diff = abs(pts[i].size - tracking.referenceSize)
            if (diff < bestDiff - 1e-7f || (abs(diff - bestDiff) <= 1e-7f && pts[i].confidence > pts[best].confidence)) {
                best = i
                bestDiff = diff
            }
        }
        return best
    }

    private class RefAngleCache(val tracking: ParticleTrackData, val angleDeg: Float)

    private var refAngleCache: RefAngleCache? = null

    /** Source-frame angle of the reference sample (cached for the last track asked, by identity). */
    fun referenceAngleDeg(tracking: ParticleTrackData): Float {
        val cached = refAngleCache
        if (cached != null && cached.tracking === tracking) return cached.angleDeg
        val idx = referenceSampleIndex(tracking)
        val angle = if (idx >= 0) tracking.points[idx].angleDeg else 0f
        refAngleCache = RefAngleCache(tracking, angle)
        return angle
    }

    private fun wrapDeg(d: Float): Float {
        var x = d % 360f
        if (x > 180f) x -= 360f
        if (x <= -180f) x += 360f
        return x
    }

    // ------------------------------------------------------------------------------------------------
    // Pick
    // ------------------------------------------------------------------------------------------------

    /**
     * The clip under canvas point ([canvasX], [canvasY]) at [projectTimeMs]: the topmost visible overlay video/image
     * whose (unmasked) picture covers the point, else the main clip on screen (the dominant one during a transition).
     * [sourceSize] gives the raw auto-rotated frame size of a clip id; null = assume the canvas aspect.
     */
    fun pickTarget(
        project: ProjectState,
        projectTimeMs: Long,
        canvasX: Float,
        canvasY: Float,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        sourceSize: (String) -> Pair<Int, Int>?
    ): PickedTarget? {
        if (canvasW <= 0 || canvasH <= 0) return null
        val t = projectTimeMs.coerceAtLeast(0L)
        val x = canvasX.toDouble()
        val y = canvasY.toDouble()
        for (m in activeOverlayMedia(project, t, excludeId = null)) {
            hit(project, m, x, y, canvasW, canvasH, pixelSnap, sourceSize)?.let { return it }
        }
        val main = activeMainMedia(project, t).firstOrNull() ?: return null
        return hit(project, main, x, y, canvasW, canvasH, pixelSnap, sourceSize)
    }

    private fun hit(
        project: ProjectState,
        m: ActiveMedia,
        x: Double,
        y: Double,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        sourceSize: (String) -> Pair<Int, Int>?
    ): PickedTarget? {
        val uri = m.uri?.takeIf { it.isNotBlank() } ?: return null
        val dims = sourceSize(m.clipId)?.takeIf { it.first > 0 && it.second > 0 } ?: Pair(canvasW, canvasH)
        val p = m.placement(project, dims.first, dims.second, canvasW, canvasH, pixelSnap)
        if (!p.visible) return null
        val uvO = p.canvasPxToOrientedUvUnbounded(x, y) ?: return null
        // Shown uv: where the (camera-shaken) content is drawn; the picture only covers shown uv in [0, 1].
        val shown = m.contentTransform?.map(uvO.first, uvO.second) ?: uvO
        if (!inUnit(uvO.first, uvO.second) || !inUnit(shown.first, shown.second)) return null
        if (m.mask.isActive()) {
            val coverage = if (m.isOverlay) {
                val wo = p.oriented.orientedW
                val ho = p.oriented.orientedH
                VisualFxProcessor.evaluateMaskCoverage(
                    nx = pixelIndexNorm(shown.first, wo),
                    ny = pixelIndexNorm(shown.second, ho),
                    aspectRatio = wo.toFloat() / ho.coerceAtLeast(1).toFloat(),
                    mask = m.mask
                )
            } else {
                // The main clip's mask is applied to the posed canvas-size image.
                VisualFxProcessor.evaluateMaskCoverage(
                    nx = pixelIndexNorm(x / canvasW, canvasW),
                    ny = pixelIndexNorm(y / canvasH, canvasH),
                    aspectRatio = canvasW.toFloat() / canvasH.toFloat(),
                    mask = m.mask
                )
            }
            if (coverage < PICK_MIN_MASK_COVERAGE) return null
        }
        val (u, v) = p.oriented.orientedUvToSourceUv(uvO.first, uvO.second)
        return PickedTarget(
            clipId = m.clipId,
            isOverlay = m.isOverlay,
            uri = uri,
            sourceU = u.toFloat().coerceIn(0f, 1f),
            sourceV = v.toFloat().coerceIn(0f, 1f),
            sourceTimeMs = m.sourceTimeMs,
            trimStartMs = m.trimStartMs,
            trimEndMs = m.trimEndMs
        )
    }

    private fun inUnit(u: Double, v: Double): Boolean {
        val eps = 1e-9
        return u >= -eps && u <= 1.0 + eps && v >= -eps && v <= 1.0 + eps
    }

    /** Edge uv -> the `x/(n-1)` pixel-index convention the mask renderer uses. */
    private fun pixelIndexNorm(u: Double, n: Int): Float =
        if (n > 1) ((u * n - 0.5) / (n - 1)).toFloat() else u.toFloat()
}
