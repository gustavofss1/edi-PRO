package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.Affine2D
import com.edipro.videoeditor.model.BlendModeType
import com.edipro.videoeditor.model.ClipFadeMath
import com.edipro.videoeditor.model.ClipPlacement
import com.edipro.videoeditor.model.ClipPlacementMath
import com.edipro.videoeditor.model.EvaluatedOverlayAnim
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
import com.edipro.videoeditor.model.SpeedAutomation
import com.edipro.videoeditor.model.TransitionFrame
import com.edipro.videoeditor.model.TransitionFrames
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Tracked object on the canvas at one instant: centre in canvas px, on-screen size factor, on-screen angle, confidence.
 *
 * [scale] is how much bigger the object looks than on the reference (click) frame: the tracked size change times the
 * zoom of the clip itself since then (pose and animation keyframes, Auto-Reframe, transition); 1 without
 * [ParticleTrackData.followScale].
 */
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
 * [ReversePlaybackMath.reframeLookupMs]. `honourReverse = false` gives the android export's timing instead, which
 * plays every clip forwards (it defaults to `pixelSnap`, the flag that already tells the two renderers apart).
 *
 * Placement is [ClipPlacementMath] (crop/flip/turns → FILL/FIT/reframe → pose, or the overlay 45 % box and animation,
 * including the "Tremor Câmera" content motion) and, during a main-track transition, the move, zoom, spin, flip or
 * slicing of the clip's whole frame by the transition ([ClipPlacementMath.transitionFrames]).
 *
 * Everything here is pure and thread-safe. The timeline of a project (clip starts, speed curves, transition windows)
 * is indexed once per [ProjectState] instance, and emitter poses are memoised per emitter, so the particle
 * simulation's per-particle callbacks cost well under a microsecond once warm.
 */
object ParticleTrackResolver {

    /** A clip of the same media found by uri is used only if it shows a time inside the tracked range ± this. */
    const val URI_FALLBACK_TOLERANCE_MS = 500L

    /** How far into the target clip (ms) [resolveHeld] looks for an instant with the target on screen. */
    private val HOLD_SEARCH_MS = longArrayOf(0L, 100L, 400L, 1200L)
    private val HOLD_BOTH_WAYS = longArrayOf(1L, -1L)

    /** A masked-out spot (coverage below this) is not pickable: the click goes to what is visible there. */
    const val PICK_MIN_MASK_COVERAGE = 0.5f

    /** A spot of the picture with less alpha than this (cutout, chroma key, transparent PNG) lets the click through. */
    const val PICK_MIN_ALPHA = 0.5f

    /**
     * An overlay drawn with less opacity than this, or with a blend mode other than normal (a light leak, a texture,
     * a glow), is picked only when there is nothing solid under the click.
     */
    const val PICK_MIN_OVERLAY_OPACITY = 0.35f

    /** During a transition, a clip that makes up less than this share of the clicked pixel is not picked. */
    const val PICK_MIN_TRANSITION_SHARE = 0.05f

    /** The clip's own zoom since the reference frame is kept inside this range (a layer popping in from scale 0). */
    private const val MIN_LAYER_ZOOM = 0.05
    private const val MAX_LAYER_ZOOM = 20.0

    // ------------------------------------------------------------------------------------------------
    // Timing and placement of the clips on screen (public so renderers and the tracking job share them)
    // ------------------------------------------------------------------------------------------------

    /**
     * Media time (ms in the file) a main clip shows at [localMs] after its start, exactly as the desktop decodes it;
     * with [honourReverse] = false, as the android export decodes it (forwards, even for a reversed clip).
     */
    fun mainClipSourceTimeMs(
        project: ProjectState,
        clip: MainClip,
        clipStartMs: Long,
        localMs: Long,
        honourReverse: Boolean = true
    ): Long {
        if (clip.kind != MediaKind.VIDEO) return clip.trimStartMs
        val progress = project.mapOutputToSourceOffsetMs(clip.speedAutomation, clip.rawTrimDurationMs, clipStartMs, localMs)
        return shownSourceTimeMs(progress, clip.rawTrimDurationMs, clip.trimStartMs, clip.trimEndMs, clip.reversed, honourReverse)
    }

    /**
     * Media time an overlay video shows at [localMs] after the item start (an image returns its trim start); with
     * [honourReverse] = false, as the android export decodes it (forwards).
     */
    fun overlaySourceTimeMs(project: ProjectState, item: OverlayItem, localMs: Long, honourReverse: Boolean = true): Long {
        if (item.type != OverlayType.VIDEO) return item.trimStartMs
        val progress = project.mapOutputToSourceOffsetMs(item.speedAutomation, item.rawTrimDurationMs, item.startMs, localMs)
        return shownSourceTimeMs(progress, item.rawTrimDurationMs, item.trimStartMs, item.trimEndMs, item.reversed, honourReverse)
    }

    /** Media time shown for playback progress [progressOffsetMs] (source ms from the trim start, in playback order). */
    private fun shownSourceTimeMs(
        progressOffsetMs: Long,
        rawDurationMs: Long,
        trimStartMs: Long,
        trimEndMs: Long,
        reversed: Boolean,
        honourReverse: Boolean
    ): Long {
        if (honourReverse) {
            val srcOff = ReversePlaybackMath.sourceOffsetMs(progressOffsetMs, rawDurationMs, reversed)
            return ReversePlaybackMath.frameSampleTimeMs(trimStartMs, trimEndMs, srcOff, reversed)
        }
        // VideoExportEngine (android): `safeMin + srcOffsetMs` inside the trim, for every clip.
        val safeMin = minOf(trimStartMs, trimEndMs).coerceAtLeast(0L)
        val safeMax = maxOf(trimStartMs, trimEndMs).coerceAtLeast(safeMin)
        return (safeMin + progressOffsetMs).coerceIn(safeMin, safeMax)
    }

    /**
     * Placement of a main clip at [localMs] (pose, Auto-Reframe at its lookup time, canvas fit, camera shake). The
     * android export ([honourReverse] = false) evaluates Auto-Reframe at [localMs] itself.
     */
    fun mainClipPlacement(
        project: ProjectState,
        clip: MainClip,
        clipStartMs: Long,
        localMs: Long,
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean = pixelSnap
    ): ClipPlacement = mainPlacement(project, clip, clipStartMs, localMs, null, sourceW, sourceH, canvasW, canvasH, pixelSnap, honourReverse)

    private fun mainPlacement(
        project: ProjectState,
        clip: MainClip,
        clipStartMs: Long,
        localMs: Long,
        progressMap: SourceMap?,
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean
    ): ClipPlacement {
        val pose = clip.evaluateTransformAt(localMs)
        val reframe = clip.reframe?.takeIf { it.isMeaningful() }?.let { rf ->
            val lookup = when {
                !honourReverse -> localMs
                progressMap != null && clip.reversed && clip.kind == MediaKind.VIDEO -> {
                    // ReversePlaybackMath.forwardLookupMs, with the indexed speed curve.
                    val raw = clip.rawTrimDurationMs
                    val src = ReversePlaybackMath.sourceOffsetMs(progressMap.offsetMs(localMs), raw, true)
                    clip.speedAutomation.mapSourceToOutputMs(src, raw, project.projectSpeed.baseSpeed)
                }
                else -> ReversePlaybackMath.reframeLookupMs(project, clip, clipStartMs, localMs)
            }
            rf.evaluateAt(lookup)
        }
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
    ): ClipPlacement = overlayPlacement(item, project.effectiveDurationMs(item), localMs, sourceW, sourceH, canvasW, canvasH, pixelSnap)

    private fun overlayPlacement(
        item: OverlayItem,
        effectiveDurationMs: Long,
        localMs: Long,
        sourceW: Int,
        sourceH: Int,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean
    ): ClipPlacement {
        val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, effectiveDurationMs)
        val pose = item.evaluateTransformAt(localMs)
        val fade = ClipFadeMath.videoFadeAlpha(localMs, effectiveDurationMs, item.videoFadeInMs, item.videoFadeOutMs)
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

    // ------------------------------------------------------------------------------------------------
    // Timeline index (one per ProjectState instance)
    // ------------------------------------------------------------------------------------------------

    /**
     * `ProjectState.mapOutputToSourceOffsetMs` for one clip, bit for bit: the same integration steps, accumulated once
     * (the function walks them from the start on every call).
     */
    private class SourceMap(
        private val safeSrc: Long,
        /** Constant speed (clip × project) when there is no curve to integrate. */
        private val speed: Float,
        private val stepSrc: Double,
        /** Output ms before step i (`acc[0] = 0`), exactly as the loop accumulates them; null for a constant speed. */
        private val acc: DoubleArray?,
        private val seg: DoubleArray?
    ) {
        fun offsetMs(localOutputMs: Long): Long {
            val safeOut = localOutputMs.coerceAtLeast(0L)
            val acc = acc
            val seg = seg
            if (acc == null || seg == null) {
                return (safeOut.toDouble() * speed.toDouble()).roundToLong().coerceIn(0L, safeSrc)
            }
            val target = safeOut.toDouble()
            val steps = seg.size
            // The loop returns at the first step i with acc[i] + seg[i] (= acc[i + 1]) >= target.
            if (acc[steps] < target) return safeSrc
            var lo = 1
            var hi = steps
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (acc[mid] >= target) hi = mid else lo = mid + 1
            }
            val i = lo - 1
            val frac = ((target - acc[i]) / seg[i]).coerceIn(0.0, 1.0)
            return ((i + frac) * stepSrc).roundToLong().coerceIn(0L, safeSrc)
        }
    }

    private fun sourceMap(project: ProjectState, speed: SpeedAutomation, rawDurationMs: Long, clipStartMs: Long): SourceMap {
        val safeSrc = rawDurationMs.coerceAtLeast(40L)
        val projectSpeed = project.projectSpeed
        val steps = 120
        val stepSrc = safeSrc.toDouble() / steps.toDouble()
        val acc = DoubleArray(steps + 1)
        val seg = DoubleArray(steps)
        var accOut = 0.0
        if (projectSpeed.isIdentity() || projectSpeed.keyframes.isEmpty()) {
            // SpeedAutomation.mapOutputToSourceMs with the project speed as multiplier.
            val multiplier = if (projectSpeed.isIdentity()) 1.0f else projectSpeed.baseSpeed
            val mult = multiplier.coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
            if (speed.keyframes.isEmpty()) {
                val s = (speed.baseSpeed * mult).coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
                return SourceMap(safeSrc, s, stepSrc, null, null)
            }
            for (i in 0 until steps) {
                val midSrc = ((i + 0.5) * stepSrc).roundToLong()
                val s = (speed.evaluateSpeedAtSource(midSrc) * mult).coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
                val segOut = stepSrc / s.toDouble()
                acc[i] = accOut
                seg[i] = segOut
                accOut += segOut
            }
        } else {
            // The composite clip × project speed curve of ProjectState.mapOutputToSourceOffsetMs.
            for (i in 0 until steps) {
                val midSrc = ((i + 0.5) * stepSrc).toLong()
                val cSpeed = speed.evaluateSpeedAtSource(midSrc)
                val pSpeed = projectSpeed.evaluateSpeedAtSource(clipStartMs + accOut.toLong())
                val s = (cSpeed * pSpeed).coerceIn(SpeedAutomation.MIN_SPEED, SpeedAutomation.MAX_SPEED)
                val segOut = stepSrc / s.toDouble()
                acc[i] = accOut
                seg[i] = segOut
                accOut += segOut
            }
        }
        acc[steps] = accOut
        return SourceMap(safeSrc, 1f, stepSrc, acc, seg)
    }

    /** What the reference (click) frame of a track looked like on screen, for one target clip and render setup. */
    private class ReferenceData(
        val target: Any,
        val tracking: ParticleTrackData,
        val canvasW: Int,
        val canvasH: Int,
        val pixelSnap: Boolean,
        val honourReverse: Boolean,
        val pxPerSourcePx: Double,
        val canvasAngleDeg: Double,
        /** Base size the clicked hand's size on screen gives for a HAND track ([handBaseScale]), else 1. */
        val handScale: Float
    )

    /**
     * Clip starts and durations, transition windows and overlay intervals of one [ProjectState], computed with the
     * same functions as `activeMainClipAt`, `activeTransitionAt` and `activeOverlaysAt` (the tests check every
     * millisecond against them), plus the clips' speed curves.
     */
    private class TimelineIndex(val project: ProjectState) {
        val clips: List<MainClip> = project.mainClips
        val starts: LongArray
        val durations: LongArray
        private val sameAsLast: BooleanArray
        private val trFrom: IntArray
        private val trStart: LongArray
        private val trEnd: LongArray
        /** Running maximum of [trEnd]: sorted, so the first window still open at t is found by bisection. */
        private val trMaxEnd: LongArray
        /** Overlays of the visible tracks in draw order (bottom first). */
        val overlays: Array<OverlayItem>
        val overlayStarts: LongArray
        val overlayDurations: LongArray
        private val overlayEnds: LongArray
        private val mainMaps: Array<SourceMap?>
        private val overlayMaps: Array<SourceMap?>
        val referenceSlots = arrayOfNulls<ReferenceData>(4)
        var referenceNext = 0

        init {
            val n = clips.size
            starts = LongArray(n)
            durations = LongArray(n)
            sameAsLast = BooleanArray(n)
            val last = clips.lastOrNull()
            var cursor = 0L
            for (i in 0 until n) {
                val d = project.effectiveDurationMs(clips[i], cursor)
                starts[i] = cursor
                durations[i] = d
                sameAsLast[i] = clips[i] == last
                cursor += d
            }
            val from = ArrayList<Int>()
            val winStarts = ArrayList<Long>()
            val winEnds = ArrayList<Long>()
            for (i in 0 until n - 1) {
                val tr = clips[i].transitionOut ?: continue
                if (!tr.isActive()) continue
                val fromDur = durations[i]
                val cutMs = starts[i] + fromDur
                val toDur = durations[i + 1]
                val maxHalf = (minOf(fromDur, toDur) - 10L).coerceAtLeast(10L)
                val half = (tr.durationMs / 2L).coerceAtMost(maxHalf).coerceAtLeast(10L)
                val winStart = (cutMs - half).coerceAtLeast(0L)
                val winEnd = cutMs + half
                if (winEnd > winStart) {
                    from.add(i)
                    winStarts.add(winStart)
                    winEnds.add(winEnd)
                }
            }
            trFrom = IntArray(from.size) { from[it] }
            trStart = LongArray(from.size) { winStarts[it] }
            trEnd = LongArray(from.size) { winEnds[it] }
            trMaxEnd = LongArray(from.size)
            var maxEnd = Long.MIN_VALUE
            for (k in trEnd.indices) {
                maxEnd = maxOf(maxEnd, trEnd[k])
                trMaxEnd[k] = maxEnd
            }

            val items = ArrayList<OverlayItem>()
            for (track in project.overlayTracks) {
                if (!track.isVisible) continue
                items.addAll(track.items)
            }
            overlays = items.toTypedArray()
            overlayStarts = LongArray(overlays.size) { overlays[it].startMs }
            overlayDurations = LongArray(overlays.size) { project.effectiveDurationMs(overlays[it]) }
            overlayEnds = LongArray(overlays.size) { overlayStarts[it] + overlayDurations[it] }
            mainMaps = arrayOfNulls(n)
            overlayMaps = arrayOfNulls(overlays.size)
        }

        /** Index of `activeMainClipAt(t)`, or -1. */
        fun mainClipIndexAt(t: Long): Int {
            val n = starts.size
            if (n == 0) return -1
            var lo = 0
            var hi = n - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] <= t) {
                    found = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (found >= 0 && t < starts[found] + durations[found]) {
                // activeMainClipAt returns a clip equal to the last one at its end instant before the next clip.
                val prev = found - 1
                if (prev >= 0 && sameAsLast[prev] && t == starts[prev] + durations[prev]) return prev
                return found
            }
            val lastEnd = starts[n - 1] + durations[n - 1]
            return if (t == lastEnd && lastEnd > 0L) n - 1 else -1
        }

        /** Slot of `activeTransitionAt(t)` in the window arrays, or -1. */
        fun transitionAt(t: Long): Int {
            var lo = 0
            var hi = trStart.size - 1
            var k = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (trStart[mid] <= t) {
                    k = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (k < 0) return -1
            // activeTransitionAt returns the first window holding t: among those starting at or before t (0..k),
            // the first one still open at t, i.e. the first whose running maximum end passes t.
            lo = 0
            hi = k
            var first = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (trMaxEnd[mid] > t) {
                    first = mid
                    hi = mid - 1
                } else {
                    lo = mid + 1
                }
            }
            return first
        }

        fun transitionFromIndex(slot: Int): Int = trFrom[slot]

        fun transitionProgress(slot: Int, t: Long): Float =
            ((t - trStart[slot]).toFloat() / (trEnd[slot] - trStart[slot]).toFloat()).coerceIn(0f, 1f)

        fun overlayActiveAt(j: Int, t: Long): Boolean = t >= overlayStarts[j] && t < overlayEnds[j]

        fun mainMap(i: Int): SourceMap = mainMaps[i] ?: sourceMap(
            project, clips[i].speedAutomation, clips[i].rawTrimDurationMs, starts[i]
        ).also { mainMaps[i] = it }

        fun overlayMap(j: Int): SourceMap = overlayMaps[j] ?: sourceMap(
            project, overlays[j].speedAutomation, overlays[j].rawTrimDurationMs, overlays[j].startMs
        ).also { overlayMaps[j] = it }
    }

    // Test hooks: what the index answers, to check it against the ProjectState functions it replaces.

    internal fun indexedMainClipAt(project: ProjectState, timeMs: Long): Pair<MainClip, Long>? {
        val index = timelineIndex(project)
        val i = index.mainClipIndexAt(timeMs)
        return if (i < 0) null else index.clips[i] to index.starts[i]
    }

    /** (index of the outgoing clip, progress) of the transition at [timeMs], or null. */
    internal fun indexedTransitionAt(project: ProjectState, timeMs: Long): Pair<Int, Float>? {
        val index = timelineIndex(project)
        val slot = index.transitionAt(timeMs)
        return if (slot < 0) null else index.transitionFromIndex(slot) to index.transitionProgress(slot, timeMs)
    }

    internal fun indexedOverlaysAt(project: ProjectState, timeMs: Long): List<OverlayItem> {
        val index = timelineIndex(project)
        return index.overlays.indices.filter { index.overlayActiveAt(it, timeMs) }.map { index.overlays[it] }
    }

    internal fun indexedMainSourceOffsetMs(project: ProjectState, clipIndex: Int, localMs: Long): Long =
        timelineIndex(project).mainMap(clipIndex).offsetMs(localMs)

    internal fun indexedOverlaySourceOffsetMs(project: ProjectState, overlayIndex: Int, localMs: Long): Long =
        timelineIndex(project).overlayMap(overlayIndex).offsetMs(localMs)

    private val indexSlots = arrayOfNulls<TimelineIndex>(4)
    private var indexNext = 0

    /** The index of [project] (by identity: a ProjectState is immutable). Racy but safe: entries are immutable. */
    private fun timelineIndex(project: ProjectState): TimelineIndex {
        for (slot in indexSlots) {
            if (slot != null && slot.project === project) return slot
        }
        val built = TimelineIndex(project)
        indexSlots[indexNext and 3] = built
        indexNext++
        return built
    }

    // ------------------------------------------------------------------------------------------------
    // Clips on screen
    // ------------------------------------------------------------------------------------------------

    /** One video/image clip on screen at a project time; [frame] is its transition frame during a transition. */
    private class Media(
        val index: TimelineIndex,
        val mainIndex: Int,
        val overlayIndex: Int,
        val localMs: Long,
        val frame: TransitionFrame?
    ) {
        val clip: MainClip? = if (mainIndex >= 0) index.clips[mainIndex] else null
        val overlay: OverlayItem? = if (overlayIndex >= 0) index.overlays[overlayIndex] else null
        val isOverlay: Boolean get() = overlay != null
        val target: Any get() = overlay ?: clip!!
        val clipId: String get() = overlay?.id ?: clip!!.id
        val uri: String? get() = overlay?.uriString ?: clip?.uriString
        val isVideo: Boolean get() = overlay?.let { it.type == OverlayType.VIDEO } ?: (clip!!.kind == MediaKind.VIDEO)
        val reversed: Boolean get() = overlay?.reversed ?: clip!!.reversed
        val trimStartMs: Long get() = overlay?.trimStartMs ?: clip!!.trimStartMs
        val trimEndMs: Long get() = overlay?.trimEndMs ?: clip!!.trimEndMs
        val mask: MaskConfig get() = overlay?.mask ?: clip!!.mask
        val durationMs: Long get() = if (overlay != null) index.overlayDurations[overlayIndex] else index.durations[mainIndex]
        /** Timeline start of the clip (project ms). */
        val startMs: Long get() = if (overlay != null) index.overlayStarts[overlayIndex] else index.starts[mainIndex]

        /** Whether the clip shows media time [sourceMs] at some instant: it is inside its trim. An image always does. */
        fun shows(sourceMs: Long): Boolean = !isVideo || sourceMs in minOf(trimStartMs, trimEndMs)..maxOf(trimStartMs, trimEndMs)

        fun contentTransform(): Affine2D? =
            ClipPlacementMath.cameraShakeTransform(overlay?.videoEffect ?: clip!!.videoEffect, localMs)

        fun sourceTimeAt(local: Long, honourReverse: Boolean): Long {
            val o = overlay
            if (o != null) {
                if (o.type != OverlayType.VIDEO) return o.trimStartMs
                val progress = index.overlayMap(overlayIndex).offsetMs(local)
                return shownSourceTimeMs(progress, o.rawTrimDurationMs, o.trimStartMs, o.trimEndMs, o.reversed, honourReverse)
            }
            val c = clip!!
            if (c.kind != MediaKind.VIDEO) return c.trimStartMs
            val progress = index.mainMap(mainIndex).offsetMs(local)
            return shownSourceTimeMs(progress, c.rawTrimDurationMs, c.trimStartMs, c.trimEndMs, c.reversed, honourReverse)
        }

        fun sourceTimeMs(honourReverse: Boolean): Long = sourceTimeAt(localMs, honourReverse)

        /** The clip's own placement at [local] (before any transition move). */
        fun placementAt(local: Long, sw: Int, sh: Int, canvasW: Int, canvasH: Int, pixelSnap: Boolean, honourReverse: Boolean): ClipPlacement {
            val o = overlay
            if (o != null) return overlayPlacement(o, index.overlayDurations[overlayIndex], local, sw, sh, canvasW, canvasH, pixelSnap)
            val c = clip!!
            val map = if (c.kind == MediaKind.VIDEO) index.mainMap(mainIndex) else null
            return mainPlacement(index.project, c, index.starts[mainIndex], local, map, sw, sh, canvasW, canvasH, pixelSnap, honourReverse)
        }

        fun placement(sw: Int, sh: Int, canvasW: Int, canvasH: Int, pixelSnap: Boolean, honourReverse: Boolean): ClipPlacement =
            placementAt(localMs, sw, sh, canvasW, canvasH, pixelSnap, honourReverse)

        /**
         * Whether the clip counts as on screen for tracking. A main clip: the renderer draws it (its pose neither
         * hides nor shrinks it away, and a transition shows its frame). An overlay: its own pose neither hides nor
         * shrinks it away. Its in/out animation and video fade only reveal or hide it for a moment (alpha or scale
         * near 0 on its first and last frames, which the renderer skips), so the emitter keeps following the layer
         * through them instead of jumping to its static pose for those frames; a transition fading or revealing a
         * main clip counts the same way.
         */
        fun onScreenForTracking(placement: ClipPlacement): Boolean {
            val item = overlay ?: return placement.visible && (frame?.drawn ?: true)
            val pose = item.evaluateTransformAt(localMs)
            return pose.opacity > 0.005f && pose.scale > 0.015f
        }

        /** Overlay drawn solid enough to take a click (opacity and blend mode); main clips always are. */
        fun solidForPick(): Boolean {
            val item = overlay ?: return true
            if (item.blendMode != BlendModeType.NORMAL) return false
            val dur = index.overlayDurations[overlayIndex]
            val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, dur)
            val fade = ClipFadeMath.videoFadeAlpha(localMs, dur, item.videoFadeInMs, item.videoFadeOutMs)
            val alpha = item.evaluateTransformAt(localMs).opacity * anim.alphaMul * fade
            return alpha >= PICK_MIN_OVERLAY_OPACITY
        }

        /** Largest shown u (0..1 across the picture) the overlay's wipe-in animation has revealed; 1 = all of it. */
        fun revealedU(): Double {
            val item = overlay ?: return 1.0
            val anim = MotionMath.evaluateOverlayAnimation(item.animation, localMs, index.overlayDurations[overlayIndex])
            val f = anim.revealFraction
            if (f >= 0.999f) return 1.0
            // OverlayFxPixels.revealFromLeftPremultiplied: edge at f * (1 + feather), feather about 8 % of the width;
            // a pixel is at least half revealed up to edge - feather / 2.
            return f * 1.08 - 0.04
        }

        /**
         * First local time this clip shows media time [sourceMs] (the shown time only moves one way: forwards, or
         * backwards for a reversed clip); the nearest end when it never does. 0 for an image.
         */
        fun referenceLocalMs(sourceMs: Long, honourReverse: Boolean): Long {
            if (!isVideo) return 0L
            val last = (durationMs - 1L).coerceAtLeast(0L)
            val backwards = honourReverse && reversed
            fun reached(l: Long): Boolean {
                val s = sourceTimeAt(l, honourReverse)
                return if (backwards) s <= sourceMs else s >= sourceMs
            }
            if (!reached(last)) return last
            var lo = 0L
            var hi = last
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (reached(mid)) hi = mid else lo = mid + 1
            }
            return lo
        }
    }

    private fun isPickableOverlay(item: OverlayItem): Boolean =
        (item.type == OverlayType.IMAGE || item.type == OverlayType.VIDEO) && !item.uriString.isNullOrBlank()

    /** Both clips of the transition in window [slot] at [t], with their clamped local times and frames. */
    private class TransitionMedia(val outgoing: Media, val incoming: Media, val frames: TransitionFrames, val progress: Float)

    private fun transitionMedia(index: TimelineIndex, slot: Int, t: Long, canvasW: Int, canvasH: Int, pixelSnap: Boolean): TransitionMedia {
        val i = index.transitionFromIndex(slot)
        val progress = index.transitionProgress(slot, t)
        val localA = (t - index.starts[i]).coerceIn(0L, (index.durations[i] - 1L).coerceAtLeast(0L))
        val localB = (t - index.starts[i + 1]).coerceIn(0L, (index.durations[i + 1] - 1L).coerceAtLeast(0L))
        val frames = ClipPlacementMath.transitionFrames(index.clips[i].transitionOut!!.type, progress, canvasW, canvasH, pixelSnap)
        return TransitionMedia(
            outgoing = Media(index, i, -1, localA, frames.outgoing),
            incoming = Media(index, i + 1, -1, localB, frames.incoming),
            frames = frames,
            progress = progress
        )
    }

    /** Main clips on screen at [t]: the dominant one first (during a transition, the other one second). */
    private fun activeMainMedia(index: TimelineIndex, t: Long, canvasW: Int, canvasH: Int, pixelSnap: Boolean): List<Media> {
        val slot = index.transitionAt(t)
        if (slot >= 0) {
            val tm = transitionMedia(index, slot, t, canvasW, canvasH, pixelSnap)
            return if (tm.progress < 0.5f) listOf(tm.outgoing, tm.incoming) else listOf(tm.incoming, tm.outgoing)
        }
        val i = index.mainClipIndexAt(t)
        if (i < 0) return emptyList()
        return listOf(Media(index, i, -1, (t - index.starts[i]).coerceAtLeast(0L), null))
    }

    /** Canvas px of source uv ([u], [v]) of a clip with [placement], moved by its transition [frame]. */
    private fun canvasPoint(placement: ClipPlacement, frame: TransitionFrame?, u: Double, v: Double): Pair<Double, Double> {
        val p = placement.canvasPxOfSourceUv(u, v)
        return frame?.map(p.first, p.second) ?: p
    }

    /** On-screen angle of a source-frame direction at source uv ([u], [v]), through the placement and the transition. */
    private fun canvasAngleDeg(placement: ClipPlacement, frame: TransitionFrame?, u: Double, v: Double, sourceAngleDeg: Double): Double {
        if (frame == null) return placement.canvasAngleDegOfSourceAngle(sourceAngleDeg)
        val rad = sourceAngleDeg * PI / 180.0
        val sw = placement.oriented.sourceW.coerceAtLeast(1).toDouble()
        val sh = placement.oriented.sourceH.coerceAtLeast(1).toDouble()
        val (vx, vy) = placement.sourceUvToCanvasPx.mapVector(cos(rad) / sw, sin(rad) / sh)
        val (px, py) = placement.canvasPxOfSourceUv(u, v)
        val (wx, wy) = frame.mapVector(px, py, vx, vy)
        if (abs(wx) < 1e-15 && abs(wy) < 1e-15) return sourceAngleDeg
        return atan2(wy, wx) * 180.0 / PI
    }

    /** Canvas px per source px at source uv ([u], [v]), through the placement and the transition. */
    private fun canvasZoom(placement: ClipPlacement, frame: TransitionFrame?, u: Double, v: Double): Double {
        val k = placement.canvasPxPerSourcePx()
        if (frame == null) return k
        val (px, py) = placement.canvasPxOfSourceUv(u, v)
        return k * frame.localScale(px, py)
    }

    // ------------------------------------------------------------------------------------------------
    // Resolve
    // ------------------------------------------------------------------------------------------------

    /**
     * A resolved track at one instant: the anchor, the turn since the reference frame, the target's presence (0..1) and
     * the base size the clicked hand gives (its size on screen for a HAND track, see [handBaseScale]; else 1), which
     * [emitterPoseAt] applies to an emitter sized by the hand ([ParticleEmitterConfig.sizesByHand]).
     */
    private class Resolved(val anchor: TrackedAnchor, val turnDeg: Float, val presence: Float, val handScale: Float)

    /**
     * Canvas position of the object tracked by [tracking] for emitter [item] at [projectTimeMs]; null when the
     * track is unusable or its target is not on screen (not found, hidden by its own pose, or not drawn by the
     * transition at that instant; an overlay that is just fading or animating in or out still counts as on screen,
     * and so does a clip a transition is fading, zooming or revealing, see `onScreenForTracking`).
     *
     * With [pixelSnap] (the desktop, whose every decode shows the first frame at or after the asked time) the track is
     * read at the frame the clip actually shows ([ParticleTrackData.shownSampleTimeMs]), so the emitter sits on the
     * object in the very frame on screen instead of trailing it by up to a frame; the android timing reads it at the
     * media time itself.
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
        pixelSnap: Boolean,
        honourReverse: Boolean = pixelSnap
    ): TrackedAnchor? = resolveDetailed(project, item, tracking, projectTimeMs, canvasW, canvasH, pixelSnap, honourReverse)?.anchor

    private fun resolveDetailed(
        project: ProjectState,
        item: OverlayItem,
        tracking: ParticleTrackData,
        projectTimeMs: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean
    ): Resolved? {
        if (!tracking.isUsable() || canvasW <= 0 || canvasH <= 0) return null
        val t = projectTimeMs.coerceAtLeast(0L)
        val index = timelineIndex(project)
        val target = findTarget(index, item, tracking, t, canvasW, canvasH, pixelSnap, honourReverse) ?: return null
        val sw = if (tracking.frameWidth > 0 && tracking.frameHeight > 0) tracking.frameWidth else canvasW
        val sh = if (tracking.frameWidth > 0 && tracking.frameHeight > 0) tracking.frameHeight else canvasH
        val placement = target.placement(sw, sh, canvasW, canvasH, pixelSnap, honourReverse)
        if (!target.onScreenForTracking(placement)) return null
        val shownT = target.sourceTimeMs(honourReverse)
        val srcT = if (pixelSnap && target.isVideo) tracking.shownSampleTimeMs(shownT) else shownT
        val sample = tracking.sampleAt(srcT) ?: return null
        val u = sample.x.toDouble()
        val v = sample.y.toDouble()
        val (x, y) = canvasPoint(placement, target.frame, u, v)
        if (!x.isFinite() || !y.isFinite()) return null
        val angle = canvasAngleDeg(placement, target.frame, u, v, sample.angleDeg.toDouble())
        var scale = tracking.scaleAt(srcT)
        var turn = 0f
        var handScale = 1f
        val byHand = tracking.isHandTrack()
        if (tracking.followScale || tracking.followRotation || byHand) {
            val ref = referenceData(target, tracking, sw, sh, canvasW, canvasH, pixelSnap, honourReverse)
            if (tracking.followScale && ref.pxPerSourcePx > 1e-12) {
                val zoom = canvasZoom(placement, target.frame, u, v) / ref.pxPerSourcePx
                if (zoom.isFinite()) scale = (scale * zoom.coerceIn(MIN_LAYER_ZOOM, MAX_LAYER_ZOOM)).toFloat()
            }
            if (tracking.followRotation) turn = wrapDeg((angle - ref.canvasAngleDeg).toFloat())
            handScale = ref.handScale
        }
        val anchor = TrackedAnchor(x = x.toFloat(), y = y.toFloat(), scale = scale, angleDeg = angle.toFloat(), confidence = sample.confidence)
        return Resolved(anchor, turn, tracking.presenceAt(srcT), handScale)
    }

    /**
     * Base size of an emitter locked to a hand: [ParticleTrackData.handBaseScale] of the clicked hand's size on the
     * canvas, i.e. [ParticleTrackData.referenceSize] (short sides of the analysed [sw] × [sh] frame) through a placement
     * of that frame with [pxPerSourcePx] canvas px per frame px (the clip's fit, crop, pose scale, reframe), in short
     * sides of the [canvasW] × [canvasH] canvas. 1 for an OBJECT track.
     */
    private fun handBaseScale(tracking: ParticleTrackData, pxPerSourcePx: Double, sw: Int, sh: Int, canvasW: Int, canvasH: Int): Float {
        if (!tracking.isHandTrack()) return 1f
        val frameShort = minOf(sw, sh).coerceAtLeast(1).toDouble()
        val canvasShort = minOf(canvasW, canvasH).coerceAtLeast(1).toDouble()
        return ParticleTrackData.handBaseScale(tracking.referenceSize.toDouble() * frameShort * pxPerSourcePx / canvasShort)
    }

    /** Timeline span (first and last ms) of a clip showing a track's target: main clip [mainIndex] or overlay [overlayIndex]. */
    private class TargetSpan(val start: Long, val end: Long, val mainIndex: Int, val overlayIndex: Int) {
        /** The clip at [localMs] (its own placement; the reference data does not depend on the instant). */
        fun media(index: TimelineIndex, localMs: Long): Media = Media(index, mainIndex, overlayIndex, localMs, null)
    }

    /**
     * The clip showing the target of [tracking] nearest to [t]: the clip with the target id, else the nearest clip of the
     * same media that shows the tracked range. Null when the project has no such clip any more.
     */
    private fun nearestTargetSpan(index: TimelineIndex, item: OverlayItem, tracking: ParticleTrackData, t: Long): TargetSpan? {
        val uri = tracking.targetUri?.takeIf { it.isNotBlank() }
        var best: TargetSpan? = null
        var bestDist = Long.MAX_VALUE
        var bestById = false
        fun consider(start: Long, durationMs: Long, byId: Boolean, mainIndex: Int, overlayIndex: Int) {
            if (durationMs <= 0L) return
            val end = start + durationMs - 1L
            val dist = abs(t.coerceIn(start, end) - t)
            // A clip with the target id wins over clips found by their media.
            if ((byId && !bestById) || (byId == bestById && dist < bestDist)) {
                best = TargetSpan(start, end, mainIndex, overlayIndex)
                bestDist = dist
                bestById = byId
            }
        }
        if (tracking.targetIsOverlay) {
            for (j in index.overlays.indices) {
                val o = index.overlays[j]
                if (o.id == item.id || !isPickableOverlay(o)) continue
                val byId = o.id == tracking.targetClipId
                if (byId || (uri != null && o.uriString == uri && showsTrackedRange(tracking, o.trimStartMs, o.trimEndMs, o.type == OverlayType.VIDEO))) {
                    consider(index.overlayStarts[j], index.overlayDurations[j], byId, -1, j)
                }
            }
        } else {
            for (i in index.clips.indices) {
                val c = index.clips[i]
                val byId = c.id == tracking.targetClipId
                if (byId || (uri != null && c.uriString == uri && showsTrackedRange(tracking, c.trimStartMs, c.trimEndMs, c.kind == MediaKind.VIDEO))) {
                    consider(index.starts[i], index.durations[i], byId, i, -1)
                }
            }
        }
        return best
    }

    /** True when a clip of the tracked media with this trim shows some of the tracked range (± the fallback tolerance). */
    private fun showsTrackedRange(tracking: ParticleTrackData, trimStartMs: Long, trimEndMs: Long, isVideo: Boolean): Boolean {
        if (!isVideo) return true
        val first = tracking.points.first().sourceTimeMs - URI_FALLBACK_TOLERANCE_MS
        val last = tracking.points.last().sourceTimeMs + URI_FALLBACK_TOLERANCE_MS
        return minOf(trimStartMs, trimEndMs) <= last && maxOf(trimStartMs, trimEndMs) >= first
    }

    /**
     * Where an emitter whose target is not on screen at [t] waits: on the target where it is on screen nearest to [t]
     * (the last instant of the target clip when the clip has ended, its first one when it starts later, a nearby instant
     * when the target is hidden at [t] by its pose or a transition). When there is no such instant, or the project no
     * longer has the target clip, the clicked spot (the reference sample) on the target's frame placed plainly on the
     * canvas (no pose or animation), with the base size of the target clip when the project still has it (so the size
     * does not jump while the target is hidden) or of that plain placement when it does not. Null only when the track
     * has no points.
     */
    private fun resolveHeld(
        project: ProjectState,
        item: OverlayItem,
        tracking: ParticleTrackData,
        t: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean
    ): Resolved? {
        if (!tracking.isUsable() || canvasW <= 0 || canvasH <= 0) return null
        val tc = t.coerceAtLeast(0L)
        val index = timelineIndex(project)
        val span = nearestTargetSpan(index, item, tracking, tc)
        if (span != null) {
            val at = tc.coerceIn(span.start, span.end)
            // Towards the inside of the clip from where it ended or starts; both ways when the target is hidden at t.
            val dir = if (at < tc) -1L else if (at > tc) 1L else 0L
            for (step in HOLD_SEARCH_MS) {
                for (sign in if (dir == 0L) HOLD_BOTH_WAYS else longArrayOf(-dir)) {
                    val probe = at - sign * step
                    if (probe < span.start || probe > span.end || probe == tc) continue
                    resolveDetailed(project, item, tracking, probe, canvasW, canvasH, pixelSnap, honourReverse)?.let { return it }
                }
            }
        }
        val refIdx = referenceSampleIndex(tracking)
        if (refIdx < 0) return null
        val ref = tracking.points[refIdx]
        val sw = if (tracking.frameWidth > 0 && tracking.frameHeight > 0) tracking.frameWidth else canvasW
        val sh = if (tracking.frameWidth > 0 && tracking.frameHeight > 0) tracking.frameHeight else canvasH
        val placement = if (tracking.targetIsOverlay) {
            ClipPlacementMath.overlayMedia(
                sourceW = sw, sourceH = sh, canvasW = canvasW, canvasH = canvasH, pose = EvaluatedTransform(),
                anim = EvaluatedOverlayAnim(), pixelSnap = pixelSnap
            )
        } else {
            ClipPlacementMath.mainClip(
                sourceW = sw, sourceH = sh, canvasW = canvasW, canvasH = canvasH, pose = EvaluatedTransform(), reframe = null,
                fitMode = project.canvasBackground.fitMode, fitPaddingFraction = project.canvasBackground.fitPaddingFraction,
                pixelSnap = pixelSnap
            )
        }
        val (x, y) = placement.canvasPxOfSourceUv(ref.x.toDouble(), ref.y.toDouble())
        if (!x.isFinite() || !y.isFinite()) return null
        val handScale = when {
            !tracking.isHandTrack() -> 1f
            span != null -> referenceData(span.media(index, 0L), tracking, sw, sh, canvasW, canvasH, pixelSnap, honourReverse).handScale
            else -> handBaseScale(tracking, placement.canvasPxPerSourcePx(), sw, sh, canvasW, canvasH)
        }
        return Resolved(
            TrackedAnchor(x.toFloat(), y.toFloat(), 1f, ref.angleDeg, ref.confidence), 0f, tracking.presenceAt(ref.sourceTimeMs), handScale
        )
    }

    private fun findTarget(
        index: TimelineIndex,
        item: OverlayItem,
        tracking: ParticleTrackData,
        t: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean
    ): Media? {
        val uri = tracking.targetUri?.takeIf { it.isNotBlank() }
        if (tracking.targetIsOverlay) {
            var byUri: Media? = null
            for (j in index.overlays.indices.reversed()) {
                val o = index.overlays[j]
                if (o.id == item.id || !isPickableOverlay(o) || !index.overlayActiveAt(j, t)) continue
                if (o.id == tracking.targetClipId) return Media(index, -1, j, (t - o.startMs).coerceAtLeast(0L), null)
                if (byUri == null && uri != null && o.uriString == uri) {
                    val m = Media(index, -1, j, (t - o.startMs).coerceAtLeast(0L), null)
                    if (coversTime(tracking, m, honourReverse)) byUri = m
                }
            }
            return byUri
        }
        val candidates = activeMainMedia(index, t, canvasW, canvasH, pixelSnap)
        candidates.firstOrNull { it.clipId == tracking.targetClipId }?.let { return it }
        if (uri == null) return null
        return candidates.firstOrNull { it.uri == uri && (it.frame?.drawn ?: true) && coversTime(tracking, it, honourReverse) }
    }

    private fun coversTime(tracking: ParticleTrackData, media: Media, honourReverse: Boolean): Boolean {
        if (!media.isVideo) return true
        val first = tracking.points.first().sourceTimeMs
        val last = tracking.points.last().sourceTimeMs
        val s = media.sourceTimeMs(honourReverse)
        return s >= first - URI_FALLBACK_TOLERANCE_MS && s <= last + URI_FALLBACK_TOLERANCE_MS
    }

    /**
     * Zoom, on-screen angle and hand base size of the reference (click) sample, at the first instant a clip shows that
     * sample's media time, with that clip's own placement there (cached per target, track and setup). An OBJECT track
     * measures it on the target clip itself (its nearest end when the clip does not show that time). A HAND track
     * measures it where the user clicked the hand ([clickMedia]): every part of a split video or photo then sizes and
     * turns the effect from the same click, even when the clip's zoom or rotation is animated.
     */
    private fun referenceData(
        target: Media,
        tracking: ParticleTrackData,
        sw: Int,
        sh: Int,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean
    ): ReferenceData {
        val index = target.index
        val key = target.target
        for (r in index.referenceSlots) {
            if (r != null && r.target === key && r.tracking === tracking && r.canvasW == canvasW && r.canvasH == canvasH &&
                r.pixelSnap == pixelSnap && r.honourReverse == honourReverse
            ) return r
        }
        val refIdx = referenceSampleIndex(tracking)
        val refPoint = tracking.points[refIdx.coerceAtLeast(0)]
        val media = if (tracking.isHandTrack()) clickMedia(target, tracking, refPoint.sourceTimeMs) else target
        val refLocal = media.referenceLocalMs(refPoint.sourceTimeMs, honourReverse)
        val placement = media.placementAt(refLocal, sw, sh, canvasW, canvasH, pixelSnap, honourReverse)
        val pxPerSourcePx = placement.canvasPxPerSourcePx()
        val data = ReferenceData(
            target = key,
            tracking = tracking,
            canvasW = canvasW,
            canvasH = canvasH,
            pixelSnap = pixelSnap,
            honourReverse = honourReverse,
            pxPerSourcePx = pxPerSourcePx,
            canvasAngleDeg = placement.canvasAngleDegOfSourceAngle(refPoint.angleDeg.toDouble()),
            handScale = handBaseScale(tracking, pxPerSourcePx, sw, sh, canvasW, canvasH)
        )
        index.referenceSlots[index.referenceNext and 3] = data
        index.referenceNext++
        return data
    }

    /**
     * The clip where the user clicked the hand of a HAND track, whose placement there measures the track's reference
     * frame (the hand's size, zoom and angle on screen at the click): the clicked clip (id
     * [ParticleTrackData.targetClipId]; the first part of a split keeps it) while it is on the timeline and shows the
     * click's media time [clickSourceMs] (a photo shows it at any time); else [target] when it shows it; else the
     * nearest clip on the timeline of the same media and kind that shows it (the other part of a split clip, when the
     * click fell in that part), the first in timeline order on a tie. [target] when none does (that part was deleted):
     * its nearest end then stands for the click. Every part of a split video or photo then measures the same click.
     */
    private fun clickMedia(target: Media, tracking: ParticleTrackData, clickSourceMs: Long): Media {
        val clickedId = tracking.targetClipId
        if (target.clipId == clickedId && target.shows(clickSourceMs)) return target
        val uri = target.uri?.takeIf { it.isNotBlank() } ?: return target
        val index = target.index
        val targetStart = target.startMs
        val targetEnd = targetStart + target.durationMs
        var clicked: Media? = null
        var nearest: Media? = null
        var nearestDist = Long.MAX_VALUE
        fun consider(m: Media, start: Long, durationMs: Long) {
            if (durationMs <= 0L || !m.shows(clickSourceMs)) return
            if (m.clipId == clickedId) {
                clicked = m
                return
            }
            val dist = maxOf(0L, start - targetEnd, targetStart - (start + durationMs))
            if (dist < nearestDist) {
                nearest = m
                nearestDist = dist
            }
        }
        if (target.isOverlay) {
            val type = target.overlay!!.type
            for (j in index.overlays.indices) {
                val o = index.overlays[j]
                if (j == target.overlayIndex || o.type != type || o.uriString != uri) continue
                consider(Media(index, -1, j, 0L, null), index.overlayStarts[j], index.overlayDurations[j])
            }
        } else {
            val kind = target.clip!!.kind
            for (i in index.clips.indices) {
                val c = index.clips[i]
                if (i == target.mainIndex || c.kind != kind || c.uriString != uri) continue
                consider(Media(index, i, -1, 0L, null), index.starts[i], index.durations[i])
            }
        }
        clicked?.let { return it }
        if (target.shows(clickSourceMs)) return target
        return nearest ?: target
    }

    // ------------------------------------------------------------------------------------------------
    // Emitter pose
    // ------------------------------------------------------------------------------------------------

    private class PoseEntry(val localMs: Long, val pose: ParticleEmitterPose)

    /** Memo of one emitter's tracked poses for one project, config and render setup (direct-mapped by time). */
    private class PoseContext(
        val project: ProjectState,
        val item: OverlayItem,
        val config: ParticleEmitterConfig,
        val canvasW: Int,
        val canvasH: Int,
        val pixelSnap: Boolean,
        val honourReverse: Boolean
    ) {
        private val entries = arrayOfNulls<PoseEntry>(POSE_MEMO_SIZE)

        private fun slot(localMs: Long): Int = ((localMs * -7046029254386353131L) ushr (64 - POSE_MEMO_BITS)).toInt()

        fun get(localMs: Long): ParticleEmitterPose? {
            val e = entries[slot(localMs)] ?: return null
            return if (e.localMs == localMs) e.pose else null
        }

        fun put(localMs: Long, pose: ParticleEmitterPose) {
            entries[slot(localMs)] = PoseEntry(localMs, pose)
        }
    }

    private const val POSE_MEMO_BITS = 10
    private const val POSE_MEMO_SIZE = 1 shl POSE_MEMO_BITS

    private val poseContexts = arrayOfNulls<PoseContext>(8)
    private var poseContextNext = 0

    private fun poseContext(
        project: ProjectState,
        item: OverlayItem,
        config: ParticleEmitterConfig,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean
    ): PoseContext {
        for (c in poseContexts) {
            if (c != null && c.project === project && c.item === item && c.config === config && c.canvasW == canvasW &&
                c.canvasH == canvasH && c.pixelSnap == pixelSnap && c.honourReverse == honourReverse
            ) return c
        }
        val built = PoseContext(project, item, config, canvasW, canvasH, pixelSnap, honourReverse)
        poseContexts[poseContextNext and 7] = built
        poseContextNext++
        return built
    }

    /**
     * Emitter pose at item-local [localMs] (the callback the renderers pass to the particle simulation).
     *
     * - Not tracked (or target off screen): the item's own pose, centre `(W*(0.5+0.5*offsetX), H*(0.5+0.5*offsetY))`.
     * - Tracked: the tracked object's canvas position plus the pose offset as a nudge (`offset*0.5*W|H`, offset 0 =
     *   exactly on the object); scale = pose scale × how much bigger the object looks than on the reference (click)
     *   frame ([TrackedAnchor.scale], with [ParticleTrackData.followScale]) × for an emitter sized by a hand
     *   ([ParticleEmitterConfig.sizesByHand]: a HAND track, and not an effect that fills the frame), the base size the
     *   clicked hand's size on screen gives ([ParticleTrackData.handBaseScale]: the hand on the canvas, through the
     *   placement at the click of the clip where it was clicked, against the hand the presets are drawn for; a constant
     *   of the track, so it never jumps in time, and the same on every part of a split clip); for a HAND track the
     *   reference frame is that same click; rotation = pose rotation plus, with [ParticleTrackData.followRotation], how
     *   much the object turned on screen since the reference frame (its own turn and the clip's rotation, mirror or
     *   transition spin).
     *
     * Negative [localMs] (prewarm) follows the object where it was before the item started; when the target is not
     * on screen then, the pose at the item start is used.
     *
     * When the target is not on screen (its clip ended, starts later, was moved away or deleted), the emitter waits on
     * the target where it was last on screen (see [resolveHeld]) instead of jumping to the canvas centre.
     *
     * [ParticleEmitterPose.emission] is the target's presence ([ParticleTrackData.presenceAt]): it eases to 0 while the
     * tracker has lost the target (the emitter stops spawning and its light goes out) and back to 1 when it is found.
     */
    fun emitterPoseAt(
        project: ProjectState,
        item: OverlayItem,
        config: ParticleEmitterConfig,
        localMs: Long,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean = pixelSnap
    ): ParticleEmitterPose {
        val w = canvasW.coerceAtLeast(1)
        val h = canvasH.coerceAtLeast(1)
        val tracking = config.tracking
        if (tracking == null || !tracking.isUsable()) return staticPose(item.evaluateTransformAt(localMs.coerceAtLeast(0L)), w, h)
        val memo = poseContext(project, item, config, w, h, pixelSnap, honourReverse)
        memo.get(localMs)?.let { return it }
        val pose = item.evaluateTransformAt(localMs.coerceAtLeast(0L))
        var r = resolveDetailed(project, item, tracking, item.startMs + localMs, w, h, pixelSnap, honourReverse)
        if (r == null && localMs < 0L) {
            r = resolveDetailed(project, item, tracking, item.startMs, w, h, pixelSnap, honourReverse)
        }
        if (r == null) r = resolveHeld(project, item, tracking, item.startMs + localMs, w, h, pixelSnap, honourReverse)
        val result = if (r != null) {
            val a = r.anchor
            val hand = if (config.sizesByHand()) r.handScale else 1f
            ParticleEmitterPose(
                x = a.x + pose.offsetX * 0.5f * w,
                y = a.y + pose.offsetY * 0.5f * h,
                scale = pose.scale * a.scale * hand,
                rotationDeg = pose.rotationDeg + r.turnDeg,
                opacity = pose.opacity,
                emission = r.presence
            )
        } else {
            staticPose(pose, w, h)
        }
        memo.put(localMs, result)
        return result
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
     * `TrackSmoothing.buildTrackData` gives the clicked sample the only confidence of 1, so it wins every tie (an
     * object that keeps its size). -1 when there are no points.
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
     * whose (unmasked) picture covers the point, else the main clip shown there (during a transition, the one that
     * makes up most of that pixel, through the transition's move or slicing). [sourceSize] gives the raw
     * auto-rotated frame size of a clip id; null = assume the canvas aspect.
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
    ): PickedTarget? = pickTarget(project, projectTimeMs, canvasX, canvasY, canvasW, canvasH, pixelSnap, sourceSize, alphaAt = null)

    /**
     * [pickTarget] that also looks through the picture itself: [alphaAt] gives the alpha (0..1) of a clip's processed
     * picture (cutout, chroma key, the transparency of a PNG frame) at raw source uv; a spot with less than
     * [PICK_MIN_ALPHA] lets the click through to what is under it. An overlay drawn fainter than
     * [PICK_MIN_OVERLAY_OPACITY] or with a blend mode is only picked when nothing solid is under the click.
     */
    fun pickTarget(
        project: ProjectState,
        projectTimeMs: Long,
        canvasX: Float,
        canvasY: Float,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        sourceSize: (String) -> Pair<Int, Int>?,
        alphaAt: ((clipId: String, u: Float, v: Float) -> Float)?,
        honourReverse: Boolean = pixelSnap
    ): PickedTarget? {
        if (canvasW <= 0 || canvasH <= 0) return null
        val t = projectTimeMs.coerceAtLeast(0L)
        val x = canvasX.toDouble()
        val y = canvasY.toDouble()
        val index = timelineIndex(project)
        var faint: PickedTarget? = null
        for (j in index.overlays.indices.reversed()) {
            val o = index.overlays[j]
            if (!isPickableOverlay(o) || !index.overlayActiveAt(j, t)) continue
            val m = Media(index, -1, j, (t - o.startMs).coerceAtLeast(0L), null)
            val hit = hit(m, x, y, canvasW, canvasH, pixelSnap, honourReverse, sourceSize, alphaAt) ?: continue
            if (m.solidForPick()) return hit
            if (faint == null) faint = hit
        }
        return pickMain(index, t, x, y, canvasW, canvasH, pixelSnap, honourReverse, sourceSize, alphaAt) ?: faint
    }

    private fun pickMain(
        index: TimelineIndex,
        t: Long,
        x: Double,
        y: Double,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean,
        sourceSize: (String) -> Pair<Int, Int>?,
        alphaAt: ((String, Float, Float) -> Float)?
    ): PickedTarget? {
        val slot = index.transitionAt(t)
        if (slot < 0) {
            val main = activeMainMedia(index, t, canvasW, canvasH, pixelSnap).firstOrNull() ?: return null
            return hit(main, x, y, canvasW, canvasH, pixelSnap, honourReverse, sourceSize, alphaAt)
        }
        // The clip that makes up most of the clicked pixel first (a clip under a dissolve or a burn still counts
        // while it is a fair part of the picture); the fade colour or backdrop of the transition is never picked.
        val tm = transitionMedia(index, slot, t, canvasW, canvasH, pixelSnap)
        val shareA = tm.frames.shareAt(x, y, incoming = false)
        val shareB = tm.frames.shareAt(x, y, incoming = true)
        val order = if (shareB > shareA) listOf(tm.incoming to shareB, tm.outgoing to shareA) else listOf(tm.outgoing to shareA, tm.incoming to shareB)
        for ((m, share) in order) {
            if (share < PICK_MIN_TRANSITION_SHARE) continue
            hit(m, x, y, canvasW, canvasH, pixelSnap, honourReverse, sourceSize, alphaAt)?.let { return it }
        }
        return null
    }

    private fun hit(
        m: Media,
        x: Double,
        y: Double,
        canvasW: Int,
        canvasH: Int,
        pixelSnap: Boolean,
        honourReverse: Boolean,
        sourceSize: (String) -> Pair<Int, Int>?,
        alphaAt: ((String, Float, Float) -> Float)?
    ): PickedTarget? {
        val uri = m.uri?.takeIf { it.isNotBlank() } ?: return null
        val dims = sourceSize(m.clipId)?.takeIf { it.first > 0 && it.second > 0 } ?: Pair(canvasW, canvasH)
        val p = m.placement(dims.first, dims.second, canvasW, canvasH, pixelSnap, honourReverse)
        if (!p.visible) return null
        // During a transition the clip's frame is moved or sliced first: the frame pixel shown at (x, y).
        val framePx = m.frame?.let { f -> f.unmap(x, y) ?: return null } ?: Pair(x, y)
        val uvO = p.canvasPxToOrientedUvUnbounded(framePx.first, framePx.second) ?: return null
        // Shown uv: where the (camera-shaken) content is drawn; the picture only covers shown uv in [0, 1].
        val shown = m.contentTransform()?.map(uvO.first, uvO.second) ?: uvO
        if (!inUnit(uvO.first, uvO.second) || !inUnit(shown.first, shown.second)) return null
        if (shown.first > m.revealedU()) return null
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
                // The main clip's mask is applied to the posed canvas-size frame (before the transition moves it).
                VisualFxProcessor.evaluateMaskCoverage(
                    nx = pixelIndexNorm(framePx.first / canvasW, canvasW),
                    ny = pixelIndexNorm(framePx.second / canvasH, canvasH),
                    aspectRatio = canvasW.toFloat() / canvasH.toFloat(),
                    mask = m.mask
                )
            }
            if (coverage < PICK_MIN_MASK_COVERAGE) return null
        }
        val (u, v) = p.oriented.orientedUvToSourceUv(uvO.first, uvO.second)
        val su = u.toFloat().coerceIn(0f, 1f)
        val sv = v.toFloat().coerceIn(0f, 1f)
        if (alphaAt != null && alphaAt(m.clipId, su, sv) < PICK_MIN_ALPHA) return null
        return PickedTarget(
            clipId = m.clipId,
            isOverlay = m.isOverlay,
            uri = uri,
            sourceU = su,
            sourceV = sv,
            sourceTimeMs = m.sourceTimeMs(honourReverse),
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
