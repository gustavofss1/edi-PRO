package com.edipro.videoeditor.model

import com.edipro.videoeditor.data.ProjectSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MotionModelsTest {

    @Test
    fun activeTransitionAtEvaluatesWindowAroundCutAndClampsShortClips() {
        val c1 = MainClip(
            id = "c1",
            uriString = "/tmp/c1.mp4",
            displayName = "Clip 1",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 2_000L,
            transitionOut = ClipTransition(ClipTransitionType.DISSOLVE, durationMs = 600L)
        )
        val c2 = MainClip(
            id = "c2",
            uriString = "/tmp/c2.mp4",
            displayName = "Clip 2",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 2_000L
        )
        val state = ProjectState(mainClips = listOf(c1, c2))

        // Cut is at 2000ms, window is [1700ms .. 2300ms)
        assertNull(state.activeTransitionAt(1_650L))
        val startWin = state.activeTransitionAt(1_700L)
        assertNotNull(startWin)
        assertEquals(0.0f, startWin.progress, 0.01f)

        val midWin = state.activeTransitionAt(2_000L)
        assertNotNull(midWin)
        assertEquals(0.5f, midWin.progress, 0.01f)
        assertEquals(0, midWin.fromClipIndex)

        val endWin = state.activeTransitionAt(2_299L)
        assertNotNull(endWin)
        assertTrue(endWin.progress > 0.99f)

        assertNull(state.activeTransitionAt(2_300L))

        // Short clip clamping (500ms clip with 2000ms requested transition -> half <= 490ms)
        val short1 = c1.copy(
            sourceDurationMs = 500L,
            trimEndMs = 500L,
            transitionOut = ClipTransition(ClipTransitionType.WIPE_LEFT, 2_000L)
        )
        val short2 = c2.copy(sourceDurationMs = 500L, trimEndMs = 500L)
        val shortState = ProjectState(mainClips = listOf(short1, short2))
        assertNull(shortState.activeTransitionAt(5L))
        assertNotNull(shortState.activeTransitionAt(500L))
    }

    @Test
    fun motionMathEvaluatesInOutAndLoopAnimationsCorrectly() {
        val fadeInOut = OverlayAnimationConfig(
            inType = OverlayInOutAnimType.FADE,
            inDurationMs = 500L,
            outType = OverlayInOutAnimType.FADE,
            outDurationMs = 500L
        )
        assertEquals(0f, MotionMath.evaluateOverlayAnimation(fadeInOut, 0L, 2_000L).alphaMul, 0.02f)
        assertEquals(1f, MotionMath.evaluateOverlayAnimation(fadeInOut, 1_000L, 2_000L).alphaMul, 0.01f)
        assertTrue(MotionMath.evaluateOverlayAnimation(fadeInOut, 1_900L, 2_000L).alphaMul < 0.5f)
        assertEquals(0f, MotionMath.evaluateOverlayAnimation(fadeInOut, 2_000L, 2_000L).alphaMul, 0.02f)

        // Normalization when inDur + outDur > totalDur
        val overlap = OverlayAnimationConfig(
            inType = OverlayInOutAnimType.POP_BOUNCE,
            inDurationMs = 1_500L,
            outType = OverlayInOutAnimType.SPIN,
            outDurationMs = 1_500L
        )
        val evOverlap = MotionMath.evaluateOverlayAnimation(overlap, 500L, 1_000L)
        assertTrue(evOverlap.scaleMul > 0.5f)

        // Typewriter text reveal
        val typewriter = OverlayAnimationConfig(
            inType = OverlayInOutAnimType.TYPEWRITER,
            inDurationMs = 1_000L
        )
        val halfRatio = MotionMath.evaluateOverlayAnimation(typewriter, 500L, 3_000L).textVisibleRatio
        assertEquals("EdiPR", MotionMath.applyTypewriterText("EdiPRO Tool", halfRatio).take(5))
        assertEquals("EdiPRO Tool", MotionMath.applyTypewriterText("EdiPRO Tool", 1f))

        // Loop spin rotates over time
        val spinLoop = OverlayAnimationConfig(loopType = OverlayLoopAnimType.SPIN_LOOP, loopSpeed = 1.0f)
        assertEquals(90f, MotionMath.evaluateOverlayAnimation(spinLoop, 250L, 2_000L).rotationDeltaDeg, 1f)
    }

    @Test
    fun serializerRoundTripsTransitionsAndAnimationsWithBackwardCompatibility() {
        val state = ProjectState(
            mainClips = listOf(
                MainClip(
                    uriString = "/tmp/1.mp4",
                    displayName = "M1",
                    kind = MediaKind.VIDEO,
                    sourceDurationMs = 3_000L,
                    transitionOut = ClipTransition(ClipTransitionType.GLITCH_RGB, 800L)
                ),
                MainClip(
                    uriString = "/tmp/2.mp4",
                    displayName = "M2",
                    kind = MediaKind.VIDEO,
                    sourceDurationMs = 3_000L
                )
            ),
            overlayTracks = listOf(
                OverlayTrack(
                    name = "Camada 1",
                    items = listOf(
                        OverlayItem(
                            type = OverlayType.TEXT,
                            displayName = "Texto",
                            startMs = 0L,
                            textStyle = TextStyleConfig(text = "Olá!"),
                            animation = OverlayAnimationConfig(
                                inType = OverlayInOutAnimType.POP_BOUNCE,
                                inDurationMs = 450L,
                                outType = OverlayInOutAnimType.SLIDE_UP,
                                outDurationMs = 400L,
                                loopType = OverlayLoopAnimType.PULSE,
                                loopSpeed = 1.4f
                            )
                        )
                    )
                )
            )
        )

        val encoded = ProjectSerializer.toJsonString(state)
        val decoded = ProjectSerializer.fromJsonString(encoded)

        val tr = decoded.mainClips.first().transitionOut
        assertNotNull(tr)
        assertEquals(ClipTransitionType.GLITCH_RGB, tr.type)
        assertEquals(800L, tr.durationMs)
        assertNull(decoded.mainClips[1].transitionOut)

        val anim = decoded.overlayTracks.first().items.first().animation
        assertEquals(OverlayInOutAnimType.POP_BOUNCE, anim.inType)
        assertEquals(450L, anim.inDurationMs)
        assertEquals(OverlayInOutAnimType.SLIDE_UP, anim.outType)
        assertEquals(400L, anim.outDurationMs)
        assertEquals(OverlayLoopAnimType.PULSE, anim.loopType)
        assertEquals(1.4f, anim.loopSpeed, 0.01f)

        // Legacy JSON missing new keys decodes cleanly with default inactive states
        val legacyJson = """{"projectId":"old","projectName":"Antigo","mainClips":[{"uriString":"/a.mp4","displayName":"a","kind":"VIDEO","sourceDurationMs":2000,"trimStartMs":0,"trimEndMs":2000}],"overlayTracks":[{"id":"t1","name":"Camada 1","items":[{"type":"TEXT","displayName":"txt","startMs":0,"sourceDurationMs":2000,"trimStartMs":0,"trimEndMs":2000}]}]}"""
        val legacyDecoded = ProjectSerializer.fromJsonString(legacyJson)
        assertNull(legacyDecoded.mainClips.first().transitionOut)
        assertFalse(legacyDecoded.overlayTracks.first().items.first().animation.isActive())
    }

    @Test
    fun splitPreservesTransitionOutAndSplitsInOutAnimationsProperly() {
        val m1 = MainClip(
            id = "m1",
            uriString = "/tmp/m1.mp4",
            displayName = "Main",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 4_000L,
            transitionOut = ClipTransition(ClipTransitionType.FLASH, 500L)
        )
        val textItem = OverlayItem(
            id = "txt1",
            type = OverlayType.TEXT,
            displayName = "Título",
            startMs = 0L,
            sourceDurationMs = 4_000L,
            trimStartMs = 0L,
            trimEndMs = 4_000L,
            animation = OverlayAnimationConfig(
                inType = OverlayInOutAnimType.ZOOM_IN,
                outType = OverlayInOutAnimType.FADE,
                loopType = OverlayLoopAnimType.FLOAT
            )
        )
        val state = ProjectState(
            mainClips = listOf(m1),
            overlayTracks = listOf(OverlayTrack(id = "tr1", name = "Camada 1", items = listOf(textItem))),
            playheadMs = 2_000L,
            selection = SelectionTarget.MainClipTarget("m1")
        )

        val splitMain = ClipSplitHelper.splitAtPlayhead(state) as SplitOutcome.Success
        assertNull(splitMain.updatedState.mainClips[0].transitionOut)
        assertEquals(ClipTransitionType.FLASH, splitMain.updatedState.mainClips[1].transitionOut?.type)

        val splitOvState = state.copy(selection = SelectionTarget.OverlayItemTarget("tr1", "txt1"))
        val splitOv = ClipSplitHelper.splitAtPlayhead(splitOvState) as SplitOutcome.Success
        val parts = splitOv.updatedState.overlayTracks.first().items
        assertEquals(OverlayInOutAnimType.ZOOM_IN, parts[0].animation.inType)
        assertEquals(OverlayInOutAnimType.NONE, parts[0].animation.outType)
        assertEquals(OverlayLoopAnimType.FLOAT, parts[0].animation.loopType)

        assertEquals(OverlayInOutAnimType.NONE, parts[1].animation.inType)
        assertEquals(OverlayInOutAnimType.FADE, parts[1].animation.outType)
        assertEquals(OverlayLoopAnimType.FLOAT, parts[1].animation.loopType)
    }
}
