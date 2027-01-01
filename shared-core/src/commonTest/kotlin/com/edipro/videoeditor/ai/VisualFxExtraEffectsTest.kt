package com.edipro.videoeditor.ai

import com.edipro.videoeditor.data.ProjectSerializer
import com.edipro.videoeditor.model.MainClip
import com.edipro.videoeditor.model.MediaKind
import com.edipro.videoeditor.model.ProjectState
import com.edipro.videoeditor.model.VideoEffectCategory
import com.edipro.videoeditor.model.VideoEffectConfig
import com.edipro.videoeditor.model.VideoEffectType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VisualFxExtraEffectsTest {

    private val newCategories = setOf(
        VideoEffectCategory.COLOR_STYLE,
        VideoEffectCategory.DISTORTION,
        VideoEffectCategory.ARTISTIC,
        VideoEffectCategory.LIGHT_PARTICLES
    )

    /** Colorful frame with a fully transparent top row and a semi-transparent left column. */
    private fun testImage(w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val r = (x * 255) / (w - 1)
                val g = (y * 255) / (h - 1)
                val b = if ((x / 6 + y / 6) % 2 == 0) 220 else 40
                val a = when {
                    y == 0 -> 0
                    x == 0 -> 0x80
                    else -> 0xFF
                }
                out[y * w + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun meanAbsDiff(a: IntArray, b: IntArray): Double {
        var sum = 0L
        for (i in a.indices) {
            val p = a[i]
            val q = b[i]
            sum += abs(((p ushr 16) and 0xFF) - ((q ushr 16) and 0xFF))
            sum += abs(((p ushr 8) and 0xFF) - ((q ushr 8) and 0xFF))
            sum += abs((p and 0xFF) - (q and 0xFF))
        }
        return sum.toDouble() / (a.size * 3)
    }

    private fun run(type: VideoEffectType, src: IntArray, w: Int, h: Int, intensity: Float, timeMs: Long, speed: Float = 1f) =
        VisualFxProcessor.applyVideoEffectPixels(src, w, h, VideoEffectConfig(type, intensity, speed), timeMs)

    @Test
    fun packCoversEveryNewEffectAndAtLeastSixteen() {
        val inNewCategories = VideoEffectType.entries.filter { it.category in newCategories }
        assertTrue(inNewCategories.size >= 16, "expected >= 16 effects in the new categories, got ${inNewCategories.size}")
        for (type in inNewCategories) {
            assertTrue(type in VisualFxExtraEffects.supportedTypes, "$type has no pixel implementation")
        }
        assertTrue(VideoEffectType.NONE !in VisualFxExtraEffects.supportedTypes)
    }

    @Test
    fun sameSizeAlphaPreservedAndVisibleAtDefaultIntensity() {
        val w = 72
        val h = 96
        val src = testImage(w, h)
        for (type in VisualFxExtraEffects.supportedTypes) {
            val out = run(type, src, w, h, 0.65f, 1234L)
            assertEquals(src.size, out.size, "$type changed the buffer size")
            for (i in src.indices) {
                assertEquals(src[i] ushr 24, out[i] ushr 24, "$type changed alpha at index $i")
            }
            val diff = meanAbsDiff(src, out)
            assertTrue(diff > 1.5, "$type is barely visible at intensity 0.65 (mean diff $diff)")
        }
    }

    @Test
    fun zeroIntensityReturnsInputUnchanged() {
        val w = 40
        val h = 56
        val src = testImage(w, h)
        for (type in VisualFxExtraEffects.supportedTypes) {
            assertContentEquals(src, VisualFxExtraEffects.apply(type, src, w, h, 0f, 1f, 900L), "$type direct")
            assertContentEquals(src, run(type, src, w, h, 0f, 900L), "$type via processor")
        }
    }

    @Test
    fun deterministicForTheSameTimeAndDoesNotMutateInput() {
        val w = 64
        val h = 80
        val src = testImage(w, h)
        val copy = src.copyOf()
        for (type in VisualFxExtraEffects.supportedTypes) {
            val a = run(type, src, w, h, 0.8f, 2750L, 1.3f)
            val b = run(type, src, w, h, 0.8f, 2750L, 1.3f)
            assertContentEquals(a, b, "$type is not deterministic")
            assertContentEquals(copy, src, "$type mutated its input")
        }
    }

    @Test
    fun animatedEffectsMoveOverTimeAndStaticOnesDoNot() {
        val w = 64
        val h = 96
        val src = testImage(w, h)
        for (type in VisualFxExtraEffects.supportedTypes) {
            val a = run(type, src, w, h, 0.9f, 500L)
            val b = run(type, src, w, h, 0.9f, 2300L)
            if (type.isTimeVarying) {
                assertTrue(!a.contentEquals(b), "$type is marked animated but did not change over time")
            } else {
                assertContentEquals(a, b, "$type is static but depends on time")
            }
        }
    }

    @Test
    fun strongerIntensityChangesTheImageMore() {
        val w = 80
        val h = 80
        val src = testImage(w, h)
        for (type in VisualFxExtraEffects.supportedTypes) {
            val weak = meanAbsDiff(src, run(type, src, w, h, 0.15f, 800L))
            val strong = meanAbsDiff(src, run(type, src, w, h, 1f, 800L))
            assertTrue(strong > weak, "$type: intensity 1.0 ($strong) should differ more than 0.15 ($weak)")
        }
    }

    @Test
    fun tinyAndOddSizedFramesDoNotCrash() {
        for ((w, h) in listOf(2 to 2, 3 to 7, 17 to 5, 1 to 9)) {
            val src = IntArray(w * h) { -0x1 - it * 0x010203 }
            for (type in VisualFxExtraEffects.supportedTypes) {
                val out = run(type, src, w, h, 1f, 4000L)
                assertEquals(src.size, out.size)
            }
        }
    }

    @Test
    fun newEffectTypesRoundTripThroughProjectJson() {
        val clip = MainClip(
            id = "m1",
            uriString = "file:///clip.mp4",
            displayName = "Clip",
            kind = MediaKind.VIDEO,
            sourceDurationMs = 4000L,
            videoEffect = VideoEffectConfig(VideoEffectType.KALEIDOSCOPE, intensity = 0.7f, speed = 1.8f)
        )
        val decoded = ProjectSerializer.fromJsonString(ProjectSerializer.toJsonString(ProjectState(mainClips = listOf(clip))))
        val fx = decoded.mainClips.single().videoEffect
        assertEquals(VideoEffectType.KALEIDOSCOPE, fx.type)
        assertEquals(0.7f, fx.intensity, 0.001f)
        assertEquals(1.8f, fx.speed, 0.001f)
    }
}
