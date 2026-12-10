package com.edipro.videoeditor

import com.edipro.videoeditor.ai.AutoReframeMath
import com.edipro.videoeditor.ai.DetectedFaceBox
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.AutoReframeData
import com.edipro.videoeditor.model.ClipSplitHelper
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.ReframeFramingMode
import com.edipro.videoeditor.model.ReframeKeyframe
import com.edipro.videoeditor.model.ReframeSmoothness
import com.edipro.videoeditor.model.SplitOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class AutoReframeTest {

    @Test
    fun yunetDecoderUnletterboxesMultiScaleDetectionsAndAppliesNms() {
        // 16:9 video letterboxed into 640x640 -> scaledW=640, scaledH=360, padX=0, padY=140
        // Place a face at stride-32 cell (col=15, row=10) -> cx=480 (0.75 in X), cy=320 (center of 140..500 -> 0.50 in Y)
        val cls32 = FloatArray(400)
        val obj32 = FloatArray(400)
        val bbox32 = FloatArray(400 * 4)

        val cellIdx = 10 * 20 + 15
        cls32[cellIdx] = 0.90f
        obj32[cellIdx] = 0.90f
        bbox32[cellIdx * 4 + 0] = 0f // dx
        bbox32[cellIdx * 4 + 1] = 0f // dy
        bbox32[cellIdx * 4 + 2] = ln(3.0).toFloat() // w = 96px
        bbox32[cellIdx * 4 + 3] = ln(3.0).toFloat() // h = 96px

        // Overlapping lower-confidence detection right next to it -> should be suppressed by NMS
        val dupIdx = 10 * 20 + 14
        cls32[dupIdx] = 0.70f
        obj32[dupIdx] = 0.70f
        bbox32[dupIdx * 4 + 0] = 0.8f
        bbox32[dupIdx * 4 + 1] = 0f
        bbox32[dupIdx * 4 + 2] = ln(3.0).toFloat()
        bbox32[dupIdx * 4 + 3] = ln(3.0).toFloat()

        val faces = AutoReframeMath.decodeYuNetOutputs(
            clsByStride = mapOf(32 to cls32),
            objByStride = mapOf(32 to obj32),
            bboxByStride = mapOf(32 to bbox32),
            inputSize = 640,
            padX = 0f,
            padY = 140f,
            scaledSrcW = 640f,
            scaledSrcH = 360f
        )

        assertEquals("NMS should merge duplicate overlapping face box", 1, faces.size)
        assertEquals(0.75f, faces[0].cx, 0.02f)
        assertEquals(0.50f, faces[0].cy, 0.02f)
        assertEquals(0.90f, faces[0].score, 0.01f)
    }

    @Test
    fun primaryFaceTrackerAndMotionFallbackStayLockedOnMainSubject() {
        val mainSpeaker = DetectedFaceBox(0.20f, 0.25f, 0.42f, 0.58f, score = 0.88f)
        val tinyPasserby = DetectedFaceBox(0.82f, 0.40f, 0.88f, 0.50f, score = 0.92f)
        val picked = AutoReframeMath.pickPrimaryTrackedFace(listOf(tinyPasserby, mainSpeaker), prevFocusX = 0.30f, prevFocusY = 0.40f)
        assertEquals(mainSpeaker, picked)

        // Motion fallback on a 64x36 frame with movement on right side (x in 46..56, y in 12..24)
        val w = 64
        val h = 36
        val prev = ByteArray(w * h) { 40.toByte() }
        val cur = prev.copyOf()
        for (y in 12..24) {
            for (x in 46..56) cur[y * w + x] = 190.toByte()
        }
        val centroid = AutoReframeMath.computeMotionCentroid(prev, cur, w, h)
        assertNotNull(centroid)
        assertTrue("Motion centroid X (${centroid!!.first}) should track right side (> 0.70)", centroid.first > 0.70f)
        assertNull("Static frame must return null motion centroid", AutoReframeMath.computeMotionCentroid(prev, prev.copyOf(), w, h))
    }

    @Test
    fun bidirectionalGimbalSmoothingReducesJitterAndFocusCropNeverShowsBlackBars() {
        val jittery = listOf(
            ReframeKeyframe(0L, 0.20f, 0.50f, 1.0f),
            ReframeKeyframe(400L, 0.22f, 0.50f, 1.0f),
            ReframeKeyframe(800L, 0.85f, 0.50f, 1.0f), // 1-frame outlier glitch
            ReframeKeyframe(1200L, 0.24f, 0.50f, 1.0f),
            ReframeKeyframe(1600L, 0.26f, 0.50f, 1.0f)
        )
        val smooth = AutoReframeMath.smoothCameraTrajectory(jittery, ReframeSmoothness.BALANCED)
        assertEquals(jittery.size, smooth.size)
        assertTrue("Single-frame outlier should be heavily damped (${smooth[2].focusX})", smooth[2].focusX < 0.45f)

        // 1920x1080 landscape reframed to 1080x1920 portrait 9:16
        val leftBounds = AutoReframeMath.computeFocusDrawBounds(1920f, 1080f, 1080f, 1920f, focusX = 0.15f, focusY = 0.50f, zoom = 1.0f)
        val rightBounds = AutoReframeMath.computeFocusDrawBounds(1920f, 1080f, 1080f, 1920f, focusX = 0.85f, focusY = 0.50f, zoom = 1.0f)
        // Must always cover full [0..1080] x [0..1920] without any black edges!
        assertTrue(leftBounds.left <= 0.01f && leftBounds.right >= 1079.99f)
        assertTrue(leftBounds.top <= 0.01f && leftBounds.bottom >= 1919.99f)
        assertTrue(rightBounds.left <= 0.01f && rightBounds.right >= 1079.99f)
        assertTrue(rightBounds.top <= 0.01f && rightBounds.bottom >= 1919.99f)
        // Focusing left must shift draw rect further right than focusing right
        assertTrue("Focus left (${leftBounds.left}) must shift image right compared to focus right (${rightBounds.left})", leftBounds.left > rightBounds.left + 500f)
    }

    @Test
    fun reframeEvaluatesSmoothlySlicesOnSplitAndPersistsAcrossJsonSerialization() {
        val reframe = AutoReframeData(
            enabled = true,
            smoothness = ReframeSmoothness.CINEMA_LOCK,
            framingMode = ReframeFramingMode.CLOSEUP_ZOOM,
            manualZoomBoost = 1.25f,
            keyframes = listOf(
                ReframeKeyframe(0L, 0.25f, 0.40f, 1.10f, 0.90f),
                ReframeKeyframe(4_000L, 0.75f, 0.60f, 1.30f, 0.88f)
            ),
            facesDetectedFrames = 10,
            totalAnalyzedFrames = 10
        )

        val mid = reframe.evaluateAt(2_000L)
        assertEquals(0.50f, mid.focusX, 0.01f)
        assertEquals(0.50f, mid.focusY, 0.01f)
        assertEquals(1.20f * 1.25f, mid.zoom, 0.02f)

        val clip = MainClip(
            id = "m1",
            uriString = "content://video/wide",
            displayName = "Podcast.mp4",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 4_000L,
            reframe = reframe
        )
        val state = ProjectState(mainClips = listOf(clip), playheadMs = 2_000L)
        val split = ClipSplitHelper.splitAtPlayhead(state)
        assertTrue(split is SplitOutcome.Success)
        val afterSplit = (split as SplitOutcome.Success).updatedState
        assertEquals(2, afterSplit.mainClips.size)
        // Second half at local t=0 should seamlessly continue at focusX=0.50!
        val secondStartPose = afterSplit.mainClips[1].reframe!!.evaluateAt(0L)
        assertEquals(0.50f, secondStartPose.focusX, 0.02f)

        // JSON persistence round-trip
        val json = ProjectSerializer.toJsonString(afterSplit)
        val restored = ProjectSerializer.fromJsonString(json)
        val restoredRf = restored.mainClips[1].reframe!!
        assertEquals(ReframeSmoothness.CINEMA_LOCK, restoredRf.smoothness)
        assertEquals(ReframeFramingMode.CLOSEUP_ZOOM, restoredRf.framingMode)
        assertEquals(1.25f, restoredRf.manualZoomBoost, 1e-4f)
        assertEquals(0.50f, restoredRf.evaluateAt(0L).focusX, 0.02f)
    }
}
