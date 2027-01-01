package com.edipro.videoeditor.model

import com.edipro.videoeditor.ai.OverlayFxPixels
import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.fonts.SharedFontRegistry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TextAnimationPackTest {

    private val newInOut = listOf(
        OverlayInOutAnimType.BLUR,
        OverlayInOutAnimType.WIPE_REVEAL,
        OverlayInOutAnimType.DROP_BOUNCE,
        OverlayInOutAnimType.FLIP_3D,
        OverlayInOutAnimType.STRETCH,
        OverlayInOutAnimType.RISE_FADE,
        OverlayInOutAnimType.LETTER_POP
    )

    private fun inOut(type: OverlayInOutAnimType) = OverlayAnimationConfig(
        inType = type,
        inDurationMs = 500L,
        outType = type,
        outDurationMs = 500L
    )

    private fun eval(config: OverlayAnimationConfig, ms: Long, total: Long = 3_000L) =
        MotionMath.evaluateOverlayAnimation(config, ms, total)

    private fun assertNeutral(ev: EvaluatedOverlayAnim, label: String) {
        val n = EvaluatedOverlayAnim()
        assertEquals(n.offsetXDelta, ev.offsetXDelta, 1e-4f, "$label offsetX")
        assertEquals(n.offsetYDelta, ev.offsetYDelta, 1e-4f, "$label offsetY")
        assertEquals(n.scaleMul, ev.scaleMul, 1e-4f, "$label scale")
        assertEquals(n.rotationDeltaDeg, ev.rotationDeltaDeg, 1e-3f, "$label rotation")
        assertEquals(n.alphaMul, ev.alphaMul, 1e-4f, "$label alpha")
        assertEquals(n.scaleXMul, ev.scaleXMul, 1e-4f, "$label scaleX")
        assertEquals(n.scaleYMul, ev.scaleYMul, 1e-4f, "$label scaleY")
        assertEquals(n.blurAmount, ev.blurAmount, 1e-4f, "$label blur")
        assertEquals(n.revealFraction, ev.revealFraction, 1e-4f, "$label reveal")
        assertEquals(n.letterPopRatio, ev.letterPopRatio, 1e-4f, "$label letterPop")
        assertEquals(n.rgbSplit, ev.rgbSplit, 1e-4f, "$label rgbSplit")
        assertEquals(n.hueShiftDeg, ev.hueShiftDeg, 1e-4f, "$label hue")
        assertFalse(ev.needsPixelFx, "$label pixel fx")
    }

    @Test
    fun newInOutAnimationsAreNeutralInTheMiddleOfTheClip() {
        assertTrue(newInOut.size >= 5)
        for (type in newInOut) {
            assertNeutral(eval(inOut(type), 1_500L), type.name)
            // Right after the entrance and right before the exit everything has settled too.
            assertNeutral(eval(inOut(type), 500L), "${type.name} after in")
            assertNeutral(eval(inOut(type), 2_500L), "${type.name} before out")
        }
    }

    @Test
    fun newEntrancesStartFromTheirOwnPose() {
        val blur = eval(inOut(OverlayInOutAnimType.BLUR), 0L)
        assertEquals(1f, blur.blurAmount, 0.01f)
        assertEquals(0f, blur.alphaMul, 0.01f)
        assertTrue(blur.needsPixelFx)

        val wipe = eval(inOut(OverlayInOutAnimType.WIPE_REVEAL), 0L)
        assertEquals(0f, wipe.revealFraction, 0.01f)
        assertTrue(eval(inOut(OverlayInOutAnimType.WIPE_REVEAL), 250L).revealFraction in 0.3f..0.7f)

        val drop = eval(inOut(OverlayInOutAnimType.DROP_BOUNCE), 0L)
        assertEquals(-0.6f, drop.offsetYDelta, 0.01f)
        // The bounce overshoots back up after first touching the ground.
        val touch = eval(inOut(OverlayInOutAnimType.DROP_BOUNCE), 182L).offsetYDelta
        val rebound = eval(inOut(OverlayInOutAnimType.DROP_BOUNCE), 272L).offsetYDelta
        assertTrue(abs(touch) < 0.02f, "touch=$touch")
        assertTrue(rebound < -0.05f, "rebound=$rebound")

        val flip = eval(inOut(OverlayInOutAnimType.FLIP_3D), 0L)
        assertTrue(flip.scaleXMul < 0.01f)
        assertEquals(1f, flip.scaleYMul, 1e-4f)
        assertTrue(eval(inOut(OverlayInOutAnimType.FLIP_3D), 250L).scaleXMul in 0.5f..1f)

        val stretch = eval(inOut(OverlayInOutAnimType.STRETCH), 0L)
        assertEquals(2.4f, stretch.scaleXMul, 0.01f)
        assertEquals(0.25f, stretch.scaleYMul, 0.01f)

        val rise = eval(inOut(OverlayInOutAnimType.RISE_FADE), 0L)
        assertEquals(0.14f, rise.offsetYDelta, 0.01f)
        assertEquals(0f, rise.alphaMul, 0.01f)
        assertTrue(rise.blurAmount > 0.25f)

        val letters = eval(inOut(OverlayInOutAnimType.LETTER_POP), 0L)
        assertEquals(0f, letters.letterPopRatio, 0.01f)
        assertEquals(0f, letters.alphaMul, 0.01f)
        assertEquals(0.5f, eval(inOut(OverlayInOutAnimType.LETTER_POP), 250L).letterPopRatio, 0.01f)
        assertEquals(1f, eval(inOut(OverlayInOutAnimType.LETTER_POP), 250L).textVisibleRatio, 1e-4f)
        assertTrue(OverlayInOutAnimType.LETTER_POP.textOnly)
    }

    @Test
    fun newExitsEndWhereExpected() {
        val end = 3_000L
        assertEquals(1f, eval(inOut(OverlayInOutAnimType.BLUR), end).blurAmount, 0.01f)
        assertEquals(0f, eval(inOut(OverlayInOutAnimType.WIPE_REVEAL), end).revealFraction, 0.01f)
        val drop = eval(inOut(OverlayInOutAnimType.DROP_BOUNCE), end)
        assertEquals(0.9f, drop.offsetYDelta, 0.01f)
        assertEquals(0f, drop.alphaMul, 0.01f)
        assertTrue(eval(inOut(OverlayInOutAnimType.FLIP_3D), end).scaleXMul < 0.01f)
        assertEquals(2.4f, eval(inOut(OverlayInOutAnimType.STRETCH), end).scaleXMul, 0.01f)
        val rise = eval(inOut(OverlayInOutAnimType.RISE_FADE), end)
        assertEquals(-0.14f, rise.offsetYDelta, 0.01f)
        assertEquals(0f, rise.alphaMul, 0.01f)
        assertEquals(0f, eval(inOut(OverlayInOutAnimType.LETTER_POP), end).letterPopRatio, 0.01f)
        // Exit wipe hides from the right: 3/4 through the exit only a quarter is left.
        assertTrue(eval(inOut(OverlayInOutAnimType.WIPE_REVEAL), 2_875L).revealFraction < 0.3f)
    }

    @Test
    fun newLoopsStayInTheirRangeAndAreDeterministic() {
        fun loop(type: OverlayLoopAnimType) = OverlayAnimationConfig(loopType = type, loopSpeed = 1f)

        val beatPeak = eval(loop(OverlayLoopAnimType.HEARTBEAT), 109L).scaleMul
        val beatRest = eval(loop(OverlayLoopAnimType.HEARTBEAT), 636L).scaleMul
        assertEquals(1.15f, beatPeak, 0.01f)
        assertEquals(1f, beatRest, 1e-4f)

        val wiggleRest = eval(loop(OverlayLoopAnimType.WIGGLE), 900L)
        assertEquals(0f, wiggleRest.rotationDeltaDeg, 1e-4f)
        assertTrue(abs(eval(loop(OverlayLoopAnimType.WIGGLE), 80L).rotationDeltaDeg) > 2f)

        for (ms in 0L..4_000L step 37L) {
            val breathe = eval(loop(OverlayLoopAnimType.BREATHE), ms)
            assertTrue(breathe.alphaMul in 0.77f..1f)
            assertTrue(breathe.scaleMul in 1f..1.056f)

            val shake = eval(loop(OverlayLoopAnimType.HARD_SHAKE), ms)
            assertTrue(abs(shake.offsetXDelta) <= 0.0301f)
            assertTrue(abs(shake.rotationDeltaDeg) <= 3.51f)

            val glitch = eval(loop(OverlayLoopAnimType.GLITCH), ms)
            assertTrue(glitch.rgbSplit >= 0.12f - 1e-4f)
            assertEquals(glitch, eval(loop(OverlayLoopAnimType.GLITCH), ms))
        }
        val glitchFrames = (0L..2_000L step 40L).map { eval(loop(OverlayLoopAnimType.GLITCH), it) }
        assertTrue(glitchFrames.any { it.rgbSplit > 0.44f })
        assertTrue(glitchFrames.any { it.rgbSplit < 0.13f })

        assertEquals(180f, eval(loop(OverlayLoopAnimType.RAINBOW), 1_500L).hueShiftDeg, 0.5f)
        assertEquals(0f, eval(loop(OverlayLoopAnimType.RAINBOW), 0L).hueShiftDeg, 1e-4f)
    }

    @Test
    fun letterPopRevealsLettersInOrder() {
        val count = 10
        for (i in 0 until count) {
            assertEquals(0f, OverlayAnimFxMath.letterPopProgress(0f, i, count))
            assertEquals(1f, OverlayAnimFxMath.letterPopProgress(1f, i, count))
        }
        val mid = (0 until count).map { OverlayAnimFxMath.letterPopProgress(0.5f, it, count) }
        assertTrue(mid.first() > mid.last())
        assertTrue(mid.zipWithNext().all { (a, b) -> a >= b })
        assertEquals(0f, OverlayAnimFxMath.letterPopScale(0f))
        assertEquals(1f, OverlayAnimFxMath.letterPopScale(1f))
        assertEquals(0f, OverlayAnimFxMath.easeOutBounce(0f), 1e-5f)
        assertEquals(1f, OverlayAnimFxMath.easeOutBounce(1f), 1e-5f)
    }

    @Test
    fun presetsUseBundledFontsAndKeepTheText() {
        val presets = TextStylePresets.all
        assertTrue(presets.size >= 12)
        assertEquals(presets.size, presets.map { it.id }.toSet().size)
        val fontIds = SharedFontRegistry.allFonts.map { it.id }.toSet()
        for (p in presets) {
            assertTrue(p.style.fontId in fontIds, "${p.id} uses missing font ${p.style.fontId}")
            assertTrue(p.label.isNotBlank())
        }
        assertTrue(presets.any { (it.style.glowColorArgb ushr 24) > 0L })
        assertTrue(presets.any { (it.style.backgroundColorArgb ushr 24) > 0L })

        val mine = TextStyleConfig(text = "Meu título\nsegunda linha", fontId = "lato", fontSizeSp = 50f)
        for (p in presets) {
            val applied = TextStylePresets.applyTo(p, mine)
            assertEquals(mine.text, applied.text)
            assertEquals(p.style.fontId, applied.fontId)
            assertTrue(TextStylePresets.matches(p, applied))
        }
        val neon = TextStylePresets.findById("neon_rosa")!!
        assertFalse(TextStylePresets.matches(neon, mine))
    }

    @Test
    fun glowSurvivesSerializerRoundTripAndLegacyDefaultsToNone() {
        fun stateWith(style: TextStyleConfig) = ProjectState(
            overlayTracks = listOf(
                OverlayTrack(
                    name = "Camada 1",
                    items = listOf(
                        OverlayItem(
                            type = OverlayType.TEXT,
                            displayName = "Neon",
                            startMs = 0L,
                            textStyle = style,
                            animation = OverlayAnimationConfig(
                                inType = OverlayInOutAnimType.LETTER_POP,
                                outType = OverlayInOutAnimType.BLUR,
                                loopType = OverlayLoopAnimType.RAINBOW
                            )
                        )
                    )
                )
            )
        )
        val neon = TextStylePresets.applyTo(TextStylePresets.findById("neon_ciano")!!, TextStyleConfig(text = "Olá neon"))
        val json = ProjectSerializer.toJsonString(stateWith(neon))
        assertTrue(json.contains("glowColorArgb"))
        val item = ProjectSerializer.fromJsonString(json).overlayTracks.first().items.first()
        assertEquals(neon, item.textStyle)
        assertEquals(OverlayInOutAnimType.LETTER_POP, item.animation.inType)
        assertEquals(OverlayInOutAnimType.BLUR, item.animation.outType)
        assertEquals(OverlayLoopAnimType.RAINBOW, item.animation.loopType)

        val plainJson = ProjectSerializer.toJsonString(stateWith(TextStyleConfig(text = "simples")))
        assertFalse(plainJson.contains("glowColorArgb"))

        val legacy = """{"projectId":"old","projectName":"Antigo","overlayTracks":[{"id":"t1","name":"Camada 1","items":[{"type":"TEXT","displayName":"txt","startMs":0,"sourceDurationMs":2000,"trimStartMs":0,"trimEndMs":2000,"textStyle":{"text":"antigo","fontId":"anton"}}]}]}"""
        val legacyStyle = ProjectSerializer.fromJsonString(legacy).overlayTracks.first().items.first().textStyle!!
        assertEquals(0L, legacyStyle.glowColorArgb)
        assertEquals("antigo", legacyStyle.text)
    }

    @Test
    fun overlayPixelHelpersBehave() {
        // Blur spreads a single opaque pixel and keeps premultiplied channels <= alpha.
        val w = 21
        val h = 21
        val px = IntArray(w * h)
        px[10 * w + 10] = 0xFFFFFFFF.toInt()
        OverlayFxPixels.boxBlurPremultiplied(px, w, h, radius = 2)
        assertTrue(px[10 * w + 10] ushr 24 in 1..254)
        assertTrue(px[10 * w + 13] ushr 24 > 0)
        assertEquals(0, px[0])
        for (p in px) {
            val a = p ushr 24
            assertTrue(((p shr 16) and 0xFF) <= a && ((p shr 8) and 0xFF) <= a && (p and 0xFF) <= a)
        }

        // RGB split: red ghost to the left, cyan ghost to the right.
        val src = IntArray(9).also { it[4] = 0xFFFFFFFF.toInt() }
        val dst = IntArray(9)
        OverlayFxPixels.rgbSplitPremultiplied(src, dst, 9, 1, 2)
        assertEquals(0xFFFF0000.toInt(), dst[2])
        assertEquals(0xFF00FFFF.toInt(), dst[6])
        assertEquals(0, dst[4])

        // Wipe reveal from the left.
        val row = IntArray(100) { 0xFF808080.toInt() }
        val hidden = row.copyOf().also { OverlayFxPixels.revealFromLeftPremultiplied(it, 100, 1, 0f, 8) }
        assertTrue(hidden.all { it == 0 })
        val full = row.copyOf().also { OverlayFxPixels.revealFromLeftPremultiplied(it, 100, 1, 1f, 8) }
        assertTrue(full.contentEquals(row))
        val half = row.copyOf().also { OverlayFxPixels.revealFromLeftPremultiplied(it, 100, 1, 0.5f, 8) }
        assertEquals(row[10], half[10])
        assertEquals(0, half[90])

        // Hue rotation: 0 deg is identity, 120 deg turns red mostly green.
        val red = intArrayOf(0xFFFF0000.toInt())
        OverlayFxPixels.hueRotateInPlace(red, 1, 0f)
        assertEquals(0xFFFF0000.toInt(), red[0])
        OverlayFxPixels.hueRotateInPlace(red, 1, 120f)
        assertTrue(((red[0] shr 8) and 0xFF) > ((red[0] shr 16) and 0xFF))

        // Rainbow turns white text into a vivid color and keeps alpha.
        val white = OverlayFxPixels.rainbowizeArgb(0xCCFFFFFFL, 120f)
        assertEquals(0xCCL, white ushr 24)
        assertNotEquals(0xCCFFFFFFL, white)
        val g = (white ushr 8) and 0xFF
        val r = (white ushr 16) and 0xFF
        assertTrue(g > r)
    }

    @Test
    fun hueRotationColorMatrixMatchesThePixelPath() {
        val colors = intArrayOf(0xFFFF0000.toInt(), 0xFF20A0FF.toInt(), 0xFF808080.toInt(), 0xFF00FF00.toInt())
        for (deg in listOf(0f, 60f, 120f, 204f, 276f)) {
            val px = colors.copyOf()
            OverlayFxPixels.hueRotateInPlace(px, px.size, deg)
            val m = OverlayFxPixels.hueRotationColorMatrix(deg)
            assertEquals(20, m.size)
            colors.forEachIndexed { i, c ->
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val nr = (m[0] * r + m[1] * g + m[2] * b).toInt().coerceIn(0, 255)
                val ng = (m[5] * r + m[6] * g + m[7] * b).toInt().coerceIn(0, 255)
                val nb = (m[10] * r + m[11] * g + m[12] * b).toInt().coerceIn(0, 255)
                val p = px[i]
                assertTrue(kotlin.math.abs(nr - ((p shr 16) and 0xFF)) <= 2, "r at $deg°")
                assertTrue(kotlin.math.abs(ng - ((p shr 8) and 0xFF)) <= 2, "g at $deg°")
                assertTrue(kotlin.math.abs(nb - (p and 0xFF)) <= 2, "b at $deg°")
            }
            assertEquals(1f, m[18])
        }
    }
}
